package com.vos.iosbar;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 原子岛歌词：从系统媒体会话取歌名 / 歌手 / 播放位置，
 * 拉网易云歌词（LRC），把岛内那行副标题换成当前一句歌词。
 */
final class IslandLyrics {
    private static final String TAG = "VosLyric";
    static volatile boolean on = Conf.flag("island_lyric_on", true);

    /** 缓存主 LRC + 翻译 LRC + 来源；k = 歌名|歌手。 */
    private static final ConcurrentHashMap<String, LyricDoc> LRC_CACHE = new ConcurrentHashMap<>();
    private static final class LyricDoc {
        final String lrc;
        final String trans;
        final String source;

        LyricDoc(String lrc, String trans, String source) {
            this.lrc = lrc;
            this.trans = trans;
            this.source = source;
        }
    }
    /** 与 texts 一一对应的翻译行（"" = 该句没有翻译）。 */
    private static String[] transTexts = new String[0];
    private static long[] endTimes = new long[0];
    private static long[] singEnds = new long[0];
    static volatile String rawTrans = "";
    private static volatile String key = "";
    private static long[] times = new long[0];
    private static String[] texts = new String[0];
    /** 逐字时间轴：每句每个词的开始时间 / 该词结束时的字数（没有就空） */
    private static long gapNext = -1;
    private static int lineIdx = -1;
    private static long lastTick, lastRequest;
    private static long anchorPos = -1, anchorAt;
    /** 上一轮是否在播：暂停 → 恢复时用来重置锚点时间。 */
    private static boolean wasPlaying = true;

    private static volatile String bTitle = "", bArtist = "";
    /** 桥带来的 mediaId / 包名；没有就为空，换歌判定退回标题。 */
    private static volatile String bId = "", bPkg = "";
    private static volatile String bAlbum = "";
    private static volatile long bDuration;
    private static volatile long bQueueId = -1L;
    private static volatile boolean bPlaying;
    private static volatile long bPos;
    private static volatile long bPosAt;
    private static volatile long bAt;
    private static volatile String bLrc = "", bLrcTitle = "";
    static volatile android.graphics.Bitmap bArt;
    private static long fetchAfter;
    private static boolean rx;
    /** 换歌时刻（elapsedRealtime）：PortHooks 在这之后 1.5 秒内清空歌词行。 */
    static volatile long trackChangedAt;
    /** mediaId 优先的换歌判定：上一次认定的 mediaId、待确认的标题、它开始稳定的时间。 */
    private static String lastId = "";
    private static String taPending = "";
    private static long taPendingAt;
    /** 上一次认定的曲目字段，用于 TrackIdentity 补齐合并与 queueId / 重播判定。 */
    private static String lastTitle = "", lastArtist = "", lastAlbum = "", lastPkg = "";
    private static long lastDuration;
    private static long lastQueueId = -1L;
    /** 上一次显示位置（换歌时给旧尾隔离用）与重播回退判定用。 */
    private static long lastKnownPos = -1L;
    private static volatile String exhaustedKey = "";
    private static final PlaybackClock clock = new PlaybackClock();
    private static final MediaSessionPick sessionPick = new MediaSessionPick();
    private static PortLrc cachedLrc;
    private static String cachedLrcRaw = "", cachedLrcTrans = "";
    /** 当前歌词的全部行（去空白），用来识别"标题其实是歌词行"。 */
    private static java.util.HashSet<String> lineSet = new java.util.HashSet<>();

