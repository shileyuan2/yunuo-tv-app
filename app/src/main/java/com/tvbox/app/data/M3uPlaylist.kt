package com.tvbox.app.data

import com.tvbox.app.domain.PlayEpisode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * .m3u / .m3u8 播放列表解析。
 *
 * 用户给的是 IPTV 那种频道列表（#EXTINF 一行一条，下一行是地址），
 * 不是单条 m3u8 直播流——所以要先当列表解析，再挑频道播。
 */
object M3uPlaylist {

    /** 先读一段判断它到底是频道列表还是单条流；顺便避开整文件几十 MB 全下载。 */
    suspend fun peek(url: String, bytes: Int = 64 * 1024): String = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).build()
            MacCmsNetwork.client.newCall(request).execute().use { response ->
                val body = response.body ?: return@use ""
                val buffer = ByteArray(bytes)
                val read = body.byteStream().read(buffer).coerceAtLeast(0)
                String(buffer, 0, read, Charsets.UTF_8)
            }
        }.getOrDefault("")
    }

    fun looksLikePlaylist(url: String, head: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        if (path.endsWith(".m3u") && !path.endsWith(".m3u8")) return true
        if (path.endsWith(".m3u8")) {
            // HLS 主播放列表：是「一条流的多码率」，不是频道表
            if (head.contains("#EXT-X-STREAM-INF")) return false
            if (head.contains("#EXT-X-TARGETDURATION")) return false
            return head.contains("#EXTINF")
        }
        return head.trimStart().startsWith("#EXTM3U") || head.contains("#EXTINF")
    }

    /** 下载并解析成频道列表。 */
    suspend fun fetchChannels(url: String): List<PlayEpisode> = fetch(url)

    suspend fun fetch(url: String, maxBytes: Int = 8 * 1024 * 1024): List<PlayEpisode> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).build()
            val text = MacCmsNetwork.client.newCall(request).execute().use { response ->
                val body = response.body ?: return@use ""
                val stream = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < maxBytes) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
            parse(text)
        }

    /** #EXTINF:-1 tvg-logo="..." group-title="央视",CCTV-1 综合 → CcTV-1 综合 + 下一行地址 */
    fun parse(text: String): List<PlayEpisode> {
        val result = ArrayList<PlayEpisode>()
        var pendingName: String? = null
        var pendingGroup: String = ""
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val attrs = line.substringBefore(',')
                    pendingGroup = Regex("group-title=\"([^\"]*)\"").find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                    val name = line.substringAfter(',', "").trim()
                    pendingName = name.ifBlank {
                        Regex("tvg-name=\"([^\"]*)\"").find(attrs)?.groupValues?.getOrNull(1).orEmpty()
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val name = pendingName
                    if (name != null && (line.startsWith("http://") || line.startsWith("https://") ||
                            line.startsWith("rtmp") || line.startsWith("rtsp"))
                    ) {
                        val label = if (pendingGroup.isNotBlank()) "$pendingGroup · $name" else name
                        result.add(PlayEpisode(title = label, url = line))
                    }
                    pendingName = null
                }
            }
        }
        return result.distinctBy { it.title + "|" + it.url }
    }
}
