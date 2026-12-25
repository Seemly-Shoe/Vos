package com.vos.iosbar;

import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * v4.36：给 vivo 原生控制中心（Super QS / OS7）的磁贴套 iOS 26 半透明玻璃圆角卡片。
 *
 * <p>真实原生页 0 的磁贴是 {@code os7.VivoSuperQSPanelTileViewImpl} /
 * {@code os7.VivoSuperQSTileViewImpl}（都继承 {@code os7.VivoBaseQSTileViewImpl}）。
 * 这里只在 plugin 进程（{@code com.vivo.systemuiplugin}）hook 基类的
 * {@code onAttachedToWindow} 与 {@code handleStateChanged(QSTile.State)}：原生逻辑照常执行，
 * 在回调之后延迟到主线程消息末尾重绘磁贴：</p>
 * <ul>
 *   <li>根 View 背景 → 按激活态分色的圆角 {@link GradientDrawable}（激活蓝、非激活玻璃白、不可用弱化）；</li>
 *   <li>隐藏原生圆形 {@code bgView}（VivoEffectSimpleView）与 iconView 圆形底色，避免圆里套圆；</li>
 *   <li>图标用原生 {@code updateIconColor(int)} 重着色；文字用 labelView 弱化（alpha 0.72）。</li>
 * </ul>
 *
 * <p>默认开启；{@code Conf.flag("enabled", true) && Conf.flag("cc_native_glass", true)} 时可关
 * （关闭后尽量恢复根背景/透明层）。当前只做标准磁贴，群组/连接组/音量组暂不处理；
 * 亮度/音量滑条后续再接。任何异常都吞掉，不影响原生控制中心。</p>
 */
final class CcNativeGlass {
    private static final String TAG = "iOSBar";
    private static final String CLS_BASE =
            "com.vivo.systemuiplugin.systemui.qs.tileimpl.os7.VivoBaseQSTileViewImpl";
    private static final String SUFFIX_PANEL = "VivoSuperQSPanelTileViewImpl";
    private static final String SUFFIX_TILE = "VivoSuperQSTileViewImpl";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Method> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LOG_AT = new ConcurrentHashMap<>();
    private static final Map<View, Long> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<View> APPLIED = Collections.newSetFromMap(
            Collections.synchronizedMap(new WeakHashMap<>()));

    private static volatile boolean installed;
    private static volatile boolean loggedApply;

    private CcNativeGlass() {}

