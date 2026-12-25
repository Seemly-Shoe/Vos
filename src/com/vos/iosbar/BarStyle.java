package com.vos.iosbar;

import android.graphics.RectF;

/** Geometry for one render pass. All metric constants are in iOS points; u is one point in pixels. */
public final class BarStyle {
    public float u;
    public float barH;
    public boolean netType;
    public boolean darkIcons;
    public int bgMode;     // 0 transparent, 1 top gradient, 2 solid
    public int fgColor;    // 0 = pick from darkIcons
    public float insetLeft, insetRight; // host padding inside the screen
    public float contentCenterY;         // 0 = derive from height
    public float timeX;                  // 0 = default iOS inset
    public int sysIconMask;              // bit mask for optional status icons
    public RectF avoid;                  // dynamic-island occlusion rect, or null
    public boolean rightOnly;            // lock screen: draw right icons only
    public String carrier;               // lock screen carrier label
    public float timeAlpha = 1f;
    public android.graphics.Typeface batteryTf;   // 电量数字的字重，null = 跟时钟一致
    public android.graphics.Typeface clockTf;     // 时钟字重，null = 现有 SF Pro Bold
    public String debug = "";         // fades out while the shade takes over
    // v4.36 真实控制中心顶部行（header 模式）：默认 false/空 → 旧渲染逐像素不变
    public boolean ios26Header = false;
    public String dateText = "";      // 非空时替代 st.time，如 "12/26 周六 冬月十八"
    public String carrierText = "";   // 右上运营商，如 "中国移动HD"

    public static BarStyle ofStatusBar(float heightPx, boolean netType,
                                       int bgMode, int fgColor, boolean dark) {
        BarStyle s = new BarStyle();
        s.barH = Math.max(1f, heightPx);
        s.u = s.barH / 54f;
        s.netType = netType;
        s.bgMode = bgMode;
        s.fgColor = fgColor;
        s.darkIcons = dark;
        return s;
    }

    public static BarStyle ofPreview(float density, boolean netType, boolean dark) {
        BarStyle s = new BarStyle();
        s.u = density;
        s.barH = 54f * density;
        s.netType = netType;
        s.bgMode = 0;
        s.fgColor = dark ? 0xFF000000 : 0xFFFFFFFF;
        s.darkIcons = dark;
        return s;
    }
}
