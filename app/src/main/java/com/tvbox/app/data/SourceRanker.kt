package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.domain.ApiLine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 源排名。所有源（内置 / 手动添加 / AI 搜到的）共用一个池子，统一按「画质优先、速度其次」排名。
 *
 * 画质不是听源自己写「4K 蓝光」，而是实测播放清单里的 RESOLUTION / BANDWIDTH；
 * 测不到就记 0，评分取中性值——既不给它贴金，也不把它一棍子打死。
 */
@Serializable
data class SourceRank(
    val id: String,
    /** 实测垂直分辨率，0 表示没测出来 */
    val height: Int = 0,
    /** 实测码率 kbps，0 表示没测出来 */
    val bandwidthKbps: Int = 0,
    /** 3 次取中位数的首字节耗时 */
    val latencyMs: Int = 0,
    val okCount: Int = 0,
    val totalCount: Int = 0,
    val measuredAt: Long = 0L,
) {
    val measured: Boolean get() = measuredAt > 0L
    val successRate: Float
        get() = if (totalCount <= 0) 0f else (okCount.toFloat() / totalCount).coerceIn(0f, 1f)

    /** 画质分 0~100：2160p=100，1080p=74，720p=54，480p=34，未知=55（中性） */
    val qualityScore: Float
        get() = when {
            height >= 2160 -> 100f
            height >= 1440 -> 88f
            height >= 1080 -> 74f
            height >= 720 -> 54f
            height >= 480 -> 34f
            height > 0 -> 20f
            else -> 55f
        }

    /** 速度分 0~100：延迟越低越高，再乘成功率；失败一次掉得明显 */
    val speedScore: Float
        get() {
            val base = when {
                latencyMs <= 0 -> 0f
                latencyMs <= 120 -> 100f
                latencyMs <= 250 -> 92f
                latencyMs <= 400 -> 82f
                latencyMs <= 700 -> 66f
                latencyMs <= 1200 -> 46f
                latencyMs <= 2000 -> 26f
                else -> 8f
            }
            return (base * (0.40f + 0.60f * successRate)).coerceIn(0f, 100f)
        }

    /**
     * 排序分：速度优先，谁快谁排前面。
     * 画质不参与排序——先让片子秒开，画质交给播放中的「高清升级」提示去解决。
     * 没测过记 -1，一律垫底。
     */
    val score: Float
        get() = if (!measured) -1f else speedScore

    /** 画质徽标，给 UI 用 */
    val qualityLabel: String
        get() = when {
            height >= 2160 -> "4K"
            height >= 1440 -> "2K"
            height >= 1080 -> "1080P"
            height >= 720 -> "720P"
            height >= 480 -> "480P"
            height > 0 -> "标清"
            else -> "画质未知"
        }

    val speedLabel: String
        get() = if (latencyMs > 0) "${latencyMs}ms" else "未测速"
}

private val rankJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

class SourceRankStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("source_rank_v1", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): Map<String, SourceRank> {
        val raw = prefs.getString(KEY_RANKS, null) ?: return emptyMap()
        return runCatching {
            rankJson.decodeFromString<Map<String, SourceRank>>(raw)
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun put(rank: SourceRank) {
        val next = all().toMutableMap()
        next[rank.id] = rank
        prefs.edit().putString(KEY_RANKS, rankJson.encodeToString(next)).apply()
    }

    @Synchronized
    fun putAll(ranks: List<SourceRank>) {
        if (ranks.isEmpty()) return
        val next = all().toMutableMap()
        ranks.forEach { next[it.id] = it }
        prefs.edit().putString(KEY_RANKS, rankJson.encodeToString(next)).apply()
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_RANKS).apply()
    }

    private companion object {
        const val KEY_RANKS = "ranks"
    }
}

/**
 * 统一排序：有实测分的按分数降序，没测过的保持原顺序排在后面。
 * Kotlin 的 sortedWith 是稳定排序，所以「没测过」的组内顺序不会被搅乱。
 */
fun rankApiLines(
    lines: List<ApiLine>,
    ranks: Map<String, SourceRank>,
): List<ApiLine> = lines.sortedWith(
    compareByDescending<ApiLine> { ranks[it.id]?.score ?: -1f },
)

/** 给 UI 显示用的排名序号：只在有排名时分发 #1 #2 … */
fun rankIndexMap(ranks: Map<String, SourceRank>): Map<String, Int> =
    ranks.values
        .filter { it.measured }
        .sortedByDescending { it.score }
        .mapIndexed { index, rank -> rank.id to index + 1 }
        .toMap()
