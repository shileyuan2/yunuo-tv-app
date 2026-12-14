package com.tvbox.app.data

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * 源内贴片广告过滤。
 *
 * 实测（量子源 庆余年第二季 S02E01 的 2000k/hls/mixed.m3u8）：
 * ```
 * c5316b5e050000074.ts            <- 正片，相对路径，同目录
 * # ppvod-ad-injected v1          <- 注入器留下的标记注释
 * #EXT-X-DISCONTINUITY
 * #EXTINF:4, /20261003/84_9109598f/2000k/hls/751808405d7000000.ts   <- 广告，绝对路径 + 另一个目录
 * ...共 7 段，合计 27.76 秒...
 * #EXT-X-DISCONTINUITY
 * c5316b5e050000075.ts            <- 回到正片
 * ```
 * 所以广告是可以精确定位的：一是有注入器标记，二是广告段整组落在别的目录、
 * 且总时长很短（几十秒）。只整组删、不删单段，删完还要复核总时长没被删崩。
 */
object AdFilter {

    /** 注入器留下的标记注释，出现即认定紧跟的整组是广告。 */
    private val MARKERS = listOf(
        "ad-injected", "ppvod-ad", "ad_insert", "ad-insert",
        "广告插入", "贴片广告", "preroll-ad",
    )

    /** URI 或分片标题里的广告词，命中即整组删。 */
    private val WORDS = listOf(
        "新葡京", "澳门", "威尼斯人", "太阳城", "银河娱乐", "皇冠", "博彩", "娱乐城", "娱乐场",
        "六合彩", "时时彩", "开元", "亚游", "ag88", "pg电子", "jdb", "菠菜", "赌场",
        "彩票", "真人荷官", "线上娱乐", "赢钱", "下注", "彩金", "首存", "返水", "老虎机",
        "棋牌", "电玩", "884466", "xpg", "xpt", "xinyu", "bo-cai", "bocai", "casino", "gambling",
    )

    /** 广告分片常见的文件名前缀（ad0.ts / gg_01.ts / preroll.mp4）。 */
    private val AD_FILE = Regex("^(ad|adv|advert|gg|guanggao|preroll|pian?tou)[-_.]?\\d*\\.(ts|m4s|mp4)$", RegexOption.IGNORE_CASE)

    private const val MAX_AD_BLOCK_SECONDS = 90.0
    private const val MAX_AD_BLOCK_SEGMENTS = 16

    data class Result(val text: String, val removedSegments: Int, val removedSeconds: Double)

    /**
     * 从播放列表的分块结构里"量"出来的真实片头/片尾长度。
     *
     * 原理：正片是均匀切块的（比如每块 40 秒 10 段），而片头曲、片尾曲通常是独立编码的整块，
     * 长度和正片块明显不是一个量级。所以只要首块/末块的时长相对正片常规块出现显著偏离，
     * 那个块就是片头/片尾，它的真实秒数就是该跳多少——不是猜的，是这一集自己数据里量出来的。
     */
    data class PlaylistInsight(
        /** 整集总时长（秒） */
        val totalSeconds: Double,
        /** 首块被判为片头块时，这里是片头真实秒数；判不出来是 0 */
        val headSeconds: Double,
        /** 末块被判为片尾块时，这里是片尾真实秒数；判不出来是 0 */
        val tailSeconds: Double,
    ) {
        /** 片尾从第几秒开始（合计起点），判不出来返回 -1 */
        val tailStartSeconds: Double get() = if (tailSeconds > 0) totalSeconds - tailSeconds else -1.0
    }

    @Volatile
    private var pendingInsight: PlaylistInsight? = null

    fun consumeInsight(): PlaylistInsight? = pendingInsight.also { pendingInsight = null }

    private fun publishInsight(insight: PlaylistInsight?) {
        pendingInsight = insight
    }

    /**
     * 判断一个块的时长是否"不像正片块"：偏离常规块 28% 以上，且落在 8~180 秒这种片头/片尾的合理区间。
     * 28% 这个阈值是留余量的——正片块自己也会有小抖动，抖到 20% 以内不该误判。
     */
    private fun looksLikeTitleBlock(seconds: Double, normalBlockSeconds: Double): Boolean {
        if (seconds < 8.0 || seconds > 180.0) return false
        if (normalBlockSeconds <= 1.0) return false
        val ratio = seconds / normalBlockSeconds
        return ratio < 0.72 || ratio > 1.9
    }

