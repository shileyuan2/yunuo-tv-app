package com.tvbox.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.KeyEvent as AndroidKeyEvent
import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.tvbox.app.ui.theme.TvColors
import com.tvbox.app.domain.PlaybackAgentDecision
import com.tvbox.app.domain.DeviceMode
import com.tvbox.app.domain.PlaybackAttemptTracker
import com.tvbox.app.domain.PlaybackBufferDecision
import com.tvbox.app.domain.PlaybackBufferMonitor
import com.tvbox.app.domain.PlaybackIssueType
import com.tvbox.app.domain.PlaybackIssueNotice
import com.tvbox.app.domain.PlaybackResumeAnchor
import com.tvbox.app.domain.IntroSkipPolicy
import com.tvbox.app.domain.danmakuEnabledFor
import com.tvbox.app.domain.isSeriesLike
import com.tvbox.app.domain.introSkipKey
import com.tvbox.app.domain.seriesSkipKey
import com.tvbox.app.domain.introSecondsResolved
import com.tvbox.app.domain.introSkipSeconds
import com.tvbox.app.domain.outroSecondsResolved
import com.tvbox.app.domain.outroSkipSeconds
import com.tvbox.app.domain.SlowBufferReason
import com.tvbox.app.ui.components.ErrorState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    KeepScreenOnWhileVisible()
    val movie = state.detailMovie
    val source = movie?.playSources?.getOrNull(state.playerSourceIndex)
    val episode = source?.episodes?.getOrNull(state.playerEpisodeIndex)


    if (movie == null || source == null || episode == null) {
        ErrorState(message = "播放地址不存在", onRetry = actions::goBack)
        return
    }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    FullscreenWhilePlayingPageVisible(activity)
    val isTelevision = state.appSettings.deviceMode == DeviceMode.Television
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val initialScreenBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    // 硬解偶发崩溃后的自愈：decodeMode 0=硬解优先（默认），1=视频只走软解。
    // 用 remember(decodeMode) 换 key 重建整个 ExoPlayer，旧实例由 DisposableEffect 释放。
    var decodeMode by remember { mutableStateOf(0) }
    var decodeRetryPositionMs by remember { mutableLongStateOf(-1L) }
    // 点卡时后台已经预热好的实例（同批集数、同集、已 prepare 到断点），这里直接接管。
    val warmEpisodes = source.episodes.map { it.url }
    var warmAdopted by remember { mutableStateOf(false) }
    val player = remember(decodeMode) {
        if (decodeMode == 0) {
            com.tvbox.app.data.PlayerPrewarm.take(warmEpisodes, state.playerEpisodeIndex)
                ?.let { warm ->
                    warmAdopted = true
                    return@remember warm
                }
        }
        warmAdopted = false
        // 播放也走自家 OkHttp：统一 DoH 解析、统一 UA、支持跨协议跳转。
        // 之前用的是 ExoPlayer 默认的 HttpURLConnection，DNS 交给运营商，
        // 有些宽带会把采集站 CDN 劫持到广告/空页面，表现就是每部片都报 HTTP 404。
        // 顺手给播放链路挂一个 30MB 的 OkHttp 磁盘缓存：m3u8 播放清单、切片索引这些
        // 小文件第二次进同一部片时直接从本地盘读，起播少一次往返，秒进的关键一环。
        val playlistCache = runCatching {
            okhttp3.Cache(
                java.io.File(context.cacheDir, "playlist_cache"),
                30L * 1024 * 1024,
            )
        }.getOrNull()
        val playClient = okhttp3.OkHttpClient.Builder()
            .dns(com.tvbox.app.data.DohDns)
            // 源里插的贴片广告（澳门新葡京那类）大多是 m3u8 里多出来的一组分片，
            // 在数据源这一层改写播放列表就能整段剔掉，不用换源也不用等缓冲。
            .apply {
                if (state.appSettings.adFilterEnabled) {
                    addInterceptor(com.tvbox.app.data.AdFilterInterceptor())
                }
                // 采集站 CDN 对浏览器 UA 限速（实测同分片差 8 倍），这里默认播放器 UA，
                // 遇到只认浏览器的站点自动回退到浏览器 UA（见 MediaUaInterceptor）。
                addInterceptor(com.tvbox.app.data.MediaUaInterceptor())
            }
            .followRedirects(true)
            .followSslRedirects(true)
            // 高峰期线路第一包就慢，超时设太长等于干等；但 5/12 秒又太紧：
            // HLS 分片一慢就抛 IO 错误、ExoPlayer 重试，用户看到的就是白屏一下。
            // 改成 8/25 秒——首连多给三秒，分片下载给到 25 秒再算真死。
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
            // 播放链路计时：每条请求的 DNS/TCP/TLS/TTFB/整包耗时都打 YonoPlay 日志
            .eventListener(com.tvbox.app.domain.PlaybackTrace.httpListener())
            .apply { if (playlistCache != null) cache(playlistCache) }
            .build()
        val dataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(playClient)
            .setDefaultRequestProperties(
                mapOf("User-Agent" to com.tvbox.app.data.MediaUaInterceptor.PLAYER_UA),
            )
        // 电视上有采集站的片子是 HEVC 10bit / AC3 这类硬解不一定认的格式。
        // 默认渲染器在硬解失败时只会报错停住，这里开「解码回退」：换一个可用解码器继续播，
        // 不在半路甩一个播放失败出来让播放管家去换线。
        // 兜底（decodeMode=1）：视频轨强制软解，用于硬解播到一半崩掉之后的重建。
        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .apply {
                if (decodeMode == 1) {
                    setMediaCodecSelector(com.tvbox.app.domain.PlayerDecoder.softwareVideoOnly)
                }
            }
        // 分片落盘：回拖、重试、重看同一集、软解重建播放器，都直接从本地读，不再重新下载。
        // 和影视仓同一思路（SimpleCache + LRU 淘汰），这是“秒开”的另一半。
        val cachedFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(com.tvbox.app.data.MediaCache.get(context))
            .setUpstreamDataSourceFactory(dataSourceFactory)
            .setEventListener(object : androidx.media3.datasource.cache.CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    if (cachedBytesRead > 64_000) {
                        val msg = "CACHE_HIT 本地已缓存 ${cachedBytesRead / 1024}KB（缓存共 ${cacheSizeBytes / 1024 / 1024}MB）"
                        android.util.Log.d("YonoPlay", msg)
                        com.tvbox.app.data.DiagLog.add(msg)
                    }
                }

                override fun onCacheIgnored(reason: Int) {
                    val msg = "CACHE_SKIP reason=$reason"
                    android.util.Log.d("YonoPlay", msg)
                    com.tvbox.app.data.DiagLog.add(msg)
                }
            })
        ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(cachedFactory),
            )
            // 默认要攒够 2.5 秒才开播，比影视仓那种 1 秒多就出画面的慢一截。
            // 起播仍按 1.5 秒，储备改成 30 秒起、90 秒封顶：网络一波抖动不再立刻见底，
            // 这是「同一路源别人不卡我们卡」里最容易被忽略的一项。
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 90_000, 1_500, 2_500)
                    .build(),
            )
            // 卡死检测交给 ExoPlayer 自己做（和影视仓同一口径），而不是我们 8 秒就判死换线。
            .setStuckBufferingDetectionTimeoutMs(15_000)
            .build()
            .apply {
                playWhenReady = true
                addAnalyticsListener(com.tvbox.app.domain.PlaybackTrace.analyticsListener())
            }
    }
    val session = rememberPlaybackSession()
    var loadedState by remember { mutableStateOf(state) }
    val resumeAnchor = remember { PlaybackResumeAnchor() }
    var readyHistoryMediaId by remember { mutableStateOf<String?>(null) }
    var readyHistoryDurationMs by remember { mutableStateOf(0L) }
    val introPolicy = remember { IntroSkipPolicy() }
    fun isCurrentPlayback(): Boolean = player.currentMediaItem?.mediaId?.let {
        it == actions.state.value.currentPlaybackKey()
    } == true
    fun saveCurrentProgress(positionMs: Long, durationMs: Long, force: Boolean = false) {
        val snapshot = loadedState.copy(playerEpisodeIndex = player.currentMediaItemIndex)
        val mediaId = player.currentMediaItem?.mediaId
        val snapshotKey = snapshot.currentPlaybackKey()
        val skip = when {
            mediaId == null -> "无媒体项"
            mediaId != snapshotKey -> "key不一致"
            !force && mediaId != readyHistoryMediaId -> "未到READY"
            else -> null
        }
        android.util.Log.d(
            "YonoPlay",
            "SAVE_PROGRESS pos=${positionMs}ms dur=${durationMs}ms force=$force readyId=$readyHistoryMediaId mediaId=$mediaId snapKey=$snapshotKey skip=${skip ?: "写入"}",
        )
        if (skip != null) return
        if (durationMs > 0L) readyHistoryDurationMs = durationMs
        val position = if (player.playbackState == Player.STATE_READY || force) positionMs
            else resumeAnchor.positionForFailure(positionMs)
        actions.savePlaybackProgress(position, readyHistoryDurationMs, snapshot)
    }
    BindPlaybackSession(session, player) {
        saveCurrentProgress(player.currentPosition, player.duration.takeIf { it > 0 } ?: 0)
    }
    DisposableEffect(player, actions) {
        actions.setPlaybackLiveExporter {
            runCatching {
                val duration = player.duration.takeIf { it > 0L } ?: readyHistoryDurationMs
                saveCurrentProgress(player.currentPosition, duration, force = true)
            }
        }
        onDispose { actions.setPlaybackLiveExporter(null) }
    }
    val playerFocusRequester = remember { FocusRequester() }
    var controlsVisible by remember { mutableStateOf(false) }
    var controlsPanel by remember { mutableStateOf(PlayerPanel.None) }
    var controlsInteraction by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    // 这部剧到底要不要弹幕：这部剧设过就听它的，没设过才听全局默认
    val danmakuOn = state.appSettings.danmakuEnabledFor(movie.name)
    var danmakuItems by remember { mutableStateOf<List<com.tvbox.app.data.DanmakuRepository.Item>>(emptyList()) }
    var danmakuNotice by remember { mutableStateOf<String?>(null) }
    var uiPosition by remember { mutableStateOf(0L) }
    var uiDuration by remember { mutableStateOf(0L) }
    var uiPlaying by remember { mutableStateOf(true) }
    // 网上找字幕：搜到的候选列表、当前加载的是哪一条、以及正在做的事。
    var subtitleTracks by remember { mutableStateOf<List<com.tvbox.app.data.SubtitleTrack>>(emptyList()) }
    var subtitleCues by remember { mutableStateOf<List<com.tvbox.app.data.SubtitleCue>>(emptyList()) }
    var subtitleSelected by remember { mutableStateOf<String?>(null) }
    var subtitleStatus by remember { mutableStateOf<String?>(null) }
    var subtitleBusy by remember { mutableStateOf(false) }
    var subtitleOffsetMs by remember { mutableStateOf(0L) }
    var subtitleNotice by remember { mutableStateOf<String?>(null) }
    val subtitleScope = rememberCoroutineScope()
    /** 毫秒转成 m:ss / h:mm:ss，给字幕提示用。 */
    fun subtitleClock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, total % 60) else "%d:%02d".format(m, total % 60)
    }
    fun searchSubtitles() {
        if (subtitleBusy) return
        subtitleBusy = true
        subtitleStatus = "正在网上找字幕…"
        val episodeDuration = player.duration.takeIf { it > 0 } ?: uiDuration
        subtitleScope.launch {
            val found = runCatching {
                com.tvbox.app.data.SubtitleRepository.search(movie.name, movie.year, episodeDuration)
            }.getOrDefault(emptyList())
            subtitleTracks = found
            subtitleBusy = false
            subtitleStatus = if (found.isEmpty()) {
                "没找到字幕，换个片名再搜一次"
            } else {
                null
            }
        }
    }
    fun applySubtitle(track: com.tvbox.app.data.SubtitleTrack?) {
        if (track == null) {
            subtitleCues = emptyList()
            subtitleSelected = null
            subtitleStatus = "字幕已关闭"
            return
        }
        subtitleBusy = true
        val startIndex = subtitleTracks.indexOf(track).coerceAtLeast(0)
        // 从选中的这条开始往后自动兜底试几条：个别文件坏了不用你手动换。
        val candidates = subtitleTracks.drop(startIndex).take(8).ifEmpty { listOf(track) }
        subtitleScope.launch {
            var lastError = "这条字幕解不开"
            var loaded: com.tvbox.app.data.SubtitleFetch? = null
            var used: com.tvbox.app.data.SubtitleTrack? = null
            // 时长对不上的先记着：8 条都不对时至少能用它，同时告诉用户大概率是别的片子。
            var mismatched: com.tvbox.app.data.SubtitleFetch? = null
            var mismatchedTrack: com.tvbox.app.data.SubtitleTrack? = null
            val episodeDuration = player.duration.takeIf { it > 0 } ?: uiDuration
            for (candidate in candidates) {
                subtitleStatus = "正在下载「${candidate.fileName.take(28)}」…"
                val attempt = runCatching {
                    com.tvbox.app.data.SubtitleRepository.fetch(candidate)
                }
                val result = attempt.getOrNull()
                if (result == null) {
                    val error = attempt.exceptionOrNull()
                    lastError = "出错：${error?.javaClass?.simpleName.orEmpty()} ${error?.message.orEmpty().take(40)}"
                    continue
                }
                if (result.cues.isNotEmpty()) {
                    val cuesStart = result.cues.first().startMs
                    val cuesEnd = result.cues.last().endMs
                    val length = episodeDuration
                    // 字幕时间轴覆盖范围要和本集片长接近，否则很可能根本不是这部片子。
                    if (length > 0 && cuesEnd > 0 && kotlin.math.abs(cuesEnd - length) > length / 4) {
                        if (mismatched == null) {
                            mismatched = result
                            mismatchedTrack = candidate
                        }
                        lastError = "这条时长对不上（字幕 ${subtitleClock(cuesStart)}–${subtitleClock(cuesEnd)}，本片 ${subtitleClock(length)}）"
                        continue
                    }
                    loaded = result
                    used = candidate
                    break
                }
                lastError = result.error ?: lastError
            }
            subtitleBusy = false
            if (loaded != null && used != null) {
                subtitleCues = loaded.cues
                subtitleSelected = used.fileName
                subtitleOffsetMs = 0L
                subtitleStatus = null
                // 加载完先亮一句，免得以为没生效；对不上就用侧栏的「提前/延后 5 秒」调。
                subtitleNotice =
                    "字幕已加载 ${loaded.cues.size} 条（${subtitleClock(loaded.cues.first().startMs)}–" +
                        "${subtitleClock(loaded.cues.last().endMs)}）· 和画面错位就按返回进设置调时间轴"
            } else if (mismatched != null && mismatchedTrack != null) {
                // 时长全都对不上：宁可不显示，也不要放一份别的片子的字幕在画面上。
                subtitleCues = emptyList()
                subtitleSelected = null
                subtitleStatus = "找到的都是别的片子的字幕，没一条对得上本片"
                subtitleNotice =
                    "搜到的字幕片长都对不上本片（${subtitleClock(episodeDuration)}），" +
                        "网上这个剧大概没有对版字幕，先不显示了"
            } else {
                subtitleStatus = lastError
                subtitleNotice = lastError
            }
        }
    }
    LaunchedEffect(subtitleNotice) {
        if (subtitleNotice != null) {
            delay(4_000)
            subtitleNotice = null
        }
    }
    LaunchedEffect(controlsPanel) {
        if (controlsPanel == PlayerPanel.Subtitles &&
            subtitleTracks.isEmpty() && subtitleStatus == null && !subtitleBusy
        ) {
            searchSubtitles()
        }
    }
    BackHandler {
        when {
            controlsPanel != PlayerPanel.None -> controlsPanel = controlsPanel.parentPanel()
            controlsVisible -> { controlsVisible = false; playerFocusRequester.requestFocus() }
            else -> actions.goBack()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            if (isCurrentPlayback() && player.playbackState == Player.STATE_READY) {
                resumeAnchor.update(player.currentPosition)
            }
            uiPosition = player.currentPosition.coerceAtLeast(0)
            uiDuration = player.duration.takeIf { it > 0 } ?: 0
            uiPlaying = player.playWhenReady
            // 控制条收起来时每秒刷一次就够：这个页面每改一次 uiPosition 就是一次整体重组，
            // 电视 SoC 扛不住 4Hz 重组叠在软解上，表现就是画面掉帧。
            delay(if (controlsVisible) 250 else 1_000)
        }
    }
    LaunchedEffect(controlsVisible, controlsPanel, controlsInteraction, uiPlaying, scrubbing) {
        if (controlsVisible && controlsPanel == PlayerPanel.None && uiPlaying && !scrubbing) {
            delay(5_000)
            controlsVisible = false
            playerFocusRequester.requestFocus()
        }
    }
    LaunchedEffect(session.interrupted) {
        if (session.interrupted) controlsVisible = true
    }
    LaunchedEffect(controlsVisible) {
        if (!controlsVisible) {
            controlsPanel = PlayerPanel.None
            androidx.compose.runtime.withFrameNanos { }
            playerFocusRequester.requestFocus()
        }
    }
    val remoteKeyState = remember { PlayerRemoteKeyState() }
    // 按住左右键时的连续快进：像拖进度条一样一路往右滑，松手立刻停
    val seekHoldScope = rememberCoroutineScope()
    var seekHoldJob by remember { mutableStateOf<Job?>(null) }
    var seekPreviewHideJob by remember { mutableStateOf<Job?>(null) }
    // 长按快进/快退时的进度预览条：位置不再是一下一下跳，而是随按住时间连续滑动
    var seekPreview by remember { mutableStateOf<PlayerSeekPreview?>(null) }
    // 正在按住左右键滑动中：这时画面照常播，缓冲提示要让位，别盖住读数。
    var seekHolding by remember { mutableStateOf(false) }
    // 最后一次收到左右键按下的时刻：用来兜住「遥控器没发松开事件」的情况，超过小半秒没再按就当松手。
    var lastSeekKeyAt by remember { mutableStateOf(0L) }
    // 连按加速：短时间连点同一个方向键，步长一档档放大（1 秒 → 3 秒 → 10 秒 → 20 秒 → 30 秒），
    // 停手超过 REMOTE_TAP_STREAK_WINDOW_MS 就回落成 1 秒。这样想跳到 30 分钟不用按几百下。
    var seekTapStreak by remember { mutableIntStateOf(0) }
    var seekTapDir by remember { mutableIntStateOf(0) }
    var lastSeekTapAt by remember { mutableStateOf(0L) }
    val seekRamp = remember { PlayerSeekRamp() }
    var videoDisplayMode by remember { mutableStateOf(VideoDisplayMode.Unknown) }
    var playbackIssue by remember { mutableStateOf<PlaybackIssueNotice?>(null) }
    var seekGesturePrompt by remember { mutableStateOf<String?>(null) }
    var seekGesturePromptNonce by remember { mutableIntStateOf(0) }
    var playbackNotice by remember { mutableStateOf<String?>(null) }
    val bufferMonitor = remember { PlaybackBufferMonitor() }
    val attemptTracker = remember { PlaybackAttemptTracker() }
    var uiBuffering by remember { mutableStateOf(false) }
    var bufferSpeedText by remember { mutableStateOf("") }
    // 本集是否已经出过画面：没出过就是「起播中」，按用户要求这时只转圈、一个字都不写。
    // 刚进播放页的前 8 秒也算起播期，别让「缓冲中 50KB/s」这类数字一上来就糊在脸上。
    var shownFirstFrame by remember { mutableStateOf(false) }

    var bufferingPlaybackKey by remember { mutableStateOf<String?>(null) }
    var bufferingCheckNonce by remember { mutableIntStateOf(0) }
    var failedSourceIndexes by remember(movie.apiLineId, movie.id) {
        mutableStateOf(emptySet<Int>())
    }
    // 片尾自动续播：进到「片尾区间」就弹倒计时，开了自动下一集就 5 秒后自己走
    var outroArmed by remember { mutableStateOf(false) }
    var outroCountdown by remember { mutableIntStateOf(0) }
    // 片尾长度：用户标记 → 播放列表量出的真实片尾块 → 类型默认 → 90 秒防呆。
    // 起播时先按"还不知道结构"算一个初值，等播放列表结构量出来后在轮询里校正成真实值。
    var outroSkipSeconds by remember(
        movie.apiLineId, movie.id, movie.name, movie.typeName,
        state.appSettings.smartOutroSkip, state.appSettings.outroSkipOverrides,
    ) {
        mutableIntStateOf(
            state.appSettings.outroSecondsResolved(
                movie.apiLineId, movie.id, movie.name, movie.typeName,
                0.0, (source?.episodes?.size ?: 0) > 1,
            ),
        )
    }
    // 这一集的播放列表结构（片头块/片尾块真实秒数），拿到后用来替代所有经验默认值
    var playlistInsight by remember { mutableStateOf<com.tvbox.app.data.AdFilter.PlaylistInsight?>(null) }
    // 片头还在等结构量出来（等不到就超时退默认）
    var introPending by remember { mutableStateOf(true) }
    // 起播快照：playerCanSkipIntro 会被 consumeIntroStartRequest 立刻清成 false，
    // 跳过逻辑必须读这个快照，不能读实时状态位（原来就是这么失效的）。
    var canSkipIntroSnapshot by remember { mutableStateOf(false) }
    var introResolveStart by remember { mutableLongStateOf(0L) }
    // 进播放页先告诉用户"上次看到哪"：不编剧情，只报真实进度
    var resumeHint by remember { mutableStateOf<String?>(null) }
    // 这一集的播放列表结构是否已经用来校正过片头/片尾（每集只校正一次）
    var structureApplied by remember { mutableStateOf(false) }

    // 弹幕：按剧名 + 集数去 B 站找对应弹幕，找不到就静默空着，不打扰播放
    LaunchedEffect(state.currentPlaybackKey(), state.playerSourceIndex, danmakuOn) {
        danmakuItems = emptyList()
        if (danmakuOn) {
            val episode = (player.currentMediaItemIndex + 1).coerceAtLeast(1)
            val loaded = com.tvbox.app.data.DanmakuRepository.load(movie.name, episode)
            danmakuItems = loaded
            danmakuNotice = if (loaded.isEmpty()) "本集没找到弹幕" else null
        }
    }

    // 上次看到哪儿：同剧历史上最近的一条，播完 4 秒自动收起
    LaunchedEffect(state.currentPlaybackKey()) {
        val prev = state.historyItems
            .filter { it.movieName == movie.name && it.positionMs > 0 }
            .maxByOrNull { it.updatedAtEpochMs }
        if (prev != null) {
            val sameEpisode = prev.episodeIndex == player.currentMediaItemIndex
            val ep = prev.episodeTitle.ifBlank { "第 ${prev.episodeIndex + 1} 集" }
            resumeHint = if (sameEpisode) {
                "上次看到 ${formatPlaybackPosition(prev.positionMs)}，继续"
            } else {
                "上次看到 $ep ${formatPlaybackPosition(prev.positionMs)}"
            }
            kotlinx.coroutines.delay(4_000)
            resumeHint = null
        }
    }

    // 播放稳定 8 秒后再去后台比线路清晰度，绝不拖慢起播
    LaunchedEffect(state.currentPlaybackKey(), state.playerSourceIndex) {
        kotlinx.coroutines.delay(8_000)
        if (isCurrentPlayback() && player.playbackState == Player.STATE_READY) {
            actions.probeQualityUpgrade()
        }
    }

    // 暂停在片中段：问一句值不值得继续。只问一次，不自动弹、不打断看片
    LaunchedEffect(state.playerPlayWhenReady, state.currentPlaybackKey()) {
        if (!state.playerPlayWhenReady && player.duration > 0) {
            actions.requestPlayVerdict(player.currentPosition, player.duration)
        }
    }

    // 切集/换源后片头要重新判定：先等这一集自己的播放列表结构，等不到再退默认
    fun beginEpisodeIntro() {
        introPending = true
        structureApplied = false
        introResolveStart = SystemClock.elapsedRealtime()
        playlistInsight = null
        introPolicy.cancel()
    }
    LaunchedEffect(player) {
        while (true) {
            delay(200)
            if (!session.canPlay || !isCurrentPlayback() || player.playbackState != Player.STATE_READY) continue
            // 片头：起播立刻按"已知信息"武装，一秒都不等。
            // 播放列表结构如果稍后才量出来，只在还没跳过、且人还在片头范围内时才悄悄校正成真实值。
            if (introPending) {
                introPending = false
                // 走到 STATE_READY 说明这一集的播放列表早就下载并过滤完了，结构结果已经在手上，
                // 直接取来用——所以这里根本没有"等"，是拿到就用。
                val ready = com.tvbox.app.data.AdFilter.consumeInsight()
                if (ready != null) {
                    playlistInsight = ready
                    structureApplied = true
                }
                val latestForIntro = actions.state.value
                introPolicy.begin(
                    canSkipIntroSnapshot,
                    latestForIntro.appSettings.introSecondsResolved(
                        movie.apiLineId, movie.id, movie.name, movie.typeName,
                        ready?.headSeconds ?: 0.0, isSeriesLike(movie.typeName, source?.episodes?.size ?: 0),
                    ),
                )
                outroSkipSeconds = latestForIntro.appSettings.outroSecondsResolved(
                    movie.apiLineId, movie.id, movie.name, movie.typeName,
                    ready?.tailSeconds ?: 0.0, isSeriesLike(movie.typeName, source?.episodes?.size ?: 0),
                )
            } else if (!structureApplied && player.currentPosition < 4_000L) {
                val fresh = com.tvbox.app.data.AdFilter.consumeInsight()
                if (fresh != null) {
                    playlistInsight = fresh
                    structureApplied = true
                    val latestForStructure = actions.state.value
                    if (fresh.headSeconds > 0.0 && canSkipIntroSnapshot) {
                        introPolicy.begin(
                            true,
                            latestForStructure.appSettings.introSecondsResolved(
                                movie.apiLineId, movie.id, movie.name, movie.typeName,
                                fresh.headSeconds, isSeriesLike(movie.typeName, source?.episodes?.size ?: 0),
                            ),
                        )
                    }
                    outroSkipSeconds = latestForStructure.appSettings.outroSecondsResolved(
                        movie.apiLineId, movie.id, movie.name, movie.typeName,
                        fresh.tailSeconds, isSeriesLike(movie.typeName, source?.episodes?.size ?: 0),
                    )
                }
            }
            // 片尾：进到片尾区间、确实有下一集、并且正在播放，就武装倒计时
            if (!outroArmed && outroCountdown == 0 && player.playWhenReady) {
                val latest = actions.state.value
                val hasNext = latest.playerEpisodeIndex < source.episodes.lastIndex
                val duration = player.duration
                val windowMs = if (outroSkipSeconds > 0) outroSkipSeconds * 1000L else 60_000L
                if (hasNext && duration > 0 && duration - player.currentPosition in 1..windowMs) {
                    outroArmed = true
                    outroCountdown = if (latest.appSettings.autoPlayNextEpisode) 5 else 15
                }
            }
            val target = introPolicy.target(player.currentPosition, player.duration, player.isCurrentMediaItemSeekable)
                ?: continue
            bufferMonitor.onSeekStarted(System.currentTimeMillis())
            player.seekTo(target)
            resumeAnchor.update(target)
            saveCurrentProgress(target, player.duration)
            seekGesturePrompt = "已跳过片头 ${target / 1_000} 秒"
            seekGesturePromptNonce++
        }
    }

    // 片尾倒计时：每秒减一，到 0 自动进下一集；用户切集/换源时清空
    LaunchedEffect(outroCountdown) {
        if (outroCountdown <= 0) return@LaunchedEffect
        delay(1_000)
        if (outroCountdown > 0) outroCountdown -= 1
        if (outroCountdown == 0) {
            outroArmed = true
            val nextIndex = player.currentMediaItemIndex + 1
            if (nextIndex in source.episodes.indices) {
                saveCurrentProgress(player.currentPosition, player.duration.takeIf { it > 0L } ?: 0L)
                player.seekTo(nextIndex, 0L)
                beginEpisodeIntro()
                session.play(player)
                seekGesturePrompt = "自动播放  ${source.episodes[nextIndex].title}"
                seekGesturePromptNonce++
            }
        }
    }
    LaunchedEffect(state.playerEpisodeIndex, state.playerSourceIndex) {
        outroArmed = false
        outroCountdown = 0
    }

    val handlePlaybackIssue = issue@ { issueType: PlaybackIssueType, switchPrefix: String, finalPrefix: String, message: String ->
        val currentState = actions.state.value
        if (!isCurrentPlayback() || (!session.canPlay && issueType != PlaybackIssueType.Error)) return@issue
        val resumePosition = resumeAnchor.positionForFailure(player.currentPosition)
        saveCurrentProgress(resumePosition, player.duration.takeIf { it > 0 } ?: 0)
        val issueToRecord = if (attemptTracker.shouldRecordIssue(currentState.currentPlaybackKey(), issueType)) {
            issueType
        } else {
            null
        }
        if (actions.reportHistoryPlaybackFailure(resumePosition, issueToRecord)) {
            bufferingPlaybackKey = null
            playbackIssue = null
            playbackNotice = null
            return@issue
        }
        if (!session.canPlay) return@issue
        val failedSources = failedSourceIndexes + currentState.playerSourceIndex
        failedSourceIndexes = failedSources
        val decision = actions.switchToNextPlayableSource(
            blockedSourceIndexes = failedSources,
            positionMs = resumePosition,
            playWhenReady = player.playWhenReady,
            issueType = issueToRecord,
            autoTriggered = true,
        )
        if (decision.switched) {
            bufferingPlaybackKey = null
            playbackIssue = null
            playbackNotice = decision.toPlaybackNotice(switchPrefix)
        } else {
            playbackNotice = null
            val errorMessage = if (!currentState.appSettings.playbackAgentAutoSwitchEnabled) {
                "$message（播放管家自动换线已关闭）"
            } else if (currentState.detailMovie?.playSources.orEmpty().size > 1) {
                "$finalPrefix：$message"
            } else {
                message
            }
            playbackIssue = PlaybackIssueNotice(issueType, errorMessage)
        }
    }

    val handleBufferDecision = { decision: PlaybackBufferDecision? ->
        if (decision != null) {
            val messages = decision.toPlaybackIssueMessages()
            handlePlaybackIssue(
                PlaybackIssueType.SlowBuffer,
                messages.switchPrefix,
                messages.finalPrefix,
                messages.message,
            )
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (player.playerError != error) return
                val message = error.localizedMessage ?: "播放失败"
                // 把出错的那条地址记进诊断日志，用户点「上传诊断」时能看到到底是谁返回的 404
                runCatching {
                    val uri = player.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()
                    com.tvbox.app.data.DiagLog.add(
                        "PLAYER_ERROR code=${error.errorCode} msg=${error.message} url=$uri",
                    )
                }
                // 解码器自己崩了：换线解决不了（同一台机器的硬解毛病），就地用软解重建，
                // 同一条线路、同一个进度继续播；软解再崩才走老的换线流程。
                if (decodeMode == 0 &&
                    com.tvbox.app.domain.PlayerDecoder.isDecoderFault(error.errorCode)
                ) {
                    runCatching {
                        com.tvbox.app.data.DiagLog.add(
                            "DECODE_FALLBACK 硬解崩溃→软解重建 code=${error.errorCode} url=" +
                                player.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty(),
                        )
                    }
                    decodeRetryPositionMs = player.currentPosition.coerceAtLeast(0L)
                    bufferingPlaybackKey = null
                    playbackIssue = null
                    playbackNotice = "硬解出错，已换成软解接着播（不换线路、不重头）"
                    decodeMode = 1
                    return
                }
                handlePlaybackIssue(
                    PlaybackIssueType.Error,
                    "播放管家：当前线路播放失败",
                    "播放失败，播放管家已尝试所有可用线路",
                    message,
                )
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!isCurrentPlayback() || player.playWhenReady != playWhenReady) return
                actions.updatePlayerPlayIntent(playWhenReady)
                if (!playWhenReady) {
                    bufferMonitor.onPaused()
                    bufferingPlaybackKey = null
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    if (loadedState.playerSourceIndex != actions.state.value.playerSourceIndex ||
                        loadedState.copy(playerEpisodeIndex = player.currentMediaItemIndex).currentPlaybackKey() !=
                        player.currentMediaItem?.mediaId) return
                    introPolicy.cancel()
                    resumeAnchor.update(newPosition.positionMs)
                    bufferMonitor.onSeekStarted(System.currentTimeMillis())
                    bufferingPlaybackKey = null
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val currentState = actions.state.value
                if (loadedState.playerSourceIndex != currentState.playerSourceIndex ||
                    loadedState.detailMovie?.apiLineId != currentState.detailMovie?.apiLineId ||
                    loadedState.detailMovie?.id != currentState.detailMovie?.id) return
                val episodeIndex = player.currentMediaItemIndex
                if (loadedState.copy(playerEpisodeIndex = episodeIndex).currentPlaybackKey() != mediaItem?.mediaId) return
                val episodes = loadedState.detailMovie
                    ?.playSources
                    ?.getOrNull(loadedState.playerSourceIndex)
                    ?.episodes
                    .orEmpty()
                if (episodeIndex in episodes.indices && episodeIndex != currentState.playerEpisodeIndex) {
                    resumeAnchor.update(player.currentPosition)
                    readyHistoryMediaId = null
                    readyHistoryDurationMs = 0L
                    failedSourceIndexes = emptySet()
                    playbackIssue = null
                    playbackNotice = null
                    bufferingPlaybackKey = null
                    bufferMonitor.onMediaChanged()
                    actions.syncPlayerEpisode(episodeIndex)
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) beginEpisodeIntro()
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                actions.updatePlaybackSpeed(playbackParameters.speed)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (!isCurrentPlayback()) return
                val displayMode = videoSize.toVideoDisplayMode()
                if (displayMode == VideoDisplayMode.Unknown || displayMode == videoDisplayMode) return

                videoDisplayMode = displayMode
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!isCurrentPlayback() || player.playbackState != playbackState) return
                val currentState = actions.state.value
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        val decision = bufferMonitor.onBuffering(
                            playWhenReady = player.playWhenReady,
                            nowMs = System.currentTimeMillis(),
                        )
                        val playbackKey = currentState.currentPlaybackKey()
                        if (player.playWhenReady && playbackKey != null && bufferingPlaybackKey != playbackKey) {
                            bufferingPlaybackKey = playbackKey
                            bufferingCheckNonce++
                        }
                        handleBufferDecision(decision)
                    }
                    Player.STATE_READY -> {
                        bufferingPlaybackKey = null
                        resumeAnchor.update(player.currentPosition)
                        readyHistoryMediaId = player.currentMediaItem?.mediaId
                        shownFirstFrame = true
                        saveCurrentProgress(player.currentPosition, player.duration)
                        actions.clearHistoryPlaybackFailure()
                        playbackIssue = playbackIssue?.afterReady()
                        playbackNotice = null
                        failedSourceIndexes = emptySet()
                        val result = bufferMonitor.onReady(
                            playWhenReady = player.playWhenReady,
                            nowMs = System.currentTimeMillis(),
                        )
                        if (
                            result.shouldRecordPlaybackSuccess &&
                            attemptTracker.shouldRecordSuccess(currentState.currentPlaybackKey())
                        ) {
                            actions.recordPlaybackSuccess()
                        }
                    }
                    Player.STATE_ENDED -> {
                        bufferingPlaybackKey = null
                        saveCurrentProgress(
                            positionMs = player.currentPosition,
                            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
                        )
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            val exitPositionMs = player.currentPosition
            saveCurrentProgress(
                positionMs = exitPositionMs,
                durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            )
            // 退出即瘦身：按内容时间圈出「退出点往前 2 秒 ~ 往后 15 秒」这段分片留下，
            // 看过的全部删掉（那都是没用的，只会白占空间、拖慢机器）。
            // 必须在 release 之后删，免得删到正在读的分片；放后台线程，不卡返回动画。
            val keepSegments = com.tvbox.app.data.MediaWindow.keepWindow(exitPositionMs)
            val playedPlaylist = com.tvbox.app.data.MediaWindow.lastPlaylistUrl
            android.util.Log.d(
                "YonoPlay",
                "CACHE_WINDOW 退出${exitPositionMs}ms 记录${com.tvbox.app.data.MediaWindow.trackedCount()}片 保留${keepSegments.size}片",
            )
            player.removeListener(listener)
            player.release()
            Thread {
                // 先记住“这条线留了哪几片”，下次续播才能选回同一条线，缓存才命中得了。
                if (playedPlaylist != null && keepSegments.isNotEmpty()) {
                    com.tvbox.app.data.MediaCachePins.put(playedPlaylist, keepSegments)
                }
                com.tvbox.app.data.MediaCache.pruneKeeping(keepSegments)
            }.start()
        }
    }

    LaunchedEffect(activity, isTelevision, videoDisplayMode) {
        val requested = if (isTelevision) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else videoDisplayMode.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (activity != null && activity.requestedOrientation != requested) {
            if (isCurrentPlayback()) {
                saveCurrentProgress(player.currentPosition, player.duration.takeIf { it > 0 } ?: 0)
            }
            activity.requestedOrientation = requested
        }
    }
    DisposableEffect(activity) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
    }

    // key 里带上 player：硬解崩溃后用软解重建播放器时，这里会重新挂上同一批播放项，
    // 并从 decodeRetryPositionMs 记录的断点继续播（不换线、不重头）。
    LaunchedEffect(state.playerSourceIndex, source.episodes, player) {
        canSkipIntroSnapshot = state.playerCanSkipIntro
        loadedState = state
        readyHistoryMediaId = null
        readyHistoryDurationMs = 0L
        shownFirstFrame = false
        val retryPosition = decodeRetryPositionMs
        val startPosition = if (retryPosition >= 0L) retryPosition else state.playerStartPositionMs
        decodeRetryPositionMs = -1L
        resumeAnchor.update(startPosition)
        introPending = true
        structureApplied = false
        introResolveStart = 0L
        playlistInsight = null
        introPolicy.cancel()
        actions.consumeIntroStartRequest(state.currentPlaybackKey())
        playbackIssue = null
        bufferingPlaybackKey = null
        bufferMonitor.onMediaChanged()
        attemptTracker.onPlaybackChanged(state.currentPlaybackKey())
        com.tvbox.app.domain.PlaybackTrace.begin(
            "点播 ${movie?.name} 源#${state.playerSourceIndex}(${source?.name ?: "?"}) 第${state.playerEpisodeIndex + 1}集 ${episode.url}",
            startPosition.coerceAtLeast(0L),
        )
        if (warmAdopted) {
            // 预热实例已经把这批集数 prepare 到断点了：不要再 setMediaItems/prepare，
            // 那样等于把已经热好的播放器重新打回起点，预热就白做了。
            android.util.Log.d(
                "YonoPlay",
                "PREWARM 接管后跳过 prepare，直接开播 pos=${state.playerStartPositionMs}ms",
            )
        } else {
            player.setMediaItems(
                source.episodes.mapIndexed { index, item ->
                    MediaItem.Builder().setUri(item.url)
                        .setMediaId(state.copy(playerEpisodeIndex = index).currentPlaybackKey().orEmpty()).build()
                },
                state.playerEpisodeIndex,
                if (retryPosition >= 0L) retryPosition else state.playerStartPositionMs,
            )
            player.prepare()
        }
        player.setPlaybackSpeed(state.playerSpeed)
        if (!state.playerPlayWhenReady) session.pause(player) else session.preparePlayback(player)
    }

    val resume = state.historyResume
    val resumeTarget = if (resume?.failurePositionMs != null) state.historyPlaybackTarget() else null
    val waitingForBackup = resume?.failurePositionMs != null && (resume.searching || resumeTarget != null)
    val resumeFailed = resume?.failurePositionMs != null && !waitingForBackup
    val canRecover = session.canPlay && state.playerPlayWhenReady
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(resumeTarget, canRecover, state.currentPlaybackKey()) {
        if (resumeTarget != null && canRecover && player.playWhenReady) {
            // 从历史续播的旧地址失效时是后台静默换线：自动换线关着也不弹提示，直接接着播。
            val silent = resume != null && !state.appSettings.playbackAgentAutoSwitchEnabled
            if (actions.recoverHistoryPlayback() && !silent) playbackNotice = "播放管家：已切换备用线路"
        }
    }
    LaunchedEffect(resumeFailed, controlsVisible) {
        if (resumeFailed && !controlsVisible) retryFocus.requestPlayerControlFocus()
    }

    LaunchedEffect(playbackNotice) {
        if (playbackNotice == null) return@LaunchedEffect
        delay(2_000L)
        playbackNotice = null
    }

    // 起播看门狗改成「看进度」：2 秒内一个字节都没下来才判死线（真死的线立刻换）；
    // 只要有数据在进来，就一直给到 10 秒——晚高峰那些慢线往往再等两秒就出来了，不该被抢杀。
    LaunchedEffect(player, state.currentPlaybackKey()) {
        val watchingKey = state.currentPlaybackKey() ?: return@LaunchedEffect
        var lastBuffered = 0L
        var elapsed = 0L
        var sawProgress = false
        while (elapsed < 10_000L) {
            delay(500L)
            elapsed += 500L
            if (!isCurrentPlayback() || actions.state.value.currentPlaybackKey() != watchingKey) {
                return@LaunchedEffect
            }
            if (!player.playWhenReady || player.playbackState == Player.STATE_READY ||
                player.playerError != null
            ) {
                return@LaunchedEffect
            }
            val buffered = player.bufferedPosition
            if (buffered > lastBuffered) {
                sawProgress = true
                lastBuffered = buffered
            }
            if (elapsed >= 2_000L && !sawProgress) {
                handleBufferDecision(PlaybackBufferDecision(SlowBufferReason.StartupTooLong))
                return@LaunchedEffect
            }
        }
        handleBufferDecision(PlaybackBufferDecision(SlowBufferReason.StartupTooLong))
    }

    // 缓冲时在画面中间显示实时网速：换不换线路由用户看着网速自己按上下键决定，不再自动跳源。
    // 只在真缓冲时才算网速；正常播放时每秒改一次状态，等于每秒让这个页面整体重组一次，
    // 弱机上白白掉帧，所以播放中不再刷新数值。
    LaunchedEffect(player) {
        val uid = Process.myUid()
        fun rx(): Long = TrafficStats.getUidRxBytes(uid).let { if (it < 0) TrafficStats.getTotalRxBytes() else it }
        var lastBytes = rx()
        var lastAt = SystemClock.elapsedRealtime()
        while (isActive) {
            delay(1_000L)
            val buffering = player.playbackState == Player.STATE_BUFFERING
            uiBuffering = buffering
            val nowBytes = rx()
            val nowAt = SystemClock.elapsedRealtime()
            if (buffering) {
                val elapsed = nowAt - lastAt
                if (elapsed > 0 && lastBytes > 0) {
                    val bytesPerSec = ((nowBytes - lastBytes).coerceAtLeast(0L) * 1_000L) / elapsed
                    bufferSpeedText = when {
                        bytesPerSec >= 1024L * 1024L -> String.format("%.1f MB/s", bytesPerSec / 1024f / 1024f)
                        bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
                        else -> "${bytesPerSec} B/s"
                    }
                }
            }
            lastBytes = nowBytes
            lastAt = nowAt
        }
    }

    LaunchedEffect(bufferingCheckNonce, bufferingPlaybackKey) {
        val watchedPlaybackKey = bufferingPlaybackKey ?: return@LaunchedEffect
        val bufferedAtStart = player.bufferedPosition
        delay(PlaybackBufferMonitor.DEFAULT_CONTINUOUS_BUFFER_THRESHOLD_MS)
        if (
            bufferingPlaybackKey == watchedPlaybackKey &&
            actions.state.value.currentPlaybackKey() == watchedPlaybackKey && isCurrentPlayback() &&
            player.playbackState == Player.STATE_BUFFERING
        ) {
            // 关键一条：分片还在往缓冲里进（比如慢但没断的线），就绝不换线。
            // 换线要重新 prepare + seek，这一下比干等更伤体验；只有真的一个字节都不动才判死。
            if (player.bufferedPosition > bufferedAtStart) {
                bufferingPlaybackKey = null
                return@LaunchedEffect
            }
            val decision = bufferMonitor.onBuffering(
                playWhenReady = player.playWhenReady,
                nowMs = System.currentTimeMillis(),
            )
            handleBufferDecision(decision)
        }
    }

    LaunchedEffect(player) {
        while (true) {
            delay(5_000L)
            if (!isCurrentPlayback()) continue
            saveCurrentProgress(
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            )
        }
    }

    LaunchedEffect(state.playerSpeed) {
        player.setPlaybackSpeed(state.playerSpeed)
    }

    LaunchedEffect(Unit) {
        runCatching { playerFocusRequester.requestFocus() }
    }

    LaunchedEffect(seekGesturePromptNonce) {
        if (seekGesturePromptNonce == 0) return@LaunchedEffect
        delay(1_000L)
        seekGesturePrompt = null
    }

    // 广告过滤发生在起播前的播放列表请求里，这里等它把「已屏蔽 N 段」送到界面上。
    LaunchedEffect(state.currentPlaybackKey(), state.playerSourceIndex) {
        while (true) {
            delay(700L)
            val notice = com.tvbox.app.data.AdFilter.consumeNotice() ?: continue
            if (seekGesturePrompt == null) {
                seekGesturePrompt = notice
                seekGesturePromptNonce++
            }
        }
    }

    val showLongPressSpeedPrompt = {
        seekGesturePrompt = "2x 倍速播放"
        seekGesturePromptNonce++
    }
    val touchHandler = remember { Handler(Looper.getMainLooper()) }
    val touchGesture = remember { PlayerTouchGestureState() }
    val cancelPendingSingleTap = {
        touchGesture.singleTapRunnable?.let(touchHandler::removeCallbacks)
        touchGesture.singleTapRunnable = null
    }
    val cancelLongPressSpeed = {
        touchGesture.longPressRunnable?.let(touchHandler::removeCallbacks)
        touchGesture.longPressRunnable = null
        if (touchGesture.longPressActive) {
            touchGesture.longPressActive = false
            seekGesturePrompt = null
            player.setPlaybackSpeed(touchGesture.originalSpeed)
        }
    }
    val scheduleLongPressSpeed = {
        touchGesture.originalSpeed = player.playbackParameters.speed
        touchGesture.longPressRunnable?.let(touchHandler::removeCallbacks)
        touchGesture.longPressActive = false
        val runnable = Runnable {
            touchGesture.longPressActive = true
            player.setPlaybackSpeed(LONG_PRESS_PLAYBACK_SPEED)
            showLongPressSpeedPrompt()
        }
        touchGesture.longPressRunnable = runnable
        touchHandler.postDelayed(
            runnable,
            ViewConfiguration.getLongPressTimeout().toLong(),
        )
    }
    val showPlaybackStatusByTap = {
        controlsVisible = !controlsVisible
        controlsInteraction++
    }
    val togglePlaybackByGesture = {
        cancelLongPressSpeed()
        cancelPendingSingleTap()
        if (player.playWhenReady) {
            bufferMonitor.onPaused()
            session.pause(player)
            seekGesturePrompt = "暂停"
        } else {
            session.play(player)
            seekGesturePrompt = "播放"
        }
        seekGesturePromptNonce++
    }
    val seekByGesture = { deltaMs: Long, label: String ->
        cancelLongPressSpeed()
        cancelPendingSingleTap()
        bufferMonitor.onSeekStarted(System.currentTimeMillis())
        val targetPosition = player.seekByOffset(deltaMs)
        seekGesturePrompt = "$label  ${formatPlaybackPosition(targetPosition)}"
        seekGesturePromptNonce++
        saveCurrentProgress(
            positionMs = targetPosition,
            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
        )
    }
    // 左右键：单击 = 3 秒微调；按住 = 读数一秒一秒连续滑，画面照常播放完全不打断。
    // 松手才真的跳到松开那一刻的位置并缓冲——按住期间一次 seek 都不发，所以不卡、也不弹「缓冲中」。
    val clampSeekTarget = { value: Long, durationMs: Long ->
        if (durationMs > 0L) {
            value.coerceIn(0L, (durationMs - REMOTE_SEEK_END_GUARD_MS).coerceAtLeast(0L))
        } else {
            value.coerceAtLeast(0L)
        }
    }
    val startSeekHold = { direction: Int ->
        seekHoldJob?.cancel()
        seekPreviewHideJob?.cancel()
        seekHolding = true
        lastSeekKeyAt = SystemClock.elapsedRealtime()
        // 连按阶梯：第一下 1 秒，之后 3 / 10 / 20 / 30 秒，越点越大；停手 1.2 秒后重置。
        val tapNow = SystemClock.elapsedRealtime()
        seekTapStreak = if (tapNow - lastSeekTapAt <= REMOTE_TAP_STREAK_WINDOW_MS && seekTapDir == direction) {
            seekTapStreak + 1
        } else {
            0
        }
        seekTapDir = direction
        lastSeekTapAt = tapNow
        val tapStepMs = when (seekTapStreak) {
            0 -> REMOTE_TAP_STEP_FIRST_MS
            1 -> 3_000L
            2 -> 10_000L
            3 -> 20_000L
            else -> REMOTE_TAP_STEP_MAX_MS
        }
        val durationMs = player.duration.takeIf { it > 0L } ?: 0L
        val base = player.currentPosition.coerceAtLeast(0L)
        seekRamp.anchorMs = base
        seekRamp.direction = direction
        seekRamp.stepMs = tapStepMs
        seekRamp.targetMs = clampSeekTarget(base + direction * tapStepMs, durationMs)
        remoteKeyState.seekChanged = true
        seekPreview = PlayerSeekPreview(seekRamp.targetMs, durationMs, direction, seekRamp.anchorMs, tapStepMs)
        seekHoldJob = seekHoldScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(REMOTE_SMOOTH_TICK_MS)
                // 兜底松手：遥控器有时不发 KeyUp，超过 400 毫秒没再收到按键就当已经松手。
                if (SystemClock.elapsedRealtime() - lastSeekKeyAt > REMOTE_HOLD_RELEASE_MS) {
                    seekHolding = false
                    val positionMs = seekRamp.targetMs.coerceAtLeast(0L)
                    bufferMonitor.onSeekStarted(System.currentTimeMillis())
                    player.seekTo(positionMs)
                    saveCurrentProgress(positionMs = positionMs, durationMs = durationMs)
                    seekPreview = PlayerSeekPreview(positionMs, durationMs, direction, seekRamp.anchorMs, seekRamp.stepMs)
                    seekRamp.reset()
                    remoteKeyState.resetSeek()
                    seekPreviewHideJob?.cancel()
                    seekPreviewHideJob = seekHoldScope.launch {
                        delay(1_200)
                        seekPreview = null
                    }
                    break
                }
                val heldMs = SystemClock.elapsedRealtime() - startedAt
                // 步长按按住时长一档档放大：2 秒起步，越按越快，松手即停。
                val stepMs = when {
                    heldMs < 500L -> 2_000L
                    heldMs < 1_000L -> 5_000L
                    heldMs < 1_600L -> 10_000L
                    heldMs < 2_400L -> 20_000L
                    else -> REMOTE_TAP_STEP_MAX_MS
                }
                seekRamp.stepMs = stepMs
                seekRamp.targetMs = clampSeekTarget(seekRamp.targetMs + direction * stepMs, durationMs)
                seekPreview = PlayerSeekPreview(seekRamp.targetMs, durationMs, direction, seekRamp.anchorMs, stepMs)
                if (direction > 0 && durationMs > 0L &&
                    seekRamp.targetMs >= durationMs - REMOTE_SEEK_END_GUARD_MS
                ) {
                    seekPreviewHideJob?.cancel()
                    seekPreviewHideJob = seekHoldScope.launch {
                        delay(1_200)
                        seekPreview = null
                    }
                    break
                }
                if (direction < 0 && seekRamp.targetMs <= 0L) {
                    seekPreviewHideJob?.cancel()
                    seekPreviewHideJob = seekHoldScope.launch {
                        delay(1_200)
                        seekPreview = null
                    }
                    break
                }
            }
        }
    }
    val finishSeekHold = {
        seekHoldJob?.cancel()
        seekHoldJob = null
        seekHolding = false
        val direction = seekRamp.direction
        if (direction != 0) {
            val durationMs = player.duration.takeIf { it > 0L } ?: 0L
            // 松手这一刻才真正跳过去，并从这里开始缓冲。
            val positionMs = seekRamp.targetMs.coerceAtLeast(0L)
            bufferMonitor.onSeekStarted(System.currentTimeMillis())
            player.seekTo(positionMs)
            saveCurrentProgress(positionMs = positionMs, durationMs = durationMs)
            seekPreview = PlayerSeekPreview(positionMs, durationMs, direction, seekRamp.anchorMs, seekRamp.stepMs)
            seekRamp.reset()
            seekPreviewHideJob?.cancel()
            seekPreviewHideJob = seekHoldScope.launch {
                delay(1_200)
                seekPreview = null
            }
        }
        remoteKeyState.resetSeek()
    }
    val changeEpisodeByRemote = { offset: Int ->
        val currentIndex = player.currentMediaItemIndex
        val targetIndex = currentIndex + offset
        if (targetIndex in source.episodes.indices) {
            player.seekTo(targetIndex, 0L)
            beginEpisodeIntro()
            session.play(player)
            val action = if (offset < 0) "上一集" else "下一集"
            seekGesturePrompt = "$action  ${source.episodes[targetIndex].title}"
        } else {
            seekGesturePrompt = if (offset < 0) "已经是第一集" else "已经是最后一集"
        }
        seekGesturePromptNonce++
    }
    // 手动换线路：上下键一步切一条，到末尾绕回第一条；切不过去的线路自动跳过。
    val changeSourceByRemote = { offset: Int ->
        val sources = movie.playSources
        if (sources.size <= 1) {
            seekGesturePrompt = "只有一条线路"
        } else {
            val from = actions.state.value.playerSourceIndex
            saveCurrentProgress(player.currentPosition, player.duration.takeIf { it > 0 } ?: 0)
            var switchedTo = -1
            for (step in 1 until sources.size) {
                val next = (((from + offset * step) % sources.size) + sources.size) % sources.size
                val ok = actions.switchPlayerSource(
                    next,
                    resumeAnchor.positionForFailure(player.currentPosition),
                    player.playWhenReady,
                )
                if (ok) {
                    switchedTo = next
                    break
                }
            }
            seekGesturePrompt = if (switchedTo >= 0) {
                "线路 ${switchedTo + 1}/${sources.size}  ${sources[switchedTo].name}"
            } else {
                "其他线路都没有这一集，切不过去"
            }
        }
        seekGesturePromptNonce++
    }
    val cyclePlaybackSpeed = {
        val nextSpeed = nextPlaybackSpeed(actions.state.value.playerSpeed)
        player.setPlaybackSpeed(nextSpeed)
        actions.updatePlaybackSpeed(nextSpeed)
        seekGesturePrompt = "当前倍速 ${formatPlaybackSpeed(nextSpeed)}"
        seekGesturePromptNonce++
    }

    DisposableEffect(touchHandler, player, activity, initialScreenBrightness) {
        onDispose {
            touchGesture.longPressRunnable?.let(touchHandler::removeCallbacks)
            touchGesture.singleTapRunnable?.let(touchHandler::removeCallbacks)
            touchGesture.longPressRunnable = null
            touchGesture.singleTapRunnable = null
            activity?.window?.restoreScreenBrightness(initialScreenBrightness)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(playerFocusRequester)
            .onPreviewKeyEvent { event ->
                val nativeEvent = event.nativeKeyEvent
                // 新版本已经在后台下好了：播放页上按一次 OK 就进安装，别逼用户退出视频去设置里找。
                // 只拦 OK 键，返回/方向键照常——想接着看就不用理这条提示。
                val readyUpdateApk = state.updateDownloadedApkPath
                if (readyUpdateApk != null && state.updateAutoInstallPath == null &&
                    nativeEvent.keyCode in listOf(
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                    )
                ) {
                    if (event.type == KeyEventType.KeyUp) actions.requestInstallDownloadedUpdate()
                    return@onPreviewKeyEvent true
                }
                // 清晰度建议挡在最前面：OK 换线、返回不要，其他键先吞掉免得误触控制栏
                val hint = state.qualityHint
                if (hint != null) {
                    if (event.type == KeyEventType.KeyUp) {
                        when (nativeEvent.keyCode) {
                            AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                            AndroidKeyEvent.KEYCODE_ENTER,
                            AndroidKeyEvent.KEYCODE_NUMPAD_ENTER ->
                                actions.applyQualityUpgrade(player.currentPosition)
                            else -> actions.dismissQualityUpgrade()
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                if (controlsVisible) controlsInteraction++
                // 直链频道表：播放页上下键直接换台，不用退回列表再点
                if (state.playerReturnScreen == TvScreen.DirectChannels &&
                    state.directChannels.isNotEmpty() &&
                    controlsPanel == PlayerPanel.None &&
                    (nativeEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP ||
                        nativeEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_DOWN)
                ) {
                    if (event.type == KeyEventType.KeyDown) {
                        val delta = if (nativeEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        actions.switchDirectChannel(delta)
                    }
                    return@onPreviewKeyEvent true
                }
                // 控制条没弹出来时的默认操作：上键 = 循环换线路；下键 = 唤出下方控制条；确定键 = 暂停/继续。
                // 控制条一旦弹出来，这些键都交回控制条自己用，免得误切源。
                if (controlsPanel == PlayerPanel.None && !controlsVisible &&
                    state.playerReturnScreen != TvScreen.DirectChannels &&
                    nativeEvent.keyCode in listOf(
                        AndroidKeyEvent.KEYCODE_DPAD_UP,
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN,
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                    )
                ) {
                    when (nativeEvent.keyCode) {
                        AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                            if (event.type == KeyEventType.KeyDown && nativeEvent.repeatCount == 0) {
                                changeSourceByRemote(1)
                            }
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (event.type == KeyEventType.KeyDown) {
                                controlsVisible = true
                                controlsInteraction++
                            }
                        }
                        else -> if (event.type == KeyEventType.KeyUp) togglePlaybackByGesture()
                    }
                    return@onPreviewKeyEvent true
                }
                if (controlsVisible && nativeEvent.keyCode in listOf(
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                )) return@onPreviewKeyEvent false
                when (nativeEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BACK -> {
                        if (controlsVisible || controlsPanel != PlayerPanel.None) {
                            if (event.type == KeyEventType.KeyUp) {
                                if (controlsPanel != PlayerPanel.None) controlsPanel = controlsPanel.parentPanel()
                                else controlsVisible = false
                            }
                            true
                        } else false
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND,
                    -> {
                        when (event.type) {
                            KeyEventType.KeyDown -> {
                                lastSeekKeyAt = SystemClock.elapsedRealtime()
                                if (nativeEvent.repeatCount == 0) startSeekHold(-1)
                            }
                            KeyEventType.KeyUp -> finishSeekHold()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    -> {
                        when (event.type) {
                            KeyEventType.KeyDown -> {
                                lastSeekKeyAt = SystemClock.elapsedRealtime()
                                if (nativeEvent.repeatCount == 0) startSeekHold(1)
                            }
                            KeyEventType.KeyUp -> finishSeekHold()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    -> {
                        if (controlsVisible) false else {
                            if (event.type == KeyEventType.KeyUp) togglePlaybackByGesture()
                            true
                        }
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (event.type == KeyEventType.KeyUp) togglePlaybackByGesture()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (event.type == KeyEventType.KeyUp) {
                            session.play(player)
                            seekGesturePrompt = "播放"
                            seekGesturePromptNonce++
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (event.type == KeyEventType.KeyUp) {
                            bufferMonitor.onPaused()
                            session.pause(player)
                            seekGesturePrompt = "暂停"
                            seekGesturePromptNonce++
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    AndroidKeyEvent.KEYCODE_1,
                    AndroidKeyEvent.KEYCODE_NUMPAD_1,
                    -> {
                        if (event.type == KeyEventType.KeyUp) changeEpisodeByRemote(-1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_NEXT,
                    AndroidKeyEvent.KEYCODE_3,
                    AndroidKeyEvent.KEYCODE_NUMPAD_3,
                    -> {
                        if (event.type == KeyEventType.KeyUp) changeEpisodeByRemote(1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MENU -> {
                        if (event.type == KeyEventType.KeyUp) cyclePlaybackSpeed()
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { viewContext ->
                val touchSlop = ViewConfiguration.get(viewContext).scaledTouchSlop
                val doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong()
                PlayerView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    isFocusable = false
                    isFocusableInTouchMode = false
                    useController = false
                    resizeMode = state.appSettings.videoScaleMode.toPlayerResizeMode()
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                    val gestureTouchListener = View.OnTouchListener { _, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                touchGesture.downX = event.x
                                touchGesture.downY = event.y
                                touchGesture.downPositionMs = player.currentPosition.coerceAtLeast(0L)
                                touchGesture.seekTargetMs = touchGesture.downPositionMs
                                touchGesture.seeking = false
                                touchGesture.swipeMode = PlayerSwipeMode.None
                                touchGesture.startBrightness = activity?.window
                                    ?.currentScreenBrightness(context)
                                    ?: DEFAULT_SCREEN_BRIGHTNESS
                                touchGesture.startVolume = audioManager
                                    ?.getStreamVolume(AudioManager.STREAM_MUSIC)
                                    ?: 0
                                touchGesture.maxVolume = audioManager
                                    ?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                    ?: 0
                                scheduleLongPressSpeed()
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val totalDx = event.x - touchGesture.downX
                                val totalDy = event.y - touchGesture.downY
                                val durationMs = player.duration.takeIf { it > 0L }
                                if (touchGesture.longPressActive) return@OnTouchListener true

                                if (touchGesture.swipeMode == PlayerSwipeMode.None) {
                                    when {
                                        abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy) && durationMs != null -> {
                                            touchGesture.swipeMode = PlayerSwipeMode.Seek
                                        }
                                        abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx) -> {
                                            touchGesture.swipeMode = if (touchGesture.downX < width / 2f) {
                                                PlayerSwipeMode.Brightness
                                            } else {
                                                PlayerSwipeMode.Volume
                                            }
                                        }
                                    }
                                }

                                if (touchGesture.swipeMode == PlayerSwipeMode.Seek && durationMs != null) {
                                    cancelLongPressSpeed()
                                    cancelPendingSingleTap()
                                    if (!touchGesture.seeking) {
                                        touchGesture.seeking = true
                                    }
                                    val targetPosition = calculateDragSeekPosition(
                                        startPositionMs = touchGesture.downPositionMs,
                                        dragPx = totalDx,
                                        viewWidthPx = width,
                                        durationMs = durationMs,
                                    )
                                    touchGesture.seekTargetMs = targetPosition
                                    seekGesturePrompt = "进度 ${formatPlaybackPosition(targetPosition)} / ${formatPlaybackPosition(durationMs)}"
                                    seekGesturePromptNonce++
                                } else if (touchGesture.swipeMode == PlayerSwipeMode.Brightness) {
                                    cancelLongPressSpeed()
                                    cancelPendingSingleTap()
                                    val brightness = (touchGesture.startBrightness - totalDy / height.toFloat())
                                        .coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)
                                    activity?.window?.setScreenBrightness(brightness)
                                    seekGesturePrompt = "亮度 ${(brightness * 100).roundToInt()}%"
                                    seekGesturePromptNonce++
                                } else if (touchGesture.swipeMode == PlayerSwipeMode.Volume && touchGesture.maxVolume > 0) {
                                    cancelLongPressSpeed()
                                    cancelPendingSingleTap()
                                    val volume = (
                                        touchGesture.startVolume -
                                            (totalDy / height.toFloat() * touchGesture.maxVolume).roundToInt()
                                        )
                                        .coerceIn(0, touchGesture.maxVolume)
                                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
                                    seekGesturePrompt = "音量 $volume/${touchGesture.maxVolume}"
                                    seekGesturePromptNonce++
                                }
                            }
                            MotionEvent.ACTION_UP,
                            MotionEvent.ACTION_CANCEL,
                            -> {
                                val swipeMode = touchGesture.swipeMode
                                touchGesture.swipeMode = PlayerSwipeMode.None
                                val wasLongPressActive = touchGesture.longPressActive
                                cancelLongPressSpeed()
                                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                                    touchGesture.seeking = false
                                    cancelPendingSingleTap()
                                    return@OnTouchListener true
                                }
                                if (touchGesture.seeking) {
                                    touchGesture.seeking = false
                                    bufferMonitor.onSeekStarted(System.currentTimeMillis())
                                    player.seekTo(touchGesture.seekTargetMs)
                                    seekGesturePromptNonce++
                                    saveCurrentProgress(
                                        positionMs = touchGesture.seekTargetMs,
                                        durationMs = player.duration.takeIf { it > 0L } ?: 0L,
                                    )
                                    return@OnTouchListener true
                                }
                                if (swipeMode == PlayerSwipeMode.Brightness || swipeMode == PlayerSwipeMode.Volume) {
                                    cancelPendingSingleTap()
                                    return@OnTouchListener true
                                }
                                if (wasLongPressActive) {
                                    cancelPendingSingleTap()
                                    return@OnTouchListener true
                                }
                                val distanceFromLastTap = squaredDistance(
                                    event.x,
                                    event.y,
                                    touchGesture.lastTapX,
                                    touchGesture.lastTapY,
                                )
                                val isDoubleTap = event.eventTime - touchGesture.lastTapUpTimeMs <= doubleTapTimeoutMs &&
                                    distanceFromLastTap <= touchSlop * touchSlop
                                if (isDoubleTap) {
                                    touchGesture.lastTapUpTimeMs = 0L
                                    when {
                                        event.x < width / 3f -> seekByGesture(-DOUBLE_TAP_SEEK_MS, "快退 10 秒")
                                        event.x > width * 2f / 3f -> seekByGesture(DOUBLE_TAP_SEEK_MS, "快进 10 秒")
                                        else -> togglePlaybackByGesture()
                                    }
                                } else {
                                    touchGesture.lastTapUpTimeMs = event.eventTime
                                    touchGesture.lastTapX = event.x
                                    touchGesture.lastTapY = event.y
                                    cancelPendingSingleTap()
                                    val singleTapRunnable = Runnable {
                                        touchGesture.singleTapRunnable = null
                                        showPlaybackStatusByTap()
                                    }
                                    touchGesture.singleTapRunnable = singleTapRunnable
                                    touchHandler.postDelayed(singleTapRunnable, doubleTapTimeoutMs)
                                }
                            }
                        }
                        true
                    }
                    setOnTouchListener(gestureTouchListener)
                }
            },
            update = {
                it.player = player
                it.resizeMode = state.appSettings.videoScaleMode.toPlayerResizeMode()
            },
            modifier = Modifier.fillMaxSize(),
        )
        // 顶部遮蔽：采集站把跑马灯广告烧进画面顶端，盖一条纯黑边直接看不见。
        // 只动显示层，不碰解码，切换立即生效。
        if (state.appSettings.topAdMaskEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(TOP_AD_MASK_FRACTION)
                    .background(Color.Black),
            )
        }
        // 弹幕层：只盖画面，不抢控制条和提示卡
        if (danmakuOn && danmakuItems.isNotEmpty()) {
            DanmakuOverlay(player = player, items = danmakuItems)
        }
        // 弃剧判断：暂停时飘一句，12 秒后自己消失，不占控制条
        state.playVerdict?.let { verdict ->
            LaunchedEffect(verdict) {
                kotlinx.coroutines.delay(12_000)
                actions.dismissPlayVerdict()
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 26.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC101014))
                    .border(1.dp, Color(0xFF1ED760).copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 22.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "🤔 $verdict",
                    color = Color(0xFFE8F5E9),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        // 清晰度建议：居中一屏提示，光标默认就落在「立即切换」上，按确认直接换到最高清。
        // 不操作就自动消失：倒计时归零直接按「保持当前线路」处理，不再用这张卡卡住观看。
        state.qualityHint?.let { hint ->
            val switchFocus = remember(hint) { FocusRequester() }
            LaunchedEffect(hint) { runCatching { switchFocus.requestFocus() } }
            var hintSeconds by remember(hint) { mutableIntStateOf(QUALITY_HINT_SECONDS) }
            LaunchedEffect(hint) {
                // 每秒减一格；卡片被点掉（hint 变 null）时这个协程会被自动取消。
                while (hintSeconds > 0) {
                    kotlinx.coroutines.delay(1_000)
                    hintSeconds -= 1
                }
                actions.dismissQualityUpgrade()
                android.util.Log.d("YonoPlay", "QUALITY_HINT_TIMEOUT ${QUALITY_HINT_SECONDS}s 无操作，自动保持当前线路")
                // 卡片撤掉后焦点要还给播放器本体，否则遥控左右/确认会没有反应。
                kotlinx.coroutines.delay(150)
                runCatching { playerFocusRequester.requestFocus() }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xF2121216))
                    .border(2.dp, Color(0xFF1ED760), RoundedCornerShape(18.dp))
                    .padding(horizontal = 34.dp, vertical = 26.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "发现更清晰的线路",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = hint.lineName,
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${com.tvbox.app.data.StreamQualityProbe.label(hint.height)}  ·  当前 ${com.tvbox.app.data.StreamQualityProbe.label(hint.currentHeight)}",
                        color = Color(0xFF1ED760),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1ED760))
                            .border(2.dp, Color.White, RoundedCornerShape(10.dp))
                            .focusRequester(switchFocus)
                            .focusable()
                            .onPreviewKeyEvent { e ->
                                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                                    (e.key == androidx.compose.ui.input.key.Key.DirectionCenter ||
                                        e.key == androidx.compose.ui.input.key.Key.Enter ||
                                        e.key == androidx.compose.ui.input.key.Key.NumPadEnter)
                                ) {
                                    actions.applyQualityUpgrade(player.currentPosition)
                                    true
                                } else false
                            }
                            .padding(horizontal = 26.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "切换到 ${com.tvbox.app.data.StreamQualityProbe.label(hint.height)}（确认键）",
                            color = Color(0xFF08130B),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "按返回键保持当前线路继续看 · 不操作 ${hintSeconds} 秒后自动继续",
                        color = Color.White.copy(alpha = 0.55f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        if (controlsVisible) {
            PlayerControls(
                title = movie.name, sources = movie.playSources,
                sourceIndex = state.playerSourceIndex, episodeIndex = player.currentMediaItemIndex.coerceIn(0, source.episodes.lastIndex),
                positionMs = uiPosition, durationMs = uiDuration, playing = uiPlaying,
                speed = state.playerSpeed, panel = controlsPanel,
                videoScaleMode = state.appSettings.videoScaleMode,
                defaultIntroSeconds = state.appSettings.defaultIntroSkipSeconds,
                introSecondsOverride = state.appSettings.introSkipOverrides[introSkipKey(movie.apiLineId, movie.id)]
                    ?: state.appSettings.introSkipOverrides[seriesSkipKey(movie.name)],
                onIntroSeconds = actions::updateMovieIntroSkipSeconds,
                outroSecondsOverride = state.appSettings.outroSkipOverrides[introSkipKey(movie.apiLineId, movie.id)]
                    ?: state.appSettings.outroSkipOverrides[seriesSkipKey(movie.name)],
                onMarkIntro = {
                    // 站在"正片刚开始"的位置点一下，记的就是这部剧的片头长度；
                    // 本集已经播到这儿了不用再跳，从下一集起自动从这个位置开始。
                    val seconds = (player.currentPosition / 1_000L).toInt().coerceIn(0, 600)
                    actions.updateMovieIntroSkipSeconds(seconds)
                    seekGesturePrompt = "本剧片头已记为 ${seconds} 秒，下一集起自动跳过"
                    seekGesturePromptNonce++
                },
                onNotInterested = {
                    val type = movie.typeName.ifBlank { "这个类型" }
                    actions.markNotInterested(movie.typeName)
                    seekGesturePrompt = "已记下：不爱看「$type」，以后少推"
                    seekGesturePromptNonce++
                },
                onMarkOutro = {
                    // 站在"片尾刚开始"的位置点一下，记的是离结尾还剩多少秒。
                    // 用剩余时长而不是绝对位置：每集总长不同，剩余长度才稳定。
                    val remainMs = (player.duration - player.currentPosition).coerceAtLeast(0L)
                    val seconds = (remainMs / 1_000L).toInt().coerceIn(1, 600)
                    actions.updateMovieOutroSkipSeconds(seconds)
                    outroSkipSeconds = seconds
                    seekGesturePrompt = "本剧片尾已记为最后 ${seconds} 秒，播到这儿自动进下一集"
                    seekGesturePromptNonce++
                },
                onPanel = { controlsPanel = it; controlsInteraction++ },
                onToggle = { togglePlaybackByGesture(); controlsInteraction++ },
                onEpisode = { index ->
                    if (index in source.episodes.indices) {
                        saveCurrentProgress(player.currentPosition, uiDuration)
                        player.seekTo(index, 0)
                        beginEpisodeIntro()
                        session.play(player)
                        controlsInteraction++
                    } else {
                        seekGesturePrompt = if (index < 0) "已经是第一集" else "已经是最后一集"
                        seekGesturePromptNonce++
                        controlsInteraction++
                    }
                },
                onSource = { index ->
                    saveCurrentProgress(player.currentPosition, uiDuration)
                    actions.switchPlayerSource(index, resumeAnchor.positionForFailure(player.currentPosition), player.playWhenReady)
                    controlsInteraction++
                },
                onCycleSpeed = { cyclePlaybackSpeed(); controlsInteraction++ },
                onVideoScale = { mode -> actions.updateVideoScaleMode(mode); controlsInteraction++ },
                onSeek = { position ->
                    bufferMonitor.onSeekStarted(System.currentTimeMillis())
                    player.seekTo(position)
                    saveCurrentProgress(position, uiDuration)
                },
                onInteraction = { controlsInteraction++ },
                onScrubbing = { scrubbing = it },
                favorited = state.favorites.any { it.movieId == movie.id && it.apiLineId == movie.apiLineId },
                onToggleFavorite = { actions.toggleCurrentMovieFavorite() },
                danmakuEnabled = danmakuOn,
                onToggleDanmaku = {
                    val next = !danmakuOn
                    actions.toggleDanmakuForMovie(movie.name)
                    if (next && danmakuItems.isEmpty()) {
                        danmakuNotice = "正在找本集弹幕…"
                    }
                },
                subtitleLabel = when {
                    subtitleBusy -> "字幕 处理中"
                    subtitleSelected != null -> "字幕 已加载"
                    subtitleCues.isNotEmpty() -> "字幕 开"
                    else -> "字幕"
                },
                subtitleActive = subtitleSelected != null,
                subtitleTracks = subtitleTracks,
                subtitleStatus = subtitleStatus,
                subtitleSelected = subtitleSelected,
                onPickSubtitle = { track -> applySubtitle(track) },
                onRescanSubtitle = {
                    subtitleTracks = emptyList()
                    subtitleStatus = null
                    searchSubtitles()
                },
                subtitleOffsetMs = subtitleOffsetMs,
                onShiftSubtitle = { delta ->
                    subtitleOffsetMs = (subtitleOffsetMs + delta).coerceIn(-60_000L, 60_000L)
                    controlsInteraction++
                },
            )
        }
        val subtitleLine = remember(subtitleCues, uiPosition, subtitleOffsetMs) {
            com.tvbox.app.data.SubtitleRepository.cueAt(
                subtitleCues,
                (uiPosition + subtitleOffsetMs).coerceAtLeast(0L),
            )
        }
        if (subtitleLine != null) {
            Text(
                text = subtitleLine,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = 96.dp,
                        end = 96.dp,
                        // 字幕要贴底部；控制条弹出来时往上让一点，别被压住。
                        bottom = if (controlsVisible || controlsPanel != PlayerPanel.None) 112.dp else 26.dp,
                    )
                    .then(
                        Modifier.background(Color(0x8C000000), RoundedCornerShape(4.dp))
                    )
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Medium,
                    shadow = Shadow(Color.Black, Offset(0f, 2f), 8f),
                ),
            )
        }
        subtitleNotice?.let { notice ->
            GesturePrompt(
                text = notice,
                textColor = Color(0xFF7AE2BA),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 48.dp, end = 48.dp, bottom = 132.dp),
            )
        }
        if (resumeFailed) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("这一集暂时无法播放")
                SettingsActionButton(
                    "重试续播", actions::retryHistoryPlayback, modifier = Modifier.focusRequester(retryFocus),
                )
            }
        }
        danmakuNotice?.let { notice ->
            LaunchedEffect(notice) {
                kotlinx.coroutines.delay(3_500)
                danmakuNotice = null
            }
            GesturePrompt(
                text = notice,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 250.dp),
            )
        }
        val playbackStatus = when {
            waitingForBackup -> "正在查找备用线路"
            else -> playbackIssue?.message ?: playbackNotice
        }
        if (playbackStatus != null) {
            GesturePrompt(
                text = playbackStatus,
                textColor = if (playbackIssue != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 24.dp, end = 24.dp, bottom = 112.dp),
            )
        }
        if (seekGesturePrompt != null) {
            GesturePrompt(
                text = seekGesturePrompt.orEmpty(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 164.dp),
            )
        }
        seekPreview?.let { preview ->
            SeekPreviewBar(
                preview = preview,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        // 按住左右键滑动时，读数在正中间；「缓冲中」这时要让开，绝不能盖住它。
        if (uiBuffering && !seekHolding && seekPreview == null) {
            // 还没出画面才算「等」：这时必须把网速亮出来，用户要据此判断要不要按 ↑ 换源。
            if (!shownFirstFrame) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.6f),
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(44.dp),
                    )
                }
            }
            GesturePrompt(
                text = "缓冲中 · ${bufferSpeedText.ifEmpty { "测速中…" }} · 按 ↑ 换线路",
                textColor = if (bufferSpeedText.startsWith("0 ")) TvColors.Accent else Color.White,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 88.dp),
            )
        }
        resumeHint?.let { hint ->
            GesturePrompt(
                text = hint,
                textColor = Color(0xFF7AE2BA),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 96.dp),
            )
        }
        // 后台更新下好了：浮一条提示，按 OK 就装，按别的继续看
        val readyUpdateApkPath = state.updateDownloadedApkPath
        if (readyUpdateApkPath != null && !controlsVisible && state.updateAutoInstallPath == null) {
            GesturePrompt(
                text = "新版 v${state.availableUpdate?.versionName.orEmpty()} 已在后台下好 · 按 OK 立即更新",
                textColor = TvColors.Accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 120.dp),
            )
        }
        if (outroCountdown > 0) {
            GesturePrompt(
                text = "即将播放下一集 · ${outroCountdown} 秒（按返回退出）",
                textColor = TvColors.Accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 210.dp),
            )
        }
        // 播放画面右下角同样挂一条 LED 读数带（指数 + 时间），
        // 控制条弹出时先收起来，避免和进度条抢位置。
        if (!controlsVisible) {
            LedTicker(
                codes = state.appSettings.ledStocks,
                visible = state.appSettings.ledStocksVisible,
                clockVisible = state.appSettings.ledClockVisible,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 44.dp, bottom = 36.dp),
            )
        }
    }
}

