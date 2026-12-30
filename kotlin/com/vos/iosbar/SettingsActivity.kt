/*
 * 约束简报（refactoring-ui Workflow B 第 1–3 步留痕，改动前先定rank）
 *
 * 内容排序：
 *   一级 = 当前页的分组卡片（行标题 ItemTitle 16sp/500）
 *   二级 = 分组标题 GroupTitle 12sp/500、行摘要 ItemSummary 13sp/400、行右数值 ItemValue 14sp/400
 *   三级 = 分组脚注 / 页面脚注 12sp/400
 *   每页只有一个主动作：主页无动作（只读）；功能页无动作（入口）；二级页 = 该功能的总开关行；设置页 = 重启系统界面
 *
 * 取值来源（全部来自 COUI，不自造）：
 *   字号字重 = CouiTextKind；间距 = CouiPageDefaults（horizontalMargin 16 / rowPadding 16 /
 *   contentPadding 10 / groupSpacing 16 / rowMinHeight 48 / iconSize 24）；颜色 = CouiPageDefaults.themeColors()
 *   行尾箭头 = 12×24dp，浅色 0x42000000 / 深色 0x4DFFFFFF（官方 Demo 数值）
 *   唯一写死颜色 = 破坏性确认按钮，日/夜各一套（destructiveActionColors）
 *
 * 结构顺序：先层级（页签 + 二级页）→ 布局（边距对齐）→ 字体 → 颜色 → 层次 → 图标与细节。
 */
package com.vos.iosbar

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.moyu.musiclocklyric.Keys
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import android.widget.ImageView
import com.joelau.notifyisland.NotifySettings
import androidx.compose.ui.unit.dp
import com.itos.coui.checkbox.Checkbox
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.CouiDialogActionColors
import com.itos.coui.dialog.CouiDialogActionStyle
import com.itos.coui.dialog.CouiDialogDefaults
import com.itos.coui.dialog.CouiDialogPlacement
import com.itos.coui.dialog.Dialog
import com.itos.coui.dialog.LoadingDialog
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.icons.CouiIcons
import com.itos.coui.input.CouiHapticFeedback
import com.itos.coui.input.performCouiHapticFeedback
import com.itos.coui.layout.CouiPageColors
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Footer
import com.itos.coui.layout.Group
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.ProvideCouiMenuBackdrop
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.itos.coui.menu.rememberCouiWindowBackdrop
import com.itos.coui.navigation.CouiNavigationBarAction
import com.itos.coui.navigation.CouiNavigationBarDefaults
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar
import com.itos.coui.scroll.couiVerticalScroll
import com.itos.coui.scroll.rememberCouiOverscrollEffect
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.search.SearchBar
import com.itos.coui.search.rememberCouiSearchBarState
import com.itos.coui.slider.Slider
import com.itos.coui.switch.Switch
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.CollapsingTopAppBar
import com.itos.coui.topappbar.TopAppBar
import com.itos.coui.topappbar.TopAppBarButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val MODE_LABELS = listOf(
    "空", "标题", "歌手", "专辑", "标题 - 歌手", "标题 + 歌手", "标题 + 歌手·专辑", "歌词（+下一句）",
)

private const val APP_NAME = "Vos"
private const val VERSION = "v4.74"
private const val DEVELOPER = "SeemlyShoe"
private const val PROFILE_URL = "https://www.coolapk.com/u/28510540"
private const val COOLAPK_URI = "coolmarket://u/28510540"

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        Remote.listen { }
        // 界面首帧就会读通知岛的设置（主页的开关状态），必须在 setContent 之前初始化，
        // 否则 NotifySettings.prefs() 还是 null，直接空指针崩。
        NotifySettings.init(this)
        setContent {
            CouiTheme(darkTheme = isSystemInDarkTheme()) {
                ProvideCouiMenuBackdrop { source ->
                    Box(Modifier.fillMaxSize().then(source)) {
                        Shell()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        NotifySettings.dispose()
        super.onDestroy()
    }

    /** 崩了留个栈：一份在应用外部文件目录，一份在 Download/DSH-Go/iOSBar（那边能直接读到）。 */
    private fun installCrashLog() = installCrashLog(this)
}

/** 两个 Activity 共用：崩了留个栈。 */
private fun installCrashLog(ctx: android.content.Context) {
    {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val text = "=== " + java.util.Date() + " thread=" + t.name + "\n" +
                android.util.Log.getStackTraceString(e) + "\n"
            runCatching {
                val dir = ctx.getExternalFilesDir(null)
                if (dir != null) java.io.File(dir, "crash.txt").appendText(text)
            }
            runCatching {
                val uri = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                ctx.contentResolver.delete(
                    uri,
                    android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    arrayOf("Vos-crash.txt"),
                )
                val cv = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "Vos-crash.txt")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/DSH-Go/iOSBar")
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                }
                val out = ctx.contentResolver.insert(uri, cv)
                if (out != null) ctx.contentResolver.openOutputStream(out)?.use { it.write(text.toByteArray()) }
            }
            prev?.uncaughtException(t, e)
        }
    }
}

/** 二级页宿主：独立 Activity，系统自带转场（和 COUI Demo 的 DemoSecondaryActivity 一样）。 */
class DetailActivity : ComponentActivity() {
    companion object {
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_FOCUS = "focus"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog(this)
        NotifySettings.init(this)
        val name = intent.getStringExtra(EXTRA_DETAIL)
        val detail = name?.let { runCatching { Detail.valueOf(it) }.getOrNull() }
        if (detail == null) {
            finish()
            return
        }
        val focus = intent.getStringExtra(EXTRA_FOCUS)
        setContent {
            CouiTheme(darkTheme = isSystemInDarkTheme()) {
                ProvideCouiMenuBackdrop { source ->
                    Box(Modifier.fillMaxSize().then(source)) {
                        DetailHost(detail, focus, onBack = { finish() })
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        NotifySettings.dispose()
        super.onDestroy()
    }
}

@Composable
private fun DetailHost(detail: Detail, focus: String?, onBack: () -> Unit) {
    val colors = CouiPageDefaults.themeColors()
    var ready by remember { mutableStateOf(Remote.ready()) }
    var appsOpen by rememberSaveable { mutableStateOf(false) }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        Remote.listen { ready = Remote.ready() }
        while (true) {
            Remote.refresh()
            ready = Remote.ready()
            delay(1000)
        }
    }
    if (editorOpen) {
        SevenEditorPage(colors = colors, onBack = { editorOpen = false })
    } else if (appsOpen) {
        NotifyAppsPage(colors = colors, onBack = { appsOpen = false })
    } else {
        DetailPage(
            detail = detail,
            colors = colors,
            ready = ready,
            focus = focus,
            onBack = onBack,
            onRestart = {},
            onOpenProfile = {},
            onOpenApps = { appsOpen = true },
            onResult = { _, _ -> },
        )
    }
}

private enum class Tab(val title: String) {
    Home("主页"),
    Features("功能"),
    Settings("设置"),
}

/** 二级页：功能入口与开源声明。 */
private enum class Detail(val title: String) {
    StatusBar("状态栏"),
    ControlCenter("控制中心"),
    Island("原子岛样式"),
    Lyrics("原子岛歌词"),
    NotifyIsland("原子岛通知"),
    MusicLock("音乐锁屏"),
    IosRecents("仿苹果后台"),
    Licenses("开源声明"),
}

/** 搜索结果跳转：二级页开对应 DetailActivity；工具 / 关于两组回到「设置」页签。 */
private fun searchDetail(target: SearchTarget): Detail? = when (target) {
    SearchTarget.StatusBar -> Detail.StatusBar
    SearchTarget.ControlCenter -> Detail.ControlCenter
    SearchTarget.Island -> Detail.Island
    SearchTarget.Lyrics -> Detail.Lyrics
    SearchTarget.Notify -> Detail.NotifyIsland
    SearchTarget.MusicLock -> Detail.MusicLock
    SearchTarget.IosRecents -> Detail.IosRecents
    SearchTarget.Licenses -> Detail.Licenses
    SearchTarget.Tools, SearchTarget.About -> null
}

@Composable
private fun Shell() {
    val colors = CouiPageDefaults.themeColors()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = isSystemInDarkTheme()
    val backdrop = rememberCouiWindowBackdrop()
    val material = remember(backdrop, dark) {
        if (CouiDialogDefaults.isMaterialSupported() && backdrop != null) {
            CouiDialogDefaults.material(dark)
        } else {
            null
        }
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val searchState = rememberCouiSearchBarState(tabs_searching(tab, searching))
    var restartAsk by remember { mutableStateOf(false) }
    var rootAsk by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String, String>?>(null) }

    // 跨进程状态：每秒取一次，界面只读展示（未连接时所有写入控件置灰，避免"翻了开关其实没写"）
    var ready by remember { mutableStateOf(Remote.ready()) }
    var barOn by remember { mutableStateOf(Remote.flag("enabled", true)) }
    var glassOn by remember { mutableStateOf(Remote.flag("island_glass_on", true)) }
    var lyricOn by remember { mutableStateOf(Remote.flag("island_lyric_on", true)) }
    // 原子岛通知：设置存在他们自己的远程偏好组里，状态靠 ping 广播回执
    var notifyOn by remember { mutableStateOf(NotifySettings.enabled()) }
    var statusTick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val listener = NotifySettings.StatusListener { statusTick++ }
        NotifySettings.addStatusListener(listener)
        onDispose { NotifySettings.removeStatusListener(listener) }
    }
    LaunchedEffect(Unit) {
        Remote.listen { ready = Remote.ready() }
        while (true) {
            Remote.refresh()
            ready = Remote.ready()
            barOn = Remote.flag("enabled", true)
            glassOn = Remote.flag("island_glass_on", true)
            lyricOn = Remote.flag("island_lyric_on", true)
            notifyOn = NotifySettings.enabled()
            delay(1000)
        }
    }

    val tabs = Tab.entries
    // 底栏图标：只有主页换成图标集里的房屋（未选中描边、选中填充）；
    // 功能用库里的四宫格、设置用库里的齿轮。
    val icons = listOf(
        ImageVector.vectorResource(R.drawable.ic_set_01_house) to
            ImageVector.vectorResource(R.drawable.ic_set_01_house_filled),
        CouiIcons.Filled.Grid to CouiIcons.Filled.Grid,
        CouiIcons.Outlined.Setting to CouiIcons.Filled.Setting,
    )

    val askRestart: () -> Unit = {
        if (!checking) {
            checking = true
            scope.launch {
                val ok = hasRoot()
                checking = false
                if (ok) restartAsk = true else rootAsk = true
            }
        }
    }
    // 二级页走独立 Activity（和 COUI Demo 的 DemoSecondaryActivity 一样）：系统自带转场，
    // 不在同一个 Activity 里同时组合两个页面，切换更顺。
    val openWithFocus: (Detail, String?) -> Unit = { d, focus ->
        val i = Intent(context, DetailActivity::class.java).putExtra(DetailActivity.EXTRA_DETAIL, d.name)
        if (!focus.isNullOrBlank()) i.putExtra(DetailActivity.EXTRA_FOCUS, focus)
        context.startActivity(i)
    }
    val open: (Detail) -> Unit = { d -> openWithFocus(d, null) }

    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }

    val scrollState = rememberScrollState()
    // 功能页搜索命中「工具/关于」设置项时要落到「设置」页签里的对应分组：等设置页重新布局两帧再滚过去
    var pendingSearchScroll by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(tab, pendingSearchScroll) {
        val mode = pendingSearchScroll ?: return@LaunchedEffect
        if (tab != 2) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        scrollState.scrollTo(if (mode == 1) scrollState.maxValue else 0)
        pendingSearchScroll = null
    }
    // 功能页搜索命中的设置项：二级页直接打开；工具/关于切到「设置」页签并滚到对应分组
    val openSetting: (SearchTarget, String) -> Unit = { target, focusTitle ->
        val detail = searchDetail(target)
        if (detail != null) {
            openWithFocus(detail, focusTitle)
        } else {
            searching = false
            query = ""
            pendingSearchScroll = if (target == SearchTarget.About) 1 else 0
            tab = 2
        }
    }
    val localDensity = LocalDensity.current
    val behavior = CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        canScroll = { scrollState.maxValue > 0 },
    )
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(behavior.nestedScrollConnection),
        containerColor = colors.background,
        topBar = {
            // 照官方 DemoApp 主页签：CollapsingTopAppBar 的标题是 String，由库自己画，
            // 展开/收起的字号动画都由库负责（LargeTopAppBar 的标题槽在这版拿不到展开样式）
            CollapsingTopAppBar(
                state = behavior.state,
                searchState = searchState,
                title = tabs[tab].title,
                color = colors.title,
                dark = dark,
            ) {
                if (tabs[tab] == Tab.Features) {
                    SearchBar(
                        state = searchState,
                        query = query,
                        onQueryChange = { query = it },
                        onExpandedChange = { searching = it; if (!it) query = "" },
                        onSearch = {},
                        placeholder = "搜索功能或设置",
                        cancelText = "取消",
                        clearDescription = "清除",
                        dark = dark,
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar(
                items = tabs.mapIndexed { i, t ->
                    CouiNavigationItem(t.title, icons[i].first, icons[i].second)
                },
                selectedIndex = tab,
                visible = true,
                rightAction = CouiNavigationBarAction(
                    icon = CouiIcons.Outlined.WandSpark,
                    contentDescription = "重启系统界面",
                    onClick = { askRestart() },
                    visible = true,
                    style = CouiNavigationBarDefaults.coloredActionStyle(),
                ),
                onSelection = { next ->
                    if (next != Tab.Features.ordinal) {
                        searching = false
                        query = ""
                    }
                    tab = next
                },
            )
        },
    ) { padding ->
        val contentPadding = remember(behavior, padding, localDensity) {
            behavior.state.contentPadding(padding, localDensity)
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .couiVerticalScroll(scrollState, overscrollEffect = rememberCouiOverscrollEffect())
                .padding(contentPadding)
                .consumeWindowInsets(padding)
                .padding(bottom = CouiPageDefaults.groupSpacing),
        ) {
            if (!ready && tabs[tab] != Tab.Home) NotConnectedCard(colors)
            when (tabs[tab]) {
                Tab.Home -> HomePage(
                    colors = colors,
                    ready = ready,
                    barOn = barOn,
                    glassOn = glassOn,
                    lyricOn = lyricOn,
                    notifyOn = notifyOn,
                    statusTick = statusTick,
                    onRefreshNotify = { NotifySettings.refresh() },
                    onOpen = open,
                )
                Tab.Features -> FeaturesPage(
                    colors = colors,
                    query = query,
                    onOpen = open,
                    onOpenSetting = openSetting,
                )
                Tab.Settings -> SettingsPage(
                    colors = colors,
                    ready = ready,
                    checking = checking,
                    onRestart = askRestart,
                    onOpenProfile = { openProfile(context) },
                    onOpenLicenses = { open(Detail.Licenses) },
                    onResult = { title, message -> result = title to message },
                )
            }
        }
    }

    // 已授权 root：居中确认
    Dialog(
        visible = restartAsk,
        onDismissRequest = { restartAsk = false },
        placement = CouiDialogPlacement.Center,
        title = "重启系统界面？",
        message = "只重启状态栏所在的系统界面，不是重启手机，也不会清除任何数据。屏幕会闪一下，几秒后自动恢复。",
        confirmAction = CouiDialogAction(
            text = "重启",
            onClick = {
                restartAsk = false
                restartSystemUi()
            },
            style = CouiDialogActionStyle.Primary,
            colors = destructiveActionColors(dark),
        ),
        dismissAction = CouiDialogAction(text = "取消", onClick = { restartAsk = false }),
        material = material,
        backdrop = backdrop,
    )

    // 没有 root：底部确认
    Dialog(
        visible = rootAsk,
        onDismissRequest = { rootAsk = false },
        placement = CouiDialogPlacement.Bottom,
        title = "需要 root 权限",
        message = "重启系统界面（不是重启手机）需要超级用户权限。请在 KernelSU、Magisk 或 APatch 里给「$APP_NAME」授权后重试。",
        confirmAction = CouiDialogAction(text = "知道了", onClick = { rootAsk = false }),
        material = material,
        backdrop = backdrop,
    )

    // 备份/恢复/导出/隐藏图标的结果：成功与失败用标题区分，不再靠平台 Toast
    val shown = result
    Dialog(
        visible = shown != null,
        onDismissRequest = { result = null },
        placement = CouiDialogPlacement.Center,
        title = shown?.first ?: "",
        message = shown?.second ?: "",
        confirmAction = CouiDialogAction(text = "知道了", onClick = { result = null }),
        material = material,
        backdrop = backdrop,
    )

    LoadingDialog(
        visible = checking,
        message = "正在检查 root 权限…",
        material = material,
        backdrop = backdrop,
    )
}

// ---------- 通用行（照官方 DemoPreferenceRows 写法） ----------

/** 图标：alpha24 没有公开的 COUI Icon 组件，用 foundation Image 画，矢量路径是纯黑所以必须显式染色。 */
@Composable
private fun Glyph(
    vector: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Image(
        imageVector = vector,
        contentDescription = contentDescription,
        modifier = modifier,
        // tint 为 Unspecified 时不能套 colorFilter：ColorFilter.tint(未指定色) 会把图标染成全透明
        colorFilter = if (tint == Color.Unspecified) null else ColorFilter.tint(tint),
    )
}

@Composable
private fun chevronTint(): Color = Color(if (CouiTheme.isDark) 0x4DFFFFFF else 0x42000000)

/** 搜索跳转：详情页用 LocalFocusTitle 找到对应行并滚动；行通过 LocalFocusReporter 上报 rootY。 */
private val LocalFocusTitle = compositionLocalOf<String?> { null }
private val LocalFocusReporter = compositionLocalOf<((String, Int, Boolean) -> Unit)?> { null }

/** 行骨架：标题/摘要/尾部三槽，禁用时文字手动切 colors.disabled（库只控点击反馈）。 */
@Composable
private fun RowScaffold(
    modifier: Modifier = Modifier,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = CouiPageDefaults.rowPadding,
        vertical = CouiPageDefaults.contentPadding,
    ),
    trailing: @Composable () -> Unit = {},
) {
    val colors = CouiPageDefaults.themeColors()
    val focusTitle = LocalFocusTitle.current
    val focusReporter = LocalFocusReporter.current
    val focusNeedle = focusTitle?.trim().orEmpty()
    val focusModifier = if (focusNeedle.isEmpty() || focusReporter == null) Modifier else Modifier.onGloballyPositioned { coords ->
        val row = title.trim()
        if (row.isNotEmpty()) {
            val rep = focusReporter
            if (row.equals(focusNeedle, ignoreCase = true)) {
                rep(title, coords.positionInRoot().y.toInt(), true)
            } else if (row.contains(focusNeedle, ignoreCase = true) || focusNeedle.contains(row, ignoreCase = true)) {
                rep(title, coords.positionInRoot().y.toInt(), false)
            }
        }
    }
    Item(
        modifier = modifier.then(focusModifier),
        icon = icon,
        onClick = onClick,
        enabled = enabled,
        contentPadding = contentPadding,
        title = {
            Text(
                text = title,
                kind = CouiTextKind.ItemTitle,
                color = if (enabled) colors.title else colors.disabled,
                textAlign = TextAlign.Start,
            )
        },
        summary = summary?.takeIf { it.isNotEmpty() }?.let { text ->
            @Composable {
                Text(
                    text = text,
                    kind = CouiTextKind.ItemSummary,
                    color = if (enabled) colors.summary else colors.disabled,
                    textAlign = TextAlign.Start,
                )
            }
        },
        trailing = trailing,
    )
}

/** 整行开关：行负责点击与语义，滑块只保留拖动，两者共用同一个 interactionSource。 */
@Composable
private fun SwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val dark = CouiTheme.isDark
    val view = LocalView.current
    val source = remember { MutableInteractionSource() }
    RowScaffold(
        modifier = Modifier
            .couiButtonFeedback(dark, source, enabled, list = true)
            .toggleable(checked, source, null, enabled, Role.Switch) { target ->
                view.performCouiHapticFeedback(CouiHapticFeedback.Switch)
                onChange(target)
            },
        title = title,
        summary = summary,
        enabled = enabled,
    ) {
        Switch(
            modifier = Modifier.padding(start = 16.dp),
            checked = checked,
            onCheckedChange = null,
            dark = dark,
            enabled = enabled,
            interactionSource = source,
            onDragCheckedChange = onChange,
        )
    }
}

