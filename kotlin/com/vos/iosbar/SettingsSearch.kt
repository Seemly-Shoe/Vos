/*
 * 设置搜索：静态索引 + 匹配排序 + 搜索页（COUI 风格）。
 *
 * 索引按 SettingsActivity 里各设置页当前真实存在的控件手写抄录，键名/包名也放进关键词，
 * 所以搜「时钟」「WiFi」「sb_side_icons」「cc_glass_style」都能命中。
 * 结果点下去：二级页直接开 DetailActivity；工具/关于两组切到「设置」页签并滚到对应分组。
 * 这里不新开 Activity、不改设置写入逻辑；页面只负责展示与回调 onPick(target)。
 */
package com.vos.iosbar

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.icons.CouiIcons
import com.itos.coui.layout.CouiPageColors
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Group
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.TopAppBar
import com.itos.coui.topappbar.TopAppBarButton

/** 搜索结果点下去的目标：二级页各一个，工具/关于两组落回「设置」页签。 */
internal enum class SearchTarget(val label: String) {
    StatusBar("状态栏"),
    ControlCenter("控制中心"),
    Island("原子岛样式"),
    Lyrics("原子岛歌词"),
    Notify("原子岛通知"),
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
    e("时间左右移动", "只平移左边的时间，原子岛和右侧图标不动", SearchTarget.StatusBar, "sb_time_shift 位置微调 时间 时钟 平移 偏移"),
    e("右侧图标左移", "信号、WiFi、制式与电池一起往左平移；0 = 默认位置", SearchTarget.StatusBar, "sb_right_shift 位置微调 右侧 图标 平移 偏移"),
    e("WiFi 排在信号前", "打开后 WiFi 在信号左边；关闭时保持信号在前", SearchTarget.StatusBar, "sb_wifi_first wifi 信号 顺序"),
    e("岛展开时隐藏信号组", "岛盖住信号/WiFi/制式时整组隐藏，岛收起恢复", SearchTarget.StatusBar, "sb_island_hide_signal 原子岛 展开 信号 隐藏 wifi"),
    e("岛展开时隐藏状态图标", "原子岛展开时隐藏静音 / 振动 / 闹钟 / 耳机 / 旋转 / 勿扰 / VPN 等小图标；收起恢复", SearchTarget.StatusBar, "sb_island_hide_icons 原子岛 展开 隐藏 状态图标 通知图标"),
    e("锁屏运营商位置", "锁屏时 SIM 卡名称左右移动", SearchTarget.StatusBar, "sb_carrier_shift 锁屏 运营商 SIM carrier 位置"),
    e("锁屏运营商字号", "锁屏时 SIM 卡名称的大小", SearchTarget.StatusBar, "sb_carrier_size 锁屏 运营商 SIM carrier 字号"),
    e("时钟大小", "时钟字号 12–24 pt，默认 17", SearchTarget.StatusBar, "sb_clock_size 尺寸与字重 时间 字号 大小 clock"),
    e("时钟字重", "100–900，0 = 默认粗体", SearchTarget.StatusBar, "sb_clock_weight 尺寸与字重 时间 字重 粗体 clock"),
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
    e("定位箭头", "有应用正在使用定位时显示在时间右侧", SearchTarget.StatusBar, "sys_location 额外图标 定位 位置 箭头 图标"),
    e("静音与振动", "静音时显示铃铛斜杠，振动时显示振动图标", SearchTarget.StatusBar, "sys_mute 额外图标 静音 振动 图标"),
    e("耳机", "接上有线或蓝牙耳机时显示", SearchTarget.StatusBar, "sys_headphones 额外图标 耳机 蓝牙 图标"),
    e("VPN", "正在走代理时显示", SearchTarget.StatusBar, "sys_vpn 额外图标 vpn 代理 图标"),
    e("闹钟", "设了闹钟时显示", SearchTarget.StatusBar, "sys_alarm 额外图标 闹钟 图标"),
    e("旋转锁定", "锁住屏幕方向时显示", SearchTarget.StatusBar, "sys_rotation 额外图标 旋转 锁定 方向 图标"),
    e("免打扰", "开着免打扰时显示", SearchTarget.StatusBar, "sys_dnd 额外图标 免打扰 勿扰 dnd 图标"),
    e("热点图标", "开启热点后，在状态栏右侧显示热点（链环）图标", SearchTarget.StatusBar, "sb_hotspot_icon 额外图标 热点 hotspot 图标"),
    e("时钟右侧图标", "把勿扰、闹钟、蓝牙、网速、定位、VPN 移到时间右边，可调距离/间距/缩放/垂直偏移；关闭恢复原位置", SearchTarget.StatusBar, "sb_side_icons 时钟右侧图标 时钟右侧 时间右侧 侧图标 side icons 分组"),
    e("勿扰", "时钟右侧图标：勿扰模式开启时显示", SearchTarget.StatusBar, "sb_side_dnd 时钟右侧图标 时钟右侧 时间右侧 侧图标 勿扰 dnd"),
    e("闹钟", "时钟右侧图标：设了闹钟时显示", SearchTarget.StatusBar, "sb_side_alarm 时钟右侧图标 时钟右侧 时间右侧 侧图标 闹钟"),
    e("蓝牙", "时钟右侧图标：蓝牙开启/连接时显示", SearchTarget.StatusBar, "sb_side_bt 时钟右侧图标 时钟右侧 时间右侧 侧图标 蓝牙 bluetooth"),
    e("网速", "时钟右侧图标：显示当前网速文字（如 0K/s）", SearchTarget.StatusBar, "sb_side_net 时钟右侧图标 时钟右侧 时间右侧 侧图标 网速 实时网速 网络速度"),
    e("定位", "时钟右侧图标：有应用使用定位时显示", SearchTarget.StatusBar, "sb_side_location 时钟右侧图标 时钟右侧 时间右侧 侧图标 定位 位置"),
    e("VPN", "时钟右侧图标：正在走代理时显示", SearchTarget.StatusBar, "sb_side_vpn 时钟右侧图标 时钟右侧 时间右侧 侧图标 vpn 代理"),
    e("与时间距离", "时钟右侧图标与时间之间的距离（0–24 dp）", SearchTarget.StatusBar, "sb_side_gap 时钟右侧图标 时钟右侧 时间右侧 侧图标 距离 间距"),
    e("图标间距", "时钟右侧图标之间的间距（0–16 dp）", SearchTarget.StatusBar, "sb_side_spacing 时钟右侧图标 时钟右侧 时间右侧 侧图标 间距"),
    e("图标缩放", "时钟右侧图标的大小缩放（60–130%）", SearchTarget.StatusBar, "sb_side_scale 时钟右侧图标 时钟右侧 时间右侧 侧图标 缩放 大小"),
    e("垂直偏移", "时钟右侧图标上下偏移（-8–8 dp）", SearchTarget.StatusBar, "sb_side_y 时钟右侧图标 时钟右侧 时间右侧 侧图标 偏移 垂直"),

