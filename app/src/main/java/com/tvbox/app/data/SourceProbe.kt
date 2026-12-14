package com.tvbox.app.data

import com.tvbox.app.domain.ApiLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 源体检：连通 → 测速 → 测真实画质，一次跑完。
 *
 * 画质判定只认真东西：把首条结果的播放地址取出来，如果是 HLS 清单，
 * 解析里面的 RESOLUTION / BANDWIDTH。源页面上写的「4K 蓝光」一概不采信。
 */
class SourceProbe(
    private val client: OkHttpClient = defaultProbeClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun probe(line: ApiLine, rounds: Int = 3): SourceRank = withContext(Dispatchers.IO) {
        val base = line.baseUrls.firstOrNull().orEmpty()
        if (base.isBlank()) return@withContext SourceRank(id = line.id, measuredAt = System.currentTimeMillis())

        val timings = ArrayList<Long>(rounds)
        var okCount = 0
        var playUrl: String? = null

        repeat(rounds.coerceAtLeast(1)) {
            val started = System.nanoTime()
            val text = runCatching { fetchText(base + "?ac=videolist&pg=1") }.getOrNull()
            val cost = (System.nanoTime() - started) / 1_000_000L
            if (!text.isNullOrBlank() && looksLikeCatalog(text)) {
                okCount++
                timings.add(cost)
                if (playUrl == null) playUrl = firstPlayUrl(text)
            } else {
                timings.add(cost)
            }
        }

        // 首页没带播放地址，就去详情接口捞一条
        if (playUrl == null && okCount > 0) {
            val detail = runCatching { fetchText(base + "?ac=videolist&pg=1&ids=" + firstId(base)) }.getOrNull()
            if (!detail.isNullOrBlank()) playUrl = firstPlayUrl(detail)
        }

        val quality = playUrl?.let { measureQuality(it) } ?: Quality(0, 0)
        val median = timings.sorted().let { sorted ->
            if (sorted.isEmpty()) 0L else sorted[sorted.size / 2]
        }

        SourceRank(
            id = line.id,
            height = quality.height,
            bandwidthKbps = quality.bandwidthKbps,
            latencyMs = median.toInt(),
            okCount = okCount,
            totalCount = rounds,
            measuredAt = System.currentTimeMillis(),
        )
    }

    /** 批量体检，最多 4 个并发，避免把人家的站打挂、也避免自己 IP 被封 */
    suspend fun probeAll(lines: List<ApiLine>, onEach: (SourceRank) -> Unit = {}): List<SourceRank> =
        coroutineScope {
            lines.chunked(4).flatMap { chunk ->
                chunk.map { line ->
                    async(Dispatchers.IO) {
                        probe(line).also { onEach(it) }
                    }
                }.awaitAll()
            }
        }

    private fun fetchText(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "okhttp/4.12.0")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body?.string()
        }
    }

    private fun looksLikeCatalog(text: String): Boolean = runCatching {
        val root = json.parseToJsonElement(text).jsonObject
        val list = root["list"]?.jsonArray
        list != null
    }.getOrDefault(false)

    private fun firstId(base: String): String = runCatching {
        val text = fetchText(base + "?ac=videolist&pg=1").orEmpty()
        val list = json.parseToJsonElement(text).jsonObject["list"]?.jsonArray
        list?.firstOrNull()?.jsonObject?.get("vod_id")?.jsonPrimitive?.intOrNull?.toString()
    }.getOrNull().orEmpty()

    /** 从 MacCMS 的 vod_play_url 里挑一个最可能是 HLS 的播放地址 */
    private fun firstPlayUrl(text: String): String? = runCatching {
        val list = json.parseToJsonElement(text).jsonObject["list"]?.jsonArray ?: return null
        val urls = ArrayList<String>()
        for (element in list) {
            val raw = element.jsonObject["vod_play_url"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
            if (raw.isBlank()) continue
            raw.split('#').forEach { segment ->
                val url = segment.substringAfter('$', "").trim()
                if (url.startsWith("http://") || url.startsWith("https://")) urls.add(url)
            }
            if (urls.isNotEmpty()) break
        }
        urls.firstOrNull { it.contains(".m3u8", ignoreCase = true) } ?: urls.firstOrNull()
    }.getOrNull()

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
        runCatching { content }.getOrNull()

    /** 只对 HLS 清单做画质测量，mp4 不下载（省流量也不打扰源站） */
    private fun measureQuality(playUrl: String): Quality {
        if (!playUrl.contains(".m3u8", ignoreCase = true)) return Quality(0, 0)
        val text = runCatching { fetchText(playUrl) }.getOrNull().orEmpty()
        if (text.isBlank() || !text.contains("#EXTM3U")) return Quality(0, 0)

        val resRegex = Regex("RESOLUTION=(\\d{2,5})x(\\d{2,5})")
        val bwRegex = Regex("BANDWIDTH=(\\d{4,9})")

        var bestHeight = 0
        resRegex.findAll(text).forEach { match ->
            val height = match.groupValues[2].toIntOrNull() ?: 0
            if (height in 120..4320 && height > bestHeight) bestHeight = height
        }
        var bestBandwidth = 0
        bwRegex.findAll(text).forEach { match ->
            val bw = match.groupValues[1].toIntOrNull() ?: 0
            if (bw > bestBandwidth) bestBandwidth = bw
        }

        // 单码率清单常常不给 RESOLUTION，用码率反推一个保守档位
        if (bestHeight == 0 && bestBandwidth > 0) {
            bestHeight = when {
                bestBandwidth >= 6_000_000 -> 1080
                bestBandwidth >= 3_000_000 -> 720
                bestBandwidth >= 1_200_000 -> 480
                else -> 360
            }
        }
        val bandwidthKbps = if (bestBandwidth > 0) bestBandwidth / 1000 else 0
        return Quality(bestHeight, bandwidthKbps)
    }

    private data class Quality(val height: Int, val bandwidthKbps: Int)

    private companion object {
        val defaultProbeClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
        }
    }
}
