package com.vos.iosbar;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * 仿 iOS 18/26 控制中心全屏面板（v4.29）。
 *
 * <p>由 {@link QShadeBar} 在 {@code cc_style=ios} 时挂到 NotificationShadeWindowView 上；
 * 数据/动作全部通过 {@link IosCC}，本类只负责绘制与触摸/动画。两页：
 * 第 0 页（连接卡 + 音乐卡、2x2 圆按钮 + 亮度/音量竖滑块、4 个圆按钮），第 1 页（8 个圆按钮网格）。
 * 顶部状态栏由 QShadeBar 的 IosBarView overlay 负责（z 更高），本视图只预留 topInset。</p>
 */
final class IosControlCenterView extends View {
    private static final String TAG = "iOSBar";

    // ---- palette ----
    private static final int COLOR_BG_TOP = 0xFF0A0A0D;
    private static final int COLOR_BG_BOTTOM = 0xFF15151B;
    private static final int COLOR_CARD = 0x26FFFFFF;
    private static final int COLOR_CARD_BORDER = 0x24FFFFFF;
    private static final int COLOR_BLUE = 0xFF0A84FF;
    private static final int COLOR_BTN_OFF = 0x33FFFFFF;
    private static final int COLOR_TRACK = 0x33FFFFFF;
    private static final int COLOR_FILL = 0xF4FFFFFF;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_TEXT_DIM = 0x99FFFFFF;
    private static final int COLOR_DARK_ICON = 0xFF121216;

    private static final int KIND_BTN = 0;
    private static final int KIND_SLIDER = 1;
    private static final int KIND_DOT = 2;
    private static final int KIND_MEDIA_BTN = 3;

    private static final long SLIDER_SEND_GAP_MS = 60L;
    private static final long PENDING_MS = 750L;
    private static final float HORIZONTAL_SWIPE_RATIO = 0.35f;

    private static final class Item {
        int kind;
        String id;
        String icon;
        float l, t, r, b, cx, cy, rad;
        int dotPage;
        boolean media;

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
    private final PorterDuffColorFilter filterWhite =
            new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);
    private final PorterDuffColorFilter filterDark =
            new PorterDuffColorFilter(COLOR_DARK_ICON, PorterDuff.Mode.SRC_IN);
    private final Path clipPath = new Path();
    private final RectF tmpRect = new RectF();
    private final RectF tmpDst = new RectF();
    private final RectF cardConn = new RectF();
    private final RectF cardMusic = new RectF();
    private final List<Item> page0 = new ArrayList<>();
    private final List<Item> page1 = new ArrayList<>();
    private final List<Item> dots = new ArrayList<>();
    private final HashMap<String, Bitmap> iconCache = new HashMap<>();
    private final HashSet<String> iconMissing = new HashSet<>();
    private LinearGradient bgShader;
    private int lastW, lastH;
    private float lastTopInset = -1f;
    private float topInset;
    private float cardH, cardW, row1Y, row2Y, row3Y, dotsY;
    private float coverL, coverT, coverSize;
    private float mediaPrevCx, mediaPlayCx, mediaNextCx, mediaBtnCy, mediaBtnRad;

