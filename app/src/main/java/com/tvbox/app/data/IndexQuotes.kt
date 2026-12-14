package com.tvbox.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * 首页 / 播放页右下角 LED 读数带的行情来源。
 *
 * 以前固定是三大指数（上证 / 深证 / 创业板），现在改成用户在设置里自己填 1~4 只股票，
 * 显示「简称 + 现价 + 当日涨跌幅」。走腾讯行情公开接口，返回 GBK：
 * v_sh600519="1~贵州茅台~600519~1712.00~1690.00~...~20261202150000~...";
 * 用 现价 与 昨收 自己算涨幅，避免字段位移；第 30 项是行情时间，
 * 用它判断「今天到底有没有开过市」（周末 / 节假日日期对不上就整段不显示）。
 */
object IndexQuotes {

    /** LED 读数带最多放 4 只。 */
    const val MAX_LED_STOCKS = 4

    data class Quote(
        val code: String,
        val label: String,
        val price: Double,
        val changePct: Double,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private val UA =
        "Mozilla/5.0 (Linux; Android 14; MiTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val dayFormat = DateTimeFormatter.ofPattern("yyyyMMdd")

    /**
     * 把用户输入的代码补成腾讯行情的写法：`600519` → `sh600519`，
     * `000001` → `sz000001`，`430047` → `bj430047`。已经带前缀的原样保留。
     */
    fun normalizeCode(raw: String): String? {
        val text = raw.trim().lowercase().replace(" ", "")
        if (text.isEmpty()) return null
        val digits = text.filter { it.isDigit() }
        if (digits.length != 6) return null
        return when {
            text.startsWith("sh") || text.startsWith("sz") || text.startsWith("bj") -> text.take(2) + digits
            digits.startsWith("6") || digits.startsWith("9") -> "sh$digits"
            digits.startsWith("0") || digits.startsWith("3") -> "sz$digits"
            digits.startsWith("4") || digits.startsWith("8") -> "bj$digits"
            else -> "sh$digits"
        }
    }

    /** 拉一次用户配置的股票；休市（行情日期不是今天）时返回空列表。 */
    suspend fun fetch(rawCodes: List<String>): List<Quote> = withContext(Dispatchers.IO) {
        val codes = rawCodes.mapNotNull { normalizeCode(it) }.distinct().take(MAX_LED_STOCKS)
        if (codes.isEmpty()) return@withContext emptyList()

        val url = "https://qt.gtimg.cn/q=" + codes.joinToString(",")
        val body = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", "https://gu.qq.com/")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                String(response.body?.bytes() ?: ByteArray(0), Charset.forName("GBK"))
            }
        }.getOrNull() ?: return@withContext emptyList()

        val today = LocalDate.now().format(dayFormat)
        val quotes = mutableListOf<Quote>()
        var tradedToday = false

        body.lineSequence().forEach { line ->
            val start = line.indexOf('"')
            val end = line.lastIndexOf('"')
            if (start < 0 || end <= start) return@forEach
            val parts = line.substring(start + 1, end).split("~")
            if (parts.size < 33) return@forEach
            val name = parts[1].trim()
            val price = parts[3].toDoubleOrNull() ?: return@forEach
            val prev = parts[4].toDoubleOrNull() ?: 0.0
            if (price <= 0.0) return@forEach
            val stamp = parts[30]
            if (stamp.length >= 8 && stamp.substring(0, 8) == today) tradedToday = true
            val pct = if (prev > 0.0) (price - prev) / prev * 100.0 else 0.0
            quotes += Quote(
                code = parts[2].ifBlank { name },
                label = name.ifBlank { parts[2] },
                price = price,
                changePct = pct,
            )
        }

        if (!tradedToday) emptyList() else quotes
    }

    /** 是否处在需要高频刷新的时段（含集合竞价与尾盘），其余时间慢慢刷就够了。 */
    fun isTradingWindow(): Boolean {
        val now = java.time.LocalTime.now()
        val morning = now >= java.time.LocalTime.of(9, 10) && now <= java.time.LocalTime.of(11, 33)
        val afternoon = now >= java.time.LocalTime.of(12, 57) && now <= java.time.LocalTime.of(15, 5)
        return morning || afternoon
    }
}
