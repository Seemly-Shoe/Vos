package com.vos.iosbar;

/** LiquidVivo 移植代码日志桥：写入 island-diag.log，前缀 LV，便于真机核对面板玻璃是否命中。 */
public final class LvLogBridge {
    private LvLogBridge() {}

    public static void always(String s) {
        try {
            IslandGlass.always("LV " + s);
        } catch (Throwable ignored) {
        }
    }
}
