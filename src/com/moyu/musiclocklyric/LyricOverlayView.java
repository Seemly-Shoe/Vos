package com.moyu.musiclocklyric;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.lang.reflect.Method;

/**
 * 叠加在原子随身听全屏音乐锁屏 immersive_layout 内的歌词层（不拦截触摸，点击仍由 talkback_view 处理退出）。
 * 通过 Choreographer 逐帧刷新播放进度，驱动逐字高亮与弹跳动画；暂停时降频轮询换歌/配置变化。
 */
public final class LyricOverlayView extends View {
    private final LyricRenderer renderer = new LyricRenderer();
    private final Choreographer choreographer = Choreographer.getInstance();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean attached;
    private boolean visible;
    private boolean frameScheduled;
    private boolean slowScheduled;

    private String trackKey = "";
    private String lastBuiltin = "";
    private String hintText = null;
    private LyricDoc currentDoc;
    private LyricDoc lastRendererDoc;
    private boolean hasContent;
    private String lastSig = "";
    private String lastBgSig = "";
    private boolean lastOnline = false;

    private long anchorPosMs = 0L;
    private long anchorAtMs = 0L;
    private long lastPollMs = 0L;
    private long drawPosMs = 0L;
    private final Paint translatePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint translateShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int lastHapticLine = -1;
    private boolean playing = false;
    private boolean keepingAwake = false;
    private final PowerManager powerManager;
    private PowerManager.WakeLock keepAwakeLock;
    private long lastUserActivityMs = 0L;
    private static Method userActivityMethod;
    private static boolean userActivityResolved = false;
    private static boolean wakeLogOnce = false;

    private static final String TAG = "MusicLockLyric";
    private static final long PLAYING_POLL_MS = 1000L;
    private static final long PAUSED_POLL_MS = 700L;
    private static final long SLOW_TICK_MS = 260L;
    /** 全屏 AOD 下用原生全屏 AOD 刷新链路按 4fps 刷新歌词：每个 tick 唤醒一次 DOZE 合成（约 35ms）。 */
    private static final long AOD_TICK_MS = 250L;

    private final Runnable slowTick = new Runnable() {
        @Override public void run() {
            slowScheduled = false;
            if (!attached) return;
            if (!isShown()) {
                visible = false;
                updateKeepAwake();
                updateLoop();
                return;
            }
            step();
        }
    };

