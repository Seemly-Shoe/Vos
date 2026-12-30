package com.moyu.musiclocklyric;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/**
 * Apple Music 全屏歌词渲染器（v1.0.5 重写）：
 * - 整首歌词统一字号/字重/左对齐布局并缓存，激活行不重排、不变大
 * - 当前行固定在歌词区域顶部槽位，整列歌词用欠阻尼弹簧上滑（可关闭过冲），旧当前行随位移模糊淡出
 * - 当前行清晰：未唱字为灰字，逐字/逐词在自身时间戳快速淡入纯白；不再使用 clip 裁切扫光，也不做字级缩放弹跳
 * - 后续行随距当前行距离逐级模糊变暗，从顶部往下铺满整个视口
 */
public final class LyricRenderer {
    public static final class Style {
        public boolean wordByWord = true;
        public boolean center = true;
        public int lyricBlur = 55;
        public String bounceMode = "apple";
        public int offsetMs = 0;
        public boolean glow = true;
        public int accentColor = 0xFFFFFFFF;
        public String specialEffect = "none";
        public int effectStrength = 2;
        public int animStrength = 1;
        public String layoutStyle = "classic";
        public int topPct = Keys.D_TOP_PCT;
        public float sizeSp = Keys.D_SIZE_SP;
    }

    private static final Typeface TF_BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    /** 行高 / 字号：参考 Apple Music 录屏约 1.3 倍字高，留出呼吸感并显示更多行。 */
    private static final float ROW_HEIGHT_FACTOR = 1.34f;
    /** 左侧留白，参考录屏约 9% 屏宽。 */
    private static final float LEFT_MARGIN_DP = 34f;
    /** 居中模式左右留白小一些，给长句更多空间，尽量按设置字号保持一句一行（不整首缩小字号）。 */
    private static final float CENTER_MARGIN_DP = 20f;
    /** 歌词视口底部：为 OriginOS 锁屏底部音乐卡片留出空间。 */
    private static final float BOTTOM_PCT = 0.64f;
    /** 当前行槽位上方允许旧当前行淡出的高度（行高倍数）。 */
    private static final float TOP_CLIP_ABOVE_ROWS = 0.88f;

    private static final int GRAY_ALPHA = 168;
    /** 每个字/词从灰变白的淡入时长。 */
    private static final long TOKEN_FADE_MS = 150L;
    /** 关闭逐字时整行一起变白的淡入时长。 */
    private static final long LINE_FADE_MS = 220L;

    /**
     * 后续第 1..10 行的透明度：距离越远越暗，但保持清晰（QQ 音乐式）。
     * 之前每行还叠加了 NEXT_BLUR_DP 的渐进模糊，结果整屏歌词都发糊；现在后续行不再模糊，
     * 只有接近底部淡出区时才加模糊（BOTTOM_BLUR_DP），当前行与大部分后续行都是清晰文字。
     */
    private static final float[] NEXT_ALPHA = {0.62f, 0.49f, 0.39f, 0.30f, 0.23f, 0.17f, 0.125f, 0.09f, 0.06f, 0.04f};
    /** 「歌词模糊」开关打开时：后续行按距离逐级模糊（原版效果，0.45dp → 6.2dp）。 */
    private static final float[] NEXT_BLUR_DP = {0.45f, 1.15f, 1.95f, 2.8f, 3.6f, 4.3f, 4.9f, 5.4f, 5.8f, 6.2f};
    /** 底部淡出时的最大模糊（dp）；只有进入视口底部渐隐区的行才会用到。 */
    private static final float BOTTOM_BLUR_DP = 6.2f;

    /** 换行弹簧：欠阻尼，尾部约 8% 过冲后缓慢回落。 */
    private static final float SPRING_OMEGA_BOUNCE = 9.5f;
    private static final float SPRING_ZETA_BOUNCE = 0.66f;
    /** 关闭弹跳动画：接近临界阻尼，快速平滑无过冲。 */
    private static final float SPRING_OMEGA_SMOOTH = 12.0f;
    private static final float SPRING_ZETA_SMOOTH = 0.95f;

