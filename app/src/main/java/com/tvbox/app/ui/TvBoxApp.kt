package com.tvbox.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.util.Log
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.SaveableStateHolder
import com.tvbox.app.domain.continueWatching
import androidx.compose.ui.Modifier
import coil.compose.AsyncImage
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.ui.components.AppHeader
import com.tvbox.app.ui.components.AppNavigationRail
import com.tvbox.app.ui.components.CategoryPill
import com.tvbox.app.ui.components.DoubanHotPosterCard
import com.tvbox.app.ui.components.ErrorState
import com.tvbox.app.ui.components.HistoryItemCard
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.MoviePosterCard
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.PosterImage
import com.tvbox.app.ui.components.tvFocusScale

import com.tvbox.app.ui.theme.TvColors
import com.tvbox.app.ui.theme.TvDimens
import com.tvbox.app.ui.theme.TvLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.tvbox.app.ui.components.formatPlaybackPosition
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import com.tvbox.app.data.CustomCovers
import com.tvbox.app.data.HomeBackdrops

@Composable
fun TvBoxApp(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    onStartAiVoiceInput: () -> Unit = {},
    onStartUpdateDownload: () -> Unit = actions::startUpdateDownload,
    onInstallUpdate: (String) -> Unit = {},
    onOpenUpdateSettings: () -> Unit = {},
    onSaveUpdateApk: (String) -> Unit = {},
) {
    val screenStateHolder = rememberSaveableStateHolder()
    Box(modifier = Modifier.fillMaxSize()) {
        if (state.showCinemaNavigation) {
            Row(modifier = Modifier.fillMaxSize()) {
                AppNavigationRail(
                    screen = state.screen,
                    onHome = actions::openHome,
                    onAiRecommend = actions::openAiRecommend,
                    onSettings = actions::openSettings,
                )
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(1.dp)
                        .background(TvColors.TextTertiary.copy(alpha = 0.55f)),
                )
                Box(modifier = Modifier.weight(1f)) {
                    TvBoxScreen(
                        holder = screenStateHolder,
                        state = state,
                        actions = actions,
                        onStartAiVoiceInput = onStartAiVoiceInput,
                    )
                }
            }
        } else {
            TvBoxScreen(
                holder = screenStateHolder,
                state = state,
                actions = actions,
                onStartAiVoiceInput = onStartAiVoiceInput,
            )
        }
        // 门铃横幅：画在所有内容之上、所有弹窗之下。它不是 Dialog，不抢焦点，
        // 播放页全屏时也不会打断播放或吃掉遥控器按键。
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = androidx.compose.ui.Alignment.TopCenter,
        ) {
            DoorbellBannerHost()
        }
        val picker = state.homeSourcePicker
        if (picker != null) {
            HomeSourcePicker(
                picker = picker,
                lines = state.apiLines,
                current = state.preferredHomeApiLine,
                onScan = actions::startHomeSourceProbe,
                onSelect = actions::selectHomeSource,
                onDismiss = actions::dismissHomeSourcePicker,
            )
        } else {
            AppUpdateDialog(
                state = state,
                actions = actions,
                onStartUpdateDownload = onStartUpdateDownload,
                onInstallUpdate = onInstallUpdate,
                onSaveUpdateApk = onSaveUpdateApk,
            )
        }
        AppCoverEditorDialog(state = state, actions = actions)
        UpdateDownloadCard(
            state = state,
            onRetry = onStartUpdateDownload,
            onInstall = onInstallUpdate,
            onOpenSettings = onOpenUpdateSettings,
            onSaveApk = onSaveUpdateApk,
            modifier = Modifier.align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
        )
    }
}

@Composable
private fun UpdateDownloadCard(
    state: TvBoxUiState,
    onRetry: () -> Unit,
    onInstall: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSaveApk: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val update = state.availableUpdate ?: return
    if (state.updateDialogVisible || (!state.updateDownloading && state.updateDownloadedApkPath == null && state.updateError == null)) return
    Surface(
        modifier = modifier.width(240.dp), shape = RoundedCornerShape(14.dp),
        color = Color(0xEE151C19), contentColor = Color.White,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)), shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("更新 ${update.versionName}", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (state.updateDownloading) Text(state.updateDownloadProgress?.let { "$it%" } ?: "下载中",
                    style = MaterialTheme.typography.labelMedium, color = Color(0xFF7AE2BA))
            }
            if (state.updateDownloading) {
                val progress = state.updateDownloadProgress
                if (progress == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF7AE2BA), trackColor = Color.White.copy(alpha = 0.15f))
                Text("可继续使用，完成后打开安装界面", style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.65f))
            } else if (state.updateDownloadedApkPath != null) {
                Text(if (state.updateAwaitingInstallPermission) "下载完成，等待安装授权" else "下载完成",
                    style = MaterialTheme.typography.bodySmall)
                state.updateError?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.8f))
                }
                state.updateExportMessage?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.8f))
                }
                TextButton(onClick = { onInstall(state.updateDownloadedApkPath) }, enabled = !state.updateExporting) {
                    Text(when {
                        state.updateAwaitingInstallPermission -> "授权并安装"
                        state.updateError != null -> "重试安装"
                        else -> "安装更新"
                    }, color = Color.White)
                }
                TextButton(onClick = { onSaveApk(state.updateDownloadedApkPath) }, enabled = !state.updateExporting) {
                    Text(if (state.updateExporting) "正在保存…" else "保存安装包", color = Color.White)
                }
                if (state.updateAwaitingInstallPermission) {
                    TextButton(onClick = onOpenSettings) { Text("系统设置", color = Color.White) }
                }
            } else {
                Text(state.updateError.orEmpty(), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                TextButton(onClick = onRetry) { Text("重新下载", color = Color.White) }
            }
        }
    }
}

@Composable
private fun TvBoxScreen(
    holder: SaveableStateHolder,
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    onStartAiVoiceInput: () -> Unit,
) {
    holder.SaveableStateProvider(state.screen.name) {
        // 回归原版的单一顶部导航：不再有左侧竖导航，避免屏幕上同时出现两套入口。
        when (state.screen) {
            TvScreen.Home -> HomeScreen(state = state, actions = actions)
            TvScreen.History -> HistoryScreen(state = state, actions = actions)
            TvScreen.Search -> SearchScreen(state = state, actions = actions)
            TvScreen.Detail -> DetailScreen(state = state, actions = actions)
            TvScreen.Player -> PlayerScreen(state = state, actions = actions)
            TvScreen.Settings -> SettingsScreen(state = state, actions = actions)
            // 片库页：豆瓣榜单开着就用豆瓣（内容/评分来自豆瓣，播放地址来自本地源），
            // 关掉就回到原来从接口拉片的片库。
            TvScreen.NetPicks -> if (state.appSettings.doubanLibraryEnabled) {
                androidx.compose.runtime.LaunchedEffect(Unit) { actions.loadDoubanLibrary() }
                DoubanLibraryHome(state = state, actions = actions)
            } else {
                NetPicksScreen(state = state, actions = actions)
            }
            TvScreen.Backdrops -> BackdropsScreen(state = state, actions = actions)
            TvScreen.DirectPlay -> DirectPlayScreen(state = state, actions = actions)
            TvScreen.DirectChannels -> DirectChannelsScreen(state = state, actions = actions)
            TvScreen.ApiManage -> ApiManageScreen(state = state, actions = actions)
            TvScreen.AiRecommend -> AiRecommendScreen(
                state = state,
                actions = actions,
                onStartVoiceInput = onStartAiVoiceInput,
            )
        }
        // 「AI 口味训练」是全局弹窗，从设置里打开，任何页面之上都能出现
        if (state.tasteDialogOpen) {
            AiTasteDialog(
                tastes = state.aiTastes,
                onAdd = actions::addAiTaste,
                onRemove = actions::removeAiTaste,
                onDismiss = actions::closeTasteDialog,
                strict = state.appSettings.aiTasteStrict,
                onToggleStrict = actions::updateAiTasteStrict,
                memoryCount = state.aiSearchMemoryCount,
                onClearMemory = actions::clearAiSearchMemory,
            )
        }
    }
}

