package com.vos.iosbar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;

/**
 * 酷狗 KRC 歌词解密与解析（移植自 HyperBar LrcParser 的 decryptKrcBase64 / parseKrc 思路）。
 *
 * KRC 内容：`krc1` 头 + 16 字节 XOR + zlib 压缩；正文是 `[start,dur]<offset,dur,0>字…`，
 * 翻译在 `[language:base64]` 里（type=1 为整句译文）。这里统一转成
 * 「主 LRC + 翻译 LRC」两个标准格式字符串，交给 PortLrc 解析，和 QQ / 网易翻译同一条路。
 */
final class KrcCodec {
    private static final byte[] KRC_KEY = {
            64, 71, 97, 119, 94, 50, 116, 71,
            81, 54, 49, 45, (byte) 206, (byte) 210, 110, 105
    };
    private static final Pattern KRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)](.*)$");
    private static final Pattern KRC_WORD_TAG = Pattern.compile("<\\d+,\\d+(?:,\\d+)?>");
    private static final Pattern OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]");

    static final class Doc {
        final String lrc;
        final String trans;

        Doc(String lrc, String trans) {
            this.lrc = lrc;
            this.trans = trans;
        }
    }

    private KrcCodec() {}

    /** 解密 Base64 的 KRC 内容并转成主/翻译 LRC；不是 KRC 或解密失败返回 null。 */
    static Doc decodeBase64(String b64) {
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] raw;
            try {
                raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            } catch (Throwable t) {
                raw = java.util.Base64.getMimeDecoder().decode(b64);
            }
            if (raw == null || raw.length <= 4) return null;
            if (raw[0] != 'k' || raw[1] != 'r' || raw[2] != 'c' || raw[3] != '1') return null;
            byte[] dec = new byte[raw.length - 4];
            for (int i = 0; i < dec.length; i++) {
                dec[i] = (byte) (raw[i + 4] ^ KRC_KEY[i % KRC_KEY.length]);
            }
            String text = inflate(dec);
            if (text == null || text.isEmpty()) return null;
            return parse(text);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String inflate(byte[] data) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                } else {
                    out.write(buf, 0, n);
                }
            }
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                inflater.end();
            } catch (Throwable ignored) {
            }
        }
    }

    static Doc parse(String text) {
        if (text == null || text.isEmpty()) return null;
        long offsetMs = 0L;
        Matcher om = OFFSET_TAG.matcher(text);
        if (om.find()) {
            try {
                offsetMs = Long.parseLong(om.group(1));
            } catch (Throwable ignored) {
            }
        }
        List<long[]> times = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        List<Integer> origIdx = new ArrayList<>();
        List<String> translations = new ArrayList<>();
        boolean hasLanguage = false;
        int timedCount = 0;

        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[language:") && line.endsWith("]")) {
                hasLanguage = true;
                translations.clear();
                parseLanguage(line.substring(10, line.length() - 1), translations);
                continue;
            }
            Matcher m = KRC_LINE.matcher(line);
            if (!m.matches()) continue;
            int srcIndex = timedCount++;
            long start;
            long dur;
            try {
                start = Long.parseLong(m.group(1));
                dur = Long.parseLong(m.group(2));
            } catch (Throwable t) {
                continue;
            }
            long lineStart = Math.max(0L, start - offsetMs);
            String body = KRC_WORD_TAG.matcher(m.group(3)).replaceAll("").trim();
            if (body.isEmpty() || body.equals("//")) continue;
            times.add(new long[]{lineStart, Math.max(200L, dur)});
            texts.add(body);
            origIdx.add(srcIndex);
        }
        if (texts.isEmpty()) return null;

        StringBuilder lrc = new StringBuilder();
        StringBuilder trans = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            String stamp = stamp(times.get(i)[0]);
            lrc.append(stamp).append(texts.get(i)).append('\n');
            int ti = origIdx.get(i);
            if (hasLanguage && ti < translations.size()) {
                String tr = translations.get(ti);
                if (tr != null) tr = tr.trim();
                if (tr != null && !tr.isEmpty()
                        && !LyricMatch.isTranslationCreditBoilerplate(tr)) {
                    trans.append(stamp).append(tr).append('\n');
                }
            }
        }
        return new Doc(lrc.toString(), trans.length() == 0 ? null : trans.toString());
    }

    private static String stamp(long ms) {
        long m = ms / 60000L;
        long s = (ms % 60000L) / 1000L;
        long f = ms % 1000L;
        return String.format(Locale.ROOT, "[%02d:%02d.%03d]", m, s, f);
    }

    /** `[language:...]` 里的 type=1 是整句中文翻译；type=0 是注音，不用。 */
    private static void parseLanguage(String b64, List<String> out) {
        try {
            byte[] raw;
            try {
                raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            } catch (Throwable t) {
                raw = java.util.Base64.getMimeDecoder().decode(b64);
            }
            JSONObject json = new JSONObject(new String(raw, "UTF-8"));
            JSONArray content = json.optJSONArray("content");
            if (content == null) return;
            for (int i = 0; i < content.length(); i++) {
                JSONObject item = content.optJSONObject(i);
                if (item == null || item.optInt("type", -1) != 1) continue;
                JSONArray lines = item.optJSONArray("lyricContent");
                if (lines == null) continue;
                for (int j = 0; j < lines.length(); j++) {
                    JSONArray tokens = lines.optJSONArray(j);
                    StringBuilder sb = new StringBuilder();
                    if (tokens != null) {
                        for (int k = 0; k < tokens.length(); k++) {
                            sb.append(tokens.optString(k, ""));
                        }
                    }
                    out.add(sb.toString().trim());
                }
                return;
            }
        } catch (Throwable ignored) {
        }
    }
}