    // ---- state ----
    private boolean shown;
    private float showT = 1f;
    private ValueAnimator showAnim;
    private int currentPage;
    private float pageScroll;             // px, 0..w
    private boolean pageAnimating;
    private ValueAnimator pageAnim;
    private boolean draggingPage;
    private float startPageScroll;
    private float collapseLift;
    private float downX, downY, lastX, lastY, lastMoveAt, velX;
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
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.LEFT);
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

    /** QShadeBar 在真正显示时调用：启动轮询/监听、播放入场动画（alpha 0→1 + scale 0.96→1，180ms）。 */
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
        startShowAnim();
        postInvalidateOnAnimation();
        IslandGlass.always("ioscc ui show page=" + currentPage);
    }

    /** QShadeBar 隐藏/收起/关闭定制/熄屏时调用：停止轮询/监听并复位触摸、动画。 */
    void onHidden() {
        boolean was = shown;
        shown = false;
        ValueAnimator oldShow = showAnim;
        showAnim = null;
        cancelAnim(oldShow);
        ValueAnimator oldPage = pageAnim;
        pageAnim = null;
        cancelAnim(oldPage);
        pageAnimating = false;
        ValueAnimator oldPress = pressAnim;
        pressAnim = null;
        cancelAnim(oldPress);
        pressedTarget = null;
        pulseTarget = null;
        pressT = 0f;
        sliderDragging = false;
        sliderTarget = null;
        draggingPage = false;
        collapsing = false;
        collapseLift = 0f;
        activePointerId = -1;
        gestureMoved = false;
        pageScroll = currentPage * getWidth();
        showT = 1f;
        try {
            if (cc != null) cc.stop();
        } catch (Throwable t) {
            logErr("stop " + t);
        }
        if (was) IslandGlass.always("ioscc ui hide page=" + currentPage);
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
        ValueAnimator oldPage = pageAnim;
        pageAnim = null;
        cancelAnim(oldPage);
        ValueAnimator oldPress = pressAnim;
        pressAnim = null;
        cancelAnim(oldPress);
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
        pageScroll = currentPage * w;
    }

    // ------------------------------------------------------------------ layout

    private void rebuildLayout(int w, int h) {
        if (w <= 0 || h <= 0) return;
        lastW = w;
        lastH = h;
        lastTopInset = topInset;
        page0.clear();
        page1.clear();
        dots.clear();
        float m = 16f * d;
        float gap = 12f * d;
        dotsY = h - 26f * d;
        bgShader = new LinearGradient(0f, 0f, 0f, h, COLOR_BG_TOP, COLOR_BG_BOTTOM,
                Shader.TileMode.CLAMP);
        float top = topInset + 8f * d;
        float contentBottom = dotsY - 16f * d;
        float avail = contentBottom - top - 64f * d - gap * 2f;
        cardH = Math.max(84f * d, Math.min(180f * d, avail / 2f));
        cardW = (w - 2f * m - gap) / 2f;
        row1Y = top;
        row2Y = row1Y + cardH + gap;
        row3Y = row2Y + cardH + gap;

        // ---- row 1: connectivity card (left) + music card (right) ----
        cardConn.set(m, row1Y, m + cardW, row1Y + cardH);
        cardMusic.set(m + cardW + gap, row1Y, m + 2f * cardW + gap, row1Y + cardH);
        float connGap = 18f * d;
        float connD = Math.min(52f * d, (cardH - 24f * d - connGap) / 2f);
        if (connD < 24f * d) connD = Math.max(18f * d, connD);
        float half = (connD + connGap) / 2f;
        float ccx = cardConn.centerX(), ccy = cardConn.centerY();
        addButton(page0, "airplane", "airplane", ccx - half, ccy - half, connD / 2f);
        addButton(page0, "cellular", "cellular", ccx + half, ccy - half, connD / 2f);
        addButton(page0, "wifi", "wifi", ccx - half, ccy + half, connD / 2f);
        addButton(page0, "bluetooth", "bluetooth", ccx + half, ccy + half, connD / 2f);

        // music card geometry
        float pad = 12f * d;
        coverSize = Math.min(66f * d, Math.min(cardW - 2f * pad, cardH - 2f * pad - 36f * d));
        if (coverSize < 28f * d) coverSize = Math.max(20f * d, cardW - 2f * pad);
        coverL = cardMusic.left + pad;
        coverT = cardMusic.top + pad;
        mediaBtnCy = cardMusic.bottom - Math.min(30f * d, cardH * 0.17f);
        mediaBtnRad = Math.min(24f * d, Math.min(cardW * 0.16f, cardH * 0.15f));
        mediaPrevCx = cardMusic.left + Math.max(pad + mediaBtnRad, cardW * 0.20f);
        mediaPlayCx = cardMusic.centerX();
        mediaNextCx = cardMusic.right - Math.max(pad + mediaBtnRad, cardW * 0.20f);
        addMediaButton(page0, "media_prev", mediaPrevCx, mediaBtnCy, mediaBtnRad);
        addMediaButton(page0, "media_play", mediaPlayCx, mediaBtnCy, mediaBtnRad);
        addMediaButton(page0, "media_next", mediaNextCx, mediaBtnCy, mediaBtnRad);

        // ---- row 2: 2x2 buttons (left) + two vertical sliders (right) ----
        float sliderW = Math.min(74f * d, Math.max(56f * d, (w - 2f * m - 12f * d) * 0.24f));
        float sliderGap = 12f * d;
        float slider2R = w - m, slider2L = slider2R - sliderW;
        float slider1R = slider2L - sliderGap, slider1L = slider1R - sliderW;
        float leftL = m, leftR = slider1L - 12f * d;
        float leftW = Math.max(40f * d, leftR - leftL);
        float g2 = 18f * d;
        float d2 = Math.min(52f * d, Math.min((leftW - g2) / 2f, (cardH - g2) / 2f));
        if (d2 < 20f * d) {
            g2 = 8f * d;
            d2 = Math.max(16f * d, Math.min(52f * d, Math.min((leftW - g2) / 2f, (cardH - g2) / 2f)));
        }
        float span = d2 * 2f + g2;
        float sx = leftL + (leftW - span) / 2f;
        float sy = row2Y + (cardH - span) / 2f;
        float c1 = sx + d2 / 2f, c2 = sx + d2 + g2 + d2 / 2f;
        float r1 = sy + d2 / 2f, r2 = sy + d2 + g2 + d2 / 2f;
        addButton(page0, "rotation", "rotation", c1, r1, d2 / 2f);
        addButton(page0, "silent", "silent", c2, r1, d2 / 2f);
        addButton(page0, "moon", "moon", c1, r2, d2 / 2f);
        addButton(page0, "lowpower", "lowpower", c2, r2, d2 / 2f);
        addSlider(page0, "brightness", "sun", slider1L, row2Y, slider1R, row2Y + cardH);
        addSlider(page0, "volume", "speaker", slider2L, row2Y, slider2R, row2Y + cardH);

        // ---- row 3: 4 round buttons ----
        float d3 = 64f * d;
        float g3 = (w - 2f * m - 4f * d3) / 3f;
        if (g3 < 8f * d) {
            g3 = 8f * d;
            d3 = Math.max(36f * d, (w - 2f * m - 3f * g3) / 4f);
        }
        float x0 = (w - (4f * d3 + 3f * g3)) / 2f + d3 / 2f;
        float cy3 = row3Y + d3 / 2f;
        addButton(page0, "flashlight", "flashlight", x0, cy3, d3 / 2f);
        addButton(page0, "timer", "timer", x0 + (d3 + g3), cy3, d3 / 2f);
        addButton(page0, "calculator", "calculator", x0 + 2f * (d3 + g3), cy3, d3 / 2f);
        addButton(page0, "camera", "camera", x0 + 3f * (d3 + g3), cy3, d3 / 2f);

        // ---- page 1: 4 x 2 large round buttons ----
        float d4 = 64f * d;
        float gx = (w - 2f * m - 4f * d4) / 3f;
        if (gx < 10f * d) {
            gx = 10f * d;
            d4 = Math.max(36f * d, (w - 2f * m - 3f * gx) / 4f);
        }
        gx = Math.min(gx, 46f * d);
        float gy = 28f * d;
        float gridW = 4f * d4 + 3f * gx;
        float gridH = 2f * d4 + gy;
        float gridX = (w - gridW) / 2f;
        float gridY = row1Y + 38f * d;
        if (gridY + gridH > dotsY - 20f * d) {
            gridY = Math.max(row1Y, (dotsY - 20f * d - gridH) / 2f);
        }
        String[][] p1 = {
                {"flashlight", "flashlight"}, {"timer", "timer"},
                {"calculator", "calculator"}, {"camera", "camera"},
                {"record", "record"}, {"hotspot", "hotspot"},
                {"mirroring", "mirroring"}, {"settings", "settings"}
        };
        for (int i = 0; i < p1.length; i++) {
            int col = i % 4, row = i / 4;
            float cx = gridX + d4 / 2f + col * (d4 + gx);
            float cy = gridY + d4 / 2f + row * (d4 + gy);
            addButton(page1, p1[i][0], p1[i][1], cx, cy, d4 / 2f);
        }

        // ---- page dots ----
        float dotSpacing = 18f * d;
        float dcx = w / 2f;
        for (int p = 0; p < 2; p++) {
            Item it = new Item(KIND_DOT, "dot_" + p);
            it.dotPage = p;
            it.cx = dcx + (p == 0 ? -dotSpacing / 2f : dotSpacing / 2f);
            it.cy = dotsY;
            it.rad = 4f * d;
            it.l = it.cx - 13f * d;
            it.r = it.cx + 13f * d;
            it.t = it.cy - 13f * d;
            it.b = it.cy + 13f * d;
            dots.add(it);
        }
        if (pageAnim == null && !draggingPage) pageScroll = currentPage * w;
    }

    private static void addButton(List<Item> list, String id, String icon, float cx, float cy, float rad) {
        Item it = new Item(KIND_BTN, id);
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
        Item it = new Item(KIND_MEDIA_BTN, id);
        it.media = true;
        it.cx = cx;
        it.cy = cy;
        it.rad = rad;
        it.l = cx - rad;
        it.r = cx + rad;
        it.t = cy - rad;
        it.b = cy + rad;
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
            int lift = canvas.save();
            if (Math.abs(collapseLift) > 0.5f) canvas.translate(0f, collapseLift);
            canvas.save();
            canvas.translate(-pageScroll, 0f);
            drawPage0(canvas, now);
            canvas.restore();
            canvas.save();
            canvas.translate(w - pageScroll, 0f);
            drawPage1(canvas, now);
            canvas.restore();
            canvas.restoreToCount(lift);
            drawDots(canvas, w, now);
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
        // 不透明深色底（盖住底下的原生/参考控制中心，避免透出重影），再叠两团很淡的光晕模拟 iOS 壁纸模糊
        if (bgShader != null) fillPaint.setShader(bgShader);
        else fillPaint.setShader(null);
        fillPaint.setColor(COLOR_BG_TOP);
        canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
        try {
            fillPaint.setShader(new RadialGradient(w * 0.18f, h * 0.16f, Math.max(w, h) * 0.55f,
                    0x33405BFF, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
            fillPaint.setShader(new RadialGradient(w * 0.92f, h * 0.58f, Math.max(w, h) * 0.5f,
                    0x22FF7A4D, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
            fillPaint.setShader(new RadialGradient(w * 0.55f, h * 0.95f, Math.max(w, h) * 0.55f,
                    0x1A7C6BFF, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0f, 0f, (float) w, (float) h, fillPaint);
        } catch (Throwable ignored) {
        }
        fillPaint.setShader(null);
    }

    private void drawPage0(Canvas canvas, long now) {
        drawCard(canvas, cardConn);
        drawCard(canvas, cardMusic);
        drawConnectivity(canvas, now);
        drawMusicCard(canvas, now);
        for (int i = 0; i < page0.size(); i++) {
            Item it = page0.get(i);
            if (it.kind == KIND_SLIDER) drawSlider(canvas, it);
        }
        for (int i = 0; i < page0.size(); i++) {
            Item it = page0.get(i);
            if (it.kind == KIND_BTN) drawCircleButton(canvas, it, now);
        }
    }

    private void drawPage1(Canvas canvas, long now) {
        for (int i = 0; i < page1.size(); i++) {
            Item it = page1.get(i);
            if (it.kind == KIND_BTN) drawCircleButton(canvas, it, now);
        }
    }

    private void drawCard(Canvas canvas, RectF r) {
        float radius = 26f * d;
        fillPaint.setShader(null);
        fillPaint.setColor(COLOR_CARD);
        canvas.drawRoundRect(r, radius, radius, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1f, 1f * d));
        strokePaint.setColor(COLOR_CARD_BORDER);
        canvas.drawRoundRect(r, radius, radius, strokePaint);
    }

    private void drawConnectivity(Canvas canvas, long now) {
        // Buttons themselves are drawn by drawPage0 from page0 list.
    }

    private void drawCircleButton(Canvas canvas, Item it, long now) {
        boolean active = isActive(it.id);
        boolean pressed = it == pressedTarget;
        float press = (pressed ? pressT : 0f);
        float scale = 1f - 0.10f * press;
        float pulse = pulseValue(it, now);
        scale += 0.045f * pulse;
        float rad = it.rad * scale;
        float cx = it.cx, cy = it.cy;
        fillPaint.setShader(null);
        // 注意：COLOR_BTN_OFF 自带 alpha(0x33)；不能再 setAlpha(255)，否则未激活圆钮会变成实心白，
        // 白色图标在白底上就“消失”了（v4.32 截图里的空白圆）。
        fillPaint.setColor(active ? COLOR_BLUE : COLOR_BTN_OFF);
        canvas.drawCircle(cx, cy, rad, fillPaint);
        if (press > 0.01f) {
            fillPaint.setColor(0xFFFFFFFF);
            fillPaint.setAlpha((int) (48f * press));
            canvas.drawCircle(cx, cy, rad, fillPaint);
            fillPaint.setAlpha(255);
        }
        if (pulse > 0.01f) {
            strokePaint.setStrokeWidth(2f * d);
            strokePaint.setColor(0xFFFFFFFF);
            strokePaint.setAlpha((int) (110f * pulse));
            canvas.drawCircle(cx, cy, rad + 3f * d, strokePaint);
            strokePaint.setAlpha(255);
        }
        float box = it.rad * 1.12f;
        drawIcon(canvas, it.icon, cx, cy, box, COLOR_TEXT, 1f);
    }

    private void drawSlider(Canvas canvas, Item it) {
        float r = (it.r - it.l) / 2f;
        float rad = Math.min(r, (it.b - it.t) / 2f);
        tmpRect.set(it.l, it.t, it.r, it.b);
        fillPaint.setShader(null);
        fillPaint.setColor(COLOR_TRACK);
        canvas.drawRoundRect(tmpRect, rad, rad, fillPaint);
        int val = displaySliderValue(it.id);
        float frac = clamp01(val / 100f);
        float top = it.b - (it.b - it.t) * frac;
        // fill clipped by the capsule
        clipPath.reset();
        clipPath.addRoundRect(tmpRect, rad, rad, Path.Direction.CW);
        int s = canvas.save();
        canvas.clipPath(clipPath);
        fillPaint.setColor(COLOR_FILL);
        canvas.drawRect(it.l, top, it.r, it.b, fillPaint);
        canvas.restoreToCount(s);
        // bottom icon: dark when filled behind it, white on dark track
        float iconBox = Math.min(26f * d, (it.r - it.l) * 0.46f);
        float icy = it.b - Math.max(22f * d, iconBox * 0.85f);
        boolean dark = frac > 0.20f;
        drawIcon(canvas, it.icon, it.cx, icy, iconBox, dark ? COLOR_DARK_ICON : COLOR_TEXT,
                dark ? 0.88f : 0.92f);
    }

    private void drawMusicCard(Canvas canvas, long now) {
        boolean avail = safeMediaAvailable();
        Bitmap art = avail ? safeMediaArtwork() : null;
        RectF cr = tmpRect;
        cr.set(coverL, coverT, coverL + coverSize, coverT + coverSize);
        float crad = 16f * d;
        if (art != null && !art.isRecycled()) {
            clipPath.reset();
            clipPath.addRoundRect(cr, crad, crad, Path.Direction.CW);
            int s = canvas.save();
            canvas.clipPath(clipPath);
            try {
                float bw = art.getWidth(), bh = art.getHeight();
                if (bw > 0 && bh > 0) {
                    float sc = Math.max(cr.width() / bw, cr.height() / bh);
                    float dw = bw * sc, dh = bh * sc;
                    float dx = cr.left + (cr.width() - dw) / 2f;
                    float dy = cr.top + (cr.height() - dh) / 2f;
                    tmpDst.set(dx, dy, dx + dw, dy + dh);
                    canvas.drawBitmap(art, null, tmpDst, bitmapPaint);
                }
            } finally {
                canvas.restoreToCount(s);
            }
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0x22FFFFFF);
            canvas.drawRoundRect(cr, crad, crad, fillPaint);
            drawIcon(canvas, "music", cr.centerX(), cr.centerY(), coverSize * 0.42f,
                    COLOR_TEXT, 0.72f);
        }
        // title + artist
        float tx = cr.right + 10f * d;
        float maxW = Math.max(24f * d, cardMusic.right - 12f * d - tx);
        String title = safeMediaTitle();
        if (!avail) title = "未在播放";
        else if (title == null || title.trim().isEmpty()) title = "未知歌曲";
        String artist = avail ? safeMediaArtist() : "";
        if (artist == null) artist = "";
        textPaint.setTypeface(tfSemi);
        textPaint.setTextSize(14.5f * d);
        textPaint.setColor(COLOR_TEXT);
        textPaint.setAlpha(255);
        float titleY = cardMusic.top + Math.min(coverSize * 0.52f, 32f * d);
        canvas.drawText(ellipsize(textPaint, title, maxW), tx, titleY, textPaint);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(12.5f * d);
        textPaint.setColor(COLOR_TEXT_DIM);
        textPaint.setAlpha(avail ? 255 : 130);
        float artistY = titleY + 19f * d;
        if (!artist.isEmpty()) {
            canvas.drawText(ellipsize(textPaint, artist, maxW), tx, artistY, textPaint);
        }
        // media transport buttons
        float iconAlpha = avail ? 1f : 0.35f;
        for (int i = 0; i < page0.size(); i++) {
            Item it = page0.get(i);
            if (it.kind != KIND_MEDIA_BTN) continue;
            float press = (it == pressedTarget ? pressT : 0f);
            if (press > 0.01f) {
                fillPaint.setShader(null);
                fillPaint.setColor(0xFFFFFFFF);
                fillPaint.setAlpha((int) (40f * press));
                canvas.drawCircle(it.cx, it.cy, it.rad * 1.25f, fillPaint);
                fillPaint.setAlpha(255);
            }
            String icon;
            float box;
            if ("media_play".equals(it.id)) {
                icon = safeMediaPlaying() ? "pause" : "play";
                box = it.rad * 1.5f;
            } else {
                icon = "media_prev".equals(it.id) ? "backward" : "forward";
                box = it.rad * 1.25f;
            }
            float scale = 1f - 0.12f * press;
            drawIcon(canvas, icon, it.cx, it.cy, box * scale, COLOR_TEXT, iconAlpha);
        }
    }

    private void drawDots(Canvas canvas, int w, long now) {
        int active = currentPage;
        if (w > 0) {
            float p = pageScroll / w;
            if (p < 0f) p = 0f;
            if (p > 1f) p = 1f;
            active = Math.round(p);
        }
        for (int i = 0; i < dots.size(); i++) {
            Item it = dots.get(i);
            boolean on = it.dotPage == active;
            float press = (it == pressedTarget ? pressT : 0f);
            float pulse = pulseValue(it, now);
            float r = it.rad * (1f + 0.12f * pulse + 0.10f * press);
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFFFFFFF);
            fillPaint.setAlpha(on ? 240 : 92);
            canvas.drawCircle(it.cx, it.cy, r, fillPaint);
            fillPaint.setAlpha(255);
        }
    }

    private float pulseValue(Item it, long now) {
        if (it == null || it != pulseTarget) return 0f;
        float t = (now - pulseStart) / 150f;
        if (t < 0f) return 0f;
        if (t >= 1f) return 0f;
        return t < 0.35f ? (t / 0.35f) : ((1f - t) / 0.65f);
    }

    private void drawIcon(Canvas canvas, String name, float cx, float cy, float box,
                          int color, float alpha) {
        if (box <= 0.1f || alpha <= 0.01f) return;
        Bitmap bm = icon(name);
        if (bm == null || bm.isRecycled()) {
            // last-resort vector fallback: small rounded dot, never crash / blank screen
            fillPaint.setShader(null);
            fillPaint.setColor(color);
            fillPaint.setAlpha((int) (255f * clamp01(alpha)));
            canvas.drawCircle(cx, cy, Math.max(2f * d, box * 0.18f), fillPaint);
            fillPaint.setAlpha(255);
            return;
        }
        float bw = bm.getWidth(), bh = bm.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float sc = Math.min(box / bw, box / bh);
        float dw = bw * sc, dh = bh * sc;
        iconPaint.setColorFilter(color == COLOR_TEXT ? filterWhite : filterDark);
        iconPaint.setAlpha((int) (255f * clamp01(alpha)));
        tmpDst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f);
        canvas.drawBitmap(bm, null, tmpDst, iconPaint);
        iconPaint.setAlpha(255);
        iconPaint.setColorFilter(null);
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
            case "airplane": return safeAirplaneOn();
            case "cellular": return safeMobileDataOn();
            case "wifi": return safeWifiOn();
            case "bluetooth": return safeBluetoothOn();
            case "rotation": return safeRotationLocked();
            case "silent": return safeRingerMode() != 2;
            case "moon": return safeDndOn();
            case "lowpower": return safeLowPowerOn();
            case "flashlight": return safeFlashlightOn();
            case "hotspot": return safeHotspotOn();
            default: return false;
        }
    }

    private boolean isItemDisabled(Item it) {
        return it != null && it.kind == KIND_MEDIA_BTN && !safeMediaAvailable();
    }

    private boolean safeWifiOn() { try { return cc != null && cc.wifiOn(); } catch (Throwable t) { return false; } }
    private boolean safeAirplaneOn() { try { return cc != null && cc.airplaneOn(); } catch (Throwable t) { return false; } }
    private boolean safeMobileDataOn() { try { return cc != null && cc.mobileDataOn(); } catch (Throwable t) { return false; } }
    private boolean safeBluetoothOn() { try { return cc != null && cc.bluetoothOn(); } catch (Throwable t) { return false; } }
    private boolean safeHotspotOn() { try { return cc != null && cc.hotspotOn(); } catch (Throwable t) { return false; } }
    private boolean safeDndOn() { try { return cc != null && cc.dndOn(); } catch (Throwable t) { return false; } }
    private int safeRingerMode() { try { return cc != null ? cc.ringerMode() : 2; } catch (Throwable t) { return 2; } }
    private boolean safeRotationLocked() { try { return cc != null && cc.rotationLocked(); } catch (Throwable t) { return false; } }
    private boolean safeLowPowerOn() { try { return cc != null && cc.lowPowerOn(); } catch (Throwable t) { return false; } }
    private boolean safeFlashlightOn() { try { return cc != null && cc.flashlightOn(); } catch (Throwable t) { return false; } }
    private boolean safeMediaAvailable() { try { return cc != null && cc.mediaAvailable(); } catch (Throwable t) { return false; } }
    private boolean safeMediaPlaying() { try { return cc != null && cc.mediaPlaying(); } catch (Throwable t) { return false; } }
    private String safeMediaTitle() { try { return cc != null ? cc.mediaTitle() : ""; } catch (Throwable t) { return ""; } }
    private String safeMediaArtist() { try { return cc != null ? cc.mediaArtist() : ""; } catch (Throwable t) { return ""; } }
    private Bitmap safeMediaArtwork() { try { return cc != null ? cc.mediaArtwork() : null; } catch (Throwable t) { return null; } }
    private int safeBrightness() { try { return cc != null ? clampInt(cc.brightness(), 0, 100) : 50; } catch (Throwable t) { return 50; } }
    private int safeVolume() { try { return cc != null ? clampInt(cc.volume(), 0, 100) : 50; } catch (Throwable t) { return 50; } }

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

    // ------------------------------------------------------------------ touch

    private Item hitTest(float x, float y) {
        for (int i = 0; i < dots.size(); i++) {
            Item it = dots.get(i);
            if (x >= it.l && x <= it.r && y >= it.t && y <= it.b) return it;
        }
        if (pageAnimating || draggingPage) return null;
        int w = getWidth();
        if (w <= 0 || Math.abs(pageScroll - currentPage * w) > 1.5f) return null;
        List<Item> list = currentPage == 0 ? page0 : page1;
        for (int i = list.size() - 1; i >= 0; i--) {
            Item it = list.get(i);
            if (it.kind == KIND_SLIDER) {
                float ex = 5f * d;
                if (x >= it.l - ex && x <= it.r + ex && y >= it.t && y <= it.b) return it;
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
            draggingPage = false;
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
            lastMoveAt = now;
            velX = 0f;
            gestureMoved = false;
            collapsing = false;
            draggingPage = false;
            collapseLift = 0f;
            pressedTarget = null;
            pulseTarget = null;
            if (!shown) return true;
            try {
                android.view.ViewParent p = getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(true);
            } catch (Throwable ignored) {
            }
            Item hit = hitTest(x, y);
            if (hit != null && hit.kind == KIND_DOT) {
                pressedTarget = hit;
                startPressAnim(1f);
            } else if (hit != null && hit.kind == KIND_SLIDER) {
                sliderTarget = hit;
                sliderDragging = true;
                sliderValue = sliderValueFromY(hit, y);
                lastSliderSendAt = 0L;
                sendSlider(true);
            } else if (hit != null && (hit.kind == KIND_BTN || hit.kind == KIND_MEDIA_BTN)
                    && !isItemDisabled(hit)) {
                pressedTarget = hit;
                startPressAnim(1f);
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            return true; // single-pointer interactions only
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
                lastMoveAt = now;
                invalidate();
                return true;
            }
            if (pressedTarget != null) {
                float dx = x - downX, dy = y - downY;
                if (dx * dx + dy * dy > touchSlop * touchSlop) {
                    pressedTarget = null;
                    startPressAnim(0f);
                    gestureMoved = true;
                }
            }
            float dx = x - downX, dy = y - downY;
            float dt = now - lastMoveAt;
            if (dt > 0f) {
                float vx = (x - lastX) / dt;
                velX = 0.65f * velX + 0.35f * vx;
            }
            if (pressedTarget == null) {
                if (!collapsing && !draggingPage && dy < -36f * d && -dy > 1.2f * Math.abs(dx)) {
                    collapsing = true;
                    gestureMoved = true;
                    collapseLift = Math.max(-46f * d, dy * 0.20f);
                    try {
                        if (cc != null) cc.collapse();
                    } catch (Throwable t) {
                        logErr("collapse " + t);
                    }
                    invalidate();
                } else if (!collapsing) {
                    if (!draggingPage && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.08f) {
                        draggingPage = true;
                        gestureMoved = true;
                        startPageScroll = currentPage * (float) getWidth();
                    }
                    if (draggingPage) {
                        float w = Math.max(1, getWidth());
                        float raw = startPageScroll - dx;
                        if (raw < 0f) raw = raw * 0.42f;
                        else if (raw > w) raw = w + (raw - w) * 0.42f;
                        float min = -HORIZONTAL_SWIPE_RATIO * w;
                        float max = w + HORIZONTAL_SWIPE_RATIO * w;
                        if (raw < min) raw = min;
                        if (raw > max) raw = max;
                        pageScroll = raw;
                        collapseLift = 0f;
                        invalidate();
                    } else if (gestureMoved) {
                        invalidate();
                    }
                } else {
                    collapseLift = Math.max(-46f * d, dy * 0.20f);
                    invalidate();
                }
            }
            lastX = x;
            lastY = y;
            lastMoveAt = now;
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
            } else if (draggingPage) {
                draggingPage = false;
                int w = Math.max(1, getWidth());
                if (cancel) {
                    animatePageTo(currentPage);
                } else {
                    // pageScroll 0=第0页, W=第1页：向左滑(dx<0)→pageScroll 增大→下一页
                    float off = pageScroll - currentPage * (float) w;
                    float fling = 0.35f * d;
                    int target = currentPage;
                    if (off > w * 0.20f || velX < -fling) {
                        if (currentPage < 1) target = currentPage + 1;
                    } else if (off < -w * 0.20f || velX > fling) {
                        if (currentPage > 0) target = currentPage - 1;
                    }
                    animatePageTo(target);
                }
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
        if (it.kind == KIND_DOT) {
            if (!pageAnimating && it.dotPage != currentPage) animatePageTo(it.dotPage);
            return;
        }
        if (isItemDisabled(it)) return;
        try {
            if (cc == null) return;
            switch (it.id) {
                case "airplane": cc.toggleAirplane(); break;
                case "cellular": cc.toggleMobileData(); break;
                case "wifi": cc.toggleWifi(); break;
                case "bluetooth": cc.toggleBluetooth(); break;
                case "rotation": cc.toggleRotationLock(); break;
                case "silent": cc.toggleRinger(); break;
                case "moon": cc.toggleDnd(); break;
                case "lowpower": cc.toggleLowPower(); break;
                case "flashlight": cc.toggleFlashlight(); break;
                case "timer": cc.openTimer(); break;
                case "calculator": cc.openCalculator(); break;
                case "camera": cc.openCamera(); break;
                case "record": cc.openRecorder(); break;
                case "hotspot": cc.toggleHotspot(); break;
                case "mirroring": cc.toggleScreenMirroring(); break;
                case "settings": cc.openVosSettings(); break;
                case "media_prev": cc.mediaPrevious(); break;
                case "media_play": cc.mediaPlayPause(); break;
                case "media_next": cc.mediaNext(); break;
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

    private void animatePageTo(int target) {
        target = Math.max(0, Math.min(1, target));
        ValueAnimator old = pageAnim;
        pageAnim = null;
        cancelAnim(old);
        int w = Math.max(1, getWidth());
        final int targetPage = target;
        final float targetPx = targetPage * (float) w;
        pageAnimating = true;
        draggingPage = false;
        ValueAnimator a = ValueAnimator.ofFloat(pageScroll, targetPx);
        a.setDuration(240L);
        try {
            a.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
        } catch (Throwable ignored) {
        }
        a.addUpdateListener(anim -> {
            try {
                pageScroll = (Float) anim.getAnimatedValue();
                postInvalidateOnAnimation();
            } catch (Throwable ignored) {
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator anim) {
                if (pageAnim == anim) {
                    pageAnim = null;
                    pageAnimating = false;
                    currentPage = targetPage;
                    pageScroll = targetPx;
                    postInvalidateOnAnimation();
                }
            }
        });
        pageAnim = a;
        try {
            a.start();
        } catch (Throwable t) {
            pageAnimating = false;
            currentPage = targetPage;
            pageScroll = targetPx;
            invalidate();
        }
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