/**
 * 换海报弹窗：电视上给二维码，手机扫码打开网页。
 *
 * 为什么不直接在 App 里调 AI 生图：用户已经有自己的修图流程，
 * 电视只负责「把原图递出去」和「把改好的图收回来」，不烧 token。
 */
@Composable
private fun AppCoverEditorDialog(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val editor = state.coverEditor ?: return
    val qrBitmap = remember(editor.url) {
        runCatching { createQrBitmap(editor.url, 460) }.getOrNull()
    }
    val options = buildList {
        add(UpdateOption("关闭", true) { actions.closeCoverEditor() })
        if (editor.hasCustom) {
            add(
                UpdateOption(if (editor.isBackdrop) "恢复默认背景" else "恢复默认海报", true) {
                    actions.resetCover(if (editor.isBackdrop) CustomCovers.HOME_BACKDROP else editor.movieName)
                },
            )
        }
    }
    var index by remember(editor.url) { mutableIntStateOf(0) }
    val safeIndex = index.coerceIn(0, options.lastIndex)
    val dialogFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { dialogFocus.requestFocus() } }

    Dialog(
        onDismissRequest = actions::closeCoverEditor,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = TvColors.SurfaceRaised,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, TvColors.Border),
            modifier = Modifier
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionUp -> {
                            if (options.size > 1) {
                                index = (safeIndex - 1 + options.size) % options.size
                                true
                            } else false
                        }
                        Key.DirectionRight, Key.DirectionDown -> {
                            if (options.size > 1) {
                                index = (safeIndex + 1) % options.size
                                true
                            } else false
                        }
                        Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                            options.getOrNull(safeIndex)?.takeIf { it.enabled }?.action?.invoke()
                            true
                        }
                        Key.Back -> {
                            actions.closeCoverEditor()
                            true
                        }
                        else -> false
                    }
                }
                .focusRequester(dialogFocus)
                .focusable(),
        ) {
            Row(
                modifier = Modifier.padding(28.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
            ) {
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "扫码更换海报",
                        modifier = Modifier
                            .size(280.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
                Column(
                    modifier = Modifier.width(430.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (editor.isBackdrop) "更换首页背景图" else "更换海报 · ${editor.movieName}",
                        style = MaterialTheme.typography.titleLarge,
                        color = TvColors.TextPrimary,
                    )
                    Text("1. 手机连同一个 WiFi，扫左边的二维码", color = TvColors.TextSecondary)
                    if (editor.isBackdrop) {
                        Text("2. 页面上直接选一张你喜欢的照片（横图效果最好）", color = TvColors.TextSecondary)
                        Text("3. 传完电视立刻换背景，之后不管翻哪部片子背景都不动", color = TvColors.TextSecondary)
                    } else {
                        Text("2. 页面上方就是这张海报的高清原图，长按可存进手机相册", color = TvColors.TextSecondary)
                        Text("3. 在手机或电脑上修好图，点页面下方「上传新海报」", color = TvColors.TextSecondary)
                        Text("4. 传完电视立刻换图，回到列表就能看到", color = TvColors.TextSecondary)
                    }
                    Text(
                        text = "扫不动就在手机浏览器里手动打开：" + editor.url,
                        color = TvColors.TextTertiary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (editor.hasCustom) {
                        Text("当前使用的是你自己换的图", color = TvColors.AccentStrong)
                    }
                    editor.message?.let { Text(it, color = TvColors.AccentStrong) }
                    Row(
                        modifier = Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        options.forEachIndexed { i, option ->
                            val focused = i == safeIndex
                            Surface(
                                color = if (focused) TvColors.FocusRing else TvColors.Surface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    width = if (focused) 2.dp else 1.dp,
                                    color = if (focused) TvColors.FocusRing else TvColors.Border,
                                ),
                                modifier = Modifier.clickable { option.action() },
                            ) {
                                Text(
                                    text = option.label,
                                    color = if (focused) Color.Black else TvColors.TextPrimary,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUpdateDialog(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    onStartUpdateDownload: () -> Unit,
    onInstallUpdate: (String) -> Unit,
    onSaveUpdateApk: (String) -> Unit,
) {
    val update = state.availableUpdate ?: return
    if (!state.updateDialogVisible) return
    val downloadedApkPath = state.updateDownloadedApkPath
    // Material 的 AlertDialog 在电视上按钮拿不到焦点，这里自己画一个：
    // 焦点固定在弹窗上，左右键在选项间切换，确认键执行，返回键关闭。
    val options = mutableListOf<UpdateOption>()
    options += UpdateOption(
        label = when {
            state.updateDownloading -> "下载中"
            downloadedApkPath != null && state.updateAwaitingInstallPermission -> "授权并安装"
            downloadedApkPath != null && state.updateError != null -> "重试安装"
            downloadedApkPath != null -> "安装更新"
            state.updateError != null -> "重新下载"
            else -> "立即更新"
        },
        enabled = !state.updateDownloading && !state.updateExporting,
        action = {
            if (downloadedApkPath != null) onInstallUpdate(downloadedApkPath)
            else onStartUpdateDownload()
        },
    )
    if (downloadedApkPath != null) {
        options += UpdateOption(
            label = if (state.updateExporting) "正在保存…" else "保存安装包",
            enabled = !state.updateExporting,
            action = { onSaveUpdateApk(downloadedApkPath) },
        )
    }
    if (!update.force) {
        options += UpdateOption(
            label = "稍后再说",
            enabled = !state.updateDownloading,
            action = actions::dismissUpdateDialog,
        )
    }

    var selectedIndex by remember(update.versionCode, options.size) { mutableIntStateOf(0) }
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val dialogFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { dialogFocus.requestFocus() } }

    Dialog(
        onDismissRequest = { if (!state.updateDownloading) actions.dismissUpdateDialog() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = TvColors.SurfaceRaised,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, TvColors.Border),
            modifier = Modifier
                .width(680.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionUp -> {
                            if (options.size > 1) {
                                selectedIndex = (safeIndex - 1 + options.size) % options.size
                                true
                            } else false
                        }
                        Key.DirectionRight, Key.DirectionDown -> {
                            if (options.size > 1) {
                                selectedIndex = (safeIndex + 1) % options.size
                                true
                            } else false
                        }
                        Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                            options.getOrNull(safeIndex)?.takeIf { it.enabled }?.action?.invoke()
                            true
                        }
                        Key.Back -> {
                            if (!state.updateDownloading) actions.dismissUpdateDialog()
                            true
                        }
                        else -> false
                    }
                }
                .focusRequester(dialogFocus)
                .focusable(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "发现新版本 ${update.versionName}",
                    style = MaterialTheme.typography.headlineSmall,
                    color = TvColors.TextPrimary,
                )
                Text(
                    text = "当前版本可更新到 ${update.versionName}，请选择是否现在更新。",
                    color = TvColors.TextSecondary,
                )
                update.changelog.take(5).forEach { line ->
                    Text(
                        text = "· $line",
                        color = TvColors.TextTertiary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (state.updateDownloading) {
                    val progress = (state.updateDownloadProgress ?: 0).coerceIn(0, 100)
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("下载进度 $progress%", color = TvColors.TextSecondary)
                }
                if (downloadedApkPath != null) {
                    Text(
                        text = "安装包已下载完成，可直接安装或先保存到本机。",
                        color = TvColors.AccentStrong,
                    )
                }
                state.updateExportMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = TvColors.TextTertiary)
                }
                if (state.updateError != null) {
                    Text(state.updateError, color = TvColors.Danger)
                }
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    options.forEachIndexed { index, option ->
                        val focused = index == safeIndex
                        Surface(
                            color = when {
                                !option.enabled -> TvColors.Surface
                                focused -> TvColors.FocusRing
                                else -> TvColors.Surface
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                width = if (focused) 2.dp else 1.dp,
                                color = if (focused) TvColors.FocusRing else TvColors.Border,
                            ),
                            modifier = Modifier.clickable(enabled = option.enabled) { option.action() },
                        ) {
                            Text(
                                text = option.label,
                                color = when {
                                    !option.enabled -> TvColors.TextTertiary
                                    focused -> Color.Black
                                    else -> TvColors.TextPrimary
                                },
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 26.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private class UpdateOption(
    val label: String,
    val enabled: Boolean,
    val action: () -> Unit,
)

@Composable
private fun HomeScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    // 首页只走原来的「整屏剧照 + 悬浮导航」方案，豆瓣榜单只放在「片库」页里。
    CinemaHome(state = state, actions = actions)
}

/**
 * 旧版首页（顶部横栏 + 竖版海报网格）。
 *
 * 保留但不再挂到路由上：之前就是它和新首页同时绘制，把新界面整个盖住，
 * 用户看到的永远是旧样式。以后要回退可以改这里，但不要两个一起渲染。
 */
@Composable
private fun LegacyHomeScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    PageSurface { padding ->
        val homePadding = if (state.appSettings.theme == TvTheme.Default) {
            PaddingValues(start = TvDimens.PageHorizontalPadding, top = 20.dp, end = TvDimens.PageHorizontalPadding)
        } else padding
        BoxWithConstraints(Modifier.fillMaxSize().padding(homePadding)) {
            HomeContent(state, actions, maxWidth)
        }
    }
}

/**
 * 影院主题首页。
 *
 * 整屏铺当前推荐片的剧照当背景，顶部导航悬浮在图上而不是压一条横栏，
 * 标题、标签、简介压在左下，底部一条 16:9 横版剧集卡。
 * 这样首页就是「一屏一张大剧照」，不再是无尽的竖版海报网格。
 */
@Composable
internal fun CinemaHome(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision = CustomCovers.revision.intValue
    // 在线剧照库的变更计数：切来源、刷新清单后要重解码
    val onlineRevision = HomeBackdrops.revision.intValue
    // 首页一出来就趁这个空隙静默预取「全网推荐」首屏：
    // 用户从首页点进去的那几秒里，数据已经在后台备好了，页面直接铺满。
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(600)
        runCatching { actions.warmNetPicksInBackground() }
    }
    // AI 今日推荐：等首页背景先落定再请求，别和首屏抢带宽
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(200)
        runCatching { actions.loadDailyPick() }
    }
    // 首页已不再展示任何片单：片名/简介/按钮/海报条全部下线，
    // 只剩「剧照背景 + 左上 logo + 右上导航」。所以这里连网络都不用等。
    val hero = state.movies.firstOrNull()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background),
    ) {
        // 主视觉底图，两层叠：
        // 底层一定用网络海报（卡片行能显示的那张图），保证「至少有画」；
        // 上层若用户通过「换背景图」指定了本地图，再盖上去，加载失败也只是露出底层，不会整屏纯黑。
        // 背景跟着底部轮播条走：焦点落在第几张卡，整屏大图就换成那一部的剧照，
        // 焦点还在顶部导航/按钮行时落回主视觉那部。
        // 背景不再跟着光标跑：固定用「用户自己上传的那张」，没传过就用首页第一部的剧照。
        // 直接解码成 Bitmap 铺上去：Coil 对「同一个 File 路径」有缓存，
        // 换图后偶尔不肯重新读盘，这里绕开它，按版本号强制重解码。
        // 背景剧照库：全部解码好，10 秒一张自动轮播，跟底下选哪部片子完全无关。
        // 来源有两路（设置「背景剧照库」里切）：本地 = 用户自己上传的；
        // 在线 = 仓库下发的氛围剧照，清单每 30 分钟拉一次。在线图先落本地缓存再解码，
        // 网断了也只是退回上一批，不会整屏黑。
        // 列表本身跨重组保留：重解码期间旧图继续挂在屏上，不要先清空（清空=黑一下再闪一轮）
        var backdropImages by remember {
            mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap>>(emptyList())
        }
        // 只有「全部解码完」才允许启动轮播，避免解码过程中列表长度反复变化导致连跳
        var backdropReady by remember { mutableStateOf(false) }
        var backdropRefreshTick by remember { mutableIntStateOf(0) }
        // 在线模式：进首页时按 30 分钟节流同步一次清单；停留期间每 30 分钟再拉一次
        LaunchedEffect(Unit) {
            if (!HomeBackdrops.isOnline(context)) return@LaunchedEffect
            runCatching { HomeBackdrops.onlineFiles(context) }
            while (true) {
                kotlinx.coroutines.delay(HomeBackdrops.REFRESH_INTERVAL_MS)
                runCatching { HomeBackdrops.onlineFiles(context, force = true) }
                backdropRefreshTick += 1
            }
        }
        LaunchedEffect(revision, onlineRevision, state.homeBackdropRevision, backdropRefreshTick) {
            backdropReady = false
            val files = withContext(Dispatchers.IO) {
                runCatching { HomeBackdrops.activeFiles(context) }.getOrDefault(emptyList())
            }
            // 先全部解码到临时列表，最后一次性赋值：
            // 以前是「解码一张追加一张」，首页轮播的 key 又跟着列表长度走，
            // 于是开机那一秒里会连续随机跳好几张（用户看到的就是三四张秒切）。
            val acc = ArrayList<androidx.compose.ui.graphics.ImageBitmap>(files.size)
            files.forEach { file ->
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        val opts = android.graphics.BitmapFactory.Options().apply {
                            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                        }
                        android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
                    }.getOrNull()
                }
                if (bitmap != null) acc.add(bitmap.asImageBitmap())
                yield()
            }
            if (acc.isNotEmpty()) {
                backdropImages = acc.toList()
                backdropReady = true
                Log.i("YonoBackdrop", "首页背景就绪 ${acc.size} 张")            }
        }
        var backdropIndex by remember { mutableIntStateOf(0) }
        // key 用「是否就绪」，不再用张数：张数一变就重启协程是连跳的根因。
        LaunchedEffect(backdropReady, backdropImages.size) {
            if (!backdropReady || backdropImages.isEmpty()) return@LaunchedEffect
            // 就绪后随机选一次起点：回一趟首页就换一张，不会永远从第一张播起。
            backdropIndex = (0 until backdropImages.size).random()
            if (backdropImages.size <= 1) return@LaunchedEffect
            while (true) {
                kotlinx.coroutines.delay(HomeBackdrops.ROTATE_INTERVAL_MS)
                backdropIndex = (backdropIndex + 1) % backdropImages.size
            }
        }
        val customImage = backdropImages.getOrNull(backdropIndex)
        // 背景只由用户选的来源决定：本地=上传的，在线=在线剧照。
        // 两边都没图时留纯色底，不再拿首页那部剧的海报去凑，否则看起来就是两套图乱串。
        val posterBackdrop: String? = null
        if (posterBackdrop != null || customImage != null) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (posterBackdrop != null) {
                    AsyncImage(
                        model = coil.request.ImageRequest.Builder(context)
                            .data(posterBackdrop)
                            .size(1280, 720)
                            .crossfade(true)
                            .build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Medium,
                        // 不放 Modifier.blur：电视 GPU 上对整屏图层做 RenderEffect 有概率整层不出图，
                        // 表现就是「背景明明是有的，屏幕上却一片黑」。这里改成轻微放大 + 遮罩压暗。
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = 1.06f
                                scaleY = 1.06f
                                alpha = 0.92f
                            },
                    )
                }
                // 轮播切换用交叉淡入（Crossfade）：旧图慢慢退、新图慢慢进，
                // 不是硬切。两张图同时在屏上只有 1.2 秒，电视 GPU 扛得住。
                if (backdropImages.isNotEmpty()) {
                    Crossfade(
                        targetState = backdropIndex,
                        animationSpec = tween(durationMillis = 1200),
                        label = "homeBackdropFade",
                    ) { frameIndex ->
                        val frame = backdropImages.getOrNull(frameIndex)
                        if (frame != null) {
                            Image(
                                bitmap = frame,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = 1.02f
                                        scaleY = 1.02f
                                    },
                            )
                        }
                    }
                }
            }
        }
        // 左侧更暗保证标题/按钮可读，右侧留出画面；底部压黑给卡片行垫底
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0x8C000000),
                        0.42f to Color(0x38000000),
                        0.75f to Color(0x14000000),
                        1f to Color(0x08000000),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x2A000000),
                        0.45f to Color(0x0F000000),
                        0.72f to Color(0x5C000000),
                        1f to Color(0xB8000000),
                    ),
                ),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            CinemaTopBar(
                cursor = state.homeNavCursor,
                title = "YONOTV",
                subtitle = "羽诺家的电影院",
            )
            // 只有「真的发现新版本」或「出错」才提示；平时那行「已是最新版本」不占地方
            if (state.updateError != null || (state.availableUpdate != null && !state.updateChecking)) {
                Text(
                    text = when {
                        state.updateChecking -> "正在检查更新…"
                        state.updateError != null -> "检查更新失败：${state.updateError}"
                        else -> state.updateNotice ?: ""
                    },
                    color = if (state.updateError != null) Color(0xFFFFB74D) else TvColors.Accent,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 52.dp, vertical = 2.dp),
                )
            }
            // 首页只留「背景 + logo + 右上角导航」：
            // 片名/标签/简介、立即播放·详情·全网推荐三个按钮、底部 6 张海报条全部移除。
            Spacer(modifier = Modifier.weight(1f))
        }
        // 左下角 AI 今日推荐：一行小字卡，点一下（或按数字 0）直接进详情
        // 左下角 AI 今日推荐：无底衬的小字，光标能落进来上下滚动，多推几部
        if (state.dailyPick.isNotEmpty()) {
            DailyPickPanel(
                picks = state.dailyPick,
                cursor = state.dailyPickCursor,
                focused = state.homeNavCursor == HOME_DAILY_FOCUS,
                onPick = { index -> actions.openDailyPickAt(index) },
                onSyncCursor = { actions.syncDailyPickCursor(it) },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 25.dp, bottom = 26.dp),
            )
        }
        // 右下角 LED 读数带：自选股票 + 时钟，不带底板和边框，直接浮在剧照上
        LedTicker(
            codes = state.appSettings.ledStocks,
            visible = state.appSettings.ledStocksVisible,
            clockVisible = state.appSettings.ledClockVisible,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 32.dp, bottom = 18.dp),
        )
    }
}

