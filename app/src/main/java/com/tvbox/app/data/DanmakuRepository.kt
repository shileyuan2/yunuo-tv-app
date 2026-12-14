package com.tvbox.app.data

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater

/**
 * 弹幕：按「剧名 + 第几集」去 B 站找对应视频，拉它的弹幕。
 *
 * 走的是 B 站网页端那套公开接口，匿名可用，但需要两个前提：
 * 1. 带 buvid3/buvid4 cookie（先打 /x/frontend/finger/spi 换）；
 * 2. 搜索接口要 wbi 签名（nav 接口拿 img_key/sub_key，按固定混淆表重排后取前 32 位当密钥）。
 * 拉回来的弹幕是 XML，可能是 raw deflate 压过的，解不开就按明文读。
 */
object DanmakuRepository {

    data class Item(
        val timeMs: Long,
        val text: String,
        val color: Int,
        val mode: Int,
        val sizePx: Int,
    )

    private data class Video(
        val bvid: String,
        val title: String,
        val durationSec: Int,
        val danmakuCount: Int = 0,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val MIXIN_TABLE = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    )

    private var buvid3: String? = null
    private var buvid4: String? = null
    private var mixinKey: String? = null
    private var mixinAt: Long = 0L

    private val cache = HashMap<String, List<Item>>()
    private val diag = StringBuilder()
    private fun log(line: String) {
        if (diag.length < 4_000) diag.appendLine(line)
    }

    /** 同一个片名+集数只拉一次，播放页来回切也不重复打网络。 */
    suspend fun load(seriesName: String, episode: Int): List<Item> = withContext(Dispatchers.IO) {
        val query = cleanName(seriesName)
        if (query.isBlank()) return@withContext emptyList()
        val key = "$query#$episode"
        cache[key]?.let { return@withContext it }

        val result = runCatching { fetchInternal(query, episode) }.getOrDefault(emptyList())
        if (result.isNotEmpty()) cache[key] = result
        result
    }

    /** 弹幕自检：一步一步跑链路，把关键结果吐出来，用户截图就能定位卡在哪。 */
    suspend fun selfTest(): String = withContext(Dispatchers.IO) {
        diag.setLength(0)
        log("== 弹幕自检 ==")
        ensureCookies()
        log("buvid3=${buvid3?.take(14) ?: "取不到"}")
        ensureMixinKey()
        log("mixinKey=${mixinKey ?: "取不到"}")
        val videos = runCatching { searchOnce("庆余年") }.getOrElse {
            log("搜索异常 ${it.javaClass.simpleName}: ${it.message}")
            emptyList()
        }
        log("搜索命中 ${videos.size} 条")
        videos.take(3).forEach {
            log("  ${it.bvid} 弹幕${it.danmakuCount} 时长${it.durationSec}s ${it.title.take(18)}")
        }
        val first = videos.firstOrNull { it.title.contains("合集") || it.title.contains("全集") }
            ?: videos.firstOrNull()
        if (first != null) {
            val pages = runCatching { pageList(first.bvid) }.getOrElse {
                log("取分页异常 ${it.message}")
                emptyList()
            }
            log("候选 ${first.bvid} 分页=${pages.size}")
            if (pages.isNotEmpty()) {
                val count = runCatching { comments(pages[0]) }.getOrElse {
                    log("取弹幕异常 ${it.message}")
                    emptyList()
                }.size
                log("第1集弹幕=$count 条")
            }
        } else {
            log("没有可用候选")
        }
        diag.toString()
    }

    fun peekCache(seriesName: String, episode: Int): List<Item>? {
        val query = cleanName(seriesName)
        return cache["$query#$episode"]
    }

