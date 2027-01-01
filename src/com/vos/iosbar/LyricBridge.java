package com.vos.iosbar;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * SystemUI 进程里每秒把「歌名 / 歌手 / 进度 / 是否在播」写进远程偏好。
 * 插件（:island）进程没有 MEDIA_CONTENT_CONTROL，读不到媒体会话，靠这里过桥。
 */
final class LyricBridge {
    static final String KEY = "lyric_meta";
    static volatile String lineNow = "";
    static volatile String prevNow = "";
    static volatile String nextNow = "";
    static volatile float ratioNow = -1f;
    static volatile boolean interludeNow;
    static volatile boolean playingNow;
    static volatile boolean islandExpanded;
    static volatile float islandLeft, islandRight;
    static volatile long expandedAt;
    static final String STATE_ACTION = "com.vos.iosbar.ISLAND_STATE";
    private static long[] lTimes = new long[0];
    private static String[] lTexts = new String[0];
    private static String lKey = "";
    static final String ACTION = "com.vos.iosbar.LYRIC";
    private static ScheduledExecutorService pool;
    private static long lastDbg;
    private static long lastPrefPut;
    private static String lastPrefTitle = "";
    private static String lastLrcKey = "";
    private static String lastArtKey = "";
    private static String lastLrc = "";
    // 上次真正写进偏好里的值：值没变就不再 commit()，避免 250ms 轮询造成写放大。
    private static String lastMetaWritten;
    private static String lastBridgeWritten;
    private static String lastSentKey = "";
    private static long lastSentAt;
    private static final MediaSessionPick sessionPick = new MediaSessionPick();
    /** 事件驱动：缓存 Controller + Callback，5 秒才兜底扫一次 getActiveSessions，避免每 tick 向 system_server 发 Binder。 */
    private static final long SESSION_SCAN_MS = 5000L;
    private static final Object SESSION_LOCK = new Object();
    private static MediaController ctrl;
    private static MediaController.Callback ctrlCallback;
    private static volatile MediaMetadata cachedMd;
    private static volatile PlaybackState cachedSt;
    private static volatile String cachedPkg = "";
    private static long lastSessionScan;

    private LyricBridge() {}