/**
 * 首页左下角的「AI 今日推荐」：双列错开的极小字。
 * 左边一列片名（固定宽度对齐），右边一列一句话理由；整体只占左下角一小块，
 * 光标落进来以后在固定高度里上下滚动，多推几部也不撑版面。
 */
@Composable
private fun DailyPickPanel(
    picks: List<com.tvbox.app.data.AiDailyPick>,
    cursor: Int,
    focused: Boolean,
    onPick: (Int) -> Unit,
    onSyncCursor: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 列表内容循环重复到无限长：这样往下滚永远不会到底，也就看不出接缝
    val listState = remember(picks.size) { LazyListState(picks.size * 50) }
    // 没人操作时它就自己匀速往上走，一条接一条、不停：scrollBy 每帧挪一点像素
    LaunchedEffect(picks.size, focused) {
        if (focused || picks.size <= 2) return@LaunchedEffect
        while (true) {
            delay(16)
            runCatching { listState.scrollBy(0.55f) }
        }
    }
    // 光标一进入推荐区，先把高亮对齐到最上面那条
    LaunchedEffect(focused, picks.size) {
        if (!focused || picks.isEmpty()) return@LaunchedEffect
        onSyncCursor(listState.firstVisibleItemIndex.mod(picks.size))
    }
    // 按上下键切条目时，把选中的那条平滑滚到顶部
    LaunchedEffect(cursor, focused) {
        if (!focused || picks.isEmpty()) return@LaunchedEffect
        val first = listState.firstVisibleItemIndex
        val base = first - first.mod(picks.size)
        val target = base + cursor
        if (target != first) runCatching { listState.animateScrollToItem(target) }
    }
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(5.dp)
                    .background(TvColors.Accent.copy(alpha = 0.58f), RoundedCornerShape(50)),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "AI 今日推荐",
                color = TvColors.Accent.copy(alpha = 0.58f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
            )
        }
        // 标题和下面的片名贴紧，不留空档
        LazyColumn(
            state = listState,
            modifier = Modifier.width(640.dp).heightIn(max = 104.dp),
        ) {
            items(count = Int.MAX_VALUE) { raw ->
                val index = raw.mod(picks.size)
                val pick = picks[index]
                val selected = focused && index == cursor
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clickable { onPick(index) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .width(2.dp)
                            .height(if (selected) 24.dp else 0.dp)
                            .background(TvColors.Accent),
                    )
                    Spacer(Modifier.width(5.dp))
                    // 片名多长就占多宽，理由紧跟在后 14dp，不再用固定列宽留空档
                    Text(
                        text = pick.name,
                        color = if (selected) Color.White else Color(0xFFF5F1E8).copy(alpha = 0.62f),
                        fontSize = 22.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = pick.reason,
                        color = if (selected) Color(0xFFCFE6D8) else Color(0xFF8FA79B).copy(alpha = 0.78f),
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
        if (focused) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "按 ↓↑ 切换 · OK 直接看",
                color = Color.White.copy(alpha = 0.26f),
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun CinemaTopBar(cursor: Int, title: String, subtitle: String) {
    val items = listOf("片库", "历史", "搜索", "AI找片", "设置")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 52.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            // 副标题按自己的字号自然排，不再跟标题拉同宽（拉宽后字距被撑开，反而难看）
            val titleStyle = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold)
            val subStyle = MaterialTheme.typography.bodyMedium
            Text(
                text = buildAnnotatedString {
                    // YONO 保持白色，「TV」两个字母用品牌红
                    val cut = if (title.length > 4) title.length - 2 else title.length
                    withStyle(androidx.compose.ui.text.SpanStyle(color = Color.White)) {
                        append(title.substring(0, cut))
                    }
                    if (cut < title.length) {
                        withStyle(androidx.compose.ui.text.SpanStyle(color = Color(0xFFE53935))) {
                            append(title.substring(cut))
                        }
                    }
                },
                style = titleStyle,
                maxLines = 1,
            )
            Text(
                text = subtitle,
                style = subStyle,
                color = TvColors.TextSecondary,
                maxLines = 1,
                softWrap = false,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items.forEachIndexed { index, label ->
                val selected = cursor == index
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) TvColors.Accent else Color.White.copy(alpha = 0.12f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (selected) "▶ $label" else label,
                        color = if (selected) Color.Black else Color.White,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun CinemaTag(text: String) {
    Surface(
        color = Color.White.copy(alpha = 0.16f),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun CinemaStripCard(
    movie: com.tvbox.app.domain.Movie,
    revision: Int,
    cardWidth: androidx.compose.ui.unit.Dp,
    cardHeight: androidx.compose.ui.unit.Dp,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(cardWidth)
            .height(cardHeight)
            .clip(shape)
            .background(TvColors.Surface)
            .onFocusChanged { focused = it.isFocused }
            .then(
                when {
                    selected -> Modifier.border(4.dp, TvColors.Accent, shape)
                    focused -> Modifier.border(2.dp, TvColors.FocusRing, shape)
                    else -> Modifier
                },
            )
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        val model = remember(movie.name, revision) {
            CustomCovers.fileFor(movie.name) ?: movie.posterUrl.takeIf { it.isNotBlank() }
        }
        if (model != null) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(model)
                    .size(480, 720)
                    .build(),
                contentDescription = movie.name,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.58f to Color.Transparent,
                        0.78f to Color(0xB3000000),
                        1f to Color(0xF0000000),
                    ),
                ),
        )
        Text(
            text = movie.name,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun HomeContent(state: TvBoxUiState, actions: TvBoxViewModel, contentWidth: Dp) {
    val apiLineName = state.selectedApiLine?.name ?: "资源"
    val cinemaTheme = state.appSettings.theme == TvTheme.Cinema
    val homeSubtitle = when {
        state.isShowingDoubanHot -> "豆瓣热播 / 共 ${state.total} 部"
        state.doubanHotFallbackActive -> "$apiLineName 最近更新 / 共 ${state.total} 部"
        else -> "$apiLineName 数据 / 共 ${state.total} 部影片"
    }
    val allCategoryFocusRequester = remember { FocusRequester() }
    val navigationFocusRequester = remember { FocusRequester() }
    val navigationScope = rememberCoroutineScope()
    var forceNavigationVisible by remember { mutableStateOf(false) }
    var movingToNavigation by remember { mutableStateOf(false) }
    var navigationUpHeld by remember { mutableStateOf(false) }
    val movieGridState = rememberLazyGridState()
    val homeFocus = rememberReturnFocus()
    val homeTopContentVisible by remember {
        derivedStateOf { movieGridState.isAtStart() }
    }
    val showHomeTopContent = forceNavigationVisible || homeTopContentVisible || state.homeLoading || state.homeError != null
    LaunchedEffect(Unit) {
        if (homeFocus.lastKey == null) runCatching { allCategoryFocusRequester.requestFocus() }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP && navigationUpHeld) {
                    if (event.type == KeyEventType.KeyUp) navigationUpHeld = false
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyUp) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_1,
                    AndroidKeyEvent.KEYCODE_NUMPAD_1,
                    -> {
                        actions.openHistory()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_2,
                    AndroidKeyEvent.KEYCODE_NUMPAD_2,
                    -> {
                        actions.openSearch()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_3,
                    AndroidKeyEvent.KEYCODE_NUMPAD_3,
                    -> {
                        actions.openAiRecommend()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_6,
                    AndroidKeyEvent.KEYCODE_NUMPAD_6,
                    -> {
                        actions.openSettings()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_0,
                    AndroidKeyEvent.KEYCODE_NUMPAD_0,
                    -> {
                        actions.openDailyPick()
                        true
                    }
                    else -> false
                }
            },
    ) {
        AnimatedVisibility(visible = showHomeTopContent) {
            Column {
                val firstActionModifier = Modifier.focusRequester(navigationFocusRequester)
                if (cinemaTheme) {
                    AppHeader(
                        title = "首页",
                        subtitle = homeSubtitle,
                        onHistory = actions::openHistory,
                        onSearch = actions::openSearch,
                        firstActionModifier = firstActionModifier,
                    )
                } else {
                    DefaultHomeHeader(
                        sourceName = state.selectedApiLine?.name,
                        fontScale = state.appSettings.fontScale.typographyScale,
                        actions = actions,
                        firstActionModifier = firstActionModifier,
                    )
                }
                if (cinemaTheme && !state.isShowingDoubanHot) {
                    state.movies.firstOrNull()?.let { featuredMovie ->
                        FeaturedMovieHero(
                            movie = featuredMovie,
                            onOpen = { actions.openDetail(featuredMovie.id) },
                            focusModifier = firstActionModifier,
                        )
                        Spacer(modifier = Modifier.height(TvDimens.SectionGap))
                    }
                }
                HomeCategoryRows(
                    state = state,
                    contentWidth = contentWidth,
                    onHot = actions::selectDoubanHot,
                    onParent = actions::selectParentCategory,
                    onChild = actions::selectChildCategory,
                    hotCategoryModifier = Modifier.focusRequester(allCategoryFocusRequester),
                )
                Spacer(modifier = Modifier.height(if (cinemaTheme) 20.dp else 14.dp))
            }
        }
        MovieGrid(
            state = state,
            gridState = movieGridState,
            onMovieClick = actions::openDetail,
            onDoubanHotClick = actions::openDoubanHotDetail,
            onLoadMore = actions::loadNextPage,
            onRetryHome = { actions.refreshHome(forceRefresh = true) },
            focus = homeFocus,
            onContinue = { actions.resumeHistory(it, TvScreen.Home) },
            onFavoriteClick = actions::openFavorite,
            onMoveToNavigation = {
                navigationUpHeld = true
                forceNavigationVisible = true
                if (!movingToNavigation) {
                    movingToNavigation = true
                    navigationScope.launch {
                        try {
                            movieGridState.scrollToItem(0, 0)
                            // The navigation can be outside composition until AnimatedVisibility expands it.
                            for (attempt in 0..20) {
                                withFrameNanos { }
                                if (runCatching { navigationFocusRequester.requestFocus() }.getOrDefault(false)) break
                            }
                        } finally {
                            movingToNavigation = false
                        }
                    }
                }
            },
            onContentFocused = { if (!movingToNavigation) forceNavigationVisible = false },
            contentWidth = contentWidth,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun FeaturedMovieHero(
    movie: com.tvbox.app.domain.Movie,
    onOpen: () -> Unit,
    focusModifier: Modifier = Modifier,
) {
    val heroShape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 165.dp, max = 190.dp)
            .clip(heroShape)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(TvColors.Surface, TvColors.SurfaceOverlay, Color.Transparent),
                ),
            ),
    ) {
        PosterImage(
            movie = movie,
            modifier = Modifier
                .fillMaxSize()
                .alpha(0.38f),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            TvColors.Surface,
                            TvColors.SurfaceOverlay.copy(alpha = 0.82f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth(0.68f)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "今日热播",
                color = TvColors.AccentStrong,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = movie.name,
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(movie.year, movie.typeName, movie.remarks)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("  ·  "),
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (movie.description.isNotBlank()) {
                Text(
                    text = movie.description,
                    color = TvColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen, modifier = focusModifier) {
                    Text("播放")
                }
                TextButton(onClick = onOpen) {
                    Text("详情")
                }
            }
        }
    }
}

private const val HISTORY_COLUMNS = 6

/**
 * 历史页：跟片库同一套海报墙样式（一行标题 + 6 列 2:3 竖版海报），
 * 卡片左上角显示观看进度、右上角显示集数，底部压片名，海报下一行「线路 · 看到哪」。
 * 长按 OK 删单条、右上角清空历史都保留。
 */
@Composable
private fun HistoryScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val historyGrid = rememberLazyGridState()
    val historyFocus = rememberReturnFocus()
    // 续播线路已改为「播放过的落盘缓存 5 天」，历史页不再做现场预取。
    RestoreGridFocus(historyFocus, historyGrid, state.historyItems.mapIndexed { index, item -> "${item.apiLineId}:${item.movieId}" to index })

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 40.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("历史", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            Spacer(Modifier.width(12.dp))
            Text(
                text = if (state.historyItems.isEmpty()) "继续上次的线路、集数和进度"
                else "共 ${state.historyItems.size} 部 · 继续上次的线路、集数和进度",
                fontSize = 13.sp,
                color = HistoryMuted,
            )
            Spacer(Modifier.weight(1f))
            Text("长按 OK 删掉某条", fontSize = 13.sp, color = HistoryMuted)
            Spacer(Modifier.width(16.dp))
            HistoryPill(
                text = "清空历史",
                enabled = state.historyItems.isNotEmpty(),
                onClick = { actions.openHistoryClearConfirm() },
            )
        }

        // 清空确认条：直接铺在页面上，遥控器左右选、OK 确认，返回键等于取消
        if (state.historyClearConfirm) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF2A2A2A))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "确定清空全部观看历史？清空后无法从历史页继续播放。",
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                listOf("清空", "取消").forEachIndexed { index, label ->
                    val selected = state.historyClearCursor == index
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HistoryAccent else Color.White.copy(alpha = 0.14f))
                            .padding(horizontal = 22.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = if (selected) "▶ $label" else label,
                            color = if (selected) Color(0xFF121212) else Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        if (state.historyItems.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("暂无观看历史", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(14.dp))
                    Text("看过的片子会自动出现在这里，点一下接着看", color = HistoryMuted, fontSize = 14.sp)
                    Spacer(Modifier.height(18.dp))
                    HistoryPill(text = "去看影片", enabled = true, onClick = actions::goBack)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(HISTORY_COLUMNS),
                state = historyGrid,
                contentPadding = PaddingValues(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(state.historyItems, key = { "${it.apiLineId}:${it.movieId}" }) { item ->
                    HistoryPosterCard(
                        item = item,
                        onDelete = { actions.removeHistoryEntry(item.apiLineId, item.movieId) },
                        onClick = {
                            historyFocus.mark("${item.apiLineId}:${item.movieId}", state.historyItems.indexOf(item))
                            actions.resumeHistory(item, TvScreen.History)
                        },
                        modifier = historyFocus.modifier("${item.apiLineId}:${item.movieId}", state.historyItems.indexOf(item)),
                    )
                }
            }
        }
    }
}

private val HistoryAccent = Color(0xFF1ED760)
private val HistoryMuted = Color(0xFF9AA0A6)

@Composable
private fun HistoryPill(text: String, enabled: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = if (focused) 0.28f else 0.10f))
            .then(if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(8.dp)) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) Color(0xFFEDEDED) else Color(0xFF6A6A6A),
        )
    }
}