    /** 仅 plugin 进程调用；返回 ok / cached / miss / !err。 */
    static String install(XposedModule module, ClassLoader hostCl) {
        if (module == null) return "miss";
        if (installed) return "cached";
        try {
            Class<?> base = Class.forName(CLS_BASE, false, hostCl);
            Method attached = declaredMethod(base, "onAttachedToWindow");
            Method state = declaredMethod(base, "handleStateChanged", 1);
            if (attached == null || state == null) {
                log("hook method missing attached=" + (attached != null) + " state=" + (state != null));
                return "miss";
            }
            module.hook(attached).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) scheduleApply((View) self);
                } catch (Throwable ignored) {
                }
                return r;
            });
            module.hook(state).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) scheduleApply((View) self);
                } catch (Throwable ignored) {
                }
                return r;
            });
            installed = true;
            log("hook ok base=" + base.getSimpleName());
            return "ok";
        } catch (Throwable t) {
            logRate("install-err", "install err " + t);
            return "!" + t.getClass().getSimpleName();
        }
    }

    private static void scheduleApply(View v) {
        if (v == null) return;
        try {
            long now = SystemClock.uptimeMillis();
            final WeakReference<View> ref = new WeakReference<>(v);
            MAIN.post(() -> {
                View x = ref.get();
                if (x != null) apply(x);
            });
            Long last = PENDING.get(v);
            if (last == null || now - last > 150L) {
                PENDING.put(v, now);
                MAIN.postDelayed(() -> {
                    View x = ref.get();
                    if (x != null) apply(x);
                }, 160L);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean enabled() {
        try {
            return Conf.flag("enabled", true) && Conf.flag("cc_native_glass", true);
        } catch (Throwable t) {
            return true;
        }
    }

    private static void apply(View v) {
        try {
            if (!(v instanceof ViewGroup)) return;
            if (!enabled()) {
                restore(v);
                return;
            }
            String cn = v.getClass().getName();
            if (!cn.endsWith(SUFFIX_PANEL) && !cn.endsWith(SUFFIX_TILE)) return;

            View bgView = (View) getField(v, "bgView");
            View iconFrame = (View) getField(v, "iconFrame");
            View iconView = (View) getField(v, "iconView");
            TextView labelView = (TextView) getField(v, "labelView");
            if (iconFrame == null && iconView == null && labelView == null) return;

            int state = 1;
            Object stateObj = getField(v, "mQSTileState");
            if (stateObj != null) {
                Object sv = getField(stateObj, "state");
                if (sv instanceof Integer) state = (Integer) sv;
            }
            boolean active = state == 2;
            boolean unavailable = state == 0;
            boolean night = true;
            Object nm = getField(v, "isNightMode");
            if (nm instanceof Boolean) night = (Boolean) nm;
            else {
                try {
                    night = (v.getResources().getConfiguration().uiMode
                            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
                } catch (Throwable ignored) {
                }
            }

            int top;
            int bottom;
            int stroke;
            int fg;
            float labelAlpha;
            float iconAlpha;
            if (active) {
                top = 0xF20A84FF;
                bottom = 0xE6006FE0;
                stroke = 0x8CFFFFFF;
                fg = 0xFFFFFFFF;
                labelAlpha = 0.88f;
                iconAlpha = 1f;
            } else if (unavailable) {
                if (night) {
                    top = 0x24FFFFFF;
                    bottom = 0x14FFFFFF;
                    stroke = 0x2EFFFFFF;
                    fg = 0x99FFFFFF;
                } else {
                    top = 0x66FFFFFF;
                    bottom = 0x40FFFFFF;
                    stroke = 0x66FFFFFF;
                    fg = 0x99111111;
                }
                labelAlpha = 0.45f;
                iconAlpha = 0.5f;
            } else {
                if (night) {
                    top = 0x4DFFFFFF;
                    bottom = 0x24FFFFFF;
                    stroke = 0x59FFFFFF;
                    fg = 0xFFFFFFFF;
                } else {
                    top = 0xB3FFFFFF;
                    bottom = 0x80FFFFFF;
                    stroke = 0xD9FFFFFF;
                    fg = 0xFF111111;
                }
                labelAlpha = 0.72f;
                iconAlpha = 1f;
            }

            // 1) 根卡片：半透明渐变 + 圆角 + 细描边（原生面板已有模糊，卡片叠在真实模糊之上）。
            GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{top, bottom});
            card.setShape(GradientDrawable.RECTANGLE);
            card.setCornerRadius(dp(v, 22f));
            card.setStroke(Math.max(1, Math.round(dp(v, 1f))), stroke);
            v.setBackground(card);

            // 2) 去掉原生圆形底：bgView 是 VivoEffectSimpleView（图标圆底），iconView 自身也可能带圆底。
            if (bgView != null) bgView.setAlpha(0f);
            if (iconFrame != null) iconFrame.setBackgroundColor(Color.TRANSPARENT);
            if (iconView != null) {
                iconView.setBackgroundColor(Color.TRANSPARENT);
                iconView.setAlpha(iconAlpha);
                updateIconColor(iconView, fg);
            }
            // 3) 文字弱化；不改 label 可见性（原生隐藏逻辑保留）。
            if (labelView != null) {
                labelView.setTextColor(fg);
                labelView.setAlpha(labelAlpha);
            }

            APPLIED.add(v);
            if (!loggedApply) {
                loggedApply = true;
                log("first apply cls=" + cn + " night=" + night + " state=" + state);
            }
        } catch (Throwable t) {
            logRate("apply-err", "apply err " + t);
        }
    }

    private static void restore(View v) {
        try {
            if (!APPLIED.remove(v)) return;
            v.setBackground(null);
            View bgView = (View) getField(v, "bgView");
            View iconFrame = (View) getField(v, "iconFrame");
            View iconView = (View) getField(v, "iconView");
            TextView labelView = (TextView) getField(v, "labelView");
            if (bgView != null) bgView.setAlpha(1f);
            if (iconFrame != null) iconFrame.setBackgroundColor(Color.TRANSPARENT);
            if (iconView != null) iconView.setAlpha(1f);
            if (labelView != null) labelView.setAlpha(1f);
            logRate("restore", "restored cls=" + v.getClass().getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    private static void updateIconColor(View iconView, int color) {
        try {
            String key = iconView.getClass().getName() + "#updateIconColor";
            Method m = METHOD_CACHE.get(key);
            if (m == null) {
                m = iconView.getClass().getMethod("updateIconColor", int.class);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            }
            m.invoke(iconView, color);
        } catch (Throwable ignored) {
        }
    }

    private static Object getField(Object obj, String name) {
        try {
            if (obj == null) return null;
            Field f = findField(obj.getClass(), name);
            if (f == null) return null;
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        String key = cls.getName() + "#" + name;
        Field f = FIELD_CACHE.get(key);
        if (f != null) return f;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field x = c.getDeclaredField(name);
                if (!x.isAccessible()) x.setAccessible(true);
                FIELD_CACHE.put(key, x);
                return x;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method declaredMethod(Class<?> cls, String name, int... paramCount) {
        int count = paramCount.length == 0 ? 0 : paramCount[0];
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == count) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static float dp(View v, float dp) {
        try {
            return dp * v.getResources().getDisplayMetrics().density;
        } catch (Throwable t) {
            return dp;
        }
    }

    private static void log(String msg) {
        try {
            Log.i(TAG, "ccglass " + msg);
        } catch (Throwable ignored) {
        }
        try {
            IslandGlass.always("ccglass " + msg);
        } catch (Throwable ignored) {
        }
    }

    private static void logRate(String key, String msg) {
        try {
            long now = SystemClock.uptimeMillis();
            Long at = LOG_AT.get(key);
            if (at != null && now - at < 8000L) return;
            LOG_AT.put(key, now);
            log(msg);
        } catch (Throwable ignored) {
        }
    }
}
