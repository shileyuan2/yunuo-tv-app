package com.tvbox.app.data

/**
 * 播放窗口记录：记下这次播放请求过哪些分片，退出时只留「退出点往后 15 秒」那几片。
 *
 * 踩过的坑（两版都失败过，别改回去）：
 * 1) 按「最后请求的顺序」留 → 错。ExoPlayer 一上来就往后退 30 秒缓冲，
 *    最后请求的那几片其实是退出点往后 30 秒，退出位置本身那片早被淘汰了。
 * 2) 直接拿 mediaStartTimeMs 跟播放位置比 → 错。两个不是同一个时间基
 *    （HLS 的 mediaStartTimeMs 常带一集/一个 period 的偏移，播放位置是窗口内位置），
 *    实测只能圈到 1 片，等于没留。
 *
 * 现在做法：以「reset 时记录起播位置 + 第一条分片的时间戳」为基准做校正，
 * 把分片时间换算到「播放位置坐标系」，这样窗口判断才准。
 */
object MediaWindow {

    private const val MAX_TRACKED = 400

    /** 退出点上下的保留窗口：往前 2 秒（避免刚好卡在分片边界），往后 15 秒（用户定的）。 */
    const val KEEP_BEFORE_MS = 2_000L
    const val KEEP_AFTER_MS = 15_000L

    /** 时间轴对不上时的兜底：至少留最近这么多个，保证下次进来第一片是本地读。 */
    const val FALLBACK_SEGMENTS = 12

    private val entries = ArrayList<Pair<Long, String>>(MAX_TRACKED + 1)

    /** 起播时播放器所在的位置（毫秒），用来给分片时间戳做坐标校正。 */
    @Volatile
    private var basePosMs: Long = 0L

    /** 第一条带时间戳的分片时间，作为时间轴零点。 */
    @Volatile
    private var baseMediaMs: Long = -1L

    /** 最近一次真正加载成功的播放清单地址（就是“这次播的是哪条线”）。 */
    @Volatile
    var lastPlaylistUrl: String? = null
        private set

    fun reset() {
        synchronized(entries) { entries.clear() }
        baseMediaMs = -1L
        basePosMs = 0L
        lastPlaylistUrl = null
    }

    /** 起播位置，必须在 reset 之后、第一条分片加载之前设。 */
    fun setBasePosition(ms: Long) {
        basePosMs = if (ms > 0) ms else 0L
    }

    /** startMs 是分片内容在整集里的起点（mediaStartTimeMs）；拿不到就传负值。 */
    fun noteTimed(startMs: Long, url: String) {
        if (url.contains(".m3u8")) {
            lastPlaylistUrl = url
            return
        }
        synchronized(entries) {
            val it = entries.iterator()
            while (it.hasNext()) if (it.next().second == url) it.remove()
            // 换算到「播放位置坐标系」：第一条分片的时间戳平移成起播位置。
            val pos = if (startMs < 0L) -1L else {
                if (baseMediaMs < 0L) baseMediaMs = startMs
                basePosMs + (startMs - baseMediaMs)
            }
            entries.add(pos to url)
            while (entries.size > MAX_TRACKED) entries.removeAt(0)
        }
    }

    /**
     * 退出时该留哪些分片。
     * 优先取 [positionMs-2s, positionMs+15s] 内真正覆盖退出位置的那几片；
     * 圈到的太少（分片时长偏大 / 时间轴缺失）就退回到「最近若干片」兜底，
     * 保证下次进来第一片一定命中本地缓存。
     */
    fun keepWindow(positionMs: Long): List<String> = synchronized(entries) {
        val timed = entries.filter { it.first >= 0L }
        val from = (positionMs - KEEP_BEFORE_MS).coerceAtLeast(0L)
        val to = positionMs + KEEP_AFTER_MS
        val picked = timed.filter { it.first in from..to }.map { it.second }

        val tail = entries.takeLast(4).map { it.second }
        val merged = (picked + tail).distinct()
        if (merged.size >= 4) merged else entries.takeLast(FALLBACK_SEGMENTS).map { it.second }.distinct()
    }

    fun trackedCount(): Int = synchronized(entries) { entries.size }
}
