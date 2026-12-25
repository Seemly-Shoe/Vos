package com.vos.iosbar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.util.LruCache;

import java.io.InputStream;
import java.util.Locale;

/** iOS-style replacements for the system status icons (mute, alarm, rotation...). */
final class StatusAssets {
    static final String SILENT = "silent";
    static final String VIBRATE = "vibrate";
    static final String ALARM = "alarm";
    static final String HEADPHONES = "headphones";
    static final String ROTATION = "rotation";
    static final String DND = "dnd";
    static final String VPN = "vpn";
    static final String BT = "bt";
    static final String HOTSPOT = "hotspot";

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(16);

    private StatusAssets() {}

    static float aspect(String name) {
        Bitmap b = get(name, 0xFFFFFFFF);
        if (b == null || b.getHeight() == 0) return 1f;
        return (float) b.getWidth() / b.getHeight();
    }

    static boolean draw(Canvas c, String name, RectF box, int color) {
        Bitmap b = get(name, color);
        if (b == null) return false;
        float scale = Math.min(box.width() / b.getWidth(), box.height() / b.getHeight());
        float w = b.getWidth() * scale;
        float h = b.getHeight() * scale;
        float l = box.centerX() - w / 2f;
        float t = box.centerY() - h / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(b, null, new RectF(l, t, l + w, t + h), p);
        return true;
    }

    private static Bitmap cropAlpha(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) > 8) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0 || maxY < 0) return b;
        return Bitmap.createBitmap(b, minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static Bitmap get(String name, int color) {
        String key = name + ":" + Integer.toHexString(color);
        Bitmap cached = CACHE.get(key);
        if (cached != null) return cached;
        String path = String.format(Locale.US, "assets/status/%s.png", name);
        try {
            InputStream in = ModuleAssets.open(path);
            if (in == null) return null;
            Bitmap b = BitmapFactory.decodeStream(in);
            in.close();
            if (b != null) {
                b = cropAlpha(b);
                CACHE.put(key, b);
            }
            return b;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
