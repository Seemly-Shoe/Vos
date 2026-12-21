package com.vos.iosbar;

/** 把我们设置页的键翻译成移植版 PortConfig 的键。 */
final class VosConfigSource implements PortConfig.Source {
    private static int num(String key, int def) {
        return Conf.number(key, def, 0, 4000);
    }

    private static int flag(String key, boolean def) {
        return Conf.flag(key, def) ? 1 : 0;
    }

    /**
     * 颜色必须原样读 ARGB：不能走 num()（Conf.number 的 0..4000 会把负数 ARGB 夹成 0）。
     * 设置页写十进制有符号 int；这里兼容 "#RRGGBB" / "#AARRGGBB" 便于手工写配置。
     */
    private static int argb(String key) {
        String raw = Conf.get(key, "0").trim();
        if (raw.isEmpty()) {
            return 0;
        }
        try {
            if (raw.charAt(0) == '#') {
                String h = raw.substring(1);
                if (h.length() == 6) {
                    return (int) (0xFF000000L | Long.parseLong(h, 16));
                }
                if (h.length() == 8) {
                    return (int) Long.parseLong(h, 16);
                }
                return 0;
            }
            return Integer.parseInt(raw);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 主歌词字重：0 / 缺失 = 跟随旧字重；其他值 clamp 到 300..900。 */
    private static int weightMain(String key) {
        try {
            int v = Integer.parseInt(Conf.get(key, "0").trim());
            if (v <= 0) {
                return 0;
            }
            return Math.max(300, Math.min(900, v));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 翻译字重：缺失 / 非正数 = 400；其他值 clamp 到 300..900。 */
    private static int weightSub(String key) {
        try {
            int v = Integer.parseInt(Conf.get(key, "400").trim());
            if (v <= 0) {
                return 400;
            }
            return Math.max(300, Math.min(900, v));
        } catch (Throwable t) {
            return 400;
        }
    }

    @Override public int getInt(String key, int def) {
        switch (key) {
            case "atomiclyric_mode_ver": return 2; // 跳过旧值迁移，否则我们的 5 会被 remap 成 7
            case "atomiclyric_enabled": return flag("island_tpl_show", true);
            case "atomiclyric_font_dp": return num("island_tpl_size", 12);
            case "atomiclyric_width_dp": return num("island_tpl_maxw", 150);
            case "atomiclyric_next_line": return flag("island_tpl_next", false);
            case "atomiclyric_wave": return flag("island_tpl_wave", false);
            case "atomiclyric_scroll": return flag("island_tpl_scroll", true);
            case "atomiclyric_scroll_speed": return num("island_tpl_speed", 40);
            case "atomiclyric_scroll_delay": return num("island_tpl_delay", 300);
            case "atomiclyric_scroll_loop": return flag("island_tpl_loop", false);
            case "atomiclyric_scroll_gap": return num("island_tpl_gap", 800);
            case "atomiclyric_scroll_stop_end": return flag("island_tpl_stop_end", true);
            case "atomiclyric_line_scale": return num("island_tpl_scale", 80);
            case "atomiclyric_weight": return num("island_tpl_weight", 1);
            case "atomiclyric_italic": return flag("island_tpl_italic", false);
            case "atomiclyric_anim": return num("island_tpl_anim", 1);
            case "atomiclyric_anim_speed": return num("island_tpl_anim_ms", 180);
            case "atomiclyric_anim_mode": return num("island_tpl_anim_mode", 0);
            case "atomiclyric_show_trans": return flag("island_tpl_show_trans", false);
            case "atomiclyric_weight_main": return weightMain("island_tpl_weight_main");
            case "atomiclyric_weight_sub": return weightSub("island_tpl_weight_sub");
            case "atomiclyric_color_main": return argb("island_tpl_color_main");
            case "atomiclyric_color_unsung": return argb("island_tpl_color_unsung");
            case "atomiclyric_color_trans": return argb("island_tpl_color_trans");
            case "atomiclyric_color": return num("island_tpl_color", 0);
            case "atomiclyric_trans": return num("island_tpl_alpha", 100);
            case "atomiclyric_right_inset": return num("island_tpl_first_dp", 0);
            case "atomiclyric_fade_edge": return flag("island_tpl_fade_edge", true);
            case "atomiclyric_fade_len": return num("island_tpl_fade_len", 2);
            case "atomiclyric_lyric_mode": return num("island_tpl_mode", 0);
            case "atomiclyric_left_mode": return num("island_tpl_left_mode", 1);
            case "atomiclyric_right_mode": return num("island_tpl_right_mode", 7);
            default: return def;
        }
    }
}
