/*
 * 设置搜索：静态索引 + 匹配排序（供功能页搜索框「搜索功能或设置」复用）。
 *
 * 索引按 SettingsActivity 里各设置页当前真实存在的控件手写抄录，键名/包名也放进关键词，
 * 功能页搜索框把「功能卡片过滤」与这里的设置索引匹配结果并列展示；
 * 二级页结果直接开 DetailActivity，工具/关于两组切到「设置」页签并滚到对应分组。
 * 这里不新开 Activity、不改设置写入逻辑；只提供索引、匹配与分类图标。
 */
package com.vos.iosbar

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.itos.coui.icons.CouiIcons

/** 搜索结果点下去的目标：二级页各一个，工具/关于两组落回「设置」页签。 */
internal enum class SearchTarget(val label: String) {
    StatusBar("状态栏"),
    ControlCenter("控制中心"),
    Island("原子岛样式"),
    Lyrics("原子岛歌词"),
    Notify("原子岛通知"),
    MusicLock("音乐锁屏"),
    IosRecents("仿苹果后台"),
    Tools("工具"),
    About("关于"),
    Licenses("开源声明"),
}

internal data class SearchEntry(
    val title: String,
    val summary: String,
    val target: SearchTarget,
    val keywords: String = "",
)

private fun e(title: String, summary: String, target: SearchTarget, keywords: String = "") =
    SearchEntry(title = title, summary = summary, target = target, keywords = keywords)

/**
 * 静态设置索引：按页面顺序（状态栏 → 控制中心 → 原子岛样式 → 歌词 → 通知 → 工具 → 关于 → 开源声明）。
 * 关键词里放设置键名、分组名和常见中英文别名；新增控件时在对应分组补一行即可。
 */