    private static void listen(android.content.Context ctx) {
        if (rx || ctx == null) return;
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(LyricBridge.ACTION);
            ctx.registerReceiver(new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c, android.content.Intent i) {
                    bTitle = i.getStringExtra("title");
                    bArtist = i.getStringExtra("artist");
                    String mid = i.getStringExtra("mediaId");
                    String mpkg = i.getStringExtra("pkg");
                    bId = mid == null ? "" : mid;
                    bPkg = mpkg == null ? "" : mpkg;
                    String malb = i.getStringExtra("album");
                    bAlbum = malb == null ? "" : malb;
                    bDuration = i.getLongExtra("duration", 0L);
                    bQueueId = i.getLongExtra("queueId", -1L);
                    bPlaying = i.getBooleanExtra("playing", false);
                    bPos = i.getLongExtra("pos", 0);
                    bPosAt = i.getLongExtra("at", android.os.SystemClock.elapsedRealtime());
                    bAt = android.os.SystemClock.elapsedRealtime();
                    try {
                        String ln = i.getStringExtra("line");
                        if (ln != null) bLine = ln;
                        String nx = i.getStringExtra("next");
                        if (nx != null) bNext = nx;
                    } catch (Throwable ignored) {
                    }
                    try {
                        Object o = i.getParcelableExtra("art");
                        if (o instanceof android.graphics.Bitmap) bArt = (android.graphics.Bitmap) o;
                    } catch (Throwable ignored) {
                    }
                    String lrc = i.getStringExtra("lrc");
                    if (lrc != null && !lrc.isEmpty()) {
                        bLrc = lrc;
                        bLrcTitle = bTitle == null ? "" : bTitle;
                    }
                    // 暂停时也保留 bPos（播放器报的冻结位置）：以前置 -1，引擎会落到
                    // lyric_meta 兜底并继续按墙上时钟外推，暂停后歌词还在走。
                }
            }, f, 2);
            rx = true;
            IslandGlass.note("lyric receiver ready");
        } catch (Throwable t) {
            IslandGlass.note("lyric receiver failed: " + t);
        }
    }

    private static java.lang.ref.WeakReference<android.widget.TextView> subRef =
            new java.lang.ref.WeakReference<>(null);
    private static CharSequence subOriginal;
    private static float subSize = -1f;
    private static int subGravity = -1;
    private static boolean applied;

    private IslandLyrics() {}

    private static java.lang.ref.WeakReference<Object> animRef = new java.lang.ref.WeakReference<>(null);
    private static boolean timer;

    private static void startTimer() {
        if (timer) return;
        timer = true;
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vos-lyric-tick");
            t.setDaemon(true);
            return t;
        }).scheduleWithFixedDelay(() -> {
            Object a = animRef.get();
            if (a == null) return;
            Object c = IslandGlass.readField(a, "mContainer");
            if (!(c instanceof android.view.View)) return;
            android.view.View v = (android.view.View) c;
            v.post(() -> {
                lastTick = 0;
                tick(a);
            });
        }, 0, 300, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /** 容器挂上来时调用：立刻接管，不等岛重绘。 */
    static void onContainer(android.view.View container) {
        try {
            Object anim = IslandGlass.readField(container, "mContainerAnimator");
            if (anim == null) return;
            animRef = new java.lang.ref.WeakReference<>(anim);
            startTimer();
            if (container instanceof ViewGroup) IslandGlass.dumpTree((ViewGroup) container);
            IslandGlass.note("lyric container attached");
        } catch (Throwable t) {
            IslandGlass.note("lyric container hook failed: " + t);
        }
    }

    private static long lastDbg;
    private static long lastPortDbg;
    private static long lastScan;
    static volatile String lineText = "";
    static volatile String rawLrc = "";
    static volatile String titleText = "", artistText = "", nextText = "";
    static volatile String bLine = "", bNext = "";
    /** 当前句 / 下一句的翻译（双语歌词；空 = 没有翻译）。 */
    static volatile String lineTrans = "", nextTrans = "";
    static volatile float ratioText = -1f;

    static String currentLine() {
        return lineText;
    }

    static void tick(Object anim) {
        animRef = new java.lang.ref.WeakReference<>(anim);
        startTimer();
        try {
            long now = SystemClock.uptimeMillis();
            if (now - lastTick < 400) return;
            lastTick = now;
            Object c = IslandGlass.readField(anim, "mContainer");
            if (!(c instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) c;
            if (SystemClock.uptimeMillis() - lastScan > 1000) {
                lastScan = SystemClock.uptimeMillis();
                PortHooks.scanAndInject(root);
            }
            IslandGlass.dumpTree(root);
            listen(root.getContext());
            if (!on) {
                restore();
                return;
            }

            String title = "";
            String artist = "";
            String id = "";
            String pkg = "";
            long durMs = 0L;
            String album = "";
            long queueId = -1L;
            boolean isPlaying = true;
            long basePos = 0L;
            boolean fresh = bAt > 0 && android.os.SystemClock.elapsedRealtime() - bAt < 3000;
            if (fresh && bTitle != null && !bTitle.isEmpty() && bPos >= 0) {
                title = bTitle;
                artist = bArtist == null ? "" : bArtist;
                id = bId == null ? "" : bId;
                pkg = bPkg == null ? "" : bPkg;
                durMs = bDuration;
                album = bAlbum == null ? "" : bAlbum;
                queueId = bQueueId;
                isPlaying = bPlaying;
                // 广播是 250ms 一次，按到达时间补上间隔，歌词才不会慢半拍；暂停时位置是冻结的，不补
                long lag = android.os.SystemClock.elapsedRealtime() - bPosAt;
                basePos = bPos + (bPlaying ? Math.max(0, Math.min(600, lag)) : 0);
            }
            MediaController direct = title.isEmpty() ? playing() : null;
            if (direct != null) {
                MediaMetadata m2 = direct.getMetadata();
                if (m2 != null && m2.getString(MediaMetadata.METADATA_KEY_TITLE) != null) {
                    title = str(m2.getString(MediaMetadata.METADATA_KEY_TITLE));
                    artist = str(m2.getString(MediaMetadata.METADATA_KEY_ARTIST));
                    if (artist.isEmpty()) {
                        artist = str(m2.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
                    }
                    id = str(m2.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
                    pkg = str(direct.getPackageName());
                    durMs = m2.getLong(MediaMetadata.METADATA_KEY_DURATION);
                    album = str(m2.getString(MediaMetadata.METADATA_KEY_ALBUM));
                    basePos = position(direct);
                    PlaybackState ds = direct.getPlaybackState();
                    isPlaying = ds != null && ds.getState() == PlaybackState.STATE_PLAYING;
                    queueId = ds == null ? -1L : ds.getActiveQueueItemId();
                }
            }
            String bridge = Conf.get(LyricBridge.KEY, "");
            if (title.isEmpty() && !bridge.isEmpty()) {
                String[] f = bridge.split("\u0001");
                if (f.length >= 3) {
                    // 新格式在旧 6 段后追加 duration / album / queueId，旧格式仍按 f.length 判断兼容
                    if (f.length >= 7) {
                        try {
                            durMs = Long.parseLong(f[6].trim());
                        } catch (Throwable ignored) {
                        }
                    }
                    if (f.length >= 8) album = f[7].trim();
                    if (f.length >= 9) {
                        try {
                            queueId = Long.parseLong(f[8].trim());
                        } catch (Throwable ignored) {
                        }
                    }
                    title = f[0].trim();
                    artist = f[1].trim();
                    try {
                        basePos = Long.parseLong(f[2].trim());
                    } catch (Throwable ignored) {
                    }
                    // 旧格式只有三段：按在播处理（维持原来的外推行为）
                    if (f.length >= 4) isPlaying = "1".equals(f[3].trim());
                    if (f.length >= 5) id = f[4].trim();
                    if (f.length >= 6) pkg = f[5].trim();
                }
            }
            long nowL = SystemClock.uptimeMillis();
            if (nowL - lastDbg > 3000) {
                lastDbg = nowL;
                IslandGlass.always("tick bridgeFresh=" + (bAt > 0 && nowL - bAt < 3000)
                        + " bTitle=" + bTitle + " title=" + title
                        + " line=" + (lineText.length() > 10 ? lineText.substring(0, 10) : lineText)
                        + " key=" + key);
            }
            if (title.isEmpty()) {
                MediaController mc = playing();
                if (mc == null) {
                    state("没有可用的媒体会话");
                    restore();
                    return;
                }
                MediaMetadata md = mc.getMetadata();
                if (md == null || md.getString(MediaMetadata.METADATA_KEY_TITLE) == null) {
                    state("播放器没有提供歌名");
                    restore();
                    return;
                }
                title = str(md.getString(MediaMetadata.METADATA_KEY_TITLE));
                artist = str(md.getString(MediaMetadata.METADATA_KEY_ARTIST));
                if (artist.isEmpty()) artist = str(md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
                id = str(md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
                pkg = str(mc.getPackageName());
                durMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                album = str(md.getString(MediaMetadata.METADATA_KEY_ALBUM));
                basePos = position(mc);
                PlaybackState ms = mc.getPlaybackState();
                isPlaying = ms != null && ms.getState() == PlaybackState.STATE_PLAYING;
                queueId = ms == null ? -1L : ms.getActiveQueueItemId();
            }
            if (title.isEmpty()) {
                restore();
                return;
            }
            // 匹配用原始标题（保留 (Live) / (Remaster) 等版本信息），显示 / 缓存仍用去括号后的标题
            String rawMatchTitle = title;
            title = title.replaceAll("\\s*[\\(（\\[【].*?[\\)）\\]】]", "").trim();
            // 有些播放器把「歌手 - 歌名」整段塞进标题
            int dash = title.indexOf(" - ");
            if (dash > 0) {
                if (artist.isEmpty()) artist = title.substring(0, dash).trim();
                title = title.substring(dash + 3).trim();
            }
            String matchTitle = rawMatchTitle;
            int rdash = matchTitle.indexOf(" - ");
            if (rdash > 0) matchTitle = matchTitle.substring(rdash + 3).trim();
            if (matchTitle.isEmpty()) matchTitle = title;

            String k = title + "|" + artist;
            // 换歌判定：mediaId 变了才重置；没有 mediaId 的播放器退回标题（否则会漏真换歌）；
            // 同一 mediaId 下标题被改写（歌名 ↔ 歌词行）不算换歌，除非新标题不是歌词行且稳定 3 秒。
            // 另按 TrackIdentity 合并同一首播放器分次补齐的歌手/专辑/时长；queueId 变化或
            // 播放位置回退到开头且正在播放（重播）也算新歌。
            String idKey = id.isEmpty() ? "" : pkg + "/" + id;
            boolean queueChanged = queueId >= 0L && lastQueueId >= 0L && queueId != lastQueueId;
            boolean restarted = isPlaying && lastKnownPos > 1000L && basePos >= 0L
                    && basePos < 1000L && lastKnownPos - basePos > 1000L
                    && !clock.inHandover(android.os.SystemClock.elapsedRealtime());
            boolean continues = TrackIdentity.continues(lastPkg, lastTitle, lastArtist, lastAlbum, lastDuration,
                    pkg, title, artist, album, durMs);
            boolean changed;
            if (!idKey.isEmpty()) {
                changed = !idKey.equals(lastId) || queueChanged || restarted;
                if (!changed && !k.equals(key)) {
                    if (!continues) {
                        if (!k.equals(taPending)) {
                            taPending = k;
                            taPendingAt = now;
                        }
                        changed = !isLyricText(title) && now - taPendingAt >= 3000L;
                    }
                }
            } else {
                changed = queueChanged || restarted || (!k.equals(key) && !continues);
            }
            if (changed) {
                boolean sameKey = k.equals(key);
                lastId = idKey;
                taPending = "";
                key = k;
                times = new long[0];
                texts = new String[0];
                transTexts = new String[0];
                endTimes = new long[0];
                singEnds = new long[0];
                lineIdx = -1;
                lineSet = new java.util.HashSet<>();
                // 切歌瞬间先清空：旧句和旧文档都要清。rawLrc 不清的话，PortHooks.tick 会用
                // SuperLyricSource.cachedLrc() 把旧歌词恢复回 PortNowPlaying.lrc。
                clock.adoptTrack(android.os.SystemClock.elapsedRealtime(), lastKnownPos);
                lastKnownPos = -1L;
                LyricEpoch.invalidate();
                trackChangedAt = android.os.SystemClock.elapsedRealtime();
                lineText = "";
                nextText = "";
                lineTrans = "";
                nextTrans = "";
                rawLrc = "";
                rawTrans = "";
                cachedLrc = null;
                cachedLrcRaw = "";
                cachedLrcTrans = "";
                exhaustedKey = "";
                PortNowPlaying.lrc = null;
                // 标题 / 歌手同步换成新歌的：取词期间右栏会退到歌手 / 歌名，不能还挂着上一首
                PortNowPlaying.title = bTitle != null && !bTitle.isEmpty() ? bTitle : title;
                PortNowPlaying.artist = bArtist != null && !bArtist.isEmpty() ? bArtist : artist;
                // 同一首（重播 / 队列切到同一录音）缓存里有词就直接用，不用再等 1.2s 和再发请求
                LyricDoc cachedSame = sameKey ? LRC_CACHE.get(cacheKeyOf(k, matchTitle)) : null;
                // 播放器自己带的时间轴最准，先用它；没有才去外面找
                String mediaLrc = (bLrc.isEmpty() || !title.equals(bLrcTitle)) ? "" : bLrc;
                String src = Conf.get("island_lyric_source", "auto");
                if (cachedSame != null && applyDoc(cachedSame, k)) {
                    fetchAfter = 0;
                    IslandGlass.note("lyric from cache (same track)");
                } else if (!mediaLrc.isEmpty() && !"local".equals(src)) {
                    parseLyric(mediaLrc);
                    fetchAfter = 0;
                    IslandGlass.note("lyric from media session");
                } else {
                    fetchAfter = now + 1200;
                }
            }
            // 记录曲目字段供下一轮 TrackIdentity / queueId / 重播判定使用（continues 时不清歌词）
            lastTitle = title;
            lastArtist = artist;
            lastAlbum = album;
            lastPkg = pkg;
            lastDuration = durMs;
            lastQueueId = queueId;
            if (texts.length == 0 && fetchAfter > 0 && now >= fetchAfter) {
                fetchAfter = 0;
                lastRequest = now;
                fetchAsync(root.getContext(), key, title, artist, matchTitle, durMs, album);
            }
            if (texts.length == 0) {
                hideCapsuleView();
                state(key + "：正在取歌词 / 没有歌词");
                return;
            }

            // 桥广播的进度最多晚 1 秒：能直接问到就每秒都用真实的播放位置
            MediaController live = direct != null ? direct : playing();
            if (live != null) {
                PlaybackState st = null;
                try {
                    st = live.getPlaybackState();
                } catch (Throwable ignored) {
                }
                if (st != null) {
                    int s = st.getState();
                    isPlaying = s == PlaybackState.STATE_PLAYING;
                    if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_PAUSED) {
                        long p2 = position(live);
                        if (p2 > 0 || s == PlaybackState.STATE_PAUSED) basePos = p2;
                    }
                }
            }
            if (basePos >= 0 && basePos != anchorPos) {
                anchorPos = basePos;
                anchorAt = android.os.SystemClock.uptimeMillis();
            }
            if (isPlaying && !wasPlaying) {
                // 刚恢复播放：从当前锚点重新起算，别把暂停的时长算进去
                anchorAt = android.os.SystemClock.uptimeMillis();
            }
            wasPlaying = isPlaying;
            long pos = Conf.number("island_lyric_offset", 0, -3000, 3000);
            long rawPos = -1L;
            if (anchorPos >= 0) {
                rawPos = anchorPos;
                // 只有在播才按本地时钟外推；暂停 / 停止时位置冻结，歌词不再往前走
                if (isPlaying && anchorAt > 0) {
                    rawPos += android.os.SystemClock.uptimeMillis() - anchorAt;
                }
                // 换歌后 1.2s 内隔离上一首的旧尾位置；位置钳制到 duration
                rawPos = clock.isolate(android.os.SystemClock.elapsedRealtime(), rawPos);
                rawPos = PlaybackClock.clamp(rawPos, durMs > 0L ? durMs : bDuration);
                lastKnownPos = rawPos;
                pos += rawPos;
            }
            int sizeCfg2 = Conf.number("island_lyric_size", 1, 0, 2);
            float sc = sizeCfg2 == 0 ? 0.85f : sizeCfg2 == 2 ? 1.18f : 1f;
            int idx = indexAt(pos);
            if (idx < 0) {
                lineIdx = -1;
                lineText = "";
                gapNext = -1;
                syncTransForDisplay(-1);
                for (long t : times) {
                    if (t > pos) {
                        gapNext = t;
                        break;
                    }
                }
                // 前奏期间也同步一次播放状态，PortHooks 读到的位置才和这里一致
                PortNowPlaying.feed(pos, isPlaying, 1f);
                hideCapsuleView();
                return;
            }
            String prevLine = idx > 0 ? texts[idx - 1] : "";
            lineText = texts[idx];
            nextText = idx + 1 < texts.length ? texts[idx + 1] : "";
            try {
                String t2 = bTitle != null && !bTitle.isEmpty() ? bTitle : title;
                String a2 = bArtist != null && !bArtist.isEmpty() ? bArtist : artist;
                PortNowPlaying.title = t2;
                PortNowPlaying.artist = a2;
                PortNowPlaying.feed(pos, isPlaying, 1f);
                String raw = rawLrc;
                String rawT = rawTrans;
                PortLrc pl = null;
                if (raw != null && !raw.isEmpty()) {
                    if (cachedLrc != null && raw.equals(cachedLrcRaw) && rawT.equals(cachedLrcTrans)) {
                        pl = cachedLrc;
                    } else {
                        pl = PortLrc.parse(raw, rawT);
                        cachedLrc = pl;
                        cachedLrcRaw = raw;
                        cachedLrcTrans = rawT;
                    }
                    if (pl != null) PortNowPlaying.setLrc(pl);
                }
                if (SystemClock.uptimeMillis() - lastPortDbg > 2000) {
                    lastPortDbg = SystemClock.uptimeMillis();
                    IslandGlass.always("port feed title=" + t2 + " artist=" + a2
                            + " lrcLines=" + (pl == null ? -1 : pl.lines.length)
                            + " pos=" + pos + " idx=" + idx);
                }
            } catch (Throwable ignored) {
            }
            titleText = title;
            artistText = artist;
            syncTransForDisplay(idx);
            long start = times[idx];
            long endT = idx + 1 < times.length ? times[idx + 1] : start + 5000;
            hideCapsuleView();
            if (idx != lineIdx) {
                lineIdx = idx;
                state("已显示：" + texts[idx]);
            }
        } catch (Throwable t) {
            IslandGlass.note("lyric tick failed: " + t);
        }
    }

    private static MediaController playing() {
        try {
            Context ctx = IslandGlass.pluginContext();
            if (ctx == null) {
                try {
                    Object o = Class.forName("android.app.ActivityThread")
                            .getMethod("currentApplication").invoke(null);
                    if (o instanceof Context) ctx = (Context) o;
                } catch (Throwable ignored) {
                }
            }
            if (ctx == null) return null;
            MediaSessionManager msm = (MediaSessionManager)
                    ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<MediaController> list = msm.getActiveSessions(null);
            return sessionPick.pick(list);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long position(MediaController mc) {
        PlaybackState s = mc.getPlaybackState();
        if (s == null) return 0;
        long p = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING) {
            float speed = s.getPlaybackSpeed();
            if (speed <= 0f) speed = 1f;
            p += Math.round((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * speed);
        }
        return Math.max(0, p);
    }

    /** 有逐字时间轴就按字算进度，没有就返回 -1 交给按句比例估算。 */

    private static int indexAt(long pos) {
        int lo = 0, hi = times.length - 1, best = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            if (times[mid] <= pos) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /** 照浮屿的做法：波形让位，歌词落在挖孔右侧，胶囊按设置往右撑宽。 */
    private static android.widget.TextView capsuleView;
    private static android.widget.TextView prevView;
    private static String capsuleSig = "";
    /** 只有真的在显示歌词时，岛才允许加宽；普通岛保持原样。 */
    private static volatile boolean live = false;

    static boolean liveCapsule() {
        return live;
    }

    private static void hideCapsuleView() {
        if (Conf.flag("island_native_lyric", false)) return;
        capsuleSig = "";
        android.widget.TextView[] all = {capsuleView, prevView};
        for (android.widget.TextView v : all) {
            if (v != null && v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
        }
        live = false;
        restoreWaves();
        restoreSystemContent();
        if (layer != null) layer.invalidate();
    }

    /** 波形（IslandMusicWaveView）跟着歌词抢位置，先藏掉。 */
    private static final java.util.ArrayList<View> wavesHidden = new java.util.ArrayList<>();

    /** 不再显示歌词时，把之前藏起来的波形还回去。 */
    static void restoreWaves() {
        for (View v : new java.util.ArrayList<>(wavesHidden)) {
            try {
                if (v != null) v.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
        wavesHidden.clear();
    }

    private static void hideWave(ViewGroup root) {
        if (!Conf.flag("island_hide_wave", true)) return;
        java.util.ArrayDeque<View> q = new java.util.ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 500) {
            View v = q.poll();
            String n = v.getClass().getName();
            if (n.endsWith("IslandMusicWaveView") || n.endsWith("MusicWaveView")) {
                if (v.getVisibility() == View.VISIBLE) {
                    v.setVisibility(View.INVISIBLE);
                    wavesHidden.add(v);
                }
                continue;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    if (c != capsuleView && c != prevView) q.add(c);
                }
            }
        }
    }

    /** 挖孔右边缘（换算到胶囊坐标系）。 */
    private static Integer cutoutRight(View v, android.graphics.RectF cap) {
        try {
            android.view.WindowInsets wi = v.getRootWindowInsets();
            if (wi == null) return null;
            android.view.DisplayCutout dc = wi.getDisplayCutout();
            if (dc == null || dc.getBoundingRects().isEmpty()) return null;
            android.graphics.Rect c0 = dc.getBoundingRects().get(0);
            int screenW = v.getResources().getDisplayMetrics().widthPixels;
            int dx = Math.round(screenW / 2f - cap.centerX());
            if (Math.abs(dx) > 2 && Math.abs(dx) < screenW / 2) return c0.right + dx;
            return c0.right;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void ensureViews(ViewGroup root) {
        if (capsuleView != null && capsuleView.getParent() == root) return;
        android.content.Context cx = root.getContext();
        prevView = new android.widget.TextView(cx);
        capsuleView = new android.widget.TextView(cx);
        android.widget.TextView[] all = {prevView, capsuleView};
        for (android.widget.TextView t : all) {
            t.setSingleLine(true);
            t.setIncludeFontPadding(false);
            t.setTextColor(0xFF000000);
            t.setGravity(android.view.Gravity.CENTER_VERTICAL);
            t.setVisibility(View.GONE);
            root.addView(t, new android.widget.FrameLayout.LayoutParams(1, 1));
        }
        capsuleSig = "";
        IslandGlass.note("lyric capsule views added");
    }

    private static void setBox(android.widget.TextView t, int x, int y, int w, int h,
                               int grav, float size) {
        ViewGroup.LayoutParams p = t.getLayoutParams();
        if (!(p instanceof ViewGroup.MarginLayoutParams)) {
            p = new android.widget.FrameLayout.LayoutParams(w, h);
        }
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) p;
        mp.width = w;
        mp.height = h;
        mp.leftMargin = x;
        mp.topMargin = y;
        t.setLayoutParams(mp);
        t.setPadding(0, 0, Math.round(h * 0.10f), 0);
        t.setGravity(grav | android.view.Gravity.CENTER_VERTICAL);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Math.max(16f, size));
        t.setVisibility(View.VISIBLE);
        t.bringToFront();
        t.invalidate();
    }

    /** 一行放不下就缩字号，别截断也别跑马灯（逐字高亮时跑马灯会跳）。 */
    private static float fit(android.widget.TextView t, CharSequence s, int w, float max, float min) {
        android.text.TextPaint p = t.getPaint();
        float size = max;
        String plain = s == null ? "" : s.toString();
        while (size > min) {
            p.setTextSize(size);
            if (p.measureText(plain) <= w) break;
            size -= 1f;
        }
        return Math.max(min, size);
    }

    private static Layer layer;

    /** 放歌时接管：把系统胶囊里的内容藏起来，停歌就原样还回去。 */
    private static final java.util.ArrayList<View> sysHidden = new java.util.ArrayList<>();

    private static void hideSystemContentOnce(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View ch = root.getChildAt(i);
            if (ch == null || ch == layer) continue;
            String cn = ch.getClass().getName();
            if (!cn.endsWith("CapsuleContentView")) continue;
            if (ch.getAlpha() > 0f) {
                ch.setAlpha(0f);
                sysHidden.add(ch);
            }
        }
    }

    static void restoreSystemContent() {
        for (View v : new java.util.ArrayList<>(sysHidden)) {
            try {
                if (v != null) v.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
        sysHidden.clear();
    }

    private static void ensureLayer(ViewGroup root) {
        if (layer != null && layer.getParent() == root) return;
        layer = new Layer(root.getContext(), root);
        layer.setClickable(false);
        layer.setFocusable(false);
        root.addView(layer, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        IslandGlass.note("lyric layer added");
    }

    /** 照浮屿的做法：胶囊和文字都在 Canvas 上自己画（clipRect 裁切做逐字）。 */
    static int blend(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * f) << 16)
                | ((int) (ag + (bg - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
    }

    private static android.graphics.Bitmap tintSrc;
    private static int tintColor;

    /** 浮屿的「封面取色」：用封面平均色给胶囊调一点色。 */
    static int coverTint(android.graphics.Bitmap art) {
        if (art == null || art.isRecycled()) return 0;
        if (art != tintSrc) {
            try {
                android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(art, 8, 8, true);
                long r = 0, g = 0, b = 0;
                int n = 0;
                for (int y = 0; y < 8; y++) {
                    for (int x = 0; x < 8; x++) {
                        int p = small.getPixel(x, y);
                        int a = android.graphics.Color.alpha(p);
                        if (a < 128) continue;
                        r += android.graphics.Color.red(p);
                        g += android.graphics.Color.green(p);
                        b += android.graphics.Color.blue(p);
                        n++;
                    }
                }
                small.recycle();
                tintColor = n == 0 ? 0 : android.graphics.Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
            } catch (Throwable t) {
                tintColor = 0;
            }
            tintSrc = art;
        }
        return tintColor;
    }

    static final class Layer extends View {
        private final ViewGroup host;
        private final android.graphics.Paint pill =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint txt =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();
        android.graphics.RectF cap;
        private String lastCur = "";
        long curAt;
        int head;
        String prev = "", cur = "";
        float ratio = -1f, scale = 1f;
        boolean two;
        int fg = 0xFF0B0B0C, fgDim = 0x590B0B0C;

        private final android.graphics.Paint glow =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint shimmer =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private int sampled = 0;
        private long sampledAt;
        private boolean sampling;

        Layer(android.content.Context c, ViewGroup host) {
            super(c);
            this.host = host;
            setWillNotDraw(false);
        }

        /** 从系统胶囊上取一点颜色，加宽那段才和原胶囊一个色。 */
        private long lastDiag;
        private boolean lastExpanded;

        private void hideSystemContent() {
            hideSystemContentOnce(host);
            long now = SystemClock.uptimeMillis();
            if (now - lastDiag > 1200) {
                lastDiag = now;
                IslandGlass.always("draw host=" + host.getWidth() + "x" + host.getHeight()
                        + " cap=" + (cap == null ? "null" : cap.toShortString())
                        + " box=" + box.toShortString()
                        + " hidden=" + sysHidden.size()
                        + " head=" + head);
            }
        }

        private long lastHide;

        private void sampleSoon() {
            if (sampling || SystemClock.uptimeMillis() - sampledAt < 900) return;
            sampling = true;
            host.post(() -> {
                try {
                    android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(
                            Math.max(1, host.getWidth() / 4), Math.max(1, host.getHeight() / 4),
                            android.graphics.Bitmap.Config.ARGB_8888);
                    android.graphics.Canvas cv = new android.graphics.Canvas(bm);
                    cv.scale(0.25f, 0.25f);
                    host.draw(cv);
                    android.graphics.RectF r = IslandGlass.capsuleRectOf(host);
                    if (r != null) {
                        int x = Math.round((r.right - r.height() * 0.7f) * 0.25f);
                        int y = Math.round(r.centerY() * 0.25f);
                        x = Math.max(0, Math.min(bm.getWidth() - 1, x));
                        y = Math.max(0, Math.min(bm.getHeight() - 1, y));
                        int r2 = 0, g2 = 0, b2 = 0, a2 = 0, n = 0;
                        for (int k = 0; k < 3; k++) {
                            int yy = Math.max(0, Math.min(bm.getHeight() - 1,
                                    Math.round((r.top + r.height() * (0.32f + 0.18f * k)) * 0.25f)));
                            int px = bm.getPixel(x, yy);
                            if (android.graphics.Color.alpha(px) < 40) continue;
                            a2 += android.graphics.Color.alpha(px);
                            r2 += android.graphics.Color.red(px);
                            g2 += android.graphics.Color.green(px);
                            b2 += android.graphics.Color.blue(px);
                            n++;
                        }
                        if (n > 0) {
                            sampled = android.graphics.Color.argb(a2 / n, r2 / n, g2 / n, b2 / n);
                        }
                    }
                    bm.recycle();
                } catch (Throwable ignored) {
                }
                sampledAt = SystemClock.uptimeMillis();
                sampling = false;
            });
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            if (Conf.flag("island_native_lyric", false)) {
                // 原生原子岛歌词：不接管系统胶囊，恢复系统内容，交给 vivo 原生歌词显示
                restoreSystemContent();
                return;
            }
            if (!live) return;
            android.graphics.RectF r = IslandGlass.capsuleRectOf(host);
            if (r == null || r.height() >= 140f) return;
            if (getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE) return;
            float d = getResources().getDisplayMetrics().density;
            float h = r.height();
            float rad = h / 2f;
            boolean exp = r.height() >= 140f || r.width() > 700f;
            if (exp != lastExpanded) {
                lastExpanded = exp;
                try {
                    android.content.Intent it = new android.content.Intent(LyricBridge.STATE_ACTION);
                    it.putExtra("expanded", exp);
                    it.putExtra("left", r.left);
                    it.putExtra("right", r.right);
                    host.getContext().sendBroadcast(it);
                } catch (Throwable ignored) {
                }
            }
            int hd = IslandGlass.capsuleHeadroom(host, r);
            int reserve = Conf.number("island_right_reserve_dp", 100, 40, 200);
            int screenW = getResources().getDisplayMetrics().widthPixels;
            float maxRight = screenW - reserve * d;
            try {
                double frac = Double.parseDouble(Conf.get("sb_battery_frac", "0"));
                if (frac > 0.5 && frac < 0.97) maxRight = (float) (screenW * frac) - 6f * d;
            } catch (Throwable ignored) {
            }
            float fixedRight = Math.min(Math.max(r.right + hd, r.left + h * 1.5f), maxRight);
            box.set(r.left, r.top, fixedRight, r.bottom);
            boolean own = "1".equals(Conf.get("island_takeover", "0"));
            if (own) {
                // 接管：系统胶囊的内容藏起来，整块胶囊自己画（含封面）
                hideSystemContent();
                pill.setStyle(android.graphics.Paint.Style.FILL);
                int base = Conf.flag("island_glass_on", true) ? 0xFFF3F4F6 : 0xFF141519;
                if (Conf.flag("island_cover_tint", true)) {
                    int tint = coverTint(bArt);
                    if (tint != 0) {
                        boolean lightPill = Conf.flag("island_glass_on", true);
                        base = blend(base, tint, lightPill ? 0.16f : 0.24f);
                    }
                }
                pill.setColor(base);
                c.drawRoundRect(box, rad, rad, pill);
                float side = h - 8f * d;
                android.graphics.RectF artRect = new android.graphics.RectF(
                        r.left + 4f * d, r.top + 4f * d, r.left + 4f * d + side, r.top + 4f * d + side);
                android.graphics.Bitmap art = bArt;
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(artRect, side * 0.28f, side * 0.28f, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                if (art != null && !art.isRecycled()) {
                    c.drawBitmap(art, null, artRect, pill);
                } else {
                    // 播放器没给封面：画一块占位，别让左边空着
                    pill.setColor(0x22000000);
                    c.drawRoundRect(artRect, side * 0.28f, side * 0.28f, pill);
                    pill.setColor(fg);
                    txt.setColor(fg);
                    txt.setTextSize(side * 0.46f);
                    float gx = artRect.centerX() - txt.measureText("♪") / 2f;
                    float gy = artRect.centerY() - (txt.ascent() + txt.descent()) / 2f;
                    c.drawText("♪", gx, gy, txt);
                }
                c.restore();
            }
            if (own) {
                c.drawRect(box.left + rad, box.top, box.right - rad, box.bottom, pill);
            } else if (hd > 0) {
                // 加宽那段自己画：右端圆角，左端接平，颜色取系统胶囊自己的
                sampleSoon();
                int base = sampled != 0 ? (sampled | 0xFF000000) : (Conf.flag("island_glass_on", true)
                        ? 0xFFF2F3F5 : 0xFF141518);
                if (Conf.flag("island_glow_on", true)) {
                    glow.setStyle(android.graphics.Paint.Style.STROKE);
                    int strength = Conf.number("island_glow_strength", 60, 0, 100);
                    glow.setStrokeWidth(Math.max(0.6f, (0.6f + strength / 90f) * d));
                    int ga = Math.round(255f * strength / 100f * 0.42f);
                    glow.setColor((base & 0x00FFFFFF) | (ga << 24));
                    c.drawRoundRect(new android.graphics.RectF(r.left - 2 * d, r.top - 2 * d,
                            box.right + 2 * d, r.bottom + 2 * d), rad + 2 * d, rad + 2 * d, glow);
                }
                pill.setStyle(android.graphics.Paint.Style.FILL);
                pill.setColor(base);
                float sx = Math.max(r.left, r.right - rad * 1.4f);
                android.graphics.RectF ext = new android.graphics.RectF(sx, r.top, box.right, r.bottom);
                c.drawRoundRect(ext, rad, rad, pill);
                c.drawRect(sx, r.top, sx + rad, r.bottom, pill);
                c.drawRect(sx, r.top, ext.right - rad, r.bottom, pill);
                int lum = (((base >> 16) & 255) * 299 + ((base >> 8) & 255) * 587 + (base & 255) * 114) / 1000;
                if (lum > 148) {
                    fg = 0xFF0B0B0C;
                    fgDim = 0x590B0B0C;
                } else {
                    fg = 0xFFFFFFFF;
                    fgDim = 0x66FFFFFF;
                }
                if (Conf.flag("island_shimmer_on", true)) {
                    // 流光：一条高光在加宽段上来回扫
                    long t = android.os.SystemClock.uptimeMillis() % 2400L;
                    float ph = t / 2400f;
                    float bw = Math.max(24f * d, ext.width() * 0.5f);
                    float cx = ext.left - bw + ph * (ext.width() + bw * 2f);
                    shimmer.setShader(new android.graphics.LinearGradient(cx, 0f, cx + bw, 0f,
                            new int[]{0x00FFFFFF, 0x4DFFFFFF, 0x00FFFFFF},
                            new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
                    c.drawRoundRect(ext, rad, rad, shimmer);
                    postInvalidateOnAnimation();
                }
            }
            c.save();
            c.clipRect(r.left + rad * 0.2f, r.top, box.right - rad * 0.2f, r.bottom);

            Integer cam = cutoutRight(host, r);
            int lpad = Conf.number("island_lyric_left_dp", 4, 0, 40);
            int rpad = Conf.number("island_lyric_right_dp", 6, 0, 40);
            float left;
            if (own) {
                boolean hasArt = bArt != null && !bArt.isRecycled();
                left = hasArt ? r.left + h + 8f * d : r.left + 14f * d;
            } else {
                left = (cam == null ? r.left + r.width() * 0.56f : cam + lpad * d);
            }
            float right = box.right - rpad * d;
            if (right < left + 24f * d) right = left + 24f * d;
            float w = right - left;

            int fade = 255;
            if (Conf.flag("island_lyric_fade", true) && curAt > 0) {
                long el = SystemClock.uptimeMillis() - curAt;
                if (el < 240) fade = (int) (255 * el / 240f);
            }
            fade = Math.max(24, Math.min(255, fade));
            int face = Conf.number("island_lyric_face", 0, 0, 2);
            txt.setTypeface(face == 1 ? android.graphics.Typeface.SERIF
                    : face == 2 ? android.graphics.Typeface.MONOSPACE
                    : android.graphics.Typeface.DEFAULT);
            if (Conf.flag("island_lyric_shadow", true)) {
                txt.setShadowLayer(Math.max(1f, 1.1f * d), 0f, Math.max(1f, 0.6f * d),
                        Conf.flag("island_glass_on", true) ? 0x33FFFFFF : 0x40000000);
            } else {
                txt.clearShadowLayer();
            }
            txt.setColor(fgDim);
            txt.setAlpha(fade);
            txt.setTextSize(Math.min(13.5f * d * scale, h * 0.42f));
            if (two) txt.setTextSize(Math.min(12f * d * scale, h * 0.30f));
            txt.setTextSize(fitSize(txt, cur, w, txt.getTextSize(), Math.max(16f, txt.getTextSize() * 0.62f)));
            float cy = r.centerY();
            if (two) cy = r.top + h * 0.70f;
            float baseline = cy - (txt.ascent() + txt.descent()) / 2f;
            try {
                long el2 = SystemClock.uptimeMillis() - curAt;
                if (el2 < 240) baseline += (1f - el2 / 240f) * 5f * d;
            } catch (Throwable ignored) {
            }
            int alignL = Conf.number("island_lyric_align", 0, 0, 2);
            float tx = left;
            if (alignL > 0) {
                float twm = txt.measureText(cur);
                tx = alignL == 1 ? left + (right - left - twm) / 2f : right - twm;
                if (tx < left) tx = left;
            }
            if (two) {
                txt.setColor(fgDim);
                txt.setAlpha(fade);
                txt.setTextSize(Math.min(11f * d * scale, h * 0.26f));
                txt.setTextSize(fitSize(txt, prev, w, txt.getTextSize(), Math.max(14f, txt.getTextSize() * 0.7f)));
                float pb = r.top + h * 0.30f - (txt.ascent() + txt.descent()) / 2f;
                float ptx = tx;
                if (alignL > 0) {
                    float pw = txt.measureText(prev);
                    ptx = alignL == 1 ? left + (right - left - pw) / 2f : right - pw;
                }
                c.drawText(prev, ptx, pb, txt);
                txt.setTextSize(fitSize(txt, cur, w, Math.min(13f * d * scale, h * 0.31f),
                        Math.max(16f, 10f * d * scale)));
                baseline = r.top + h * 0.70f - (txt.ascent() + txt.descent()) / 2f;
            }
            txt.setColor(fgDim);
            txt.setAlpha(fade);
            c.drawText(cur, tx, baseline, txt);
            if (ratio > 0f) {
                float q = Math.min(1f, ratio);
                c.save();
                c.clipRect(tx, r.top, tx + w * q, r.bottom);
                txt.setColor(fg);
                txt.setAlpha(fade);
                c.drawText(cur, tx, baseline, txt);
                c.restore();
            } else if (ratio == 0f) {
                // 刚开始这一句：整句还是暗的
            }
            c.restore();
        }

        private static float fitSize(android.graphics.Paint p, String s, float w, float max, float min) {
            float size = max;
            while (size > min) {
                p.setTextSize(size);
                if (p.measureText(s) <= w) break;
                size -= 1f;
            }
            return Math.max(min, size);
        }
    }

    /**
     * @param prev  上一句（双行时置顶显示）
     * @param cur   当前句
     * @param ratio 逐字进度 0..1，负数为不做逐字
     */
    private static void applyCapsule(ViewGroup root, String prev, String cur, float ratio, float scale) {
        if (true) return; // 歌词改由岛模板里的 Slot 显示，不再在容器上画
        try {
            android.graphics.RectF r = IslandGlass.capsuleRectOf(root);
            boolean small = r != null && r.height() < 140f;
            if (!small) {
                hideCapsuleView();
                return;
            }
            float d = root.getResources().getDisplayMetrics().density;
            int h = Math.round(r.height());
            int startX = Math.round(r.left + r.width() * 0.56f);
            Integer cam = cutoutRight(root, r);
            if (cam != null) startX = cam + Math.round(5 * d);
            int endX = Math.round(r.right) - Math.round(6 * d);
            int head = IslandGlass.capsuleHeadroom(root, r);
            if (head > 0) {
                int max = root.getResources().getDisplayMetrics().widthPixels - Math.round(8 * d);
                endX = Math.min(endX + head, max);
            }
            int w = endX - startX;
            if (w < Math.round(20 * d)) return;

            boolean two = Conf.flag("island_lyric_two", true) && prev != null && !prev.isEmpty();
            int align = Conf.number("island_lyric_align", 0, 0, 2);
            int gH = align == 1 ? android.view.Gravity.CENTER_HORIZONTAL
                    : align == 2 ? android.view.Gravity.RIGHT : android.view.Gravity.LEFT;

            ensureLayer(root);
            hideWave(root);
            live = true;
            boolean glass = Conf.flag("island_glass_on", true);
            Layer L = layer;
            L.cap = r;
            L.head = head;
            L.prev = two ? prev : "";
            String nextCur = cur == null ? "" : cur;
            if (!nextCur.equals(L.lastCur)) {
                L.lastCur = nextCur;
                L.curAt = SystemClock.uptimeMillis();
            }
            L.cur = nextCur;
            L.ratio = ratio;
            L.scale = scale;
            L.two = two;
            L.fg = glass ? 0xFF0B0B0C : 0xFFFFFFFF;
            L.fgDim = glass ? 0x590B0B0C : 0x66FFFFFF;
            L.invalidate();
        } catch (Throwable t) {
            IslandGlass.note("capsule lyric failed: " + t);
        }
    }

    /** 前奏 / 间奏：显示三点动画。 */
    private static void drawDots(ViewGroup root, long pos, float scale) {
        if (Conf.flag("island_lyric_countdown", true) && gapNext > pos && gapNext - pos <= 9000) {
            long left = (gapNext - pos + 999) / 1000;
            applyCapsule(root, "", "间奏 " + left + "s", -1f, scale);
            return;
        }
        String[] pat = {"·  ·  ·", "●  ·  ·", "●  ●  ·", "●  ●  ●"};
        int phase = (int) ((Math.max(0, pos) / 420) % 4);
        applyCapsule(root, "", pat[phase], -1f, scale);
    }

    private static void apply(ViewGroup root, String title, String line) {
        try {
            android.widget.TextView sub = subRef.get();
            if (sub == null) {
                List<android.widget.TextView> all = new ArrayList<>();
                collect(root, all, 0);
                android.widget.TextView titleView = null;
                for (android.widget.TextView t : all) {
                    CharSequence cs = t.getText();
                    if (cs != null && title.contains(cs.toString().trim()) && cs.length() > 1) {
                        titleView = t;
                        break;
                    }
                }
                if (titleView == null) return;
                int ty = top(titleView, root);
                android.widget.TextView best = null;
                for (android.widget.TextView t : all) {
                    if (t == titleView) continue;
                    CharSequence cs = t.getText();
                    if (cs == null || cs.length() == 0) continue;
                    if (cs.toString().matches("^\\d{1,2}:\\d{2}$")) continue;
                    int y = top(t, root);
                    if (y <= ty) continue;
                    if (best == null || y < top(best, root)) best = t;
                }
                if (best == null) return;
                sub = best;
                subRef = new java.lang.ref.WeakReference<>(sub);
                subOriginal = sub.getText();
                subSize = sub.getTextSize();
                subGravity = sub.getGravity();
                IslandGlass.note("lyric target: " + idName(sub) + " size=" + sub.getTextSize());
            }
            int sizeCfg = Conf.number("island_lyric_size", 1, 0, 2);
            float scale = sizeCfg == 0 ? 0.85f : sizeCfg == 2 ? 1.18f : 1f;
            if (subSize > 0) {
                sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, subSize * scale);
            }
            boolean center = Conf.flag("island_lyric_center", false);
            sub.setGravity(center ? android.view.Gravity.CENTER_HORIZONTAL | (subGravity & 0x70)
                    : subGravity);
            if (!line.equals(sub.getText().toString())) {
                sub.setText(line);
                applied = true;
            }
        } catch (Throwable t) {
            IslandGlass.note("lyric apply failed: " + t);
        }
    }

    private static String lastState = "";

    private static long lastStateAt;

    private static void state(String s) {
        long now = android.os.SystemClock.uptimeMillis();
        if (s.equals(lastState) || now - lastStateAt < 5000) return;
        lastState = s;
        lastStateAt = now;
        Conf.put("island_lyric_state", s);
        IslandGlass.note("lyric: " + s);
    }

    private static void restore() {
        if (!applied) return;
        android.widget.TextView sub = subRef.get();
        if (sub != null && subOriginal != null) {
            sub.setText(subOriginal);
            if (subSize > 0) {
                sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, subSize);
            }
            if (subGravity >= 0) sub.setGravity(subGravity);
        }
        applied = false;
    }

    private static int[] loc = new int[2];

    private static int top(View v, ViewGroup root) {
        v.getLocationInWindow(loc);
        return loc[1];
    }

    private static void collect(View v, List<android.widget.TextView> out, int d) {
        if (d > 16) return;
        if (v instanceof android.widget.TextView) out.add((android.widget.TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out, d + 1);
        }
    }

    private static String idName(View v) {
        try {
            return v.getId() == View.NO_ID ? "?" : v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String str(String s) {
        return s == null ? "" : s.trim();
    }

    // ---- 歌词抓取（多源候选匹配 + 并发竞速 + 请求纪元/重试）----

    private static final String UA = "VivoIslandKugouLyric/1.3.3 (Android)";
    private static final String UA_WEB = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    private static final class LookupResult {
        final LyricDoc doc;
        /** 至少有一个源正常返回过（无网络异常）：为 true 时说明确实没匹配到，不必重试。 */
        final boolean anyOk;

        LookupResult(LyricDoc doc, boolean anyOk) {
            this.doc = doc;
            this.anyOk = anyOk;
        }
    }

    private static void fetchAsync(Context ctx, String k, String title, String artist,
                                   String matchTitle, long durationMs, String album) {
        final String cacheKey = cacheKeyOf(k, matchTitle);
        LyricDoc cached = LRC_CACHE.get(cacheKey);
        if (cached != null) {
            if (k.equals(key) && applyDoc(cached, k)) {
                Conf.put("island_lyric_state", "已取到歌词 " + texts.length + " 行");
            }
            return;
        }
        if (cacheKey.equals(exhaustedKey)) return;
        final String src = Conf.get("island_lyric_source", "auto");
        final long epoch = LyricEpoch.begin();
        final LyricMatch.Meta meta = new LyricMatch.Meta(
                matchTitle == null || matchTitle.isEmpty() ? title : matchTitle,
                artist, album, durationMs, bPkg);
        new Thread(() -> {
            LyricDoc doc = null;
            boolean hardFail = false;
            for (int attempt = 0; attempt < 3 && doc == null; attempt++) {
                if (!LyricEpoch.isCurrent(epoch) || !k.equals(key)) return;
                if (attempt > 0) {
                    try {
                        Thread.sleep(attempt == 1 ? 1800L : 4000L);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    if (!LyricEpoch.isCurrent(epoch) || !k.equals(key)) return;
                }
                LookupResult r = null;
                try {
                    r = lookup(src, meta, title, artist, epoch);
                } catch (Throwable t) {
                    IslandGlass.note("lyric lookup failed: " + t);
                }
                if (r != null && r.doc != null) {
                    doc = r.doc;
                    break;
                }
                hardFail = r == null || !r.anyOk;
                // 源都正常应答但确实没有匹配到的歌词 → 没必要再重试
                if (!hardFail) break;
            }
            if (!LyricEpoch.isCurrent(epoch) || !k.equals(key)) return;
            if (doc == null || doc.lrc == null || doc.lrc.trim().isEmpty()) {
                if (LyricEpoch.isCurrent(epoch) && k.equals(key)) {
                    exhaustedKey = cacheKey;
                    Conf.put("island_lyric_state", k + "：没有找到歌词");
                    IslandGlass.note("lyric: empty for " + k + " hardFail=" + hardFail);
                }
                return;
            }
            boolean ok = applyDoc(doc, k, epoch);
            if (!ok) {
                // applyDoc 因换歌/纪元失效被拒绝：旧线程不能写状态，也不能污染缓存
                if (LyricEpoch.isCurrent(epoch) && k.equals(key)) {
                    exhaustedKey = cacheKey;
                    Conf.put("island_lyric_state", k + "：没有找到歌词");
                }
                return;
            }
            LRC_CACHE.put(cacheKey, doc);
            IslandGlass.note("lyric loaded for " + k + " source=" + doc.source + " lines=" + texts.length);
            if (LyricEpoch.isCurrent(epoch) && k.equals(key)) {
                Conf.put("island_lyric_state", "已取到歌词 " + texts.length + " 行");
            }
        }, "vos-lyric").start();
    }

    /** 缓存/失败标记按「去括号歌名|歌手|原始歌名」区分，避免 Live 版误用录音室版的词。 */
    private static String cacheKeyOf(String k, String matchTitle) {
        return k + "|" + (matchTitle == null ? "" : matchTitle);
    }

    private static LookupResult lookup(String src, LyricMatch.Meta meta, String title, String artist, long epoch) {
        if ("local".equals(src)) {
            return new LookupResult(localDoc(title, artist), true);
        }
        if ("qq".equals(src) || "kugou".equals(src) || "netease".equals(src) || "lrclib".equals(src)) {
            String[] order = "qq".equals(src) ? new String[]{"local", "qq", "kugou", "netease"}
                    : "kugou".equals(src) ? new String[]{"local", "kugou", "lrclib", "qq", "netease"}
                    : "lrclib".equals(src) ? new String[]{"local", "lrclib", "qq", "netease", "kugou"}
                    : new String[]{"local", "netease", "kugou", "qq"};
            return lookupSequential(order, meta, title, artist, epoch);
        }
        // auto：本地文件优先；没有就 QQ / 网易 / 酷狗并发，谁先匹配成功用谁，LRCLIB 1.2s 后兜底
        LyricDoc lc = localDoc(title, artist);
        if (lc != null) return new LookupResult(lc, true);
        return race(meta, title, artist, epoch);
    }

    private static LookupResult lookupSequential(String[] order, LyricMatch.Meta meta,
                                                 String title, String artist, long epoch) {
        AtomicBoolean anyOk = new AtomicBoolean(false);
        for (String name : order) {
            if (!LyricEpoch.isCurrent(epoch)) break;
            LyricDoc d = fetchFromSource(name, meta, title, artist, epoch, anyOk);
            if (d != null && d.lrc != null && !d.lrc.trim().isEmpty()) {
                IslandGlass.note("lyric from " + name + " (" + d.source + ")");
                return new LookupResult(d, true);
            }
        }
        return new LookupResult(null, anyOk.get());
    }

    /** 并发取词：3 个源并行，取最先有效的结果；LRCLIB 只在 1.2s 内没人命中时才发起。 */
    private static LookupResult race(final LyricMatch.Meta meta, final String title,
                                     final String artist, final long epoch) {
        final AtomicBoolean anyOk = new AtomicBoolean(false);
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "vos-lyric-src");
            t.setDaemon(true);
            return t;
        });
        ExecutorCompletionService<LyricDoc> ecs = new ExecutorCompletionService<>(pool);
        int remaining = 0;
        for (final String name : new String[]{"qq", "netease", "kugou"}) {
            ecs.submit(() -> fetchFromSource(name, meta, title, artist, epoch, anyOk));
            remaining++;
        }
        boolean lrclibSubmitted = false;
        long lrclibAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200L);
        try {
            while (true) {
                if (!LyricEpoch.isCurrent(epoch)) break;
                if (remaining == 0) {
                    if (!lrclibSubmitted) {
                        ecs.submit(() -> fetchFromSource("lrclib", meta, title, artist, epoch, anyOk));
                        lrclibSubmitted = true;
                        remaining = 1;
                    } else {
                        break;
                    }
                }
                long waitNs;
                if (!lrclibSubmitted) {
                    waitNs = lrclibAt - System.nanoTime();
                    if (waitNs <= 0L) {
                        ecs.submit(() -> fetchFromSource("lrclib", meta, title, artist, epoch, anyOk));
                        lrclibSubmitted = true;
                        remaining++;
                        continue;
                    }
                } else {
                    waitNs = TimeUnit.SECONDS.toNanos(10L);
                }
                Future<LyricDoc> f;
                try {
                    f = ecs.poll(waitNs, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (f == null) continue;
                remaining--;
                LyricDoc d = null;
                try {
                    d = f.get();
                } catch (Throwable ignored) {
                }
                if (d != null && d.lrc != null && !d.lrc.trim().isEmpty()) {
                    IslandGlass.note("lyric race won by " + d.source);
                    return new LookupResult(d, true);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return new LookupResult(null, anyOk.get());
    }

    /**
     * 依次尝试歌名变体（原名 / 去版本括号 / 转简体），每次都用候选评分挑最合适的条目。
     * 网络/接口异常直接跳出，交给外层 1.8s / 4s 退避重试。
     */
    private static LyricDoc fetchFromSource(String name, LyricMatch.Meta meta, String title,
                                            String artist, long epoch, AtomicBoolean anyOk) {
        if ("local".equals(name)) return localDoc(title, artist);
        String cleaned = LyricMatch.cleanSongTitle(meta.title);
        if (cleaned.isEmpty()) cleaned = title;
        String a = meta.artist.isEmpty() ? artist : meta.artist;
        List<String[]> variants = LyricMatch.buildQueryVariants(meta.title, cleaned, a);
        if (variants.isEmpty()) variants.add(new String[]{title, artist});
        int max = Math.min(3, variants.size());
        for (int i = 0; i < max; i++) {
            if (!LyricEpoch.isCurrent(epoch)) return null;
            String[] v = variants.get(i);
            try {
                LyricDoc d = fetchVariant(name, meta, v[0], v[1], epoch);
                if (anyOk != null) anyOk.set(true);
                if (d != null && d.lrc != null && !d.lrc.trim().isEmpty() && validDoc(d)) {
                    return d;
                }
            } catch (Throwable t) {
                IslandGlass.note(name + " failed: " + t);
                break;
            }
        }
        return null;
    }

    private static LyricDoc fetchVariant(String name, LyricMatch.Meta meta, String qTitle,
                                         String qArtist, long epoch) throws Exception {
        if (!LyricEpoch.isCurrent(epoch)) return null;
        if ("qq".equals(name)) return qqDoc(meta, qTitle, qArtist);
        if ("netease".equals(name)) return neteaseDoc(meta, qTitle, qArtist);
        if ("kugou".equals(name)) return kugouDoc(meta, qTitle, qArtist);
        if ("lrclib".equals(name)) return lrclibDoc(meta, qTitle, qArtist);
        return null;
    }

    private static boolean validDoc(LyricDoc d) {
        try {
            PortLrc p = PortLrc.parse(d.lrc, d.trans);
            return p != null && p.lines.length > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static LyricDoc localDoc(String title, String artist) {
        String lrc = local(title, artist);
        if (lrc == null || lrc.isEmpty()) return null;
        return new LyricDoc(lrc, null, "本地歌词");
    }

    // ---- QQ 音乐：client_search_cp 多候选评分；musicu GetPlayLyricInfo(trans=1) 取双语，fcg 兜底 ----

    private static LyricDoc qqDoc(LyricMatch.Meta meta, String qTitle, String qArtist) throws Exception {
        String query = (qTitle + (qArtist.isEmpty() ? "" : " " + qArtist)).trim();
        String search = getRef("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=8&w="
                + URLEncoder.encode(query, "UTF-8") + "&cr=1&g_tk=5381", "https://y.qq.com/");
        JSONArray list = null;
        try {
            JSONObject root = new JSONObject(unwrapJson(search));
            JSONObject data = root.optJSONObject("data");
            JSONObject song = data == null ? null : data.optJSONObject("song");
            list = song == null ? null : song.optJSONArray("list");
        } catch (Throwable t) {
            IslandGlass.note("qq search parse: " + t);
        }
        if (list == null || list.length() == 0) list = searchQqMusicu(query);
        if (list == null || list.length() == 0) return null;

        String bestMid = null;
        int bestScore = Integer.MIN_VALUE;
        int n = Math.min(list.length(), 8);
        for (int i = 0; i < n; i++) {
            JSONObject s = list.optJSONObject(i);
            if (s == null) continue;
            String mid = firstNonEmpty(s.optString("songmid"), s.optString("mid"));
            if (mid.isEmpty()) continue;
            String name = LyricMatch.unescapeHtml(firstNonEmpty(s.optString("songname"), s.optString("name")));
            if (name.isEmpty()) continue;
            long durMs = s.optLong("interval", 0L) * 1000L;
            if (durMs <= 0L && s.has("duration")) {
                try {
                    durMs = s.optLong("duration", 0L) * 1000L;
                } catch (Throwable ignored) {
                }
            }
            String artistNames = qqSingers(s);
            JSONObject alb = s.optJSONObject("album");
            String album = firstNonEmpty(s.optString("albumname"), alb == null ? "" : alb.optString("name"));
            if (!LyricMatch.acceptsVersion(meta, name, artistNames, durMs)) continue;
            int score = LyricMatch.scoreCandidate(qTitle, qArtist, meta.durationMs, name, artistNames,
                    durMs, Math.max(0, (8 - i) * 2), meta.album, album);
            if (score > bestScore) {
                bestScore = score;
                bestMid = mid;
            }
        }
        if (bestMid == null || bestScore < 10) return null;

        String lrc = null;
        String trans = null;
        // 1) musicu 接口带官方翻译（trans=1）
        try {
            JSONObject comm = new JSONObject();
            comm.put("ct", "19");
            comm.put("cv", "1859");
            comm.put("uin", "0");
            JSONObject param = new JSONObject();
            param.put("songMID", bestMid);
            param.put("trans", 1);
            param.put("roma", 0);
            param.put("qrc", 0);
            JSONObject req = new JSONObject();
            req.put("module", "music.musichallSong.PlayLyricInfo");
            req.put("method", "GetPlayLyricInfo");
            req.put("param", param);
            JSONObject payload = new JSONObject();
            payload.put("comm", comm);
            payload.put("req", req);
            String body = postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", payload.toString(),
                    "https://y.qq.com/");
            JSONObject root = new JSONObject(body);
            JSONObject reqObj = root.optJSONObject("req");
            JSONObject data = reqObj == null ? null : reqObj.optJSONObject("data");
            if (data != null) {
                lrc = decodeQqField(data.optString("lyric"));
                trans = decodeQqField(data.optString("trans"));
            }
        } catch (Throwable t) {
            IslandGlass.note("qq musicu failed: " + t);
        }
        // 2) 旧 fcg 接口兜底（musicu 失败或无歌词时保持旧链路可用）
        if (lrc == null || lrc.trim().isEmpty()) {
            String det = getRef("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + bestMid
                    + "&g_tk=5381&format=json&inCharset=utf8&outCharset=utf-8&nobase64=0"
                    + "&loginUin=0&hostUin=0&platform=yqq.json&needNewCode=0", "https://y.qq.com/");
            JSONObject dj = new JSONObject(unwrapJson(det));
            lrc = decodeQqField(dj.optString("lyric"));
            if (trans == null || trans.trim().isEmpty()) trans = decodeQqField(dj.optString("trans"));
        }
        if (lrc == null || lrc.trim().isEmpty()) return null;
        boolean hasTrans = trans != null && !trans.trim().isEmpty();
        return new LyricDoc(lrc, hasTrans ? trans : null, hasTrans ? "QQ官方双语词库" : "QQ音乐");
    }

    /** QQ 搜索兜底：musicu DoSearchForQQMusicDesktop。 */
    private static JSONArray searchQqMusicu(String query) {
        try {
            JSONObject comm = new JSONObject();
            comm.put("ct", "19");
            comm.put("cv", "1859");
            comm.put("uin", "0");
            JSONObject param = new JSONObject();
            param.put("grp", 1);
            param.put("num_per_page", 8);
            param.put("page_num", 1);
            param.put("query", query);
            param.put("search_type", 0);
            JSONObject req = new JSONObject();
            req.put("method", "DoSearchForQQMusicDesktop");
            req.put("module", "music.search.SearchCgiService");
            req.put("param", param);
            JSONObject payload = new JSONObject();
            payload.put("comm", comm);
            payload.put("req", req);
            String body = postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", payload.toString(),
                    "https://y.qq.com/");
            JSONObject root = new JSONObject(body);
            JSONObject r = root.optJSONObject("req");
            JSONObject data = r == null ? null : r.optJSONObject("data");
            JSONObject bodyObj = data == null ? null : data.optJSONObject("body");
            JSONObject song = bodyObj == null ? null : bodyObj.optJSONObject("song");
            return song == null ? null : song.optJSONArray("list");
        } catch (Throwable t) {
            IslandGlass.note("qq musicu search failed: " + t);
            return null;
        }
    }

    private static String qqSingers(JSONObject s) {
        JSONArray arr = s.optJSONArray("singer");
        StringBuilder sb = new StringBuilder();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String n = LyricMatch.unescapeHtml(o.optString("name", ""));
                if (n.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(n);
            }
        }
        if (sb.length() == 0) {
            String single = s.optString("singer", "");
            if (!single.isEmpty()) sb.append(single);
        }
        return sb.toString();
    }

    private static String decodeQqField(String b64) {
        if (b64 == null) return null;
        String v = b64.trim();
        if (v.isEmpty()) return null;
        if (v.startsWith("[") || v.startsWith("{")) return LyricMatch.unescapeHtml(v);
        try {
            byte[] raw = android.util.Base64.decode(v, android.util.Base64.DEFAULT);
            return LyricMatch.unescapeHtml(new String(raw, "UTF-8"));
        } catch (Throwable t) {
            return null;
        }
    }

    // ---- 网易云：search 多候选评分；歌词接口直接解析 tlyric 作为翻译 ----

    private static LyricDoc neteaseDoc(LyricMatch.Meta meta, String qTitle, String qArtist) throws Exception {
        String keywords = (qTitle + (qArtist.isEmpty() ? "" : " " + qArtist)).trim();
        String search = get("https://music.163.com/api/search/get/web?s="
                + URLEncoder.encode(keywords, "UTF-8") + "&type=1&limit=8&offset=0");
        JSONObject root = new JSONObject(search);
        int code = root.optInt("code", 200);
        if (code == 405 || code == 429) throw new java.io.IOException("netease rate limited " + code);
        JSONObject result = root.optJSONObject("result");
        JSONArray songs = result == null ? null : result.optJSONArray("songs");
        if (songs == null || songs.length() == 0) return null;

        long bestId = -1L;
        int bestScore = Integer.MIN_VALUE;
        int n = Math.min(songs.length(), 8);
        for (int i = 0; i < n; i++) {
            JSONObject song = songs.optJSONObject(i);
            if (song == null) continue;
            long id = song.optLong("id", -1L);
            if (id <= 0L) continue;
            String sName = LyricMatch.unescapeHtml(song.optString("name", ""));
            if (sName.isEmpty()) continue;
            long sDur = song.optLong("duration", 0L);
            StringBuilder artists = new StringBuilder();
            JSONArray arr = song.optJSONArray("artists");
            if (arr != null) {
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject a = arr.optJSONObject(j);
                    if (a == null) continue;
                    String an = a.optString("name", "");
                    if (an.isEmpty()) continue;
                    if (artists.length() > 0) artists.append(' ');
                    artists.append(an);
                }
            }
            String artistNames = artists.toString();
            if (!LyricMatch.acceptsVersion(meta, sName, artistNames, sDur)) continue;
            JSONObject alb = song.optJSONObject("album");
            String albumName = alb == null ? "" : alb.optString("name", "");
            int score = LyricMatch.scoreCandidate(qTitle, qArtist, meta.durationMs, sName, artistNames,
                    sDur, Math.max(0, (8 - i) * 2), meta.album, albumName);
            if (score > bestScore) {
                bestScore = score;
                bestId = id;
            }
        }
        if (bestId <= 0L || bestScore < 10) return null;

        String detail = get("https://music.163.com/api/song/lyric?id=" + bestId + "&lv=1&kv=-1&tv=-1");
        JSONObject dj = new JSONObject(detail);
        int code2 = dj.optInt("code", 200);
        if (code2 == 405 || code2 == 429) throw new java.io.IOException("netease rate limited " + code2);
        String lrc = lyricField(dj, "lrc");
        String tlyric = lyricField(dj, "tlyric");
        if (lrc.trim().isEmpty()) return null;
        boolean hasTrans = !tlyric.trim().isEmpty();
        return new LyricDoc(lrc, hasTrans ? tlyric : null, hasTrans ? "网易云官方双语词库" : "网易云音乐");
    }

    private static String lyricField(JSONObject root, String key) {
        JSONObject o = root.optJSONObject(key);
        String s = o == null ? "" : o.optString("lyric", "");
        return s == null ? "" : s;
    }

    // ---- 酷狗：search 多候选评分；download 优先 KRC（逐字 + 翻译）再退回 lrc ----

    private static LyricDoc kugouDoc(LyricMatch.Meta meta, String qTitle, String qArtist) throws Exception {
        String keyword = (qTitle + (qArtist.isEmpty() ? "" : " " + qArtist)).trim();
        String url = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword="
                + URLEncoder.encode(keyword, "UTF-8");
        if (meta.durationMs > 0L) url += "&duration=" + meta.durationMs;
        String search = getRef(url, "https://www.kugou.com/", UA);
        JSONArray candidates = null;
        try {
            candidates = new JSONObject(search).optJSONArray("candidates");
        } catch (Throwable t) {
            IslandGlass.note("kugou search parse: " + t);
            throw new java.io.IOException("kugou search bad response");
        }
        String[] pick = pickBestKugou(candidates, qTitle, qArtist, meta);
        if (pick == null) {
            // 关键词搜索没有可信候选时，用歌曲搜索拿 hash 再按 hash 找一次词库
            pick = pickBestKugou(kugouCandidatesByHash(meta, qTitle, qArtist), qTitle, qArtist, meta);
        }
        if (pick == null) return null;

        String id = pick[0];
        String accessKey = pick[1];
        // 先取 KRC：带 <start,dur> 逐字和 [language:] 翻译
        try {
            String dl = getRef("https://lyrics.kugou.com/download?ver=1&client=pc&id=" + id
                    + "&accesskey=" + accessKey + "&fmt=krc&charset=utf8",
                    "https://www.kugou.com/", UA);
            String content = new JSONObject(dl).optString("content", "");
            if (!content.isEmpty()) {
                KrcCodec.Doc krc = KrcCodec.decodeBase64(content);
                if (krc != null && krc.lrc != null && !krc.lrc.trim().isEmpty()) {
                    boolean hasTrans = krc.trans != null && !krc.trans.trim().isEmpty();
                    return new LyricDoc(krc.lrc, hasTrans ? krc.trans : null,
                            hasTrans ? "酷狗官方双语词库" : "酷狗音乐");
                }
            }
        } catch (Throwable t) {
            IslandGlass.note("kugou krc failed: " + t);
        }
        // KRC 不可用时退回普通 LRC
        String dl = getRef("https://lyrics.kugou.com/download?ver=1&client=pc&id=" + id
                + "&accesskey=" + accessKey + "&fmt=lrc&charset=utf8",
                "https://www.kugou.com/", UA);
        String content = new JSONObject(dl).optString("content", "");
        if (content.isEmpty()) return null;
        String lrc = new String(android.util.Base64.decode(content, android.util.Base64.DEFAULT), "UTF-8");
        return lrc.trim().isEmpty() ? null : new LyricDoc(lrc, null, "酷狗音乐");
    }

    private static String[] pickBestKugou(JSONArray candidates, String qTitle, String qArtist,
                                          LyricMatch.Meta meta) {
        if (candidates == null || candidates.length() == 0) return null;
        String bestId = null;
        String bestKey = null;
        int bestScore = Integer.MIN_VALUE;
        int n = Math.min(candidates.length(), 10);
        for (int i = 0; i < n; i++) {
            JSONObject cand = candidates.optJSONObject(i);
            if (cand == null) continue;
            String id = cand.optString("id", "");
            String accessKey = cand.optString("accesskey", "");
            if (id.isEmpty() || accessKey.isEmpty()) continue;
            String song = LyricMatch.unescapeHtml(cand.optString("song", ""));
            String singer = LyricMatch.unescapeHtml(cand.optString("singer", ""));
            long dur = cand.optLong("duration", 0L);
            int kgScore = cand.optInt("score", 0);
            if (!LyricMatch.acceptsVersion(meta, song, singer, dur)) continue;
            int score = LyricMatch.scoreCandidate(qTitle, qArtist, meta.durationMs, song, singer, dur,
                    Math.min(25, kgScore / 4), meta.album, "");
            if (score > bestScore) {
                bestScore = score;
                bestId = id;
                bestKey = accessKey;
            }
        }
        if (bestId == null || bestScore < 20) return null;
        return new String[]{bestId, bestKey};
    }

    /** 酷狗 hash 兜底：songsearch.kugou.com 拿文件 hash → lyrics.kugou.com/search?hash=。 */
    private static JSONArray kugouCandidatesByHash(LyricMatch.Meta meta, String qTitle, String qArtist) {
        try {
            String keyword = (qTitle + (qArtist.isEmpty() ? "" : " " + qArtist)).trim();
            String body = getRef("https://songsearch.kugou.com/song_search_v2?keyword="
                    + URLEncoder.encode(keyword, "UTF-8") + "&page=1&pagesize=8&platform=WebFilter",
                    "https://www.kugou.com/", UA);
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            JSONArray lists = data == null ? null : data.optJSONArray("lists");
            if (lists == null || lists.length() == 0) return null;
            String bestHash = null;
            long bestDurMs = 0L;
            int bestScore = Integer.MIN_VALUE;
            int n = Math.min(lists.length(), 8);
            for (int i = 0; i < n; i++) {
                JSONObject it = lists.optJSONObject(i);
                if (it == null) continue;
                String hash = firstNonEmpty(it.optString("FileHash", ""), it.optString("HQFileHash", ""));
                if (hash.isEmpty()) continue;
                String sName = LyricMatch.unescapeHtml(it.optString("SongName", ""));
                String sArtist = LyricMatch.unescapeHtml(it.optString("SingerName", ""));
                long sDurMs = it.optLong("Duration", 0L) * 1000L;
                if (meta.durationMs > 0L && sDurMs > 0L
                        && Math.abs(sDurMs - meta.durationMs) > LyricMatch.MAX_DURATION_DIFF_MS) continue;
                int score = LyricMatch.scoreCandidate(qTitle, qArtist, meta.durationMs, sName, sArtist,
                        sDurMs, Math.max(0, (8 - i) * 2), meta.album, "");
                if (score > bestScore) {
                    bestScore = score;
                    bestHash = hash;
                    bestDurMs = sDurMs;
                }
            }
            if (bestHash == null || bestScore < 10) return null;
            StringBuilder u = new StringBuilder("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=")
                    .append(URLEncoder.encode(bestHash, "UTF-8"));
            if (bestDurMs > 0L) u.append("&duration=").append(bestDurMs);
            String res = getRef(u.toString(), "https://www.kugou.com/", UA);
            return new JSONObject(res).optJSONArray("candidates");
        } catch (Throwable t) {
            IslandGlass.note("kugou hash fallback failed: " + t);
            return null;
        }
    }

    // ---- LRCLIB：/api/get 精确匹配（带歌手/专辑/时长）→ /api/search 候选评分兜底 ----

    private static LyricDoc lrclibDoc(LyricMatch.Meta meta, String qTitle, String qArtist) throws Exception {
        String baseTitle = qTitle.isEmpty() ? meta.title : qTitle;
        try {
            StringBuilder u = new StringBuilder("https://lrclib.net/api/get?track_name=")
                    .append(URLEncoder.encode(baseTitle, "UTF-8"));
            if (!qArtist.isEmpty()) {
                u.append("&artist_name=").append(URLEncoder.encode(qArtist, "UTF-8"));
            }
            if (!meta.album.isEmpty()) {
                String album = qTitle.equals(ChineseScript.toSimplified(qTitle))
                        ? ChineseScript.toSimplified(meta.album) : meta.album;
                u.append("&album_name=").append(URLEncoder.encode(album, "UTF-8"));
            }
            if (meta.durationMs > 0L) u.append("&duration=").append(meta.durationMs / 1000L);
            String body = getRef(u.toString(), "https://lrclib.net/", UA_WEB);
            JSONObject obj = new JSONObject(body);
            String synced = obj.optString("syncedLyrics", "");
            long dur = (long) (obj.optDouble("duration", 0.0) * 1000.0);
            if (!synced.trim().isEmpty()
                    && LyricMatch.acceptsVersion(meta, obj.optString("trackName", ""),
                    obj.optString("artistName", ""), dur)) {
                return new LyricDoc(synced, null, "LRCLIB");
            }
        } catch (Throwable t) {
            // 404 / 无精确匹配：继续走搜索
        }
        StringBuilder su = new StringBuilder("https://lrclib.net/api/search?track_name=")
                .append(URLEncoder.encode(baseTitle, "UTF-8"));
        if (!qArtist.isEmpty()) su.append("&artist_name=").append(URLEncoder.encode(qArtist, "UTF-8"));
        String sb = getRef(su.toString(), "https://lrclib.net/", UA_WEB);
        JSONArray arr = new JSONArray(sb);
        String bestSynced = null;
        int bestScore = Integer.MIN_VALUE;
        int n = Math.min(arr.length(), 15);
        for (int i = 0; i < n; i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            String synced = it.optString("syncedLyrics", "");
            if (synced.trim().isEmpty()) continue;
            long dur = (long) (it.optDouble("duration", 0.0) * 1000.0);
            String candArtist = it.optString("artistName", "");
            if (!LyricMatch.acceptsVersion(meta, it.optString("trackName", ""), candArtist, dur)) continue;
            int score = LyricMatch.scoreCandidate(qTitle, qArtist, meta.durationMs,
                    it.optString("trackName", ""), candArtist, dur, synced.contains("<") ? 12 : 0,
                    meta.album, it.optString("albumName", ""));
            if (score > bestScore) {
                bestScore = score;
                bestSynced = synced;
            }
        }
        if (bestSynced != null && bestScore >= 10) return new LyricDoc(bestSynced, null, "LRCLIB");
        return null;
    }

    private static String firstNonEmpty(String a, String b) {
        if (a != null && !a.trim().isEmpty()) return a.trim();
        return b == null ? "" : b.trim();
    }

    private static String unwrapJson(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.startsWith("{")) return t;
        int first = t.indexOf('{');
        int last = t.lastIndexOf('}');
        return first >= 0 && last > first ? t.substring(first, last + 1) : t;
    }

    private static final String[] LRC_DIRS = {
            "/sdcard/Music", "/sdcard/Download", "/sdcard/Download/DSH-Go",
            "/sdcard/netease/cloudmusic/Music", "/sdcard/qqmusic/song",
    };

    /** 本地歌词：同目录下「歌名.lrc」或包含歌名的 .lrc。 */
    private static String local(String title, String artist) {
        String want = title.toLowerCase();
        for (String dir : LRC_DIRS) {
            java.io.File d = new java.io.File(dir);
            java.io.File[] fs = d.listFiles();
            if (fs == null) continue;
            for (java.io.File f : fs) {
                String n = f.getName().toLowerCase();
                if (!n.endsWith(".lrc") || !n.contains(want)) continue;
                try {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    byte[] b = new byte[8192];
                    int k;
                    while ((k = in.read(b)) > 0) bo.write(b, 0, k);
                    in.close();
                    IslandGlass.note("lyric local file: " + f.getName());
                    return bo.toString("UTF-8");
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static String cut(String s) {
        if (s == null) return "null";
        String t = s.replace("\n", " ").trim();
        return t.length() > 140 ? t.substring(0, 140) : t;
    }

    private static String pickStr(String json, String key) {
        int i = json.indexOf(key);
        if (i < 0) return null;
        int s = i + key.length();
        int e = json.indexOf('"', s);
        return e > s ? json.substring(s, e) : null;
    }

    /** 直播器给的歌词可能是 LRC、也可能带 AMLL 逐字 JSON。 */
    private static synchronized void parseLyric(String raw) {
        String s = raw.trim();
        if (s.startsWith("{") || s.startsWith("[")) {
            if (parseAmll(s)) return;
        }
        parse(s);
    }

    /** AMLL / LyricInfo 逐字格式：{"lines":[{"startTime":..,"words":[{"word":..,"startTime":..}]}]} */
    private static synchronized boolean parseAmll(String json) {
        try {
            ArrayList<Long> ts = new ArrayList<>();
            ArrayList<String> tx = new ArrayList<>();
            ArrayList<long[]> ws = new ArrayList<>();
            ArrayList<int[]> cs = new ArrayList<>();
            int i = json.indexOf("\"words\"");
            while (i >= 0) {
                int lb = json.indexOf('[', i);
                if (lb < 0) break;
                int rb = lb + 1;
                int depth = 1;
                while (rb < json.length() && depth > 0) {
                    char ch = json.charAt(rb);
                    if (ch == '[') depth++;
                    else if (ch == ']') depth--;
                    rb++;
                }
                if (depth != 0) break;
                long lineStart = 0;
                int back = json.lastIndexOf("\"startTime\":", i);
                if (back > 0) {
                    int c = json.indexOf(':', back);
                    lineStart = num(json, c + 1);
                }
                String arr = json.substring(lb + 1, Math.max(lb + 1, rb - 1));
                ArrayList<Long> wst = new ArrayList<>();
                ArrayList<Integer> wcm = new ArrayList<>();
                StringBuilder line = new StringBuilder();
                int p = 0;
                while (true) {
                    int wi = arr.indexOf("\"word\":", p);
                    if (wi < 0) break;
                    int vs = arr.indexOf('"', arr.indexOf(':', wi) + 1);
                    if (vs < 0) break;
                    int ve = vs + 1;
                    StringBuilder tok = new StringBuilder();
                    while (ve < arr.length()) {
                        char ch = arr.charAt(ve);
                        if (ch == '\\' && ve + 1 < arr.length()) {
                            tok.append(arr.charAt(ve + 1));
                            ve += 2;
                            continue;
                        }
                        if (ch == '"') break;
                        tok.append(ch);
                        ve++;
                    }
                    int sti = arr.indexOf("\"startTime\":", ve);
                    long wstv = sti < 0 ? lineStart : num(arr, arr.indexOf(':', sti) + 1);
                    line.append(tok);
                    wst.add(wstv);
                    wcm.add(line.length());
                    p = Math.max(ve, sti + 1);
                }
                String text = line.toString().trim();
                if (!text.isEmpty()) {
                    ts.add(lineStart);
                    tx.add(text);
                    long[] a = new long[wst.size()];
                    int[] b = new int[wcm.size()];
                    for (int k = 0; k < a.length; k++) {
                        a[k] = wst.get(k);
                        b[k] = Math.min(text.length(), wcm.get(k));
                    }
                    ws.add(a);
                    cs.add(b);
                }
                i = json.indexOf("\"words\"", Math.max(rb, i + 1));
            }
            if (ts.size() < 2) return false;
            times = new long[ts.size()];
            for (int k = 0; k < times.length; k++) times[k] = ts.get(k);
            texts = tx.toArray(new String[0]);
            transTexts = new String[0];
            endTimes = new long[times.length];
            singEnds = new long[times.length];
            for (int k = 0; k < times.length; k++) {
                long next = k + 1 < times.length ? times[k + 1] : times[k] + 5000L;
                endTimes[k] = Math.max(next, times[k] + 400L);
                singEnds[k] = Math.max(times[k] + 300L,
                        Math.min(endTimes[k], times[k] + LyricMatch.estimateVocalDurationMs(texts[k])));
            }
            rawTrans = "";
            lineIdx = -1;
            rebuildLineSet();
            return true;
        } catch (Throwable t) {
            IslandGlass.note("amll parse failed: " + t);
            return false;
        }
    }

    private static long num(String s, int from) {
        int j = from;
        while (j < s.length() && " \t\r\n".indexOf(s.charAt(j)) >= 0) j++;
        int e = j;
        while (e < s.length() && (Character.isDigit(s.charAt(e)) || s.charAt(e) == '-')) e++;
        if (e == j) return 0;
        try {
            return Long.parseLong(s.substring(j, e));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 外部歌词源（vivo 音乐小组件 / SuperLyric）直接灌入。 */
    static int useExternalLrc(String raw) {
        try {
            String s = raw.trim();
            if (s.isEmpty()) return 0;
            if (s.contains("\"lyricLines\"") || s.contains("\"startTime\"")) {
                parseLyric(s);
            } else {
                parse(s);
            }
            if (times.length > 0) LyricEpoch.invalidate(); // 外部歌词已到位，取消还在路上的在线取词
            IslandGlass.note("external lrc lines=" + times.length);
            return times.length;
        } catch (Throwable t) {
            IslandGlass.note("external lrc failed " + t);
            return 0;
        }
    }

    /** 新解析入口：主 LRC + 翻译 LRC（QQ / 网易 / 酷狗），统一交给 PortLrc。 */
    private static synchronized void parseWithTrans(String lrc, String trans) {
        rawLrc = lrc == null ? "" : lrc;
        rawTrans = trans == null ? "" : trans;
        PortLrc pl = PortLrc.parse(rawLrc, rawTrans.isEmpty() ? null : rawTrans);
        applyParsed(pl);
    }

    private static synchronized void parse(String lrc) {
        parseWithTrans(lrc, null);
    }

    private static void applyParsed(PortLrc pl) {
        if (pl == null || pl.lines.length == 0) {
            times = new long[0];
            texts = new String[0];
            transTexts = new String[0];
            endTimes = new long[0];
            singEnds = new long[0];
        } else {
            int n = pl.lines.length;
            long[] t = new long[n];
            String[] tx = new String[n];
            String[] tr = new String[n];
            long[] en = new long[n];
            long[] se = new long[n];
            for (int i = 0; i < n; i++) {
                PortLrc.Line line = pl.lines[i];
                t[i] = line.time;
                tx[i] = line.text == null ? "" : line.text;
                tr[i] = line.trans == null ? "" : line.trans;
                en[i] = line.endMs;
                se[i] = line.singEndMs;
            }
            times = t;
            texts = tx;
            transTexts = tr;
            endTimes = en;
            singEnds = se;
        }
        lineIdx = -1;
        rebuildLineSet();
    }

    private static synchronized boolean applyDoc(LyricDoc doc, String expectKey) {
        return applyDoc(doc, expectKey, -1L);
    }

    private static synchronized boolean applyDoc(LyricDoc doc, String expectKey, long epoch) {
        if (doc == null || doc.lrc == null || doc.lrc.trim().isEmpty()) return false;
        if (epoch >= 0L && !LyricEpoch.isCurrent(epoch)) return false;
        if (expectKey != null && !expectKey.equals(key)) return false;
        parseWithTrans(doc.lrc, doc.trans);
        return times.length > 0;
    }

    /** 用当前歌词的全部行重建"标题像歌词"的判断集合。 */
    private static void rebuildLineSet() {
        java.util.HashSet<String> set = new java.util.HashSet<>();
        for (String t : texts) {
            if (t != null) {
                String x = t.trim();
                if (!x.isEmpty()) {
                    set.add(x);
                }
            }
        }
        lineSet = set;
    }

    /** 标题是不是当前歌词里的一句：播放器把歌词行塞进标题时，不该当成换歌。 */
    private static boolean isLyricText(String t) {
        if (t == null) {
            return false;
        }
        String s = t.trim();
        if (s.isEmpty()) {
            return false;
        }
        if (lineIdx >= 0 && lineIdx < texts.length && s.equals(texts[lineIdx].trim())) {
            return true;
        }
        return lineSet.contains(s);
    }

    /**
     * 把当前句 / 下一句的翻译同步到 lineTrans / nextTrans（给显示层用）。
     * 与 PortHooks / IslandTemplate 的取值规则一致：桥广播的 bLine / bNext 非空时优先用它们。
     */
    private static void syncTransForDisplay(int idx) {
        try {
            String shownLine = bLine != null && !bLine.isEmpty() ? bLine : lineText;
            String shownNext = bNext != null && !bNext.isEmpty() ? bNext : nextText;
            lineTrans = shownLine == null || shownLine.isEmpty() ? "" : transFor(shownLine, idx);
            nextTrans = shownNext == null || shownNext.isEmpty() ? "" : transFor(shownNext, idx + 1);
        } catch (Throwable t) {
            lineTrans = "";
            nextTrans = "";
        }
    }

    private static String transFor(String shown, int hint) {
        if (shown == null || shown.isEmpty()) return "";
        if (hint >= 0 && hint < texts.length && shown.equals(texts[hint])) {
            return transAt(hint);
        }
        for (int i = 0; i < texts.length; i++) {
            if (shown.equals(texts[i])) return transAt(i);
        }
        return "";
    }

    private static String transAt(int i) {
        return i >= 0 && i < transTexts.length && transTexts[i] != null ? transTexts[i] : "";
    }

    private static String get(String url) throws Exception {
        return getRef(url, "https://music.163.com/");
    }

    private static String getRef(String url, String referer) throws Exception {
        return getRef(url, referer, "VosLyric/1.0 (Android)");
    }

    private static String getRef(String url, String referer, String ua) throws Exception {
        try {
            return open(url, null, null, referer, ua, false);
        } catch (javax.net.ssl.SSLException e) {
            IslandGlass.note("ssl retry (relaxed) for host=" + hostOf(url));
            return open(url, null, null, referer, ua, true);
        }
    }

    /** QQ musicu 等 JSON POST 接口；同样挂到 LyricEpoch 上，换歌时断开旧连接。 */
    private static String postJson(String url, String body, String referer) throws Exception {
        try {
            return open(url, body, "application/json; charset=utf-8", referer, UA_WEB, false);
        } catch (javax.net.ssl.SSLException e) {
            IslandGlass.note("ssl retry (relaxed) for host=" + hostOf(url));
            return open(url, body, "application/json; charset=utf-8", referer, UA_WEB, true);
        }
    }

    private static String hostOf(String u) {
        try {
            return new URL(u).getHost();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String open(String url, String body, String contentType, String referer,
                               String ua, boolean relaxed) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (relaxed && c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection h = (javax.net.ssl.HttpsURLConnection) c;
            try {
                javax.net.ssl.SSLContext sc = javax.net.ssl.SSLContext.getInstance("TLS");
                sc.init(null, new javax.net.ssl.TrustManager[]{
                        new javax.net.ssl.X509TrustManager() {
                            public void checkClientTrusted(java.security.cert.X509Certificate[] ch, String a) {
                            }
                            public void checkServerTrusted(java.security.cert.X509Certificate[] ch, String a) {
                            }
                            public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                                return new java.security.cert.X509Certificate[0];
                            }
                        }}, new java.security.SecureRandom());
                h.setSSLSocketFactory(sc.getSocketFactory());
                h.setHostnameVerifier((host, session) -> true);
            } catch (Throwable ignored) {
            }
        }
        LyricEpoch.track(c);
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Referer", referer);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type",
                        contentType == null ? "application/json; charset=utf-8" : contentType);
                byte[] out = body.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(out.length);
                java.io.OutputStream os = c.getOutputStream();
                os.write(out);
                os.flush();
                os.close();
            }
            int code = c.getResponseCode();
            if (code == 405 || code == 429) throw new java.io.IOException("rate limited http=" + code);
            if (code < 200 || code >= 300) throw new java.io.IOException("http " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } finally {
            LyricEpoch.untrack(c);
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String pickNum(String json, String field) {
        int i = json.indexOf(field);
        if (i < 0) return null;
        int p = i + field.length();
        while (p < json.length() && (json.charAt(p) == ':' || json.charAt(p) == ' ')) p++;
        int s0 = p;
        while (p < json.length() && Character.isDigit(json.charAt(p))) p++;
        return p > s0 ? json.substring(s0, p) : null;
    }

    private static String pick(String json, String key) {
        int i = json.indexOf(key);
        if (i < 0) return null;
        int s = i + key.length();
        int e = s;
        while (e < json.length() && Character.isDigit(json.charAt(e))) e++;
        return e > s ? json.substring(s, e) : null;
    }

    private static String pickText(String json) {
        return pickText(json, "\"lyric\":\"");
    }

    private static String pickText(String json, String field) {
        int i = json.indexOf(field);
        if (i < 0) return null;
        int s = i + field.length();
        StringBuilder sb = new StringBuilder();
        for (int p = s; p < json.length(); p++) {
            char ch = json.charAt(p);
            if (ch == '"') break;
            if (ch == '\\') {
                p++;
                if (p >= json.length()) break;
                char n = json.charAt(p);
                if (n == 'n') sb.append('\n');
                else if (n == 't') sb.append('\t');
                else sb.append(n);
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
