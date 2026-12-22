package com.tvbox.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 播放器预热（「点开 0 毫秒」的那一环）。
 *
 * 用户从历史点卡片时，真正的等待不是网速——分片都在本地缓存里，而是：
 * ① 解析 m3u8 播放清单；② seek 到断点、找到 GOP 起点分片；③ 创建硬解器并解出第一帧。
 * 这三步加起来 600~800ms，在播放页上就表现成一屏黑。
 *
 * 这里把这三步挪到「用户还在历史页、手指刚按下去」的那一刻：后台先建好 ExoPlayer、
 * 把媒体项 prepare 到断点并暂停（不出声），播放页进来时直接用这个已经 READY 的实例，
 * 只把 playWhenReady 置 true，第一帧已经在解码器里，画面直接贴上。
 *
 * 约定：预热实例只服务「同一批集数 + 同一个集索引」的一次进入；被接管后由播放页负责释放，
 * 超过 12 秒没人接管就自己释放，避免长期占着一个硬解码器。
 */
object PlayerPrewarm {
    private const val TAG = "YonoPlay"
    private const val KEEP_MS = 12_000L

    private var player: ExoPlayer? = null
    private var episodes: List<String> = emptyList()
    private var episodeIndex: Int = -1
    private var startPosMs: Long = 0L
    private var createdAt: Long = 0L
    private var adFilter: Boolean = true
    private val handler = Handler(Looper.getMainLooper())
    private val expireTask = Runnable {
        if (player != null) {
            Log.d(TAG, "PREWARM 超时无人接管，释放预热播放器")
            release()
        }
    }

    /** 点卡瞬间调用：后台把播放器 prepare 到断点位置（暂停，不出声）。 */
    fun start(
        context: Context,
        episodeUrls: List<String>,
        mediaIds: List<String>,
        index: Int,
        startPositionMs: Long,
        adFilterEnabled: Boolean,
    ) {
        if (episodeUrls.isEmpty() || index !in episodeUrls.indices) return
        if (episodeUrls != episodes || index != episodeIndex) {
            release()
        }
        runOnMain {
            if (player != null) {
                // 同一批集数已经在预热了：只需要把目标位置更新一下，别重建。
                if (startPositionMs > 0L) runCatching { player?.seekTo(startPositionMs) }
                return@runOnMain
            }
            runCatching {
                val p = build(context, adFilterEnabled)
                player = p
                episodes = episodeUrls
                episodeIndex = index
                startPosMs = startPositionMs
                createdAt = System.currentTimeMillis()
                p.setMediaItems(
                    episodeUrls.mapIndexed { i, url ->
                        androidx.media3.common.MediaItem.Builder()
                            .setUri(url)
                            .setMediaId(mediaIds.getOrElse(i) { "" })
                            .build()
                    },
                    index,
                    startPositionMs.coerceAtLeast(0L),
                )
                p.playWhenReady = false
                p.prepare()
                Log.d(TAG, "PREWARM 开始预热 第${index + 1}集 @${startPositionMs}ms")
                handler.removeCallbacks(expireTask)
                handler.postDelayed(expireTask, KEEP_MS)
            }.onFailure {
                Log.w(TAG, "PREWARM 预热失败 ${it.message}")
                release()
            }
        }
    }

    /**
     * 播放页进来时取实例。只有「集数列表和集索引完全一致、且没超时」才交出去，
     * 否则原样释放，避免拿错片子播出别的集。
     */
    fun take(episodeUrls: List<String>, index: Int): ExoPlayer? {
        val p = player ?: return null
        val fresh = System.currentTimeMillis() - createdAt <= KEEP_MS
        val match = fresh && episodeUrls == episodes && index == episodeIndex
        if (!match) {
            Log.d(TAG, "PREWARM 不匹配，丢弃（match=$match fresh=$fresh）")
            release()
            return null
        }
        handler.removeCallbacks(expireTask)
        player = null
        episodes = emptyList()
        episodeIndex = -1
        createdAt = 0L
        Log.d(TAG, "PREWARM 已被播放页接管 @${startPosMs}ms")
        return p
    }

    fun release() {
        handler.removeCallbacks(expireTask)
        val p = player
        player = null
        episodes = emptyList()
        episodeIndex = -1
        createdAt = 0L
        if (p != null) runOnMain { runCatching { p.release() } }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    /** 和播放页里那份播放器配置保持一致：同一套 UA/DoH、同一份分片缓存、同一组缓冲参数。 */
    private fun build(context: Context, adFilterEnabled: Boolean): ExoPlayer {
        val playlistCache = runCatching {
            okhttp3.Cache(File(context.cacheDir, "playlist_cache"), 30L * 1024 * 1024)
        }.getOrNull()
        val client = okhttp3.OkHttpClient.Builder()
            .dns(DohDns)
            .apply {
                if (adFilterEnabled) addInterceptor(AdFilterInterceptor())
                addInterceptor(MediaUaInterceptor())
            }
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .apply { if (playlistCache != null) cache(playlistCache) }
            .build()
        val upstream = OkHttpDataSource.Factory(client)
            .setDefaultRequestProperties(mapOf("User-Agent" to MediaUaInterceptor.PLAYER_UA))
        val cachedFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(MediaCache.get(context))
            .setUpstreamDataSourceFactory(upstream)
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context)
            .setRenderersFactory(renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cachedFactory))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 90_000, 1_500, 2_500)
                    .build(),
            )
            .build()
    }
}
