package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.domain.Movie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** 豆瓣片库条目：只有内容目录与评分，没有播放地址。 */
data class DoubanEntry(
    val id: String,
    val title: String,
    val year: Int,
    val kind: String,
    val genres: String,
    val area: String,
    val rating: Float,
    val director: String,
    val intro: String,
    val poster: String = "",
)

data class DoubanLibraryItem(
    val entry: DoubanEntry,
    val movie: Movie? = null,
    val sourceCount: Int = 0,
    val resolved: Boolean = false,
)

data class DoubanSectionInfo(
    val id: String,
    val title: String,
    val itemIds: List<String>,
)

data class DoubanCatalogDoc(
    val updated: String,
    val source: String,
    val sections: List<DoubanSectionInfo>,
    val entries: Map<String, DoubanEntry>,
)

/**
 * 豆瓣片库清单。
 *
 * 主数据源：GitHub 上每日 4 次更新的「豆瓣热门」榜单
 * （artmono/cinephile-douban，含海报、评分、一周口碑榜、地区分榜），
 * 拉回来后在本机转换成 App 自己的目录结构并缓存。
 * 拉不到时依次回落：自建 catalog.json（NAS / GitHub / 代理）→ 打包 assets。
 */
class DoubanCatalog(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cacheFile = File(context.filesDir, "douban_catalog.json")

    private companion object {
        const val UPSTREAM_REPO = "artmono/cinephile-douban"
        const val NAS_URL = "http://2kh4790031.wicp.vip:8090/yunuo/douban.json"
        const val NAS_URL_LAN = "http://192.168.1.105:8090/yunuo/douban.json"
        const val GITHUB_URL = "https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/douban/catalog.json"
        const val PROXY_URL = "https://gh-proxy.com/https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/douban/catalog.json"
        const val MAX_BYTES = 2 * 1024 * 1024

        val UA = "Mozilla/5.0 (Linux; Android 12) YONOTV/1.0"

        val CN_AREAS = setOf("中国大陆", "中国香港", "中国台湾", "中国澳门")
        val WEST_AREAS = setOf(
            "美国", "英国", "法国", "德国", "意大利", "西班牙", "葡萄牙", "加拿大", "澳大利亚",
            "新西兰", "爱尔兰", "荷兰", "比利时", "瑞典", "丹麦", "挪威", "芬兰", "冰岛",
            "俄罗斯", "波兰", "捷克", "奥地利", "瑞士", "希腊", "匈牙利", "罗马尼亚", "乌克兰",
        )
        val EAST_AREAS = setOf("日本", "韩国", "泰国", "印度", "新加坡", "越南")
    }

    /** 先读本地缓存，没有就用打包在 assets 里的初始榜单。 */
    fun cached(): DoubanCatalogDoc? {
        cacheFile.takeIf { it.length() > 0 }?.let { file ->
            runCatching { parse(file.readText()) }.getOrNull()?.let { return it }
        }
        return runCatching {
            context.assets.open("douban_catalog.json").bufferedReader().use { parse(it.readText()) }
        }.getOrNull()
    }

    /** 拉最新清单；成功落盘并返回，失败返回 null（调用方继续用缓存）。 */
    suspend fun refresh(): DoubanCatalogDoc? = withContext(Dispatchers.IO) {
        fetchUpstreamDoc()?.let { fresh ->
            runCatching { cacheFile.writeText(fresh.toString()) }
            runCatching { parse(fresh.toString()) }.getOrNull()?.let { return@withContext it }
        }
        val body = listOf(NAS_URL, NAS_URL_LAN, GITHUB_URL, PROXY_URL).firstNotNullOfOrNull { url ->
            runCatching { fetch(url) }.getOrNull()
        } ?: return@withContext null
        val doc = runCatching { parse(body) }.getOrNull() ?: return@withContext null
        runCatching { cacheFile.writeText(body) }
        doc
    }

    private val UPSTREAM_LISTS = listOf(
        ListSpec("hot", "热门电影", "movie-hotlist-extra-豆瓣热门-全部", "movie", limit = 120),
        ListSpec("tv", "电视剧", "movie-hotlist-latest-最近热门剧集", "tv", limit = 60),
        ListSpec("cn_tv", "国产剧", "movie-hotlist-latest-最近热门国产剧", "tv"),
        ListSpec("kr_tv", "韩剧", "movie-hotlist-latest-最近热门韩剧", "tv"),
        ListSpec("jp_tv", "日剧", "movie-hotlist-latest-最近热门日剧", "tv"),
        ListSpec("us_tv", "英美剧", "movie-hotlist-latest-最近热门英美剧", "tv"),
        ListSpec("variety", "综艺", "movie-hotlist-latest-最近热门综艺", "variety"),
        ListSpec("anime", "动画", "movie-hotlist-latest-最近热门动画", "anime"),
        ListSpec("rt_movie", "实时热门电影", "movie-hotlist-realtime-实时热门电影榜", "movie"),
        ListSpec("rt_tv", "实时热门电视", "movie-hotlist-realtime-实时热门电视榜", "tv"),
    )

    private data class UpItem(
        val id: String,
        val title: String,
        val year: Int,
        val areas: List<String>,
        val genres: List<String>,
        val director: String,
        val rating: Float,
        val intro: String,
        val poster: String,
        val weeklyRank: Int,
        val kind: String,
    )

    private data class ListSpec(
        val sectionId: String,
        val sectionTitle: String,
        val fileStem: String,
        val kind: String,
        val limit: Int = 60,
    )

    /**
     * 上游 cinephile-douban 每天产出多张榜单（电影、剧集、国产剧、日韩剧、英美剧、综艺、动画、实时榜）。
     * 这里把几张拼成一个目录，片库的筛选栏就是这些榜单的顺序。
     */
    private suspend fun fetchUpstreamDoc(): JsonObject? = coroutineScope {
        val results = UPSTREAM_LISTS.map { spec ->
            async(Dispatchers.IO) { spec to fetchListFile(spec.fileStem, spec.kind) }
        }.awaitAll()

        val itemsById = LinkedHashMap<String, UpItem>()
        val sectionIds = LinkedHashMap<String, MutableList<String>>()
        var latest = ""

        results.forEach { (spec, res) ->
            val (items, releaseTime) = res ?: return@forEach
            if (releaseTime > latest) latest = releaseTime
            val ids = sectionIds.getOrPut(spec.sectionId) { mutableListOf() }
            items.forEach { u ->
                if (ids.size < spec.limit && !ids.contains(u.id)) ids += u.id
                itemsById.putIfAbsent(u.id, u)
            }
        }
        if (itemsById.isEmpty()) return@coroutineScope null

        val weeklyIds = itemsById.values.filter { it.weeklyRank < 99 }
            .sortedBy { it.weeklyRank }.take(20).map { it.id }

        fun section(id: String, title: String, list: List<String>): JsonObject? {
            val ids = list.distinct().filter { itemsById.containsKey(it) }
            if (ids.isEmpty()) return null
            return buildJsonObject {
                put("id", id)
                put("title", title)
                put("items", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
            }
        }

        // 一周口碑榜紧跟在热门电影后面，其余按 UPSTREAM_LISTS 的顺序
        val sections = mutableListOf<JsonObject>()
        UPSTREAM_LISTS.forEach { spec ->
            sections += listOfNotNull(section(spec.sectionId, spec.sectionTitle, sectionIds[spec.sectionId].orEmpty()))
            if (spec.sectionId == "hot") {
                sections += listOfNotNull(section("weekly", "一周口碑榜", weeklyIds))
            }
        }

        val updated = latest.take(10).ifBlank { "每日更新" }
        buildJsonObject {
            put("updated", updated)
            put("source", "豆瓣榜单 · cinephile-douban")
            put("sections", buildJsonArray { sections.forEach { add(it) } })
            put("items", buildJsonArray {
                itemsById.values.forEach { u ->
                    add(buildJsonObject {
                        put("id", u.id)
                        put("title", u.title)
                        put("year", JsonPrimitive(u.year))
                        put("kind", u.kind)
                        put("genres", u.genres.joinToString(" "))
                        put("area", u.areas.joinToString("/"))
                        put("rating", JsonPrimitive(u.rating))
                        put("director", u.director)
                        put("intro", u.intro)
                        put("poster", u.poster)
                    })
                }
            })
        }
    }

    /** 取一张榜单文件（今天→昨天→前天，raw → gh-proxy → jsdelivr）。 */
    private fun fetchListFile(stem: String, kind: String): Pair<List<UpItem>, String>? {
        val fmtDate = SimpleDateFormat("yyyyMMdd", Locale.US)
        val fmtMonth = SimpleDateFormat("yyyyMM", Locale.US)
        val cal = Calendar.getInstance()
        val days = (0..2).map {
            if (it > 0) cal.add(Calendar.DAY_OF_MONTH, -1)
            fmtMonth.format(cal.time) to fmtDate.format(cal.time)
        }
        for ((month, day) in days) {
            val path = "data-hot/$month/$stem-$day.json"
            val encoded = path.split('/').joinToString("/") { seg ->
                URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }
            val urls = listOf(
                "https://raw.githubusercontent.com/$UPSTREAM_REPO/main/$encoded",
                "https://gh-proxy.com/https://raw.githubusercontent.com/$UPSTREAM_REPO/main/$encoded",
                "https://cdn.jsdelivr.net/gh/$UPSTREAM_REPO@main/$encoded",
            )
            for (url in urls) {
                val body = runCatching { fetch(url) }.getOrNull() ?: continue
                val parsed = runCatching { parseUpstreamList(body, kind) }.getOrNull() ?: continue
                if (parsed.first.isNotEmpty()) return parsed
            }
        }
        return null
    }

    /** 解析一张上游榜单 JSON，只取内容是「影视条目」的字段。 */
    private fun parseUpstreamList(text: String, kind: String): Pair<List<UpItem>, String> {
        val root = json.parseToJsonElement(text.trimStart('\uFEFF')) as JsonObject
        val movies = root["movies"] as? JsonArray ?: JsonArray(emptyList())

        val ups = movies.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val name = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (id.isBlank() || name.isBlank()) return@mapIndexedNotNull null

            val parts = (obj["card_subtitle"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                .split("/").map { it.trim() }
            val yr = parts.getOrNull(0)?.take(4)?.toIntOrNull() ?: 0
            val areas = parts.getOrNull(1)?.split(" ")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val gen = parts.getOrNull(2)?.split(" ")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val dir = parts.getOrNull(3).orEmpty()

            val rate = obj["rating"].let { r ->
                ((r as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: 0f
            }
            val pic = (obj["pic"] as? JsonObject)
            val posterUrl = ((pic?.get("large") ?: pic?.get("normal")) as? JsonPrimitive)?.contentOrNull.orEmpty()

            var weekly = 0
            (obj["honor_infos"] as? JsonArray)?.forEach { h ->
                val hObj = h as? JsonObject ?: return@forEach
                val hTitle = (hObj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (hTitle.contains("口碑")) {
                    weekly = ((hObj["rank"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 99)
                }
            }

            UpItem(
                id = id,
                title = name,
                year = yr,
                areas = areas,
                genres = gen,
                director = dir,
                rating = rate,
                intro = (obj["comment"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                poster = posterUrl,
                weeklyRank = weekly,
                kind = kind,
            )
        }
        val releaseTime = (root["release_time"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return ups to releaseTime
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = conn.responseCode
            require(code in 200..299) { "HTTP $code" }
            val bytes = conn.inputStream.use { it.readBytes() }
            require(bytes.size < MAX_BYTES) { "清单过大" }
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(text: String): DoubanCatalogDoc {
        val root = json.parseToJsonElement(text.trimStart('\uFEFF')).let { it as JsonObject }
        val updated = (root["updated"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val source = (root["source"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val entries = mutableMapOf<String, DoubanEntry>()
        (root["items"] as? JsonArray)?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (id.isBlank() || title.isBlank()) return@forEach
            entries[id] = DoubanEntry(
                id = id,
                title = title,
                year = obj["year"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                genres = (obj["genres"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                area = (obj["area"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                rating = obj["rating"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f,
                director = (obj["director"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                intro = (obj["intro"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                poster = (obj["poster"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            )
        }
        val sections = (root["sections"] as? JsonArray)?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val ids = (obj["items"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return@mapNotNull null
            DoubanSectionInfo(
                id = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                title = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                itemIds = ids.filter { entries.containsKey(it) },
            )
        }.orEmpty()
        return DoubanCatalogDoc(updated = updated, source = source, sections = sections, entries = entries)
    }
}
