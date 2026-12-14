package com.tvbox.app.data

import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.WatchHistoryItem

/**
 * 片库「按我的口味」排序。
 *
 * 依据三样本地数据，全在本机算，不联网：
 * 1. AI 口味库里手写的那几句偏好（AiTasteStore）
 * 2. 观看历史里实际看过的类型（WatchHistoryItem）—— 行为比自述更真实
 * 3. 追剧列表里的片子（FavoritesStore）
 *
 * 打分规则（分高在前，同分保持源原顺序，不会因为排序把整墙打乱）：
 * - 片名/类型/地区/备注里命中口味关键词：+3 / 个
 * - 类型命中历史里常看的类型：按看过次数加权，最多 +3
 * - 类型命中行为信号（看过/看跑/点了不感兴趣）：按 TasteSignalStore 里的分数叠加
 * - 年份在最近三年内：+0.5（新片优先一点点，不做主导）
 * - 漫剧 / AI 短剧 / 微短剧 / 动画低质切片：直接 -100，压到最底部
 *
 * 没有任何口味和历史时，所有分数都是 0，顺序与「最新上架」完全一致，
 * 所以这个默认值是安全的：没数据的时候它不改变任何东西。
 */
object TasteRanker {

    /** 口味文本里拆词时要丢掉的虚词，比搜索那条更宽松，因为这里只是打分。 */
    private val STOPWORDS = listOf(
        "我们", "我家", "家里", "全家", "一家人", "女儿", "儿子", "孩子", "小孩", "宝宝",
        "爸爸", "妈妈", "老婆", "老公", "老人", "父母", "喜欢", "爱看", "想看", "要看",
        "不看", "不要", "适合", "可以", "能够", "一些", "一点", "这种", "这类", "那种",
        "类型", "题材", "方面", "晚上", "白天", "下班", "周末", "平时", "经常", "时候",
        "还是", "或者", "还有", "以及", "但是", "不过", "这个", "那个", "什么", "怎么",
        "觉得", "感觉", "最好", "比较", "有点", "特别", "非常", "就是", "然后", "因为",
        "我", "你", "他", "她", "的", "了", "着", "过", "都", "很", "最", "更", "和",
        "与", "看", "要", "不", "别", "些", "个", "点", "后", "前", "时", "也", "就",
    )

    /** 把一句「我女儿喜欢看日本的治愈动漫」拆成 ["日本", "治愈", "动漫"] 这种能拿去匹配的短词。 */
    internal fun extractTokens(text: String): List<String> {
        var s = text
        STOPWORDS.sortedByDescending { it.length }.forEach { w -> s = s.replace(w, " ") }
        return s.split(Regex("[\\s，。、,.;；:：!！?？()（）\\[\\]【】\"'“”‘’/|]+"))
            .map { it.trim() }
            .filter { it.length in 2..6 }
            .distinct()
    }

    /**
     * 低成本内容词表。2026-12-14 按用户要求解除压制：这份词表只留作识别用，
     * 不再参与打分（不再把短剧 / 漫剧 / 动漫压到底），片源给什么就按什么展示。
     */
    internal val LOW_VALUE_WORDS = listOf(
        "短剧", "漫剧", "微剧", "微短剧", "动态漫", "漫改动画", "小说推文", "推文",
        "ai剧", "ai 剧", "ai漫", "ai 漫", "aigc", "ai生成", "ai制作", "ai真人",
        "数字人", "虚拟人", "沙雕动画", "漫剪", "解说", "剪辑版", "动画短剧",
    )

    private const val TASTE_HIT = 3.0
    private const val HISTORY_HIT_CAP = 3.0
    private const val FRESH_YEAR_BONUS = 0.5

    /**
     * 给整墙片子重新排序。没有口味和历史时原样返回（顺序不变）。
     *
     * @param movies 已经过地区/年份筛选的片子，顺序是源给的顺序
     */
    fun rank(
        movies: List<Movie>,
        tastes: List<String> = AiTasteStore.load(),
        history: List<WatchHistoryItem> = emptyList(),
        favorites: List<FavoriteItem> = emptyList(),  // 保留参数：将来要做"已追过降权"直接加，不必改调用方
        typeSignals: Map<String, Double> = TasteSignalStore.scores(),
    ): List<Movie> {
        if (movies.size < 2) return movies
        val tasteTokens = tastes.flatMap { extractTokens(it) }.distinct()
        // 历史里看过的类型：看过 1 次算 0.6 分，封顶 3 分；加上追剧同类型再加一点
        val historyTypeScore = history
            .map { it.typeName.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount()
            .mapValues { (_, count) -> (count * 0.6).coerceAtMost(HISTORY_HIT_CAP) }
            .toMutableMap()
        val nowYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

        val scored = movies.mapIndexed { index, movie ->
            var score = 0.0
            val text = listOf(movie.name, movie.typeName, movie.area, movie.remarks, movie.description)
                .joinToString(" ").lowercase()
            if (tasteTokens.isNotEmpty()) {
                tasteTokens.forEach { token ->
                    if (text.contains(token.lowercase())) score += TASTE_HIT
                }
            }
            if (historyTypeScore.isNotEmpty()) {
                historyTypeScore.forEach { (type, weight) ->
                    if (type.length >= 2 && movie.typeName.contains(type)) score += weight
                }
            }
            // 行为信号：这个类型看多了加分、点开就退减分、"不感兴趣"重扣，直接叠在类型分上
            if (typeSignals.isNotEmpty()) {
                typeSignals.forEach { (type, weight) ->
                    if (type.length >= 2 && movie.typeName.contains(type)) score += weight
                }
            }
            val year = movie.year.toIntOrNull()
            if (year != null && year in (nowYear - 3)..nowYear) score += FRESH_YEAR_BONUS
            // index 参与比较只是为了"同分保持源原顺序"，sorBy 本身就是稳定排序，
            // 但显式带上更保险，尤其调用方换了排序实现时。
            Triple(score, -index, movie)
        }
        return scored.sortedWith(
            compareByDescending<Triple<Double, Int, Movie>> { it.first }
                .thenByDescending { it.second },
        ).map { it.third }
    }
}
