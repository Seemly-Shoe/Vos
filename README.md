> **Vos v2.09：整体按 COUI-Kit 示例重做——行式菜单（标题左、值右，无多余说明挤行）、重启系统界面统一走前置检查（无 root → 底部弹窗，有 root → 居中确认、确认键浅红）、开源声明改为二级页面、关于栏含开发者与酷安主页；原子岛「轻量补底」补一圈玻璃边框，诊断日志默认关闭。**
> 当前 APK：`Vos-v2.09.apk`　SHA-256：`c3a8ea15aa1fa92b22863896435e251e50fee52a294cdf8c43bdee90b0996c56`
>
> 构建：`/opt/gradle-9.9.3/bin/gradle assembleRelease`（Gradle 9.9.3 + AGP 9.5.3 内置 Kotlin + Compose + COUI-Kit）。

---

## 适用环境

- vivo OriginOS 7（Android 17，V2509A 的目标结构）
- LSPosed，libxposed API **101 及以上**
- 临时 root 可用：root 只负责让 LSPosed 加载，本模块自身不提权、不写系统分区

其他系统/版本不保证有效，可能会让状态栏显示异常。

---

## 安装

1. 安装 `iOSBar-LSPosed-v1.30.apk`（允许未知来源）。
2. 打开 **LSPosed** → 模块 → 启用「iOS 状态栏」。
3. 作用域勾选 **系统界面**（`com.android.systemui`）。
4. 重启系统界面，或重启手机。
5. 打开「iOS 状态栏」应用，可以实时调整开关。

### 临时 root 的情况

如果 LSPosed 是开机后借助临时 root 才加载的：

1. 先让 LSPosed 正常启动并显示已激活；
2. 再重启一次系统界面让模块注入：
   ```sh
   su -c 'kill -9 $(pidof com.android.systemui)'
   ```
   SystemUI 会自动重启；也可以用 LSPosed 里的软重启。
3. 不需要改 `/system`，也不需要重新安装。

---

## 功能

- 左侧时间：跟随系统 12 / 24 小时制，使用 **SF Pro Text Bold**
- 定位箭头在时间右侧：有应用使用定位时显示，已过滤 `com.android` / `com.vivo` / GMS 等系统包，减少误报
- 静音、振动、闹钟、耳机、旋转锁定、勿扰使用 **iOS SF Symbols** 图标；蓝牙/VPN 等未覆盖的图标仍用系统原生样式
- 右侧：**单卡一行四格**；**双卡直接用系统 `vivo_signal_strength_0..4` 资源**（73×58，上行四柱 + 下行四点），数据卡走上排、副卡走下排，两张卡各自按真实等级点亮
- 5G / 4G / 3G / 2G 制式文字，只显示当前数据卡的一个；**连接 Wi‑Fi 时自动隐藏**
- Wi‑Fi 按真实 RSSI 点亮 **1–3 格**，正常家用/办公强度即可满 3 格；使用 Apple **SF Symbols `wifi`**，亮/暗两套自动切换
- 电池：**直接采用你给的 iOS 电池矢量**——外壳是 iOS 的 85×45 胶囊 + 5×13 D 形凸头，数字用 SF Pro 粗体镂空；不再打包 100 张 PNG
- 电池状态：正常/省电/低电使用 iOS 镂空外壳；系统省电模式 **黄色**；低于 20% **红色**；充电改成 vivo 原生样式——半透明机身 + 绿色按电量填充 + 白色数字 + 白色闪电
- 颜色优先级：省电黄 > 充电绿 > 低电红；充电时显示 iOS 原始大闪电（代替数字），数字和闪电都从外壳里镂空
- **亮色 / 暗色自动切换**：跟随 SystemUI 自己的状态栏明暗回调（`onDarkChanged` / `mDarkIntensity`），浅色场景用黑电池，深色场景用白电池；不是按系统深色模式开关写死
- 双卡、Wi‑Fi、电池、时间每秒刷新；移动数据关闭后 5G 隐藏，关 SIM / 飞行模式后信号消失；蜂窝语音信号仍保留
- 图标颜色自动跟随 SystemUI 的深浅色取色；也可强制白色 / 黑色
- **保留系统通知图标、定位、闹钟、蓝牙等真实小图标**；只隐藏被替换的时钟/信号/Wi‑Fi/电池，避免重影
- **中央灵动岛 / 原子岛保持系统原样**，模块只画左右两侧
- **锁屏界面**：只替换右侧信号/Wi‑Fi/电池/小图标，左侧运营商文字保持系统原样

---

## 设置

打开模块应用：

