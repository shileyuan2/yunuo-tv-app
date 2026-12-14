package com.tvbox.app.data

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/** 下载一条字幕的结果：解出来的时间轴，或者失败的原因（给用户看的中文话）。 */
data class SubtitleFetch(val cues: List<SubtitleCue>, val error: String?)

/** 一条字幕：起止时间 + 要显示的文字（可含换行）。 */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/** 网上搜到的一条字幕文件。 */
data class SubtitleTrack(
    val fileName: String,
    val language: String,
    val format: String,
    val downloads: Int,
    val downloadUrl: String,
    val movieName: String = "",
    /** 站方记录的影片时长（毫秒），0 表示未知。用来判断这条字幕是不是对得上本集。 */
    val movieDurationMs: Long = 0L,
) {
    val display: String
        get() {
            val clock = if (movieDurationMs >= 60_000L) {
                val total = movieDurationMs / 1000
                val h = total / 3600
                val m = (total % 3600) / 60
                if (h > 0) " %d:%02d:%02d".format(h, m, total % 60) else " %d:%02d".format(m, total % 60)
            } else ""
            // 把站方记录的片名和片长摆出来：一眼能看出这条到底是不是这部剧。
            val title = movieName.trim().ifEmpty { fileName }
            return "$language$clock · ${title.take(26)}"
        }
}

/**
 * 网上找字幕：走 OpenSubtitles 的公开检索接口（不用注册、不用 token），
 * 搜到的是别人上传的字幕，下载下来自己解析成一条条时间轴，由播放页自己画在画面上。
 * 不用播放器的字幕轨，是因为换轨要重新准备整条流，拖动和换源都会抖一下。
 */
object SubtitleRepository {

    private const val REST = "https://rest.opensubtitles.org/search"
    private const val UA = "TvBoxYunuo/1.8 (Android)"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** 先按「片名 + 年份」找中文，找不到再放宽到全语言。durationMs 是本集片长，用来挑对版的候选。 */
    suspend fun search(name: String, year: String?, durationMs: Long = 0L): List<SubtitleTrack> =
        withContext(Dispatchers.IO) {
            val title = name.trim()
            if (title.isEmpty()) return@withContext emptyList()
            val yearText = year?.trim()?.takeIf { it.length >= 4 }
            val attempts = ArrayList<Pair<String, String?>>()
            if (yearText != null) attempts.add("$title $yearText" to "chi")
            attempts.add(title to "chi")
            if (yearText != null) attempts.add("$title $yearText" to null)
            attempts.add(title to null)
            for ((query, langs) in attempts) {
                val tracks = runCatching { requestList(query, langs, durationMs, title) }.getOrDefault(emptyList())
                if (tracks.isNotEmpty()) return@withContext tracks
            }
            emptyList()
        }

    /** 下载 + 解压 + 转码 + 解析；每一步失败都给出能看懂的原因。 */
    suspend fun fetch(track: SubtitleTrack): SubtitleFetch = withContext(Dispatchers.IO) {
        val raw = try {
            download(track.downloadUrl)
        } catch (error: Exception) {
            val code = error.message.orEmpty()
            return@withContext SubtitleFetch(
                emptyList(),
                if (code.startsWith("HTTP")) "下载被站方拒绝（$code）" else "下载失败（${code.take(20)}）",
            )
        }
        val payload = runCatching { unpack(raw) }.getOrNull()
            ?: return@withContext SubtitleFetch(emptyList(), "解压失败，这条文件格式不对")
        val text = decodeText(payload)
        val cues = if (text.contains("[Script Info]") || text.contains("[Events]")) {
            parseAss(text)
        } else {
            parseSrt(text)
        }.sortedBy { it.startMs }
        if (cues.isEmpty()) {
            SubtitleFetch(emptyList(), "解不开时间轴（正文 ${text.length} 字）")
        } else {
            SubtitleFetch(cues, null)
        }
    }

