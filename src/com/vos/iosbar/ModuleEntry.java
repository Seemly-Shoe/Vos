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
        String pkg0 = param.getPackageName();
        // 参考控制中心 / 音乐小组件：每次包回调都尝试（不判断 isFirstPackage，避免漏掉 systemui 进程里
        // 后加载的 plugin 包以及插件的后续回调）。CcRef 内部幂等、全 try/catch；classes2 未注入时只记日志。
        if ("com.vivo.musicwidgetmix".equals(pkg0)) {
            try {
                CcRef.installMusicWidget(this, param.getDefaultClassLoader(), pkg0);
            } catch (Throwable t) {
                Log.w(TAG, "cc musicwidget install failed", t);
            }
            return;
        }
        if (SYSUI.equals(pkg0) || PLUGIN.equals(pkg0)) {
            try {
                CcRef.install(this, param.getDefaultClassLoader(), pkg0);
            } catch (Throwable t) {
                Log.w(TAG, "cc install failed pkg=" + pkg0, t);
            }
        }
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
