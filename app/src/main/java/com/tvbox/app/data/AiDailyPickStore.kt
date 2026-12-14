package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray
import org.json.JSONObject

/**
 * 当天 AI 推荐结果的落盘缓存。
 *
 * 首页停留时间很短，等一次网络请求（豆瓣 + 大模型）往往就划走了。
 * 所以只要今天算过一次，就把结果存下来，下次进首页毫秒级直接铺上，
 * 不再空等；换了口味或换了天才重算。
 */
object AiDailyPickStore {

    private const val PREF = "ai_daily_pick"
    private const val KEY_DAY = "day"
    private const val KEY_ITEMS = "items"

    private fun prefs(): android.content.SharedPreferences? = runCatching {
        TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }.getOrNull()

    fun save(day: String, picks: List<AiDailyPick>) {
        if (day.isBlank() || picks.isEmpty()) return
        val p = prefs() ?: return
        runCatching {
            val arr = JSONArray()
            picks.forEach { pick ->
                arr.put(
                    JSONObject().apply {
                        put("name", pick.name)
                        put("reason", pick.reason)
                        put("keyword", pick.keyword)
                    },
                )
            }
            p.edit().putString(KEY_DAY, day).putString(KEY_ITEMS, arr.toString()).apply()
        }
    }

    /** 只有同一天的缓存才用，跨天就作废，免得早上看到昨晚的推荐。 */
    fun load(day: String): List<AiDailyPick> {
        if (day.isBlank()) return emptyList()
        val p = prefs() ?: return emptyList()
        if (p.getString(KEY_DAY, null) != day) return emptyList()
        val raw = p.getString(KEY_ITEMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    if (name.isEmpty()) continue
                    add(
                        AiDailyPick(
                            name = name,
                            reason = o.optString("reason").trim().ifBlank { "今天就想推这部给你" },
                            keyword = o.optString("keyword").trim().ifBlank { name },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clear() {
        runCatching { prefs()?.edit()?.clear()?.apply() }
    }
}
