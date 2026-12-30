package com.LiquidVivo.xposed

import com.LiquidVivo.xposed.hooks.Os7PanelHooker

/** 仅接 OriginOS 7 控制中心 / 通知中心原生面板玻璃（Vos 移植版）；桌面/系统 App 不注册。 */
object HookerRegistry {
    val hookers: List<AppHooker> = listOf(
        Os7PanelHooker,
    )

    fun find(packageName: String): AppHooker? =
        hookers.firstOrNull { packageName in it.allPackageNames }
}
