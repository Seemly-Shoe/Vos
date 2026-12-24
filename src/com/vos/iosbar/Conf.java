package com.vos.iosbar;

import android.content.SharedPreferences;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;

/** Remote preferences (LSPosed group "config") shared by SystemUI and the settings app. */
final class Conf {
    private static final String TAG = "iOSBar";
    private static final String GROUP = "config";

    private static volatile SharedPreferences prefs;
    /** 设置进程预览用：prefs 为空时借用设置端偏好；SystemUI 进程 prefs 非空，行为不变。 */
    private static volatile SharedPreferences local;
    private static SharedPreferences.OnSharedPreferenceChangeListener keep;
    private static final List<Consumer<String>> SUBS = new CopyOnWriteArrayList<>();

    private Conf() {}

    private static XposedInterface api;
    private static long lastRefresh;

    /** 重新取一次远程偏好：别的进程写入后旧实例可能是缓存。 */
    static void refresh() {
        long now = System.currentTimeMillis();
        if (now - lastRefresh < 1500) return;
        lastRefresh = now;
        XposedInterface x = api;
        if (x == null) return;
        try {
            SharedPreferences p = x.getRemotePreferences(GROUP);
            if (p != null) prefs = p;
        } catch (Throwable ignored) {
        }
    }

    static void init(XposedInterface x, String process) {
        api = x;
        try {
            SharedPreferences p = x.getRemotePreferences(GROUP);
            prefs = p;
            if (p == null) return;
            keep = (sp, key) -> {
                for (Consumer<String> c : SUBS) {
                    try { c.accept(key); } catch (Throwable t) {
                        Log.w(TAG, "conf subscriber", t);
                    }
                }
            };
            p.registerOnSharedPreferenceChangeListener(keep);
            Log.i(TAG, "remote prefs ready in " + process);
        } catch (Throwable t) {
            Log.w(TAG, "remote prefs unavailable in " + process, t);
        }
    }

    static void subscribe(Consumer<String> c) {
        SUBS.add(c);
    }

    /** 设置进程内让预览读取 Remote 的偏好；不参与 SystemUI 的 prefs 初始化。 */
    static void useLocal(SharedPreferences p) {
        local = p;
    }

    private static SharedPreferences active() {
        SharedPreferences p = prefs;
        return p != null ? p : local;
    }

    static SharedPreferences raw() {
        return active();
    }

    static String get(String key, String def) {
        SharedPreferences p = active();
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

    static boolean put(String key, String value) {
        SharedPreferences p = prefs;
        if (p == null) return false;
        try {
            return p.edit().putString(key, value).commit();
        } catch (Throwable t) {
            return false;
        }
    }

    static int number(String key, int def, int min, int max) {
        try {
            int v = Integer.parseInt(get(key, String.valueOf(def)).trim());
            return Math.max(min, Math.min(max, v));
        } catch (Throwable t) {
            return def;
        }
    }
}
