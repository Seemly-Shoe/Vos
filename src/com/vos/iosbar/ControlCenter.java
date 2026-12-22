package com.vos.iosbar;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 控制中心定制 Phase 1（默认关闭，保持 v4.14 行为）。
 *
 * 在原生 QS 容器（{@code VivoSuperQSContainer}）里叠一个自绘 overlay：
 * 右侧竖排工具栏（控制中心 / 七合一）+ page 2「七合一」自绘面板。
 * page 0 只画工具栏、不挡触摸；QS 收起时整个 overlay 隐藏。
 *
 * 开关（远程偏好 group=config，Conf.flag 读，1.5s 节流）：
 *   qs_custom_v2        总闸，默认 false
 *   qs_toolbar          右侧工具栏/七合一，默认 true
 *   ios_interaction     按压高光+轻微放大，默认 true
 *   qs_seven_order      七合一顺序 CSV，默认 wifi,hotspot,cell,location,airplane,dnd,power
 *   qs_seven_disc_colors  自定义色 spec=FFRRGGBB 逗号，默认 ""
 *
 * 挂载点：VivoSuperQSContainer#onAttachedToWindow（primary）；sets/插槽变化通过
 * QSCenterWindowView#dispatchTouchEvent 与 NotificationShadeWindowView#dispatchTouchEvent
 * 做发现/重建触发（按类名在 root 里找容器，不依赖插件 ClassLoader 一定可见）。
 * 驱动：attach 后在 root 的 ViewTreeObserver 上挂 OnPreDrawListener，每帧 tick 读展开进度；
 * 关闭总闸时移除 overlay + preDraw 回调，原生完全恢复。
 */
final class ControlCenter {
    private static final String TAG = "iOSBar";

    private static final String CLS_CONTAINER =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.mvvm.VivoSuperQSContainer";
    private static final String CLS_CENTER =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.QSCenterWindowView";
    private static final String CLS_SHADE = "com.android.systemui.shade.NotificationShadeWindowView";

    static final String KEY_ENABLE = "qs_custom_v2";
    static final String KEY_TOOLBAR = "qs_toolbar";
    static final String KEY_IOS = "ios_interaction";
    static final String KEY_ORDER = "qs_seven_order";
    static final String KEY_COLORS = "qs_seven_disc_colors";

    /** 展开进度门槛：>0.55 淡入，>=0.995 完全展开（参考 QsToolbar.updateDonorGate）。 */
    static final float EXP_IN = 0.55f;
    static final float EXP_FULL = 0.995f;
    private static final float EXP_RANGE = EXP_FULL - EXP_IN;

    private static XposedModule module;
    private static boolean hookedContainerAtt;
    private static boolean hookedContainerDet;
    private static boolean hookedCenterTouch;
    private static boolean hookedShadeTouch;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile WeakReference<ViewGroup> hostRef;
    private static volatile ControlCenterOverlay overlay;
    private static volatile WeakReference<ViewTreeObserver> observerRef;
    private static volatile View registeredRoot;

    private static volatile long lastAttachLogAt;
    private static volatile long lastScanAt;
    private static volatile String lastLogKey = "";
    private static volatile long lastLogAt;

    // expansion 反射缓存
    private static volatile Class<?> expCls;
    private static volatile Field fieldExpanded;
    private static volatile Field fieldMaxDrag;

    private ControlCenter() {}

    // ------------------------------------------------------------------ logging