@Composable
private fun HistoryPosterCard(
    item: com.tvbox.app.domain.WatchHistoryItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var holdJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var longFired by remember { mutableStateOf(false) }
    // 长按 OK 删除：遥控器长按会连发 DOWN，只有计时器在跑时才不理它
    val deleteModifier = if (onDelete == null) Modifier else Modifier.onPreviewKeyEvent { event ->
        val isOk = event.key == androidx.compose.ui.input.key.Key.DirectionCenter ||
            event.key == androidx.compose.ui.input.key.Key.Enter ||
            event.key == androidx.compose.ui.input.key.Key.NumPadEnter
        if (!isOk) return@onPreviewKeyEvent false
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (holdJob?.isActive != true) {
                    longFired = false
                    holdJob = scope.launch {
                        delay(700)
                        longFired = true
                        onDelete()
                    }
                }
                true
            }
            KeyEventType.KeyUp -> {
                val fired = longFired
                holdJob?.cancel()
                holdJob = null
                longFired = false
                if (!fired) onClick()
                true
            }
            else -> false
        }
    }

    Column(
        modifier = modifier
            .then(deleteModifier)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(shape)
                .background(Color(0xFF181818))
                .then(if (focused) Modifier.border(3.dp, Color.White, shape) else Modifier),
        ) {
            if (item.posterUrl.isNotBlank()) {
                AsyncImage(
                    model = item.posterUrl,
                    contentDescription = item.movieName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(item.movieName.take(2), color = HistoryMuted, fontSize = 15.sp)
                }
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)), startY = 260f),
                ),
            )
            Text(
                text = item.movieName,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 10.dp),
            )
            // 左上：观看进度
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = if (item.progressPercent > 0) "${item.progressPercent}%" else "未开始",
                    color = HistoryAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            // 右上：集数
            val epText = item.episodeTitle.takeIf { it.isNotBlank() } ?: ""
            if (epText.isNotBlank()) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = epText,
                        color = Color(0xFFEDEDED),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            // 底部细进度条
            if (item.progressPercent > 0) {
                Box(
                    Modifier.align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color(0x33FFFFFF)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(item.progressPercent / 100f)
                            .fillMaxHeight()
                            .background(HistoryAccent),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (item.durationMs > 0) {
                "${item.sourceName} · 看到 ${formatPlaybackPosition(item.positionMs)}"
            } else {
                "${item.sourceName} · 已看到 ${formatPlaybackPosition(item.positionMs)}"
            },
            color = HistoryMuted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

@Composable
internal fun AiConfigDialog(state: TvBoxUiState, actions: TvBoxViewModel) {
    val isCustom = state.appSettings.aiProviderId == AiProviders.custom.id
    PhoneConfigDialog(
        title = if (isCustom) "手机扫码配置大模型" else "手机扫码配置 AI",
        instructions = if (isCustom) "在手机上填写 API 地址和 Key，然后获取或手动填写模型。"
            else "在手机上填写模型名称和 API Key，提交后同步到电视。",
        url = state.aiConfigServerUrl,
        savedMessage = state.aiConfigSavedMessage,
        error = state.aiConfigServerError,
        onRegenerate = actions::openAiConfigDialog,
        onClose = actions::closeAiConfigDialog,
    )
}

@Composable
internal fun VideoApiConfigDialog(state: TvBoxUiState, actions: TvBoxViewModel) {
    PhoneConfigDialog(
        title = "手机扫码批量添加接口",
        instructions = "手机上每行粘一条：名称,地址；也可以只粘地址。一次最多 50 条，重复自动跳过。",
        url = state.videoApiConfigServerUrl,
        savedMessage = state.videoApiConfigSavedMessage,
        error = state.videoApiConfigServerError,
        onRegenerate = actions::openVideoApiConfigDialog,
        onClose = actions::closeVideoApiConfigDialog,
    )
}

@Composable
internal fun PhoneConfigDialog(
    title: String,
    instructions: String,
    url: String?,
    savedMessage: String?,
    error: String?,
    onRegenerate: () -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            when {
                savedMessage != null -> Text(savedMessage, color = MaterialTheme.colorScheme.primary)
                error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                url == null -> Text("正在启动配置服务…")
                else -> Row(
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val qrBitmap = remember(url) { createQrBitmap(url, 320) }
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = title,
                        modifier = Modifier.size(200.dp),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(instructions, style = MaterialTheme.typography.bodyMedium)
                        Text("请使用同一局域网内的手机，二维码 5 分钟有效。")
                        Text(
                            text = url,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (error != null) SettingsActionButton(text = "重新生成", onClick = onRegenerate)
            else SettingsActionButton(text = if (savedMessage == null) "关闭" else "完成", onClick = onClose)
        },
        dismissButton = {
            if (error != null) TextButton(onClick = onClose) { Text("关闭") }
        },
    )
}

@Composable
internal fun SettingsActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .then(
                if (enabled) {
                    Modifier.tvFocusScale(
                        shape = shape,
                        idleBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.42f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .onFocusChanged { focused = enabled && (it.isFocused || it.hasFocus) }
            .clickable(enabled = enabled, onClick = onClick)
            .focusable(enabled = enabled),
        shape = shape,
        color = when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            focused -> MaterialTheme.colorScheme.primary
            selected -> TvColors.AccentSoft
            else -> TvColors.Surface
        },
        contentColor = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            focused -> MaterialTheme.colorScheme.onPrimary
            selected -> TvColors.AccentStrong
            else -> MaterialTheme.colorScheme.onSurface
        },
        tonalElevation = if (focused) 8.dp else 0.dp,
        shadowElevation = if (focused) 10.dp else 0.dp,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeCategoryRows(
    state: TvBoxUiState,
    contentWidth: Dp,
    onHot: () -> Unit,
    onParent: (Int) -> Unit,
    onChild: (Int) -> Unit,
    hotCategoryModifier: Modifier = Modifier,
) {
    val defaultHome = state.appSettings.theme == TvTheme.Default
    val showCount = defaultHome && state.total > 0 && !state.homeLoading && state.homeError == null
    val inlineCount = showCount && contentWidth >= (640 * state.appSettings.fontScale.typographyScale).dp
    val parentCategories = state.categories.filter { it.parentId == 0 }
    val selectedParent = state.selectedParentCategoryId
        ?.let { parentId -> state.categories.firstOrNull { it.id == parentId } }
    val childCategories = selectedParent
        ?.let { parent -> state.categories.filter { it.parentId == parent.id } }
        .orEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = if (defaultHome) 3.dp else 0.dp),
            ) {
                item {
                    HomeCategory(
                        label = "热播",
                        selected = state.homeFeedMode == HomeFeedMode.DoubanHot,
                        defaultHome = defaultHome,
                        onClick = onHot,
                        modifier = hotCategoryModifier,
                    )
                }
                items(parentCategories, key = { it.id }) { category ->
                    val label = if (defaultHome) when (category.name) {
                        "电影片", "综艺片", "动漫片" -> category.name.removeSuffix("片")
                        else -> category.name
                    } else category.name
                    HomeCategory(
                        label = label,
                        selected = state.selectedParentCategoryId == category.id,
                        defaultHome = defaultHome,
                        onClick = { onParent(category.id) },
                    )
                }
            }
            if (inlineCount) DefaultHomeFeedCount(state.total, state.page)
        }
        if (selectedParent != null && childCategories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    HomeCategory(
                        label = selectedParent.allChildrenLabel(),
                        selected = state.selectedCategoryId == null,
                        defaultHome = defaultHome,
                        onClick = { onParent(selectedParent.id) },
                    )
                }
                items(childCategories, key = { it.id }) { category ->
                    HomeCategory(
                        label = category.name,
                        selected = state.selectedCategoryId == category.id,
                        defaultHome = defaultHome,
                        onClick = { onChild(category.id) },
                    )
                }
            }
        }
        if (showCount && !inlineCount) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                DefaultHomeFeedCount(state.total, state.page)
            }
        }
    }
}

