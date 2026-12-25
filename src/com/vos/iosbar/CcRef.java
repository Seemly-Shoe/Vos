package com.vos.iosbar;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 直接接入参考 APK「优化状态栏」的控制中心类（{@code com.doubao.hidecelltype.*}）。
 *
 * <p>这些类在最终 APK 的 classes2.dex 里、由模块自己的 ClassLoader 加载，不在编译期 classpath，
 * 所以本类全部走反射，不能 import。反射目标缺失（classes2 未注入 / 版本不同）时只记日志，不影响
 * 现有状态栏/原子岛/歌词/通知等功能。</p>
 *
 * <p>安装（{@link #install}）：按参考 ApiEntry 的顺序调用
 * {@code HideQsButtons.install(XposedInterface, ClassLoader, String)} →
 * {@code PluginBar.setApi(XposedInterface)} →（pkg=com.vivo.systemuiplugin 时）
 * {@code PluginBar.install(XposedInterface, ClassLoader)}。</p>
 *
 * <p>驱动：参考的 {@code HideQsButtons.scanRoot(View)} 原本只被它自己的 LeftIcons 状态栏 hook 调用；
 * 我们没装它的状态栏 hook，所以自己驱动（否则 QsToolbar 不会建 bar/面板）：
 * ① hook {@code VivoSuperQSContainer#onAttachedToWindow}：proceed 后取 root，反射调 scanRoot，
 *    并在 0/150/450ms 重试（root 尚未就绪时安全）；② hook
 *    {@code QSCenterWindowView#dispatchTouchEvent} 与
 *    {@code NotificationShadeWindowView#dispatchTouchEvent}：先按 root 200ms 节流调 scanRoot，再 proceed
 *    （不改返回值）。只 hook 这三个点，不碰 View/ViewGroup 热路径；参考类自己的 hook 由它自己装。</p>
 *
 * <p>音乐小组件：{@link #installMusicWidget} 转发 {@code WidgetAniFix.install}（在
 * com.vivo.musicwidgetmix 进程由 ModuleEntry 的 onModuleLoaded/onPackageLoaded 两处调用，参考同款；
 * 参考实现内部有 hooked 去重，可重复调用）。</p>
 */
public final class CcRef {
    private static final String TAG = "iOSBar";
    private static final String PREFIX = "com.doubao.hidecelltype.";
    private static final String PKG_SYSUI = "com.android.systemui";
    private static final String PKG_PLUGIN = "com.vivo.systemuiplugin";
    private static final String PKG_WIDGET = "com.vivo.musicwidgetmix";

    private static final String CLS_HIDE_QS = PREFIX + "HideQsButtons";
    private static final String CLS_PLUGIN_BAR = PREFIX + "PluginBar";
    private static final String CLS_WIDGET_FIX = PREFIX + "WidgetAniFix";

    private static final String CLS_CONTAINER =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.mvvm.VivoSuperQSContainer";
    private static final String CLS_CENTER =
            "com.vivo.systemuiplugin.systemui.vivoqscenter.QSCenterWindowView";
    private static final String CLS_SHADE = "com.android.systemui.shade.NotificationShadeWindowView";

    /** 参考 LeftIcons 驱动 scanRoot 的节流是 200ms；触摸路径按 root 同样节流。 */
    private static final long TOUCH_SCAN_GAP_MS = 200L;
    /** onAttachedToWindow 之后重试 scanRoot 的延迟（root/QS 子 View 可能稍后才就绪）。 */
    private static final long[] ATTACH_RETRY_MS = { 0L, 150L, 450L };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // 每个驱动 hook 只装一次（同进程里 systemui/plugin 两个包回调可能都来，各自 ClassLoader 都试）
    private static volatile boolean hookedContainerAtt;
    private static volatile boolean hookedStatusLayout;
    private static volatile boolean crashLoggerHooked;

    // 反射类缓存（只缓存成功结果）
    private static volatile Class<?> cHq;
    private static volatile Class<?> cPb;
    private static volatile Class<?> cWaf;
    private static volatile Method mScanRoot;

    private static final WeakHashMap<View, Long> LAST_SCAN = new WeakHashMap<>();

    private static volatile long scanCalls;
    private static volatile long lastLogAt;
    private static volatile String lastLogKey = "";
    private static volatile boolean loggedFirstScan;

    private CcRef() {}

    // ------------------------------------------------------------------ logging

    private static synchronized void log(String s) {
        lastLogKey = "";
        lastLogAt = SystemClock.uptimeMillis();
        try {
            Log.i(TAG, "cc " + s);
        } catch (Throwable ignored) {
        }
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
        try {
            Log.i(TAG, "cc " + s);
        } catch (Throwable ignored) {
        }
        try {
            IslandGlass.always("cc " + s);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ public entry: 控制中心

    /**
     * 安装参考控制中心（在 systemui / vivo.systemuiplugin 两个包都调用；内部幂等、全 try/catch）。
     * 同时装我们自己的 3 个驱动 hook（onAttachedToWindow + 两处 dispatchTouchEvent）。
     */
    public static void install(XposedModule module, ClassLoader hostCl, String pkg) {
        if (module == null || pkg == null) return;
        if (!PKG_SYSUI.equals(pkg) && !PKG_PLUGIN.equals(pkg)) return;

        StringBuilder sb = new StringBuilder("install pkg=").append(pkg)
                .append(" cl=").append(hostCl == null ? "null" : hostCl.getClass().getSimpleName());
        // 开始日志先写（若参考 install 在进程里把宿主带崩，日志能看出是走到哪一步；每进程只写一次）
        logThrottled("begin", "install begin pkg=" + pkg + " proc=" + android.app.Application.getProcessName(), 30000L);

        // 1) HideQsButtons.install(XposedInterface, ClassLoader, String)
        try {
            Class<?> hq = load(CLS_HIDE_QS, hostCl);
            if (hq == null) {
                sb.append(" HideQsButtons=missing");
                logThrottled("hqmiss", "HideQsButtons missing (classes2 not injected? pkg=" + pkg + ")", 10000L);
            } else {
                // 提前缓存类/scanRoot 方法：即使 install 失败，驱动也还能用；也兼容只有 hostCl 能看到的情况
                if (cHq == null) cHq = hq;
                try {
                    Method sr = findMethod(hq, "scanRoot", View.class);
                    if (sr != null) {
                        sr.setAccessible(true);
                        if (mScanRoot == null) mScanRoot = sr;
                    }
                } catch (Throwable ignored) {
                }
                Method m = findMethod(hq, "install",
                        XposedInterface.class, ClassLoader.class, String.class);
                if (m == null) {
                    sb.append(" HideQsButtons.install=noMethod");
                } else {
                    m.setAccessible(true);
                    m.invoke(null, module, hostCl, pkg);
                    sb.append(" HideQsButtons.install=ok");
                }
            }
        } catch (Throwable t) {
            sb.append(" HideQsButtons.install=!").append(shortEx(t));
        }

        // 2) PluginBar.setApi(XposedInterface)
        try {
            Class<?> pb = load(CLS_PLUGIN_BAR, hostCl);
            if (pb == null) {
                sb.append(" PluginBar=missing");
            } else {
                Method setApi = findMethod(pb, "setApi", XposedInterface.class);
                if (setApi != null) {
                    setApi.setAccessible(true);
                    setApi.invoke(null, module);
                    sb.append(" PluginBar.setApi=ok");
                } else {
                    sb.append(" PluginBar.setApi=noMethod");
                }
                // 3) 仅 com.vivo.systemuiplugin 包：PluginBar.install(XposedInterface, ClassLoader)
                if (PKG_PLUGIN.equals(pkg)) {
                    Method inst = findMethod(pb, "install",
                            XposedInterface.class, ClassLoader.class);
                    if (inst != null) {
                        inst.setAccessible(true);
                        inst.invoke(null, module, hostCl);
                        sb.append(" PluginBar.install=ok");
                    } else {
                        sb.append(" PluginBar.install=noMethod");
                    }
                }
            }
        } catch (Throwable t) {
            sb.append(" PluginBar=!").append(shortEx(t));
        }

        // 4) 驱动 hook：只在 QS 容器附着 / 状态图标容器布局时触发 scanRoot（与参考 LeftIcons 的触发一致），
        //    不再在每次触摸 dispatch 时扫描（原触摸驱动容易在复杂手势下反复重入）。
        hookContainerAttached(module, hostCl, sb);
        hookStatusIconLayout(module, hostCl, sb);
        // 5) v4.36：原生 SuperQS 磁贴玻璃卡片（只在 plugin 进程；基类 os7.VivoBaseQSTileViewImpl 在 plugin CL）。
        if (PKG_PLUGIN.equals(pkg)) {
            try {
                sb.append(" glass=").append(CcNativeGlass.install(module, hostCl));
            } catch (Throwable t) {
                sb.append(" glass=!").append(shortEx(t));
            }
        }

        log(sb.toString());
    }

    // ------------------------------------------------------------------ public entry: 音乐小组件

    /**
     * 转发参考的 WidgetAniFix.install(XposedInterface, ClassLoader, String)。
     * 仅 pkg == com.vivo.musicwidgetmix；参考类内部有 hooked 去重，可重复调用。
     */
    public static void installMusicWidget(XposedModule module, ClassLoader hostCl, String pkg) {
        if (module == null || hostCl == null || pkg == null) return;
        if (!PKG_WIDGET.equals(pkg)) return;
        try {
            Class<?> w = load(CLS_WIDGET_FIX, hostCl);
            if (w == null) {
                logThrottled("wafmiss", "WidgetAniFix missing pkg=" + pkg, 10000L);
                return;
            }
            Method m = findMethod(w, "install",
                    XposedInterface.class, ClassLoader.class, String.class);
            if (m == null) {
                logThrottled("wafnom", "WidgetAniFix.install not found", 10000L);
                return;
            }
            m.setAccessible(true);
            m.invoke(null, module, hostCl, pkg);
            logThrottled("wafok", "musicwidget install ok cl="
                    + hostCl.getClass().getSimpleName(), 1500L);
        } catch (Throwable t) {
            logThrottled("waffail", "musicwidget install fail " + shortEx(t), 3000L);
        }
    }

    // ------------------------------------------------------------------ driving hooks

    private static void hookContainerAttached(XposedModule module, ClassLoader hostCl, StringBuilder sb) {
        if (hookedContainerAtt) {
            sb.append(" drive.att=cached");
            return;
        }
        try {
            Class<?> c = load(CLS_CONTAINER, hostCl);
            if (c == null) {
                sb.append(" drive.att=-");
                return;
            }
            // 只接受目标类自己声明的方法：避免 superclass 回退到 View/ViewGroup 热路径
            Method att = declaredMethod(c, "onAttachedToWindow");
            if (att == null) {
                sb.append(" drive.att=0");
                return;
            }
            module.hook(att).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) scheduleScan((View) self);
                } catch (Throwable ignored) {
                }
                return r;
            });
            hookedContainerAtt = true;
            sb.append(" drive.att=1");
        } catch (Throwable t) {
            sb.append(" drive.att=!").append(shortEx(t));
        }
    }

    /**
     * 参考的扫描触发：它在 StatusIconContainer#onLayout 后调 Core.afterContainerLayout → LeftIcons →
     * HideQsButtons.scanRoot。我们照这个时机触发（after proceed，200ms 节流），不拦截触摸、不改返回值。
     */
    private static void hookStatusIconLayout(XposedModule module, ClassLoader hostCl, StringBuilder sb) {
        if (hookedStatusLayout) {
            sb.append(" drive.layout=cached");
            return;
        }
        try {
            Class<?> c = load("com.android.systemui.statusbar.phone.StatusIconContainer", hostCl);
            if (c == null) {
                sb.append(" drive.layout=-");
                return;
            }
            Method ol = declaredMethod(c, "onLayout",
                    boolean.class, int.class, int.class, int.class, int.class);
            if (ol == null) {
                sb.append(" drive.layout=0");
                return;
            }
            module.hook(ol).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self instanceof View) {
                        View root = ((View) self).getRootView();
                        if (root != null) scanThrottled(root);
                    }
                } catch (Throwable ignored) {
                }
                return r;
            });
            hookedStatusLayout = true;
            sb.append(" drive.layout=1");
        } catch (Throwable t) {
            sb.append(" drive.layout=!").append(shortEx(t));
        }
    }

    /**
     * 给当前进程挂一个未捕获异常记录器：Java 崩溃栈写进 island-diag.log 的 `!!CRASH ...` 行，
     * 然后再交给原来的 handler（进程照常退出）。用来定位「没有日志」的 SystemUI/插件崩溃。
     */
    public static void installCrashLogger(String proc) {
        if (crashLoggerHooked) return;
        crashLoggerHooked = true;
        try {
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            final String p = proc == null ? "?" : proc;
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                try {
                    String st = Log.getStackTraceString(e);
                    if (st.length() > 8000) st = st.substring(0, 8000) + "\n...(truncated)";
                    IslandGlass.always("!!CRASH proc=" + p + " thread=" + (t == null ? "?" : t.getName())
                            + "\n" + st);
                } catch (Throwable ignored) {
                }
                if (prev != null) {
                    try {
                        prev.uncaughtException(t, e);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    android.os.Process.killProcess(android.os.Process.myPid());
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** onAttachedToWindow 之后：立即扫一次，并在 0/150/450ms 重试（root 可能还没挂好）。 */
    private static void scheduleScan(View container) {
        if (container == null) return;
        try {
            scanFrom(container, true);
        } catch (Throwable ignored) {
        }
        final WeakReference<View> ref = new WeakReference<>(container);
        for (long delay : ATTACH_RETRY_MS) {
            try {
                MAIN.postDelayed(() -> {
                    try {
                        View c = ref.get();
                        if (c != null) scanFrom(c, false);
                    } catch (Throwable ignored) {
                    }
                }, Math.max(0L, delay));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 从容器/视图上取当前 root 再 scanRoot；immediate=true 时不看 200ms 节流。 */
    private static void scanFrom(View v, boolean immediate) {
        if (v == null) return;
        View root = null;
        try {
            root = v.getRootView();
        } catch (Throwable ignored) {
        }
        if (root == null) root = v;
        if (immediate) scanNow(root);
        else scanThrottled(root);
    }

    private static void scanThrottled(View root) {
        if (root == null) return;
        boolean go;
        long now = SystemClock.uptimeMillis();
        try {
            synchronized (LAST_SCAN) {
                Long last = LAST_SCAN.get(root);
                if (last != null && now - last < TOUCH_SCAN_GAP_MS) {
                    go = false;
                } else {
                    LAST_SCAN.put(root, now);
                    if (LAST_SCAN.size() > 64) LAST_SCAN.clear();
                    go = true;
                }
            }
        } catch (Throwable t) {
            go = true;
        }
        if (go) scanNow(root);
    }

    /** 反射调参考的 {@code HideQsButtons.scanRoot(android.view.View)}。永不抛异常。 */
    private static void scanNow(View root) {
        if (root == null) return;
        try {
            Method m = scanRootMethod(null);
            if (m == null) {
                logThrottled("noscan", "HideQsButtons.scanRoot unavailable (classes2 not injected?)", 10000L);
                return;
            }
            m.invoke(null, root);
            long n = ++scanCalls;
            if (!loggedFirstScan) {
                loggedFirstScan = true;
                log("scanRoot first root=" + root.getClass().getSimpleName());
            } else if (n % 40L == 0L) {
                log("scanRoot x" + n);
            }
        } catch (Throwable t) {
            logThrottled("scanfail", "scanRoot fail " + shortEx(t), 5000L);
        }
    }

    private static Method scanRootMethod(ClassLoader hostCl) {
        Method m = mScanRoot;
        if (m != null) return m;
        Class<?> hq = cHq;
        if (hq == null) {
            hq = load(CLS_HIDE_QS, hostCl);
            if (hq != null) cHq = hq;
        }
        if (hq == null) return null;
        m = findMethod(hq, "scanRoot", View.class);
        if (m != null) {
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
            }
            mScanRoot = m;
        }
        return m;
    }

    // ------------------------------------------------------------------ reflection helpers

    /**
     * 按顺序尝试：模块 ClassLoader（classes2.dex 跟着模块 APK，同一 PathClassLoader）、hostCl、
     * system ClassLoader、线程 context ClassLoader、Application ClassLoader。
     */
    private static Class<?> load(String name, ClassLoader hostCl) {
        Class<?> c = null;
        ClassLoader ccCl = null;
        try {
            ccCl = CcRef.class.getClassLoader();
        } catch (Throwable ignored) {
        }
        if (ccCl != null) {
            try {
                c = Class.forName(name, false, ccCl);
            } catch (Throwable ignored) {
            }
        }
        if (c != null) return c;
        if (hostCl != null && hostCl != ccCl) {
            try {
                c = Class.forName(name, false, hostCl);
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
            if (tc != null && tc != hostCl && tc != ccCl) c = Class.forName(name, false, tc);
        } catch (Throwable ignored) {
        }
        if (c != null) return c;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                ClassLoader ac = ((Context) app).getClassLoader();
                if (ac != null && ac != hostCl && ac != ccCl) c = Class.forName(name, false, ac);
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    /** 只看 cls 自己声明的方法（不沿 superclass 找），用于驱动 hook 防止误 hook 基类热路径。 */
    private static Method declaredMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) return null;
        try {
            return cls.getDeclaredMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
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

    private static String shortEx(Throwable t) {
        try {
            Throwable c = t;
            if (c instanceof java.lang.reflect.InvocationTargetException && c.getCause() != null) {
                c = c.getCause();
            }
            String s = c.getClass().getSimpleName();
            String msg = c.getMessage();
            if (msg != null && msg.length() > 0) {
                if (msg.length() > 90) msg = msg.substring(0, 90) + "…";
                s += ":" + msg;
            }
            return s;
        } catch (Throwable ignored) {
            return "?";
        }
    }
}
