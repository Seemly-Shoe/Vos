package com.joelau.notifyisland;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.vos.iosbar.ServiceHub;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.libxposed.service.XposedService;

/**
 * 「原子岛通知」的设置逻辑（无界面）。
 *
 * <p>从原 {@code MainActivity} 抽出的全部非 UI 逻辑：本地 → 远程偏好的一次性迁移、
 * 写后广播、LSPosed 服务状态、PING 状态轮询、应用列表加载。界面（COUI）只调用本类，
 * 不再直接碰 {@link SharedPreferences}。</p>
 *
 * <p>生命周期：进入设置页 {@link #init(Context)}，离开 {@link #dispose()}；两者都幂等，
 * 支持 init → dispose → init 反复进出。{@link #init(Context)} 内部通过
 * {@link ServiceHub#add} 的“立即回放”语义启动 5 秒轮询（service 为空时不轮询，与原实现一致）。</p>
 *
 * <p>偏好组：远程组 {@link Wire#PREFS}（{@code notify_island}）保持不变。初始化前先用
 * 本地 {@code local_settings}，远程没有 {@code initialized} 时整体迁移一次并写入随机
 * {@code bridge_token}——这段逻辑与原实现逐行一致，必须保留。</p>
 */
public final class NotifySettings {
    /** 远程偏好组名（备份/恢复用）。 */
    public static final String GROUP = "notify_island";


    /** 本地偏好（首次迁移的来源，也是 LSPosed 未连接时的落点）。 */
    private static final String LOCAL_PREFS = "local_settings";
    /** 状态轮询间隔（原实现 handler.postDelayed(poll, 5000)）。 */
    private static final int POLL_MS = 5000;
    /** 单次 PING 的超时文案判定时间（原实现 4000ms）。 */
    private static final int REPLY_TIMEOUT_MS = 4000;
    /** STATUS 回执 PendingIntent 的 requestCode（沿用原实现，避免与其它 PendingIntent 撞）。 */
    private static final int REPLY_REQUEST_CODE = 47;

    private static final String MODULE_OK = "LSP 已连接";
    private static final String MODULE_NO = "LSP 未连接";
    private static final String SRC_DETECTING = "正在检测通知采集…";
    private static final String ISLAND_DETECTING = "正在检测原子岛服务…";
    private static final String SRC_TIMEOUT = "通知采集暂未响应，请检查系统界面作用域";
    private static final String ISLAND_TIMEOUT = "原子岛服务暂未响应，可能尚未启动或已空闲退出";
    private static final String SRC_NO_LSP = "LSP 未连接，等待通知采集";
    private static final String ISLAND_NO_LSP = "LSP 未连接，等待显示服务";
    private static final String STATUS_ACTION = Wire.ID + ".STATUS";
    private static final String[] RELOAD_TARGETS = {Wire.SYSUI, Wire.PLUGIN};

    // ---- 偏好键（键名/类型/默认值见 reports/notify-port/D-settings-inventory.md 第五节） ----
    private static final String K_ENABLED = "enabled";
    private static final String K_SCOPE = "scope_packages";
    private static final String K_SHOW_COUNT = "show_count";
    private static final String K_HIDE_HEADSUP = "hide_heads_up";
    private static final String K_WIDE = "wide";
    private static final String K_WIDE_WIDTH = "wide_width";
    private static final String K_DOWNLOAD_ISLAND = "download_island";
    private static final String K_DOWNLOAD_STYLE = "download_style";
    private static final String K_CUSTOM_BG = "custom_bg";
    private static final String K_CALL_ISLAND = "call_island";
    private static final String K_CALL_AVATAR = "call_contact_avatar";
    private static final String K_CALL_ALL = "call_island_all";
    private static final String K_CALL_SETTLE = "call_settle_ms";
    private static final String K_PICKUP = "pickup_code";
    /** 与 {@code charging/ChargingPrefs.KEY_CHARGING_PINNED} 同值；那个类是 charging 包私有的，跨包不可引用。 */
    private static final String K_CHARGING_PINNED = "charging_island_pinned";
    private static final String K_PERMANENT = "permanent";
    private static final String K_SHOW_SECONDS = "show_seconds";
    private static final String K_TOKEN = "bridge_token";
    private static final String K_INITIALIZED = "initialized";

