package com.tvbox.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvbox.app.doorbell.DoorbellBus
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val BANNER_SECONDS = 6

/**
 * 门铃横幅：右上角小卡片、不抢焦点、不接管按键，6 秒后自己消失。
 *
 * 播放页全屏时这层会被播放器的 SurfaceView 盖住，真正让人看见的是 DoorbellAlertActivity
 * 那个独立窗口；这里的样式与它保持一致，避免同一件事出现两种长相。
 */
@Composable
fun DoorbellBannerHost() {
    // 这里故意不用 collectAsStateWithLifecycle：横幅要的是「一到就让用户看见」，
    // 生命周期一旦被判成没到 RESUMED（电视上切后台、播放页下方、系统拉起更新弹窗时都可能出现），
    // 状态流就会暂停收集，消息到了却不画。普通 collectAsState 全程在线。
    val banner by DoorbellBus.banner.collectAsState()
    val current = banner ?: return

    var remaining by remember(current.receivedAtMillis) { mutableIntStateOf(BANNER_SECONDS) }
    LaunchedEffect(current.receivedAtMillis) {
        remaining = BANNER_SECONDS
        while (remaining > 0 && remaining <= BANNER_SECONDS) {
            delay(1_000)
            remaining -= 1
        }
        DoorbellBus.clearBanner(current.receivedAtMillis)
    }

    AnimatedVisibility(
        visible = true,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        val clock = remember(current.receivedAtMillis) {
            SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(current.receivedAtMillis))
        }
        Box(
            Modifier.fillMaxSize().padding(top = 28.dp, end = 36.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                modifier = Modifier.width(300.dp),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xE6161C20),
                contentColor = Color.White,
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                shadowElevation = 8.dp,
            ) {
                Row(
                    Modifier.padding(start = 16.dp, top = 14.dp, end = 20.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    BellBadge()
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            current.event.title,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            current.event.message,
                            fontSize = 13.sp,
                            color = Color(0xFFB9C4CA),
                            maxLines = 2,
                        )
                        Text(
                            buildString {
                                append(current.event.device)
                                append(" · ")
                                append(clock)
                                if (current.repeatCount > 1) append(" · 第 ${current.repeatCount} 次")
                                if (current.muteReason.isNotBlank()) {
                                    append(" · 未出声：")
                                    append(current.muteReason)
                                }
                            },
                            fontSize = 11.sp,
                            color = Color(0xFF7C878E),
                        )
                    }
                }
            }
        }
    }
}

/** 绿色圆底 + 铃铛，纯 Path 绘制，和独立窗口那版同款，不依赖 emoji 字体。 */
@Composable
private fun BellBadge() {
    Canvas(Modifier.size(34.dp)) {
        val r = size.minDimension / 2f
        drawCircle(Color(0x334ADE80), radius = r, center = Offset(size.width / 2f, size.height / 2f))
        val s = size.minDimension / 24f
        val dx = (size.width - 24f * s) / 2f
        val dy = (size.height - 24f * s) / 2f
        val p = Path().apply {
            moveTo(dx + 12f * s, dy + 4.2f * s)
            cubicTo(dx + 8.9f * s, dy + 4.2f * s, dx + 6.6f * s, dy + 6.8f * s, dx + 6.6f * s, dy + 10.2f * s)
            lineTo(dx + 6.6f * s, dy + 13.6f * s)
            lineTo(dx + 4.7f * s, dy + 16.2f * s)
            lineTo(dx + 19.3f * s, dy + 16.2f * s)
            lineTo(dx + 17.4f * s, dy + 13.6f * s)
            lineTo(dx + 17.4f * s, dy + 10.2f * s)
            cubicTo(dx + 17.4f * s, dy + 6.8f * s, dx + 15.1f * s, dy + 4.2f * s, dx + 12f * s, dy + 4.2f * s)
            close()
        }
        drawPath(p, Color(0xFF9FF0C4))
        drawCircle(Color(0xFF9FF0C4), radius = 1.5f * s, center = Offset(dx + 12f * s, dy + 18.6f * s))
    }
}