package com.moyu.musiclocklyric;

import android.util.Log;


import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/* JADX INFO: compiled from: r8-map-id-37a63cae508cd72be63d46989e4aaf5f3b87968932111ff21dbd53e758232175 */
/* JADX INFO: loaded from: classes.dex */
public final class TranslateRepository {
    private static final LinkedHashMap<String, String> CACHE = new LinkedHashMap<String, String>(32, 0.75f, true) { // from class: com.moyu.musiclocklyric.lyric.TranslateRepository.1
        @Override // java.util.LinkedHashMap
        public boolean removeEldestEntry(Map.Entry<String, String> entry) {
            return size() > 160;
        }
    };
    private static final Set<String> LOADING = new HashSet();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MLL-Translate");
        t.setDaemon(true);
        return t;
    });

    private TranslateRepository() {
    }

    public static String cached(String str) {
        String str2;
        if (str == null || str.trim().isEmpty()) {
            return null;
        }
        String strKey = key(str);
        LinkedHashMap<String, String> linkedHashMap = CACHE;
        synchronized (linkedHashMap) {
            str2 = linkedHashMap.get(strKey);
        }
        return str2;
    }

    public static void clear() {
        LinkedHashMap<String, String> linkedHashMap = CACHE;
        synchronized (linkedHashMap) {
            linkedHashMap.clear();
            LOADING.clear();
        }
    }

    private static String key(String str) {
        return XConfig.translateLang + "|" + XConfig.translateModel + "|" + XConfig.translateUrl + "|" + str.trim();
    }

    public static String translationFor(String str) {
        if (!TranslateApi.configured() || str == null || str.trim().isEmpty()) {
            return null;
        }
        String strKey = key(str);
        LinkedHashMap<String, String> linkedHashMap = CACHE;
        synchronized (linkedHashMap) {
            String str2 = linkedHashMap.get(strKey);
            if (str2 != null) {
                return str2.isEmpty() ? null : str2;
            }
            Set<String> set = LOADING;
            if (set.contains(strKey)) {
                return null;
            }
            set.add(strKey);
            String str3 = XConfig.translateLang;
            final String text = str, lang = str3, k = strKey;
            EXEC.execute(() -> {
                String out = "";
                try { out = TranslateApi.translate(text, lang); } catch (Throwable th) { Log.w(XConfig.TAG, "translate failed: " + th); }
                synchronized (CACHE) { CACHE.put(k, out == null ? "" : out); LOADING.remove(k); }
            });
            return null;
        }
    }
}