internal val SETTINGS_SEARCH_ENTRIES: List<SearchEntry> = listOf(
    // ---------- 状态栏 ----------
    e("仿 iOS 状态栏", "左边时钟、右边信号与电量；关掉立即回到系统原样", SearchTarget.StatusBar, "enabled 状态栏 总开关 ios status bar 开关"),
    e("时钟无阴影", "去掉时钟下面那层投影", SearchTarget.StatusBar, "clock_no_shadow 阴影 shadow 时钟 投影"),
    e("时钟显示秒", "时间后面带上秒数，每秒刷新", SearchTarget.StatusBar, "clock_seconds 秒 seconds 时间 时钟"),
    e("网络标", "在信号格右侧显示 5G / 4G 等制式；关掉后信号格贴回电池", SearchTarget.StatusBar, "nettype 5G 4G 制式 信号 网络标 rat"),
    e("WiFi 下仍显示 5G/4G", "连上 WiFi 时也保留信号制式文字（默认隐藏）", SearchTarget.StatusBar, "sb_rat_on_wifi wifi 信号 制式 5G 4G"),
    e("电池字重", "电池数字粗细，0 = 跟随时钟；点右侧数值恢复默认", SearchTarget.StatusBar, "battery_weight 电池 battery 字重 粗细"),
    e("快充电池图标", "快充时显示黄色白边大闪电；关掉后用原来的白色小闪电", SearchTarget.StatusBar, "fast_charge_icon 快充 充电 电池 battery 闪电"),
    e("WiFi 排在信号前", "打开后 WiFi 在信号左边；关闭时保持信号在前", SearchTarget.StatusBar, "sb_wifi_first wifi 信号 顺序"),
    e("岛展开时隐藏信号组", "岛盖住信号/WiFi/制式时整组隐藏，岛收起恢复", SearchTarget.StatusBar, "sb_island_hide_signal 原子岛 展开 信号 隐藏 wifi"),
    e("岛展开时隐藏状态图标", "原子岛展开时隐藏静音 / 振动 / 闹钟 / 耳机 / 旋转 / 勿扰等小图标；收起恢复（VPN 始终显示）", SearchTarget.StatusBar, "sb_island_hide_icons 原子岛 展开 隐藏 状态图标 通知图标"),
    e("锁屏运营商位置", "锁屏时 SIM 卡名称左右移动", SearchTarget.StatusBar, "sb_carrier_shift 锁屏 运营商 SIM carrier 位置"),
    e("锁屏运营商字号", "锁屏时 SIM 卡名称的大小", SearchTarget.StatusBar, "sb_carrier_size 锁屏 运营商 SIM carrier 字号"),
    e("时钟大小", "时钟字号 12–24 pt，默认 17", SearchTarget.StatusBar, "sb_clock_size 尺寸与字重 时间 字号 大小 clock"),
    e("时钟字重", "100–900，0 = 默认粗体", SearchTarget.StatusBar, "sb_clock_weight 尺寸与字重 时间 字重 粗体 clock"),
    e("两行时间", "时间下方第二行显示电池温度 / 实时功耗；关闭恢复单行", SearchTarget.StatusBar, "sb_clock_2line 两行时间 第二行 温度 功耗 时钟"),
    e("电池温度", "两行时间第二行显示电池温度（如 32.5°C）", SearchTarget.StatusBar, "sb_clock_line2_temp 两行时间 第二行 电池温度 温度 temp"),
    e("实时功耗", "两行时间第二行显示实时功耗（如 0.5W）", SearchTarget.StatusBar, "sb_clock_line2_power 两行时间 第二行 实时功耗 功耗 power"),
    e("第二行字号", "两行时间第二行字号 9–15 pt，默认 11", SearchTarget.StatusBar, "sb_clock_line2_size 两行时间 第二行 字号 大小"),
    e("信号大小", "信号格 70–130%", SearchTarget.StatusBar, "sb_scale_signal 尺寸与字重 信号 缩放 大小"),
    e("制式文字大小", "5G / 4G 文字 70–130%", SearchTarget.StatusBar, "sb_scale_rat 尺寸与字重 5G 4G 字号 缩放 网络标"),
    e("WiFi 图标大小", "WiFi 图标 70–130%", SearchTarget.StatusBar, "sb_scale_wifi 尺寸与字重 wifi 图标 缩放 大小"),
    e("电池大小", "电池外壳与数字 70–130%", SearchTarget.StatusBar, "sb_scale_battery 尺寸与字重 电池 battery 缩放 大小"),
    e("信号与 WiFi 间距", "信号 / 制式组与 WiFi 之间的距离（默认 0）", SearchTarget.StatusBar, "sb_gap_signal_wifi 间距 wifi 信号 距离 gap"),
    e("WiFi 与电池间距", "WiFi 与电池之间的距离（默认 0）", SearchTarget.StatusBar, "sb_gap_wifi_battery 间距 wifi 电池 距离 gap"),
    e("5GA 显示文字", "自定义 5GA 显示文字，默认 5GA（含 5G-A）", SearchTarget.StatusBar, "net_label_5ga 网络标文字 5G 文字 自定义"),
    e("5G 显示文字", "自定义 5G 显示文字，默认 5G（含 5G+）", SearchTarget.StatusBar, "net_label_5g 网络标文字 5G 文字 自定义"),
    e("4G 显示文字", "自定义 4G 显示文字，默认 4G（含 4G+）", SearchTarget.StatusBar, "net_label_4g 网络标文字 4G 文字 自定义"),
    e("恢复默认文字", "清空 5GA / 5G / 4G 三项自定义，回到系统识别的文字", SearchTarget.StatusBar, "net_label 网络标文字 恢复默认 重置"),
    e("静音与振动", "静音时显示铃铛斜杠，振动时显示振动图标", SearchTarget.StatusBar, "sys_mute 额外图标 静音 振动 图标"),
    e("耳机", "接上有线或蓝牙耳机时显示", SearchTarget.StatusBar, "sys_headphones 额外图标 耳机 蓝牙 图标"),
    e("VPN", "正在走代理时显示", SearchTarget.StatusBar, "sys_vpn 额外图标 vpn 代理 图标"),
    e("闹钟", "设了闹钟时显示", SearchTarget.StatusBar, "sys_alarm 额外图标 闹钟 图标"),
    e("旋转锁定", "锁住屏幕方向时显示", SearchTarget.StatusBar, "sys_rotation 额外图标 旋转 锁定 方向 图标"),
    e("免打扰", "开着免打扰时显示", SearchTarget.StatusBar, "sys_dnd 额外图标 免打扰 勿扰 dnd 图标"),
    e("热点图标", "开启热点后，在状态栏右侧显示热点（链环）图标", SearchTarget.StatusBar, "sb_hotspot_icon 额外图标 热点 hotspot 图标"),

    
    // ---------- 原子岛样式 ----------
    e("原子岛玻璃", "给岛铺系统液态玻璃底。切换会重启原子岛进程，正在显示的消息/通话岛会中断；只想要歌词可以关掉", SearchTarget.Island, "island_glass_on 原子岛样式 玻璃 液态玻璃 总开关 glass"),
    e("材质强度", "玻璃材质强度：强 / 中 / 文件夹", SearchTarget.Island, "island_glass 原子岛样式 材质 强度 玻璃 strong medium folder"),
    e("动画中保持玻璃", "打开或收回原子岛时不闪一下黑色", SearchTarget.Island, "island_glass_trans 原子岛样式 动画 玻璃 闪烁"),
    e("玻璃跟随岛的形状", "岛变大变小时玻璃不会错位一帧", SearchTarget.Island, "island_glass_sync 原子岛样式 玻璃 形状 跟随 sync"),
    e("文字随背景反色", "背景偏亮时，岛里的文字、按钮和进度条自动变深色", SearchTarget.Island, "island_glass_invert 原子岛样式 文字 反色 深色 invert"),
    e("玻璃内容类型", "玻璃内容类型：只用窗口模糊 / 窗口模糊 + 轻量补底 / 窗口模糊 + 应用内兜底", SearchTarget.Island, "island_glass_ct 原子岛样式 高级参数 内容类型 模糊 blur"),
    e("玻璃帧率", "玻璃渲染帧率：跟随屏幕 / 60 / 90 / 120 Hz", SearchTarget.Island, "island_glass_fps 原子岛样式 高级参数 帧率 fps 刷新率"),
    e("模糊半径", "玻璃模糊半径；点右侧数值恢复默认", SearchTarget.Island, "island_glass_blur 原子岛样式 高级参数 模糊 半径 blur"),
    e("折射强度", "玻璃折射强度；点右侧数值恢复默认", SearchTarget.Island, "island_glass_refr 原子岛样式 高级参数 折射 强度 refraction"),
    e("折射范围", "玻璃折射范围；点右侧数值恢复默认", SearchTarget.Island, "island_glass_refr_r 原子岛样式 高级参数 折射 范围 refraction"),

    // ---------- 原子岛歌词 ----------
    e("歌词", "关掉后不再取歌词，岛里恢复系统原样", SearchTarget.Lyrics, "island_lyric_on 原子岛歌词 歌词 总开关 lyric"),
    e("把歌词注入原子岛", "关掉后岛里不再显示歌词", SearchTarget.Lyrics, "island_tpl_show 原子岛歌词 注入 显示歌词"),
    e("左侧显示", "原子岛歌词左侧显示的内容（空 / 标题 / 歌手 / 专辑 / 歌词等）", SearchTarget.Lyrics, "island_tpl_left_mode 原子岛歌词 左侧 标题 歌手 专辑 模式"),
    e("右侧显示", "原子岛歌词右侧显示的内容（空 / 标题 / 歌手 / 专辑 / 歌词等）", SearchTarget.Lyrics, "island_tpl_right_mode 原子岛歌词 右侧 标题 歌手 专辑 模式"),
    e("显示下一句歌词", "关闭后只显示当前一句歌词", SearchTarget.Lyrics, "island_tpl_next 原子岛歌词 下一句 双语"),
    e("显示翻译歌词", "有当前句翻译时，下方一行改为翻译（优先于下一句歌词）", SearchTarget.Lyrics, "island_tpl_show_trans 原子岛歌词 翻译 双语 翻译歌词"),
    e("音乐波形", "岛里的波形跟着显示", SearchTarget.Lyrics, "island_tpl_wave 原子岛歌词 音乐 波形 律动"),
    e("滚动边缘淡出", "歌词滚动时两侧文字渐隐", SearchTarget.Lyrics, "island_tpl_fade_edge 原子岛歌词 滚动 淡出 边缘"),
    e("首字偏移", "第一句歌词的起始左右偏移（dp）", SearchTarget.Lyrics, "island_tpl_first_dp 原子岛歌词 版式 首字 偏移"),
    e("淡出宽度", "歌词滚动两侧淡出宽度（dp）", SearchTarget.Lyrics, "island_tpl_fade_len 原子岛歌词 版式 淡出 宽度"),
    e("大小", "歌词字号（9–18，默认 12）", SearchTarget.Lyrics, "island_tpl_size 原子岛歌词 版式 字号 大小"),
    e("多行模式文字大小比例", "多行模式下的文字大小比例（50–100%）", SearchTarget.Lyrics, "island_tpl_scale 原子岛歌词 版式 多行 比例 缩放"),
    e("英数窄字体", "用浅灰色细体显示英数", SearchTarget.Lyrics, "island_tpl_narrow 原子岛歌词 版式 窄字体 英文 字体"),
    e("斜体", "英文数字用斜体", SearchTarget.Lyrics, "island_tpl_italic 原子岛歌词 版式 斜体 字体 italic"),
    e("字重", "歌词字重：跟随系统 / 中等 / 粗体", SearchTarget.Lyrics, "island_tpl_weight 原子岛歌词 版式 字重 粗体"),
    e("主歌词字重", "主歌词字重；选「跟随旧字重」时由上面的字重决定", SearchTarget.Lyrics, "island_tpl_weight_main 原子岛歌词 版式 字重 主歌词"),
    e("翻译字重", "双语翻译行的字重", SearchTarget.Lyrics, "island_tpl_weight_sub 原子岛歌词 版式 字重 翻译"),
    e("已唱歌词", "当前句歌词的颜色", SearchTarget.Lyrics, "island_tpl_color_main 原子岛歌词 歌词颜色 颜色 已唱 高亮"),
    e("未唱歌词", "下一句 / 未唱歌词的颜色", SearchTarget.Lyrics, "island_tpl_color_unsung 原子岛歌词 歌词颜色 颜色 未唱"),
    e("翻译歌词", "双语翻译行的颜色", SearchTarget.Lyrics, "island_tpl_color_trans 原子岛歌词 歌词颜色 颜色 翻译"),
    e("歌词滚动", "关闭后超出部分直接裁掉", SearchTarget.Lyrics, "island_tpl_scroll 原子岛歌词 动画 滚动"),
    e("歌词切换动画", "歌词切换动画：柔和渐变、上滑交叉、弹性微缩回弹、柔光聚焦等", SearchTarget.Lyrics, "island_tpl_anim_mode 原子岛歌词 动画 切换 渐变 上滑 回弹"),
    e("旧切换动画", "上面的动画选「跟随旧设置」时生效：无动效 / 高效 / 舒适", SearchTarget.Lyrics, "island_tpl_anim 原子岛歌词 动画 旧切换 兼容"),

    // ---------- 原子岛通知 ----------
    e("原子岛通知", "让选中应用的消息显示在原子岛", SearchTarget.Notify, "通知 总开关 消息岛 原子岛通知 notify island enabled"),
    e("选择应用", "选择哪些应用的消息显示在原子岛（可按应用名称或包名搜索）", SearchTarget.Notify, "scope_packages 选择应用 应用列表 包名 package 作用域 通知"),
    e("左侧显示", "消息岛左侧优先显示联系人头像，取不到时退回应用图标", SearchTarget.Notify, "left_display 消息岛 内容 左侧 联系人头像 应用图标"),
    e("右侧显示", "消息岛右侧显示联系人名字或消息内容；选消息内容时联系人名字自动放到左侧", SearchTarget.Notify, "right_display 消息岛 内容 右侧 联系人名字 消息内容"),
    e("未读数量", "在消息岛右侧显示消息数量", SearchTarget.Notify, "show_count 消息岛 未读 数量 角标"),
    e("固定原子岛长度", "使用固定的胶囊尺寸，关闭后按内容自动适应；超出可用宽度的文字滚动显示", SearchTarget.Notify, "wide 消息岛 长度 胶囊 自适应 滚动"),
    e("原子岛宽度", "固定胶囊宽度 38%–60%；双岛整体共用该上限，自适应也受同一上下限约束", SearchTarget.Notify, "wide_width 宽度 长度 双岛 侧边小球"),
    e("下载岛", "选中应用正在下载时在原子岛显示下载进度；右侧可切换圆环或百分比", SearchTarget.Notify, "download_island 下载 进度 下载岛"),
    e("下载岛显示样式", "右侧只显示圆环进度，或只显示百分比进度", SearchTarget.Notify, "download_style ring percent 下载岛 显示样式 圆环 百分比"),
    e("自定义原子岛背景", "开启后胶囊按发送人头像或应用图标的环境色绘制，展开卡片沿用取色渐变；关闭后完全使用系统原生原子岛背景", SearchTarget.Notify, "custom_bg 消息岛 外观 背景 取色 渐变 环境色"),
    e("通话上岛", "语音或视频通话时，左侧显示联系人与头像、右侧实时显示通话时长，通话结束自动撤岛", SearchTarget.Notify, "call_island 通话岛 通话 电话 视频 联系人 头像"),
    e("显示联系人头像", "优先使用通话通知带出的联系人头像，取不到时退回应用图标；关闭后始终显示应用图标", SearchTarget.Notify, "call_contact_avatar 通话岛 联系人 头像 通话"),
    e("所有应用通话上岛", "除系统电话外，任何占用语音通话通道的应用都会上岛；关闭后仅微信、QQ、TIM 上岛", SearchTarget.Notify, "call_island_all 通话岛 所有应用 微信 QQ TIM 语音"),
    e("计时延迟", "对方接听后延迟多久才开始计时，调大可让两端显示对齐", SearchTarget.Notify, "call_settle_ms 通话岛 计时 延迟 毫秒 通话"),
    e("自动识别取件码", "识别到取件码后常驻原子岛；点开卡片可复制或标记已取件，48 小时后自动消失", SearchTarget.Notify, "pickup_code 取件码岛 取件码 快递 菜鸟 驿站"),
    e("充电常驻", "充电时在原子岛紧凑胶囊显示电量与快充状态，点击展开充电卡片；关闭后不介入系统充电岛", SearchTarget.Notify, "charging_island_pinned 充电岛 充电 电量 快充 充电卡片"),
    e("消息常驻", "消息保留至点击、关闭或原通知移除", SearchTarget.Notify, "permanent 停留与消失 常驻 停留 消息"),
    e("停留时间", "消息在原子岛停留时间（3–30 秒）", SearchTarget.Notify, "show_seconds 停留与消失 停留 秒 消失 超时"),

    // ---------- 音乐锁屏 ----------
    e("音乐锁屏歌词", "锁屏大封面全屏显示专辑模糊背景与 Apple Music 风格逐字歌词", SearchTarget.MusicLock, "music_lock_lyric enabled 锁屏 音乐 歌词 全屏 模糊 封面"),
    e("全屏专辑封面模糊", "锁屏大封面全屏时用整屏专辑封面模糊背景，可调强度与压暗", SearchTarget.MusicLock, "music_lock_lyric blur_bg bg_strength bg_dim 模糊 强度 压暗 封面"),
    e("歌词居中", "每行歌词水平居中；长句只把这一句略微缩小（最多 78%）保持一句；关闭保持左对齐", SearchTarget.MusicLock, "music_lock_lyric center 居中 歌词 歌曲"),
    e("后续行模糊", "后续歌词模糊程度 0–100；0 清晰 / 100 最柔", SearchTarget.MusicLock, "music_lock_lyric lyric_blur 模糊 歌词"),
    e("弹跳预设", "无 / 丝滑 / Apple / Q 弹 / 果冻 五种换行弹簧", SearchTarget.MusicLock, "music_lock_lyric bounce_mode 弹跳 弹簧 回弹"),
    e("自定义歌词 API", "JSON 数组配置自定义歌词源，优先于 AMLL/LRCLIB/网易云", SearchTarget.MusicLock, "music_lock_lyric custom_apis 自定义 音源 歌词 API"),
    e("AI 翻译副行", "OpenAI 兼容翻译 API，当前行下方显示译文副行", SearchTarget.MusicLock, "music_lock_lyric translate_enabled translate_url translate_key translate_model translate_lang 翻译 AI"),
    e("换行 / 逐词特效", "连击 / Arcade 震爆 / 像素爆破 / 碎片飞散", SearchTarget.MusicLock, "music_lock_lyric special_effect 特效 粒子 连击 像素 碎片"),
    e("特效强度", "换行/逐词特效与震动强度 1–3 档", SearchTarget.MusicLock, "music_lock_lyric effect_strength 强度 特效"),
    e("全局歌词偏移", "正值提前、负值延后，每格 50ms，-2000..2000", SearchTarget.MusicLock, "music_lock_lyric offset_ms 偏移 延迟"),
    e("布局样式", "经典全屏模糊 / Vinyl 唱片（圆盘封面 + 唱臂 + 专辑纯色背景）", SearchTarget.MusicLock, "music_lock_lyric layout_style vinyl 唱片 布局"),
    e("Vinyl 背景压暗", "Vinyl 样式下在专辑纯色背景上叠 29% 压暗", SearchTarget.MusicLock, "music_lock_lyric vinyl_dim_bg 唱片 压暗"),
    e("主题预设", "Apple/Frost/Ember/Neon/Film/Cover/Arcade 高亮色与柔光弹跳", SearchTarget.MusicLock, "music_lock_lyric theme_id accent_color 主题 高亮 柔光"),
    e("高亮柔光", "当前行文字带同色柔光", SearchTarget.MusicLock, "music_lock_lyric glow 柔光 高亮"),
    e("换行震动模式", "关闭 / 系统轻震 / 软件特调双击脉冲", SearchTarget.MusicLock, "music_lock_lyric haptic_mode 震动 马达"),
    e("逐字歌词", "当前行按字 / 词时间戳逐字淡入纯白，关闭后整行一起淡白", SearchTarget.MusicLock, "music_lock_lyric word_by_word 逐字 歌词"),
    e("弹跳动画", "换行时整列歌词弹簧上滑，带约 6% 过冲；关闭为平滑滚动", SearchTarget.MusicLock, "music_lock_lyric bounce 弹跳 动画 弹簧"),
    e("联网获取逐字歌词", "从 AMLL / LRCLIB / 网易云匹配逐字歌词，内置歌词为空时使用", SearchTarget.MusicLock, "music_lock_lyric online 联网 在线 歌词 AMLL LRCLIB 网易云"),
    e("当前行位置", "当前行顶部距屏幕顶部的位置（18%–50%）", SearchTarget.MusicLock, "music_lock_lyric top_pct 位置 当前行"),
    e("歌词字号", "全屏音乐锁屏歌词字号（18–36 sp）", SearchTarget.MusicLock, "music_lock_lyric size_sp 字号 大小"),

    // ---------- 仿苹果后台 ----------
    e("仿苹果后台", "iOS 风格多任务：隐藏清除栏、扁平层叠、大圆角", SearchTarget.IosRecents, "ios_recents recents 多任务 后台 卡片 仿苹果 系统桌面"),
    e("隐藏清除栏", "去掉多任务底部的清除按钮", SearchTarget.IosRecents, "ios_recents hide_clear 清除栏 多任务"),
    e("卡片大圆角", "卡片圆角至少 40dp，缩略图同步裁剪", SearchTarget.IosRecents, "ios_recents corner 圆角 卡片"),
    e("扁平层叠", "邻卡同尺寸、不变暗、无阴影高度", SearchTarget.IosRecents, "ios_recents stack 层叠 扁平"),
    e("隐藏应用名 / 去掉箭头", "去掉卡片上的应用名或名字右边箭头", SearchTarget.IosRecents, "ios_recents hide_label hide_triangle 应用名 箭头"),
    e("隐藏锁定图标", "去掉卡片上的小锁头，或把锁头往左挪 20dp", SearchTarget.IosRecents, "ios_recents hide_lock 锁定 锁头"),
    e("关闭卡片头点击", "点卡片头不再弹菜单，直接进应用", SearchTarget.IosRecents, "ios_recents disable_header_menu 卡片头 菜单"),

    // ---------- 工具 ----------
    e("重启系统界面", "只重启系统界面，不重启手机；状态栏没刷新时点这里", SearchTarget.Tools, "设置 工具 重启 restart systemui root 状态栏"),
    e("备份配置", "把当前所有设置存成 JSON，放在手机 Download 目录", SearchTarget.Tools, "设置 工具 备份 backup json 导出 配置"),
    e("恢复配置", "读取最近一次备份并写回", SearchTarget.Tools, "设置 工具 恢复 restore 备份 配置"),
    e("隐藏桌面图标", "从桌面/抽屉移除 Vos；之后仍可从 LSPosed 管理器 → 模块 → 打开设置", SearchTarget.Tools, "设置 工具 隐藏 桌面图标 launcher hide icon 应用图标"),
    e("所有文件访问权限", "导出日志 / 备份 / 恢复需要文件权限，点这里去打开开关", SearchTarget.Tools, "设置 工具 所有文件访问权限 文件权限 storage all files access 权限"),
    e("导出日志", "把完整日志另存到手机 Download 目录", SearchTarget.Tools, "设置 工具 导出日志 日志 log export 调试"),
    e("记录诊断日志", "排查问题时再打开，平时不用管；开关和导出都在这里", SearchTarget.Tools, "设置 工具 island_glass_debug 诊断日志 调试 debug 日志 排查"),

    // ---------- 关于 ----------
    e("软件名称", "Vos", SearchTarget.About, "关于 应用名 软件名称 APP_NAME"),
    e("版本", "当前版本 v4.36", SearchTarget.About, "关于 版本号 version 更新"),
    e("系统版本", "当前系统版本（Build.DISPLAY）", SearchTarget.About, "关于 系统版本 Build.DISPLAY 系统 版本"),
    e("Android 版本", "Android 版本与 API 级别", SearchTarget.About, "关于 Android 版本 API 系统"),
    e("设备型号", "当前手机型号（Build.MODEL）", SearchTarget.About, "关于 设备 型号 Build.MODEL 手机"),
    e("开发者", "SeemlyShoe · 酷安主页", SearchTarget.About, "关于 开发者 developer 作者 酷安 coolapk"),
    e("开源声明", "第三方组件与许可（COUI-Kit、Jetpack Compose、HyperBar 等）", SearchTarget.Licenses, "关于 开源声明 许可 license 开源 第三方"),

    // ---------- 开源声明 ----------
    e("COUI-Kit", "界面组件 · ItosEO", SearchTarget.Licenses, "开源声明 许可 界面组件 coui coui-kit"),
    e("Jetpack Compose", "界面组件 · Google", SearchTarget.Licenses, "开源声明 许可 界面组件 compose jetpack"),
    e("Kotlin 标准库", "语言与模块框架 · JetBrains", SearchTarget.Licenses, "开源声明 许可 语言 框架 kotlin"),
    e("SF Pro Text", "字体 · Apple Inc.", SearchTarget.Licenses, "开源声明 许可 字体 font sf pro"),
    e("HyperBar", "移植与参考实现 · linainailiao-dev（歌词样式 / 来源增强参考）", SearchTarget.Licenses, "开源声明 许可 移植 参考 hyperbar 歌词"),
    e("FucSuperX", "移植与参考实现 · LuZe0y（原子岛玻璃方案）", SearchTarget.Licenses, "开源声明 许可 移植 参考 fucsuperx 玻璃"),
    e("OpenCC", "移植与参考实现 · BYVoid（繁简/异体映射）", SearchTarget.Licenses, "开源声明 许可 移植 参考 opencc 繁简 异体"),
)

