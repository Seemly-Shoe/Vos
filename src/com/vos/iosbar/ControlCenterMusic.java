package com.vos.iosbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/**
 * 控制中心「音乐卡片」自绘页（Phase 1）。
 *
 * <p>纯自绘的竖屏 iOS 风格音乐卡片：大圆角深色卡片 + 专辑封面占位（渐变 + 音符）+
 * 歌名/歌手/一行歌词 + 胶囊进度条与「已播 / -剩余」时间 + 上一首/播放暂停/下一首。</p>
 *
 * <p>数据全部读现有静态状态，不开新的 MediaSession 监听：
 * <ul>
 *   <li>主数据源：{@code Conf} 里的 {@code lyric_meta}（{@link LyricBridge} 在 SystemUI 进程
 *       每秒写入的远程偏好，跨进程可读；含 title/artist/pos/playing/duration），本类按本地时钟
 *       对播放中的进度做外推；</li>
 *   <li>兜底：{@link PortNowPlaying}（island/plugin 进程里由 PortHooks/IslandLyrics 喂）；
 *       lyric_meta 为空（例如无 SystemUI 桥进程）时使用；</li>
 *   <li>歌词：{@link LyricBridge#lineNow} → {@link PortNowPlaying#lrc} 的当前行 → 都没有就隐藏。</li>
 * </ul>
 * 之所以 meta 优先：{@code PortNowPlaying} 在会话结束时不会被清零（hook 只处理非空 metadata /
 * state），单独依赖会在停播后残留旧歌名；lyric_meta 在无会话时会被 LyricBridge 清空。</p>
 *
 * <p>操作：{@link AudioManager#dispatchMediaKeyEvent(KeyEvent)} 发
 * PREVIOUS / PLAY_PAUSE / NEXT（DOWN+UP 各一次），不触碰现有播放/歌词逻辑。</p>
 */
public final class ControlCenterMusic {

    private static final String IDLE_TITLE = "未在播放";
    private static final String NO_TIME = "--:--";

    private ControlCenterMusic() {
    }

