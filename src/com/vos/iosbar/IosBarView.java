package com.vos.iosbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;

/** The view injected into SystemUI's status bar. Native height is treated as 54 iOS points. */
final class IosBarView extends View {
    private final StatusState state = new StatusState();
    private StatusCollector collector;
    /** overlay 共享主状态栏的 StatusCollector/StatusState 时，指向主 bar。 */
    private IosBarView shareSource;
    private StatusCollector ownCollector;
    private Runnable shareListener;
    private final Typeface tf;
    private final Typeface tfBold;

    private boolean enabled = true;
    private boolean rightOnly = false;
    private boolean keyguard = false;
    /** true = 控制中心/通知栏顶部的 overlay 实例（可见性/位置由 QShadeBar 控制）。 */
    private boolean overlay = false;
    /** overlay 内容左右额外内缩（px）：避让控制中心右上角 +/电源按钮 */
    private float overlayGuardL = 0f, overlayGuardR = 0f;
    private String carrierText = "";
    // v4.36 真实控制中心 header 模式（仅 QShadeBar 的 overlay 实例会打开）
    private boolean ios26Header = false;
    private String ios26Date = "";
    private String ios26Carrier = "";
    /** Optional callback invoked after this bar actually draws a frame (used by the lock-screen bar). */
    volatile Runnable onDrawn;
    private boolean netType = true;
    private int colorMode = 0;   // 0 auto, 1 white, 2 black
    private int bgMode = 0;
    private int vAlign = 0;
    private int sysIconMask = 0;
    private int tintColor = 0xFFFFFFFF;
    private float darkFraction = 0f;
    private float contentCenterY = 0f;
    private float timeX = 0f;
    private final android.graphics.RectF islandRect = new android.graphics.RectF();
    private final android.graphics.RectF avoidRect = new android.graphics.RectF();
    private static volatile int sIslandL, sIslandT, sIslandR, sIslandB;
    private static volatile boolean sIslandActive;

    static void setIslandScreenBounds(int l, int t, int r, int b) {
        int screenW = android.content.res.Resources.getSystem()
                .getDisplayMetrics().widthPixels;
        if (r > l && b > t && (r - l) > screenW * 0.80f) {
            // Some callbacks report the full status-bar touch area, not the
            // visible capsule; keep the narrower region if we already have one.
            return;
        }
        if (r > l && b > t) {
            sIslandL = l; sIslandT = t; sIslandR = r; sIslandB = b;
            sIslandActive = true;
        } else {
            sIslandL = sIslandT = sIslandR = sIslandB = 0;
            sIslandActive = false;
        }
    }
    private int baseHeight = 0, baseWidth = 0;
    private int baseLayoutY = Integer.MIN_VALUE;
    private boolean barShifted = false;
    private View islandView;
    private java.lang.ref.WeakReference<View> islandWidthView =
            new java.lang.ref.WeakReference<>(null);
    private float baseCy = -1f;

    IosBarView(Context c) {
        super(c);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        tf = Fonts.semibold(c);
        tfBold = Fonts.bold(c);
        reload();
    }

    void reload() {
        enabled = Conf.flag("enabled", true);
        netType = Conf.flag("nettype", true);
        colorMode = Conf.number("color", 0, 0, 2);
        bgMode = Conf.number("bg", 0, 0, 2);
        vAlign = Conf.number("valign", 0, 0, 3);
        sysIconMask = 0;
        if (Conf.flag("sys_mute", true)) sysIconMask |= 1;
        if (Conf.flag("sys_headphones", true)) sysIconMask |= 2;
        if (Conf.flag("sys_alarm", false)) sysIconMask |= 4;
        if (Conf.flag("sys_rotation", false)) sysIconMask |= 8;
        if (Conf.flag("sys_dnd", false)) sysIconMask |= 16;
        if (Conf.flag("sys_vpn", true)) sysIconMask |= 32;
        // overlay 实例的可见性由 QShadeBar 按「展开 + qs_custom_v2」控制，reload 不能把它覆盖成 GONE
        if (!overlay) setVisibility(enabled ? VISIBLE : GONE);
        invalidate();
    }

    void setRightOnly(boolean v) { rightOnly = v; invalidate(); }

    void setKeyguard(boolean v) { keyguard = v; invalidate(); }