    private fun detectInsight(blocks: List<Block>): PlaylistInsight? {
        if (blocks.size < 2) return null
        val blockSeconds = blocks.map { b -> b.segs.sumOf { it.dur } }
        val total = blockSeconds.sum()
        // 十分钟以内的片子不做结构判定，避免短片/预告被误当成"片头块"
        if (total < 600.0) return null
        // 正片常规块长度：把首末两块排除后的中位数（首末正是我们要检验的嫌疑块）
        val middle = if (blockSeconds.size >= 4) blockSeconds.subList(1, blockSeconds.size - 1) else blockSeconds
        val normal = middle.sorted().let { it[it.size / 2] }
        val head = blockSeconds.first().takeIf { looksLikeTitleBlock(it, normal) } ?: 0.0
        val tail = blockSeconds.last().takeIf { looksLikeTitleBlock(it, normal) } ?: 0.0
        // 只有一块且既像片头又像片尾时（短片），只在块数够多时采信
        if (blockSeconds.size == 2) return null
        if (head <= 0.0 && tail <= 0.0) return null
        return PlaylistInsight(total, head, tail)
    }

    /** 过滤结果给播放页显示一次；起播前就过滤完，所以先存着等界面来取。 */
    @Volatile
    private var pendingNotice: String? = null

    fun publishNotice(text: String) {
        pendingNotice = text
    }

    fun consumeNotice(): String? = pendingNotice.also { pendingNotice = null }

    /** 只有确实是 m3u8 才进来，返回过滤后的文本。 */
    fun filterPlaylist(raw: String): Result {
        publishInsight(null)
        if (!raw.startsWith("#EXTM3U")) return Result(raw, 0, 0.0)
        // 多码率主列表没有分片，原样返回（子列表会被单独请求，同样过这里）
        if (raw.contains("#EXT-X-STREAM-INF")) return Result(raw, 0, 0.0)
        // 没有 ENDLIST 说明是滚动更新的直播列表，删任何一段都会让时间轴错乱，一律不碰。
        if (!raw.contains("#EXT-X-ENDLIST")) return Result(raw, 0, 0.0)

        val parsed = parse(raw)
        val segs = parsed.segs
        if (segs.size < 8) return Result(raw, 0, 0.0)

        val blocks = splitBlocks(segs)
        if (blocks.size < 2) return Result(raw, 0, 0.0)

        val totalSeconds = segs.sumOf { it.dur }
        val mainDir = dominantDir(segs)
        // 正片分片名的序号上限（去掉最高 20% 的离群值），用来识别「外挂编码」的广告段
        val seqCap = segmentSeqCap(segs)

        var removedSegments = 0
        var removedSeconds = 0.0
        val kept = ArrayList<Block>(blocks.size)
        for (block in blocks) {
            if (isAdBlock(block, blocks.size, blocks.indexOf(block), mainDir, segs.size, medianOf(segs), seqCap)) {
                removedSegments += block.segs.size
                removedSeconds += block.segs.sumOf { it.dur }
            } else {
                kept.add(block)
            }
        }
        if (removedSegments == 0) {
            publishInsight(runCatching { detectInsight(blocks) }.getOrNull())
            return Result(raw, 0, 0.0)
        }
        // 保险：删掉超过四成内容，说明判断跑偏了，宁可不过滤
        val keptSeconds = kept.sumOf { b -> b.segs.sumOf { it.dur } }
        if (keptSeconds < totalSeconds * 0.6) return Result(raw, 0, 0.0)
        if (kept.isEmpty()) return Result(raw, 0, 0.0)

        publishInsight(runCatching { detectInsight(kept) }.getOrNull())

        val out = StringBuilder(raw.length)
        parsed.header.forEach { out.append(it).append('\n') }
        kept.forEachIndexed { index, block ->
            if (index > 0 && block.segs.first().discontinuityBefore) out.append("#EXT-X-DISCONTINUITY\n")
            block.segs.forEach { seg ->
                seg.lead.forEach { out.append(it).append('\n') }
                out.append("#EXTINF:").append(formatSeconds(seg.dur)).append(",\n")
                out.append(seg.uri).append('\n')
            }
        }
        if (parsed.hasEndList) out.append("#EXT-X-ENDLIST\n")
        return Result(out.toString(), removedSegments, removedSeconds)
    }

