package com.vos.iosbar;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.AudioManager;

import java.util.Locale;

/** Pure canvas renderer shared by SystemUI and the in-app preview. */
public final class BarRenderer {
    static boolean hasBarLyric(boolean rightSide) {
        if (true) return false; // 本版不含歌词
        String place = Conf.get("sb_lyric_place", "off");
        if (!(rightSide ? "battery" : "clock").equals(place)) return false;
        if (!Conf.flag("sb_lyric_playing_only", true) || LyricBridge.playingNow) {
            // 继续判断有没有词
        } else {
            return false;
        }
        if (LyricBridge.islandExpanded
                && android.os.SystemClock.uptimeMillis() - LyricBridge.expandedAt < 2500) return false;
        String cur = LyricBridge.lineNow;
        if (cur != null && !cur.isEmpty()) return true;
        return Conf.flag("sb_lyric_dots", true) && LyricBridge.interludeNow;
    }

    /** 状态栏歌词：位置/长度/字号/双行/换行/逐字/间奏点/遮挡裁切都在这里。 */
    private static void drawBarLyric(Canvas c, Paint p, float width, float cy, float u,
                                     int fg, boolean rightSide) {
        String place = Conf.get("sb_lyric_place", "off");
        if (!(rightSide ? "battery" : "clock").equals(place)) return;
        if (Conf.flag("sb_lyric_playing_only", true) && !LyricBridge.playingNow) return;
        if (LyricBridge.islandExpanded
                && android.os.SystemClock.uptimeMillis() - LyricBridge.expandedAt < 2500) return;
        String cur = LyricBridge.lineNow == null ? "" : LyricBridge.lineNow;
        boolean dots = cur.isEmpty();
        if (dots) {
            if (!Conf.flag("sb_lyric_dots", true) || !LyricBridge.interludeNow) return;
            String[] pat = {"·  ·  ·", "●  ·  ·", "●  ●  ·", "●  ●  ●"};
            cur = pat[(int) ((System.currentTimeMillis() / 420) % 4)];
        }
        p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        p.setTextScaleX(1f);
        p.setTextSize(Conf.number("sb_lyric_size", 14, 10, 22) * u);
        p.setColor(fg);
        p.setTextAlign(rightSide ? Paint.Align.RIGHT : Paint.Align.LEFT);
        float islandL = LyricBridge.islandLeft > 1f ? LyricBridge.islandLeft : width * 0.31f;
        float islandR = LyricBridge.islandRight > 1f ? LyricBridge.islandRight : width * 0.69f;
        float room = rightSide ? (width - 12f * u - (islandR + 6f * u))
                : ((islandL - 6f * u) - 12f * u);
        float avail = Math.min(width * Conf.number("sb_lyric_len", 52, 20, 80) / 100f, Math.max(40f, room));
        String line = clip(p, cur, avail);
        float x = rightSide ? width - 16f * u : 12f * u;
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastSbLog > 1500) {
            lastSbLog = nowMs;
            IslandGlass.always("sblyric side=" + (rightSide ? "R" : "L")
                    + " place=" + place + " w=" + Math.round(width)
                    + " x=" + Math.round(x) + " avail=" + Math.round(avail)
                    + " island=" + Math.round(islandL) + "-" + Math.round(islandR)
                    + " txt=" + (line.length() > 12 ? line.substring(0, 12) : line));
        }
        String prev = Conf.flag("sb_lyric_two", false) ? LyricBridge.prevNow : "";
        if (prev != null && !prev.isEmpty()) {
            float base = p.getTextSize();
            p.setTextSize(base * 0.78f);
            p.setAlpha(140);
            c.drawText(clip(p, prev, avail), x, cy - base * 0.52f - (p.ascent() + p.descent()) / 2f, p);
            p.setAlpha(255);
            p.setTextSize(base);
        }
        float by = cy + (prev != null && !prev.isEmpty() ? p.getTextSize() * 0.42f : 0f)
                - (p.ascent() + p.descent()) / 2f;
        if (false) {
            float tw = p.measureText(line);
            p.setColor((fg & 0x00FFFFFF) | 0x59000000);
            c.drawText(line, x, by, p);
            p.setColor(fg);
            c.save();
            if (rightSide) c.clipRect(x - tw, 0f, x - tw + tw * LyricBridge.ratioNow, cy * 2f);
            else c.clipRect(x, 0f, x + tw * LyricBridge.ratioNow, cy * 2f);
            c.drawText(line, x, by, p);
            c.restore();
        } else {
            c.drawText(line, x, by, p);
        }
    }

    private static String clip(Paint p, String text, float maxW) {
        if (p.measureText(text) <= maxW) return text;
        String s = text;
        while (s.length() > 1 && p.measureText(s + "…") > maxW) {
            s = s.substring(0, s.length() - 1);
        }
        return s + "…";
    }

    static volatile long lastSbLog;
    static volatile long lastClockLog;

    static volatile float lastBatteryFrac;
    static volatile long lastBatteryAt;

    private static final int GREEN = 0xFF34C759;
    private static final int YELLOW = 0xFFFFD60A;
    private static final int RED = 0xFFFF453A;

    private BarRenderer() {}

    public static void drawBar(Canvas c, float width, BarStyle s, StatusState st,
                               Typeface tf, Typeface tfBold) {
        float u = s.u;
        int fg = s.fgColor != 0 ? s.fgColor
                : (s.darkIcons ? 0xFF000000 : 0xFFFFFFFF);
        float cy = s.contentCenterY > 0 ? s.contentCenterY
                : s.barH / 2f + 0.7f * u;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // v4.37 时钟右侧图标布局（sb_side_icons；默认 false → 完全旧输出）。键只在总开关打开时读取。
        boolean sideOn = Conf.flag("sb_side_icons", false);
        boolean sideDnd = false, sideAlarm = false, sideBt = false, sideNet = false;
        boolean sideLoc = false, sideVpn = false;
        float sideGap = 6f * u, sideSpacing = 4f * u, sideScale = 1f, sideY = 0f;
        if (sideOn) {
            sideDnd = Conf.flag("sb_side_dnd", true);
            sideAlarm = Conf.flag("sb_side_alarm", true);
            sideBt = Conf.flag("sb_side_bt", true);
            sideNet = Conf.flag("sb_side_net", false);
            sideLoc = Conf.flag("sb_side_location", false);
            sideVpn = Conf.flag("sb_side_vpn", false);
            sideGap = Conf.number("sb_side_gap", 6, 0, 24) * u;
            sideSpacing = Conf.number("sb_side_spacing", 4, 0, 16) * u;
            sideScale = Conf.number("sb_side_scale", 100, 60, 130) / 100f;
            sideY = Conf.number("sb_side_y", 0, -8, 8) * u;
        }

        if (s.bgMode == 1) {
            p.setShader(new LinearGradient(0, 0, 0, s.barH,
                    0x52000000, 0x00000000, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, width, s.barH, p);
            p.setShader(null);
        } else if (s.bgMode == 2) {
            p.setColor(0xF0000000);
            c.drawRect(0, 0, width, s.barH, p);
        }


        // Time, left side, iOS bold；字号/字重可由 sb_clock_size / sb_clock_weight 调整。
        // v4.36 header 模式：左侧显示 dateText（日期/农历；17u semibold、不压字距），空则回退原时间。
        int clockSize = Conf.number("sb_clock_size", 17, 12, 24);
        String hdrDate = s.ios26Header && s.dateText != null ? s.dateText.trim() : "";
        boolean useDate = !hdrDate.isEmpty();
        p.setTypeface(useDate ? tf : (s.clockTf != null ? s.clockTf : tfBold));
        p.setTextSize(useDate ? 17f * u : clockSize * u);
        p.setTextScaleX(useDate ? 1.0f : 1.046f);
        p.setColor(fg);
        p.setTextAlign(Paint.Align.LEFT);
        boolean clockNoShadow = !"0".equals(Conf.get("clock_no_shadow", "1"));
        if (!s.darkIcons && !clockNoShadow) p.setShadowLayer(2.2f * u, 0f, 0.8f * u, 0x70000000);
        float clockBaseX = s.timeX > 0 ? s.timeX : INSET * u - s.insetLeft;
        if (clockBaseX < 3f * u) clockBaseX = 3f * u;
        // 时间左右移动（dp；只平移左侧时间及定位箭头，岛/右侧不动）
        float timeShift = Conf.number("sb_time_shift", 0, -24, 24) * u;
        float timeX = Math.max(2f * u, clockBaseX + timeShift);
        String leftText = st.time;
        if (useDate) {
            // 给右侧 carrier/图标组预留 140u；日期超宽省略号防重叠（常见日期约 160u 不触发）
            float rightBase = width - INSET * u + s.insetRight
                    - Conf.number("sb_right_shift", 0, 0, 40) * u;
            float maxDateW = Math.max(70f * u, rightBase - 140f * u - timeX);
            leftText = clip(p, hdrDate, maxDateW);
        }
        float timeW = p.measureText(leftText);
        // 灵动岛展开时时间不再直接消失：先往左让，实在放不下就等比缩小到放得下
        float drawX = timeX;
        float clkScale = 1f;
        if (s.avoid != null) {
            float limit = s.avoid.left - 4f * u;
            float minX = 2f * u;
            if (drawX + timeW > limit) drawX = Math.max(minX, limit - timeW);
            if (drawX + timeW > limit) {
                float avail = limit - minX;
                if (avail > 6f * u && timeW > 1f) {
                    clkScale = Math.max(0.75f, avail / timeW);
                    p.setTextSize((useDate ? 17f * u : clockSize * u) * clkScale);
                    timeW = p.measureText(leftText);
                    drawX = Math.max(minX, limit - timeW);
                }
            }
        }
        if (android.os.SystemClock.uptimeMillis() - lastClockLog > 1500) {
            lastClockLog = android.os.SystemClock.uptimeMillis();
            IslandGlass.always("sbclock x=" + Math.round(drawX) + " w=" + Math.round(timeW)
                    + " limit=" + (s.avoid == null ? -1 : Math.round(s.avoid.left))
                    + " scale=" + clkScale + " u=" + (Math.round(u * 100f) / 100f));
        }
        RectF timeRect = new RectF(timeX, cy - 9f * u, timeX + timeW, cy + 9f * u);
        RectF drawRect = new RectF(drawX, cy - 9f * u, drawX + timeW, cy + 9f * u);
        if (s.rightOnly && s.carrier != null && !s.carrier.isEmpty()) {
            p.setTypeface(tfBold);
            float cSize = Conf.number("sb_carrier_size", 16, 10, 22);
            float cShift = Conf.number("sb_carrier_shift", 0, -24, 24) * u;
            p.setTextSize(cSize * u);
            p.setTextScaleX(1f);
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(fg);
            if (!s.darkIcons) p.setShadowLayer(2.2f * u, 0f, 0.8f * u, 0x70000000);
            c.drawText(s.carrier, Math.max(2f * u, clockBaseX + cShift),
                    cy - (p.ascent() + p.descent()) / 2f, p);
            p.clearShadowLayer();
        }
        String lyricLine = "off".equals(Conf.get("sb_lyric_place", "off")) ? "" : LyricBridge.lineNow;
        boolean clockLyric = false && "clock".equals(Conf.get("sb_lyric_place", "off"))
                && lyricLine != null && !lyricLine.isEmpty() && !LyricBridge.islandExpanded;
        if (clockLyric) {
            float f0 = 1f;
            int cfg0 = Conf.number("island_sb_lyric_size", 1, 0, 2);
            if (cfg0 == 0) f0 = 0.86f;
            if (cfg0 == 2) f0 = 1.15f;
            p.setTypeface(tfBold);
            p.setTextSize(14f * u * f0);
            p.setTextScaleX(1f);
            p.setColor(fg);
            p.setTextAlign(Paint.Align.LEFT);
            float maxW = width * 0.52f - timeX;
            String show = clip(p, lyricLine, maxW);
            c.drawText(show, timeX, cy - (p.ascent() + p.descent()) / 2f, p);
            p.clearShadowLayer();
        }
        if (!hasBarLyric(false) && !clockLyric && !s.rightOnly && !avoided(drawRect, s)) {
            int timeA = Math.round(255 * Math.max(0f, Math.min(1f, s.timeAlpha)));
            if (timeA > 4) {
            p.setAlpha(timeA);
            c.drawText(leftText, drawX, cy - (p.ascent() + p.descent()) / 2f, p);
            if (st.locationActive && Conf.flag("sys_location", true) && !(sideOn && sideLoc)
                    && !s.ios26Header) {
                float ah = 6.3f * u; // 12.6pt arrow
                float arrowCx = drawX + timeW + 4f * u + ah;
                RectF loc = new RectF(arrowCx - ah, cy - ah,
                        arrowCx + ah, cy + ah);
                // 箭头放不下就不画，别顶到岛上
                boolean room = s.avoid == null || (arrowCx + ah) <= s.avoid.left - 2f * u;
                if (room) {
                    if (!LocationAssets.draw(c, loc, fg)) {
                        drawLocation(c, arrowCx, cy, u, p);
                    }
                }
            }
            p.setAlpha(255);
            }
        }
        p.clearShadowLayer();
        p.setTextScaleX(1f);

        if (s.debug != null && !s.debug.isEmpty()) {
            Paint dbg = new Paint(Paint.ANTI_ALIAS_FLAG);
            dbg.setColor(0xFFFF0000);
            dbg.setTextSize(8f * u);
            dbg.setTextAlign(Paint.Align.CENTER);
            c.drawText(s.debug, width / 2f, cy + 3f * u, dbg);
        }

        boolean batteryLyric = hasBarLyric(true);

        if (!batteryLyric) {
        // v4.36 header：有 carrier 时图标组整体下移 7u 给 carrier 让行；carrier 空/非 header 时原地。
        boolean hdrMode = s.ios26Header;
        String hdrCarrier = hdrMode && s.carrierText != null ? s.carrierText.trim() : "";
        boolean hdrCarrierOn = hdrMode && !hdrCarrier.isEmpty();
        float rcy = hdrCarrierOn ? cy + 7f * u : cy;
        // Right cluster, right to left: battery, Wi-Fi, signal, 5G.
        // iOS keeps ~30pt on a 393pt-wide screen ≈ 7.6% of the width. Scaled
        // to our 419.3-unit canvas that is 32u on both sides, not a copy of the
        // iPhone's raw point value.
        float right = width - INSET * u + s.insetRight;
        // 右侧图标整体左移（dp，0 = 默认位置）
        float rightShift = Conf.number("sb_right_shift", 0, 0, 40) * u;
        right -= rightShift;
        if (right > width - 2f * u) right = width - 2f * u;
        // v4.36 header：右上运营商 12u 白字，右对齐到 right，位于图标组上方（baseline=cy-11.5u）。
        // 过长裁到约 9 个汉字（108u）并省略号；carrier 矩形与 avoid 相交时跳过；顶部过紧时下移保 1u 边距。
        if (hdrCarrierOn) {
            p.setTypeface(tf);
            p.setTextSize(12f * u);
            p.setTextScaleX(1f);
            p.setTextAlign(Paint.Align.RIGHT);
            p.setColor(fg);
            p.clearShadowLayer();
            float maxCarrierW = Math.min(108f * u, width * 0.42f);
            String showC = clip(p, hdrCarrier, Math.max(12f * u, maxCarrierW));
            float cw = p.measureText(showC);
            float cBase = cy - 11.5f * u;
            float minBase = 1.0f * u - p.ascent();
            if (cBase < minBase) cBase = minBase;
            RectF cRect = new RectF(right - cw, cBase + p.ascent(), right, cBase + p.descent());
            if (!avoided(cRect, s)) {
                c.drawText(showC, right, cBase, p);
            }
            p.clearShadowLayer();
        }
        // 分项缩放/间距（默认 100 / 0 → 与原布局逐像素一致）
        float scBattery = Conf.number("sb_scale_battery", 100, 70, 130) / 100f;
        float scWifi = Conf.number("sb_scale_wifi", 100, 70, 130) / 100f;
        float scSignal = Conf.number("sb_scale_signal", 100, 70, 130) / 100f;
        float scRat = Conf.number("sb_scale_rat", 100, 70, 130) / 100f;
        float gapWB = Conf.number("sb_gap_wifi_battery", 0, -3, 10);
        float gapSW = Conf.number("sb_gap_signal_wifi", 0, -3, 10);
        float bw = 32.4f * u * scBattery;
        float bh = 15.2f * u * scBattery;
        float bx = right - bw;
        if (width > 0f) {
            float frac = bx / width;
            long nowMs = android.os.SystemClock.uptimeMillis();
            if (Math.abs(frac - lastBatteryFrac) > 0.004f && nowMs - lastBatteryAt > 800) {
                lastBatteryFrac = frac;
                lastBatteryAt = nowMs;
                try {
                    Conf.put("sb_battery_frac", String.valueOf(frac));
                } catch (Throwable ignored) {
                }
            }
        }
        RectF battRect = new RectF(bx, rcy - bh / 2f, bx + bw, rcy + bh / 2f);
        if (!avoided(battRect, s)) {
            drawBattery(c, bx, rcy - bh / 2f, u * scBattery, fg, st,
                    s.batteryTf != null ? s.batteryTf : tfBold);
        }

        float cursor = bx;
        float signalLeft = 0f;
        if (st.airplane) {
            // Match the battery height and center the glyph on the same line.
            float planeCx = cursor - 5.5f * u - 7f * 0.93f * u;
            RectF pr = new RectF(planeCx - 8f * u, rcy - 8f * u,
                    planeCx + 8f * u, rcy + 8f * u);
            if (!avoided(pr, s)) {
                drawPlane(c, planeCx, rcy, u, fg);
                // 静音/振动/闹钟等系统图标从飞机左边开始排（以前从电池左边开始，直接叠在飞机上）
                signalLeft = planeCx - 8f * u;
            }
        } else {
            boolean wifiFirst = Conf.flag("sb_wifi_first", false);
            boolean islandHide = Conf.flag("sb_island_hide_signal", false);
            float wh = 14.4f * u * scWifi;
            float ww = st.wifi ? wh * WifiAssets.aspect(st.wifiLevel, s.darkIcons) : 0f;
            // iOS order, right to left: battery, Wi-Fi, 5G, signal. 5G sits
            // to the right of the bars and uses the bold face like the system.
            // v4.35 sb_rat_on_wifi：WiFi 下仍显示 5G/4G/5GA 制式标（默认 false，完全保持旧行为）；
            // 打开后沿用下面 label!=null 的 11u+宽度预留/避让布局，不会与 WiFi 图标重叠。
            // v4.36 header 模式不画 5G/4G 制式文字；默认 false 时条件与旧版逐位一致。
            String label = "";
            if (!hdrMode) {
                label = (s.netType && st.mobileData
                        && (!st.wifi || Conf.flag("sb_rat_on_wifi", false)))
                        ? NetLabel.display(st.netType) : "";
            }
            if (label.isEmpty()) label = null;
            boolean hasSignal = st.simCount > 0 && st.mobileData;
            boolean dual = st.simCount >= 2;
            float cw = (dual ? 25.2f : 22.76f) * u * scSignal;
            float gap = 5.5f;
            float labelW = 0f;
            float labelSize = 13.5f * u * scRat;
            if (hasSignal && label != null) {
                p.setTypeface(tfBold);
                labelW = netLabelWidth(p, label, labelSize);
            }
            // 岛遮挡时隐藏整组（信号 + 网络标 + WiFi），岛收起恢复（开关，默认关）
            boolean hideGroup = false;
            if (islandHide && s.avoid != null) {
                float totalW = (st.wifi ? (5.5f + gapWB) * u + ww : 0f)
                        + (hasSignal ? (label != null ? 11f * u + labelW : gap * u) + cw : 0f);
                if (totalW > 0f) {
                    RectF grp = new RectF(cursor - totalW, rcy - 10f * u, cursor, rcy + 10f * u);
                    hideGroup = RectF.intersects(grp, s.avoid);
                }
            }
            if (!wifiFirst && st.wifi && !hideGroup) {
                float wx = cursor - (5.5f + gapWB) * u - ww;
                RectF wf = new RectF(wx, rcy - wh / 2f, wx + ww, rcy + wh / 2f);
                if (!avoided(wf, s)) {
                    if (!WifiAssets.draw(c, wf, st.wifiLevel, s.darkIcons)) {
                        drawWifi(c, wx, rcy - 5.5f * u * scWifi, u * scWifi, fg, st.wifiLevel);
                    }
                    cursor = wx;
                }
            }
            if (hasSignal && !hideGroup) {
                // With 5G, reserve its width between the bars and the battery.
                // sb_gap_signal_wifi：仅在 WiFi 存在时作用于信号/制式组与 WiFi 的间距（无 WiFi 仍 5.5u）。
                boolean sigHasWifi = st.wifi && !hideGroup;
                float sigGap = sigHasWifi ? (5.5f + gapSW) * u : 5.5f * u;
                float lr = cursor - sigGap;
                // 与旧表达式同序（cursor - gap - labelW - 5.5u），默认值时浮点结果逐位一致
                float rightEdge = label != null
                        ? cursor - sigGap - labelW - 5.5f * u
                        : cursor - sigGap;
                float cx = rightEdge - cw;
                RectF signalRect = new RectF(cx, rcy - 10f * u * scSignal,
                        cx + cw, rcy + 10f * u * scSignal);
                boolean signalDrawn = !avoided(signalRect, s);
                if (signalDrawn) {
                    signalLeft = cx;
                    if (dual) {
                        if (!SignalAssets.drawDual(c, cx, rcy, u * scSignal, st, fg)) {
                            drawCellular(c, cx, rcy, u * scSignal, fg, st);
                        }
                    } else if (!SignalAssets.draw(c, cx, rcy, u * scSignal, st, s.darkIcons)) {
                        drawCellular(c, cx, rcy, u * scSignal, fg, st);
                    }
                }
                if (label != null && signalDrawn) {
                    p.setColor(fg);
                    p.setTextSize(labelSize);
                    p.setTextAlign(Paint.Align.RIGHT);
                    if (!s.darkIcons) p.setShadowLayer(1.8f * u, 0f, 0.6f * u, 0x70000000);
                    RectF labelRect = new RectF(lr - labelW, rcy - 8f * u, lr, rcy + 8f * u);
                    if (!avoided(labelRect, s)) {
                        drawNetLabel(c, p, label, lr, rcy, labelSize, labelW, fg);
                    }
                    p.setTextAlign(Paint.Align.RIGHT);
                    p.setTextSize(labelSize);
                    p.clearShadowLayer();
                }
                if (wifiFirst) cursor = cx;
            }
            if (wifiFirst && st.wifi && !hideGroup) {
                float wx = cursor - (5.5f + gapWB) * u - ww;
                RectF wf = new RectF(wx, rcy - wh / 2f, wx + ww, rcy + wh / 2f);
                if (!avoided(wf, s)) {
                    if (!WifiAssets.draw(c, wf, st.wifiLevel, s.darkIcons)) {
                        drawWifi(c, wx, rcy - 5.5f * u * scWifi, u * scWifi, fg, st.wifiLevel);
                    }
                    cursor = wx;
                }
            }
        }
        float iconRight = signalLeft > 0f ? Math.min(signalLeft, cursor) : cursor;
        // 岛展开时隐藏静音/振动/闹钟/耳机/旋转/勿扰/VPN 等小图标（sb_island_hide_icons，默认关；
        // 不影响信号/WiFi/5G，现有 sb_island_hide_signal 独立保留）。
        boolean hideIcons = Conf.flag("sb_island_hide_icons", false) && s.avoid != null;
        // v4.37：side 选中的位从右侧 mask 排除（避免重复）；sb_side_* 关闭时保留原 sys_* 行为。
        // 蓝牙位 2 仅在蓝牙音频（headsetBt）被侧边接管时排除；有线耳机仍留在右侧，不丢图标。
        int iconMask = s.sysIconMask;
        if (sideOn) {
            if (sideDnd) iconMask &= ~16;
            if (sideAlarm) iconMask &= ~4;
            if (sideVpn) iconMask &= ~32;
            if (sideBt && st.headsetBt) iconMask &= ~2;
        }
        float statusLeft = iconRight;
        if (!hideIcons) {
            statusLeft = drawStatusIcons(c, iconRight, rcy, u, fg, st, iconMask, s.avoid);
        }
        // v4.37 时钟右侧图标组：时间/日期结束 x + gap；从左到右 勿扰→闹钟→蓝牙→网速→定位→VPN；
        // 不越过右侧图标区（statusLeft），岛遮挡/空间不足时截断；默认 sideOn=false 不执行。
        if (sideOn && !s.rightOnly && s.timeAlpha > 0.05f) {
            boolean leftArrow = st.locationActive && Conf.flag("sys_location", true)
                    && !(sideOn && sideLoc) && !s.ios26Header;
            float arrowW = 0f;
            if (leftArrow && !avoided(drawRect, s)) arrowW = (4f + 12.6f) * u;
            float sideStart = drawX + timeW + arrowW + sideGap;
            drawSideIcons(c, p, tf, fg, u, cy + sideY, sideStart, statusLeft, s, st,
                    sideDnd, sideAlarm, sideBt, sideNet, sideLoc, sideVpn,
                    sideSpacing, sideScale);
        }
        }
    }

    /**
     * Status-bar side inset in design units. 36u ≈ 8.6% of the screen width
     * (103px at 1216 wide) — iOS sits at 7.6–8%, the wider value looks better
     * next to our slightly larger icons.
     */
    static final float INSET = 36f;

    // 5GA: full-size "5G" + baseline-aligned small "A" (72% size, 3% em gap).
    static final float FIVE_GA_SUB_SCALE = 0.72f;
    static final float FIVE_GA_GAP_RATIO = 0.03f;

    static boolean isFiveGa(String v) {
        return "5GA".equalsIgnoreCase(v) || "5G-A".equalsIgnoreCase(v);
    }

    /**
     * Width of a network label; the draw path below uses the same proportions,
     * and the signal/battery gap reserves exactly this width.
     */
    static float netLabelWidth(Paint p, String v, float size) {
        if (v == null) return 0f;
        p.setTextSize(size);
        if (!isFiveGa(v)) return p.measureText(v);
        float wMain = p.measureText("5G");
        p.setTextSize(size * FIVE_GA_SUB_SCALE);
        float wSub = p.measureText("A");
        p.setTextSize(size);
        return wMain + size * FIVE_GA_GAP_RATIO + wSub;
    }

    /** Right-aligned label ending at {@code right}; 5GA splits into "5G" + small "A". */
    private static void drawNetLabel(Canvas c, Paint p, String v, float right, float cy,
                                     float size, float labelW, int fg) {
        p.setColor(fg);
        if (!isFiveGa(v)) {
            p.setTextSize(size);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(v, right, cy - (p.ascent() + p.descent()) / 2f, p);
            return;
        }
        p.setTextSize(size);
        float wMain = p.measureText("5G");
        float baseY = cy - (p.ascent() + p.descent()) / 2f;
        float startX = right - labelW;
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText("5G", startX, baseY, p);
        p.setTextSize(size * FIVE_GA_SUB_SCALE);
        c.drawText("A", startX + wMain + size * FIVE_GA_GAP_RATIO, baseY, p);
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.RIGHT);
    }

    private static boolean avoided(RectF r, BarStyle s) {
        return s.avoid != null && RectF.intersects(r, s.avoid);
    }

    /** 画右侧小图标；返回最左图标再往左的间距边界（用于 v4.37 侧边组不越界）。 */
    private static float drawStatusIcons(Canvas c, float right, float cy, float u,
                                        int fg, StatusState st, int mask, RectF avoid) {
        // Same top/bottom as the 14.48pt battery and 14.4pt Wi-Fi; widths
        // follow each glyph's aspect ratio so nothing looks squashed.
        float size = 14.4f * u;
        float gap = 5.5f * u;
        right -= 5.5f * u;
        // v4.35 热点链环图标（默认开；spot 不常开，开启时直接可见）；随 fg 着色、走 avoid/间距；
        // 由 drawStatusIcons 统一绘制，所以 sb_island_hide_icons 岛展开时也会一起隐藏。
        if (st.hotspot && Conf.flag("sb_hotspot_icon", true)) {
            right = statusIcon(c, StatusAssets.HOTSPOT, right, size, gap, cy, fg, avoid);
        }
        if ((mask & 16) != 0 && st.dnd) {
            right = statusIcon(c, StatusAssets.DND, right, size, gap, cy, fg, avoid);
        }
        if ((mask & 8) != 0 && st.rotationLocked) {
            right = statusIcon(c, StatusAssets.ROTATION, right, size, gap, cy, fg, avoid);
        }
        if ((mask & 2) != 0 && st.headphones) {
            // 蓝牙耳机：有合法电量画 bt_XX（5% 一档），无电量画 bt.png（无电量图标）；
            // 仅有线耳机（headphones 但非 headsetBt）画 headphones.png。
            if (st.headsetBt) {
                int b = st.headsetBattery;
                if (b >= 0 && b <= 100) {
                    int lv = clamp(b, 5, 100);
                    int q = Math.max(5, Math.min(100, Math.round(lv / 5f) * 5));
                    String name = String.format(Locale.US, "bt_%02d", q);
                    right = statusIcon(c, name, right, size, gap, cy, fg, avoid);
                } else {
                    right = statusIcon(c, StatusAssets.BT, right, size, gap, cy, fg, avoid);
                }
            } else {
                right = statusIcon(c, StatusAssets.HEADPHONES, right, size, gap, cy, fg, avoid);
            }
        }
        if ((mask & 4) != 0 && st.alarm) {
            right = statusIcon(c, StatusAssets.ALARM, right, size, gap, cy, fg, avoid);
        }
        if ((mask & 1) != 0) {
            if (st.ringer == AudioManager.RINGER_MODE_SILENT) {
                right = statusIcon(c, StatusAssets.SILENT, right, size, gap, cy, fg, avoid);
            } else if (st.ringer == AudioManager.RINGER_MODE_VIBRATE) {
                right = statusIcon(c, StatusAssets.VIBRATE, right, size, gap, cy, fg, avoid);
            }
        }
        if ((mask & 32) != 0 && st.vpn) {
            right = statusIcon(c, StatusAssets.VPN, right, size, gap, cy, fg, avoid);
        }
        return right;
    }

    private static float statusIcon(Canvas c, String name, float right, float size,
                                    float gap, float cy, int fg, RectF avoid) {
        float h = size;
        float w = h * StatusAssets.aspect(name);
        if (w < h * 0.45f) w = h * 0.45f;
        float left = right - w;
        float top = cy - h / 2f;
        RectF box = new RectF(left, top, left + w, top + h);
        if (avoid == null || !RectF.intersects(box, avoid)) {
            StatusAssets.draw(c, name, box, fg);
        }
        return left - gap;
    }

    // ------------------------------------------------------------------ v4.37 side icons (after clock/date)

    private static boolean sideHideAll(BarStyle s) {
        return Conf.flag("sb_island_hide_icons", false) && s.avoid != null;
    }

    private static float sideIcon(Canvas c, String name, float x, float limitX, float cy,
                                  float h, float spacing, int fg, BarStyle s) {
        float w = h * StatusAssets.aspect(name);
        if (w < h * 0.45f) w = h * 0.45f;
        float right = x + w;
        if (right > limitX + 0.01f) return Float.NaN;
        RectF box = new RectF(x, cy - h / 2f, right, cy + h / 2f);
        if (s.avoid != null && RectF.intersects(box, s.avoid)) return Float.NaN;
        StatusAssets.draw(c, name, box, fg);
        return right + spacing;
    }

    private static void drawSideIcons(Canvas c, Paint p, Typeface tf, int fg, float u,
                                      float cy, float startX, float limitX, BarStyle s,
                                      StatusState st,
                                      boolean useDnd, boolean useAlarm, boolean useBt,
                                      boolean useNet, boolean useLoc, boolean useVpn,
                                      float spacing, float scale) {
        if (startX >= limitX - 0.5f) return;
        if (sideHideAll(s)) return; // 岛展开隐藏小图标开启时整组隐藏
        float x = startX;
        float h = 14.4f * u * scale;

        // 1) 勿扰
        if (useDnd && st.dnd) {
            x = sideIcon(c, StatusAssets.DND, x, limitX, cy, h, spacing, fg, s);
            if (Float.isNaN(x)) return;
        }
        // 2) 闹钟
        if (useAlarm && st.alarm) {
            x = sideIcon(c, StatusAssets.ALARM, x, limitX, cy, h, spacing, fg, s);
            if (Float.isNaN(x)) return;
        }
        // 3) 蓝牙（开启或连接时显示；有耳机电量用 bt_XX，否则 bt）
        if (useBt && (st.btOn || st.btConnected)) {
            String btn = StatusAssets.BT;
            if (st.headsetBt) {
                int b = st.headsetBattery;
                if (b >= 0 && b <= 100) {
                    int lv = clamp(b, 5, 100);
                    int q = Math.max(5, Math.min(100, Math.round(lv / 5f) * 5));
                    btn = String.format(Locale.US, "bt_%02d", q);
                }
            }
            x = sideIcon(c, btn, x, limitX, cy, h, spacing, fg, s);
            if (Float.isNaN(x)) return;
        }
        // 4) 网速文字（约 10.5u semibold；0 时显示 0K/s）
        if (useNet) {
            String txt = st.netSpeed == null || st.netSpeed.isEmpty() ? "0K/s" : st.netSpeed;
            p.setTypeface(tf);
            p.setTextSize(10.5f * u * scale);
            p.setTextScaleX(1f);
            p.setColor(fg);
            p.setTextAlign(Paint.Align.LEFT);
            p.setAlpha(255);
            p.clearShadowLayer();
            float tw = p.measureText(txt);
            float right = x + tw;
            if (right > limitX + 0.01f) return;
            float vh = 6.0f * u * scale;
            RectF box = new RectF(x, cy - vh, right, cy + vh);
            if (s.avoid != null && RectF.intersects(box, s.avoid)) return;
            float base = cy - (p.ascent() + p.descent()) / 2f;
            c.drawText(txt, x, base, p);
            x = right + spacing;
            if (x >= limitX - 0.5f) return;
        }
        // 5) 定位箭头（复用 LocationAssets / 自绘箭头；启用 side_location 时已抑制左侧原箭头）
        if (useLoc && st.locationActive) {
            float ah = 6.3f * u * scale;
            float right = x + 2f * ah;
            if (right > limitX + 0.01f) return;
            RectF box = new RectF(x, cy - ah, right, cy + ah);
            if (s.avoid != null && RectF.intersects(box, s.avoid)) return;
            if (!LocationAssets.draw(c, box, fg)) {
                p.setColor(fg);
                p.setAlpha(255);
                p.clearShadowLayer();
                drawLocation(c, x + ah, cy, u * scale, p);
            }
            x = right + spacing;
            if (x >= limitX - 0.5f) return;
        }
        // 6) VPN
        if (useVpn && st.vpn) {
            sideIcon(c, StatusAssets.VPN, x, limitX, cy, h, spacing, fg, s);
        }
    }

    /** Filled iOS location arrow, pointing north-east. */
    private static void drawLocation(Canvas c, float cx, float cy, float u, Paint p) {
        float s = 13f * u / 15f;
        Path path = new Path();
        path.moveTo(cx + s * 0.50f, cy - s * 0.50f);
        path.lineTo(cx - s * 0.50f, cy + s * 0.10f);
        path.lineTo(cx - s * 0.06f, cy + s * 0.18f);
        path.lineTo(cx - s * 0.22f, cy + s * 0.50f);
        path.close();
        Paint.Style old = p.getStyle();
        p.setStyle(Paint.Style.FILL_AND_STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(2.2f * u);
        c.drawPath(path, p);
        p.setStyle(old);
    }

    /**
     * iOS percentage battery, using the exact shell, nub and lightning paths
     * from the supplied iOS battery vectors. The shell is always solid; the
     * SF Pro number (or the charging bolt) is punched out of it.
     *
     * Normal = foreground, charging = green, Low Power Mode = yellow,
     * below 20% = red. Like iOS, Low Power Mode wins over everything.
     */
    private static void drawBattery(Canvas c, float x, float y, float u, int fg,
                                    StatusState st, Typeface tf) {
        final float bodyX = x + 0.7f * u;
        final float bodyY = y + 0.35f * u;
        final float bodyW = 27.9f * u;
        final float bodyH = 14.48f * u;
        // iOS vector proportions: body 85×45, gap 3, nub 5×13, viewport 93×55.
        final float nubGap = bodyW * 3f / 85f;
        final float nubW = bodyW * 5f / 85f;
        final float nubH = bodyH * 13f / 45f;

        int base = fg;
        if (st.powerSave) base = YELLOW;
        else if (st.charging) base = GREEN;
        else if (st.battery < 20) base = RED;
        int color = withAlpha(base, Color.alpha(fg));

        int level = clamp(st.battery, 0, 100);
        if (st.charging) {
            drawChargeBattery(c, bodyX, bodyY, bodyW, bodyH, u, level, fg, tf,
                    st.fastCharge && Conf.flag("fast_charge_icon", true));
            return;
        }
        Path body = iosBodyPath(bodyX, bodyY, bodyW, bodyH);

        // SF Pro Text Bold, almost as tall as the shell and slightly condensed.
        String txt = String.valueOf(level);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(tf);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextScaleX(0.94f);
        tp.setTextSize(12.9f * u);
        tp.setStyle(Paint.Style.FILL_AND_STROKE);
        tp.setStrokeWidth(0.3f * u);
        tp.setStrokeJoin(Paint.Join.ROUND);
        float textCx = bodyX + bodyW / 2f;
        float maxW = bodyW - 4.5f * u;
        float tw = tp.measureText(txt);
        if (tw > maxW && tw > 0) {
            tp.setTextSize(tp.getTextSize() * maxW / tw);
        }
        float baseline = bodyY + bodyH / 2f - (tp.ascent() + tp.descent()) / 2f;

        // Every state uses the same proportional fill. Only the normal state
        // punches the digits through (true cut-out); Low Power Mode and low
        // battery paint them on top so the colour stays readable.
        int track = withAlpha(fg, Math.round(255 * 0.32f));
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int layer = c.saveLayer(bodyX - u, bodyY - u, bodyX + bodyW + u,
                bodyY + bodyH + u, null);

        p.setStyle(Paint.Style.FILL);
        p.setColor(track);
        c.drawPath(body, p);

        if (level > 0) {
            int save = c.save();
            c.clipPath(body);
            p.setColor(color);
            c.drawRect(bodyX, bodyY,
                    bodyX + bodyW * level / 100f, bodyY + bodyH, p);
            c.restoreToCount(save);
        }

        boolean cutout = !st.powerSave && level >= 20;
        if (cutout) {
            Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
            clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            clear.setColor(0);
            clear.setTypeface(tf);
            clear.setTextAlign(Paint.Align.CENTER);
            clear.setTextScaleX(0.94f);
            clear.setTextSize(tp.getTextSize());
            clear.setStyle(Paint.Style.FILL_AND_STROKE);
            clear.setStrokeWidth(0.3f * u);
            clear.setStrokeJoin(Paint.Join.ROUND);
            c.drawText(txt, textCx, baseline, clear);
        } else {
            tp.setColor(Color.luminance(color) > 0.6f ? 0xFF000000 : 0xFFFFFFFF);
            c.drawText(txt, textCx, baseline, tp);
        }
        c.restoreToCount(layer);

        // D-shaped nub: follows the fill once nearly full.
        float nx = bodyX + bodyW + nubGap;
        float ny = bodyY + (bodyH - nubH) / 2f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(level >= 96 ? color : track);
        c.drawPath(iosNubPath(nx, ny, nubW, nubH), p);
    }

    /** Native vivo charging style: translucent body, green level fill, white digits + bolt. */
    private static void drawChargeBattery(Canvas c, float bodyX, float bodyY,
            float bodyW, float bodyH, float u,
            int level, int fg, Typeface tf, boolean fastCharge) {
        boolean lightBg = Color.luminance(fg) < 0.5f;
        int bodyColor = lightBg ? 0x4D000000 : 0x4DFFFFFF;
        int green = 0xFF34C759;
        Path body = iosBodyPath(bodyX, bodyY, bodyW, bodyH);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(bodyColor);
        c.drawPath(body, p);
        if (level > 0) {
            int save = c.save();
            c.clipRect(bodyX, bodyY, bodyX + bodyW * level / 100f, bodyY + bodyH);
            p.setColor(green);
            c.drawPath(body, p);
            c.restoreToCount(save);
        }
        p.setColor(bodyColor);
        float nubGap = bodyW * 3f / 85f;
        float nubW = bodyW * 5f / 85f;
        float nubH = bodyH * 13f / 45f;
        float nx = bodyX + bodyW + nubGap;
        float ny = bodyY + (bodyH - nubH) / 2f;
        c.drawPath(iosNubPath(nx, ny, nubW, nubH), p);

        String txt = String.valueOf(level);
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTypeface(tf);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextScaleX(0.94f);
        tp.setTextSize(12.9f * u);
        tp.setStyle(Paint.Style.FILL_AND_STROKE);
        tp.setStrokeWidth(0.3f * u);
        tp.setStrokeJoin(Paint.Join.ROUND);
        tp.setColor(0xFFFFFFFF);
        float textCx = bodyX + bodyW * (fastCharge ? 0.30f : 0.40f);
        float maxW = bodyW * (fastCharge ? 0.46f : 0.52f);
        float tw = tp.measureText(txt);
        if (tw > maxW && tw > 0) tp.setTextSize(tp.getTextSize() * maxW / tw);
        float baseline = bodyY + bodyH / 2f - (tp.ascent() + tp.descent()) / 2f;
        c.drawText(txt, textCx, baseline, tp);

        if (fastCharge) {
            // Fast charge: large pointed yellow bolt with a white rim, crossing the whole battery.
            float boltH = bodyH * 1.14f;
            float boltW = boltH * 0.64f;
            // Anchor at the exact centre of the ordinary white charging bolt (0.80, body centre).
            float boltCx = bodyX + bodyW * 0.80f;
            float boltCy = bodyY + bodyH / 2f;
            float boltLeft = boltCx - boltW / 2f;
            float boltTop = boltCy - boltH / 2f;
            Path quick = iosFastBoltPath(boltLeft, boltTop, boltW, boltH);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFD50A);
            c.drawPath(quick, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.0f * u);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFFFFFFFF);
            c.drawPath(quick, p);
        } else {
            float boltH = bodyH * 0.52f;
            float boltW = boltH * 29f / 45f;
            float boltCx = bodyX + bodyW * 0.80f;
            float boltCy = bodyY + bodyH / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.drawPath(iosBoltPath(boltCx - boltW / 2f, boltCy - boltH / 2f,
                    boltW, boltH), p);
        }
    }

    /** Pointed six-vertex fast-charge bolt: no flat top, one classic bend. */
    private static Path iosFastBoltPath(float l, float t, float w, float h) {
        Path p = new Path();
        p.moveTo(l + w * 0.72f, t);
        p.lineTo(l + w * 0.06f, t + h * 0.58f);
        p.lineTo(l + w * 0.41f, t + h * 0.54f);
        p.lineTo(l + w * 0.30f, t + h);
        p.lineTo(l + w * 0.94f, t + h * 0.40f);
        p.lineTo(l + w * 0.58f, t + h * 0.44f);
        p.close();
        return p;
    }

    /** Body path from iOS stat_battery_horizontal_bg.xml (85×45 in a 93×55 viewport). */
    private static Path iosBodyPath(float l, float t, float w, float h) {
        Path raw = new Path();
        raw.moveTo(0f, 27.5f);
        raw.cubicTo(0f, 20.511f, 0f, 17.016f, 1.142f, 14.26f);
        raw.cubicTo(2.664f, 10.584f, 5.584f, 7.664f, 9.26f, 6.142f);
        raw.cubicTo(12.016f, 5f, 15.511f, 5f, 22.5f, 5f);
        raw.lineTo(62.5f, 5f);
        raw.cubicTo(69.489f, 5f, 72.984f, 5f, 75.74f, 6.142f);
        raw.cubicTo(79.416f, 7.664f, 82.336f, 10.584f, 83.858f, 14.26f);
        raw.cubicTo(85f, 17.016f, 85f, 20.511f, 85f, 27.5f);
        raw.cubicTo(85f, 34.489f, 85f, 37.984f, 83.858f, 40.74f);
        raw.cubicTo(82.336f, 44.416f, 79.416f, 47.336f, 75.74f, 48.858f);
        raw.cubicTo(72.984f, 50f, 69.489f, 50f, 62.5f, 50f);
        raw.lineTo(22.5f, 50f);
        raw.cubicTo(15.511f, 50f, 12.016f, 50f, 9.26f, 48.858f);
        raw.cubicTo(5.584f, 47.336f, 2.664f, 44.416f, 1.142f, 40.74f);
        raw.cubicTo(0f, 37.984f, 0f, 34.489f, 0f, 27.5f);
        raw.close();
        Matrix m = new Matrix();
        m.setScale(w / 85f, h / 45f);
        m.postTranslate(l, t - 5f * (h / 45f));
        raw.transform(m);
        return raw;
    }

    /** Nub path from iOS stat_battery_horizontal_bg.xml (5×13 at x=88). */
    private static Path iosNubPath(float l, float t, float w, float h) {
        Path raw = new Path();
        raw.moveTo(88f, 34f);
        raw.cubicTo(90.761f, 34f, 93f, 31.09f, 93f, 27.5f);
        raw.cubicTo(93f, 23.91f, 90.761f, 21f, 88f, 21f);
        raw.lineTo(88f, 34f);
        raw.close();
        Matrix m = new Matrix();
        m.setScale(w / 5f, h / 13f);
        m.postTranslate(l - 88f * (w / 5f), t - 21f * (h / 13f));
        raw.transform(m);
        return raw;
    }

    /** Bolt path from iOS stat_battery_horizontal_charge.xml. */
    private static Path iosBoltPath(float l, float t, float w, float h) {
        Path raw = new Path();
        raw.moveTo(28f, 29.99f);
        raw.cubicTo(28f, 30.379f, 28.137f, 30.705f, 28.412f, 30.967f);
        raw.cubicTo(28.686f, 31.229f, 29.043f, 31.36f, 29.482f, 31.36f);
        raw.lineTo(41.111f, 31.36f);
        raw.lineTo(34.977f, 47.677f);
        raw.cubicTo(34.771f, 48.201f, 34.734f, 48.651f, 34.864f, 49.027f);
        raw.cubicTo(34.994f, 49.403f, 35.221f, 49.675f, 35.543f, 49.843f);
        raw.cubicTo(35.866f, 50.011f, 36.229f, 50.044f, 36.634f, 49.943f);
        raw.cubicTo(37.039f, 49.843f, 37.413f, 49.584f, 37.756f, 49.168f);
        raw.lineTo(56.465f, 26.283f);
        raw.cubicTo(56.822f, 25.84f, 57f, 25.41f, 57f, 24.994f);
        raw.cubicTo(57f, 24.604f, 56.863f, 24.279f, 56.588f, 24.017f);
        raw.cubicTo(56.314f, 23.755f, 55.957f, 23.624f, 55.518f, 23.624f);
        raw.lineTo(43.889f, 23.624f);
        raw.lineTo(50.023f, 7.307f);
        raw.cubicTo(50.229f, 6.797f, 50.266f, 6.353f, 50.136f, 5.977f);
        raw.cubicTo(50.006f, 5.601f, 49.779f, 5.329f, 49.457f, 5.161f);
        raw.cubicTo(49.134f, 4.994f, 48.771f, 4.957f, 48.366f, 5.051f);
        raw.cubicTo(47.961f, 5.145f, 47.587f, 5.407f, 47.244f, 5.836f);
        raw.lineTo(28.535f, 28.701f);
        raw.cubicTo(28.178f, 29.157f, 28f, 29.587f, 28f, 29.99f);
        raw.close();
        Matrix m = new Matrix();
        m.setScale(w / 29f, h / 45f);
        m.postTranslate(l - 28f * (w / 29f), t - 5f * (h / 45f));
        raw.transform(m);
        return raw;
    }

    private static void drawCellular(Canvas c, float x, float cy, float u,
                                     int fg, StatusState st) {
        int count = clamp(st.simCount, 0, 2);
        if (count == 0) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        if (count >= 2) {
            // iOS dual-SIM: the data SIM is four bars on top, the second SIM
            // is four dots underneath. Both rows keep their own level.
            float barW = 3.6f * u;
            float gap = 2.2f * u;
            float[] hs = {3.8f, 5.8f, 7.8f, 9.8f};
            float barsH = hs[3] * u;
            float rowGap = 1.2f * u;
            float dotD = 2.9f * u;
            float total = barsH + rowGap + dotD;
            float top = cy - total / 2f;
            float bottom = top + barsH;
            int topIdx = clamp(st.dataSim, 0, 1);
            int botIdx = 1 - topIdx;
            int topLv = st.simInService[topIdx] ? clamp(st.signal[topIdx], 0, 4) : 0;
            int botLv = st.simInService[botIdx] ? clamp(st.signal[botIdx], 0, 4) : 0;
            for (int i = 0; i < 4; i++) {
                float left = x + i * (barW + gap);
                float h = hs[i] * u;
                p.setColor(i < topLv ? fg : dim(fg, 0.30f));
                c.drawRoundRect(new RectF(left, bottom - h, left + barW, bottom),
                        barW / 2f, barW / 2f, p);
                float dotCx = left + barW / 2f;
                float dotCy = bottom + rowGap + dotD / 2f;
                p.setColor(i < botLv ? fg : dim(fg, 0.30f));
                c.drawCircle(dotCx, dotCy, dotD / 2f, p);
            }
            return;
        }

        // Single SIM: four tall bars, same as the SF Symbol bitmap.
        float barW = 4.0f * u;
        float gap = 2.1f * u;
        float[] hs = {5.5f, 8f, 10.5f, 13f};
        float rowH = hs[3] * u;
        float top = cy - rowH / 2f;
        int lv = st.simInService[0] ? clamp(st.signal[0], 0, 4) : 0;
        for (int i = 0; i < 4; i++) {
            float left = x + i * (barW + gap);
            p.setColor(i < lv ? fg : dim(fg, 0.30f));
            float h = hs[i] * u;
            c.drawRoundRect(new RectF(left, top + rowH - h, left + barW, top + rowH),
                    barW / 2f, barW / 2f, p);
        }
    }

    private static void drawWifi(Canvas c, float x, float y, float u, int fg, int level) {
        float w = 15f * u;
        float h = 11f * u;
        float cx = x + w / 2f;
        float cy = y + h;
        int lv = clamp(level, 1, 3);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.75f * u);
        p.setStrokeCap(Paint.Cap.ROUND);
        float[] radii = {2.8f, 5.6f, 8.4f};
        for (int i = 0; i < radii.length; i++) {
            float rr = radii[i] * u;
            p.setColor(dim(fg, i < lv ? 1f : 0.26f));
            c.drawArc(new RectF(cx - rr, cy - rr, cx + rr, cy + rr), 225f, 90f, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(fg);
        c.drawCircle(cx, cy - 1.0f * u, 1.2f * u, p);
    }

    private static void drawPlane(Canvas c, float cx, float cy, float u, int fg) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(fg);
        Path path = new Path();
        float s = u * 0.93f;
        cy -= 0.8f * s;
        path.moveTo(cx, cy - 7f * s);
        path.lineTo(cx + 1.7f * s, cy - 1.8f * s);
        path.lineTo(cx + 7f * s, cy + 1.1f * s);
        path.lineTo(cx + 7f * s, cy + 2.8f * s);
        path.lineTo(cx + 1.7f * s, cy + 2.1f * s);
        path.lineTo(cx + 1.7f * s, cy + 5.7f * s);
        path.lineTo(cx + 3.9f * s, cy + 7.2f * s);
        path.lineTo(cx + 3.9f * s, cy + 8.6f * s);
        path.lineTo(cx, cy + 7.8f * s);
        path.lineTo(cx - 3.9f * s, cy + 8.6f * s);
        path.lineTo(cx - 3.9f * s, cy + 7.2f * s);
        path.lineTo(cx - 1.7f * s, cy + 5.7f * s);
        path.lineTo(cx - 1.7f * s, cy + 2.1f * s);
        path.lineTo(cx - 7f * s, cy + 2.8f * s);
        path.lineTo(cx - 7f * s, cy + 1.1f * s);
        path.lineTo(cx - 1.7f * s, cy - 1.8f * s);
        path.close();
        c.drawPath(path, p);
    }

    private static Path boltPath(float cx, float cy, float size) {
        float h = size;
        Path path = new Path();
        path.moveTo(cx + h * 0.14f, cy - h * 0.52f);
        path.lineTo(cx - h * 0.32f, cy + h * 0.07f);
        path.lineTo(cx - h * 0.02f, cy + h * 0.07f);
        path.lineTo(cx - h * 0.13f, cy + h * 0.52f);
        path.lineTo(cx + h * 0.33f, cy - h * 0.10f);
        path.lineTo(cx + h * 0.03f, cy - h * 0.10f);
        path.close();
        return path;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clamp(alpha, 0, 255) << 24);
    }

    private static int dim(int color, float f) {
        return withAlpha(color, (int) (Color.alpha(color) * f));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
