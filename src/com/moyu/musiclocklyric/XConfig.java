package com.moyu.musiclocklyric;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import io.github.libxposed.api.XposedModule;

/** SystemUI 进程内读取 LSPosed 远程偏好（只读快照，节流刷新）。 */
public final class XConfig {
    public static final String TAG = "MusicLockLyric";

    private static XposedModule module;
    private static SharedPreferences prefs;
    private static volatile long lastRefreshMs;

    public static volatile boolean enabled = Keys.D_ENABLED;
    public static volatile boolean blurBg = Keys.D_BLUR_BG;
    public static volatile int bgStrength = Keys.D_BG_STRENGTH;
    public static volatile int bgDim = Keys.D_BG_DIM;
    public static volatile boolean showLyric = Keys.D_SHOW_LYRIC;
    public static volatile boolean wordByWord = Keys.D_WORD_BY_WORD;
    public static volatile boolean bounce = Keys.D_BOUNCE;
    public static volatile boolean online = Keys.D_ONLINE;
    public static volatile int topPct = Keys.D_TOP_PCT;
    public static volatile int sizeSp = Keys.D_SIZE_SP;

    private XConfig() {}

    public static synchronized void init(XposedModule m) {
        if (module == null) module = m;
        if (prefs != null) return;
        try {
            prefs = m.getRemotePreferences(Keys.GROUP);
        } catch (Throwable t) {
            MllLog.w(TAG, "remote prefs unavailable", t);
        }
        refresh();
        if (prefs != null) {
            try {
                prefs.registerOnSharedPreferenceChangeListener((sp, key) -> refresh());
            } catch (Throwable t) {
                MllLog.w(TAG, "pref listener failed", t);
            }
        }
    }

    public static void tick() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRefreshMs >= 700L) refresh();
    }

    public static synchronized void refresh() {
        lastRefreshMs = SystemClock.elapsedRealtime();
        SharedPreferences p = prefs;
        if (p == null) return;
        try {
            enabled = Keys.parseBool(p.getAll().get(Keys.K_ENABLED), Keys.D_ENABLED);
            blurBg = Keys.parseBool(p.getAll().get(Keys.K_BLUR_BG), Keys.D_BLUR_BG);
            bgStrength = Keys.parseInt(p.getAll().get(Keys.K_BG_STRENGTH), Keys.D_BG_STRENGTH, 0, 100);
            bgDim = Keys.parseInt(p.getAll().get(Keys.K_BG_DIM), Keys.D_BG_DIM, 0, 80);
            showLyric = Keys.parseBool(p.getAll().get(Keys.K_SHOW_LYRIC), Keys.D_SHOW_LYRIC);
            wordByWord = Keys.parseBool(p.getAll().get(Keys.K_WORD_BY_WORD), Keys.D_WORD_BY_WORD);
            bounce = Keys.parseBool(p.getAll().get(Keys.K_BOUNCE), Keys.D_BOUNCE);
            online = Keys.parseBool(p.getAll().get(Keys.K_ONLINE), Keys.D_ONLINE);
            topPct = Keys.parseInt(p.getAll().get(Keys.K_TOP_PCT), Keys.D_TOP_PCT, Keys.TOP_MIN, Keys.TOP_MAX);
            sizeSp = Keys.parseInt(p.getAll().get(Keys.K_SIZE_SP), Keys.D_SIZE_SP, Keys.SIZE_MIN, Keys.SIZE_MAX);
        } catch (Throwable t) {
            MllLog.w(TAG, "config refresh failed", t);
        }
    }
}