    static void start() {
        if (pool != null) return;
        pool = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vos-lyric-bridge");
            t.setDaemon(true);
            return t;
        });
        try {
            Context c = app();
            if (c != null) {
                android.content.IntentFilter f = new android.content.IntentFilter(STATE_ACTION);
                c.registerReceiver(new android.content.BroadcastReceiver() {
                    @Override public void onReceive(Context cx, android.content.Intent i) {
                        islandExpanded = i.getBooleanExtra("expanded", false);
                        islandLeft = i.getFloatExtra("left", 0f);
                        islandRight = i.getFloatExtra("right", 0f);
                        expandedAt = android.os.SystemClock.uptimeMillis();
                    }
                }, f, 2);
            }
        } catch (Throwable ignored) {
        }
        // 1 秒轮询：MediaSessionManager.getActiveSessions / getMetadata 都是向 system_server 发 Binder；
        // 之前 250ms 轮询导致 SystemUI 被 “Too many Binders sent to SYSTEM” 杀掉。
        try {
            Context c = app();
            MediaSessionManager msm = c == null ? null
                    : (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm != null) {
                final Handler h = new Handler(Looper.getMainLooper());
                msm.addOnActiveSessionsChangedListener(list -> {
                    try {
                        synchronized (SESSION_LOCK) {
                            selectSession(list);
                            lastSessionScan = SystemClock.uptimeMillis();
                        }
                    } catch (Throwable ignored) {
                    }
                }, null, h);
            }
        } catch (Throwable ignored) {
        }
        pool.scheduleWithFixedDelay(LyricBridge::tick, 0, 1000, TimeUnit.MILLISECONDS);
    }

    private static void selectSession(List<MediaController> list) {
        MediaController best = sessionPick.pick(list);
        if (best == ctrl && best != null) return;
        if (ctrl != null && ctrlCallback != null) {
            try { ctrl.unregisterCallback(ctrlCallback); } catch (Throwable ignored) { }
        }
        ctrl = best;
        ctrlCallback = null;
        cachedMd = null;
        cachedSt = null;
        cachedPkg = "";
        if (best == null) return;
        try {
            cachedPkg = nz(best.getPackageName());
            cachedMd = best.getMetadata();
            cachedSt = best.getPlaybackState();
            ctrlCallback = new MediaController.Callback() {
                @Override public void onMetadataChanged(MediaMetadata md) {
                    cachedMd = md;
                }
                @Override public void onPlaybackStateChanged(PlaybackState st) {
                    cachedSt = st;
                }
                @Override public void onSessionDestroyed() {
                    synchronized (SESSION_LOCK) {
                        if (ctrl == best) {
                            ctrl = null;
                            ctrlCallback = null;
                            cachedMd = null;
                            cachedSt = null;
                            cachedPkg = "";
                        }
                    }
                }
            };
            best.registerCallback(ctrlCallback);
        } catch (Throwable ignored) {
        }
    }

    private static void tick() {
        try {
            Context ctx = app();
            if (ctx == null) return;
            MediaSessionManager msm =
                    (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return;
            MediaController best;
            synchronized (SESSION_LOCK) {
                long nowScan = SystemClock.uptimeMillis();
                if (ctrl == null || nowScan - lastSessionScan >= SESSION_SCAN_MS) {
                    try {
                        selectSession(msm.getActiveSessions(null));
                        lastSessionScan = nowScan;
                    } catch (Throwable ignored) {
                    }
                }
                best = ctrl;
            }
            if (best == null) {
                if (!"".equals(lastMetaWritten) && Conf.put(KEY, "")) lastMetaWritten = "";
                return;
            }
            MediaMetadata md = cachedMd;
            PlaybackState st = cachedSt;
            if (md == null) return;
            String title = nz(md.getString(MediaMetadata.METADATA_KEY_TITLE));
            String artist = nz(md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            if (artist.isEmpty()) artist = nz(md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
            // mediaId / 包名：island 进程读不到媒体会话，换歌判定靠这里带过去
            String mediaId = nz(md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
            String pkg = cachedPkg;
            long duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            String album = nz(md.getString(MediaMetadata.METADATA_KEY_ALBUM));
            long queueId = st == null ? -1L : st.getActiveQueueItemId();
            long pos = st == null ? 0 : st.getPosition();
            playingNow = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            if (playing && st != null) {
                float speed = st.getPlaybackSpeed();
                if (speed <= 0f) speed = 1f;
                pos += Math.round((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * speed);
            }
            if (SystemClock.uptimeMillis() - lastDbg > 5000) {
                lastDbg = SystemClock.uptimeMillis();
                IslandGlass.always("bridge title=" + title + " lrcLen=" + lastLrc.length()
                        + " line=" + (lineNow.length() > 10 ? lineNow.substring(0, 10) : lineNow)
                        + " playing=" + playing);
            }
            boolean prefDue = SystemClock.uptimeMillis() - lastPrefPut > 1000
                    || !title.equals(lastPrefTitle);
            if (prefDue) {
                lastPrefPut = SystemClock.uptimeMillis();
                lastPrefTitle = title;
                String meta = title + "\u0001" + artist + "\u0001" + pos + "\u0001" + (playing ? 1 : 0)
                        + "\u0001" + mediaId + "\u0001" + pkg + "\u0001" + duration + "\u0001" + album
                        + "\u0001" + queueId;
                if (!meta.equals(lastMetaWritten) && Conf.put(KEY, meta)) {
                    lastMetaWritten = meta;
                }
            }
            if (!"1".equals(lastBridgeWritten) && Conf.put("lyric_bridge", "1")) {
                lastBridgeWritten = "1";
            }
            String lrc = lyricOf(md);
            if (!title.equals(lastLrcKey) || !lrc.equals(lastLrc)) {
                lastLrcKey = title;
                lastLrc = lrc;
            }
            updateLine(lrc, title + "|" + lrc.length(), pos);
            // 限流：只在换歌/换行/播放状态变化时发广播，外加 3 秒心跳；
            // 之前 4 次/秒的 LYRIC 广播让 SystemUI 向 system_server 发太多 Binder，
            // 被 ActivityManager 以 “Too many Binders sent to SYSTEM” 杀掉 → 整屏黑屏。
            long nowMs = SystemClock.uptimeMillis();
            String bkey = title + "\u0001" + artist + "\u0001" + lastLrc.length() + "\u0001"
                    + lineNow + "\u0001" + nextNow + "\u0001" + playing + "\u0001" + mediaId
                    + (playing ? "" : ("\u0001" + (pos / 800L)));
            boolean sendDue = !bkey.equals(lastSentKey) || nowMs - lastSentAt >= 3000L;
            if (!sendDue) return;
            lastSentKey = bkey;
            lastSentAt = nowMs;
            android.content.Intent i = new android.content.Intent(ACTION);
            i.setPackage("com.vivo.systemuiplugin");
            i.putExtra("title", title);
            i.putExtra("artist", artist);
            i.putExtra("mediaId", mediaId);
            i.putExtra("pkg", pkg);
            i.putExtra("pos", pos);
            i.putExtra("at", SystemClock.elapsedRealtime());
            i.putExtra("playing", playing);
            i.putExtra("duration", duration);
            i.putExtra("album", album);
            i.putExtra("queueId", queueId);
            try {
                if (!title.equals(lastArtKey)) {
                    android.graphics.Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (art != null) {
                        lastArtKey = title;
                        int w = art.getWidth();
                        if (w > 160) {
                            art = android.graphics.Bitmap.createScaledBitmap(art, 160,
                                    Math.max(1, art.getHeight() * 160 / w), true);
                        }
                        i.putExtra("art", art);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!lrc.isEmpty()) i.putExtra("lrc", lrc);
            try {
                i.putExtra("line", lineNow == null ? "" : lineNow);
                i.putExtra("next", nextNow == null ? "" : nextNow);
            } catch (Throwable ignored) {
            }
            try {
                ctx.sendBroadcast(i);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static Context app() {
        try {
            Object o = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            return o instanceof Context ? (Context) o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 当前该显示的那一句（给状态栏用）。 */
    private static void updateLine(String lrc, String key, long pos) {
        try {
            if (!key.equals(lKey)) {
                lKey = key;
                java.util.ArrayList<Long> ts = new java.util.ArrayList<>();
                java.util.ArrayList<String> tx = new java.util.ArrayList<>();
                for (String raw : lrc.split("\n")) {
                    String t = raw.trim();
                    if (!t.startsWith("[")) continue;
                    int e = t.indexOf(']');
                    if (e <= 1) continue;
                    String[] q = t.substring(1, e).split(":");
                    if (q.length < 2) continue;
                    try {
                        long ms = (long) (Long.parseLong(q[0]) * 60000 + Float.parseFloat(q[1]) * 1000);
                        String text = t.substring(e + 1).trim();
                        if (!text.isEmpty()) {
                            ts.add(ms);
                            tx.add(text);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                lTimes = new long[ts.size()];
                for (int i = 0; i < lTimes.length; i++) lTimes[i] = ts.get(i);
                lTexts = tx.toArray(new String[0]);
            }
            int idx = -1;
            for (int i = 0; i < lTimes.length; i++) {
                if (lTimes[i] <= pos) idx = i;
                else break;
            }
            lineNow = idx >= 0 && idx < lTexts.length ? lTexts[idx] : "";
            prevNow = idx > 0 && idx - 1 < lTexts.length ? lTexts[idx - 1] : "";
            nextNow = idx >= 0 && idx + 1 < lTexts.length ? lTexts[idx + 1] : "";
            long st0 = idx >= 0 && idx < lTimes.length ? lTimes[idx] : 0;
            long en0 = idx + 1 < lTimes.length ? lTimes[idx + 1] : st0 + 5000;
            ratioNow = idx < 0 ? -1f
                    : Math.max(0f, Math.min(1f, (pos - st0) / (float) Math.max(600, en0 - st0)));
            interludeNow = lTimes.length > 0 && (idx < 0 || en0 - pos > 4000);
        } catch (Throwable t) {
            lineNow = "";
        }
    }

    /** 播放器写进 MediaSession 的歌词（网易云/QQ 等会带 LYRICS_WHOLE 之类）。 */
    private static String lyricOf(MediaMetadata md) {
        String best = "";
        try {
            for (String key : md.keySet()) {
                if (key == null) continue;
                if (!key.toLowerCase(java.util.Locale.ROOT).contains("lyric")) continue;
                String v;
                try {
                    v = md.getString(key);
                } catch (Throwable t) {
                    continue;
                }
                if (v == null || v.isEmpty()) continue;
                if (v.length() > best.length()) best = v;
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }
}
