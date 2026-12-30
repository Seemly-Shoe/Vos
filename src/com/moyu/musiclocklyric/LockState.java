package com.moyu.musiclocklyric;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import java.util.List;

/**
 * OS7 适配：原来的 s4.d0（MusicWidgetManager）在 OriginOS 7 / 原子随身听 17.x 已不存在，
 * 改为在 SystemUI 进程里读取 MediaSession：歌名 / 歌手 / 播放状态 / 实时进度 / 时长 / 媒体自带的 LRC。
 * 内置歌词拿不到时由 LyricRepository 走 AMLL / LRCLIB / 网易云在线歌词（SystemUI 已有 INTERNET 权限）。
 */
public final class LockState {
    public static final class Snap {
        public Object mgr;
        public String title = "";
        public String artist = "";
        public String musicId = "";
        public String builtinLrc = "";
        public boolean playing;
    }

    private static final class SessionSnap {
        final MediaController controller;
        SessionSnap(MediaController c) { this.controller = c; }
    }

    private static volatile boolean inited;

    private LockState() {}

    public static synchronized boolean init(ClassLoader cl) {
        inited = true;
        return true;
    }

    public static boolean ready() {
        return inited;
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

    public static Snap read() {
        if (!inited) return null;
        Context ctx = app();
        if (ctx == null) return null;
        try {
            MediaSessionManager msm =
                    (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<MediaController> list = msm.getActiveSessions(null);
            if (list == null || list.isEmpty()) return null;
            MediaController best = null;
            int bestScore = -1;
            for (MediaController mc : list) {
                if (mc == null) continue;
                MediaMetadata md = null;
                PlaybackState st = null;
                try { md = mc.getMetadata(); } catch (Throwable ignored) {}
                try { st = mc.getPlaybackState(); } catch (Throwable ignored) {}
                boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
                boolean buffering = st != null && st.getState() == PlaybackState.STATE_BUFFERING;
                String t = md == null ? "" : nz(md.getString(MediaMetadata.METADATA_KEY_TITLE));
                boolean hasTitle = !t.isEmpty();
                int score = 0;
                if (playing && hasTitle) score = 4;
                else if (buffering && hasTitle) score = 3;
                else if (hasTitle) score = 2;
                else if (playing) score = 1;
                if (score > bestScore) {
                    bestScore = score;
                    best = mc;
                }
            }
            if (best == null) return null;
            MediaMetadata md = null;
            PlaybackState st = null;
            try { md = best.getMetadata(); } catch (Throwable ignored) {}
            try { st = best.getPlaybackState(); } catch (Throwable ignored) {}
            if (md == null) return null;
            String title = nz(md.getString(MediaMetadata.METADATA_KEY_TITLE));
            String artist = nz(md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            if (artist.isEmpty()) artist = nz(md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
            if (title.isEmpty() && artist.isEmpty()) return null;
            String mediaId = nz(md.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
            if (mediaId.isEmpty()) mediaId = title + "|" + artist;
            Snap s = new Snap();
            s.mgr = new SessionSnap(best);
            s.title = title;
            s.artist = artist;
            s.musicId = mediaId;
            s.playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            s.builtinLrc = lyricOf(md);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 实时播放位置（毫秒），失败返回 -1。 */
    public static long pollPosition(Object mgr) {
        if (!(mgr instanceof SessionSnap)) return -1L;
        try {
            MediaController c = ((SessionSnap) mgr).controller;
            PlaybackState st = c.getPlaybackState();
            if (st == null) return -1L;
            long pos = st.getPosition();
            if (pos < 0) pos = 0;
            if (st.getState() == PlaybackState.STATE_PLAYING) {
                float speed = st.getPlaybackSpeed();
                if (speed <= 0f) speed = 1f;
                long dt = SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime();
                if (dt > 0) pos += Math.round(dt * speed);
            }
            return Math.max(0L, pos);
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** 歌曲时长（毫秒），失败返回 -1。 */
    public static long pollDuration(Object mgr) {
        if (!(mgr instanceof SessionSnap)) return -1L;
        try {
            MediaMetadata md = ((SessionSnap) mgr).controller.getMetadata();
            if (md == null) return -1L;
            long d = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            return d > 0 ? d : -1L;
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static String lyricOf(MediaMetadata md) {
        String best = "";
        try {
            for (String key : md.keySet()) {
                if (key == null) continue;
                String k = key.toLowerCase(java.util.Locale.ROOT);
                if (!k.contains("lyric") && !k.equals("lrc")) continue;
                String v;
                try { v = md.getString(key); } catch (Throwable t) { continue; }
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