    private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!attached || !visible) return;
            if (!isShown()) {
                visible = false;
                updateKeepAwake();
                updateLoop();
                return;
            }
            step();
        }
    };

    public LyricOverlayView(Context context) {
        super(context);
        PowerManager pm = null;
        // 覆盖层的 Context 是原子随身听包 Context，但实际运行在共享 SystemUI UID 的插件进程；
        // 优先用同 UID 的插件包 Context 获取 PowerManager，确保 WakeLock / userActivity 的包名归属一致。
        try {
            Context pmCtx = context.createPackageContext("com.vivo.systemuiplugin", 0);
            if (pmCtx != null) pm = (PowerManager) pmCtx.getSystemService(Context.POWER_SERVICE);
        } catch (Throwable ignored) {
        }
        if (pm == null) {
            try {
                pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            } catch (Throwable ignored) {
            }
        }
        powerManager = pm;
        setClickable(false);
        setFocusable(false);
        setLongClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        CoverBackground.setHost(this);
        AodRefresh.setMusicClassLoader(context.getClassLoader());
    }

    @Override public boolean onTouchEvent(android.view.MotionEvent event) {
        return false;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        visible = isShown();
        updateKeepAwake();
        updateLoop();
        if (visible) step();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        updateKeepAwake();
        handler.removeCallbacks(slowTick);
        slowScheduled = false;
        if (frameScheduled) {
            choreographer.removeFrameCallback(frameCb);
            frameScheduled = false;
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateVisibility();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateVisibility();
    }

    private void updateVisibility() {
        boolean v = attached && isShown();
        if (v == visible) return;
        visible = v;
        updateKeepAwake();
        updateLoop();
        if (v) step();
    }

    /**
     * 全屏音乐锁屏显示期间保持屏幕常亮，避免自动息屏进入 AOD：
     * 1) 申请 SCREEN_BRIGHT_WAKE_LOCK（仅对覆盖层子视图 setKeepScreenOn 不能可靠作用到
     *    宿主锁屏窗口，无法阻止系统超时息屏，所以必须用进程级 WakeLock）；
     * 2) 每约 1s 调用一次 PowerManager.userActivity 重置系统用户活动计时，兼容 OEM 按用户活动判定的锁屏超时；
     * 3) 仅在全屏锁屏可见、模块启用、未进入 AOD 且屏幕处于交互态时生效；进入全屏 AOD、退出全屏、
     *    关闭模块或屏幕熄灭时立刻释放，保证手动按电源键进入的全屏 AOD 不会被常亮挡住。
     */
    private void updateKeepAwake() {
        boolean want = false;
        try {
            boolean interactive = powerManager != null && powerManager.isInteractive();
            want = attached && isShown() && XConfig.enabled && (XConfig.blurBg || XConfig.showLyric)
                    && !CoverBackground.isAod() && interactive;
        } catch (Throwable ignored) {
            want = false;
        }
        if (want) {
            acquireKeepAwake();
            pulseUserActivity();
        } else {
            releaseKeepAwake();
        }
        if (want != keepingAwake) {
            keepingAwake = want;
            try {
                setKeepScreenOn(want);
            } catch (Throwable ignored) {
            }
        }
    }

    private void acquireKeepAwake() {
        if (powerManager == null) return;
        try {
            if (keepAwakeLock == null) {
                PowerManager.WakeLock wl = powerManager.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "MusicLockLyric:FullScreenOn");
                if (wl != null) {
                    wl.setReferenceCounted(false);
                    keepAwakeLock = wl;
                }
            }
            PowerManager.WakeLock wl = keepAwakeLock;
            if (wl != null && !wl.isHeld()) {
                // 10 分钟安全超时：若异常情况下未走到释放分支，超时后由系统自动回收；后续 tick 会按需续期
                wl.acquire(10 * 60 * 1000L);
                if (!wakeLogOnce) {
                    wakeLogOnce = true;
                    MllLog.i(TAG, "full-screen keep-awake lock acquired");
                }
            }
        } catch (Throwable t) {
            if (!wakeLogOnce) {
                wakeLogOnce = true;
                MllLog.w(TAG, "keep-awake lock acquire failed", t);
            }
        }
    }

    private void releaseKeepAwake() {
        PowerManager.WakeLock wl = keepAwakeLock;
        if (wl == null) return;
        try {
            if (wl.isHeld()) {
                wl.release();
                MllLog.i(TAG, "full-screen keep-awake lock released");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 重置系统用户活动计时（需要 DEVICE_POWER，插件进程与 SystemUI 共享 UID 已具备）；限频约 1s 一次。 */
    private void pulseUserActivity() {
        if (powerManager == null) return;
        long now = SystemClock.uptimeMillis();
        if (lastUserActivityMs != 0L && now - lastUserActivityMs < 900L) return;
        lastUserActivityMs = now;
        try {
            Method m = userActivityMethod;
            if (m == null && !userActivityResolved) {
                userActivityResolved = true;
                try {
                    m = PowerManager.class.getMethod("userActivity", long.class, boolean.class);
                    m.setAccessible(true);
                    userActivityMethod = m;
                } catch (Throwable t) {
                    MllLog.w(TAG, "PowerManager.userActivity unavailable", t);
                }
            }
            if (m != null) m.invoke(powerManager, now, false);
        } catch (Throwable ignored) {
        }
    }

    /** CoverBackground 收到原生 AOD 状态回调后调用：切入/退出 AOD 时立即切换刷新循环并释放/恢复常亮。 */
    void onAodChanged() {
        updateKeepAwake();
        if (!attached || !visible) return;
        boolean aod = CoverBackground.isAod();
        if (aod) {
            // 进入全屏 AOD：停掉 60fps 的 Choreographer 帧回调，改走 250ms 低频 tick + 原生全屏 AOD 刷新
            if (frameScheduled) {
                choreographer.removeFrameCallback(frameCb);
                frameScheduled = false;
            }
            if (!slowScheduled) {
                slowScheduled = true;
                handler.postDelayed(slowTick, 0L);
            }
        } else {
            // 退出 AOD：恢复亮屏刷新循环（播放中立即恢复 60fps，暂停则低频轮询）
            if (playing) ensureFrame();
            else scheduleSlow();
        }
    }

    private void updateLoop() {
        if (!attached || !visible) {
            handler.removeCallbacks(slowTick);
            slowScheduled = false;
            if (frameScheduled) {
                choreographer.removeFrameCallback(frameCb);
                frameScheduled = false;
            }
            return;
        }
        if (playing) ensureFrame();
        else scheduleSlow();
    }

    private void ensureFrame() {
        if (!attached || !visible || frameScheduled) return;
        handler.removeCallbacks(slowTick);
        slowScheduled = false;
        frameScheduled = true;
        choreographer.postFrameCallback(frameCb);
    }

    private void scheduleSlow() {
        if (!attached || !visible || slowScheduled) return;
        slowScheduled = true;
        handler.postDelayed(slowTick, CoverBackground.isAod() ? AOD_TICK_MS : SLOW_TICK_MS);
    }

    // ------------------------------------------------------------------ 状态机

    private void step() {
        if (!attached || !visible) return;
        XConfig.tick();
        if (!isShown()) {
            visible = false;
            updateKeepAwake();
            updateLoop();
            return;
        }
        updateKeepAwake();
        // 背景配置（总开关 / 模糊背景开关 / 强度 / 压暗）变化时立即重绘，即使歌词已关闭
        String bgSig = (XConfig.enabled ? "1" : "0") + "|" + (XConfig.blurBg ? "1" : "0") + "|"
                + XConfig.bgStrength + "|" + XConfig.bgDim;
        if (!bgSig.equals(lastBgSig)) {
            lastBgSig = bgSig;
            invalidate();
        }
        boolean aodMode = CoverBackground.isAod();
        boolean live = XConfig.enabled && XConfig.showLyric;
        if (!live) {
            if (hasContent) {
                hasContent = false;
                currentDoc = null;
                lastRendererDoc = null;
                renderer.reset();
                hintText = null;
                trackKey = "";
                playing = false;
                lastSig = "";
                invalidate();
            }
            scheduleSlow();
            return;
        }
        LockState.Snap snap = LockState.read();
        if (snap == null) {
            if (hasContent) {
                hasContent = false;
                currentDoc = null;
                lastRendererDoc = null;
                renderer.reset();
                hintText = null;
                invalidate();
                lastSig = "";
            }
            playing = false;
            scheduleSlow();
            return;
        }
        String title = snap.title == null ? "" : snap.title.trim();
        String artist = snap.artist == null ? "" : snap.artist.trim();
        if (title.isEmpty() && artist.isEmpty()) {
            if (hasContent) {
                hasContent = false;
                currentDoc = null;
                lastRendererDoc = null;
                renderer.reset();
                hintText = null;
                playing = false;
                trackKey = "";
                invalidate();
                lastSig = "";
            }
            scheduleSlow();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        String key = title + "\u0001" + artist + "\u0001" + snap.musicId;
        boolean newTrack = !key.equals(trackKey);
        if (newTrack) {
            trackKey = key;
            lastRendererDoc = null;
            renderer.reset();
            anchorPosMs = Math.max(0L, LockState.pollPosition(snap.mgr));
            anchorAtMs = now;
            lastPollMs = now;
            playing = snap.playing;
            long dur = LockState.pollDuration(snap.mgr);
            String builtin = snap.builtinLrc == null ? "" : snap.builtinLrc;
            lastBuiltin = builtin;
            lastOnline = XConfig.online;
            LyricRepository.request(key, title, artist, dur, builtin, XConfig.online);
        } else {
            if (snap.playing != playing) {
                long cur = currentPosition(now);
                anchorPosMs = Math.max(0L, cur);
                anchorAtMs = now;
                lastPollMs = now;
                playing = snap.playing;
                if (playing) {
                    // 暂停恢复播放时立刻对齐一次真实进度
                    long p = LockState.pollPosition(snap.mgr);
                    if (p >= 0) {
                        anchorPosMs = p;
                        anchorAtMs = now;
                    }
                }
            }
            if (snap.playing) {
                if (now - lastPollMs >= PLAYING_POLL_MS) {
                    long p = LockState.pollPosition(snap.mgr);
                    lastPollMs = now;
                    if (p >= 0) {
                        anchorPosMs = p;
                        anchorAtMs = now;
                    }
                }
            } else if (now - lastPollMs >= PAUSED_POLL_MS) {
                // 暂停时降低频率同步进度（拖动进度条）
                long p = LockState.pollPosition(snap.mgr);
                lastPollMs = now;
                if (p >= 0 && Math.abs(p - anchorPosMs) > 40L) {
                    anchorPosMs = p;
                    anchorAtMs = now;
                }
            }
            String builtin = snap.builtinLrc == null ? "" : snap.builtinLrc;
            if (!builtin.equals(lastBuiltin) || XConfig.online != lastOnline) {
                lastBuiltin = builtin;
                lastOnline = XConfig.online;
                long dur = LockState.pollDuration(snap.mgr);
                LyricRepository.request(key, title, artist, dur, builtin, XConfig.online);
            }
        }

        LyricDoc doc = LyricRepository.peek(key);
        currentDoc = doc;
        if (doc != lastRendererDoc) {
            lastRendererDoc = doc;
            renderer.reset();
        }
        boolean loading = LyricRepository.isLoading(key);
        boolean empty = doc == null || doc.isEmpty();
        String hint = empty ? (loading || doc == null ? "正在加载歌词…" : "暂无歌词") : null;
        hintText = hint;
        hasContent = true;
        drawPosMs = playing ? currentPosition(now) : anchorPosMs;

        // 亮屏播放：每帧 invalidate 驱动 60fps 逐字动画；
        // 全屏 AOD：DOZE_SUSPEND 下只 invalidate 不会被合成，必须同时通过原生全屏 AOD 刷新链路唤醒一次合成。
        String sig = key + "|" + System.identityHashCode(doc) + "|" + hint + "|"
                + XConfig.wordByWord + "|" + XConfig.center + "|" + XConfig.lyricBlur + "|" + XConfig.bounceMode + "|" + XConfig.offsetMs + "|" + XConfig.topPct + "|" + XConfig.sizeSp + "|" + XConfig.accentColor + "|" + XConfig.glow
                + "|" + XConfig.bgStrength + "|" + XConfig.bgDim + "|" + XConfig.blurBg + "|" + playing
                + "|" + (playing && !aodMode ? 0L : drawPosMs);
        boolean changed = !sig.equals(lastSig);
        // 关键：播放中每帧播放位置都在变化，必须每帧 invalidate 才会触发重绘，否则画面会停在进入全屏时的第一帧；
        // AOD 下 step() 由 250ms tick 驱动，每个 tick 位置都会变化，invalidate 后立刻请求一次原生全屏 AOD 刷新。
        boolean anim = renderer.isAnimating();
        boolean redraw = changed || (playing && !aodMode) || anim;
        if (redraw) {
            lastSig = sig;
            invalidate();
            if (aodMode) AodRefresh.request();
        }
        if ((playing || anim) && !aodMode) {
            ensureFrame();
        } else {
            // 暂停/AOD 时保持低频轮询，以便换歌 / 歌词加载完成 / 配置变更及时刷新
            scheduleSlow();
        }
    }

    private long currentPosition(long now) {
        if (!playing) return anchorPosMs;
        long p = anchorPosMs + (now - anchorAtMs);
        return p < 0 ? 0 : p;
    }

    private LyricRenderer.Style buildStyle() {
        LyricRenderer.Style s = new LyricRenderer.Style();
        s.wordByWord = XConfig.wordByWord;
        s.center = "vinyl".equals(XConfig.layoutStyle) ? true : XConfig.center;
        s.lyricBlur = XConfig.lyricBlur;
        s.bounceMode = XConfig.bounceMode;
        s.offsetMs = XConfig.offsetMs;
        s.glow = XConfig.glow;
        s.accentColor = XConfig.accentColor;
        s.specialEffect = XConfig.specialEffect;
        s.effectStrength = XConfig.effectStrength;
        s.animStrength = XConfig.animStrength;
        s.layoutStyle = XConfig.layoutStyle;
        s.topPct = "vinyl".equals(XConfig.layoutStyle) ? 48 : XConfig.topPct;
        s.sizeSp = XConfig.sizeSp;
        return s;
    }

    /** 2.1.1 AI 翻译副行：当前行下方显示 TranslateRepository 返回的译文。 */
    private void drawTranslation(Canvas canvas, LyricDoc doc, long pos, LyricRenderer.Style style, int w, int h, float density, float sp) {
        if (!TranslateApi.configured() || doc == null || doc.lines.isEmpty()) return;
        int idx = doc.activeIndex(pos + style.offsetMs);
        if (idx < 0) idx = renderer.focusIndex;
        if (idx < 0 || idx >= doc.lines.size()) return;
        String tr = TranslateRepository.translationFor(doc.lines.get(idx).text);
        if (tr == null || tr.trim().isEmpty()) return;
        float size = Math.max(14f * density, style.sizeSp * sp * 0.62f);
        translatePaint.setTextSize(size);
        translatePaint.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        translatePaint.setTextAlign(Paint.Align.LEFT);
        translatePaint.setShader(null);
        translatePaint.setColor(style.accentColor | 0xFF000000);
        translatePaint.setAlpha(214);
        translatePaint.setShadowLayer(style.glow ? 8f * density : 0f, 0f, 2f * density, 0x66000000);
        float y = renderer.focusBottomY + size * 0.55f;
        float maxY = h * ("vinyl".equals(style.layoutStyle) ? 0.662f : 0.66f);
        if (y > maxY) y = maxY;
        float x = (style.center || "vinyl".equals(style.layoutStyle)) ? (w - translatePaint.measureText(tr)) * 0.5f : 34f * density;
        canvas.drawText(tr, x, y, translatePaint);
        translatePaint.clearShadowLayer();
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        float sp = getResources().getDisplayMetrics().scaledDensity;
        boolean vinyl = "vinyl".equals(XConfig.layoutStyle);
        // 先整屏绘制背景：经典=模糊封面；Vinyl=专辑纯色背景 + 黑胶唱片/唱臂
        if (vinyl) {
            CoverBackground.drawVinylSolid(canvas, w, h, XConfig.vinylDimBg);
            float rot = (android.os.SystemClock.uptimeMillis() / 18f) % 360f;
            VinylArt.draw(canvas, w, h, CoverBackground.cover(), rot, density);
        } else if (CoverBackground.shouldReplace()) {
            CoverBackground.draw(canvas, w, h, density);
        }
        // 退出 AOD 后即使当前走的是低频 tick，也在首次绘制时立刻恢复 60fps 歌词动画
        if (playing && attached && visible && !CoverBackground.isAod()) ensureFrame();
        // 总开关关闭、不显示歌词或尚无状态时不绘制歌词；全屏 AOD 下保持绘制，不退回原生音乐锁屏
        if (!XConfig.enabled || !XConfig.showLyric || !hasContent) return;
        LyricRenderer.Style style = buildStyle();
        // 歌词区域柔和暗角，保证白字在明亮封面上也清晰
        CoverBackground.drawLyricBackdrop(canvas, w, h, style.topPct, density);
        LyricDoc doc = currentDoc;
        if (doc == null || doc.isEmpty()) {
            if (hintText != null) renderer.drawHint(canvas, hintText, style, w, h, density, sp);
            return;
        }
        if (doc != null && playing && !CoverBackground.isAod()) {
            int ai = doc.activeIndex(drawPosMs + XConfig.offsetMs);
            if (ai >= 0 && ai != lastHapticLine) {
                lastHapticLine = ai;
                HapticPlayer.play(getContext(), XConfig.effectStrength);
            }
        }
        renderer.draw(canvas, doc, drawPosMs, style, w, h, density, sp);
        // 暂停/空拍时换行弹簧或逐字淡入仍需连续帧：只要 renderer 在动画就继续请求下一帧
        if (attached && visible && !CoverBackground.isAod() && renderer.isAnimating()) ensureFrame();
    }
}