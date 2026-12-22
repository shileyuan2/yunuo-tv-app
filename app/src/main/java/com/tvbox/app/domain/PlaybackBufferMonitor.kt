package com.tvbox.app.domain

import java.util.ArrayDeque

enum class SlowBufferReason {
    StartupTooLong,
    ContinuousBufferTooLong,
    FrequentBuffering,
    CumulativeBufferTooLong,
}

data class PlaybackBufferDecision(
    val reason: SlowBufferReason,
)

data class PlaybackBufferReadyResult(
    val decision: PlaybackBufferDecision? = null,
    val shouldRecordPlaybackSuccess: Boolean = false,
)

class PlaybackBufferMonitor(
    private val startupBufferThresholdMs: Long = DEFAULT_STARTUP_BUFFER_THRESHOLD_MS,
    private val continuousBufferThresholdMs: Long = DEFAULT_CONTINUOUS_BUFFER_THRESHOLD_MS,
    private val seekGraceMs: Long = DEFAULT_SEEK_GRACE_MS,
    private val frequentBufferWindowMs: Long = DEFAULT_FREQUENT_BUFFER_WINDOW_MS,
    private val frequentBufferCount: Int = DEFAULT_FREQUENT_BUFFER_COUNT,
    private val cumulativeBufferThresholdMs: Long = DEFAULT_CUMULATIVE_BUFFER_THRESHOLD_MS,
) {
    private val completedBuffers = ArrayDeque<CompletedBuffer>()
    private var hasReachedReady = false
    private var currentBufferStartedAtMs: Long? = null
    private var currentBufferFromSeek = false
    private var currentBufferIsStartup = false
    private var currentBufferIssueReported = false
    private var lastSeekAtMs: Long? = null
    private var seekCooling = false

    fun onMediaChanged() {
        completedBuffers.clear()
        hasReachedReady = false
        currentBufferStartedAtMs = null
        currentBufferFromSeek = false
        currentBufferIsStartup = false
        currentBufferIssueReported = false
        lastSeekAtMs = null
        seekCooling = false
    }

    fun onSeekStarted(nowMs: Long) {
        lastSeekAtMs = nowMs
        seekCooling = true
        currentBufferStartedAtMs = null
        currentBufferFromSeek = false
        currentBufferIsStartup = false
        currentBufferIssueReported = false
    }

    fun onPaused() {
        currentBufferStartedAtMs = null
        currentBufferFromSeek = false
        currentBufferIsStartup = false
        currentBufferIssueReported = false
    }

    fun onBuffering(playWhenReady: Boolean, nowMs: Long): PlaybackBufferDecision? {
        if (!playWhenReady) {
            onPaused()
            return null
        }

        if (currentBufferStartedAtMs == null) {
            currentBufferStartedAtMs = nowMs
            currentBufferFromSeek = seekCooling || isWithinSeekGrace(nowMs)
            currentBufferIsStartup = !hasReachedReady
            currentBufferIssueReported = false
        }

        if (seekCooling) return null

        val startedAtMs = currentBufferStartedAtMs ?: return null
        val durationMs = nowMs - startedAtMs
        if (currentBufferIssueReported) return null
        pruneCompletedBuffers(nowMs)
        val reason = when {
            // 起播阈值 5 秒：晚上线路本来就慢，2.5/3.5 秒都会把整排源全跳光，最后一条都播不了。
            // 宁可多等两秒，也别把慢线误杀。
            currentBufferIsStartup && durationMs >= startupBufferThresholdMs -> SlowBufferReason.StartupTooLong
            !currentBufferIsStartup && durationMs >= continuousBufferThresholdMs -> SlowBufferReason.ContinuousBufferTooLong
            !currentBufferFromSeek && completedBuffers.size >= frequentBufferCount -> SlowBufferReason.FrequentBuffering
            !currentBufferFromSeek && completedBuffers.sumOf { it.durationMs } >= cumulativeBufferThresholdMs ->
                SlowBufferReason.CumulativeBufferTooLong
            else -> null
        } ?: return null
        currentBufferIssueReported = true
        return PlaybackBufferDecision(reason)
    }

    fun onReady(playWhenReady: Boolean, nowMs: Long): PlaybackBufferReadyResult {
        val startedAtMs = currentBufferStartedAtMs
        val wasFromSeek = currentBufferFromSeek
        val wasStartup = currentBufferIsStartup
        val issueAlreadyReported = currentBufferIssueReported
        val wasSeekCooling = seekCooling
        currentBufferStartedAtMs = null
        currentBufferFromSeek = false
        currentBufferIsStartup = false
        currentBufferIssueReported = false
        hasReachedReady = true
        seekCooling = false

        if (!playWhenReady) return PlaybackBufferReadyResult()
        if (startedAtMs == null) {
            return PlaybackBufferReadyResult(shouldRecordPlaybackSuccess = true)
        }
        if (issueAlreadyReported) return PlaybackBufferReadyResult()

        if (wasSeekCooling || wasFromSeek) {
            return PlaybackBufferReadyResult(shouldRecordPlaybackSuccess = true)
        }

        val durationMs = nowMs - startedAtMs
        if (wasStartup) {
            return PlaybackBufferReadyResult(shouldRecordPlaybackSuccess = true)
        }

        recordCompletedBuffer(endedAtMs = nowMs, durationMs = durationMs.coerceAtLeast(0L))
        // Do not switch a source that has just recovered. Historical penalties are
        // evaluated only if another buffering interval actually begins.
        return PlaybackBufferReadyResult(shouldRecordPlaybackSuccess = true)
    }

    private fun recordCompletedBuffer(endedAtMs: Long, durationMs: Long) {
        completedBuffers.addLast(CompletedBuffer(endedAtMs = endedAtMs, durationMs = durationMs))
        pruneCompletedBuffers(endedAtMs)
    }

    private fun pruneCompletedBuffers(nowMs: Long) {
        val earliestKeptAtMs = nowMs - frequentBufferWindowMs
        while (completedBuffers.peekFirst()?.endedAtMs?.let { it < earliestKeptAtMs } == true) {
            completedBuffers.removeFirst()
        }
    }

    private fun isWithinSeekGrace(nowMs: Long): Boolean {
        val seekAtMs = lastSeekAtMs ?: return false
        return nowMs - seekAtMs in 0..seekGraceMs
    }

    private data class CompletedBuffer(
        val endedAtMs: Long,
        val durationMs: Long,
    )

    companion object {
        const val DEFAULT_STARTUP_BUFFER_THRESHOLD_MS = 10_000L
        // 8 秒判死太激进：一条慢但还在进数据的线会被当成坏线换掉，
        // 而换线本身又要重新 prepare + seek，观众看到的反而是「卡一下、退两秒」。
        // 和影视仓同一口径：连续缓冲 20 秒才认定这条线真的死了。
        const val DEFAULT_CONTINUOUS_BUFFER_THRESHOLD_MS = 20_000L
        const val DEFAULT_SEEK_GRACE_MS = 3_000L
        const val DEFAULT_FREQUENT_BUFFER_WINDOW_MS = 120_000L
        const val DEFAULT_FREQUENT_BUFFER_COUNT = 5
        const val DEFAULT_CUMULATIVE_BUFFER_THRESHOLD_MS = 25_000L
    }
}
