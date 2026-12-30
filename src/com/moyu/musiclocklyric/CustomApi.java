package com.moyu.musiclocklyric;

import android.util.Log;


import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/* JADX INFO: compiled from: r8-map-id-37a63cae508cd72be63d46989e4aaf5f3b87968932111ff21dbd53e758232175 */
/* JADX INFO: loaded from: classes.dex */
public final class CustomApi {
    private static final int CONNECT_MS = 3200;
    private static final int MAX_BYTES = 2097152;
    private static final int READ_MS = 5000;

    /* JADX INFO: compiled from: r8-map-id-37a63cae508cd72be63d46989e4aaf5f3b87968932111ff21dbd53e758232175 */
    public static final class JsonPath {
        private JsonPath() {
        }

        public static String string(String str, String str2) {
            try {
                Object objNextValue = new JSONTokener(str).nextValue();
                if (str2 == null) {
                    return null;
                }
                String strTrim = str2.trim();
                if (strTrim.startsWith("$")) {
                    strTrim = strTrim.substring(1);
                }
                if (strTrim.startsWith(".")) {
                    strTrim = strTrim.substring(1);
                }
                if (strTrim.isEmpty()) {
                    if (objNextValue == null || objNextValue == JSONObject.NULL) {
                        return null;
                    }
                    return String.valueOf(objNextValue);
                }
                for (String str3 : strTrim.replace("[", ".").replace("]", "").split("\\.")) {
                    if (!str3.isEmpty()) {
                        if (!(objNextValue instanceof JSONObject)) {
                            if (objNextValue instanceof JSONArray) {
                                int i = Integer.parseInt(str3);
                                JSONArray jSONArray = (JSONArray) objNextValue;
                                if (i >= 0 && i < jSONArray.length()) {
                                    objNextValue = jSONArray.opt(i);
                                }
                            }
                            return null;
                        }
                        JSONObject jSONObject = (JSONObject) objNextValue;
                        if (!jSONObject.has(str3)) {
                            return null;
                        }
                        objNextValue = jSONObject.opt(str3);
                        if (objNextValue == null || objNextValue == JSONObject.NULL) {
                            return null;
                        }
                    }
                }
                if (objNextValue instanceof String) {
                    return (String) objNextValue;
                }
                return ((objNextValue instanceof JSONObject) || (objNextValue instanceof JSONArray)) ? objNextValue.toString() : String.valueOf(objNextValue);
            } catch (Throwable unused) {
                return null;
            }
        }
    }

    private CustomApi() {
    }

    private static LyricDoc better(LyricDoc lyricDoc, LyricDoc lyricDoc2) {
        if (lyricDoc == null) {
            return lyricDoc2;
        }
        if (lyricDoc2 != null) {
            if (Math.min(10, lyricDoc2.lines.size() / 6) + (lyricDoc2.realWord ? 100 : 0) + (lyricDoc2.wordLevel ? 20 : 0) > Math.min(10, lyricDoc.lines.size() / 6) + (lyricDoc.realWord ? 100 : 0) + (lyricDoc.wordLevel ? 20 : 0)) {
                return lyricDoc2;
            }
        }
        return lyricDoc;
    }

    private static String enc(String str) {
        if (str == null) {
            str = "";
        }
        try {
            return URLEncoder.encode(str, "UTF-8");
        } catch (Throwable unused) {
            return "";
        }
    }

    /* JADX WARN: Code duplicated, block: B:18:0x0064  */
    public static LyricDoc fetch(String str, String str2, long j) {
        String str3;
        String str4;
        long j2;
        String str5 = XConfig.customApis;
        if (str5 != null && !str5.trim().isEmpty()) {
            try {
                JSONArray jSONArray = new JSONArray(str5);
                LyricDoc lyricDocBetter = null;
                int i = 0;
                while (i < jSONArray.length()) {
                    JSONObject jSONObjectOptJSONObject = jSONArray.optJSONObject(i);
                    if (jSONObjectOptJSONObject == null || !jSONObjectOptJSONObject.optBoolean(Keys.K_ENABLED, true)) {
                        str3 = str;
                        str4 = str2;
                        j2 = j;
                    } else {
                        String strOptString = jSONObjectOptJSONObject.optString("name", "自定义 API " + (i + 1));
                        String strTrim = jSONObjectOptJSONObject.optString("url", "").trim();
                        String strTrim2 = jSONObjectOptJSONObject.optString("searchUrl", "").trim();
                        if (strTrim.isEmpty() && strTrim2.isEmpty()) {
                            str3 = str;
                            str4 = str2;
                            j2 = j;
                        } else {
                            str3 = str;
                            str4 = str2;
                            j2 = j;
                            try {
                                LyricDoc lyricDocFetchOne = fetchOne(jSONObjectOptJSONObject, strOptString, str3, str4, j2);
                                if (lyricDocFetchOne != null && !lyricDocFetchOne.isEmpty()) {
                                    if (lyricDocFetchOne.realWord) {
                                        return lyricDocFetchOne;
                                    }
                                    lyricDocBetter = better(lyricDocBetter, lyricDocFetchOne);
                                }
                            } catch (Throwable th) {
                                Log.w(XConfig.TAG, "custom lyric api failed [" + strOptString + "]: " + th);
                            }
                        }
                    }
                    i++;
                    str = str3;
                    str2 = str4;
                    j = j2;
                }
                return lyricDocBetter;
            } catch (Throwable unused) {
            }
        }
        return null;
    }

