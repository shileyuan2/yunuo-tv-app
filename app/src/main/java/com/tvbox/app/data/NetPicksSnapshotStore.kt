package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PlaySource
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「全网推荐」首屏快照。
 *
 * 这个页面以前每次进来都要现拉分类 + 第一页，转好几秒圈才出海报墙。
 * 现在：开机后 ViewModel 就在后台静默预取一次，结果落盘 + 进内存；
 * 用户点进来时直接用快照铺满一屏，网络刷新在后面悄悄做，顶多几分钟后换一版新的。
 *
 * 只缓存展示需要的字段；播放时仍按 id 重新拉详情，避免拿到过期的线路。
 * 快照带 lineId，换源后旧源的片子绝不会被铺回来。
 */
object NetPicksSnapshotStore {

    private const val PREF = "netpicks_snapshot_v1"
    private const val KEY_ITEMS = "items"
    private const val KEY_CATS = "cats"
    private const val KEY_LINE = "api_line_id"
    private const val KEY_TIME = "saved_at"
    private const val KEY_PAGE = "saved_page"
    private const val MAX_ITEMS = 400
    private const val MAX_TEXT = 200

    @Volatile
    private var memItems: List<Movie>? = null

    @Volatile
    private var memCats: List<Category>? = null

    /** Application.onCreate 里提前读进内存，等页面要用时是零 IO。 */
    fun warm() {
        if (memItems == null) runCatching { load(null) }
        if (memCats == null) runCatching { loadCats() }
    }

    private fun prefs(): android.content.SharedPreferences? =
        runCatching {
            TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        }.getOrNull()

    fun save(lineId: String, movies: List<Movie>, page: Int = 0) {
        val p = prefs() ?: return
        if (lineId.isBlank() || movies.isEmpty()) return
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
                .putString(KEY_LINE, lineId)
                .putLong(KEY_TIME, System.currentTimeMillis())
                .putInt(KEY_PAGE, page)
                .apply()
            memItems = movies.take(MAX_ITEMS)
        }
    }

    fun saveCats(lineId: String, cats: List<Category>) {
        val p = prefs() ?: return
        if (lineId.isBlank() || cats.isEmpty()) return
        runCatching {
            val arr = JSONArray()
            cats.forEach { c ->
                arr.put(JSONObject().apply {
                    put("id", c.id)
                    put("parentId", c.parentId)
                    put("name", c.name)
                })
            }
            p.edit()
                .putString(KEY_CATS, arr.toString())
                .putString("cats_line", lineId)
                .apply()
            memCats = cats
        }
    }

    /** lineId 传 null 表示不校验来源（预热时用）。 */
    fun load(lineId: String?): List<Movie> {
        val cached = memItems
        if (cached != null && cached.isNotEmpty()) {
            if (lineId == null || savedApiLineId() == lineId) return cached
        }
        val p = prefs() ?: return emptyList()
        if (lineId != null && p.getString(KEY_LINE, null) != lineId) return emptyList()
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
        }.getOrDefault(emptyList()).also { memItems = it }
    }

    fun loadCats(): List<Category> {
        memCats?.let { return it }
        val p = prefs() ?: return emptyList()
        val raw = p.getString(KEY_CATS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name")
                    if (name.isBlank()) continue
                    add(Category(o.optInt("id"), o.optInt("parentId"), name))
                }
            }
        }.getOrDefault(emptyList()).also { memCats = it }
    }

    fun savedApiLineId(): String? = runCatching { prefs()?.getString(KEY_LINE, null) }.getOrNull()

    fun savedAt(): Long = runCatching { prefs()?.getLong(KEY_TIME, 0L) ?: 0L }.getOrDefault(0L)

    /** 上次铺到第几页：下次直接从这页之后接着拉，已经有的不再重复请求。 */
    fun savedPage(): Int = runCatching { prefs()?.getInt(KEY_PAGE, 0) ?: 0 }.getOrDefault(0)

    /** 预热过多久了（毫秒）；没预热过返回 Long.MAX_VALUE。 */
    fun ageMs(): Long {
        val at = savedAt()
        return if (at <= 0L) Long.MAX_VALUE else (System.currentTimeMillis() - at).coerceAtLeast(0L)
    }
}
