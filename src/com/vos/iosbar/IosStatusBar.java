package com.vos.iosbar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/** Installs the iOS bar inside PhoneStatusBarView and keeps the native glyphs invisible. */
final class IosStatusBar {
    private static final String TAG = "iOSBar";
    private static final String SYSUI = "com.android.systemui";
    private static final String PSBV = "com.android.systemui.statusbar.phone.PhoneStatusBarView";
    private static final String CLOCK = "com.android.systemui.statusbar.policy.Clock";
    private static final String BATTERY = "com.vivo.systemui.battery.VivoBatteryMeterView";

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean enabled = true;
    /** 最近一次 reload 生效的配置签名（enabled/nettype/color/bg/valign/sys_*）。 */
    private volatile int appliedSig;
    private volatile boolean appliedOnce;
    /** 合并订阅/兜底触发的 reload，避免一次刷新变更多个 key 时连发多次。 */
    private final java.util.concurrent.atomic.AtomicBoolean reloadQueued =
            new java.util.concurrent.atomic.AtomicBoolean();

    private View psbv;
    private IosBarView bar;
    private View sysIcons, statusIcons, battery, clock, notifArea, notifIcons, carrier;
    private String[] styledDescriptions = new String[0];
    private View islandView;
    private IosBarView kgBar;
    private volatile long kgDrawnAt;
    private View kgIcons, kgBattery, kgCarrier;
    private boolean kgCarrierStyled;
    private ViewGroup kgFrame;
    private final java.util.IdentityHashMap<View, Float> kgNativeAlpha = new java.util.IdentityHashMap<>();
    private volatile boolean expansionRegistered;
    private static volatile float sFraction;
    private long lastShadeSweep;
    private volatile View ncClock;
    private static final java.util.ArrayList<View> NC_CLOCKS = new java.util.ArrayList<>();

    static float shadeFraction() { return sFraction; }
    static volatile String debug = "";

    // ---- 供 QShadeBar（控制中心顶部 overlay）读取主状态栏信息 ----
    static IosStatusBar current() { return CURRENT; }

    Context shadeContext() {
        if (psbv != null) return psbv.getContext();
        if (bar != null) return bar.getContext();
        return null;
    }

    View batteryForTint() { return battery; }

    IosBarView mainBarForTint() { return bar; }

    int mainBarHeight() { return bar != null ? bar.getHeight() : 0; }

    View psbvRootForShade() { return psbv != null ? psbv.getRootView() : null; }

    /** 只读 helper：给蓝牙原生电量探测（BtNativeProbe）遍历原生状态栏/图标子树。 */
    View[] btProbeRoots() {
        return new View[]{statusIcons, sysIcons, notifIcons, notifArea, clock, battery};
    }

    private long goneSince;

