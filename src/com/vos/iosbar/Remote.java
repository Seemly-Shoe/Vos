package com.vos.iosbar;

import android.content.SharedPreferences;
import android.util.Log;

import io.github.libxposed.service.XposedService;

/** Connects the settings app to LSPosed and reads/writes the shared "config" preferences. */
final class Remote {
    private static final String TAG = "iOSBar";
    private static volatile SharedPreferences prefs;
    private static volatile XposedService service;
    private static volatile boolean listening;
    private static volatile Runnable onBound;

    private Remote() {}

    static void listen(Runnable cb) {
        onBound = cb;
        if (listening) {
            if (prefs != null && cb != null) cb.run();
            return;
        }
        listening = true;
        try {
            // 框架只有一个 service 监听器槽，统一由 ServiceHub 注册，避免和别的设置页互相覆盖。
            ServiceHub.add(s -> {
                if (s == null) {
                    prefs = null;
                    return;
                }
                try {
                    service = s;
                    prefs = s.getRemotePreferences("config");
                    Log.i(TAG, "LSPosed service bound, framework=" + s.getFrameworkName());
                } catch (Throwable t) {
                    Log.w(TAG, "remote prefs bind failed", t);
                }
                Runnable r = onBound;
                if (r != null) r.run();
            });
        } catch (Throwable t) {
            Log.w(TAG, "service listener failed", t);
        }
    }

    /** 重新拿一次偏好实例：跨进程的写入不会自动刷新已有实例的缓存。 */
    static void refresh() {
        XposedService s = service;
        if (s == null) return;
        try {
            prefs = s.getRemotePreferences("config");
        } catch (Throwable ignored) {
        }
    }

    static java.util.Map<String, String> all() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        SharedPreferences p = prefs;
        if (p == null) return m;
        try {
            for (java.util.Map.Entry<String, ?> e : p.getAll().entrySet()) {
                Object v = e.getValue();
                if (v != null) m.put(e.getKey(), String.valueOf(v));
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    /** 另一个远程偏好组的全部键值，保留原始类型（原子岛通知用 notify_island）。 */
    static java.util.Map<String, Object> allTyped(String group) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        XposedService s = service;
        if (s == null) return m;
        try {
            SharedPreferences p = s.getRemotePreferences(group);
            for (java.util.Map.Entry<String, ?> e : p.getAll().entrySet()) {
                if (e.getValue() != null) m.put(e.getKey(), e.getValue());
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    /** 写回带类型的一批键；未连接返回 -1。 */
    static int putAllTyped(String group, java.util.Map<String, Object> map) {
        XposedService s = service;
        if (s == null) return -1;
        try {
            SharedPreferences p = s.getRemotePreferences(group);
            SharedPreferences.Editor ed = p.edit();
            int written = 0;
            for (java.util.Map.Entry<String, Object> e : map.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                if (k == null || v == null) continue;
                if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer) ed.putInt(k, (Integer) v);
                else if (v instanceof Long) ed.putLong(k, (Long) v);
                else if (v instanceof Float) ed.putFloat(k, (Float) v);
                else if (v instanceof java.util.Set) {
                    java.util.HashSet<String> set = new java.util.HashSet<>();
                    for (Object o : (java.util.Set<?>) v) set.add(String.valueOf(o));
                    ed.putStringSet(k, set);
                } else ed.putString(k, String.valueOf(v));
                written++;
            }
            ed.apply();
            return written;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 写入一批键；返回真正写进去的条数，未连接（prefs 为空）返回 -1。 */
    static int putAll(java.util.Map<String, String> map) {
        SharedPreferences p = prefs;
        if (p == null) return -1;
        SharedPreferences.Editor ed = p.edit();
        int written = 0;
        for (java.util.Map.Entry<String, String> e : map.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null) continue;
            written++;
            Object cur = p.getAll().get(k);
            if (cur instanceof Boolean) ed.putBoolean(k, "1".equals(v) || "true".equals(v));
            else if (cur instanceof Integer) {
                try { ed.putInt(k, Integer.parseInt(v)); } catch (Throwable t) { ed.putString(k, v); }
            } else if (cur instanceof Long) {
                try { ed.putLong(k, Long.parseLong(v)); } catch (Throwable t) { ed.putString(k, v); }
            } else if (cur instanceof Float) {
                try { ed.putFloat(k, Float.parseFloat(v)); } catch (Throwable t) { ed.putString(k, v); }
            } else if (cur instanceof String) ed.putString(k, v);
            else ed.putString(k, v);
        }
        ed.apply();
        return written;
    }

    static boolean ready() {
        return prefs != null;
    }

    /** 设置进程预览：当前远程偏好实例；未连接时为 null。 */
    static SharedPreferences rawPrefs() {
        return prefs;
    }

    static String get(String key, String def) {
        SharedPreferences p = prefs;
        if (p == null) return def;
        try {
            String v = p.getString(key, null);
            return v == null || v.isEmpty() ? def : v;
        } catch (Throwable t) {
            return def;
        }
    }

    static boolean flag(String key, boolean def) {
        return !"0".equals(get(key, def ? "1" : "0").trim());
    }

    static int number(String key, int def, int min, int max) {
        try {
            int v = Integer.parseInt(get(key, String.valueOf(def)).trim());
            return Math.max(min, Math.min(max, v));
        } catch (Throwable t) {
            return def;
        }
    }

    static boolean put(String key, String value) {
        SharedPreferences p = prefs;
        if (p == null) return false;
        try {
            return p.edit().putString(key, value).commit();
        } catch (Throwable t) {
            Log.w(TAG, "write " + key, t);
            return false;
        }
    }
}
