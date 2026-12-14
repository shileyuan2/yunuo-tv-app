package com.tvbox.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvbox.app.data.IndexQuotes
import kotlinx.coroutines.delay

private val LedLit = Color(0xFFEAFFF4)
private val LedGlow = Color(0xFF1ED760)
private val IndexUp = Color(0xFFFF5A5A)
private val IndexDown = Color(0xFF2BE38B)
private val IndexLabel = Color(0xB3D7FFE8)

/**
 * 一段七段数码管数字（支持 0-9 和 . , : + -）。
 * 字形与首页时钟完全同源（buildDigit），所以颜色、粗细、圆角、光晕都一致。
 */
@Composable
internal fun LedNumber(
    text: String,
    height: Dp,
    litColor: Color = LedLit,
    glowColor: Color = LedGlow,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val h = with(density) { height.toPx() }
    val t = h * 0.105f
    val digitW = h * 0.54f
    val gap = h * 0.13f

    fun charWidth(c: Char): Float = when (c) {
        '.', ',', ':' -> h * 0.17f
        '+', '-' -> h * 0.36f
        ' ' -> h * 0.20f
        else -> digitW
    }

    var total = 0f
    text.forEachIndexed { index, c ->
        total += charWidth(c)
        if (index != text.lastIndex) total += gap
    }
    val widthDp = with(density) { total.toDp() }

    Canvas(modifier.width(widthDp).height(height)) {
        if (size.height <= 0f) return@Canvas
        val lit = Path()
        val dim = Path()
        var x = 0f
        text.forEach { c ->
            when {
                c.isDigit() -> buildDigit(lit, dim, c - '0', x, 0f, digitW, h, t)
                c == '.' || c == ',' -> {
                    val r = t * 0.60f
                    val cx = x + h * 0.085f
                    lit.addOval(Rect(cx - r, h - t * 1.4f - r, cx + r, h - t * 1.4f + r))
                }
                c == ':' -> {
                    val r = t * 0.62f
                    val cx = x + h * 0.075f
                    lit.addOval(Rect(cx - r, h * 0.32f - r, cx + r, h * 0.32f + r))
                    lit.addOval(Rect(cx - r, h * 0.68f - r, cx + r, h * 0.68f + r))
                }
                c == '-' -> {
                    lit.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            Rect(x, h * 0.5f - t / 2f, x + digitW * 0.66f, h * 0.5f + t / 2f), t / 2f, t / 2f,
                        ),
                    )
                }
                c == '+' -> {
                    lit.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            Rect(x, h * 0.5f - t / 2f, x + digitW * 0.66f, h * 0.5f + t / 2f), t / 2f, t / 2f,
                        ),
                    )
                    lit.addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            Rect(
                                x + digitW * 0.33f - t / 2f, h * 0.22f,
                                x + digitW * 0.33f + t / 2f, h * 0.78f,
                            ),
                            t / 2f, t / 2f,
                        ),
                    )
                }
            }
            x += charWidth(c) + gap
        }

        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
                color = glowColor.toArgbCompat()
                alpha = 64
                maskFilter = android.graphics.BlurMaskFilter(h * 0.22f, android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            canvas.nativeCanvas.drawPath(lit.asAndroidPath(), paint)
        }
        drawPath(dim, Color.White.copy(alpha = 0.05f))
        drawPath(lit, litColor.copy(alpha = 0.94f))
    }
}

private fun Color.toArgbCompat(): Int = android.graphics.Color.argb(
    255,
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)

/**
 * 右下角的 LED 读数带：用户自选股票（简称 + 现价 + 当日涨跌幅）+ 时钟。
 * 开关关掉 / 休市 / 周末时行情整段隐藏，只剩时钟。
 */
@Composable
internal fun LedTicker(
    codes: List<String> = emptyList(),
    visible: Boolean = true,
    clockVisible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // 时钟和行情都关了，就整条读数带都不画。
    if (!clockVisible && (!visible || codes.isEmpty())) return
    var quotes by remember { mutableStateOf<List<IndexQuotes.Quote>>(emptyList()) }
    val key = if (visible) codes.joinToString(",") else ""

    LaunchedEffect(key) {
        if (!visible || codes.isEmpty()) {
            quotes = emptyList()
            return@LaunchedEffect
        }
        while (true) {
            quotes = runCatching { IndexQuotes.fetch(codes) }.getOrDefault(emptyList())
            delay(if (IndexQuotes.isTradingWindow()) 3_000L else 60_000L)
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        quotes.forEach { quote ->
            IndexBlock(quote)
        }
        if (quotes.isNotEmpty() && clockVisible) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(26.dp)
                    .background(Color.White.copy(alpha = 0.16f)),
            )
        }
        if (clockVisible) {
            LedClock(
                modifier = Modifier
                    .width(146.dp)
                    .height(36.dp),
            )
        }
    }
}

@Composable
private fun IndexBlock(quote: IndexQuotes.Quote) {
    val up = quote.changePct >= 0.0
    val tint = if (up) IndexUp else IndexDown
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = quote.label,
            color = IndexLabel,
            fontSize = 9.sp,
            letterSpacing = 0.5.sp,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            LedNumber(
                text = formatIndex(quote.price),
                height = 18.dp,
            )
            Spacer(modifier = Modifier.width(4.dp))
            LedNumber(
                text = (if (up) "+" else "-") + "%.2f".format(kotlin.math.abs(quote.changePct)),
                height = 11.dp,
                litColor = tint,
                glowColor = tint,
            )
            Text(text = "%", color = tint, fontSize = 8.sp)
        }
    }
}

private fun formatIndex(value: Double): String {
    val raw = "%.2f".format(value)
    val dot = raw.indexOf('.')
    val intPart = raw.substring(0, dot)
    val decPart = raw.substring(dot)
    val grouped = intPart.reversed().chunked(3).joinToString(",").reversed()
    return grouped + decPart
}
