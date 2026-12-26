package com.vos.iosbar;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * 控制中心里「vivo 控制中心自己的状态栏行」的仿 iOS 替换层（v4.24 定位修正）。
 *
 * <p>v4.23 把 overlay 放在窗口最顶部 (0,0)，但用户要换的是 vivo 控制中心自己的状态栏行
 * （截图里第二行：左侧运营商/信号、右侧电量/蓝牙，y≈150；对应 vivo 资源
 * {@code vivo_split_qs_status_icons_container} / {@code first_line_qs_status_icon}，参考
 * {@code QsRowDown.status} 缓存的就是它）。本类改为：</p>
 * <ul>
 *   <li>反射 {@code com.doubao.hidecelltype.QsRowDown.status}（同一 dex），拿不到/不在宿主内时
 *       在 {@link #CLS_SHADE_WINDOW} 窗口树里按资源 entry 名找；
 *   <li>把 overlay（第二块 {@link IosBarView}，白字白图标）用 translationY 定位到该行 rect 的垂直
 *       中心：{@code y = rowTop + (rowH - barH)/2}（host 坐标）；每帧 preDraw + tick 跟随行位移
 *       （QsRowDown 会平移这行）；
 *   <li>overlay 显示时把该行设为 alpha=0（记录原 alpha；若行子树里含原生 +/⏻ 按钮
 *       {@code 0x770b0a4a/0x770b0a4f} 则只隐藏不含按钮的内容，保留按钮）；隐藏/收起/关定制时恢复 1.0；
 *   <li>如果按钮与 overlay 行带重叠，overlay 内容左右内缩避让按钮（不盖住 +/⏻）；
 *   <li>最顶部 (0,0) 不再叠任何 overlay（恢复 v4.22 顶部行为）；
 *   <li>显示条件不变：enabled + qs_custom_v2（provider，1.5s 缓存，默认 true）+ QS 展开 + 非熄屏；
 *   <li>overlay 共享主状态栏的 StatusState/StatusCollector；tint 固定白（fg=0xFFFFFFFF, dark=false）。
 *   <li>v4.35（用户选 B）起默认回到真实 vivo 原生控制中心，本 overlay 只替换 QS 行位置的状态栏；
 *       v4.38 起 cc_layout=alone（默认）改为显示 Alone 全屏 IosControlCenterView（不显示行 overlay）；
 *       cc_layout=native 或 qs_custom_v2=false 保持行 overlay + 隐藏原生行；展开期间尝试 120Hz，收起恢复。
 * </ul>
 */
final class QShadeBar {
    private static final String TAG = "iOSBar";
    private static final String PROVIDER = "content://com.vos.iosbar.controlcenter.set";
    private static final String CLS_SHADE_WINDOW =
            "com.android.systemui.shade.NotificationShadeWindowView";
    private static final String CLS_PANEL_VC =
            "com.android.systemui.shade.NotificationPanelViewController";
    private static final String SUFFIX_SHADE_WINDOW = "NotificationShadeWindowView";
    private static final String SUFFIX_QS_CENTER = "QSCenterWindowView";
    private static final String REF_QSROW = "com.doubao.hidecelltype.QsRowDown";
    private static final String RES_SPLIT = "vivo_split_qs_status_icons_container";
    private static final String RES_FIRST_LINE = "first_line_qs_status_icon";
    private static final String RES_HEADER = "qs_header";
    private static final int BTN_EDIT = 0x770b0a4a;
    private static final int BTN_POWER = 0x770b0a4f;
    private static final long PROVIDER_CACHE_MS = 1200L;
    // overlay 显示：未显示时展开比例 >= 0.985 才显示；已显示时收起 < 0.90 就隐藏。
    // 原生行在 keepHidden 期间始终隐藏（不恢复），所以提前隐藏 overlay 不会露出 vivo 行；
    // 避免旧值 0.004 让仿 iOS 状态栏在真实 CC 视觉收起后仍悬在顶部、随后突然消失（闪/残留）。
    private static final float SHOW_THRESHOLD = 0.985f;
    private static final float HIDE_THRESHOLD = 0.90f;
    /** 面板 hook 里“开始展开/已离开关闭”的触发阈值，保持旧值（仅用于 post tick 的边沿，不参与 overlay 显隐）。 */
    private static final float OUT_THRESHOLD = 0.004f;
    private static final long TICK_VISIBLE_MS = 100L;
    private static final long TICK_HIDDEN_MS = 200L;
    private static final long SCAN_GAP_MS = 1500L;
    private static final String STYLE_IOS = "ios";
    private static final float CC_VIEW_Z = 3900f;

    private static volatile QShadeBar INSTANCE;
    /** 捕获到的 ShadeController 实例：IosCC.collapse() 用它真正收起控制中心。 */
    private static volatile Object shadeController;
    private static volatile boolean qsCustom = true;
    private static volatile long qsCustomAt;
    /** NotificationPanelViewController.mExpandedFraction（hook 实时更新）。 */
    private static volatile float panelFraction;

    private final XposedModule module;
    private final Handler main = new Handler(Looper.getMainLooper());

    private IosBarView overlay;
    private WeakReference<View> hostRef = new WeakReference<>(null);
    private WeakReference<View> qsCenterRef = new WeakReference<>(null);
    private WeakReference<View> panelViewRef = new WeakReference<>(null);
    private long hostScanAt;
    private long qsScanAt;
    private long panelViewScanAt;
    private long lastLogAt;
    private long lastAttachLogAt;
    private long lastRowLogAt;
    private long lastPreScanAt;
    private boolean lastVisible;
    /** qs_custom_v2 开启（且 enabled）期间一直保持原生行隐藏（不随 overlay 可见性恢复）。 */
    private boolean keepHidden;
    private boolean rowHasButtons;
    private boolean lastAggressive;
    private float lastMf;
    private String lastKeepLogRow = "";
    private boolean loggedVisible;
    private boolean loggedQsc;
    private int cachedBarHeight;
    private IosControlCenterView ccView;
    private boolean ccShown;
    private boolean iosModeOn;
    // v4.38 Alone 布局：provider cc_layout 默认 "alone"；native = v4.37 行 overlay + header
    private String ccLayout = "alone";
    private String loggedLayout = "";
    private boolean lastAloneLogged;
    private boolean noteShadeErrLogged;
    // v4.35 控制中心展开 120Hz：只改系统窗口 LP.preferredRefreshRate；不支持/失败则放弃并只记一次日志
    private boolean hzApplied;
    private boolean hzSkip;
    // v4.36 header 日志/状态
    private boolean hdrLoggedOn;
    private boolean hdrErrLogged;
    private long lastHdrLogAt;
    private long lastRowHideLogAt;
    private boolean hzFailLogged;
    private float hzOrigRate;
    private View hzTarget;
    private WindowManager.LayoutParams hzLp;

    // ---- vivo 控制中心状态栏行 ----
    private static final class RowInfo {
        View row;
        String name = "";
        final List<View> roots = new ArrayList<>();
    }

    private RowInfo rowInfo;
    private long rowInfoAt;
    private final List<View> hideRoots = new ArrayList<>();
    private final IdentityHashMap<View, Float> hiddenAlpha = new IdentityHashMap<>();
    /** gate 叶子视图（不改 alpha/visibility/scale/布局）：TextView 改透明字色，ImageView 改 imageAlpha=0 */
    private final IdentityHashMap<View, Integer> hiddenTextColor = new IdentityHashMap<>();
    private final IdentityHashMap<View, Integer> hiddenImageAlpha = new IdentityHashMap<>();
    /** QsRowDown 的 firstLine（其 alpha/isShown 控制 QsRepurpose/QsPlusPower 门控，绝不能改 alpha/scale/visibility）。 */
    private WeakReference<View> gateRef = new WeakReference<>(null);
    private boolean gateLeafLogged;
    private final int[] lastRowRect = new int[4]; // host 坐标：x,y,w,h
    private int lastOverlayY = -1;               // 屏幕 y（host 在 (0,0) 时）
    private int[] lastGuard = new int[]{0, 0};
    private String lastRowName = "";
    private long lastBtnLogAt;

    // ---- 原生 +/⏻ 按钮（用于避让；行子树里若有按钮则不隐藏按钮） ----
    private final ArrayList<WeakReference<View>> btnRefs = new ArrayList<>();
    private long btnScanAt;

    // ---- 宿主 preDraw：每帧强制隐藏原生行 + 跟随行位置 ----
    private View preDrawHost;
    private ViewTreeObserver preDrawVto;
    private boolean preDrawOn;
    private final ViewTreeObserver.OnPreDrawListener preDrawListener =
            new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    try {
                        if (keepHidden) {
                            // 每帧强制原生行保持隐藏（自定义开启就不让它回来，避免下拉/收起闪烁）
                            if (hiddenAlpha.isEmpty() && hiddenTextColor.isEmpty()
                                    && hiddenImageAlpha.isEmpty()) {
                                tryHideNow();
                            } else if (rowHasButtons) {
                                applyHide();
                            }
                            enforceHidden();
                        }
                        if (lastVisible && !iosModeOn) {
                            syncGeometry(false);
                        }
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            };

    private QShadeBar(XposedModule module) {
        this.module = module;
    }

    static void install(XposedModule module, ClassLoader cl) {
        if (INSTANCE != null) return;
        QShadeBar q = new QShadeBar(module);
        INSTANCE = q;
        try {
            q.hookShadeWindow(cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade window hook failed", t);
        }
        try {
            q.hookPanelFraction(cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade panel fraction hook failed", t);
        }
        try {
            q.hookShadeController(cl);
        } catch (Throwable t) {
            Log.w(TAG, "shade controller hook failed", t);
        }
        q.main.postDelayed(q.tick, 800L);
        IslandGlass.always("shadebar installed");
    }

    /** Conf 改变时由 IosStatusBar.reload() 调用，刷新 overlay 的图标/字号配置。 */
    static void reloadIfAny() {
        QShadeBar q = INSTANCE;
        if (q != null) q.main.post(q::reloadOverlay);
    }

    private void reloadOverlay() {
        IosBarView b = overlay;
        if (b != null) b.reload();
    }

    // ------------------------------------------------------------------ hooks

    private void hookShadeWindow(ClassLoader cl) {
        Class<?> c = null;
        try {
            c = Class.forName(CLS_SHADE_WINDOW, false, cl);
        } catch (Throwable ignored) {
        }
        if (c == null) {
            try {
                c = cl.loadClass(CLS_SHADE_WINDOW);
            } catch (Throwable ignored) {
            }
        }
        if (c == null) {
            IslandGlass.always("shadebar shade-window hook=miss");
            return;
        }
        boolean ok = false;
        for (String mn : new String[]{"onAttachedToWindow", "onFinishInflate"}) {
            try {
                Method m = c.getDeclaredMethod(mn);
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self instanceof ViewGroup) onHost((ViewGroup) self);
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
                ok = true;
            } catch (Throwable ignored) {
            }
        }
        IslandGlass.always("shadebar shade-window hook=" + ok);
    }

    private void onHost(ViewGroup v) {
        View old = hostRef.get();
        if (old != null && old != v) {
            restoreHighRefresh();
            hideIos();
            restoreHidden();
            removePreDraw();
            rowInfo = null;
            btnRefs.clear();
            btnScanAt = 0;
            gateRef = new WeakReference<>(null);
            gateLeafLogged = false;
        }
        hostRef = new WeakReference<View>(v);
    }

    private void hookShadeController(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.android.systemui.shade.ShadeControllerSceneImpl", false, cl);
            java.lang.reflect.Constructor<?>[] ctors = c.getDeclaredConstructors();
            java.lang.reflect.Constructor<?> ctor = null;
            for (java.lang.reflect.Constructor<?> x : ctors) {
                if (ctor == null || x.getParameterTypes().length > ctor.getParameterTypes().length) ctor = x;
            }
            if (ctor == null) return;
            module.hook(ctor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    shadeController = chain.getThisObject();
                } catch (Throwable ignored) {
                }
                return r;
            });
            IslandGlass.always("shadebar shade-controller hook=ok");
        } catch (Throwable t) {
            IslandGlass.always("shadebar shade-controller hook=miss " + t.getClass().getSimpleName());
        }
    }

    /** IosCC.collapse() 调用：优先用 ShadeController.collapseShade() 收起控制中心。 */
    static boolean collapseNow() {
        Object sc = shadeController;
        if (sc == null) return false;
        try {
            try {
                java.lang.reflect.Method m = sc.getClass().getMethod("collapseShade");
                m.setAccessible(true);
                m.invoke(sc);
                return true;
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m = sc.getClass().getMethod("collapseShade", boolean.class);
                m.setAccessible(true);
                m.invoke(sc, false);
                return true;
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m = sc.getClass().getMethod("instantCollapseShade");
                m.setAccessible(true);
                m.invoke(sc);
                return true;
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "collapseNow failed", t);
        }
        return false;
    }

    private void hookPanelFraction(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_PANEL_VC, false, cl);
            Method m = c.getDeclaredMethod("updateExpandedHeight$1");
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Float f = IosStatusBar.readFloat(chain.getThisObject(), "mExpandedFraction");
                    if (f != null) {
                        float nf = clamp01(f);
                        boolean wasOut = panelFraction > OUT_THRESHOLD;
                        boolean nowOut = nf > OUT_THRESHOLD;
                        boolean wasFull = panelFraction >= SHOW_THRESHOLD;
                        boolean nowFull = nf >= SHOW_THRESHOLD;
                        panelFraction = nf;
                        QShadeBar q = INSTANCE;
                        if ((wasOut != nowOut || wasFull != nowFull) && q != null) {
                            q.main.post(q::tickOnce);
                        }
                    }
                } catch (Throwable ignored) {
                }
                return r;
            });
            IslandGlass.always("shadebar panel hook=ok");
        } catch (Throwable t) {
            Log.i(TAG, "shade panel fraction hook unavailable: " + t);
        }
    }

    // ------------------------------------------------------------------ tick / visibility

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                tickOnce();
            } catch (Throwable t) {
                Log.w(TAG, "shadebar tick failed", t);
            }
            main.postDelayed(this, lastVisible ? TICK_VISIBLE_MS : TICK_HIDDEN_MS);
        }
    };

    private void tickOnce() {
        boolean enabled = Conf.flag("enabled", true);
        long now = SystemClock.uptimeMillis();
        boolean qs = false;
        boolean customOn = false;
        boolean expanded = false;
        float sf = 0f, pf = 0f, qf = 0f, nf = 0f, mf = 0f;
        boolean visible = false;
        View host = null;
        RowInfo info = null;
        if (enabled) {
            qs = readQsCustom(now);
            // active = 仿 iOS 状态栏总开关开启：无论控制中心定制开/关都要接管控制中心里的状态栏。
            // qs_custom_v2=false 时系统默认控制中心仍显示我们的状态栏（行位置 overlay），但不启用全屏仿 iOS 面板。
            customOn = true;
        }
        // v4.38：cc_layout=alone（默认）且真实参考 CC + qs_custom_v2 开 → 全屏 Alone 视图（不显示行 overlay）；
        // cc_layout=native 或 qs_custom_v2=false → v4.37 行 overlay 逻辑；enabled=false 恢复原生。
        boolean iosMode = customOn && qs && "alone".equals(ccLayout);
        iosModeOn = iosMode;
        if (!iosMode) hideIos();
        if (customOn) {
            sf = IosStatusBar.shadeFraction();
            pf = panelFraction;
            qf = qsCenterFraction(now);
            nf = panelViewFraction(now);
            mf = Math.max(Math.max(sf, pf), Math.max(qf, nf));
            // overlay 自身可见性（v4.36 提前隐藏）：未显示时 >=0.985 才显示；已显示时 <0.90 就隐藏，
            // 原生行仍 keepHidden/enforceHidden，不会露出 vivo 行；避免真实 CC 收起后 overlay 残留/闪。
            expanded = lastVisible ? (mf >= HIDE_THRESHOLD) : (mf >= SHOW_THRESHOLD);
            lastMf = mf;
            host = hostRef.get();
            if (!isUsableHost(host)) host = findHost(now);
            if (host != null) {
                // 下拉过程中（mf>0.02）也要尽快找到行并隐藏，避免过渡首帧闪出原生行；关闭时慢速重试
                info = resolveRow(host, now, expanded || mf > 0.02f);
                if (info != null && info.row != null) {
                    updateHideTargets(info);
                    enforceHidden();
                }
                // 无论行当前是否已找到/已布局都挂 preDraw：行若在打开瞬间才布局，preDraw 会先隐藏再画
                ensurePreDraw(host);
            }
            keepHidden = true;
            if (info != null && info.row != null) {
                String rn = info.name == null ? "?" : info.name;
                if (!rn.equals(lastKeepLogRow)) {
                    lastKeepLogRow = rn;
                    View rr = info.row;
                    IslandGlass.always("shadebar row-keep-hidden row=" + rn
                            + " hideN=" + (hiddenAlpha.size() + hiddenTextColor.size()
                            + hiddenImageAlpha.size())
                            + " rowA=" + round2(rr.getAlpha())
                            + " rowWH=" + rr.getWidth() + "x" + rr.getHeight()
                            + " mf=" + round2(mf) + " qf=" + round2(qf) + " qsc=" + qs);
                }
                if (!iosMode && expanded && !IosStatusBar.screenOffConfirmed()) {
                    View row = info.row;
                    if (row.getWidth() > 0 && row.getHeight() > 0 && !badRow(row, host)) {
                        visible = true;
                    }
                }
            }
            if (iosMode && expanded && !IosStatusBar.screenOffConfirmed() && host != null) {
                // iOS 全屏面板不依赖 vivo 行 rect：host 可用 + 展开阈值（0.985/0.05）即可显示
                visible = true;
            }
        } else {
            // 只有 qs_custom_v2=false 或 enabled=false 才恢复原生行 alpha（允许下一 tick 重新检测）
            keepHidden = false;
            lastKeepLogRow = "";
            lastVisible = false;
            lastAggressive = false;
            lastMf = 0f;
            restoreHidden();
            removePreDraw();
            if (overlay != null && overlay.getVisibility() != View.GONE) {
                overlay.setVisibility(View.GONE);
            }
        }

        // v4.38 真实屏幕背景预抓：每 tick（含 mf<=0.004 清缓存/代际）通知 IosCC；不等 onShown/start()。
        try {
            Context hc = host != null ? host.getContext() : context();
            if (hc != null) IosCC.noteShade(hc, mf);
        } catch (Throwable t) {
            if (!noteShadeErrLogged) {
                noteShadeErrLogged = true;
                try {
                    IslandGlass.always("shadebar noteShade err " + t.getClass().getSimpleName());
                } catch (Throwable ignored) {
                }
            }
        }

        if (customOn && iosMode) {
            // Alone：不显示/不 attach IosBarView 行 overlay；显示全屏 IosControlCenterView（z3900，host MATCH_PARENT）。
            if (overlay != null && overlay.getVisibility() != View.GONE) {
                overlay.setVisibility(View.GONE);
            }
            if (visible && host instanceof ViewGroup) {
                showIos((ViewGroup) host);
            }
        } else if (customOn && visible) {
            if (overlay == null) createOverlay(host.getContext());
            IosBarView b = overlay;
            if (b == null) {
                visible = false;
            } else {
                try {
                    IosStatusBar s = IosStatusBar.current();
                    IosBarView mainBar = s != null ? s.mainBarForTint() : null;
                    if (mainBar != null && mainBar != b) b.shareStateFrom(mainBar);
                    if (b.getParent() != host) attachOverlay((ViewGroup) host);
                    if (b.getParent() == host) {
                        updateHeight(b);
                        if (mainBar != null && mainBar.getContentCenterY() > 0f) {
                            b.setContentCenterY(mainBar.getContentCenterY());
                        }
                        syncTint(b);
                        scanButtons(host, now);
                        if (!syncGeometry(true)) visible = false;
                        if (visible) {
                            if (b.getVisibility() != View.VISIBLE) b.setVisibility(View.VISIBLE);
                            if (((ViewGroup) host).indexOfChild(b)
                                    != ((ViewGroup) host).getChildCount() - 1) {
                                b.bringToFront();
                            }
                            enforceHidden();
                        }
                    } else {
                        visible = false;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "shadebar attach failed", t);
                    visible = false;
                }
            }
        }
        if (customOn) {
            if (visible) {
                lastVisible = true;
            } else {
                // overlay 不显示（收起 <0.90 / 下拉未到 0.985 / 熄屏 / 行缺失）：overlay GONE，
                // 但原生行继续保持隐藏（不调用 restoreHidden），所以不会闪出 vivo 状态栏。
                if (!iosMode && lastVisible && now - lastRowHideLogAt > 1000L) {
                    lastRowHideLogAt = now;
                    try {
                        IslandGlass.always("shadebar row-overlay hide mf=" + round2(mf));
                    } catch (Throwable ignored) {
                    }
                }
                lastVisible = false;
                if (overlay != null && overlay.getVisibility() != View.GONE) {
                    overlay.setVisibility(View.GONE);
                }
                if (iosMode) hideIos();
                enforceHidden();
            }
        }

        // v4.38 Alone 日志：显隐切换各一次 `shadebar alone show/hide mf=..`
        boolean aloneNow = customOn && iosMode && visible;
        if (aloneNow != lastAloneLogged) {
            lastAloneLogged = aloneNow;
            try {
                IslandGlass.always("shadebar alone " + (aloneNow ? "show" : "hide")
                        + " mf=" + round2(mf));
            } catch (Throwable ignored) {
            }
        }

        // v4.36 header：仅“真实参考 CC(qs=true) + 开关 cc_native_header 开 + 行 overlay 可见（非 Alone）”时启用；
        // qs=false(系统默认 CC)、开关关、隐藏/收起/熄屏/关闭定制时恢复原时间/制式绘制。
        if (overlay != null) {
            boolean hdrOn = customOn && visible && qs && !iosMode
                    && Conf.flag("cc_native_header", true);
            if (hdrOn) applyIos26Header(overlay, host, now);
            else clearIos26Header(overlay, now);
        }

        // v4.35 120Hz：真实原生 CC 展开/显示期间给窗口设 preferredRefreshRate=120，收起/熄屏/关闭/宿主丢失时恢复原值。
        // 放在行 overlay 逻辑之后，与 overlay 是否命中行解耦（只要 CC 实际展开就尝试）；失败只记一次并放弃，不崩。
        // 注意：overlay 在 mf<0.90 就隐藏了，但真实 CC 可能还在 0.90→0 收起动画中；
        // 120Hz 继续保留到 mf<0.02，避免收起尾声掉回 60Hz 卡顿。
        boolean wantHz = enabled && customOn && host != null
                && !IosStatusBar.screenOffConfirmed() && (expanded || mf >= 0.02f);
        if (wantHz) {
            enableHighRefresh(host);
        } else {
            restoreHighRefresh();
        }

        // 日志（精简）：overlay 可见性变化 / 可见时 5s / 展开但还在找行 3s
        boolean changed = visible != loggedVisible;
        if (changed || (visible && now - lastLogAt > 5000L)
                || (customOn && expanded && !visible && now - lastLogAt > 3000L)) {
            lastLogAt = now;
            loggedVisible = visible;
            StringBuilder sb = new StringBuilder("shadebar vis=").append(visible ? "V" : "G")
                    .append(" exp=").append(expanded).append(" qsc=").append(qs)
                    .append(" mf=").append(round2(mf))
                    .append(" sf=").append(round2(sf)).append(" pf=").append(round2(pf))
                    .append(" qf=").append(round2(qf)).append(" nf=").append(round2(nf))
                    .append(" kh=").append(keepHidden ? 1 : 0)
                    .append(" style=").append(iosMode ? STYLE_IOS : "row");
            RowInfo li = info != null ? info : rowInfo;
            if (li != null && li.row != null) {
                sb.append(" row=").append(li.name)
                        .append(" rect=").append(lastRowRect[0]).append(",").append(lastRowRect[1])
                        .append(",").append(lastRowRect[2]).append("x").append(lastRowRect[3])
                        .append(" oy=").append(lastOverlayY)
                        .append(" fg=#ffffffff")
                        .append(" rowA=").append(round2(li.row.getAlpha()))
                        .append(" btn=").append(lastGuard[0]).append("/").append(lastGuard[1])
                        .append(" hideN=").append(hiddenAlpha.size() + hiddenTextColor.size()
                                + hiddenImageAlpha.size());
            } else {
                sb.append(" row=miss");
            }
            sb.append(" host=").append(hostRef.get() == null ? "null"
                    : hostRef.get().getClass().getSimpleName());
            IslandGlass.always(sb.toString());
        }
        if (enabled && loggedQsc != qs) {
            loggedQsc = qs;
            IslandGlass.always("shadebar qs_custom_v2=" + qs);
        }
        if (!ccLayout.equals(loggedLayout)) {
            loggedLayout = ccLayout;
            try {
                IslandGlass.always("shadebar cc_layout=" + ccLayout);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ iOS full-screen CC view

    private void attachIosView(ViewGroup host) {
        if (host == null) return;
        IosControlCenterView v = ccView;
        try {
            if (v == null) {
                v = new IosControlCenterView(host.getContext());
                v.setTag("ioscc_view");
                v.setVisibility(View.GONE);
                v.setTranslationZ(CC_VIEW_Z);
                ccView = v;
            }
            if (v.getParent() != host) {
                ViewParent old = v.getParent();
                if (old instanceof ViewGroup) ((ViewGroup) old).removeView(v);
                ViewGroup.LayoutParams lp;
                if (host instanceof FrameLayout) {
                    lp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                } else {
                    lp = new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                }
                host.addView(v, lp);
            }
            v.setTranslationZ(CC_VIEW_Z);
            v.setTopInset(overlayHeight());
        } catch (Throwable t) {
            Log.w(TAG, "shadebar ios cc attach failed", t);
        }
    }

    private void showIos(ViewGroup host) {
        attachIosView(host);
        IosControlCenterView v = ccView;
        if (v == null) return;
        try {
            if (v.getVisibility() != View.VISIBLE) v.setVisibility(View.VISIBLE);
            v.setTopInset(overlayHeight());
            v.setTranslationZ(CC_VIEW_Z);
            if (!ccShown) {
                ccShown = true;
                v.onShown();
            }
        } catch (Throwable t) {
            Log.w(TAG, "shadebar ios show failed", t);
        }
    }

    private void hideIos() {
        IosControlCenterView v = ccView;
        if (v != null) {
            try {
                if (v.getVisibility() != View.GONE) v.setVisibility(View.GONE);
                if (ccShown) {
                    ccShown = false;
                    v.onHidden();
                }
            } catch (Throwable t) {
                Log.w(TAG, "shadebar ios hide failed", t);
            }
        }
    }

    // ------------------------------------------------------------------ v4.35 控制中心 120Hz

    private void logHz(String msg) {
        try {
            IslandGlass.always(msg);
        } catch (Throwable ignored) {
        }
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    /** 记录一次失败并放弃后续 120Hz 尝试；LP 字段回滚，避免把窗口留在改了一半的状态。 */
    private void failHz(String why) {
        hzSkip = true;
        hzApplied = false;
        try {
            if (hzLp != null) hzLp.preferredRefreshRate = hzOrigRate;
        } catch (Throwable ignored) {
        }
        if (!hzFailLogged) {
            hzFailLogged = true;
            logHz("ioscc 120hz fail " + (why == null ? "" : why));
        }
    }

    private static boolean supportsHighRefresh(View v) {
        try {
            Display d = null;
            try {
                if (v != null) d = v.getDisplay();
            } catch (Throwable ignored) {
            }
            if (d == null && v != null) {
                try {
                    DisplayManager dm = (DisplayManager) v.getContext()
                            .getSystemService(Context.DISPLAY_SERVICE);
                    if (dm != null) d = dm.getDisplay(Display.DEFAULT_DISPLAY);
                } catch (Throwable ignored) {
                }
            }
            if (d == null) return false;
            try {
                Display.Mode[] modes = d.getSupportedModes();
                if (modes != null) {
                    for (Display.Mode m : modes) {
                        if (m != null && m.getRefreshRate() >= 119.5f) return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Display.Mode cur = d.getMode();
                if (cur != null && cur.getRefreshRate() >= 119.5f) return true;
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 取窗口根视图的 WindowManager.LayoutParams：优先 getLayoutParams，退回 ViewRootImpl.mWindowAttributes。 */
    private static WindowManager.LayoutParams windowLpFor(View root, View host) {
        try {
            if (root != null) {
                ViewGroup.LayoutParams lp = root.getLayoutParams();
                if (lp instanceof WindowManager.LayoutParams) return (WindowManager.LayoutParams) lp;
            }
            if (host != null && host != root) {
                ViewGroup.LayoutParams lp = host.getLayoutParams();
                if (lp instanceof WindowManager.LayoutParams) return (WindowManager.LayoutParams) lp;
            }
            View base = root != null ? root : host;
            if (base != null) {
                ViewParent p = base.getParent();
                for (int i = 0; p != null && i < 4; i++) {
                    try {
                        Field f = p.getClass().getDeclaredField("mWindowAttributes");
                        f.setAccessible(true);
                        Object o = f.get(p);
                        if (o instanceof WindowManager.LayoutParams) {
                            return (WindowManager.LayoutParams) o;
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        p = p.getParent();
                    } catch (Throwable ignored) {
                        p = null;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 控制中心显示时尝试把所在窗口 preferredRefreshRate 设为 120f；仅当面板支持 >=119.5Hz；失败回滚放弃。 */
    private void enableHighRefresh(View host) {
        if (hzApplied || hzSkip || host == null) return;
        View root = null;
        try {
            root = host.getRootView();
        } catch (Throwable ignored) {
        }
        if (root == null) root = host;
        try {
            if (!supportsHighRefresh(root)) {
                hzSkip = true;
                if (!hzFailLogged) {
                    hzFailLogged = true;
                    logHz("ioscc 120hz fail no>=119.5 mode");
                }
                return;
            }
            WindowManager wm = null;
            try {
                wm = (WindowManager) root.getContext().getSystemService(Context.WINDOW_SERVICE);
            } catch (Throwable ignored) {
            }
            if (wm == null) {
                failHz("no window manager");
                return;
            }
            WindowManager.LayoutParams lp = windowLpFor(root, host);
            if (lp == null) {
                failHz("no window LP");
                return;
            }
            hzTarget = root;
            hzLp = lp;
            hzOrigRate = lp.preferredRefreshRate;
            lp.preferredRefreshRate = 120f;
            try {
                wm.updateViewLayout(root, lp);
            } catch (Throwable t) {
                try {
                    lp.preferredRefreshRate = hzOrigRate;
                } catch (Throwable ignored) {
                }
                try {
                    wm.updateViewLayout(root, lp);
                } catch (Throwable ignored) {
                }
                failHz("update " + t.getClass().getSimpleName());
                hzTarget = null;
                hzLp = null;
                return;
            }
            hzApplied = true;
            logHz("ioscc 120hz on orig=" + hzOrigRate);
        } catch (Throwable t) {
            failHz("enable " + t.getClass().getSimpleName());
            hzTarget = null;
            hzLp = null;
        }
    }

    /** 控制中心隐藏/切后台时恢复窗口原 preferredRefreshRate；失败只记一次 fail，不再重试。 */
    private void restoreHighRefresh() {
        if (!hzApplied) return;
        hzApplied = false;
        View target = hzTarget;
        WindowManager.LayoutParams lp = hzLp;
        float orig = hzOrigRate;
        boolean ok = false;
        String err = "";
        try {
            if (target != null) {
                WindowManager.LayoutParams cur = windowLpFor(target, null);
                if (cur != null) lp = cur;
                WindowManager wm = null;
                try {
                    wm = (WindowManager) target.getContext().getSystemService(Context.WINDOW_SERVICE);
                } catch (Throwable ignored) {
                }
                if (wm != null && lp != null) {
                    lp.preferredRefreshRate = orig;
                    wm.updateViewLayout(target, lp);
                    ok = true;
                } else {
                    err = "no wm/lp";
                }
            } else {
                err = "no target";
            }
        } catch (Throwable t) {
            err = t.getClass().getSimpleName();
        }
        hzTarget = null;
        hzLp = null;
        if (ok) {
            logHz("ioscc 120hz off");
        } else {
            failHz("restore " + err);
        }
    }

    // ------------------------------------------------------------------ v4.36 header（真实 CC 顶部日期/农历/运营商）

    private void headerErr(String where, Throwable t) {
        if (hdrErrLogged) return;
        hdrErrLogged = true;
        try {
            IslandGlass.always("ioscc header err " + where + " "
                    + (t == null ? "?" : t.getClass().getSimpleName()));
        } catch (Throwable ignored) {
        }
    }

    /** 真实 CC + header 开关开 + overlay 可见：date 来自 IosCC.dateHeader()，carrier 来自数据卡运营商 + HD。 */
    private void applyIos26Header(IosBarView b, View host, long now) {
        if (b == null) return;
        String date = "";
        String carrier = "";
        try {
            Context hc = host != null ? host.getContext() : context();
            if (hc != null) {
                IosCC cc = IosCC.get(hc);
                if (cc != null) {
                    String d = cc.dateHeader();
                    if (d != null) date = d.replace('\n', ' ').replace('\r', ' ').trim();
                }
            }
        } catch (Throwable t) {
            headerErr("date", t);
        }
        try {
            carrier = b.headerCarrier();
        } catch (Throwable t) {
            headerErr("carrier", t);
        }
        try {
            b.setIos26Header(true, date, carrier);
        } catch (Throwable t) {
            headerErr("set", t);
        }
        if (!hdrLoggedOn) {
            hdrLoggedOn = true;
            if (now - lastHdrLogAt >= 500L) {
                lastHdrLogAt = now;
                try {
                    IslandGlass.always("ioscc header on date=" + date + " carrier=" + carrier);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 退出 header：恢复原时间/5G 绘制；off 日志每次 on→off 一次（500ms 节流）。 */
    private void clearIos26Header(IosBarView b, long now) {
        if (b == null) return;
        try {
            b.setIos26Header(false, "", "");
        } catch (Throwable t) {
            headerErr("clear", t);
        }
        if (hdrLoggedOn) {
            hdrLoggedOn = false;
            if (now - lastHdrLogAt >= 500L) {
                lastHdrLogAt = now;
                try {
                    IslandGlass.always("ioscc header off");
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** preDraw 里兜底：行视图若在打开瞬间才 inflate/有尺寸，先在绘制前隐藏（150ms 节流，避免每帧扫描）。 */
    private void tryHideNow() {
        // 只在已显示或下拉过程中/展开附近补扫；QS 关闭时由 tick 慢速重试，避免主线程高频扫描
        if (!lastVisible && lastMf <= 0.02f) return;
        View host = preDrawHost != null ? preDrawHost : hostRef.get();
        if (host == null || !isUsableHost(host)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPreScanAt < 120L) return;
        lastPreScanAt = now;
        RowInfo info = resolveRow(host, now, true);
        if (info != null && info.row != null) {
            updateHideTargets(info);
            enforceHidden();
        }
    }

    /** 读 qs_custom_v2：本地 provider（我们的 CcSettingsProvider），缓存 1.5s，不可用默认 true。
     *  v4.34 起不再读取 cc_style（统一玻璃风仿 iOS 控制中心，无经典三页切换）。 */
    private boolean readQsCustom(long now) {
        if (now - qsCustomAt < PROVIDER_CACHE_MS) return qsCustom;
        try {
            Context c = context();
            if (c == null) return qsCustom; // 还没拿到 Context，不写缓存，下个 tick 再试
            qsCustomAt = now;
            Bundle b = c.getContentResolver().call(Uri.parse(PROVIDER), "get", null, null);
            if (b != null) {
                if (b.containsKey("qs_custom_v2")) {
                    qsCustom = b.getBoolean("qs_custom_v2", true);
                } else {
                    qsCustom = true;
                }
                String lay = null;
                try {
                    lay = b.getString("cc_layout");
                } catch (Throwable ignored) {
                }
                ccLayout = (lay != null && "native".equalsIgnoreCase(lay.trim()))
                        ? "native" : "alone";
            } else {
                qsCustom = true;
                ccLayout = "alone";
            }
        } catch (Throwable t) {
            qsCustomAt = now;
            qsCustom = true;
            ccLayout = "alone";
        }
        return qsCustom;
    }

    // ------------------------------------------------------------------ overlay lifecycle

    private Context context() {
        IosStatusBar s = IosStatusBar.current();
        Context c = s != null ? s.shadeContext() : null;
        if (c != null) return c;
        View h = hostRef.get();
        if (h != null) return h.getContext();
        View qs = qsCenterRef.get();
        if (qs != null) return qs.getContext();
        return null;
    }

    private void createOverlay(Context ctx) {
        try {
            IosBarView b = new IosBarView(ctx);
            b.setTag("iosbar_shade");
            b.setOverlayMode(true);
            b.setClickable(false);
            b.setFocusable(false);
            b.setFocusableInTouchMode(false);
            b.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            b.setVisibility(View.GONE);
            b.setTranslationZ(4000f);
            b.setTintSource(this::syncTint);
            b.reload();
            overlay = b;
            IslandGlass.always("shadebar overlay created");
        } catch (Throwable t) {
            Log.w(TAG, "shadebar create overlay failed", t);
        }
    }

    private void attachOverlay(ViewGroup host) {
        IosBarView b = overlay;
        if (b == null || host == null) return;
        try {
            ViewParent old = b.getParent();
            if (old instanceof ViewGroup) ((ViewGroup) old).removeView(b);
        } catch (Throwable ignored) {
        }
        int h = overlayHeight();
        ViewGroup.LayoutParams lp;
        if (host instanceof FrameLayout) {
            lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.TOP | Gravity.START);
        } else {
            lp = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        }
        try {
            host.addView(b, lp);
            b.bringToFront();
            b.setTranslationZ(4000f);
            b.setTranslationY(0f);
        } catch (Throwable t) {
            Log.w(TAG, "shadebar addView failed", t);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastAttachLogAt > 1500L) {
            lastAttachLogAt = now;
            IslandGlass.always("shadebar host=" + host.getClass().getSimpleName()
                    + " w=" + host.getWidth() + " h=" + host.getHeight()
                    + " padT=" + host.getPaddingTop() + " barH=" + h);
        }
    }

    private void updateHeight(IosBarView b) {
        int want = overlayHeight();
        ViewGroup.LayoutParams lp = b.getLayoutParams();
        if (lp != null && lp.height != want) {
            lp.height = want;
            try {
                b.setLayoutParams(lp);
            } catch (Throwable ignored) {
            }
        }
    }

    private int overlayHeight() {
        IosStatusBar s = IosStatusBar.current();
        int h = s != null ? s.mainBarHeight() : 0;
        if (h > 0) {
            cachedBarHeight = h;
            return h;
        }
        if (cachedBarHeight > 0) return cachedBarHeight;
        try {
            Context c = context();
            if (c != null) {
                int id = c.getResources().getIdentifier(
                        "status_bar_height", "dimen", "android");
                if (id != 0) h = c.getResources().getDimensionPixelSize(id);
            }
        } catch (Throwable ignored) {
        }
        if (h <= 0) h = 110;
        cachedBarHeight = h;
        return h;
    }

    // ------------------------------------------------------------------ host discovery

    private static boolean isUsableHost(View v) {
        return v instanceof ViewGroup && v.isAttachedToWindow() && v.getWidth() > 0;
    }

    private View findHost(long now) {
        View hooked = hostRef.get();
        if (isUsableHost(hooked)) return hooked;
        if (now - hostScanAt < 400L) return null;
        hostScanAt = now;
        View v = scanWindows(SUFFIX_SHADE_WINDOW, 6, 2000);
        String how = "shade-window";
        if (v == null) {
            View qs = qsCenterRef.get();
            if (qs != null) {
                View r = qs.getRootView();
                if (isUsableHost(r)) {
                    v = r;
                    how = "qs-root";
                }
            }
        }
        if (v == null) {
            IosStatusBar s = IosStatusBar.current();
            View r = s != null ? s.psbvRootForShade() : null;
            if (isUsableHost(r)) {
                v = r;
                how = "psbv-root";
            }
        }
        if (v != null) {
            if (v != hooked) {
                restoreHighRefresh();
                hideIos();
                restoreHidden();
                removePreDraw();
                rowInfo = null;
                btnRefs.clear();
                btnScanAt = 0;
                gateRef = new WeakReference<>(null);
                gateLeafLogged = false;
                hostRef = new WeakReference<>(v);
            }
            long t = SystemClock.uptimeMillis();
            if (t - lastAttachLogAt > 1500L) {
                lastAttachLogAt = t;
                IslandGlass.always("shadebar host-found via=" + how
                        + " cls=" + v.getClass().getSimpleName());
            }
        }
        return v;
    }

    // ------------------------------------------------------------------ vivo QS status row

    private static boolean isBtnId(int id) {
        return id == BTN_EDIT || id == BTN_POWER;
    }

    private static boolean isBtn(View v) {
        try {
            return v != null && isBtnId(v.getId());
        } catch (Throwable t) {
            return false;
        }
    }

    private static View parentView(View v) {
        try {
            ViewParent p = v.getParent();
            return p instanceof View ? (View) p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isDescendant(View v, View ancestor) {
        if (v == null || ancestor == null) return false;
        if (v == ancestor) return true;
        View cur = v;
        for (int i = 0; i < 60 && cur != null; i++) {
            if (cur == ancestor) return true;
            cur = parentView(cur);
        }
        return false;
    }

    private static final HashMap<Integer, String> ID_NAMES = new HashMap<>();

    private static String resName(View v) {
        if (v == null) return null;
        int id;
        try {
            id = v.getId();
        } catch (Throwable t) {
            return null;
        }
        if (id == View.NO_ID || id == 0) return null;
        String n = ID_NAMES.get(id);
        if (n != null) return n;
        try {
            n = v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            n = "";
        }
        if (ID_NAMES.size() < 4096) ID_NAMES.put(id, n);
        return n.isEmpty() ? null : n;
    }

    private static String shortView(View v) {
        if (v == null) return "null";
        String n = resName(v);
        try {
            return (n != null ? n : v.getClass().getSimpleName())
                    + "#" + Integer.toHexString(v.getId()) + " "
                    + v.getWidth() + "x" + v.getHeight();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 反射参考 smali QsRowDown 的静态 View 字段（status / firstLine / header；同一 dex；拿不到返回 null）。 */
    private static View reflectQsRowField(String name, View hostOrNull) {
        try {
            ClassLoader cl = QShadeBar.class.getClassLoader();
            Class<?> c;
            try {
                c = Class.forName(REF_QSROW, false, cl);
            } catch (Throwable t) {
                c = Class.forName(REF_QSROW);
            }
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof View) {
                View w = (View) v;
                // v4.28：隐藏不要求已布局/在顶部；只要 attached 且在本宿主树内即可（宽高可为 0）
                if (!w.isAttachedToWindow()) return null;
                if (hostOrNull != null && !isDescendant(w, hostOrNull)) return null;
                return w;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 一次 DFS 在 host 树里找 3 个资源名：0=vivo_split_qs_status_icons_container, 1=first_line_qs_status_icon, 2=qs_header。 */
    private static View[] scanNames(View host) {
        View[] out = new View[3];
        int[] budget = new int[]{6000};
        scanNamesDfs(host, 0, 24, budget, out);
        return out;
    }

    private static void scanNamesDfs(View v, int depth, int maxDepth, int[] budget, View[] out) {
        if (v == null || depth > maxDepth || budget[0]-- <= 0) return;
        if (out[0] != null && out[1] != null && out[2] != null) return;
        String n = resName(v);
        if (n != null) {
            if (out[0] == null && RES_SPLIT.equals(n)) out[0] = v;
            else if (out[1] == null && RES_FIRST_LINE.equals(n)) out[1] = v;
            else if (out[2] == null && RES_HEADER.equals(n)) out[2] = v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int cnt = g.getChildCount();
            for (int i = 0; i < cnt; i++) {
                scanNamesDfs(g.getChildAt(i), depth + 1, maxDepth, budget, out);
            }
        }
    }

    private static View lca(View a, View b, View root) {
        if (a == null || b == null) return null;
        Set<View> anc = new HashSet<>();
        View cur = a;
        for (int i = 0; i < 60 && cur != null; i++) {
            anc.add(cur);
            if (cur == root) break;
            cur = parentView(cur);
        }
        cur = b;
        for (int i = 0; i < 60 && cur != null; i++) {
            if (anc.contains(cur)) return cur;
            if (cur == root) break;
            cur = parentView(cur);
        }
        return null;
    }

    private static boolean inSameBand(View a, View b) {
        try {
            int[] ra = new int[2], rb = new int[2];
            a.getLocationOnScreen(ra);
            b.getLocationOnScreen(rb);
            int top = Math.max(ra[1], rb[1]);
            int bot = Math.min(ra[1] + a.getHeight(), rb[1] + b.getHeight());
            return bot - top > Math.min(a.getHeight(), b.getHeight()) * 0.3f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 行/容器是否合理：不能是 host、不能太小（图标级）、不能是整屏容器、必须在顶部区域。 */
    private static boolean badRow(View row, View host) {
        if (row == null || host == null || row == host || !row.isAttachedToWindow()) return true;
        int w = row.getWidth(), h = row.getHeight();
        if (w <= 0 || h <= 0) return true;
        if (w < host.getWidth() * 0.30f) return true;
        if (h < 20 || h > Math.min(520, host.getHeight() * 0.35f)) return true;
        try {
            int[] rl = new int[2], hl = new int[2];
            row.getLocationOnScreen(rl);
            host.getLocationOnScreen(hl);
            int y = rl[1] - hl[1];
            if (y < -40 || y > host.getHeight() * 0.40f) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * v4.28 隐藏目标用的宽松行判断：不要求已在顶部区域、不要求已布局（宽高 0 也允许，先 alpha=0，
     * 等布局/打开后 preDraw 每帧保持隐藏）；但排除 host、明显过高容器、已布局但过窄的图标级 view。
     */
    private static boolean isHideRow(View row, View host) {
        if (row == null || host == null || row == host || !row.isAttachedToWindow()) return false;
        int w = row.getWidth(), h = row.getHeight();
        if (h > Math.min(520, host.getHeight() * 0.35f)) return false;
        if (w > 0 && w < host.getWidth() * 0.30f) return false;
        return true;
    }

    private static void addAnchor(List<View> out, View v, View host) {
        if (v == null || v == host || !v.isAttachedToWindow()) return;
        if (!isDescendant(v, host)) return;
        // v4.28：未布局（宽高 0）的锚点也保留，便于关闭状态下也先把行隐藏
        if (!out.contains(v)) out.add(v);
    }

    private static View pickSingle(List<View> anchors, View host) {
        for (View a : anchors) {
            if (a == null) continue;
            if (isHideRow(a, host)) return a;
            View p = parentView(a);
            if (p != null && p != host && isHideRow(p, host)) return p;
        }
        return null;
    }

    private static boolean isFullRow(View v, View host) {
        if (!isHideRow(v, host)) return false;
        int w = v.getWidth();
        if (w <= 0) return false; // 宽 0 未布局，交给通用逻辑
        return w >= host.getWidth() * 0.85f && v.getHeight() <= 360;
    }

    /**
     * 若 row 只是半行（左/右一部分），把同一父容器里与 row 同一横带、体量相近的兄弟也加入隐藏目标，
     * 保证整行内容都被替换（按钮子树由 hideExceptButtons 保留）。
     */
    private void addBandSiblings(RowInfo info, View host) {
        View row = info.row;
        if (row == null || row.getWidth() <= 0 || row.getHeight() <= 0
                || row.getWidth() >= host.getWidth() * 0.85f) return;
        View parent = parentView(row);
        if (!(parent instanceof ViewGroup) || parent == host) return;
        ViewGroup g = (ViewGroup) parent;
        int rh = row.getHeight();
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c == null || c == row || c == host || c == overlay
                    || info.roots.contains(c)) continue;
            if (c.getWidth() <= 0 || c.getHeight() <= 0) continue;
            if (c.getHeight() > rh * 2 + 80 || c.getHeight() > host.getHeight() * 0.30f) continue;
            if (isDescendant(row, c)) continue;
            if (!inSameBand(c, row)) continue;
            info.roots.add(c);
        }
    }

    private RowInfo computeRow(View host) {
        View[] named = scanNames(host);
        View statusField = reflectQsRowField("status", host);
        View refFirst = reflectQsRowField("firstLine", null);
        View refHeader = reflectQsRowField("header", null);
        View split = named[0], firstLine = named[1], header = named[2];
        View gate = refFirst != null ? refFirst : (firstLine != null ? firstLine : refHeader);
        if (gate == null && firstLine == null) gate = header;
        if (gate != null) gateRef = new WeakReference<>(gate);
        List<View> anchors = new ArrayList<>();
        addAnchor(anchors, statusField, host);
        addAnchor(anchors, split, host);
        addAnchor(anchors, firstLine, host);
        if (anchors.isEmpty()) return null;
        View row = null;
        // 优先 status / split（v4.28：只要 attached 在宿主内；即使还没布局/在屏幕外也用，先把行 alpha 压 0）
        if (statusField != null && isHideRow(statusField, host)) row = statusField;
        else if (split != null && isHideRow(split, host)) row = split;
        if (row == null) {
            if (anchors.size() == 1) {
                row = anchors.get(0);
            } else {
                row = anchors.get(0);
                for (int i = 1; i < anchors.size(); i++) {
                    View l = lca(row, anchors.get(i), host);
                    if (l == null || l == host) {
                        row = null;
                        break;
                    }
                    row = l;
                }
                if (row == null || !isHideRow(row, host)) row = pickSingle(anchors, host);
            }
        }
        if (row == null) return null;
        // 已布局但只是半行/窄容器时向上找父级（最多 3 层）；宽 0 未布局时不爬，避免误取整屏容器
        for (int i = 0; i < 3; i++) {
            if (row == host || row == null) break;
            int w = row.getWidth();
            if (w <= 0 || w >= host.getWidth() * 0.85f) break;
            View p = parentView(row);
            if (p == null || p == host || !isHideRow(p, host)) break;
            row = p;
        }
        if (!isHideRow(row, host)) {
            row = pickSingle(anchors, host);
            if (row == null || !isHideRow(row, host)) return null;
        }
        RowInfo info = new RowInfo();
        info.row = row;
        String name = resName(row);
        info.name = name != null ? name : row.getClass().getSimpleName();
        info.roots.add(row);
        // 行外的命名锚点（firstLine/split 等）也隐藏；不再要求同横带（关闭/过渡时可能已位移）
        for (View a : anchors) {
            if (a == null || a == row || isDescendant(a, row)) continue;
            if (!info.roots.contains(a)) info.roots.add(a);
        }
        addBandSiblings(info, host);
        long t = SystemClock.uptimeMillis();
        if (t - lastRowLogAt > 30000L || !info.name.equals(lastRowName)) {
            lastRowLogAt = t;
            lastRowName = info.name;
            IslandGlass.always("shadebar row-found row=" + info.name
                    + " status=" + shortView(statusField)
                    + " split=" + shortView(split)
                    + " first=" + shortView(firstLine)
                    + " header=" + shortView(header)
                    + " roots=" + info.roots.size()
                    + " wh=" + row.getWidth() + "x" + row.getHeight()
                    + " btnInRow=" + containsButton(row, 0));
        }
        return info;
    }

    /**
     * 找/缓存原生行。v4.28：隐藏目标不要求行在顶部（关闭/下拉/收起时也要隐藏）；aggressive=展开中
     * （重扫 2s、未找到 250ms 重试，并在刚进入展开时强制重扫一次以补上同带兄弟）；否则 15s 重扫、
     * 未找到 800ms 重试，减少主线程扫描。
     */
    private RowInfo resolveRow(View host, long now, boolean aggressive) {
        RowInfo cur = rowInfo;
        boolean force = aggressive && !lastAggressive;
        lastAggressive = aggressive;
        long gap = aggressive ? 2000L : 15000L;
        if (cur != null && cur.row != null && cur.row.isAttachedToWindow()
                && isDescendant(cur.row, host) && isHideRow(cur.row, host)) {
            if (!force && now - rowInfoAt < gap) return cur;
            rowInfoAt = now;
            RowInfo fresh = computeRow(host);
            if (fresh != null && fresh.row != null) {
                if (fresh.row != cur.row) restoreHidden();
                rowInfo = fresh;
                return fresh;
            }
            return cur;
        }
        long retry = aggressive ? 200L : 3000L;
        if (!force && now - rowInfoAt < retry) return cur;
        rowInfoAt = now;
        RowInfo fresh = computeRow(host);
        if (fresh != null && fresh.row != null) {
            if (cur == null || cur.row != fresh.row) restoreHidden();
            rowInfo = fresh;
            return fresh;
        }
        if (cur != null && (cur.row == null || !cur.row.isAttachedToWindow())) rowInfo = null;
        return rowInfo;
    }

    // ------------------------------------------------------------------ hiding native row (keep + / power)

    private void updateHideTargets(RowInfo info) {
        List<View> roots = info != null ? info.roots : null;
        boolean same = roots != null && roots.size() == hideRoots.size();
        if (same) {
            for (int i = 0; i < roots.size(); i++) {
                if (roots.get(i) != hideRoots.get(i)) {
                    same = false;
                    break;
                }
            }
        }
        if (!same) {
            restoreHidden();
            hideRoots.clear();
            if (roots != null) hideRoots.addAll(roots);
        }
        View rr = info != null ? info.row : null;
        boolean special = false;
        if (rr != null) {
            try {
                special = isGate(rr) || containsButton(rr, 0);
            } catch (Throwable ignored) {
            }
        }
        rowHasButtons = special;
        applyHide();
    }

    private static boolean isGate(View v) {
        if (v == null) return false;
        if (RES_FIRST_LINE.equals(resName(v))) return true;
        QShadeBar q = INSTANCE;
        if (q == null) return false;
        View g = q.gateRef.get();
        return g != null && g == v;
    }

    private void applyHide() {
        View row = rowInfo != null ? rowInfo.row : null;
        for (int i = 0; i < hideRoots.size(); i++) {
            View r = hideRoots.get(i);
            if (r == null || r == overlay) continue;
            boolean isRowRoot = row != null && r == row;
            // v4.28：行根只要自身不是 firstLine 门控且不含 +/⏻ 按钮，就直接整行 alpha=0
            // （父 alpha 不影响 firstLine.getAlpha()/isShown()，QsRowDown 门控与位移照常；也无需逐子隐藏）。
            if (isRowRoot && !isGate(r) && !containsButton(r, 0)) {
                setHidden(r);
                continue;
            }
            if (isGate(r)) {
                hideGate(r);
            } else if (containsButton(r, 0) || containsGate(r, 0)) {
                hideSpecial(r, 0);
            } else {
                setHidden(r);
            }
        }
    }

    private void enforceHidden() {
        if (hiddenAlpha.isEmpty() && hiddenTextColor.isEmpty() && hiddenImageAlpha.isEmpty()) return;
        for (View v : hiddenAlpha.keySet()) {
            if (v == null) continue;
            try {
                if (v.getAlpha() != 0f) v.setAlpha(0f);
            } catch (Throwable ignored) {
            }
        }
        for (View v : hiddenTextColor.keySet()) {
            if (v instanceof android.widget.TextView) {
                try {
                    if (((android.widget.TextView) v).getCurrentTextColor() != 0) {
                        ((android.widget.TextView) v).setTextColor(0);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (View v : hiddenImageAlpha.keySet()) {
            if (v instanceof android.widget.ImageView) {
                try {
                    if (((android.widget.ImageView) v).getImageAlpha() != 0) {
                        ((android.widget.ImageView) v).setImageAlpha(0);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 恢复原生行：
     * - 行/内容根恢复至少 1.0（避免 reference 的 ccStatusAlpha 残留把原生行压 0 后不显示）；
     * - 行内子 view 恢复隐藏前记录的原 alpha（原本就隐藏的仍保持隐藏）；
     * - 被清空文字/图片的 gate 叶子恢复原文/原图。
     * master 关 / QS 收起时调用。
     */
    private void restoreHidden() {
        if (hiddenAlpha.isEmpty() && hiddenTextColor.isEmpty() && hiddenImageAlpha.isEmpty()) return;
        int n = hiddenAlpha.size() + hiddenTextColor.size() + hiddenImageAlpha.size();
        View row = rowInfo != null ? rowInfo.row : null;
        for (java.util.Map.Entry<View, Float> e : hiddenAlpha.entrySet()) {
            View v = e.getKey();
            if (v == null) continue;
            float orig = e.getValue() == null ? 1f : e.getValue();
            // 行根恢复至少 1.0（防 reference ccStatusAlpha 残留）；行内子 view 恢复原 alpha
            float target = (v == row) ? 1f : orig;
            try {
                v.setAlpha(target);
            } catch (Throwable ignored) {
            }
        }
        // 即使行本身没进 hiddenAlpha（firstLine 门控路径下 alpha 未动），也把行恢复为 >=1.0
        if (row != null) {
            try {
                if (row.getAlpha() < 1f) row.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
        for (java.util.Map.Entry<View, Integer> e : hiddenTextColor.entrySet()) {
            View v = e.getKey();
            if (v instanceof android.widget.TextView) {
                try {
                    ((android.widget.TextView) v).setTextColor(e.getValue() == null ? 0xFF000000 : e.getValue());
                } catch (Throwable ignored) {
                }
            }
        }
        for (java.util.Map.Entry<View, Integer> e : hiddenImageAlpha.entrySet()) {
            View v = e.getKey();
            if (v instanceof android.widget.ImageView) {
                try {
                    ((android.widget.ImageView) v).setImageAlpha(e.getValue() == null ? 255 : e.getValue());
                } catch (Throwable ignored) {
                }
            }
        }
        hiddenAlpha.clear();
        hiddenTextColor.clear();
        hiddenImageAlpha.clear();
        IslandGlass.always("shadebar row-restore n=" + n);
    }

    private void setHidden(View v) {
        if (v == null || v == overlay) return;
        if (isGate(v)) {
            hideGate(v);
            return;
        }
        if (!hiddenAlpha.containsKey(v)) {
            float a;
            try {
                a = v.getAlpha();
            } catch (Throwable t) {
                a = 1f;
            }
            hiddenAlpha.put(v, a);
        }
        try {
            if (v.getAlpha() != 0f) v.setAlpha(0f);
        } catch (Throwable ignored) {
        }
    }

    private static boolean containsButton(View v, int depth) {
        if (v == null || depth > 12) return false;
        if (isBtn(v)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                if (containsButton(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean containsGate(View v, int depth) {
        if (v == null || depth > 12) return false;
        if (isGate(v)) return true;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                if (containsGate(g.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    /**
     * 隐藏内容但保留 +/⏻ 按钮与 firstLine 门控视图本身（firstLine 的 alpha/isShown 被
     * QsRowDown/QsRepurpose 用来决定行位移与 +/⏻ 位置，绝不能改）。
     */
    private void hideSpecial(View v, int depth) {
        if (v == null || depth > 12 || isBtn(v) || v == overlay) return;
        if (isGate(v)) {
            hideGate(v);
            return;
        }
        boolean hasBtn = containsButton(v, 0);
        boolean hasGate = containsGate(v, 0);
        if (!hasBtn && !hasGate) {
            setHidden(v);
            return;
        }
        if (!(v instanceof ViewGroup)) {
            setHidden(v);
            return;
        }
        ViewGroup g = (ViewGroup) v;
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (c == null || c == overlay) continue;
            if (containsButton(c, 0) || containsGate(c, 0)) hideSpecial(c, depth + 1);
            else setHidden(c);
        }
    }

    /**
     * 门控视图 firstLine：保留它本身 alpha/visibility/scale，只隐藏其内容：
     * ViewGroup → 递归隐藏子节点；TextView → 清空文字；ImageView → 清空 drawable（都可恢复，且不影响 isShown/alpha）。
     */
    private void hideGate(View g) {
        if (g == null || g == overlay) return;
        if (g instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) g;
            int n = vg.getChildCount();
            for (int i = 0; i < n; i++) {
                View c = vg.getChildAt(i);
                if (c == null || c == overlay) continue;
                if (containsButton(c, 0) || containsGate(c, 0)) hideSpecial(c, 0);
                else setHidden(c);
            }
            return;
        }
        if (g instanceof android.widget.TextView) {
            // 不改文字/布局/alpha：把字色设透明（隐藏其内容，QsRowDown 门控与行高不变）
            if (!hiddenTextColor.containsKey(g)) {
                hiddenTextColor.put(g, ((android.widget.TextView) g).getCurrentTextColor());
            }
            try {
                ((android.widget.TextView) g).setTextColor(0);
            } catch (Throwable ignored) {
            }
            return;
        }
        if (g instanceof android.widget.ImageView) {
            if (!hiddenImageAlpha.containsKey(g)) {
                hiddenImageAlpha.put(g, ((android.widget.ImageView) g).getImageAlpha());
            }
            try {
                ((android.widget.ImageView) g).setImageAlpha(0);
            } catch (Throwable ignored) {
            }
            return;
        }
        if (!gateLeafLogged) {
            gateLeafLogged = true;
            IslandGlass.always("shadebar gate-leaf unsupported cls=" + g.getClass().getSimpleName()
                    + " (left visible; alpha/scale preserved for QsRowDown gating)");
        }
    }

    // ------------------------------------------------------------------ + / power button avoidance

    private String lastBtnSig = "";

    private void scanButtons(View host, long now) {
        if (now - btnScanAt < 2000L) return;
        btnScanAt = now;
        ArrayList<WeakReference<View>> out = new ArrayList<>();
        int[] budget = new int[]{4000};
        scanButtonsDfs(host, 0, 20, budget, out);
        btnRefs.clear();
        btnRefs.addAll(out);
        StringBuilder sb = new StringBuilder("shadebar btn-scan n=").append(out.size());
        for (WeakReference<View> wr : out) {
            View b = wr.get();
            if (b == null) continue;
            sb.append(" ").append(shortView(b)).append(" shown=").append(b.isShown())
                    .append(" a=").append(b.getAlpha());
        }
        String sig = sb.toString();
        if (!sig.equals(lastBtnSig)) {
            lastBtnSig = sig;
            IslandGlass.always(sig);
        }
    }

    private static void scanButtonsDfs(View v, int depth, int maxDepth, int[] budget,
                                       List<WeakReference<View>> out) {
        if (v == null || depth > maxDepth || budget[0]-- <= 0) return;
        if (isBtn(v)) {
            out.add(new WeakReference<>(v));
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                scanButtonsDfs(g.getChildAt(i), depth + 1, maxDepth, budget, out);
            }
        }
    }

    /** 若可见的 +/⏻ 按钮与 overlay 行带 y 重叠：返回内容左右内缩量 [L,R]（px，正值向内）。 */
    private int[] computeGuards(View host, int hostRowTop, int barH) {
        int[] g = new int[]{0, 0};
        int hostW = host.getWidth();
        if (hostW <= 0) return g;
        int[] hl = new int[2];
        try {
            host.getLocationOnScreen(hl);
        } catch (Throwable ignored) {
            return g;
        }
        for (int i = 0; i < btnRefs.size(); i++) {
            View b = btnRefs.get(i).get();
            if (b == null || b == overlay || !b.isShown() || b.getAlpha() < 0.05f) continue;
            int w = b.getWidth(), h = b.getHeight();
            if (w <= 0 || h <= 0) continue;
            int[] rl = new int[2];
            try {
                b.getLocationOnScreen(rl);
            } catch (Throwable ignored) {
                continue;
            }
            int bx = rl[0] - hl[0];
            int by = rl[1] - hl[1];
            int overlap = Math.min(by + h, hostRowTop + barH) - Math.max(by, hostRowTop);
            if (overlap > 8) {
                if (bx + w / 2 >= hostW / 2) {
                    g[1] = Math.max(g[1], hostW - bx + 6);
                } else {
                    g[0] = Math.max(g[0], bx + w + 6);
                }
            }
        }
        int half = hostW / 2;
        if (g[0] > half) g[0] = half;
        if (g[1] > half) g[1] = half;
        return g;
    }

    // ------------------------------------------------------------------ geometry / preDraw

    private boolean syncGeometry(boolean fromTick) {
        RowInfo info = rowInfo;
        View host = hostRef.get();
        if (info == null || info.row == null || host == null || overlay == null) return false;
        View row = info.row;
        int[] rl = new int[2], hl = new int[2];
        try {
            row.getLocationOnScreen(rl);
            host.getLocationOnScreen(hl);
        } catch (Throwable t) {
            return false;
        }
        int rowTopHost = rl[1] - hl[1];
        int rowH = row.getHeight();
        int barH = overlayHeight();
        int padTop = host.getPaddingTop();
        int y = rowTopHost + (rowH - barH) / 2 - padTop;
        if (y < 0) y = 0;
        try {
            if (Math.abs(overlay.getTranslationY() - y) > 0.5f) overlay.setTranslationY(y);
        } catch (Throwable ignored) {
        }
        lastRowRect[0] = rl[0] - hl[0];
        lastRowRect[1] = rowTopHost;
        lastRowRect[2] = row.getWidth();
        lastRowRect[3] = rowH;
        lastOverlayY = y + padTop;
        if (fromTick) {
            int[] g = computeGuards(host, rowTopHost, barH);
            if (g[0] != lastGuard[0] || g[1] != lastGuard[1]) {
                lastGuard[0] = g[0];
                lastGuard[1] = g[1];
                long now = SystemClock.uptimeMillis();
                if (now - lastBtnLogAt > 1500L) {
                    lastBtnLogAt = now;
                    IslandGlass.always("shadebar btn-guard L=" + g[0] + " R=" + g[1]
                            + " row=" + info.name + " y=" + rowTopHost + " h=" + rowH);
                }
            }
            overlay.setOverlayGuards(g[0], g[1]);
        }
        return true;
    }

    private void ensurePreDraw(View host) {
        if (preDrawOn && preDrawHost == host) return;
        removePreDraw();
        try {
            preDrawHost = host;
            preDrawVto = host.getViewTreeObserver();
            preDrawVto.addOnPreDrawListener(preDrawListener);
            preDrawOn = true;
        } catch (Throwable ignored) {
            preDrawOn = false;
            preDrawHost = null;
            preDrawVto = null;
        }
    }

    private void removePreDraw() {
        if (!preDrawOn) return;
        try {
            if (preDrawVto != null && preDrawVto.isAlive()) {
                preDrawVto.removeOnPreDrawListener(preDrawListener);
            }
        } catch (Throwable ignored) {
        }
        preDrawOn = false;
        preDrawHost = null;
        preDrawVto = null;
    }

    // ------------------------------------------------------------------ QS expansion probes

    private float qsCenterFraction(long now) {
        View qs = qsCenterRef.get();
        if (qs == null || !qs.isAttachedToWindow()) {
            long gap = qs != null ? 300L : SCAN_GAP_MS;
            if (now - qsScanAt < gap) return 0f;
            qsScanAt = now;
            qs = scanWindows(SUFFIX_QS_CENTER, 12, 4000);
            if (qs == null) qs = fallbackQsCenter();
            qsCenterRef = new WeakReference<>(qs);
            if (qs != null) {
                IslandGlass.always("shadebar qs-center=" + qs.getClass().getSimpleName());
            }
        }
        if (qs == null) return 0f;
        try {
            Float f = IosStatusBar.readFloat(qs, "mExpandedFraction");
            if (f != null) return clamp01(f);
            Float h = IosStatusBar.readFloat(qs, "mExpandedHeight");
            Float m = IosStatusBar.readFloat(qs, "mMaxDragDistance");
            if (h != null && m != null && m > 0f) return clamp01(h / m);
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private float panelViewFraction(long now) {
        View v = panelViewRef.get();
        if (v == null || !v.isAttachedToWindow()) {
            long gap = v != null ? 300L : SCAN_GAP_MS;
            if (now - panelViewScanAt < gap) return 0f;
            panelViewScanAt = now;
            v = scanWindows("NotificationPanelView", 12, 4000);
            panelViewRef = new WeakReference<>(v);
        }
        if (v == null) return 0f;
        try {
            Float f = IosStatusBar.readFloat(v, "mExpandedFraction");
            if (f != null) return clamp01(f);
            Float h = IosStatusBar.readFloat(v, "mExpandedHeight");
            Float m = IosStatusBar.readFloat(v, "mMaxDragDistance");
            if (h != null && m != null && m > 0f) return clamp01(h / m);
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private static View fallbackQsCenter() {
        try {
            View c = scanWindows("VivoSuperQSContainer", 12, 4000);
            View cur = c;
            for (int i = 0; i < 8 && cur != null; i++) {
                if (IosStatusBar.field(cur, "mExpandedFraction") != null
                        || (IosStatusBar.field(cur, "mExpandedHeight") != null
                        && IosStatusBar.field(cur, "mMaxDragDistance") != null)) {
                    return cur;
                }
                Object p = cur.getParent();
                cur = p instanceof View ? (View) p : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ window scans

    private static View scanWindows(String suffix, int maxDepth, int budget) {
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object obj = f.get(inst);
            if (!(obj instanceof List)) return null;
            int[] left = new int[]{budget};
            for (Object o : (List<?>) obj) {
                if (!(o instanceof View)) continue;
                View hit = findSuffix((View) o, suffix, 0, maxDepth, left);
                if (hit != null) return hit;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static View findSuffix(View v, String suffix, int depth, int maxDepth, int[] left) {
        if (v == null || depth > maxDepth) return null;
        if (left[0]-- <= 0) return null;
        try {
            if (v.getClass().getName().endsWith(suffix)) return v;
        } catch (Throwable ignored) {
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                View r = findSuffix(g.getChildAt(i), suffix, depth + 1, maxDepth, left);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 只读 helper：给蓝牙原生电量探测用当前 overlay 目标行/隐藏根（可能为 null）。 */
    static View[] btProbeRoots() {
        QShadeBar q = INSTANCE;
        if (q == null || q.rowInfo == null) return null;
        RowInfo info = q.rowInfo;
        List<View> out = new ArrayList<>();
        if (info.row != null) out.add(info.row);
        out.addAll(info.roots);
        return out.toArray(new View[0]);
    }

    // ------------------------------------------------------------------ tint (QS: always white)

    private void syncTint(IosBarView b) {
        if (b == null) return;
        try {
            // 控制中心背景深灰：固定白字白图标（dark=false），不跟系统/主栏 tint
            b.setTint(0xFFFFFFFF, 0f);
        } catch (Throwable ignored) {
        }
    }

    private static float clamp01(float f) {
        if (f < 0f) return 0f;
        if (f > 1f) return 1f;
        return f;
    }

    private static float round2(float f) {
        return Math.round(f * 100f) / 100f;
    }
}