    /** 标记为控制中心顶部的 overlay 实例：不改可见性、不淡出左时间、不避让灵动岛、不画背景。 */
    void setOverlayMode(boolean v) {
        overlay = v;
        if (v) {
            rightOnly = false;
            keyguard = false;
            carrierText = "";
        }
        invalidate();
    }

    boolean isOverlayMode() { return overlay; }

    /** 控制中心 overlay 内容左右避让（px，正值=内容向内缩，避开 +/⏻ 按钮）。 */
    void setOverlayGuards(float left, float right) {
        float l = Math.max(0f, left), r = Math.max(0f, right);
        if (Math.abs(l - overlayGuardL) > 0.5f || Math.abs(r - overlayGuardR) > 0.5f) {
            overlayGuardL = l;
            overlayGuardR = r;
            invalidate();
        }
    }

    int getTintColor() { return tintColor; }

    float getDarkFraction() { return darkFraction; }

    /**
     * overlay 复用主状态栏的数据源：共享它的 StatusState/StatusCollector（主 bar 被系统隐藏/淡出时
     * 仍持续更新，且不重复注册第二套广播/电话/AppOps 监听）。必须在 attach 前或 attach 后调用均可。
     */
    void shareStateFrom(IosBarView src) {
        if (src == null || src == this || shareSource == src) return;
        shareSource = src;
        if (isAttachedToWindow()) bindSharedCollector();
    }

    private void bindSharedCollector() {
        IosBarView src = shareSource;
        if (src == null) return;
        if (shareListener == null) shareListener = this::invalidate;
        StatusCollector c = src.collector;
        if (c == null || c == collector) return;
        if (collector != null && ownCollector == null) {
            // 之前挂的是别的共享 collector：先摘掉监听
            try { collector.removeListener(shareListener); } catch (Throwable ignored) {}
        }
        if (ownCollector != null && ownCollector != c) {
            try { ownCollector.stop(); } catch (Throwable ignored) {}
            ownCollector = null;
        }
        collector = c;
        if (c != null) {
            try { c.addListener(shareListener); } catch (Throwable ignored) {}
        }
    }

    private void rebindSharedIfNeeded() {
        IosBarView src = shareSource;
        if (src != null && src.collector != null && src.collector != collector) {
            bindSharedCollector();
        }
    }

    void setCarrier(String s) {
        String n = s == null ? "" : s;
        if (!n.equals(carrierText)) {
            carrierText = n;
            invalidate();
        }
    }

    /** v4.36 真实控制中心顶部行：on=true 时左侧用 date、右侧用 carrier(+无 RAT 5G)；false 恢复原时间/制式。 */
    void setIos26Header(boolean on, String date, String carrier) {
        String nd = date == null ? "" : date.replace('\n', ' ').replace('\r', ' ').trim();
        String nc = carrier == null ? "" : carrier.replace('\n', ' ').replace('\r', ' ').trim();
        if (ios26Header == on && ios26Date.equals(nd) && ios26Carrier.equals(nc)) return;
        ios26Header = on;
        ios26Date = nd;
        ios26Carrier = nc;
        invalidate();
    }

    /** header 运营商文本：数据卡运营商去空 + HD；已含 HD 不重复，无则空（读共享的 StatusState）。 */
    String headerCarrier() {
        try {
            StatusState st = shareSource != null ? shareSource.state : state;
            if (st == null) return "";
            int idx = st.dataSim;
            if (idx < 0 || idx >= st.simCarrier.length) idx = 0;
            String c = st.simCarrier[idx];
            c = c == null ? "" : c.replace('\n', ' ').replace('\r', ' ').trim();
            if (c.isEmpty()) return "";
            if (c.toUpperCase(Locale.US).contains("HD")) return c;
            return c + "HD";
        } catch (Throwable t) {
            return "";
        }
    }

    void setIslandView(View v) {
        islandView = v;
        invalidate();
    }

    void setIslandWidthView(View v) {
        islandWidthView = new java.lang.ref.WeakReference<>(v);
    }

    void setContentCenterY(float y) {
        if (y > 0 && Math.abs(y - contentCenterY) > 0.5f) {
            contentCenterY = y;
            invalidate();
        }
    }

