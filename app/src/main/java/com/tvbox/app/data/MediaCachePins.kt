package com.tvbox.app.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 已落盘分片的「线路索引」：哪条线路（playlist URL）→ 留了哪几个分片。
 *
 * 为什么需要：分片缓存是按「完整分片 URL」当 key 的，换一条线路
 * （同一个片、同一个集，但 CDN 域名/路径不同）缓存就完全命中不了。
 * 所以下次续播必须选**当初播过的那条线**，否则留着的分片等于白留。
 *
 * 只存 URL 文本，一部片几十 KB；3 天过期、最多 20 条。
 */
object MediaCachePins {

    @Serializable
    data class Entry(val savedAt: Long, val segments: List<String>)

    private const val PREFS = "media_pins"
    private const val TTL_MS = 3L * 24 * 60 * 60 * 1000
    private const val MAX_ENTRIES = 20

    private val json = Json { ignoreUnknownKeys = true }
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    private fun store(): android.content.SharedPreferences? {
        prefs?.let { return it }
        // 兜底：没 init 过就返回 null，宁可不用这个索引也不崩。
        return null
    }

    fun get(playlistUrl: String): List<String>? {
        val p = store() ?: return null
        val key = normalize(playlistUrl)
        val raw = p.getString(key, null) ?: return null
        val entry = runCatching { json.decodeFromString<Entry>(raw) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - entry.savedAt > TTL_MS) {
            p.edit().remove(key).apply()
            return null
        }
        return entry.segments
    }

    /** 去掉 query/时间戳再比：同一分片不同会话带的 token 不一样，按原样比会永远不命中。 */
    private fun normalize(url: String): String = url.substringBefore("?").substringBefore("&")

    fun has(playlistUrl: String): Boolean = get(playlistUrl)?.isNotEmpty() == true

    fun put(playlistUrl: String, segments: List<String>) {
        val key = normalize(playlistUrl)
        val p = store() ?: return
        runCatching {
            val editor = p.edit()
            editor.putString(key, json.encodeToString(Entry(System.currentTimeMillis(), segments)))
            // 只留最近 20 条线路，别让它无限长。
            val entries = p.all.mapNotNull { (k, v) ->
                val e = runCatching { json.decodeFromString<Entry>(v as String) }.getOrNull()
                if (e == null) null else (k to e.savedAt)
            }.sortedByDescending { it.second }.take(MAX_ENTRIES)
            val keepKeys = entries.map { it.first }.toSet() + key
            p.all.keys.filter { it !in keepKeys }.forEach { editor.remove(it) }
            editor.apply()
            android.util.Log.d("YonoPlay", "CACHE_PIN_SAVE ${key.takeLast(40)} 分片${segments.size}个")
        }
    }
}
