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
    public static volatile boolean center = Keys.D_CENTER;
    public static volatile boolean bounce = Keys.D_BOUNCE;
    public static volatile boolean online = Keys.D_ONLINE;
    public static volatile int lyricBlur = Keys.D_LYRIC_BLUR;
    public static volatile String bounceMode = Keys.D_BOUNCE_MODE;
    public static volatile int offsetMs = Keys.D_OFFSET_MS;
    public static volatile boolean glow = Keys.D_GLOW;
    public static volatile int accentColor = 0xFFFFFFFF;
    public static volatile String themeId = Keys.D_THEME_ID;
    public static volatile int hapticMode = Keys.D_HAPTIC_MODE;
    public static volatile int effectStrength = Keys.D_EFFECT_STRENGTH;
    public static volatile String layoutStyle = Keys.D_LAYOUT_STYLE;
    public static volatile boolean vinylDimBg = Keys.D_VINYL_DIM_BG;
    public static volatile String specialEffect = Keys.D_SPECIAL_EFFECT;
    public static volatile int animStrength = Keys.D_ANIM_STRENGTH;
    public static volatile boolean translateEnabled = Keys.D_TRANSLATE_ENABLED;
    public static volatile String translateUrl = Keys.D_TRANSLATE_URL;
    public static volatile String translateKey = Keys.D_TRANSLATE_KEY;
    public static volatile String translateModel = Keys.D_TRANSLATE_MODEL;
    public static volatile String translateLang = Keys.D_TRANSLATE_LANG;
    public static volatile String customApis = Keys.D_CUSTOM_APIS;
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

    private static String str(Object o, String def) {
        return o == null ? def : o.toString();
    }

    private static int parseColor(Object o) {
        if (o == null) return 0xFFFFFFFF;
        try {
            String s = o.toString().trim();
            if (s.startsWith("#")) s = s.substring(1);
            if (s.length() == 6) s = "FF" + s;
            return (int) Long.parseLong(s, 16);
        } catch (Throwable t) {
            return 0xFFFFFFFF;
        }
    }

    public static void tick() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRefreshMs < 700L) return;
        // 设置页在另一个进程写远程偏好；已有的 SharedPreferences 实例可能一直读到旧快照，
        // 且跨进程监听不一定回调。这里每 700ms 重新 getRemotePreferences 一次再解析，保证约 1 秒内生效。
        if (module != null) {
            try {
                SharedPreferences fresh = module.getRemotePreferences(Keys.GROUP);
                if (fresh != null) prefs = fresh;
            } catch (Throwable ignored) {
            }
        }
        refresh();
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
            Object ac = p.getAll().get(Keys.K_ALIGN_CENTER);
            if (ac == null) ac = p.getAll().get(Keys.K_CENTER);
            center = Keys.parseBool(ac, Keys.D_CENTER);
            bounce = Keys.parseBool(p.getAll().get(Keys.K_BOUNCE), Keys.D_BOUNCE);
            online = Keys.parseBool(p.getAll().get(Keys.K_ONLINE), Keys.D_ONLINE);
            lyricBlur = Keys.parseInt(p.getAll().get(Keys.K_LYRIC_BLUR), Keys.D_LYRIC_BLUR, 0, 100);
            Object bm = p.getAll().get(Keys.K_BOUNCE_MODE);
            bounceMode = bm == null ? Keys.D_BOUNCE_MODE : bm.toString();
            offsetMs = Keys.parseInt(p.getAll().get(Keys.K_OFFSET_MS), Keys.D_OFFSET_MS, Keys.OFFSET_MIN, Keys.OFFSET_MAX);
            glow = Keys.parseBool(p.getAll().get(Keys.K_GLOW), Keys.D_GLOW);
            accentColor = parseColor(p.getAll().get(Keys.K_ACCENT_COLOR));
            Object th = p.getAll().get(Keys.K_THEME_ID);
            themeId = th == null ? Keys.D_THEME_ID : th.toString();
            hapticMode = Keys.parseInt(p.getAll().get(Keys.K_HAPTIC_MODE), Keys.D_HAPTIC_MODE, 0, 2);
            effectStrength = Keys.parseInt(p.getAll().get(Keys.K_EFFECT_STRENGTH), Keys.D_EFFECT_STRENGTH, 1, 3);
            Object ls = p.getAll().get(Keys.K_LAYOUT_STYLE);
            layoutStyle = ls == null ? Keys.D_LAYOUT_STYLE : ls.toString();
            vinylDimBg = Keys.parseBool(p.getAll().get(Keys.K_VINYL_DIM_BG), Keys.D_VINYL_DIM_BG);
            Object se = p.getAll().get(Keys.K_SPECIAL_EFFECT);
            specialEffect = se == null ? Keys.D_SPECIAL_EFFECT : se.toString();
            animStrength = Keys.parseInt(p.getAll().get(Keys.K_ANIM_STRENGTH), Keys.D_ANIM_STRENGTH, 0, 2);
            translateEnabled = Keys.parseBool(p.getAll().get(Keys.K_TRANSLATE_ENABLED), Keys.D_TRANSLATE_ENABLED);
            translateUrl = str(p.getAll().get(Keys.K_TRANSLATE_URL), Keys.D_TRANSLATE_URL);
            translateKey = str(p.getAll().get(Keys.K_TRANSLATE_KEY), Keys.D_TRANSLATE_KEY);
            translateModel = str(p.getAll().get(Keys.K_TRANSLATE_MODEL), Keys.D_TRANSLATE_MODEL);
            translateLang = str(p.getAll().get(Keys.K_TRANSLATE_LANG), Keys.D_TRANSLATE_LANG);
            customApis = str(p.getAll().get(Keys.K_CUSTOM_APIS), Keys.D_CUSTOM_APIS);
            topPct = Keys.parseInt(p.getAll().get(Keys.K_TOP_PCT), Keys.D_TOP_PCT, Keys.TOP_MIN, Keys.TOP_MAX);
            sizeSp = Keys.parseInt(p.getAll().get(Keys.K_SIZE_SP), Keys.D_SIZE_SP, Keys.SIZE_MIN, Keys.SIZE_MAX);
        } catch (Throwable t) {
            MllLog.w(TAG, "config refresh failed", t);
        }
    }
}