@Composable
private fun HomeCategory(
    label: String,
    selected: Boolean,
    defaultHome: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (defaultHome) DefaultHomeCategory(label, selected, onClick, modifier)
    else CategoryPill(label, selected, onClick, modifier)
}

private fun LazyGridState.isAtStart(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

private fun Modifier.homeNavigationUp(
    enabled: () -> Boolean,
    onMoveToNavigation: () -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    val keyEvent = event.nativeKeyEvent
    if (keyEvent.keyCode != AndroidKeyEvent.KEYCODE_DPAD_UP || !enabled()) {
        false
    } else {
        if (event.type == KeyEventType.KeyDown && keyEvent.repeatCount == 0) onMoveToNavigation()
        true
    }
}

@Composable
private fun MovieGrid(
    state: TvBoxUiState,
    gridState: LazyGridState,
    onMovieClick: (Int) -> Unit,
    onDoubanHotClick: (com.tvbox.app.domain.DoubanHotItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetryHome: () -> Unit,
    contentWidth: Dp,
    focus: ReturnFocus,
    onContinue: (com.tvbox.app.domain.WatchHistoryItem) -> Unit,
    onFavoriteClick: (com.tvbox.app.data.FavoriteItem) -> Unit,
    onMoveToNavigation: () -> Unit,
    onContentFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var loadMoreFocused by remember { mutableStateOf(false) }
    val contextKey = "${state.selectedApiLineId}:${state.homeFeedMode}:${state.selectedParentCategoryId}:${state.selectedCategoryId}"
    var savedContext by rememberSaveable { mutableStateOf(contextKey) }
    LaunchedEffect(contextKey) {
        if (savedContext != contextKey) {
            if (focus.lastKey?.startsWith("continue:") != true) focus.reset()
            gridState.scrollToItem(0)
            savedContext = contextKey
        }
        loadMoreFocused = false
    }
    val recent = state.historyItems.continueWatching()
    val feedUnavailable = state.homeLoading || state.homeError != null
    val defaultHome = state.appSettings.theme == TvTheme.Default
    val showFeedTitle = defaultHome && !feedUnavailable && state.homeItemCount > 0
    val itemOffset = listOf(
        recent.isNotEmpty(), state.favorites.isNotEmpty(), state.homeNotice != null, showFeedTitle,
    ).count { it }
    val gridGap = if (defaultHome) 16.dp else 18.dp
    val minPosterWidth = TvLayout.PosterGridMinWidth
    val posterSlots = ((contentWidth + gridGap) / (minPosterWidth * 0.9f + gridGap)).toInt().coerceIn(1, 6)
    // 影院主题的首页按「精选位」来排：10 部、每行 5 部，不再无限往下堆，
    // 整屏一屏半就能看完，视觉上更像影院海报墙。要看全部走搜索页。
    val cinemaHome = state.appSettings.theme == TvTheme.Cinema
    val columns = when {
        defaultHome -> GridCells.Fixed(posterSlots)
        cinemaHome -> GridCells.Fixed(5)
        else -> GridCells.Fixed(6)
    }
    val displayMovies = if (cinemaHome) state.movies.take(10) else state.movies
    val resumeGap = if (defaultHome) 16.dp else 12.dp
    val resumeSlots = ((contentWidth + resumeGap) / (144.dp + resumeGap)).toInt().coerceIn(1, 4)
    val resumeWidth = if (defaultHome) (contentWidth - resumeGap * (resumeSlots - 1)) / resumeSlots else 220.dp
    val focusItems = recent.map { "continue:${it.apiLineId}:${it.movieId}" to 0 } +
        if (state.isShowingDoubanHot) state.doubanHotMovies.mapIndexed { index, item -> "douban:${item.doubanId}" to index + itemOffset }
        else state.movies.mapIndexed { index, movie -> "${movie.apiLineId}:${movie.id}" to index + itemOffset }
    RestoreGridFocus(focus, gridState, focusItems)
    fun posterFocusModifier(key: String, index: Int): Modifier {
        val modifier = focus.modifier(key, index + itemOffset)
            .onFocusChanged { if (it.hasFocus) onContentFocused() }
        // A scrolled-away heading can also hide the navigation when the history strip is absent.
        return if (defaultHome && recent.isEmpty() && index < posterSlots) {
            modifier.homeNavigationUp(enabled = { !gridState.isAtStart() }, onMoveToNavigation)
        } else modifier
    }
    Column(modifier = modifier.fillMaxSize()) {
        if (!defaultHome && !feedUnavailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (state.isShowingDoubanHot) "豆瓣热播" else "正在热播",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "${state.homeItemCount} / ${state.total} 部",
                    color = TvColors.TextSecondary,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        LazyVerticalGrid(
            columns = columns,
            state = gridState,
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(gridGap),
            verticalArrangement = Arrangement.spacedBy(if (defaultHome) 14.dp else 22.dp),
            modifier = Modifier.weight(1f),
        ) {
            if (recent.isNotEmpty()) {
                item(key = "continue-watching", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(bottom = if (defaultHome) 0.dp else 16.dp)) {
                        if (defaultHome) DefaultHomeSectionTitle("继续观看")
                        else Text("继续观看", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(if (defaultHome) 10.dp else 8.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(resumeGap),
                            modifier = Modifier.homeNavigationUp(enabled = { true }, onMoveToNavigation).focusGroup(),
                        ) {
                            items(recent, key = { "${it.apiLineId}:${it.movieId}" }) { history ->
                                val key = "continue:${history.apiLineId}:${history.movieId}"
                                val open = {
                                    focus.mark(key, 0)
                                    onContinue(history)
                                }
                                val cardModifier = Modifier.width(resumeWidth).then(focus.modifier(key, 0))
                                    .onFocusChanged { if (it.hasFocus) onContentFocused() }
                                if (defaultHome) DefaultHomeResumeCard(history, open, cardModifier)
                                else HistoryItemCard(history, open, cardModifier)
                            }
                        }
                    }
                }
            }
            if (state.favorites.isNotEmpty()) {
                item(key = "home-favorites", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(bottom = if (defaultHome) 0.dp else 16.dp)) {
                        if (defaultHome) DefaultHomeSectionTitle("我在追的剧")
                        else Text("我在追的剧", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(if (defaultHome) 10.dp else 8.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(resumeGap),
                            modifier = Modifier.homeNavigationUp(enabled = { true }, onMoveToNavigation).focusGroup(),
                        ) {
                            items(
                                items = state.favorites.take(12),
                                key = { "fav:${it.apiLineId}:${it.movieId}" },
                            ) { favorite ->
                                val key = "fav:${favorite.apiLineId}:${favorite.movieId}"
                                val open = {
                                    focus.mark(key, 0)
                                    onFavoriteClick(favorite)
                                }
                                val cardModifier = Modifier.width(resumeWidth)
                                    .then(focus.modifier(key, 0))
                                    .onFocusChanged { if (it.hasFocus) onContentFocused() }
                                if (defaultHome) DefaultHomeFavoriteCard(favorite, open, cardModifier)
                                else DefaultHomeFavoriteCard(favorite, open, cardModifier)
                            }
                        }
                    }
                }
            }
            if (feedUnavailable) {
                item(key = "home-feed-status", span = { GridItemSpan(maxLineSpan) }) {
                    val statusModifier = Modifier.fillMaxWidth().heightIn(min = 180.dp)
                    if (state.homeLoading) {
                        LoadingState("正在加载影片", statusModifier)
                    } else {
                        ErrorState(checkNotNull(state.homeError), onRetryHome, statusModifier)
                    }
                }
                return@LazyVerticalGrid
            }
            state.homeNotice?.let { notice ->
                item(key = "home-feed-notice", span = { GridItemSpan(maxLineSpan) }) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.dp),
                        color = TvColors.SurfaceRaised,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = notice,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            color = TvColors.TextSecondary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            if (showFeedTitle) {
                item(key = "home-feed-title", span = { GridItemSpan(maxLineSpan) }) {
                    DefaultHomeSectionTitle(if (state.isShowingDoubanHot) "豆瓣热播剧集" else "影视列表")
                }
            }
            if (state.isShowingDoubanHot) {
                itemsIndexed(state.doubanHotMovies, key = { _, item -> item.doubanId.ifBlank { item.title } }) { index, item ->
                    val key = "douban:${item.doubanId}"
                    val open = {
                        focus.mark(key, index + itemOffset)
                        onDoubanHotClick(item)
                    }
                    val cardModifier = posterFocusModifier(key, index)
                    val resolving = state.resolvingDoubanHotId == item.doubanId
                    if (defaultHome) DefaultHomeDoubanCard(item, resolving, open, cardModifier)
                    else DoubanHotPosterCard(item, resolving, open, cardModifier, posterAspectRatio = 0.78f)
                }
            } else {
                itemsIndexed(displayMovies, key = { _, movie -> "${movie.apiLineId}-${movie.id}" }) { index, movie ->
                    val key = "${movie.apiLineId}:${movie.id}"
                    val open = {
                        focus.mark(key, index + itemOffset)
                        onMovieClick(movie.id)
                    }
                    val cardModifier = posterFocusModifier(key, index)
                    if (defaultHome) DefaultHomeMovieCard(movie, open, cardModifier)
                    else MoviePosterCard(movie, open, cardModifier, posterAspectRatio = 0.78f)
                }
            }
            if (!cinemaHome && (state.canLoadMore || state.loadingMore)) {
                item(key = "home-load-more", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Button(
                            onClick = {
                                if (!state.loadingMore) {
                                    onLoadMore()
                                }
                            },
                            modifier = Modifier.onFocusChanged { focusState ->
                                if (focusState.isFocused) {
                                    if (!loadMoreFocused && state.canLoadMore && !state.homeLoadMoreFailed) {
                                        onLoadMore()
                                    }
                                    loadMoreFocused = true
                                } else {
                                    loadMoreFocused = false
                                }
                            },
                        ) {
                            Text(when {
                                state.loadingMore -> "加载中..."
                                state.homeLoadMoreFailed -> "加载失败，重试本页"
                                else -> "加载更多"
                            })
                        }
                    }
                }
            } else if (state.homeItemCount > 0) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = "已经到底了",
                        modifier = Modifier.padding(vertical = 16.dp),
                        color = TvColors.TextSecondary,
                    )
                }
            }
        }
    }
}

private fun Category.allChildrenLabel(): String {
    val baseName = name.removeSuffix("片")
    return "全部$baseName"
}

internal fun createQrBitmap(content: String, size: Int): Bitmap {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) {
                android.graphics.Color.BLACK
            } else {
                android.graphics.Color.WHITE
            }
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
