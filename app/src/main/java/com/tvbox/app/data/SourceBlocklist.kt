package com.tvbox.app.data

/**
 * 源级黑名单：整个源在接入前就被判死，不给它出现在搜索里的机会。
 *
 * 判定方式不是靠关键词猜，而是把源真的打开拉样本：
 * 抓首页 + 第 2、3 页共 60 条（有的源只有 20 条），统计两件事——
 * 1. 分类里成人类（伦理/情色/无码/女优/福利/写真…）占比；
 * 2. 片名里出现露骨词（无码、中出、麻豆、swag 等）的条数。
 *
 * 本次体检 38 个源，成人分类占比 ≥35% 或片名露骨 ≥9 条的，一律整源剔除：
 * CK资源(100%)、火速(100%)、大奶子(96.7%)、嘿嘿(78.3%)、森林(38.3%)、
 * 155(35%)、souav(35%)、鸡坤(成人分类 8/25 + 露骨标题 9 条)、滴滴(露骨标题 15 条)。
 *
 * 剩下只带 1 个成人分类、片名为零命中（光速、火狐、金鹰、红牛、红牛3、速播）的源保留，
 * 靠 ContentFilter 的分类级屏蔽把那一类挡掉，不做整源误杀。
 */
object SourceBlocklist {

    /** 命中域名或源名即整源剔除。用域名而不是源 id，源换了 id 照样拦住。 */
    private val BLOCKED_HOSTS = listOf(
        "ckzy.me",
        "api.huosuapi.cc",
        "apidanaizi.com",
        "155api.com",
        "slapibf.com",
        "api.souavzy.vip",
        "api.heiapi.cc",
        "jkunzyapi.com",
        "api.ddapi.cc",
    )

    /** 源名字本身带成人词的，也直接剔除（有些源域名换了但名字没换）。 */
    private val BLOCKED_NAME_WORDS = listOf(
        "av", "伦理", "情色", "色情", "成人", "三级", "无码", "有码", "福利", "写真",
        "女优", "里番", "肉番", "大奶", "巨乳", "私房", "裸", "艳照",
    )

    fun isBlocked(name: String, baseUrls: List<String>): Boolean {
        val hostText = baseUrls.joinToString(" ").lowercase()
        if (BLOCKED_HOSTS.any { hostText.contains(it) }) return true
        val nameText = name.lowercase()
        // "av" 太短，单独按词边界判断，避免把 "java"/"Avb" 之类误杀
        val nameHit = BLOCKED_NAME_WORDS.any { word ->
            if (word == "av") Regex("(^|[^a-z])av([^a-z]|$)").containsMatchIn(nameText)
            else nameText.contains(word)
        }
        return nameHit
    }
}
