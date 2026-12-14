package com.tvbox.app.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import com.tvbox.app.data.DanmakuRepository

/**
 * 弹幕层：盖在播放画面上，只画滚动弹幕（B 站绝大多数都是这种）。
 *
 * 位置直接读播放器的 currentPosition，不用外层那个半秒刷一次的进度状态，
 * 否则弹幕会一顿一顿。每帧只重绘这一层 Canvas，不牵动整页重组。
 */
@Composable
internal fun DanmakuOverlay(
    player: ExoPlayer,
    items: List<DanmakuRepository.Item>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val density = LocalDensity.current
    var tick by remember { mutableLongStateOf(0L) }
    val live = remember { ArrayList<Live>() }
    val laneFreeAt = remember { LongArray(LANE_COUNT) { 0L } }
    var cursor = 0

    val fontSizePx = with(density) { 20.sp.toPx() }
    val lineHeightPx = with(density) { 30.dp.toPx() }
    val topOffsetPx = with(density) { 10.dp.toPx() }
    val textPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT,
                android.graphics.Typeface.BOLD,
            )
        }
    }

    LaunchedEffect(items) {
        cursor = 0
        live.clear()
        java.util.Arrays.fill(laneFreeAt, 0L)
        while (true) {
            withFrameNanos { frameTime ->
                val positionMs = player.currentPosition
                // 往回拖进度：游标和屏上的都清掉重来
                if (cursor > 0 && items[cursor - 1].timeMs > positionMs + 2_000) {
                    cursor = items.indexOfFirst { it.timeMs >= positionMs }.let { if (it < 0) items.size else it }
                    live.clear()
                    java.util.Arrays.fill(laneFreeAt, 0L)
                }
                while (cursor < items.size && items[cursor].timeMs <= positionMs) {
                    val item = items[cursor]
                    // 只补最近 1.5 秒内该出现的，跳进度后不会一下糊满屏
                    if (positionMs - item.timeMs < 1_500) {
                        live.add(Live(item, positionMs, pickLane(laneFreeAt, item.timeMs), lineHeightPx, topOffsetPx))
                    }
                    cursor++
                }
                live.removeAll { positionMs - it.startMs > DURATION_MS.toLong() }
                tick = frameTime
            }
        }
    }

    Canvas(modifier.fillMaxSize()) {
        if (tick == Long.MIN_VALUE) return@Canvas
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        val positionMs = player.currentPosition
        val maxLanes = ((height * 0.66f) / lineHeightPx).toInt().coerceAtLeast(1)
        live.forEach { entry ->
            if (entry.lane >= maxLanes) return@forEach
            val elapsed = (positionMs - entry.startMs).coerceAtLeast(0)
            val progress = (elapsed.toFloat() / DURATION_MS).coerceIn(0f, 1f)
            textPaint.textSize = fontSizePx
            val textWidth = textPaint.measureText(entry.text)
            val x = width - progress * (width + textWidth)
            val y = entry.topOffsetPx + lineHeightPx * entry.lane + lineHeightPx * 0.8f

            textPaint.style = Paint.Style.STROKE
            textPaint.strokeWidth = 3.5f
            textPaint.color = android.graphics.Color.argb(190, 0, 0, 0)
            drawContext.canvas.nativeCanvas.drawText(entry.text, x, y, textPaint)

            textPaint.style = Paint.Style.FILL
            textPaint.color = entry.color
            drawContext.canvas.nativeCanvas.drawText(entry.text, x, y, textPaint)
        }
    }
}

private const val DURATION_MS = 9_000f
private const val LANE_COUNT = 12

/** 同一条轨道上前后两条至少隔 1.8 秒，不然会追尾叠在一起。 */
private fun pickLane(laneFreeAt: LongArray, timeMs: Long): Int {
    var best = 0
    var bestFree = Long.MAX_VALUE
    for (index in laneFreeAt.indices) {
        if (laneFreeAt[index] <= timeMs) {
            laneFreeAt[index] = timeMs + 1_800L
            return index
        }
        if (laneFreeAt[index] < bestFree) {
            bestFree = laneFreeAt[index]
            best = index
        }
    }
    laneFreeAt[best] = timeMs + 1_800L
    return best
}

private class Live(
    item: DanmakuRepository.Item,
    val startMs: Long,
    val lane: Int,
    val lineHeightPx: Float,
    val topOffsetPx: Float,
) {
    val text: String = item.text
    val color: Int =
        if (item.color == 0xFFFFFF) android.graphics.Color.WHITE
        else (0xFF000000.toInt() or (item.color and 0xFFFFFF))
}
