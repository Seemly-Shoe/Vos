package com.vos.iosbar;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;

/**
 * Remote preferences (LSPosed group "config") shared by SystemUI and the settings app.
 *
 * <p>v4.36 实时生效：不同框架/版本下，模块进程拿到的远程偏好可能是
 * ① 每次 {@code getRemotePreferences} 返回一份当前快照（跨进程写不会回调 listener），或
 * ② 缓存的实例 + 框架回调 {@code OnSharedPreferenceChangeListener}。原来的实现只在
 * {@code init} 时取一次实例并注册 listener：遇到 ① 时 {@code prefs} 永远停在启动那一刻，
 * 设置改了要重启 SystemUI 才生效。</p>
 *
 * <p>现在每次读取前做节流（{@link #REFRESH_MS}）重取：重新 fetch 实例、和上次看到的
 * key/value 快照做 diff；有变化就把变化的 key 通知 {@link #subscribe} 的订阅者（首次拿到
 * 偏好时发一次 {@code null} 全量通知）。框架回调 ② 和本地 {@link #put} 写回也会同步更新
 * 快照，避免重复通知/自己通知自己。notify 在锁外执行，回调里再读 Conf 不会递归刷新。</p>
 */
final class Conf {
    private static final String TAG = "iOSBar";
    private static final String GROUP = "config";

    /** 重取远程偏好的节流：每帧都会读 Conf，但最多约 1s 一次 binder。 */
    private static final long REFRESH_MS = 800L;

    private static final Object LOCK = new Object();
    private static final List<Consumer<String>> SUBS = new CopyOnWriteArrayList<>();

    private static volatile XposedInterface api;
    private static volatile SharedPreferences prefs;
    private static SharedPreferences.OnSharedPreferenceChangeListener keep;
    /** 上次看到的 key→value（String 化）快照；用于 diff 与避免重复通知。 */
    private static Map<String, String> snapshot;
    private static volatile long lastRefresh;
    private static boolean refreshing;

    private Conf() {}

    /** 重新取一次远程偏好：别的进程写入后旧实例可能是缓存。节流，可由任意线程调用。 */
    static void refresh() {
        XposedInterface x = api;
        if (x == null) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastRefresh < REFRESH_MS) return;

        List<String> changed = null;
        synchronized (LOCK) {
            now = SystemClock.uptimeMillis();
            if (now - lastRefresh < REFRESH_MS) return;
            lastRefresh = now;
            // notify 的回调里可能再读 Conf：本线程正在刷新时直接跳过，避免递归/重复 fetch。
            if (refreshing) return;
            refreshing = true;
            try {
                SharedPreferences p = x.getRemotePreferences(GROUP);
                if (p == null) return;
                boolean fresh = p != prefs;
                if (fresh) {
                    SharedPreferences oldP = prefs;
                    prefs = p;
                    ensureKeep();
                    if (oldP != null) {
                        try {
                            oldP.unregisterOnSharedPreferenceChangeListener(keep);
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        p.registerOnSharedPreferenceChangeListener(keep);
                    } catch (Throwable ignored) {
                    }
                }
                if (snapshot == null) ensureKeep();
                Map<String, String> nowMap = snapshotOf(p);
                if (nowMap == null) return;
                Map<String, String> old = snapshot;
                if (old == null) {
                    snapshot = nowMap;
                    // 第一次真正拿到偏好：全量通知一次（key=null）。不逐个 key 发，
                    // 否则 island_glass_on 会被当成"刚变化"在岛进程启动时误杀自己。
                    changed = new ArrayList<>(1);
                    changed.add(null);
                } else if (!old.equals(nowMap)) {
                    List<String> keys = new ArrayList<>();
                    for (Map.Entry<String, String> e : nowMap.entrySet()) {
                        if (!Objects.equals(old.get(e.getKey()), e.getValue())) {
                            keys.add(e.getKey());
                        }
                    }
                    for (String k : old.keySet()) {
                        if (!nowMap.containsKey(k)) keys.add(k);
                    }
                    snapshot = nowMap;
                    if (!keys.isEmpty()) changed = keys;
                }
            } catch (Throwable t) {
                // 远程偏好暂时不可用（框架重启/权限）：下个周期再试，不影响原值读取。
            } finally {
                refreshing = false;
            }
        }
        if (changed != null && !changed.isEmpty()) notifyKeys(changed);
    }