/** 去掉全部空白并转小写：查询和字段都走这一套，所以空格、全角空格、大小写都不影响命中。 */
private fun compactSearchText(raw: String): String {
    val lower = raw.lowercase()
    val sb = StringBuilder(lower.length)
    for (ch in lower) if (!ch.isWhitespace()) sb.append(ch)
    return sb.toString()
}

private fun queryTokens(raw: String): List<String> =
    raw.lowercase().split(Regex("[\\s\\u3000]+")).filter { it.isNotEmpty() }

/**
 * 匹配：query 先按空白拆词，所有词都要命中（标题 / 说明 / 关键词 / 所属页四选一）；
 * 另外整条查询去掉空格后能整体命中的也算（兼容「iOS 互动效果」这类中间带空格的写法）。
 * 排序：标题完全相等 > 标题前缀 > 标题按词前缀 > 标题包含 > 所属页包含 > 标题按词包含 > 说明/关键词；同分保持索引顺序。
 */
internal fun searchSettings(rawQuery: String): List<SearchEntry> {
    val compactQuery = compactSearchText(rawQuery)
    if (compactQuery.isEmpty()) return emptyList()
    val tokens = queryTokens(rawQuery)
    val scored = ArrayList<Pair<SearchEntry, Int>>()
    for (entry in SETTINGS_SEARCH_ENTRIES) {
        val fields = listOf(entry.title, entry.summary, entry.keywords, entry.target.label).map { it.lowercase() }
        val compactFields = fields.map { compactSearchText(it) }
        val tokensHit = tokens.all { token ->
            fields.any { it.contains(token) } || compactFields.any { it.contains(compactSearchText(token)) }
        }
        val compactHit = tokens.size > 1 && compactFields.any { it.contains(compactQuery) }
        if (!tokensHit && !compactHit) continue
        scored += entry to searchRank(entry, tokens, compactQuery)
    }
    return scored.sortedBy { it.second }.map { it.first }
}

