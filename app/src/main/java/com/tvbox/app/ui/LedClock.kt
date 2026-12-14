package com.tvbox.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import java.time.LocalTime

/**
 * 首页右下角的 LED 数码管时钟。
 *
 * 七段全部自己画（圆角段 + 一层模糊光晕），不是字体，所以缩放不失真。
 * 只点亮当前时间对应的段，熄灭的段留一点极淡的底，形成"玻璃面板"的通透感；
 * 不加任何边框和底板，直接浮在剧照上。
 */
@Composable
internal fun LedClock(modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalTime.now()
            val wait = 1000L - (System.currentTimeMillis() % 1000L)
            kotlinx.coroutines.delay(wait.coerceAtLeast(120L))
        }
    }
    val hh = "%02d".format(now.hour)
    val mm = "%02d".format(now.minute)
    val ss = "%02d".format(now.second)
    val colonOn = now.second % 2 == 0

    Canvas(modifier) {
        val h = size.height
        if (h <= 0f) return@Canvas
        // 秒比时:分小一号（0.66 倍），底边对齐：既加上了秒，又不让整块变宽太多、不抢主数字。
        val sh = h * 0.66f
        val t = h * 0.105f
        val dw = h * 0.54f
        val gap = h * 0.13f
        val cw = h * 0.15f
        val st = sh * 0.105f
        val sdw = sh * 0.54f
        val sg = sh * 0.13f
        val scw = sh * 0.15f
        val totalW = dw * 2 + gap + cw + gap + dw * 2 + gap + scw + sg + sdw * 2
        var x = (size.width - totalW) / 2f
        if (x < 0f) x = 0f

        val lit = Path()
        val dim = Path()

        listOf(hh[0], hh[1]).forEach { ch ->
            buildDigit(lit, dim, ch - '0', x, 0f, dw, h, t)
            x += dw + gap
        }
        // 冒号：两颗圆点，秒针偶数亮，形成呼吸感
        if (colonOn) {
            val r = t * 0.62f
            val cx = x + cw / 2f
            lit.addOval(androidx.compose.ui.geometry.Rect(cx - r, h * 0.32f - r, cx + r, h * 0.32f + r))
            lit.addOval(androidx.compose.ui.geometry.Rect(cx - r, h * 0.68f - r, cx + r, h * 0.68f + r))
        }
        x += cw + gap
        listOf(mm[0], mm[1]).forEach { ch ->
            buildDigit(lit, dim, ch - '0', x, 0f, dw, h, t)
            x += dw + gap
        }
        // 秒前的第二个冒号，跟着秒一起缩小
        if (colonOn) {
            val r = st * 0.62f
            val cx = x + scw / 2f
            lit.addOval(androidx.compose.ui.geometry.Rect(cx - r, h - sh * 0.68f - r, cx + r, h - sh * 0.68f + r))
            lit.addOval(androidx.compose.ui.geometry.Rect(cx - r, h - sh * 0.32f - r, cx + r, h - sh * 0.32f + r))
        }
        x += scw + sg
        listOf(ss[0], ss[1]).forEach { ch ->
            buildDigit(lit, dim, ch - '0', x, h - sh, sdw, sh, st)
            x += sdw + sg
        }

        // 一层模糊绿光：让数字像真的在发光，而不是贴上去的白字
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
                color = 0xFF1ED760.toInt()
                alpha = 64
                maskFilter = android.graphics.BlurMaskFilter(h * 0.11f, android.graphics.BlurMaskFilter.Blur.NORMAL)
            }
            canvas.nativeCanvas.drawPath(lit.asAndroidPath(), paint)
        }
        // 熄灭的段：极淡，透出"玻璃面板"的层次
        drawPath(dim, Color.White.copy(alpha = 0.06f))
        // 点亮的段：冷白偏绿，微微透明
        drawPath(lit, Color(0xFFEAFFF4).copy(alpha = 0.93f))
    }
}

/** 七段映射：a 上 / b 右上 / c 右下 / d 下 / e 左下 / f 左上 / g 中。 */
internal val SEGMENTS: Map<Int, String> = mapOf(
    0 to "abcdef",
    1 to "bc",
    2 to "abged",
    3 to "abgcd",
    4 to "fgbc",
    5 to "afgcd",
    6 to "afgecd",
    7 to "abc",
    8 to "abcdefg",
    9 to "abcdfg",
)

internal fun buildDigit(
    lit: Path,
    dim: Path,
    digit: Int,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    t: Float,
) {
    val on = SEGMENTS[digit] ?: ""
    val r = t / 2f
    fun hSeg(key: Char, top: Float, left: Float, len: Float) {
        val target = if (on.contains(key)) lit else dim
        target.addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                androidx.compose.ui.geometry.Rect(left, top, left + len, top + t), r, r,
            ),
        )
    }
    fun vSeg(key: Char, left: Float, top: Float, len: Float) {
        val target = if (on.contains(key)) lit else dim
        target.addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                androidx.compose.ui.geometry.Rect(left, top, left + t, top + len), r, r,
            ),
        )
    }
    val padX = t * 0.55f
    val padY = t * 0.55f
    hSeg('a', y, x + padX, w - padX * 2)
    hSeg('g', y + h / 2f - t / 2f, x + padX, w - padX * 2)
    hSeg('d', y + h - t, x + padX, w - padX * 2)
    vSeg('f', x, y + padY, h / 2f - t - padY * 0.6f)
    vSeg('b', x + w - t, y + padY, h / 2f - t - padY * 0.6f)
    vSeg('e', x, y + h / 2f + padY * 0.6f, h / 2f - t - padY * 0.6f)
    vSeg('c', x + w - t, y + h / 2f + padY * 0.6f, h / 2f - t - padY * 0.6f)
}
