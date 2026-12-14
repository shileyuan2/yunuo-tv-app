package com.tvbox.app.data

import com.tvbox.app.TvBoxApplication

/**
 * 记住上次真正出片的视频源。
 *
 * 首页慢的根源不是网络，而是「不知道哪个源活着」，于是每批 6 个并发去试，
 * 碰上死源就得等 9 秒超时。记住上一次成功的那个源，下次启动直接打它，
 * 1~3 秒就能出画面，探测留到它真的失效时再做。
 */
internal object HomeSourceMemory {
    private const val PREFS = "home_source_memory"
    private const val KEY = "last_good_api_line_id"

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    fun remembered(): String? = prefs().getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun remember(apiLineId: String) {
        if (apiLineId.isBlank()) return
        if (remembered() == apiLineId) return
        prefs().edit().putString(KEY, apiLineId).apply()
    }
}