/** 长按左右键时的滑动预览：一小块黑底读数，跟电视自带的一样，只占画面中间一小条。 */
@Composable
private fun SeekPreviewBar(
    preview: PlayerSeekPreview,
    modifier: Modifier = Modifier,
) {
    val fraction = if (preview.durationMs > 0L) {
        (preview.positionMs.toFloat() / preview.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val forward = preview.direction > 0
    val readout = if (preview.durationMs > 0L) {
        "${formatPlaybackPosition(preview.positionMs)} / ${formatPlaybackPosition(preview.durationMs)}"
    } else {
        formatPlaybackPosition(preview.positionMs)
    }
    val stepReadout = if (preview.stepMs >= 1_000L) " · ${preview.stepMs / 1_000L}秒/次" else ""
    Column(
        modifier = modifier.width(300.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(Color(0xB8000000))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (forward) "▶" else "◀",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = readout,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
            )
            if (stepReadout.isNotEmpty()) {
                Text(
                    text = stepReadout,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF7CE38B),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0x55FFFFFF)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .clip(RoundedCornerShape(2.dp))
                    .background(TvColors.Accent),
            )
        }
    }
}

@Composable
private fun GesturePrompt(
    text: String,
    textColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0xB8000000))
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = textColor,
        )
    }
}

