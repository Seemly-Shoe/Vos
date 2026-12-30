package com.moyu.musiclocklyric;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 歌词仓库：优先显示原子随身听内置 LRC，后台异步请求逐字歌词：
 * AMLL（TTML，字级）→ LRCLIB（lyricsfile words / LRC）→ 网易云（YRC / LRC）。
 */
public final class LyricRepository {
    private static final int CONNECT_MS = 3200;
    private static final int READ_MS = 4200;
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private static final LinkedHashMap<String, LyricDoc> CACHE = new LinkedHashMap<String, LyricDoc>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, LyricDoc> eldest) {
            return size() > 24;
        }
    };
    private static final Set<String> LOADING = Collections.synchronizedSet(new HashSet<String>());
    private static final Set<String> ATTEMPTED = Collections.synchronizedSet(new HashSet<String>());
    private static final Map<String, String> BUILTIN = new ConcurrentHashMap<>();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MLL-LyricFetch");
        t.setDaemon(true);
        return t;
    });

    private LyricRepository() {}

    public static LyricDoc peek(String key) {
        synchronized (CACHE) {
            return CACHE.get(key);
        }
    }

    public static boolean isLoading(String key) {
        return LOADING.contains(key);
    }

    /** 换歌 / 内置歌词变化时调用；立即缓存内置歌词（如有），并异步请求在线逐字歌词。 */
    public static void request(String key, String title, String artist, long durationMs, String builtinLrc, boolean online) {
        if (key == null || key.isEmpty()) return;
        if (title == null) title = "";
        if (artist == null) artist = "";
        if (builtinLrc == null) builtinLrc = "";
        String prevBuiltin = BUILTIN.put(key, builtinLrc);
        boolean changedBuiltin = !builtinLrc.equals(prevBuiltin);
        LyricDoc builtinDoc;
        if (builtinLrc.trim().isEmpty()) {
            builtinDoc = new LyricDoc(LyricDoc.SRC_NONE);
        } else {
            builtinDoc = LyricParsers.parseAuto(builtinLrc, LyricDoc.SRC_BUILTIN);
        }
        synchronized (CACHE) {
            LyricDoc ex = CACHE.get(key);
            if (ex == null || ex.isEmpty() || (!ex.isOnline() && changedBuiltin)) {
                if (ex == null || !ex.isOnline()) CACHE.put(key, builtinDoc);
            }
        }
        if (!online) return;
        if (LOADING.contains(key)) return;
        // 已拿到真实的字/词级在线歌词，无需因内置歌词后到或设置变动重复请求
        synchronized (CACHE) {
            LyricDoc hit = CACHE.get(key);
            if (hit != null && hit.isOnline() && hit.realWord) return;
        }
        String sig = key + "|" + title + "|" + artist + "|" + durationMs + "|" + builtinLrc.hashCode();
        synchronized (ATTEMPTED) {
            if (ATTEMPTED.contains(sig)) return;
            if (ATTEMPTED.size() > 200) ATTEMPTED.clear();
            ATTEMPTED.add(sig);
        }
        LOADING.add(key);
        final String fTitle = cleanTitle(title);
        final String fArtist = cleanArtist(artist);
        EXEC.execute(() -> {
            LyricDoc fetched = null;
            try {
                if (!fTitle.isEmpty()) fetched = fetchOnline(fTitle, fArtist, durationMs);
            } catch (Throwable t) {
                MllLog.w(XConfig.TAG, "online lyric failed: " + t);
            }
            if (fetched == null) {
                // 网络异常 / 超时 / 暂无结果：允许下次进入音乐锁屏时重试
                synchronized (ATTEMPTED) { ATTEMPTED.remove(sig); }
            }
            synchronized (CACHE) {
                LyricDoc cur = CACHE.get(key);
                boolean curOnline = cur != null && cur.isOnline();
                boolean curEmpty = cur == null || cur.isEmpty();
                if (fetched != null && !fetched.isEmpty()) {
                    if (fetched.realWord) {
                        CACHE.put(key, fetched);
                    } else if (curEmpty) {
                        CACHE.put(key, fetched);
                    } else if (curOnline && cur.wordLevel && fetched.wordLevel) {
                        CACHE.put(key, better(cur, fetched));
                    }
                    // 内置已有歌词且在线只有行级 → 保留内置
                } else if (curEmpty) {
                    CACHE.put(key, builtinDoc);
                }
            }
            LOADING.remove(key);
        });
    }

    // ------------------------------------------------------------------ 在线歌词源

    private static LyricDoc fetchOnline(String title, String artist, long durationMs) {
        try {
            if (XConfig.customApis != null && !XConfig.customApis.trim().isEmpty()) {
                LyricDoc custom = CustomApi.fetch(title, artist, durationMs);
                if (custom != null && !custom.isEmpty()) return custom;
            }
        } catch (Throwable t) {
            MllLog.w(XConfig.TAG, "custom lyric api failed: " + t);
        }
        LyricDoc best = null;
        // 1) AMLL（TTML 字级）
        try {
            LyricDoc d = fetchAmll(title, artist);
            if (d != null && !d.isEmpty()) {
                if (d.realWord) return d;
                best = better(best, d);
            }
        } catch (Throwable t) {
            MllLog.w(XConfig.TAG, "AMLL failed: " + t);
        }
        // 2) LRCLIB
        try {
            LyricDoc d = fetchLrclib(title, artist, durationMs);
            if (d != null && !d.isEmpty()) {
                if (d.realWord) return d;
                best = better(best, d);
            }
        } catch (Throwable t) {
            MllLog.w(XConfig.TAG, "LRCLIB failed: " + t);
        }
        // 3) 网易云
        try {
            LyricDoc d = fetchNetease(title, artist, durationMs);
            if (d != null && !d.isEmpty()) {
                if (d.realWord) return d;
                best = better(best, d);
            }
        } catch (Throwable t) {
            MllLog.w(XConfig.TAG, "Netease failed: " + t);
        }
        return best;
    }

    private static LyricDoc fetchAmll(String title, String artist) throws Exception {
        String q = enc((title + " " + artist).trim());
        String json = httpGet("https://api.amll.dev/v1/lyrics/search?q=" + q + "&pageSize=5", null);
        if (json == null) return null;
        JSONObject root = new JSONObject(json);
        JSONObject data = root.optJSONObject("data");
        if (data == null) return null;
        JSONArray items = data.optJSONArray("items");
        if (items == null || items.length() == 0) return null;
        String nt = norm(title), na = norm(artist);
        String bestId = null;
        int bestScore = -1;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            int titleScore = 0;
            JSONArray names = it.optJSONArray("musicNames");
            if (names != null) {
                for (int k = 0; k < names.length(); k++) {
                    String n = norm(names.optString(k, ""));
                    if (n.isEmpty()) continue;
                    if (n.equals(nt)) titleScore = Math.max(titleScore, 6);
                    else if (!nt.isEmpty() && (n.contains(nt) || nt.contains(n))) titleScore = Math.max(titleScore, 3);
                }
            }
            if (titleScore <= 0) continue;
            int artistScore = 0;
            JSONArray artists = it.optJSONArray("artistNames");
            if (artists != null && !na.isEmpty()) {
                for (int k = 0; k < artists.length(); k++) {
                    String n = norm(artists.optString(k, ""));
                    if (n.isEmpty()) continue;
                    if (n.equals(na) || n.contains(na) || na.contains(n)) artistScore = Math.max(artistScore, 3);
                    else {
                        String first = na.split("[、,&/]")[0];
                        if (!first.isEmpty() && n.contains(first)) artistScore = Math.max(artistScore, 1);
                    }
                }
            }
            // 已知歌手时必须匹配到歌手，避免同名不同歌手的歌拿到错误歌词
            if (!na.isEmpty() && artistScore <= 0) continue;
            int score = titleScore + artistScore;
            if (score > bestScore) {
                bestScore = score;
                bestId = it.optString("id", null);
            }
        }
        if (bestId == null || bestScore < 3) return null;
        String ljson = httpGet("https://api.amll.dev/v1/lyrics/get?id=" + enc(bestId), null);
        if (ljson == null) return null;
        JSONObject lr = new JSONObject(ljson);
        JSONObject ld = lr.optJSONObject("data");
        if (ld == null) return null;
        String ttml = ld.optString("lyrics", "");
        if (ttml.isEmpty()) return null;
        LyricDoc doc = LyricParsers.parseTtml(ttml, LyricDoc.SRC_AMLL);
        return doc.lines.size() >= 2 ? doc : null;
    }

    private static LyricDoc fetchLrclib(String title, String artist, long durationMs) throws Exception {
        String url = "https://lrclib.net/api/search?track_name=" + enc(title) + "&artist_name=" + enc(artist);
        String json = httpGet(url, null);
        if (json == null) return null;
        JSONArray arr = new JSONArray(json);
        if (arr.length() == 0) return null;
        String nt = norm(title), na = norm(artist);
        JSONObject best = null;
        double bestScore = -1e9;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            double score = 0;
            String n = norm(it.optString("trackName", ""));
            String a = norm(it.optString("artistName", ""));
            if (n.equals(nt)) score += 6;
            else if (n.contains(nt) || nt.contains(n)) score += 2;
            if (!na.isEmpty() && (a.contains(na) || na.contains(a))) score += 3;
            long dur = it.optLong("duration", -1);
            if (dur > 0 && durationMs > 0) {
                long diff = Math.abs(dur * 1000L - durationMs);
                if (diff <= 8000) score += 5.0 - diff / 2000.0;
                else if (diff > 30000) score -= 3;
                else score -= 1;
            }
            if (it.optBoolean("hasWordSync", false)) score += 2;
            if (it.optBoolean("instrumental", false)) score -= 10;
            if (score > bestScore) {
                bestScore = score;
                best = it;
            }
        }
        if (best == null) return null;
        String yaml = best.optString("lyricsfile", "");
        LyricDoc doc = null;
        if (!yaml.isEmpty() && yaml.contains("lines:")) {
            try {
                doc = LyricParsers.parseLrclibYaml(yaml, LyricDoc.SRC_LRCLIB);
            } catch (Throwable ignored) {
                doc = null;
            }
        }
        if (doc == null || doc.lines.size() < 2) {
            String lrc = best.optString("syncedLyrics", "");
            if (!lrc.isEmpty()) doc = LyricParsers.parseLrc(lrc, LyricDoc.SRC_LRCLIB);
        }
        return doc != null && doc.lines.size() >= 2 ? doc : null;
    }

    private static LyricDoc fetchNetease(String title, String artist, long durationMs) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://music.163.com/");
        String sj = httpGet("https://music.163.com/api/search/get/web?s=" + enc((title + " " + artist).trim())
                + "&type=1&limit=5&offset=0", headers);
        if (sj == null) return null;
        JSONObject root = new JSONObject(sj);
        JSONObject result = root.optJSONObject("result");
        if (result == null) return null;
        JSONArray songs = result.optJSONArray("songs");
        if (songs == null || songs.length() == 0) return null;
        String nt = norm(title), na = norm(artist);
        long bestId = -1;
        double bestScore = -1e9;
        for (int i = 0; i < songs.length(); i++) {
            JSONObject s = songs.optJSONObject(i);
            if (s == null) continue;
            double score = 0;
            String n = norm(s.optString("name", ""));
            if (n.equals(nt)) score += 6;
            else if (n.contains(nt) || nt.contains(n)) score += 2;
            JSONArray artists = s.optJSONArray("artists");
            if (artists != null && !na.isEmpty()) {
                for (int k = 0; k < artists.length(); k++) {
                    JSONObject ar = artists.optJSONObject(k);
                    String a = ar == null ? "" : norm(ar.optString("name", ""));
                    if (!a.isEmpty() && (a.contains(na) || na.contains(a))) { score += 3; break; }
                }
            }
            long dur = s.optLong("duration", -1);
            if (dur > 0 && durationMs > 0) {
                long diff = Math.abs(dur - durationMs);
                if (diff <= 8000) score += 5.0 - diff / 2000.0;
                else if (diff > 30000) score -= 3;
            }
            if (score > bestScore) {
                bestScore = score;
                bestId = s.optLong("id", -1);
            }
        }
        if (bestId < 0) return null;
        String lj = httpGet("https://music.163.com/api/song/lyric?id=" + bestId + "&lv=1&kv=1&tv=1&yv=1", headers);
        if (lj == null) return null;
        JSONObject o = new JSONObject(lj);
        JSONObject yrc = o.optJSONObject("yrc");
        if (yrc != null) {
            String text = yrc.optString("lyric", "");
            if (!text.trim().isEmpty()) {
                LyricDoc d = LyricParsers.parseYrc(text, LyricDoc.SRC_NETEASE);
                if (d.lines.size() >= 2) return d;
            }
        }
        JSONObject lrc = o.optJSONObject("lrc");
        if (lrc != null) {
            String text = lrc.optString("lyric", "");
            if (!text.trim().isEmpty()) {
                LyricDoc d = LyricParsers.parseLrc(text, LyricDoc.SRC_NETEASE);
                if (d.lines.size() >= 2) return d;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 工具

    private static LyricDoc better(LyricDoc a, LyricDoc b) {
        if (a == null) return b;
        if (b == null) return a;
        return score(b) > score(a) ? b : a;
    }

    private static int score(LyricDoc d) {
        if (d == null) return -1;
        int s = (d.realWord ? 100 : 0) + (d.wordLevel ? 20 : 0);
        if (LyricDoc.SRC_AMLL.equals(d.source)) s += 12;
        else if (LyricDoc.SRC_LRCLIB.equals(d.source)) s += 9;
        else if (LyricDoc.SRC_NETEASE.equals(d.source)) s += 6;
        s += Math.min(10, d.lines.size() / 6);
        return s;
    }

    static String cleanTitle(String s) {
        if (s == null) return "";
        String r = s.replaceAll("(?i)\\s*[（(\\[【].*?[）)\\]】]", " ");
        r = r.replaceAll("(?i)\\s*-\\s*(live|remix|伴奏|纯音乐|instrumental|demo|现场|acoustic|ver\\.?\\s*\\d*).*$", "");
        r = r.replaceAll("\\s+", " ").trim();
        return r.isEmpty() ? s.trim() : r;
    }

    static String cleanArtist(String s) {
        if (s == null) return "";
        String r = s.split("(?i)\\s*(?:/|&|、|,|;|feat\\.?|ft\\.?|×|\\bx\\b)\\s*")[0];
        return r.trim().isEmpty() ? s.trim() : r.trim();
    }

    static String norm(String s) {
        if (s == null) return "";
        String r = s.toLowerCase(Locale.ROOT);
        r = r.replaceAll("[（(\\[【].*?[）)\\]】]", "");
        r = r.replaceAll("[\\s\\p{Punct}·・、。，！？：；\"“”‘’《》<>~～—\\-]", "");
        return r.trim();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String httpGet(String url, Map<String, String> extraHeaders) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setRequestMethod("GET");
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("User-Agent", "MusicLockLyric/1.0 (Android; OriginOS)");
            if (extraHeaders != null) {
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > MAX_BYTES) break;
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            MllLog.w(XConfig.TAG, "http failed: " + url + " " + t);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}