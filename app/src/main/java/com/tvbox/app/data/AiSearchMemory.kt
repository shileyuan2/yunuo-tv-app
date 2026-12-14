package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「AI 找片」的行为记忆：这一家人问过什么、最后点开了哪部。
 *
 * 和「AI 口味训练」里手写的那几条不同，这里是自动攒下来的，不用用户维护；
 * 首页「AI 今日推荐」会把它当成口味的补充依据，这样两个 AI 入口的数据是通的。
 * 只存本机，不联网、不上传，随时可清空。
 */
object AiSearchMemory {

    private const val PREF = "ai_search_memory"
    private const val KEY = "items"

    /** 最多留 40 条，超出从头挤掉，避免无限长。 */
    const val MAX_ITEMS = 40
    private const val MAX_QUERY_LEN = 40
    private const val MAX_PICKED_LEN = 30

    data class Entry(
        val query: String,
        val picked: String,
        val at: Long,
    )

    @Volatile
    private var mem: List<Entry>? = null

    private fun prefs(): android.content.SharedPreferences? = runCatching {
        TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }.getOrNull()

    fun load(): List<Entry> {
        mem?.let { return it }
        val p = prefs() ?: return emptyList()
        val list = runCatching {
            val raw = p.getString(KEY, null) ?: return emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val query = obj.optString("query").trim()
                    if (query.isEmpty()) continue
                    add(Entry(query, obj.optString("picked").trim(), obj.optLong("at")))
                }
            }
        }.getOrDefault(emptyList())
        mem = list
        return list
    }

    private fun save(items: List<Entry>) {
        val cleaned = items.takeLast(MAX_ITEMS)
        mem = cleaned
        val p = prefs() ?: return
        val arr = JSONArray()
        cleaned.forEach {
            arr.put(
                JSONObject()
                    .put("query", it.query)
                    .put("picked", it.picked)
                    .put("at", it.at),
            )
        }
        runCatching { p.edit().putString(KEY, arr.toString()).apply() }
    }

    /** 一次 AI 找片结束：记下问题，picked 为空表示只是问过。 */
    fun add(query: String, picked: String = "") {
        val q = query.trim().replace("\n", " ").take(MAX_QUERY_LEN)
        if (q.isEmpty()) return
        val list = load().toMutableList()
        val pick = picked.trim().take(MAX_PICKED_LEN)
        // 同一个问题重复问：只保留最新一条，片名取最新的
        list.removeAll { it.query == q && (pick.isEmpty() || it.picked == pick) }
        list.add(Entry(q, pick, System.currentTimeMillis()))
        save(list)
    }

    fun clear() = save(emptyList())

    /** 直接给提示词用：同一个问题只留最新一次，最近的在前面。 */
    fun summary(limit: Int = 8): List<String> {
        val entries = load().sortedByDescending { it.at }
        val seen = HashSet<String>()
        val out = ArrayList<String>(limit)
        for (e in entries) {
            if (!seen.add(e.query)) continue
            out.add(
                if (e.picked.isEmpty()) "问过「${e.query}」"
                else "问过「${e.query}」，点开了《${e.picked}》",
            )
            if (out.size >= limit) break
        }
        return out
    }
}
