package com.vos.iosbar;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 控制中心自绘 overlay（ViewGroup，承载音乐卡片子 View）：
 *  - 右侧竖排三键工具栏：控制中心 / 音乐卡片 / 七合一（贴右缘垂直居中，宽约屏短边 9.4%）
 *  - page 0：原生 QS；只画工具栏、空白处不消费触摸
 *  - page 1：音乐卡片（子 View {@link ControlCenterMusic#create}），暗幕 + 音乐 View + 工具栏在上
 *  - page 2：七合一自绘面板（宽约 80.8%，首格宽条 + 两列方形 3..7 个）；音乐 View GONE，面板全屏覆盖
 *  - iOS 互动：按压轻微放大（3.5%/6%）+ 白色高光（overlay 绘制，ValueAnimator）
 *  - 颜色：off=0x26FFFFFF；on=自定义色（强制不透明）或 默认蓝/绿/橙
 *  - 触摸：page!=0 时整个 overlay 消费；音乐 View 先拿触摸（三按钮），其余落回 onTouchEvent：
 *    工具栏切页（0/1/2）、七合一面板磁贴单击/长按、空白点击回 page 0；page 0 仅工具栏命中
 */
final class ControlCenterOverlay extends ViewGroup {
    static final int PAGE_QS = 0;
    static final int PAGE_MUSIC = 1;
    static final int PAGE_SEVEN = 2;

    private static final String[] NAMES = {
            "WLAN", "个人热点", "移动数据", "定位服务", "飞行模式", "勿扰模式",
            "省电模式", "蓝牙", "手电筒", "深色模式", "自动旋转", "NFC"
    };
    private static final String[] KEYS = {
            "wifi", "hotspot", "cell", "location", "airplane", "dnd",
            "power", "bluetooth", "flashlight", "dark", "rotate", "nfc"
    };
    private static final int[] DEFAULT_ORDER = { 0, 1, 2, 3, 4, 5, 6 };

    private static final int COLOR_OFF = 0x26FFFFFF;
    private static final int COLOR_ON_DEFAULT = 0xFF3B82F6;
    private static final int COLOR_ON_AIRPLANE = 0xFFFF9500;
    private static final int COLOR_ON_GREEN = 0xFF22C55E;

    private static final int KIND_NONE = 0;
    private static final int KIND_TOOLBAR = 1;
    private static final int KIND_TILE = 2;
    private static final int KIND_BLANK = 3;

    private final Context ctx;
    private final float density;
    private final int touchSlop;
    private final int longPressDelay;
    private final Handler main = new Handler(Looper.getMainLooper());

    // paints
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titleWide = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fmTitle;
    private final Paint.FontMetrics fmWide;
    private final Paint.FontMetrics fmSub;
    private final RectF r = new RectF();
    private final RectF r2 = new RectF();
    private final RectF arcRect = new RectF();
    private final Path path = new Path();
    private final Path pathA = new Path();
    private final Path pathB = new Path();
    private final Path pathC = new Path();

    // prefs
    private boolean toolbarOn = true;
    private boolean iosOn = true;
    private String orderRaw = "";
    private String colorsRaw = "";
    private int[] specs = DEFAULT_ORDER.clone();
    private final Map<Integer, Integer> colors = new HashMap<>();
    private boolean[] states = new boolean[DEFAULT_ORDER.length];

    // runtime state
    private int page = PAGE_QS;
    private float toolbarAlpha;
    private float exp = 1f;
    private float panelT = 1f;

    // geometry
    private boolean geomReady;
    private int gw, gh;
    private float barW, barH, barLeft, barTop, btnH;
    private View musicView;
    private final RectF[] barRects = { new RectF(), new RectF(), new RectF() };
    private final RectF[] tileRects = new RectF[7];
    private final RectF[] discs = new RectF[7];
    private final RectF cardRect = new RectF();
    private float tileSize, wideH, gapPx, padPx;
    private float gridLeft, gridTop, gridW;

    // touch
    private float downX, downY;
    private boolean moved, longFired;
    private int pressedKind = KIND_NONE;
    private int pressedIdx = -1;
    private float pressT;
    private float pressTarget;
    private ValueAnimator pressAnim;
    private ValueAnimator panelAnim;

    ControlCenterOverlay(Context context) {
        super(context);
        ctx = context;
        density = Math.max(1f, context.getResources().getDisplayMetrics().density);
        float sd = context.getResources().getDisplayMetrics().scaledDensity;
        if (!(sd > 0f) || Float.isNaN(sd)) sd = density;
        touchSlop = Math.max(8, ViewConfiguration.get(context).getScaledTouchSlop());
        longPressDelay = Math.max(350, ViewConfiguration.getLongPressTimeout() + 50);

        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);

        Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        title.setTypeface(medium);
        title.setTextSize(sd * 15.5f);
        title.setSubpixelText(true);
        titleWide.setTypeface(medium);
        titleWide.setTextSize(sd * 17f);
        titleWide.setSubpixelText(true);
        sub.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        sub.setTextSize(sd * 12.5f);
        sub.setSubpixelText(true);
        fmTitle = title.getFontMetrics();
        fmWide = titleWide.getFontMetrics();
        fmSub = sub.getFontMetrics();

        for (int i = 0; i < tileRects.length; i++) {
            tileRects[i] = new RectF();
            discs[i] = new RectF();
        }
        setWillNotDraw(false);
        setFocusable(false);
        setClickable(false);
        setLongClickable(false);
        setBackground(null);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        // 音乐卡片页子 View：MATCH_PARENT，平时 GONE；只在 page 1 时 VISIBLE（自管 250ms 刷新）
        try {
            View mv = ControlCenterMusic.create(context);
            if (mv != null) {
                mv.setVisibility(GONE);
                mv.setAlpha(1f);
                musicView = mv;
                addView(mv, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        } catch (Throwable ignored) {
        }
    }

    private float dp(float v) {
        return v * density;
    }

    // ------------------------------------------------------------------ config

    /** 由 ControlCenter.tick 每帧调用；仅在值变化时重建/重绘。 */
    void configure(boolean tb, boolean ios, String order, String col) {
        boolean ch = false;
        if (toolbarOn != tb) {
            toolbarOn = tb;
            ch = true;
            if (!tb && page != PAGE_QS) setPageInternal(PAGE_QS);
        }
        if (iosOn != ios) {
            iosOn = ios;
            if (!ios) cancelPress();
            ch = true;
        }
        String o = order == null ? "" : order;
        String c = col == null ? "" : col;
        if (!o.equals(orderRaw)) {
            orderRaw = o;
            rebuildOrder();
            ch = true;
        }
        if (!c.equals(colorsRaw)) {
            colorsRaw = c;
            rebuildColors();
            ch = true;
        }
        if (ch) {
            geomReady = false;
            refreshStates();
            invalidate();
        }
    }

    /** 由 ControlCenter.tick 每帧调用：展开进度/工具栏透明度；QS 收起回 page 0。 */
    void apply(float newExp, float newAlpha) {
        boolean ch = false;
        if (newAlpha <= 0.001f && page != PAGE_QS) {
            setPageInternal(PAGE_QS);
            ch = true;
        }
        if (Math.abs(newExp - exp) > 0.0005f) {
            exp = newExp;
            ch = true;
        }
        if (Math.abs(newAlpha - toolbarAlpha) > 0.002f) {
            toolbarAlpha = newAlpha;
            ch = true;
        }
        if (ch) invalidate();
    }

    void onHostAttached() {
        geomReady = false;
        refreshStates();
        invalidate();
    }

    boolean isAnimating() {
        return (pressAnim != null && pressAnim.isRunning())
                || (panelAnim != null && panelAnim.isRunning());
    }

    void release() {
        try {
            stopTicker();
            main.removeCallbacks(longPress);
            main.removeCallbacks(refreshRunnable);
            main.removeCallbacks(ticker);
        } catch (Throwable ignored) {
        }
        cancelPress();
        // 先回到 page 0：ticker 正在执行 ControlCenter.kick() → detachOverlay() → release() 时，
        // ticker.run 之后会检查 page，避免已释放的 overlay 继续每 500ms 自我续订。
        page = PAGE_QS;
        panelT = 1f;
        hideMusic();
        cancelPageAnim();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        try {
            stopTicker();
            main.removeCallbacks(longPress);
            main.removeCallbacks(refreshRunnable);
        } catch (Throwable ignored) {
        }
        cancelPress();
        cancelPageAnim();
        hideMusic();
        page = PAGE_QS;
        panelT = 1f;
    }

    // ------------------------------------------------------------------ order / colors parsing

    private static int indexOfSpec(String key) {
        if (key == null) return -1;
        String k = key.trim().toLowerCase(Locale.US);
        for (int i = 0; i < KEYS.length; i++) {
            if (KEYS[i].equals(k)) return i;
        }
        return -1;
    }

    /** CSV：最多 7、去重、未知丢弃、<3 回退默认 7 项（与参考 sevenOrder/parse 同规则）。 */
    static int[] parseOrder(String raw) {
        ArrayList<Integer> list = new ArrayList<>();
        String s = raw == null ? "" : raw.trim();
        if (!s.isEmpty()) {
            for (String part : s.split(",")) {
                int idx = indexOfSpec(part);
                if (idx >= 0 && !list.contains(idx)) {
                    list.add(idx);
                    if (list.size() >= 7) break;
                }
            }
        }
        if (list.size() < 3) {
            list.clear();
            for (int i = 0; i < DEFAULT_ORDER.length; i++) list.add(DEFAULT_ORDER[i]);
        }
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    /** spec=FFRRGGBB 逗号分隔；无 #；大小写/缺省 # 均容错；alpha 强制 FF。 */
    static Map<Integer, Integer> parseColors(String raw) {
        Map<Integer, Integer> m = new HashMap<>();
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return m;
        for (String part : s.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            int idx = indexOfSpec(part.substring(0, eq));
            if (idx < 0) continue;
            String v = part.substring(eq + 1).trim();
            if (v.startsWith("#")) v = v.substring(1);
            if (v.isEmpty()) continue;
            try {
                long val = Long.parseLong(v, 16);
                m.put(idx, 0xFF000000 | ((int) val & 0x00FFFFFF));
            } catch (Throwable ignored) {
            }
        }
        return m;
    }

    private void rebuildOrder() {
        specs = parseOrder(orderRaw);
        states = new boolean[specs.length];
        geomReady = false;
    }

    private void rebuildColors() {
        colors.clear();
        colors.putAll(parseColors(colorsRaw));
    }

    private int tileColor(int spec, boolean on) {
        if (!on) return COLOR_OFF;
        Integer c = colors.get(spec);
        if (c != null) return 0xFF000000 | (c & 0x00FFFFFF);
        if (spec == ControlCenterActions.SPEC_AIRPLANE) return COLOR_ON_AIRPLANE;
        if (spec == ControlCenterActions.SPEC_HOTSPOT || spec == ControlCenterActions.SPEC_CELL) {
            return COLOR_ON_GREEN;
        }
        return COLOR_ON_DEFAULT;
    }

    private void refreshStates() {
        try {
            int n = specs.length;
            boolean[] ns = new boolean[n];
            for (int i = 0; i < n; i++) {
                try {
                    ns[i] = ControlCenterActions.isOn(ctx, specs[i]);
                } catch (Throwable ignored) {
                }
            }
            if (!Arrays.equals(ns, states)) {
                states = ns;
                invalidate();
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ geometry

    private void ensureGeom() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (geomReady && gw == w && gh == h) return;
        layoutRects(w, h);
    }

    private void layoutRects(int w, int h) {
        gw = w;
        gh = h;
        float min = Math.min(w, h);

        barW = Math.max(dp(26f), Math.round(min * 0.094f));
        barH = Math.round(barW * 1.34f);
        btnH = barH;
        barLeft = w - barW;
        barTop = Math.round((h - barH * 3f) / 2f);
        barRects[0].set(barLeft, barTop, w, barTop + barH);
        barRects[1].set(barLeft, barTop + barH, w, barTop + barH * 2f);
        barRects[2].set(barLeft, barTop + barH * 2f, w, barTop + barH * 3f);

        int n = Math.max(3, Math.min(7, specs.length));
        float panelW = w * 0.808f;
        float gap = Math.max(dp(5f), panelW * 0.0506f);
        float tile = (panelW - gap) / 2f;
        float wide = panelW * 0.2101f;
        int rows = n / 2;
        float totalH = wide + gap + rows * tile + Math.max(0, rows - 1) * gap;
        float pad = gap;
        float top = h * 0.171f;
        float bottomLimit = h - h * 0.04f;
        float avail = bottomLimit - top - pad * 2f;
        if (totalH > avail && totalH > 0f) {
            float k = avail / totalH;
            if (k < 0.35f) k = 0.35f;
            tile *= k;
            wide *= k;
            gap *= k;
            pad *= k;
            totalH = wide + gap + rows * tile + Math.max(0, rows - 1) * gap;
        }
        float gridW = tile * 2f + gap;
        float gridLeft = (w - gridW) / 2f;
        float gridTop = top + pad;

        tileRects[0].set(gridLeft, gridTop, gridLeft + gridW, gridTop + wide);
        for (int i = 1; i < n; i++) {
            int j = i - 1;
            int col = j % 2;
            int row = j / 2;
            float x = gridLeft + col * (tile + gap);
            float y = gridTop + wide + gap + row * (tile + gap);
            tileRects[i].set(x, y, x + tile, y + tile);
        }
        float lastBottom = gridTop + wide + gap + (rows - 1) * (tile + gap) + tile;
        cardRect.set(gridLeft - pad, gridTop - pad, gridLeft + gridW + pad, lastBottom + pad);

        this.tileSize = tile;
        this.wideH = wide;
        this.gapPx = gap;
        this.padPx = pad;
        this.gridLeft = gridLeft;
        this.gridTop = gridTop;
        this.gridW = gridW;
        geomReady = true;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        geomReady = false;
    }

    private int toolbarHit(float x, float y) {
        if (!geomReady) return -1;
        float pad = dp(4f);
        for (int i = 0; i < 3; i++) {
            RectF b = barRects[i];
            if (x >= b.left - pad && x <= b.right + pad && y >= b.top - pad && y <= b.bottom + pad) return i;
        }
        return -1;
    }

    private int tileHit(float x, float y) {
        if (!geomReady) return -1;
        int n = Math.min(specs.length, tileRects.length);
        for (int i = 0; i < n; i++) {
            RectF b = tileRects[i];
            if (x >= b.left && x <= b.right && y >= b.top && y <= b.bottom) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        if (w <= 0) w = getSuggestedMinimumWidth();
        if (h <= 0) h = getSuggestedMinimumHeight();
        setMeasuredDimension(w, h);
        View mv = musicView;
        if (mv != null && mv.getVisibility() != GONE) {
            try {
                mv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        View mv = musicView;
        if (mv != null) {
            try {
                mv.layout(0, 0, r - l, b - t);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 绘制顺序：暗幕 → 七合一面板（page 2）→ 子 View（音乐卡片，page 1）→ 工具栏（最上层）。
     * 音乐 View 只在 page 1 时 VISIBLE；page 2 时 GONE，不会被面板盖住、也不接触摸。
     */
    @Override
    protected void dispatchDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureGeom();
        if (page != PAGE_QS) drawScrim(canvas, w, h);
        if (page == PAGE_SEVEN) drawSeven(canvas, w, h);
        super.dispatchDraw(canvas);
        if (toolbarOn && toolbarAlpha > 0.004f) drawBar(canvas);
    }

    /** 全屏暗幕（page 1 音乐卡片 / page 2 七合一共用），盖住原生 QS。 */
    private void drawScrim(Canvas c, int w, int h) {
        float t = panelT;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFF000000);
        fill.setAlpha(Math.round(0xB3 * t));
        c.drawRect(0f, 0f, w, h, fill);
    }

    private void drawSeven(Canvas c, int w, int h) {
        float t = panelT;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;

        c.save();
        c.translate(0f, (1f - t) * dp(16f));

        float cr = Math.min(cardRect.width() * 0.085f, dp(36f));
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xF018181A);
        fill.setAlpha(Math.round(0xF0 * t));
        c.drawRoundRect(cardRect, cr, cr, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, dp(0.9f)));
        stroke.setColor(0xFFFFFFFF);
        stroke.setAlpha(Math.round(0x1C * t));
        c.drawRoundRect(cardRect, cr, cr, stroke);

        int n = Math.min(specs.length, tileRects.length);
        for (int i = 0; i < n; i++) {
            float pt = (pressedKind == KIND_TILE && pressedIdx == i) ? pressT : 0f;
            drawTile(c, i, tileRects[i], specs[i], states.length > i && states[i], pt, t);
        }
        c.restore();
    }

    private void drawTile(Canvas c, int idx, RectF rt, int spec, boolean on, float pt, float tA) {
        boolean wide = idx == 0;
        float cx = rt.centerX();
        float cy = rt.centerY();
        float rad = wide ? Math.min(rt.height() * 0.34f, dp(30f)) : Math.min(rt.width() * 0.22f, dp(30f));
        int bg = tileColor(spec, on);

        if (pt > 0.001f) {
            c.save();
            float k = 1f + 0.035f * pt;
            c.scale(k, k, cx, cy);
        }

        fill.setStyle(Paint.Style.FILL);
        fill.setColor(bg);
        fill.setAlpha(Math.round(Color.alpha(bg) * tA));
        c.drawRoundRect(rt, rad, rad, fill);

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, dp(0.8f)));
        stroke.setColor(0xFFFFFFFF);
        stroke.setAlpha(Math.round(0x1C * tA));
        c.drawRoundRect(rt, rad, rad, stroke);

        // 图标圆盘
        float discDia = wide ? rt.height() * 0.58f : rt.width() * 0.40f;
        float mx = wide ? rt.height() * 0.22f : rt.width() * 0.115f;
        float dx = rt.left + mx;
        float dy = wide ? cy - discDia / 2f : rt.top + mx;
        discs[idx].set(dx, dy, dx + discDia, dy + discDia);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(Math.round((on ? 0x38 : 0x1E) * tA));
        c.drawCircle(dx + discDia / 2f, dy + discDia / 2f, discDia / 2f, fill);

        drawIcon(c, spec, dx + discDia / 2f, dy + discDia / 2f, discDia * 0.56f,
                Math.round(0xFF * tA));

        // 文字
        int nameA = Math.round(0xFF * tA);
        int subA = Math.round(0xC4 * tA);
        title.setColor(0xFFFFFFFF);
        title.setAlpha(nameA);
        titleWide.setColor(0xFFFFFFFF);
        titleWide.setAlpha(nameA);
        sub.setColor(0xFFFFFFFF);
        sub.setAlpha(subA);
        String name = NAMES[spec];
        String stateText = on ? "已开启" : "已关闭";

        if (wide) {
            float tx = discs[idx].right + mx * 0.75f;
            float c1 = cy - dp(9f);
            float c2 = cy + dp(10f);
            c.drawText(name, tx, c1 - (fmWide.ascent + fmWide.descent) / 2f, titleWide);
            c.drawText(stateText, tx, c2 - (fmSub.ascent + fmSub.descent) / 2f, sub);
        } else {
            float left = rt.left + mx;
            float subBase = rt.bottom - mx * 0.95f - fmSub.descent;
            float titleBase = subBase + fmSub.ascent - dp(2f) - fmTitle.descent;
            c.drawText(name, left, titleBase, title);
            c.drawText(stateText, left, subBase, sub);
        }

        if (pt > 0.001f) {
            c.restore();
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0xFFFFFFFF);
            fill.setAlpha(Math.round(0.20f * 255f * pt * tA));
            c.drawRoundRect(rt, rad, rad, fill);
        }
    }

    private void drawBar(Canvas c) {
        float ba = toolbarAlpha;
        if (ba <= 0.004f) return;
        for (int i = 0; i < 3; i++) {
            RectF b = barRects[i];
            boolean selected = (i == 0 && page == PAGE_QS)
                    || (i == 1 && page == PAGE_MUSIC)
                    || (i == 2 && page == PAGE_SEVEN);
            float pt = (pressedKind == KIND_TOOLBAR && pressedIdx == i) ? pressT : 0f;
            float rr = b.width() * 0.30f;
            if (selected) {
                float ix = b.width() * 0.16f;
                float iy = b.height() * 0.13f;
                r.set(b.left + ix, b.top + iy, b.right - ix, b.bottom - iy);
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(0xFFFFFFFF);
                fill.setAlpha(Math.round(0x1F * ba));
                c.drawRoundRect(r, rr, rr, fill);
            }
            float iconA = (selected ? 1f : 0.42f) * ba;
            float s = b.width() * 0.48f * (1f + 0.06f * pt);
            int ga = Math.round(iconA * 255f);
            if (i == 0) drawCCToolbarGlyph(c, b.centerX(), b.centerY(), s, ga);
            else if (i == 1) drawMusicToolbarGlyph(c, b.centerX(), b.centerY(), s, ga);
            else drawSevenToolbarGlyph(c, b.centerX(), b.centerY(), s, ga);
            if (pt > 0.01f) {
                float ix = b.width() * 0.16f;
                float iy = b.height() * 0.13f;
                r.set(b.left + ix, b.top + iy, b.right - ix, b.bottom - iy);
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(0xFFFFFFFF);
                fill.setAlpha(Math.round(0.16f * 255f * pt * ba));
                c.drawRoundRect(r, rr, rr, fill);
            }
        }
    }

    // ------------------------------------------------------------------ glyphs

    private void applyFg(int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(a);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(0xFFFFFFFF);
        stroke.setAlpha(a);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    /** 控制中心图标：两个圆角胶囊滑轨 + 圆点（自绘）。 */
    private void drawCCToolbarGlyph(Canvas c, float cx, float cy, float s, int alpha) {
        applyFg(alpha);
        stroke.setStrokeWidth(Math.max(dp(1.5f), s * 0.105f));
        r.set(cx - 0.48f * s, cy - 0.44f * s, cx + 0.48f * s, cy - 0.11f * s);
        c.drawRoundRect(r, 0.17f * s, 0.17f * s, stroke);
        r.set(cx - 0.48f * s, cy + 0.11f * s, cx + 0.48f * s, cy + 0.44f * s);
        c.drawRoundRect(r, 0.17f * s, 0.17f * s, stroke);
        fill.setStyle(Paint.Style.FILL);
        c.drawCircle(cx - 0.19f * s, cy - 0.275f * s, 0.125f * s, fill);
        c.drawCircle(cx + 0.19f * s, cy + 0.275f * s, 0.125f * s, fill);
    }

    /** 音乐图标：双音符（两个符头 + 符干 + 符梁，自绘）。 */
    private void drawMusicToolbarGlyph(Canvas c, float cx, float cy, float s, int alpha) {
        applyFg(alpha);
        fill.setStyle(Paint.Style.FILL);
        r.set(cx - 0.44f * s, cy + 0.16f * s, cx - 0.12f * s, cy + 0.42f * s);
        c.drawOval(r, fill);
        r.set(cx + 0.06f * s, cy + 0.10f * s, cx + 0.38f * s, cy + 0.36f * s);
        c.drawOval(r, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeWidth(Math.max(dp(1.5f), s * 0.105f));
        c.drawLine(cx - 0.14f * s, cy + 0.28f * s, cx - 0.14f * s, cy - 0.30f * s, stroke);
        c.drawLine(cx + 0.36f * s, cy + 0.22f * s, cx + 0.36f * s, cy - 0.36f * s, stroke);
        stroke.setStrokeWidth(Math.max(dp(2f), s * 0.17f));
        c.drawLine(cx - 0.14f * s, cy - 0.28f * s, cx + 0.36f * s, cy - 0.34f * s, stroke);
    }

    /** 七合一图标：2×2 圆角方块（自绘）。 */
    private void drawSevenToolbarGlyph(Canvas c, float cx, float cy, float s, int alpha) {
        applyFg(alpha);
        fill.setStyle(Paint.Style.FILL);
        float q = 0.40f * s;
        float gp = 0.16f * s;
        float total = q * 2f + gp;
        float x0 = cx - total / 2f;
        float y0 = cy - total / 2f;
        float rad = q * 0.30f;
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 2; col++) {
                float x = x0 + col * (q + gp);
                float y = y0 + row * (q + gp);
                r.set(x, y, x + q, y + q);
                c.drawRoundRect(r, rad, rad, fill);
            }
        }
    }

    /** 12 种磁贴图标（Canvas 自绘，白色；alpha 0..255）。 */
    private void drawIcon(Canvas c, int spec, float cx, float cy, float s, int alpha) {
        if (s <= 0f) return;
        applyFg(alpha);
        stroke.setStrokeWidth(Math.max(dp(1.35f), s * 0.085f));

        switch (spec) {
            case 0: { // WIFI
                for (int k = 0; k < 3; k++) {
                    float rr = (0.27f + k * 0.19f) * s;
                    arcRect.set(cx - rr, cy + 0.34f * s - rr, cx + rr, cy + 0.34f * s + rr);
                    c.drawArc(arcRect, 225f, 90f, false, stroke);
                }
                fill.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + 0.34f * s, Math.max(dp(1.7f), 0.085f * s), fill);
                break;
            }
            case 1: { // 热点：(( • ))
                float cyy = cy + 0.02f * s;
                for (int k = 0; k < 2; k++) {
                    float rr = (0.26f + k * 0.20f) * s;
                    arcRect.set(cx - rr, cyy - rr, cx + rr, cyy + rr);
                    c.drawArc(arcRect, 132f, 96f, false, stroke);
                    c.drawArc(arcRect, -48f, 96f, false, stroke);
                }
                fill.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cyy, Math.max(dp(1.7f), 0.095f * s), fill);
                break;
            }
            case 2: { // 信号柱
                fill.setStyle(Paint.Style.FILL);
                float base = cy + 0.38f * s;
                float bw = 0.13f * s;
                float rad = Math.min(0.05f * s, dp(2.5f));
                for (int k = 0; k < 4; k++) {
                    float hh = (0.24f + k * 0.17f) * s;
                    float left = cx + (-0.39f + k * 0.22f) * s;
                    r2.set(left, base - hh, left + bw, base);
                    c.drawRoundRect(r2, rad, rad, fill);
                }
                break;
            }
            case 3: { // 定位箭头
                fill.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx + 0.42f * s, cy - 0.42f * s);
                path.lineTo(cx - 0.42f * s, cy - 0.04f * s);
                path.lineTo(cx - 0.05f * s, cy + 0.04f * s);
                path.lineTo(cx + 0.05f * s, cy + 0.42f * s);
                path.close();
                c.drawPath(path, fill);
                break;
            }
            case 4: { // 飞行模式
                fill.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx, cy - 0.46f * s);
                path.lineTo(cx + 0.07f * s, cy - 0.18f * s);
                path.lineTo(cx + 0.46f * s, cy + 0.06f * s);
                path.lineTo(cx + 0.46f * s, cy + 0.15f * s);
                path.lineTo(cx + 0.08f * s, cy + 0.02f * s);
                path.lineTo(cx + 0.08f * s, cy + 0.30f * s);
                path.lineTo(cx + 0.22f * s, cy + 0.38f * s);
                path.lineTo(cx + 0.22f * s, cy + 0.45f * s);
                path.lineTo(cx, cy + 0.40f * s);
                path.lineTo(cx - 0.22f * s, cy + 0.45f * s);
                path.lineTo(cx - 0.22f * s, cy + 0.38f * s);
                path.lineTo(cx - 0.08f * s, cy + 0.30f * s);
                path.lineTo(cx - 0.08f * s, cy + 0.02f * s);
                path.lineTo(cx - 0.46f * s, cy + 0.15f * s);
                path.lineTo(cx - 0.46f * s, cy + 0.06f * s);
                path.lineTo(cx - 0.07f * s, cy - 0.18f * s);
                path.close();
                c.drawPath(path, fill);
                break;
            }
            case 5: { // 勿扰：月牙（圆差）
                pathA.reset();
                pathB.reset();
                pathC.reset();
                pathA.addCircle(cx, cy, 0.40f * s, Path.Direction.CW);
                pathB.addCircle(cx + 0.19f * s, cy - 0.09f * s, 0.33f * s, Path.Direction.CW);
                pathC.op(pathA, pathB, Path.Op.DIFFERENCE);
                c.drawPath(pathC, fill);
                break;
            }
            case 6: { // 省电：闪电
                fill.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx + 0.08f * s, cy - 0.46f * s);
                path.lineTo(cx - 0.26f * s, cy + 0.05f * s);
                path.lineTo(cx - 0.04f * s, cy + 0.05f * s);
                path.lineTo(cx - 0.10f * s, cy + 0.46f * s);
                path.lineTo(cx + 0.26f * s, cy - 0.06f * s);
                path.lineTo(cx + 0.03f * s, cy - 0.06f * s);
                path.close();
                c.drawPath(path, fill);
                break;
            }
            case 7: { // 蓝牙
                path.reset();
                path.moveTo(cx, cy - 0.42f * s);
                path.lineTo(cx, cy + 0.42f * s);
                path.moveTo(cx, cy - 0.42f * s);
                path.lineTo(cx + 0.26f * s, cy - 0.18f * s);
                path.lineTo(cx - 0.26f * s, cy + 0.18f * s);
                path.moveTo(cx, cy + 0.42f * s);
                path.lineTo(cx + 0.26f * s, cy + 0.18f * s);
                path.lineTo(cx - 0.26f * s, cy - 0.18f * s);
                c.drawPath(path, stroke);
                break;
            }
            case 8: { // 手电筒
                fill.setStyle(Paint.Style.FILL);
                float rad = Math.min(0.07f * s, dp(4f));
                r2.set(cx - 0.15f * s, cy + 0.02f * s, cx + 0.15f * s, cy + 0.44f * s);
                c.drawRoundRect(r2, rad, rad, fill);
                r2.set(cx - 0.27f * s, cy - 0.30f * s, cx + 0.27f * s, cy);
                c.drawRoundRect(r2, rad, rad, fill);
                break;
            }
            case 9: { // 深色模式：半明半暗圆
                arcRect.set(cx - 0.38f * s, cy - 0.38f * s, cx + 0.38f * s, cy + 0.38f * s);
                fill.setStyle(Paint.Style.FILL);
                c.drawArc(arcRect, -90f, 180f, true, fill);
                c.drawCircle(cx, cy, 0.38f * s, stroke);
                c.drawLine(cx, cy - 0.38f * s, cx, cy + 0.38f * s, stroke);
                break;
            }
            case 10: { // 自动旋转：圆弧 + 箭头
                float cyy = cy + 0.01f * s;
                float rr = 0.33f * s;
                arcRect.set(cx - rr, cyy - rr, cx + rr, cyy + rr);
                c.drawArc(arcRect, 42f, 278f, false, stroke);
                double a = Math.toRadians(320.0);
                float ex = cx + (float) (rr * Math.cos(a));
                float ey = cyy + (float) (rr * Math.sin(a));
                float tx = (float) (-Math.sin(a));
                float ty = (float) (Math.cos(a));
                float rx = (float) Math.cos(a);
                float ry = (float) Math.sin(a);
                float hs = 0.16f * s;
                float base = 0.03f * s;
                float hw = 0.11f * s;
                path.reset();
                path.moveTo(ex + tx * hs, ey + ty * hs);
                path.lineTo(ex + rx * hw - tx * base, ey + ry * hw - ty * base);
                path.lineTo(ex - rx * hw - tx * base, ey - ry * hw - ty * base);
                path.close();
                fill.setStyle(Paint.Style.FILL);
                c.drawPath(path, fill);
                break;
            }
            case 11: { // NFC: N + 波纹
                path.reset();
                path.moveTo(cx - 0.30f * s, cy - 0.26f * s);
                path.lineTo(cx - 0.30f * s, cy + 0.26f * s);
                path.lineTo(cx + 0.06f * s, cy - 0.26f * s);
                path.lineTo(cx + 0.06f * s, cy + 0.26f * s);
                c.drawPath(path, stroke);
                for (int k = 0; k < 2; k++) {
                    float rr = (0.30f + k * 0.14f) * s;
                    arcRect.set(cx - 0.04f * s - rr, cy - rr, cx - 0.04f * s + rr, cy + rr);
                    c.drawArc(arcRect, -52f, 104f, false, stroke);
                }
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ touch

    private final Runnable longPress = () -> {
        try {
            if (pressedKind == KIND_TILE && pressedIdx >= 0 && pressedIdx < specs.length && !moved) {
                longFired = true;
                try {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                } catch (Throwable ignored) {
                }
                int spec = specs[pressedIdx];
                try {
                    ControlCenterActions.openSettings(getContext(), spec);
                } catch (Throwable ignored) {
                }
                invalidate();
            }
        } catch (Throwable ignored) {
        }
    };

    private final Runnable refreshRunnable = () -> {
        try {
            if (page == PAGE_SEVEN) refreshStates();
        } catch (Throwable ignored) {
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (page != PAGE_SEVEN) return;
            try {
                refreshStates();
                ControlCenter.kick();
            } catch (Throwable ignored) {
            }
            if (page == PAGE_SEVEN) main.postDelayed(this, 500L);
        }
    };

    private void startTicker() {
        main.removeCallbacks(ticker);
        main.postDelayed(ticker, 450L);
    }

    private void stopTicker() {
        main.removeCallbacks(ticker);
        main.removeCallbacks(refreshRunnable);
    }

    private void haptic() {
        try {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } catch (Throwable ignored) {
        }
    }

    private void disallow(boolean v) {
        try {
            ViewParent p = getParent();
            if (p != null) p.requestDisallowInterceptTouchEvent(v);
        } catch (Throwable ignored) {
        }
    }

    private void setPageInternal(int p) {
        if (p != PAGE_QS && p != PAGE_MUSIC && p != PAGE_SEVEN) p = PAGE_QS;
        if (page == p) return;
        page = p;
        cancelPress();
        if (page == PAGE_SEVEN) {
            hideMusic();
            if (!geomReady) ensureGeom();
            refreshStates();
            startPageAnim();
            startTicker();
        } else if (page == PAGE_MUSIC) {
            stopTicker();
            if (!geomReady) ensureGeom();
            showMusic();
            startPageAnim();
        } else {
            stopTicker();
            hideMusic();
            cancelPageAnim();
            panelT = 1f;
        }
        invalidate();
    }

    private void showMusic() {
        View mv = musicView;
        if (mv == null) return;
        try {
            mv.setAlpha(0f);
            mv.setVisibility(VISIBLE);
            requestLayout();
        } catch (Throwable ignored) {
        }
    }

    private void hideMusic() {
        View mv = musicView;
        if (mv == null) return;
        try {
            mv.setVisibility(GONE);
            mv.setAlpha(1f);
        } catch (Throwable ignored) {
        }
    }

    private void cancelPageAnim() {
        if (panelAnim != null) {
            try {
                panelAnim.cancel();
            } catch (Throwable ignored) {
            }
            panelAnim = null;
        }
    }

    private void startPageAnim() {
        cancelPageAnim();
        panelT = 0f;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(170L);
        a.setInterpolator(new DecelerateInterpolator(1.6f));
        a.addUpdateListener(anim -> {
            panelT = (Float) anim.getAnimatedValue();
            if (page == PAGE_MUSIC && musicView != null) {
                try {
                    musicView.setAlpha(panelT);
                } catch (Throwable ignored) {
                }
            }
            invalidate();
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator anim) {
                if (panelAnim == anim) panelAnim = null;
                if (page == PAGE_MUSIC && musicView != null) {
                    try {
                        musicView.setAlpha(1f);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        panelAnim = a;
        a.start();
    }

    private void pressTo(float target) {
        pressTarget = target;
        if (!iosOn) {
            if (pressAnim != null) {
                try {
                    pressAnim.cancel();
                } catch (Throwable ignored) {
                }
                pressAnim = null;
            }
            pressT = 0f;
            if (target <= 0f) {
                pressedKind = KIND_NONE;
                pressedIdx = -1;
            }
            invalidate();
            return;
        }
        if (pressAnim != null) {
            try {
                pressAnim.cancel();
            } catch (Throwable ignored) {
            }
            pressAnim = null;
        }
        if (Math.abs(pressT - target) < 0.001f) {
            pressT = target;
            if (target <= 0f) {
                pressedKind = KIND_NONE;
                pressedIdx = -1;
            }
            invalidate();
            return;
        }
        ValueAnimator a = ValueAnimator.ofFloat(pressT, target);
        a.setDuration(target > pressT ? 90L : 150L);
        a.setInterpolator(new DecelerateInterpolator(1.6f));
        a.addUpdateListener(anim -> {
            pressT = (Float) anim.getAnimatedValue();
            invalidate();
        });
        a.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator anim) {
                cancelled = true;
            }

            @Override public void onAnimationEnd(Animator anim) {
                if (pressAnim == anim) pressAnim = null;
                if (!cancelled && pressTarget <= 0f) {
                    pressT = 0f;
                    pressedKind = KIND_NONE;
                    pressedIdx = -1;
                    invalidate();
                }
            }
        });
        pressAnim = a;
        a.start();
    }

    private void releasePress() {
        try {
            main.removeCallbacks(longPress);
        } catch (Throwable ignored) {
        }
        pressTo(0f);
    }

    private void cancelPress() {
        try {
            main.removeCallbacks(longPress);
        } catch (Throwable ignored) {
        }
        if (pressAnim != null) {
            try {
                pressAnim.cancel();
            } catch (Throwable ignored) {
            }
            pressAnim = null;
        }
        pressT = 0f;
        pressTarget = 0f;
        pressedKind = KIND_NONE;
        pressedIdx = -1;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        float x = ev.getX();
        float y = ev.getY();
        try {
            if (action == MotionEvent.ACTION_DOWN) {
                ensureGeom();
                cancelPress();
                moved = false;
                longFired = false;
                downX = x;
                downY = y;

                if (toolbarOn && toolbarAlpha >= 0.99f) {
                    int bi = toolbarHit(x, y);
                    if (bi >= 0) {
                        pressedKind = KIND_TOOLBAR;
                        pressedIdx = bi;
                        pressTo(1f);
                        disallow(true);
                        return true;
                    }
                }
                if (page != PAGE_QS) {
                    int ti = page == PAGE_SEVEN ? tileHit(x, y) : -1;
                    if (ti >= 0) {
                        pressedKind = KIND_TILE;
                        pressedIdx = ti;
                        pressTo(1f);
                        main.removeCallbacks(longPress);
                        main.postDelayed(longPress, longPressDelay);
                    } else {
                        pressedKind = KIND_BLANK;
                        pressedIdx = -1;
                    }
                    disallow(true);
                    return true;
                }
                return false;
            }

            if (action == MotionEvent.ACTION_MOVE) {
                if (pressedKind == KIND_NONE) return page != PAGE_QS;
                if (!moved) {
                    float dx = Math.abs(x - downX);
                    float dy = Math.abs(y - downY);
                    if (dx > touchSlop || dy > touchSlop) {
                        moved = true;
                        if (!longFired) releasePress();
                    }
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP) {
                if (pressedKind == KIND_NONE) return page != PAGE_QS;
                int kind = pressedKind;
                int idx = pressedIdx;
                boolean lf = longFired;
                boolean mv = moved;
                main.removeCallbacks(longPress);
                float dx = Math.abs(x - downX);
                float dy = Math.abs(y - downY);
                boolean inSlop = dx <= touchSlop * 2f && dy <= touchSlop * 2f;
                if (!mv && !lf && inSlop) {
                    if (kind == KIND_TOOLBAR) {
                        haptic();
                        if (idx == 0) setPageInternal(PAGE_QS);
                        else if (idx == 1) setPageInternal(PAGE_MUSIC);
                        else setPageInternal(PAGE_SEVEN);
                    } else if (kind == KIND_TILE) {
                        if (idx >= 0 && idx < specs.length) {
                            haptic();
                            final int spec = specs[idx];
                            try {
                                ControlCenterActions.toggle(ctx, spec);
                            } catch (Throwable ignored) {
                            }
                            refreshStates();
                            main.postDelayed(refreshRunnable, 280L);
                            main.postDelayed(refreshRunnable, 850L);
                        }
                    } else if (kind == KIND_BLANK) {
                        setPageInternal(PAGE_QS);
                    }
                }
                releasePress();
                disallow(false);
                return true;
            }

            if (action == MotionEvent.ACTION_CANCEL) {
                boolean had = pressedKind != KIND_NONE || page != PAGE_QS;
                cancelPress();
                disallow(false);
                return had;
            }
            return pressedKind != KIND_NONE || page != PAGE_QS;
        } catch (Throwable t) {
            cancelPress();
            return page != PAGE_QS;
        }
    }
}