    private static final String TAG = "MusicLockLyric";
    private static boolean buildLogged;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.DITHER_FLAG);

    // ---------------------------------------------------------------- 排版缓存
    private LyricDoc layoutDoc;
    private float layoutSizePx;
    private float layoutMaxW;
    private boolean layoutCenter;
    private DocLayout layout;

    // ---------------------------------------------------------------- 滚动/动画状态
    private int focus = -1;
    private float scrollPx;
    private float scrollVel;
    private float springTarget;
    private boolean animating;
    private long effectStartMs = 0L;
    public int focusIndex = -1;
    public float focusBottomY = 0f;
    private float springOmega = SPRING_OMEGA_BOUNCE;
    private float springZeta = SPRING_ZETA_BOUNCE;
    private long lastFrameMs;
    private long lastPosMs = -1L;

    private float curDensity = 1f;

    /** 换歌、关闭歌词、歌词源切换时调用，重置排版与滚动状态。 */
    public void reset() {
        layoutDoc = null;
        layout = null;
        focus = -1;
        scrollPx = 0f;
        scrollVel = 0f;
        springTarget = 0f;
        animating = false;
        lastFrameMs = 0L;
        lastPosMs = -1L;
    }

    /** 换行弹簧是否正在运动（暂停时覆盖层可据此继续请求帧）。 */
    public boolean isAnimating() {
        return animating;
    }

    public void draw(Canvas canvas, LyricDoc doc, long posMs, Style style, int w, int h, float density, float scaledDensity) {
        if (canvas == null || doc == null || doc.lines.isEmpty() || w <= 0 || h <= 0) return;
        posMs += style.offsetMs;
        curDensity = Math.max(0.5f, density);
        long now = SystemClock.uptimeMillis();
        float dt = lastFrameMs <= 0L ? 0f : Math.min(0.25f, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;

        float marginDp = style.center ? CENTER_MARGIN_DP : LEFT_MARGIN_DP;
        float baseSize = Math.max(10f, style.sizeSp) * scaledDensity;
        float maxW = Math.max(80f * density, w - 2f * marginDp * density);
        boolean rebuild = layout == null || layoutDoc != doc
                || Math.abs(layoutSizePx - baseSize) > 0.01f || Math.abs(layoutMaxW - maxW) > 0.5f
                || layoutCenter != style.center;
        if (rebuild) {
            // 不再整首自动缩小字号：默认字号 24sp 就按 24sp 画；居中模式改用更小的左右留白（20dp）
            // 尽量让整句放一行；真放不下的超长句才折行（整句居中 + 续行左对齐 + 避免单字尾巴）。
            layout = buildLayout(doc, baseSize, maxW, style.center);
            layoutDoc = doc;
            layoutSizePx = baseSize;
            layoutMaxW = maxW;
            layoutCenter = style.center;
            focus = -1;
            animating = false;
            scrollVel = 0f;
            lastPosMs = -1L;
            if (!buildLogged) {
                buildLogged = true;
                MllLog.i(TAG, "renderer build code=v4.63 layoutSizePx=" + Math.round(baseSize)
                        + " center=" + style.center + " marginDp=" + marginDp
                        + " maxW=" + Math.round(maxW) + " lyricBlur=" + style.lyricBlur + " bounce=" + style.bounceMode);
            }
        }

        int activeIdx = doc.activeIndex(posMs);
        int newFocus;
        if (activeIdx >= 0) {
            newFocus = activeIdx;
        } else {
            int next = doc.nextIndex(posMs);
            newFocus = next >= 0 ? next : doc.lines.size() - 1;
        }
        if (newFocus < 0) return;

        boolean jumped = lastPosMs >= 0L && (posMs < lastPosMs - 1200L || posMs > lastPosMs + 5000L);
        lastPosMs = posMs;

        if (newFocus != focus) {
            effectStartMs = now;
            float target = layout.tops[newFocus];
            int oldFocus = focus;
            focus = newFocus;
            focusIndex = newFocus;
            boolean first = oldFocus < 0;
            boolean backward = oldFocus >= 0 && newFocus < oldFocus;
            float dist = target - scrollPx;
            if (first || backward || (jumped && Math.abs(dist) > layout.rowH * 2.6f)) {
                // 首帧、回退/拖动进度：直接对齐，避免整列飞过几十行
                scrollPx = target;
                scrollVel = 0f;
                springTarget = target;
                animating = false;
            } else {
                springTarget = target;
                scrollVel = 0f;
                if (Math.abs(springTarget - scrollPx) < 0.5f) {
                    scrollPx = springTarget;
                    animating = false;
                } else {
                    switch (style.bounceMode == null ? "apple" : style.bounceMode) {
                        case "none": springOmega = 18f; springZeta = 1.0f; break;
                        case "silky": springOmega = SPRING_OMEGA_SMOOTH; springZeta = SPRING_ZETA_SMOOTH; break;
                        case "q": springOmega = 9.0f; springZeta = 0.55f; break;
                        case "jelly": springOmega = 8.0f; springZeta = 0.45f; break;
                        case "apple":
                        default: springOmega = SPRING_OMEGA_BOUNCE; springZeta = SPRING_ZETA_BOUNCE; break;
                    }
                    animating = true;
                }
            }
        }

        if (animating && dt > 0f) {
            // 解析解阻尼弹簧，任意帧间隔（包括 AOD 4fps）都稳定
            double omega = springOmega;
            double zeta = springZeta;
            double x0 = scrollPx - springTarget;
            double v0 = scrollVel;
            double wd = omega * Math.sqrt(Math.max(1e-4, 1.0 - zeta * zeta));
            double e = Math.exp(-zeta * omega * dt);
            double cos = Math.cos(wd * dt);
            double sin = Math.sin(wd * dt);
            double a = x0;
            double b = (v0 + zeta * omega * x0) / wd;
            double x1 = e * (a * cos + b * sin);
            double v1 = e * ((-zeta * omega * a + wd * b) * cos + (-zeta * omega * b - wd * a) * sin);
            scrollPx = springTarget + (float) x1;
            scrollVel = (float) v1;
            if (Math.abs(x1) < 0.35 && Math.abs(v1) < 3.0) {
                scrollPx = springTarget;
                scrollVel = 0f;
                animating = false;
            }
        }

        // ------------------------------------------------------------ 视口与锚点
        int topPct = Math.max(Keys.TOP_MIN, Math.min(Keys.TOP_MAX, style.topPct));
        float anchorY = h * topPct / 100f;
        float bottomY = h * BOTTOM_PCT;
        if (bottomY < anchorY + layout.rowH * 1.2f) bottomY = h * 0.9f;
        float left = marginDp * density;
        float clipTop = Math.max(0f, anchorY - layout.rowH * TOP_CLIP_ABOVE_ROWS);
        float rowH = layout.rowH;

        canvas.save();
        canvas.clipRect(0f, clipTop, w, bottomY);

        float centerW = Math.max(0f, w - 2f * left);
        int n = doc.lines.size();
        int start = Math.max(0, focus - 1);
        for (int i = start; i < n; i++) {
            LineLayout ll = layout.lines.get(i);
            float lineTop = anchorY + (layout.tops[i] - scrollPx);
            if (lineTop > bottomY) break;
            if (lineTop + ll.height < clipTop - rowH * 0.1f) continue;
            // 居中模式按「整句」作为一个块居中：折行后的续行与该句首行左对齐，而不是每一行单独居中，
            // 避免「厌旧」「沉默」这种短尾巴孤零零飘在屏幕中间。
            float lineLeft = left;
            if (style.center) {
                float lineW = 0f;
                for (RowLayout row : ll.rows) lineW = Math.max(lineW, row.width);
                lineLeft = left + Math.max(0f, (centerW - lineW) / 2f);
            }
            if (i == focus) {
                drawFocusLine(canvas, ll, lineTop, anchorY, lineLeft, style, posMs, rowH);
            } else if (i < focus) {
                drawPastLine(canvas, ll, lineTop, anchorY, lineLeft, rowH);
            } else {
                drawUpcomingLine(canvas, ll, lineTop, lineLeft, bottomY, i - focus, rowH, style.lyricBlur);
            }
        }
        if (focusIndex >= 0 && focusIndex < layout.lines.size()) {
            LineLayout fl = layout.lines.get(focusIndex);
            focusBottomY = anchorY + (layout.tops[focusIndex] - scrollPx) + fl.height;
        }
        drawSpecialEffect(canvas, w, h, anchorY, rowH, style, now);
        canvas.restore();
    }

    /** 2.1.1 换行/逐词特效：连击 / 震爆 / 像素爆破 / 碎片飞散（轻量复刻，保留我们的换行排版）。 */
    private void drawSpecialEffect(Canvas canvas, int w, int h, float anchorY, float rowH, Style style, long now) {
        String eff = style.specialEffect == null ? "none" : style.specialEffect;
        if ("none".equals(eff) || effectStartMs <= 0L) return;
        float t = (now - effectStartMs) / 760f;
        if (t < 0f || t > 1f) return;
        float strength = 1f + 0.25f * Math.max(0, Math.min(3, style.effectStrength));
        int accent = style.accentColor;
        float cx = w * 0.82f;
        float cy = anchorY + rowH * 0.5f;
        int alpha = Math.round(255f * (1f - t));
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f * curDensity);
        if ("combo".equals(eff)) {
            for (int i = 0; i < 3; i++) {
                float p = Math.max(0f, t - i * 0.12f);
                if (p <= 0f || p >= 1f) continue;
                float r = (10f + 42f * p) * strength * curDensity;
                paint.setColor(Color.argb(Math.round(alpha * (1f - p * 0.5f)), Color.red(accent), Color.green(accent), Color.blue(accent)));
                canvas.drawCircle(cx, cy, r, paint);
            }
        } else if ("impact".equals(eff)) {
            paint.setStrokeWidth(3f * curDensity);
            for (int i = 0; i < 2; i++) {
                float p = Math.max(0f, t - i * 0.16f);
                if (p <= 0f || p >= 1f) continue;
                float r = (16f + 70f * p) * strength * curDensity;
                paint.setColor(Color.argb(Math.round(alpha * (1f - p * 0.6f)), 255, 255, 255));
                canvas.drawCircle(cx, cy, r, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 12; i++) {
                double a = Math.PI * 2 * i / 12 + 0.3;
                float r = (18f + 90f * t) * strength * curDensity;
                float x = cx + (float) Math.cos(a) * r, y = cy + (float) Math.sin(a) * r;
                paint.setColor(Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent)));
                canvas.drawCircle(x, y, 2.4f * curDensity * (1f - t * 0.5f), paint);
            }
        } else if ("pixel".equals(eff)) {
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 18; i++) {
                double a = Math.PI * 2 * i / 18 + 0.15;
                float r = (24f + 130f * t) * strength * curDensity;
                float x = cx + (float) Math.cos(a) * r, y = cy + (float) Math.sin(a) * r * 0.8f;
                float sz = (5f + (i % 3) * 2f) * curDensity * (1f - t * 0.4f);
                paint.setColor(Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent)));
                canvas.drawRect(x - sz / 2, y - sz / 2, x + sz / 2, y + sz / 2, paint);
            }
        } else if ("shard".equals(eff)) {
            paint.setStrokeWidth(2.6f * curDensity);
            for (int i = 0; i < 10; i++) {
                double a = Math.PI * 2 * i / 10;
                float r0 = (10f + 50f * t) * curDensity;
                float r1 = r0 + 26f * curDensity * (1f - t * 0.4f);
                paint.setColor(Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent)));
                canvas.drawLine(cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                        cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
    }

    // ------------------------------------------------------------------ 当前行（顶部槽位）

    private void drawFocusLine(Canvas canvas, LineLayout ll, float lineTop, float anchorY,
                               float left, Style style, long posMs, float rowH) {
        LyricDoc.Line line = ll.line;
        float settle = clamp01((lineTop - anchorY) / (rowH * 1.5f));
        float extraBlur = 1.3f * settle;
        float alphaFactor = 1f - 0.10f * settle;

        boolean wbw = style.wordByWord;
        float lineReveal = 0f;
        if (!wbw) {
            float t = clamp01((posMs - line.startMs) / (float) LINE_FADE_MS);
            lineReveal = smooth(t);
        }
        int baseAlpha = Math.round(GRAY_ALPHA * alphaFactor);
        float baselineOffset = ll.baselineOffset;

        for (RowLayout row : ll.rows) {
            if (row.text == null || row.text.isEmpty()) continue;
            float baseline = lineTop + row.top + baselineOffset;
            // 当前行未唱部分：清晰灰字（不模糊，只有移动入位时带一点动态柔化）
            drawText(canvas, row.text, left, baseline, ll.textSizePx,
                    Color.argb(baseAlpha, 255, 255, 255), extraBlur, true);
            if (wbw) {
                for (Pos p : row.pos) {
                    LyricDoc.Token tk = p.token;
                    if (tk == null || tk.text == null || tk.text.isEmpty()) continue;
                    float pr = smooth(clamp01((posMs - tk.startMs) / (float) TOKEN_FADE_MS));
                    if (pr <= 0.001f) continue;
                    int a = Math.round(255f * pr * alphaFactor);
                    drawText(canvas, tk.text, left + p.x, baseline, ll.textSizePx,
                            Color.argb(a, Color.red(style.accentColor), Color.green(style.accentColor), Color.blue(style.accentColor)), extraBlur, false);
                }
            } else if (lineReveal > 0.001f) {
                int a = Math.round(255f * lineReveal * alphaFactor);
                drawText(canvas, row.text, left, baseline, ll.textSizePx,
                        Color.argb(a, Color.red(style.accentColor), Color.green(style.accentColor), Color.blue(style.accentColor)), extraBlur, false);
            }
        }
    }

    // ------------------------------------------------------------------ 旧当前行：上移时模糊淡出

    private void drawPastLine(Canvas canvas, LineLayout ll, float lineTop, float anchorY,
                              float left, float rowH) {
        float dy = anchorY - lineTop;
        if (dy < 0f) dy = 0f;
        float t = clamp01(dy / (rowH * 0.92f));
        if (t >= 0.995f) return;
        float fade = (float) Math.pow(1f - t, 1.35f);
        float blurDp = 1.2f + 4.2f * t;
        int alpha = Math.round(255f * fade);
        if (alpha <= 2) return;
        float baselineOffset = ll.baselineOffset;
        for (RowLayout row : ll.rows) {
            if (row.text == null || row.text.isEmpty()) continue;
            float baseline = lineTop + row.top + baselineOffset;
            drawText(canvas, row.text, left, baseline, ll.textSizePx,
                    Color.argb(alpha, 255, 255, 255), blurDp, true);
        }
    }

    // ------------------------------------------------------------------ 后续行：按距离逐级模糊变暗

    private void drawUpcomingLine(Canvas canvas, LineLayout ll, float lineTop, float left,
                                  float bottomY, int dist, float rowH, int lyricBlur) {
        if (dist < 1) return;
        int idx = Math.min(dist - 1, NEXT_ALPHA.length - 1);
        float alpha = NEXT_ALPHA[idx];
        // 新版 2.1.1：后续行模糊 0–100（0 清晰 / 100 最柔）；底部不再额外加糊。
        float blurDp = NEXT_BLUR_DP[idx] * (Math.max(0, Math.min(100, lyricBlur)) / 100f);
        if (dist > NEXT_BLUR_DP.length) {
            blurDp += (dist - NEXT_BLUR_DP.length) * 0.3f * (Math.max(0, Math.min(100, lyricBlur)) / 100f);
        }
        if (dist > NEXT_ALPHA.length) {
            alpha *= (float) Math.pow(0.72f, dist - NEXT_ALPHA.length);
        }
        // 底部过渡按整行底部离视口底边的高度算：整行完全进入底部渐隐区前不会碰到裁切线，
        // 避免字被 clipRect 硬切；渐隐过程中同步加大模糊，最大取后续行最深一档 BOTTOM_BLUR_DP（6.2dp），
        // 和上面 NEXT_BLUR_DP 同一套模糊值，视觉上是「越靠底越糊、最后淡出」。
        float lineBottom = lineTop + ll.height;
        float bottomFade = smooth(clamp01((bottomY - lineBottom) / (rowH * 1.0f)));
        if (bottomFade <= 0.01f) return;
        alpha *= bottomFade;
        int a = Math.round(255f * alpha);
        if (a <= 2) return;
        float baselineOffset = ll.baselineOffset;
        for (RowLayout row : ll.rows) {
            if (row.text == null || row.text.isEmpty()) continue;
            float baseline = lineTop + row.top + baselineOffset;
            drawText(canvas, row.text, left, baseline, ll.textSizePx,
                    Color.argb(a, 255, 255, 255), blurDp, true);
        }
    }

    // ------------------------------------------------------------------ 文字绘制

    /**
     * blurDp <= 0.12 时画清晰文字；否则用「低透明主体 + 同色阴影光晕」近似模糊。
     * 参考 Apple Music：当前行清晰、后续行逐级模糊；用整行一次绘制避免逐字光晕拼接割裂。
     */
    private void drawText(Canvas canvas, String text, float x, float baseline, float textSize,
                          int color, float blurDp, boolean allowShadow) {
        int a = Color.alpha(color);
        if (a <= 2 || text == null || text.isEmpty()) return;
        float dp = curDensity;
        paint.setTypeface(TF_BOLD);
        paint.setTextSize(textSize);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setShader(null);

        if (blurDp <= 0.12f) {
            paint.clearShadowLayer();
            paint.setColor(color);
            if (allowShadow) {
                int sa = Math.round(a * 0.28f);
                paint.setShadowLayer(3.0f * dp, 0f, 1.0f * dp, Color.argb(sa, 0, 0, 0));
            }
            canvas.drawText(text, x, baseline, paint);
            paint.clearShadowLayer();
            return;
        }

        float radius = Math.max(1.1f * dp, blurDp * dp);
        float bodyFactor = 0.56f + 0.28f * (1f - clamp01(blurDp / 5.5f));
        int bodyA = Math.round(a * bodyFactor);
        paint.clearShadowLayer();
        paint.setColor(Color.argb(bodyA, 255, 255, 255));
        paint.setShadowLayer(radius, 0f, 0f, Color.argb(a, 255, 255, 255));
        canvas.drawText(text, x, baseline, paint);
        paint.clearShadowLayer();
    }

    public void drawHint(Canvas canvas, String text, Style style, int w, int h, float density, float scaledDensity) {
        if (canvas == null || text == null) return;
        int topPct = Math.max(Keys.TOP_MIN, Math.min(Keys.TOP_MAX, style == null ? Keys.D_TOP_PCT : style.topPct));
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(15f * scaledDensity);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setShader(null);
        paint.clearShadowLayer();
        paint.setColor(Color.argb(132, 255, 255, 255));
        canvas.drawText(text, LEFT_MARGIN_DP * density, h * topPct / 100f + 28f * density, paint);
    }

    // ------------------------------------------------------------------ 排版

    /** 居中模式下单句放不下时只缩小这一句（最多缩到 78%），不动其它行字号；仍放不下才折行。 */
    private static final float MIN_LINE_SCALE = 0.78f;

    private float baselineFor(float sizePx, float rowH) {
        paint.setTypeface(TF_BOLD);
        paint.setTextSize(sizePx);
        Paint.FontMetrics fm = paint.getFontMetrics();
        return (rowH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent;
    }

    private DocLayout buildLayout(LyricDoc doc, float sizePx, float maxW, boolean center) {
        paint.setTypeface(TF_BOLD);
        paint.setTextSize(sizePx);
        paint.setShader(null);
        paint.clearShadowLayer();
        Paint.FontMetrics fm = paint.getFontMetrics();
        float rowH = sizePx * ROW_HEIGHT_FACTOR;
        // 字形在行高内垂直居中（多行紧凑、行距统一）
        float baselineOffset = (rowH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent;
        int n = doc.lines.size();
        DocLayout out = new DocLayout(n, rowH, baselineOffset, sizePx);
        float y = 0f;
        for (int i = 0; i < n; i++) {
            LyricDoc.Line line = doc.lines.get(i);
            LineLayout ll = new LineLayout();
            ll.line = line;
            List<LyricDoc.Token> toks = line.tokens;
            if (toks == null || toks.isEmpty()) {
                ArrayList<LyricDoc.Token> synthetic = new ArrayList<>(1);
                synthetic.add(new LyricDoc.Token(line.startMs, line.endMs, line.text == null ? "" : line.text));
                toks = synthetic;
            }
            float lineSize = sizePx;
            ArrayList<RowLayout> rows = buildRows(toks, lineSize, maxW, rowH);
            if (center) {
                int guard = 0;
                while (rowCount(rows) > 1 && lineSize > sizePx * MIN_LINE_SCALE && guard++ < 10) {
                    float next = lineSize * 0.96f;
                    if (next < sizePx * MIN_LINE_SCALE) next = sizePx * MIN_LINE_SCALE;
                    lineSize = next;
                    rows = buildRows(toks, lineSize, maxW, rowH);
                }
                rebalanceOrphan(rows, lineSize);
            }
            for (int r = 0; r < rows.size(); r++) {
                RowLayout row = rows.get(r);
                if (row.pos.isEmpty() && row.sb.length() == 0) continue;
                row.top = ll.rows.size() * rowH;
                row.text = row.sb.toString();
                ll.rows.add(row);
            }
            ll.textSizePx = lineSize;
            ll.baselineOffset = baselineFor(lineSize, rowH);
            ll.height = Math.max(1, ll.rows.size()) * rowH;
            out.lines.add(ll);
            out.tops[i] = y;
            y += ll.height;
        }
        return out;
    }

    private static int rowCount(ArrayList<RowLayout> rows) {
        int c = 0;
        for (RowLayout r : rows) {
            if (!r.pos.isEmpty() || r.sb.length() > 0) c++;
        }
        return c;
    }

    /** 按空白切短语段，再在段内贪心折行；sizePx 可以逐句不同。 */
    private ArrayList<RowLayout> buildRows(List<LyricDoc.Token> toks, float sizePx, float maxW, float rowH) {
        paint.setTypeface(TF_BOLD);
        paint.setTextSize(sizePx);
        paint.setShader(null);
        paint.clearShadowLayer();
        float spaceW = paint.measureText(" ");
        ArrayList<ArrayList<LyricDoc.Token>> segs = new ArrayList<>();
        ArrayList<LyricDoc.Token> curSeg = new ArrayList<>();
        for (int k = 0; k < toks.size(); k++) {
            LyricDoc.Token tk = toks.get(k);
            String tx = tk == null || tk.text == null ? "" : tk.text;
            if (tx.isEmpty()) continue;
            if (tx.trim().isEmpty()) {
                if (!curSeg.isEmpty()) {
                    segs.add(curSeg);
                    curSeg = new ArrayList<>();
                }
            } else {
                curSeg.add(tk);
            }
        }
        if (!curSeg.isEmpty()) segs.add(curSeg);
        ArrayList<RowLayout> rows = new ArrayList<>();
        rows.add(new RowLayout());
        if (segs.size() <= 1) {
            if (segs.size() == 1) appendGreedy(rows, segs.get(0), maxW, rowH);
        } else {
            for (int si = 0; si < segs.size(); si++) {
                ArrayList<LyricDoc.Token> seg = segs.get(si);
                float segW = 0f;
                for (int t = 0; t < seg.size(); t++) {
                    String tx = seg.get(t).text == null ? "" : seg.get(t).text;
                    segW += paint.measureText(tx);
                }
                RowLayout row = rows.get(rows.size() - 1);
                boolean fitsWhole = segW <= maxW;
                if (fitsWhole) {
                    boolean needSpace = !row.pos.isEmpty();
                    if (needSpace && row.width + spaceW + segW > maxW) {
                        row = newRow(rows, rowH);
                        needSpace = false;
                    }
                    if (needSpace) {
                        row.sb.append(' ');
                        row.width += spaceW;
                    }
                    for (int t = 0; t < seg.size(); t++) {
                        LyricDoc.Token tk = seg.get(t);
                        String tx = tk.text == null ? "" : tk.text;
                        if (tx.isEmpty()) continue;
                        float tw = paint.measureText(tx);
                        Pos p = new Pos();
                        p.token = tk;
                        p.x = row.width;
                        p.width = tw;
                        row.pos.add(p);
                        row.width += tw;
                        row.sb.append(tx);
                    }
                } else {
                    if (!row.pos.isEmpty()) row = newRow(rows, rowH);
                    appendGreedy(rows, seg, maxW, rowH);
                }
            }
        }
        return rows;
    }

    private void appendGreedy(ArrayList<RowLayout> rows, List<LyricDoc.Token> toks, float maxW, float rowH) {
        for (int t = 0; t < toks.size(); t++) {
            LyricDoc.Token tk = toks.get(t);
            String tx = tk.text == null ? "" : tk.text;
            if (tx.isEmpty()) continue;
            float tw = paint.measureText(tx);
            RowLayout row = rows.get(rows.size() - 1);
            if (!row.pos.isEmpty() && row.width + tw > maxW) {
                row = newRow(rows, rowH);
            }
            Pos p = new Pos();
            p.token = tk;
            p.x = row.width;
            p.width = tw;
            row.pos.add(p);
            row.width += tw;
            row.sb.append(tx);
        }
    }

    /**
     * 居中模式下避免最后一行只剩一个字（如「…还能多 / 久」）：把上一行末尾一个字挪到末行，
     * 至少凑成两字，再按整句块左对齐居中；只动一行，不改变行数。
     */
    private static void rebalanceOrphan(ArrayList<RowLayout> rows, float sizePx) {
        if (rows.size() < 2) return;
        RowLayout last = rows.get(rows.size() - 1);
        RowLayout prev = rows.get(rows.size() - 2);
        float minW = sizePx * 2.0f;
        int guard = 0;
        while (last.width < minW && prev.pos.size() > 1 && guard++ < 4) {
            Pos moved = prev.pos.remove(prev.pos.size() - 1);
            String mt = moved.token == null || moved.token.text == null ? "" : moved.token.text;
            if (mt.isEmpty()) break;
            prev.width = Math.max(0f, prev.width - moved.width);
            int idx = prev.sb.lastIndexOf(mt);
            if (idx >= 0) prev.sb.delete(idx, idx + mt.length());
            prev.text = prev.sb.toString();
            for (Pos p : last.pos) p.x += moved.width;
            moved.x = 0f;
            last.pos.add(0, moved);
            last.width += moved.width;
            last.sb.insert(0, mt);
            last.text = last.sb.toString();
        }
    }

    private static RowLayout newRow(ArrayList<RowLayout> rows, float rowH) {
        RowLayout r = new RowLayout();
        r.top = rows.size() * rowH;
        rows.add(r);
        return r;
    }

    // ------------------------------------------------------------------ 内部数据

    private static final class DocLayout {
        final ArrayList<LineLayout> lines = new ArrayList<>();
        final float[] tops;
        final float rowH;
        final float baselineOffset;
        final float textSizePx;

        DocLayout(int n, float rowH, float baselineOffset, float textSizePx) {
            this.tops = new float[n];
            this.rowH = rowH;
            this.baselineOffset = baselineOffset;
            this.textSizePx = textSizePx;
        }
    }

    private static final class LineLayout {
        LyricDoc.Line line;
        final ArrayList<RowLayout> rows = new ArrayList<>();
        float height;
        float textSizePx;
        float baselineOffset;
    }

    private static final class RowLayout {
        float top;
        float width;
        String text = "";
        final StringBuilder sb = new StringBuilder();
        final ArrayList<Pos> pos = new ArrayList<>();
    }

    private static final class Pos {
        LyricDoc.Token token;
        float x;
        float width;
    }

    private static float smooth(float t) {
        t = clamp01(t);
        return t * t * (3f - 2f * t);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}