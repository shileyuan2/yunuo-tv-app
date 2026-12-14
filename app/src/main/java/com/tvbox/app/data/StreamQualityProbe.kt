package com.tvbox.app.data

import com.tvbox.app.domain.PlaySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 线路清晰度探测：只读 m3u8 头部几百字节，不下载任何视频分片。
 *
 * 两道判断：
 * 1. 线路名里自带的 4K / 蓝光 / 1080P / 720P 这类关键字，最准也最便宜；
 * 2. 名字里没写的，读一次播放列表，从 #EXT-X-STREAM-INF 的 RESOLUTION=1920x1080 里拿。
 *
 * 全部在后台跑，失败就返回 0，绝不影响当前播放。
 */
object StreamQualityProbe {

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    /** 把线路名翻成「高度」：2160 = 4K，1080 = 1080P，720 = 720P，0 = 看不出来。 */
    fun heightFromName(name: String): Int {
        val n = name.lowercase()
        return when {
            n.contains("4k") || n.contains("2160") || n.contains("uhd") -> 2160
            n.contains("蓝光") || n.contains("原画") || n.contains("超清") -> 1080
            n.contains("1080") -> 1080
            n.contains("720") || n.contains("高清") -> 720
            n.contains("480") || n.contains("标清") -> 480
            else -> 0
        }
    }

    /** 读 m3u8 主播放列表，取最高的 RESOLUTION 高度；不是 m3u8 或拿不到就返回 0。 */
    suspend fun heightFromPlaylist(url: String): Int = withContext(Dispatchers.IO) {
        if (!url.contains(".m3u8", ignoreCase = true)) return@withContext 0
        runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36")
                // 只要头部，别把整个列表拉下来
                .header("Range", "bytes=0-12287")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) return@use 0
                val body = response.body.byteStream().use { stream ->
                    val buffer = ByteArray(12 * 1024)
                    val read = stream.read(buffer).coerceAtLeast(0)
                    String(buffer, 0, read, Charsets.UTF_8)
                }
                parseHeight(body)
            }
        }.getOrDefault(0)
    }

    private val resolutionRegex = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)

    fun parseHeight(playlist: String): Int =
        resolutionRegex.findAll(playlist)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull()
            ?: 0

    /** 综合判断一条线路的清晰度。 */
    suspend fun qualityOf(source: PlaySource): Int {
        val byName = heightFromName(source.name)
        if (byName > 0) return byName
        // 名字没写才去读一次播放列表
        val url = source.episodes.firstOrNull()?.url.orEmpty()
        if (url.isBlank()) return 0
        return heightFromPlaylist(url)
    }

    fun label(height: Int): String = when {
        height >= 2160 -> "4K"
        height >= 1080 -> "1080P"
        height >= 720 -> "720P"
        height >= 480 -> "480P"
        else -> "未知"
    }
}
