package com.tvbox.app.domain

const val MAX_INTRO_SKIP_SECONDS = 600

fun introSkipKey(apiLineId: String, movieId: Int): String = "$apiLineId:$movieId"

/**
 * 剧集级 key：同一部剧的所有集共用一个片头记忆。
 * 名字里带「第 12 集」「更新至第 24 集」「S02E03」这类季集标记时先剥掉，
 * 否则每一集都会变成一部新剧，记忆永远学不到。
 */
fun seriesSkipKey(name: String): String {
    var n = name
    n = n.replace(Regex("(?i)\\bS\\d{1,2}\\s*E\\d{1,3}\\b"), " ")
    n = n.replace(Regex("(?i)\\bE\\d{1,3}\\b"), " ")
    n = n.replace(Regex("(更新至|更新|全)?\\s*第\\s*\\d+\\s*[-~至]?\\s*\\d*\\s*[集话話期]"), " ")
    n = n.replace(Regex("(更新至|更新|全)\\s*\\d+\\s*[集话]?"), " ")
    n = n.replace(Regex("[\\s·:：\\-_/\\\\|（）()\\[\\]【】,，.。!！?？]+"), " ")
    n = n.trim().lowercase()
    return "series:" + n.take(32)
}

/**
 * 智能默认时长：只在用户没单独设过、也没设全局默认时兜底。
 * 动漫开头一般有固定 OP（约 90 秒），连续剧约 75 秒，电影大多冷开场，不跳。
 */
fun smartSeriesSeconds(typeName: String): Int {
    val t = typeName.lowercase()
    return when {
        t.contains("动漫") || t.contains("动画") || t.contains("番剧") -> 90
        t.contains("综艺") -> 80
        t.contains("剧") || t.contains("连续") -> 75
        // 电影/纪录片也有片头厂标和字幕卡，之前给 0 导致「开了智能跳过却一点没跳」，统一给 70 秒
        t.isNotBlank() -> 70
        else -> 0
    }
}

/**
 * 这一条播放地址算不算「连续剧」。
 *
 * 不能只看集数：不少采集源把一整部剧塞进一个播放地址（episodes.size == 1），
 * 只看集数就会把这些剧判成电影、跳过秒数给 0，表现就是「点了智能跳过却一集都没跳」。
 * 所以类型名里带剧/动漫/番/综艺的，一律按连续剧处理。
 */
/** 这部剧实际要不要放弹幕：单剧设置优先，没设过才看全局默认。 */
fun AppSettings.danmakuEnabledFor(movieName: String): Boolean {
    val key = seriesSkipKey(movieName)
    return danmakuOverrides[key] ?: danmakuEnabled
}

/** 记一部剧的弹幕开关。 */
fun AppSettings.withDanmakuOverride(movieName: String, enabled: Boolean): AppSettings =
    copy(danmakuOverrides = danmakuOverrides + (seriesSkipKey(movieName) to enabled))

fun isSeriesLike(typeName: String, episodeCount: Int): Boolean {
    if (episodeCount > 1) return true
    val t = typeName.lowercase()
    return t.contains("剧") || t.contains("动漫") || t.contains("动画") ||
        t.contains("番") || t.contains("综艺") || t.contains("连续")
}

/**
 * 取这一集实际要跳的秒数，优先级：
 * 单集手动设置 → 同剧记忆（任意一集设过就继承）→ 全局默认 → 分类智能默认。
 */
