package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import org.json.JSONArray
import org.json.JSONObject

/** 一条用户粘过的播放地址。 */
data class DirectUrlEntry(
    val url: String,
    val title: String,
    val kind: String,
) {
    val isPlaylist: Boolean get() = kind == DirectUrlStore.KIND_PLAYLIST
}

/** 直链播放的历史地址（最多 30 条，最新的在前）。 */
object DirectUrlStore {
    const val KIND_STREAM = "stream"
    const val KIND_PLAYLIST = "playlist"

    private const val PREFS = "direct_urls"
    private const val KEY = "items"
    private const val MAX = 30

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): List<DirectUrlEntry> {
        val raw = prefs().getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList<DirectUrlEntry> {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isEmpty() || this.any { it.url == url }) continue
                    add(
                        DirectUrlEntry(
                            url = url,
                            title = obj.optString("title").ifBlank { url },
                            kind = obj.optString("kind").ifBlank { KIND_STREAM },
                        ),
                    )
                }
            }.take(MAX)
        }.getOrDefault(emptyList())
    }

    fun save(entries: List<DirectUrlEntry>) {
        val array = JSONArray()
        entries.distinctBy { it.url }.take(MAX).forEach { entry ->
            array.put(
                JSONObject()
                    .put("url", entry.url)
                    .put("title", entry.title)
                    .put("kind", entry.kind),
            )
        }
        prefs().edit().putString(KEY, array.toString()).apply()
    }

    fun remember(url: String, title: String, kind: String): List<DirectUrlEntry> {
        val next = listOf(DirectUrlEntry(url.trim(), title.ifBlank { url }, kind)) +
            load().filterNot { it.url == url.trim() }
        save(next)
        return load()
    }

    fun forget(url: String): List<DirectUrlEntry> {
        save(load().filterNot { it.url == url })
        return load()
    }
}
