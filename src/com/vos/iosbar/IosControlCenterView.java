package com.vos.iosbar;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.PathInterpolator;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Alone 风格仿 iOS 26 控制中心全屏面板（v4.38）。
 *
 * <p>由 {@link QShadeBar} 在 {@code cc_layout=alone}（默认）+ 真实控制中心展开时挂到
 * NotificationShadeWindowView（MATCH_PARENT、z3900）；背景 = IosCC.captureBackdrop 真实屏幕模糊；
 * 数据/动作全部走 {@link IosCC}。布局按目标 384×853dp：顶部日期/运营商/信号/WiFi/电池与 +/⏻；
 * Hero 左音乐卡 + 右蜂窝/WLAN 浅玻璃胶囊；左两竖滑块 + 右录制/静音 + 蓝牙胶囊；下方 4+4 圆钮网格；
 * 右侧三枚迷你图标（心/天线/房子）。单页、无翻页、上滑收起。</p>
 */
final class IosControlCenterView extends View {
    private static final String TAG = "iOSBar";

    // ---- palette ----
    private static final int COLOR_BG_TOP = 0xFF14121B;
    private static final int COLOR_BG_BOTTOM = 0xFF0D0E15;
    private static final int COLOR_CARD_DARK = 0x4D0B0B10;
    private static final int COLOR_CARD_BORDER = 0x40FFFFFF;
    private static final int COLOR_DARK_GLASS = 0x400A0A0E;
    private static final int COLOR_DARK_BORDER = 0x4DFFFFFF;
    private static final int COLOR_LIGHT_GLASS = 0xE6FFFFFF;
    private static final int COLOR_LIGHT_BORDER = 0x99FFFFFF;
    private static final int COLOR_TRACK = 0x3D0A0A0E;
    private static final int COLOR_TRACK_BORDER = 0x4DFFFFFF;
    private static final int COLOR_FILL = 0xE6FFFFFF;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_DARK_TEXT = 0xFF111113;
    private static final int COLOR_SUB_TEXT = 0xFF6B6B70;
    private static final int COLOR_DARK_ICON = 0xFF1B1B1E;

    private static final int ACCENT_RED = 0xFFFF453A;
    private static final int ACCENT_YELLOW = 0xFFFFD60A;
    private static final int ACCENT_GREEN = 0xFF30D158;
    private static final int ACCENT_BLUE = 0xFF0A84FF;
    private static final int ACCENT_PURPLE = 0xFFBF5AF2;
    private static final int ACCENT_PINK = 0xFFFF375F;

    private static final int KIND_BTN = 0;
    private static final int KIND_TOP_BTN = 1;
    private static final int KIND_PILL = 2;
    private static final int KIND_MEDIA_BTN = 3;
    private static final int KIND_SLIDER = 4;
    private static final int KIND_AIRPLAY = 5;
    private static final int KIND_SIDE = 6;

    private static final long SLIDER_SEND_GAP_MS = 60L;
    private static final long PENDING_MS = 750L;
    private static final float SWIPE_CLOSE_DP = 36f;
    private static final float SWIPE_CLOSE_RATIO = 1.2f;

    private static final class Item {
        int kind;
        String id;
        String icon;
        float l, t, r, b, cx, cy, rad;

        Item(int kind, String id) {
            this.kind = kind;
            this.id = id;
        }
    }