    float getTextU() {
        int h = baseHeight > 0 ? baseHeight : getHeight();
        int w = getWidth();
        if (h <= 0 || w <= 0) return 0f;
        int screenW = getRootView().getWidth();
        if (screenW <= 0) screenW = getResources().getDisplayMetrics().widthPixels;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float gapL = Math.max(0, loc[0]);
        float gapR = Math.max(0, screenW - loc[0] - w);
        boolean padded = gapL + gapR > 0 && gapL + gapR < screenW * 0.15f;
        float effW = padded ? w + gapL + gapR : w;
        return Math.min(h / 42f, Math.max(h / 54f, Math.max(1f, effW) / 419.3f));
    }

    float getLeftTextX() {
        float u = getTextU();
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        int screenW = getRootView().getWidth();
        if (screenW <= 0) screenW = getResources().getDisplayMetrics().widthPixels;
        int w = getWidth();
        float gapL = Math.max(0, loc[0]);
        float gapR = Math.max(0, screenW - loc[0] - w);
        boolean padded = gapL + gapR > 0 && gapL + gapR < screenW * 0.15f;
        float x = BarRenderer.INSET * u - (padded ? gapL : 0f);
        return Math.max(3f * u, x);
    }

    float getContentCenterY() {
        return baseCy > 0 ? baseCy : getHeight() / 2f;
    }

    int getForegroundColor() {
        if (colorMode == 1) return 0xFFFFFFFF;
        if (colorMode == 2) return 0xFF000000;
        boolean dark = darkFraction > 0.5f;
        if (tintColor != 0) {
            float lum = Color.luminance(tintColor);
            if (lum < 0.2f) dark = true;
            else if (lum > 0.8f) dark = false;
        }
        return dark ? 0xFF000000 : 0xFFFFFFFF;
    }

    /** 灵动岛左边界（本 View 坐标系）；未知返回 -1。 */
    float islandLeftInView() {
        try {
            updateIslandRect();
        } catch (Throwable ignored) {
        }
        return islandRect.isEmpty() ? -1f : islandRect.left;
    }

    /** Right edge of time + optional location arrow, in view coordinates. */
    float getLeftClusterRight() {
        int h = baseHeight > 0 ? baseHeight : getHeight();
        int w = getWidth();
        if (h <= 0 || w <= 0) return 0f;
        int screenW = getRootView().getWidth();
        if (screenW <= 0) screenW = getResources().getDisplayMetrics().widthPixels;
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float gapL = Math.max(0, loc[0]);
        float gapR = Math.max(0, screenW - loc[0] - w);
        boolean padded = gapL + gapR > 0 && gapL + gapR < screenW * 0.15f;
        float effW = padded ? w + gapL + gapR : w;
        float u = Math.min(h / 42f,
                Math.max(h / 54f, Math.max(1f, effW) / 419.3f));
        float timeX = BarRenderer.INSET * u - (padded ? gapL : 0f);
        if (timeX < 3f * u) timeX = 3f * u;
        timeX = Math.max(2f * u,
                timeX + Conf.number("sb_time_shift", 0, -24, 24) * u);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int clockWeight = Conf.number("sb_clock_weight", 0, 0, 900);
        paint.setTypeface(clockWeight >= 100 ? Fonts.variable(getContext(), clockWeight) : tfBold);
        paint.setTextSize(Conf.number("sb_clock_size", 17, 12, 24) * u);
        paint.setTextScaleX(1.046f);
        float tw = paint.measureText(state.time);
        float arrow = (state.locationActive && Conf.flag("sys_location", true))
                ? (4f + 12.6f) * u : 0f;
        return timeX + tw + arrow + 3.5f * u;
    }

    interface TintSource { void poll(IosBarView bar); }

    private TintSource tintSource;
    private long lastTintPoll;

    void setTintSource(TintSource s) {
        tintSource = s;
        lastTintPoll = 0L;
    }

    /** Re-read the system appearance at most every 60 ms, from onDraw. */
    private void pollTint() {
        TintSource s = tintSource;
        if (s == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTintPoll < 100L) return;
        lastTintPoll = now;
        try {
            s.poll(this);
        } catch (Throwable ignored) {
        }
    }

    /** 最近一次通知栏展开/收起的时间戳，用来锁住状态栏配色。 */
    private static volatile long sShadeAt;

