package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.tvbox.app.data.TasteSignalStore
import java.util.Locale

/**
 * 「AI 学到的口味」：把后台默默累出来的行为分数摊开给人看。
 *
 * 只做两件事：让你知道 AI 凭什么这样排片；让判断错的那条能被你一键抹掉。
 * 数据全部来自本机：看完一集 +1，点开就退 -0.6，按「不感兴趣」-3。
 */
@Composable
internal fun TasteProfileDialog(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // 每次清零后 +1，逼两列重新读一遍分数
    var version by remember { mutableIntStateOf(0) }
    val liked = remember(version) { TasteSignalStore.topLiked(8) }
    val disliked = remember(version) { TasteSignalStore.topDisliked(8) }
    val goodColor = Color(0xFF5BE49B)
    val badColor = Color(0xFFFF7B72)

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        containerColor = colors.surface,
        title = {
            Column(Modifier.width(860.dp)) {
                Text("AI 学到的口味", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "这些不是手写的，是看你实际怎么看出来的：一集看到一半以上加分，点开几分钟就退减分，按过「不感兴趣」重扣。觉得哪条判错了，按 OK 就清零。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        },
        text = {
            Row(
                Modifier.width(860.dp).heightIn(max = 320.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("偏爱（排前面）", color = goodColor, style = MaterialTheme.typography.titleSmall)
                    if (liked.isEmpty()) {
                        Text(
                            "还没攒够数据。多看几部，这里就会长出来。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        liked.forEach { (type, score) ->
                            SignalRow(
                                title = type,
                                value = String.format(Locale.CHINA, "+%.0f", score),
                                tint = goodColor,
                                onClear = {
                                    TasteSignalStore.bump(type, -score)
                                    version++
                                },
                            )
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("不爱（压后面）", color = badColor, style = MaterialTheme.typography.titleSmall)
                    if (disliked.isEmpty()) {
                        Text(
                            "暂时没有。你点过「不感兴趣」的类型会出现在这里。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        disliked.forEach { (type, score) ->
                            SignalRow(
                                title = type,
                                value = String.format(Locale.CHINA, "%.0f", score),
                                tint = badColor,
                                onClear = {
                                    TasteSignalStore.bump(type, -score)
                                    version++
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { SettingsActionButton("返回", onDismiss) },
    )
}

@Composable
private fun SignalRow(
    title: String,
    value: String,
    tint: Color,
    onClear: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (focused) colors.surfaceVariant else colors.surface, shape)
            .border(if (focused) 2.dp else 1.dp, if (focused) tint else colors.outlineVariant, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { event ->
                val ok = event.key == Key.DirectionCenter ||
                    event.key == Key.Enter ||
                    event.key == Key.NumPadEnter
                if (ok && event.type == KeyEventType.KeyUp) {
                    onClear()
                    true
                } else {
                    ok
                }
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(value, style = MaterialTheme.typography.bodyMedium, color = tint, fontWeight = FontWeight.Bold)
        }
    }
}
