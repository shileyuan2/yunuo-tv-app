package com.tvbox.app.data

import android.content.Context
import android.util.Log
import com.tvbox.app.TvBoxApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 片库预热。
 *
 * NAS 做不了这件事：缓存里存的是 Kotlin 模型序列化后的 JSON，键是
 * `categories:<源标识>` / `movies:<源标识>:<页>:<分类>:<关键词>`，NAS 用别的语言
 * 拼不准，拼错 App 会静默回落取网络，等于白做。所以预热由 App 自己在空闲时干：
 * 开机 30 秒后（避开首屏抢带宽），对启用的前 N 个源依次拉「分类」和「首屏列表」，
 * 走 SiteCache 正常写入链路，本地磁盘 + NAS 共享目录同时落盘。
 * 之后不管哪台电视切到这些源，切源那一瞬都是直接读缓存。
 *
 * 频控：6 小时内只跑一次，失败不计入，下次开机再补。
 */
object Prewarm {
    private const val TAG = "Prewarm"
    private const val PREFS = "yunuo_prewarm"
    private const val KEY_LAST = "last_run"
    private const val INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val START_DELAY_MS = 30_000L
    private const val MAX_SOURCES = 8

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)

    fun schedule(repository: MovieRepository) {
        if (!started.compareAndSet(false, true)) return
        if (!SiteCache.isReady) return
        val app = runCatching { TvBoxApplication.instance }.getOrNull() ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(KEY_LAST, 0L) < INTERVAL_MS) return

        scope.launch {
            delay(START_DELAY_MS)
            var ok = 0
            var fail = 0
            val lines = runCatching { repository.apiLines }
                .getOrDefault(emptyList())
                .filter { it.id.isNotBlank() && !it.id.startsWith("conflux:") }
                .take(MAX_SOURCES)

            for (line in lines) {
                val result = runCatching {
                    repository.refreshCategories(line.id)
                    repository.probeHomeCatalog(line.id)
                }
                if (result.isSuccess) ok++ else fail++
            }
            prefs.edit().putLong(KEY_LAST, System.currentTimeMillis()).apply()
            Log.i(TAG, "预热完成 ok=$ok fail=$fail total=${lines.size}")
        }
    }
}
