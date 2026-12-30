package com.LiquidVivo.xposed.hooks

import com.LiquidVivo.xposed.AppHooker
import com.LiquidVivo.xposed.HookEntry
import com.LiquidVivo.xposed.HookFeature
import com.LiquidVivo.xposed.OriginOsCompatibility
import com.LiquidVivo.xposed.hooks.systemui.Os7PanelGlass
import io.github.libxposed.api.XposedModuleInterface

/**
 * Vos 移植入口：只安装 OriginOS 7 控制中心 / 通知中心的原生面板玻璃。
 * 桌面 / 文件夹 / 搜索 / 最近任务 / 系统 App 的 Hook 不在这里注册。
 */
object Os7PanelHooker : AppHooker {
    override val packageName: String = "com.android.systemui"
    override val extraPackageNames: List<String> = listOf(
        "com.vivo.systemuiplugin",
        "com.vivo.musicwidgetmix",
    )
    override val appNameRes: Int = 0
    override val featureSummaryRes: Int = 0
    override val adaptedVersion: String = "OriginOS 7"
    override val hookFeatures: List<HookFeature> = emptyList()
    override val requiresLaunchability: Boolean = false

    override fun onPackageLoaded(module: HookEntry, param: XposedModuleInterface.PackageLoadedParam) {
        if (!param.isFirstPackage) return
        module.logE("Os7Panel", "hook enter pkg=${param.packageName} isOs7=${OriginOsCompatibility.isOs7}")
        runCatching {
            Os7PanelGlass.install(module, param.defaultClassLoader, param.packageName) { null }
        }.onSuccess {
            module.logE("Os7Panel", "install done pkg=${param.packageName} state=${Os7PanelGlass.installedState()}")
        }.onFailure {
            module.logE("Os7PanelGlass", "install failed pkg=${param.packageName}: $it")
        }
    }
}
