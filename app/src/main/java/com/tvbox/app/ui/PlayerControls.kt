package com.tvbox.app.ui

import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tvbox.app.domain.PlaySource
import com.tvbox.app.domain.VideoScaleMode
import com.tvbox.app.ui.components.ShortcutKeyLabel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerControls(
    title: String,
    sources: List<PlaySource>,
    sourceIndex: Int,
    episodeIndex: Int,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    speed: Float,
    panel: PlayerPanel,
    videoScaleMode: VideoScaleMode,
    defaultIntroSeconds: Int,
    introSecondsOverride: Int?,
    onIntroSeconds: (Int?) -> Unit,
    outroSecondsOverride: Int? = null,
    onMarkIntro: () -> Unit = {},
    onMarkOutro: () -> Unit = {},
    onNotInterested: () -> Unit = {},
    onPanel: (PlayerPanel) -> Unit,
    onToggle: () -> Unit,
    onEpisode: (Int) -> Unit,
    onSource: (Int) -> Unit,
    onCycleSpeed: () -> Unit,
    onVideoScale: (VideoScaleMode) -> Unit,
    onSeek: (Long) -> Unit,
    onInteraction: () -> Unit,
    onScrubbing: (Boolean) -> Unit,
    danmakuEnabled: Boolean = false,
    onToggleDanmaku: () -> Unit = {},
    subtitleLabel: String = "字幕",
    subtitleActive: Boolean = false,
    subtitleTracks: List<com.tvbox.app.data.SubtitleTrack> = emptyList(),
    subtitleStatus: String? = null,
    subtitleSelected: String? = null,
    onPickSubtitle: (com.tvbox.app.data.SubtitleTrack?) -> Unit = {},
    onRescanSubtitle: () -> Unit = {},
    subtitleOffsetMs: Long = 0L,
    onShiftSubtitle: (Long) -> Unit = {},
    favorited: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val source = sources[sourceIndex]
    val buttonScroll = rememberScrollState()
    var progressFocused by remember { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    val settingsButtonFocus = remember { FocusRequester() }
    var settingsOpened by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Float?>(null) }
    var lastSeekTime by remember { mutableStateOf(Long.MIN_VALUE) }
    LaunchedEffect(panel) {
        if (panel == PlayerPanel.None) {
            (if (settingsOpened) settingsButtonFocus else playFocus).requestPlayerControlFocus()
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sidebarOpen = panel != PlayerPanel.None
        val sidebarWidth = if (sidebarOpen) playerSettingsWidthDp(maxWidth.value.toInt()).dp else 0.dp
        val barWidth = maxWidth - sidebarWidth
        val compact = barWidth < 800.dp
        val barFocus = Modifier.focusProperties { canFocus = !sidebarOpen }
        if (!sidebarOpen || barWidth >= 320.dp) Surface(
            modifier = Modifier.align(Alignment.BottomStart).padding(end = sidebarWidth).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))))
                .windowInsetsPadding(WindowInsets.safeDrawing).testTag("player_controls"),
            color = Color.Transparent, contentColor = Color.White,
        ) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("$title · ${source.episodes.getOrNull(episodeIndex)?.title.orEmpty()} · 线路 ${sourceIndex + 1}/${sources.size}  ↑换源",
                    style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatPlayerTime(preview?.toLong() ?: positionMs), modifier = Modifier.width(66.dp),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), color = Color.White.copy(alpha = 0.8f))
                    Slider(
                        value = preview ?: positionMs.toFloat().coerceIn(0f, durationMs.coerceAtLeast(1).toFloat()),
                        onValueChange = { preview = it; onScrubbing(true); onInteraction() },
                        onValueChangeFinished = {
                            preview?.let { onSeek(it.toLong()) }; preview = null; onScrubbing(false)
                        },
                        valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(), enabled = durationMs > 0,
                        thumb = {
                            Box(Modifier.size(if (progressFocused) 18.dp else 12.dp)
                                .background(Color.White, CircleShape))
                        },
                        track = { slider ->
                            val fraction = ((slider.value - slider.valueRange.start) /
                                (slider.valueRange.endInclusive - slider.valueRange.start).coerceAtLeast(1f)).coerceIn(0f, 1f)
                            Canvas(Modifier.fillMaxWidth().height(if (progressFocused) 5.dp else 3.dp)) {
                                val center = size.height / 2
                                drawLine(Color.White.copy(alpha = 0.28f), Offset(0f, center), Offset(size.width, center), size.height, StrokeCap.Round)
                                drawLine(Color(0xFF7AE2BA), Offset(0f, center), Offset(size.width * fraction, center), size.height, StrokeCap.Round)
                            }
                        },
                        modifier = barFocus.weight(1f).height(36.dp).padding(horizontal = 8.dp)
                            .onFocusChanged { progressFocused = it.isFocused }
                            .testTag("player_progress").onPreviewKeyEvent { event ->
                            val delta = when (event.nativeKeyEvent.keyCode) {
                                NativeKeyEvent.KEYCODE_DPAD_LEFT -> -10_000L
                                NativeKeyEvent.KEYCODE_DPAD_RIGHT -> 10_000L
                                else -> return@onPreviewKeyEvent false
                            }
                            onInteraction()
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.nativeKeyEvent.repeatCount == 0 || lastSeekTime == Long.MIN_VALUE ||
                                    event.nativeKeyEvent.eventTime - lastSeekTime >= 150) {
                                    preview = ((preview?.toLong() ?: positionMs) + delta).coerceIn(0, durationMs.coerceAtLeast(0)).toFloat()
                                    lastSeekTime = event.nativeKeyEvent.eventTime
                                }
                                onScrubbing(true)
                            } else if (event.type == KeyEventType.KeyUp) {
                                preview?.let { onSeek(it.toLong()) }; preview = null; onScrubbing(false)
                                lastSeekTime = Long.MIN_VALUE
                            }
                            true
                        },
                    )
                    Text(if (durationMs > 0) formatPlayerTime(durationMs) else "--:--", modifier = Modifier.width(66.dp),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), color = Color.White.copy(alpha = 0.8f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().then(if (compact) Modifier.horizontalScroll(buttonScroll) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    ControlButton(if (playing) "暂停" else "播放", onToggle,
                        Modifier.focusRequester(playFocus).then(barFocus), primary = true)
                    ControlButton(
                        "上一集", { onEpisode(episodeIndex - 1) }, barFocus,
                        dimmed = episodeIndex <= 0, shortcutKey = 1,
                    )
                    ControlButton(
                        "下一集", { onEpisode(episodeIndex + 1) }, barFocus,
                        dimmed = episodeIndex >= source.episodes.lastIndex, shortcutKey = 3,
                    )
                    // 手动标注：片头结束处点一下记本剧片头长度，片尾开始处点一下记片尾长度，
                    // 之后就靠这两个点自动跳，不再靠猜默认值。
                    ControlButton(
                        if (introSecondsOverride != null) "片头 ${introSecondsOverride} 秒" else "设片头",
                        { onMarkIntro(); onInteraction() },
                        barFocus,
                        primary = introSecondsOverride != null,
                    )
                    ControlButton(
                        if (outroSecondsOverride != null) "片尾 ${outroSecondsOverride} 秒" else "设片尾",
                        { onMarkOutro(); onInteraction() },
                        barFocus,
                        primary = outroSecondsOverride != null,
                    )
                    if (!compact) Spacer(Modifier.weight(1f))
                    // 弹幕开关放在这儿：人就在播放页，按一下开、再按一下关，不用退回设置
                    ControlButton(
                        if (danmakuEnabled) "弹幕 开" else "弹幕 关",
                        { onToggleDanmaku(); onInteraction() },
                        barFocus,
                    )
                    // 字幕：点开就是「网上找字幕」的列表，加载过的这里会显示成亮着的状态
                    ControlButton(
                        subtitleLabel,
                        { onPanel(PlayerPanel.Subtitles); onInteraction() },
                        barFocus,
                        primary = subtitleActive,
                    )
                    ControlButton(formatPlaybackSpeed(speed), onCycleSpeed, barFocus)
                    // 不感兴趣：不是删片，是告诉画像"这类别推了"，按一次这个类型就降权
                    ControlButton("不感兴趣", { onNotInterested(); onInteraction() }, barFocus)
                    ControlButton(if (favorited) "已追剧" else "追剧", {
                        onToggleFavorite(); onInteraction()
                    }, barFocus, primary = favorited)
                    if (!sidebarOpen) {
                        ControlButton("设置", {
                            settingsOpened = true
                            onPanel(PlayerPanel.Settings)
                        }, Modifier.focusRequester(settingsButtonFocus))
                    }
                }
            }
        }
        if (sidebarOpen) {
            PlayerSettingsSidebar(
                panel = panel,
                sources = sources,
                sourceIndex = sourceIndex,
                episodeIndex = episodeIndex,
                videoScaleMode = videoScaleMode,
                defaultIntroSeconds = defaultIntroSeconds,
                introSecondsOverride = introSecondsOverride,
                onPanel = onPanel,
                onVideoScale = onVideoScale,
                onIntroSeconds = onIntroSeconds,
                onEpisode = onEpisode,
                onSource = onSource,
                subtitleTracks = subtitleTracks,
                subtitleStatus = subtitleStatus,
                subtitleSelected = subtitleSelected,
                onPickSubtitle = onPickSubtitle,
                onRescanSubtitle = onRescanSubtitle,
                subtitleOffsetMs = subtitleOffsetMs,
                onShiftSubtitle = onShiftSubtitle,
                subtitleLabel = subtitleLabel,
                modifier = Modifier.align(Alignment.TopEnd).width(sidebarWidth).fillMaxHeight(),
            )
        }
    }
}

@Composable
internal fun ControlButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    dimmed: Boolean = false,
    shortcutKey: Int? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (primary) 24.dp else 10.dp)
    // 注意：这里不用 Button 的 enabled=false。Compose 会把禁用按钮直接踢出焦点遍历，
    // 遥控器从「暂停」往右就会一口气跳过整排按钮。禁用只做视觉变暗，焦点仍然要能停在上面。
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }
            .border(2.dp, if (focused) Color(0xFF7AE2BA) else Color.Transparent, shape),
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = when {
                primary -> Color.White
                focused -> Color.White.copy(alpha = 0.18f)
                else -> if (dimmed) Color.White.copy(alpha = 0.04f) else Color.Transparent
            },
            contentColor = when {
                primary -> Color(0xFF101614)
                dimmed -> Color.White.copy(alpha = if (focused) 0.72f else 0.42f)
                else -> Color.White.copy(alpha = 0.9f)
            },
            disabledContainerColor = Color.Transparent, disabledContentColor = Color.White.copy(alpha = 0.3f),
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        if (shortcutKey != null) {
            Spacer(Modifier.width(6.dp))
            ShortcutKeyLabel(shortcutKey, true)
        }
    }
}

internal fun formatPlayerTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}
