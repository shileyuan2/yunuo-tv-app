package com.tvbox.app.conflux

import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PagedMovies
import com.tvbox.app.domain.PlayEpisode
import com.tvbox.app.domain.PlaySource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * 把 Conflux 扩展当成一路数据源接进 HGTV：
 * list → 首页和分类，search → 搜索，detail → 详情，playback → 播放地址（按集现取）。
 */
class ConfluxSource(
    private val store: ConfluxStore,
    private val engine: ConfluxEngine,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val refs = ConcurrentHashMap<Int, JsonObject>()
    private val resolvedUrl = ConcurrentHashMap<String, String>()
    private val tabRawIds = ConcurrentHashMap<Int, String>()

    fun handles(apiLineId: String): Boolean = apiLineId.startsWith(LINE_PREFIX)

    fun packages(): List<ConfluxPackage> = store.packages()

    fun fetchText(url: String): String = store.fetchText(url)

    suspend fun installJson(raw: String, onProgress: (String) -> Unit = {}): Pair<Int, String?> =
        store.installFromSubscriptionJson(raw, engine, onProgress)

    suspend fun installUrl(url: String, onProgress: (String) -> Unit = {}): Pair<Int, String?> =
        store.installFromUrl(url, engine, onProgress)

    fun subscriptionUrls(): List<String> = store.subscriptionUrls()

    /** 一键刷新：按订阅地址重新拉 JSON，上游升了版本这边就能跟上。 */
    suspend fun refreshAll(onProgress: (String) -> Unit = {}): Pair<Int, String?> {
        val result = store.refreshAll(engine, onProgress)
        if (result.first > 0) {
            categoryCache.clear()
            listRefCache.clear()
            resolvedUrl.clear()
            pageTokens.clear()
        }
        return result
    }

    fun setPackageEnabled(packageId: String, enabled: Boolean) = store.setEnabled(packageId, enabled)

    fun removePackage(packageId: String) = store.remove(packageId)

    fun apiLines(): List<ApiLine> = store.packages()
        .filter { it.enabled && (it.canList || it.canSearch) }
        .map { pkg -> ApiLine(confluxLineId(pkg.id), pkg.title, listOf("conflux://${pkg.id}")) }

    fun packageFor(apiLineId: String): ConfluxPackage? =
        store.packages().firstOrNull { confluxLineId(it.id) == apiLineId }

    private val categoryCache = ConcurrentHashMap<String, Pair<Long, List<Category>>>()
    private val listRefCache = ConcurrentHashMap<String, Pair<String, String>>()

    /** 每个列表上下文已拿到的分页游标：key -> (页码 -> 该页要传的 page 参数)。 */
    private val pageTokens = ConcurrentHashMap<String, MutableMap<Int, JsonElement>>()

    private fun pageKey(apiLineId: String, tab: String?, keyword: String): String =
        "$apiLineId|${tab.orEmpty()}|$keyword"

    /**
     * 脚本返回的 next 就是下一页的 page 参数，必须原样传回去（抖音直播这类是带 seen 的游标）。
     * 只有黄果这种把 next 简化成 {page:2} 的包，才补一个 type:"page"，否则它读不出页码。
     */
    private fun normalizePageToken(next: JsonElement): JsonElement {
        val obj = next.jsonObjectOrNull() ?: return next
        if (obj.containsKey("type")) return next
        val pageValue = (obj["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return next
        return buildJsonObject {
            obj.forEach { (k, v) -> put(k, v) }
            put("type", "page")
        }
    }

    private fun tokenFor(key: String, page: Int): JsonElement? = pageTokens[key]?.get(page)

    private fun storeNextToken(key: String, page: Int, next: JsonElement?) {
        val map = pageTokens.getOrPut(key) { ConcurrentHashMap() }
        if (next != null && next !is kotlinx.serialization.json.JsonNull && next.toString() != "null") {
            map[page + 1] = normalizePageToken(next)
        } else {
            map.keys.filter { it > page }.forEach { map.remove(it) }
        }
    }

    /**
     * 列表/分类必须用包自己声明的 ref，写死别的值脚本会直接 return {items:[]}。
     * 老版本装上的包没有这个字段，就现场解析一次补上。
     */
    /** 榜单/搜索/分类这类入口只出固定一页，不能当首页主列表。 */
    private fun isMainEntryId(id: String?): Boolean {
        val lower = id?.lowercase().orEmpty()
        if (lower.isEmpty()) return false
        return listOf("rank", "hot", "top", "search", "榜单").none { lower.contains(it) }
    }

    private suspend fun listRefFor(pkg: ConfluxPackage, script: String): Pair<String, String> {
        // 1.0.45 及更早装上的包把「榜单」ref 存进了清单，这里必须重新算，否则一直只有 20 条。
        pkg.listRefId?.takeIf { isMainEntryId(it) }?.let { return pkg.listRefSource to it }
        listRefCache[pkg.id]?.takeIf { isMainEntryId(it.second) }?.let { return it }
        val widgets = engine.describe(script)
            ?.get("extensions")?.jsonArrayOrNull()
            ?.mapNotNull { it.jsonObjectOrNull() }
            ?.filter { it.str("type") == "widget" }
            .orEmpty()
        fun refOf(obj: JsonObject?): JsonObject? = obj?.get("ref")?.jsonObjectOrNull()
        // 榜单/搜索这类入口只出一页，不能当首页；优先挑 browse/newest/all 这种能翻页的主入口。
        fun scoreOf(widget: JsonObject): Int {
            val id = refOf(widget)?.str("id")?.lowercase().orEmpty()
            if (id.isEmpty()) return Int.MIN_VALUE
            var score = 0
            if (widget.str("headerIntent") == "list") score += 3
            when {
                id.contains("search") -> score -= 20
                id.contains("rank") || id.contains("hot") || id.contains("top") || id.contains("榜单") -> score -= 10
                id.contains("cat:") || id.contains("category") -> score -= 5
                id.contains("featured") || id.contains("topic") || id.contains("library") -> score -= 3
            }
            if (listOf("browse", "newest", "latest", "all", "list").any { id.contains(it) }) score += 5
            return score
        }
        val chosen = widgets.maxByOrNull { scoreOf(it) }
        val ref = refOf(chosen)
        if (ref == null) {
            pkg.listRefId?.let { return pkg.listRefSource to it }
        }
        val pair = (ref?.str("source") ?: "custom") to (ref?.str("id") ?: "hgtv-home")
        ConfluxLog.add("选入口 ${pkg.title}: 存的=${pkg.listRefId ?: "-"} 现算=${pair.second}")
        listRefCache[pkg.id] = pair
        return pair
    }

    private suspend fun homeRef(pkg: ConfluxPackage, script: String): JsonObject {
        val (source, id) = listRefFor(pkg, script)
        return buildJsonObject {
            put("source", source)
            put("id", id)
        }
    }

    suspend fun categories(apiLineId: String): List<Category> {
        val cached = categoryCache[apiLineId]
        if (cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000L) return cached.second
        val loaded = loadCategories(apiLineId)
        if (loaded.isNotEmpty()) categoryCache[apiLineId] = System.currentTimeMillis() to loaded
        return loaded
    }

    private suspend fun loadCategories(apiLineId: String): List<Category> {
        val pkg = packageFor(apiLineId) ?: return emptyList()
        val listExt = pkg.extensions.firstOrNull { it.type == "list" } ?: return emptyList()
        val script = store.readScript(pkg) ?: return emptyList()
        val ref = homeRef(pkg, script)
        val result = engine.invoke(
            packageId = pkg.id,
            script = script,
            extensionIndex = listExt.index,
            method = "tabs",
            input = buildJsonObject {
                put("ref", ref)
                put("params", JsonObject(emptyMap()))
            },
        )?.jsonObjectOrNull() ?: return emptyList()
        val tabs = result["tabs"]?.jsonArrayOrNull() ?: return emptyList()
        return tabs.mapNotNull { element ->
            val obj = element.jsonObjectOrNull() ?: return@mapNotNull null
            val title = obj.str("title") ?: return@mapNotNull null
            val rawId = obj.str("id") ?: title
            val categoryId = stableId("$apiLineId|tab|$rawId")
            tabRawIds[categoryId] = rawId
            Category(id = categoryId, parentId = 0, name = title)
        }
    }

    suspend fun movies(
        apiLineId: String,
        page: Int,
        typeId: Int?,
        keyword: String?,
    ): PagedMovies {
        val line = ApiLine(apiLineId, packageFor(apiLineId)?.title.orEmpty(), emptyList())
        val pkg = packageFor(apiLineId) ?: throw IllegalStateException("扩展已删除")
        val script = store.readScript(pkg) ?: throw IllegalStateException("扩展脚本丢失，请重新安装")
        val categories = runCatching { categories(apiLineId) }.getOrDefault(emptyList())
        val requestedPage = page.coerceAtLeast(1)
        val normalizedKeyword = keyword?.trim().orEmpty()

        val tabForPage = typeId?.let { tabRawIds[it] ?: categories.firstOrNull { c -> c.id == it }?.name }
        val key = pageKey(apiLineId, tabForPage, normalizedKeyword.lowercase())
        val pageElement: JsonElement? = if (requestedPage == 1) null else tokenFor(key, requestedPage)
        if (requestedPage == 1) pageTokens[key]?.clear()
        if (requestedPage > 1 && pageElement == null) {
            // 上一页没给 next，说明到底了，不要拿伪造页码去请求。
            return PagedMovies(
                page = requestedPage,
                pageCount = requestedPage,
                total = 0,
                apiLine = line,
                categories = categories,
                movies = emptyList(),
            )
        }

        if (normalizedKeyword.isNotEmpty()) {
            val searchExt = pkg.extensions.firstOrNull { it.type == "search" }
                ?: throw IllegalStateException("这个扩展不支持搜索")
            val input = buildJsonObject {
                put("query", normalizedKeyword)
                put("params", JsonObject(emptyMap()))
                pageElement?.let { put("page", it) }
            }
            val value = engine.invoke(pkg.id, script, searchExt.index, "search", input)
            storeNextToken(key, requestedPage, value?.jsonObjectOrNull()?.get("next"))
            return toPagedMovies(line, pkg, value, requestedPage, categories, tokenFor(key, requestedPage + 1) != null)
        }

        val listExt = pkg.extensions.firstOrNull { it.type == "list" }
            ?: throw IllegalStateException("这个扩展没有列表能力")
        val tabId = tabForPage
        val input = buildJsonObject {
            put("ref", homeRef(pkg, script))
            put("params", JsonObject(emptyMap()))
            tabId?.let { put("tab", it) }
            pageElement?.let { put("page", it) }
        }
        ConfluxLog.add("列表 ${pkg.title} ref=${homeRef(pkg, script).str("id")} tab=${tabId ?: "-"} page=$requestedPage token=${pageElement?.toString() ?: "-"}")
        val value = try {
            engine.invoke(pkg.id, script, listExt.index, "load", input)
        } catch (error: Exception) {
            ConfluxLog.add("失败 ${pkg.title} p$requestedPage ${error.message}")
            throw error
        }
        storeNextToken(key, requestedPage, value?.jsonObjectOrNull()?.get("next"))
        ConfluxLog.add("结果 ${pkg.title} p$requestedPage ${value?.jsonObjectOrNull()?.get("items")?.jsonArrayOrNull()?.size ?: 0} 条 next=${value?.jsonObjectOrNull()?.get("next")?.toString() ?: "无"}")
        return toPagedMovies(line, pkg, value, requestedPage, categories, tokenFor(key, requestedPage + 1) != null)
    }

    suspend fun detail(apiLineId: String, movieId: Int): Movie? {
        val pkg = packageFor(apiLineId) ?: return null
        val script = store.readScript(pkg) ?: return null
        val ext = pkg.extensions.firstOrNull { it.type == "detail" } ?: return null
        val ref = refs[movieId] ?: return null
        val value = engine.invoke(
            packageId = pkg.id,
            script = script,
            extensionIndex = ext.index,
            method = "load",
            input = buildJsonObject { put("ref", ref) },
        )?.jsonObjectOrNull() ?: return null
        return value.toMovie(pkg, apiLineId, ref, movieId)
    }

    /** 取某一集的播放地址；detail 里没有直链时再问 playback。 */
    suspend fun resolveEpisode(apiLineId: String, movie: Movie, episodeIndex: Int): String? {
        val pkg = packageFor(apiLineId) ?: return null
        val script = store.readScript(pkg) ?: return null
        val episode = movie.playSources.firstOrNull()?.episodes?.getOrNull(episodeIndex)
        if (episode != null && episode.url.isNotBlank()) return episode.url
        val key = "${movie.id}#$episodeIndex"
        resolvedUrl[key]?.let { return it }
        val ext = pkg.extensions.firstOrNull { it.type == "playback" } ?: return null
        val ref = refs[movie.id] ?: return null
        val input = buildJsonObject {
            put("ref", ref)
            put("episode", episodeIndex + 1)
            put("season", 1)
        }
        val value = engine.invoke(pkg.id, script, ext.index, "sources", input)?.jsonArrayOrNull() ?: return null
        val url = value.asSequence()
            .mapNotNull { it.jsonObjectOrNull() }
            .mapNotNull { it.str("url")?.takeIf { text -> text.startsWith("http") } }
            .firstOrNull()
        if (!url.isNullOrBlank()) resolvedUrl[key] = url
        return url
    }

    private fun toPagedMovies(
        line: ApiLine,
        pkg: ConfluxPackage,
        value: JsonElement?,
        page: Int,
        categories: List<Category>,
        hasNext: Boolean,
    ): PagedMovies {
        val obj = value?.jsonObjectOrNull()
        val items = obj?.get("items")?.jsonArrayOrNull().orEmpty()
        val movies = items.mapNotNull { element ->
            val item = element.jsonObjectOrNull() ?: return@mapNotNull null
            item.toMovie(pkg, line.id, item["ref"]?.jsonObjectOrNull(), null)
        }
        val pageCount = if (hasNext) page + 1 else page
        return PagedMovies(
            page = page,
            pageCount = pageCount.coerceAtLeast(1),
            total = if (hasNext) 0 else movies.size * page,
            apiLine = line,
            categories = categories,
            movies = movies,
        )
    }

    private fun JsonObject.toMovie(
        pkg: ConfluxPackage,
        apiLineId: String,
        ref: JsonObject?,
        forcedId: Int?,
    ): Movie {
        val actualRef = ref ?: this["ref"]?.jsonObjectOrNull()
        val id = forcedId ?: stableId("$apiLineId|${actualRef?.toString().orEmpty()}|${str("title").orEmpty()}")
        if (actualRef != null) refs[id] = actualRef
        val images = this["images"]?.jsonObjectOrNull()
        val poster = images?.str("poster") ?: str("poster") ?: images?.str("cover")
            ?: images?.str("backdrop") ?: str("cover") ?: ""
        val episodes = this["episodes"]?.jsonArrayOrNull().orEmpty().mapIndexed { index, element ->
            val ep = element.jsonObjectOrNull() ?: JsonObject(emptyMap())
            val title = ep.str("title")
                ?: "第${ep["episode"]?.jsonPrimitive?.content ?: (index + 1)}集"
            val url = ep.str("video_url") ?: ep.str("url") ?: ep.str("play_url") ?: ""
            PlayEpisode(title = title, url = url)
        }
        val playSources = listOf(
            PlaySource(
                name = pkg.title,
                episodes = episodes.ifEmpty { listOf(PlayEpisode(title = "正片", url = "")) },
                lineId = confluxLineId(pkg.id),
                lineName = pkg.title,
                sourceName = pkg.title,
                movieId = id,
            ),
        )
        return Movie(
            id = id,
            apiLineId = apiLineId,
            apiLineName = pkg.title,
            name = str("title").orEmpty().ifBlank { "未命名" },
            typeId = 0,
            typeName = pkg.title,
            posterUrl = poster,
            remarks = str("subtitle").orEmpty(),
            year = str("releaseDate").orEmpty().take(4),
            area = "",
            language = "",
            actor = "",
            director = "",
            duration = "",
            description = str("overview") ?: str("description") ?: "",
            playSources = playSources,
        )
    }

    private fun JsonElement.jsonObjectOrNull(): JsonObject? = runCatching { jsonObject }.getOrNull()
    private fun JsonElement.jsonArrayOrNull(): JsonArray? = runCatching { jsonArray }.getOrNull()
    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

    private companion object {
        const val LINE_PREFIX = "conflux:"

        fun stableId(text: String): Int = text.hashCode() and 0x7fffffff
    }
}
