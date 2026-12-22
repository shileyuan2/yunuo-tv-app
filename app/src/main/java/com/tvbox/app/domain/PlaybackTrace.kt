package com.tvbox.app.domain

import android.util.Log
import android.view.Surface
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.tvbox.app.data.DiagLog
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 播放链路计时。
 *
 * 目的：把「点开一集」到「画面出现」拆成看得见的分段，回答「卡是源慢还是我们慢」。
 * 全部打到 logcat（tag=YonoPlay），同时挑关键行写进 DiagLog 方便电视上直接看。
 *
 * 记录口径：
 *  - T+xxx ms 一律相对本次 BEGIN（点播那一刻）的墙钟
 *  - 每条 HTTP 拆 DNS / TCP / TLS / TTFB / 整包 五段
 *  - ExoPlayer 自己的 load 事件给出真实下载速率
 *  - FIRST_FRAME 就是用户「看到画面」的时刻
 */
object PlaybackTrace {

    private const val TAG = "YonoPlay"

    /** 分片行只往 logcat 打，DiagLog 只留前几条，避免冲掉其它诊断。 */
    private val diagBudget = AtomicInteger(0)

    /** 本次播放里第几个 HTTP 请求。 */
    private val segIndex = AtomicInteger(0)

    @Volatile
    private var originNanos: Long = System.nanoTime()

    @Volatile
    var enabled: Boolean = true

    fun begin(what: String, startPosMs: Long = 0L) {
        originNanos = System.nanoTime()
        diagBudget.set(12)
        segIndex.set(0)
        // 新一集开始，窗口重新记；上一集的分片在退出时已经瘦身掉了。
        com.tvbox.app.data.MediaWindow.reset()
        com.tvbox.app.data.MediaWindow.setBasePosition(startPosMs)
        emit("BEGIN", what)
    }

    private fun relMs(): Long = (System.nanoTime() - originNanos) / 1_000_000L

    private fun emit(section: String, detail: String, toDiag: Boolean = true) {
        if (!enabled) return
        val line = "T+${relMs()}ms [$section] $detail"
        Log.d(TAG, line)
        if (toDiag && diagBudget.getAndDecrement() > 0) DiagLog.add("播放 $line")
    }

    /** 给播放用 OkHttpClient 挂的 EventListener：逐请求拆耗时。 */
    fun httpListener(): EventListener = object : EventListener() {

        private val timings = ConcurrentHashMap<Call, Timing>()

        override fun callStart(call: Call) {
            timings[call] = Timing()
        }

        override fun dnsStart(call: Call, domainName: String) {
            timings[call]?.dnsStart = System.nanoTime()
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) {
            timings[call]?.apply {
                dnsEnd = System.nanoTime()
                dnsTarget = domainName
                dnsCount = inetAddressList.size
            }
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            timings[call]?.connectStart = System.nanoTime()
        }

        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            timings[call]?.connectEnd = System.nanoTime()
        }

