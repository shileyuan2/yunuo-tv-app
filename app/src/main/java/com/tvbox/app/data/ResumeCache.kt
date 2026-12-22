package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.domain.Movie
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 续播线路缓存：把「某部片当前可播的整条线路（Movie 全量线路+集数）」落盘保存，
 * 有效期 5 天。下次从历史页点同一部片时，直接拿这份线路进播放页，一步到位、秒播，
 * 不再需要临时去采集站重新找线路（黑屏等待就是这么来的）。
 *
 * 采集站的地址会过期，所以只是「加速」，不是「唯一来源」：
 * 命中后如果起播报错，播放器侧仍会走原有的换线/重找逻辑，并会覆盖这里的缓存。
 */
class ResumeCache(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("resume_cache", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    @Serializable
    private data class Entry(
        val savedAt: Long,
        val movie: Movie,
    )

    fun get(key: String): Movie? = runCatching {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrBlank()) {
            null
        } else {
            val entry = json.decodeFromString<Entry>(raw)
            if (System.currentTimeMillis() - entry.savedAt > TTL_MS) {
                prefs.edit().remove(key).apply()
                null
            } else {
                entry.movie
            }
        }
    }.getOrNull()

    fun put(key: String, movie: Movie) {
        runCatching {
            val entries = all().toMutableMap()
            entries[key] = Entry(System.currentTimeMillis(), movie)
            // 只留最近的若干部，避免这份缓存无限长大。
            val keep = entries.entries.sortedByDescending { it.value.savedAt }.take(MAX_ENTRIES)
            val editor = prefs.edit().clear()
            keep.forEach { (k, v) -> editor.putString(k, json.encodeToString(v)) }
            editor.apply()
        }
    }

    fun remove(key: String) {
        runCatching { prefs.edit().remove(key).apply() }
    }

    private fun all(): Map<String, Entry> = runCatching {
        prefs.all.mapNotNull { (k, v) ->
            val raw = v as? String ?: return@mapNotNull null
            runCatching { k to json.decodeFromString<Entry>(raw) }.getOrNull()
        }.toMap()
    }.getOrDefault(emptyMap())

    private companion object {
        /** 5 天：太旧的线路地址基本都失效了，再拿来起播只会报错。 */
        const val TTL_MS = 5L * 24 * 60 * 60 * 1000
        const val MAX_ENTRIES = 12
    }
}