    private fun isAdBlock(
        block: Block,
        blockCount: Int,
        blockIndex: Int,
        mainDir: String,
        totalSegments: Int,
        medianOther: Double,
        seqCap: Long,
    ): Boolean {
        val seconds = block.segs.sumOf { it.dur }
        if (seconds <= 0.0 || seconds > MAX_AD_BLOCK_SECONDS) return false
        if (block.segs.size > MAX_AD_BLOCK_SEGMENTS) return false
        // 1) 注入器标记，最可靠
        if (block.markedAd) return true
        // 2) 分片地址/标题里带广告词
        if (block.segs.any { seg -> WORDS.any { w -> seg.uri.lowercase().contains(w) || seg.title.lowercase().contains(w) } }) {
            return true
        }
        // 3) 整组落在别的目录：正片都在同一目录里按序号切，广告组却是另一个日期/剧 ID 的绝对路径。
        //    不再要求全片至少 30 段（电影、短剧常常只有十几段，会漏判），改为按贴片自身的形态判断。
        val dir = dominantDir(block.segs)
        if (dir.isNotEmpty() && mainDir.isNotEmpty() && dir != mainDir &&
            block.segs.size in 2..40 && seconds in 5.0..120.0
        ) {
            return true
        }
        // 3b) 序号越界：广告被单独编码成另一条序列（如正片 48000000~48000504，广告 480947511），
        //     同目录同前缀，只有序号量级对不上。整块都越界才删，避免误伤。
        if (seqCap > 0 && block.segs.all { seg -> (trailingNumber(fileName(seg.uri)) ?: 0L) > seqCap }) {
            return true
        }
        // 4) 文件名就是 ad/gg/preroll 这种
        if (block.segs.any { AD_FILE.matches(fileName(it.uri)) }) return true
        // 5) 前后各有一个 #EXT-X-DISCONTINUITY 把它单独夹住，整组又很短
        //    TVBox/影视仓 生态里通行的判据：广告是独立编码的一段，插进来必然带不连续标记
        if (blockCount <= 8 && blockIndex > 0 && seconds <= 60.0 && block.segs.size <= 12) return true
        // 5b) 开头那一块很短、后面紧跟不连续标记：开播前的贴片
        if (blockIndex == 0 && seconds <= 60.0 && block.segs.size <= 12) return true
        // 6) 整组只有一两段、却顶得上正片好几段的时长：典型的「一段几十秒的贴片」
        if (block.segs.size <= 3 && seconds >= 8.0 && medianOther > 0.5) {
            if (seconds / block.segs.size >= medianOther * 2.2) return true
        }
        return false
    }

    /** 分片文件名尾部数字，用于识别另一条编码序列。 */
    private fun trailingNumber(name: String): Long? =
        Regex("(\\d{3,})\\.(?:ts|m4s|mp4)$", RegexOption.IGNORE_CASE)
            .find(name)?.groupValues?.get(1)?.toLongOrNull()

    /** 正片序号上限：排序后去掉最高 20%（广告自己也在这个序列里），再放大三倍留余量。 */
    private fun segmentSeqCap(segs: List<Seg>): Long {
        val nums = segs.mapNotNull { trailingNumber(fileName(it.uri)) }.sorted()
        if (nums.size < 20) return 0L
        val cut = nums[((nums.size * 0.8).toInt()).coerceIn(0, nums.size - 1)]
        return cut * 3 + 1000
    }

    private fun dominantDir(segs: List<Seg>): String {
        if (segs.isEmpty()) return ""
        return segs.groupingBy { dirOf(it.uri) }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
    }

    private fun dirOf(uri: String): String = uri.substringBeforeLast('/', "")

    private fun fileName(uri: String): String = uri.substringAfterLast('/')

    /** 全片分片时长的中位数，用来判断「这一段是不是长得不正常」。 */
    private fun medianOf(segs: List<Seg>): Double {
        if (segs.isEmpty()) return 0.0
        val sorted = segs.map { it.dur }.filter { it > 0 }.sorted()
        if (sorted.isEmpty()) return 0.0
        return sorted[sorted.size / 2]
    }

    private fun formatSeconds(value: Double): String {
        val text = String.format(java.util.Locale.US, "%.3f", value)
        return if (text.endsWith("000")) String.format(java.util.Locale.US, "%.1f", value) else text
    }

    private data class Seg(
        val dur: Double,
        val uri: String,
        val title: String,
        val lead: List<String>,
        val discontinuityBefore: Boolean,
        val markerBefore: Boolean,
    )

