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
    /**
     * 带 cache-bust 的清单候选。
     *
     * 关键：raw/gh-proxy/ghfast 都有 CDN 缓存，刚发版时它们会返回上一版清单，
     * 用户点「检查更新」看到的是「已是最新」，实际新包早就发了。
     * 每 30 秒换一个时间戳查询参数，绕开这一层缓存。
     */
    /**
     * 家里 NAS 私有更新服务器（apphub）的清单地址。
     * 主用公网 DDNS 域名（家里、外面都能连），内网地址只做兜底：
     * 万一 DDNS 域名解析异常，在家仍能直接走局域网。
     */
    const val NAS_MANIFEST_URL = "http://2kh4790031.wicp.vip:8090/yunuo/latest.json"
    const val NAS_MANIFEST_URL_LAN = "http://192.168.1.105:8090/yunuo/latest.json"

    fun manifestUrls(bust: Long = System.currentTimeMillis() / 30_000L): List<String> = listOf(
        NAS_MANIFEST_URL + "?t=$bust",
        NAS_MANIFEST_URL_LAN + "?t=$bust",
        "https://raw.githubusercontent.com/$RAW_PATH?t=$bust",
        "https://ghfast.top/https://raw.githubusercontent.com/$RAW_PATH?t=$bust",
        "https://gh-proxy.com/https://raw.githubusercontent.com/$RAW_PATH?t=$bust",
        "https://cdn.jsdelivr.net/gh/$OWNER/$REPO@main/update.json?t=$bust",
    )

    /** 兼容旧调用点。 */
    val manifestUrls: List<String> get() = manifestUrls()

    /**
     * 为同一份 APK 生成候选下载地址。GitHub Release 资产无法走 jsdelivr，
     * 只能用 gh-proxy / ghfast 这类前缀代理。
     */
    fun apkCandidates(apkUrl: String): List<String> {
        if (apkUrl.isBlank()) return emptyList()
        val out = mutableListOf(apkUrl)
        val tag = Regex("(v[0-9]+\\.[0-9]+\\.[0-9]+)").find(apkUrl)?.value
        // GitHub 系地址都可以套一层国内代理
        if ((apkUrl.contains("github.com") || apkUrl.contains("githubusercontent.com")) &&
            !apkUrl.startsWith("https://ghfast.top/") && !apkUrl.startsWith("https://gh-proxy.com/")
        ) {
            out += "https://ghfast.top/$apkUrl"
            out += "https://gh-proxy.com/$apkUrl"
        }
        // 仓库里同 tag 的 apk 副本：jsdelivr 与 raw 各一条，谁的线路通就用谁。
        if (tag != null) {
            out += "https://cdn.jsdelivr.net/gh/$OWNER/$REPO@$tag/apk/yunotv.apk"
            out += "https://raw.githubusercontent.com/$OWNER/$REPO/$tag/apk/yunotv.apk"
        }
        return out.distinct()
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
     * 把所有候选按测速结果排序，可用的在前，失败的垫底。
     *
     * 下载器需要整份列表而不是「最快的一个」：镜像会在下载途中失效，
     * 只给一个地址的话失败就只能报错，用户看到的是「系统错误 404」。
     */
    suspend fun rankCandidates(
        urls: List<String>,
        client: OkHttpClient,
        timeoutMs: Long = 6000L,
    ): List<String> = withContext(Dispatchers.IO) {
        if (urls.size <= 1) return@withContext urls
        val probe = client.newBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .callTimeout(7000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        // 采样 256KB 计时，算真实吞吐（KB/s）。只看首字节会把"能连但被限速"
        // 的地址排到第一，用户看到的就是进度条一格一格地爬。
        val sample = 256 * 1024
        val results = coroutineScope {
            urls.map { url ->
                async {
                    val speed = withTimeoutOrNull(timeoutMs) {
                        try {
                            val request = Request.Builder()
                                .url(url)
                                .header("Range", "bytes=0-${sample - 1}")
                                .header("User-Agent", USER_AGENT)
                                .build()
                            probe.newCall(request).execute().use { response ->
                                val ok = response.isSuccessful || response.code == 206
                                if (!ok) return@use 0L
                                val startedNs = System.nanoTime()
                                val buffer = ByteArray(64 * 1024)
                                var read = 0
                                response.body.byteStream().use { input ->
                                    while (read < sample) {
                                        val n = input.read(buffer, 0, minOf(buffer.size, sample - read))
                                        if (n < 0) break
                                        read += n
                                    }
                                }
                                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1)
                                if (read <= 0) 0L else read.toLong() * 1000L / elapsedMs
                            }
                        } catch (t: Throwable) {
                            0L
                        }
                    } ?: 0L
                    speed to url
                }
            }.awaitAll()
        }
        results.forEach { Log.i(TAG, "rank ${it.second} ${it.first / 1024}KB/s") }
        val healthy = results.filter { it.first > 0 }.sortedByDescending { it.first }.map { it.second }
        val unhealthy = results.filter { it.first <= 0 }.map { it.second }
        (healthy + unhealthy).distinct()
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
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .callTimeout(3500, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
            coroutineScope {
                val jobs = manifestUrls().map { url ->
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
                        val cost = System.currentTimeMillis() - started
                        body?.takeIf { it.isNotBlank() && it.contains("versionCode") }
                            ?.let { ManifestHit(url, normalizeManifest(it), cost) }
                    }
                }
                // 全部并发跑，都有 5 秒硬上限。
                // 不能只取第一个成功的：raw / gh-proxy 这类通道有 CDN 缓存，
                // 刚发版时会返回上一版清单，导致用户看到"已是最新"。
                // 所以先按 versionCode 取最大；版本号相同时（NAS 与 GitHub 已对齐）
                // 取响应最快的那条，实现"谁先回来用谁"。
                val hits = jobs.awaitAll()
                jobs.forEach { job -> job.cancel() }
                hits.filterNotNull()
                    .sortedWith(
                        compareByDescending<ManifestHit> { manifestVersionCode(it.body) }
                            .thenBy { it.costMs },
                    )
                    .firstOrNull()
                    ?.also { hit ->
                        Log.i(TAG, "manifest hit ${hit.url} code=${manifestVersionCode(hit.body)} cost=${hit.costMs}ms")
                    }
                    ?.let { it.url to it.body }
            }
        }

    /** 并发探测结果：来源地址、归一化后的清单、耗时。 */
    private data class ManifestHit(val url: String, val body: String, val costMs: Long)

    /**
     * 把家里 NAS apphub 的清单格式（appName/url/size/notes/releaseAt）
     * 归一化成 App 一直在用的 GitHub 清单格式，两条通道共用同一套解析。
     */
    private fun normalizeManifest(raw: String): String {
        if (raw.contains("\"apkUrl\"")) return raw
        val text = raw.trimStart('\uFEFF').trim()
        if (!text.contains("\"appName\"")) return raw
        fun field(name: String): String =
            Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1).orEmpty()
        val code = manifestVersionCode(text)
        val ver = field("versionName")
        val url = field("url")
        val size = Regex("\"size\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1) ?: "0"
        val notes = field("notes").replace("\\n", "\n")
        val notesJson = notes.split('\n').filter { it.isNotBlank() }
            .joinToString(",") { "\"" + it.replace("\"", "\\\"") + "\"" }
        if (code <= 0L || url.isBlank()) return raw
        return "{\"versionCode\":$code,\"versionName\":\"$ver\",\"apkUrl\":\"$url\"," +
            "\"apkSize\":$size,\"changelog\":[$notesJson]}"
    }

    /** 从清单文本里提取 versionCode，用于在多镜像结果里挑最新的那份。 */
    private fun manifestVersionCode(raw: String): Long =
        Regex("\"versionCode\"\\s*:\\s*(\\d+)").find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

    private const val USER_AGENT = "YuNuoTV-Android"
}
