package com.vos.iosbar;

import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 媒体会话选择（移植自 HyperBar MediaSessionSelection）：
 * 优先级 playing+有标题 > buffering+有标题 > 正在播放 > 上次选择 > 有标题 > 首个；
 * 同级里优先最近进入 playing 的会话，再优先上次选中的会话。
 */
final class MediaSessionPick {
    private static final class Cand {
        Object key;
        MediaController controller;
        boolean playing;
        boolean buffering;
        boolean hasTitle;
        long lastPlayingOrder;
    }

    private final HashMap<Object, Long> orderByKey = new HashMap<>();
    private final HashMap<Object, Boolean> wasPlaying = new HashMap<>();
    private Object currentKey;
    private long seq;

    synchronized MediaController pick(List<MediaController> sessions) {
        if (sessions == null || sessions.isEmpty()) return null;
        long nowOrder = seq;
        List<Cand> cands = new ArrayList<>(sessions.size());
        Set<Object> present = new HashSet<>();
        for (MediaController m : sessions) {
            if (m == null) continue;
            Object key = keyOf(m);
            present.add(key);
            PlaybackState st = null;
            MediaMetadata md = null;
            try {
                st = m.getPlaybackState();
            } catch (Throwable ignored) {
            }
            try {
                md = m.getMetadata();
            } catch (Throwable ignored) {
            }
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            boolean buffering = st != null && st.getState() == PlaybackState.STATE_BUFFERING;
            boolean hasTitle = md != null && md.getString(MediaMetadata.METADATA_KEY_TITLE) != null
                    && !md.getString(MediaMetadata.METADATA_KEY_TITLE).trim().isEmpty();
            Boolean prev = wasPlaying.get(key);
            boolean entered = playing && (prev == null || !prev);
            if (entered) {
                nowOrder = ++seq;
                orderByKey.put(key, nowOrder);
            }
            wasPlaying.put(key, playing);
            Cand c = new Cand();
            c.key = key;
            c.controller = m;
            c.playing = playing;
            c.buffering = buffering;
            c.hasTitle = hasTitle;
            Long ord = orderByKey.get(key);
            c.lastPlayingOrder = ord == null ? 0L : ord;
            cands.add(c);
        }
        // 清理已经不存在的会话，避免常驻内存增长
        wasPlaying.keySet().retainAll(present);
        orderByKey.keySet().retainAll(present);
        if (cands.isEmpty()) return null;

        List<Cand> playingTitled = new ArrayList<>();
        List<Cand> bufferingTitled = new ArrayList<>();
        List<Cand> playingAny = new ArrayList<>();
        List<Cand> titled = new ArrayList<>();
        for (Cand c : cands) {
            if (c.playing && c.hasTitle) playingTitled.add(c);
            if (c.buffering && c.hasTitle) bufferingTitled.add(c);
            if (c.playing) playingAny.add(c);
            if (c.hasTitle) titled.add(c);
        }
        List<Cand> eligible;
        if (!playingTitled.isEmpty()) eligible = playingTitled;
        else if (!bufferingTitled.isEmpty()) eligible = bufferingTitled;
        else if (!playingAny.isEmpty()) eligible = playingAny;
        else {
            Cand cur = null;
            for (Cand c : cands) {
                if (currentKey != null && currentKey.equals(c.key)) {
                    cur = c;
                    break;
                }
            }
            if (cur == null) cur = titled.isEmpty() ? cands.get(0) : titled.get(0);
            currentKey = cur.key;
            return cur.controller;
        }

        long latestOrder = Long.MIN_VALUE;
        for (Cand c : eligible) latestOrder = Math.max(latestOrder, c.lastPlayingOrder);
        Cand best = null;
        for (Cand c : eligible) {
            if (c.lastPlayingOrder != latestOrder) continue;
            if (currentKey != null && currentKey.equals(c.key)) {
                best = c;
                break;
            }
            if (best == null) best = c;
        }
        if (best == null) best = eligible.get(0);
        currentKey = best.key;
        return best.controller;
    }

    private static Object keyOf(MediaController m) {
        try {
            MediaSession.Token t = m.getSessionToken();
            if (t != null) return t;
        } catch (Throwable ignored) {
        }
        return m;
    }
}