private data class PlaybackIssueMessages(
    val switchPrefix: String,
    val finalPrefix: String,
    val message: String,
)

internal fun TvBoxUiState.currentPlaybackKey(): String? {
    val movie = detailMovie ?: return null
    val source = movie.playSources.getOrNull(playerSourceIndex) ?: return null
    val episode = source.episodes.getOrNull(playerEpisodeIndex) ?: return null
    return listOf(movie.apiLineId, movie.id, playerSourceIndex, playerEpisodeIndex, episode.url).joinToString("|")
}

private fun PlaybackBufferDecision.toPlaybackIssueMessages(): PlaybackIssueMessages {
    return when (reason) {
        SlowBufferReason.StartupTooLong,
        SlowBufferReason.ContinuousBufferTooLong,
        -> PlaybackIssueMessages(
            switchPrefix = "播放管家：当前线路缓冲超过 20 秒",
            finalPrefix = "当前线路缓冲超过 20 秒，播放管家已尝试所有可用线路",
            message = "当前线路缓冲超过 20 秒",
        )
        SlowBufferReason.FrequentBuffering -> PlaybackIssueMessages(
            switchPrefix = "播放管家：当前线路频繁卡顿",
            finalPrefix = "当前线路频繁卡顿，播放管家已尝试所有可用线路",
            message = "当前线路频繁卡顿",
        )
        SlowBufferReason.CumulativeBufferTooLong -> PlaybackIssueMessages(
            switchPrefix = "播放管家：当前线路累计缓冲过久",
            finalPrefix = "当前线路累计缓冲过久，播放管家已尝试所有可用线路",
            message = "当前线路累计缓冲过久",
        )
    }
}