    static synchronized void log(String s) {
        try {
            IslandGlass.always("cc " + s);
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void logThrottled(String key, String s, long gapMs) {
        long now = SystemClock.uptimeMillis();
        if (key != null && key.equals(lastLogKey) && now - lastLogAt < gapMs) return;
        lastLogKey = key;
        lastLogAt = now;
        log(s);
    }

    // ------------------------------------------------------------------ prefs

    /** 读开关：兼容 "0/1"、"true/false"、"on/off"；缺省走 def。 */
    private static boolean on(String key, boolean def) {
        try {
            String v = Conf.get(key, def ? "1" : "0").trim();
            return !("0".equals(v) || "false".equalsIgnoreCase(v) || "off".equalsIgnoreCase(v));
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean enabled() {
        return on(KEY_ENABLE, false);
    }

    // ------------------------------------------------------------------ install

    static void install(XposedModule m, ClassLoader cl, String pkg) {
        if (m == null) return;
        if (module == null) module = m;
        // 同一进程里若先后收到两个包的 onPackageLoaded（systemui / plugin），
        // 每个目标只 hook 一次，但每个调用都用自己的 ClassLoader 重试未成功的目标。
        StringBuilder sb = new StringBuilder("install pkg=").append(pkg);

        // 1) vivo QS 容器（插件进程 / 或 systemui 能看到插件类时）
        if (!hookedContainerAtt || !hookedContainerDet) {
            try {
                Class<?> c = loadClass(CLS_CONTAINER, cl);
                if (c != null) {
                    if (!hookedContainerAtt) {
                        Method att = findMethod(c, "onAttachedToWindow");
                        if (att != null) {
                            m.hook(att).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                                Object r = chain.proceed();
                                try {
                                    onContainerAttached(chain.getThisObject());
                                } catch (Throwable ignored) {
                                }
                                return r;
                            });
                            hookedContainerAtt = true;
                            sb.append(" att=1");
                        } else {
                            sb.append(" att=0");
                        }
                    }
                    if (!hookedContainerDet) {
                        Method det = findMethod(c, "onDetachedFromWindow");
                        if (det != null) {
                            m.hook(det).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                                Object r = chain.proceed();
                                try {
                                    onContainerDetached(chain.getThisObject());
                                } catch (Throwable ignored) {
                                }
                                return r;
                            });
                            hookedContainerDet = true;
                            sb.append(" det=1");
                        } else {
                            sb.append(" det=0");
                        }
                    }
                } else {
                    sb.append(" container=-");
                }
            } catch (Throwable t) {
                sb.append(" container=!").append(t.getClass().getSimpleName());
            }
        }

        // 2) QSCenterWindowView 触摸：发现容器 / 重新启用后重建（after proceed，不改原生返回值）
        if (!hookedCenterTouch) {
            try {
                Class<?> c = loadClass(CLS_CENTER, cl);
                if (c != null) {
                    Method dt = findMethod(c, "dispatchTouchEvent", MotionEvent.class);
                    if (dt != null) {
                        m.hook(dt).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object r = chain.proceed();
                            try {
                                onTouchHint(chain.getThisObject());
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                        hookedCenterTouch = true;
                        sb.append(" centerTouch=1");
                    } else {
                        sb.append(" centerTouch=0");
                    }
                } else {
                    sb.append(" center=-");
                }
            } catch (Throwable t) {
                sb.append(" center=!").append(t.getClass().getSimpleName());
            }
        }

        // 3) 阴影窗触摸：systemui 进程里插件类不可直接加载时的类名发现兜底
        if (!hookedShadeTouch) {
            try {
                Class<?> c = loadClass(CLS_SHADE, cl);
                if (c != null) {
                    Method dt = findMethod(c, "dispatchTouchEvent", MotionEvent.class);
                    if (dt != null) {
                        m.hook(dt).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object r = chain.proceed();
                            try {
                                onTouchHint(chain.getThisObject());
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                        hookedShadeTouch = true;
                        sb.append(" shadeTouch=1");
                    } else {
                        sb.append(" shadeTouch=0");
                    }
                } else {
                    sb.append(" shade=-");
                }
            } catch (Throwable t) {
                sb.append(" shade=!").append(t.getClass().getSimpleName());
            }
        }

        Log.i(TAG, "cc " + sb);
        log(sb.toString());
    }

    private static Class<?> loadClass(String name, ClassLoader cl) {
        Class<?> c = null;
        if (cl != null) {
            try {
                c = Class.forName(name, false, cl);
            } catch (Throwable ignored) {
            }
        }
        if (c != null) return c;
        try {
            c = Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        if (c != null) return c;
        try {
            ClassLoader tc = Thread.currentThread().getContextClassLoader();
            if (tc != null && tc != cl) c = Class.forName(name, false, tc);
        } catch (Throwable ignored) {
        }
        if (c != null) return c;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                ClassLoader ac = ((Context) app).getClassLoader();
                if (ac != null && ac != cl) c = Class.forName(name, false, ac);
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        Class<?> c = cls;
        for (int i = 0; c != null && i < 12; i++) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                if (m != null) return m;
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        try {
            return cls.getMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ hooks

    private static void onContainerAttached(Object o) {
        try {
            if (!(o instanceof ViewGroup)) return;
            ViewGroup h = (ViewGroup) o;
            if (!CLS_CONTAINER.equals(h.getClass().getName())) return;
            hostRef = new WeakReference<>(h);
            Conf.refresh();
            if (!enabled()) return;
            ensureAttached(h);
            ControlCenterOverlay ov = overlay;
            if (ov != null) ov.onHostAttached();
            tick();
        } catch (Throwable ignored) {
        }
    }

    private static void onContainerDetached(Object o) {
        try {
            if (!(o instanceof View)) return;
            ViewGroup h = hostRef == null ? null : hostRef.get();
            if (h == o) {
                detachOverlay();
                hostRef = null;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 触摸触发：重新启用后/晚挂载时发现容器并 attach；随后 tick 同步状态。 */
    private static void onTouchHint(Object source) {
        try {
            Conf.refresh();
            if (!enabled()) return;
            ViewGroup h = hostRef == null ? null : hostRef.get();
            if (h == null || !h.isAttachedToWindow()) {
                // 类名扫描兜底：最多 800ms 一次，避免每个触摸都遍历整棵阴影树
                long now = SystemClock.uptimeMillis();
                if (now - lastScanAt < 800L) return;
                lastScanAt = now;
                View root = null;
                if (source instanceof View) root = ((View) source).getRootView();
                if (root == null) return;
                ViewGroup found = findContainer(root, 0);
                if (found == null) {
                    logThrottled("noscan", "container not found in shade tree", 15000);
                    return;
                }
                h = found;
                hostRef = new WeakReference<>(h);
                log("container discovered by scan");
            }
            ensureAttached(h);
            tick();
        } catch (Throwable ignored) {
        }
    }

    private static ViewGroup findContainer(View v, int depth) {
        if (v == null || depth > 32) return null;
        if (CLS_CONTAINER.equals(v.getClass().getName()) && v instanceof ViewGroup) return (ViewGroup) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = Math.min(g.getChildCount(), 96);
            for (int i = 0; i < n; i++) {
                ViewGroup r = findContainer(g.getChildAt(i), depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ attach / preDraw / tick

    private static final ViewTreeObserver.OnPreDrawListener PRE_DRAW = () -> {
        try {
            tick();
        } catch (Throwable ignored) {
        }
        return true;
    };

    private static void ensureAttached(ViewGroup host) {
        if (host == null) return;
        ControlCenterOverlay ov = overlay;
        if (ov == null) {
            ov = new ControlCenterOverlay(host.getContext());
            overlay = ov;
        }
        if (ov.getParent() != host) {
            try {
                ViewParent old = ov.getParent();
                if (old instanceof ViewGroup) ((ViewGroup) old).removeView(ov);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                host.addView(ov, lp);
                long now = SystemClock.uptimeMillis();
                if (now - lastAttachLogAt > 3000) {
                    lastAttachLogAt = now;
                    log("overlay attached host=" + host.getClass().getSimpleName()
                            + " w=" + host.getWidth() + " h=" + host.getHeight());
                }
            } catch (Throwable t) {
                logThrottled("addview", "addView fail " + t, 3000);
            }
        }
        ensurePreDraw(host);
    }

    private static void ensurePreDraw(ViewGroup host) {
        try {
            View root = host.getRootView();
            if (root == null) return;
            ViewTreeObserver vto = root.getViewTreeObserver();
            if (vto == null || !vto.isAlive()) return;
            WeakReference<ViewTreeObserver> ref = observerRef;
            if (ref != null && ref.get() == vto) return;
            // 换窗口时把旧监听摘掉
            if (ref != null) {
                try {
                    ViewTreeObserver old = ref.get();
                    if (old != null && old.isAlive()) old.removeOnPreDrawListener(PRE_DRAW);
                } catch (Throwable ignored) {
                }
            }
            vto.addOnPreDrawListener(PRE_DRAW);
            observerRef = new WeakReference<>(vto);
            registeredRoot = root;
        } catch (Throwable ignored) {
        }
    }

    private static void removePreDraw() {
        try {
            WeakReference<ViewTreeObserver> ref = observerRef;
            if (ref != null) {
                ViewTreeObserver old = ref.get();
                if (old != null && old.isAlive()) old.removeOnPreDrawListener(PRE_DRAW);
            }
        } catch (Throwable ignored) {
        }
        observerRef = null;
        registeredRoot = null;
    }

    private static void detachOverlay() {
        ControlCenterOverlay ov = overlay;
        overlay = null;
        if (ov != null) {
            try {
                ov.release();
            } catch (Throwable ignored) {
            }
            try {
                ViewParent p = ov.getParent();
                if (p instanceof ViewGroup) ((ViewGroup) p).removeView(ov);
            } catch (Throwable ignored) {
            }
        }
        removePreDraw();
    }

    /** 供 overlay 的 500ms 状态轮询调用：跑一遍 tick（读偏好/重建/刷新）。 */
    static void kick() {
        try {
            tick();
        } catch (Throwable ignored) {
        }
    }

    private static void tick() {
        ViewGroup host = hostRef == null ? null : hostRef.get();
        if (host == null || !host.isAttachedToWindow()) {
            detachOverlay();
            return;
        }
        Conf.refresh();
        if (!enabled()) {
            detachOverlay();
            return;
        }
        ensureAttached(host);
        ControlCenterOverlay ov = overlay;
        if (ov == null) return;

        boolean tb = on(KEY_TOOLBAR, true);
        boolean ios = on(KEY_IOS, true);
        String order = Conf.get(KEY_ORDER, "");
        String colors = Conf.get(KEY_COLORS, "");
        ov.configure(tb, ios, order, colors);

        float exp = expansionFraction(host);
        float alpha = toolbarAlpha(exp);
        ov.apply(exp, alpha);

        // 保持 overlay 在容器最上层（仅在可见时）
        try {
            if (alpha > 0.01f) {
                int n = host.getChildCount();
                if (n > 0 && host.getChildAt(n - 1) != ov && !ov.isAnimating()) ov.bringToFront();
            }
        } catch (Throwable ignored) {
        }
    }

    private static float toolbarAlpha(float exp) {
        if (exp <= EXP_IN) return 0f;
        if (exp >= EXP_FULL) return 1f;
        float a = (exp - EXP_IN) / EXP_RANGE;
        if (a < 0f) a = 0f;
        if (a > 1f) a = 1f;
        return a;
    }

    /**
     * 原生 QS 展开进度：QSCenterWindowView.mExpandedHeight / mMaxDragDistance。
     * 字段不存在/异常 → 1.0（保持稳定：工具栏常显；容器本身随 QS 窗口隐藏）；
     * 字段存在但 max<=0（尚未初始化）→ 0（视作收起）。
     */
    private static float expansionFraction(View host) {
        try {
            View v = host;
            Class<?> c = null;
            for (int i = 0; v != null && i < 10; i++) {
                Class<?> vc = v.getClass();
                if (vc.getName().endsWith(".QSCenterWindowView")) {
                    c = vc;
                    break;
                }
                ViewParent p = v.getParent();
                v = (p instanceof View) ? (View) p : null;
            }
            if (c == null || v == null) return 1f;
            if (c != expCls) {
                expCls = c;
                fieldExpanded = null;
                fieldMaxDrag = null;
                try {
                    Field f = c.getDeclaredField("mExpandedHeight");
                    f.setAccessible(true);
                    fieldExpanded = f;
                } catch (Throwable ignored) {
                }
                try {
                    Field f = c.getDeclaredField("mMaxDragDistance");
                    f.setAccessible(true);
                    fieldMaxDrag = f;
                } catch (Throwable ignored) {
                }
            }
            Field fe = fieldExpanded;
            Field fm = fieldMaxDrag;
            if (fe == null || fm == null) return 1f;
            float e = fe.getFloat(v);
            float max = fm.getFloat(v);
            if (Float.isNaN(e) || Float.isInfinite(e)) return 0f;
            // 字段找到了但还没初始化（max<=0）→ 视作收起，避免启动瞬间工具栏误显示
            if (!(max > 0f)) return 0f;
            float f = e / max;
            if (f < 0f) f = 0f;
            if (f > 1f) f = 1f;
            return f;
        } catch (Throwable t) {
            logThrottled("exp", "exp frac fallback " + t.getClass().getSimpleName(), 5000);
            return 1f;
        }
    }
}