/** 行尾数值：官方写法——最大 162dp、末尾对齐、最多两行省略、颜色用 summary。 */
@Composable
private fun RowValue(
    text: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    maxWidth: androidx.compose.ui.unit.Dp = 162.dp,
) {
    val colors = CouiPageDefaults.themeColors()
    Text(
        text = text,
        kind = CouiTextKind.ItemValue,
        color = if (enabled) colors.summary else colors.disabled,
        textAlign = TextAlign.End,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.widthIn(max = maxWidth).padding(start = 16.dp),
    )
}

@Composable
private fun RowChevron(enabled: Boolean = true) {
    Glyph(
        vector = CouiIcons.Filled.Next,
        tint = if (enabled) chevronTint() else CouiPageDefaults.themeColors().disabled,
        modifier = Modifier.padding(start = 4.dp).size(width = 12.dp, height = 24.dp),
    )
}

/** 行尾只有右箭头，点了进下一级或执行动作。 */
@Composable
private fun LinkRow(
    title: String,
    summary: String?,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    minHeight: androidx.compose.ui.unit.Dp? = null,
    onClick: () -> Unit,
) {
    RowScaffold(
        modifier = if (minHeight != null) Modifier.heightIn(min = minHeight) else Modifier,
        title = title,
        summary = summary,
        enabled = enabled,
        icon = icon,
        onClick = onClick,
    ) {
        RowChevron(enabled)
    }
}

/** 左标题 · 右值的纯信息行（没有 onClick 就不画箭头）。 */
@Composable
private fun InfoRow(title: String, value: String, enabled: Boolean = true) {
    RowScaffold(title = title, enabled = enabled) {
        RowValue(value, enabled)
    }
}

/** 行尾显示当前值的菜单行。 */
@Composable
private fun <T> PickerRow(
    title: String,
    summary: String? = null,
    valueText: String,
    items: List<CouiMenuItem<T>>,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    val anchor = rememberCouiMenuAnchor()
    val dark = CouiTheme.isDark
    val source = remember { MutableInteractionSource() }
    var expanded by remember { mutableStateOf(false) }
    Box {
        RowScaffold(
            modifier = Modifier
                .couiMenuAnchor(anchor)
                .couiButtonFeedback(dark, source, enabled, list = true, hoverLocked = expanded)
                .clickable(source, null, enabled, role = Role.Button) { anchor.open { expanded = true } },
            title = title,
            summary = summary,
            enabled = enabled,
        ) {
            RowValue(valueText, enabled)
            Glyph(
                vector = CouiIcons.Outlined.Popup,
                tint = if (enabled) chevronTint() else CouiPageDefaults.themeColors().disabled,
                modifier = Modifier.padding(start = 4.dp).size(width = 14.dp, height = 24.dp),
            )
        }
        Menu(
            anchor = anchor,
            expanded = expanded,
            onDismissRequest = { expanded = false },
            items = items,
            onItemClick = { item ->
                expanded = false
                onSelect(item.value)
            },
            showSelectionCheckmark = true,
        )
    }
}

/**
 * 滑块块：标题行 + 滑块。行右数值就是「恢复默认」入口，
 * 用第三档动作处理：可点、有 role、有无障碍描述、热区拉开。
 */
@Composable
private fun SliderBlock(
    title: String,
    summary: String? = null,
    valueText: String,
    pos: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit,
    onReset: () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    RowScaffold(title = title, summary = summary, enabled = enabled) {
        Text(
            text = valueText,
            kind = CouiTextKind.ItemValue,
            color = if (enabled) colors.summary else colors.disabled,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier
                .padding(start = 16.dp)
                .clickable(enabled = enabled, onClickLabel = "恢复默认", role = Role.Button) { onReset() }
                .semantics { contentDescription = "恢复默认" }
                .padding(vertical = 12.dp),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CouiPageDefaults.rowPadding)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Slider(
            modifier = Modifier.weight(1f).semantics { contentDescription = title },
            value = pos,
            onValueChange = onChange,
            dark = CouiTheme.isDark,
            enabled = enabled,
            shape = CouiCapsuleShape,
            valueRange = range,
            steps = steps,
            showTickMarks = false,
            onValueChangeFinished = onFinish,
        )
    }
}

@Composable
private fun NotConnectedCard(colors: CouiPageColors) {
    Group(colors = colors) {
        RowScaffold(
            title = "未连接到 LSPosed",
            summary = "当前设置不会生效，框架服务接上后自动恢复。",
        )
    }
}

private fun destructiveActionColors(dark: Boolean): CouiDialogActionColors =
    if (dark) {
        // 深色：surface = destructive(#FF6C61) 16% 压 #1E1E1E，content = destructive → 4.70:1
        CouiDialogActionColors(
            surface = Color(0xFF422A29),
            content = Color(0xFFFF6C61),
            disabledSurface = Color(0xFF2E2E2E),
            disabledContent = Color(0xFF757575),
        )
    } else {
        CouiDialogActionColors(
            surface = Color(0xFFFFD9D9),
            content = Color(0xFFB3261E),
            disabledSurface = Color(0xFFF3E4E3),
            disabledContent = Color(0xFF9E9E9E),
        )
    }

// ---------- 主页（只读） ----------

// ---------- 原子岛通知 ----------
@Composable
private fun NotifyDetail(colors: CouiPageColors, ready: Boolean, onOpenApps: () -> Unit) {
    var enabled by remember { mutableStateOf(NotifySettings.enabled()) }
    var scopeCount by remember { mutableIntStateOf(NotifySettings.scopePackages().size) }
    var leftDisplay by remember { mutableStateOf(NotifySettings.leftDisplay()) }
    var rightDisplay by remember { mutableStateOf(NotifySettings.rightDisplay()) }
    var showCount by remember { mutableStateOf(NotifySettings.showCount()) }
    var wide by remember { mutableStateOf(NotifySettings.wide()) }
    var wideWidth by remember { mutableFloatStateOf(NotifySettings.wideWidth().toFloat()) }
    var downloadIsland by remember { mutableStateOf(NotifySettings.downloadIsland()) }
    var downloadStyle by remember { mutableStateOf(NotifySettings.downloadStyle()) }
    var customBg by remember { mutableStateOf(NotifySettings.customBg()) }
    var callIsland by remember { mutableStateOf(NotifySettings.callIsland()) }
    var callAvatar by remember { mutableStateOf(NotifySettings.callContactAvatar()) }
    var callAll by remember { mutableStateOf(NotifySettings.callIslandAll()) }
    var settle by remember { mutableFloatStateOf(NotifySettings.callSettleMs().toFloat()) }
    var pickup by remember { mutableStateOf(NotifySettings.pickupCode()) }
    var charging by remember { mutableStateOf(NotifySettings.chargingPinned()) }
    var permanent by remember { mutableStateOf(NotifySettings.permanent()) }
    var seconds by remember { mutableFloatStateOf(NotifySettings.showSeconds().toFloat()) }

    Group(colors = colors) {
        SwitchRow("原子岛通知", "让选中应用的消息显示在原子岛", enabled, ready) { v ->
            NotifySettings.setEnabled(v)
            enabled = v
        }
    }

    Group(title = "消息岛 · 内容", colors = colors) {
        LinkRow(
            title = "选择应用",
            summary = "已选择 $scopeCount 个应用",
            enabled = ready,
            onClick = onOpenApps,
        )
        Divider()
        PickerRow(
            title = "左侧显示",
            summary = "优先显示联系人头像，取不到时退回应用图标",
            valueText = if (leftDisplay == "avatar") "联系人头像" else "应用图标",
            items = listOf(
                CouiMenuItem(value = "avatar", text = "联系人头像", selected = leftDisplay == "avatar"),
                CouiMenuItem(value = "icon", text = "应用图标", selected = leftDisplay != "avatar"),
            ),
            enabled = ready,
        ) { v ->
            NotifySettings.setLeftDisplay(v)
            leftDisplay = v
        }
        Divider()
        PickerRow(
            title = "右侧显示",
            summary = "选消息内容时，联系人名字自动放到左侧",
            valueText = if (rightDisplay == "content") "消息内容" else "联系人名字",
            items = listOf(
                CouiMenuItem(value = "name", text = "联系人名字", selected = rightDisplay != "content"),
                CouiMenuItem(value = "content", text = "消息内容", selected = rightDisplay == "content"),
            ),
            enabled = ready,
        ) { v ->
            NotifySettings.setRightDisplay(v)
            rightDisplay = v
        }
        Divider()
        SwitchRow("未读数量", "在消息岛右侧显示消息数量", showCount, ready) { v ->
            NotifySettings.setShowCount(v)
            showCount = v
        }
        Divider()
        SwitchRow("固定原子岛长度", "使用固定的胶囊尺寸，关闭后按内容自动适应；超出可用宽度的文字滚动显示", wide, ready) { v ->
            NotifySettings.setWide(v)
            wide = v
        }
        if (wide) {
            Divider()
            SliderBlock(
                title = "原子岛宽度",
                summary = "固定胶囊宽度 38%–60%（最低对齐官方音乐岛，最高 60%）；双岛整体共用该上限",
                valueText = "${Math.round(wideWidth / 1260f * 100f)}%",
                pos = wideWidth,
                range = 476f..756f,
                steps = 69,
                enabled = ready && wide,
                onChange = { wideWidth = it },
                onFinish = { NotifySettings.setWideWidth(wideWidth.roundToInt()) },
                onReset = { wideWidth = 476f; NotifySettings.setWideWidth(476) },
            )
        }
    }

    Group(title = "下载岛", colors = colors) {
        SwitchRow("下载岛", "选中应用正在下载时，在原子岛显示下载进度；下载期间普通消息暂缓，结束后恢复", downloadIsland, ready) { v ->
            NotifySettings.setDownloadIsland(v)
            downloadIsland = v
        }
        Divider()
        PickerRow(
            title = "显示样式",
            summary = "右侧只显示圆环进度，或只显示百分比进度",
            valueText = if (downloadStyle == "percent") "只显示百分比" else "只显示圆环",
            items = listOf(
                CouiMenuItem(value = "ring", text = "只显示圆环", selected = downloadStyle != "percent"),
                CouiMenuItem(value = "percent", text = "只显示百分比", selected = downloadStyle == "percent"),
            ),
            enabled = ready && downloadIsland,
        ) { v ->
            NotifySettings.setDownloadStyle(v)
            downloadStyle = v
        }
    }

    Group(title = "消息岛 · 外观", colors = colors) {
        SwitchRow("自定义原子岛背景", "开启后胶囊按发送人头像或应用图标的环境色绘制，展开卡片沿用取色渐变；关闭后完全使用系统原生原子岛背景", customBg, ready) { v ->
            NotifySettings.setCustomBg(v)
            customBg = v
        }
    }

    Group(title = "通话岛", colors = colors) {
        SwitchRow("通话上岛", "语音或视频通话时，左侧显示联系人与头像、右侧实时显示通话时长，通话结束自动撤岛", callIsland, ready) { v ->
            NotifySettings.setCallIsland(v)
            callIsland = v
        }
        Divider()
        SwitchRow("显示联系人头像", "优先使用通话通知带出的联系人头像，取不到时退回应用图标；关闭后始终显示应用图标", callAvatar, ready && callIsland) { v ->
            NotifySettings.setCallContactAvatar(v)
            callAvatar = v
        }
        Divider()
        SwitchRow("所有应用通话上岛", "除系统电话外，任何占用语音通话通道的应用都会上岛；关闭后仅微信、QQ、TIM 上岛", callAll, ready && callIsland) { v ->
            NotifySettings.setCallIslandAll(v)
            callAll = v
        }
        Divider()
        SliderBlock(
            title = "计时延迟",
            summary = "对方接听后延迟多久才开始计时，调大可让两端显示对齐",
            valueText = "${settle.roundToInt()} 毫秒",
            pos = settle,
            range = 0f..800f,
            steps = 15,
            enabled = ready && callIsland,
            onChange = { settle = it },
            onFinish = { NotifySettings.setCallSettleMs(settle.roundToInt()) },
            onReset = { settle = 300f; NotifySettings.setCallSettleMs(300) },
        )
    }

    Group(title = "取件码岛", colors = colors) {
        SwitchRow("自动识别取件码", "识别到取件码后常驻原子岛；点开卡片可复制或标记已取件，48 小时后自动消失", pickup, ready) { v ->
            NotifySettings.setPickupCode(v)
            pickup = v
        }
    }

    Group(title = "充电岛", colors = colors) {
        SwitchRow("充电常驻", "充电时在原子岛紧凑胶囊显示电量与快充状态，点击展开充电卡片；关闭后不介入系统充电岛", charging, ready) { v ->
            NotifySettings.setChargingPinned(v)
            charging = v
        }
    }

    Group(title = "停留与消失", colors = colors) {
        SwitchRow("消息常驻", "保留至点击、关闭或原通知移除", permanent, ready) { v ->
            NotifySettings.setPermanent(v)
            permanent = v
        }
        Divider()
        SliderBlock(
            title = "停留时间",
            valueText = "${seconds.roundToInt()} 秒",
            pos = seconds,
            range = 3f..30f,
            steps = 26,
            enabled = ready && !permanent,
            onChange = { seconds = it },
            onFinish = { NotifySettings.setShowSeconds(seconds.roundToInt()) },
            onReset = { seconds = 8f; NotifySettings.setShowSeconds(8) },
        )
    }

    Footer(
        text = "仅在本机处理通知。首次启用：在 LSPosed 勾选系统界面与系统界面组件后重启手机。",
        color = colors.summary,
    )
}

