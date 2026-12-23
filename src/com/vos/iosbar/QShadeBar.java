package com.vos.iosbar;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 控制中心/通知栏顶部的仿 iOS 状态栏 overlay。
 *
 * <p>背景：OriginOS 下拉控制中心/通知栏顶部原本是 vivo 自己的状态栏行；参考控制中心那边会把
 * 原生状态栏行隐藏（{@code qs_custom_v2} 开时），这里在遮罩窗口顶部再叠一块我们自己的
 * {@link IosBarView}（宽 MATCH_PARENT、高=状态栏高度、top 对齐、不拦截触摸、added last +
 * 高 translationZ），画出与主状态栏一致的左时间 + 右信号/5G/WiFi/电池/额外图标。</p>
 *
 * <p>宿主：优先 {@code com.android.systemui.shade.NotificationShadeWindowView}（onAttachedToWindow/
 * onFinishInflate hook + WindowManagerGlobal.mViews 兜底扫描）；拿不到时退回 QSCenterWindowView 的
 * 窗口根 / 主状态栏 root。</p>
 *
 * <p>显示条件：{@code enabled}（总开关）且 {@code qs_custom_v2}（读我们的 provider
 * {@code content://com.vos.iosbar.controlcenter.set}，缓存 1.5s，provider 不可用默认 true）且
 * 控制中心/遮罩展开中（QSCenterWindowView.mExpandedHeight/mMaxDragDistance 实时值，或
 * NotificationPanelViewController.mExpandedFraction，或原 ShadeExpansionStateListener 的 fraction，
 * 任一 &gt; 0.02）且非熄屏。其余时候 GONE。</p>
 *
 * <p>独立于主状态栏：自己持有 IosBarView + StatusCollector，主 bar 被系统淡出/隐藏时也能正常更新；
 * 不避让原子岛；左时间不随遮罩淡出；tint 跟主栏/原生 battery 的 mIconTint/mDarkIntensity。</p>
 */
final class QShadeBar {
    private static final String TAG = "iOSBar";
    private static final String PROVIDER = "content://com.vos.iosbar.controlcenter.set";
    private static final String CLS_SHADE_WINDOW =
            "com.android.systemui.shade.NotificationShadeWindowView";
    private static final String CLS_PANEL_VC =
            "com.android.systemui.shade.NotificationPanelViewController";
    private static final String SUFFIX_SHADE_WINDOW = "NotificationShadeWindowView";
    private static final String SUFFIX_QS_CENTER = "QSCenterWindowView";
    private static final long PROVIDER_CACHE_MS = 1500L;
    private static final float EXPAND_THRESHOLD = 0.02f;
    private static final long TICK_VISIBLE_MS = 100L;
    private static final long TICK_HIDDEN_MS = 200L;
    private static final long SCAN_GAP_MS = 1500L;

    private static volatile QShadeBar INSTANCE;
    private static volatile boolean qsCustom = true;
    private static volatile long qsCustomAt;
    /** NotificationPanelViewController.mExpandedFraction（hook 实时更新）。 */
    private static volatile float panelFraction;

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());

    private IosBarView overlay;
    private WeakReference<View> hostRef = new WeakReference<>(null);
    private WeakReference<View> qsCenterRef = new WeakReference<>(null);
    private WeakReference<View> panelViewRef = new WeakReference<>(null);
    private long hostScanAt;
    private long qsScanAt;
    private long panelViewScanAt;
    private long lastLogAt;
    private long lastAttachLogAt;
    private boolean lastVisible;
    private boolean loggedQsc;
    private int cachedBarHeight;

    private QShadeBar(XposedModule module) {
        this.module = module;
    }

    static void install(XposedModule module, ClassLoader cl) {
        if (INSTANCE != null) return;
        QShadeBar q = new QShadeBar(module);
        INSTANCE = q;
        try {
            q.hookShadeWindow(cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade window hook failed", t);
        }
        try {
            q.hookPanelFraction(cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade panel fraction hook failed", t);
        }
        q.main.postDelayed(q.tick, 800L);
        IslandGlass.always("shadebar installed");
    }

    /** Conf 改变时由 IosStatusBar.reload() 调用，刷新 overlay 的图标/字号/颜色配置。 */
    static void reloadIfAny() {
        QShadeBar q = INSTANCE;
        if (q != null) q.main.post(q::reloadOverlay);
    }

    private void reloadOverlay() {
        IosBarView b = overlay;
        if (b != null) b.reload();
    }

    // ------------------------------------------------------------------ hooks

    private void hookShadeWindow(ClassLoader cl) {
        Class<?> c = null;
        try {
            c = Class.forName(CLS_SHADE_WINDOW, false, cl);
        } catch (Throwable ignored) {
        }
        if (c == null) {
            try {
                c = cl.loadClass(CLS_SHADE_WINDOW);
            } catch (Throwable ignored) {
            }
        }
        if (c == null) {
            IslandGlass.always("shadebar shade-window hook=miss");
            return;
        }
        boolean ok = false;
        for (String mn : new String[]{"onAttachedToWindow", "onFinishInflate"}) {
            try {
                Method m = c.getDeclaredMethod(mn);
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) onHost((View) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                ok = true;
            } catch (Throwable ignored) {
            }
        }
        IslandGlass.always("shadebar shade-window hook=" + ok);
    }

    private void onHost(View v) {
        if (v instanceof ViewGroup) hostRef = new WeakReference<>(v);
    }

    private void hookPanelFraction(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_PANEL_VC, false, cl);
            Method m = c.getDeclaredMethod("updateExpandedHeight$1");
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Float f = IosStatusBar.readFloat(chain.getThisObject(), "mExpandedFraction");
                    if (f != null) {
                        float nf = clamp01(f);
                        boolean was = panelFraction > EXPAND_THRESHOLD;
                        boolean now = nf > EXPAND_THRESHOLD;
                        panelFraction = nf;
                        QShadeBar q = INSTANCE;
                        if (was != now && q != null) q.main.post(q::tickOnce);
                    }
                } catch (Throwable ignored) {
                }
                return r;
            });
            IslandGlass.always("shadebar panel hook=ok");
        } catch (Throwable t) {
            Log.i(TAG, "shade panel fraction hook unavailable: " + t);
        }
    }

    // ------------------------------------------------------------------ tick / visibility

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                tickOnce();
            } catch (Throwable t) {
                Log.w(TAG, "shadebar tick failed", t);
            }
            main.postDelayed(this, lastVisible ? TICK_VISIBLE_MS : TICK_HIDDEN_MS);
        }
    };

    private void tickOnce() {
        boolean enabled = Conf.flag("enabled", true);
        long now = SystemClock.uptimeMillis();
        boolean expanded = false;
        boolean qs = false;
        float sf = 0f, pf = 0f, qf = 0f, nf = 0f;
        boolean visible = false;
        if (enabled) {
            qs = readQsCustom(now);
            if (qs) {
                sf = IosStatusBar.shadeFraction();
                pf = panelFraction;
                qf = qsCenterFraction(now);
                nf = panelViewFraction(now);
                expanded = sf > EXPAND_THRESHOLD || pf > EXPAND_THRESHOLD
                        || qf > EXPAND_THRESHOLD || nf > EXPAND_THRESHOLD;
                visible = expanded && !IosStatusBar.screenOffConfirmed();
            }
        }
        View host = null;
        if (visible) {
            host = hostRef.get();
            if (!isUsableHost(host)) {
                host = findHost(now);
                if (host != null) hostRef = new WeakReference<>(host);
            }
            if (host == null) {
                visible = false;
            } else {
                if (overlay == null) createOverlay(host.getContext());
                IosBarView b = overlay;
                if (b == null) {
                    visible = false;
                } else {
                    try {
                        IosStatusBar s = IosStatusBar.current();
                        IosBarView mainBar = s != null ? s.mainBarForTint() : null;
                        if (mainBar != null && mainBar != b) b.shareStateFrom(mainBar);
                        if (b.getParent() != host) attachOverlay((ViewGroup) host);
                        if (b.getParent() == host) {
                            updateHeight(b);
                            if (mainBar != null && mainBar.getContentCenterY() > 0f) {
                                b.setContentCenterY(mainBar.getContentCenterY());
                            }
                            syncTint(b);
                            if (b.getVisibility() != View.VISIBLE) b.setVisibility(View.VISIBLE);
                            if (((ViewGroup) host).indexOfChild(b)
                                    != ((ViewGroup) host).getChildCount() - 1) {
                                b.bringToFront();
                            }
                        } else {
                            visible = false;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "shadebar attach failed", t);
                        visible = false;
                    }
                }
            }
        }
        if (!visible && overlay != null && overlay.getVisibility() != View.GONE) {
            overlay.setVisibility(View.GONE);
        }
        boolean changed = visible != lastVisible;
        if (changed || (visible && now - lastLogAt > 5000L)) {
            lastLogAt = now;
            lastVisible = visible;
            View h = hostRef.get();
            IslandGlass.always("shadebar vis=" + (visible ? "V" : "G")
                    + " exp=" + expanded + " qsc=" + qs
                    + " sf=" + round2(sf) + " pf=" + round2(pf)
                    + " qf=" + round2(qf) + " nf=" + round2(nf)
                    + " host=" + (h == null ? "null" : h.getClass().getSimpleName()));
        }
        if (enabled && loggedQsc != qs) {
            loggedQsc = qs;
            IslandGlass.always("shadebar qs_custom_v2=" + qs);
        }
    }

    /** 读 qs_custom_v2：本地 provider（我们的 CcSettingsProvider），缓存 1.5s，不可用默认 true。 */
    private boolean readQsCustom(long now) {
        if (now - qsCustomAt < PROVIDER_CACHE_MS) return qsCustom;
        try {
            Context c = context();
            if (c == null) return qsCustom; // 还没拿到 Context，不写缓存，下个 tick 再试
            qsCustomAt = now;
            Bundle b = c.getContentResolver().call(Uri.parse(PROVIDER), "get", null, null);
            if (b != null && b.containsKey("qs_custom_v2")) {
                qsCustom = b.getBoolean("qs_custom_v2", true);
            } else {
                qsCustom = true;
            }
        } catch (Throwable t) {
            qsCustomAt = now;
            qsCustom = true;
        }
        return qsCustom;
    }

    // ------------------------------------------------------------------ overlay lifecycle

    private Context context() {
        IosStatusBar s = IosStatusBar.current();
        Context c = s != null ? s.shadeContext() : null;
        if (c != null) return c;
        View h = hostRef.get();
        if (h != null) return h.getContext();
        View qs = qsCenterRef.get();
        if (qs != null) return qs.getContext();
        return null;
    }

    private void createOverlay(Context ctx) {
        try {
            IosBarView b = new IosBarView(ctx);
            b.setTag("iosbar_shade");
            b.setOverlayMode(true);
            b.setClickable(false);
            b.setFocusable(false);
            b.setFocusableInTouchMode(false);
            b.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            b.setVisibility(View.GONE);
            b.setTranslationZ(4000f);
            b.setTintSource(this::syncTint);
            b.reload();
            overlay = b;
            IslandGlass.always("shadebar overlay created");
        } catch (Throwable t) {
            Log.w(TAG, "shadebar create overlay failed", t);
        }
    }

    private void attachOverlay(ViewGroup host) {
        IosBarView b = overlay;
        if (b == null || host == null) return;
        try {
            ViewParent old = b.getParent();
            if (old instanceof ViewGroup) ((ViewGroup) old).removeView(b);
        } catch (Throwable ignored) {
        }
        int h = overlayHeight();
        int padTop = host.getPaddingTop();
        ViewGroup.LayoutParams lp;
        if (host instanceof FrameLayout) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.TOP);
            // 以窗口顶(屏幕 y=0)对齐：宿主若有 paddingTop，用负 topMargin 抵消
            flp.topMargin = -padTop;
            lp = flp;
        } else {
            lp = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        }
        try {
            host.addView(b, lp);
            b.bringToFront();
            b.setTranslationZ(4000f);
        } catch (Throwable t) {
            Log.w(TAG, "shadebar addView failed", t);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastAttachLogAt > 1500L) {
            lastAttachLogAt = now;
            IslandGlass.always("shadebar host=" + host.getClass().getSimpleName()
                    + " w=" + host.getWidth() + " h=" + host.getHeight()
                    + " padT=" + padTop + " barH=" + h);
        }
    }

    private void updateHeight(IosBarView b) {
        int want = overlayHeight();
        ViewGroup.LayoutParams lp = b.getLayoutParams();
        if (lp == null) return;
        boolean changed = lp.height != want;
        if (lp instanceof FrameLayout.LayoutParams) {
            View h = hostRef.get();
            int padTop = h != null ? h.getPaddingTop() : 0;
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            if (flp.topMargin != -padTop) {
                flp.topMargin = -padTop;
                changed = true;
            }
        }
        if (changed) {
            lp.height = want;
            try {
                b.setLayoutParams(lp);
            } catch (Throwable ignored) {
            }
        }
    }

    private int overlayHeight() {
        IosStatusBar s = IosStatusBar.current();
        int h = s != null ? s.mainBarHeight() : 0;
        if (h > 0) {
            cachedBarHeight = h;
            return h;
        }
        if (cachedBarHeight > 0) return cachedBarHeight;
        try {
            Context c = context();
            if (c != null) {
                int id = c.getResources().getIdentifier(
                        "status_bar_height", "dimen", "android");
                if (id != 0) h = c.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        if (h <= 0) h = 110;
        cachedBarHeight = h;
        return h;
    }

    // ------------------------------------------------------------------ host discovery

    private static boolean isUsableHost(View v) {
        return v instanceof ViewGroup && v.isAttachedToWindow() && v.getWidth() > 0;
    }

    private View findHost(long now) {
        View hooked = hostRef.get();
        if (isUsableHost(hooked)) return hooked;
        if (now - hostScanAt < 400L) return null;
        hostScanAt = now;
        // 优先 NotificationShadeWindowView（遮罩/控制中心窗口，在状态栏窗口之上）
        View v = scanWindows(SUFFIX_SHADE_WINDOW, 6, 2000);
        String how = "shade-window";
        if (v == null) {
            View qs = qsCenterRef.get();
            if (qs != null) {
                View r = qs.getRootView();
                if (isUsableHost(r)) {
                    v = r;
                    how = "qs-root";
                }
            }
        }
        if (v == null) {
            IosStatusBar s = IosStatusBar.current();
            View r = s != null ? s.psbvRootForShade() : null;
            if (isUsableHost(r)) {
                v = r;
                how = "psbv-root";
            }
        }
        if (v != null) {
            long t = SystemClock.uptimeMillis();
            if (t - lastAttachLogAt > 1500L) {
                lastAttachLogAt = t;
                IslandGlass.always("shadebar host-found via=" + how
                        + " cls=" + v.getClass().getSimpleName());
            }
        }
        return v;
    }

    /** 在 QSCenterWindowView 上读实时展开比例（优先 mExpandedFraction，其次 mExpandedHeight/mMaxDragDistance）。 */
    private float qsCenterFraction(long now) {
        View qs = qsCenterRef.get();
        if (qs == null || !qs.isAttachedToWindow()) {
            // 缓存失效（窗口重建/被移除）时 300ms 就重扫；从没找到过时 1.5s 一次，避免空转
            long gap = qs != null ? 300L : SCAN_GAP_MS;
            if (now - qsScanAt < gap) return 0f;
            qsScanAt = now;
            qs = scanWindows(SUFFIX_QS_CENTER, 10, 3000);
            if (qs == null) qs = fallbackQsCenter();
            qsCenterRef = new WeakReference<>(qs);
            if (qs != null) {
                IslandGlass.always("shadebar qs-center=" + qs.getClass().getSimpleName());
            }
        }
        if (qs == null) return 0f;
        try {
            Float f = IosStatusBar.readFloat(qs, "mExpandedFraction");
            if (f != null) return clamp01(f);
            Float h = IosStatusBar.readFloat(qs, "mExpandedHeight");
            Float m = IosStatusBar.readFloat(qs, "mMaxDragDistance");
            // 只有比例可算时才用；拿不到 mMaxDragDistance 就当未知（0），避免把常驻高度误判成展开
            if (h != null && m != null && m > 0f) return clamp01(h / m);
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    /**
     * 通知栏面板视图的实时展开比例（NotificationPanelView 上若带 mExpandedFraction 或
     * mExpandedHeight/mMaxDragDistance 就读）；作为 updateExpandedHeight$1 hook 之外的第二路信号。
     */
    private float panelViewFraction(long now) {
        View v = panelViewRef.get();
        if (v == null || !v.isAttachedToWindow()) {
            long gap = v != null ? 300L : SCAN_GAP_MS;
            if (now - panelViewScanAt < gap) return 0f;
            panelViewScanAt = now;
            v = scanWindows("NotificationPanelView", 10, 3000);
            panelViewRef = new WeakReference<>(v);
        }
        if (v == null) return 0f;
        try {
            Float f = IosStatusBar.readFloat(v, "mExpandedFraction");
            if (f != null) return clamp01(f);
            Float h = IosStatusBar.readFloat(v, "mExpandedHeight");
            Float m = IosStatusBar.readFloat(v, "mMaxDragDistance");
            if (h != null && m != null && m > 0f) return clamp01(h / m);
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    /**
     * 兜底：先找 VivoSuperQSContainer，再向上找带 mExpandedFraction 或
     * mExpandedHeight+mMaxDragDistance 的祖先（参考 QsToolbar.expansionFraction 的做法）。
     */
    private static View fallbackQsCenter() {
        try {
            View c = scanWindows("VivoSuperQSContainer", 10, 3000);
            View cur = c;
            for (int i = 0; i < 8 && cur != null; i++) {
                if (IosStatusBar.field(cur, "mExpandedFraction") != null
                        || (IosStatusBar.field(cur, "mExpandedHeight") != null
                        && IosStatusBar.field(cur, "mMaxDragDistance") != null)) {
                    return cur;
                }
                Object p = cur.getParent();
                cur = p instanceof View ? (View) p : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 在 WindowManagerGlobal.mViews 的窗口树里按类名后缀找 View（有预算保护，找不到就返回 null）。 */
    private static View scanWindows(String suffix, int maxDepth, int budget) {
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object obj = f.get(inst);
            if (!(obj instanceof List)) return null;
            int[] left = new int[]{budget};
            for (Object o : (List<?>) obj) {
                if (!(o instanceof View)) continue;
                View hit = findSuffix((View) o, suffix, 0, maxDepth, left);
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View findSuffix(View v, String suffix, int depth, int maxDepth, int[] left) {
        if (v == null || depth > maxDepth) return null;
        if (left[0]-- <= 0) return null;
        try {
            if (v.getClass().getName().endsWith(suffix)) return v;
        } catch (Throwable ignored) {
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                View r = findSuffix(g.getChildAt(i), suffix, depth + 1, maxDepth, left);
                if (r != null) return r;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ tint

    private void syncTint(IosBarView b) {
        if (b == null) return;
        try {
            IosStatusBar s = IosStatusBar.current();
            View bat = s != null ? s.batteryForTint() : null;
            if (bat != null) {
                Integer tint = IosStatusBar.readInt(bat, "mIconTint");
                Float dark = IosStatusBar.readFloat(bat, "mDarkIntensity");
                if (tint != null && tint != 0) {
                    b.setTint(tint, dark != null ? dark : 0f);
                    return;
                }
                if (dark != null) {
                    b.setTint(dark > 0.5f ? 0xFF000000 : 0xFFFFFFFF, dark);
                    return;
                }
            }
            IosBarView main = s != null ? s.mainBarForTint() : null;
            if (main != null && main.getTintColor() != 0) {
                b.setTint(main.getTintColor(), main.getDarkFraction());
                return;
            }
            b.setTint(0xFFFFFFFF, 0f);
        } catch (Throwable ignored) {
        }
    }

    private static float clamp01(float f) {
        if (f < 0f) return 0f;
        if (f > 1f) return 1f;
        return f;
    }

    private static float round2(float f) {
        return Math.round(f * 100f) / 100f;
    }
}
