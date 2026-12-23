package com.vos.iosbar;

import android.content.Context;

import com.joelau.notifyisland.NotifySettings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.Iterator;
import java.util.Map;

/** 配置备份/恢复与日志查看/导出（对应 Origin AtomicLyric 的同类功能）。 */
final class Tools {
    /** 备份与导出都直接放在手机 Download 目录。 */
    private static final String OUT_DIR = "/storage/emulated/0/Download";
    private static final String DIR = OUT_DIR;
    private static final String LOG = "/sdcard/Download/DSH-Go/iOSBar/island-diag.log";

    private Tools() {}

    /** Android 11+ 读写 Download 里的日志/备份需要「所有文件访问权限」。 */
    static boolean storageReady() {
        try {
            return android.os.Environment.isExternalStorageManager();
        } catch (Throwable t) {
            return false;
        }
    }

    static String backup() {
        try {
            // 没连上 LSPosed 时 Remote.all() 是空的，写出去会是一份空备份，不能报成功
            if (!Remote.ready()) return "未连接到 LSPosed，没有可备份的设置";
            Map<String, String> m = Remote.all();
            JSONObject o = new JSONObject();
            o.put("app", "Vos");
            o.put("time", System.currentTimeMillis());
            JSONObject cfg = new JSONObject();
            for (Map.Entry<String, String> e : m.entrySet()) cfg.put(e.getKey(), e.getValue());
            o.put("config", cfg);
            // 原子岛通知的设置在另一个远程偏好组里，值带类型，单独存一份
            JSONObject ni = new JSONObject();
            for (Map.Entry<String, Object> e : Remote.allTyped(NotifySettings.GROUP).entrySet()) {
                Object v = e.getValue();
                JSONObject item = new JSONObject();
                if (v instanceof Boolean) { item.put("t", "b"); item.put("v", v); }
                else if (v instanceof Integer) { item.put("t", "i"); item.put("v", v); }
                else if (v instanceof Long) { item.put("t", "l"); item.put("v", v); }
                else if (v instanceof Float) { item.put("t", "f"); item.put("v", v); }
                else if (v instanceof java.util.Set) {
                    item.put("t", "set");
                    JSONArray arr = new JSONArray();
                    for (Object o2 : (java.util.Set<?>) v) arr.put(String.valueOf(o2));
                    item.put("v", arr);
                } else { item.put("t", "s"); item.put("v", String.valueOf(v)); }
                ni.put(e.getKey(), item);
            }
            o.put("notify_island", ni);
            File dir = new File(DIR);
            dir.mkdirs();
            String name = OUT_DIR + "/vos-backup-" + System.currentTimeMillis() + ".json";
            FileOutputStream fos = new FileOutputStream(name);
            fos.write(o.toString(2).getBytes("UTF-8"));
            fos.close();
            Remote.put("vos_last_backup", name);
            return name;
        } catch (Throwable t) {
            return "备份失败：" + t;
        }
    }

    static String restoreLatest() {
        try {
            if (!Remote.ready()) return "未连接到 LSPosed，未写入任何设置";
            String path = Remote.get("vos_last_backup", "");
            File f = path.isEmpty() ? null : new File(path);
            if (f == null || !f.exists()) {
                File[] all = new File(OUT_DIR).listFiles((d, n) ->
                        n.startsWith("vos-backup-") && n.endsWith(".json"));
                if (all != null && all.length > 0) {
                    java.util.Arrays.sort(all);
                    f = all[all.length - 1];
                }
            }
            if (f == null || !f.exists()) return "没有找到备份文件";
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new FileReader(f));
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            JSONObject o = new JSONObject(sb.toString());
            JSONObject cfg = o.optJSONObject("config");
            if (cfg == null) return "备份文件格式不对";
            java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<>();
            Iterator<String> it = cfg.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, cfg.optString(k, ""));
            }
            int n = Remote.putAll(m);
            if (n < 0) return "未连接到 LSPosed，未写入任何设置";
            int n2 = 0;
            JSONObject ni = o.optJSONObject("notify_island");
            if (ni != null) {
                java.util.LinkedHashMap<String, Object> typed = new java.util.LinkedHashMap<>();
                Iterator<String> it2 = ni.keys();
                while (it2.hasNext()) {
                    String k = it2.next();
                    JSONObject item = ni.optJSONObject(k);
                    if (item == null) continue;
                    String t = item.optString("t", "s");
                    Object v;
                    if ("b".equals(t)) v = item.optBoolean("v");
                    else if ("i".equals(t)) v = item.optInt("v");
                    else if ("l".equals(t)) v = item.optLong("v");
                    else if ("f".equals(t)) v = (float) item.optDouble("v");
                    else if ("set".equals(t)) {
                        java.util.HashSet<String> set = new java.util.HashSet<>();
                        JSONArray arr = item.optJSONArray("v");
                        if (arr != null) for (int i = 0; i < arr.length(); i++) set.add(arr.optString(i));
                        v = set;
                    } else v = item.optString("v", "");
                    typed.put(k, v);
                }
                n2 = Remote.putAllTyped(NotifySettings.GROUP, typed);
                if (n2 > 0) NotifySettings.reloadFromRemote();
            }
            return "已恢复 " + (n + Math.max(0, n2)) + " 项（" + f.getName() + "）";
        } catch (Throwable t) {
            return "恢复失败：" + t;
        }
    }

    static String tailLog(int lines) {
        try {
            File f = new File(LOG);
            if (!f.exists()) return "还没有日志文件";
            java.util.ArrayDeque<String> q = new java.util.ArrayDeque<>();
            BufferedReader r = new BufferedReader(new FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                q.addLast(line);
                if (q.size() > lines) q.removeFirst();
            }
            r.close();
            return String.join("\n", q);
        } catch (Throwable t) {
            return "读取日志失败：" + t;
        }
    }

    static String exportLog() {
        try {
            File src = new File(LOG);
            if (!src.exists()) return "还没有日志文件";
            File dir = new File(DIR);
            dir.mkdirs();
            String out = OUT_DIR + "/vos-log-" + System.currentTimeMillis() + ".txt";
            BufferedReader r = new BufferedReader(new FileReader(src));
            FileWriter w = new FileWriter(out);
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                w.write(line);
                w.write('\n');
                n++;
            }
            r.close();
            w.close();
            return "已导出 " + n + " 行：\n" + out;
        } catch (Throwable t) {
            return "导出失败：" + t;
        }
    }
}
