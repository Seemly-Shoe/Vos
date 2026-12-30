package com.moyu.musiclocklyric;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

/* JADX INFO: compiled from: r8-map-id-37a63cae508cd72be63d46989e4aaf5f3b87968932111ff21dbd53e758232175 */
/* JADX INFO: loaded from: classes.dex */
public final class VinylArt {
    private static final Paint P = new Paint(7);
    private static final Paint STROKE = new Paint(1);

    private VinylArt() {
    }

    public static float discCenterY(float f, float f2) {
        return Math.max(discRadius(f, f2) + (0.19f * f2) + 8.0f, f2 * 0.305f);
    }

    public static float discRadius(float f, float f2) {
        return Math.min(f * 0.265f, f2 * 0.125f);
    }

    public static void draw(Canvas canvas, float f, float f2, Bitmap bitmap, float f3, float f4) {
        float f5;
        if (canvas == null) {
            return;
        }
        float fDiscRadius = discRadius(f, f2);
        float f6 = f * 0.5f;
        float fDiscCenterY = discCenterY(f, f2);
        Paint paint = P;
        paint.setShader(null);
        Paint.Style style = Paint.Style.FILL;
        paint.setStyle(style);
        paint.setColor(855638016);
        float f7 = f4 * 4.0f;
        float f8 = f4 * 5.0f;
        canvas.drawCircle(f6, fDiscCenterY + f7, fDiscRadius + f8, paint);
        paint.setColor(-15724266);
        canvas.drawCircle(f6, fDiscCenterY, fDiscRadius, paint);
        Paint.Style style2 = Paint.Style.STROKE;
        paint.setStyle(style2);
        Paint paint2 = STROKE;
        paint2.setStyle(style2);
        float f9 = 3.0f * f4;
        paint2.setStrokeWidth(f9);
        paint2.setColor(1728053247);
        float f10 = 1.5f * f4;
        canvas.drawCircle(f6, fDiscCenterY, fDiscRadius - f10, paint2);
        paint.setStyle(style);
        float f11 = fDiscRadius * 0.86f;
        canvas.save();
        Path path = new Path();
        path.addCircle(f6, fDiscCenterY, f11, Path.Direction.CW);
        canvas.clipPath(path);
        if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            f5 = fDiscRadius;
            paint.setShader(new LinearGradient(f6 - f5, fDiscCenterY - f5, f6 + f5, fDiscCenterY + f5, new int[]{-10794086, -13949872, -15592929}, new float[]{0.0f, 0.55f, 1.0f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(f6, fDiscCenterY, f11, paint);
            paint.setShader(null);
            paint.setColor(872415231);
            canvas.drawCircle(f6, fDiscCenterY, 0.55f * f11, paint);
        } else {
            canvas.save();
            canvas.rotate(f3, f6, fDiscCenterY);
            float f12 = f11 * 2.0f;
            float fMax = Math.max(f12 / bitmap.getWidth(), f12 / bitmap.getHeight());
            float width = bitmap.getWidth() * fMax;
            f5 = fDiscRadius;
            float f13 = width * 0.5f;
            float height = bitmap.getHeight() * fMax * 0.5f;
            canvas.drawBitmap(bitmap, new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight()), new RectF(f6 - f13, fDiscCenterY - height, f6 + f13, fDiscCenterY + height), paint);
            canvas.restore();
        }
        paint2.setStyle(style2);
        paint2.setColor(603979776);
        paint2.setStrokeWidth(1.1f * f4);
        int i = 1;
        while (true) {
            Paint paint3 = STROKE;
            if (i > 5) {
                paint3.setColor(553648127);
                paint3.setStrokeWidth(2.2f * f4);
                float f14 = f5 * 0.94f;
                RectF rectF = new RectF(f6 - f14, fDiscCenterY - f14, f6 + f14, f14 + fDiscCenterY);
                canvas.drawArc(rectF, -140.0f, 56.0f, false, paint3);
                canvas.drawArc(rectF, 38.0f, 42.0f, false, paint3);
                Paint paint4 = P;
                paint4.setColor(-434891748);
                canvas.drawCircle(f6, fDiscCenterY, f5 * 0.065f, paint4);
                paint4.setColor(-1447438);
                canvas.drawCircle(f6, fDiscCenterY, f5 * 0.026f, paint4);
                canvas.restore();
                float f15 = (f5 * 1.08f) + f6;
                float f16 = fDiscCenterY - f11;
                float f17 = (1.24f * f5) + f6;
                float f18 = 0.32f * f5;
                float f19 = fDiscCenterY - f18;
                float f20 = (0.88f * f5) + f6;
                float f21 = fDiscCenterY + f18;
                paint3.setStyle(Paint.Style.STROKE);
                paint3.setStrokeCap(Paint.Cap.ROUND);
                paint3.setStrokeWidth(f8);
                paint3.setColor(-419430401);
                Path path2 = new Path();
                path2.moveTo(f15, f16);
                path2.quadTo((8.0f * f4) + f17, (f16 + f19) * 0.5f, f17, f19);
                path2.lineTo(f20, f21);
                canvas.drawPath(path2, paint3);
                paint4.setColor(-14869212);
                canvas.save();
                canvas.rotate(-30.0f, f20, f21);
                canvas.drawRoundRect(new RectF(f20 - (9.0f * f4), f21 - f8, (11.0f * f4) + f20, (7.0f * f4) + f21), f9, f9, paint4);
                paint4.setColor(-7697770);
                canvas.drawRoundRect(new RectF(f20 - f8, f21 - (2.5f * f4), f20 + f7, (f4 * 2.0f) + f21), f10, f10, paint4);
                canvas.restore();
                paint4.setColor(-15263971);
                canvas.drawCircle(f15, f16, 13.0f * f4, paint4);
                paint4.setColor(-1513233);
                canvas.drawCircle(f15, f16, 6.0f * f4, paint4);
                paint4.setColor(-14013901);
                canvas.drawCircle(f15, f16, 2.6f * f4, paint4);
                return;
            }
            canvas.drawCircle(f6, fDiscCenterY, ((i / 5.0f) * (f5 - f11) * 0.9f) + f11, paint3);
            i++;
        }
    }
}
