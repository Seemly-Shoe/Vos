package com.moyu.musiclocklyric;

/** 设置项键名、默认值与范围（设置页与 SystemUI 进程共用）。 */
public final class Keys {
    public static final String GROUP = "music_lock_lyric";

    public static final String K_ENABLED = "enabled";
    public static final String K_BLUR_BG = "blur_bg";
    public static final String K_BG_STRENGTH = "bg_strength";
    public static final String K_BG_DIM = "bg_dim";
    public static final String K_SHOW_LYRIC = "show_lyric";
    public static final String K_WORD_BY_WORD = "word_by_word";
    public static final String K_CENTER = "center";
    public static final String K_ALIGN_CENTER = "align_center";
    public static final String K_BOUNCE = "bounce";
    public static final String K_BOUNCE_MODE = "bounce_mode";
    public static final String K_OFFSET_MS = "offset_ms";
    public static final String K_GLOW = "glow";
    public static final String K_ACCENT_COLOR = "accent_color";
    public static final String K_THEME_ID = "theme_id";
    public static final String K_HAPTIC_MODE = "haptic_mode";
    public static final String K_EFFECT_STRENGTH = "effect_strength";
    public static final String K_LAYOUT_STYLE = "layout_style";
    public static final String K_VINYL_DIM_BG = "vinyl_dim_bg";
    public static final String K_SPECIAL_EFFECT = "special_effect";
    public static final String K_ANIM_STRENGTH = "anim_strength";
    public static final String K_TRANSLATE_ENABLED = "translate_enabled";
    public static final String K_TRANSLATE_URL = "translate_url";
    public static final String K_TRANSLATE_KEY = "translate_key";
    public static final String K_TRANSLATE_MODEL = "translate_model";
    public static final String K_TRANSLATE_LANG = "translate_lang";
    public static final String K_CUSTOM_APIS = "custom_apis";
    public static final String K_COVER_ACCENT = "cover_accent";
    public static final String K_PLUGINS = "plugin_packs";
    public static final String K_ONLINE = "online";
    public static final String K_LYRIC_BLUR = "lyric_blur";
    public static final String K_TOP_PCT = "top_pct";
    public static final String K_SIZE_SP = "size_sp";

    public static final boolean D_ENABLED = true;
    public static final boolean D_BLUR_BG = true;
    public static final int D_BG_STRENGTH = 64;
    public static final int D_BG_DIM = 32;
    public static final boolean D_SHOW_LYRIC = true;
    public static final boolean D_WORD_BY_WORD = true;
    public static final boolean D_CENTER = true;
    public static final boolean D_BOUNCE = true;
    public static final boolean D_ONLINE = true;
    public static final int D_LYRIC_BLUR = 55;
    public static final String D_BOUNCE_MODE = "apple";
    public static final int D_OFFSET_MS = 0;
    public static final int OFFSET_MIN = -2000;
    public static final int OFFSET_MAX = 2000;
    public static final boolean D_GLOW = true;
    public static final String D_ACCENT_COLOR = "FFFFFFFF";
    public static final String D_THEME_ID = "apple";
    public static final int D_HAPTIC_MODE = 0;
    public static final int D_EFFECT_STRENGTH = 2;
    public static final String D_LAYOUT_STYLE = "classic";
    public static final boolean D_VINYL_DIM_BG = false;
    public static final String D_SPECIAL_EFFECT = "none";
    public static final int D_ANIM_STRENGTH = 1;
    public static final boolean D_TRANSLATE_ENABLED = false;
    public static final String D_TRANSLATE_URL = "";
    public static final String D_TRANSLATE_KEY = "";
    public static final String D_TRANSLATE_MODEL = "gpt-4o-mini";
    public static final String D_TRANSLATE_LANG = "中文";
    public static final String D_CUSTOM_APIS = "";
    public static final boolean D_COVER_ACCENT = false;
    public static final String D_PLUGINS = "[]";
    public static final int EFFECT_STRENGTH_MAX = 3;
    public static final int D_TOP_PCT = 20;
    public static final int D_SIZE_SP = 24;

    public static final int TOP_MIN = 18;
    public static final int TOP_MAX = 50;
    public static final int SIZE_MIN = 18;
    public static final int SIZE_MAX = 36;

    private Keys() {}

    public static boolean parseBool(Object v, boolean def) {
        if (v == null) return def;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        String s = v.toString().trim();
        if (s.isEmpty()) return def;
        return !(s.equals("0") || s.equalsIgnoreCase("false") || s.equalsIgnoreCase("off"));
    }

    public static int parseInt(Object v, int def, int min, int max) {
        int out = def;
        if (v instanceof Number) {
            out = ((Number) v).intValue();
        } else if (v != null) {
            try {
                out = (int) Math.round(Double.parseDouble(v.toString().trim()));
            } catch (Throwable ignored) {
            }
        }
        if (out < min) out = min;
        if (out > max) out = max;
        return out;
    }

    public static String str(boolean b) {
        return b ? "1" : "0";
    }
}