    /**
     * 返回一个填满父容器（MATCH_PARENT）的自绘音乐卡片页 View；调用方负责显示/隐藏。
     * 任何异常都只会退化为一个空白 View，不抛给宿主。
     */
    public static View create(Context ctx) {
        if (ctx == null) {
            return null;
        }
        try {
            Card v = new Card(ctx);
            v.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return v;
        } catch (Throwable ignored) {
            try {
                View v = new View(ctx);
                v.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return v;
            } catch (Throwable t2) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // 数据快照：meta（远程偏好）优先，PortNowPlaying 兜底
    // ------------------------------------------------------------------------------------

    private static final class Now {
        String title = "";
        String artist = "";
        String lyric = "";
        long pos;
        long dur;
        boolean playing;
        boolean idle;
    }

    private static volatile String sMetaRaw = "";
    private static volatile Now sMeta;
    private static volatile long sMetaSeen;

    /** lyric_meta 每行格式：title\u0001artist\u0001pos\u0001playing\u0001mediaId\u0001pkg\u0001duration\u0001album\u0001queueId */
    private static Now metaNow() {
        try {
            Conf.refresh();
            String raw = Conf.get(LyricBridge.KEY, "");
            if (raw == null || raw.isEmpty()) {
                sMeta = null;
                sMetaRaw = "";
                return null;
            }
            long now = SystemClock.elapsedRealtime();
            Now m = sMeta;
            if (m == null || !raw.equals(sMetaRaw)) {
                String[] f = splitMeta(raw);
                if (f == null) {
                    sMeta = null;
                    sMetaRaw = raw;
                    return null;
                }
                Now n = new Now();
                n.title = f[0] == null ? "" : f[0].trim();
                n.artist = f[1] == null ? "" : f[1].trim();
                n.pos = Math.max(0L, parseLong(f[2], 0L));
                n.playing = "1".equals(f[3] == null ? "" : f[3].trim());
                n.dur = Math.max(0L, parseLong(f[6], 0L));
                sMeta = n;
                sMetaRaw = raw;
                sMetaSeen = now;
                m = n;
            }
            Now out = new Now();
            out.title = m.title;
            out.artist = m.artist;
            out.dur = m.dur;
            out.playing = m.playing;
            long p = m.pos;
            if (m.playing) {
                long age = now - sMetaSeen;
                if (age > 0 && age < 5000L) {
                    p += age;
                }
            }
            if (out.dur > 0 && p > out.dur) {
                p = out.dur;
            }
            out.pos = Math.max(0L, p);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String[] splitMeta(String raw) {
        String[] out = new String[9];
        int start = 0;
        int idx = 0;
        int len = raw.length();
        for (int i = 0; i <= len && idx < 9; i++) {
            if (i == len || raw.charAt(i) == '\u0001') {
                out[idx++] = raw.substring(start, i);
                start = i + 1;
            }
        }
        if (idx < 7) {
            return null;
        }
        for (int i = idx; i < 9; i++) {
            out[i] = "";
        }
        return out;
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static Now readNow() {
        Now n = new Now();
        Now meta = metaNow();
        String t = "";
        String a = "";
        long pos = 0L;
        long dur = 0L;
        boolean playing = false;
        if (meta != null && !meta.title.isEmpty()) {
            t = meta.title;
            a = meta.artist;
            pos = meta.pos;
            dur = meta.dur;
            playing = meta.playing;
        } else {
            String pt = PortNowPlaying.title == null ? "" : PortNowPlaying.title;
            if (!pt.isEmpty()) {
                t = pt;
                a = PortNowPlaying.artist == null ? "" : PortNowPlaying.artist;
                dur = Math.max(0L, PortNowPlaying.duration);
                pos = Math.max(0L, PortNowPlaying.position());
                playing = PortNowPlaying.playing();
            }
        }
        boolean idle = t.isEmpty();
        if (idle) {
            t = IDLE_TITLE;
            a = "";
            pos = 0L;
            dur = 0L;
            playing = false;
        }
        if (a == null) {
            a = "";
        }
        if (dur > 0 && pos > dur) {
            pos = dur;
        }
        // 歌词：LyricBridge（SystemUI 进程）→ PortNowPlaying.lrc 当前行 → 空（隐藏）
        String line = "";
        try {
            line = LyricBridge.lineNow;
        } catch (Throwable ignored) {
        }
        if (line == null) {
            line = "";
        }
        if (line.isEmpty() && !idle) {
            try {
                // 只在 PortNowPlaying 也指向同一首时才用它的 LRC，避免显示上一首的歌词。
                String pt = PortNowPlaying.title == null ? "" : PortNowPlaying.title;
                PortLrc lrc = PortNowPlaying.lrc;
                if (pt.equals(t) && lrc != null && pos > 0L) {
                    PortLrc.Line l = lrc.at(pos);
                    if (l != null && l.text != null) {
                        line = l.text;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (line == null) {
            line = "";
        }
        line = line.trim();
        n.title = t;
        n.artist = a;
        n.lyric = idle ? "" : line;
        n.pos = pos;
        n.dur = dur;
        n.playing = playing;
        n.idle = idle;
        return n;
    }

    private static String fmtTime(long ms) {
        if (ms < 0L) {
            ms = 0L;
        }
        long s = ms / 1000L;
        long h = s / 3600L;
        long m = (s % 3600L) / 60L;
        long sec = s % 60L;
        String ss = sec < 10L ? "0" + sec : String.valueOf(sec);
        if (h > 0L) {
            String mm = m < 10L ? "0" + m : String.valueOf(m);
            return h + ":" + mm + ":" + ss;
        }
        return m + ":" + ss;
    }

    /** 由歌名/歌手得到的柔和主题色（用于卡片顶部氛围光与封面渐变）。 */
    private static int[] themeColors(String key, boolean idle) {
        if (idle || key == null || key.isEmpty()) {
            return new int[]{0xFF3C3C45, 0xFF1D1D22};
        }
        int h = key.hashCode();
        float hue = ((h & 0x7FFFFFFF) % 360) / 360f;
        int c1 = Color.HSVToColor(new float[]{hue, 0.42f, 0.60f});
        int c2 = Color.HSVToColor(new float[]{(hue + 0.075f) % 1f, 0.54f, 0.23f});
        return new int[]{c1, c2};
    }

    private static int accentOf(String key, boolean idle) {
        if (idle || key == null || key.isEmpty()) {
            return 0xFF8E8E98;
        }
        int h = key.hashCode();
        float hue = ((h & 0x7FFFFFFF) % 360) / 360f;
        return Color.HSVToColor(new float[]{hue, 0.45f, 0.66f});
    }

    // ------------------------------------------------------------------------------------
    // 自绘 View
    // ------------------------------------------------------------------------------------

    private static final class Card extends View {

        private static final int KEY_PREV = 0;
        private static final int KEY_PLAY = 1;
        private static final int KEY_NEXT = 2;
        private static final long TICK_MS = 250L;

        private final Paint shape = new Paint(Paint.ANTI_ALIAS_FLAG);
        /** SF/Inter 只含拉丁字形，不能直接画中文；纯拉丁文案用 SF 风格，含 CJK/符号时用系统字体。 */
        private Typeface sfBold;
        private Typeface sfMedium;
        private Typeface sysBold;
        private Typeface sysMedium;
        private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint artistPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint lyricPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private final Path cardPath = new Path();
        private final Path artPath = new Path();
        private final Path glyphPath = new Path();
        private final Path beamPath = new Path();
        private final RectF cardRect = new RectF();
        private final RectF artRect = new RectF();
        private final RectF barRect = new RectF();
        private final RectF[] hits = {new RectF(), new RectF(), new RectF()};

        private final Handler handler = new Handler(Looper.getMainLooper());
        private final float[] press = new float[3];
        private final float[] pressTarget = new float[3];

        private boolean ticking;
        private boolean framePosted;
        private boolean wantMore;
        private long lastDrawNs;
        private Choreographer choreo;

        private int downIdx = -1;
        private float downX;
        private float downY;
        private float touchSlop;
        private int geomW;
        private int geomH;

        // 布局结果（px）
        private float cardL;
        private float cardT;
        private float cardW;
        private float cardH;
        private float cardR;
        private float coverL;
        private float coverT;
        private float coverSize;
        private float coverR;
        private float titleBase;
        private float artistBase;
        private float lyricBase;
        private float timeBase;
        private float barL;
        private float barT;
        private float barW;
        private float barH;
        private float ctrlCy;
        private float playCx;
        private float prevCx;
        private float nextCx;
        private float playR;
        private float sideR;
        private float contentL;
        private float contentR;
        private float contentW;
        private float pad;

        private final Runnable ticker = new Runnable() {
            @Override
            public void run() {
                if (!ticking) {
                    return;
                }
                try {
                    if (isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown()) {
                        invalidate();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    handler.postDelayed(this, TICK_MS);
                } catch (Throwable ignored) {
                }
            }
        };

        private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
            @Override
            public void doFrame(long frameTimeNanos) {
                framePosted = false;
                try {
                    if (!wantMore) {
                        return;
                    }
                    invalidate();
                    postFrame();
                } catch (Throwable ignored) {
                }
            }
        };

        Card(Context c) {
            super(c);
            try {
                setWillNotDraw(false);
                setVerticalScrollBarEnabled(false);
                setHorizontalScrollBarEnabled(false);
                setFocusable(false);
                try {
                    touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
                } catch (Throwable ignored) {
                }
                if (touchSlop <= 0f) {
                    touchSlop = 8f * c.getResources().getDisplayMetrics().density;
                }
                try {
                    sysBold = Typeface.create("sans-serif", Typeface.BOLD);
                    sysMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
                } catch (Throwable ignored) {
                }
                if (sysBold == null) {
                    sysBold = Typeface.DEFAULT_BOLD;
                }
                if (sysMedium == null) {
                    sysMedium = Typeface.DEFAULT;
                }
                try {
                    sfBold = Fonts.bold(c);
                } catch (Throwable ignored) {
                }
                try {
                    sfMedium = Fonts.variable(c, 500);
                } catch (Throwable ignored) {
                }
                // 布局按系统字体量（中文占多数）；纯拉丁文案绘制时再切到 SF/Inter。
                titlePaint.setTypeface(sysBold);
                titlePaint.setTextAlign(Paint.Align.CENTER);
                titlePaint.setColor(0xF5FFFFFF);
                artistPaint.setTypeface(sysMedium);
                artistPaint.setTextAlign(Paint.Align.CENTER);
                artistPaint.setColor(0xA8FFFFFF);
                lyricPaint.setTypeface(sysMedium);
                lyricPaint.setTextAlign(Paint.Align.CENTER);
                lyricPaint.setColor(0xC9FFFFFF);
                timePaint.setTypeface(sysMedium);
                timePaint.setColor(0x8CFFFFFF);
            } catch (Throwable ignored) {
            }
        }

        // ---- 生命周期 / 刷新 ----

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            lastDrawNs = 0L;
            updateTicker();
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            ticking = false;
            try {
                handler.removeCallbacksAndMessages(null);
            } catch (Throwable ignored) {
            }
            try {
                if (choreo != null && framePosted) {
                    choreo.removeFrameCallback(frameCb);
                }
            } catch (Throwable ignored) {
            }
            framePosted = false;
            wantMore = false;
            resetPress();
            downIdx = -1;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            updateTicker();
            if (visibility == VISIBLE) {
                invalidate();
            }
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updateTicker();
            if (visibility == VISIBLE) {
                invalidate();
            }
        }

        private void updateTicker() {
            try {
                if (handler == null) {
                    return;
                }
                boolean want = isAttachedToWindow() && getWindowVisibility() == VISIBLE && isShown();
                if (want && !ticking) {
                    ticking = true;
                    handler.removeCallbacks(ticker);
                    handler.postDelayed(ticker, TICK_MS);
                } else if (!want && ticking) {
                    ticking = false;
                    handler.removeCallbacks(ticker);
                }
            } catch (Throwable ignored) {
            }
        }

        private void postFrame() {
            if (framePosted) {
                return;
            }
            try {
                if (choreo == null) {
                    choreo = Choreographer.getInstance();
                }
                if (choreo != null) {
                    framePosted = true;
                    choreo.postFrameCallback(frameCb);
                }
            } catch (Throwable ignored) {
                framePosted = false;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            try {
                computeGeometry(w, h);
            } catch (Throwable ignored) {
            }
            invalidate();
        }

        // ---- 布局 ----

        private static float textHeight(Paint p) {
            Paint.FontMetrics fm = p.getFontMetrics();
            return fm.descent - fm.ascent;
        }

        private static float baselineIn(Paint p, float lineH) {
            Paint.FontMetrics fm = p.getFontMetrics();
            float h = fm.descent - fm.ascent;
            return (lineH - h) * 0.5f - fm.ascent;
        }

        private void computeGeometry(int w, int h) {
            if (w <= 0 || h <= 0) {
                return;
            }
            geomW = w;
            geomH = h;
            DisplayMetrics m = getResources().getDisplayMetrics();
            float d = m.density <= 0f ? 1f : m.density;
            float sd = m.scaledDensity <= 0f ? d : m.scaledDensity;

            // 卡片宽约 80% 屏宽（落在 78~82% 之间），高约 360~420dp，整体居中。
            float sw = m.widthPixels > 0 ? Math.min(w, m.widthPixels) : w;
            float cw = Math.round(sw * 0.80f);
            cw = Math.min(cw, w - 14f * d);
            if (cw < 190f * d) {
                cw = Math.max(120f * d, w - 14f * d);
            }
            // 高度：按卡片宽度取 1.49 倍（1216 宽屏上约 414dp），再夹到 360~420dp。
            // 这样不同 density 的设备上卡片像素外形基本一致，dp 高度也落在要求区间。
            float ch = cw * 1.49f;
            float minCh = 360f * d;
            float maxCh2 = 420f * d;
            if (ch < minCh) {
                ch = minCh;
            }
            if (ch > maxCh2) {
                ch = maxCh2;
            }
            float maxH = h - 14f * d;
            if (ch > maxH) {
                ch = maxH;
            }
            if (ch < 250f * d) {
                ch = Math.max(180f * d, h - 8f * d);
            }
            cardW = cw;
            cardH = ch;
            cardL = Math.round((w - cw) * 0.5f);
            cardT = Math.round((h - ch) * 0.5f);
            cardR = Math.min(38f * d, cw * 0.115f);
            cardRect.set(cardL, cardT, cardL + cw, cardT + ch);
            pad = Math.max(17f * d, Math.min(27f * d, cw * 0.075f));
            contentL = cardL + pad;
            contentR = cardL + cw - pad;
            contentW = Math.max(1f, contentR - contentL);

            titlePaint.setTextSize(19.5f * sd);
            artistPaint.setTextSize(14.5f * sd);
            lyricPaint.setTextSize(13.5f * sd);
            timePaint.setTextSize(11.5f * sd);
            float titleH = textHeight(titlePaint) + 3f * d;
            float artistH = textHeight(artistPaint) + 3f * d;
            float lyricH = textHeight(lyricPaint) + 3f * d;
            float timeH = textHeight(timePaint) + 3f * d;

            float gapCoverText = 14f * d;
            float gapTitleArtist = 3f * d;
            float gapArtistLyric = 4f * d;
            float gapTextBar = 15f * d;
            float gapBarTime = 7f * d;
            float gapTimeCtrl = 15f * d;
            float barHeight = 4.5f * d;
            float playD = 54f * d;
            float sideD = playD * 0.92f;
            float padTop = 20f * d;
            float padBottom = 18f * d;
            float nonGap = padTop + padBottom + titleH + artistH + lyricH + barHeight + timeH + playD;
            float gaps = gapCoverText + gapTitleArtist + gapArtistLyric + gapTextBar + gapBarTime + gapTimeCtrl;
            float needCover = 104f * d;
            if (cardH - nonGap - gaps < needCover && gaps > 1f) {
                float k = (cardH - nonGap - needCover) / gaps;
                if (k < 0.15f) {
                    k = 0.15f;
                }
                gapCoverText = 14f * d * k;
                gapTitleArtist = 3f * d * k;
                gapArtistLyric = 4f * d * k;
                gapTextBar = 15f * d * k;
                gapBarTime = 7f * d * k;
                gapTimeCtrl = 15f * d * k;
                gaps = gapCoverText + gapTitleArtist + gapArtistLyric + gapTextBar + gapBarTime + gapTimeCtrl;
            }
            float avail = cardH - nonGap - gaps;
            coverSize = Math.min(contentW, Math.max(72f * d, avail));
            float slack = Math.max(0f, avail - coverSize);
            coverL = cardL + (cw - coverSize) * 0.5f;
            coverR = Math.min(26f * d, Math.max(14f * d, coverSize * 0.135f));

            float y = cardT + padTop + slack * 0.35f;
            coverT = y;
            y += coverSize + slack * 0.65f + gapCoverText;
            titleBase = y + baselineIn(titlePaint, titleH);
            y += titleH + gapTitleArtist;
            artistBase = y + baselineIn(artistPaint, artistH);
            y += artistH + gapArtistLyric;
            lyricBase = y + baselineIn(lyricPaint, lyricH);
            y += lyricH + gapTextBar;
            barL = contentL;
            barT = y;
            barW = contentW;
            barH = barHeight;
            y += barH + gapBarTime;
            timeBase = y + baselineIn(timePaint, timeH);
            y += timeH + gapTimeCtrl;

            playR = playD * 0.5f;
            sideR = sideD * 0.5f;
            playCx = cardL + cw * 0.5f;
            ctrlCy = y + playR;
            float gapBtn = Math.max(16f * d, Math.min(34f * d, contentW * 0.105f));
            float maxGap = (contentW - playD - 2f * sideD) * 0.5f;
            if (maxGap > 4f * d && gapBtn > maxGap) {
                gapBtn = maxGap;
            }
            prevCx = playCx - (playR + sideR + gapBtn);
            nextCx = playCx + (playR + sideR + gapBtn);

            float hp = 9f * d;
            float pp = 7f * d;
            hits[KEY_PREV].set(prevCx - sideR - hp, ctrlCy - sideR - hp,
                    prevCx + sideR + hp, ctrlCy + sideR + hp);
            hits[KEY_PLAY].set(playCx - playR - pp, ctrlCy - playR - pp,
                    playCx + playR + pp, ctrlCy + playR + pp);
            hits[KEY_NEXT].set(nextCx - sideR - hp, ctrlCy - sideR - hp,
                    nextCx + sideR + hp, ctrlCy + sideR + hp);
        }

        // ---- 绘制 ----

        @Override
        protected void onDraw(Canvas canvas) {
            int saveCount = -1;
            try {
                if (canvas != null) {
                    saveCount = canvas.getSaveCount();
                }
                int w = getWidth();
                int h = getHeight();
                if (w <= 0 || h <= 0 || canvas == null) {
                    return;
                }
                if (w != geomW || h != geomH) {
                    computeGeometry(w, h);
                }
                Now n = readNow();

                // 按压动画：指数趋近，只有未稳定时才申请下一帧。
                long ns = System.nanoTime();
                float dt = lastDrawNs == 0L ? 0f : Math.min(0.08f, (ns - lastDrawNs) / 1_000_000_000f);
                lastDrawNs = ns;
                float k = dt <= 0f ? 0f : 1f - (float) Math.exp(-dt / 0.05f);
                boolean moving = false;
                for (int i = 0; i < 3; i++) {
                    float cur = press[i];
                    float tgt = pressTarget[i];
                    float diff = tgt - cur;
                    if (Math.abs(diff) > 0.003f) {
                        cur += diff * k;
                        moving = true;
                    } else {
                        cur = tgt;
                    }
                    press[i] = cur;
                }
                wantMore = moving;

                float d = getResources().getDisplayMetrics().density;
                int[] art = themeColors(n.title, n.idle);
                int accent = accentOf(n.title, n.idle);

                // 卡片底：深色半透明渐变 + 顶部主题色氛围光 + 细白描边
                shape.reset();
                shape.setShader(null);
                shape.setStyle(Paint.Style.FILL);
                shape.setStrokeWidth(0f);
                cardPath.reset();
                cardPath.addRoundRect(cardRect, cardR, cardR, Path.Direction.CW);
                shape.setShader(new LinearGradient(cardL, cardT, cardL, cardT + cardH,
                        new int[]{0xEB232329, 0xEB141418}, null, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(cardRect, cardR, cardR, shape);
                shape.setShader(null);
                canvas.save();
                canvas.clipPath(cardPath);
                shape.setShader(new RadialGradient(cardL + cardW * 0.24f, cardT + cardH * 0.10f,
                        cardW * 0.95f,
                        new int[]{(accent & 0x00FFFFFF) | 0x2E000000, 0x00000000},
                        new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRect(cardRect, shape);
                shape.setShader(null);
                canvas.restore();
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 1f * d));
                shape.setColor(0x1FFFFFFF);
                canvas.drawRoundRect(cardRect, cardR, cardR, shape);
                shape.setStyle(Paint.Style.FILL);

                // 封面占位：圆角方块 + 渐变 + 同心环 + 双音符
                artRect.set(coverL, coverT, coverL + coverSize, coverT + coverSize);
                float acx = coverL + coverSize * 0.5f;
                float acy = coverT + coverSize * 0.5f;
                artPath.reset();
                artPath.addRoundRect(artRect, coverR, coverR, Path.Direction.CW);
                canvas.save();
                canvas.clipPath(artPath);
                shape.setShader(new LinearGradient(coverL, coverT,
                        coverL + coverSize, coverT + coverSize,
                        new int[]{art[0], art[1]}, null, Shader.TileMode.CLAMP));
                canvas.drawRect(artRect, shape);
                shape.setShader(null);
                shape.setShader(new LinearGradient(coverL, coverT,
                        coverL, coverT + coverSize * 0.58f,
                        new int[]{0x30FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                canvas.drawRect(artRect, shape);
                shape.setShader(null);
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 1.1f * d));
                shape.setColor(0x24FFFFFF);
                canvas.drawCircle(acx, acy, coverSize * 0.40f, shape);
                shape.setColor(0x14FFFFFF);
                canvas.drawCircle(acx, acy, coverSize * 0.475f, shape);
                shape.setStyle(Paint.Style.FILL);
                float noteSize = coverSize * 0.50f;
                drawNote(canvas, acx, acy + noteSize * 0.02f, noteSize, 0x3D000000);
                drawNote(canvas, acx, acy, noteSize, n.idle ? 0x99FFFFFF : 0xE8FFFFFF);
                canvas.restore();
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 1f * d));
                shape.setColor(0x26FFFFFF);
                canvas.drawRoundRect(artRect, coverR, coverR, shape);
                shape.setStyle(Paint.Style.FILL);

                // 歌名 / 歌手 / 歌词（纯拉丁用 SF/Inter，含中文用系统字体）
                titlePaint.setTypeface(pick(n.title, sfBold, sysBold));
                artistPaint.setTypeface(pick(n.artist, sfMedium, sysMedium));
                lyricPaint.setTypeface(pick(n.lyric, sfMedium, sysMedium));
                timePaint.setTypeface(sfMedium != null ? sfMedium : sysMedium);
                String title = ellipsize(n.title, titlePaint, contentW);
                canvas.drawText(title, cardL + cardW * 0.5f, titleBase, titlePaint);
                if (!n.artist.isEmpty()) {
                    String artist = ellipsize(n.artist, artistPaint, contentW);
                    canvas.drawText(artist, cardL + cardW * 0.5f, artistBase, artistPaint);
                }
                if (!n.idle && !n.lyric.isEmpty()) {
                    String lyric = ellipsize(n.lyric, lyricPaint, contentW);
                    canvas.drawText(lyric, cardL + cardW * 0.5f, lyricBase, lyricPaint);
                }

                // 进度条（胶囊）
                float frac = 0f;
                if (n.dur > 0L) {
                    frac = n.pos / (float) n.dur;
                    if (frac < 0f) {
                        frac = 0f;
                    }
                    if (frac > 1f) {
                        frac = 1f;
                    }
                }
                barRect.set(barL, barT, barL + barW, barT + barH);
                float barRadius = barH * 0.5f;
                shape.setShader(null);
                shape.setStyle(Paint.Style.FILL);
                shape.setColor(0x3DFFFFFF);
                canvas.drawRoundRect(barRect, barRadius, barRadius, shape);
                if (frac > 0.002f) {
                    float fillW = Math.max(barH, barW * frac);
                    if (fillW > barW) {
                        fillW = barW;
                    }
                    shape.setColor(0xFFFFFFFF);
                    canvas.drawRoundRect(barL, barT, barL + fillW, barT + barH,
                            barRadius, barRadius, shape);
                }

                // 时间：左「已播」/ 右「-剩余」
                String left = fmtTime(n.pos);
                String right;
                if (n.dur > 0L) {
                    long remain = n.dur - n.pos;
                    if (remain < 0L) {
                        remain = 0L;
                    }
                    right = "-" + fmtTime(remain);
                } else {
                    right = NO_TIME;
                }
                timePaint.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(left, contentL, timeBase, timePaint);
                timePaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(right, contentR, timeBase, timePaint);

                // 三个按钮：上一首 / 播放暂停（白圆 + 深色图标）/ 下一首
                drawButton(canvas, KEY_PREV, prevCx, ctrlCy, sideR, n.playing, d);
                drawButton(canvas, KEY_PLAY, playCx, ctrlCy, playR, n.playing, d);
                drawButton(canvas, KEY_NEXT, nextCx, ctrlCy, sideR, n.playing, d);
            } catch (Throwable ignored) {
                if (saveCount >= 0 && canvas != null) {
                    try {
                        canvas.restoreToCount(saveCount);
                    } catch (Throwable ignored2) {
                    }
                }
            }
        }

        /**
         * 只把 ASCII / Latin-1 / 常用标点 / 货币符号交给 SF/Inter；
         * 其余（中文、日文、韩文、表情、♪ 等）走系统字体，避免自定义字体缺字变豆腐块。
         */
        private static boolean latinOnly(String s) {
            if (s == null) {
                return true;
            }
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp < 0x0100) {
                    continue;
                }
                if (cp >= 0x2000 && cp <= 0x206F) {
                    continue;
                }
                if (cp >= 0x20A0 && cp <= 0x20CF) {
                    continue;
                }
                return false;
            }
            return true;
        }

        private Typeface pick(String s, Typeface latin, Typeface fallback) {
            if (latin != null && latinOnly(s)) {
                return latin;
            }
            return fallback;
        }

        private static String ellipsize(String s, TextPaint p, float maxW) {
            if (s == null || s.isEmpty()) {
                return "";
            }
            try {
                if (p.measureText(s) <= maxW) {
                    return s;
                }
                CharSequence cs = TextUtils.ellipsize(s, p, maxW, TextUtils.TruncateAt.END);
                return cs == null ? s : cs.toString();
            } catch (Throwable ignored) {
                return s;
            }
        }

        private void drawButton(Canvas canvas, int idx, float cx, float cy, float r,
                                boolean playing, float d) {
            float pr = press[idx];
            float scale = 1f - pr * (idx == KEY_PLAY ? 0.07f : 0.10f);
            canvas.save();
            canvas.scale(scale, scale, cx, cy);
            shape.setShader(null);
            shape.setStyle(Paint.Style.FILL);
            if (idx == KEY_PLAY) {
                int alpha = Math.round(0xF2 - 0x16 * pr);
                shape.setColor((alpha << 24) | 0x00FFFFFF);
                canvas.drawCircle(cx, cy, r, shape);
                int glyph = 0xFF141418;
                if (playing) {
                    drawPause(canvas, cx, cy, r * 1.06f, glyph);
                } else {
                    drawPlay(canvas, cx, cy, r * 1.06f, glyph);
                }
            } else {
                shape.setColor(0x1FFFFFFF);
                canvas.drawCircle(cx, cy, r, shape);
                if (pr > 0.01f) {
                    shape.setColor((Math.round(0x3A * pr) << 24) | 0x00FFFFFF);
                    canvas.drawCircle(cx, cy, r, shape);
                }
                shape.setStyle(Paint.Style.STROKE);
                shape.setStrokeWidth(Math.max(1f, 1f * d));
                shape.setColor(0x1FFFFFFF);
                canvas.drawCircle(cx, cy, r - 0.5f * d, shape);
                shape.setStyle(Paint.Style.FILL);
                if (idx == KEY_PREV) {
                    drawPrev(canvas, cx, cy, r * 1.16f, 0xF2FFFFFF);
                } else {
                    drawNext(canvas, cx, cy, r * 1.16f, 0xF2FFFFFF);
                }
            }
            canvas.restore();
        }

        /** 双八分音符：两个椭圆符头 + 符杆 + 斜梁。s 为包围盒基准边长。 */
        private void drawNote(Canvas canvas, float cx, float cy, float s, int color) {
            shape.setShader(null);
            shape.setStyle(Paint.Style.FILL);
            shape.setColor(color);
            float h1x = cx - 0.22f * s;
            float h1y = cy + 0.26f * s;
            canvas.save();
            canvas.rotate(-20f, h1x, h1y);
            canvas.drawOval(h1x - 0.16f * s, h1y - 0.115f * s, h1x + 0.16f * s, h1y + 0.115f * s, shape);
            canvas.restore();
            float h2x = cx + 0.18f * s;
            float h2y = cy + 0.18f * s;
            canvas.save();
            canvas.rotate(-20f, h2x, h2y);
            canvas.drawOval(h2x - 0.16f * s, h2y - 0.115f * s, h2x + 0.16f * s, h2y + 0.115f * s, shape);
            canvas.restore();
            canvas.drawRect(cx - 0.075f * s, cy - 0.36f * s, cx - 0.015f * s, cy + 0.26f * s, shape);
            canvas.drawRect(cx + 0.325f * s, cy - 0.44f * s, cx + 0.385f * s, cy + 0.18f * s, shape);
            beamPath.reset();
            beamPath.moveTo(cx - 0.075f * s, cy - 0.36f * s);
            beamPath.lineTo(cx + 0.385f * s, cy - 0.44f * s);
            beamPath.lineTo(cx + 0.385f * s, cy - 0.30f * s);
            beamPath.lineTo(cx - 0.075f * s, cy - 0.22f * s);
            beamPath.close();
            canvas.drawPath(beamPath, shape);
        }

        private void glyphPaint(int color, float strokeW) {
            shape.setShader(null);
            shape.setColor(color);
            shape.setStyle(Paint.Style.FILL_AND_STROKE);
            shape.setStrokeJoin(Paint.Join.ROUND);
            shape.setStrokeCap(Paint.Cap.ROUND);
            shape.setStrokeWidth(strokeW);
        }

        private void resetGlyphPaint() {
            shape.setStyle(Paint.Style.FILL);
            shape.setStrokeWidth(0f);
        }

        /** 向右的三角（播放）或两竖条（暂停），尺寸约 0.9*s。 */
        private void drawPlay(Canvas canvas, float cx, float cy, float s, int color) {
            glyphPaint(color, s * 0.17f);
            float h = s * 0.39f;
            // 三角形重心落在圆心（光学居中）：(2*x0+x1)/3 ≈ 0
            float x0 = cx - s * 0.23f;
            float x1 = cx + s * 0.45f;
            glyphPath.reset();
            glyphPath.moveTo(x0, cy - h);
            glyphPath.lineTo(x0, cy + h);
            glyphPath.lineTo(x1, cy);
            glyphPath.close();
            canvas.drawPath(glyphPath, shape);
            resetGlyphPaint();
        }

        private void drawPause(Canvas canvas, float cx, float cy, float s, int color) {
            glyphPaint(color, s * 0.01f);
            float barW = s * 0.22f;
            float barH = s * 0.84f;
            float gap = s * 0.26f;
            float rad = barW * 0.42f;
            float y0 = cy - barH * 0.5f;
            float y1 = cy + barH * 0.5f;
            float x1 = cx - gap * 0.5f - barW;
            float x2 = cx + gap * 0.5f;
            canvas.drawRoundRect(x1, y0, x1 + barW, y1, rad, rad, shape);
            canvas.drawRoundRect(x2, y0, x2 + barW, y1, rad, rad, shape);
            resetGlyphPaint();
        }

        private void tri(Canvas canvas, float tipX, float baseX, float cy, float h) {
            glyphPath.reset();
            glyphPath.moveTo(baseX, cy - h);
            glyphPath.lineTo(tipX, cy);
            glyphPath.lineTo(baseX, cy + h);
            glyphPath.close();
            canvas.drawPath(glyphPath, shape);
        }

        private void drawPrev(Canvas canvas, float cx, float cy, float s, int color) {
            glyphPaint(color, s * 0.11f);
            float w = s * 0.36f;
            float h = s * 0.34f;
            float gap = s * 0.07f;
            float total = w * 2f + gap;
            float tip1 = cx - total * 0.5f;
            tri(canvas, tip1, tip1 + w, cy, h);
            float tip2 = tip1 + w + gap;
            tri(canvas, tip2, tip2 + w, cy, h);
            resetGlyphPaint();
        }

        private void drawNext(Canvas canvas, float cx, float cy, float s, int color) {
            glyphPaint(color, s * 0.11f);
            float w = s * 0.36f;
            float h = s * 0.34f;
            float gap = s * 0.07f;
            float total = w * 2f + gap;
            float base1 = cx + total * 0.5f;
            tri(canvas, base1 - w, base1, cy, h);
            float base2 = base1 - w - gap;
            tri(canvas, base2 - w, base2, cy, h);
            resetGlyphPaint();
        }

        // ---- 触摸：仅三个按钮消费，其它区域返回 false 让父容器处理滑动 ----

        private int hitIndex(float x, float y) {
            for (int i = 0; i < 3; i++) {
                if (hits[i].contains(x, y)) {
                    return i;
                }
            }
            return -1;
        }

        private void setTarget(int idx, float v) {
            if (idx < 0 || idx > 2) {
                return;
            }
            pressTarget[idx] = v;
            wantMore = true;
            postFrame();
        }

        private void resetPress() {
            for (int i = 0; i < 3; i++) {
                press[i] = 0f;
                pressTarget[i] = 0f;
            }
            wantMore = false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            try {
                if (e == null) {
                    return false;
                }
                int action = e.getActionMasked();
                float x = e.getX();
                float y = e.getY();
                if (action == MotionEvent.ACTION_DOWN) {
                    int hit = hitIndex(x, y);
                    if (hit < 0) {
                        downIdx = -1;
                        return false;
                    }
                    downIdx = hit;
                    downX = x;
                    downY = y;
                    setTarget(hit, 1f);
                    invalidate();
                    return true;
                }
                if (downIdx < 0) {
                    return false;
                }
                boolean slopOk = Math.abs(x - downX) <= touchSlop * 2.5f
                        && Math.abs(y - downY) <= touchSlop * 2.5f;
                if (action == MotionEvent.ACTION_MOVE) {
                    boolean on = slopOk && hitIndex(x, y) == downIdx;
                    setTarget(downIdx, on ? 1f : 0f);
                    invalidate();
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    int idx = downIdx;
                    downIdx = -1;
                    boolean fire = slopOk && hitIndex(x, y) == idx;
                    setTarget(idx, 0f);
                    invalidate();
                    if (fire) {
                        try {
                            performClick();
                        } catch (Throwable ignored) {
                        }
                        mediaKey(idx);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    int idx = downIdx;
                    downIdx = -1;
                    setTarget(idx, 0f);
                    invalidate();
                    return true;
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        @Override
        public boolean performClick() {
            try {
                return super.performClick();
            } catch (Throwable ignored) {
                return false;
            }
        }

        private void mediaKey(int idx) {
            int code;
            if (idx == KEY_PREV) {
                code = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            } else if (idx == KEY_NEXT) {
                code = KeyEvent.KEYCODE_MEDIA_NEXT;
            } else {
                code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            }
            try {
                Context c = getContext();
                if (c == null) {
                    return;
                }
                Context ac = c.getApplicationContext();
                if (ac == null) {
                    ac = c;
                }
                AudioManager am = (AudioManager) ac.getSystemService(Context.AUDIO_SERVICE);
                if (am == null) {
                    return;
                }
                long now = SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
            } catch (Throwable ignored) {
            }
        }
    }
}