private fun formatPlaybackPosition(positionMs: Long): String {
    val totalSeconds = (positionMs / 1_000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "${hours}:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "${minutes}:${seconds.toString().padStart(2, '0')}"
    }
}

private fun ExoPlayer.seekByOffset(deltaMs: Long): Long {
    val durationMs = duration.takeIf { it > 0L }
    val targetPosition = (currentPosition + deltaMs)
        .coerceAtLeast(0L)
        .let { position -> durationMs?.let { position.coerceAtMost(it) } ?: position }
    seekTo(targetPosition)
    return targetPosition
}

private fun calculateDragSeekPosition(
    startPositionMs: Long,
    dragPx: Float,
    viewWidthPx: Int,
    durationMs: Long,
): Long {
    if (viewWidthPx <= 0) return startPositionMs.coerceIn(0L, durationMs)
    val offsetMs = (dragPx / viewWidthPx.toFloat() * durationMs).roundToLong()
    return (startPositionMs + offsetMs).coerceIn(0L, durationMs)
}

private fun squaredDistance(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
): Float {
    val dx = x1 - x2
    val dy = y1 - y2
    return dx * dx + dy * dy
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun VideoSize.toVideoDisplayMode(): VideoDisplayMode {
    if (width <= 0 || height <= 0) return VideoDisplayMode.Unknown
    val aspectRatio = width.toFloat() * pixelWidthHeightRatio / height
    return when {
        aspectRatio <= PORTRAIT_VIDEO_ASPECT_RATIO_MAX -> VideoDisplayMode.Portrait
        aspectRatio >= LANDSCAPE_VIDEO_ASPECT_RATIO_MIN -> VideoDisplayMode.Landscape
        else -> VideoDisplayMode.Unknown
    }
}

private fun Window.currentScreenBrightness(context: Context): Float {
    val current = attributes.screenBrightness
    if (current >= 0f) return current.coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)
    val systemBrightness = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrDefault(DEFAULT_SYSTEM_BRIGHTNESS)
    return (systemBrightness / MAX_SYSTEM_BRIGHTNESS).coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)
}

