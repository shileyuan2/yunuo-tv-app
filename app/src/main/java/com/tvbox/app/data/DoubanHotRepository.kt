package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.domain.DoubanHotItem
import com.tvbox.app.domain.PagedDoubanHotMovies
import com.tvbox.app.domain.isBlockedContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

interface DoubanHotRepository {
    suspend fun getRecentHot(
        page: Int,
        forceRefresh: Boolean = false,
        category: DoubanHotCategory = DoubanHotCategory.Tv,
    ): PagedDoubanHotMovies

    /**
     * 豆瓣「选电影/选剧集」榜单：支持地区标签与翻页，每页 20，能一直往后拉。
     * type = movie / tv；tag = 热门/华语/欧美/韩国/日本/综艺。
     */
    suspend fun getRank(type: String, tag: String, page: Int): List<DoubanHotItem>

    /** 带类型/年份筛选的选片：tags 形如「电影,喜剧,2024」。分页到 20 条一页。 */
    suspend fun getFiltered(tags: String, page: Int, sort: String = "U"): List<DoubanHotItem>
}

enum class DoubanHotCategory(
    val category: String,
    val type: String,
    val label: String,
) {
    Movie(category = "movie", type = "movie", label = "电影"),
    Tv(category = "tv", type = "tv", label = "电视剧"),
    Variety(category = "variety", type = "variety", label = "综艺"),
}

class DefaultDoubanHotRepository(
    private val cache: DoubanHotCache = InMemoryDoubanHotCache(),
    private val client: OkHttpClient = defaultDoubanClient,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : DoubanHotRepository {
    override suspend fun getRank(type: String, tag: String, page: Int): List<DoubanHotItem> =
        withContext(Dispatchers.IO) {
            val pageStart = (page.coerceAtLeast(1) - 1) * 20
            val url = "https://movie.douban.com/j/search_subjects".toHttpUrl().newBuilder()
                .addQueryParameter("type", type)
                .addQueryParameter("tag", tag)
                .addQueryParameter("sort", "recommend")
                .addQueryParameter("page_limit", "20")
                .addQueryParameter("page_start", pageStart.toString())
                .build()
            val body = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", DOUBAN_RANK_USER_AGENT)
                    .header("Referer", "https://movie.douban.com/")
                    .build(),
            ).execute().use { response ->
                if (!response.isSuccessful) throw IOException("豆瓣榜单暂时不可用（${response.code}）")
                response.body.string()
            }
            parseDoubanRank(body)
        }

    override suspend fun getFiltered(tags: String, page: Int, sort: String): List<DoubanHotItem> =
        withContext(Dispatchers.IO) {
            val start = (page.coerceAtLeast(1) - 1) * 20
            val url = "https://movie.douban.com/j/new_search_subjects".toHttpUrl().newBuilder()
                .addQueryParameter("sort", sort)
                .addQueryParameter("range", "0,10")
                .addQueryParameter("tags", tags)
                .addQueryParameter("start", start.toString())
                .build()
            val body = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("User-Agent", DOUBAN_RANK_USER_AGENT)
                    .header("Referer", "https://movie.douban.com/explore")
                    .build(),
            ).execute().use { response ->
                if (!response.isSuccessful) throw IOException("豆瓣筛选暂时不可用（${response.code}）")
                response.body.string()
            }
            parseDoubanSearchSubjects(body)
        }

    override suspend fun getRecentHot(
        page: Int,
        forceRefresh: Boolean,
        category: DoubanHotCategory,
    ): PagedDoubanHotMovies = withContext(Dispatchers.IO) {
        val request = DoubanHotRequest(page = page, category = category)
        val cacheKey = request.cacheKey
        val now = nowMs()
        if (!forceRefresh) {
            cache.get(cacheKey, now)?.let { cached ->
                if (cached.isFailure) throw IOException(cached.payload)
                return@withContext parseDoubanHotPage(cached.payload, request)
            }
        }

        runCatching {
            val rawResponse = client.newCall(request.toOkHttpRequest()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("豆瓣热播暂时不可用（${response.code}）")
                }
                response.body.string()
            }
            cache.put(
                key = cacheKey,
                record = DoubanHotCacheRecord(
                    payload = rawResponse,
                    expiresAtEpochMs = now + successCacheTtlMs(cacheKey),
                ),
            )
            parseDoubanHotPage(rawResponse, request)
        }.getOrElse { error ->
            val message = error.message?.takeIf { it.isNotBlank() } ?: "豆瓣热播暂时不可用，请稍后重试"
            cache.put(
                key = cacheKey,
                record = DoubanHotCacheRecord(
                    payload = message,
                    expiresAtEpochMs = now + FAILURE_CACHE_TTL_MS,
                    isFailure = true,
                ),
            )
            throw IOException(message, error)
        }
    }
}

