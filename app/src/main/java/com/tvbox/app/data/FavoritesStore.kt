package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray
import org.json.JSONObject

/** 追剧清单的一条：只存定位和展示需要的字段，片子本身还是每次去源里现拉。 */
data class FavoriteItem(
    val movieId: Int,
    val apiLineId: String,
    val name: String,
    val posterUrl: String,
    /** 源里给的更新说明，例如「更新至20集」 */
    val remarks: String,
    /** 上次看到的剧集总数，源里集数变多就说明更新了 */
    val episodeCount: Int,
    val updatedAt: Long,
)

/** 追剧清单（我在追的剧）。关掉应用再进也要还在。 */
object FavoritesStore {
    private const val PREFS = "favorites"
    private const val KEY = "items"
    private const val MAX = 60

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): List<FavoriteItem> {
        val raw = prefs().getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val o = array.optJSONObject(index) ?: continue
                    val name = o.optString("name").trim()
                    if (name.isEmpty()) continue
                    add(
                        FavoriteItem(
                            movieId = o.optInt("movieId"),
                            apiLineId = o.optString("apiLineId"),
                            name = name,
                            posterUrl = o.optString("posterUrl"),
                            remarks = o.optString("remarks"),
                            episodeCount = o.optInt("episodeCount"),
                            updatedAt = o.optLong("updatedAt"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(items: List<FavoriteItem>) {
        val array = JSONArray()
        items.take(MAX).forEach { item ->
            array.put(
                JSONObject().apply {
                    put("movieId", item.movieId)
                    put("apiLineId", item.apiLineId)
                    put("name", item.name)
                    put("posterUrl", item.posterUrl)
                    put("remarks", item.remarks)
                    put("episodeCount", item.episodeCount)
                    put("updatedAt", item.updatedAt)
                }
            )
        }
        prefs().edit().putString(KEY, array.toString()).apply()
    }

    fun isFavorite(current: List<FavoriteItem>, movieId: Int, apiLineId: String): Boolean =
        current.any { it.movieId == movieId && it.apiLineId == apiLineId }

    /** 加入追剧：同一部片同一源只留一条，最新追的排最前面。 */
    fun add(current: List<FavoriteItem>, item: FavoriteItem): List<FavoriteItem> {
        val next = current
            .filterNot { it.movieId == item.movieId && it.apiLineId == item.apiLineId }
            .let { listOf(item) + it }
            .take(MAX)
        save(next)
        return next
    }

    fun remove(current: List<FavoriteItem>, movieId: Int, apiLineId: String): List<FavoriteItem> {
        val next = current.filterNot { it.movieId == movieId && it.apiLineId == apiLineId }
        save(next)
        return next
    }

    /**
     * 片源那边集数变多时把记录刷上去，首页就能显示「更新至第 N 集」。
     * 不改就原样返回，避免无意义的写盘。
     */
    fun updateEpisodeCount(
        current: List<FavoriteItem>,
        movieId: Int,
        apiLineId: String,
        episodeCount: Int,
        remarks: String,
    ): List<FavoriteItem> {
        if (episodeCount <= 0) return current
        val index = current.indexOfFirst { it.movieId == movieId && it.apiLineId == apiLineId }
        if (index < 0) return current
        val old = current[index]
        val newRemarks = remarks.ifBlank { old.remarks }
        if (episodeCount <= old.episodeCount && newRemarks == old.remarks) return current
        val updated = old.copy(
            episodeCount = maxOf(old.episodeCount, episodeCount),
            remarks = newRemarks,
        )
        val next = current.toMutableList().also { it[index] = updated }
        save(next)
        return next
    }
}
