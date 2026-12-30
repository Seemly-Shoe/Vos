package com.moyu.musiclocklyric;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 音乐锁屏全屏模糊背景：捕获专辑封面 → 复制一份自有位图（原生 copyBitmap 会被回收，不能直接持有）
 * → 后台生成低分辨率整屏底图（完整封面居中 + 上下边缘色带延伸，保留封面构图）→ 3 次可分离盒式模糊
 * → 由歌词覆盖层在全屏音乐锁屏内整屏绘制，完整盖住原生大封面与原生渐变色层，
 * 实现“整屏专辑封面模糊 + 取消原封面显示”。
 */
public final class CoverBackground {
    private static final Object LOCK = new Object();
    private static volatile Bitmap source;
    private static volatile int sourceVer = 0;
    private static volatile Bitmap blurred;
    private static volatile int builtVer = -1;
    private static volatile int builtStrength = -1;
    private static volatile int builtW = 0;
    private static volatile int builtH = 0;
    private static volatile int lastW = 0;
    private static volatile int lastH = 0;
    private static volatile boolean building = false;
    private static volatile boolean aod = false;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MLL-CoverBlur");
        t.setDaemon(true);
        return t;
    });
    private static final Paint SMOOTH = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private static final Paint FALLBACK = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static WeakReference<View> targetRef = new WeakReference<>(null);
    private static int scrimW = 0, scrimH = 0;
    private static final Paint TOP_SCRIM = new Paint();
    private static final Paint BOTTOM_SCRIM = new Paint();
    private static final Paint LYRIC_SCRIM = new Paint(Paint.ANTI_ALIAS_FLAG);

    private CoverBackground() {}

    /** 是否由本模块接管全屏音乐锁屏背景：总开关开启 + 全屏模糊开启（AOD 下同样保持接管，避免退回原生封面）。 */
    public static boolean shouldReplace() {
        return XConfig.enabled && XConfig.blurBg;
    }

    public static boolean isAod() {
        return aod;
    }

    public static void setAod(boolean on) {
        // 记录 AOD 状态并通知歌词层：进入 AOD 释放常亮并切换到 AOD 刷新节奏，退出 AOD 恢复常亮与 60fps。
        aod = on;
        MAIN.post(() -> {
            View v = targetRef.get();
            if (v instanceof LyricOverlayView) {
                try { ((LyricOverlayView) v).onAodChanged(); } catch (Throwable ignored) {}
            }
            if (v != null) {
                try { v.invalidate(); } catch (Throwable ignored) {}
            }
        });
    }

    /** 设置重绘宿主（LyricOverlayView：先画全屏模糊背景，再画歌词）。 */
    public static void setHost(View v) {
        if (v != null) targetRef = new WeakReference<>(v);
    }

    /**
     * 捕获到专辑封面（来自 AlbumBlurView.updateBitmap style == 1）。
     * 原生 AlbumBlurView 会在 releaseCacheBitmap 时 recycle copyBitmap，因此这里必须立刻复制一份自有位图。
     */
    public static Bitmap cover() { return source; }

    private static int vinylColor = 0xFF141414;
    private static int vinylColorVer = -1;

    /** Vinyl 布局：专辑主色纯色背景（取封面平均色），可叠 29% 压暗。 */
    public static void drawVinylSolid(Canvas canvas, int w, int h, boolean dim) {
        Bitmap src = source;
        if (src != null && !src.isRecycled() && vinylColorVer != sourceVer) {
            try {
                Bitmap tiny = Bitmap.createScaledBitmap(src, 16, 16, false);
                long r = 0, g = 0, b = 0; int n = 0;
                for (int y = 0; y < tiny.getHeight(); y++) for (int x = 0; x < tiny.getWidth(); x++) {
                    int c = tiny.getPixel(x, y); r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
                }
                if (tiny != src) tiny.recycle();
                if (n > 0) { vinylColor = 0xFF000000 | ((int)(r/n) << 16) | ((int)(g/n) << 8) | (int)(b/n); vinylColorVer = sourceVer; }
            } catch (Throwable ignored) { }
        }
        canvas.drawColor(vinylColor);
        if (dim) canvas.drawColor(0x4D000000);
    }

    public static void onCover(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        Bitmap own;
        try {
            own = bmp.copy(Bitmap.Config.ARGB_8888, false);
        } catch (Throwable t) {
            return;
        }
        if (own == null || own.isRecycled()) return;
        synchronized (LOCK) {
            source = own;
            sourceVer++;
        }
        int w = lastW, h = lastH;
        if (w > 0 && h > 0) requestBuild(w, h);
        invalidateTarget();
    }

    /** 模糊强度 / 尺寸变化时重建。 */
    public static void onConfigChanged() {
        int w = lastW, h = lastH;
        if (w > 0 && h > 0) requestBuild(w, h);
    }

    public static void invalidateTarget() {
        MAIN.post(() -> {
            View v = targetRef.get();
            if (v != null) {
                try { v.invalidate(); } catch (Throwable ignored) {}
            }
        });
    }

    /** 在当前 Canvas 上整屏绘制模糊专辑背景 + 压暗 + 顶部/底部渐变遮罩（不透明）。 */
    public static void draw(Canvas canvas, int w, int h, float density) {
        if (canvas == null || w <= 0 || h <= 0) return;
        Bitmap b = blurred;
        int strength = XConfig.bgStrength;
        if (b == null || builtVer != sourceVer || builtStrength != strength || builtW != w || builtH != h) {
            requestBuild(w, h);
        }
        if (b != null && !b.isRecycled()) {
            canvas.drawBitmap(b, null, new RectF(0f, 0f, w, h), SMOOTH);
        } else {
            canvas.drawColor(0xFF101019);
            ensureFallback(w, h);
            canvas.drawRect(0f, 0f, w, h, FALLBACK);
        }
        int dim = Math.max(0, Math.min(80, XConfig.bgDim));
        if (dim > 0) {
            canvas.drawColor(Color.argb(Math.round(dim * 255f / 100f * 0.85f), 0, 0, 0));
        }
        ensureScrims(w, h);
        canvas.drawRect(0f, 0f, w, h * 0.42f, TOP_SCRIM);
        canvas.drawRect(0f, h * 0.50f, w, h, BOTTOM_SCRIM);
    }

    private static void ensureFallback(int w, int h) {
        // 低对比度深色渐变占位
        FALLBACK.setShader(new LinearGradient(0f, 0f, w * 0.25f, h,
                new int[]{0xFF33305A, 0xFF1B1B2E, 0xFF0C0C14}, null, Shader.TileMode.CLAMP));
    }

    /** 歌词区域柔和暗角：白色歌词叠在明亮封面模糊背景上时也保持清晰（随歌词层显示，关闭歌词后不绘制）。 */
    public static void drawLyricBackdrop(Canvas canvas, int w, int h, int topPct, float density) {
        if (canvas == null || w <= 0 || h <= 0) return;
        float cy = h * Math.max(Keys.TOP_MIN, Math.min(Keys.TOP_MAX, topPct)) / 100f + 185f * density;
        float radius = Math.max(w * 0.86f, h * 0.34f);
        LYRIC_SCRIM.setShader(new android.graphics.RadialGradient(w * 0.5f, cy, radius,
                new int[]{0x59000000, 0x30000000, 0x00000000},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, LYRIC_SCRIM);
    }

    private static void ensureScrims(int w, int h) {
        if (w == scrimW && h == scrimH) return;
        scrimW = w;
        scrimH = h;
        float topEnd = h * 0.42f;
        TOP_SCRIM.setShader(new LinearGradient(0f, 0f, 0f, topEnd,
                new int[]{0xB0000000, 0x59000000, 0x00000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        float bottomStart = h * 0.50f;
        BOTTOM_SCRIM.setShader(new LinearGradient(0f, bottomStart, 0f, h,
                new int[]{0x00000000, 0x40000000, 0xBF000000},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
    }

    // ------------------------------------------------------------------ 构建

    private static void requestBuild(int w, int h) {
        if (w <= 0 || h <= 0) return;
        synchronized (LOCK) {
            lastW = w;
            lastH = h;
            if (building) return;
            int ver = sourceVer;
            int strength = XConfig.bgStrength;
            if (blurred != null && builtVer == ver && builtStrength == strength && builtW == w && builtH == h) return;
            building = true;
            EXEC.execute(BUILD_TASK);
        }
    }

    private static final Runnable BUILD_TASK = new Runnable() {
        @Override public void run() {
            while (true) {
                Bitmap src;
                int ver, strength, w, h;
                synchronized (LOCK) {
                    src = source;
                    ver = sourceVer;
                    strength = XConfig.bgStrength;
                    w = lastW;
                    h = lastH;
                    if (w <= 0 || h <= 0) {
                        building = false;
                        return;
                    }
                    if (blurred != null && builtVer == ver && builtStrength == strength && builtW == w && builtH == h) {
                        building = false;
                        return;
                    }
                }
                Bitmap out;
                try {
                    out = buildBg(src, w, h, strength);
                } catch (Throwable t) {
                    synchronized (LOCK) { building = false; }
                    invalidateTarget();
                    return;
                }
                synchronized (LOCK) {
                    if (ver == sourceVer && strength == XConfig.bgStrength && w == lastW && h == lastH) {
                        blurred = out;
                        builtVer = ver;
                        builtStrength = strength;
                        builtW = w;
                        builtH = h;
                    }
                }
                invalidateTarget();
                synchronized (LOCK) {
                    if (sourceVer == ver && XConfig.bgStrength == strength && lastW == w && lastH == h) {
                        building = false;
                        return;
                    }
                }
            }
        }
    };

    private static Bitmap buildBg(Bitmap src, int w, int h, int strength) {
        // 低分辨率目标（约屏幕宽度的 1/3.5），模糊后放大回全屏，效果柔和且开销小
        int bh = Math.max(160, Math.min(900, Math.round(360f * h / w)));
        int bw = Math.max(120, Math.round(bh * (w / (float) h)));
        Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0f, 0f, bw * 0.35f, bh,
                    new int[]{0xFF3D3868, 0xFF26243F, 0xFF12121E}, null, Shader.TileMode.CLAMP));
            c.drawRect(0f, 0f, bw, bh, p);
            return out;
        }
        Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        android.graphics.Rect srcRect = new android.graphics.Rect(0, 0, src.getWidth(), src.getHeight());
        if (bh > bw * 1.06f) {
            // 竖屏：完整专辑封面按宽度等比铺在中间（保留完整构图），上下用封面边缘色带延伸铺满整屏。
            // 上下色带取封面顶/底 35% 区域翻转拉伸，接缝处像素与封面边缘严格一致，模糊后无矩形边界；
            // 不再使用 centerCrop 窄条放大（会只剩抽象色块），也不做镜像复制（会出现重复人像，观感怪）。
            float side = bw;
            float top = (bh - side) * 0.42f;
            float bottomSeam = top + side;
            float botH = bh - bottomSeam;
            int srcW = src.getWidth();
            int srcH = src.getHeight();
            int extH = Math.max(1, Math.round(srcH * 0.35f));
            if (top > 0.5f) {
                // 顶部延伸：source 顶部条翻转后拉伸，接缝 y=top 对齐封面第 0 行
                c.save();
                c.clipRect(0f, 0f, bw, top);
                c.translate(0f, top);
                c.scale(1f, -1f);
                c.drawBitmap(src, new android.graphics.Rect(0, 0, srcW, extH),
                        new RectF(0f, 0f, bw, top), bp);
                c.restore();
            }
            c.drawBitmap(src, srcRect, new RectF(0f, top, bw, bottomSeam), bp);
            if (botH > 0.5f) {
                // 底部延伸：source 底部条翻转后拉伸，接缝 y=bottomSeam 对齐封面最后一行
                c.save();
                c.clipRect(0f, bottomSeam, bw, bh);
                c.translate(0f, bh);
                c.scale(1f, -1f);
                c.drawBitmap(src, new android.graphics.Rect(0, srcH - extH, srcW, srcH),
                        new RectF(0f, 0f, bw, botH), bp);
                c.restore();
            }
        } else {
            // 横屏/近方形：centerCrop 铺满
            float scale = Math.max(bw / (float) src.getWidth(), bh / (float) src.getHeight());
            float cw = bw / scale;
            float ch = bh / scale;
            float sl = (src.getWidth() - cw) * 0.5f;
            float st = (src.getHeight() - ch) * 0.42f;
            android.graphics.Rect crop = new android.graphics.Rect(
                    Math.round(sl), Math.round(st), Math.round(sl + cw), Math.round(st + ch));
            c.drawBitmap(src, crop, new RectF(0f, 0f, bw, bh), bp);
        }
        // 模糊半径收敛：0% 清晰、100% 仍然保留封面轮廓与色彩层次（不再糊成一团纯色）
        int radius = Math.round(Math.max(0, Math.min(100, strength)) * 0.09f);
        if (radius > 0) {
            int[] pix = new int[bw * bh];
            out.getPixels(pix, 0, bw, 0, 0, bw, bh);
            blurPixels(pix, bw, bh, radius);
            out.setPixels(pix, 0, bw, 0, 0, bw, bh);
        }
        return out;
    }

    // ------------------------------------------------------------------ 盒式模糊（3 次，可分离）

    static void blurPixels(int[] pix, int w, int h, int radius) {
        if (radius < 1 || w <= 1 || h <= 1) return;
        int rr = Math.max(1, Math.min(radius, Math.min(w, h) / 2));
        int[] tmp = new int[pix.length];
        for (int pass = 0; pass < 3; pass++) {
            blurHorizontal(pix, tmp, w, h, rr);
            blurVertical(tmp, pix, w, h, rr);
        }
    }

    private static void blurHorizontal(int[] in, int[] out, int w, int h, int r) {
        int win = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int base = y * w;
            int rs = 0, gs = 0, bs = 0;
            for (int k = -r; k <= r; k++) {
                int c = in[base + (k < 0 ? 0 : k)];
                rs += (c >> 16) & 255;
                gs += (c >> 8) & 255;
                bs += c & 255;
            }
            for (int x = 0; x < w; x++) {
                out[base + x] = 0xFF000000 | ((rs / win) << 16) | ((gs / win) << 8) | (bs / win);
                int ca = in[base + Math.min(w - 1, x + r + 1)];
                int cr = in[base + Math.max(0, x - r)];
                rs += ((ca >> 16) & 255) - ((cr >> 16) & 255);
                gs += ((ca >> 8) & 255) - ((cr >> 8) & 255);
                bs += (ca & 255) - (cr & 255);
            }
        }
    }

    private static void blurVertical(int[] in, int[] out, int w, int h, int r) {
        int win = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int rs = 0, gs = 0, bs = 0;
            for (int k = -r; k <= r; k++) {
                int c = in[(k < 0 ? 0 : k) * w + x];
                rs += (c >> 16) & 255;
                gs += (c >> 8) & 255;
                bs += c & 255;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = 0xFF000000 | ((rs / win) << 16) | ((gs / win) << 8) | (bs / win);
                int ca = in[Math.min(h - 1, y + r + 1) * w + x];
                int cr = in[Math.max(0, y - r) * w + x];
                rs += ((ca >> 16) & 255) - ((cr >> 16) & 255);
                gs += ((ca >> 8) & 255) - ((cr >> 8) & 255);
                bs += (ca & 255) - (cr & 255);
            }
        }
    }
}