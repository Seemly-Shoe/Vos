package com.vos.iosbar;

import com.moyu.musiclocklyric.Keys;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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

    private static byte[] httpBytes(String url, int maxBytes) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "MusicLockLyric/2.1.1 Vos");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + n > maxBytes) throw new Exception("文件超过 1 MB 限制");
                bos.write(buf, 0, n);
            }
            in.close();
            return bos.toByteArray();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String shaHex(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    /** 从 URL 下载 .mllpack（ZIP，最多 1 MB），解出 manifest.json 并应用；可选校验 SHA-256。 */
    public static String installPackFromUrl(String url, String sha) {
        try {
            if (url == null || url.trim().isEmpty()) return "请输入插件包 URL";
            byte[] data = httpBytes(url.trim(), 1048576);
            if (sha != null && !sha.trim().isEmpty() && !shaHex(data).equalsIgnoreCase(sha.trim())) return "SHA-256 校验失败";
            byte[] manifest = null;
            ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data));
            try {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (!e.getName().equals("manifest.json")) continue;
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        if (bos.size() + n > 65536) throw new Exception("manifest.json 过大");
                        bos.write(buf, 0, n);
                    }
                    manifest = bos.toByteArray();
                    break;
                }
            } finally {
                zis.close();
            }
            if (manifest == null) return "压缩包内缺少 manifest.json";
            String result = applyManifest(new String(manifest, StandardCharsets.UTF_8));
            if (result.startsWith("已应用")) {
                JSONObject rec = new JSONObject();
                try {
                    JSONObject m = new JSONObject(new String(manifest, StandardCharsets.UTF_8));
                    rec.put("id", m.optString("id", ""));
                    rec.put("name", m.optString("name", ""));
                } catch (Throwable ignored) { }
                rec.put("url", url.trim());
                rec.put("sha256", shaHex(data));
                JSONArray arr;
                try { arr = new JSONArray(Remote.allTyped(Keys.GROUP).getOrDefault(Keys.K_PLUGINS, "[]").toString()); }
                catch (Throwable t) { arr = new JSONArray(); }
                arr.put(rec);
                Map<String, Object> m = new HashMap<>();
                m.put(Keys.K_PLUGINS, arr.toString());
                Remote.putAllTyped(Keys.GROUP, m);
            }
            return result;
        } catch (Throwable t) {
            return "安装失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    /** 拉取远程索引（JSON 数组或 {"plugins":[...]}），返回插件数组。 */
    public static String fetchIndexText(String url) {
        try {
            if (url == null || url.trim().isEmpty()) return "请输入索引 URL";
            byte[] data = httpBytes(url.trim(), 524288);
            String text = new String(data, StandardCharsets.UTF_8);
            Object v = new org.json.JSONTokener(text).nextValue();
            JSONArray arr;
            if (v instanceof JSONArray) arr = (JSONArray) v;
            else arr = ((JSONObject) v).optJSONArray("plugins");
            if (arr == null || arr.length() == 0) return "索引为空";
            JSONObject first = arr.optJSONObject(0);
            if (first == null) return "索引为空";
            String packUrl = first.optString("url", "");
            if (packUrl.isEmpty()) packUrl = first.optString("download", "");
            return "索引共 " + arr.length() + " 个插件；首个：" + first.optString("name", first.optString("id", "")) + (packUrl.isEmpty() ? "" : "\n" + packUrl);
        } catch (Throwable t) {
            return "拉取失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }
}
