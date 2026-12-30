package com.moyu.musiclocklyric;



import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/* JADX INFO: compiled from: r8-map-id-37a63cae508cd72be63d46989e4aaf5f3b87968932111ff21dbd53e758232175 */
/* JADX INFO: loaded from: classes.dex */
public final class TranslateApi {
    private static final int CONNECT_MS = 4000;
    private static final int READ_MS = 9000;

    private TranslateApi() {
    }

    public static boolean configured() {
        return (!XConfig.translateEnabled || XConfig.translateUrl.trim().isEmpty() || XConfig.translateKey.trim().isEmpty() || XConfig.translateModel.trim().isEmpty()) ? false : true;
    }

    public static String endpoint(String str) {
        String strTrim = str == null ? "" : str.trim();
        if (strTrim.isEmpty()) {
            return strTrim;
        }
        if (!strTrim.startsWith("http://") && !strTrim.startsWith("https://")) {
            strTrim = "https://".concat(strTrim);
        }
        while (strTrim.endsWith("/")) {
            strTrim = strTrim.substring(0, strTrim.length() - 1);
        }
        if (strTrim.endsWith("/chat/completions")) {
            return strTrim;
        }
        if (strTrim.endsWith("/v1")) {
            return strTrim.concat("/chat/completions");
        }
        return !strTrim.contains("/v1/") ? strTrim.concat("/v1/chat/completions") : strTrim.concat("/chat/completions");
    }

    public static String translate(String str, String str2) throws Exception {
        String str3 = XConfig.translateUrl;
        String str4 = XConfig.translateKey;
        String str5 = XConfig.translateModel;
        if (str2 == null || str2.trim().isEmpty()) {
            str2 = XConfig.translateLang;
        }
        return translateWith(str3, str4, str5, str2, str);
    }

    public static String translateWith(String str, String str2, String str3, String str4, String str5) throws Exception {
        String str6;
        String strEndpoint = endpoint(str);
        if (strEndpoint.isEmpty()) {
            throw new Exception("未配置翻译 API 地址");
        }
        String strTrim = str2 == null ? "" : str2.trim();
        if (strTrim.isEmpty()) {
            throw new Exception("未配置 API Key");
        }
        String strTrim2 = (str3 == null || str3.trim().isEmpty()) ? Keys.D_TRANSLATE_MODEL : str3.trim();
        String strTrim3 = (str4 == null || str4.trim().isEmpty()) ? Keys.D_TRANSLATE_LANG : str4.trim();
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("role", "system");
        jSONObject.put("content", "你是专业歌词翻译。把用户发来的歌词翻译成" + strTrim3 + "，只输出译文，不要引号、注释或解释，保持一行简洁。");
        JSONObject jSONObject2 = new JSONObject();
        jSONObject2.put("role", "user");
        jSONObject2.put("content", str5);
        JSONObject jSONObject3 = new JSONObject();
        jSONObject3.put("model", strTrim2);
        jSONObject3.put("temperature", 0.2d);
        jSONObject3.put("messages", new JSONArray().put(jSONObject).put(jSONObject2));
        byte[] bytes = jSONObject3.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(strEndpoint).openConnection();
            conn.setConnectTimeout(CONNECT_MS);
            conn.setReadTimeout(READ_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + strTrim);
            conn.setRequestProperty("Accept", "application/json");
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.close();
            int code = conn.getResponseCode();
            InputStream in = (code < 200 || code >= 300) ? conn.getErrorStream() : conn.getInputStream();
            String body = "";
            if (in != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0 && bos.size() < 262144) bos.write(buf, 0, n);
                in.close();
                body = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
            if (code < 200 || code >= 300) {
                try {
                    JSONObject err = new JSONObject(body).optJSONObject("error");
                    if (err != null) body = err.optString("message", body);
                } catch (Throwable ignored) { }
                if (body.length() > 160) body = body.substring(0, 160);
                throw new Exception("HTTP " + code + " " + body);
            }
            JSONArray choices = new JSONObject(body).optJSONArray("choices");
            if (choices == null || choices.length() == 0) throw new Exception("响应缺少 choices");
            JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
            String out = msg != null ? msg.optString("content", "").trim() : "";
            if (out.isEmpty()) throw new Exception("翻译结果为空");
            if (out.length() > 2 && out.startsWith("\"") && out.endsWith("\"")) out = out.substring(1, out.length() - 1);
            return out.trim();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
