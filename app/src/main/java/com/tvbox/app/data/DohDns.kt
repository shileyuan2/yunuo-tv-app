package com.tvbox.app.data

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 家庭宽带的运营商 DNS 经常把影视采集站的域名解析到假地址（污染），
 * 结果就是所有源在电视上都超时，而在机房服务器上一切正常。
 * 这里先用阿里 / 腾讯的 DNS over HTTPS 解析，解析不出来再退回系统 DNS。
 */
object DohDns : Dns {

    /** 最近一次解析走的哪条路：doh 或 system，诊断时印到屏幕上。 */
    @Volatile
    var lastMode: String = "system"
        private set

    /** 解析结果带 TTL：采集站换 CDN 很勤，缓存永不过期就会一直连到已经不用的老 IP（连得上但很慢）。 */
    private data class Entry(val ips: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L

    /** 复用同一个线程池：原来每次 lookup 都 new 一个池，电视上解析几十个域名就是在反复造线程。 */
    private val pool: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(2)
    }

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // DoH 服务器本身必须用系统 DNS，否则会自己调自己
            .dns(Dns.SYSTEM)
            // DoH 只是防污染的手段，绝不能拖慢起播：1.5 秒拿不到就立刻退回系统 DNS。
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .callTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        cache[hostname]?.let { entry ->
            if (entry.expiresAt > now) return entry.ips
            cache.remove(hostname)
        }
        val resolved = runCatching { resolveFast(hostname) }.getOrNull()
        if (!resolved.isNullOrEmpty()) {
            cache[hostname] = Entry(resolved, now + CACHE_TTL_MS)
            lastMode = "doh"
            DiagLog.add("DNS doh $hostname -> ${resolved.joinToString(",") { it.hostAddress ?: "?" }}")
            return resolved
        }
        lastMode = "system"
        val system = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse {
            DiagLog.add("DNS system FAIL $hostname ${it::class.java.simpleName}")
            throw it
        }
        DiagLog.add("DNS system $hostname -> ${system.joinToString(",") { it.hostAddress ?: "?" }}")
        return system
    }

    /**
     * 两个 DoH 端点并行问，取最先回来的那个，总预算 1.2 秒。
     * 原来是串行「问阿里 5 秒、再问腾讯 5 秒」，晚高峰两条都卡时，
     * 光 DNS 就能让起播多等十几秒——影视仓直接走系统 DNS 所以看着快。
     */
    private fun resolveFast(hostname: String): List<InetAddress> {
        val endpoints = listOf(
            "https://dns.alidns.com/resolve?name=$hostname&type=A",
            "https://doh.pub/dns-query?name=$hostname&type=A",
        )
        val completion = java.util.concurrent.ExecutorCompletionService<List<InetAddress>>(pool)
        endpoints.forEach { url -> completion.submit(java.util.concurrent.Callable { resolveOne(url) }) }
        val deadline = System.currentTimeMillis() + 1_200L
        repeat(endpoints.size) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return emptyList()
            val done = completion.poll(left, TimeUnit.MILLISECONDS) ?: return emptyList()
            val ips = runCatching { done.get() }.getOrNull()
            if (!ips.isNullOrEmpty()) return ips
        }
        return emptyList()
    }

    private fun resolveOne(url: String): List<InetAddress> {
        val body = runCatching {
            dohClient.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build(),
            ).execute().use { it.body?.string() }
        }.getOrNull() ?: return emptyList()
        return parseAnswerIps(body).mapNotNull { ip ->
            runCatching { InetAddress.getByName(ip) }.getOrNull()
        }
    }

    private fun parseAnswerIps(body: String): List<String> {
        val answers = runCatching { JSONObject(body).optJSONArray("Answer") }.getOrNull() ?: return emptyList()
        return (0 until answers.length()).mapNotNull { index ->
            val item = answers.optJSONObject(index) ?: return@mapNotNull null
            if (item.optInt("type") != 1) return@mapNotNull null
            item.optString("data").takeIf { it.isNotBlank() }
        }
    }

    /** 强制清掉缓存，用户点「重新加载」时用。 */
    fun clearCache() = cache.clear()
}
