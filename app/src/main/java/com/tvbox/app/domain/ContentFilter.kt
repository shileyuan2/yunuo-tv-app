package com.tvbox.app.domain

/**
 * 片库内容过滤。
 *
 * 采集源的分类是站长自己随手写的，同一个「伦理」在不同源里可能叫「伦理片」「情色」「福利」，
 * 所以这里分三层拦：
 *
 * 1. 分类名（type_name / vod_class）：命中即整类整片丢弃，连带该分类下的子分类一起丢。
 * 2. 片名 / 副标题 / 标签：标题里就带成人词的，直接不显示。
 * 3. 简介 / 备注：只在明确色情词上命中，避免误杀正常影视（比如简介里出现「裸露」的电影）。
 *
 * 一律在 MacCmsDtos 的 toDomainOrNull 里过一遍，首页、搜索、AI 搜索、详情走的是同一条路，
 * 所以只改这一处就能全覆盖。
 */

/** 分类级关键词：命中就整类屏蔽。宁可多拦，这类内容出现在客厅电视上代价太大。 */
private val adultCategoryKeywords = listOf(
    "伦理", "情色", "色情", "成人", "三级", "无码", "有码", "里番", "肉番",
    "福利", "写真", "两性", "私房", "女优", "av片", "av电影", "成人片", "成人视频",
    "午夜", "深夜", "激情", "偷拍", "自拍", "裸", "艳", "sm调教",
)

/** 标题级关键词：标题命中即丢弃。 */
private val adultTitleKeywords = listOf(
    "伦理", "三级", "无码", "有码", "情色", "色情", "黄色", "黄片", "毛片", "av女优",
    "女优", "里番", "肉番", "成人片", "成人视频", "成人电影", "午夜福利", "深夜福利",
    "福利视频", "私房照", "写真集", "制服诱惑", "丝袜诱惑", "人妻", "少妇", "熟女",
    "母子", "父女", "兄妹", "乱伦", "强奸", "迷奸", "调教", "群交", "换妻", "中出",
    "口交", "深喉", "破处", "偷拍自拍", "自拍流出", "流出无码", "无修正", "未删减版成人",
    "裸体", "全裸", "裸照", "艳照", "约炮", "一夜情", "成人交友", "禁播",
    "麻豆", "果冻传媒", "星空传媒", "天美传媒", "蜜桃传媒", "swag", "jvid", "onlyfans",
    "一本道", "东京热", "加勒比", "s1女优", "prestige", "moodyz", "ipx-", "ssis-",
)

/** 简介级关键词：只在很明确的色情描述上命中。 */
private val adultDescKeywords = listOf(
    "色情", "成人视频", "成人电影", "无码", "av女优", "做爱", "性交", "口交", "肛交",
    "自慰", "群交", "乱伦", "强奸", "迷奸", "调教", "中出", "颜射", "内射",
)

/** 与内容无关但一直被塞进采集库的垃圾（电影解说、广告站群）。 */
private val junkKeywords = listOf(
    "电影解说", "影视解说", "五分钟看电影", "速看", "网址导航", "永久域名", "发布页",
)

private fun hits(value: String, keywords: List<String>): Boolean =
    keywords.any { keyword -> value.contains(keyword, ignoreCase = true) }

fun isBlockedContent(vararg fields: String?): Boolean {
    return fields.any { field ->
        val value = field.orEmpty()
        if (value.isBlank()) return@any false
        hits(value, adultCategoryKeywords) || hits(value, adultTitleKeywords) || hits(value, junkKeywords)
    }
}

/** 简介单独判定：词表更窄，避免正常剧情简介被误杀。 */
fun isBlockedDescription(text: String?): Boolean {
    val value = text.orEmpty()
    if (value.isBlank()) return false
    return hits(value, adultDescKeywords) || hits(value, junkKeywords)
}

/** 兜底：给已经构造好的 Movie 用（豆瓣、AI 推荐等不走 MacCms 的入口）。 */
fun Movie.isBlockedMovie(): Boolean =
    isBlockedContent(name, typeName, remarks, actor, director) || isBlockedDescription(description)