private fun searchRank(entry: SearchEntry, tokens: List<String>, compactQuery: String): Int {
    val title = compactSearchText(entry.title)
    val label = compactSearchText(entry.target.label)
    val rest = compactSearchText(entry.summary + " " + entry.keywords)
    return when {
        title == compactQuery -> 0
        title.startsWith(compactQuery) -> 1
        tokens.any { title.startsWith(it) } -> 2
        title.contains(compactQuery) -> 3
        tokens.all { title.contains(it) } -> 4
        label.contains(compactQuery) -> 5
        tokens.any { title.contains(it) } -> 6
        rest.contains(compactQuery) -> 7
        else -> 8
    }
}

/** 分类图标：沿用功能页现有的那套（状态栏电池、控制中心滑块、原子岛/歌词线稿、通知铃铛等）。 */
@Composable
internal fun searchTargetIcon(target: SearchTarget): ImageVector = when (target) {
    SearchTarget.StatusBar -> CouiIcons.Filled.Battery
    SearchTarget.ControlCenter -> CouiIcons.Filled.Battery
    SearchTarget.Island -> ImageVector.vectorResource(R.drawable.ic_ui_island)
    SearchTarget.Lyrics -> ImageVector.vectorResource(R.drawable.ic_ui_lyrics)
    SearchTarget.Notify -> CouiIcons.Filled.Bell
    SearchTarget.MusicLock -> ImageVector.vectorResource(R.drawable.ic_set_20_lock)
    SearchTarget.IosRecents -> ImageVector.vectorResource(R.drawable.ic_set_13_rings)
    SearchTarget.Tools -> CouiIcons.Filled.Setting
    SearchTarget.About -> CouiIcons.Outlined.Info
    SearchTarget.Licenses -> CouiIcons.Filled.BookOpen
}
