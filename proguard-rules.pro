-keep class com.vos.iosbar.** { *; }
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**

# 通知岛（Apache-2.0，com.joelau.notifyisland）：类名/清单引用多，整体保留
-keep class com.joelau.notifyisland.** { *; }
-dontwarn io.github.libxposed.annotation.**
# 入口类由 keep 保证不改名；万一以后允许混淆，让 java_init.list 跟着改写
-adaptresourcefilecontents META-INF/xposed/java_init.list

# 音乐锁屏歌词（MusicLockLyric 1.0.5，作者 陌语Moi）：第二 LSPosed 入口 + 反射调用，整体保留
-keep class com.moyu.musiclocklyric.** { *; }

# LiquidVivo（GPL-3.0）OriginOS 7 面板玻璃子系统：第三 LSPosed 入口 + 反射/Hook 目标，整体保留
-keep class com.LiquidVivo.** { *; }
-dontwarn com.LiquidVivo.**
-keep class com.example.liquidglass.** { *; }
-keep class com.example.blur.** { *; }
-dontwarn com.example.liquidglass.**