interface DoubanHotCache {
    fun get(key: String, nowMs: Long): DoubanHotCacheRecord?
    fun put(key: String, record: DoubanHotCacheRecord)
}

@Serializable
data class DoubanHotCacheRecord(
    val payload: String,
    val expiresAtEpochMs: Long,
    val isFailure: Boolean = false,
)

class SharedDoubanHotCache(context: Context) : DoubanHotCache {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    override fun get(key: String, nowMs: Long): DoubanHotCacheRecord? {
        val raw = preferences.getString(key, null).orEmpty()
        val record = runCatching { json.decodeFromString<DoubanHotCacheRecord>(raw) }.getOrNull() ?: return null
        if (record.expiresAtEpochMs > nowMs) return record
        preferences.edit().remove(key).apply()
        return null
    }

    override fun put(key: String, record: DoubanHotCacheRecord) {
        preferences.edit().putString(key, json.encodeToString(record)).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "douban_hot_cache"
    }
}

class InMemoryDoubanHotCache : DoubanHotCache {
    private val entries = mutableMapOf<String, DoubanHotCacheRecord>()

    override fun get(key: String, nowMs: Long): DoubanHotCacheRecord? {
        val record = entries[key] ?: return null
        return record.takeIf { it.expiresAtEpochMs > nowMs } ?: run {
            entries.remove(key)
            null
        }
    }

    override fun put(key: String, record: DoubanHotCacheRecord) {
        entries[key] = record
    }
}

internal data class DoubanHotRequest(
    val page: Int,
    val category: DoubanHotCategory = DoubanHotCategory.Tv,
    val limit: Int = DOUBAN_PAGE_SIZE,
) {
    val normalizedPage: Int = page.coerceAtLeast(1)
    val start: Int = (normalizedPage - 1) * limit
    val cacheKey: String = "douban-hot:${category.category}:${category.type}:start:$start:limit:$limit"

    /** 综艺没有 recent_hot 接口，只能走豆瓣的综艺片单。 */
    // recent_hot 现在不带 cookie 一律返回空 items（豆瓣改了策略），改走公开片单接口，
    // 实测 movie_real_time_hotest / tv_real_time_hotest / tv_variety_show 三个都稳定出数。
    private val endpoint: String = when (category) {
        DoubanHotCategory.Movie -> "https://m.douban.com/rexxar/api/v2/subject_collection/movie_real_time_hotest/items"
        DoubanHotCategory.Tv -> "https://m.douban.com/rexxar/api/v2/subject_collection/tv_real_time_hotest/items"
        DoubanHotCategory.Variety -> "https://m.douban.com/rexxar/api/v2/subject_collection/tv_variety_show/items"
    }

    fun toOkHttpRequest(): Request {
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("start", start.toString())
            .addQueryParameter("limit", limit.toString())
            .apply {
                if (category != DoubanHotCategory.Variety) {
                    addQueryParameter("category", category.category)
                    addQueryParameter("type", category.type)
                }
            }
            .build()
        return Request.Builder()
            .url(url)
            .header("User-Agent", DOUBAN_USER_AGENT)
            .header("Referer", DOUBAN_REFERER)
            .header("Origin", DOUBAN_ORIGIN)
            .header("Accept", "application/json, text/plain, */*")
            .build()
    }
}