    /** 只回答一个问题：某一刻我们的状态栏是不是真的停止绘制了（每 200ms 查一次）。 */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            try {
                View host = psbv;
                long now = android.os.SystemClock.uptimeMillis();
                long last = IosBarView.lastDrawAt;
                long gap = now - last;
                if (gap > 250 && goneSince == 0) {
                    goneSince = last;
                    IslandGlass.always("sbgone gap=" + gap
                            + " host a=" + (host == null ? -1 : host.getAlpha())
                            + " host vis=" + (host == null ? -1 : host.getVisibility())
                            + " host wv=" + (host == null ? -1 : host.getWindowVisibility())
                            + " bar vis=" + (bar == null ? -1 : bar.getVisibility())
                            + " bar a=" + (bar == null ? -1 : bar.getAlpha()));
                } else if (gap <= 250 && goneSince != 0) {
                    IslandGlass.always("sbback after=" + (now - goneSince - gap));
                    goneSince = 0;
                }
            } catch (Throwable ignored) {
            }
            main.postDelayed(this, 200);
        }
    };

    private final Runnable maintain = new Runnable() {
        @Override public void run() {
            // 兜底：即使框架不回调远程偏好 listener，也每秒读一次配置签名；有变化就整套 reload。
            try {
                liveApply();
            } catch (Throwable t) {
                Log.w(TAG, "live apply failed", t);
            }
            boolean on = screenOn();
            // 连续两次读到熄屏才认，避免状态栏动画期间一次抖动把整条栏藏掉
            offStreak = on ? 0 : offStreak + 1;
            boolean offHard = offStreak >= 2;
            screenOffHard = offHard;
            if (enabled) {
                // 原生图标一直保持隐藏：AOD 期间也隐藏，唤醒瞬间就不会闪出系统时钟
                applyHide();
                trackHost();
                if (!offHard) {
                    debug = "";
                    syncTintFromBattery();
                    syncLayout();
                    maybeDump();
                }
            } else {
                // 关掉状态栏功能时把系统原来的时钟/图标还原
                restoreNative();
            }
        syncNormalBarVisibility();
        main.postDelayed(this, 1000);
        }
    };

    /** 锁屏时普通状态栏让位给 kgBar；解锁后尽快显示（visTick 每 150ms 检查一次）。 */
    private void syncNormalBarVisibility() {
        IosBarView b = bar;
        if (b == null) return;
        int want = enabled && !screenOffHard && !isKeyguardShowing() ? View.VISIBLE : View.GONE;
        if (b.getVisibility() != want) {
            b.setVisibility(want);
            IslandGlass.always("sbar vis=" + (want == View.VISIBLE ? "V" : "G")
                    + " streak=" + offStreak + " d=" + lastDState
                    + " inter=" + lastInteractive + " kg=" + isKeyguardShowing()
                    + " en=" + enabled);
        }
    }

    private final Runnable visTick = new Runnable() {
        @Override public void run() {
            syncNormalBarVisibility();
            main.postDelayed(this, 150);
        }
    };

    private static volatile IosStatusBar CURRENT;

    IosStatusBar(XposedModule module) {
        CURRENT = this;
        this.module = module;
    }

    void install(ClassLoader cl) throws Throwable {
        Method finish = cl.loadClass(PSBV).getDeclaredMethod("onFinishInflate");
        module.hook(finish).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            try {
                attach((View) chain.getThisObject());
            } catch (Throwable t) {
                Log.w(TAG, "attach failed", t);
            }
            return result;
        });

        // The system computes light/dark bar appearance. Hook every likely
        // dispatcher so our bar follows it even if the battery callback is late.
        hookDark(cl, PSBV);
        hookDark(cl, "com.android.systemui.statusbar.phone.LightBarController");
        hookDark(cl, "com.android.systemui.statusbar.phone.StatusBar");

        try {
            Method onDraw = cl.loadClass(BATTERY).getDeclaredMethod("onDraw", Canvas.class);
            module.hook(onDraw).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled && battery != null && chain.getThisObject() == battery) {
                    return null;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "battery onDraw hook unavailable", t);
        }

        try {
            Method setAlpha = cl.loadClass(BATTERY).getDeclaredMethod("setAlpha", float.class);
            module.hook(setAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled && battery != null && chain.getThisObject() == battery) {
                    return chain.proceed(new Object[]{0f});
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
        }

        try {
            Method setVis = cl.loadClass(BATTERY).getDeclaredMethod("setVisibility", int.class);
            module.hook(setVis).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled && battery != null && chain.getThisObject() == battery) {
                    return chain.proceed(new Object[]{View.INVISIBLE});
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "battery visibility hook unavailable", t);
        }

        try {
            Class<?> ck = cl.loadClass(CLOCK);
            Method setVis = ck.getDeclaredMethod("setVisibility", int.class);
            module.hook(setVis).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled) return chain.proceed(new Object[]{View.GONE});
                return chain.proceed();
            });
            try {
                Method setAlpha = ck.getDeclaredMethod("setAlpha", float.class);
                module.hook(setAlpha).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (enabled) return chain.proceed(new Object[]{0f});
                    return chain.proceed();
                });
            } catch (Throwable ignored) {
            }

        } catch (Throwable t) {
            Log.w(TAG, "clock hook unavailable", t);
        }

        try {
            Method dark = cl.loadClass(BATTERY).getDeclaredMethod(
                    "onDarkChanged", ArrayList.class, float.class, int.class);
            module.hook(dark).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    IosBarView b = bar;
                    if (b != null && (battery == null || chain.getThisObject() == battery)) {
                        b.setTint((Integer) chain.getArg(2), (Float) chain.getArg(1));
                    }
                } catch (Throwable ignored) {
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "battery tint hook unavailable", t);
        }

        hookAddView(cl);
        hookCapsuleClass(cl);
        hookIslandCallbacks(cl);
        hookKeyguard(cl);
        hookShadeExpansion(cl);
        hookClockDraw(cl);
        hookClockTransition(cl);
        try {
            QShadeBar.install(module, cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade bar install failed", t);
        }
        // 远程偏好变化（Conf.refresh 做 diff 后通知）：只对影响缓存字段的 key 触发即时重载。
        Conf.subscribe(key -> {
            if (isLiveKey(key)) scheduleLiveApply();
        });
        Log.i(TAG, "hooks installed");
    }

    /** Tracks the notification-shade pull progress so the clock can hand over. */
    private void hookShadeExpansion(ClassLoader cl) {
        try {
            Class<?> mgr = cl.loadClass("com.android.systemui.shade.ShadeExpansionStateManager");
            Class<?> lis = cl.loadClass("com.android.systemui.shade.ShadeExpansionListener");
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    lis.getClassLoader(), new Class<?>[]{lis}, (p, m, a) -> {
                        IosBarView.noteShadeActivity();
                        // 展开动画、收起、被划掉都带 getFraction()，一律取一次，
                        // 免得收起回调漏掉时 fraction 卡在 1.0 把时钟按没。
                        if (a != null && a.length > 0) {
                            try {
                                Object f = a[0].getClass().getMethod("getFraction").invoke(a[0]);
                                if (f instanceof Float) {
                                    float nf = (Float) f;
                                    if (Math.abs(nf - sFraction) > 0.01f) {
                                        sFraction = nf;
                                        IslandGlass.always("sbf f=" + nf);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        return null;
                    });
            for (Method m : mgr.getDeclaredMethods()) {
                if (!m.getName().equals("addExpansionListener")) continue;
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    synchronized (IosStatusBar.this) {
                        if (!expansionRegistered) {
                            expansionRegistered = true;
                            try {
                                chain.getThisObject().getClass()
                                        .getMethod("addExpansionListener", lis)
                                        .invoke(chain.getThisObject(), proxy);
                                Log.i(TAG, "shade expansion listener registered");
                            } catch (Throwable t) {
                                expansionRegistered = false;
                                Log.w(TAG, "shade listener register failed", t);
                            }
                        }
                    }
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "shade expansion hook unavailable", t);
        }
    }


    private static volatile boolean shadeOpen;





    private static long lastSkipLog;


    private long lastBeat;




    /**
     * vivo keeps re-showing its clock during the shade animation, so hiding it
     * is a losing race. TextView.onDraw is the one place every clock must go
     * through; skip the ones that are the system status-bar clock.
     */
    private void hookClockDraw(ClassLoader cl) {
        try {
            Method m = cl.loadClass("android.widget.TextView")
                    .getDeclaredMethod("onDraw", Canvas.class);
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled) {
                    Object o = chain.getThisObject();
                    if (o instanceof View && isClockView((View) o)) return null;
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            Log.w(TAG, "clock text guard unavailable", t);
        }
        // vivo's clock may be a custom container that paints its own text, so
        // suppress the whole subtree of the native clock view.
        try {
            Method d = cl.loadClass("android.view.View").getDeclaredMethod("draw", Canvas.class);
            module.hook(d).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled) {
                    Object o = chain.getThisObject();
                    if (o instanceof View && isClockViewOrChild((View) o)) return null;
                }
                return chain.proceed();
            });
            Log.i(TAG, "View.draw clock guard installed");
        } catch (Throwable t) {
            Log.w(TAG, "clock draw guard unavailable", t);
        }
    }

    private static boolean isClockViewOrChild(View v) {
        View c = CURRENT.clock;
        if (c == null) return false;
        View cur = v;
        for (int i = 0; i < 4 && cur != null; i++) {
            if (cur == c) return true;
            Object p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return false;
    }

    private static boolean isClockView(View v) {
        // Only the real status-bar clock instance: vivo clones it for the
        // fly-in animation, and that clone must stay drawable.
        return v == CURRENT.clock;
    }

    /** System status-bar clock: package 0x7f, id name "clock". */
    /**
     * vivo animates a "fake clock" from the status-bar clock position into the
     * notification-centre header; that fake clock is the one that flashes at the
     * native position. FucSuperX turns this off by hooking the transition
     * controller, and the header then simply fades in where it belongs.
     */
    private void hookClockTransition(ClassLoader cl) {
        try {
            Class<?> ctl = Class.forName(
                    "com.vivo.systemui.animation.header.VivoQsHeaderTransitionAnimationController",
                    false, cl);
            for (Method m : ctl.getDeclaredMethods()) {
                if (!m.getName().equals("enableAnimation")) continue;
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    // vivo's "fake clock" flies in from the native clock position;
                    // turn it off so the header clock just fades in where it is.
                    if (enabled) return false;
                    return chain.proceed();
                });
                transitionHooked = true;
                Log.i(TAG, "native clock fly animation disabled");
            }
        } catch (Throwable t) {
            Log.w(TAG, "clock transition controller unavailable", t);
        }
        try {
            Class<?> header = cl.loadClass(
                    "com.vivo.systemuiplugin.systemui.statusbar.header.VivoQSHeader");
            Method shortAnim = header.getDeclaredMethod("runShortAnimation");
            module.hook(shortAnim).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (enabled) return true;
                return chain.proceed();
            });
            transitionHooked = true;
            Log.i(TAG, "header short animation forced");
        } catch (Throwable t) {
            Log.w(TAG, "header short animation hook unavailable", t);
        }
    }

    private void hookKeyguard(ClassLoader cl) {
        String[] classes = {
                "com.android.systemui.statusbar.phone.KeyguardStatusBarView",
                "com.vivo.systemui.statusbar.phone.VivoKeyguardStatusBarView"
        };
        for (String cn : classes) {
            try {
                Class<?> kc = cl.loadClass(cn);
                Method fin = kc.getDeclaredMethod("onFinishInflate");
                module.hook(fin).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try { attachKeyguard((View) chain.getThisObject()); }
                    catch (Throwable t) { Log.w(TAG, "keyguard attach failed", t); }
                    return r;
                });
                try {
                    Method dark = kc.getDeclaredMethod("onDarkChanged",
                            ArrayList.class, float.class, int.class);
                    module.hook(dark).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            IosBarView b = kgBar;
                            if (b != null) b.setTint((Integer) chain.getArg(2), (Float) chain.getArg(1));
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
                } catch (Throwable ignored) {
                }
                try {
                    Method dk = kc.getDeclaredMethod("setDarkOnKeyguard", int.class, boolean.class);
                    module.hook(dk).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object r = chain.proceed();
                        try {
                            IosBarView b = kgBar;
                            if (b != null) {
                                b.setTint((Integer) chain.getArg(0),
                                        ((Boolean) chain.getArg(1)) ? 1f : 0f);
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
                } catch (Throwable ignored) {
                }
                Log.i(TAG, "keyguard hooked: " + cn);
            } catch (Throwable t) {
                Log.w(TAG, "keyguard class unavailable: " + cn, t);
            }
        }
    }

    private void attachKeyguard(View view) {
        if (!(view instanceof ViewGroup)) return;
        ViewGroup frame = (ViewGroup) view;
        View existing = frame.findViewWithTag("iosbar_keyguard");
        if (existing instanceof IosBarView) {
            kgBar = (IosBarView) existing;
            reload();
            return;
        }
        Resources res = view.getResources();
        try {
            Method end = view.getClass().getMethod("getStatusBarEndSide");
            Object r = end.invoke(view);
            if (r instanceof View) kgIcons = (View) r;
        } catch (Throwable ignored) {
        }
        if (kgIcons == null) kgIcons = find(view, res, "statusIcons");
        kgBattery = find(view, res, "battery");
        kgCarrier = null;
        try {
            java.lang.reflect.Field f = null;
            Class<?> c = view.getClass();
            while (c != null && f == null) {
                try { f = c.getDeclaredField("mUeLogoCarrierContainer"); }
                catch (Throwable ignored) { c = c.getSuperclass(); }
            }
            if (f != null) {
                f.setAccessible(true);
                Object o = f.get(view);
                if (o instanceof View) kgCarrier = (View) o;
            }
        } catch (Throwable ignored) {
        }
        kgBar = new IosBarView(view.getContext());
        kgBar.setTag("iosbar_keyguard");
        kgBar.setRightOnly(true);
        kgBar.setKeyguard(true);
        kgBar.onDrawn = () -> {
            kgDrawnAt = android.os.SystemClock.uptimeMillis();
            IosBarView normal = bar;
            if (enabled && normal != null && normal.getVisibility() == View.VISIBLE) {
                normal.setVisibility(View.GONE);
            }
        };
        kgBar.setTintSource(b -> {
            try {
                if (kgBattery != null) {
                    Integer tint = readInt(kgBattery, "mIconTint");
                    Float dark = readFloat(kgBattery, "mDarkIntensity");
                    if (tint != null && tint != 0) {
                        b.setTint(tint, dark != null ? dark : 0f);
                        return;
                    }
                }
                View bv = battery;
                if (bv != null) {
                    Integer tint = readInt(bv, "mIconTint");
                    Float dark = readFloat(bv, "mDarkIntensity");
                    if (tint != null && tint != 0) b.setTint(tint, dark != null ? dark : 0f);
                }
            } catch (Throwable ignored) {
            }
        });
        if (kgCarrier != null) {
            kgCarrier.getViewTreeObserver().addOnPreDrawListener(() -> {
                IosBarView b = kgBar;
                if (b != null && enabled) styleKeyguardCarrier(b);
                return true;
            });
        }
        kgFrame = frame;
        // Keyguard: our bar owns both sides (dual-SIM carrier on the left, Vos icons on the
        // right). Keep every original child in place but transparent, re-applying before each
        // frame because SystemUI animates its own keyguard clock/carrier visibility.
        frame.getViewTreeObserver().addOnPreDrawListener(() -> {
            IosBarView b = kgBar;
            if (enabled && !screenOffHard && b != null && b.getVisibility() == View.VISIBLE) {
                hideKeyguardNative(b);
            }
            return true;
        });
        frame.addView(kgBar, 0);
        ViewGroup.LayoutParams lp = kgBar.getLayoutParams();
        if (lp == null) {
            lp = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            kgBar.setLayoutParams(lp);
        } else {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            kgBar.setLayoutParams(lp);
        }
        main.removeCallbacks(kgMaintain);
        main.post(kgMaintain);
        Log.i(TAG, "keyguard bar attached, icons=" + (kgIcons != null)
                + " battery=" + (kgBattery != null));
    }

    private static View findCarrier(View root) {
        if (root == null) return null;
        if (root.getClass().getName().toLowerCase().contains("carriertext")) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findCarrier(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private boolean isKeyguardShowing() {
        try {
            // Use the actual KeyguardStatusBarView that we hooked instead of KeyguardManager.
            // On this OriginOS build both isKeyguardShowingAndNotOccluded() and
            // isKeyguardLocked() can report false while the custom keyguard is still drawn.
            // That made maintain() set the normal bar VISIBLE once per second while the
            // keyguard pre-draw callback immediately hid it again (visible flashing).
            // The keyguard bar invalidates and actually draws once per second only while
            // KeyguardStatusBarView is visible. On the desktop it is not drawn at all, so a
            // freshness timestamp is stable there (no periodic VISIBLE/GONE toggling).
            // 解锁后 KeyguardStatusBarView 立刻不再显示：用 isShown 立即判为“不在锁屏”，
            // 不再等 2.5 秒新鲜期（以前解锁进桌面后状态栏要等 2 秒多才出来）。
            if (kgFrame == null || !kgFrame.isShown()) return false;
            return android.os.SystemClock.uptimeMillis() - kgDrawnAt < 2500L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void hideKeyguardNative(IosBarView b) {
        if (kgFrame == null) return;
        for (int i = 0; i < kgFrame.getChildCount(); i++) {
            View c = kgFrame.getChildAt(i);
            if (c == b) continue;
            if (!kgNativeAlpha.containsKey(c)) kgNativeAlpha.put(c, c.getAlpha());
            if (c.getAlpha() != 0f) c.setAlpha(0f);
        }
    }

    private void restoreKeyguardNative() {
        for (java.util.Map.Entry<View, Float> e : kgNativeAlpha.entrySet()) {
            View v = e.getKey();
            if (v != null) v.setAlpha(e.getValue() == null ? 1f : e.getValue());
        }
        kgNativeAlpha.clear();
    }

    private final Runnable kgMaintain = new Runnable() {
        @Override public void run() {
            IosBarView b = kgBar;
            if (b != null) {
                b.setVisibility(enabled && !screenOffHard ? View.VISIBLE : View.GONE);
            if (enabled) {
                hideKeyguardNative(b);
                hide(kgIcons);
                    if (kgBattery != null) {
                        kgBattery.setVisibility(View.INVISIBLE);
                        kgBattery.setAlpha(0f);
                    }
                    try {
                        if (kgBattery != null) {
                            Integer tint = readInt(kgBattery, "mIconTint");
                            Float dark = readFloat(kgBattery, "mDarkIntensity");
                            if (tint != null && tint != 0) {
                                b.setTint(tint, dark != null ? dark : 0f);
                            }
                        }
                        if (kgBattery != null && kgBattery.getHeight() > 0) {
                            int[] rb = new int[2], rv = new int[2];
                            b.getLocationOnScreen(rb);
                            kgBattery.getLocationOnScreen(rv);
                            float cy = rv[1] + kgBattery.getHeight() / 2f - rb[1];
                            b.setContentCenterY(cy);
                        }
                        styleKeyguardCarrier(b);
                    } catch (Throwable ignored) {
                    }
            } else {
                restoreKeyguardNative();
                show(kgIcons);
                    if (kgBattery != null) {
                        kgBattery.setAlpha(1f);
                        kgBattery.setVisibility(View.VISIBLE);
                    }
                    if (kgCarrier != null) kgCarrier.setVisibility(View.VISIBLE);
                }
            }
            main.postDelayed(this, 1000);
        }
    };

    private void styleKeyguardCarrier(IosBarView b) {
        View v = kgCarrier;
        if (v == null || b == null) return;
        try {
            android.graphics.Typeface tf = Fonts.semibold(v.getContext());
            float targetSize = 13f * b.getTextU();
            styleCarrierText(v, tf, targetSize, b.getForegroundColor());
            View anchor = findFirstCarrierText(v);
            if (anchor == null) anchor = v;
            int[] rc = new int[2], rb = new int[2];
            anchor.getLocationOnScreen(rc);
            b.getLocationOnScreen(rb);
            float baseX = rc[0] - v.getTranslationX();
            float targetX = rb[0] + b.getLeftTextX();
            float tx = targetX - baseX;
            if (Math.abs(v.getTranslationX() - tx) > 0.5f) v.setTranslationX(tx);
            float baseCy = rc[1] + anchor.getHeight() / 2f - v.getTranslationY();
            float targetCy = rb[1] + b.getContentCenterY();
            float ty = targetCy - baseCy;
            if (Math.abs(v.getTranslationY() - ty) > 0.5f) v.setTranslationY(ty);
        } catch (Throwable ignored) {
        }
    }

    private static void styleCarrierText(View v, android.graphics.Typeface tf,
                                         float size, int color) {
        if (v instanceof android.widget.TextView) {
            android.widget.TextView ct = (android.widget.TextView) v;
            if (ct.getVisibility() != View.VISIBLE) return;
            if (ct.getTypeface() != tf) ct.setTypeface(tf);
            if (Math.abs(ct.getTextSize() - size) > 0.5f) {
                ct.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size);
            }
            if (ct.getLetterSpacing() != 0.01f) ct.setLetterSpacing(0.01f);
            if (ct.getCurrentTextColor() != color) ct.setTextColor(color);
            ct.setShadowLayer(1.6f * size / 13f, 0f, 0.5f * size / 13f, 0x80000000);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                styleCarrierText(g.getChildAt(i), tf, size, color);
            }
        }
    }

    private static View findFirstCarrierText(View v) {
        if (v instanceof android.widget.TextView && v.getVisibility() == View.VISIBLE
                && ((android.widget.TextView) v).getText().length() > 0) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findFirstCarrierText(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private void hookIslandCallbacks(ClassLoader cl) {
        try {
            Class<?> c = cl.loadClass(
                    "com.vivo.systemuiplugin.systemui.islands.IslandServiceProxy$mListener$1");
            hookIslandMethods(c);
            Log.i(TAG, "island listener class loaded");
        } catch (Throwable t) {
            Log.w(TAG, "island listener direct load failed", t);
        }
        try {
            for (String mn : new String[]{"findClass"}) {
                Method fc = ClassLoader.class.getDeclaredMethod(mn, String.class);
                module.hook(fc).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (r instanceof Class) {
                        String n = ((Class<?>) r).getName();
                        if (n.contains("VivoQSHeader")) hookNcHeader((Class<?>) r);
                    }
                    return r;
                });
            }
            Method lc = ClassLoader.class.getDeclaredMethod("loadClass", String.class, boolean.class);
            module.hook(lc).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                String n = String.valueOf(chain.getArg(0));
                if (r instanceof Class && (n.contains("IslandServiceProxy")
                        || n.contains("StatusBarIslandImpl"))) {
                    hookIslandMethods((Class<?>) r);
                }
                if (r instanceof Class && n.contains("VivoQSHeader")) {
                    hookNcHeader((Class<?>) r);
                }
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "classloader hook failed", t);
        }
    }

    /**
     * The notification-centre header is a vivo plugin view; its own clock sits
     * exactly where the status-bar clock used to be, so during a pull it
     * "flashes in" there before sliding to the header position. Hide that child
     * as soon as it is inflated.
     */
    private static volatile int classCount;
    private volatile boolean transitionHooked;

    private void hookNcHeader(Class<?> c) {
        if (c == null) return;
        classCount++;
        try {
            Method fin = c.getDeclaredMethod("onFinishInflate");
            module.hook(fin).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    View header = (View) chain.getThisObject();
                    int id = header.getResources()
                            .getIdentifier("clock", "id", "com.vivo.systemuiplugin");
                    if (id != 0) {
                        View v = header.findViewById(id);
                        if (v != null) {
                            ncClock = v;
                            synchronized (NC_CLOCKS) {
                                if (!NC_CLOCKS.contains(v)) NC_CLOCKS.add(v);
                            }
                            v.setVisibility(View.VISIBLE);
                            v.setAlpha(1f);
                            header.getViewTreeObserver().addOnPreDrawListener(() -> {
                                syncNcClock();
                                return true;
                            });
                            Log.i(TAG, "nc header clock hooked: "
                                    + v.getClass().getSimpleName());
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "nc header clock lookup failed", t);
                }
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "nc header hook failed", t);
        }
    }

    private void hookIslandMethods(Class<?> c) {
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals("notifyIslandTouchableRegion")) {
                    module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                        try {
                            int l = (Integer) chain.getArg(0);
                            int t = (Integer) chain.getArg(1);
                            int r = (Integer) chain.getArg(2);
                            int b = (Integer) chain.getArg(3);
                            IosBarView.setIslandScreenBounds(l, t, r, b);
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
                } else if (m.getName().equals("onIslandWidthChangedListener")) {
                    module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                        try {
                            float w = (Float) chain.getArg(0);
                            float tx = (Float) chain.getArg(1);
                            // 这个回调给的是相对状态栏条中心的坐标；setIslandScreenBounds 要屏幕坐标。
                            // 以前用 bar.getWidth()/2 当屏幕中心，而 bar 本身在屏幕上有左偏移（约 65px），
                            // 存进去的是视图坐标，updateIslandRect 又减一次 rb[0]，禁区整体左移 65px：
                            // 岛右侧 65px 成盲区，信号图标画进去被岛玻璃盖住，只露最右一列。
                            IosBarView b = bar;
                            if (b != null && b.getWidth() > 0) {
                                int[] rb = new int[2];
                                b.getLocationOnScreen(rb);
                                float cx = rb[0] + b.getWidth() / 2f;
                                int l = Math.round(cx + tx - w / 2f);
                                int r = Math.round(cx + tx + w / 2f);
                                IosBarView.setIslandScreenBounds(l, 0, r, 4000);
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    });
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void hookCapsuleClass(ClassLoader cl) {
        String[] names = {
                "com.vivo.systemuiplugin.superx.statusbar.CapsuleFrameLayout",
                "com.vivo.systemuiplugin.superx.statusbar.SuperXCapsuleViewController"
        };
        for (String n : names) {
            try {
                Class<?> c = cl.loadClass(n);
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals("onAttachedToWindow")
                            || m.getName().equals("initSuperXNotificationAreaController")) {
                        module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object r = chain.proceed();
                            Object self = chain.getThisObject();
                            if (self instanceof View) {
                                islandView = (View) self;
                                IosBarView b = bar;
                                if (b != null) b.setIslandView(islandView);
                            }
                            if (r instanceof View) {
                                islandView = (View) r;
                                IosBarView b = bar;
                                if (b != null) b.setIslandView(islandView);
                            }
                            return r;
                        });
                        Log.i(TAG, "capsule hook: " + n + "#" + m.getName());
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void hookAddView(ClassLoader cl) {
        try {
            Class<?> vg = cl.loadClass("android.view.ViewGroup");
            for (Method m : vg.getDeclaredMethods()) {
                if (!"addView".equals(m.getName())) continue;
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length < 1 || !ps[0].equals(View.class)) continue;
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object a = chain.getArg(0);
                    if (a instanceof View) {
                        String cn = a.getClass().getName().toLowerCase();
                        if (cn.contains("capsule") || cn.contains("island")) {
                            islandView = (View) a;
                            IosBarView b = bar;
                            if (b != null) b.setIslandView(islandView);
                            Log.i(TAG, "island view: " + cn);
                        }
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "addView hook failed", t);
        }
    }

    private void hookDark(ClassLoader cl, String className) {
        try {
            Class<?> c = cl.loadClass(className);
            Method m = c.getDeclaredMethod("onDarkChanged",
                    ArrayList.class, float.class, int.class);
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    updateTint((Integer) chain.getArg(2), (Float) chain.getArg(1));
                } catch (Throwable ignored) {
                }
                return result;
            });
            Log.i(TAG, "dark hook: " + className);
        } catch (Throwable t) {
            Log.i(TAG, "dark hook unavailable: " + className);
        }
    }

    private void updateTint(int color, float dark) {
        IosBarView b = bar;
        if (b != null && color != 0) b.setTint(color, dark);
    }

    /** Align with the native status bar: clock x and battery center y. */
    /** 挖孔左边缘（屏幕坐标）；拿不到返回 0。 */
    private static long lastClipLog;
    private int iconShown = -1;

    private static final String DUMP_ON = "/sdcard/Download/DSH-Go/iOSBar/sb-dump.on";
    private int offStreak;
    private static volatile boolean screenOffHard;
    private static volatile int lastDState = -1;
    private static volatile boolean lastInteractive = true;

    private int lastHostVis = -1;
    private float lastHostAlpha = -1f;
    private float lastHostTy = 0f;
    private int lastBarVis = -1;
    private float lastBarAlpha = -1f;

    /** 通知中心/控制中心收起时谁把状态栏藏了或调暗了，记下来。 */
    private void trackHost() {
        try {
            View host = psbv;
            IosBarView b = bar;
            if (host == null || b == null) return;
            int hv = host.getVisibility();
            float ha = host.getAlpha();
            float ty = host.getTranslationY();
            int bv = b.getVisibility();
            float ba = b.getAlpha();
            if (hv != lastHostVis || Math.abs(ha - lastHostAlpha) > 0.01f
                    || Math.abs(ty - lastHostTy) > 1f
                    || bv != lastBarVis || Math.abs(ba - lastBarAlpha) > 0.01f) {
                lastHostVis = hv;
                lastHostAlpha = ha;
                lastHostTy = ty;
                lastBarVis = bv;
                lastBarAlpha = ba;
                IslandGlass.always("sbhost vis=" + hv + " a=" + ha + " ty=" + Math.round(ty)
                        + " | bar vis=" + bv + " a=" + ba);
            }
        } catch (Throwable ignored) {
        }
    }

    /** AOD / 息屏已确认（供 IosBarView 拦截绘制）。 */
    static boolean screenOffConfirmed() {
        return screenOffHard;
    }

    private long lastDumpAt;
    private int dumpRounds;
    private int dumpLines;

    /**
     * 屏幕是否点亮：AOD(DOZE) 与息屏(OFF) 都不该画 iOS 状态栏。
     * Display.getState() 在部分时机只会报 STATE_UNKNOWN，那时不能当成熄屏，
     * 否则状态栏动画里一次误判就会把整条栏藏掉一秒。
     */
    private boolean screenOn() {
        try {
            View v = psbv != null ? psbv : bar;
            if (v == null) return true;
            boolean interactive = true;
            try {
                android.os.PowerManager pm = (android.os.PowerManager)
                        v.getContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null) interactive = pm.isInteractive();
            } catch (Throwable ignored) {
            }
            int st = -1;
            try {
                android.view.Display d = v.getDisplay();
                if (d != null) st = d.getState();
            } catch (Throwable ignored) {
            }
            lastDState = st;
            lastInteractive = interactive;
            if (st == android.view.Display.STATE_OFF
                    || st == android.view.Display.STATE_DOZE
                    || st == android.view.Display.STATE_DOZE_SUSPEND) return false;
            return interactive;
        } catch (Throwable t) {
            return true;
        }
    }

    private static int cutoutLeft(View v, int barLeft) {
        try {
            android.view.WindowInsets wi = v.getRootWindowInsets();
            android.view.DisplayCutout dc = wi == null ? null : wi.getDisplayCutout();
            if (dc == null || dc.getBoundingRects().isEmpty()) return 0;
            android.graphics.Rect r = dc.getBoundingRects().get(0);
            return r.right > r.left ? r.left : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 图标容器内容的自然宽度（可见子 View 宽度之和）。 */
    private static int contentWidth(View target) {
        if (!(target instanceof ViewGroup)) return 0;
        ViewGroup g = (ViewGroup) target;
        int sum = 0;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE) sum += c.getWidth();
        }
        return sum;
    }

    /**
     * 把系统图标容器推到 iOS 时钟右侧；右边只留到灵动岛左边界为止，
     * 放不下的整排让位（裁掉），这样图标不会从岛的玻璃后面透出来。
     */
    private void fitIcons(View target, IosBarView b, int barLeft) {
        if (target == null) return;
        try {
            int[] rt = new int[2];
            target.getLocationOnScreen(rt);
            float base = rt[0] - barLeft - target.getTranslationX();
            float desired = b.getLeftClusterRight();
            if (desired <= 0 || desired >= b.getWidth() * 0.5f) return;
            float dx = desired - base;
            // 只在真的需要时挪，避免和系统自身的通知图标动画互相拉扯
            if (Math.abs(dx - target.getTranslationX()) > 1f) target.setTranslationX(dx);

            int h = target.getHeight();
            // 纵向：原生图标行和 iOS 状态栏对齐到同一条中心线（以前完全不补偿，看着偏上）
            int[] rb = new int[2];
            b.getLocationOnScreen(rb);
            float baseY = rt[1] - rb[1] - target.getTranslationY();
            float dy = b.getContentCenterY() - (baseY + h / 2f);
            if (h > 0 && Math.abs(dy) < b.getHeight() && Math.abs(dy - target.getTranslationY()) > 1f) {
                target.setTranslationY(dy);
            }
            int limit = Math.round(b.islandLeftInView());   // bar 坐标系
            if (limit <= 0) {
                int cut = cutoutLeft(b, barLeft);
                limit = cut > 0 ? cut - barLeft : 0;
            }
            int avail = limit - Math.round(desired);
            int content = contentWidth(target);
            if (content <= 0) content = target.getWidth();

            if (limit > 0 && (avail <= 0 || content > avail)) {
                target.setClipBounds(new android.graphics.Rect(0, 0, Math.max(0, avail), h));
            } else {
                target.setClipBounds(null);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一次性把状态栏顶部层级写进诊断日志（文件存在时最多 3 轮）。 */
    private void maybeDump() {
        try {
            java.io.File f = new java.io.File(DUMP_ON);
            if (!f.exists()) {
                dumpRounds = 0;
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastDumpAt < 3000) return;
            lastDumpAt = now;
            dumpRounds++;
            View root = psbv == null ? null : psbv.getRootView();
            if (root == null) return;
            dumpLines = 0;
            IosBarView b = bar;
            IslandGlass.always("sbtree #" + dumpRounds
                    + " island=" + (b == null ? -1 : Math.round(b.islandLeftInView()))
                    + " leftRight=" + (b == null ? -1 : Math.round(b.getLeftClusterRight()))
                    + " root=" + root.getClass().getSimpleName());
            dumpView(root, 0);
            IslandGlass.always("sbtree end lines=" + dumpLines);
            if (dumpRounds >= 3) f.delete();
        } catch (Throwable ignored) {
        }
    }

    private void dumpView(View v, int depth) {
        if (v == null || depth > 14 || dumpLines > 220) return;
        try {
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            int w = v.getWidth(), h = v.getHeight();
            if (v.isShown() && w > 0 && h > 0 && loc[1] < 240) {
                StringBuilder sb = new StringBuilder("sbtree ");
                for (int i = 0; i < depth; i++) sb.append("  ");
                sb.append(v.getClass().getSimpleName())
                        .append(" [").append(loc[0]).append(',').append(loc[1])
                        .append(' ').append(loc[0] + w).append(',').append(loc[1] + h).append(']');
                if (v.getId() != View.NO_ID) {
                    try {
                        sb.append(" #").append(v.getResources().getResourceEntryName(v.getId()));
                    } catch (Throwable ignored) {
                        sb.append(" #").append(v.getId());
                    }
                }
                if (v.getAlpha() != 1f) sb.append(" a=").append(v.getAlpha());
                if (v.getTranslationX() != 0f) sb.append(" tx=").append(Math.round(v.getTranslationX()));
                if (v.getClipBounds() != null) sb.append(" clip=").append(v.getClipBounds());
                IslandGlass.always(sb.toString());
                dumpLines++;
            }
        } catch (Throwable ignored) {
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpView(g.getChildAt(i), depth + 1);
        }
    }

    private void syncLayout() {
        IosBarView b = bar;
        if (b == null) return;
        try {
            int[] rb = new int[2];
            b.getLocationOnScreen(rb);
            // Keep the iOS time at the far left; shift the native notification
            // icons to the right of the time (and location arrow) instead.
            View target = notifIcons != null ? notifIcons : notifArea;
            if (statusIcons != null && statusIcons != target) fitIcons(statusIcons, b, rb[0]);
            if (target != null) {
                fitIcons(target, b, rb[0]);
                if (android.os.SystemClock.uptimeMillis() - lastClipLog > 2000) {
                    lastClipLog = android.os.SystemClock.uptimeMillis();
                    IslandGlass.always("sbclip island=" + Math.round(b.islandLeftInView())
                            + " desired=" + Math.round(b.getLeftClusterRight())
                            + " barLeft=" + rb[0]
                            + " target=" + target.getClass().getSimpleName()
                            + " w=" + target.getWidth() + " h=" + target.getHeight()
                            + " content=" + contentWidth(target)
                            + " transX=" + Math.round(target.getTranslationX())
                            + " clip=" + target.getClipBounds());
                }
            }
            View ref = battery;
            if (ref != null && ref.getHeight() > 0) {
                int[] rr = new int[2];
                ref.getLocationOnScreen(rr);
                float cy = rr[1] + ref.getHeight() / 2f - rb[1];
                if (cy > b.getHeight() * 0.25f && cy < b.getHeight() * 0.75f) {
                    b.setContentCenterY(cy);
                    // 不再对 statusIcons 做纵向补偿：会和系统自己的图标动画打架，
                    // 表现为通知图标在状态栏里乱飘。
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Fallback for missed callbacks: read the native battery view's current tint. */
    private void syncTintFromBattery() {
        View b = battery;
        if (b == null) return;
        Integer tint = readInt(b, "mIconTint");
        Float dark = readFloat(b, "mDarkIntensity");
        if (tint != null && tint != 0) {
            updateTint(tint, dark != null ? dark : 0f);
        } else if (dark != null) {
            updateTint(dark > 0.5f ? 0xFF000000 : 0xFFFFFFFF, dark);
        }
    }

    private static final java.util.HashMap<String, Field> FIELD_CACHE =
            new java.util.HashMap<>();

    /** Cached field lookup: the appearance poll runs 10×/s on the UI thread. */
    static Field field(Object target, String name) {
        String key = target.getClass().getName() + "#" + name;
        Field f = FIELD_CACHE.get(key);
        if (f != null) return f;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                f = c.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        FIELD_CACHE.put(key, null);
        return null;
    }

    static Integer readInt(Object target, String name) {
        try {
            Field f = field(target, name);
            return f == null ? null : f.getInt(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Float readFloat(Object target, String name) {
        try {
            Field f = field(target, name);
            return f == null ? null : f.getFloat(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void attach(View view) {
        if (!(view instanceof FrameLayout)) {
            Log.w(TAG, "PhoneStatusBarView is not a FrameLayout: " + view);
            return;
        }
        psbv = view;
        FrameLayout frame = (FrameLayout) view;
        View existing = frame.findViewWithTag("iosbar");
        if (existing instanceof IosBarView) {
            bar = (IosBarView) existing;
            reload();
            syncTintFromBattery();
            return;
        }

        Resources res = view.getResources();
        sysIcons = find(view, res, "system_icons");
        statusIcons = find(view, res, "statusIcons");
        battery = find(view, res, "battery");
        clock = find(view, res, "clock");
        notifArea = find(view, res, "notification_icon_area");
        notifIcons = find(view, res, "notificationIcons");
        carrier = find(view, res, "carrier");
        String[] names = {"status_bar_mute", "status_bar_volume", "status_bar_zen",
                "status_bar_alarm_clock", "status_bar_headset", "status_bar_vivo_headset",
                "status_bar_rotate", "status_bar_location"};
        java.util.ArrayList<String> styled = new java.util.ArrayList<>();
        for (String n : names) {
            int id = res.getIdentifier(n, "string", SYSUI);
            if (id != 0) {
                try { styled.add(res.getString(id)); } catch (Throwable ignored) {}
            }
        }
        styledDescriptions = styled.toArray(new String[0]);

        bar = new IosBarView(view.getContext());
        bar.setTag("iosbar");
        if (islandView != null) bar.setIslandView(islandView);
        if (statusIcons != null) bar.setIslandWidthView(statusIcons);
        bar.setTintSource(b -> syncTintFromBattery());
        // 只有状态栏功能开启时才持续压制原生时钟；关闭时必须放手，否则会闪
        bar.setFastTick(() -> {
            if (enabled && screenOn()) hideNativeClock();
        });
        bar.setSlowTick(this::hideShadeClocks);
        try {
            IntentFilter iif = new IntentFilter("com.vos.iosbar.ISLAND_RECT");
            view.getContext().registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    IosBarView.setIslandScreenBounds(
                            intent.getIntExtra("l", 0), intent.getIntExtra("t", 0),
                            intent.getIntExtra("r", 0), intent.getIntExtra("b", 0));
                }
            }, iif, Context.RECEIVER_EXPORTED);
        } catch (Throwable ignored) {
        }
        // Index 0 keeps the system's own island / top-center overlays above our bar.
        frame.addView(bar, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reload();
        syncTintFromBattery();
        bar.post(this::syncLayout);
        main.removeCallbacks(maintain);
        main.post(maintain);
        main.removeCallbacks(visTick);
        main.post(visTick);
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 600);
        Log.i(TAG, "attached to status bar, h=" + view.getHeight()
                + " sys=" + (sysIcons != null) + " icons=" + (statusIcons != null)
                + " battery=" + (battery != null) + " clock=" + (clock != null)
                + " notif=" + (notifArea != null || notifIcons != null));
    }




    private static View find(View root, Resources res, String name) {
        int id = res.getIdentifier(name, "id", SYSUI);
        return id == 0 ? null : root.findViewById(id);
    }

    /**
     * 状态栏缓存字段的轻量签名：IosBarView.reload 读的就是这些键；每帧读取的 sb_* 等
     * 不走这里（它们由 draw 直接读 Conf，Conf 自动刷新后 1s 内自然生效）。
     * bit0=enabled, bit1=nettype, bits2-3=color, bits4-5=bg, bits6-7=valign, bits8-13=sys 图标掩码。
     */
    private static int liveSig() {
        int sig = 0;
        if (Conf.flag("enabled", true)) sig |= 1;
        if (Conf.flag("nettype", true)) sig |= 1 << 1;
        sig |= (Conf.number("color", 0, 0, 2) & 3) << 2;
        sig |= (Conf.number("bg", 0, 0, 2) & 3) << 4;
        sig |= (Conf.number("valign", 0, 0, 3) & 3) << 6;
        int mask = 0;
        if (Conf.flag("sys_mute", true)) mask |= 1;
        if (Conf.flag("sys_headphones", true)) mask |= 2;
        if (Conf.flag("sys_alarm", false)) mask |= 4;
        if (Conf.flag("sys_rotation", false)) mask |= 8;
        if (Conf.flag("sys_dnd", false)) mask |= 16;
        if (Conf.flag("sys_vpn", true)) mask |= 32;
        sig |= mask << 8;
        return sig;
    }

    private static boolean isLiveKey(String key) {
        if (key == null) return true; // 全量通知
        return "enabled".equals(key) || "nettype".equals(key) || "color".equals(key)
                || "bg".equals(key) || "valign".equals(key) || key.startsWith("sys_");
    }

    /** 合并到主线程执行一次 liveApply（订阅回调可能一次变更多个 key）。 */
    private void scheduleLiveApply() {
        if (!reloadQueued.compareAndSet(false, true)) return;
        main.post(() -> {
            reloadQueued.set(false);
            try {
                liveApply();
            } catch (Throwable t) {
                Log.w(TAG, "live apply failed", t);
            }
        });
    }

    /** 签名变了才 reload；用于订阅通知与 maintain 每秒兜底。 */
    private void liveApply() {
        if (bar == null && kgBar == null) return;
        int sig = liveSig();
        if (appliedOnce && sig == appliedSig) return;
        reload();
    }

    private void reload() {
        int sig = liveSig();
        boolean on = (sig & 1) != 0;
        enabled = on;
        if (bar != null) {
            bar.reload();
            bar.setVisibility(on ? View.VISIBLE : View.GONE);
        }
        IosBarView kb = kgBar;
        if (kb != null) kb.reload();
        QShadeBar.reloadIfAny();
        if (on) applyHide();
        else restoreNative();
        // 仅变化/首次打一行，便于在 island-diag.log 里确认实时生效。
        if (!appliedOnce || sig != appliedSig) {
            appliedOnce = true;
            appliedSig = sig;
            try {
                IslandGlass.always("iosbar live apply enabled=" + (on ? 1 : 0)
                        + " net=" + ((sig >> 1) & 1)
                        + " color=" + ((sig >> 2) & 3)
                        + " bg=" + ((sig >> 4) & 3)
                        + " valign=" + ((sig >> 6) & 3)
                        + " sys=0x" + Integer.toHexString((sig >> 8) & 0x3f));
            } catch (Throwable ignored) {
            }
        }
    }

    private void applyHide() {
        // Hide only the native glyphs we replace; keep the rest of the real
        // status bar (notifications, location, alarm, Bluetooth, headset...).
        // Hide the whole native status-icon container. We draw the iOS
        // replacements ourselves, so this also removes the native 5G badge,
        // headset icon and charging animation that popped up with the island.
        hide(statusIcons);
        hide(sysIcons);
        // Keep the native battery attached and visible (alpha 0) so SystemUI
        // keeps delivering onDarkChanged / mDarkIntensity for automatic themes.
        if (battery != null) {
            battery.setVisibility(View.INVISIBLE);
            battery.setAlpha(0f);
        }
        hideNativeClock();
        hide(carrier);
        hideStrayBattery(psbv, 0);
    }

    /**
     * vivo swaps / re-creates its battery view when Low Power Mode is toggled,
     * so the instance captured at attach time can go stale and a visible
     * native battery reappears (looking like a full solid shell). Sweep the
     * tree every second and hide anything battery-shaped we did not draw.
     */
    /**
     * The shade re-shows the native clock (and vivo may swap the instance), so
     * hide every visible clock we can find right away instead of once a second.
     */
    /**
     * Keep the notification-centre clock, but line it up with OUR status-bar
     * time so the pull-down reads as one continuous label instead of a second
     * time popping up at the native position.
     */
    private void syncNcClock() {
        IosBarView b = bar;
        if (b == null || !enabled) return;
        synchronized (NC_CLOCKS) {
            for (View v : NC_CLOCKS) syncOneClock(v, b);
        }
        syncOneClock(ncClock, b);
    }

    private void syncOneClock(View nc, IosBarView b) {
        if (nc == null) return;
        try {
            if (nc.getVisibility() != View.VISIBLE) nc.setVisibility(View.VISIBLE);
            if (nc.getAlpha() != 1f) nc.setAlpha(1f);
            int[] rc = new int[2], rb = new int[2];
            nc.getLocationOnScreen(rc);
            b.getLocationOnScreen(rb);
            float baseX = rc[0] - nc.getTranslationX();
            float targetX = rb[0] + b.getLeftTextX();
            float tx = targetX - baseX;
            if (Math.abs(nc.getTranslationX() - tx) > 0.5f) nc.setTranslationX(tx);

            // Hand-over: while the shade is barely open the header clock sits on
            // our status-bar time line, then slides to its own place as the
            // panel expands (FucSuperX keeps the pivot on the clock centre for
            // the same reason).
            float baseCy = rc[1] - nc.getTranslationY() + nc.getHeight() / 2f;
            float ourCy = rb[1] + b.getContentCenterY();
            // While the header clock is still above our time line it is pushed
            // onto it; once the panel pulls it past, it is released and travels
            // naturally. No fraction callback needed, so it never lags a frame.
            float ty = Math.max(0f, ourCy - baseCy);
            if (Math.abs(nc.getTranslationY() - ty) > 0.5f) nc.setTranslationY(ty);

            android.graphics.Typeface tf = Fonts.semibold(nc.getContext());
            styleCarrierText(nc, tf, 17f * b.getTextU(), b.getForegroundColor());
        } catch (Throwable ignored) {
        }
    }

    /**
     * The notification-centre header draws its own clock (vivo plugin, id
     * "clock" in com.vivo.systemuiplugin) which lands next to ours. Sweep all
     * window roots for top-band time labels and hide them.
     */
    private void hideShadeClocks() {
        long now = android.os.SystemClock.uptimeMillis();
        if (!enabled) return;
        if (now - lastShadeSweep < 120L) return;
        lastShadeSweep = now;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object obj = f.get(inst);
            if (!(obj instanceof java.util.List)) return;
            for (Object o : (java.util.List<?>) obj) {
                if (o instanceof View) sweepClocks((View) o, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /** com.vivo.systemuiplugin:id/clock — the notification-centre header clock. */
    private static final int ID_NC_CLOCK = 0x770b019e;

    private void sweepClocks(View v, int depth) {
        if (v == null || depth > 16 || v == bar || v == kgBar) return;
        if (v.getId() == ID_NC_CLOCK) {
            boolean add = false;
            synchronized (NC_CLOCKS) {
                if (!NC_CLOCKS.contains(v)) { NC_CLOCKS.add(v); add = true; }
            }
            if (add) {
                ncClock = v;
                Log.i(TAG, "nc clock found by id: " + v.getClass().getSimpleName());
            }
            syncOneClock(v, bar);
            if (v instanceof ViewGroup) {
                ViewGroup g0 = (ViewGroup) v;
                for (int i = 0; i < g0.getChildCount(); i++) sweepClocks(g0.getChildAt(i), depth + 1);
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) sweepClocks(g.getChildAt(i), depth + 1);
            return;
        }
        if (!(v instanceof android.widget.TextView)) return;
        if (v.getVisibility() != View.VISIBLE || !v.isShown()) return;
        CharSequence cs = ((android.widget.TextView) v).getText();
        if (cs == null) return;
        String t = cs.toString().trim();
        if (!TIME_PATTERN.matcher(t).matches()) return;
        if (!nearTop(v)) return;
        v.setVisibility(View.INVISIBLE);
        v.setAlpha(0f);
    }

    private static final java.util.regex.Pattern TIME_PATTERN =
            java.util.regex.Pattern.compile("^\\d{1,2}:\\d{2}(\\s*[APap][Mm])?$");

    /** Only the status-bar band, so notification timestamps stay untouched. */
    private static boolean nearTop(View v) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int h = v.getResources().getDisplayMetrics().heightPixels;
        return loc[1] >= 0 && loc[1] < h * 0.075f && v.getHeight() <= h * 0.05f;
    }

    private void hideNativeClock() {
        syncNcClock();
        View c = clock;
        if (c != null) {
            if (c.getVisibility() != View.INVISIBLE) c.setVisibility(View.INVISIBLE);
            if (c.getAlpha() != 0f) c.setAlpha(0f);
        }
        hideClockIn(psbv, 0);
    }

    private void hideClockIn(View v, int depth) {
        if (v == null || depth > 14 || v == bar || v == kgBar) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) hideClockIn(g.getChildAt(i), depth + 1);
            return;
        }
        if (v.getVisibility() != View.VISIBLE) return;
        String cls = v.getClass().getName().toLowerCase();
        if (!cls.contains("clock")) return;
        // Only touch the time view itself, not containers or the alarm clock.
        if (!(v instanceof android.widget.TextView)) return;
        String id = "";
        try {
            id = v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
        }
        if (!id.isEmpty() && !id.equals("clock")) return;
        v.setVisibility(View.INVISIBLE);
        v.setAlpha(0f);
    }

    private void hideStrayBattery(View v, int depth) {
        if (v == null || depth > 14 || v == bar || v == this.kgBar) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideStrayBattery(g.getChildAt(i), depth + 1);
            }
            return;
        }
        String cn = v.getClass().getName().toLowerCase();
        if (!cn.contains("battery")) return;
        if (v.getVisibility() != View.INVISIBLE || v.getAlpha() != 0f) {
            v.setVisibility(View.INVISIBLE);
            v.setAlpha(0f);
        }
        if (battery == null || !battery.isAttachedToWindow()) battery = v;
    }

    private void hideNativeIcons(View v, int[] count) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideNativeIcons(g.getChildAt(i), count);
            }
            return;
        }
        if (v == battery || v == bar || v == clock) return;
        String cn = v.getClass().getName().toLowerCase();
        String id = "";
        try {
            if (v.getId() != 0) id = v.getResources().getResourceEntryName(v.getId()).toLowerCase();
        } catch (Throwable ignored) {
        }
        boolean nativeIcon = cn.contains("statusbarmobile") || cn.contains("statusbarwifi")
                || cn.contains("mobilesignal") || cn.contains("wifisignal")
                || id.equals("mobile") || id.equals("wifi")
                || id.equals("mobile_signal") || id.equals("wifi_signal")
                || id.contains("airplane") || cn.contains("airplane")
                || id.contains("mute") || id.contains("volume") || id.contains("zen")
                || id.contains("alarm") || id.contains("headset") || id.contains("rotate")
                || id.contains("location");
        if (nativeIcon) {
            hide(v);
            count[0]++;
        }
    }

    private static void resetFit(View v) {
        if (v == null) return;
        try {
            v.setTranslationX(0f);
            v.setTranslationY(0f);
            v.setClipBounds(null);
        } catch (Throwable ignored) {
        }
    }

    private void restoreNative() {
        showAll(statusIcons);
        if (statusIcons == null) show(sysIcons);
        // 关闭仿 iOS 状态栏时，把之前为 iOS 排版做的平移/裁剪还原，
        // 否则原生状态栏图标带着旧偏移，岛挤压时 WiFi 会和 5G 制式文字重叠。
        resetFit(statusIcons);
        resetFit(notifIcons);
        resetFit(notifArea);
        if (battery != null) {
            battery.setAlpha(1f);
            show(battery);
        }
        if (clock != null) {
            clock.setVisibility(View.VISIBLE);
            clock.setAlpha(1f);
        }
        show(notifArea);
        show(notifIcons);
        show(carrier);
    }

    private static void showAll(View v) {
        if (v == null) return;
        show(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) showAll(g.getChildAt(i));
        }
    }

    private static void hide(View v) {
        if (v != null && v.getVisibility() == View.VISIBLE) v.setVisibility(View.INVISIBLE);
    }

    private static void show(View v) {
        if (v == null) return;
        if (v.getVisibility() == View.INVISIBLE) v.setVisibility(View.VISIBLE);
        if (v.getAlpha() == 0f) v.setAlpha(1f);
    }
}