    // ---------- 控制中心 ----------
    e("控制中心定制", "在系统控制中心基础上定制工具栏、音乐卡片与七合一；关闭后恢复系统默认控制中心（仍显示仿 iOS 状态栏）", SearchTarget.ControlCenter, "qs_custom_v2 控制中心 总开关 control center 定制"),
    e("控制中心布局", "控制中心主布局：Alone 风格（仿 iOS）或系统原生玻璃；默认 Alone 风格（仿 iOS）", SearchTarget.ControlCenter, "cc_layout 控制中心 布局 alone 仿 iOS 原生 玻璃 native layout"),
    e("原生磁贴玻璃卡片", "把系统原生控制中心磁贴改成 iOS 玻璃圆角卡片（激活蓝 / 未激活玻璃白）；关闭恢复原生样式", SearchTarget.ControlCenter, "cc_native_glass 控制中心设置 磁贴 玻璃 卡片 glass 原生"),
    e("玻璃样式", "原生磁贴卡片的材质：玻璃白 / 更清透的磨砂 / 更柔和的柔光", SearchTarget.ControlCenter, "cc_glass_style 控制中心设置 磁贴 玻璃样式 清透磨砂 柔光玻璃 玻璃白 glass style"),
    e("磁贴圆角", "原生磁贴玻璃卡片的圆角大小（16–30 dp，默认 22）", SearchTarget.ControlCenter, "cc_glass_radius 控制中心设置 磁贴 圆角 radius"),
    e("隐藏磁贴文字", "只保留图标，磁贴文字隐藏（更接近 iOS 图标格）", SearchTarget.ControlCenter, "cc_glass_hide_labels 控制中心设置 磁贴 文字 隐藏 图标 hide labels"),
    e("顶部日期 / 运营商", "控制中心顶部显示日期（含农历）、运营商与信号/WiFi/电池；关闭后显示普通时间状态栏", SearchTarget.ControlCenter, "cc_native_header 控制中心设置 日期 农历 运营商 wifi 电池 状态栏"),
    e("右侧工具栏", "点右侧图标在控制中心、音乐卡片和七合一之间切换", SearchTarget.ControlCenter, "qs_toolbar 控制中心设置 工具栏 右侧 音乐卡片 七合一"),
    e("七合一磁贴", "用七合一 2×2 圆盘替换控制中心的连接组磁贴；关闭后恢复系统磁贴", SearchTarget.ControlCenter, "qs_seven_on 控制中心设置 七合一 磁贴 2x2 圆盘 个人热点 蓝牙 wifi"),
    e("iOS 互动效果", "按压高光与跟手形变，覆盖磁贴、音乐卡片与七合一二级页", SearchTarget.ControlCenter, "ios_interaction 控制中心设置 互动 按压 高光 动画 形变 ios"),
    e("音乐卡片定制", "关闭后音乐卡片与二级页面恢复官方默认", SearchTarget.ControlCenter, "music_card_custom 控制中心设置 音乐 卡片 音乐卡片 媒体"),
    e("七合一编辑", "选择磁贴、排列顺序与图标颜色，改完点「保存」后生效", SearchTarget.ControlCenter, "qs_seven_order qs_seven_disc_colors 控制中心设置 七合一 编辑 磁贴 颜色 顺序 二级页"),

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
    e("自定义原子岛背景", "开启后胶囊按发送人头像或应用图标的环境色绘制，展开卡片沿用取色渐变；关闭后完全使用系统原生原子岛背景", SearchTarget.Notify, "custom_bg 消息岛 外观 背景 取色 渐变 环境色"),
    e("通话上岛", "语音或视频通话时，左侧显示联系人与头像、右侧实时显示通话时长，通话结束自动撤岛", SearchTarget.Notify, "call_island 通话岛 通话 电话 视频 联系人 头像"),
    e("显示联系人头像", "优先使用通话通知带出的联系人头像，取不到时退回应用图标；关闭后始终显示应用图标", SearchTarget.Notify, "call_contact_avatar 通话岛 联系人 头像 通话"),
    e("所有应用通话上岛", "除系统电话外，任何占用语音通话通道的应用都会上岛；关闭后仅微信、QQ、TIM 上岛", SearchTarget.Notify, "call_island_all 通话岛 所有应用 微信 QQ TIM 语音"),
    e("计时延迟", "对方接听后延迟多久才开始计时，调大可让两端显示对齐", SearchTarget.Notify, "call_settle_ms 通话岛 计时 延迟 毫秒 通话"),
    e("自动识别取件码", "识别到取件码后常驻原子岛；点开卡片可复制或标记已取件，48 小时后自动消失", SearchTarget.Notify, "pickup_code 取件码岛 取件码 快递 菜鸟 驿站"),
    e("充电常驻", "充电时在原子岛紧凑胶囊显示电量与快充状态，点击展开充电卡片；关闭后不介入系统充电岛", SearchTarget.Notify, "charging_island_pinned 充电岛 充电 电量 快充 充电卡片"),
    e("消息常驻", "消息保留至点击、关闭或原通知移除", SearchTarget.Notify, "permanent 停留与消失 常驻 停留 消息"),
    e("停留时间", "消息在原子岛停留时间（3–30 秒）", SearchTarget.Notify, "show_seconds 停留与消失 停留 秒 消失 超时"),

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

@Composable
private fun SearchGlyph(
    vector: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Image(
        imageVector = vector,
        contentDescription = contentDescription,
        modifier = modifier,
        colorFilter = if (tint == Color.Unspecified) null else ColorFilter.tint(tint),
    )
}

@Composable
private fun searchChevronTint(): Color = Color(if (CouiTheme.isDark) 0x4DFFFFFF else 0x42000000)

/** 分类图标：沿用功能页现有的那套（状态栏电池、控制中心滑块、原子岛/歌词线稿、通知铃铛等）。 */
@Composable
private fun searchTargetIcon(target: SearchTarget): ImageVector = when (target) {
    SearchTarget.StatusBar -> CouiIcons.Filled.Battery
    SearchTarget.ControlCenter -> ImageVector.vectorResource(R.drawable.ic_set_12_sliders)
    SearchTarget.Island -> ImageVector.vectorResource(R.drawable.ic_ui_island)
    SearchTarget.Lyrics -> ImageVector.vectorResource(R.drawable.ic_ui_lyrics)
    SearchTarget.Notify -> CouiIcons.Filled.Bell
    SearchTarget.Tools -> CouiIcons.Filled.Setting
    SearchTarget.About -> CouiIcons.Outlined.Info
    SearchTarget.Licenses -> CouiIcons.Filled.BookOpen
}

/**
 * 设置搜索页：完整一页（COUI Scaffold + TopAppBar + 返回），由 Shell 在搜索态替换首页内容。
 * 查询为空时展示用法提示与分类快捷；有查询时展示命中结果，点结果回调 onPick。
 */
@Composable
internal fun SettingsSearchPage(
    colors: CouiPageColors,
    dark: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    onPick: (SearchTarget) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val trimmed = query.trim()
    val results = remember(query) { searchSettings(query) }
    LaunchedEffect(Unit) {
        // 进入搜索页自动聚焦并弹输入法；个别机型没挂上焦点就静默跳过，不影响输入
        runCatching { focusRequester.requestFocus() }
    }
    val dividerIndent = CouiPageDefaults.rowPadding + CouiPageDefaults.iconSize + CouiPageDefaults.iconSpacing

    Scaffold(
        modifier = Modifier.fillMaxSize().background(colors.background),
        containerColor = colors.background,
        topBar = {
            TopAppBar(
                colors = CouiTopAppBarDefaults.colors(titleColor = colors.title, dark = dark),
                navigationIcon = {
                    TopAppBarButton(onClick = {
                        focusManager.clearFocus()
                        onBack()
                    }) {
                        SearchGlyph(
                            vector = CouiIcons.Filled.Back,
                            tint = colors.title,
                            modifier = Modifier.size(24.dp),
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    BasicText(
                        text = "搜索设置",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = CouiTopAppBarDefaults.titleTextStyle().copy(color = colors.title),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            SearchField(
                colors = colors,
                query = query,
                onQueryChange = onQueryChange,
                focusRequester = focusRequester,
                onSearch = { focusManager.clearFocus() },
            )
            when {
                trimmed.isEmpty() -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = CouiPageDefaults.groupSpacing),
                ) {
                    item(key = "hint") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp)) {
                            Text(text = "搜索设置", kind = CouiTextKind.ItemTitle, color = colors.title)
                            Text(
                                text = "按名称、说明、关键词或键名查找，多个词用空格分隔。例如「时钟」「WiFi」「网速」「sb_side_icons」。",
                                kind = CouiTextKind.ItemSummary,
                                color = colors.summary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    item(key = "categories") {
                        val counts = remember { SETTINGS_SEARCH_ENTRIES.groupingBy { it.target }.eachCount() }
                        Group(
                            title = "按分类浏览",
                            footer = "共收录 ${SETTINGS_SEARCH_ENTRIES.size} 项设置；点分类查看该页全部设置。",
                            colors = colors,
                        ) {
                            SearchTarget.entries.forEachIndexed { index, category ->
                                Item(
                                    onClick = { onQueryChange(category.label) },
                                    icon = {
                                        SearchGlyph(
                                            vector = searchTargetIcon(category),
                                            tint = colors.title,
                                            modifier = Modifier.size(CouiPageDefaults.iconSize),
                                        )
                                    },
                                    contentPadding = PaddingValues(
                                        horizontal = CouiPageDefaults.rowPadding,
                                        vertical = CouiPageDefaults.contentPadding,
                                    ),
                                    title = {
                                        Text(
                                            text = category.label,
                                            kind = CouiTextKind.ItemTitle,
                                            color = colors.title,
                                            textAlign = TextAlign.Start,
                                        )
                                    },
                                    trailing = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "${counts[category] ?: 0} 项",
                                                kind = CouiTextKind.ItemValue,
                                                color = colors.summary,
                                            )
                                            SearchGlyph(
                                                vector = CouiIcons.Filled.Next,
                                                tint = searchChevronTint(),
                                                modifier = Modifier
                                                    .padding(start = 4.dp)
                                                    .size(width = 12.dp, height = 24.dp),
                                            )
                                        }
                                    },
                                )
                                if (index != SearchTarget.entries.lastIndex) Divider(startIndent = dividerIndent)
                            }
                        }
                    }
                }
                results.isEmpty() -> Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp)) {
                    Text(text = "没有匹配的设置", kind = CouiTextKind.ItemTitle, color = colors.title)
                    Text(
                        text = "换个关键词试试，例如「时钟」「WiFi」「网速」或键名「sb_side_icons」；多个词可用空格分隔。",
                        kind = CouiTextKind.ItemSummary,
                        color = colors.summary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = CouiPageDefaults.groupSpacing),
                ) {
                    item(key = "count") {
                        Text(
                            text = "找到 ${results.size} 项设置",
                            kind = CouiTextKind.ItemSummary,
                            color = colors.summary,
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                        )
                    }
                    item(key = "results") {
                        Group(colors = colors) {
                            results.forEachIndexed { index, entry ->
                                SearchResultRow(
                                    entry = entry,
                                    colors = colors,
                                    onClick = {
                                        focusManager.clearFocus()
                                        onPick(entry.target)
                                    },
                                )
                                if (index != results.lastIndex) Divider(startIndent = dividerIndent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(
    colors: CouiPageColors,
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onSearch: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CouiPageDefaults.horizontalMargin, vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.title.copy(alpha = 0.06f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchGlyph(
                vector = CouiIcons.Outlined.Search,
                tint = colors.summary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(text = "搜索设置项、说明或关键词", kind = CouiTextKind.ItemSummary, color = colors.summary)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.title, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onQueryChange("") }
                        .semantics { contentDescription = "清除" },
                    contentAlignment = Alignment.Center,
                ) {
                    SearchGlyph(
                        vector = CouiIcons.Filled.Close,
                        tint = colors.summary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    entry: SearchEntry,
    colors: CouiPageColors,
    onClick: () -> Unit,
) {
    Item(
        onClick = onClick,
        icon = {
            SearchGlyph(
                vector = searchTargetIcon(entry.target),
                tint = colors.title,
                modifier = Modifier.size(CouiPageDefaults.iconSize),
            )
        },
        contentPadding = PaddingValues(
            horizontal = CouiPageDefaults.rowPadding,
            vertical = CouiPageDefaults.contentPadding,
        ),
        title = {
            Text(
                text = entry.title,
                kind = CouiTextKind.ItemTitle,
                color = colors.title,
                textAlign = TextAlign.Start,
            )
        },
        summary = {
            Text(
                text = entry.summary,
                kind = CouiTextKind.ItemSummary,
                color = colors.summary,
                textAlign = TextAlign.Start,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.target.label,
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    maxLines = 1,
                )
                SearchGlyph(
                    vector = CouiIcons.Filled.Next,
                    tint = searchChevronTint(),
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(width = 12.dp, height = 24.dp),
                )
            }
        },
    )
}
