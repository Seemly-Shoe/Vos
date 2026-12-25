package com.vos.iosbar;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * v4.36：真实 vivo 原生控制中心（Super QS / OS7）的 iOS 26 玻璃化（纯 hook，不改原生逻辑）。
 *
 * <p>覆盖：</p>
 * <ul>
 *   <li>标准磁贴 {@code os7.VivoSuperQSPanelTileViewImpl} / {@code os7.VivoSuperQSTileViewImpl}
 *       → 根 View 玻璃圆角卡 + 隐藏原生圆底 + 图标重着色 + 文字弱化；</li>
 *   <li>组磁贴 {@code os7.VivoSuperQSGroupTileViewImpl} / {@code ...ConnectGroup...} /
 *       {@code ...VolumeGroup...} → 仅根 View 玻璃卡（组内若含标准子磁贴则跳过，避免重复叠卡）；</li>
 *   <li>亮度/音量 {@code qs.ui.VivoQsSeekBar} 系（{@code VivoQsBrightnessSeekBar} /
 *       {@code VivoQsVolumeSeekBar}）→ 原生胶囊的 track/progress 颜色改白+玻璃（不换监听/不改拖动）。</li>
 * </ul>
 *
 * <p>热开关：默认开启，{@code Conf.flag("enabled", true) && Conf.flag("cc_native_glass", true)}；
 * {@link Conf#subscribe} + 2s 兜底轮询监听变化，关闭时按记录恢复原根背景/子 View 背景/alpha/文字色/
 * 滑块颜色，重新开启时对已知 View 重新 apply。</p>
 */
final class CcNativeGlass {
    private static final String TAG = "iOSBar";
    private static final String CLS_TILE_BASE =
            "com.vivo.systemuiplugin.systemui.qs.tileimpl.os7.VivoBaseQSTileViewImpl";
    private static final String CLS_SEEKBAR = "com.vivo.systemuiplugin.systemui.qs.ui.VivoQsSeekBar";
    private static final String CLS_ICON_IMPL =
            "com.vivo.systemuiplugin.android.systemui.qs.tileimpl.VivoQSIconViewImpl";

    private static final String SUFFIX_PANEL = "VivoSuperQSPanelTileViewImpl";
    private static final String SUFFIX_TILE = "VivoSuperQSTileViewImpl";
    private static final String SUFFIX_GROUP = "VivoSuperQSGroupTileViewImpl";
    private static final String SUFFIX_CONNECT = "VivoSuperQSConnectGroupTileViewImpl";
    private static final String SUFFIX_VOL_GROUP = "VivoSuperQSVolumeGroupTileViewImpl";

    // iOS 26 风格颜色
    private static final int CARD_ACTIVE = 0xF20A84FF;
    private static final int CARD_INACTIVE = 0x33FFFFFF;
    private static final int CARD_INACTIVE_LIGHT = 0x80FFFFFF;
    private static final int CARD_UNAVAILABLE = 0x1AFFFFFF;
    private static final int STROKE_ACTIVE = 0x80FFFFFF;
    private static final int STROKE_NORMAL = 0x66FFFFFF;
    private static final int STROKE_LIGHT = 0xCCFFFFFF;
    private static final int STROKE_UNAVAILABLE = 0x33FFFFFF;
    private static final int SLIDER_PROGRESS = 0xF2FFFFFF;
    private static final int SLIDER_TRACK = 0x33FFFFFF;
    private static final int STYLE_WHITE = 0;
    private static final int STYLE_CLEAR = 1;
    private static final int STYLE_SOFT = 2;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Method> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LOG_AT = new ConcurrentHashMap<>();
    private static final Map<View, Long> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Orig> ORIG = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<View> TRACKED = Collections.newSetFromMap(
            Collections.synchronizedMap(new WeakHashMap<>()));
    private static final Set<View> APPLIED = Collections.newSetFromMap(
            Collections.synchronizedMap(new WeakHashMap<>()));

    private static volatile boolean installed;
    private static volatile boolean subscribed;
    private static volatile boolean lastEnabled;
    private static volatile boolean watchdogScheduled;
    private static volatile boolean loggedTile;
    private static volatile boolean loggedGroup;
    private static volatile boolean loggedSlider;
    private static volatile int lastStyle = -1;
    private static volatile int lastRadius = -1;
    private static volatile boolean lastHideLabels;

    private static final class Orig {
        boolean captured;
        Drawable rootBg;
        boolean rootBgCaptured;
        Drawable iconFrameBg;
        boolean iconFrameBgCaptured;
        Drawable iconViewBg;
        boolean iconViewBgCaptured;
        float bgAlpha = 1f;
        float iconAlpha = 1f;
        float labelAlpha = 1f;
        int labelColor;
        boolean labelCaptured;
        boolean sliderCaptured;
        int sliderProgress;
        int sliderBg;
        ViewOutlineProvider outlineProvider;
        boolean outlineCaptured;
        boolean clipToOutline;
    }

    private static final class RoundOutlineProvider extends ViewOutlineProvider {
        private final float radiusPx;

        RoundOutlineProvider(float radiusPx) {
            this.radiusPx = radiusPx;
        }

        @Override public void getOutline(View view, Outline outline) {
            try {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            } catch (Throwable ignored) {
            }
        }
    }

    private CcNativeGlass() {}

    /** 仅 plugin 进程调用；返回 ok / cached / fail / !err。 */
    static String install(XposedModule module, ClassLoader hostCl) {
        if (module == null || hostCl == null) {
            log("install=fail module/cl null");
            return "fail";
        }
        if (installed) {
            return "cached";
        }
        boolean tileOk = false;
        boolean sliderOk = false;
        Throwable last = null;
        // A) 磁贴基类（自带 onAttached/onState；子类均 invoke-super）
        try {
            Class<?> base = Class.forName(CLS_TILE_BASE, false, hostCl);
            Method attached = declaredMethod(base, "onAttachedToWindow");
            Method state = declaredMethod(base, "handleStateChanged", 1);
            if (attached == null || state == null) {
                last = new NoSuchMethodException("tile hook methods missing attached=" + (attached != null)
                        + " state=" + (state != null));
            } else {
                module.hook(attached).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) scheduleApply((View) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                module.hook(state).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) scheduleApply((View) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                tileOk = true;
            }
        } catch (Throwable t) {
            last = t;
        }
        // B) 亮度/音量滑块基类（原生自定义胶囊，不是 SeekBar；只做颜色覆盖）
        try {
            Class<?> sk = Class.forName(CLS_SEEKBAR, false, hostCl);
            Method attached = declaredMethod(sk, "onAttachedToWindow");
            Method updateColor = declaredMethod(sk, "updateColor", 2);
            if (attached == null || updateColor == null) {
                last = new NoSuchMethodException("seekbar hook methods missing attached=" + (attached != null)
                        + " updateColor=" + (updateColor != null));
            } else {
                module.hook(attached).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) scheduleSlider((View) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                module.hook(updateColor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof View) onNativeSliderColor((View) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                sliderOk = true;
            }
        } catch (Throwable t) {
            last = t;
        }
        if (!tileOk && !sliderOk) {
            String s = last == null ? "unknown" : last.getClass().getSimpleName();
            log("install=fail tile=0 slider=0 err=" + s);
            return "fail";
        }
        installed = true;
        lastEnabled = enabled();
        lastStyle = style();
        lastRadius = radius();
        lastHideLabels = hideLabels();
        subscribeConf();
        log("install=ok tile=" + (tileOk ? 1 : 0) + " slider=" + (sliderOk ? 1 : 0)
                + " enabled=" + lastEnabled + " style=" + lastStyle + " r=" + lastRadius
                + " labels=" + (lastHideLabels ? "hide" : "show")
                + " cl=" + hostCl.getClass().getSimpleName()
                + (last == null ? "" : " note=" + last.getClass().getSimpleName()));
        return "ok";
    }

    private static void subscribeConf() {
        if (subscribed) return;
        try {
            Conf.subscribe(key -> {
                try {
                    MAIN.post(CcNativeGlass::onConfMaybeChanged);
                } catch (Throwable ignored) {
                }
            });
            subscribed = true;
        } catch (Throwable t) {
            logRate("sub-err", "conf subscribe err " + t);
        }
        scheduleWatchdog();
    }

    private static boolean enabled() {
        try {
            return Conf.flag("enabled", true) && Conf.flag("cc_native_glass", true);
        } catch (Throwable t) {
            return true;
        }
    }

    private static int style() {
        try {
            return Conf.number("cc_glass_style", STYLE_WHITE, STYLE_WHITE, STYLE_SOFT);
        } catch (Throwable t) {
            return STYLE_WHITE;
        }
    }

    private static int radius() {
        try {
            return Conf.number("cc_glass_radius", 22, 16, 30);
        } catch (Throwable t) {
            return 22;
        }
    }

    private static boolean hideLabels() {
        try {
            return Conf.flag("cc_glass_hide_labels", false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void onConfMaybeChanged() {
        try {
            boolean now = enabled();
            int st = style();
            int rad = radius();
            boolean hide = hideLabels();
            boolean enabledChanged = now != lastEnabled;
            boolean lookChanged = st != lastStyle || rad != lastRadius || hide != lastHideLabels;
            if (!enabledChanged && !lookChanged) return;
            boolean wasEnabled = lastEnabled;
            lastEnabled = now;
            lastStyle = st;
            lastRadius = rad;
            lastHideLabels = hide;
            if (lookChanged) {
                log("style=" + st + " r=" + rad + " labels=" + (hide ? "hide" : "show")
                        + (now ? "" : " (off)") + " tracked=" + trackedCount());
            }
            if (!now) {
                int n = restoreAll();
                if (enabledChanged) {
                    log("flag off -> restore n=" + n + " tracked=" + trackedCount());
                }
            } else {
                reapplyAll();
                if (enabledChanged && !wasEnabled) {
                    log("flag on -> reapply tracked=" + trackedCount());
                }
            }
        } catch (Throwable t) {
            logRate("flag-err", "flag change err " + t);
        }
    }

    private static void scheduleWatchdog() {
        if (watchdogScheduled) return;
        watchdogScheduled = true;
        try {
            MAIN.postDelayed(() -> {
                watchdogScheduled = false;
                try {
                    if (trackedCount() <= 0) return;
                    if (enabled() != lastEnabled
                            || style() != lastStyle
                            || radius() != lastRadius
                            || hideLabels() != lastHideLabels) {
                        onConfMaybeChanged();
                    }
                    if (trackedCount() > 0) scheduleWatchdog();
                } catch (Throwable ignored) {
                }
            }, 2000L);
        } catch (Throwable ignored) {
            watchdogScheduled = false;
        }
    }

    private static void scheduleApply(View v) {
        if (v == null) return;
        try {
            final WeakReference<View> ref = new WeakReference<>(v);
            MAIN.post(() -> {
                View x = ref.get();
                if (x != null) apply(x);
            });
            long now = SystemClock.uptimeMillis();
            Long last = PENDING.get(v);
            if (last == null || now - last > 150L) {
                PENDING.put(v, now);
                MAIN.postDelayed(() -> {
                    View x = ref.get();
                    if (x != null) apply(x);
                }, 160L);
                MAIN.postDelayed(() -> {
                    View x = ref.get();
                    if (x != null) apply(x);
                }, 450L);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleSlider(View v) {
        if (v == null) return;
        try {
            final WeakReference<View> ref = new WeakReference<>(v);
            MAIN.post(() -> {
                View x = ref.get();
                if (x != null) styleSlider(x, false);
            });
            MAIN.postDelayed(() -> {
                View x = ref.get();
                if (x != null) styleSlider(x, false);
            }, 160L);
        } catch (Throwable ignored) {
        }
    }

    private static void onNativeSliderColor(View v) {
        try {
            if (!isSliderClass(v.getClass().getName())) return;
            TRACKED.add(v);
            scheduleWatchdog();
            boolean on = enabled();
            if (!on) {
                if (lastEnabled) lastEnabled = false;
                // 原生刚写入自己的颜色；把原值更新为最新，避免以后恢复时用旧值覆盖。
                Orig o = origFor(v);
                o.sliderProgress = getIntField(v, "mProgressColor", 0);
                o.sliderBg = getIntField(v, "mBackgroundColor", 0);
                o.sliderCaptured = true;
                APPLIED.remove(v);
                return;
            }
            if (!lastEnabled) lastEnabled = true;
            styleSlider(v, true);
        } catch (Throwable t) {
            logRate("slider-hook-err", "slider color hook err " + t);
        }
    }

    private static void styleSlider(View v, boolean recordNative) {
        try {
            if (!isSliderClass(v.getClass().getName())) return;
            TRACKED.add(v);
            scheduleWatchdog();
            boolean on = enabled();
            if (!on) {
                if (lastEnabled) lastEnabled = false;
                if (APPLIED.contains(v)) restoreView(v);
                return;
            }
            if (!lastEnabled) lastEnabled = true;
            Orig o = origFor(v);
            int curP = getIntField(v, "mProgressColor", 0);
            int curB = getIntField(v, "mBackgroundColor", 0);
            if (recordNative || !o.sliderCaptured) {
                o.sliderProgress = curP;
                o.sliderBg = curB;
                o.sliderCaptured = true;
            }
            boolean night = isNight(v);
            int track = night ? SLIDER_TRACK : 0x33000000;
            setIntField(v, "mProgressColor", SLIDER_PROGRESS);
            setIntField(v, "mBackgroundColor", track);
            invokeNoArg(v, "updateBackgroundColor");
            invokeNoArg(v, "updateProgressColor");
            APPLIED.add(v);
            if (!loggedSlider) {
                loggedSlider = true;
                log("first apply slider cls=" + v.getClass().getSimpleName()
                        + " night=" + night + " tracked=" + trackedCount());
            }
        } catch (Throwable t) {
            logRate("slider-err", "slider style err " + t);
        }
    }

    private static void apply(View v) {
        try {
            if (!(v instanceof ViewGroup)) return;
            String cn = v.getClass().getName();
            boolean std = isStandardClass(cn);
            boolean grp = isGroupClass(cn);
            if (!std && !grp) return;
            TRACKED.add(v);
            scheduleWatchdog();
            boolean on = enabled();
            if (!on) {
                if (lastEnabled) lastEnabled = false;
                if (APPLIED.contains(v)) restoreView(v);
                return;
            }
            if (!lastEnabled) lastEnabled = true;
            boolean night = isNight(v);
            int state = readState(v);
            if (std) applyStandard(v, cn, night, state);
            else applyGroup(v, cn, night, state);
        } catch (Throwable t) {
            logRate("apply-err", "apply err " + t);
        }
    }

    private static void applyStandard(View v, String cn, boolean night, int state) {
        Orig o = origFor(v);
        if (!o.captured) captureTileOrig(v, o);
        int st = style();
        int rad = radius();
        boolean hide = hideLabels();
        boolean active = state == 2;
        boolean unavailable = state == 0;
        int fg = fgColor(night, state);
        float labelAlpha = labelAlpha(st, state);
        float iconAlpha = unavailable ? 0.5f : 1f;
        v.setBackground(makeCard(v, night, state, st, rad));
        applyRoundOutline(v, o, rad);

        View bgView = (View) getField(v, "bgView");
        View iconFrame = (View) getField(v, "iconFrame");
        View iconView = (View) getField(v, "iconView");
        TextView labelView = (TextView) getField(v, "labelView");
        if (bgView != null) bgView.setAlpha(0f);
        if (iconFrame != null) iconFrame.setBackgroundColor(Color.TRANSPARENT);
        if (iconView != null) {
            iconView.setBackgroundColor(Color.TRANSPARENT);
            iconView.setAlpha(iconAlpha);
            updateIconColor(iconView, fg);
        }
        if (labelView != null) {
            labelView.setTextColor(fg);
            labelView.setAlpha(hide ? 0f : labelAlpha);
        }
        APPLIED.add(v);
        if (!loggedTile) {
            loggedTile = true;
            log("first apply tile cls=" + cn + " night=" + night + " state=" + state
                    + " style=" + st + " r=" + rad + " tracked=" + trackedCount());
        }
    }

    private static void applyGroup(View v, String cn, boolean night, int state) {
        // 组内已有标准子磁贴：由子磁贴各自铺卡片，组根不再叠一层，避免双重背景。
        if (hasStandardDescendant(v)) return;
        int st = style();
        int rad = radius();
        Orig o = origFor(v);
        if (!o.captured) {
            o.rootBg = v.getBackground();
            o.rootBgCaptured = true;
            captureOutline(v, o);
            o.captured = true;
        }
        v.setBackground(makeCard(v, night, state, st, rad));
        applyRoundOutline(v, o, rad);
        APPLIED.add(v);
        if (!loggedGroup) {
            loggedGroup = true;
            log("first apply group cls=" + cn + " night=" + night + " state=" + state
                    + " style=" + st + " r=" + rad + " tracked=" + trackedCount());
        }
    }

    /** 三种材质：0 玻璃白（保持原样）、1 清透磨砂、2 柔光玻璃；按明暗/状态给卡片。 */
    private static GradientDrawable makeCard(View v, boolean night, int state, int st, int rad) {
        boolean active = state == 2;
        boolean unavailable = state == 0;
        int top;
        int bottom;
        int stroke;
        boolean gradient = false;
        if (st == STYLE_CLEAR) {
            gradient = true;
            if (active) {
                top = 0xEB0A84FF;
                bottom = 0xDE0A84FF;
                stroke = 0x99FFFFFF;
            } else if (unavailable) {
                top = night ? 0x16FFFFFF : 0x5CFFFFFF;
                bottom = night ? 0x0EFFFFFF : 0x42FFFFFF;
                stroke = night ? 0x40FFFFFF : 0x33000000;
            } else if (night) {
                top = 0x30FFFFFF;
                bottom = 0x1CFFFFFF;
                stroke = 0x99FFFFFF;
            } else {
                top = 0x73FFFFFF;
                bottom = 0x59FFFFFF;
                stroke = 0xD9FFFFFF;
            }
        } else if (st == STYLE_SOFT) {
            gradient = true;
            if (active) {
                top = 0xE30A84FF;
                bottom = 0xCF0A84FF;
                stroke = 0x66FFFFFF;
            } else if (unavailable) {
                top = night ? 0x24FFFFFF : 0x66FFFFFF;
                bottom = night ? 0x16FFFFFF : 0x40FFFFFF;
                stroke = night ? 0x2EFFFFFF : 0x33000000;
            } else if (night) {
                top = 0x46FFFFFF;
                bottom = 0x34FFFFFF;
                stroke = 0x40FFFFFF;
            } else {
                top = 0xA6FFFFFF;
                bottom = 0x7AFFFFFF;
                stroke = 0x99FFFFFF;
            }
        } else {
            // 默认样式：保持 v4.36 观感
            if (active) {
                top = CARD_ACTIVE;
                bottom = CARD_ACTIVE;
                stroke = STROKE_ACTIVE;
            } else if (unavailable) {
                top = night ? CARD_UNAVAILABLE : 0x4DFFFFFF;
                bottom = top;
                stroke = night ? STROKE_UNAVAILABLE : 0x33000000;
            } else {
                top = night ? CARD_INACTIVE : CARD_INACTIVE_LIGHT;
                bottom = top;
                stroke = night ? STROKE_NORMAL : STROKE_LIGHT;
            }
        }
        GradientDrawable card = new GradientDrawable();
        card.setShape(GradientDrawable.RECTANGLE);
        card.setCornerRadius(dp(v, rad));
        if (gradient) {
            card.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            card.setColors(new int[]{top, bottom});
        } else {
            card.setColor(top);
        }
        card.setStroke(Math.max(1, Math.round(dp(v, 1f))), stroke);
        return card;
    }

    private static int fgColor(boolean night, int state) {
        if (state == 2) return 0xFFFFFFFF;
        if (state == 0) return night ? 0x99FFFFFF : 0x99111111;
        return night ? 0xFFFFFFFF : 0xFF111111;
    }

    private static float labelAlpha(int st, int state) {
        if (state == 2) return st == STYLE_SOFT ? 0.90f : 0.88f;
        if (state == 0) return 0.42f;
        if (st == STYLE_CLEAR) return 0.78f;
        if (st == STYLE_SOFT) return 0.82f;
        return 0.72f;
    }

    private static void captureOutline(View v, Orig o) {
        try {
            o.outlineProvider = v.getOutlineProvider();
            o.clipToOutline = v.getClipToOutline();
            o.outlineCaptured = true;
        } catch (Throwable ignored) {
        }
    }

    private static void applyRoundOutline(View v, Orig o, int rad) {
        try {
            if (!o.outlineCaptured) captureOutline(v, o);
            v.setOutlineProvider(new RoundOutlineProvider(dp(v, rad)));
            v.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    private static boolean hasStandardDescendant(View v) {
        if (!(v instanceof ViewGroup)) return false;
        ViewGroup g = (ViewGroup) v;
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View ch = g.getChildAt(i);
            if (ch == null) continue;
            if (isStandardClass(ch.getClass().getName())) return true;
            if (hasStandardDescendant(ch)) return true;
        }
        return false;
    }

    private static void captureTileOrig(View v, Orig o) {
        try {
            o.rootBg = v.getBackground();
            o.rootBgCaptured = true;
            captureOutline(v, o);
            View bgView = (View) getField(v, "bgView");
            if (bgView != null) o.bgAlpha = bgView.getAlpha();
            View iconFrame = (View) getField(v, "iconFrame");
            if (iconFrame != null) {
                o.iconFrameBg = iconFrame.getBackground();
                o.iconFrameBgCaptured = true;
            }
            View iconView = (View) getField(v, "iconView");
            if (iconView != null) {
                o.iconViewBg = iconView.getBackground();
                o.iconViewBgCaptured = true;
                o.iconAlpha = iconView.getAlpha();
            }
            TextView labelView = (TextView) getField(v, "labelView");
            if (labelView != null) {
                o.labelAlpha = labelView.getAlpha();
                o.labelColor = labelView.getCurrentTextColor();
                o.labelCaptured = true;
            }
            o.captured = true;
        } catch (Throwable ignored) {
        }
    }

    private static void restoreView(View v) {
        try {
            Orig o;
            synchronized (ORIG) {
                o = ORIG.remove(v);
            }
            APPLIED.remove(v);
            if (o == null) return;
            String cn = v.getClass().getName();
            if (isSliderClass(cn)) {
                if (!o.sliderCaptured) return;
                setIntField(v, "mProgressColor", o.sliderProgress);
                setIntField(v, "mBackgroundColor", o.sliderBg);
                invokeNoArg(v, "updateBackgroundColor");
                invokeNoArg(v, "updateProgressColor");
                return;
            }
            if (o.rootBgCaptured) v.setBackground(o.rootBg);
            if (o.outlineCaptured) {
                try {
                    v.setOutlineProvider(o.outlineProvider);
                } catch (Throwable ignored) {
                }
                try {
                    v.setClipToOutline(o.clipToOutline);
                } catch (Throwable ignored) {
                }
            }
            if (!isStandardClass(cn)) return;
            View bgView = (View) getField(v, "bgView");
            if (bgView != null) bgView.setAlpha(o.bgAlpha);
            View iconFrame = (View) getField(v, "iconFrame");
            if (iconFrame != null && o.iconFrameBgCaptured) iconFrame.setBackground(o.iconFrameBg);
            View iconView = (View) getField(v, "iconView");
            if (iconView != null) {
                if (o.iconViewBgCaptured) iconView.setBackground(o.iconViewBg);
                iconView.setAlpha(o.iconAlpha);
                updateIconColor(iconView, nativeIconColor(iconView, readState(v), isNight(v)));
            }
            TextView labelView = (TextView) getField(v, "labelView");
            if (labelView != null && o.labelCaptured) {
                labelView.setAlpha(o.labelAlpha);
                labelView.setTextColor(o.labelColor);
            }
        } catch (Throwable t) {
            logRate("restore-err", "restore err " + t);
        }
    }

    private static int restoreAll() {
        List<View> list;
        synchronized (APPLIED) {
            list = new ArrayList<>(APPLIED);
        }
        int n = 0;
        for (View v : list) {
            if (v == null) continue;
            try {
                restoreView(v);
                n++;
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    private static void reapplyAll() {
        List<View> list;
        synchronized (TRACKED) {
            list = new ArrayList<>(TRACKED);
        }
        for (View v : list) {
            if (v == null) continue;
            try {
                if (!v.isAttachedToWindow()) continue;
                if (isSliderClass(v.getClass().getName())) styleSlider(v, false);
                else apply(v);
            } catch (Throwable ignored) {
            }
        }
    }

    private static Orig origFor(View v) {
        synchronized (ORIG) {
            Orig o = ORIG.get(v);
            if (o == null) {
                o = new Orig();
                ORIG.put(v, o);
            }
            return o;
        }
    }

    private static boolean isStandardClass(String cn) {
        return cn.endsWith(SUFFIX_PANEL) || cn.endsWith(SUFFIX_TILE);
    }

    private static boolean isGroupClass(String cn) {
        return cn.endsWith(SUFFIX_GROUP) || cn.endsWith(SUFFIX_CONNECT) || cn.endsWith(SUFFIX_VOL_GROUP);
    }

    private static boolean isSliderClass(String cn) {
        return cn.endsWith("VivoQsBrightnessSeekBar")
                || cn.endsWith("VivoQsVolumeSeekBar")
                || cn.endsWith("VivoQsSeekBar");
    }

    private static boolean isNight(View v) {
        Object nm = getField(v, "isNightMode");
        if (nm instanceof Boolean) return (Boolean) nm;
        try {
            return (v.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return true;
        }
    }

    private static int readState(View v) {
        try {
            Object stateObj = getField(v, "mQSTileState");
            if (stateObj != null) {
                Object sv = getField(stateObj, "state");
                if (sv instanceof Integer) return (Integer) sv;
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static int nativeIconColor(View iconView, int state, boolean night) {
        try {
            ClassLoader cl = iconView.getClass().getClassLoader();
            if (cl != null) {
                Class<?> c = Class.forName(CLS_ICON_IMPL, false, cl);
                Method m = c.getMethod("getIconColorForState", Context.class, int.class);
                Object r = m.invoke(null, iconView.getContext(), state);
                if (r instanceof Integer) return (Integer) r;
            }
        } catch (Throwable ignored) {
        }
        if (state == 0) return night ? 0x99FFFFFF : 0x99111111;
        return night ? 0xFFFFFFFF : 0xFF111111;
    }

    private static void updateIconColor(View iconView, int color) {
        try {
            String key = iconView.getClass().getName() + "#updateIconColor";
            Method m = METHOD_CACHE.get(key);
            if (m == null) {
                m = iconView.getClass().getMethod("updateIconColor", int.class);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            }
            m.invoke(iconView, color);
        } catch (Throwable ignored) {
        }
    }

    private static void invokeNoArg(View v, String name) {
        try {
            String key = v.getClass().getName() + "#" + name;
            Method m = METHOD_CACHE.get(key);
            if (m == null) {
                m = v.getClass().getMethod(name);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            }
            m.invoke(v);
        } catch (Throwable ignored) {
        }
    }

    private static int getIntField(View v, String name, int def) {
        Object x = getField(v, name);
        return x instanceof Integer ? (Integer) x : def;
    }

    private static void setIntField(View v, String name, int value) {
        try {
            Field f = findField(v.getClass(), name);
            if (f != null) f.setInt(v, value);
        } catch (Throwable ignored) {
        }
    }

    private static Object getField(Object obj, String name) {
        try {
            if (obj == null) return null;
            Field f = findField(obj.getClass(), name);
            return f == null ? null : f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        String key = cls.getName() + "#" + name;
        Field f = FIELD_CACHE.get(key);
        if (f != null) return f;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field x = c.getDeclaredField(name);
                if (!x.isAccessible()) x.setAccessible(true);
                FIELD_CACHE.put(key, x);
                return x;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method declaredMethod(Class<?> cls, String name, int... paramCount) {
        int count = paramCount.length == 0 ? 0 : paramCount[0];
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == count) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static int trackedCount() {
        synchronized (TRACKED) {
            return TRACKED.size();
        }
    }

    private static float dp(View v, float dp) {
        try {
            return dp * v.getResources().getDisplayMetrics().density;
        } catch (Throwable t) {
            return dp;
        }
    }

    private static void log(String msg) {
        try {
            Log.i(TAG, "ccglass " + msg);
        } catch (Throwable ignored) {
        }
        try {
            IslandGlass.always("ccglass " + msg);
        } catch (Throwable ignored) {
        }
    }

    private static void logRate(String key, String msg) {
        try {
            long now = SystemClock.uptimeMillis();
            Long at = LOG_AT.get(key);
            if (at != null && now - at < 8000L) return;
            LOG_AT.put(key, now);
            log(msg);
        } catch (Throwable ignored) {
        }
    }
}
