package com.vos.iosbar;

import android.content.Context;
import android.graphics.Typeface;

/**
 * 供参考控制中心（合并进同一 dex 的 com.doubao.hidecelltype.* 类）使用字体入口：
 * 控制中心自绘页面 / 七合一编辑页的文字统一用我们的 iOS 风格字体（SF / Inter），
 * 加载失败回退系统字体。
 */
public final class CcFonts {
    private CcFonts() {}

    public static Typeface bold(Context c) {
        try {
            return Fonts.bold(c);
        } catch (Throwable t) {
            return Typeface.DEFAULT_BOLD;
        }
    }

    public static Typeface semibold(Context c) {
        try {
            return Fonts.semibold(c);
        } catch (Throwable t) {
            return Typeface.DEFAULT_BOLD;
        }
    }

    public static Typeface regular(Context c) {
        try {
            return Fonts.variable(c, 400);
        } catch (Throwable t) {
            return Typeface.DEFAULT;
        }
    }
}