    private static LyricDoc fetchOne(JSONObject jSONObject, String str, String str2, String str3, long j) {
        String strHttpGet;
        String strString;
        String lowerCase = jSONObject.optString("format", "auto").toLowerCase();
        Map<String, String> headers = readHeaders(jSONObject.optJSONObject("headers"));
        if (jSONObject.optString("searchUrl", "").trim().isEmpty()) {
            strHttpGet = httpGet(fill(jSONObject.optString("url"), str2, str3, j), headers);
        } else {
            String strHttpGet2 = httpGet(fill(jSONObject.optString("searchUrl"), str2, str3, j), headers);
            if (strHttpGet2 == null || (strString = JsonPath.string(strHttpGet2, jSONObject.optString("idPath", "id"))) == null || strString.isEmpty()) {
                return null;
            }
            String strOptString = jSONObject.optString("lyricUrl", jSONObject.optString("url", ""));
            if (strOptString.trim().isEmpty()) {
                return null;
            }
            strHttpGet = httpGet(fill(strOptString, str2, str3, j).replace("{id}", enc(strString)), headers);
        }
        if (strHttpGet != null && !strHttpGet.trim().isEmpty()) {
            String strTrim = jSONObject.optString("lyricPath", "").trim();
            String strString2 = !strTrim.isEmpty() ? JsonPath.string(strHttpGet, strTrim) : unwrapJsonLyric(strHttpGet);
            if (strString2 != null && !strString2.trim().isEmpty()) {
                LyricDoc byFormat = parseByFormat(strString2, lowerCase, "custom:" + str);
                if (byFormat != null && byFormat.lines.size() >= 1) {
                    return byFormat;
                }
            }
        }
        return null;
    }

    private static Map<String, String> readHeaders(JSONObject o) {
        Map<String, String> m = new HashMap<>();
        if (o != null) {
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, o.optString(k, ""));
            }
        }
        return m;
    }

    private static String unwrapJsonLyric(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            for (String k : new String[]{"lyric", "lrc", "data", "content", "result"}) {
                Object v = o.opt(k);
                if (v instanceof String && !((String) v).trim().isEmpty()) return (String) v;
                if (v instanceof JSONObject) {
                    Object inner = ((JSONObject) v).opt("lyric");
                    if (inner instanceof String) return (String) inner;
                    Object lrc = ((JSONObject) v).opt("lrc");
                    if (lrc instanceof String) return (String) lrc;
                }
            }
        } catch (Throwable ignored) { }
        return raw;
    }

    private static LyricDoc parseByFormat(String text, String format, String source) {
        switch (format == null ? "auto" : format) {
            case "lrc": return LyricParsers.parseLrc(text, source);
            case "yrc": return LyricParsers.parseYrc(text, source);
            case "ttml": case "xml": return LyricParsers.parseTtml(text, source);
            default: return LyricParsers.parseAuto(text, source);
        }
    }

    private static String fill(String str, String str2, String str3, long j) {
        if (str == null) {
            return "";
        }
        String strTrim = (str2 + " " + str3).trim();
        return str.replace("{title}", enc(str2)).replace("{artist}", enc(str3)).replace("{title_enc}", enc(str2)).replace("{artist_enc}", enc(str3)).replace("{query_enc}", enc(strTrim)).replace("{query}", enc(strTrim)).replace("{duration}", Long.toString(Math.max(0L, j) / 1000));
    }

    private static String httpGet(String str, Map<String, String> map) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(str).openConnection();
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept", "application/json, text/plain, text/xml, */*");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("User-Agent", "MusicLockLyric/2.0 (Android; OriginOS)");
            if (map != null) for (Map.Entry<String, String> e : map.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bos.size() <= MAX_BYTES) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            Log.w(XConfig.TAG, "custom api http failed: " + str + " " + t);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
