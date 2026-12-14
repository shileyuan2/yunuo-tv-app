package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PlaySource
import org.json.JSONArray
import org.json.JSONObject

/**
 * 首页首屏快照。
 *
 * 冷启动时先用上一次成功抓到的首页列表直接铺满屏幕，网络刷新在后台进行，
 * 用户不再盯着「正在加载推荐」转圈。只缓存展示需要的字段，播放时仍按 id 重新拉详情。
 */
object HomeSnapshotStore {

    private const val PREF = "home_snapshot_v1"
    private const val KEY_ITEMS = "items"
    private const val KEY_LINE = "api_line_id"
    private const val KEY_TIME = "saved_at"
    private const val MAX_ITEMS = 30
    private const val MAX_TEXT = 200

    @Volatile
    private var memory: List<Movie>? = null

    /** Application.onCreate 里提前把快照读进内存，等首页要用的那一刻就是零 IO。 */
    fun warm() {
        if (memory == null) runCatching { load() }
    }

    private fun prefs(): android.content.SharedPreferences? =
        runCatching {
            TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        }.getOrNull()

    fun save(apiLineId: String, movies: List<Movie>) {
        val p = prefs() ?: return
        if (movies.isEmpty()) return
        runCatching {
            val arr = JSONArray()
            movies.take(MAX_ITEMS).forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("line", m.apiLineId)
                        put("lineName", m.apiLineName)
                        put("name", m.name)
                        put("typeId", m.typeId)
                        put("typeName", m.typeName)
                        put("pic", m.posterUrl)
                        put("remarks", m.remarks)
                        put("year", m.year)
                        put("area", m.area)
                        put("language", m.language)
                        put("actor", m.actor.take(MAX_TEXT))
                        put("director", m.director)
                        put("duration", m.duration)
                        put("desc", m.description.take(MAX_TEXT))
                    },
                )
            }
            p.edit()
                .putString(KEY_ITEMS, arr.toString())
                .putString(KEY_LINE, apiLineId)
                .putLong(KEY_TIME, System.currentTimeMillis())
                .apply()
            memory = movies.take(MAX_ITEMS)
        }
    }

    fun load(): List<Movie> {
        memory?.let { return it }
        val p = prefs() ?: return emptyList()
        val raw = p.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name")
                    if (name.isBlank()) continue
                    add(
                        Movie(
                            id = o.optInt("id"),
                            apiLineId = o.optString("line"),
                            apiLineName = o.optString("lineName"),
                            name = name,
                            typeId = o.optInt("typeId"),
                            typeName = o.optString("typeName"),
                            posterUrl = o.optString("pic"),
                            remarks = o.optString("remarks"),
                            year = o.optString("year"),
                            area = o.optString("area"),
                            language = o.optString("language"),
                            actor = o.optString("actor"),
                            director = o.optString("director"),
                            duration = o.optString("duration"),
                            description = o.optString("desc"),
                            playSources = emptyList<PlaySource>(),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList()).also { memory = it }
    }

    /** 快照里的源 id，用来判断缓存是否和当前选择的源一致。 */
    fun savedApiLineId(): String? = runCatching { prefs()?.getString(KEY_LINE, null) }.getOrNull()

    fun savedAt(): Long = runCatching { prefs()?.getLong(KEY_TIME, 0L) ?: 0L }.getOrDefault(0L)

    fun clear() {
        runCatching { prefs()?.edit()?.clear()?.apply() }
    }
}
