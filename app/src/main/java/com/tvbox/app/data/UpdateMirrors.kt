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

    /** 版本清单候选：GitHub → jsdelivr → gh-proxy → ghproxy.net */
    val manifestUrls: List<String> = listOf(
        "https://raw.githubusercontent.com/$RAW_PATH",
        "https://cdn.jsdelivr.net/gh/$OWNER/$REPO@main/update.json",
        "https://gh-proxy.com/https://raw.githubusercontent.com/$RAW_PATH",
        "https://ghproxy.net/https://raw.githubusercontent.com/$RAW_PATH",
    )

    /**
     * 为同一份 APK 生成候选下载地址。GitHub Release 资产无法走 jsdelivr，
     * 只能用 gh-proxy / ghproxy.net 这类前缀代理。
     */
    fun apkCandidates(apkUrl: String): List<String> {
        if (apkUrl.isBlank()) return emptyList()
        val list = mutableListOf(apkUrl)
        if (apkUrl.contains("github.com") || apkUrl.contains("githubusercontent.com")) {
            list += "https://gh-proxy.com/$apkUrl"
            list += "https://ghproxy.net/$apkUrl"
        }
        // 已经是镜像地址时不重复套壳
        if (apkUrl.startsWith("https://gh-proxy.com/") || apkUrl.startsWith("https://ghproxy.net/")) {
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

    /** 顺序探测清单地址，返回第一个能解析出内容的地址。 */
    suspend fun pickReachableManifest(client: OkHttpClient): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            for (url in manifestUrls) {
                val body = withTimeoutOrNull(6000L) {
                    try {
                        val request = Request.Builder()
                            .url(url)
                            .header("Cache-Control", "no-cache")
                            .header("User-Agent", USER_AGENT)
                            .build()
                        client.newCall(request).execute().use { response ->
                            if (response.isSuccessful) response.body.string() else null
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "manifest fail $url", t)
                        null
                    }
                }
                if (!body.isNullOrBlank() && body.contains("versionCode")) {
                    Log.i(TAG, "manifest hit $url")
                    return@withContext url to body
                }
            }
            null
        }

    private const val USER_AGENT = "YuNuoTV-Android"
}
