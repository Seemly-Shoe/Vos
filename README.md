# Vos

仿 iOS 状态栏 + 原子岛样式 / 歌词 / 通知的 LSPosed 模块，面向 vivo / iQOO OriginOS 7（Android 17，1216×2463 目标结构）。

当前版本：**v4.24**（versionCode 426）

> 修改 SystemUI 有风险。请先确认能在 LSPosed 中停用模块；因使用本模块造成的系统异常、数据丢失等问题由使用者自行承担。

更新日志见 [CHANGELOG.md](CHANGELOG.md)。

## 功能

### 仿 iOS 状态栏
- 左侧时间（跟随系统 12 / 24 小时制）、可选时钟显示秒；定位箭头（有应用使用定位时显示，可在「状态栏」里关闭）
- 网络标：支持 5GA（小号 A）、5G/4G 显示文字自定义（状态栏 → 网络标文字），可关闭网络标
- 位置微调：时间左右移动、右侧图标左移、WiFi/信号换位、岛展开时隐藏信号组、锁屏 SIM 名称位置与字号
- 控制中心定制（原样移植自「优化状态栏」，已获作者授权）：右侧工具栏在控制中心 / 音乐卡片 / 七合一之间切换；七合一磁贴可编辑（76 种、顺序 / 数量 / 颜色）；iOS 按压高光与跟手形变；原生音乐卡片与二级页定制；头部 ＋/⏻、隐藏多余按钮、连接组 2×2 圆盘
- 右侧单卡 / 双卡信号、5G / 4G 等制式文字、Wi‑Fi、电池（代码矢量绘制，随亮暗自动切换）
- 充电显示 vivo 风格电量；快充时显示黄色白边大闪电（可在「状态栏」里关闭）
- 锁屏左侧显示 SIM 卡名称（单卡名称 / 双卡 `卡1|卡2`），锁屏隐藏原生重复内容
- 静音与振动、耳机、VPN、闹钟、旋转锁定、免打扰等系统状态图标开关
- 锁屏左侧显示 SIM 卡名称（单卡名称 / 双卡 `卡1|卡2`），右侧信号、Wi‑Fi、电池由模块绘制；原生锁屏时钟与运营商已隐藏

### 原子岛样式
- 原子岛玻璃材质：材质强度、动画中保持玻璃、玻璃跟随岛形状、文字随背景反色
- 材质细节：内容类型、帧率、模糊半径、折射强度与折射范围

### 原子岛歌词
- 歌词注入原子岛：左右侧显示内容、显示下一句、音乐波形、歌词滚动、切换动画
- 版式：大小、多行模式文字大小比例、英数窄字体、斜体、字重、首字偏移、滚动边缘淡出
- 双语翻译显示、主/翻译独立字重（300–900）、已唱/未唱/翻译分色 + HEX、多种切换动画

### 原子岛通知
- 消息上岛（选择应用、左右侧显示、未读数量、固定原子岛长度、自定义背景）
- 取件码岛（自动识别购物 / 快递通知与短信里的取件码）
- 通话岛（第三方语音 / 视频通话上岛、联系人头像、所有应用通话上岛、计时延迟）
- 充电岛（充电常驻，显示电量与快充状态）

### 界面与工具
- COUI-Kit Compose 设置界面：主页 / 功能 / 设置三页签
- 备份配置 / 恢复配置（覆盖本模块与原子岛通知的全部设置）
- 重启系统界面、隐藏桌面图标、导出日志、记录诊断日志

## 适用环境

- vivo / iQOO，OriginOS 7（Android 17）验证
- Android 15+（minSdk 34；原子岛通知相关功能需 Android 15 / SDK 35+）
- LSPosed（libxposed API 102，minApiVersion 101）
- LSPosed 作用域勾选：`com.android.systemui`、`com.vivo.systemuiplugin`、`com.vivo.musicwidgetmix`
- 模块不写系统分区，不需要 root（除 LSPosed 自身要求）

## 安装

1. 安装 Release 里的 APK。
2. 打开 LSPosed → 模块 → 启用「Vos」。
3. 作用域勾选「系统界面」「vivo 系统界面插件」和「vivo 音乐小组件」（`com.vivo.musicwidgetmix`，用于音乐卡片定制）。
4. 重启系统界面或重启手机。
5. 打开「Vos」应用按需调整，设置改完即时生效。

## 构建

要求 JDK 17、Android SDK 37（`android-37.1`）、Build Tools 37.0.0、Gradle 9.9.x（AGP 9.5.3）。

```sh
# local.properties 里指定 SDK 路径
echo "sdk.dir=/path/to/android-sdk" > local.properties

gradle assembleRelease
```

产物在 `build/outputs/apk/release/`。

**签名**（可选）：在仓库根目录放 `keystore.properties`（不要提交）：

```properties
storeFile=keystore.jks
storePassword=...
keyAlias=...
keyPassword=...
```

没有该文件时 release 产物不签名，可自行用 `apksigner` 签名。

## 素材与版权说明

本仓库**不包含**以下非开源素材（版权原因，不得公开再分发）：

| 素材 | 路径 | 说明 |
| --- | --- | --- |
| Apple SF Pro Text 字体 | `assets/fonts/SF-Pro-Text-*.otf` | 缺失时自动回退到 Inter（SIL OFL 1.1） |
| Apple SF Symbols 图标 | `assets/signal/sf/`、`assets/wifi/sf/`、`assets/status/*.png`、`assets/location/location.png` | 缺失时信号 / Wi‑Fi 回退到自绘或系统图标，部分状态图标不显示 |
| vivo 备用素材 | `assets/signal/vivo/`、`assets/wifi/color/`、`assets/wifi/white/` | 仅用于个人状态栏美化 |

如需完整效果，请自行准备**有合法来源**的同路径文件放入 `assets/`（已加入 `.gitignore`，不会被提交）。Release 中的 APK 保留了这些素材，仅供个人测试，请勿再分发。

## 第三方与许可

本项目以 **GPL-3.0** 发布（见 `LICENSE`）。第三方组件与参考实现见 `THIRD-PARTY.md`。

## 免责声明

修改 SystemUI 有风险。请先确认能在 LSPosed 中停用模块；因使用本模块造成的系统异常、数据丢失等问题由使用者自行承担。
