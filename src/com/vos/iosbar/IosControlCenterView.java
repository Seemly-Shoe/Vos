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
 * 仿 iOS 26 控制中心全屏面板（v4.34 统一玻璃风）。
 *
 * <p>由 {@link QShadeBar} 在仿 iOS 状态栏/控制中心总开关开启时挂到 NotificationShadeWindowView 上；
 * 数据/动作全部通过 {@link IosCC}，本类只负责绘制与触摸/动画。单页：顶部日期/运营商/信号/WiFi/电池 +
 * 左上设置/右上电源小圆钮；Hero 左音乐卡、右三条胶囊（蜂窝/WLAN/蓝牙）；中部左亮度/音量竖滑块、右 2×2
 * 圆钮（录屏/静音/旋转锁定/自动亮度）；下部 4×2 圆钮。无翻页、无 page dots；上滑收起。</p>
 */
final class IosControlCenterView extends View {
    private static final String TAG = "iOSBar";

    // ---- palette（深玻璃 + iOS 系统色）----
    private static final int COLOR_BG_TOP = 0xFF0B0B10;
    private static final int COLOR_BG_BOTTOM = 0xFF14141B;
    private static final int COLOR_CARD = 0x33000000;
    private static final int COLOR_CARD_BORDER = 0x33FFFFFF;
    private static final int COLOR_GLASS_DARK = 0x33000000;
    private static final int COLOR_GLASS_BORDER = 0x33FFFFFF;
    private static final int COLOR_PILL = 0x40FFFFFF;
    private static final int COLOR_PILL_BORDER = 0x5CFFFFFF;
    private static final int COLOR_TRACK = 0x33000000;
    private static final int COLOR_TRACK_BORDER = 0x33FFFFFF;
    private static final int COLOR_SLIDER_FILL = 0x59FFFFFF;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_TEXT_DIM = 0xB3FFFFFF;
    private static final int COLOR_TEXT_DIM2 = 0x99FFFFFF;
    private static final int COLOR_DARK_ICON = 0xFF121216;

    private static final int ACCENT_RED = 0xFFFF453A;
    private static final int ACCENT_YELLOW = 0xFFFFD60A;
    private static final int ACCENT_ORANGE = 0xFFFF9F0A;
    private static final int ACCENT_GREEN = 0xFF30D158;
    private static final int ACCENT_BLUE = 0xFF0A84FF;
    private static final int ACCENT_PURPLE = 0xFFBF5AF2;
    private static final int ACCENT_GRAY = 0xFF8E8E93;

    private static final int KIND_BTN = 0;
    private static final int KIND_TOP_BTN = 1;
    private static final int KIND_PILL = 2;
    private static final int KIND_MEDIA_BTN = 3;
    private static final int KIND_SLIDER = 4;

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
    private final Path boltPath = new Path();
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
    private Bitmap backdrop;
    private int backdropRetries;

    private int lastW, lastH;
    private float lastTopInset = -1f;
    private float topInset;
    private float heroTop, heroBottom, midTop, midBottom, bottomTop;
    private float coverL, coverT, coverSize;
    private float mediaBtnCy, mediaBtnRad;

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
    private int fallbackDateKey = -1;
    private String fallbackDate = "";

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