    static void init(XposedInterface x, String process) {
        api = x;
        ensureKeep();
        synchronized (LOCK) {
            lastRefresh = SystemClock.uptimeMillis();
            try {
                SharedPreferences p = x.getRemotePreferences(GROUP);
                if (p == null) {
                    Log.w(TAG, "remote prefs null in " + process);
                    return;
                }
                prefs = p;
                try {
                    p.registerOnSharedPreferenceChangeListener(keep);
                } catch (Throwable ignored) {
                }
                snapshot = snapshotOf(p);
                Log.i(TAG, "remote prefs ready in " + process);
            } catch (Throwable t) {
                Log.w(TAG, "remote prefs unavailable in " + process, t);
            }
        }
    }

    static void subscribe(Consumer<String> c) {
        if (c != null) SUBS.add(c);
    }

    /**
     * 本地写回（模块进程内写诊断键等）。写前先按节流重取最新实例，避免写到过期快照上；
     * 成功后同步更新本地快照，这样下一次 refresh 不会把自己写的变化再通知一遍。
     * 框架只读（edit 抛异常）时返回 false，不影响调用方。
     */
    static boolean put(String key, String value) {
        if (key == null) return false;
        refresh();
        SharedPreferences p = prefs;
        if (p == null) return false;
        boolean ok;
        try {
            ok = p.edit().putString(key, value).commit();
        } catch (Throwable t) {
            return false;
        }
        if (ok) {
            synchronized (LOCK) {
                if (snapshot != null) {
                    if (value == null) snapshot.remove(key);
                    else snapshot.put(key, value);
                }
            }
        }
        return ok;
    }

    static SharedPreferences raw() {
        refresh();
        return prefs;
    }

    static String get(String key, String def) {
        refresh();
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

    // ------------------------------------------------------------------ internals

    private static void ensureKeep() {
        if (keep != null) return;
        keep = (sp, key) -> {
            // 只认当前实例的回调：refresh 换实例后旧实例迟到的回调直接丢弃。
            if (sp != prefs) return;
            if (key != null) {
                String v = null;
                try {
                    Map<String, ?> all = sp.getAll();
                    Object o = all == null ? null : all.get(key);
                    if (o != null) v = String.valueOf(o);
                } catch (Throwable ignored) {
                }
                synchronized (LOCK) {
                    if (snapshot != null) {
                        if (v == null) snapshot.remove(key);
                        else snapshot.put(key, v);
                    }
                }
            }
            dispatch(key);
        };
    }

    private static Map<String, String> snapshotOf(SharedPreferences p) {
        try {
            Map<String, ?> all = p.getAll();
            if (all == null) return null;
            Map<String, String> m = new HashMap<>(Math.max(16, all.size() * 2));
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                if (k != null && v != null) m.put(k, String.valueOf(v));
            }
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void notifyKeys(List<String> keys) {
        // 诊断日志：变化才打一行，跳过高频/调试类噪声键；只在真正有变化时写文件。
        String summary = summarize(keys);
        if (!summary.isEmpty()) {
            try {
                IslandGlass.always("ioscc live refresh keys=" + summary);
            } catch (Throwable ignored) {
            }
        }
        for (String key : keys) dispatch(key);
    }

    private static String summarize(List<String> keys) {
        if (keys == null || keys.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        int skipped = 0;
        for (String k : keys) {
            if (k == null) {
                // 全量通知
                return "*";
            }
            if (isNoiseKey(k)) {
                skipped++;
                continue;
            }
            if (shown < 8) {
                if (shown > 0) sb.append(',');
                sb.append(k);
            } else {
                skipped++;
            }
            shown++;
        }
        if (shown == 0) return "";
        if (skipped > 0) sb.append("+").append(skipped);
        return sb.toString();
    }

    /** 高频/诊断键：不参与日志摘要（仍然通知订阅者，订阅者自行过滤）。 */
    private static boolean isNoiseKey(String k) {
        return "sb_battery_frac".equals(k)
                || "island_diag".equals(k)
                || "island_diag_seq".equals(k)
                || "island_hook".equals(k)
                || "island_hook_ts".equals(k);
    }

    private static void dispatch(String key) {
        if (SUBS.isEmpty()) return;
        for (Consumer<String> c : SUBS) {
            try {
                c.accept(key);
            } catch (Throwable t) {
                Log.w(TAG, "conf subscriber", t);
            }
        }
    }
}
