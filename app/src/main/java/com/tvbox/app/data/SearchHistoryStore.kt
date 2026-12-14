package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray

/** 搜索历史（最近搜索词，最新在前，最多 20 条）。关掉应用再进也要还在。 */
object SearchHistoryStore {
    private const val PREFS = "search_history"
    private const val KEY = "words"
    private const val MAX = 20

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): List<String> {
        val raw = prefs().getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val word = array.optString(index).orEmpty().trim()
                    if (word.isNotEmpty() && word !in this) add(word)
                }
            }.take(MAX)
        }.getOrDefault(emptyList())
    }

    fun save(words: List<String>) {
        val array = JSONArray()
        words.filter { it.isNotBlank() }.distinct().take(MAX).forEach(array::put)
        prefs().edit().putString(KEY, array.toString()).apply()
    }

    /** 删掉一条历史（长按 OK 用），返回删完的列表。 */
    fun forget(word: String): List<String> {
        val next = load().filterNot { it == word.trim() }
        save(next)
        return next
    }

    fun remember(word: String): List<String> {
        val next = (listOf(word.trim()) + load().filterNot { it == word.trim() })
            .filter { it.isNotBlank() }
            .take(MAX)
        save(next)
        return next
    }
}
