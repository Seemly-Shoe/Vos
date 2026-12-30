package com.vos.iosbar;

import com.moyu.musiclocklyric.Keys;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** MusicLockLyric 2.1.1 插件清单（declarative manifest）应用。 */
public final class MllPlugins {
    private MllPlugins() {}

    public static String applyManifest(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (o.optInt("schema", 0) != 1) return "不支持的插件 schema（仅支持 1）";
            String id = o.optString("id", "").trim();
            String name = o.optString("name", id).trim();
            if (id.isEmpty() || !id.matches("[A-Za-z0-9._-]{1,64}")) return "插件 id 非法（仅允许字母数字 . _ -）";
            JSONObject params = o.optJSONObject("params");
            if (params == null) return "插件缺少 params";
            Map<String, Object> m = new HashMap<>();
            Iterator<String> it = params.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = params.opt(k);
                if (v == null) continue;
                String s = String.valueOf(v);
                switch (k) {
                    case Keys.K_LAYOUT_STYLE:
                        if (!"classic".equals(s) && !"vinyl".equals(s)) throw new IllegalArgumentException("layout_style 仅支持 classic / vinyl");
                        m.put(k, s); break;
                    case Keys.K_ACCENT_COLOR: {
                        String c = s.startsWith("#") ? s.substring(1) : s;
                        if (!c.matches("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")) throw new IllegalArgumentException("accent 需为 6/8 位十六进制颜色");
                        m.put(k, c); break;
                    }
                    case Keys.K_BOUNCE_MODE:
                        if (!"none".equals(s) && !"silky".equals(s) && !"apple".equals(s) && !"smooth".equals(s) && !"q".equals(s) && !"jelly".equals(s))
                            throw new IllegalArgumentException("bounce_mode 非法");
                        m.put(k, "smooth".equals(s) ? "silky" : s); break;
                    case Keys.K_SPECIAL_EFFECT:
                        if (!"none".equals(s) && !"combo".equals(s) && !"impact".equals(s) && !"pixel".equals(s) && !"shard".equals(s))
                            throw new IllegalArgumentException("special_effect 非法");
                        m.put(k, s); break;
                    case Keys.K_THEME_ID: m.put(k, s); break;
                    case Keys.K_TRANSLATE_URL: case Keys.K_TRANSLATE_KEY: case Keys.K_TRANSLATE_MODEL: case Keys.K_TRANSLATE_LANG:
                        m.put(k, s); break;
                    case Keys.K_OFFSET_MS: m.put(k, String.valueOf(Keys.parseInt(v, 0, Keys.OFFSET_MIN, Keys.OFFSET_MAX))); break;
                    case Keys.K_BG_DIM: m.put(k, String.valueOf(Keys.parseInt(v, 32, 0, 80))); break;
                    case Keys.K_BG_STRENGTH: m.put(k, String.valueOf(Keys.parseInt(v, 64, 0, 100))); break;
                    case Keys.K_TOP_PCT: m.put(k, String.valueOf(Keys.parseInt(v, 20, 18, 50))); break;
                    case Keys.K_LYRIC_BLUR: m.put(k, String.valueOf(Keys.parseInt(v, 55, 0, 100))); break;
                    case Keys.K_SIZE_SP: m.put(k, String.valueOf(Keys.parseInt(v, 30, 18, 36))); break;
                    case Keys.K_EFFECT_STRENGTH: m.put(k, String.valueOf(Keys.parseInt(v, 2, 1, 3))); break;
                    case Keys.K_ANIM_STRENGTH: m.put(k, String.valueOf(Keys.parseInt(v, 1, 0,2))); break;
                    case Keys.K_HAPTIC_MODE: m.put(k, String.valueOf(Keys.parseInt(v, 0, 0, 2))); break;
                    case Keys.K_ALIGN_CENTER: case Keys.K_GLOW: case Keys.K_COVER_ACCENT: case Keys.K_VINYL_DIM_BG:
                    case Keys.K_ENABLED: case Keys.K_SHOW_LYRIC: case Keys.K_BLUR_BG: case Keys.K_WORD_BY_WORD: case Keys.K_ONLINE:
                        m.put(k, Keys.str(Keys.parseBool(v, true))); break;
                    case Keys.K_BOUNCE:
                        m.put(Keys.K_BOUNCE_MODE, Keys.parseBool(v, true) ? "apple" : "none"); break;
                    default:
                        // 未知键忽略，避免插件写坏设置
                        break;
                }
            }
            m.put(Keys.K_THEME_ID, id);
            int written = Remote.putAllTyped(Keys.GROUP, m);
            if (written < 0) return "LSPosed 未连接";
            return "已应用主题「" + name + "」";
        } catch (Throwable t) {
            return "应用失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }
}
