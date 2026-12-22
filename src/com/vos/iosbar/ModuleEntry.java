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
    }

    @Override public void onPackageLoaded(PackageLoadedParam param) {
        if (!param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        // The atom island lives in the vivo plugin package, in its own :island
        // process — the module must be scoped there too.
        if (PLUGIN.equals(pkg) || processName.endsWith(":island")) {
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
            // 控制中心定制：插件主进程（非 :island）里尝试装 QS overlay（Phase 1，默认关闭）
            if (PLUGIN.equals(pkg) && !processName.endsWith(":island")) {
                try {
                    ControlCenter.install(this, param.getDefaultClassLoader(), pkg);
                } catch (Throwable t) {
                    Log.w(TAG, "cc install failed", t);
                }
            }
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
            // 控制中心定制（Phase 1，默认关闭；按类名容错，找不到类只记日志）
            try {
                ControlCenter.install(this, param.getDefaultClassLoader(), pkg);
            } catch (Throwable t) {
                Log.w(TAG, "cc install failed", t);
            }
            LyricBridge.start();
            Log.i(TAG, "status bar hooks installed");
        } catch (Throwable t) {
            Log.e(TAG, "install failed", t);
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