    private fun cleanName(raw: String): String =
        raw.replace(Regex("[（(\\[【].*?[)）\\]】]"), "")
            .replace(Regex("第[一二三四五六七八九十0-9]+季"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun fetchInternal(query: String, episode: Int): List<Item> {
        ensureCookies()
        val videos = searchVideos(query)
        com.tvbox.app.data.DiagLog.add("DANMAKU_SEARCH q=$query ep=$episode hits=${videos.size}")
        if (videos.isEmpty()) return emptyList()

        // 先找「合集/全集」这种分 P 视频：分 P 序号通常就是集数，对应关系最准。
        // 标题里带这些词的一律不要——时间轴和正片完全对不上，挂上去只会满屏错位吐槽。
        val noisy = listOf(
            "reaction", "Reaction", "解说", "影评", "吐槽", "有声", "朗读", "一口气看完", "赏析", "讲电影",
            // 这些是花絮/宣传物料，弹幕不是正片语境，挂上去反而乱
            "PV", "预告", "花絮", "混剪", "访谈", "锐评", "直播回放", "剪辑", "片段", "幕后",
        )
        val ordered = videos
            .filter { video -> noisy.none { video.title.contains(it) } }
            .filter { video ->
                val plain = query.replace(" ", "")
                val title = video.title.replace(" ", "")
                // 片名前 4 字对上最准；对不上时退到前 2 字，避免「标题只写了一半」全被丢光
                title.contains(plain.take(4)) || (plain.length >= 2 && title.contains(plain.take(2)))
            }
            .sortedWith(
                // 优先找弹幕池够大的（几百条以下的基本是没人看的搬运，放上去等于没弹幕）
                compareByDescending<Video> { it.danmakuCount >= 800 }
                    .thenByDescending { isCollection(it.title) }
                    .thenByDescending { it.danmakuCount }
                    .thenByDescending { it.durationSec },
            )
        for (video in ordered.take(6)) {
            val pages = runCatching { pageList(video.bvid) }.getOrDefault(emptyList())
            com.tvbox.app.data.DiagLog.add(
                "DANMAKU_CAND bvid=${video.bvid} pages=${pages.size} dur=${video.durationSec} title=${video.title.take(24)}",
            )
            if (pages.isEmpty()) continue
            val target = when {
                pages.size >= episode && pages.size > 1 -> pages[episode - 1]
                pages.size == 1 && containsEpisode(video.title, episode) -> pages[0]
                // 电影 / 剧场版：单个 P、时长够长、看的是第一集，标题不写集数也认
                pages.size == 1 && episode <= 1 && video.durationSec >= 900 -> pages[0]
                else -> null
            } ?: continue
            val items = runCatching { comments(target) }.getOrDefault(emptyList())
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    private fun isCollection(title: String): Boolean =
        title.contains("合集") || title.contains("全集") || title.contains("完整版") ||
            Regex("全\\s*\\d+\\s*集").containsMatchIn(title)

    private fun containsEpisode(title: String, episode: Int): Boolean {
        val cn = arrayOf("一", "二", "三", "四", "五", "六", "七", "八", "九", "十")
        val digits = "第$episode" + "集"
        if (title.contains(digits)) return true
        val chinese = if (episode in 1..10) "第${cn[episode - 1]}集" else ""
        return chinese.isNotEmpty() && title.contains(chinese)
    }

    private fun ensureCookies() {
        if (buvid3 != null) return
        val body = get("https://api.bilibili.com/x/frontend/finger/spi") ?: return
        val b3 = Regex("\"b_3\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1)
        val b4 = Regex("\"b_4\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1)
        buvid3 = b3
        buvid4 = b4
    }

    private fun cookieHeader(): String = buildString {
        buvid3?.let { append("buvid3=$it; ") }
        buvid4?.let { append("buvid4=$it; ") }
        append("b_nut=1")
    }

    private fun ensureMixinKey() {
        val now = System.currentTimeMillis()
        if (mixinKey != null && now - mixinAt < 6 * 60 * 60 * 1000L) return
        val body = get("https://api.bilibili.com/x/web-interface/nav") ?: return
        val img = Regex("\"img_url\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1) ?: return
        val sub = Regex("\"sub_url\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1) ?: return
        val imgKey = img.substringAfterLast('/').substringBefore('.')
        val subKey = sub.substringAfterLast('/').substringBefore('.')
        // 注意顺序：B 站的 mixinKey 必须是 imgKey + subKey，反过来算出来的 w_rid 全错，
        // 搜索接口会直接拒绝（-403），表现就是「所有电视剧都没弹幕」。
        val raw = imgKey + subKey
        val builder = StringBuilder()
        for (index in MIXIN_TABLE) {
            if (index < raw.length) builder.append(raw[index])
            if (builder.length >= 32) break
        }
        mixinKey = builder.toString()
        mixinAt = now
    }

    private fun wbiUrl(base: String, params: Map<String, String>): String? {
        ensureMixinKey()
        val key = mixinKey ?: return null
        val all = params.toMutableMap()
        all["wts"] = (System.currentTimeMillis() / 1000).toString()
        val query = all.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }
        val digest = MessageDigest.getInstance("MD5").digest((query + key).toByteArray())
        val wRid = digest.joinToString("") { "%02x".format(it) }
        return "$base?$query&w_rid=$wRid"
    }

    private fun searchVideos(query: String): List<Video> {
        // B 站搜索偶尔会抽风返回空/风控页，重试两次，别让用户以为弹幕坏了
        repeat(3) { attempt ->
            // 第 2、3 次退到不用签名的老搜索接口：部分网络/风控环境下 wbi 签名会被拒，
            // 老接口通常还能返回，保证至少有一条路能拿到弹幕。
            val got = searchOnce(query, legacy = attempt > 0)
            if (got.isNotEmpty()) return got
            if (attempt < 2) Thread.sleep(700L + attempt * 400L)
        }
        return emptyList()
    }

    private fun searchOnce(query: String, legacy: Boolean = false): List<Video> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (legacy) {
            "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=$encoded&page=1"
        } else {
            wbiUrl(
                "https://api.bilibili.com/x/web-interface/wbi/search/type",
                mapOf("search_type" to "video", "keyword" to encoded, "page" to "1"),
            )
        } ?: return emptyList()
        log("搜索方式=${if (legacy) "老接口" else "wbi签名"}")
        val body = get(url, referer = "https://search.bilibili.com")
        if (body == null) { log("搜索无响应（网络或超时）"); return emptyList() }
        log("搜索响应 ${body.take(120).replace("\n", " ")}")
        // 必须按 JSON 解析：搜索接口的 title 里中文是 \uXXXX 转义、关键词还套着 <em> 高亮标签，
        // 用正则会截成「【\u003cem class=\」这种垃圾，标题匹配全灭 → 一部剧都搜不到 → 没弹幕。
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val result = root.optJSONObject("data")?.optJSONArray("result") ?: return emptyList()
        val list = ArrayList<Video>(result.length())
        for (index in 0 until result.length()) {
            val item = result.optJSONObject(index) ?: continue
            val bvid = item.optString("bvid")
            if (bvid.isBlank()) continue
            val title = item.optString("title").replace(Regex("<[^>]+>"), "").trim()
            if (title.isBlank()) continue
            val durationText = item.optString("duration")
            val durationSec = parseDurationText(durationText)
            val dmCount = item.optInt("video_review", item.optInt("danmaku", 0))
            list.add(Video(bvid, title, durationSec, dmCount))
        }
        return list.distinctBy { it.bvid }
            // 时长缺失（0）时别丢，宁可先拿去试；有明确时长的才卡 10 分钟
            .filter { it.durationSec == 0 || it.durationSec >= 600 }
    }

    private fun parseDurationText(text: String): Int {
        if (text.isBlank()) return 0
        val parts = text.trim().split(":")
        return when (parts.size) {
            3 -> (parts[0].toIntOrNull() ?: 0) * 3600 + (parts[1].toIntOrNull() ?: 0) * 60 +
                (parts[2].toIntOrNull() ?: 0)
            2 -> (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
            else -> text.toIntOrNull() ?: 0
        }
    }

    private fun parseDuration(window: String): Int {
        val text = Regex("\"duration\":\"([^\"]+)\"").find(window)?.groupValues?.getOrNull(1) ?: return 0
        val parts = text.split(":")
        return when (parts.size) {
            3 -> (parts[0].toIntOrNull() ?: 0) * 3600 + (parts[1].toIntOrNull() ?: 0) * 60 + (parts[2].toIntOrNull() ?: 0)
            2 -> (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 0)
            else -> text.toIntOrNull() ?: 0
        }
    }

    private fun pageList(bvid: String): List<String> {
        val body = get("https://api.bilibili.com/x/player/pagelist?bvid=$bvid") ?: return emptyList()
        return Regex("\"cid\":(\\d+)").findAll(body).map { it.groupValues[1] }.toList()
    }

    private fun comments(cid: String): List<Item> {
        val request = Request.Builder()
            .url("https://api.bilibili.com/x/v1/dm/list.so?oid=$cid")
            .header("User-Agent", UA)
            .header("Referer", "https://www.bilibili.com")
            .header("Cookie", cookieHeader())
            .build()
        val bytes = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            response.body?.bytes() ?: return emptyList()
        }
        val xml = runCatching {
            // B 站的 dm/list.so 返回的是裸 deflate（没有 Content-Encoding 头），OkHttp 不会自动解；
            // 而且解压后常见 1MB 以上，一次性 inflate 会只解出一段，XML 被截断就整集 0 条。
            // 必须循环读到 finished。
            val inflater = Inflater(true)
            inflater.setInput(bytes)
            val out = java.io.ByteArrayOutputStream(bytes.size)
            val buffer = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val size = inflater.inflate(buffer)
                if (size > 0) {
                    out.write(buffer, 0, size)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            inflater.end()
            out.toString("UTF-8")
        }.getOrElse { bytes.toString(Charsets.UTF_8) }
        val items = parseXml(xml)
        com.tvbox.app.data.DiagLog.add(
            "DANMAKU cid=$cid bytes=${bytes.size} xml=${xml.length} items=${items.size}",
        )
        return items
    }

    private fun parseXml(xml: String): List<Item> {
        if (!xml.contains("<d p=")) return emptyList()
        val items = ArrayList<Item>(2048)
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)), "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "d") {
                val p = parser.getAttributeValue(null, "p").orEmpty()
                val text = parser.nextText().trim()
                val fields = p.split(",")
                if (fields.size >= 4 && text.isNotBlank()) {
                    val timeMs = ((fields[0].toDoubleOrNull() ?: 0.0) * 1000).toLong()
                    val mode = fields[1].toIntOrNull() ?: 1
                    val size = fields[2].toIntOrNull() ?: 25
                    val color = fields[3].toLongOrNull()?.toInt() ?: 0xFFFFFF
                    items.add(Item(timeMs, text, color, mode, size))
                }
            }
            event = parser.next()
        }
        items.sortBy { it.timeMs }
        return items
    }

    private fun get(url: String, referer: String = "https://www.bilibili.com"): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", referer)
            .header("Cookie", cookieHeader())
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()
        }
    }.getOrNull()
}
