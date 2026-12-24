package com.vos.iosbar;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Opens files from this module's APK inside the SystemUI process.
 *
 * <p>APK assets are not Java class-path resources, so a plain
 * {@code ClassLoader.getResourceAsStream("assets/...")} is not reliable in an
 * LSPosed module.  The module path comes from libxposed and is added to a
 * private AssetManager; the class loader is kept as a last-resort fallback.</p>
 */
final class ModuleAssets {
    private static final String TAG = "iOSBar";
    private static volatile AssetManager assets;
    private static volatile ZipFile zip;

    private ModuleAssets() {}

    static void init(ApplicationInfo info) {
        if (info == null || info.sourceDir == null) return;
        try {
            zip = new ZipFile(info.sourceDir);
        } catch (Throwable t) {
            Log.w(TAG, "module zip unavailable", t);
        }
        try {
            AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
            Method add = AssetManager.class.getMethod("addAssetPath", String.class);
            Object cookie = add.invoke(am, info.sourceDir);
            if (cookie instanceof Integer && (Integer) cookie == 0) {
                Log.w(TAG, "addAssetPath returned 0 for " + info.sourceDir);
                return;
            }
            assets = am;
            Log.i(TAG, "module assets: " + info.sourceDir);
        } catch (Throwable t) {
            Log.w(TAG, "module AssetManager unavailable", t);
        }
    }

    /** 设置进程等未经过 ModuleEntry 的场景：已有资源不覆盖，否则用自身 APK 初始化（AssetManager 失败时 ZipFile 兜底）。 */
    static synchronized void ensure(Context c) {
        if (assets != null || zip != null || c == null) return;
        Context app = c.getApplicationContext();
        ApplicationInfo info = app != null ? app.getApplicationInfo() : c.getApplicationInfo();
        init(info);
    }

    static InputStream open(String path) {
        AssetManager am = assets;
        if (am != null) {
            try {
                return am.open(path);
            } catch (Throwable ignored) {
            }
        }
        ZipFile z = zip;
        if (z != null) {
            try {
                ZipEntry e = z.getEntry(path);
                if (e != null) return z.getInputStream(e);
            } catch (Throwable ignored) {
            }
        }
        InputStream in = ModuleAssets.class.getClassLoader().getResourceAsStream(path);
        if (in != null) return in;
        return ModuleAssets.class.getResourceAsStream("/" + path);
    }
}
