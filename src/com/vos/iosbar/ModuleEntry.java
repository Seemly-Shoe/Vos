package com.vos.iosbar;

import android.util.Log;

import com.joelau.notifyisland.ModuleMain;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/** LSPosed entry point. Only the SystemUI main process is touched. */
public class ModuleEntry extends ModuleMain {
    private static final String TAG = "iOSBar";
    private static final String SYSUI = "com.android.systemui";
    private static final String PLUGIN = "com.vivo.systemuiplugin";

    private String processName = "";

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        Log.i(TAG, "module loaded in " + processName);
        try {
            ModuleAssets.init(getModuleApplicationInfo());
        } catch (Throwable t) {
            Log.w(TAG, "module assets init failed", t);
        }
        Conf.init(this, processName);
        // 让 SystemUI / 插件 / musicwidgetmix 的 Java 崩溃栈也能落到我们的日志里（island-diag.log 的 !!CRASH 行）
        try {
            CcRef.installCrashLogger(processName);
        } catch (Throwable t) {
            Log.w(TAG, "cc crash logger failed", t);
        }
        // 参考控制中心的音乐小组件动画修复：参考 ApiEntry 在 onModuleLoaded 也调一次（线程 context ClassLoader）
        if (processName != null && processName.startsWith("com.vivo.musicwidgetmix")) {
            try {
                CcRef.installMusicWidget(this,
                        Thread.currentThread().getContextClassLoader(), "com.vivo.musicwidgetmix");
            } catch (Throwable t) {
                Log.w(TAG, "cc musicwidget install failed", t);
            }
        }
    }

    @Override public void onPackageLoaded(PackageLoadedParam param) {
        String pkg = param.getPackageName();
        boolean islandProc = processName != null && processName.contains(":island");
        // 音乐小组件（musicwidgetmix）：参考 WidgetAniFix，独立处理。
        if ("com.vivo.musicwidgetmix".equals(pkg)) {
            try {
                CcRef.installMusicWidget(this, param.getDefaultClassLoader(), pkg);
            } catch (Throwable t) {
                Log.w(TAG, "cc musicwidget install failed", t);
            }
            return;
        }
        // v4.54：控制中心定制功能已整体移除，不再安装参考控制中心 / 原生 CC 玻璃 / 重排 / 头部按钮 / 探测等 hook。
        // 仿苹果后台：系统桌面（com.bbk.launcher2）多任务 iOS 风格
        if ("com.bbk.launcher2".equals(pkg)) {
            try {
                IosRecents.install(this, param.getDefaultClassLoader());
            } catch (Throwable t) {
                Log.e(TAG, "recents hooks failed", t);
            }
            return;
        }
        boolean ccPkg = false;
        if (!param.isFirstPackage()) {
            // 非首个包回调：我们自己的 hook 已经装过；参考控制中心仍按参考 ApiEntry 的做法尝试（幂等）。
            if (ccPkg) safeCcInstall(param, pkg);
            return;
        }
        // The atom island lives in the vivo plugin package, in its own :island
        // process — the module must be scoped there too.
        if (PLUGIN.equals(pkg) || (processName != null && processName.endsWith(":island"))) {
            Log.i(TAG, "island process hooks: " + processName + " pkg=" + pkg);
            try {
                IslandBridge.install(this, param.getDefaultClassLoader());
                IslandGlass.install(this, param.getDefaultClassLoader());
                // IslandTemplate disabled: 全部用移植版 PortHooks
                WidgetLyric.install(this, param.getDefaultClassLoader());
                IslandGlass.always("prefs=" + (Conf.raw() != null));
                PortConfig.setRemote(Conf.raw());
                PortConfig.setSource(new VosConfigSource());
                IslandGlass.always("calling PortHooks.install");
                PortHooks.install(this, param.getDefaultClassLoader());
                IslandGlass.always("PortHooks.install returned");
            } catch (Throwable t) {
                Log.e(TAG, "island hooks failed", t);
                IslandGlass.always("island hooks failed: " + t);
            }
            // 参考控制中心只在插件主进程（非 :island）安装；:island 进程装了会崩/无意义。
            if (ccPkg) safeCcInstall(param, pkg);
            return;
        }
        if (!SYSUI.equals(pkg)) return;
        if (!SYSUI.equals(processName)) return;
        try {
            ModuleAssets.init(getModuleApplicationInfo());
        } catch (Throwable t) {
            Log.w(TAG, "module assets init (package) failed", t);
        }
        try {
            // The capsule view itself is created inside SystemUI through the
            // plugin classloader, so the glass hooks must live here too.
            IslandGlass.install(this, param.getDefaultClassLoader());
            new IosStatusBar(this).install(param.getDefaultClassLoader());
            LyricBridge.start();
            Log.i(TAG, "status bar hooks installed");
        } catch (Throwable t) {
            Log.e(TAG, "install failed", t);
        }
        // 参考控制中心放在我们自己的 hook 之后安装：即使参考安装/运行出问题，也不影响状态栏/岛/歌词。
        if (ccPkg) safeCcInstall(param, pkg);
    }

    private void safeCcInstall(PackageLoadedParam param, String pkg) {
        try {
            IslandGlass.always("cc entry proc=" + processName + " pkg=" + pkg);
            CcRef.install(this, param.getDefaultClassLoader(), pkg);
            IslandGlass.always("cc entry done pkg=" + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "cc install failed pkg=" + pkg, t);
            try {
                IslandGlass.always("cc install failed pkg=" + pkg + " " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 通知岛（{@code com.joelau.notifyisland.ModuleMain}）的安装只做加法：
     * 现有 onModuleLoaded / onPackageLoaded 完全不动，notify 的钩子只在
     * Android 15（API 35）及以上交给父类安装，避免低版本宿主 API 不匹配。
     */
    @Override public void onPackageReady(PackageReadyParam param) {
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            super.onPackageReady(param);
        }
    }
}