fun AppSettings.introSkipSeconds(
    apiLineId: String,
    movieId: Int,
    movieName: String = "",
    typeName: String = "",
): Int {
    introSkipOverrides[introSkipKey(apiLineId, movieId)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    if (movieName.isNotBlank()) {
        introSkipOverrides[seriesSkipKey(movieName)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    }
    // 旧的「默认跳过片头」入口已按用户要求移除，避免和智能跳过打架：
    // 现在只有「单集/整剧记忆」和「按分类智能默认」两层。
    return if (smartIntroSkip) smartSeriesSeconds(typeName) else 0
}

fun AppSettings.withIntroSkipOverride(key: String, seconds: Int?): AppSettings = copy(
    introSkipOverrides = if (seconds == null) introSkipOverrides - key
        else introSkipOverrides + (key to seconds.coerceIn(0, MAX_INTRO_SKIP_SECONDS)),
)

// 每次开播拍下设置快照；中途修改不会改变当前集的位置。
class IntroSkipPolicy {
    private var pendingSeconds = 0

    fun begin(fromStart: Boolean, seconds: Int) {
        pendingSeconds = if (fromStart) seconds.coerceIn(0, MAX_INTRO_SKIP_SECONDS) else 0
    }

    fun cancel() { pendingSeconds = 0 }

    fun target(positionMs: Long, durationMs: Long, seekable: Boolean): Long? {
        val target = pendingSeconds * 1_000L
        if (target <= 0) return null
        if (positionMs >= target) { cancel(); return null }
        // 时长还没出来、或者这条线路暂时标成不可 seek（m3u8 刚起播那几秒很常见）：
        // 继续等下一轮，不能就此放弃，否则就是「开了跳过却从 0 秒开始」。
        if (durationMs <= 0) return null
        if (target >= durationMs) { cancel(); return null }
        if (!seekable) return null
        cancel()
        return target
    }
}

/** 片尾默认长度：剧集/动漫普遍有 90 秒 ED；电影有彩蛋，默认不跳。 */
fun smartSeriesOutroSeconds(typeName: String): Int {
    val t = typeName.lowercase()
    return when {
        t.contains("动漫") || t.contains("动画") || t.contains("番剧") -> 90
        t.contains("综艺") -> 60
        t.contains("剧") || t.contains("连续") -> 90
        else -> 0
    }
}

/**
 * 这一集片尾要从第几秒开始「算片尾」，优先级：
 * 单集手动设置 → 同剧记忆 → 分类智能默认（关了开关就 0）。
 */
fun AppSettings.outroSkipSeconds(
    apiLineId: String,
    movieId: Int,
    movieName: String = "",
    typeName: String = "",
): Int {
    outroSkipOverrides[introSkipKey(apiLineId, movieId)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    if (movieName.isNotBlank()) {
        outroSkipOverrides[seriesSkipKey(movieName)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    }
    return if (smartOutroSkip) smartSeriesOutroSeconds(typeName) else 0
}

/** 记住某部剧的片尾长度（用户在这部剧里设过一次，所有集都沿用）。 */
fun AppSettings.withOutroSkipOverride(key: String, seconds: Int?): AppSettings = copy(
    outroSkipOverrides = if (seconds == null) outroSkipOverrides - key
        else outroSkipOverrides + (key to seconds.coerceIn(0, MAX_INTRO_SKIP_SECONDS)),
)

/**
 * 片头要跳多少秒——按「先算、算不出才兜底」的顺序取：
 *
 * 1. 用户在这部剧/这一集标过的真实值（最准，量过就是量过）
 * 2. 从这一集播放列表结构里量出来的片头块时长（不需要用户动手）
 * 3. 按类型的经验默认（剧 75 / 动漫 90 / 综艺 80 / 其他 70）
 * 4. 连类型都是空的，才用 75 秒这个防呆值——只为了让开关别形同虚设
 *
 * 单集电影（isSeries = false）在第 2~4 步一律不跳：电影片头就是正片。
 */
fun AppSettings.introSecondsResolved(
    apiLineId: String,
    movieId: Int,
    movieName: String,
    typeName: String,
    measuredHeadSeconds: Double,
    isSeries: Boolean,
): Int {
    introSkipOverrides[introSkipKey(apiLineId, movieId)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    if (movieName.isNotBlank()) {
        introSkipOverrides[seriesSkipKey(movieName)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    }
    if (!smartIntroSkip) return 0
    if (!isSeries) return 0
    if (measuredHeadSeconds > 0.0) return measuredHeadSeconds.toInt().coerceIn(1, MAX_INTRO_SKIP_SECONDS)
    val byType = smartSeriesSeconds(typeName)
    if (byType > 0) return byType
    return 75
}

/**
 * 片尾区间长度（剩余多少秒开始算片尾），顺序同片头：
 * 用户标记 → 结构量出的片尾块 → 类型默认 → 90 秒防呆。
 */
fun AppSettings.outroSecondsResolved(
    apiLineId: String,
    movieId: Int,
    movieName: String,
    typeName: String,
    measuredTailSeconds: Double,
    isSeries: Boolean,
): Int {
    outroSkipOverrides[introSkipKey(apiLineId, movieId)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    if (movieName.isNotBlank()) {
        outroSkipOverrides[seriesSkipKey(movieName)]?.let { return it.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
    }
    if (!smartOutroSkip) return 0
    if (!isSeries) return 0
    if (measuredTailSeconds > 0.0) return measuredTailSeconds.toInt().coerceIn(1, MAX_INTRO_SKIP_SECONDS)
    val byType = smartSeriesOutroSeconds(typeName)
    if (byType > 0) return byType
    return 90
}
