package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray

/**
 * 「AI 口味训练」的长期记忆：用户自己写的几句看片习惯。
 *
 * 和 historyItems 那种短期记忆不同，这些条目是跨天保留的，会拼进每天的推荐 prompt，
 * 让 AI 知道「这家人晚上九点后不看烧脑的」这类恒定偏好。纯本地存储，随时可删。
 */
object AiTasteStore {

    private const val PREF = "ai_taste"
    private const val KEY = "items"
    const val MAX_ITEMS = 24
    const val MAX_LEN = 60

    @Volatile
    private var mem: List<String>? = null

    private fun prefs(): android.content.SharedPreferences? = runCatching {
        TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }.getOrNull()

    fun load(): List<String> {
        mem?.let { return it }
        val p = prefs() ?: return emptyList()
        val list = runCatching {
            val raw = p.getString(KEY, null) ?: return emptyList()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }.getOrDefault(emptyList())
        mem = list
        return list
    }

    fun save(items: List<String>) {
        val cleaned = items.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_ITEMS)
        mem = cleaned
        val p = prefs() ?: return
        val arr = JSONArray()
        cleaned.forEach { arr.put(it) }
        runCatching { p.edit().putString(KEY, arr.toString()).apply() }
    }

    fun add(text: String): List<String> {
        val t = text.trim().replace("\n", " ").take(MAX_LEN)
        if (t.isEmpty()) return load()
        val list = load().toMutableList()
        if (list.any { it == t }) return list
        if (list.size >= MAX_ITEMS) list.removeAt(0)
        list.add(t)
        save(list)
        return list
    }

    fun remove(index: Int): List<String> {
        val list = load().toMutableList()
        if (index in list.indices) list.removeAt(index)
        save(list)
        return list
    }

    fun clear(): List<String> {
        save(emptyList())
        return emptyList()
    }
}