    static void noteShadeActivity() {
        sShadeAt = android.os.SystemClock.uptimeMillis();
    }

    static long shadeAge() {
        long v = sShadeAt;
        return v == 0 ? Long.MAX_VALUE : android.os.SystemClock.uptimeMillis() - v;
    }

    int dbgFg() {
        return getForegroundColor();
    }

    private float dbgTa = 1f;

    float dbgTimeAlpha() {
        return dbgTa;
    }

    String dbgTime() {
        return state.time;
    }

    /** 灵动岛宽度（本 View 坐标系），未知返回 -1。 */
    float islandWidthInView() {
        try {
            updateIslandRect();
        } catch (Throwable ignored) {
        }
        return islandRect.isEmpty() ? -1f : islandRect.width();
    }

    private static long lastTintLog;

    void setTint(int color, float dark) {
        if (color == 0) return;
        if (color == tintColor && Math.abs(dark - darkFraction) < 0.01f) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTintLog > 300) {
            lastTintLog = now;
            IslandGlass.always("sbtint " + (overlay ? "shade" : (keyguard ? "kg" : "sb"))
                    + " #" + Integer.toHexString(color) + " d=" + dark);
        }
        tintColor = color;
        darkFraction = dark;
        // Do not inherit the system's dimming alpha: it turned the whole bar grey.
        setAlpha(1f);
        if (getVisibility() == VISIBLE) invalidate();
    }

    private Runnable fastTick, slowTick;
    private int slowCounter;

    void setFastTick(Runnable r) { fastTick = r; }

    void setSlowTick(Runnable r) { slowTick = r; }

    /** Cheap 100 ms repaint so an appearance change shows up immediately. */
    private final Runnable tintTick = new Runnable() {
        @Override public void run() {
            boolean hiddenOverlay = overlay && getVisibility() != VISIBLE;
            if (!hiddenOverlay) invalidate();
            Runnable r = fastTick;
            if (r != null) {
                try { r.run(); } catch (Throwable ignored) {}
            }
            Runnable s = slowTick;
            if (s != null && (++slowCounter % 2 == 0)) {
                try { s.run(); } catch (Throwable ignored) {}
            }
            postDelayed(this, hiddenOverlay ? 500 : 100);
        }
    };

    private int fastPoll;
    /** 下次可见时要补一次全量 refresh（不可见期间已跳过刷新）。 */
    private volatile boolean fullRefreshOnShow = true;

    private void syncNetType() {
        boolean nt = Conf.flag("nettype", true);
        if (nt != netType) {
            netType = nt;
            invalidate();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean sec = Conf.flag("clock_seconds", false);
            rebindSharedIfNeeded();
            if (collector != null) {
                if (getVisibility() != VISIBLE) {
                    // 总开关关 / 熄屏 / 锁屏时整条栏是 GONE：跳过每秒全量 refresh 与读配置，
                    // 但保留定时器，恢复可见时立刻补一次（见 onVisibilityChanged）。
                    fullRefreshOnShow = true;
                } else {
                    syncNetType();
                    boolean sharedNow = shareSource != null && collector == shareSource.collector;
                    boolean srcVisible = !sharedNow || shareSource.getVisibility() == VISIBLE;
                    if (fullRefreshOnShow) {
                        fullRefreshOnShow = false;
                        collector.refresh();
                    } else if (sharedNow && srcVisible) {
                        // 主状态栏正在每秒 refresh 共享的 state，overlay 不用重复刷新
                    } else if (sec && (++fastPoll % 4) != 0) {
                        collector.tickTime();
                    } else {
                        collector.refresh();
                    }
                }
            }
            long delay = sec ? 250 : 1000;
            // overlay 在 GONE 时没必要按秒/250ms 频繁唤醒；收起后回到 1s 一次
            if (overlay && getVisibility() != VISIBLE) delay = 1000;
            postDelayed(this, delay);
        }
    };

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE) {
            try { invalidate(); } catch (Throwable ignored) {}
            if (collector != null || shareSource != null) {
                // 立刻补一次 tick（其中会执行全量 refresh），不等下一个 1s 周期。
                removeCallbacks(tick);
                post(tick);
            }
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        IosBarView src = shareSource;
        StatusCollector shared = src != null ? src.collector : null;
        if (shared != null) {
            // overlay：复用主状态栏的 collector/state，不重复注册广播与监听
            shareListener = this::invalidate;
            collector = shared;
            try { shared.addListener(shareListener); } catch (Throwable ignored) {}
        } else {
            ownCollector = new StatusCollector(getContext(), state, this::invalidate);
            collector = ownCollector;
            ownCollector.start();
        }
        removeCallbacks(tick);
        postDelayed(tick, 1000);
        removeCallbacks(tintTick);
        postDelayed(tintTick, 100);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        removeCallbacks(tintTick);
        if (ownCollector != null) {
            try { ownCollector.stop(); } catch (Throwable ignored) {}
            ownCollector = null;
        } else if (collector != null && shareListener != null) {
            try { collector.removeListener(shareListener); } catch (Throwable ignored) {}
        }
        collector = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        try {
            drawBar(canvas);
        } catch (Throwable t) {
            Log.e("iOSBar", "draw failed", t);
        } finally {
            Runnable cb = onDrawn;
            if (cb != null) cb.run();
        }
    }

    private void updateIslandRect() {
        islandRect.setEmpty();
        // vivo keeps the live island width on StatusIconContainer.mAtomIslandWidth,
        // centred on the camera. This is the most reliable source.
        View icons = islandWidthView.get();
        if (icons != null) {
            try {
                java.lang.reflect.Field f = null;
                Class<?> c = icons.getClass();
                while (c != null && f == null) {
                    try { f = c.getDeclaredField("mAtomIslandWidth"); }
                    catch (Throwable ignored) { c = c.getSuperclass(); }
                }
                if (f != null) {
                    f.setAccessible(true);
                    float w = ((Number) f.get(icons)).floatValue();
                    int screenW = android.content.res.Resources.getSystem()
                            .getDisplayMetrics().widthPixels;
                    if (w > 0) {
                        int[] rb = new int[2];
                        getLocationOnScreen(rb);
                        islandRect.set(screenW / 2f - w / 2f - rb[0], 0,
                                screenW / 2f + w / 2f - rb[0], getHeight());
                        sIslandActive = w > screenW * 0.18f;
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (sIslandR > sIslandL && sIslandB > sIslandT) {
            int[] rb = new int[2];
            getLocationOnScreen(rb);
            islandRect.set(sIslandL - rb[0], sIslandT - rb[1],
                    sIslandR - rb[0], sIslandB - rb[1]);
        }
        if (islandView != null && islandView.isShown()
                && islandView.getWidth() > 0 && islandView.getHeight() > 0) {
            int[] rb = new int[2];
            int[] rv = new int[2];
            getLocationOnScreen(rb);
            islandView.getLocationOnScreen(rv);
            int w = islandView.getWidth();
            if (w >= getWidth() * 0.18f && w <= getWidth() * 0.80f) {
                islandRect.set(rv[0] - rb[0], rv[1] - rb[1],
                        rv[0] - rb[0] + w, rv[1] - rb[1] + islandView.getHeight());
            }
        }
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object obj = f.get(inst);
            if (!(obj instanceof List)) return;
            int[] rb = new int[2];
            getLocationOnScreen(rb);
            for (Object o : (List<?>) obj) {
                if (o instanceof View) {
                    // The capsule can be a child of another window root.
                    collectIsland((View) o, rb, 0);
                }
            }
        } catch (Throwable ignored) {
        }
        // vivo's capsule/island is a child view of the status bar, not a
        // separate window; walk the parent hierarchy as well.
        try {
            View parent = (View) getParent();
            if (parent != null) {
                int[] rb = new int[2];
                getLocationOnScreen(rb);
                collectIsland(parent, rb, 0);
            }
        } catch (Throwable ignored) {
        }
        if (islandRect.isEmpty() && barShifted) {
            // The island pushes the bar down while expanded; use a centered
            // safe zone even if the capsule view cannot be resolved.
            islandRect.set(getWidth() * 0.28f, 0,
                    getWidth() * 0.72f, getHeight());
        }
    }

    private void collectIsland(View v, int[] rb, int depth) {
        if (v == null || v == this || depth > 12) return;
        String cn = v.getClass().getName().toLowerCase();
        boolean named = cn.contains("capsule") || cn.contains("island");
        boolean big = v.isShown() && v.getWidth() >= getWidth() * 0.25f
                && v.getWidth() <= getWidth() * 0.80f
                && v.getHeight() >= getHeight() * 0.45f;
        if (big && !named) {
            int[] rv = new int[2];
            v.getLocationOnScreen(rv);
            float cx = rv[0] - rb[0] + v.getWidth() / 2f;
            big = Math.abs(cx - getWidth() / 2f) < getWidth() * 0.12f;
        }
        if ((named || big) && v.isShown() && v.getWidth() > 0 && v.getHeight() > 0) {
            int[] rv = new int[2];
            v.getLocationOnScreen(rv);
            android.graphics.RectF r = new android.graphics.RectF(
                    rv[0] - rb[0], rv[1] - rb[1],
                    rv[0] - rb[0] + v.getWidth(), rv[1] - rb[1] + v.getHeight());
            if (v.getWidth() >= getWidth() * 0.18f && v.getWidth() <= getWidth() * 0.80f) {
                islandRect.union(r);
                return;
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectIsland(g.getChildAt(i), rb, depth + 1);
            }
        }
    }

    static volatile long lastDrawAt;
    private static long lastOverlayLog;

    private void drawBar(Canvas canvas) {
        lastDrawAt = android.os.SystemClock.uptimeMillis();
        if (!enabled) return;
        // AOD / 息屏已确认时不画，留着上一帧会被熄屏显示照出来
        if (IosStatusBar.screenOffConfirmed()) return;
        pollTint();
        int h = getHeight();
        int w = getWidth();
        if (h <= 0 || w <= 0) return;
        if (baseHeight <= 0 || baseWidth != w) {
            baseHeight = h;
            baseWidth = w;
        }
        if (overlay) {
            // overlay 定位在 vivo 控制中心状态栏行上（QShadeBar 用 translationY 定位）：
            // 不做主状态栏那套 baseLayoutY 位移补偿，也不重置 translationY。
            baseHeight = h;
            baseWidth = w;
            barShifted = false;
        } else {
            int[] ploc = new int[2];
            getLocationOnScreen(ploc);
            int actualLayoutY = ploc[1] - Math.round(getTranslationY());
            if (baseLayoutY == Integer.MIN_VALUE) baseLayoutY = actualLayoutY;
            float desired = baseLayoutY - actualLayoutY;
            if (Math.abs(getTranslationY() - desired) > 0.5f) {
                setTranslationY(desired);
            }
            barShifted = h != baseHeight || Math.abs(actualLayoutY - baseLayoutY) > 1;
        }
        int layoutH = baseHeight;

        int fg;
        boolean dark;
        if (overlay) {
            // 控制中心背景是深灰（截图 fg=#ff000000 黑字看不清）：控制中心里固定白字白图标
            fg = 0xFFFFFFFF;
            dark = false;
        } else if (colorMode == 1) {
            fg = 0xFFFFFFFF;
            dark = false;
        } else if (colorMode == 2) {
            fg = 0xFF000000;
            dark = true;
        } else {
            // iOS uses pure black/white glyphs; never inherit the app's dimmed
            // grey tint. Only the dark/light decision comes from SystemUI.
            dark = darkFraction > 0.5f;
            if (tintColor != 0) {
                float lum = Color.luminance(tintColor);
                if (lum < 0.2f) dark = true;
                else if (lum > 0.8f) dark = false;
            }
            fg = dark ? 0xFF000000 : 0xFFFFFFFF;
        }

        int screenW = getRootView().getWidth();
        if (screenW <= 0) screenW = getResources().getDisplayMetrics().widthPixels;
        // The host may pad the status bar for curved edges. If the view covers
        // most of the screen, treat the gap as padding and draw against the
        // full screen; a genuinely narrow window (split screen) is left alone.
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        float gapL = Math.max(0, loc[0]);
        float gapR = Math.max(0, screenW - loc[0] - w);
        boolean padded = gapL + gapR > 0 && gapL + gapR < screenW * 0.15f;
        float insetL = padded ? gapL : 0f;
        float insetR = padded ? gapR : 0f;
        float effW = padded ? w + gapL + gapR : w;
        // Scale like the 1216-wide design, clamped so the bar always fits.
        float uw = Math.max(1f, effW) / 419.3f;
        float u = Math.min(layoutH / 42f,
                Math.max(layoutH / 54f, uw));

        // overlay 强制透明背景（bg 设置只给主状态栏用），免得在黑底/渐变上再叠一层
        BarStyle style = BarStyle.ofStatusBar(layoutH, netType, overlay ? 0 : bgMode, fg, dark);
        style.u = u;
        if (overlay) {
            // overlay 避让 +/⏻：正值向内缩，insetLeft/insetRight 取负号才能把内容推离边缘
            style.insetLeft = insetL - overlayGuardL;
            style.insetRight = insetR - overlayGuardR;
        } else {
            style.insetLeft = insetL;
            style.insetRight = insetR;
        }
        float[] vOffs = {0f, 1.5f, 3f, -1.5f};
        boolean islandShown = !overlay && (sIslandActive || (islandView != null && islandView.isShown()
                && islandView.getWidth() > 0));
        float cyBase = this.baseCy > 0 ? this.baseCy : layoutH / 2f + 0.7f * u;
        if (overlay) {
            if (contentCenterY > 0) {
                this.baseCy = contentCenterY;
                cyBase = contentCenterY;
            }
        } else if (!islandShown && contentCenterY > 0) {
            this.baseCy = contentCenterY;
            cyBase = contentCenterY;
        }
        style.contentCenterY = cyBase + vOffs[Math.max(0, Math.min(3, vAlign))] * u;
        style.timeX = timeX;
        // 电量数字字重：0 = 跟时钟一致（SF Pro Bold）
        int bw = Conf.number("battery_weight", 0, 0, 900);
        style.batteryTf = bw >= 300 ? Fonts.variable(getContext(), bw) : null;
        // 时钟字重：0 = 保持现有 SF Pro Bold；>=100 用 InterVariable 任意字重
        int cw = Conf.number("sb_clock_weight", 0, 0, 900);
        style.clockTf = cw >= 100 ? Fonts.variable(getContext(), cw) : null;
        style.sysIconMask = sysIconMask;
        style.rightOnly = !overlay && rightOnly;
        style.ios26Header = ios26Header;
        style.dateText = ios26Date == null ? "" : ios26Date;
        style.carrierText = ios26Carrier == null ? "" : ios26Carrier;
        // Keyguard uses the collector's dual-SIM operator name joined by '|'.
        style.carrier = keyguard ? (state.carrier == null ? "" : state.carrier) : carrierText;
        if (!keyguard) {
            if (overlay) {
                // 控制中心顶部左时间必须始终可见（主栏是随遮罩淡出，overlay 不能跟着淡）
                style.timeAlpha = 1f;
                dbgTa = 1f;
                style.debug = "";
            } else {
                float f = IosStatusBar.shadeFraction();
                style.timeAlpha = 1f - Math.max(0f, Math.min(1f, f / 0.25f));
                dbgTa = style.timeAlpha;
                style.debug = IosStatusBar.debug;
            }
        }
        if (!keyguard) {
            if (overlay) {
                // overlay 不避让原子岛（控制中心顶部没有岛），避免信号组被误隐藏
                style.avoid = null;
            } else {
                updateIslandRect();
                if (islandRect.isEmpty()) {
                    style.avoid = null;
                } else {
                    // 玻璃描边/光晕比触摸区略宽，左右各留 2u，别让信号贴着岛边露半截
                    float pad = 2f * u;
                    avoidRect.set(islandRect.left - pad, islandRect.top,
                            islandRect.right + pad, islandRect.bottom);
                    style.avoid = avoidRect;
                }
            }
        } else {
            style.avoid = null;
        }
        // Keep glyphs opaque even if the app dims its own status bar icons.
        if (colorMode == 0 && getAlpha() < 1f) setAlpha(1f);
        if (overlay) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastOverlayLog > 3000L) {
                lastOverlayLog = now;
                IslandGlass.always("shadebar draw w=" + w + " h=" + layoutH
                        + " loc=" + loc[0] + "," + loc[1]
                        + " fg=#" + Integer.toHexString(fg)
                        + " dark=" + dark + " u=" + (Math.round(u * 100f) / 100f)
                        + " avoid=" + (style.avoid == null ? "null" : "on"));
            }
        }
        StatusState st = shareSource != null ? shareSource.state : state;
        BarRenderer.drawBar(canvas, w, style, st, tf, tfBold);
    }
}
