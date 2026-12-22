package com.tvbox.app.data

import com.tvbox.app.TvBoxApplication
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Interceptor
import okhttp3.Response

/**
 * 播放请求的 User-Agent 自适应。
 *
 * 实测（同一台电视、同一分片、同一分钟，两个文件 8 倍差）：
 *   UA = Chrome 浏览器      → 6,096 B/s，首字节 6.08s
 *   UA = ExoPlayerLib/1.10.1 → 46,998 B/s，首字节 1.98s
 *   UA = okhttp/3.12.13      → 26,559 B/s
 * 采集站 CDN 普遍对"浏览器 UA"做限速（防盗链/防爬），对播放器 UA 放行。
 * 我们之前给播放链路统一挂浏览器 UA，等于自己把自己限速了 ——
 * 这就是"同一路源，影视仓秒播、我们只有一两百 KB/s"最直接的一条原因。
 *
 * 但反过来，也有站点只认浏览器 UA（不带就 403 或回一个 HTML 页面），
 * 所以这里做成：默认用播放器 UA，一旦这个站的响应不正常，就换浏览器 UA 重试一次，
 * 并按 host 记住 6 小时。两个方向都不丢。
 */
class MediaUaInterceptor : Interceptor {

    companion object {
        /** 播放器身份，采集站 CDN 上实测最快。 */
        const val PLAYER_UA = "ExoPlayerLib/1.10.1"

        /** 哪些 host 必须用浏览器 UA（近期验证过）。 */
        private val browserHosts = ConcurrentHashMap<String, Long>()
        private const val BROWSER_MEMORY_MS = 6 * 60 * 60 * 1000L

        fun uaFor(host: String): String {
            val stampedAt = browserHosts[host]
            return if (stampedAt != null && System.currentTimeMillis() - stampedAt < BROWSER_MEMORY_MS) {
                TvBoxApplication.BROWSER_UA
            } else {
                PLAYER_UA
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host.lowercase()
        val firstUa = uaFor(host)
        val first = chain.proceed(request.newBuilder().header("User-Agent", firstUa).build())
        if (first.isSuccessful && !looksLikeHtml(first)) return first
        if (firstUa == TvBoxApplication.BROWSER_UA) return first

        // 播放器 UA 被拒（403 / HTML 提示页）：换浏览器 UA 再来一次，并记住这个站。
        runCatching { first.close() }
        val retry = chain.proceed(
            request.newBuilder().header("User-Agent", TvBoxApplication.BROWSER_UA).build(),
        )
        if (retry.isSuccessful && !looksLikeHtml(retry)) {
            browserHosts[host] = System.currentTimeMillis()
            DiagLog.add("媒体UA 该站只认浏览器UA，已切换 host=$host")
        }
        return retry
    }

    private fun looksLikeHtml(response: Response): Boolean {
        val contentType = response.body?.contentType()?.toString().orEmpty()
        return contentType.startsWith("text/html")
    }
}