/** 选择应用：搜索 + 全选/反选 + 勾选列表，勾选即时生效。 */
@Composable
private fun NotifyAppsPage(colors: CouiPageColors, onBack: () -> Unit) {
    BackHandler(enabled = true) { onBack() }
    val dark = CouiTheme.isDark
    var apps by remember { mutableStateOf<List<NotifySettings.AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(NotifySettings.scopePackages()) }
    LaunchedEffect(Unit) {
        NotifySettings.loadApps { list ->
            apps = list
            loading = false
        }
    }
    val shown = remember(apps, query) {
        val q = query.trim()
        if (q.isEmpty()) apps else apps.filter { it.label.contains(q, true) || it.pkg.contains(q, true) }
    }
    val toggle: (String, Boolean) -> Unit = { pkg, on ->
        val next = selected.toMutableSet()
        if (on) next.add(pkg) else next.remove(pkg)
        selected = next
        NotifySettings.setScopePackages(next)
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().background(colors.background),
        containerColor = colors.background,
        topBar = {
            TopAppBar(
                colors = CouiTopAppBarDefaults.colors(titleColor = colors.title, dark = dark),
                navigationIcon = {
                    TopAppBarButton(onClick = onBack) {
                        Glyph(
                            vector = CouiIcons.Filled.Back,
                            tint = colors.title,
                            modifier = Modifier.size(24.dp),
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    BasicText(
                        text = "选择应用",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = CouiTopAppBarDefaults.titleTextStyle().copy(color = colors.title),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            // COUI 的 SearchBar 必须在顶栏作用域里用（独立用会抛「搜索需要显式 backdrop 或独立的顶栏作用域」），
            // 这里用 foundation 的输入框自己搭一个，样式跟我们的行保持一致
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CouiPageDefaults.rowPadding)
                    .padding(top = 8.dp, bottom = 4.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(colors.title.copy(alpha = 0.06f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(text = "搜索应用名称或包名", kind = CouiTextKind.ItemSummary, color = colors.summary)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.title, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Group(colors = colors) {
                LinkRow(
                    title = "全选",
                    summary = "把当前列表里的应用都选上",
                    enabled = shown.isNotEmpty(),
                    onClick = { shown.forEach { toggle(it.pkg, true) } },
                )
                Divider()
                LinkRow(
                    title = "反选",
                    summary = "把当前列表里的选择反过来",
                    enabled = shown.isNotEmpty(),
                    onClick = { shown.forEach { toggle(it.pkg, !selected.contains(it.pkg)) } },
                )
            }
            if (loading) {
                Text(
                    text = "正在读取应用列表…",
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
                )
            } else {
                Text(
                    text = "当前列表 ${shown.size} 项",
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                )
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(shown, key = { it.pkg }) { app ->
                        val checked = selected.contains(app.pkg)
                        val source = remember { MutableInteractionSource() }
                        RowScaffold(
                            modifier = Modifier
                                .couiButtonFeedback(dark, source, true, list = true)
                                .toggleable(checked, source, null, true, Role.Checkbox) { toggle(app.pkg, it) },
                            title = app.label,
                            summary = app.pkg,
                            icon = {
                                AndroidView(
                                    modifier = Modifier.size(32.dp),
                                    factory = { ctx ->
                                        ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                                    },
                                    update = { it.setImageDrawable(app.icon) },
                                )
                            },
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = true,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                        Divider()
                    }
                }
            }
        }
    }
}

/** 运行状态行：左边一个 8dp 圆点（绿=正常），右边是状态文字。 */
@Composable
private fun StatusRow(title: String, value: String, ok: Boolean) {
    val colors = CouiPageDefaults.themeColors()
    // 状态文字长短不一（短的四个字，长的二十多个），放右边会被挤成两行还右边对齐；
    // 放到标题下面当说明，宽度随内容走。
    RowScaffold(
        title = title,
        summary = value,
        icon = {
            Box(
                modifier = Modifier.size(8.dp).clip(CircleShape)
                    .background(if (ok) colors.accent else colors.disabled)
            )
        },
    )
}

@Composable
private fun HomePage(
    colors: CouiPageColors,
    ready: Boolean,
    barOn: Boolean,
    glassOn: Boolean,
    lyricOn: Boolean,
    notifyOn: Boolean,
    statusTick: Int,
    onRefreshNotify: () -> Unit,
    onOpen: (Detail) -> Unit,
) {
    Group(colors = colors) {
        Item(
            contentPadding = PaddingValues(horizontal = CouiPageDefaults.rowPadding, vertical = 20.dp),
            title = {
                Text(
                    text = if (ready) "已连接" else "尚未相连",
                    kind = CouiTextKind.TopBar,
                    color = colors.title,
                )
            },
            summary = {
                Text(
                    text = if (ready) "框架服务已接上，设置会立即生效。" else "框架服务还没接上，稍候再看一眼。",
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                )
            },
            trailing = {
                Box(
                    modifier = Modifier.size(48.dp).clip(CircleShape).background(colors.background),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        vector = CouiIcons.Outlined.CloudLink,
                        tint = if (ready) colors.accent else colors.disabled,
                        modifier = Modifier.size(24.dp),
                    )
                }
            },
        )
    }

    Group(title = "运行状态", colors = colors) {
        StatusRow("模块", remember(statusTick) { NotifySettings.moduleText() }, remember(statusTick) { NotifySettings.serviceReady() })
        Divider()
        StatusRow("采集", remember(statusTick) { NotifySettings.sourceText() }, remember(statusTick) { NotifySettings.sourceOk() })
        Divider()
        StatusRow("显示", remember(statusTick) { NotifySettings.islandText() }, remember(statusTick) { NotifySettings.islandOk() })
        Divider()
        // 刷新是动作不是跳转，不画箭头
        RowScaffold(title = "刷新状态", enabled = ready, onClick = onRefreshNotify)
    }

    Group(title = "功能状态", colors = colors) {
        RowScaffold(title = "仿 iOS 状态栏", onClick = { onOpen(Detail.StatusBar) }) {
            RowValue(if (barOn) "已开启" else "已关闭")
            RowChevron()
        }
        Divider()
        RowScaffold(title = "原子岛样式", onClick = { onOpen(Detail.Island) }) {
            RowValue(if (glassOn) "已开启" else "已关闭")
            RowChevron()
        }
        Divider()
        RowScaffold(title = "原子岛歌词", onClick = { onOpen(Detail.Lyrics) }) {
            RowValue(if (lyricOn) "已开启" else "已关闭")
            RowChevron()
        }
        Divider()
        RowScaffold(title = "原子岛通知", onClick = { onOpen(Detail.NotifyIsland) }) {
            RowValue(if (notifyOn) "已开启" else "已关闭")
            RowChevron()
        }
    }

    Footer(
        text = "LSPosed 作用域勾选「系统界面」和「vivo 系统界面插件」。",
        color = colors.summary,
    )
}

// ---------- 功能（入口列表） ----------

private data class FeatureEntry(
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val detail: Detail,
)

/** 功能页入口与说明；主页功能状态仍用固定四行。 */
@Composable
private fun featureEntries(): List<FeatureEntry> = listOf(
    FeatureEntry(
        "状态栏",
        "时钟、两行时间、图标与间距",
        CouiIcons.Filled.Battery,
        Detail.StatusBar,
    ),
    FeatureEntry(
        "原子岛样式",
        "玻璃材质、形状跟随与高级参数",
        ImageVector.vectorResource(R.drawable.ic_ui_island),
        Detail.Island,
    ),
    FeatureEntry(
        "原子岛歌词",
        "左右显示、版式、滚动与动画",
        ImageVector.vectorResource(R.drawable.ic_ui_lyrics),
        Detail.Lyrics,
    ),
    FeatureEntry(
        "原子岛通知",
        "消息、取件码、通话与充电上岛",
        CouiIcons.Filled.Bell,
        Detail.NotifyIsland,
    ),
    FeatureEntry(
        "仿苹果后台",
        "iOS 风格多任务：藏清除栏、扁平层叠、大圆角",
        ImageVector.vectorResource(R.drawable.ic_set_13_rings),
        Detail.IosRecents,
    ),
    FeatureEntry(
        "音乐锁屏",
        "锁屏大封面全屏模糊 + 逐字歌词",
        ImageVector.vectorResource(R.drawable.ic_set_20_lock),
        Detail.MusicLock,
    ),
)

/** 功能页搜索是否展开：只有「功能」页签有搜索。 */
private fun tabs_searching(tab: Int, searching: Boolean): Boolean = tab == 1 && searching

@Composable
private fun FeaturesPage(
    colors: CouiPageColors,
    query: String,
    onOpen: (Detail) -> Unit,
    onOpenSetting: (SearchTarget, String) -> Unit,
) {
    // 状态栏用库里自带的电池；原子岛与歌词用自绘线稿（同一套规格：1.75 线宽、圆头端点、无填充）
    val entries = featureEntries()
    val needle = query.trim()
    val matches = entries.filter {
        needle.isEmpty() ||
            it.title.contains(needle, ignoreCase = true) ||
            it.summary.contains(needle, ignoreCase = true)
    }
    val settingMatches = remember(query) { searchSettings(query) }
    if (matches.isEmpty() && settingMatches.isEmpty()) {
        // 空态：说清发生了什么 + 下一步
        Column(Modifier.fillMaxWidth().padding(32.dp)) {
            Text(text = "没有匹配的功能或设置", kind = CouiTextKind.ItemTitle, color = colors.title)
            Text(
                text = "换个关键词试试，例如「原子岛歌词」「两行时间」「VPN」，或设置项名称。",
                kind = CouiTextKind.ItemSummary,
                color = colors.summary,
            )
        }
        return
    }
    // 照官方 DemoCatalog：入口行带 24dp 前置图标（不染色）、行最小高度 52dp、
    // 分隔线缩进到标题起始边（rowPadding + iconSize + iconSpacing）。
    val dividerIndent = CouiPageDefaults.rowPadding + CouiPageDefaults.iconSize + CouiPageDefaults.iconSpacing
    if (matches.isNotEmpty()) {
        Group(colors = colors) {
            matches.forEachIndexed { index, entry ->
                LinkRow(
                    title = entry.title,
                    summary = entry.summary,
                    icon = {
                        // 统一用 colors.title 染色（浅色近黑、深色近白）
                        Glyph(
                            vector = entry.icon,
                            tint = colors.title,
                            modifier = Modifier.size(CouiPageDefaults.iconSize),
                        )
                    },
                    minHeight = 52.dp,
                    onClick = { onOpen(entry.detail) },
                )
                if (index != matches.lastIndex) Divider(startIndent = dividerIndent)
            }
        }
    }
    // 功能结果下方直接列出设置索引命中项（与功能页同一个搜索框，不再另设搜索入口）
    if (settingMatches.isNotEmpty()) {
        Group(title = "设置项", colors = colors) {
            settingMatches.forEachIndexed { index, entry ->
                RowScaffold(
                    modifier = Modifier.heightIn(min = 52.dp),
                    title = entry.title,
                    summary = entry.summary,
                    icon = {
                        Glyph(
                            vector = searchTargetIcon(entry.target),
                            tint = colors.title,
                            modifier = Modifier.size(CouiPageDefaults.iconSize),
                        )
                    },
                    onClick = { onOpenSetting(entry.target, entry.title) },
                ) {
                    RowValue(entry.target.label)
                    RowChevron()
                }
                if (index != settingMatches.lastIndex) Divider(startIndent = dividerIndent)
            }
        }
    }
    // 搜索结果多时最后几条不能被底部导航/FAB 盖住（留出可点区域）
    if (needle.isNotEmpty()) {
        Spacer(Modifier.height(120.dp))
    }
}

// ---------- 控制中心（对接真实系统控制中心） ----------

/**
 * 控制中心设置页：在真实系统控制中心（原生 QS + 音乐卡片 + 七合一 + 右侧工具栏）基础上定制。
 *
 * 本地 SharedPreferences("settings") 管总开关 qs_custom_v2 + 右侧工具栏 qs_toolbar +
 * 七合一磁贴 qs_seven_on + iOS 互动效果 ios_interaction + 音乐卡片定制 music_card_custom，
 * 以及七合一编辑写入的 qs_seven_order / qs_seven_disc_colors。
 * 参考控制中心类经 CcSettingsProvider（authority com.vos.iosbar.controlcenter.set）读取
 * 本应用本地 SharedPreferences("settings")，所以这里直接读写同一份本地偏好（不走 Remote/config 组）。
 * 已不再提供控制中心样式切换；cc_style 等旧键仍保留在偏好与 provider 中供兼容读取。
 */
@Composable
private fun ControlCenterDetail(colors: CouiPageColors, ready: Boolean) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var custom by remember { mutableStateOf(prefs.getBoolean("qs_custom_v2", true)) }
    var toolbar by remember { mutableStateOf(prefs.getBoolean("qs_toolbar", true)) }
    var sevenOn by remember { mutableStateOf(prefs.getBoolean("qs_seven_on", true)) }
    var ios by remember { mutableStateOf(prefs.getBoolean("ios_interaction", true)) }
    var music by remember { mutableStateOf(prefs.getBoolean("music_card_custom", false)) }
    var nativeGlass by remember { mutableStateOf(Remote.flag("cc_native_glass", true)) }
    var nativeReorder by remember { mutableStateOf(Remote.flag("cc_native_reorder", true)) }
    var nativeHeaderGlass by remember { mutableStateOf(Remote.flag("cc_native_header_glass", true)) }
    var glassStyle by remember { mutableIntStateOf(Remote.number("cc_glass_style", 0, 0, 2)) }
    var glassRadius by remember { mutableFloatStateOf(Remote.number("cc_glass_radius", 22, 16, 30).toFloat()) }
    var glassHideLabels by remember { mutableStateOf(Remote.flag("cc_glass_hide_labels", false)) }

    Group(colors = colors) {
        SwitchRow(
            "控制中心定制",
            "在系统控制中心基础上定制工具栏、音乐卡片与七合一；关闭后恢复系统默认控制中心（仍显示仿 iOS 状态栏）",
            custom,
            ready,
        ) { v ->
            prefs.edit().putBoolean("qs_custom_v2", v).apply()
            custom = v
        }
    }

    Group(title = "控制中心设置", colors = colors) {
        SwitchRow(
            "原生磁贴玻璃卡片",
            "把系统原生控制中心磁贴改成 iOS 玻璃圆角卡片（激活蓝 / 未激活玻璃白）；关闭恢复原生样式",
            nativeGlass,
            ready && custom,
        ) { v ->
            if (Remote.put("cc_native_glass", if (v) "1" else "0")) nativeGlass = v
        }
        Divider()
        SwitchRow(
            "原生磁贴重排",
            "把亮度/音量滑块移到音乐卡下方左侧，振动/静音与蓝牙放右列（在系统原生控件上重排布局）",
            nativeReorder,
            ready && custom && nativeGlass,
        ) { v ->
            if (Remote.put("cc_native_reorder", if (v) "1" else "0")) nativeReorder = v
        }
        Divider()
        SwitchRow(
            "头部按钮玻璃",
            "把控制中心右上角的原生编辑 / 设置等按钮改成玻璃圆底（保留原生点击）",
            nativeHeaderGlass,
            ready && custom && nativeGlass,
        ) { v ->
            if (Remote.put("cc_native_header_glass", if (v) "1" else "0")) nativeHeaderGlass = v
        }
        Divider()
        PickerRow(
            title = "玻璃样式",
            summary = "原生磁贴卡片的材质：玻璃白 / 更清透的磨砂 / 更柔和的柔光",
            valueText = when (glassStyle) {
                1 -> "清透磨砂"
                2 -> "柔光玻璃"
                else -> "玻璃白"
            },
            items = listOf(
                CouiMenuItem(value = 0, text = "玻璃白", selected = glassStyle == 0),
                CouiMenuItem(value = 1, text = "清透磨砂", selected = glassStyle == 1),
                CouiMenuItem(value = 2, text = "柔光玻璃", selected = glassStyle == 2),
            ),
            enabled = ready && custom && nativeGlass,
        ) { v ->
            if (Remote.put("cc_glass_style", v.toString())) glassStyle = v
        }
        Divider()
        SliderBlock(
            title = "磁贴圆角",
            valueText = "${glassRadius.roundToInt()} dp",
            pos = glassRadius,
            range = 16f..30f,
            steps = 13,
            enabled = ready && custom && nativeGlass,
            onChange = { glassRadius = it },
            onFinish = { Remote.put("cc_glass_radius", glassRadius.roundToInt().toString()) },
            onReset = { glassRadius = 22f; Remote.put("cc_glass_radius", "22") },
        )
        Divider()
        SwitchRow(
            "隐藏磁贴文字",
            "只保留图标，磁贴文字隐藏（更接近 iOS 图标格）",
            glassHideLabels,
            ready && custom && nativeGlass,
        ) { v ->
            if (Remote.put("cc_glass_hide_labels", if (v) "1" else "0")) glassHideLabels = v
        }
        Divider()
        SwitchRow(
            "右侧工具栏",
            "点右侧图标在控制中心、音乐卡片和七合一之间切换",
            toolbar,
            ready,
        ) { v ->
            prefs.edit().putBoolean("qs_toolbar", v).apply()
            toolbar = v
        }
        Divider()
        SwitchRow(
            "七合一磁贴",
            "用七合一 2×2 圆盘替换控制中心的连接组磁贴；关闭后恢复系统磁贴",
            sevenOn,
            ready && custom,
        ) { v ->
            prefs.edit().putBoolean("qs_seven_on", v).apply()
            sevenOn = v
        }
        Divider()
        SwitchRow(
            "iOS 互动效果",
            "按压高光与跟手形变，覆盖磁贴、音乐卡片与七合一二级页",
            ios,
            ready,
        ) { v ->
            prefs.edit().putBoolean("ios_interaction", v).apply()
            ios = v
        }
        Divider()
        SwitchRow(
            "音乐卡片定制",
            "关闭后音乐卡片与二级页面恢复官方默认",
            music,
            ready,
        ) { v ->
            prefs.edit().putBoolean("music_card_custom", v).apply()
            music = v
        }
        Divider()
        LinkRow(
            title = "七合一编辑",
            summary = "选择磁贴、排列顺序与图标颜色",
            enabled = ready,
            onClick = {
                runCatching { context.startActivity(Intent(context, CcEditorActivity::class.java)) }
            },
        )
    }

    Footer(
        text = "在真实系统控制中心基础上定制：右侧工具栏、七合一磁贴、iOS 互动效果与音乐卡片；"
            + "关闭「控制中心定制」后恢复系统默认控制中心，仍显示仿 iOS 状态栏。七合一编辑改完点「保存」后生效。",
        color = colors.summary,
    )
}

// ---------- 七合一编辑（COUI；读写本地 settings 偏好） ----------

private val SEVEN_TILES: List<Pair<String, String>> = listOf(
    "wifi" to "WLAN",
    "hotspot" to "个人热点",
    "cell" to "移动数据",
    "location" to "定位服务",
    "airplane" to "飞行模式",
    "dnd" to "勿扰模式",
    "power" to "省电模式",
    "bluetooth" to "蓝牙",
    "flashlight" to "手电筒",
    "dark" to "深色模式",
    "rotate" to "自动旋转",
    "nfc" to "NFC",
)

private val SEVEN_TILE_KEYS: List<String> = SEVEN_TILES.map { it.first }

private const val SEVEN_ORDER_KEY = "qs_seven_order"
private const val SEVEN_COLORS_KEY = "qs_seven_disc_colors"
private const val SEVEN_DEFAULT_ORDER = "wifi,hotspot,cell,location,airplane,dnd,power"

/** 七合一磁贴色板（12 色 + 默认）：顺序按交付要求固定，写盘为 8 位大写 hex。 */
private val SEVEN_PALETTE: List<Pair<String, Int>> = listOf(
    "蓝" to (0xFF3B82F6.toInt()),
    "绿" to (0xFF22C55E.toInt()),
    "橙" to (0xFFFF9500.toInt()),
    "红" to (0xFFFF3B30.toInt()),
    "玫红" to (0xFFFF2D55.toInt()),
    "紫" to (0xFFAF52DE.toInt()),
    "天蓝" to (0xFF5AC8FA.toInt()),
    "黄" to (0xFFFFCC00.toInt()),
    "靛" to (0xFF5856D6.toInt()),
    "青" to (0xFF00C7BE.toInt()),
    "棕" to (0xFFA2845E.toInt()),
    "灰" to (0xFF8E8E93.toInt()),
)

private fun sevenTileName(key: String): String =
    SEVEN_TILES.firstOrNull { it.first == key }?.second ?: key

/** 解析 qs_seven_order：逗号切分、未知丢弃、去重、最多 7 项；不足 3 项回退默认 7 项。 */
private fun parseSevenOrder(raw: String): List<String> {
    val out = ArrayList<String>()
    for (part in raw.split(',')) {
        val key = part.trim()
        if (key.isEmpty() || SEVEN_TILE_KEYS.none { it == key }) continue
        if (out.contains(key)) continue
        if (out.size >= 7) break
        out.add(key)
    }
    if (out.size < 3) return SEVEN_TILE_KEYS.take(7)
    return out
}

/** 解析 qs_seven_disc_colors（spec=FFRRGGBB,spec=…）：只保留合法项，alpha 归一到不透明。 */
private fun parseSevenColors(raw: String): LinkedHashMap<String, Int> {
    val out = LinkedHashMap<String, Int>()
    for (part in raw.split(',')) {
        val eq = part.indexOf('=')
        if (eq <= 0) continue
        val key = part.substring(0, eq).trim()
        val hex = part.substring(eq + 1).trim()
        if (key.isEmpty() || hex.isEmpty()) continue
        val value = hex.toLongOrNull(16) ?: continue
        out[key] = ((value and 0xFFFFFFL) or 0xFF000000L).toInt()
    }
    return out
}

private fun formatSevenColors(colors: Map<String, Int>): String {
    val parts = ArrayList<String>(colors.size)
    for ((key, value) in colors) parts.add(key + "=" + "%08X".format(value))
    return parts.joinToString(",")
}

private fun sevenColorLabel(argb: Int): String =
    SEVEN_PALETTE.firstOrNull { it.second == argb }?.first ?: "%08X".format(argb)

/** 槽位分行预览：第 1 个独占一行，其余两列一行（与七合一页的“首磁贴整行 + 两列”观感一致）。 */
private fun sevenSlotRows(count: Int): List<List<Int>> {
    val rows = ArrayList<List<Int>>()
    if (count <= 0) return rows
    rows.add(listOf(0))
    var i = 1
    while (i < count) {
        if (i + 1 < count) {
            rows.add(listOf(i, i + 1))
            i += 2
        } else {
            rows.add(listOf(i))
            i += 1
        }
    }
    return rows
}

/** 七合一编辑页：同一 Activity 内切页；读写本地 settings 偏好，保存才写两个键后回控制中心页，返回不保存。 */
@Composable
private fun SevenEditorPage(colors: CouiPageColors, onBack: () -> Unit) {
    BackHandler(enabled = true) { onBack() }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val dark = CouiTheme.isDark
    val scrollState = rememberScrollState()
    var order by remember {
        mutableStateOf(
            parseSevenOrder(prefs.getString(SEVEN_ORDER_KEY, SEVEN_DEFAULT_ORDER) ?: SEVEN_DEFAULT_ORDER)
        )
    }
    var selected by remember { mutableIntStateOf(0) }
    var discColors by remember {
        mutableStateOf(parseSevenColors(prefs.getString(SEVEN_COLORS_KEY, "") ?: ""))
    }
    var error by remember { mutableStateOf<String?>(null) }

    val selectedSpec: String? = order.getOrNull(selected)
    val currentColor: Int? = selectedSpec?.let { discColors[it] }

    val removeOne: () -> Unit = {
        if (order.size > 3) {
            val next = order.dropLast(1)
            order = next
            if (selected > next.lastIndex) selected = next.lastIndex
            error = null
        }
    }
    val addOne: () -> Unit = {
        if (order.size < 7) {
            val unused = SEVEN_TILE_KEYS.firstOrNull { key -> order.none { it == key } }
            if (unused != null) {
                val next = order + unused
                order = next
                selected = next.lastIndex
                error = null
            }
        }
    }
    val restoreDefault: () -> Unit = {
        order = parseSevenOrder(SEVEN_DEFAULT_ORDER)
        selected = 0
        error = null
    }
    val pickTile: (String) -> Unit = { key ->
        if (order.isNotEmpty()) {
            val slot = selected.coerceIn(0, order.lastIndex)
            val current = order[slot]
            if (key != current) {
                val other = order.indexOf(key)
                order = if (other >= 0 && other != slot) {
                    order.toMutableList().also {
                        it[slot] = key
                        it[other] = current
                    }
                } else {
                    order.toMutableList().also { it[slot] = key }
                }
                error = null
            }
        }
    }
    val setColor: (Int?) -> Unit = { argb ->
        val spec = order.getOrNull(selected)
        if (spec != null) {
            val next = LinkedHashMap(discColors)
            if (argb == null) next.remove(spec) else next[spec] = argb
            discColors = next
            error = null
        }
    }
    val save: () -> Unit = {
        try {
            prefs.edit()
                .putString(SEVEN_ORDER_KEY, order.joinToString(","))
                .putString(SEVEN_COLORS_KEY, formatSevenColors(discColors))
                .apply()
            error = null
            onBack()
        } catch (t: Throwable) {
            error = "保存失败：" + (t.message ?: t.javaClass.simpleName)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().background(colors.background),
        containerColor = colors.background,
        topBar = {
            TopAppBar(
                colors = CouiTopAppBarDefaults.colors(titleColor = colors.title, dark = dark),
                navigationIcon = {
                    TopAppBarButton(onClick = onBack) {
                        Glyph(
                            vector = CouiIcons.Filled.Back,
                            tint = colors.title,
                            modifier = Modifier.size(24.dp),
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    BasicText(
                        text = "七合一编辑",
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
                .couiVerticalScroll(scrollState, overscrollEffect = rememberCouiOverscrollEffect())
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .padding(bottom = CouiPageDefaults.groupSpacing),
        ) {
            Group(title = "已选磁贴", colors = colors) {
                RowScaffold(
                    title = "磁贴数量",
                    summary = "3–7 个；点一个位置选中，再从下方更换磁贴",
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SevenStepButton(
                            label = "−",
                            description = "减少磁贴数量",
                            enabled = order.size > 3,
                            onClick = removeOne,
                        )
                        SevenStepButton(
                            label = "+",
                            description = "增加磁贴数量",
                            enabled = order.size < 7,
                            onClick = addOne,
                        )
                    }
                }
                Divider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CouiPageDefaults.rowPadding)
                        .padding(top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    sevenSlotRows(order.size).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { pos ->
                                val spec = order.getOrNull(pos)
                                if (spec != null) {
                                    SevenSlotChip(
                                        position = pos,
                                        name = sevenTileName(spec),
                                        selected = pos == selected,
                                        color = discColors[spec],
                                        onClick = { selected = pos; error = null },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Group(title = "选择磁贴", colors = colors) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CouiPageDefaults.rowPadding)
                        .padding(top = 2.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SEVEN_TILE_KEYS.chunked(3).forEach { rowKeys ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowKeys.forEach { key ->
                                SevenCandidateChip(
                                    name = sevenTileName(key),
                                    active = key == selectedSpec,
                                    used = order.contains(key),
                                    onClick = { pickTile(key) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(3 - rowKeys.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            Group(title = "颜色", colors = colors) {
                RowScaffold(
                    title = "图标背景颜色",
                    summary = "只改选中的这个磁贴；默认跟随全局颜色",
                    enabled = selectedSpec != null,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(start = 16.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(
                                currentColor?.let { Color(it) } ?: colors.title.copy(alpha = 0.15f)
                            ),
                    )
                    RowValue(if (currentColor == null) "默认" else sevenColorLabel(currentColor))
                }
                Divider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CouiPageDefaults.rowPadding)
                        .padding(top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val options: List<Pair<String, Int?>> =
                        listOf<Pair<String, Int?>>("默认" to null) +
                            SEVEN_PALETTE.map { (name, color) -> name to (color as Int?) }
                    options.chunked(7).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            rowItems.forEach { item ->
                                SevenSwatch(
                                    name = item.first,
                                    argb = item.second,
                                    selected = currentColor == item.second,
                                    enabled = selectedSpec != null,
                                    onClick = { setColor(item.second) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(7 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CouiPageDefaults.rowPadding)
                    .padding(top = 8.dp, bottom = CouiPageDefaults.contentPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NetLabelAction("恢复默认布局", colors.summary, true, restoreDefault)
                Spacer(modifier = Modifier.weight(1f))
                NetLabelAction("返回", colors.summary, true, onBack)
                NetLabelAction("保存", colors.accent, true, save)
            }

            error?.let { msg ->
                Text(
                    text = msg,
                    kind = CouiTextKind.ItemSummary,
                    color = colors.summary,
                    modifier = Modifier
                        .padding(horizontal = CouiPageDefaults.rowPadding)
                        .padding(bottom = 8.dp),
                )
            }

            Footer(
                text = "颜色跟磁贴种类走，换位置不会丢色；「恢复默认布局」只重置顺序、不动颜色。点「保存」才写入顺序与颜色，点「返回」放弃本次修改。",
                color = colors.summary,
            )
        }
    }
}

@Composable
private fun SevenStepButton(
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(colors.title.copy(alpha = if (enabled) 0.08f else 0.035f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(color = if (enabled) colors.title else colors.disabled, fontSize = 18.sp),
        )
    }
}

@Composable
private fun SevenSlotChip(
    position: Int,
    name: String,
    selected: Boolean,
    color: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CouiPageDefaults.themeColors()
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.title else colors.title.copy(alpha = 0.06f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (color != null) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color(color)),
            )
            Spacer(modifier = Modifier.size(width = 6.dp, height = 1.dp))
        }
        Text(
            text = "${position + 1} · $name",
            kind = CouiTextKind.ItemTitle,
            color = if (selected) colors.background else colors.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SevenCandidateChip(
    name: String,
    active: Boolean,
    used: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CouiPageDefaults.themeColors()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    active -> colors.title
                    used -> colors.title.copy(alpha = 0.10f)
                    else -> colors.title.copy(alpha = 0.05f)
                }
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name,
            kind = CouiTextKind.ItemTitle,
            color = if (active) colors.background else colors.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SevenSwatch(
    name: String,
    argb: Int?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = CouiPageDefaults.themeColors()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(if (argb == null) colors.title.copy(alpha = 0.12f) else Color(argb))
                .then(if (selected) Modifier.border(2.dp, colors.accent, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (argb == null) {
                BasicText(
                    text = "默认",
                    style = TextStyle(color = colors.summary, fontSize = 9.sp),
                    maxLines = 1,
                )
            }
        }
        Spacer(modifier = Modifier.size(width = 1.dp, height = 4.dp))
        Text(
            text = name,
            kind = CouiTextKind.ItemSummary,
            color = if (selected) colors.accent else colors.summary,
            maxLines = 1,
        )
    }
}


// ---------- 音乐锁屏（MusicLockLyric，OS7 适配） ----------

private fun mllGet(group: String): Map<String, Any> {
    return try {
        val m = Remote.allTyped(group)
        if (m == null) emptyMap() else m
    } catch (t: Throwable) {
        emptyMap()
    }
}

private fun mllPut(key: String, value: Any) {
    try {
        val m = HashMap<String, Any>()
        m[key] = if (value is Boolean) com.moyu.musiclocklyric.Keys.str(value) else value.toString()
        Remote.putAllTyped(com.moyu.musiclocklyric.Keys.GROUP, m)
    } catch (t: Throwable) {
    }
}

@Composable
private fun MllInputRow(colors: CouiPageColors, title: String, summary: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CouiPageDefaults.rowPadding, vertical = 12.dp),
    ) {
        BasicText(text = title, style = TextStyle(color = colors.title, fontSize = 16.sp))
        Spacer(Modifier.height(2.dp))
        BasicText(text = summary, style = TextStyle(color = colors.summary, fontSize = 13.sp))
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.title.copy(alpha = 0.06f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = { if (enabled) onChange(it) },
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = colors.title, fontSize = 15.sp),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MusicLockDetail(colors: CouiPageColors, ready: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(ready) { mllGet(Keys.GROUP) }
    var enabled by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_ENABLED], Keys.D_ENABLED)) }
    var blurBg by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_BLUR_BG], Keys.D_BLUR_BG)) }
    var bgStrength by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_BG_STRENGTH], Keys.D_BG_STRENGTH, 0, 100).toFloat())
    }
    var bgDim by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_BG_DIM], Keys.D_BG_DIM, 0, 80).toFloat())
    }
    var showLyric by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_SHOW_LYRIC], Keys.D_SHOW_LYRIC)) }
    var wordByWord by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_WORD_BY_WORD], Keys.D_WORD_BY_WORD)) }
    var center by remember(ready) {
        mutableStateOf(Keys.parseBool(prefs[Keys.K_ALIGN_CENTER] ?: prefs[Keys.K_CENTER], Keys.D_CENTER))
    }
    var lyricBlur by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_LYRIC_BLUR], Keys.D_LYRIC_BLUR, 0, 100).toFloat())
    }
    var bounceMode by remember(ready) {
        mutableStateOf(prefs[Keys.K_BOUNCE_MODE]?.toString() ?: Keys.D_BOUNCE_MODE)
    }
    var offsetMs by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_OFFSET_MS], Keys.D_OFFSET_MS, Keys.OFFSET_MIN, Keys.OFFSET_MAX).toFloat())
    }
    var glow by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_GLOW], Keys.D_GLOW)) }
    var accentColor by remember(ready) { mutableStateOf(prefs[Keys.K_ACCENT_COLOR]?.toString() ?: Keys.D_ACCENT_COLOR) }
    var themeId by remember(ready) { mutableStateOf(prefs[Keys.K_THEME_ID]?.toString() ?: Keys.D_THEME_ID) }
    var hapticMode by remember(ready) {
        mutableIntStateOf(Keys.parseInt(prefs[Keys.K_HAPTIC_MODE], Keys.D_HAPTIC_MODE, 0, 2))
    }
    var effectStrength by remember(ready) {
        mutableIntStateOf(Keys.parseInt(prefs[Keys.K_EFFECT_STRENGTH], Keys.D_EFFECT_STRENGTH, 1, 3))
    }
    var layoutStyle by remember(ready) { mutableStateOf(prefs[Keys.K_LAYOUT_STYLE]?.toString() ?: Keys.D_LAYOUT_STYLE) }
    var vinylDimBg by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_VINYL_DIM_BG], Keys.D_VINYL_DIM_BG)) }
    var specialEffect by remember(ready) { mutableStateOf(prefs[Keys.K_SPECIAL_EFFECT]?.toString() ?: Keys.D_SPECIAL_EFFECT) }
    var animStrength by remember(ready) {
        mutableIntStateOf(Keys.parseInt(prefs[Keys.K_ANIM_STRENGTH], Keys.D_ANIM_STRENGTH, 0, 2))
    }
    var trEnabled by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_TRANSLATE_ENABLED], Keys.D_TRANSLATE_ENABLED)) }
    var trUrl by remember(ready) { mutableStateOf(prefs[Keys.K_TRANSLATE_URL]?.toString() ?: Keys.D_TRANSLATE_URL) }
    var trKey by remember(ready) { mutableStateOf(prefs[Keys.K_TRANSLATE_KEY]?.toString() ?: Keys.D_TRANSLATE_KEY) }
    var trModel by remember(ready) { mutableStateOf(prefs[Keys.K_TRANSLATE_MODEL]?.toString() ?: Keys.D_TRANSLATE_MODEL) }
    var trLang by remember(ready) { mutableStateOf(prefs[Keys.K_TRANSLATE_LANG]?.toString() ?: Keys.D_TRANSLATE_LANG) }
    var customApis by remember(ready) { mutableStateOf(prefs[Keys.K_CUSTOM_APIS]?.toString() ?: Keys.D_CUSTOM_APIS) }
    var pluginManifest by remember(ready) { mutableStateOf(prefs["plugin_manifest_draft"]?.toString() ?: "") }
    var pluginUrl by remember(ready) { mutableStateOf(prefs["plugin_url_draft"]?.toString() ?: "") }
    var pluginSha by remember(ready) { mutableStateOf(prefs["plugin_sha_draft"]?.toString() ?: "") }
    var pluginIndex by remember(ready) { mutableStateOf(prefs["plugin_index_url"]?.toString() ?: "") }
    var online by remember(ready) { mutableStateOf(Keys.parseBool(prefs[Keys.K_ONLINE], Keys.D_ONLINE)) }
    var topPct by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_TOP_PCT], Keys.D_TOP_PCT, Keys.TOP_MIN, Keys.TOP_MAX).toFloat())
    }
    var sizeSp by remember(ready) {
        mutableFloatStateOf(Keys.parseInt(prefs[Keys.K_SIZE_SP], Keys.D_SIZE_SP, Keys.SIZE_MIN, Keys.SIZE_MAX).toFloat())
    }

    Group(colors = colors) {
        SwitchRow(
            "音乐锁屏歌词",
            "在原子随身听锁屏大封面点开后，全屏显示专辑模糊背景与 Apple Music 风格逐字歌词",
            enabled,
            ready,
        ) { v ->
            mllPut(Keys.K_ENABLED, v)
            enabled = v
        }
    }

    Group(title = "背景与效果", colors = colors) {
        SwitchRow(
            "全屏专辑封面模糊",
            "整屏铺专辑封面模糊；关闭后保留原生封面，只叠加歌词",
            blurBg,
            ready && enabled,
        ) { v ->
            mllPut(Keys.K_BLUR_BG, v)
            blurBg = v
        }
        Divider()
        SliderBlock(
            title = "模糊强度",
            summary = "0–100%；越大专辑封面轮廓越柔和",
            valueText = "${bgStrength.roundToInt()}%",
            pos = bgStrength,
            range = 0f..100f,
            steps = 99,
            enabled = ready && enabled && blurBg,
            onChange = { bgStrength = it },
            onFinish = { mllPut(Keys.K_BG_STRENGTH, bgStrength.roundToInt()) },
            onReset = { bgStrength = Keys.D_BG_STRENGTH.toFloat(); mllPut(Keys.K_BG_STRENGTH, Keys.D_BG_STRENGTH) },
        )
        Divider()
        SliderBlock(
            title = "背景压暗",
            summary = "让歌词区域更暗一点，白字更清晰",
            valueText = "${bgDim.roundToInt()}%",
            pos = bgDim,
            range = 0f..80f,
            steps = 79,
            enabled = ready && enabled && blurBg,
            onChange = { bgDim = it },
            onFinish = { mllPut(Keys.K_BG_DIM, bgDim.roundToInt()) },
            onReset = { bgDim = Keys.D_BG_DIM.toFloat(); mllPut(Keys.K_BG_DIM, Keys.D_BG_DIM) },
        )
    }

    Group(title = "锁屏歌词样式", colors = colors) {
        PickerRow(
            title = "布局样式",
            summary = "经典全屏模糊：整屏模糊封面 + 顶部歌词；Vinyl 唱片：圆盘封面 + 唱臂 + 专辑纯色背景 + 居中歌词",
            valueText = if (layoutStyle == "vinyl") "Vinyl 唱片" else "经典全屏模糊",
            items = listOf(
                CouiMenuItem(value = "classic", text = "经典全屏模糊", selected = layoutStyle != "vinyl"),
                CouiMenuItem(value = "vinyl", text = "Vinyl 唱片", selected = layoutStyle == "vinyl"),
            ),
            enabled = ready && enabled,
        ) { v ->
            mllPut(Keys.K_LAYOUT_STYLE, v)
            layoutStyle = v
        }
        Divider()
        SwitchRow(
            "Vinyl 背景压暗",
            "Vinyl 样式下在专辑纯色背景上叠一层约 29% 压暗",
            vinylDimBg,
            ready && enabled && layoutStyle == "vinyl",
        ) { v ->
            mllPut(Keys.K_VINYL_DIM_BG, v)
            vinylDimBg = v
        }
    }

    Group(title = "主题与高亮", colors = colors) {
        PickerRow(
            title = "主题预设",
            summary = "只改高亮色/柔光/弹跳与震动强度；Vinyl 布局与特效下一批",
            valueText = when (themeId) {
                "frost" -> "Frost · 冰雪蓝"
                "ember" -> "Ember · 暖橙高光"
                "neon" -> "Neon · 霓虹紫"
                "film" -> "Film · 胶片米白"
                "cover" -> "Cover Flow · 封面取色"
                "arcade" -> "Arcade · 震爆"
                else -> "Apple · 纯白柔光"
            },
            items = listOf(
                CouiMenuItem(value = "apple", text = "Apple · 纯白柔光", selected = themeId == "apple"),
                CouiMenuItem(value = "frost", text = "Frost · 冰雪蓝", selected = themeId == "frost"),
                CouiMenuItem(value = "ember", text = "Ember · 暖橙高光", selected = themeId == "ember"),
                CouiMenuItem(value = "neon", text = "Neon · 霓虹紫", selected = themeId == "neon"),
                CouiMenuItem(value = "film", text = "Film · 胶片米白", selected = themeId == "film"),
                CouiMenuItem(value = "cover", text = "Cover Flow · 封面取色", selected = themeId == "cover"),
                CouiMenuItem(value = "arcade", text = "Arcade · 震爆", selected = themeId == "arcade"),
            ),
            enabled = ready && enabled,
        ) { v ->
            val accent = when (v) {
                "frost" -> "FFBFE6FF"
                "ember" -> "FFFFB37A"
                "neon" -> "FFCB8CFF"
                "film" -> "FFFFF2D6"
                "arcade" -> "FFFFD166"
                else -> "FFFFFFFF"
            }
            val bm = when (v) {
                "frost", "film" -> "silky"
                "ember", "arcade" -> "q"
                "neon" -> "jelly"
                else -> "apple"
            }
            val gl = v != "film"
            val st = when (v) {
                "film" -> 1
                "ember", "neon", "arcade" -> 3
                else -> 2
            }
            mllPut(Keys.K_THEME_ID, v)
            mllPut(Keys.K_ACCENT_COLOR, accent)
            mllPut(Keys.K_BOUNCE_MODE, bm)
            mllPut(Keys.K_GLOW, gl)
            mllPut(Keys.K_EFFECT_STRENGTH, st)
            themeId = v; accentColor = accent; bounceMode = bm; glow = gl; effectStrength = st
        }
        Divider()
        SwitchRow(
            "高亮柔光",
            "当前行文字带同色柔光；关闭后更干净利落",
            glow,
            ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_GLOW, v)
            glow = v
        }
    }

    Group(title = "歌词", colors = colors) {
        SwitchRow(
            "显示歌词",
            "关闭后全屏音乐锁屏只保留模糊背景",
            showLyric,
            ready && enabled,
        ) { v ->
            mllPut(Keys.K_SHOW_LYRIC, v)
            showLyric = v
        }
        Divider()
        SwitchRow(
            "歌词居中",
            "每行歌词水平居中；新版默认开；长句只把这一句略微缩小（最多 78%）保持一句，不动其它行字号；仍放不下才折行",
            center,
            ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_ALIGN_CENTER, v)
            center = v
        }
        Divider()
        SliderBlock(
            title = "后续行模糊",
            summary = "控制未唱到的后续歌词模糊程度：0 清晰 / 100 最柔；底部不再额外加糊",
            valueText = "${lyricBlur.roundToInt()}",
            pos = lyricBlur,
            range = 0f..100f,
            steps = 99,
            enabled = ready && enabled && showLyric,
            onChange = { lyricBlur = it },
            onFinish = { mllPut(Keys.K_LYRIC_BLUR, lyricBlur.roundToInt()) },
            onReset = { lyricBlur = Keys.D_LYRIC_BLUR.toFloat(); mllPut(Keys.K_LYRIC_BLUR, Keys.D_LYRIC_BLUR) },
        )
        Divider()
        SwitchRow(
            "逐字歌词",
            "当前行按字 / 词时间戳逐字淡入纯白；关闭后整行一起淡白",
            wordByWord,
            ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_WORD_BY_WORD, v)
            wordByWord = v
        }
        Divider()
        PickerRow(
            title = "弹跳预设",
            summary = "换行时整列歌词的弹簧回弹手感",
            valueText = when (bounceMode) {
                "none" -> "无（平稳直滑）"
                "silky" -> "丝滑（无回弹）"
                "q" -> "Q 弹（更软）"
                "jelly" -> "果冻（弹性最强）"
                else -> "Apple（经典回弹）"
            },
            items = listOf(
                CouiMenuItem(value = "none", text = "无（平稳直滑）", selected = bounceMode == "none"),
                CouiMenuItem(value = "silky", text = "丝滑（无回弹）", selected = bounceMode == "silky"),
                CouiMenuItem(value = "apple", text = "Apple（经典回弹）", selected = bounceMode == "apple"),
                CouiMenuItem(value = "q", text = "Q 弹（更软）", selected = bounceMode == "q"),
                CouiMenuItem(value = "jelly", text = "果冻（弹性最强）", selected = bounceMode == "jelly"),
            ),
            enabled = ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_BOUNCE_MODE, v)
            bounceMode = v
        }
        Divider()
        PickerRow(
            title = "换行 / 逐词特效",
            summary = "换行瞬间的粒子/冲击波/碎片效果；换行排版仍用我们的单句自适应与块居中",
            valueText = when (specialEffect) {
                "combo" -> "连击（COMBO）"
                "impact" -> "Arcade 震爆"
                "pixel" -> "像素爆破"
                "shard" -> "碎片飞散"
                else -> "无"
            },
            items = listOf(
                CouiMenuItem(value = "none", text = "无", selected = specialEffect == "none"),
                CouiMenuItem(value = "combo", text = "连击（COMBO）", selected = specialEffect == "combo"),
                CouiMenuItem(value = "impact", text = "Arcade 震爆", selected = specialEffect == "impact"),
                CouiMenuItem(value = "pixel", text = "像素爆破", selected = specialEffect == "pixel"),
                CouiMenuItem(value = "shard", text = "碎片飞散", selected = specialEffect == "shard"),
            ),
            enabled = ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_SPECIAL_EFFECT, v)
            specialEffect = v
        }
        Divider()
        SliderBlock(
            title = "特效强度",
            summary = "换行/逐词特效与震动强度：1 轻柔 / 2 标准 / 3 强烈",
            valueText = "${effectStrength} 档",
            pos = effectStrength.toFloat(),
            range = 1f..3f,
            steps = 1,
            enabled = ready && enabled && showLyric,
            onChange = { effectStrength = it.roundToInt() },
            onFinish = { mllPut(Keys.K_EFFECT_STRENGTH, effectStrength) },
            onReset = { effectStrength = Keys.D_EFFECT_STRENGTH; mllPut(Keys.K_EFFECT_STRENGTH, Keys.D_EFFECT_STRENGTH) },
        )
        Divider()
        SliderBlock(
            title = "全局歌词偏移",
            summary = "正值让歌词提前出现，负值延后；每格 50ms",
            valueText = "${offsetMs.roundToInt()} ms",
            pos = offsetMs,
            range = Keys.OFFSET_MIN.toFloat()..Keys.OFFSET_MAX.toFloat(),
            steps = 79,
            enabled = ready && enabled && showLyric,
            onChange = { offsetMs = it },
            onFinish = { mllPut(Keys.K_OFFSET_MS, offsetMs.roundToInt()) },
            onReset = { offsetMs = 0f; mllPut(Keys.K_OFFSET_MS, 0) },
        )
        Divider()
        SliderBlock(
            title = "当前行位置",
            summary = "当前行顶部距屏幕顶部的位置；默认 20% 在大时钟下方",
            valueText = "${topPct.roundToInt()}%",
            pos = topPct,
            range = Keys.TOP_MIN.toFloat()..Keys.TOP_MAX.toFloat(),
            steps = (Keys.TOP_MAX - Keys.TOP_MIN) - 1,
            enabled = ready && enabled && showLyric,
            onChange = { topPct = it },
            onFinish = { mllPut(Keys.K_TOP_PCT, topPct.roundToInt()) },
            onReset = { topPct = Keys.D_TOP_PCT.toFloat(); mllPut(Keys.K_TOP_PCT, Keys.D_TOP_PCT) },
        )
        Divider()
        SliderBlock(
            title = "歌词字号",
            summary = "所有歌词行统一字号与行高，不因当前行变化而重排",
            valueText = "${sizeSp.roundToInt()} sp",
            pos = sizeSp,
            range = Keys.SIZE_MIN.toFloat()..Keys.SIZE_MAX.toFloat(),
            steps = (Keys.SIZE_MAX - Keys.SIZE_MIN) - 1,
            enabled = ready && enabled && showLyric,
            onChange = { sizeSp = it },
            onFinish = { mllPut(Keys.K_SIZE_SP, sizeSp.roundToInt()) },
            onReset = { sizeSp = Keys.D_SIZE_SP.toFloat(); mllPut(Keys.K_SIZE_SP, Keys.D_SIZE_SP) },
        )
    }

    Group(title = "震动反馈", colors = colors) {
        PickerRow(
            title = "换行震动模式",
            summary = "换行/逐词命中时的震动反馈；AOD 和低功耗下不震动",
            valueText = when (hapticMode) {
                1 -> "系统轻震"
                2 -> "软件特调双击脉冲"
                else -> "关闭"
            },
            items = listOf(
                CouiMenuItem(value = "0", text = "关闭", selected = hapticMode == 0),
                CouiMenuItem(value = "1", text = "系统轻震", selected = hapticMode == 1),
                CouiMenuItem(value = "2", text = "软件特调双击脉冲", selected = hapticMode == 2),
            ),
            enabled = ready && enabled && showLyric,
        ) { v ->
            val n = v.toIntOrNull() ?: 0
            mllPut(Keys.K_HAPTIC_MODE, n)
            hapticMode = n
        }
    }

    Group(title = "AI 翻译副行", colors = colors) {
        SwitchRow(
            "AI 翻译副行",
            "配置 OpenAI 兼容翻译 API 后，当前行歌词下方显示译文副行；需填写地址、Key、模型",
            trEnabled,
            ready && enabled && showLyric,
        ) { v ->
            mllPut(Keys.K_TRANSLATE_ENABLED, v)
            trEnabled = v
        }
        Divider()
        MllInputRow(
            colors = colors,
            title = "翻译 API 地址",
            summary = "如 https://api.openai.com 或完整 /v1/chat/completions 地址",
            value = trUrl,
            enabled = ready && trEnabled,
            onChange = { trUrl = it; mllPut(Keys.K_TRANSLATE_URL, it) },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "API Key",
            summary = "仅保存在本机远程偏好；用于 Authorization: Bearer",
            value = trKey,
            enabled = ready && trEnabled,
            onChange = { trKey = it; mllPut(Keys.K_TRANSLATE_KEY, it) },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "模型",
            summary = "如 gpt-4o-mini / deepseek-chat",
            value = trModel,
            enabled = ready && trEnabled,
            onChange = { trModel = it; mllPut(Keys.K_TRANSLATE_MODEL, it) },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "目标语言",
            summary = "如 中文 / 日本語",
            value = trLang,
            enabled = ready && trEnabled,
            onChange = { trLang = it; mllPut(Keys.K_TRANSLATE_LANG, it) },
        )
    }

    Group(title = "插件包", colors = colors) {
        MllInputRow(
            colors = colors,
            title = "插件清单 JSON",
            summary = "声明式插件：{\"schema\":1,\"id\":\"mytheme\",\"name\":\"我的主题\",\"params\":{\"accent_color\":\"FFCB8CFF\",\"bounce_mode\":\"jelly\"}}；点下方应用",
            value = pluginManifest,
            enabled = ready && enabled,
            onChange = { pluginManifest = it; mllPut("plugin_manifest_draft", it) },
        )
        Divider()
        LinkRow(
            title = "应用插件清单",
            summary = "解析并写入上面的 params（布局/主题色/弹跳/特效/模糊/偏移等）",
            enabled = ready && enabled && pluginManifest.trim().isNotEmpty(),
            onClick = {
                try {
                    val r = MllPlugins.applyManifest(pluginManifest)
                    android.widget.Toast.makeText(ctx, r, android.widget.Toast.LENGTH_SHORT).show()
                } catch (t: Throwable) {
                    android.widget.Toast.makeText(ctx, "应用失败：" + t.message, android.widget.Toast.LENGTH_SHORT).show()
                }
            },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "插件包 URL（.mllpack）",
            summary = "下载 ZIP（最大 1 MB），解出 manifest.json 并应用；同时记录到已安装插件",
            value = pluginUrl,
            enabled = ready && enabled,
            onChange = { pluginUrl = it; mllPut("plugin_url_draft", it) },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "插件包 SHA-256（可选）",
            summary = "填写后校验下载包；留空不校验",
            value = pluginSha,
            enabled = ready && enabled,
            onChange = { pluginSha = it; mllPut("plugin_sha_draft", it) },
        )
        Divider()
        LinkRow(
            title = "下载并安装插件包",
            summary = "校验 manifest（schema/id/params）后应用到锁屏样式",
            enabled = ready && enabled && pluginUrl.trim().isNotEmpty(),
            onClick = {
                val r = MllPlugins.installPackFromUrl(pluginUrl, pluginSha)
                android.widget.Toast.makeText(ctx, r, android.widget.Toast.LENGTH_SHORT).show()
            },
        )
        Divider()
        MllInputRow(
            colors = colors,
            title = "远程主题索引 URL",
            summary = "拉取 JSON 数组或 {\"plugins\":[...]}，显示插件数量和第一个插件包地址",
            value = pluginIndex,
            enabled = ready && enabled,
            onChange = { pluginIndex = it; mllPut("plugin_index_url", it) },
        )
        Divider()
        LinkRow(
            title = "拉取远程索引",
            summary = "只检查索引并显示首个插件地址；确认后可复制到上面的插件包 URL 安装",
            enabled = ready && enabled && pluginIndex.trim().isNotEmpty(),
            onClick = {
                val r = MllPlugins.fetchIndexText(pluginIndex)
                android.widget.Toast.makeText(ctx, r, android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }

    Group(title = "自定义歌词 API", colors = colors) {
        MllInputRow(
            colors = colors,
            title = "自定义音源 JSON",
            summary = "JSON 数组，每项：{\"name\":\"名称\",\"url\":\"歌词URL\",\"searchUrl\":\"搜索URL\",\"lyricPath\":\"data.lyric\"}；在线歌词优先查这里",
            value = customApis,
            enabled = ready && enabled,
            onChange = { customApis = it; mllPut(Keys.K_CUSTOM_APIS, it) },
        )
    }

    Group(title = "歌词来源", colors = colors) {
        SwitchRow(
            "联网获取逐字歌词",
            "内置歌词为空时从 AMLL / LRCLIB / 网易云匹配（需要网络）；关闭只用播放器自带歌词",
            online,
            ready && enabled,
        ) { v ->
            mllPut(Keys.K_ONLINE, v)
            online = v
        }
    }

    Footer(
        text = "在锁屏点击原子随身听大封面进入全屏音乐锁屏；修改后约 1 秒生效。全屏 AOD 下歌词按 4fps 刷新。已含 2.1.1 的 Vinyl 唱片布局、主题高亮色/柔光/震动、换行特效、居中/后续行模糊/偏移/弹跳预设；换行逻辑保留我们的单句自适应/块居中；AI 翻译、自定义 API、插件包、自动化继续补齐。",
        color = colors.summary,
    )
}

// ---------- 仿苹果后台（com.eta.iosrecents 2.60 行为重写；系统桌面 com.bbk.launcher2） ----------

private const val IR_GROUP = "ios_recents"

private fun irReadBool(key: String, def: Boolean): Boolean {
    return try {
        val m = Remote.allTyped(IR_GROUP)
        when (val v = m?.get(key)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v == "1" || v.equals("true", ignoreCase = true)
            else -> def
        }
    } catch (t: Throwable) {
        def
    }
}

private fun irPutBool(key: String, v: Boolean) {
    try {
        val m = HashMap<String, Any>()
        m[key] = v
        Remote.putAllTyped(IR_GROUP, m)
    } catch (t: Throwable) {
    }
}

@Composable
private fun IosRecentsDetail(colors: CouiPageColors, ready: Boolean) {
    var hideClear by remember { mutableStateOf(irReadBool("hide_clear", true)) }
    var corner by remember { mutableStateOf(irReadBool("corner", true)) }
    var stack by remember { mutableStateOf(irReadBool("stack", true)) }
    var hideLabel by remember { mutableStateOf(irReadBool("hide_label", true)) }
    var hideTriangle by remember { mutableStateOf(irReadBool("hide_triangle", true)) }
    var hideLock by remember { mutableStateOf(irReadBool("hide_lock", false)) }
    var disableHeaderMenu by remember { mutableStateOf(irReadBool("disable_header_menu", true)) }

    Group(title = "多任务卡片", colors = colors) {
        SwitchRow("隐藏清除栏", "去掉多任务底部的「清除」按钮（苹果后台本无此按钮）", hideClear, ready) { v ->
            irPutBool("hide_clear", v); hideClear = v
        }
        Divider()
        SwitchRow("卡片大圆角", "卡片圆角加大到 iOS 风格（至少 40dp），缩略图同步裁剪", corner, ready) { v ->
            irPutBool("corner", v); corner = v
        }
        Divider()
        SwitchRow("扁平层叠", "邻卡同尺寸、不变暗、无阴影高度", stack, ready) { v ->
            irPutBool("stack", v); stack = v
        }
    }

    Group(title = "卡片内容", colors = colors) {
        SwitchRow("隐藏应用名", "去掉卡片上的应用名；关闭恢复显示", hideLabel, ready) { v ->
            irPutBool("hide_label", v); hideLabel = v
        }
        Divider()
        SwitchRow("去掉 ▽", "只去掉应用名右边的箭头，应用名保留；切换后重新打开多任务生效（必要时重启系统桌面）", hideTriangle, ready) { v ->
            irPutBool("hide_triangle", v); hideTriangle = v
        }
        Divider()
        SwitchRow("隐藏锁定图标", "去掉卡片上的小锁头；关闭时锁头保留但往左挪约 20dp，离开卡片头更近", hideLock, ready) { v ->
            irPutBool("hide_lock", v); hideLock = v
        }
        Divider()
        SwitchRow("关闭卡片头点击", "点卡片头的图标/名字不再弹锁定、分屏、小窗菜单，直接进应用", disableHeaderMenu, ready) { v ->
            irPutBool("disable_header_menu", v); disableHeaderMenu = v
        }
    }

    Group(title = "生效与诊断", colors = colors) {
        LinkRow(
            title = "重启系统桌面",
            summary = "首次勾选「系统桌面」作用域或修改开关后点这里，不用软重启/重启手机",
            enabled = ready,
            onClick = { restartLauncher() },
        )
    }

    Footer(
        text = "需在 LSPosed 中给 Vos 勾选「系统桌面」（com.bbk.launcher2）。首次勾选作用域或切换「去掉 ▽」后点一次「重启系统桌面」，再打开多任务即可。隐私空间只去掉箭头，其余保持原生样式。命中日志以 recents 开头写入 island-diag.log。",
        color = colors.summary,
    )
}

// ---------- 二级页外壳（照官方 DemoSettingsPage） ----------

@Composable
private fun DetailPage(
    detail: Detail,
    colors: CouiPageColors,
    ready: Boolean,
    focus: String? = null,
    onBack: () -> Unit,
    onRestart: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenApps: () -> Unit,
    onResult: (String, String) -> Unit,
) {
    val dark = CouiTheme.isDark
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    var contentTop by remember { mutableIntStateOf(0) }
    // 搜索跳转：记录命中行的 rootY（不是相对偏移），等内容列/行都完成布局后再算滚动位置，
    // 避免第一帧 contentTop=0 导致算错或没滚。
    var focusExactRaw by remember(focus) { mutableStateOf<Int?>(null) }
    var focusLooseRaw by remember(focus) { mutableStateOf<Int?>(null) }
    var focusDone by remember(focus) { mutableStateOf(false) }
    LaunchedEffect(focus) {
        focusDone = false
        focusExactRaw = null
        focusLooseRaw = null
    }
    LaunchedEffect(focus, contentTop, focusExactRaw, focusLooseRaw) {
        if (focus.isNullOrBlank() || focusDone) return@LaunchedEffect
        val raw = focusExactRaw ?: focusLooseRaw ?: return@LaunchedEffect
        if (contentTop <= 0) return@LaunchedEffect
        focusDone = true
        val pad = with(density) { 14.dp.roundToPx() }
        withFrameNanos { }
        val target = (raw - contentTop + scrollState.value - pad).coerceAtLeast(0)
        scrollState.animateScrollTo(target)
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().background(colors.background),
        containerColor = colors.background,
        topBar = {
            // 照官方 Demo 的 TopAppBar 写法：传 colors，标题用库的 titleTextStyle()
            // （BasicText 不读 LocalTextStyle，必须显式给样式）
            TopAppBar(
                colors = CouiTopAppBarDefaults.colors(titleColor = colors.title, dark = dark),
                navigationIcon = {
                    TopAppBarButton(onClick = onBack) {
                        Glyph(
                            vector = CouiIcons.Filled.Back,
                            tint = colors.title,
                            modifier = Modifier.size(24.dp),
                            contentDescription = "返回",
                        )
                    }
                },
                title = {
                    BasicText(
                        text = detail.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = CouiTopAppBarDefaults.titleTextStyle().copy(color = colors.title),
                    )
                },
            )
        },
    ) { innerPadding ->
        CompositionLocalProvider(
            LocalFocusTitle provides focus,
            LocalFocusReporter provides { _, rootY, exact ->
                if (!focus.isNullOrBlank() && !focusDone) {
                    if (exact) {
                        if (focusExactRaw == null) focusExactRaw = rootY
                    } else if (focusLooseRaw == null) {
                        focusLooseRaw = rootY
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .couiVerticalScroll(scrollState, overscrollEffect = rememberCouiOverscrollEffect())
                    .onGloballyPositioned { contentTop = it.positionInRoot().y.toInt() }
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .padding(bottom = CouiPageDefaults.groupSpacing),
            ) {
                if (!ready && detail != Detail.Licenses) NotConnectedCard(colors)
                when (detail) {
                    Detail.StatusBar -> StatusDetail(colors, ready)
                    Detail.ControlCenter -> ControlCenterDetail(colors, ready)
                    Detail.Island -> IslandDetail(colors, ready)
                    Detail.Lyrics -> LyricsDetail(colors, ready)
                    Detail.NotifyIsland -> NotifyDetail(colors, ready, onOpenApps)
                    Detail.MusicLock -> MusicLockDetail(colors, ready)
                    Detail.IosRecents -> IosRecentsDetail(colors, ready)
                    Detail.Licenses -> LicensesPage(colors)
                }
            }
        }
    }
}

// ---------- 状态栏外观 ----------

@Composable
private fun StatusDetail(colors: CouiPageColors, ready: Boolean) {
    var enabled by remember { mutableStateOf(Remote.flag("enabled", true)) }
    var noShadow by remember { mutableStateOf(Remote.flag("clock_no_shadow", true)) }
    var clockSec by remember { mutableStateOf(Remote.flag("clock_seconds", false)) }
    var netType by remember(ready) { mutableStateOf(Remote.flag("nettype", true)) }
    var battWeight by remember { mutableIntStateOf(Remote.number("battery_weight", 0, 0, 900)) }
    var battPos by remember {
        mutableFloatStateOf(if (battWeight in 100..900) battWeight.toFloat() else 700f)
    }
    var mute by remember { mutableStateOf(Remote.flag("sys_mute", true)) }
    var headset by remember { mutableStateOf(Remote.flag("sys_headphones", true)) }
    var vpn by remember { mutableStateOf(Remote.flag("sys_vpn", true)) }
    var alarm by remember { mutableStateOf(Remote.flag("sys_alarm", false)) }
    var rotation by remember { mutableStateOf(Remote.flag("sys_rotation", false)) }
    var dnd by remember { mutableStateOf(Remote.flag("sys_dnd", false)) }
    var fastChargeIcon by remember { mutableStateOf(Remote.flag("fast_charge_icon", true)) }
    var locArrow by remember { mutableStateOf(Remote.flag("sys_location", true)) }
    var sbWifiFirst by remember { mutableStateOf(Remote.flag("sb_wifi_first", false)) }
    var sbRatOnWifi by remember { mutableStateOf(Remote.flag("sb_rat_on_wifi", false)) }
    var sbHotspotIcon by remember { mutableStateOf(Remote.flag("sb_hotspot_icon", true)) }
    var sbIslandHide by remember { mutableStateOf(Remote.flag("sb_island_hide_signal", false)) }
    var sbIslandHideIcons by remember { mutableStateOf(Remote.flag("sb_island_hide_icons", false)) }
    var sbRightShift by remember { mutableFloatStateOf(Remote.number("sb_right_shift", 0, 0, 40).toFloat()) }
    var sbTimeShift by remember { mutableFloatStateOf(Remote.number("sb_time_shift", 0, -24, 24).toFloat()) }
    var sbCarrierShift by remember { mutableFloatStateOf(Remote.number("sb_carrier_shift", 0, -24, 24).toFloat()) }
    var sbCarrierSize by remember { mutableFloatStateOf(Remote.number("sb_carrier_size", 16, 10, 22).toFloat()) }
    var sbClockSize by remember { mutableFloatStateOf(Remote.number("sb_clock_size", 17, 12, 24).toFloat()) }
    var sbClockWeight by remember { mutableIntStateOf(Remote.number("sb_clock_weight", 0, 0, 900)) }
    var sbClockWeightPos by remember {
        mutableFloatStateOf(if (sbClockWeight in 100..900) sbClockWeight.toFloat() else 700f)
    }
    var sbScaleSignal by remember { mutableFloatStateOf(Remote.number("sb_scale_signal", 100, 70, 130).toFloat()) }
    var sbScaleRat by remember { mutableFloatStateOf(Remote.number("sb_scale_rat", 100, 70, 130).toFloat()) }
    var sbScaleWifi by remember { mutableFloatStateOf(Remote.number("sb_scale_wifi", 100, 70, 130).toFloat()) }
    var sbScaleBattery by remember { mutableFloatStateOf(Remote.number("sb_scale_battery", 100, 70, 130).toFloat()) }
    var sbGapSignalWifi by remember { mutableFloatStateOf(Remote.number("sb_gap_signal_wifi", 0, -3, 10).toFloat()) }
    var sbGapWifiBattery by remember { mutableFloatStateOf(Remote.number("sb_gap_wifi_battery", 0, -3, 10).toFloat()) }
    var sbClock2Line by remember { mutableStateOf(Remote.flag("sb_clock_2line", false)) }
    var sbLine2Temp by remember { mutableStateOf(Remote.flag("sb_clock_line2_temp", true)) }
    var sbLine2Power by remember { mutableStateOf(Remote.flag("sb_clock_line2_power", true)) }
    var sbLine2Size by remember { mutableFloatStateOf(Remote.number("sb_clock_line2_size", 11, 9, 15).toFloat()) }
    Group(colors = colors) {
        SwitchRow("仿 iOS 状态栏", "左边时钟、右边信号与电量；关掉立即回到系统原样", enabled, ready) { v ->
            if (Remote.put("enabled", if (v) "1" else "0")) enabled = v
        }
        Divider()
        SwitchRow("时钟无阴影", "去掉时钟下面那层投影", noShadow, ready && enabled) { v ->
            if (Remote.put("clock_no_shadow", if (v) "1" else "0")) noShadow = v
        }
        Divider()
        SwitchRow("时钟显示秒", "时间后面带上秒数，每秒刷新", clockSec, ready && enabled) { v ->
            if (Remote.put("clock_seconds", if (v) "1" else "0")) clockSec = v
        }
        Divider()
        SwitchRow("网络标", "在信号格右侧显示 5G / 4G 等制式；关掉后信号格贴回电池", netType, ready && enabled) { v ->
            if (Remote.put("nettype", if (v) "1" else "0")) netType = v
        }
        Divider()
        SwitchRow(
            "WiFi 下仍显示 5G/4G",
            "连上 WiFi 时也保留信号制式文字（默认隐藏）",
            sbRatOnWifi,
            ready && enabled,
        ) { v ->
            if (Remote.put("sb_rat_on_wifi", if (v) "1" else "0")) sbRatOnWifi = v
        }
        Divider()
        SliderBlock(
            title = "电池字重",
            valueText = if (battWeight == 0) "跟随时钟" else "${battPos.roundToInt()}",
            pos = battPos,
            range = 100f..900f,
            steps = 79,
            enabled = ready && enabled,
            onChange = { battPos = it },
            onFinish = {
                val w = (battPos / 10f).roundToInt() * 10
                if (Remote.put("battery_weight", w.toString())) battWeight = w
            },
            onReset = {
                if (Remote.put("battery_weight", "0")) {
                    battWeight = 0
                    battPos = 700f
                }
            },
        )
        Divider()
        SwitchRow("快充电池图标", "快充时显示黄色白边大闪电；关掉后用原来的白色小闪电", fastChargeIcon, ready && enabled) { v ->
            if (Remote.put("fast_charge_icon", if (v) "1" else "0")) fastChargeIcon = v
        }
    }

    Group(title = "位置微调", colors = colors) {
        SliderBlock(
            title = "时间左右移动",
            summary = "只平移左边的时间，原子岛和右侧图标不动",
            valueText = "${sbTimeShift.roundToInt()} dp",
            pos = sbTimeShift,
            range = -24f..24f,
            steps = 47,
            enabled = ready && enabled,
            onChange = { sbTimeShift = it },
            onFinish = { Remote.put("sb_time_shift", sbTimeShift.roundToInt().toString()) },
            onReset = { sbTimeShift = 0f; Remote.put("sb_time_shift", "0") },
        )
        Divider()
        SliderBlock(
            title = "右侧图标左移",
            summary = "信号、WiFi、制式与电池一起往左平移；0 = 默认位置",
            valueText = "${sbRightShift.roundToInt()} dp",
            pos = sbRightShift,
            range = 0f..40f,
            steps = 39,
            enabled = ready && enabled,
            onChange = { sbRightShift = it },
            onFinish = { Remote.put("sb_right_shift", sbRightShift.roundToInt().toString()) },
            onReset = { sbRightShift = 0f; Remote.put("sb_right_shift", "0") },
        )
        Divider()
        SwitchRow("WiFi 排在信号前", "打开后 WiFi 在信号左边；关闭时保持信号在前", sbWifiFirst, ready && enabled) { v ->
            if (Remote.put("sb_wifi_first", if (v) "1" else "0")) sbWifiFirst = v
        }
        Divider()
        SwitchRow("岛展开时隐藏信号组", "岛盖住信号/WiFi/制式时整组隐藏，岛收起恢复", sbIslandHide, ready && enabled) { v ->
            if (Remote.put("sb_island_hide_signal", if (v) "1" else "0")) sbIslandHide = v
        }
        Divider()
        SwitchRow(
            "岛展开时隐藏状态图标",
            "原子岛展开时隐藏静音 / 振动 / 闹钟 / 耳机 / 旋转 / 勿扰等小图标；收起恢复（VPN 图标始终显示）",
            sbIslandHideIcons,
            ready && enabled,
        ) { v ->
            if (Remote.put("sb_island_hide_icons", if (v) "1" else "0")) sbIslandHideIcons = v
        }
        Divider()
        SliderBlock(
            title = "锁屏运营商位置",
            summary = "锁屏时 SIM 卡名称左右移动",
            valueText = "${sbCarrierShift.roundToInt()} dp",
            pos = sbCarrierShift,
            range = -24f..24f,
            steps = 47,
            enabled = ready && enabled,
            onChange = { sbCarrierShift = it },
            onFinish = { Remote.put("sb_carrier_shift", sbCarrierShift.roundToInt().toString()) },
            onReset = { sbCarrierShift = 0f; Remote.put("sb_carrier_shift", "0") },
        )
        Divider()
        SliderBlock(
            title = "锁屏运营商字号",
            summary = "锁屏时 SIM 卡名称的大小",
            valueText = "${sbCarrierSize.roundToInt()} dp",
            pos = sbCarrierSize,
            range = 10f..22f,
            steps = 11,
            enabled = ready && enabled,
            onChange = { sbCarrierSize = it },
            onFinish = { Remote.put("sb_carrier_size", sbCarrierSize.roundToInt().toString()) },
            onReset = { sbCarrierSize = 16f; Remote.put("sb_carrier_size", "16") },
        )
    }

    Group(title = "尺寸与字重", colors = colors) {
        SliderBlock(
            title = "时钟大小",
            summary = "时钟字号 12–24 pt，默认 17",
            valueText = "${sbClockSize.roundToInt()} pt",
            pos = sbClockSize,
            range = 12f..24f,
            steps = 11,
            enabled = ready && enabled,
            onChange = { sbClockSize = it },
            onFinish = { Remote.put("sb_clock_size", sbClockSize.roundToInt().toString()) },
            onReset = { sbClockSize = 17f; Remote.put("sb_clock_size", "17") },
        )
        Divider()
        SliderBlock(
            title = "时钟字重",
            summary = "100–900，0 = 默认粗体",
            valueText = if (sbClockWeight == 0) "默认" else "${sbClockWeightPos.roundToInt()}",
            pos = sbClockWeightPos,
            range = 100f..900f,
            steps = 79,
            enabled = ready && enabled,
            onChange = { sbClockWeightPos = it },
            onFinish = {
                val w = (sbClockWeightPos / 10f).roundToInt() * 10
                if (Remote.put("sb_clock_weight", w.toString())) sbClockWeight = w
            },
            onReset = {
                if (Remote.put("sb_clock_weight", "0")) {
                    sbClockWeight = 0
                    sbClockWeightPos = 700f
                }
            },
        )
        Divider()
        SliderBlock(
            title = "信号大小",
            summary = "信号格 70–130%",
            valueText = "${sbScaleSignal.roundToInt()}%",
            pos = sbScaleSignal,
            range = 70f..130f,
            steps = 59,
            enabled = ready && enabled,
            onChange = { sbScaleSignal = it },
            onFinish = { Remote.put("sb_scale_signal", sbScaleSignal.roundToInt().toString()) },
            onReset = { sbScaleSignal = 100f; Remote.put("sb_scale_signal", "100") },
        )
        Divider()
        SliderBlock(
            title = "制式文字大小",
            summary = "5G / 4G 文字 70–130%",
            valueText = "${sbScaleRat.roundToInt()}%",
            pos = sbScaleRat,
            range = 70f..130f,
            steps = 59,
            enabled = ready && enabled,
            onChange = { sbScaleRat = it },
            onFinish = { Remote.put("sb_scale_rat", sbScaleRat.roundToInt().toString()) },
            onReset = { sbScaleRat = 100f; Remote.put("sb_scale_rat", "100") },
        )
        Divider()
        SliderBlock(
            title = "WiFi 图标大小",
            summary = "WiFi 图标 70–130%",
            valueText = "${sbScaleWifi.roundToInt()}%",
            pos = sbScaleWifi,
            range = 70f..130f,
            steps = 59,
            enabled = ready && enabled,
            onChange = { sbScaleWifi = it },
            onFinish = { Remote.put("sb_scale_wifi", sbScaleWifi.roundToInt().toString()) },
            onReset = { sbScaleWifi = 100f; Remote.put("sb_scale_wifi", "100") },
        )
        Divider()
        SliderBlock(
            title = "电池大小",
            summary = "电池外壳与数字 70–130%",
            valueText = "${sbScaleBattery.roundToInt()}%",
            pos = sbScaleBattery,
            range = 70f..130f,
            steps = 59,
            enabled = ready && enabled,
            onChange = { sbScaleBattery = it },
            onFinish = { Remote.put("sb_scale_battery", sbScaleBattery.roundToInt().toString()) },
            onReset = { sbScaleBattery = 100f; Remote.put("sb_scale_battery", "100") },
        )
    }

    Group(title = "两行时间", colors = colors) {
        SwitchRow(
            "两行时间",
            "时间下方第二行显示电池温度 / 实时功耗；关闭恢复单行",
            sbClock2Line,
            ready && enabled,
        ) { v ->
            if (Remote.put("sb_clock_2line", if (v) "1" else "0")) sbClock2Line = v
        }
        Divider()
        SwitchRow(
            "电池温度",
            "第二行显示电池温度（如 32.5°C）",
            sbLine2Temp,
            ready && enabled && sbClock2Line,
        ) { v ->
            if (Remote.put("sb_clock_line2_temp", if (v) "1" else "0")) sbLine2Temp = v
        }
        Divider()
        SwitchRow(
            "实时功耗",
            "第二行显示实时功耗（如 0.5W）",
            sbLine2Power,
            ready && enabled && sbClock2Line,
        ) { v ->
            if (Remote.put("sb_clock_line2_power", if (v) "1" else "0")) sbLine2Power = v
        }
        Divider()
        SliderBlock(
            title = "第二行字号",
            summary = "第二行字号 9–15 pt，默认 11",
            valueText = "${sbLine2Size.roundToInt()} pt",
            pos = sbLine2Size,
            range = 9f..15f,
            steps = 5,
            enabled = ready && enabled && sbClock2Line,
            onChange = { sbLine2Size = it },
            onFinish = { Remote.put("sb_clock_line2_size", sbLine2Size.roundToInt().toString()) },
            onReset = { sbLine2Size = 11f; Remote.put("sb_clock_line2_size", "11") },
        )
    }

    Group(title = "间距", colors = colors) {
        SliderBlock(
            title = "信号与 WiFi 间距",
            summary = "信号 / 制式组与 WiFi 之间的距离（默认 0）",
            valueText = "${sbGapSignalWifi.roundToInt()} dp",
            pos = sbGapSignalWifi,
            range = -3f..10f,
            steps = 12,
            enabled = ready && enabled,
            onChange = { sbGapSignalWifi = it },
            onFinish = { Remote.put("sb_gap_signal_wifi", sbGapSignalWifi.roundToInt().toString()) },
            onReset = { sbGapSignalWifi = 0f; Remote.put("sb_gap_signal_wifi", "0") },
        )
        Divider()
        SliderBlock(
            title = "WiFi 与电池间距",
            summary = "WiFi 与电池之间的距离（默认 0）",
            valueText = "${sbGapWifiBattery.roundToInt()} dp",
            pos = sbGapWifiBattery,
            range = -3f..10f,
            steps = 12,
            enabled = ready && enabled,
            onChange = { sbGapWifiBattery = it },
            onFinish = { Remote.put("sb_gap_wifi_battery", sbGapWifiBattery.roundToInt().toString()) },
            onReset = { sbGapWifiBattery = 0f; Remote.put("sb_gap_wifi_battery", "0") },
        )
    }

    NetLabelGroup(colors = colors, ready = ready, enabled = ready && enabled && netType)

    Group(title = "额外图标", colors = colors) {
        SwitchRow("定位箭头", "有应用正在使用定位时显示在时间右侧", locArrow, ready && enabled) { v ->
            if (Remote.put("sys_location", if (v) "1" else "0")) locArrow = v
        }
        Divider()
        SwitchRow("静音与振动", "静音时显示铃铛斜杠，振动时显示振动图标", mute, ready && enabled) { v ->
            if (Remote.put("sys_mute", if (v) "1" else "0")) mute = v
        }
        Divider()
        SwitchRow("耳机", "接上有线或蓝牙耳机时显示", headset, ready && enabled) { v ->
            if (Remote.put("sys_headphones", if (v) "1" else "0")) headset = v
        }
        Divider()
        SwitchRow("VPN", "正在走代理时显示", vpn, ready && enabled) { v ->
            if (Remote.put("sys_vpn", if (v) "1" else "0")) vpn = v
        }
        Divider()
        SwitchRow("闹钟", "设了闹钟时显示", alarm, ready && enabled) { v ->
            if (Remote.put("sys_alarm", if (v) "1" else "0")) alarm = v
        }
        Divider()
        SwitchRow("旋转锁定", "锁住屏幕方向时显示", rotation, ready && enabled) { v ->
            if (Remote.put("sys_rotation", if (v) "1" else "0")) rotation = v
        }
        Divider()
        SwitchRow("免打扰", "开着免打扰时显示", dnd, ready && enabled) { v ->
            if (Remote.put("sys_dnd", if (v) "1" else "0")) dnd = v
        }
        Divider()
        SwitchRow(
            "热点图标",
            "开启热点后，在状态栏右侧显示热点（链环）图标",
            sbHotspotIcon,
            ready && enabled,
        ) { v ->
            if (Remote.put("sb_hotspot_icon", if (v) "1" else "0")) sbHotspotIcon = v
        }
    }

    Footer(
        text = "系统原来的通知图标、定位箭头等仍会显示在左侧，不会被替换。点滑块右边的数值恢复默认。自定义网络标文字只替换显示，不改变系统网络识别。",
        color = colors.summary,
    )
}

// ---------- 网络标自定义文字 ----------

private data class NetLabelSpec(val id: String, val title: String, val hint: String)

private val NET_LABEL_SPECS = listOf(
    NetLabelSpec("5ga", "5GA 显示文字", "默认 5GA（含 5G-A）"),
    NetLabelSpec("5g", "5G 显示文字", "默认 5G（含 5G+）"),
    NetLabelSpec("4g", "4G 显示文字", "默认 4G（含 4G+）"),
)

/** 输入时清洗：去换行 / 控制符，最多 12 个字符（与 NetLabel.clean 的上限一致）。 */
private fun cleanNetLabelInput(raw: String): String {
    val sb = StringBuilder()
    for (ch in raw) {
        if (Character.isISOControl(ch)) continue
        if (sb.length >= 12) break
        sb.append(ch)
    }
    return sb.toString()
}

private fun cleanNetLabel(raw: String): String = cleanNetLabelInput(raw).trim().take(12)

@Composable
private fun NetLabelGroup(colors: CouiPageColors, ready: Boolean, enabled: Boolean) {
    var values by remember(ready) {
        mutableStateOf(NET_LABEL_SPECS.associate { it.id to Remote.get("net_label_${it.id}", "") })
    }
    var editingId by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }

    Group(title = "网络标文字", colors = colors) {
        NET_LABEL_SPECS.forEach { spec ->
            val current = values[spec.id].orEmpty()
            LinkRow(
                title = spec.title,
                summary = if (current.isEmpty()) spec.hint else "当前：$current",
                enabled = enabled,
                onClick = {
                    if (editingId == spec.id) {
                        editingId = ""
                    } else {
                        editingId = spec.id
                        draft = current
                    }
                },
            )
            if (editingId == spec.id) {
                NetLabelEditor(
                    colors = colors,
                    placeholder = spec.hint,
                    draft = draft,
                    enabled = enabled,
                    onDraftChange = { draft = cleanNetLabelInput(it) },
                    onReset = {
                        if (Remote.put("net_label_${spec.id}", "")) {
                            values = values + (spec.id to "")
                        }
                        editingId = ""
                    },
                    onCancel = { editingId = "" },
                    onSave = {
                        val v = cleanNetLabel(draft)
                        if (Remote.put("net_label_${spec.id}", v)) {
                            values = values + (spec.id to v)
                        }
                        editingId = ""
                    },
                )
            }
            Divider()
        }
        LinkRow(
            title = "恢复默认文字",
            summary = "清空 5GA / 5G / 4G 三项自定义，回到系统识别的文字",
            enabled = enabled && values.values.any { it.isNotEmpty() },
            onClick = {
                var ok = true
                NET_LABEL_SPECS.forEach { spec ->
                    if (!Remote.put("net_label_${spec.id}", "")) ok = false
                }
                if (ok) {
                    values = NET_LABEL_SPECS.associate { it.id to "" }
                    editingId = ""
                }
            },
        )
    }
}

@Composable
private fun NetLabelEditor(
    colors: CouiPageColors,
    placeholder: String,
    draft: String,
    enabled: Boolean,
    onDraftChange: (String) -> Unit,
    onReset: () -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CouiPageDefaults.rowPadding)
            .padding(bottom = CouiPageDefaults.contentPadding),
    ) {
        // 复用「选择应用」搜索框那套 foundation BasicTextField，不用没验证过的 COUI 输入组件
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(colors.title.copy(alpha = 0.06f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (draft.isEmpty()) {
                Text(text = placeholder, kind = CouiTextKind.ItemSummary, color = colors.summary)
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = colors.title, fontSize = 15.sp),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            NetLabelAction("恢复默认", colors.summary, enabled, onReset)
            NetLabelAction("取消", colors.summary, enabled, onCancel)
            NetLabelAction("保存", colors.accent, enabled, onSave)
        }
    }
}

@Composable
private fun NetLabelAction(text: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    val dark = CouiTheme.isDark
    val source = remember { MutableInteractionSource() }
    Text(
        text = text,
        kind = CouiTextKind.ItemTitle,
        color = if (enabled) color else CouiPageDefaults.themeColors().disabled,
        modifier = Modifier
            .couiButtonFeedback(dark, source, enabled, list = true)
            .clickable(source, null, enabled, role = Role.Button) { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

// ---------- 原子岛玻璃 ----------

@Composable
private fun IslandDetail(colors: CouiPageColors, ready: Boolean) {
    var on by remember { mutableStateOf(Remote.flag("island_glass_on", true)) }
    var style by remember { mutableStateOf(Remote.get("island_glass", "strong")) }
    var trans by remember { mutableStateOf(Remote.flag("island_glass_trans", true)) }
    var sync by remember { mutableStateOf(Remote.flag("island_glass_sync", true)) }
    var invert by remember { mutableStateOf(Remote.flag("island_glass_invert", true)) }
    var ct by remember { mutableIntStateOf(Remote.number("island_glass_ct", 2, 0, 2)) }
    var fps by remember { mutableIntStateOf(Remote.number("island_glass_fps", 0, 0, 144)) }
    var blurPos by remember { mutableFloatStateOf(Remote.get("island_glass_blur", "0").toFloatOrNull() ?: 0f) }
    var refrPos by remember {
        mutableFloatStateOf((Remote.get("island_glass_refr", "-1").toFloatOrNull() ?: -1f).coerceAtLeast(0f))
    }
    var rangePos by remember {
        mutableFloatStateOf((Remote.get("island_glass_refr_r", "-1").toFloatOrNull() ?: -1f).coerceAtLeast(0f))
    }

    val ctLabels = listOf("只用窗口模糊", "窗口模糊 + 轻量补底", "窗口模糊 + 应用内兜底")

    Group(colors = colors) {
        SwitchRow(
            "原子岛玻璃",
            "给岛铺系统液态玻璃底。切换会重启原子岛进程，正在显示的消息/通话岛会中断；只想要歌词可以关掉",
            on, ready,
        ) { v ->
            if (Remote.put("island_glass_on", if (v) "1" else "0")) on = v
        }
        Divider()
        PickerRow(
            title = "材质强度",
            valueText = styleLabel(style),
            items = listOf(
                CouiMenuItem(value = "strong", text = "强", selected = style == "strong"),
                CouiMenuItem(value = "medium", text = "中", selected = style == "medium"),
                CouiMenuItem(value = "folder", text = "文件夹", selected = style == "folder"),
            ),
            enabled = ready && on,
        ) { v -> if (Remote.put("island_glass", v)) style = v }
        Divider()
        SwitchRow("动画中保持玻璃", "打开或收回原子岛时不闪一下黑色", trans, ready && on) { v ->
            if (Remote.put("island_glass_trans", if (v) "1" else "0")) trans = v
        }
        Divider()
        SwitchRow("玻璃跟随岛的形状", "岛变大变小时玻璃不会错位一帧", sync, ready && on) { v ->
            if (Remote.put("island_glass_sync", if (v) "1" else "0")) sync = v
        }
        Divider()
        SwitchRow("文字随背景反色", "背景偏亮时，岛里的文字、按钮和进度条自动变深色", invert, ready && on) { v ->
            if (Remote.put("island_glass_invert", if (v) "1" else "0")) invert = v
        }
    }

    Group(title = "高级参数", colors = colors) {
        PickerRow(
            title = "玻璃内容类型",
            valueText = ctLabels.getOrElse(ct) { ctLabels[1] },
            items = ctLabels.mapIndexed { i, t ->
                CouiMenuItem(value = i, text = t, selected = ct == i)
            },
            enabled = ready,
        ) { v -> if (Remote.put("island_glass_ct", v.toString())) ct = v }
        Divider()
        PickerRow(
            title = "玻璃帧率",
            valueText = if (fps <= 0) "跟随屏幕" else "$fps Hz",
            items = listOf(
                CouiMenuItem(value = 0, text = "跟随屏幕", selected = fps <= 0),
                CouiMenuItem(value = 60, text = "60 Hz", selected = fps == 60),
                CouiMenuItem(value = 90, text = "90 Hz", selected = fps == 90),
                CouiMenuItem(value = 120, text = "120 Hz", selected = fps == 120),
            ),
            enabled = ready,
        ) { v -> if (Remote.put("island_glass_fps", v.toString())) fps = v }
        Divider()
        SliderBlock(
            title = "模糊半径",
            valueText = if (blurPos < 0.0005f) "默认" else String.format("%.3f", blurPos),
            pos = blurPos,
            range = 0f..0.3f,
            steps = 59,
            enabled = ready,
            onChange = { blurPos = it },
            onFinish = { Remote.put("island_glass_blur", String.format("%.3f", blurPos)) },
            onReset = { blurPos = 0f; Remote.put("island_glass_blur", "0") },
        )
        Divider()
        SliderBlock(
            title = "折射强度",
            valueText = if (refrPos < 1f) "默认" else refrPos.roundToInt().toString(),
            pos = refrPos,
            range = 0f..300f,
            steps = 59,
            enabled = ready,
            onChange = { refrPos = it },
            onFinish = {
                Remote.put("island_glass_refr", if (refrPos < 1f) "-1" else refrPos.roundToInt().toString())
            },
            onReset = { refrPos = 0f; Remote.put("island_glass_refr", "-1") },
        )
        Divider()
        SliderBlock(
            title = "折射范围",
            valueText = if (rangePos < 1f) "默认" else rangePos.roundToInt().toString(),
            pos = rangePos,
            range = 0f..120f,
            steps = 119,
            enabled = ready,
            onChange = { rangePos = it },
            onFinish = {
                Remote.put("island_glass_refr_r", if (rangePos < 1f) "-1" else rangePos.roundToInt().toString())
            },
            onReset = { rangePos = 0f; Remote.put("island_glass_refr_r", "-1") },
        )
    }

    Footer(text = "点击右边数值恢复默认", color = colors.summary)
}

// ---------- 歌词 ----------

/** 歌词切换动画扩展枚举（island_tpl_anim_mode），顺序与 PortConfig.ANIM_* 一致。 */
private val LYRIC_ANIM_MODES: List<Pair<Int, String>> = listOf(
    0 to "跟随旧设置",
    1 to "无动画",
    2 to "柔和渐变",
    3 to "上滑交叉",
    4 to "下滑落入",
    5 to "横向推入",
    6 to "弹性微缩回弹",
    7 to "双语错峰上浮",
    8 to "柔光聚焦",
)

private val LYRIC_SWATCHES: List<Int> = listOf(
    0xFFFFFFFF.toInt(),
    0xFFD0D0D0.toInt(),
    0xFFFF5367.toInt(),
    0xFFFF902E.toInt(),
    0xFFFFD44F.toInt(),
    0xFF1AC58F.toInt(),
    0xFF3176EE.toInt(),
    0xFF9457ED.toInt(),
)

private fun weightLabel(w: Int): String = when (w) {
    300 -> "300 · 细"
    400 -> "400 · 常规"
    500 -> "500 · 中等"
    600 -> "600 · 半粗"
    700 -> "700 · 粗体"
    800 -> "800 · 特粗"
    900 -> "900 · 极粗"
    else -> w.toString()
}

private fun hexColor(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)

/** 读 ARGB 配置：设置页写十进制有符号 int，也兼容 "#RRGGBB" / "#AARRGGBB"。 */
private fun readArgbPref(key: String): Int {
    val raw = Remote.get(key, "0").trim()
    if (raw.isEmpty()) return 0
    return try {
        if (raw.startsWith("#")) {
            val h = raw.substring(1)
            when (h.length) {
                6 -> (0xFF000000L or h.toLong(16)).toInt()
                8 -> h.toLong(16).toInt()
                else -> 0
            }
        } else {
            raw.toInt()
        }
    } catch (t: Throwable) {
        0
    }
}

/** 只保留 HEX 输入允许的字符（# 最多一个且在最前，最多 7 位）。 */
private fun filterHexInput(raw: String): String {
    val sb = StringBuilder()
    for (ch in raw.trim()) {
        if (ch == '#' && sb.isEmpty()) {
            sb.append(ch)
        } else if (ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F') {
            if (sb.length < 7) sb.append(ch)
        }
        if (sb.length >= 7) break
    }
    return sb.toString()
}

/** 解析 6 位 RRGGBB（可带 #），返回不透明 ARGB；不合法返回 null。 */
private fun parseRgbHex(raw: String): Int? {
    val h = raw.trim().removePrefix("#")
    if (h.length != 6) return null
    for (ch in h) {
        if (!(ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F')) return null
    }
    return try {
        (0xFF000000L or h.toLong(16)).toInt()
    } catch (t: Throwable) {
        null
    }
}

/** 颜色行：显示当前色块与「自动/#RRGGBB」，点击展开简易色板 + HEX 输入。 */
@Composable
private fun LyricColorSection(
    colors: CouiPageColors,
    title: String,
    summary: String,
    value: Int,
    enabled: Boolean,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onChange: (Int) -> Unit,
) {
    RowScaffold(
        title = title,
        summary = summary,
        enabled = enabled,
        onClick = { onEditingChange(!editing) },
    ) {
        Box(
            modifier = Modifier
                .padding(start = 16.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(if (value == 0) Color(0xFFB0B0B0) else Color(value)),
        )
        RowValue(if (value == 0) "自动" else hexColor(value), enabled)
        RowChevron(enabled)
    }
    if (editing) {
        LyricColorEditor(colors, value, enabled, onChange)
    }
}

/** 简易色板 + HEX 输入：用已验证的 foundation BasicTextField，不引入未验证的 COUI 输入组件。 */
@Composable
private fun LyricColorEditor(
    colors: CouiPageColors,
    value: Int,
    enabled: Boolean,
    onChange: (Int) -> Unit,
) {
    var hex by remember(value) {
        mutableStateOf(if (value == 0) "" else hexColor(value))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CouiPageDefaults.rowPadding)
            .padding(top = 4.dp, bottom = 12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            for (c in LYRIC_SWATCHES) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 3.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(c))
                        .clickable(enabled = enabled) {
                            hex = hexColor(c)
                            onChange(c)
                        },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "HEX", kind = CouiTextKind.ItemSummary, color = colors.summary)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.title.copy(alpha = 0.06f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (hex.isEmpty()) {
                    Text(text = "留空 = 自动", kind = CouiTextKind.ItemSummary, color = colors.summary)
                }
                BasicTextField(
                    value = hex,
                    onValueChange = { raw ->
                        val next = filterHexInput(raw)
                        if (next != hex) {
                            hex = next
                            if (next.isEmpty()) {
                                onChange(0)
                            } else {
                                parseRgbHex(next)?.let(onChange)
                            }
                        }
                    },
                    enabled = enabled,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.title, fontSize = 15.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "恢复默认",
                kind = CouiTextKind.ItemSummary,
                color = if (enabled) colors.accent else colors.disabled,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled) {
                        hex = ""
                        onChange(0)
                    }
                    .padding(horizontal = 4.dp, vertical = 8.dp)
                    .semantics { contentDescription = "恢复默认颜色" },
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = if (value == 0) "自动" else hexColor(value),
                kind = CouiTextKind.ItemSummary,
                color = colors.summary,
            )
        }
    }
}

@Composable
private fun LyricsDetail(colors: CouiPageColors, ready: Boolean) {
    var lyricOn by remember { mutableStateOf(Remote.flag("island_lyric_on", true)) }
    var tplShow by remember { mutableStateOf(Remote.flag("island_tpl_show", true)) }
    var tplLeft by remember { mutableIntStateOf(Remote.number("island_tpl_left_mode", 1, 0, 7)) }
    var tplRight by remember { mutableIntStateOf(Remote.number("island_tpl_right_mode", 7, 0, 7)) }
    var tplNext by remember { mutableStateOf(Remote.flag("island_tpl_next", false)) }
    var tplWave by remember { mutableStateOf(Remote.flag("island_tpl_wave", false)) }
    var tplFadeEdge by remember { mutableStateOf(Remote.flag("island_tpl_fade_edge", true)) }
    var tplFadeLen by remember { mutableFloatStateOf(Remote.number("island_tpl_fade_len", 2, 2, 30).toFloat()) }
    var firstOff by remember { mutableFloatStateOf(Remote.number("island_tpl_first_dp", 0, 0, 120).toFloat()) }
    var tplSize by remember { mutableFloatStateOf(Remote.number("island_tpl_size", 12, 9, 18).toFloat()) }
    var tplScale by remember { mutableFloatStateOf(Remote.number("island_tpl_scale", 80, 50, 100).toFloat()) }
    var tplNarrow by remember { mutableStateOf(Remote.flag("island_tpl_narrow", false)) }
    var tplItalic by remember { mutableStateOf(Remote.flag("island_tpl_italic", false)) }
    var tplWeight by remember { mutableIntStateOf(Remote.number("island_tpl_weight", 1, 0, 2)) }
    var tplScroll by remember { mutableStateOf(Remote.flag("island_tpl_scroll", false)) }
    var tplAnim by remember { mutableIntStateOf(Remote.number("island_tpl_anim", 1, 0, 2)) }
    var tplShowTrans by remember { mutableStateOf(Remote.flag("island_tpl_show_trans", false)) }
    var tplAnimMode by remember { mutableIntStateOf(Remote.number("island_tpl_anim_mode", 0, 0, 8)) }
    var tplWeightMain by remember { mutableIntStateOf(Remote.number("island_tpl_weight_main", 0, 0, 900)) }
    var tplWeightSub by remember { mutableIntStateOf(Remote.number("island_tpl_weight_sub", 400, 300, 900)) }
    var colorMain by remember { mutableIntStateOf(readArgbPref("island_tpl_color_main")) }
    var colorUnsung by remember { mutableIntStateOf(readArgbPref("island_tpl_color_unsung")) }
    var colorTrans by remember { mutableIntStateOf(readArgbPref("island_tpl_color_trans")) }
    var colorEditing by remember { mutableStateOf("") }

    Group(colors = colors) {
        SwitchRow("歌词", "关掉后不再取歌词，岛里恢复系统原样", lyricOn, ready) { v ->
            if (Remote.put("island_lyric_on", if (v) "1" else "0")) lyricOn = v
        }
        Divider()
        SwitchRow("把歌词注入原子岛", "关掉后岛里不再显示歌词", tplShow, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_show", if (v) "1" else "0")) tplShow = v
        }
        Divider()
        PickerRow(
            title = "左侧显示",
            valueText = MODE_LABELS.getOrElse(tplLeft) { "空" },
            items = MODE_LABELS.mapIndexed { i, t ->
                CouiMenuItem(value = i, text = t, selected = tplLeft == i)
            },
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_left_mode", v.toString())) tplLeft = v }
        Divider()
        PickerRow(
            title = "右侧显示",
            valueText = MODE_LABELS.getOrElse(tplRight) { "空" },
            items = MODE_LABELS.mapIndexed { i, t ->
                CouiMenuItem(value = i, text = t, selected = tplRight == i)
            },
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_right_mode", v.toString())) tplRight = v }
        Divider()
        SwitchRow("显示下一句歌词", "关闭后只显示当前一句歌词", tplNext, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_next", if (v) "1" else "0")) tplNext = v
        }
        Divider()
        SwitchRow(
            "显示翻译歌词",
            "有当前句翻译时，下方一行改为翻译（优先于下一句歌词）",
            tplShowTrans,
            ready && lyricOn,
        ) { v ->
            if (Remote.put("island_tpl_show_trans", if (v) "1" else "0")) tplShowTrans = v
        }
        Divider()
        SwitchRow("音乐波形", "岛里的波形跟着显示", tplWave, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_wave", if (v) "1" else "0")) tplWave = v
        }
        Divider()
        SwitchRow("滚动边缘淡出", "歌词滚动时两侧文字渐隐", tplFadeEdge, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_fade_edge", if (v) "1" else "0")) tplFadeEdge = v
        }
    }

    Group(title = "版式", colors = colors) {
        SliderBlock(
            title = "首字偏移",
            valueText = "${firstOff.roundToInt()} dp",
            pos = firstOff,
            range = 0f..120f,
            steps = 23,
            enabled = ready && lyricOn,
            onChange = { firstOff = it },
            onFinish = { Remote.put("island_tpl_first_dp", firstOff.roundToInt().toString()) },
            onReset = { firstOff = 0f; Remote.put("island_tpl_first_dp", "0") },
        )
        Divider()
        SliderBlock(
            title = "淡出宽度",
            valueText = "${tplFadeLen.roundToInt()} dp",
            pos = tplFadeLen,
            range = 2f..30f,
            steps = 13,
            enabled = ready && lyricOn && tplFadeEdge,
            onChange = { tplFadeLen = it },
            onFinish = { Remote.put("island_tpl_fade_len", tplFadeLen.roundToInt().toString()) },
            onReset = { tplFadeLen = 2f; Remote.put("island_tpl_fade_len", "2") },
        )
        Divider()
        SliderBlock(
            title = "大小",
            valueText = tplSize.roundToInt().toString(),
            pos = tplSize,
            range = 9f..18f,
            steps = 8,
            enabled = ready && lyricOn,
            onChange = { tplSize = it },
            onFinish = { Remote.put("island_tpl_size", tplSize.roundToInt().toString()) },
            onReset = { tplSize = 12f; Remote.put("island_tpl_size", "12") },
        )
        Divider()
        SliderBlock(
            title = "多行模式文字大小比例",
            valueText = "${tplScale.roundToInt()}%",
            pos = tplScale,
            range = 50f..100f,
            steps = 9,
            enabled = ready && lyricOn,
            onChange = { tplScale = it },
            onFinish = { Remote.put("island_tpl_scale", tplScale.roundToInt().toString()) },
            onReset = { tplScale = 80f; Remote.put("island_tpl_scale", "80") },
        )
        Divider()
        SwitchRow("英数窄字体", "用浅灰色细体显示英数", tplNarrow, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_narrow", if (v) "1" else "0")) tplNarrow = v
        }
        Divider()
        SwitchRow("斜体", "英文数字用斜体", tplItalic, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_italic", if (v) "1" else "0")) tplItalic = v
        }
        Divider()
        PickerRow(
            title = "字重",
            valueText = when (tplWeight) { 0 -> "跟随系统"; 2 -> "粗体"; else -> "中等" },
            items = listOf(
                CouiMenuItem(value = 0, text = "跟随系统", selected = tplWeight == 0),
                CouiMenuItem(value = 1, text = "中等", selected = tplWeight == 1),
                CouiMenuItem(value = 2, text = "粗体", selected = tplWeight == 2),
            ),
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_weight", v.toString())) tplWeight = v }
        Divider()
        PickerRow(
            title = "主歌词字重",
            summary = "选「跟随旧字重」时由上面的字重决定",
            valueText = if (tplWeightMain <= 0) "跟随旧字重设置" else weightLabel(tplWeightMain),
            items = listOf(
                CouiMenuItem(value = 0, text = "跟随旧字重设置", selected = tplWeightMain <= 0),
            ) + (300..900 step 100).map { w ->
                CouiMenuItem(value = w, text = weightLabel(w), selected = tplWeightMain == w)
            },
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_weight_main", v.toString())) tplWeightMain = v }
        Divider()
        PickerRow(
            title = "翻译字重",
            summary = "双语翻译行的字重",
            valueText = weightLabel(tplWeightSub),
            items = (300..900 step 100).map { w ->
                CouiMenuItem(value = w, text = weightLabel(w), selected = tplWeightSub == w)
            },
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_weight_sub", v.toString())) tplWeightSub = v }
    }

    Group(title = "歌词颜色", colors = colors) {
        LyricColorSection(
            colors = colors,
            title = "已唱歌词",
            summary = "当前句的颜色",
            value = colorMain,
            enabled = ready && lyricOn,
            editing = colorEditing == "main",
            onEditingChange = { colorEditing = if (it) "main" else "" },
            onChange = { v ->
                colorMain = v
                Remote.put("island_tpl_color_main", v.toString())
            },
        )
        Divider()
        LyricColorSection(
            colors = colors,
            title = "未唱歌词",
            summary = "下一句 / 未唱的颜色",
            value = colorUnsung,
            enabled = ready && lyricOn,
            editing = colorEditing == "unsung",
            onEditingChange = { colorEditing = if (it) "unsung" else "" },
            onChange = { v ->
                colorUnsung = v
                Remote.put("island_tpl_color_unsung", v.toString())
            },
        )
        Divider()
        LyricColorSection(
            colors = colors,
            title = "翻译歌词",
            summary = "双语翻译行的颜色",
            value = colorTrans,
            enabled = ready && lyricOn,
            editing = colorEditing == "trans",
            onEditingChange = { colorEditing = if (it) "trans" else "" },
            onChange = { v ->
                colorTrans = v
                Remote.put("island_tpl_color_trans", v.toString())
            },
        )
    }

    Group(title = "动画", colors = colors) {
        SwitchRow("歌词滚动", "关闭后超出部分直接裁掉", tplScroll, ready && lyricOn) { v ->
            if (Remote.put("island_tpl_scroll", if (v) "1" else "0")) tplScroll = v
        }
        Divider()
        PickerRow(
            title = "歌词切换动画",
            summary = "轻量文字切换动画，流畅省电",
            valueText = LYRIC_ANIM_MODES.firstOrNull { it.first == tplAnimMode }?.second ?: "跟随旧设置",
            items = LYRIC_ANIM_MODES.map { (mode, label) ->
                CouiMenuItem(value = mode, text = label, selected = tplAnimMode == mode)
            },
            enabled = ready && lyricOn,
        ) { v -> if (Remote.put("island_tpl_anim_mode", v.toString())) tplAnimMode = v }
        if (tplAnimMode == 0) {
            Divider()
            PickerRow(
                title = "旧切换动画",
                summary = "上面的动画选「跟随旧设置」时生效",
                valueText = when (tplAnim) { 0 -> "无动效"; 2 -> "舒适"; else -> "高效" },
                items = listOf(
                    CouiMenuItem(value = 0, text = "无动效", selected = tplAnim == 0),
                    CouiMenuItem(value = 1, text = "高效", selected = tplAnim == 1),
                    CouiMenuItem(value = 2, text = "舒适", selected = tplAnim == 2),
                ),
                enabled = ready && lyricOn,
            ) { v -> if (Remote.put("island_tpl_anim", v.toString())) tplAnim = v }
        }
    }

    Footer(text = "点击右边数值恢复默认", color = colors.summary)
}

// ---------- 设置 ----------

/** 打开「所有文件访问权限」设置页（导出日志 / 备份 / 恢复需要读写 Download）。 */
private fun openAllFilesAccess(context: android.content.Context) {
    val pkg = Uri.parse("package:" + context.packageName)
    try {
        context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg))
    } catch (t: Throwable) {
        try {
            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        } catch (t2: Throwable) {
            android.util.Log.w("iOSBar", "open all-files access failed", t2)
        }
    }
}

@Composable
private fun SettingsPage(
    colors: CouiPageColors,
    ready: Boolean,
    checking: Boolean,
    onRestart: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenLicenses: () -> Unit,
    onResult: (String, String) -> Unit,
) {
    val context = LocalContext.current
    var hideIcon by remember { mutableStateOf(isLauncherHidden(context)) }
    var debug by remember { mutableStateOf(Remote.flag("island_glass_debug", false)) }

    Group(title = "系统", colors = colors) {
        LinkRow(
            title = "重启系统界面",
            summary = if (checking) "正在检查 root 权限…" else "只重启系统界面，不重启手机；状态栏没刷新时点这里",
            onClick = onRestart,
        )
        Divider()
        SwitchRow(
            title = "隐藏桌面图标",
            summary = "从桌面/抽屉隐藏 Vos；之后可从 LSPosed 管理器打开设置",
            checked = hideIcon,
        ) { v ->
            setLauncherHidden(context, v)
            hideIcon = v
            if (v) onResult("已隐藏桌面图标", "之后可从 LSPosed 管理器 → 模块 → 打开设置。")
        }
    }

    Group(title = "配置", colors = colors) {
        LinkRow(
            title = "备份配置",
            summary = "把当前设置导出为 JSON，保存到 Download 目录",
            enabled = ready,
            onClick = {
                if (!Tools.storageReady()) {
                    openAllFilesAccess(context)
                    onResult("需要文件权限", "请打开 Vos 的「所有文件访问权限」开关，回来再点一次备份。")
                } else {
                    val msg = Tools.backup()
                    val ok = !msg.startsWith("备份失败") && !msg.startsWith("未连接")
                    onResult(if (ok) "备份成功" else "备份失败", msg)
                }
            },
        )
        Divider()
        LinkRow(
            title = "恢复配置",
            summary = "读取最近一次备份并写回",
            enabled = ready,
            onClick = {
                if (!Tools.storageReady()) {
                    openAllFilesAccess(context)
                    onResult("需要文件权限", "请打开 Vos 的「所有文件访问权限」开关，回来再点一次恢复。")
                } else {
                    val msg = Tools.restoreLatest()
                    val ok = msg.startsWith("已恢复")
                    onResult(if (ok) "恢复成功" else "恢复失败", msg)
                }
            },
        )
    }

    Group(title = "诊断与日志", colors = colors) {
        LinkRow(
            title = "所有文件访问权限",
            summary = if (Tools.storageReady()) "已授权：备份、恢复与导出日志可用"
            else "未授权：备份、恢复与导出日志需要，点这里打开",
            onClick = { openAllFilesAccess(context) },
        )
        Divider()
        LinkRow(
            title = "导出日志",
            summary = "把完整日志另存到手机 Download 目录",
            onClick = {
                if (!Tools.storageReady()) {
                    openAllFilesAccess(context)
                    onResult("需要文件权限", "请打开 Vos 的「所有文件访问权限」开关，回来再点一次导出。")
                } else {
                    val msg = Tools.exportLog()
                    val ok = msg.startsWith("已导出")
                    onResult(if (ok) "导出成功" else "导出失败", msg)
                }
            },
        )
        Divider()
        SwitchRow(
            title = "记录诊断日志",
            summary = "排查问题时再打开，平时保持关闭",
            checked = debug,
            enabled = ready,
        ) { v ->
            if (Remote.put("island_glass_debug", if (v) "1" else "0")) debug = v
        }
    }

    Group(title = "关于", colors = colors) {
        InfoRow("软件名称", APP_NAME)
        Divider()
        InfoRow("版本", VERSION)
        Divider()
        RowScaffold(title = "系统版本") {
            RowValue(Build.DISPLAY, maxWidth = 260.dp)
        }
        Divider()
        InfoRow("Android 版本", "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
        Divider()
        InfoRow("设备型号", Build.MODEL)
        Divider()
        LinkRow(title = "开发者", summary = DEVELOPER, onClick = onOpenProfile)
        Divider()
        LinkRow(title = "开源声明", summary = "第三方组件与许可", onClick = onOpenLicenses)
    }

    Footer(
        text = "Vos · 仿 iOS 状态栏与原子岛玻璃。LSPosed 作用域勾选「系统界面」和「vivo 系统界面插件」。",
        color = colors.summary,
    )
}

@Composable
private fun LicensesPage(colors: CouiPageColors) {
    Group(title = "界面组件", colors = colors) {
        InfoRow("COUI-Kit", "ItosEO")
        Divider()
        InfoRow("Jetpack Compose", "Google")
        Divider()
        InfoRow("AndroidX Core / Lifecycle / Activity", "Google")
        Divider()
        InfoRow("AndroidX ProfileInstaller / Startup / Tracing", "Google")
        Divider()
        InfoRow("Guava ListenableFuture", "Google")
    }

    Group(title = "语言与模块框架", colors = colors) {
        InfoRow("Kotlin 标准库", "JetBrains")
        Divider()
        InfoRow("Kotlin 协程", "JetBrains")
        Divider()
        InfoRow("JetBrains Annotations", "JetBrains")
        Divider()
        InfoRow("JSpecify", "JSpecify")
        Divider()
        InfoRow("libxposed API", "LSPosed")
    }

    Group(title = "字体", colors = colors) {
        InfoRow("SF Pro Text", "Apple Inc.")
        Divider()
        InfoRow("Inter", "The Inter Project Authors")
    }

    Group(title = "移植与参考实现", colors = colors) {
        InfoRow("原子岛通知（消息 / 取件码 / 通话 / 充电岛）", "joelau0503 · 6I0IM77")
        Divider()
        InfoRow("HyperBar（歌词样式 / 来源增强参考）", "linainailiao-dev")
        Divider()
        InfoRow("Origin-AtomicLyric（歌词模块移植）", "ENDDREAM-ZM")
        Divider()
        InfoRow("FucSuperX（原子岛玻璃方案）", "LuZe0y")
        Divider()
        InfoRow("OpenCC（繁简/异体映射）", "BYVoid")
        Divider()
        InfoRow("音乐锁屏歌词（MusicLockLyric 1.0.5）", "陌语Moi")
    }

    Footer(
        text = "COUI-Kit 以 MPL-2.0 授权；FucSuperX、Origin-AtomicLyric 与 HyperBar 以 GPL-3.0 授权；Inter 以 SIL OFL 1.1 授权；"
            + "OpenCC 以 Apache-2.0 授权；SF Pro Text 版权归 Apple Inc.，仅供个人测试，不可商用再分发。其余组件均为 Apache-2.0；著作权归各自作者。",
        color = colors.summary,
    )
}

internal const val LAUNCHER_ALIAS = "com.vos.iosbar.Launcher"

internal fun isLauncherHidden(context: Context): Boolean =
    context.packageManager.getComponentEnabledSetting(
        android.content.ComponentName(context.packageName, LAUNCHER_ALIAS)
    ) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED

internal fun setLauncherHidden(context: Context, hidden: Boolean) {
    context.packageManager.setComponentEnabledSetting(
        android.content.ComponentName(context.packageName, LAUNCHER_ALIAS),
        if (hidden) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        android.content.pm.PackageManager.DONT_KILL_APP,
    )
}

private fun styleLabel(style: String): String = when (style) {
    "medium" -> "中"
    "folder" -> "文件夹"
    else -> "强"
}

private fun openProfile(context: Context) {
    val coolapk = Intent(Intent.ACTION_VIEW, Uri.parse(COOLAPK_URI)).apply {
        setPackage("com.coolapk.market")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(coolapk)
        return
    } catch (ignored: Throwable) {
    }
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(PROFILE_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    } catch (ignored: Throwable) {
    }
}

private suspend fun hasRoot(): Boolean = withContext(Dispatchers.IO) {
    try {
        val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        // 用户没点授权时 su 会一直等，这里最多等 5 秒
        if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
            p.destroy()
            return@withContext false
        }
        p.inputStream.bufferedReader().use { it.readText() }.contains("uid=0")
    } catch (t: Throwable) {
        false
    }
}

private fun restartSystemUi() {
    try {
        Runtime.getRuntime().exec(arrayOf("su", "-c", "kill -9 $(pidof com.android.systemui)"))
    } catch (ignored: Throwable) {
    }
}

/** 只强行停止系统桌面；桌面会在回到主屏/打开多任务时重新加载模块，不用软重启。 */
private fun restartLauncher() {
    try {
        Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop com.bbk.launcher2"))
    } catch (ignored: Throwable) {
    }
}
