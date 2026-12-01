package com.tvbox.app.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 更新源镜像调度。
 *
 * 设计目标：
 * 1. manifest（版本清单）与 apk 各自有一组候选地址，GitHub 直连排在第一位。
 * 2. 直连不通时自动落到国内镜像，不需要用户手动干预。
 * 3. APK 下载前先对候选地址做首字节测速，挑最快的那个，避免"能连但极慢"。
 */
object UpdateMirrors {

    private const val OWNER = "shileyuan2"
    private const val REPO = "yunuo-tv-app"
    private const val TAG = "YuNuoUpdate"

    private const val RAW_PATH = "$OWNER/$REPO/main/update.json"

    /**
     * 版本清单候选。实测（2026-12）ghproxy.net 已失效，换用 ghfast.top。
     * 顺序仅为展示，实际是并发探测取最快。
     */
    val manifestUrls: List<String> = listOf(
        "https://raw.githubusercontent.com/$RAW_PATH",
        "https://cdn.jsdelivr.net/gh/$OWNER/$REPO@main/update.json",
        "https://gh-proxy.com/https://raw.githubusercontent.com/$RAW_PATH",
        "https://ghfast.top/https://raw.githubusercontent.com/$RAW_PATH",
    )

    /**
     * 为同一份 APK 生成候选下载地址。GitHub Release 资产无法走 jsdelivr，
     * 只能用 gh-proxy / ghfast 这类前缀代理。
     */
    fun apkCandidates(apkUrl: String): List<String> {
        if (apkUrl.isBlank()) return emptyList()
        val list = mutableListOf(apkUrl)
        if (apkUrl.contains("github.com") || apkUrl.contains("githubusercontent.com")) {
            list += "https://gh-proxy.com/$apkUrl"
            list += "https://ghfast.top/$apkUrl"
        }
        // 已经是镜像地址时不重复套壳
        if (apkUrl.startsWith("https://gh-proxy.com/") || apkUrl.startsWith("https://ghfast.top/")) {
            return listOf(apkUrl)
        }
        return list.distinct()
    }

    /**
     * 并发探测候选地址的首字节耗时，返回最快且可用的地址。
     * 全部失败时退回列表第一个，让后续下载流程给出明确错误。
     */
    suspend fun pickFastest(
        urls: List<String>,
        client: OkHttpClient,
        timeoutMs: Long = 4000L,
    ): String = withContext(Dispatchers.IO) {
        if (urls.size <= 1) return@withContext urls.firstOrNull().orEmpty()
        val probe = client.newBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val results = coroutineScope {
            urls.map { url ->
                async {
                    val started = System.currentTimeMillis()
                    val ok = withTimeoutOrNull(timeoutMs) {
                        try {
                            val request = Request.Builder()
                                .url(url)
                                .header("Range", "bytes=0-65535")
                                .header("User-Agent", USER_AGENT)
                                .build()
                            probe.newCall(request).execute().use { response ->
                                response.body.byteStream().read(ByteArray(1024))
                                response.isSuccessful || response.code == 206
                            }
                        } catch (t: Throwable) {
                            false
                        }
                    } ?: false
                    Triple(url, ok, System.currentTimeMillis() - started)
                }
            }.awaitAll()
        }
        val reachable = results.filter { it.second }.sortedBy { it.third }
        results.forEach { Log.i(TAG, "probe ${it.first} ok=${it.second} ${it.third}ms") }
        reachable.firstOrNull()?.first ?: urls.first()
    }

    /**
     * 并发探测清单地址，返回最先拿到有效清单的那一个。
     *
     * 早期实现是 for 循环顺序请求。问题在于 OkHttp 的 execute() 是阻塞调用，
     * 协程的 withTimeoutOrNull 打断不了它，raw.githubusercontent.com 在国内电视上
     * 会一直卡到 connectTimeout 才返回，四个地址串起来最坏一分钟没有反馈，
     * 用户体感就是"点了没用"。这里改成并发 + 独立短超时客户端，最多等 5 秒。
     */
    suspend fun pickReachableManifest(client: OkHttpClient): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val probe = client.newBuilder()
                .connectTimeout(3500, TimeUnit.MILLISECONDS)
                .readTimeout(3500, TimeUnit.MILLISECONDS)
                .callTimeout(5000, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
            coroutineScope {
                val jobs = manifestUrls.map { url ->
                    async {
                        val started = System.currentTimeMillis()
                        val body = try {
                            val request = Request.Builder()
                                .url(url)
                                .header("Cache-Control", "no-cache")
                                .header("User-Agent", USER_AGENT)
                                .build()
                            probe.newCall(request).execute().use { response ->
                                if (response.isSuccessful) response.body.string() else null
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "manifest fail $url")
                            null
                        }
                        Log.i(TAG, "manifest probe $url cost=${System.currentTimeMillis() - started}ms")
                        body?.takeIf { it.isNotBlank() && it.contains("versionCode") }?.let { url to it }
                    }
                }
                // 全部并发跑，都有 5 秒硬上限。
                // 不能只取第一个成功的：raw / gh-proxy 这类通道有 CDN 缓存，
                // 刚发版时会返回上一版清单，导致用户看到"已是最新"。
                // 所以把所有成功结果按 versionCode 取最大。
                val hits = jobs.awaitAll()
                jobs.forEach { job -> job.cancel() }
                hits.filterNotNull()
                    .maxByOrNull { manifestVersionCode(it.second) }
                    ?.also { Log.i(TAG, "manifest hit ${it.first} code=${manifestVersionCode(it.second)}") }
            }
        }

    /** 从清单文本里提取 versionCode，用于在多镜像结果里挑最新的那份。 */
    private fun manifestVersionCode(raw: String): Long =
        Regex("\"versionCode\"\\s*:\\s*(\\d+)").find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private const val USER_AGENT = "YuNuoTV-Android"
}