        override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
            emit("HTTP_FAIL", "connect ${inetSocketAddress} ${ioe.javaClass.simpleName}: ${ioe.message}")
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            timings[call]?.tlsEnd = System.nanoTime()
        }

        override fun requestHeadersEnd(call: Call, request: Request) {
            timings[call]?.reqEnd = System.nanoTime()
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            timings[call]?.headersEnd = System.nanoTime()
        }

        override fun responseBodyEnd(call: Call, byteCount: Long) {
            val t = timings.remove(call) ?: return
            val url = call.request().url
            val segIndexValue = segIndex.getAndIncrement()
            val kind = when {
                url.encodedPath.contains(".m3u8") -> "PLAYLIST"
                else -> "SEG"
            }
            val totalMs = t.ms(t.startNanos, System.nanoTime())
            val text = buildString {
                append(kind).append(' ')
                append(url.host).append(url.encodedPath.takeLast(46))
                append(" bytes=").append(byteCount)
                append(" total=").append(totalMs).append("ms")
                append(" dns=").append(t.ms(t.dnsStart, t.dnsEnd)).append("ms")
                append(" tcp=").append(t.ms(t.connectStart, t.connectEnd)).append("ms")
                if (t.tlsEnd > 0) append(" tls=").append(t.ms(t.connectEnd, t.tlsEnd)).append("ms")
                append(" ttfb=").append(t.ms(t.reqEnd, t.headersEnd)).append("ms")
                append(" body=").append(t.ms(t.headersEnd, System.nanoTime())).append("ms")
                append(" dnsMode=").append(com.tvbox.app.data.DohDns.lastMode)
            }
            // 分片只打前 10 条进电视日志，logcat 全留
            emit("HTTP", text, toDiag = kind == "PLAYLIST" || segIndexValue < 10)
        }

        override fun callFailed(call: Call, ioe: IOException) {
            timings.remove(call)
            val url = call.request().url
            emit("HTTP_FAIL", "${url.host}${url.encodedPath.takeLast(40)} ${ioe.javaClass.simpleName}: ${ioe.message}")
        }
    }

    private class Timing {
        val startNanos = System.nanoTime()
        var reqEnd = 0L
        var dnsStart = 0L
        var dnsEnd = 0L
        var connectStart = 0L
        var connectEnd = 0L
        var tlsEnd = 0L
        var headersEnd = 0L
        var dnsTarget: String = ""
        var dnsCount: Int = 0

        fun ms(from: Long, to: Long): Long = if (from <= 0L || to <= 0L) -1 else (to - from) / 1_000_000L
    }

    /** ExoPlayer 侧的观测量：状态、首帧、load 速率、丢帧、错误。 */
    fun analyticsListener(): AnalyticsListener = object : AnalyticsListener {

        private var bytesTotal = 0L
        private var loadMsTotal = 0L

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, playbackState: Int) {
            val name = when (playbackState) {
                1 -> "IDLE"
                2 -> "BUFFERING"
                3 -> "READY"
                4 -> "ENDED"
                else -> playbackState.toString()
            }
            emit("STATE", name)
        }

        override fun onIsLoadingChanged(eventTime: AnalyticsListener.EventTime, isLoading: Boolean) {
            emit("LOAD", if (isLoading) "开始下载数据" else "下载暂停")
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            emit("FIRST_FRAME", "画面出现（解码首帧完成）renderTime=$renderTimeMs ms")
        }

        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            bytesTotal += loadEventInfo.bytesLoaded
            loadMsTotal += loadEventInfo.loadDurationMs
            // 分片内容时间轴：退出时按这个精确圈出“退出点往后 15 秒”留在本地（见 MediaWindow）。
            val startMs = mediaLoadData.mediaStartTimeMs
            com.tvbox.app.data.MediaWindow.noteTimed(
                startMs,
                loadEventInfo.uri.toString(),
            )
            val kbps = if (loadEventInfo.loadDurationMs > 0) {
                loadEventInfo.bytesLoaded * 8L / loadEventInfo.loadDurationMs
            } else 0L
            emit(
                "LOADED",
                "bytes=${loadEventInfo.bytesLoaded} 耗时=${loadEventInfo.loadDurationMs}ms 速率≈${kbps}kbps 累计=${bytesTotal}B/${loadMsTotal}ms 类型=${mediaLoadData.dataType}",
                toDiag = false,
            )
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            emit("LOAD_ERROR", "${error.javaClass.simpleName}: ${error.message} url=${loadEventInfo.uri.toString().takeLast(60)}")
        }

        override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
            emit("BANDWIDTH", "估计 ${bitrateEstimate / 1000}kbps（累计 ${bytesTotal}B）", toDiag = false)
        }

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            emit("DROP", "丢帧 +$droppedFrames（累计段 ${elapsedMs}ms）")
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) {
            emit("ERROR", "${error.errorCodeName}: ${error.message}")
        }
    }
}