internal fun parseDoubanRank(raw: String): List<DoubanHotItem> {
    val root = runCatching {
        doubanJson.parseToJsonElement(raw).jsonObject
    }.getOrNull() ?: return emptyList()
    val subjects = root["subjects"]?.jsonArray ?: return emptyList()
    return subjects.mapNotNull { element ->
        val o = element.jsonObject
        val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return@mapNotNull null
        val cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val rate = o["rate"]?.jsonPrimitive?.contentOrNull.orEmpty().toDoubleOrNull() ?: 0.0
        val id = o["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val subtitle = o["episodes_info"]?.jsonPrimitive?.contentOrNull.orEmpty()
        DoubanHotItem(
            doubanId = id,
            title = title,
            posterUrl = cover,
            score = rate,
            ratingCount = 0,
            subtitle = subtitle,
        )
    }.filterNot { isBlockedContent(it.title, it.subtitle) }
}

internal fun parseDoubanSearchSubjects(raw: String): List<DoubanHotItem> {
    val root = runCatching { doubanJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
    val data = root["data"]?.jsonArray ?: return emptyList()
    return data.mapNotNull { element ->
        val o = element.jsonObject
        val title = o["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return@mapNotNull null
        val cover = o["cover"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val rate = o["rate"]?.jsonPrimitive?.contentOrNull.orEmpty().toDoubleOrNull() ?: 0.0
        val url = o["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val id = url.substringAfter("/subject/", "").trim('/')
        DoubanHotItem(
            doubanId = id,
            title = title,
            posterUrl = cover,
            score = rate,
            ratingCount = 0,
            subtitle = "",
        )
    }.filterNot { isBlockedContent(it.title, it.subtitle) }
}

internal const val DOUBAN_RANK_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

internal fun parseDoubanHotPage(rawResponse: String, request: DoubanHotRequest): PagedDoubanHotMovies {
    val response = doubanJson.decodeFromString<DoubanHotResponse>(rawResponse)
    val total = response.total.coerceAtLeast(0)
    val pageCount = maxOf(1, ceil(total / request.limit.toDouble()).toInt())
    // recent_hot 返回 items，subject_collection 返回 subject_collection_items，两套都收
    val raw = if (response.items.isNotEmpty()) response.items else response.collectionItems
    return PagedDoubanHotMovies(
        page = request.normalizedPage,
        pageCount = pageCount,
        total = total,
        items = raw.mapNotNull { item -> item.toDomainOrNull() },
    )
}

@Serializable
private data class DoubanHotResponse(
    val total: Int = 0,
    val items: List<DoubanHotItemDto> = emptyList(),
    @SerialName("subject_collection_items") val collectionItems: List<DoubanHotItemDto> = emptyList(),
)

@Serializable
private data class DoubanHotItemDto(
    val id: String = "",
    val title: String = "",
    val pic: DoubanPictureDto? = null,
    val rating: DoubanRatingDto? = null,
    @SerialName("card_subtitle") val cardSubtitle: String = "",
) {
    fun toDomainOrNull(): DoubanHotItem? {
        val normalizedTitle = title.trim()
        if (normalizedTitle.isBlank() || isBlockedContent(normalizedTitle, cardSubtitle)) return null
        return DoubanHotItem(
            doubanId = id.trim(),
            title = normalizedTitle,
            posterUrl = pic?.let { image ->
                image.large.ifBlank { image.normal }
            }.orEmpty().trim(),
            score = rating?.value?.takeIf { it > 0.0 } ?: 0.0,
            ratingCount = rating?.count?.coerceAtLeast(0) ?: 0,
            subtitle = cardSubtitle.trim(),
        )
    }
}

@Serializable
private data class DoubanPictureDto(
    val large: String = "",
    val normal: String = "",
)

@Serializable
private data class DoubanRatingDto(
    val count: Int = 0,
    val value: Double = 0.0,
)

private fun successCacheTtlMs(cacheKey: String): Long {
    val offsetMinutes = 10L + ((cacheKey.hashCode().toLong() and Int.MAX_VALUE.toLong()) % 11L)
    return SUCCESS_CACHE_TTL_MS + offsetMinutes * MINUTE_MS
}

internal const val DOUBAN_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 9; TVBox) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
internal const val DOUBAN_REFERER = "https://movie.douban.com/tv/"
private const val DOUBAN_ORIGIN = "https://movie.douban.com"
private const val DOUBAN_ENDPOINT = "https://m.douban.com/rexxar/api/v2/subject/recent_hot/tv"
private const val DOUBAN_PAGE_SIZE = 20
private const val MINUTE_MS = 60_000L
private const val SUCCESS_CACHE_TTL_MS = 20L * 60L * MINUTE_MS
private const val FAILURE_CACHE_TTL_MS = 6L * MINUTE_MS

private val doubanJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

private val defaultDoubanClient = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(6, TimeUnit.SECONDS)
    .writeTimeout(10, TimeUnit.SECONDS)
    .build()
