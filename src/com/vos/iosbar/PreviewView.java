package com.vos.iosbar;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

/** A phone-shaped preview card: wallpaper + the rendered status bar. */
public final class PreviewView extends View {
    private BarStyle style;
    private StatusState state;
    private final Typeface tf;
    private final Typeface tfBold;

    public PreviewView(Context c, Typeface tf, Typeface tfBold) {
        super(c);
        this.tf = tf;
        this.tfBold = tfBold;
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }

    /** 设置页用：先初始化模块资源（字体/SF 图标/WiFi/状态图标），再取字体。 */
    public PreviewView(Context c) {
        this(c, ensureSemi(c), ensureBold(c));
    }

    private static Typeface ensureSemi(Context c) {
        ensureAssets(c);
        return Fonts.semibold(c);
    }

    private static Typeface ensureBold(Context c) {
        ensureAssets(c);
        return Fonts.bold(c);
    }

    private static void ensureAssets(Context c) {
        try {
            Context app = c.getApplicationContext();
            ModuleAssets.ensure(app != null ? app : c);
        } catch (Throwable ignored) {
        }
    }

    public void setStyle(BarStyle s) {
        style = s;
        invalidate();
    }

    public void setState(StatusState s) {
        state = s;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (style == null || state == null) return;
        // 预览与 SystemUI 共用 Conf/BarRenderer：从设置端偏好读取图标开关与字重。
        int iconMask = 0;
        if (Conf.flag("sys_mute", true)) iconMask |= 1;
        if (Conf.flag("sys_headphones", true)) iconMask |= 2;
        if (Conf.flag("sys_alarm", false)) iconMask |= 4;
        if (Conf.flag("sys_rotation", false)) iconMask |= 8;
        if (Conf.flag("sys_dnd", false)) iconMask |= 16;
        if (Conf.flag("sys_vpn", true)) iconMask |= 32;
        style.sysIconMask = iconMask;
        int clockWeight = Conf.number("sb_clock_weight", 0, 0, 900);
        style.clockTf = clockWeight >= 100 ? Fonts.variable(getContext(), clockWeight) : null;
        int batteryWeight = Conf.number("battery_weight", 0, 0, 900);
        style.batteryTf = batteryWeight >= 300 ? Fonts.variable(getContext(), batteryWeight) : null;

        float w = getWidth();
        float h = getHeight();
        float r = 24f * getResources().getDisplayMetrics().density;

        Path clip = new Path();
        clip.addRoundRect(new RectF(0, 0, w, h), r, r, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xFF0C172B, 0xFF2B2450, 0xFF7A3F63, 0xFFC57A52},
                new float[]{0f, 0.42f, 0.74f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, p);
        p.setShader(null);

        drawGlow(canvas, w * 0.18f, h * 0.34f, w * 0.30f, 0x3359A7FF);
        drawGlow(canvas, w * 0.86f, h * 0.18f, w * 0.26f, 0x33FF8A5B);
        drawGlow(canvas, w * 0.74f, h * 0.78f, w * 0.34f, 0x2AFFFFFF);

        BarRenderer.drawBar(canvas, w, style, state, tf, tfBold);

        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(tf);
        tp.setColor(0xFFFFFFFF);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(54f * style.u * 0.92f);
        tp.setShadowLayer(12f * style.u, 0, 4f * style.u, 0x33000000);
        canvas.drawText(state.time, w / 2f, h * 0.70f, tp);
        tp.clearShadowLayer();
        tp.setTextSize(12.5f * style.u);
        tp.setColor(0xCCFFFFFF);
        canvas.drawText(state.date, w / 2f, h * 0.70f + 22f * style.u, tp);

        p.setColor(0x66FFFFFF);
        float iw = 120f * style.u * 0.9f;
        canvas.drawRoundRect(new RectF(w / 2f - iw / 2f, h - 9f * style.u,
                w / 2f + iw / 2f, h - 4f * style.u), 3f * style.u, 3f * style.u, p);

        canvas.restore();
    }

    private void drawGlow(Canvas c, float x, float y, float radius, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(x, y, radius,
                new int[]{color, color & 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, radius, p);
    }
}