    /**
     * 判断一条候选是不是真的跟本片有关。
     * OpenSubtitles 的全文检索很松，搜「四渡」能返回一堆别的英文片，直接拿来当然对不上画面，
     * 所以先按片名做一遍相关性筛查：中文片要求片名里的汉字至少对得上两个。
     */
    private fun nameRelated(our: String, theirMovie: String, theirFile: String): Boolean {
        val target = our.trim()
        if (target.isEmpty()) return true
        fun cjk(text: String) = text.filter { it.code in 0x4E00..0x9FFF }
        val ourCjk = cjk(target)
        if (ourCjk.isNotEmpty()) {
            val theirs = theirMovie + theirFile
            if (cjk(theirs).isEmpty()) return false
            if (theirs.contains(target)) return true
            return ourCjk.toSet().count { theirs.contains(it) } >= 2
        }
        val needle = target.lowercase().replace(" ", "")
        val hay = (theirMovie + theirFile).lowercase().replace(" ", "")
        return needle.isNotEmpty() && hay.contains(needle)
    }

    private fun requestList(query: String, langs: String?, durationMs: Long, titleFilter: String): List<SubtitleTrack> {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val url = buildString {
            append(REST).append("/query-").append(encoded)
            if (langs != null) append("/sublanguageid-").append(langs)
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty().trim()
            if (!body.startsWith("[")) return emptyList()
            val array = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
            val seen = HashSet<String>()
            val result = ArrayList<SubtitleTrack>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val fileName = item.optString("SubFileName").orEmpty()
                val link = item.optString("SubDownloadLink").orEmpty()
                if (fileName.isBlank() || link.isBlank()) continue
                val extension = fileName.substringAfterLast('.', "").lowercase()
                if (extension !in setOf("srt", "ass", "ssa", "zip")) continue
                if (!seen.add(fileName)) continue
                val language = item.optString("LanguageName").orEmpty()
                    .ifBlank { item.optString("SubLanguageID") }
                val movieName = item.optString("MovieName").orEmpty()
                if (!nameRelated(titleFilter, movieName, fileName)) continue
                result.add(
                    SubtitleTrack(
                        fileName = fileName,
                        language = language,
                        format = extension,
                        downloads = item.optString("SubDownloadsCnt").toIntOrNull() ?: 0,
                        downloadUrl = link,
                        movieName = movieName,
                        movieDurationMs = item.optString("MovieTimeMS").toLongOrNull() ?: 0L,
                    ),
                )
            }
            // 排序：中文优先 → 片长和本集接近的优先 → 下载量高的优先。
            return result.sortedWith(
                compareByDescending<SubtitleTrack> {
                    if (it.language.contains("Chinese", true) || it.language.contains("中文")) 1 else 0
                }.thenByDescending {
                    if (durationMs > 0 && it.movieDurationMs > 0 &&
                        kotlin.math.abs(it.movieDurationMs - durationMs) <= durationMs / 4
                    ) 1 else 0
                }.thenByDescending { it.downloads },
            ).take(40)
        }
    }

    private fun download(url: String): ByteArray {
        // 安卓 9 以后默认禁止明文 http，站点给的老链接可能是 http://，统一升级成 https。
        val safeUrl = url.replaceFirst("http://", "https://")
        val request = Request.Builder()
            .url(safeUrl)
            .header("User-Agent", UA)
            // 下载服务器有时校验来路，带上站内 Referer 更稳。
            .header("Referer", "https://www.opensubtitles.org/")
            .header("Accept", "*/*")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return response.body?.bytes() ?: throw IOException("空响应")
        }
    }

    /** 站点给的是 .gz 或 .zip；解开后才是字幕正文。 */
    private fun unpack(raw: ByteArray): ByteArray? {
        if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
            return runCatching {
                GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            }.getOrNull()
        }
        if (raw.size > 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4b.toByte()) {
            return runCatching {
                ZipInputStream(ByteArrayInputStream(raw)).use { zip ->
                    var entry = zip.nextEntry
                    var bytes: ByteArray? = null
                    while (entry != null) {
                        val entryName = entry.name.lowercase()
                        if (entryName.endsWith(".srt") || entryName.endsWith(".ass") || entryName.endsWith(".ssa")) {
                            bytes = zip.readBytes()
                            break
                        }
                        entry = zip.nextEntry
                    }
                    bytes
                }
            }.getOrNull()
        }
        return raw
    }

    /** 老字幕多半是 GBK/GB18030，先按 UTF-8 严格试一遍，不行再按 GBK 解。 */
    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return runCatching { Charsets.UTF_16LE.decode(ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString() }
                    .getOrDefault("")
            }
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return runCatching { Charsets.UTF_16BE.decode(ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString() }
                    .getOrDefault("")
            }
        }
        val offset = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) 3 else 0
        val utf8 = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
        }.getOrElse { null as String? }
        if (utf8 != null) return utf8
        return runCatching { Charset.forName("GB18030").decode(ByteBuffer.wrap(bytes)).toString() }
            .getOrDefault(String(bytes, Charsets.ISO_8859_1))
    }

    /**
     * 手写时间轴解析，刻意不用正则：Android 的 java.util.regex 对 } 等写法比 PC 的 JDK 严格，
     * 之前用正则直接抛 PatternSyntaxException，整条字幕链路就此失败。
     */
    private fun parseTimestamp(raw: String): Long? {
        val text = raw.trim().replace(',', '.')
        if (text.isEmpty()) return null
        val parts = text.split(':')
        if (parts.size < 2) return null
        val tail = parts.last().split('.')
        val seconds = tail[0].trim().toLongOrNull() ?: return null
        var millis = 0L
        if (tail.size > 1) {
            val frac = tail[1].trim().filter { it.isDigit() }
            millis = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: 0L) * 100
                2 -> (frac.toLongOrNull() ?: 0L) * 10
                else -> frac.take(3).toLongOrNull() ?: 0L
            }
        }
        val minutes = parts[parts.size - 2].trim().toLongOrNull() ?: return null
        val hours = if (parts.size >= 3) parts[0].trim().toLongOrNull() ?: 0L else 0L
        return hours * 3_600_000L + minutes * 60_000L + seconds * 1_000L + millis
    }

    /** 去掉 {样式标签} 和 <html 标签>，手写扫描，避免正则。 */
    private fun stripTags(raw: String): String {
        if ('{' !in raw && '<' !in raw) return raw.trim()
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            when (val ch = raw[i]) {
                '{', '<' -> {
                    val close = if (ch == '{') '}' else '>'
                    val end = raw.indexOf(close, i + 1)
                    if (end < 0) { out.append(raw.substring(i)); i = raw.length } else i = end + 1
                }
                else -> { out.append(ch); i++ }
            }
        }
        return out.toString().trim()
    }

    private fun parseSrt(text: String): List<SubtitleCue> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').lines()
        val result = ArrayList<SubtitleCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val arrow = line.indexOf("-->")
            if (arrow <= 0) { i++; continue }
            val start = parseTimestamp(line.substring(0, arrow))
            val end = parseTimestamp(line.substring(arrow + 3))
            if (start == null || end == null || end <= start) { i++; continue }
            val body = StringBuilder()
            var j = i + 1
            while (j < lines.size) {
                val next = lines[j]
                if (next.trim().isEmpty() || next.contains("-->")) break
                val cleaned = stripTags(next)
                if (cleaned.isNotEmpty()) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(cleaned)
                }
                j++
            }
            if (body.isNotEmpty()) result.add(SubtitleCue(start, end, body.toString()))
            i = if (j > i) j else i + 1
        }
        return result
    }

    private fun parseAss(text: String): List<SubtitleCue> {
        val result = ArrayList<SubtitleCue>()
        text.replace("\r\n", "\n").replace('\r', '\n').lines().forEach { line ->
            if (!line.startsWith("Dialogue:", ignoreCase = true)) return@forEach
            val fields = line.substringAfter("Dialogue:").split(',')
            if (fields.size < 10) return@forEach
            val start = parseTimestamp(fields[1]) ?: return@forEach
            val end = parseTimestamp(fields[2]) ?: return@forEach
            if (end <= start) return@forEach
            val body = stripTags(fields.drop(9).joinToString(","))
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .trim()
            if (body.isEmpty()) return@forEach
            result.add(SubtitleCue(start, end, body))
        }
        return result
    }

    /**
     * 找当前时间该显示哪条。
     * 二分先定位「开始时间不晚于当前」的最后一条，再往前回看几条兜住时间轴重叠的情况。
     */
    fun cueAt(cues: List<SubtitleCue>, positionMs: Long): String? {
        if (cues.isEmpty()) return null
        if (positionMs < cues.first().startMs) return null
        var low = 0
        var high = cues.size - 1
        var index = 0
        while (low <= high) {
            val middle = (low + high) / 2
            if (cues[middle].startMs <= positionMs) {
                index = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        for (i in index downTo (index - 2).coerceAtLeast(0)) {
            val cue = cues[i]
            if (positionMs in cue.startMs..cue.endMs) return cue.text
        }
        return null
    }
}