    private static final int CALL_SETTLE_DEFAULT = 300;
    private static final int CALL_SETTLE_MAX = 800;
    private static final int SHOW_SECONDS_DEFAULT = 8;
    private static final int SHOW_SECONDS_MIN = 3;
    private static final int SHOW_SECONDS_MAX = 30;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<StatusListener> STATUS_LISTENERS = new CopyOnWriteArraySet<>();
    private static final Runnable POLL = NotifySettings::ping;

    private static final ServiceHub.Listener HUB = NotifySettings::onServiceChanged;
    private static final BroadcastReceiver RECEIVER = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String role = i.getStringExtra("role");
            String detail = i.getStringExtra("detail");
            if (detail == null) {
                return;
            }
            synchronized (LOCK) {
                if ("source".equals(role)) {
                    source = detail;
                    sourceReplyAt = SystemClock.elapsedRealtime();
                }
                if ("island".equals(role)) {
                    island = detail;
                    islandReplyAt = SystemClock.elapsedRealtime();
                }
            }
            notifyStatus();
        }
    };

    private static Context app;
    private static SharedPreferences prefs;
    private static volatile XposedService service;
    private static String source = SRC_DETECTING;
    private static String island = ISLAND_DETECTING;
    private static long sourceReplyAt;
    private static long islandReplyAt;
    private static boolean started;
    private static ExecutorService worker;

    private NotifySettings() {
    }

    // ======================================================================
    // 生命周期
    // ======================================================================

    /** 进入设置页调用；幂等。会注册 STATUS 接收器并通过 {@link ServiceHub} 触发一次状态回放。 */
    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (LOCK) {
            app = appCtx;
            if (started) {
                return;
            }
            started = true;
            if (prefs == null) {
                // 首次进入：本地偏好；LSPosed 连上后由 onServiceChanged 换成远程实例。
                prefs = appCtx.getSharedPreferences(LOCAL_PREFS, 0);
            }
            source = SRC_DETECTING;
            island = ISLAND_DETECTING;
            sourceReplyAt = 0;
            islandReplyAt = 0;
            try {
                appCtx.registerReceiver(RECEIVER, new IntentFilter(STATUS_ACTION),
                        Context.RECEIVER_NOT_EXPORTED);
            } catch (Throwable ignored) {
                // 已注册或系统限制：状态条目不更新，但设置项仍可用。
            }
        }
        // ServiceHub.add 会立即用当前 service 回放一次（可能为 null）；非空时由 onServiceChanged
        // 调 ping()，ping() 尾部 postDelayed(poll, 5000) 即 5 秒轮询的起点。
        ServiceHub.add(HUB);
    }

    /** 离开设置页调用；幂等。注销接收器、移除服务监听、停掉轮询与超时回调。 */
    public static void dispose() {
        synchronized (LOCK) {
            if (!started) {
                return;
            }
            started = false;
            try {
                if (app != null) {
                    app.unregisterReceiver(RECEIVER);
                }
            } catch (Throwable ignored) {
            }
            MAIN.removeCallbacksAndMessages(null);
            STATUS_LISTENERS.clear();
            ExecutorService w = worker;
            worker = null;
            if (w != null) {
                try {
                    w.shutdownNow();
                } catch (Throwable ignored) {
                }
            }
        }
        ServiceHub.remove(HUB);
    }

    // ======================================================================
    // 状态
    // ======================================================================

    public interface StatusListener {
        void onStatus();
    }

    public static void addStatusListener(StatusListener l) {
        if (l == null) {
            return;
        }
        STATUS_LISTENERS.add(l);
        // 立即给一次，避免界面首帧空白。用 post 而不是同步调用：调用方可能正在 Compose
        // 组合里注册，同步回调会在组合期写 snapshot state。
        MAIN.post(() -> {
            try {
                l.onStatus();
            } catch (Throwable ignored) {
            }
        });
    }

    public static void removeStatusListener(StatusListener l) {
        if (l != null) {
            STATUS_LISTENERS.remove(l);
        }
    }

    /** LSPosed 服务是否已连接。 */
    public static boolean serviceReady() {
        return service != null;
    }

    /** 「LSP 已连接」/「LSP 未连接」。 */
    public static String moduleText() {
        return service == null ? MODULE_NO : MODULE_OK;
    }

    /** 采集行文字（取值见 D-settings-inventory 第三节）。 */
    public static String sourceText() {
        synchronized (LOCK) {
            return source == null ? "" : source;
        }
    }

    /** 显示行文字。 */
    public static String islandText() {
        synchronized (LOCK) {
            return island == null ? "" : island;
        }
    }

    /** 采集行圆点是否绿：文字含「已连接」。 */
    public static boolean sourceOk() {
        return sourceText().contains("已连接");
    }

    /** 显示行圆点是否绿：文字含「已连接」。 */
    public static boolean islandOk() {
        return islandText().contains("已连接");
    }

    /**
     * 「刷新」按钮：把两行复位成「正在检测…」并立即 ping。
     * 未连接时原实现只弹 Toast 提示，本类无 UI，故直接不动作（界面可用 {@link #serviceReady()} 判断提示）。
     */
    public static void refresh() {
        if (service == null) {
            return;
        }
        synchronized (LOCK) {
            source = SRC_DETECTING;
            island = ISLAND_DETECTING;
            sourceReplyAt = 0;
            islandReplyAt = 0;
        }
        ping();
        notifyStatus();
    }

    // ======================================================================
    // 15 个设置项（写 prefs，写后 reload；左右显示走 applyDisplay）
    // ======================================================================

    public static boolean enabled() {
        return prefs().getBoolean(K_ENABLED, true);
    }

    public static void setEnabled(boolean v) {
        putBool(K_ENABLED, v);
    }

    public static Set<String> scopePackages() {
        Set<String> v;
        try {
            v = prefs().getStringSet(K_SCOPE, Wire.DEFAULTS);
        } catch (Throwable t) {
            v = Wire.DEFAULTS;
        }
        return new HashSet<>(v);
    }

    public static void setScopePackages(Set<String> v) {
        Set<String> copy = v == null ? new HashSet<>() : new HashSet<>(v);
        try {
            prefs().edit().putStringSet(K_SCOPE, copy).apply();
        } catch (Throwable ignored) {
        }
        reload();
    }

    /** "avatar"（联系人头像）| "icon"（应用图标）；两键都没写过时按旧键 message_display 推导。 */
    public static String leftDisplay() {
        SharedPreferences p = prefs();
        String v = p.getString(MessageDisplay.LEFT_PREF, null);
        if (v != null) {
            // 与 MessageDisplay.read 一致：只有恰好 "avatar" 才是头像，其它一律按图标
            return MessageDisplay.LEFT_AVATAR.equals(v)
                    ? MessageDisplay.LEFT_AVATAR : MessageDisplay.LEFT_ICON;
        }
        return MessageDisplay.read(p).avatarLeft ? MessageDisplay.LEFT_AVATAR : MessageDisplay.LEFT_ICON;
    }

    public static void setLeftDisplay(String v) {
        applyDisplay(v, rightDisplay());
    }

    /** "name"（联系人名字）| "content"（消息内容）。 */
    public static String rightDisplay() {
        SharedPreferences p = prefs();
        String v = p.getString(MessageDisplay.RIGHT_PREF, null);
        if (v != null) {
            // 与 MessageDisplay.read 一致：只有恰好 "name" 才是名字，其它一律按内容
            return MessageDisplay.RIGHT_NAME.equals(v)
                    ? MessageDisplay.RIGHT_NAME : MessageDisplay.RIGHT_CONTENT;
        }
        return MessageDisplay.read(p).contentRight ? MessageDisplay.RIGHT_CONTENT : MessageDisplay.RIGHT_NAME;
    }

    public static void setRightDisplay(String v) {
        applyDisplay(leftDisplay(), v);
    }

    public static boolean hideHeadsUp() {
        return prefs().getBoolean(K_HIDE_HEADSUP, false);
    }

    public static void setHideHeadsUp(boolean v) {
        putBool(K_HIDE_HEADSUP, v);
    }

    public static boolean showCount() {
        return prefs().getBoolean(K_SHOW_COUNT, true);
    }

    public static void setShowCount(boolean v) {
        putBool(K_SHOW_COUNT, v);
    }

    public static boolean wide() {
        return prefs().getBoolean(K_WIDE, false);
    }

    public static void setWide(boolean v) {
        putBool(K_WIDE, v);
    }

    /** 固定宽度：38%–60%（476–756，步进 4，基准 1260）；自适应模式也受同一上下限约束。 */
    public static int wideWidth() {
        return MessageViews.clampFixedWidth(prefs().getInt(K_WIDE_WIDTH, MessageViews.DEFAULT_FIXED_WIDTH));
    }

    public static void setWideWidth(int v) {
        putInt(K_WIDE_WIDTH, MessageViews.clampFixedWidth(v));
    }

    public static boolean downloadIsland() {
        return prefs().getBoolean(K_DOWNLOAD_ISLAND, true);
    }

    public static void setDownloadIsland(boolean v) {
        putBool(K_DOWNLOAD_ISLAND, v);
    }

    public static String downloadStyle() {
        return "percent".equals(prefs().getString(K_DOWNLOAD_STYLE, "ring")) ? "percent" : "ring";
    }

    public static void setDownloadStyle(String v) {
        putString(K_DOWNLOAD_STYLE, "percent".equals(v) ? "percent" : "ring");
    }

    public static boolean customBg() {
        return prefs().getBoolean(K_CUSTOM_BG, false);
    }

    public static void setCustomBg(boolean v) {
        putBool(K_CUSTOM_BG, v);
    }

    public static boolean callIsland() {
        return prefs().getBoolean(K_CALL_ISLAND, true);
    }

    public static void setCallIsland(boolean v) {
        putBool(K_CALL_ISLAND, v);
    }

    public static boolean callContactAvatar() {
        return prefs().getBoolean(K_CALL_AVATAR, true);
    }

    public static void setCallContactAvatar(boolean v) {
        putBool(K_CALL_AVATAR, v);
    }

    public static boolean callIslandAll() {
        return prefs().getBoolean(K_CALL_ALL, true);
    }

    public static void setCallIslandAll(boolean v) {
        putBool(K_CALL_ALL, v);
    }

    public static int callSettleMs() {
        return prefs().getInt(K_CALL_SETTLE, CALL_SETTLE_DEFAULT);
    }

    public static void setCallSettleMs(int v) {
        putInt(K_CALL_SETTLE, clamp(v, 0, CALL_SETTLE_MAX));
    }

    public static boolean pickupCode() {
        return prefs().getBoolean(K_PICKUP, true);
    }

    public static void setPickupCode(boolean v) {
        putBool(K_PICKUP, v);
    }

    public static boolean chargingPinned() {
        return prefs().getBoolean(K_CHARGING_PINNED, false);
    }

    public static void setChargingPinned(boolean v) {
        putBool(K_CHARGING_PINNED, v);
    }

    public static boolean permanent() {
        return prefs().getBoolean(K_PERMANENT, false);
    }

    public static void setPermanent(boolean v) {
        putBool(K_PERMANENT, v);
    }

    public static int showSeconds() {
        return prefs().getInt(K_SHOW_SECONDS, SHOW_SECONDS_DEFAULT);
    }

    public static void setShowSeconds(int v) {
        putInt(K_SHOW_SECONDS, clamp(v, SHOW_SECONDS_MIN, SHOW_SECONDS_MAX));
    }

    // ======================================================================
    // 应用列表
    // ======================================================================

    /** 一行应用条目（图标已按桌面图标规则取好；失败时退回应用图标）。 */
    public static final class AppEntry {
        public final String pkg;
        public final String label;
        public final Drawable icon;

        public AppEntry(String pkg, String label, Drawable icon) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
        }

        @Override public String toString() {
            return label + " (" + pkg + ")";
        }
    }

    public interface AppsCallback {
        /** 回调在主线程；失败时给空列表（不抛异常）。 */
        void onApps(List<AppEntry> apps);
    }

    /**
     * 后台线程读 PackageManager：先按「已选中」再按名称（Collator）排序。
     * 过滤规则完全沿用原实现：{@link AppSelection#include}（已启用，且非系统应用或有桌面图标）。
     */
    public static void loadApps(final AppsCallback cb) {
        if (cb == null) {
            return;
        }
        final Context c = app;
        if (c == null) {
            runMain(() -> cb.onApps(new ArrayList<AppEntry>()));
            return;
        }
        final SharedPreferences p = prefs();
        final Set<String> saved = new HashSet<>(scopeOf(p));
        executor().execute(() -> {
            List<AppEntry> out = new ArrayList<>();
            try {
                PackageManager pm = c.getPackageManager();
                Set<String> launchers = new HashSet<>();
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                for (ResolveInfo entry : pm.queryIntentActivities(home, 0)) {
                    if (entry.activityInfo != null) {
                        launchers.add(entry.activityInfo.packageName);
                    }
                }
                List<ApplicationInfo> all = new ArrayList<>();
                for (ApplicationInfo a : pm.getInstalledApplications(0)) {
                    boolean system = (a.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean updatedSystem = (a.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    if (AppSelection.include(system, updatedSystem,
                            launchers.contains(a.packageName), a.enabled)) {
                        all.add(a);
                    }
                }
                Map<String, String> names = new HashMap<>();
                for (ApplicationInfo a : all) {
                    names.put(a.packageName, a.loadLabel(pm).toString());
                }
                Collator collator = Collator.getInstance();
                Comparator<ApplicationInfo> order = Comparator
                        .<ApplicationInfo, Boolean>comparing(a -> !saved.contains(a.packageName))
                        .thenComparing(a -> names.get(a.packageName), collator);
                all.sort(order);
                for (ApplicationInfo a : all) {
                    Drawable icon;
                    try {
                        icon = DesktopIcons.load(c, a.packageName);
                    } catch (Throwable t) {
                        icon = a.loadIcon(pm);
                    }
                    out.add(new AppEntry(a.packageName, names.get(a.packageName), icon));
                }
            } catch (Throwable ignored) {
                out.clear();
            }
            final List<AppEntry> result = out;
            runMain(() -> {
                try {
                    cb.onApps(result);
                } catch (Throwable ignored) {
                }
            });
        });
    }

    // ======================================================================
    // 内部：服务回调 / 迁移 / ping / 广播
    // ======================================================================

    private static void onServiceChanged(XposedService s) {
        runMain(() -> {
            synchronized (LOCK) {
                if (!started) {
                    return;
                }
                service = s;
                if (s != null) {
                    SharedPreferences remote = null;
                    try {
                        remote = s.getRemotePreferences(Wire.PREFS);
                    } catch (Throwable ignored) {
                    }
                    if (remote != null) {
                        if (!remote.contains(K_INITIALIZED)) {
                            seedRemote(remote);
                        }
                        prefs = remote;
                    }
                } else {
                    source = SRC_NO_LSP;
                    island = ISLAND_NO_LSP;
                }
                MAIN.removeCallbacks(POLL);
                if (s != null) {
                    ping();
                }
            }
            notifyStatus();
        });
    }

    /** 本地 → 远程的一次性迁移（原 MainActivity:57-69 逐项照搬）。 */
    private static void seedRemote(SharedPreferences remote) {
        SharedPreferences local = prefs();
        MessageDisplay style = MessageDisplay.read(local);
        try {
            remote.edit()
                    .putBoolean(K_ENABLED, local.getBoolean(K_ENABLED, true))
                    .putBoolean(K_SHOW_COUNT, local.getBoolean(K_SHOW_COUNT, true))
                    .putBoolean(K_HIDE_HEADSUP, local.getBoolean(K_HIDE_HEADSUP, false))
                    .putBoolean(K_WIDE, local.getBoolean(K_WIDE, false))
                    .putInt(K_WIDE_WIDTH, MessageViews.clampFixedWidth(local.getInt(K_WIDE_WIDTH, MessageViews.DEFAULT_FIXED_WIDTH)))
                    .putBoolean(K_DOWNLOAD_ISLAND, local.getBoolean(K_DOWNLOAD_ISLAND, true))
                    .putString(K_DOWNLOAD_STYLE, "percent".equals(local.getString(K_DOWNLOAD_STYLE, "ring")) ? "percent" : "ring")
                    .putBoolean(K_PERMANENT, local.getBoolean(K_PERMANENT, false))
                    .putString(MessageDisplay.LEFT_PREF,
                            style.avatarLeft ? MessageDisplay.LEFT_AVATAR : MessageDisplay.LEFT_ICON)
                    .putString(MessageDisplay.RIGHT_PREF,
                            style.contentRight ? MessageDisplay.RIGHT_CONTENT : MessageDisplay.RIGHT_NAME)
                    .putBoolean(K_CALL_ISLAND, local.getBoolean(K_CALL_ISLAND, true))
                    .putBoolean(K_CALL_AVATAR, local.getBoolean(K_CALL_AVATAR, true))
                    .putBoolean(K_CALL_ALL, local.getBoolean(K_CALL_ALL, true))
                    .putInt(K_CALL_SETTLE, local.getInt(K_CALL_SETTLE, CALL_SETTLE_DEFAULT))
                    .putBoolean(K_CUSTOM_BG, local.getBoolean(K_CUSTOM_BG, false))
                    .putBoolean(K_PICKUP, local.getBoolean(K_PICKUP, true))
                    .putInt(K_SHOW_SECONDS, local.getInt(K_SHOW_SECONDS, SHOW_SECONDS_DEFAULT))
                    .putStringSet(K_SCOPE, new HashSet<>(scopeOf(local)))
                    .putString(K_TOKEN, UUID.randomUUID().toString())
                    .putBoolean(K_INITIALIZED, true)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 向 SystemUI 与插件各发一次 PING；4 秒后置超时文案，5 秒后再 ping（原 MainActivity:195-199）。 */
    private static void ping() {
        if (service == null) {
            return;
        }
        synchronized (LOCK) {
            if (!started || app == null) {
                return;
            }
            SharedPreferences p = prefs;
            if (p == null) {
                return;
            }
            MAIN.removeCallbacks(POLL);
            final long sentAt = SystemClock.elapsedRealtime();
            String token = "";
            try {
                token = p.getString(K_TOKEN, "");
            } catch (Throwable ignored) {
            }
            PendingIntent reply = null;
            try {
                Intent base = new Intent(STATUS_ACTION).setPackage(app.getPackageName());
                reply = PendingIntent.getBroadcast(app, REPLY_REQUEST_CODE, base,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            } catch (Throwable ignored) {
            }
            for (String pkg : RELOAD_TARGETS) {
                try {
                    Intent ping = new Intent(Wire.PING).setPackage(pkg)
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                            .putExtra("token", token);
                    if (reply != null) {
                        ping.putExtra("reply", reply);
                    }
                    app.sendBroadcast(ping);
                } catch (Throwable ignored) {
                }
            }
            MAIN.postDelayed(() -> {
                synchronized (LOCK) {
                    if (!started || service == null) {
                        return;
                    }
                    if (sourceReplyAt < sentAt) {
                        source = SRC_TIMEOUT;
                    }
                    if (islandReplyAt < sentAt) {
                        island = ISLAND_TIMEOUT;
                    }
                }
                notifyStatus();
            }, REPLY_TIMEOUT_MS);
            MAIN.postDelayed(POLL, POLL_MS);
        }
    }

    /** 写后广播（op=reload）：带上左右显示与 custom_bg，同时发给 SystemUI 与插件进程。 */
    private static void reload() {
        Context c = app;
        SharedPreferences p = prefs;
        if (c == null || p == null) {
            return;
        }
        try {
            MessageDisplay style = MessageDisplay.read(p);
            Intent i = new Intent(Wire.RELOAD)
                    .putExtra("op", "reload")
                    .putExtra("left", style.avatarLeft ? MessageDisplay.LEFT_AVATAR : MessageDisplay.LEFT_ICON)
                    .putExtra("right", style.contentRight ? MessageDisplay.RIGHT_CONTENT : MessageDisplay.RIGHT_NAME)
                    .putExtra("custom_bg", p.getBoolean(K_CUSTOM_BG, false));
            sendToReloadTargets(c, i);
        } catch (Throwable ignored) {
        }
    }

    /** 显示样式改动（op=apply）：写两个键并让模块重建当前岛。 */
    private static void applyDisplay(String left, String right) {
        SharedPreferences p = prefs;
        if (p == null) {
            return;
        }
        try {
            String l = MessageDisplay.LEFT_AVATAR.equals(left)
                    ? MessageDisplay.LEFT_AVATAR : MessageDisplay.LEFT_ICON;
            String r = MessageDisplay.RIGHT_NAME.equals(right)
                    ? MessageDisplay.RIGHT_NAME : MessageDisplay.RIGHT_CONTENT;
            p.edit()
                    .putString(MessageDisplay.LEFT_PREF, l)
                    .putString(MessageDisplay.RIGHT_PREF, r)
                    .apply();
        } catch (Throwable ignored) {
        }
        Context c = app;
        if (c == null) {
            return;
        }
        try {
            sendToReloadTargets(c, new Intent(Wire.RELOAD)
                    .putExtra("op", "apply")
                    .putExtra("left", left)
                    .putExtra("right", right));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 原实现只发 {@code setPackage(Wire.SYSUI)}，但 RELOAD 的接收端注册在插件进程
     * （{@code IslandHost}），故此处两个包都发一次，避免「改完不立刻生效」。
     */
    private static void sendToReloadTargets(Context c, Intent proto) {
        for (String pkg : RELOAD_TARGETS) {
            try {
                c.sendBroadcast(new Intent(proto).setPackage(pkg));
            } catch (Throwable ignored) {
            }
        }
    }

    /** 恢复配置后调用：重新拿远程偏好实例并通知模块重绘。 */
    public static void reloadFromRemote() {
        XposedService s = ServiceHub.current();
        if (s != null) {
            try {
                prefs = s.getRemotePreferences(Wire.PREFS);
            } catch (Throwable ignored) {
            }
        }
        reload();
    }

    // ======================================================================
    // 内部：工具
    // ======================================================================

    private static SharedPreferences prefs() {
        synchronized (LOCK) {
            if (prefs == null) {
                Context c = app;
                if (c != null) {
                    prefs = c.getSharedPreferences(LOCAL_PREFS, 0);
                }
            }
            return prefs;
        }
    }

    private static Set<String> scopeOf(SharedPreferences p) {
        try {
            Set<String> v = p.getStringSet(K_SCOPE, Wire.DEFAULTS);
            return v == null ? Wire.DEFAULTS : v;
        } catch (Throwable t) {
            return Wire.DEFAULTS;
        }
    }

    private static void putBool(String key, boolean v) {
        try {
            prefs().edit().putBoolean(key, v).apply();
        } catch (Throwable ignored) {
        }
        reload();
    }

    /** 模块侧读这两个值时自带同样的 clamp（CallWatcher:167 / IslandHost:221），此处先行夹取行为一致。 */
    private static void putInt(String key, int v) {
        try {
            prefs().edit().putInt(key, v).apply();
        } catch (Throwable ignored) {
        }
        reload();
    }

    private static void putString(String key, String v) {
        try {
            prefs().edit().putString(key, v).apply();
        } catch (Throwable ignored) {
        }
        reload();
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static void notifyStatus() {
        runMain(() -> {
            for (StatusListener l : STATUS_LISTENERS) {
                try {
                    l.onStatus();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void runMain(Runnable r) {
        if (r == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            MAIN.post(r);
        }
    }

    private static ExecutorService executor() {
        synchronized (LOCK) {
            if (worker == null) {
                worker = Executors.newSingleThreadExecutor();
            }
            return worker;
        }
    }
}
