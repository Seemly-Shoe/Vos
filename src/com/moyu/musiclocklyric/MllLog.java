package com.moyu.musiclocklyric;

import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 同时写 logcat 与 /sdcard/Download/DSH-Go/iOSBar/music-lock.log，便于真机排查。 */
final class MllLog {
    private static final String PATH = "/sdcard/Download/DSH-Go/iOSBar/music-lock.log";
    private static final SimpleDateFormat HMS = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    private MllLog() {}

    static void i(String tag, String msg) {
        Log.i(tag, msg);
        write("I/" + tag + " " + msg);
    }

    static void w(String tag, String msg) {
        Log.w(tag, msg);
        write("W/" + tag + " " + msg);
    }

    static void w(String tag, String msg, Throwable t) {
        Log.w(tag, msg, t);
        write("W/" + tag + " " + msg + " | " + stack(t));
    }

    static void e(String tag, String msg) {
        Log.e(tag, msg);
        write("E/" + tag + " " + msg);
    }

    static void e(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        write("E/" + tag + " " + msg + " | " + stack(t));
    }

    private static String stack(Throwable t) {
        if (t == null) return "";
        String s = Log.getStackTraceString(t);
        if (s.length() > 1200) s = s.substring(0, 1200) + "...";
        return s.replace('\n', ' ');
    }

    private static synchronized void write(String line) {
        try {
            File f = new File(PATH);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            if (f.length() > MAX_BYTES) {
                File old = new File(PATH + ".old");
                if (old.exists()) old.delete();
                f.renameTo(old);
            }
            FileWriter w = new FileWriter(f, true);
            w.write(HMS.format(new Date()) + " " + line + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }
}
