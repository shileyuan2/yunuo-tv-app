package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tvbox.app.ui.theme.TvColors

/**
 * 「AI 推荐源」：云端侦察器验过的源直接摆在这里，一键导入。
 * 只认能列片、能出播放地址的源——嘴上说 4K 不算数。
 *
 * 遥控器友好：弹窗必须显式给定高度（不能靠 weight 撑），否则列表区会被压成 0；
 * 焦点用 requestPlayerControlFocus 反复重试，避免首帧还没布局就 requestFocus 失败。
 */
@Composable
internal fun AiSourceDialog(state: TvBoxUiState, actions: TvBoxViewModel) {
    val importFocus = remember { FocusRequester() }
    val refreshFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    // 弹窗一出现就把光标落到按钮上，不依赖列表是否已经有数据
    LaunchedEffect(Unit) {
        importFocus.requestPlayerControlFocus()
    }

    Dialog(
        onDismissRequest = actions::closeAiSources,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(
            Modifier
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .widthIn(max = 640.dp)
                .fillMaxWidth(),
        ) {
            // 显式算高度：列表区最多占屏幕 46%，按钮永远在可视范围内
            val listHeight = minOf(300.dp, maxHeight * 0.46f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(TvColors.Surface)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
            ) {
                Text(
                    text = "AI 推荐源",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.aiSourceMessage.ifBlank {
                        if (state.aiSourceLoading) "AI 正在扫源、验能不能播…" else "按下方按钮让 AI 重新扫一次"
                    },
                    color = if (state.aiSourceMessage.startsWith("✅")) TvColors.Accent else TvColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp, max = listHeight),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(state.aiSourceCandidates) { candidate ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(9.dp))
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = candidate.name.ifBlank { candidate.baseUrls.firstOrNull().orEmpty() },
                                    color = Color(0xFFF0F0F0),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = candidate.baseUrls.firstOrNull().orEmpty(),
                                    color = TvColors.TextSecondary,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = candidate.note.ifBlank { "已验可用" },
                                color = TvColors.Accent,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    // 还没拉到就占个位，告诉用户不是弹窗坏了
                    if (state.aiSourceCandidates.isEmpty() && !state.aiSourceLoading) {
                        item {
                            Text(
                                text = "这里会列出 AI 验过能播的源",
                                color = TvColors.TextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 10.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsActionButton(
                        text = if (state.aiSourceCandidates.isEmpty()) "已导入" else "全部导入",
                        onClick = actions::importAiSources,
                        modifier = Modifier.focusRequester(importFocus),
                        enabled = state.aiSourceCandidates.isNotEmpty(),
                        selected = true,
                    )
                    Spacer(Modifier.width(12.dp))
                    SettingsActionButton(
                        text = "重新扫描",
                        onClick = actions::refreshAiSources,
                        modifier = Modifier.focusRequester(refreshFocus),
                        enabled = !state.aiSourceLoading,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "返回关闭",
                        color = TvColors.TextSecondary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}