| 选项 | 说明 |
| --- | --- |
| 启用仿 iOS 状态栏 | 关闭后立即还原原生状态栏 |
| 显示 5G / 4G | 显示当前数据卡的真实制式，可关闭 |
| 图标颜色 | 自动（推荐）/ 白色 / 黑色 |
| 垂直微调 | 自动 / 下移 4px / 下移 8px / 上移 4px，用来对齐前置摄像头 |
| 系统状态图标 | 静音/振动、耳机（系统蓝牙电量图标）、闹钟、旋转锁定、勿扰、VPN 独立开关 |
| 重启系统界面 | 设置页「工具」卡里，一键软重启 SystemUI（需要 root 授权） |

设置通过 LSPosed 远程偏好实时同步到 SystemUI，改完即生效，不需要重启。

### 原子岛（第二个标签页）

| 选项 | 说明 |
| --- | --- |
| 调节原子岛 | 总开关，关闭后原子岛完全恢复系统原版；切换时岛进程自动重启 |
| 材质强度 | 强 / 中 / T0（T0 = 桌面大文件夹同款材质） |
| 过渡动画保持玻璃 | 应用打开、收回原子岛时也使用材质 |
| 逐帧同步材质区域 | 修正插值动画期间的材质错位 |
| 深浅色反相 | 背景偏亮时反色文字、音乐按钮与进度条 |
| 材质 contentType | 0 / 1 / 2，默认 2 |
| 材质刷新率 | 自动 / 60 / 90 / 120 / 144，动画有撕裂感时固定为屏幕刷新率 |
| 模糊半径 | 0 为不模糊 |
| 折射强度 / 折射范围 | 拖到最左端为材质默认值 |
| 诊断日志 | 打开后才输出 [diag] 日志 |

点按滑块右侧的数值可恢复默认；改完即时生效，不需要 root，也不需要重启系统界面。
---

## 恢复 / 卸载

任选一种：

1. 打开模块应用，关闭「启用仿 iOS 状态栏」；
2. LSPosed 里停用模块，然后重启系统界面；
3. 直接卸载 APK，重启系统界面。

模块不会修改系统分区；停用后原生状态栏会回来。

---

## 排障

- 看日志：
  ```sh
  adb logcat -s iOSBar
  ```
  正常应能看到 `module loaded in com.android.systemui`、`hooks installed`、`attached to status bar`。
- 如果状态栏没有变化：
  - 确认 LSPosed 作用域勾了 `com.android.systemui`；
  - 确认重启过系统界面；
  - 确认模块版本与 LSPosed 的 API 兼容（需要 libxposed API 101+）。
- 如果状态栏异常 / 系统界面反复重启：
  - 立刻在 LSPosed 里停用模块并重启系统界面；
  - 或卸载 APK；
  - 本模块所有 Hook 都用了 `exceptionMode=protective`，但修改 SystemUI 仍有风险。

---

## 已知限制

- **锁屏状态栏暂未替换**（锁屏仍显示系统原生状态栏）。
- **原子岛的玻璃材质默认关闭**；打开后只替换背景材质和文字明暗，岛的形状与内容仍由系统插件决定，换主题或系统升级后材质样式可能失效。
- 原生通知小图标、蓝牙、闹钟等状态图标会被隐藏，这是 iOS 风格的一部分。
- 双卡只显示前两张卡；运营商名称不显示。
- 定位箭头依赖系统 AppOps；已过滤常见系统包，个别应用仍可能误报或漏报。
- 部分应用的沉浸式 / 自定义状态栏颜色会影响观感；图标颜色可在设置里手动指定。
- 只针对 OriginOS 7 的 `PhoneStatusBarView` / `VivoBatteryMeterView`；其他 ROM 可能无效。
- 电池为代码矢量绘制：外壳常满，适合 iOS 16 之后「数字在电池内」的样式；电量只由数字和颜色表达，不按百分比改变外壳填充宽度。

---

## 素材说明

