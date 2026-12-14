package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import com.tvbox.app.domain.Movie
import org.json.JSONArray
import org.json.JSONObject

/**
 * 搜索页右栏「热门推荐」的榜单。
 *
 * 不依赖首页片单（首页现在已经没有推荐行了），
 * 进搜索页时从当前源拉一次最新片单，落盘缓存；
 * 下次冷启动先秒出上一次的榜单，再后台换成新的。
 */
object SearchHotStore {
    private const val PREFS = "search_hot"
    private const val KEY = "items"
    private const val MAX = 60

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): List<Movie> {
        val raw = prefs().getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val name = obj.optString("name")
                    if (name.isBlank()) continue
                    add(
                        Movie(
                            id = obj.optInt("id"),
                            apiLineId = obj.optString("apiLineId"),
                            apiLineName = obj.optString("apiLineName"),
                            name = name,
                            typeId = obj.optInt("typeId"),
                            typeName = obj.optString("typeName"),
                            posterUrl = obj.optString("posterUrl"),
                            remarks = obj.optString("remarks"),
                            year = obj.optString("year"),
                            area = "",
                            language = "",
                            actor = "",
                            director = "",
                            duration = "",
                            description = "",
                            playSources = emptyList(),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(items: List<Movie>) {
        val array = JSONArray()
        items.filter { it.name.isNotBlank() }
            .distinctBy { "${it.apiLineId}-${it.name}" }
            .take(MAX)
            .forEach { movie ->
                array.put(
                    JSONObject().apply {
                        put("id", movie.id)
                        put("apiLineId", movie.apiLineId)
                        put("apiLineName", movie.apiLineName)
                        put("name", movie.name)
                        put("typeId", movie.typeId)
                        put("typeName", movie.typeName)
                        put("posterUrl", movie.posterUrl)
                        put("remarks", movie.remarks)
                        put("year", movie.year)
                    },
                )
            }
        prefs().edit().putString(KEY, array.toString()).apply()
    }
}