private fun Window.setScreenBrightness(brightness: Float) {
    attributes = attributes.apply {
        screenBrightness = brightness.coerceIn(MIN_SCREEN_BRIGHTNESS, 1f)
    }
}

private fun Window.restoreScreenBrightness(brightness: Float) {
    attributes = attributes.apply {
        screenBrightness = brightness
    }
}

private enum class PlayerSwipeMode {
    None,
    Seek,
    Brightness,
    Volume,
}

private enum class VideoDisplayMode(
    val requestedOrientation: Int? = null,
) {
    Unknown,
    Portrait(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    Landscape(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
}

private class PlayerTouchGestureState {
    var originalSpeed: Float = 1f
    var downX: Float = 0f
    var downY: Float = 0f
    var downPositionMs: Long = 0L
    var seekTargetMs: Long = 0L
    var seeking: Boolean = false
    var swipeMode: PlayerSwipeMode = PlayerSwipeMode.None
    var startBrightness: Float = DEFAULT_SCREEN_BRIGHTNESS
    var startVolume: Int = 0
    var maxVolume: Int = 0
    var longPressActive: Boolean = false
    var longPressRunnable: Runnable? = null
    var singleTapRunnable: Runnable? = null
    var lastTapUpTimeMs: Long = 0L
    var lastTapX: Float = 0f
    var lastTapY: Float = 0f
}

private class PlayerRemoteKeyState {
    var seekChanged: Boolean = false

    fun resetSeek() {
        seekChanged = false
    }
}

private data class PlayerSeekPreview(
    val positionMs: Long,
    val durationMs: Long,
    val direction: Int,
    val anchorMs: Long,
    /** 当前这一下/这一拍前进多少毫秒，用来在读数旁边标「30秒/次」，让用户看得见加速档位。 */
    val stepMs: Long = 0L,
)

private class PlayerSeekRamp {
    var direction: Int = 0
    var anchorMs: Long = 0L
    var targetMs: Long = 0L
    var stepMs: Long = 0L

    fun reset() {
        direction = 0
        anchorMs = 0L
        targetMs = 0L
        stepMs = 0L
    }
}

private const val DOUBLE_TAP_SEEK_MS = 10_000L
/** 第一下左右键走多远：1 秒，方便停在画面上微调。 */
private const val REMOTE_TAP_STEP_FIRST_MS = 1_000L
/** 连按加速的最大单步：30 秒。 */
private const val REMOTE_TAP_STEP_MAX_MS = 30_000L
/** 两次连按之间超过这么久，就把加速档位清零，回到 1 秒起步。 */
private const val REMOTE_TAP_STREAK_WINDOW_MS = 1_200L
/** 旧的固定单步，保留给其他地方引用（单击微调）。 */
private const val REMOTE_SEEK_TAP_STEP_MS = 3_000L
private const val REMOTE_SEEK_END_GUARD_MS = 1_000L
/** 按住时读数推进的节拍：70ms 推一次，屏幕上看着就是一秒一秒连续往前滑。 */
private const val REMOTE_SMOOTH_TICK_MS = 70L
/** 最小步长 1 秒；按住越久越往上翻倍到最高 8 秒。 */
private const val REMOTE_SMOOTH_STEP_MS = 1_000L/** 超过这么久没再收到左右键的按下/重复事件，就当作已经松手，强制结束滑动并跳过去。 */
private const val REMOTE_HOLD_RELEASE_MS = 1_200L
/** 真正 seek 的节流间隔：比读数慢，避免打断解码器把画面定住。 */
private const val REMOTE_SMOOTH_SEEK_INTERVAL_MS = 220L
private const val LONG_PRESS_PLAYBACK_SPEED = 2f
private const val MIN_SCREEN_BRIGHTNESS = 0.01f
private const val DEFAULT_SCREEN_BRIGHTNESS = 0.5f
private const val DEFAULT_SYSTEM_BRIGHTNESS = 128
private const val MAX_SYSTEM_BRIGHTNESS = 255f
private const val PORTRAIT_VIDEO_ASPECT_RATIO_MAX = 0.8f
private const val LANDSCAPE_VIDEO_ASPECT_RATIO_MIN = 1.1f
/** 顶部遮蔽高度占屏幕比例：跑马灯一般落在最上面 6%~8%，取 8% 留点余量。 */
private const val TOP_AD_MASK_FRACTION = 0.08f
/** 「发现更清晰的线路」卡片无人操作时的自动消失秒数。 */
private const val QUALITY_HINT_SECONDS = 8
private fun PlaybackAgentDecision.toPlaybackNotice(prefix: String): String {
    val sourceName = nextSourceName
    return if (sourceName.isNullOrBlank()) {
        "$prefix，正在自动切换下一条线路"
    } else {
        "$prefix，已切换到 $sourceName"
    }
}


