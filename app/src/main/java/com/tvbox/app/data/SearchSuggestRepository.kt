package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 搜索联想 + 热榜。
 *
 * 2026-12-20 照 FongMi/TV（GitHub 上最成熟的电视聚合影音开源项目）的做法搬过来：
 *  - 输入时的联想不再只查本地内置片名，而是直接打爱奇艺联想接口
 *    `https://suggest.video.iqiyi.com/?if=mobile&key=…`（FongMi 原样在用）。
 *    这个接口自带拼音、错字、别名的模糊能力：key=liangjing 也能返回「两京十五日」，
 *    比本地「片名包含」匹配靠谱得多。
 *  - 没输入时的「热门推荐」改为 360kan 排行榜 `https://api.web.360kan.com/v1/rank?cat=1`
 *    （FongMi 同一个地址，必须带 Referer），不再是首页片单随便取前 36 个。
 *
 * 两个接口都不需要 key，失败就静静降级回原有逻辑，不能把搜索页卡住。
 */
data class SearchSuggestItem(
    val name: String,
    val category: String = "",
    val year: String = "",
    val director: String = "",
    val actors: String = "",
    val posterUrl: String = "",
) {
    /** 副标题：电视剧 · 2026 · 成毅/林更新 这种，标签右侧可以展示。 */
    val subtitle: String
        get() = listOf(category, year, actors.ifBlank { director })
            .filter { it.isNotBlank() }
            .joinToString(" · ")
}

interface SearchSuggestRepository {
    /** 输入联想。中文原样送，纯字母按拼音送，服务端自己认。 */
    suspend fun suggest(query: String): List<SearchSuggestItem>

    /** 实时热榜（影视综合榜）。 */
    suspend fun hotRank(): List<SearchSuggestItem>
}

class DefaultSearchSuggestRepository(
    private val client: OkHttpClient = defaultSuggestClient,
) : SearchSuggestRepository {

    override suspend fun suggest(query: String): List<SearchSuggestItem> = withContext(Dispatchers.IO) {
        val key = query.trim()
        if (key.isEmpty()) return@withContext emptyList()
        val url = IQIYI_SUGGEST + URLEncoder.encode(key, "UTF-8")
        val body = client.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", SUGGEST_USER_AGENT)
                .build(),
        ).execute().use { response ->
            if (!response.isSuccessful) throw IOException("联想接口不可用（${response.code}）")
            response.body.string()
        }
        parseIqiyiSuggest(body)
    }

    override suspend fun hotRank(): List<SearchSuggestItem> = withContext(Dispatchers.IO) {
        val body = client.newCall(
            Request.Builder()
                .url(RANK_360_URL)
                .header("User-Agent", SUGGEST_USER_AGENT)
                // 360kan 不带 Referer 会返回空 data
                .header("Referer", RANK_360_REFERER)
                .build(),
        ).execute().use { response ->
            if (!response.isSuccessful) throw IOException("热榜接口不可用（${response.code}）")
            response.body.string()
        }
        parse360Rank(body)
    }

    private companion object {
        const val IQIYI_SUGGEST = "https://suggest.video.iqiyi.com/?if=mobile&key="
        const val RANK_360_URL = "https://api.web.360kan.com/v1/rank?cat=1"
        const val RANK_360_REFERER = "https://www.360kan.com/rank/general"
        const val SUGGEST_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/116.0 Mobile Safari/537.36"
    }
}

/** 解析爱奇艺联想：data[] 里每条都有 name，顺带带分类/年份/导演/主演/封面。 */
internal fun parseIqiyiSuggest(raw: String): List<SearchSuggestItem> = runCatching {
    val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
    buildList {
        for (index in 0 until data.length()) {
            val obj = data.optJSONObject(index) ?: continue
            val name = obj.optString("name").trim()
            if (name.isEmpty() || name.length > 30) continue
            add(
                SearchSuggestItem(
                    name = name,
                    category = obj.optString("cname").trim(),
                    year = obj.optInt("year").takeIf { it > 1900 }?.toString().orEmpty(),
                    director = obj.optJSONArray("director").joinNames(),
                    actors = obj.optJSONArray("main_actor").joinNames(limit = 2),
                    posterUrl = obj.optString("picture_url").trim(),
                ),
            )
        }
    }.distinctBy { it.name }.take(12)
}.getOrDefault(emptyList())

/** 解析 360kan 排行榜：data[].title。 */
internal fun parse360Rank(raw: String): List<SearchSuggestItem> = runCatching {
    val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
    buildList {
        for (index in 0 until data.length()) {
            val obj = data.optJSONObject(index) ?: continue
            val title = obj.optString("title").trim()
            if (title.isEmpty()) continue
            add(
                SearchSuggestItem(
                    name = title,
                    category = obj.optJSONArray("moviecat").joinNames(limit = 1),
                    actors = obj.optString("upinfo").trim(),
                ),
            )
        }
    }.distinctBy { it.name }.take(30)
}.getOrDefault(emptyList())

private fun JSONArray?.joinNames(limit: Int = 3): String {
    if (this == null) return ""
    return buildList {
        for (index in 0 until length()) {
            val value = optString(index).trim()
            if (value.isNotEmpty()) add(value)
        }
    }.take(limit).joinToString("/")
}

/**
 * 热榜本地缓存：360kan 不会天天大改，进搜索页先秒出上次的榜单，再后台换新的。
 * 只存片名和副标题，不存海报（电视内存小，也不给热榜图占带宽）。
 */
object SearchRankCache {
    private const val PREFS = "search_rank"
    private const val KEY_ITEMS = "items"
    private const val KEY_AT = "at"
    private const val TTL_MS = 6 * 60 * 60 * 1000L

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(nowMs: Long = System.currentTimeMillis()): List<SearchSuggestItem> {
        val p = prefs()
        val at = p.getLong(KEY_AT, 0L)
        if (at <= 0L || nowMs - at > TTL_MS) return emptyList()
        val raw = p.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val name = obj.optString("name").trim()
                    if (name.isEmpty()) continue
                    add(
                        SearchSuggestItem(
                            name = name,
                            category = obj.optString("category"),
                            year = obj.optString("year"),
                            actors = obj.optString("actors"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(items: List<SearchSuggestItem>, nowMs: Long = System.currentTimeMillis()) {
        val array = JSONArray()
        items.filter { it.name.isNotBlank() }.distinctBy { it.name }.take(30).forEach { item ->
            array.put(
                JSONObject().apply {
                    put("name", item.name)
                    put("category", item.category)
                    put("year", item.year)
                    put("actors", item.actors)
                },
            )
        }
        prefs().edit().putString(KEY_ITEMS, array.toString()).putLong(KEY_AT, nowMs).apply()
    }
}

private val defaultSuggestClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()
}