    private final IosCC cc;
    private final float d;
    private final float touchSlop;
    private final Typeface tfSemi;
    private final Typeface tfRegular;
    private final Typeface tfBold;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint bgBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final PorterDuffColorFilter filterWhite =
            new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);
    private final PorterDuffColorFilter filterDark =
            new PorterDuffColorFilter(COLOR_DARK_ICON, PorterDuff.Mode.SRC_IN);
    private final HashMap<Integer, PorterDuffColorFilter> tintFilters = new HashMap<>();
    private final Path clipPath = new Path();
    private final Path tmpPath = new Path();
    private final RectF tmpRect = new RectF();
    private final RectF tmpDst = new RectF();
    private final RectF srcRect = new RectF();
    private final Rect srcInt = new Rect();
    private final RectF cardMusic = new RectF();
    private final List<Item> items = new ArrayList<>();
    private final HashMap<String, Bitmap> iconCache = new HashMap<>();
    private final HashSet<String> iconMissing = new HashSet<>();

    private LinearGradient bgShader;
    private LinearGradient topScrimShader;
    private LinearGradient bottomScrimShader;
    private RadialGradient glowBlue;
    private RadialGradient glowOrange;
    private RadialGradient glowPurple;
    private RadialGradient glowPink;
    private Bitmap backdrop;
    private int backdropRetries;

    private int lastW, lastH;
    private float lastTopInset = -1f;
    private float topInset;
    private float heroTop, mediaCy;

    // ---- state ----
    private boolean shown;
    private float showT = 1f;
    private ValueAnimator showAnim;
    private float collapseLift;
    private float downX, downY, lastX, lastY;
    private int activePointerId = -1;
    private boolean gestureMoved, collapsing;
    private Item pressedTarget;
    private float pressT;
    private ValueAnimator pressAnim;
    private Item pulseTarget;
    private long pulseStart;
    private Item sliderTarget;
    private boolean sliderDragging;
    private float sliderValue;
    private long lastSliderSendAt;
    private int pendingBrightness = -1, pendingVolume = -1;
    private long pendingBrightnessUntil, pendingVolumeUntil;
    private long lastErrAt;
    private String lastErr = "";

    private final IosCC.Listener ccListener = new IosCC.Listener() {
        @Override public void onIosCCChanged() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                postInvalidateOnAnimation();
            } else {
                post(() -> {
                    try {
                        invalidate();
                    } catch (Throwable ignored) {
                    }
                });
            }
        }
    };

    IosControlCenterView(Context ctx) {
        super(ctx);
        IosCC tmp = null;
        try {
            tmp = IosCC.get(ctx);
        } catch (Throwable t) {
            logErr("get " + t);
        }
        cc = tmp;
        d = Math.max(1f, ctx.getResources().getDisplayMetrics().density);
        int slop = 8;
        try {
            slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        } catch (Throwable ignored) {
        }
        touchSlop = Math.max(10f * d, slop);
        Typeface semi = null;
        try {
            semi = Fonts.semibold(ctx);
        } catch (Throwable ignored) {
        }
        tfSemi = semi != null ? semi : Typeface.create("sans-serif-medium", Typeface.NORMAL);
        tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        Typeface bold = null;
        try {
            bold = Fonts.bold(ctx);
        } catch (Throwable ignored) {
        }
        tfBold = bold != null ? bold : Typeface.DEFAULT_BOLD;
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        textPaint.setTextAlign(Paint.Align.LEFT);
        bgBitmapPaint.setFilterBitmap(true);
        setClickable(true);
        setFocusable(true);
        setFocusableInTouchMode(false);
        setBackground(null);
        setContentDescription("控制中心");
    }

    // ------------------------------------------------------------------ public lifecycle (QShadeBar)

    void setTopInset(int px) {
        float v = Math.max(0, px);
        if (Math.abs(v - topInset) < 0.5f) return;
        topInset = v;
        lastTopInset = -1f;
        if (getWidth() > 0 && getHeight() > 0) {
            try {
                rebuildLayout(getWidth(), getHeight());
            } catch (Throwable t) {
                logErr("layout " + t);
            }
        }
        invalidate();
    }

    /** QShadeBar 显示 Alone 视图时调用：启动 IosCC、抓背景（真实屏幕优先）、入场动画。 */
    void onShown() {
        if (shown) return;
        shown = true;
        try {
            if (cc != null) {
                cc.setListener(ccListener);
                cc.start();
                cc.refresh();
            }
        } catch (Throwable t) {
            logErr("start " + t);
        }
        backdropRetries = 0;
        loadBackdrop();
        startShowAnim();
        postInvalidateOnAnimation();
        try {
            IslandGlass.always("ioscc ui show alone v438 bd=" + (backdrop != null ? 1 : 0));
        } catch (Throwable ignored) {
        }
    }

    /** QShadeBar 隐藏/收起/关闭/熄屏时调用：停止 IosCC、复位触摸/动画/背景。 */
    void onHidden() {
        boolean was = shown;
        shown = false;
        ValueAnimator oldShow = showAnim;
        showAnim = null;
        cancelAnim(oldShow);
        ValueAnimator oldPress = pressAnim;
        pressAnim = null;
        cancelAnim(oldPress);
        pressedTarget = null;
        pulseTarget = null;
        pressT = 0f;
        sliderDragging = false;
        sliderTarget = null;
        collapsing = false;
        collapseLift = 0f;
        activePointerId = -1;
        gestureMoved = false;
        backdrop = null;
        showT = 1f;
        try {
            if (cc != null) cc.stop();
        } catch (Throwable t) {
            logErr("stop " + t);
        }
        if (was) {
            try {
                IslandGlass.always("ioscc ui hide alone v438");
            } catch (Throwable ignored) {
            }
        }
        postInvalidateOnAnimation();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        try {
            if (cc != null) {
                cc.setListener(ccListener);
                if (shown) cc.start();
            }
        } catch (Throwable t) {
            logErr("attach " + t);
        }
    }

    @Override protected void onDetachedFromWindow() {
        shown = false;
        ValueAnimator oldShow = showAnim;
        showAnim = null;
        cancelAnim(oldShow);
        ValueAnimator oldPress = pressAnim;
        pressAnim = null;
        cancelAnim(oldPress);
        pressedTarget = null;
        pulseTarget = null;
        sliderDragging = false;
        sliderTarget = null;
        collapsing = false;
        collapseLift = 0f;
        activePointerId = -1;
        backdrop = null;
        try {
            if (cc != null) {
                cc.setListener(null);
                cc.stop();
            }
        } catch (Throwable t) {
            logErr("detach " + t);
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        try {
            rebuildLayout(w, h);
        } catch (Throwable t) {
            logErr("size " + t);
        }
        invalidate();
    }

    /** 真实屏幕截屏优先（IosCC.noteShade 预抓/最多等 55ms），失败回退壁纸/深色渐变。 */
    private void loadBackdrop() {
        Bitmap bm = null;
        long t0 = SystemClock.uptimeMillis();
        try {
            if (cc != null) bm = cc.captureBackdrop(96);
        } catch (Throwable t) {
            logErr("backdrop " + t);
        }
        if (bm != null && (bm.isRecycled() || bm.getWidth() <= 0 || bm.getHeight() <= 0)) bm = null;
        backdrop = bm;
        long dt = SystemClock.uptimeMillis() - t0;
        try {
            IslandGlass.always("ioscc ui backdrop="
                    + (bm == null ? "null" : (bm.getWidth() + "x" + bm.getHeight()))
                    + " ms=" + dt);
        } catch (Throwable ignored) {
        }
        invalidate();
        if (bm == null && shown && backdropRetries < 2) {
            backdropRetries++;
            postDelayed(() -> {
                if (shown) {
                    try { loadBackdrop(); } catch (Throwable ignored) {}
                }
            }, 380L);
        }
    }

    // ------------------------------------------------------------------ layout

    private void rebuildLayout(int w, int h) {
        if (w <= 0 || h <= 0) return;
        lastW = w;
        lastH = h;
        lastTopInset = topInset;
        items.clear();
        pressedTarget = null;
        pulseTarget = null;
        sliderTarget = null;
        sliderDragging = false;

        float m = 24f * d;
        float cg = 10f * d;
        float colW = (w - 2f * m - 3f * cg) / 4f;
        if (colW < 40f * d) {
            cg = Math.max(4f * d, (w - 2f * m) / 12f);
            colW = Math.max(28f * d, (w - 2f * m - 3f * cg) / 4f);
        }
        float span = colW + cg;
        float[] colCx = new float[4];
        for (int i = 0; i < 4; i++) colCx[i] = m + colW / 2f + i * span;
        float rightL = m + 2f * span;
        float rightR = w - m;
        float gd = 60f * d;
        float heroH = 166f * d;
        heroTop = 136f * d;
        cardMusic.set(m, heroTop, m + 2f * colW + cg, heroTop + heroH);

        // 顶部 + / 电源
        addButton(items, KIND_TOP_BTN, "top_plus", "", 48f * d, 43f * d, 15f * d);
        addButton(items, KIND_TOP_BTN, "top_power", "", w - 48f * d, 43f * d, 15f * d);

        // 右侧三枚迷你图标（列表放前面，hitTest 逆序时让 pill/网格优先；绘制最后覆盖）
        float scx = w - 16f * d;
        addButton(items, KIND_SIDE, "side_heart", "", scx, 362f * d, 12f * d);
        addButton(items, KIND_SIDE, "side_antenna", "", scx, 426f * d, 12f * d);
        addButton(items, KIND_SIDE, "side_house", "", scx, 484f * d, 12f * d);

        // Hero 右列浅色胶囊：蜂窝 / WLAN（高 70dp，间距 14dp）
        float pillH = 70f * d;
        float pillGap = 14f * d;
        addPill(items, "pill_cellular", "cellular", rightL, heroTop, rightR, heroTop + pillH);
        addPill(items, "pill_wifi", "wifi", rightL, heroTop + pillH + pillGap,
                rightR, heroTop + 2f * pillH + pillGap);

        // 音乐媒体按钮（图标无圆底；约 45dp 间距）+ 右上 airplay
        mediaCy = heroTop + 134f * d;
        float mcx = cardMusic.centerX();
        float mstep = 45f * d;
        float mrad = 22f * d;
        addMediaButton(items, "media_prev", "backward", mcx - mstep, mediaCy, mrad);
        addMediaButton(items, "media_play", "play", mcx, mediaCy, mrad);
        addMediaButton(items, "media_next", "forward", mcx + mstep, mediaCy, mrad);
        addButton(items, KIND_AIRPLAY, "media_airplay", "", cardMusic.right - 40f * d,
                heroTop + 40f * d, 15f * d);

        // 左两竖滑块（66×150dp，间距 12dp）
        float sliderW = Math.min(66f * d, colW);
        float sliderH = 150f * d;
        float sliderGap = 12f * d;
        float sTop = 315f * d;
        float sBot = sTop + sliderH;
        addSlider(items, "brightness", "sun", m, sTop, m + sliderW, sBot);
        addSlider(items, "volume", "speaker", m + sliderW + sliderGap, sTop,
                m + 2f * sliderW + sliderGap, sBot);

        // 右录制 / 静音圆钮（60dp，中心 y=345dp）
        addButton(items, KIND_BTN, "record", "", colCx[2], 345f * d, gd / 2f);
        addButton(items, KIND_BTN, "silent", "silent", colCx[3], 345f * d, gd / 2f);

        // 蓝牙胶囊（高 70dp，y=396..466dp）
        float btTop = 396f * d;
        addPill(items, "pill_bluetooth", "bluetooth", rightL, btTop, rightR, btTop + pillH);

        // Row5（中心 y=521dp）：手电筒 / 自动亮度 / 省电 / 旋转锁定
        addButton(items, KIND_BTN, "flashlight", "flashlight", colCx[0], 522f * d, gd / 2f);
        addButton(items, KIND_BTN, "autobrightness", "sun", colCx[1], 522f * d, gd / 2f);
        addButton(items, KIND_BTN, "lowpower", "lowpower", colCx[2], 522f * d, gd / 2f);
        addButton(items, KIND_BTN, "rotation", "rotation", colCx[3], 522f * d, gd / 2f);

        // Row6（中心 y=596dp）：飞行模式 / 深色对比 / 屏幕镜像 / 专注
        addButton(items, KIND_BTN, "airplane", "airplane", colCx[0], 600f * d, gd / 2f);
        addButton(items, KIND_BTN, "contrast", "", colCx[1], 600f * d, gd / 2f);
        addButton(items, KIND_BTN, "mirroring", "mirroring", colCx[2], 600f * d, gd / 2f);
        addButton(items, KIND_BTN, "moon", "moon", colCx[3], 600f * d, gd / 2f);

        // shaders
        bgShader = new LinearGradient(0f, 0f, 0f, h, COLOR_BG_TOP, COLOR_BG_BOTTOM,
                Shader.TileMode.CLAMP);
        topScrimShader = new LinearGradient(0f, 0f, 0f, Math.max(1f, 170f * d),
                0x66000000, 0x00000000, Shader.TileMode.CLAMP);
        bottomScrimShader = new LinearGradient(0f, Math.max(0f, h - 220f * d), 0f, h,
                0x00000000, 0x3A000000, Shader.TileMode.CLAMP);
        float maxDim = Math.max(w, h);
        glowBlue = new RadialGradient(w * 0.20f, h * 0.16f, maxDim * 0.62f,
                0x66405BFF, 0x00000000, Shader.TileMode.CLAMP);
        glowOrange = new RadialGradient(w * 0.86f, h * 0.48f, maxDim * 0.60f,
                0x55FF7A4D, 0x00000000, Shader.TileMode.CLAMP);
        glowPurple = new RadialGradient(w * 0.55f, h * 0.90f, maxDim * 0.58f,
                0x447C6BFF, 0x00000000, Shader.TileMode.CLAMP);
        glowPink = new RadialGradient(w * 0.12f, h * 0.74f, maxDim * 0.50f,
                0x3DFF5E8A, 0x00000000, Shader.TileMode.CLAMP);
    }

    private static void addButton(List<Item> list, int kind, String id, String icon,
                                  float cx, float cy, float rad) {
        Item it = new Item(kind, id);
        it.icon = icon;
        it.cx = cx;
        it.cy = cy;
        it.rad = rad;
        it.l = cx - rad;
        it.r = cx + rad;
        it.t = cy - rad;
        it.b = cy + rad;
        list.add(it);
    }

    private static void addMediaButton(List<Item> list, String id, String icon,
                                       float cx, float cy, float rad) {
        addButton(list, KIND_MEDIA_BTN, id, icon, cx, cy, rad);
    }

    private static void addPill(List<Item> list, String id, String icon,
                                float l, float t, float r, float b) {
        Item it = new Item(KIND_PILL, id);
        it.icon = icon;
        it.l = l;
        it.t = t;
        it.r = r;
        it.b = b;
        it.cx = (l + r) / 2f;
        it.cy = (t + b) / 2f;
        it.rad = Math.min((r - l) / 2f, (b - t) / 2f);
        list.add(it);
    }

    private static void addSlider(List<Item> list, String id, String icon,
                                  float l, float t, float r, float b) {
        Item it = new Item(KIND_SLIDER, id);
        it.icon = icon;
        it.l = l;
        it.t = t;
        it.r = r;
        it.b = b;
        it.cx = (l + r) / 2f;
        it.cy = (t + b) / 2f;
        it.rad = Math.min((r - l) / 2f, (b - t) / 2f);
        list.add(it);
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onDraw(Canvas canvas) {
        try {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (w != lastW || h != lastH || Math.abs(topInset - lastTopInset) > 0.5f) {
                rebuildLayout(w, h);
            }
            long now = SystemClock.uptimeMillis();
            int outer = canvas.save();
            if (showT < 0.999f) {
                int a = (int) (255f * clamp01(showT));
                canvas.saveLayerAlpha(0f, 0f, (float) w, (float) h, a);
                float sc = 0.96f + 0.04f * clamp01(showT);
                canvas.scale(sc, sc, w / 2f, h / 2f);
            }
            drawBackground(canvas, w, h);
            drawHeader(canvas, w, h);
            int lift = canvas.save();
            if (Math.abs(collapseLift) > 0.5f) canvas.translate(0f, collapseLift);
            drawMusicCard(canvas);
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                switch (it.kind) {
                    case KIND_SIDE:
                        break; // 迷你图标最后画（盖在胶囊/网格之上）
                    case KIND_TOP_BTN:
                        drawTopButton(canvas, it, now);
                        break;
                    case KIND_PILL:
                        drawPill(canvas, it, now);
                        break;
                    case KIND_MEDIA_BTN:
                        drawMediaButton(canvas, it, now);
                        break;
                    case KIND_AIRPLAY:
                        drawAirplay(canvas, it, now);
                        break;
                    case KIND_SLIDER:
                        drawSlider(canvas, it, now);
                        break;
                    case KIND_BTN:
                    default:
                        drawCircleButton(canvas, it, now);
                        break;
                }
            }
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                if (it.kind == KIND_SIDE) drawSideMini(canvas, it, now);
            }
            canvas.restoreToCount(lift);
            canvas.restoreToCount(outer);
            if (pulseTarget != null) {
                if (now - pulseStart <= 170L) postInvalidateOnAnimation();
                else pulseTarget = null;
            }
        } catch (Throwable t) {
            logErr("draw " + t);
        }
    }

    private void drawBackground(Canvas canvas, int w, int h) {
        fillPaint.setShader(bgShader);
        fillPaint.setColor(COLOR_BG_TOP);
        fillPaint.setAlpha(255);
        canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
        fillPaint.setShader(null);

        boolean hasBd = false;
        try {
            Bitmap bd = backdrop;
            if (bd != null && !bd.isRecycled() && bd.getWidth() > 0 && bd.getHeight() > 0) {
                float bw = bd.getWidth(), bh = bd.getHeight();
                float sc = Math.max(w / bw, h / bh);
                float sw = w / sc, sh = h / sc;
                float sl = (bw - sw) / 2f;
                float st = (bh - sh) / 2f;
                srcInt.set((int) Math.floor(sl), (int) Math.floor(st),
                        (int) Math.ceil(sl + sw), (int) Math.ceil(st + sh));
                if (srcInt.left < 0) srcInt.left = 0;
                if (srcInt.top < 0) srcInt.top = 0;
                if (srcInt.right > (int) bw) srcInt.right = (int) bw;
                if (srcInt.bottom > (int) bh) srcInt.bottom = (int) bh;
                tmpDst.set(0f, 0f, (float) w, (float) h);
                bgBitmapPaint.setAlpha(255);
                canvas.drawBitmap(bd, srcInt, tmpDst, bgBitmapPaint);
                // Alone 目标：真实屏幕模糊透出，暗化约 0x40000000
                fillPaint.setColor(0x40000000);
                canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                fillPaint.setAlpha(255);
                hasBd = true;
            }
        } catch (Throwable ignored) {
            hasBd = false;
        }
        if (!hasBd) {
            try {
                if (glowBlue != null) {
                    fillPaint.setShader(glowBlue);
                    canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                }
                if (glowOrange != null) {
                    fillPaint.setShader(glowOrange);
                    canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                }
                if (glowPurple != null) {
                    fillPaint.setShader(glowPurple);
                    canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                }
                if (glowPink != null) {
                    fillPaint.setShader(glowPink);
                    canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                }
            } catch (Throwable ignored) {
            }
            fillPaint.setShader(null);
        }
        if (topScrimShader != null) {
            fillPaint.setShader(topScrimShader);
            canvas.drawRect(0f, 0f, (float) w, Math.min(h, 170f * d), fillPaint);
        }
        if (bottomScrimShader != null) {
            fillPaint.setShader(bottomScrimShader);
            canvas.drawRect(0f, Math.max(0f, h - 220f * d), (float) w, (float) h, fillPaint);
        }
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
    }

    private void drawHeader(Canvas canvas, int w, int h) {
        float right = w - 24f * d;
        String carrier = safeCarrierLabel();
        float cw = 0f;
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(12f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        if (!carrier.isEmpty()) {
            String cShow = ellipsize(textPaint, carrier, Math.max(48f * d, w * 0.45f));
            cw = textPaint.measureText(cShow);
            float cBase = 82f * d - (textPaint.ascent() + textPaint.descent()) / 2f;
            canvas.drawText(cShow, right, cBase, textPaint);
        }
        // 日期（含农历）：17dp semibold 白；不让位给右侧运营商/状态区
        String date = safeDateHeader();
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(17f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        float dateX = 28f * d;
        float dateMaxW = Math.max(80f * d,
                w - 28f * d - 24f * d - Math.max(cw, 112f * d) - 10f * d);
        String dShow = ellipsize(textPaint, date, dateMaxW);
        float dBase = 100f * d - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(dShow, dateX, dBase, textPaint);

        drawRightStatus(canvas, w, 112f * d);
    }

    /** 右上 信号 4 柱 + WiFi + 白色电池（内嵌深色百分比数字；充电绿色）；不画定位箭头。 */
    private void drawRightStatus(Canvas canvas, int w, float cy) {
        float right = w - 24f * d;
        int pct = clampInt(safeBatteryPercent(), 0, 100);
        boolean charging = safeBatteryCharging();
        float batW = 26f * d, batH = 13f * d, nubW = 2f * d, nubH = 5f * d;
        float bodyR = right - nubW;
        float bodyL = bodyR - batW;
        int bodyColor = charging ? ACCENT_GREEN : 0xF7FFFFFF;
        int digitColor = charging ? COLOR_TEXT : 0xFF1B1B1D;
        fillPaint.setShader(null);
        // nub
        fillPaint.setColor(withAlpha(bodyColor, charging ? 0.9f : 0.72f));
        tmpRect.set(right - nubW, cy - nubH / 2f, right, cy + nubH / 2f);
        canvas.drawRoundRect(tmpRect, 1.2f * d, 1.2f * d, fillPaint);
        // body（实心白/绿圆角胶囊 + 内嵌百分比数字）
        fillPaint.setColor(bodyColor);
        tmpRect.set(bodyL, cy - batH / 2f, bodyR, cy + batH / 2f);
        canvas.drawRoundRect(tmpRect, 3.8f * d, 3.8f * d, fillPaint);
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(11f * d);
        textPaint.setColor(digitColor);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.CENTER);
        String ps = String.valueOf(pct);
        float base = cy - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(ps, (bodyL + bodyR) / 2f, base, textPaint);
        textPaint.setTextAlign(Paint.Align.LEFT);

        // WiFi（17dp；开启亮/未连略暗/关 .55）
        float wifiSize = 17f * d;
        float wifiR = bodyL - 6f * d;
        float wifiL = wifiR - wifiSize;
        boolean wifiOn = safeWifiOn();
        boolean wifiConn = safeWifiConnected();
        float wfA = wifiOn ? (wifiConn ? 0.96f : 0.78f) : 0.55f;
        drawIcon(canvas, "wifi", (wifiL + wifiR) / 2f, cy, wifiSize, COLOR_TEXT, wfA);
        // 信号 4 柱
        float barW = 3f * d, barGap = 2f * d;
        float totalW = 4f * barW + 3f * barGap;
        float sigR = wifiL - 6f * d;
        float sigL = sigR - totalW;
        int level = clampInt(safeSignalLevel(), 0, 4);
        float[] hs = {5f, 8f, 11f, 14f};
        float bottom = cy + 7f * d;
        for (int i = 0; i < 4; i++) {
            float bh = hs[i] * d;
            float l = sigL + i * (barW + barGap);
            fillPaint.setColor(withAlpha(COLOR_TEXT, i < level ? 0.96f : 0.30f));
            tmpRect.set(l, bottom - bh, l + barW, bottom);
            canvas.drawRoundRect(tmpRect, 1.5f * d, 1.5f * d, fillPaint);
        }
        fillPaint.setAlpha(255);
    }

    private void drawMusicCard(Canvas canvas) {
        drawDarkGlass(canvas, cardMusic, 28f * d, COLOR_CARD_DARK, COLOR_CARD_BORDER);

        boolean avail = safeMediaAvailable();
        Bitmap art = avail ? safeMediaArtwork() : null;
        float coverL = cardMusic.left + 14f * d;
        float coverT = cardMusic.top + 14f * d;
        float coverSize = 62f * d;
        float crad = 14f * d;
        tmpRect.set(coverL, coverT, coverL + coverSize, coverT + coverSize);
        boolean drewArt = false;
        if (art != null && !art.isRecycled() && art.getWidth() > 0 && art.getHeight() > 0) {
            clipPath.reset();
            clipPath.addRoundRect(tmpRect, crad, crad, Path.Direction.CW);
            int s = canvas.save();
            try {
                canvas.clipPath(clipPath);
                float bw = art.getWidth(), bh = art.getHeight();
                float sc = Math.max(tmpRect.width() / bw, tmpRect.height() / bh);
                float dw = bw * sc, dh = bh * sc;
                float dx = tmpRect.left + (tmpRect.width() - dw) / 2f;
                float dy = tmpRect.top + (tmpRect.height() - dh) / 2f;
                tmpDst.set(dx, dy, dx + dw, dy + dh);
                bitmapPaint.setAlpha(255);
                canvas.drawBitmap(art, null, tmpDst, bitmapPaint);
                drewArt = true;
            } finally {
                canvas.restoreToCount(s);
            }
        }
        if (!drewArt) {
            fillPaint.setShader(null);
            fillPaint.setColor(0x38FFFFFF);
            canvas.drawRoundRect(tmpRect, crad, crad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(0x26FFFFFF);
            canvas.drawRoundRect(tmpRect, crad, crad, strokePaint);
            drawIcon(canvas, "music", tmpRect.centerX(), tmpRect.centerY(), 28f * d,
                    COLOR_TEXT, 0.55f);
        }

        // 封面下标题（单行；空 → 暂无播放）
        String title = safeMediaTitle();
        if (title.isEmpty()) title = "暂无播放";
        float tx = cardMusic.left + 14f * d;
        float maxW = Math.max(24f * d, cardMusic.width() - 28f * d);
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(16f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        float base = heroTop + 94f * d - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(ellipsize(textPaint, title, maxW), tx, base, textPaint);
    }

    private void drawTopButton(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float sc = 1f - 0.10f * press + 0.05f * pulse;
        float rad = it.rad * sc;
        float cx = it.cx, cy = it.cy;
        fillPaint.setShader(null);
        fillPaint.setColor(0x47FFFFFF);
        canvas.drawCircle(cx, cy, rad, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(0x66FFFFFF);
        canvas.drawCircle(cx, cy, rad, strokePaint);
        if (press > 0.01f) {
            fillPaint.setColor(withAlpha(COLOR_TEXT, 0.20f * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
        }
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.42f * pulse));
            canvas.drawCircle(cx, cy, rad + 3f * d, strokePaint);
        }
        strokePaint.setStrokeWidth(2.4f * d);
        strokePaint.setColor(COLOR_TEXT);
        if ("top_plus".equals(it.id)) {
            float len = 6f * d;
            canvas.drawLine(cx - len, cy, cx + len, cy, strokePaint);
            canvas.drawLine(cx, cy - len, cx, cy + len, strokePaint);
        } else {
            tmpRect.set(cx - 6f * d, cy + 0.5f * d - 6f * d, cx + 6f * d, cy + 0.5f * d + 6f * d);
            canvas.drawArc(tmpRect, -55f, 290f, false, strokePaint);
            canvas.drawLine(cx, cy - 8.2f * d, cx, cy + 1.0f * d, strokePaint);
        }
    }

    private void drawPill(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float sc = 1f - 0.018f * press + 0.012f * pulse;
        float cx = it.cx, cy = it.cy;
        float l = cx + (it.l - cx) * sc;
        float r = cx + (it.r - cx) * sc;
        float t = cy + (it.t - cy) * sc;
        float b = cy + (it.b - cy) * sc;
        float radius = 34f * d;

        String iconName, title, sub;
        int accent;
        if ("pill_cellular".equals(it.id)) {
            iconName = "cellular";
            accent = ACCENT_GREEN;
            title = stripHd(safeCarrierLabel());
            if (title.isEmpty()) title = "蜂窝网络";
            sub = safeMobileDataOn() ? "已开启" : "已关闭";
        } else if ("pill_wifi".equals(it.id)) {
            iconName = "wifi";
            accent = ACCENT_BLUE;
            title = "WLAN";
            String wn = safeWifiName();
            if (!wn.isEmpty()) sub = wn;
            else if (!safeWifiOn()) sub = "已关闭";
            else sub = safeWifiConnected() ? "已开启" : "未连接";
        } else {
            iconName = "bluetooth";
            accent = ACCENT_BLUE;
            String bn = safeBluetoothName();
            title = bn.isEmpty() ? "蓝牙" : bn;
            sub = !safeBluetoothOn() ? "已关闭"
                    : (safeBluetoothConnected() ? "已连接" : "已开启");
        }

        fillPaint.setShader(null);
        tmpRect.set(l, t, r, b);
        fillPaint.setColor(COLOR_LIGHT_GLASS);
        canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        // 顶部柔光（玻璃亮边）
        fillPaint.setColor(0x1AFFFFFF);
        canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        if (press > 0.01f) {
            fillPaint.setColor(withAlpha(0x000000, 0.06f * press));
            canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        }
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(COLOR_LIGHT_BORDER);
        canvas.drawRoundRect(tmpRect, radius, radius, strokePaint);
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.65f * pulse));
            tmpRect.set(it.l - 3f * d, it.t - 3f * d, it.r + 3f * d, it.b + 3f * d);
            canvas.drawRoundRect(tmpRect, radius + 3f * d, radius + 3f * d, strokePaint);
        }

        float iconBox = 34f * d;
        float iconCx = it.l + 16f * d + iconBox / 2f;
        drawIcon(canvas, iconName, iconCx, it.cy, iconBox, accent, 1f);

        float tx = it.l + 16f * d + iconBox + 12f * d;
        float maxW = Math.max(20f * d, it.r - 18f * d - tx);
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(("pill_bluetooth".equals(it.id) ? 16f : 17f) * d);
        textPaint.setColor(COLOR_DARK_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(ellipsize(textPaint, title, maxW), tx, it.cy - 2f * d, textPaint);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(13f * d);
        textPaint.setColor(COLOR_SUB_TEXT);
        textPaint.setAlpha(255);
        canvas.drawText(ellipsize(textPaint, sub, maxW), tx, it.cy + 14f * d, textPaint);
    }

    private void drawCircleButton(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float scale = 1f - 0.10f * press + 0.04f * pulse;
        float rad = it.rad * scale;
        float cx = it.cx, cy = it.cy;

        boolean active = false, light = false, colored = false;
        int accent = 0;
        switch (it.id) {
            case "silent":
                light = true;
                accent = ACCENT_RED;
                active = safeRingerMode() != 2;
                break;
            case "rotation":
                active = safeRotationLocked();
                light = active;
                accent = ACCENT_RED;
                break;
            case "flashlight":
                active = safeFlashlightOn();
                colored = active;
                accent = ACCENT_PINK;
                break;
            case "autobrightness":
                active = safeAutoBrightness();
                colored = active;
                accent = ACCENT_YELLOW;
                break;
            case "lowpower":
                active = safeLowPowerOn();
                colored = active;
                accent = ACCENT_GREEN;
                break;
            case "airplane":
                active = safeAirplaneOn();
                colored = active;
                accent = ACCENT_YELLOW;
                break;
            case "moon":
                active = safeDndOn();
                colored = active;
                accent = ACCENT_PURPLE;
                break;
            default:
                break;
        }
        fillPaint.setShader(null);
        if (colored) {
            fillPaint.setColor(withAlpha(accent, 0.22f + 0.10f * pulse));
            canvas.drawCircle(cx, cy, rad + 3.5f * d, fillPaint);
            fillPaint.setColor(withAlpha(accent, 0.60f));
            canvas.drawCircle(cx, cy, rad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.36f));
            canvas.drawCircle(cx, cy, rad, strokePaint);
        } else if (light) {
            if (active && accent != 0) {
                fillPaint.setColor(withAlpha(accent, 0.16f + 0.10f * pulse));
                canvas.drawCircle(cx, cy, rad + 3f * d, fillPaint);
            }
            fillPaint.setColor(COLOR_LIGHT_GLASS);
            canvas.drawCircle(cx, cy, rad, fillPaint);
            fillPaint.setColor(0x18FFFFFF);
            canvas.drawCircle(cx, cy, rad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(COLOR_LIGHT_BORDER);
            canvas.drawCircle(cx, cy, rad, strokePaint);
        } else {
            fillPaint.setColor(COLOR_DARK_GLASS);
            canvas.drawCircle(cx, cy, rad, fillPaint);
            if ("mirroring".equals(it.id)) {
                fillPaint.setColor(withAlpha(ACCENT_GREEN, 0.30f));
                canvas.drawCircle(cx, cy, rad, fillPaint);
            }
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(COLOR_DARK_BORDER);
            canvas.drawCircle(cx, cy, rad, strokePaint);
        }
        if (press > 0.01f) {
            fillPaint.setColor(withAlpha(COLOR_TEXT, (colored ? 0.16f : 0.18f) * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
        }
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.42f * pulse));
            canvas.drawCircle(cx, cy, rad + 3f * d, strokePaint);
        }

        switch (it.id) {
            case "record":
                drawRecordGlyph(canvas, cx, cy, rad, COLOR_TEXT);
                break;
            case "contrast":
                drawContrastGlyph(canvas, cx, cy, rad, COLOR_TEXT);
                break;
            case "silent":
                drawIcon(canvas, "silent", cx, cy, 32f * d, ACCENT_RED, 1f);
                break;
            case "rotation":
                drawIcon(canvas, "rotation", cx, cy, 30f * d,
                        light ? ACCENT_RED : COLOR_TEXT, 1f);
                break;
            case "autobrightness":
                drawIcon(canvas, "sun", cx - 2f * d, cy - 1f * d, 25f * d, COLOR_TEXT, 1f);
                drawAutoA(canvas, cx + 4f * d, cy + 8f * d, 12f * d, COLOR_TEXT);
                break;
            default:
                drawIcon(canvas, it.icon, cx, cy, 30f * d, COLOR_TEXT, 1f);
                break;
        }
    }

    private void drawRecordGlyph(Canvas canvas, float cx, float cy, float rad, int color) {
        fillPaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1.5f, rad * 0.105f));
        strokePaint.setColor(color);
        canvas.drawCircle(cx, cy, rad * 0.40f, strokePaint);
        fillPaint.setColor(color);
        canvas.drawCircle(cx, cy, rad * 0.21f, fillPaint);
    }

    /** 深色/对比图标：外环 + 右半实心 + 中心圆点（目标样式）。 */
    private void drawContrastGlyph(Canvas canvas, float cx, float cy, float rad, int color) {
        float R = rad * 0.36f;
        fillPaint.setShader(null);
        tmpPath.reset();
        tmpPath.moveTo(cx, cy - R);
        tmpPath.arcTo(new RectF(cx - R, cy - R, cx + R, cy + R), -90f, 180f, false);
        tmpPath.lineTo(cx, cy);
        tmpPath.close();
        fillPaint.setColor(color);
        canvas.drawPath(tmpPath, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1.5f, rad * 0.088f));
        strokePaint.setColor(color);
        canvas.drawCircle(cx, cy, R, strokePaint);
        fillPaint.setColor(color);
        canvas.drawCircle(cx - R * 0.04f, cy, R * 0.34f, fillPaint);
    }

    private void drawAutoA(Canvas canvas, float x, float y, float size, int color) {
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(size);
        textPaint.setColor(color);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("A", x, y, textPaint);
    }

    private void drawSideMini(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float k = 1f - 0.10f * press + 0.05f * pulse;
        float cx = it.cx, cy = it.cy;
        int color = withAlpha(COLOR_TEXT, 0.72f + 0.20f * pulse);
        fillPaint.setShader(null);
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(1.5f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.26f * pulse));
            canvas.drawCircle(cx, cy, it.rad * 1.15f, strokePaint);
        }
        int sv = canvas.save();
        canvas.scale(k, k, cx, cy);
        if ("side_heart".equals(it.id)) {
            tmpPath.reset();
            float s = 7.4f * d;
            tmpPath.moveTo(cx, cy + 0.78f * s);
            tmpPath.cubicTo(cx - 1.45f * s, cy + 0.10f * s,
                    cx - 1.28f * s, cy - 0.95f * s, cx, cy - 0.34f * s);
            tmpPath.cubicTo(cx + 1.28f * s, cy - 0.95f * s,
                    cx + 1.45f * s, cy + 0.10f * s, cx, cy + 0.78f * s);
            tmpPath.close();
            fillPaint.setColor(color);
            canvas.drawPath(tmpPath, fillPaint);
        } else if ("side_antenna".equals(it.id)) {
            strokePaint.setStrokeWidth(1.7f * d);
            strokePaint.setColor(color);
            fillPaint.setColor(color);
            float dy = cy - 3.2f * d;
            canvas.drawCircle(cx, dy, 1.8f * d, fillPaint);
            canvas.drawLine(cx, dy + 2.2f * d, cx, cy + 8.2f * d, strokePaint);
            float[] radii = {5.2f * d, 8.2f * d};
            for (float rr : radii) {
                tmpRect.set(cx - rr, dy - rr, cx + rr, dy + rr);
                canvas.drawArc(tmpRect, -55f, 110f, false, strokePaint);
                canvas.drawArc(tmpRect, 125f, 110f, false, strokePaint);
            }
        } else {
            // house 轮廓 + 内门
            strokePaint.setStrokeWidth(1.8f * d);
            strokePaint.setColor(color);
            tmpPath.reset();
            tmpPath.moveTo(cx - 7.6f * d, cy - 0.4f * d);
            tmpPath.lineTo(cx, cy - 7.6f * d);
            tmpPath.lineTo(cx + 7.6f * d, cy - 0.4f * d);
            tmpPath.moveTo(cx - 5.2f * d, cy - 1.8f * d);
            tmpPath.lineTo(cx - 5.2f * d, cy + 6.6f * d);
            tmpPath.lineTo(cx + 5.2f * d, cy + 6.6f * d);
            tmpPath.lineTo(cx + 5.2f * d, cy - 1.8f * d);
            canvas.drawPath(tmpPath, strokePaint);
            tmpRect.set(cx - 2.2f * d, cy + 1.4f * d, cx + 2.2f * d, cy + 6.6f * d);
            canvas.drawRoundRect(tmpRect, 1.4f * d, 1.4f * d, strokePaint);
        }
        canvas.restoreToCount(sv);
    }

    private void drawAirplay(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float sc = 1f - 0.08f * press + 0.05f * pulse;
        float rad = it.rad * sc;
        float cx = it.cx, cy = it.cy;
        fillPaint.setShader(null);
        fillPaint.setColor(0x33FFFFFF);
        canvas.drawCircle(cx, cy, rad, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(0x33FFFFFF);
        canvas.drawCircle(cx, cy, rad, strokePaint);
        if (press > 0.01f) {
            fillPaint.setColor(withAlpha(COLOR_TEXT, 0.18f * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
        }
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.42f * pulse));
            canvas.drawCircle(cx, cy, rad + 3f * d, strokePaint);
        }
        // AirPlay：同心弧 + 向上三角
        float baseY = cy + 5.5f * d;
        strokePaint.setStrokeWidth(1.7f * d);
        strokePaint.setColor(COLOR_TEXT);
        float[] radii = {4.4f * d, 7.2f * d, 10.0f * d};
        for (float rr : radii) {
            tmpRect.set(cx - rr, baseY - rr, cx + rr, baseY + rr);
            canvas.drawArc(tmpRect, -142f, 104f, false, strokePaint);
        }
        fillPaint.setColor(COLOR_TEXT);
        tmpPath.reset();
        tmpPath.moveTo(cx, baseY - 6.6f * d);
        tmpPath.lineTo(cx - 5.0f * d, baseY + 1.0f * d);
        tmpPath.lineTo(cx + 5.0f * d, baseY + 1.0f * d);
        tmpPath.close();
        canvas.drawPath(tmpPath, fillPaint);
    }

    private void drawMediaButton(Canvas canvas, Item it, long now) {
        boolean avail = safeMediaAvailable();
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float sc = 1f - 0.08f * press + 0.04f * pulse;
        float rad = it.rad * sc;
        float cx = it.cx, cy = it.cy;
        if (avail && press > 0.01f) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(0x000000, 0.10f * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
        }
        if (avail && pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.36f * pulse));
            canvas.drawCircle(cx, cy, rad + 2f * d, strokePaint);
        }
        String icon;
        float box;
        float alpha;
        if ("media_play".equals(it.id)) {
            icon = safeMediaPlaying() ? "pause" : "play";
            box = 28f * d;
            alpha = avail ? 1f : 0.92f; // 目标：无媒体时中间播放仍亮白
        } else {
            icon = "media_prev".equals(it.id) ? "backward" : "forward";
            box = 24f * d;
            alpha = avail ? 0.92f : 0.45f;
        }
        drawIcon(canvas, icon, cx, cy, box, COLOR_TEXT, alpha);
    }

    private void drawSlider(Canvas canvas, Item it, long now) {
        boolean active = it == sliderTarget && sliderDragging;
        float rad = (it.r - it.l) / 2f;
        tmpRect.set(it.l, it.t, it.r, it.b);
        fillPaint.setShader(null);
        fillPaint.setColor(COLOR_TRACK);
        canvas.drawRoundRect(tmpRect, rad, rad, fillPaint);
        int val = displaySliderValue(it.id);
        float frac = clamp01(val / 100f);
        float top = it.b - (it.b - it.t) * frac;

        clipPath.reset();
        clipPath.addRoundRect(tmpRect, rad, rad, Path.Direction.CW);
        int s = canvas.save();
        try {
            canvas.clipPath(clipPath);
            fillPaint.setColor(withAlpha(COLOR_TEXT, active ? 0.94f : 0.90f));
            canvas.drawRect(it.l, top, it.r, it.b, fillPaint);
            if (frac > 0.02f) {
                fillPaint.setColor(withAlpha(COLOR_TEXT, 0.55f));
                canvas.drawRect(it.l, top, it.r, top + 1.2f * d, fillPaint);
            }
        } finally {
            canvas.restoreToCount(s);
        }
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(withAlpha(COLOR_TEXT, active ? 0.62f : 0.34f));
        canvas.drawRoundRect(tmpRect, rad, rad, strokePaint);

        float iconCy = it.b - 30f * d;
        if ("brightness".equals(it.id)) {
            // 底部 sun 保持白色（目标）；若白色填充盖到图标，垫一层深色柔光保证白图标可见。
            boolean covered = top < iconCy + 4f * d;
            if (covered) {
                fillPaint.setColor(withAlpha(0x000000, 0.36f));
                canvas.drawCircle(it.cx, iconCy, 15f * d, fillPaint);
            }
            drawIcon(canvas, "sun", it.cx, iconCy, 26f * d, COLOR_TEXT, 0.96f);
        } else {
            boolean bt = safeBluetoothConnected() || !safeBluetoothName().isEmpty();
            drawIcon(canvas, "speaker", bt ? it.cx - 6f * d : it.cx, iconCy, 28f * d,
                    ACCENT_BLUE, 1f);
            if (bt) {
                drawIcon(canvas, "bluetooth", it.cx + 13f * d, iconCy, 14f * d,
                        ACCENT_BLUE, 1f);
            }
        }
    }

    // ------------------------------------------------------------------ generic paint / icon helpers

    private void drawDarkGlass(Canvas canvas, RectF r, float radius, int fill, int border) {
        fillPaint.setShader(null);
        fillPaint.setColor(fill);
        canvas.drawRoundRect(r, radius, radius, fillPaint);
        fillPaint.setColor(0x14FFFFFF);
        canvas.drawRoundRect(r, radius, radius, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(border);
        canvas.drawRoundRect(r, radius, radius, strokePaint);
    }

    private void drawIcon(Canvas canvas, String name, float cx, float cy, float box,
                          int color, float alpha) {
        if (box <= 0.1f || alpha <= 0.01f) return;
        Bitmap bm = icon(name);
        if (bm == null || bm.isRecycled()) {
            fillPaint.setShader(null);
            fillPaint.setColor(withAlpha(color, clamp01(alpha)));
            canvas.drawCircle(cx, cy, Math.max(2f * d, box * 0.18f), fillPaint);
            return;
        }
        float bw = bm.getWidth(), bh = bm.getHeight();
        if (bw <= 0f || bh <= 0f) return;
        float sc = Math.min(box / bw, box / bh);
        float dw = bw * sc, dh = bh * sc;
        iconPaint.setColorFilter(filterFor(color));
        iconPaint.setAlpha((int) (255f * clamp01(alpha)));
        tmpDst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f);
        canvas.drawBitmap(bm, null, tmpDst, iconPaint);
        iconPaint.setAlpha(255);
        iconPaint.setColorFilter(null);
    }

    private PorterDuffColorFilter filterFor(int color) {
        if (color == COLOR_TEXT) return filterWhite;
        if (color == COLOR_DARK_ICON) return filterDark;
        Integer key = color;
        PorterDuffColorFilter f = tintFilters.get(key);
        if (f == null) {
            f = new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN);
            tintFilters.put(key, f);
        }
        return f;
    }

    private Bitmap icon(String name) {
        if (name == null) return null;
        Bitmap bm = iconCache.get(name);
        if (bm != null) return bm;
        if (iconMissing.contains(name)) return null;
        try (InputStream in = ModuleAssets.open("assets/cc/" + name + ".png")) {
            if (in != null) {
                bm = BitmapFactory.decodeStream(in);
                if (bm != null) {
                    iconCache.put(name, bm);
                    return bm;
                }
            }
        } catch (Throwable ignored) {
        }
        iconMissing.add(name);
        return null;
    }

    private static int withAlpha(int color, float alpha) {
        int a = (int) (clamp01(alpha) * 255f + 0.5f);
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private static String ellipsize(Paint p, String text, float maxW) {
        if (text == null) return "";
        String s = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) return "";
        if (maxW <= 0f || p.measureText(s) <= maxW) return s;
        float ell = p.measureText("…");
        int n;
        try {
            n = p.breakText(s, true, Math.max(0f, maxW - ell), null);
        } catch (Throwable t) {
            n = 0;
        }
        if (n <= 0) return "…";
        return s.substring(0, Math.min(s.length(), n)) + "…";
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private static String stripHd(String s) {
        String t = clean(s);
        while (true) {
            t = t.trim();
            if (t.length() >= 2 && t.regionMatches(true, t.length() - 2, "HD", 0, 2)) {
                t = t.substring(0, t.length() - 2).trim();
                continue;
            }
            return t;
        }
    }

    // ------------------------------------------------------------------ state helpers (safe)

    private boolean safeWifiOn() { try { return cc != null && cc.wifiOn(); } catch (Throwable t) { return false; } }
    private boolean safeWifiConnected() { try { return cc != null && cc.wifiConnected(); } catch (Throwable t) { return false; } }
    private String safeWifiName() { try { return clean(cc != null ? cc.wifiName() : ""); } catch (Throwable t) { return ""; } }
    private boolean safeAirplaneOn() { try { return cc != null && cc.airplaneOn(); } catch (Throwable t) { return false; } }
    private boolean safeBluetoothOn() { try { return cc != null && cc.bluetoothOn(); } catch (Throwable t) { return false; } }
    private boolean safeBluetoothConnected() { try { return cc != null && cc.bluetoothConnected(); } catch (Throwable t) { return false; } }
    private String safeBluetoothName() { try { return clean(cc != null ? cc.bluetoothName() : ""); } catch (Throwable t) { return ""; } }
    private boolean safeMobileDataOn() { try { return cc != null && cc.mobileDataOn(); } catch (Throwable t) { return false; } }
    private boolean safeDndOn() { try { return cc != null && cc.dndOn(); } catch (Throwable t) { return false; } }
    private int safeRingerMode() { try { return cc != null ? cc.ringerMode() : 2; } catch (Throwable t) { return 2; } }
    private boolean safeRotationLocked() { try { return cc != null && cc.rotationLocked(); } catch (Throwable t) { return false; } }
    private boolean safeLowPowerOn() { try { return cc != null && cc.lowPowerOn(); } catch (Throwable t) { return false; } }
    private boolean safeFlashlightOn() { try { return cc != null && cc.flashlightOn(); } catch (Throwable t) { return false; } }
    private boolean safeAutoBrightness() { try { return cc != null && cc.autoBrightness(); } catch (Throwable t) { return false; } }
    private boolean safeMediaAvailable() { try { return cc != null && cc.mediaAvailable(); } catch (Throwable t) { return false; } }
    private boolean safeMediaPlaying() { try { return cc != null && cc.mediaPlaying(); } catch (Throwable t) { return false; } }
    private String safeMediaTitle() { try { return clean(cc != null ? cc.mediaTitle() : ""); } catch (Throwable t) { return ""; } }
    private Bitmap safeMediaArtwork() {
        try {
            Bitmap b = cc != null ? cc.mediaArtwork() : null;
            if (b != null && (b.isRecycled() || b.getWidth() <= 0 || b.getHeight() <= 0)) return null;
            return b;
        } catch (Throwable t) {
            return null;
        }
    }
    private int safeBrightness() { try { return cc != null ? clampInt(cc.brightness(), 0, 100) : 50; } catch (Throwable t) { return 50; } }
    private int safeVolume() { try { return cc != null ? clampInt(cc.volume(), 0, 100) : 50; } catch (Throwable t) { return 50; } }
    private int safeBatteryPercent() { try { return clampInt(cc != null ? cc.batteryPercent() : 100, 0, 100); } catch (Throwable t) { return 100; } }
    private boolean safeBatteryCharging() { try { return cc != null && cc.batteryCharging(); } catch (Throwable t) { return false; } }
    private int safeSignalLevel() { try { return clampInt(cc != null ? cc.signalLevel() : 4, 0, 4); } catch (Throwable t) { return 4; } }
    private int safeWifiLevel() { try { return clampInt(cc != null ? cc.wifiLevel() : 3, 0, 3); } catch (Throwable t) { return 3; } }
    private String safeCarrierLabel() { try { return clean(cc != null ? cc.carrierLabel() : ""); } catch (Throwable t) { return ""; } }
    private String safeDateHeader() {
        String s = "";
        try {
            s = clean(cc != null ? cc.dateHeader() : "");
        } catch (Throwable t) {
            s = "";
        }
        if (!s.isEmpty()) return s;
        try {
            Calendar cal = Calendar.getInstance();
            int mo = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
            return String.format(Locale.US, "%02d/%02d %s",
                    mo, day, wd[cal.get(Calendar.DAY_OF_WEEK) - 1]);
        } catch (Throwable t) {
            return "";
        }
    }

    private int displaySliderValue(String id) {
        long now = SystemClock.uptimeMillis();
        if (sliderDragging && sliderTarget != null && id != null && id.equals(sliderTarget.id)) {
            return clampInt(Math.round(sliderValue), 0, 100);
        }
        if ("brightness".equals(id)) {
            if (pendingBrightness >= 0 && now < pendingBrightnessUntil) return pendingBrightness;
            return safeBrightness();
        }
        if ("volume".equals(id)) {
            if (pendingVolume >= 0 && now < pendingVolumeUntil) return pendingVolume;
            return safeVolume();
        }
        return 0;
    }

    private boolean isItemDisabled(Item it) {
        return it != null && it.kind == KIND_MEDIA_BTN && !safeMediaAvailable();
    }

    // ------------------------------------------------------------------ touch

    private Item hitTest(float x, float y) {
        for (int i = items.size() - 1; i >= 0; i--) {
            Item it = items.get(i);
            if (it.kind == KIND_SLIDER) {
                float ex = 5f * d;
                if (x >= it.l - ex && x <= it.r + ex && y >= it.t && y <= it.b) return it;
            } else if (it.kind == KIND_PILL) {
                float ex = 2f * d;
                if (x >= it.l - ex && x <= it.r + ex && y >= it.t - ex && y <= it.b + ex) return it;
            } else if (it.kind == KIND_MEDIA_BTN) {
                float dx = x - it.cx, dy = y - it.cy;
                if (dx * dx + dy * dy <= it.rad * it.rad) return it;
            } else if (it.kind == KIND_SIDE) {
                float rr = it.rad + 2f * d;
                float dx = x - it.cx, dy = y - it.cy;
                if (dx * dx + dy * dy <= rr * rr) return it;
            } else if (it.kind == KIND_AIRPLAY) {
                float rr = it.rad + 5f * d;
                float dx = x - it.cx, dy = y - it.cy;
                if (dx * dx + dy * dy <= rr * rr) return it;
            } else {
                float rr = it.rad + 7f * d;
                float dx = x - it.cx, dy = y - it.cy;
                if (dx * dx + dy * dy <= rr * rr) return it;
            }
        }
        return null;
    }

    private int sliderValueFromY(Item it, float y) {
        float span = it.b - it.t;
        if (span <= 0f) return 0;
        float f = (it.b - y) / span;
        return clampInt(Math.round(clamp01(f) * 100f), 0, 100);
    }

    private void sendSlider(boolean force) {
        if (sliderTarget == null || cc == null) return;
        long now = SystemClock.uptimeMillis();
        if (!force && now - lastSliderSendAt < SLIDER_SEND_GAP_MS) return;
        lastSliderSendAt = now;
        int v = clampInt(Math.round(sliderValue), 0, 100);
        try {
            if ("brightness".equals(sliderTarget.id)) cc.setBrightness(v);
            else if ("volume".equals(sliderTarget.id)) cc.setVolume(v);
        } catch (Throwable t) {
            logErr("slider " + t);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        try {
            return handleTouch(event);
        } catch (Throwable t) {
            logErr("touch " + t);
            activePointerId = -1;
            pressedTarget = null;
            sliderDragging = false;
            sliderTarget = null;
            collapsing = false;
            collapseLift = 0f;
            return true;
        }
    }

    private boolean handleTouch(MotionEvent event) {
        int action = event.getActionMasked();
        long now = SystemClock.uptimeMillis();
        if (!shown) return true;
        if (action == MotionEvent.ACTION_DOWN) {
            activePointerId = event.getPointerId(0);
            float x = event.getX(), y = event.getY();
            downX = lastX = x;
            downY = lastY = y;
            gestureMoved = false;
            collapsing = false;
            collapseLift = 0f;
            pressedTarget = null;
            pulseTarget = null;
            try {
                android.view.ViewParent p = getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(true);
            } catch (Throwable ignored) {
            }
            Item hit = hitTest(x, y);
            if (hit != null && hit.kind == KIND_SLIDER) {
                sliderTarget = hit;
                sliderDragging = true;
                sliderValue = sliderValueFromY(hit, y);
                lastSliderSendAt = 0L;
                sendSlider(true);
            } else if (hit != null && !isItemDisabled(hit)) {
                pressedTarget = hit;
                startPressAnim(1f);
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            return true;
        }
        int idx = event.findPointerIndex(activePointerId);
        if (idx < 0 && activePointerId != -1) return true;
        float x = idx >= 0 ? event.getX(idx) : event.getX();
        float y = idx >= 0 ? event.getY(idx) : event.getY();
        if (action == MotionEvent.ACTION_MOVE) {
            if (sliderDragging && sliderTarget != null) {
                int v = sliderValueFromY(sliderTarget, y);
                sliderValue = v;
                sendSlider(false);
                lastX = x;
                lastY = y;
                invalidate();
                return true;
            }
            float dx = x - downX, dy = y - downY;
            if (pressedTarget != null) {
                if (dx * dx + dy * dy > touchSlop * touchSlop) {
                    pressedTarget = null;
                    startPressAnim(0f);
                    gestureMoved = true;
                }
            }
            if (pressedTarget == null) {
                if (!collapsing && dy < -SWIPE_CLOSE_DP * d && -dy > SWIPE_CLOSE_RATIO * Math.abs(dx)) {
                    collapsing = true;
                    gestureMoved = true;
                    collapseLift = Math.max(-46f * d, dy * 0.20f);
                    try {
                        if (cc != null) cc.collapse();
                    } catch (Throwable t) {
                        logErr("collapse " + t);
                    }
                    invalidate();
                } else if (collapsing) {
                    collapseLift = Math.max(-46f * d, dy * 0.20f);
                    invalidate();
                } else if (gestureMoved) {
                    invalidate();
                }
            }
            lastX = x;
            lastY = y;
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean cancel = action == MotionEvent.ACTION_CANCEL;
            if (sliderDragging && sliderTarget != null) {
                if (!cancel) {
                    int v = sliderValueFromY(sliderTarget, y);
                    sliderValue = v;
                    sendSlider(true);
                    long until = now + PENDING_MS;
                    if ("brightness".equals(sliderTarget.id)) {
                        pendingBrightness = v;
                        pendingBrightnessUntil = until;
                    } else if ("volume".equals(sliderTarget.id)) {
                        pendingVolume = v;
                        pendingVolumeUntil = until;
                    }
                }
                sliderDragging = false;
                sliderTarget = null;
                invalidate();
            } else if (collapsing) {
                collapsing = false;
                collapseLift = 0f;
                invalidate();
            } else if (pressedTarget != null) {
                Item pt = pressedTarget;
                pressedTarget = null;
                boolean inside = !cancel && hitTest(x, y) == pt;
                if (inside) {
                    pulseTarget = pt;
                    pulseStart = now;
                    trigger(pt);
                }
                startPressAnim(0f);
                invalidate();
            }
            collapseLift = 0f;
            gestureMoved = false;
            activePointerId = -1;
            try {
                android.view.ViewParent p = getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(false);
            } catch (Throwable ignored) {
            }
            return true;
        }
        return true;
    }

    private void trigger(Item it) {
        if (it == null) return;
        if (isItemDisabled(it)) return;
        try {
            if (cc == null) return;
            switch (it.id) {
                case "top_plus": cc.openVosSettings(); break;
                case "top_power": cc.showPowerMenu(); break;
                case "pill_cellular": cc.toggleMobileData(); break;
                case "pill_wifi": cc.toggleWifi(); break;
                case "pill_bluetooth": cc.toggleBluetooth(); break;
                case "media_prev": cc.mediaPrevious(); break;
                case "media_play": cc.mediaPlayPause(); break;
                case "media_next": cc.mediaNext(); break;
                case "media_airplay": cc.openMirroring(); break;
                case "record": cc.openRecorder(); break;
                case "silent": cc.toggleRinger(); break;
                case "flashlight": cc.toggleFlashlight(); break;
                case "autobrightness": cc.toggleAutoBrightness(); break;
                case "lowpower": cc.toggleLowPower(); break;
                case "rotation": cc.toggleRotationLock(); break;
                case "airplane": cc.toggleAirplane(); break;
                case "contrast": cc.toggleDarkMode(); break;
                case "mirroring": cc.toggleScreenMirroring(); break;
                case "moon": cc.toggleDnd(); break;
                case "side_heart": cc.openVosSettings(); break;
                case "side_antenna": cc.openMirroring(); break;
                case "side_house": cc.collapse(); break;
                default: break;
            }
        } catch (Throwable t) {
            logErr("action " + it.id + " " + t);
        }
    }

    // ------------------------------------------------------------------ animations

    private void startShowAnim() {
        ValueAnimator old = showAnim;
        showAnim = null;
        cancelAnim(old);
        showT = 0f;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(180L);
        try {
            a.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
        } catch (Throwable ignored) {
        }
        a.addUpdateListener(anim -> {
            try {
                showT = clamp01((Float) anim.getAnimatedValue());
                postInvalidateOnAnimation();
            } catch (Throwable ignored) {
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator anim) {
                if (showAnim == anim) {
                    showT = 1f;
                    postInvalidateOnAnimation();
                }
            }
        });
        showAnim = a;
        try {
            a.start();
        } catch (Throwable t) {
            showT = 1f;
        }
    }

    private void startPressAnim(float target) {
        ValueAnimator old = pressAnim;
        pressAnim = null;
        cancelAnim(old);
        float from = pressT;
        ValueAnimator a = ValueAnimator.ofFloat(from, target);
        a.setDuration(target > from ? 80L : 110L);
        a.addUpdateListener(anim -> {
            try {
                pressT = clamp01((Float) anim.getAnimatedValue());
                postInvalidateOnAnimation();
            } catch (Throwable ignored) {
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator anim) {
                if (pressAnim == anim && pressedTarget == null) pressT = 0f;
            }
        });
        pressAnim = a;
        try {
            a.start();
        } catch (Throwable t) {
            pressT = target;
        }
    }

    private float pulseValue(Item it, long now) {
        if (it == null || it != pulseTarget) return 0f;
        float t = (now - pulseStart) / 150f;
        if (t < 0f) return 0f;
        if (t >= 1f) return 0f;
        return t < 0.35f ? (t / 0.35f) : ((1f - t) / 0.65f);
    }

    private static void cancelAnim(ValueAnimator a) {
        if (a == null) return;
        try {
            a.cancel();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ misc

    private void logErr(String s) {
        long now = SystemClock.uptimeMillis();
        if (s != null && s.equals(lastErr) && now - lastErrAt < 5000L) return;
        lastErr = s == null ? "" : s;
        lastErrAt = now;
        try {
            Log.w(TAG, "ioscc ui " + s);
        } catch (Throwable ignored) {
        }
        try {
            IslandGlass.always("ioscc ui err " + s);
        } catch (Throwable ignored) {
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