- 电池：**无图片素材**，`BarRenderer.drawBattery` 直接使用 iOS `stat_battery_horizontal_bg/charge` 的原始路径（85×45 胶囊、5×13 凸头、大闪电），SF Pro 数字约 12.9pt，三位数自动收窄。
- WiFi：`assets/wifi/sf/{color,white}/0..3.png`，由 Apple **SF Symbols `wifi`** 形状渲染；`assets/wifi/{color,white}/0..3.png` 是你提供的 vivo 素材，仅作回退。
- 信号：`assets/signal/sf/{color,white}/0..4.png`，由 Apple **SF Symbols `cellularbars`** 形状渲染。
- 定位箭头：`assets/location/location.png`，有用户应用使用定位时显示在时间右侧。
- 系统状态图标：`assets/status/{silent,vibrate,alarm,headphones,rotation,dnd}.png`，由 Apple **SF Symbols** 渲染；`vpn.png` 来自你提供的链环图标。
- 双卡信号 `vivo_signal_strength_0..4.png` 来自你提供的 `com.android.systemui` 资源包，仅供个人测试；充电样式参考你提供的 `vivo_battery_flash_charge_20_06_*`。
- SF Symbols 的 SVG 形状来自 [brendanballon/sfsymbols-svg](https://github.com/brendanballon/sfsymbols-svg)。
- Apple SF Symbols 及其渲染出的 PNG 仅用于个人、非商业测试，不属于本项目的 GPL-3.0 源码，**不要公开再分发**；vivo 素材同样仅用于个人状态栏美化。

## 实现简述

- 入口：`com.dsh.iosbar.ModuleEntry`（libxposed API 102，`minApiVersion=101`）
- Hook：`PhoneStatusBarView.onFinishInflate` 后注入全宽 `IosBarView`
- 隐藏：`statusIcons`、`battery`、`clock`、`notification_icon_area` 等设为 INVISIBLE，并定期补回
- 取色：Hook `PhoneStatusBarView` / `LightBarController` / `StatusBar` / `VivoBatteryMeterView` 的 `onDarkChanged`，并轮询电池视图的 `mIconTint` / `mDarkIntensity` 兜底，跟随系统状态栏黑 / 白图标
- 双卡：`SubscriptionManager` + 每张卡一个 `TelephonyCallback`（信号 / 服务状态 / 制式）
- Wi‑Fi：`ConnectivityManager` + `WifiInfo.getRssi()`，`calculateSignalLevel` 映射三格；素材来自 `assets/wifi/sf/{color,white}/0..3.png`
- 信号：**移动数据开关打开时就显示（连 Wi‑Fi 也保留蜂窝信号）**；关闭移动数据才隐藏；单卡用 `assets/signal/sf/{color,white}/0..4.png`；双卡用你提供的系统资源 `assets/signal/vivo/vivo_signal_strength_0..4.png`（73×58，上柱下点），两行各自取真实等级
- 定位：箭头暂时关闭，`AppOpsManager` 监听保留但不再绘制
- 电池：`ACTION_BATTERY_CHANGED` 提供电量 / 充电状态，`PowerManager` 提供省电状态；`BarRenderer.drawBattery` 矢量绘制外壳，SF Pro 数字与充电闪电用 `PorterDuff.CLEAR` 镂空
- 字体：APK 内置 **SF Pro Text Semibold / Bold**（GitHub 第三方镜像）作为主字体，Inter 作为回退；SystemUI 内从缓存加载
- 层级：`IosBarView` 加在 `PhoneStatusBarView` 的第 0 层，系统灵动岛 / 原子岛保持在其上方
- 配置：LSPosed 远程偏好 `config`

参考了 [FucSuperX](https://github.com/LuZe0y/FucSuperX) 的 Hook 点与 libxposed 集成方式、你提供的「状态栏增强」APK 的 vivo 类名，以及 [vPlus](https://github.com/QIANMIANMIANMIAN/vPlus) 的电池/状态栏思路（GPL-3.0）。本项目代码为独立实现，按 GPL-3.0 发布。

> 字体说明：SF Pro 版权归 Apple，仓库里的文件来自 GitHub 第三方镜像，仅用于个人测试；如果要公开分发，请删掉 `assets/fonts/SF-Pro-*`，模块会自动回退到 Inter。

---

## 免责声明

修改 SystemUI 有风险。请先确认能在 LSPosed 中停用模块；因使用本模块造成的系统异常、数据丢失等问题由使用者自行承担。

## 性能与耗电

状态栏只占屏幕顶部一条（约 1216×120 px），绘制是纯矢量路径，没有图片解码、没有动画帧。

| 项目 | 频率 | 开销 |
|---|---|---|
| 矢量重绘 | 10 次/秒（仅状态栏区域） | 每次几条 Path + 一次文字，占用可忽略 |
| 外观取色 | 10 次/秒，字段已缓存 | 两次对象字段读取，无反射查找 |
| 状态采集 | 1 次/秒 | 读 Settings / BatteryManager / 订阅信息 |
| 系统图标 | 1 次/秒 | 读一次静音、闹钟、耳机、VPN 等状态 |

估算：CPU 占用在 0.1%–0.3% 量级，耗电影响远小于屏幕常亮本身；如果希望更省，可以把重绘降到 5 次/秒，反色延迟会到 ~200ms。

## 构建（Gradle）

```bash
/opt/gradle-9.9.3/bin/gradle assembleRelease
# 产物：build/outputs/apk/release/iOSBar-release.apk
```

- 工具链：Gradle 9.9.3 · AGP 9.5.3（内置 Kotlin，无需 kotlin-android 插件）· Compose 编译器插件 2.4.20
- SDK：`local.properties` 指向 `../iosbar/sdk`，compileSdk 37.1，build-tools 37.0.0
- 旧的 `build.sh`（javac + aapt2 手工打包）保留可用，但不再包含 Compose 设置页
- Xposed 元数据放在 `resources/META-INF/xposed/`，由 Gradle 自动打进 APK