    /** QShadeBar 真正显示时调用：启动轮询/监听、抓取背景、播放入场动画。 */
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
            IslandGlass.always("ioscc ui show v434 bd=" + (backdrop != null ? 1 : 0));
        } catch (Throwable ignored) {
        }
    }

    /** QShadeBar 隐藏/收起/关闭定制/熄屏时调用：停止轮询/监听并复位触摸、动画、背景。 */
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
                IslandGlass.always("ioscc ui hide v434");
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

    /** 抓取降采样背景；失败/异常用深色渐变+光晕兜底。只读 IosCC，不缓存到磁盘。 */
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
            // 壁纸首次加载可能超过等待上限：显示期间短暂重试两次，拿到后自动重绘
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

        float m = 16f * d;
        float gap = 12f * d;
        float colW = (w - 2f * m - gap) / 2f;
        float heroH = 150f * d;
        heroTop = topInset + 58f * d;
        heroBottom = heroTop + heroH;

        // top + / power buttons
        float topBtnCy = topInset > 0f ? topInset * 0.55f : 18f * d;
        float topBtnR = 17f * d;
        addButton(items, KIND_TOP_BTN, "top_plus", "", m + topBtnR, topBtnCy, topBtnR);
        addButton(items, KIND_TOP_BTN, "top_power", "", w - m - topBtnR, topBtnCy, topBtnR);

        // hero left: music card
        float musicL = m, musicR = m + colW;
        cardMusic.set(musicL, heroTop, musicR, heroBottom);
        float pad = 14f * d;
        coverSize = 62f * d;
        coverL = musicL + pad;
        coverT = heroTop + pad;
        mediaBtnRad = 22f * d;
        mediaBtnCy = heroBottom - 29f * d;
        float musicCx = (musicL + musicR) / 2f;
        float mediaStep = 54f * d;
        addMediaButton(items, "media_prev", musicCx - mediaStep, mediaBtnCy, mediaBtnRad);
        addMediaButton(items, "media_play", musicCx, mediaBtnCy, mediaBtnRad);
        addMediaButton(items, "media_next", musicCx + mediaStep, mediaBtnCy, mediaBtnRad);

        // hero right: three capsules
        float pillL = m + colW + gap;
        float pillR = w - m;
        float pillH = 44f * d;
        float pillGap = 8f * d;
        addPill(items, "pill_cellular", "cellular", pillL, heroTop, pillR, heroTop + pillH);
        addPill(items, "pill_wifi", "wifi", pillL, heroTop + pillH + pillGap,
                pillR, heroTop + 2f * pillH + pillGap);
        addPill(items, "pill_bluetooth", "bluetooth", pillL, heroTop + 2f * (pillH + pillGap),
                pillR, heroTop + 3f * pillH + 2f * pillGap);

        // middle: two vertical sliders (left) + 2x2 buttons (right)
        midTop = heroBottom + 14f * d;
        float sliderW = 66f * d;
        float sliderH = 155f * d;
        float sliderGap = 12f * d;
        float s1L = m, s1R = s1L + sliderW;
        float s2L = s1R + sliderGap, s2R = s2L + sliderW;
        midBottom = midTop + sliderH;
        addSlider(items, "brightness", "sun", s1L, midTop, s1R, midBottom);
        addSlider(items, "volume", "speaker", s2L, midTop, s2R, midBottom);

        float dBtn = 62f * d;
        float g2 = 18f * d;
        float areaL = s2R + 12f * d;
        float areaR = w - m;
        float areaW = Math.max(0f, areaR - areaL);
        float gridW = 2f * dBtn + g2;
        float gridH = 2f * dBtn + g2;
        float gx = areaL + Math.max(0f, (areaW - gridW) / 2f);
        float gy = midTop + Math.max(0f, (sliderH - gridH) / 2f);
        float c1 = gx + dBtn / 2f;
        float c2 = gx + dBtn + g2 + dBtn / 2f;
        float r1 = gy + dBtn / 2f;
        float r2 = gy + dBtn + g2 + dBtn / 2f;
        addButton(items, KIND_BTN, "record", "record", c1, r1, dBtn / 2f);
        addButton(items, KIND_BTN, "silent", "silent", c2, r1, dBtn / 2f);
        addButton(items, KIND_BTN, "rotation", "rotation", c1, r2, dBtn / 2f);
        addButton(items, KIND_BTN, "autobrightness", "sun", c2, r2, dBtn / 2f);

        // bottom: 4 x 2 round buttons
        bottomTop = midBottom + 14f * d;
        float dB = 62f * d;
        float gap4 = (w - 2f * m - 4f * dB) / 3f;
        if (gap4 < 8f * d) {
            gap4 = 8f * d;
            dB = Math.max(36f * d, (w - 2f * m - 3f * gap4) / 4f);
        }
        float gridW4 = 4f * dB + 3f * gap4;
        float startX = (w - gridW4) / 2f;
        float rowGap = 18f * d;
        float row1Cy = bottomTop + dB / 2f;
        float row2Cy = row1Cy + dB + rowGap;
        String[][] bottom = {
                {"flashlight", "flashlight"}, {"airplane", "airplane"},
                {"lowpower", "lowpower"}, {"mirroring", "mirroring"},
                {"moon", "moon"}, {"hotspot", "hotspot"},
                {"calculator", "calculator"}, {"camera", "camera"}
        };
        for (int i = 0; i < bottom.length; i++) {
            int col = i % 4, row = i / 4;
            float cx = startX + dB / 2f + col * (dB + gap4);
            float cy = row == 0 ? row1Cy : row2Cy;
            addButton(items, KIND_BTN, bottom[i][0], bottom[i][1], cx, cy, dB / 2f);
        }

        // shaders
        bgShader = new LinearGradient(0f, 0f, 0f, h, COLOR_BG_TOP, COLOR_BG_BOTTOM,
                Shader.TileMode.CLAMP);
        float topH = Math.max(1f, topInset + 120f * d);
        topScrimShader = new LinearGradient(0f, 0f, 0f, topH, 0x99000000, 0x00000000,
                Shader.TileMode.CLAMP);
        float botH = Math.max(1f, 230f * d);
        bottomScrimShader = new LinearGradient(0f, h - botH, 0f, h, 0x00000000, 0x77000000,
                Shader.TileMode.CLAMP);
        float maxDim = Math.max(w, h);
        glowBlue = new RadialGradient(w * 0.18f, h * 0.16f, maxDim * 0.55f,
                0x55405BFF, 0x00000000, Shader.TileMode.CLAMP);
        glowOrange = new RadialGradient(w * 0.92f, h * 0.58f, maxDim * 0.50f,
                0x44FF7A4D, 0x00000000, Shader.TileMode.CLAMP);
        glowPurple = new RadialGradient(w * 0.55f, h * 0.95f, maxDim * 0.55f,
                0x337C6BFF, 0x00000000, Shader.TileMode.CLAMP);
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

    private static void addMediaButton(List<Item> list, String id, float cx, float cy, float rad) {
        addButton(list, KIND_MEDIA_BTN, id, "", cx, cy, rad);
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
            drawTopStatus(canvas, w, h);
            int lift = canvas.save();
            if (Math.abs(collapseLift) > 0.5f) canvas.translate(0f, collapseLift);
            drawMusicCard(canvas, now);
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                switch (it.kind) {
                    case KIND_PILL:
                        drawPill(canvas, it, now);
                        break;
                    case KIND_SLIDER:
                        drawSlider(canvas, it, now);
                        break;
                    case KIND_MEDIA_BTN:
                        drawMediaButton(canvas, it, now);
                        break;
                    case KIND_TOP_BTN:
                        drawTopButton(canvas, it, now);
                        break;
                    case KIND_BTN:
                    default:
                        drawRoundButton(canvas, it, now);
                        break;
                }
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
        // 先铺不透明底：即使 backdrop 透明/缺失也盖住底层控制中心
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
                // 暗化，保证玻璃卡片/白字可读
                fillPaint.setColor(0x55000000);
                canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
                fillPaint.setAlpha(255);
                hasBd = true;
            }
        } catch (Throwable ignored) {
            hasBd = false;
        }
        if (!hasBd) {
            // 兜底：深色渐变 + 彩色光晕，模拟壁纸模糊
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
            } catch (Throwable ignored) {
            }
            fillPaint.setShader(null);
        }
        // 顶部/底部渐变，让状态栏与底部更沉，玻璃层次更明显
        if (topScrimShader != null) {
            fillPaint.setShader(topScrimShader);
            canvas.drawRect(0f, 0f, (float) w, Math.min(h, topInset + 130f * d), fillPaint);
        }
        if (bottomScrimShader != null) {
            fillPaint.setShader(bottomScrimShader);
            canvas.drawRect(0f, Math.max(0f, h - 230f * d), (float) w, (float) h, fillPaint);
        }
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
    }

    private void drawTopStatus(Canvas canvas, int w, int h) {
        float right = w - 24f * d;
        // carrier（右上）
        String carrier = safeCarrierLabel();
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(13f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        float carrierBase = topInset + 14f * d;
        float carrierMax = Math.max(72f * d, (w - 2f * 24f * d) * 0.52f);
        String cShow = ellipsize(textPaint, carrier, carrierMax);
        float cw = textPaint.measureText(cShow);
        canvas.drawText(cShow, right, carrierBase, textPaint);

        // date（左上）
        String date = safeDateHeader();
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(17f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        float dateX = 24f * d;
        float dateBase = topInset + 20f * d;
        float dateMax = Math.max(54f * d, right - cw - 14f * d - dateX);
        canvas.drawText(ellipsize(textPaint, date, dateMax), dateX, dateBase, textPaint);

        // signal / wifi / battery（右对齐 24dp，y≈topInset+34dp）
        drawTopStatusIcons(canvas, w, topInset + 34f * d);
    }

    private void drawTopStatusIcons(Canvas canvas, int w, float cy) {
        float right = w - 24f * d;
        int pct = clampInt(safeBatteryPercent(), 0, 100);
        boolean charging = safeBatteryCharging();
        float batW = 27f * d, batH = 13f * d;
        float nubW = 2f * d, nubH = 5f * d;
        float shellRight = right - nubW;
        float shellLeft = shellRight - batW;
        fillPaint.setShader(null);

        // nub
        fillPaint.setColor(withAlpha(COLOR_TEXT, 0.92f));
        tmpRect.set(shellRight + 0.5f * d, cy - nubH / 2f, shellRight + nubW - 0.2f * d, cy + nubH / 2f);
        canvas.drawRoundRect(tmpRect, 1f * d, 1f * d, fillPaint);

        // shell outline
        strokePaint.setStrokeWidth(Math.max(1f, 1.3f * d));
        strokePaint.setColor(withAlpha(COLOR_TEXT, 0.94f));
        tmpRect.set(shellLeft, cy - batH / 2f, shellRight, cy + batH / 2f);
        canvas.drawRoundRect(tmpRect, 4f * d, 4f * d, strokePaint);

        // fill
        if (pct > 0) {
            float ins = 2.1f * d;
            float innerL = shellLeft + ins;
            float innerW = batW - 2f * ins;
            float fw = innerW * (pct / 100f);
            if (fw < 1.6f * d) fw = Math.min(innerW, 1.6f * d);
            fillPaint.setColor(withAlpha(COLOR_TEXT, 0.96f));
            tmpRect.set(innerL, cy - batH / 2f + ins, innerL + fw, cy + batH / 2f - ins);
            canvas.drawRoundRect(tmpRect, 2.2f * d, 2.2f * d, fillPaint);
        }

        // percent text left of battery
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(11f * d);
        textPaint.setColor(withAlpha(COLOR_TEXT, 0.96f));
        textPaint.setTextAlign(Paint.Align.RIGHT);
        String ps = String.valueOf(pct);
        float pw = textPaint.measureText(ps);
        float pctRight = shellLeft - (charging ? 16f * d : 6f * d);
        float base = cy - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(ps, pctRight, base, textPaint);
        if (charging) drawBolt(canvas, shellLeft - 7.5f * d, cy, 9f * d, withAlpha(COLOR_TEXT, 0.96f));

        // wifi icon（connected 亮，否则 0.55 alpha）
        float wifiSize = 16f * d;
        float wifiRight = pctRight - pw - 6f * d;
        boolean wifiConn = safeWifiConnected();
        float wifiAlpha = wifiConn ? (0.75f + 0.25f * clamp01(safeWifiLevel() / 3f)) : 0.55f;
        drawIcon(canvas, "wifi", wifiRight - wifiSize / 2f, cy, wifiSize, COLOR_TEXT, wifiAlpha);

        // 4 signal bars
        float sigRight = wifiRight - wifiSize - 7f * d;
        float barW = 3f * d, barGap = 2f * d;
        float totalW = 4f * barW + 3f * barGap;
        float left = sigRight - totalW;
        int level = clampInt(safeSignalLevel(), 0, 4);
        float[] hs = {5f, 8f, 11f, 14f};
        float bottom = cy + 7f * d;
        for (int i = 0; i < 4; i++) {
            float bh = hs[i] * d;
            float l = left + i * (barW + barGap);
            fillPaint.setColor(withAlpha(COLOR_TEXT, i < level ? 0.96f : 0.30f));
            tmpRect.set(l, bottom - bh, l + barW, bottom);
            canvas.drawRoundRect(tmpRect, 1.4f * d, 1.4f * d, fillPaint);
        }
        fillPaint.setAlpha(255);
    }

    private void drawBolt(Canvas canvas, float cx, float cy, float h, int color) {
        if (h <= 0f) return;
        float hw = h * 0.30f;
        float hh = h * 0.50f;
        boltPath.reset();
        boltPath.moveTo(cx + hw * 0.62f, cy - hh);
        boltPath.lineTo(cx - hw * 0.95f, cy + hh * 0.12f);
        boltPath.lineTo(cx - hw * 0.05f, cy + hh * 0.12f);
        boltPath.lineTo(cx - hw * 0.52f, cy + hh);
        boltPath.lineTo(cx + hw * 1.00f, cy - hh * 0.14f);
        boltPath.lineTo(cx + hw * 0.12f, cy - hh * 0.14f);
        boltPath.close();
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        canvas.drawPath(boltPath, fillPaint);
    }

    private void drawGlassRoundRect(Canvas canvas, RectF r, float radius, int fill, int border) {
        fillPaint.setShader(null);
        fillPaint.setColor(fill);
        canvas.drawRoundRect(r, radius, radius, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(border);
        canvas.drawRoundRect(r, radius, radius, strokePaint);
    }

    private void drawMusicCard(Canvas canvas, long now) {
        drawGlassRoundRect(canvas, cardMusic, 28f * d, COLOR_CARD, COLOR_CARD_BORDER);

        boolean avail = safeMediaAvailable();
        Bitmap art = avail ? safeMediaArtwork() : null;
        RectF cr = tmpRect;
        cr.set(coverL, coverT, coverL + coverSize, coverT + coverSize);
        float crad = 14f * d;
        boolean drewArt = false;
        if (art != null && !art.isRecycled() && art.getWidth() > 0 && art.getHeight() > 0) {
            clipPath.reset();
            clipPath.addRoundRect(cr, crad, crad, Path.Direction.CW);
            int s = canvas.save();
            try {
                canvas.clipPath(clipPath);
                float bw = art.getWidth(), bh = art.getHeight();
                float sc = Math.max(cr.width() / bw, cr.height() / bh);
                float dw = bw * sc, dh = bh * sc;
                float dx = cr.left + (cr.width() - dw) / 2f;
                float dy = cr.top + (cr.height() - dh) / 2f;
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
            fillPaint.setColor(0x2BFFFFFF);
            canvas.drawRoundRect(cr, crad, crad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(0x22FFFFFF);
            canvas.drawRoundRect(cr, crad, crad, strokePaint);
            drawIcon(canvas, "music", cr.centerX(), cr.centerY(), coverSize * 0.42f, COLOR_TEXT, 0.72f);
        }

        String title = safeMediaTitle();
        if (title.isEmpty()) title = "未在播放";
        String artist = safeMediaArtist();
        if (artist.isEmpty()) artist = "未播放";
        float tx = cr.right + 10f * d;
        float maxW = Math.max(20f * d, cardMusic.right - 12f * d - tx);
        float titleBase = coverT + 17f * d;
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(15f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(ellipsize(textPaint, title, maxW), tx, titleBase, textPaint);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(11f * d);
        textPaint.setColor(COLOR_TEXT_DIM);
        canvas.drawText(ellipsize(textPaint, artist, maxW), tx, titleBase + 19f * d, textPaint);
    }

    private void drawTopButton(Canvas canvas, Item it, long now) {
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float sc = 1f - 0.10f * press + 0.05f * pulse;
        float rad = it.rad * sc;
        float cx = it.cx, cy = it.cy;
        fillPaint.setShader(null);
        fillPaint.setColor(COLOR_GLASS_DARK);
        canvas.drawCircle(cx, cy, rad, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(COLOR_GLASS_BORDER);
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
        strokePaint.setStrokeWidth(2.2f * d);
        strokePaint.setColor(COLOR_TEXT);
        if ("top_plus".equals(it.id)) {
            float len = 5.5f * d;
            canvas.drawLine(cx - len, cy, cx + len, cy, strokePaint);
            canvas.drawLine(cx, cy - len, cx, cy + len, strokePaint);
        } else {
            tmpRect.set(cx - 6.4f * d, cy + 0.5f * d - 6.4f * d,
                    cx + 6.4f * d, cy + 0.5f * d + 6.4f * d);
            canvas.drawArc(tmpRect, -55f, 290f, false, strokePaint);
            canvas.drawLine(cx, cy - 8.6f * d, cx, cy + 1.0f * d, strokePaint);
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
        float radius = 24f * d;

        String iconName;
        String title;
        String sub;
        int accent;
        boolean on;
        if ("pill_cellular".equals(it.id)) {
            on = safeMobileDataOn();
            iconName = "cellular";
            accent = on ? ACCENT_GREEN : ACCENT_GRAY;
            title = stripHd(safeCarrierLabelRaw());
            if (title.isEmpty()) title = "蜂窝网络";
            sub = on ? "已开启" : "已关闭";
        } else if ("pill_wifi".equals(it.id)) {
            on = safeWifiOn();
            iconName = "wifi";
            accent = on ? ACCENT_BLUE : ACCENT_GRAY;
            title = "WLAN";
            String wn = safeWifiName();
            if (!wn.isEmpty()) {
                sub = wn;
            } else if (!on) {
                sub = "已关闭";
            } else {
                sub = safeWifiConnected() ? "已开启" : "未连接";
            }
        } else {
            on = safeBluetoothOn();
            iconName = "bluetooth";
            accent = on ? ACCENT_BLUE : ACCENT_GRAY;
            String bn = safeBluetoothName();
            title = bn.isEmpty() ? "蓝牙" : bn;
            sub = !on ? "已关闭" : (safeBluetoothConnected() ? "已连接" : "已开启");
        }

        // 淡色光晕
        tmpRect.set(it.l - 2.5f * d, it.t - 2.5f * d, it.r + 2.5f * d, it.b + 2.5f * d);
        fillPaint.setShader(null);
        fillPaint.setColor(withAlpha(on ? accent : COLOR_TEXT, on ? 0.16f : 0.07f));
        canvas.drawRoundRect(tmpRect, radius + 2.5f * d, radius + 2.5f * d, fillPaint);

        // 胶囊主体
        tmpRect.set(l, t, r, b);
        fillPaint.setColor(COLOR_PILL);
        canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        if (on) {
            fillPaint.setColor(withAlpha(accent, 0.12f));
            canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        }
        if (press > 0.01f) {
            fillPaint.setColor(withAlpha(COLOR_TEXT, 0.16f * press));
            canvas.drawRoundRect(tmpRect, radius, radius, fillPaint);
        }
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(COLOR_PILL_BORDER);
        canvas.drawRoundRect(tmpRect, radius, radius, strokePaint);
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.45f * pulse));
            tmpRect.set(it.l - 3f * d, it.t - 3f * d, it.r + 3f * d, it.b + 3f * d);
            canvas.drawRoundRect(tmpRect, radius + 3f * d, radius + 3f * d, strokePaint);
        }

        // icon 26dp
        float iconBox = 26f * d;
        float iconCx = it.l + 14f * d + iconBox / 2f;
        drawIcon(canvas, iconName, iconCx, it.cy, iconBox, accent, on ? 1f : 0.9f);

        // texts
        float tx = iconCx + iconBox / 2f + 10f * d;
        float maxW = Math.max(24f * d, it.r - 12f * d - tx);
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(14f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(ellipsize(textPaint, title, maxW), tx, it.cy - 2f * d, textPaint);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(11f * d);
        textPaint.setColor(COLOR_TEXT_DIM);
        canvas.drawText(ellipsize(textPaint, sub, maxW), tx, it.cy + 12.5f * d, textPaint);
    }

    private void drawRoundButton(Canvas canvas, Item it, long now) {
        boolean active = isActive(it.id);
        int accent = activeColor(it.id);
        boolean colored = active && accent != 0;
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float scale = 1f - 0.10f * press + 0.04f * pulse;
        float rad = it.rad * scale;
        float cx = it.cx, cy = it.cy;
        fillPaint.setShader(null);

        if (colored) {
            // 同色柔光
            fillPaint.setColor(withAlpha(accent, 0.20f + 0.10f * pulse));
            canvas.drawCircle(cx, cy, rad + 3.5f * d, fillPaint);
            fillPaint.setColor(withAlpha(accent, 0.64f));
            canvas.drawCircle(cx, cy, rad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.30f));
            canvas.drawCircle(cx, cy, rad, strokePaint);
        } else {
            fillPaint.setColor(COLOR_GLASS_DARK);
            canvas.drawCircle(cx, cy, rad, fillPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
            strokePaint.setColor(COLOR_GLASS_BORDER);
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
        float box = rad * 0.92f;
        if (box > 28f * d) box = 28f * d;
        drawIcon(canvas, it.icon, cx, cy, box, COLOR_TEXT, 1f);
    }

    private void drawMediaButton(Canvas canvas, Item it, long now) {
        boolean avail = safeMediaAvailable();
        boolean pressed = it == pressedTarget;
        float press = pressed ? pressT : 0f;
        float pulse = pulseValue(it, now);
        float scale = 1f - 0.08f * press + 0.04f * pulse;
        float rad = it.rad * scale;
        float cx = it.cx, cy = it.cy;
        float bodyAlpha = avail ? 1f : 0.45f;

        fillPaint.setShader(null);
        fillPaint.setColor(withAlpha(COLOR_TEXT, 0.12f * bodyAlpha));
        canvas.drawCircle(cx, cy, rad, fillPaint);
        if (press > 0.01f && avail) {
            fillPaint.setColor(withAlpha(COLOR_TEXT, 0.18f * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
        }
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(withAlpha(COLOR_TEXT, 0.14f * bodyAlpha));
        canvas.drawCircle(cx, cy, rad, strokePaint);
        if (pulse > 0.01f && avail) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(withAlpha(COLOR_TEXT, 0.42f * pulse));
            canvas.drawCircle(cx, cy, rad + 3f * d, strokePaint);
        }
        String icon;
        float box;
        if ("media_play".equals(it.id)) {
            icon = safeMediaPlaying() ? "pause" : "play";
            box = 22f * d;
        } else {
            icon = "media_prev".equals(it.id) ? "backward" : "forward";
            box = 20f * d;
        }
        drawIcon(canvas, icon, cx, cy, box, COLOR_TEXT, avail ? 1f : 0.45f);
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
            fillPaint.setColor(withAlpha(0xFFFFFFFF, active ? 0.42f : 0.35f));
            canvas.drawRect(it.l, top, it.r, it.b, fillPaint);
            if (frac > 0.02f) {
                // 填充顶边的玻璃高光
                fillPaint.setColor(withAlpha(0xFFFFFFFF, 0.42f));
                canvas.drawRect(it.l, top, it.r, top + 1.2f * d, fillPaint);
            }
        } finally {
            canvas.restoreToCount(s);
        }
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(withAlpha(0xFFFFFFFF, active ? 0.42f : 0.22f));
        canvas.drawRoundRect(tmpRect, rad, rad, strokePaint);

        float iconBox = 24f * d;
        float icy = it.b - Math.max(22f * d, iconBox * 0.90f + 10f * d);
        int iconColor = "volume".equals(it.id) ? 0xFF5AC8FA : COLOR_TEXT;
        drawIcon(canvas, it.icon, it.cx, icy, iconBox, iconColor, active ? 1f : 0.94f);
    }

    // ------------------------------------------------------------------ icon / paint helpers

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

    // ------------------------------------------------------------------ state helpers (safe)

    private boolean isActive(String id) {
        if (id == null) return false;
        switch (id) {
            case "silent": return safeRingerMode() != 2;
            case "rotation": return safeRotationLocked();
            case "autobrightness": return safeAutoBrightness();
            case "flashlight": return safeFlashlightOn();
            case "airplane": return safeAirplaneOn();
            case "lowpower": return safeLowPowerOn();
            case "moon": return safeDndOn();
            case "hotspot": return safeHotspotOn();
            default: return false;
        }
    }

    private int activeColor(String id) {
        if (id == null) return 0;
        switch (id) {
            case "silent": return ACCENT_RED;
            case "rotation": return ACCENT_ORANGE;
            case "autobrightness": return ACCENT_YELLOW;
            case "flashlight": return ACCENT_YELLOW;
            case "airplane": return ACCENT_ORANGE;
            case "lowpower": return ACCENT_YELLOW;
            case "moon": return ACCENT_PURPLE;
            case "hotspot": return ACCENT_GREEN;
            default: return 0;
        }
    }

    private boolean isItemDisabled(Item it) {
        return it != null && it.kind == KIND_MEDIA_BTN && !safeMediaAvailable();
    }

    private boolean safeWifiOn() { try { return cc != null && cc.wifiOn(); } catch (Throwable t) { return false; } }
    private boolean safeWifiConnected() { try { return cc != null && cc.wifiConnected(); } catch (Throwable t) { return false; } }
    private String safeWifiName() {
        try {
            String s = cc != null ? cc.wifiName() : "";
            return clean(s);
        } catch (Throwable t) {
            return "";
        }
    }
    private boolean safeMobileDataOn() { try { return cc != null && cc.mobileDataOn(); } catch (Throwable t) { return false; } }
    private boolean safeAirplaneOn() { try { return cc != null && cc.airplaneOn(); } catch (Throwable t) { return false; } }
    private boolean safeBluetoothOn() { try { return cc != null && cc.bluetoothOn(); } catch (Throwable t) { return false; } }
    private boolean safeBluetoothConnected() { try { return cc != null && cc.bluetoothConnected(); } catch (Throwable t) { return false; } }
    private String safeBluetoothName() {
        try {
            String s = cc != null ? cc.bluetoothName() : "";
            return clean(s);
        } catch (Throwable t) {
            return "";
        }
    }
    private boolean safeHotspotOn() { try { return cc != null && cc.hotspotOn(); } catch (Throwable t) { return false; } }
    private boolean safeDndOn() { try { return cc != null && cc.dndOn(); } catch (Throwable t) { return false; } }
    private int safeRingerMode() { try { return cc != null ? cc.ringerMode() : 2; } catch (Throwable t) { return 2; } }
    private boolean safeRotationLocked() { try { return cc != null && cc.rotationLocked(); } catch (Throwable t) { return false; } }
    private boolean safeLowPowerOn() { try { return cc != null && cc.lowPowerOn(); } catch (Throwable t) { return false; } }
    private boolean safeFlashlightOn() { try { return cc != null && cc.flashlightOn(); } catch (Throwable t) { return false; } }
    private boolean safeAutoBrightness() { try { return cc != null && cc.autoBrightness(); } catch (Throwable t) { return false; } }
    private boolean safeMediaAvailable() { try { return cc != null && cc.mediaAvailable(); } catch (Throwable t) { return false; } }
    private boolean safeMediaPlaying() { try { return cc != null && cc.mediaPlaying(); } catch (Throwable t) { return false; } }
    private String safeMediaTitle() { try { return clean(cc != null ? cc.mediaTitle() : ""); } catch (Throwable t) { return ""; } }
    private String safeMediaArtist() { try { return clean(cc != null ? cc.mediaArtist() : ""); } catch (Throwable t) { return ""; } }
    private Bitmap safeMediaArtwork() {
        try {
            Bitmap b = cc != null ? cc.mediaArtwork() : null;
            if (b != null && (b.isRecycled() || b.getWidth() <= 0 || b.getHeight() <= 0)) return null;
            return b;
        } catch (Throwable t) {
            return null;
        }
    }
    private String safeDateHeader() {
        String s = "";
        try {
            s = clean(cc != null ? cc.dateHeader() : "");
        } catch (Throwable t) {
            s = "";
        }
        if (!s.isEmpty()) return s;
        // IosCC 未实现时的兜底：只给公历 MM/dd 周X（农历由 IosCC.dateHeader() 提供）；按天缓存避免每帧分配
        try {
            Calendar cal = Calendar.getInstance();
            int mo = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DAY_OF_MONTH);
            int key = cal.get(Calendar.YEAR) * 10000 + mo * 100 + day;
            if (key != fallbackDateKey) {
                String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
                fallbackDate = String.format(Locale.US, "%02d/%02d %s",
                        mo, day, wd[cal.get(Calendar.DAY_OF_WEEK) - 1]);
                fallbackDateKey = key;
            }
            return fallbackDate == null ? "" : fallbackDate;
        } catch (Throwable t) {
            return "";
        }
    }
    private String safeCarrierLabel() {
        String s = "";
        try {
            s = clean(cc != null ? cc.carrierLabel() : "");
        } catch (Throwable t) {
            s = "";
        }
        return s.isEmpty() ? "蜂窝网络" : s;
    }
    private String safeCarrierLabelRaw() {
        try {
            return clean(cc != null ? cc.carrierLabel() : "");
        } catch (Throwable t) {
            return "";
        }
    }
    private int safeBatteryPercent() {
        try {
            return clampInt(cc != null ? cc.batteryPercent() : 100, 0, 100);
        } catch (Throwable t) {
            return 100;
        }
    }
    private boolean safeBatteryCharging() {
        try {
            return cc != null && cc.batteryCharging();
        } catch (Throwable t) {
            return false;
        }
    }
    private int safeSignalLevel() {
        try {
            return clampInt(cc != null ? cc.signalLevel() : 4, 0, 4);
        } catch (Throwable t) {
            return 4;
        }
    }
    private int safeWifiLevel() {
        try {
            return clampInt(cc != null ? cc.wifiLevel() : 3, 0, 3);
        } catch (Throwable t) {
            return 3;
        }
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

    private static String clean(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t;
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

    private int safeBrightness() { try { return cc != null ? clampInt(cc.brightness(), 0, 100) : 50; } catch (Throwable t) { return 50; } }
    private int safeVolume() { try { return cc != null ? clampInt(cc.volume(), 0, 100) : 50; } catch (Throwable t) { return 50; } }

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
            } else {
                float rr = it.rad + (it.kind == KIND_MEDIA_BTN ? 2f * d : 7f * d);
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
                case "record": cc.openRecorder(); break;
                case "silent": cc.toggleRinger(); break;
                case "rotation": cc.toggleRotationLock(); break;
                case "autobrightness": cc.toggleAutoBrightness(); break;
                case "flashlight": cc.toggleFlashlight(); break;
                case "airplane": cc.toggleAirplane(); break;
                case "lowpower": cc.toggleLowPower(); break;
                case "mirroring": cc.toggleScreenMirroring(); break;
                case "moon": cc.toggleDnd(); break;
                case "hotspot": cc.toggleHotspot(); break;
                case "calculator": cc.openCalculator(); break;
                case "camera": cc.openCamera(); break;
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