    private class Block(val segs: MutableList<Seg>) {
        val markedAd: Boolean get() = segs.first().markerBefore
    }

    private class Parsed(
        val header: List<String>,
        val segs: List<Seg>,
        val hasEndList: Boolean,
    )

    private fun parse(raw: String): Parsed {
        val header = ArrayList<String>()
        val segs = ArrayList<Seg>()
        val lead = ArrayList<String>()
        var dur = 0.0
        var title = ""
        var discontinuity = false
        var marker = false
        var hasEndList = false

        raw.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            when {
                line.startsWith("#EXT-X-DISCONTINUITY") -> discontinuity = true
                line.startsWith("#EXTINF") -> {
                    val body = line.substringAfter(':').substringBefore(',')
                    dur = body.toDoubleOrNull() ?: 0.0
                    title = line.substringAfter(',', "")
                }
                line.startsWith("#EXT-X-BYTERANGE") || line.startsWith("#EXT-X-KEY") ||
                    line.startsWith("#EXT-X-MAP") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME") ->
                    lead.add(line)
                line.startsWith("#EXT-X-ENDLIST") -> hasEndList = true
                line.startsWith("#") -> {
                    // 标准顶层标签进头部；其余（含注入器标记）算注释
                    if (segs.isEmpty() && isHeaderTag(line)) {
                        header.add(line)
                    } else if (isMarker(line)) {
                        marker = true
                    }
                }
                else -> {
                    segs.add(Seg(dur, line, title, lead.toList(), discontinuity, marker))
                    lead.clear()
                    dur = 0.0
                    title = ""
                    discontinuity = false
                    marker = false
                }
            }
        }
        return Parsed(header, segs, hasEndList)
    }

    private fun isHeaderTag(line: String): Boolean {
        if (line.startsWith("#EXTM3U")) return true
        return listOf(
            "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE",
            "#EXT-X-PLAYLIST-TYPE", "#EXT-X-ALLOW-CACHE", "#EXT-X-INDEPENDENT-SEGMENTS",
            "#EXT-X-I-FRAMES-ONLY", "#EXT-X-START",
        ).any { line.startsWith(it) }
    }

    private fun isMarker(line: String): Boolean {
        val lower = line.lowercase()
        return MARKERS.any { lower.contains(it) }
    }

    private fun splitBlocks(segs: List<Seg>): List<Block> {
        val blocks = ArrayList<Block>()
        var current = ArrayList<Seg>()
        segs.forEachIndexed { index, seg ->
            if (index > 0 && seg.discontinuityBefore && current.isNotEmpty()) {
                blocks.add(Block(current))
                current = ArrayList()
            }
            current.add(seg)
        }
        if (current.isNotEmpty()) blocks.add(Block(current))
        return blocks
    }

}

/** OkHttp 拦截器：只改写播放列表，其余原样放过。 */
class AdFilterInterceptor : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) return response
            val body = response.body ?: return response
            val type = body.contentType()?.toString().orEmpty().lowercase()
            val url = chain.request().url.toString().lowercase()
            // 只认真正的 m3u8：以前把 text/plain 也当播放列表，很多 CDN 的 .ts 分片就返回 text/plain，
            // 结果每个分片都被整段读进内存、再拼回去，起播和播放都被拖慢。
            val looksLikePlaylist = type.contains("mpegurl") || url.contains(".m3u8") || url.contains("index.m3u")
            if (!looksLikePlaylist) return response
            if (body.contentLength() > 4L * 1024 * 1024) return response

            val text = runCatching { body.string() }.getOrNull() ?: return response
            if (!text.startsWith("#EXTM3U")) {
                return response.newBuilder().body(text.toResponseBody(body.contentType())).build()
            }
            val result = runCatching { AdFilter.filterPlaylist(text) }.getOrDefault(AdFilter.Result(text, 0, 0.0))
            if (result.removedSegments > 0) {
                DiagLog.add(
                    "广告过滤：去掉 ${result.removedSegments} 段 / ${result.removedSeconds.toInt()} 秒 · $url",
                )
                val seconds = result.removedSeconds.toInt().coerceAtLeast(1)
                AdFilter.publishNotice("已屏蔽 ${result.removedSegments} 段贴片广告（${seconds} 秒）")
            }
            return response.newBuilder().body(result.text.toResponseBody(body.contentType())).build()
    }
}
