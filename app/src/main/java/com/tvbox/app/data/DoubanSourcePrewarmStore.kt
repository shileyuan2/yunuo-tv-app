package com.tvbox.app.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 源站预热结果的落盘缓存。
 *
 * 只存「画墙需要的字段」：海报、片名、年份、地区、类型、备注，加上源里的 id 和线路。
 * 点开时用 id + 线路重新拉详情，所以不需要把播放地址一起存下来，文件能小一个数量级。
 */
@Serializable
data class DoubanSourcePrewarmItem(
    val id: Int = 0,
    val apiLineId: String = "",
    val apiLineName: String = "",
    val name: String = "",
    val typeId: Int = 0,
    val typeName: String = "",
    val posterUrl: String = "",
    val remarks: String = "",
    val year: String = "",
    val area: String = "",
)

@Serializable
data class DoubanSourcePrewarmPage(
    val typeIds: List<Int>,
    val page: Int,
    val pageCount: Int,
    /** 这一页「最新几条 id + 条数」的指纹：用来判断源上有没有上新，没变就不重拉。 */
    val fingerprint: String = "",
    val items: List<DoubanSourcePrewarmItem>,
)

@Serializable
data class DoubanSourcePrewarmDoc(
    /** 上次真正从源拉取的时间：超过 7 天整份作废，强制重拉一次。 */
    val savedAt: Long = 0L,
    /** 上次核对指纹的时间：一天最多核对一次，避免每次开 App 都去打源。 */
    val checkedAt: Long = 0L,
    val line: String = "",
    val pages: List<DoubanSourcePrewarmPage> = emptyList(),
)

class DoubanSourcePrewarmStore(context: Context) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val file = File(context.filesDir, "douban_source_prewarm.json")

    /** 当长期缓存用：7 天内直接可用，超过 7 天当作过期、重新拉一遍。 */
    fun load(now: Long = System.currentTimeMillis()): DoubanSourcePrewarmDoc? {
        if (file.length() <= 0L) return null
        val doc = runCatching {
            json.decodeFromString<DoubanSourcePrewarmDoc>(file.readText())
        }.getOrNull() ?: return null
        if (doc.line.isBlank() || doc.pages.isEmpty()) return null
        if (now - doc.savedAt > MAX_AGE_MS) return null
        return doc
    }

    fun save(doc: DoubanSourcePrewarmDoc) {
        runCatching { file.writeText(json.encodeToString(doc)) }
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
    }

    companion object {
        /** 片库缓存保留一周：这一周内打开 App 都先摆缓存，只做指纹核对。 */
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000L
    }
}
