package com.tvbox.app.data

import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.PagedMovies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun MovieRepository.loadAvailableHomeCatalog(
    startApiLineId: String,
    sourceTimeoutMs: Long = HOME_SOURCE_TIMEOUT_MS,
): PagedMovies? {
    val lines = apiLines.distinctBy { it.id }
    val startIndex = lines.indexOfFirst { it.id == startApiLineId }.coerceAtLeast(0)
    val ordered = lines.drop(startIndex) + lines.take(startIndex)
    // 串行试 22 个源，每个超时 9 秒，最坏要等三分钟，用户只会看到永远转圈。
    // 改成每批 6 个并发，批内谁先拿到内容就用谁。
    // 先走「上次成功过的那个源」：这一步通常 1~3 秒，能把冷启动的首屏提前好几秒。
    HomeSourceMemory.remembered()?.let { remembered ->
        if (lines.any { it.id == remembered }) {
            val fast = try {
                withTimeoutOrNull(FAST_SOURCE_TIMEOUT_MS) { getHomeCatalogMovies(remembered, page = 1) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            if (fast?.movies?.isNotEmpty() == true) {
                lastHomeDiagnostics = "fast=$remembered"
                return fast
            }
        }
    }
    val diag = StringBuilder()
    diag.append("dns=").append(DohDns.lastMode).append("  ")
    lastHomeDiagnostics = ""
    // 批内「谁先拿到谁说了算」：以前要等整批 6 个全部返回（含超时那个），
    // 现在第一个有内容的源一回来立刻返回，其余取消，冷启动能再省好几秒。
    for (batch in ordered.chunked(6)) {
        val hit = firstAvailableInBatch(batch, sourceTimeoutMs)
        if (hit != null) {
            val (line, page) = hit
            lastHomeDiagnostics = diag.append(line.name).append("=ok").toString()
            HomeSourceMemory.remember(line.id)
            return page
        }
        batch.forEach { diag.append(it.name).append("=miss  ") }
    }
    lastHomeDiagnostics = diag.toString().ifBlank { "没有任何源被尝试" }
    return null
}

private suspend fun MovieRepository.firstAvailableInBatch(
    batch: List<ApiLine>,
    timeoutMs: Long,
): Pair<ApiLine, PagedMovies>? = coroutineScope {
    val result = CompletableDeferred<Pair<ApiLine, PagedMovies>>()
    val jobs = batch.map { line ->
        launch {
            try {
                val page = withTimeoutOrNull(timeoutMs) { getHomeCatalogMovies(line.id, page = 1) }
                if (page?.movies?.isNotEmpty() == true && !result.isCompleted) {
                    result.complete(line to page)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 单个源失败不影响同批其他源
            }
        }
    }
    val hit = withTimeoutOrNull(timeoutMs + 500L) { result.await() }
    jobs.forEach { it.cancel() }
    hit
}

/** 最近一次首页取源的逐源结果，直接印到电视上排查用。 */
@Volatile
var lastHomeDiagnostics: String = ""
    private set

// Category 13 is specific to Liangzi. Other sources browse their own recent updates.
internal fun homeCatalogTypeId(apiLineId: String): Int? = if (apiLineId == "liangzi") 13 else null

internal suspend fun MovieRepository.getHomeCategoriesOrNull(apiLineId: String): List<Category>? {
    return tryHomeSource(HOME_SOURCE_TIMEOUT_MS) { getCategories(apiLineId) }
}

private suspend fun <T> tryHomeSource(timeoutMs: Long, request: suspend () -> T): T? {
    return try {
        withTimeoutOrNull(timeoutMs) { request() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

enum class HomeSourceProbeStatus { Available, Timeout, Failed, Empty }

data class HomeSourceProbe(val apiLineId: String, val status: HomeSourceProbeStatus, val elapsedMs: Long? = null)

internal fun MovieRepository.probeHomeSources(
    lines: List<ApiLine>,
    sourceTimeoutMs: Long = HOME_SOURCE_TIMEOUT_MS,
    monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000L },
): Flow<HomeSourceProbe> = channelFlow {
    val semaphore = Semaphore(6)
    for (line in lines.distinctBy { it.id }) {
        launch {
            val result = semaphore.withPermit {
                val started = monotonicMillis()
                try {
                    val page = withTimeoutOrNull(sourceTimeoutMs) { probeHomeCatalog(line.id) }
                    when {
                        page == null -> HomeSourceProbe(line.id, HomeSourceProbeStatus.Timeout)
                        page.movies.isEmpty() -> HomeSourceProbe(line.id, HomeSourceProbeStatus.Empty)
                        else -> HomeSourceProbe(
                            line.id, HomeSourceProbeStatus.Available,
                            (monotonicMillis() - started).coerceAtLeast(0),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    HomeSourceProbe(line.id, HomeSourceProbeStatus.Failed)
                }
            }
            send(result)
        }
    }
}

private const val HOME_SOURCE_TIMEOUT_MS = 9_000L

/** 打「上次成功的源」用更短的超时，慢了就退回全量探测。 */
private const val FAST_SOURCE_TIMEOUT_MS = 2_600L
