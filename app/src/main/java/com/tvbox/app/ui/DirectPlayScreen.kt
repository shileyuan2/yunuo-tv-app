package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tvbox.app.ui.theme.TvColors

/**
 * 直链播放：第一项是「手机扫码粘贴地址」，下面是之前用过的地址（存着，不用每次粘）。
 * 单条 m3u8 / mp4 直接起播；m3u 频道表先解析成频道列表再选台。
 */
@Composable
internal fun DirectPlayScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val cursor = state.directCursor
    val listState = rememberLazyListState()
    LaunchedEffect(cursor) {
        runCatching { listState.animateScrollToItem(cursor.coerceAtLeast(0)) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 52.dp, vertical = 22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "直链播放",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "手机扫码粘贴 · OK 播放 · 长按 OK 或菜单键删这条 · 返回退出",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "m3u8 / mp4 直接播；m3u 频道表会列出频道让你选台。地址会存下来，下次直接点。",
            color = TvColors.TextSecondary.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodySmall,
        )
        state.directError?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodyMedium)
        }
        if (state.directLoading) {
            Spacer(Modifier.height(6.dp))
            Text("正在解析地址…", color = TvColors.Accent, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                DirectRow(
                    focused = cursor == 0,
                    primary = "＋  手机扫码粘贴新地址",
                    secondary = "电视上显示二维码，手机扫开把地址粘进去",
                    badge = null,
                )
            }
            itemsIndexed(state.directUrls) { index, entry ->
                DirectRow(
                    focused = cursor == index + 1,
                    primary = entry.title,
                    secondary = entry.url,
                    badge = if (entry.isPlaylist) "频道表" else "直链",
                )
            }
        }
    }
}

@Composable
private fun DirectRow(
    focused: Boolean,
    primary: String,
    secondary: String,
    badge: String?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) TvColors.Accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.05f))
            .then(
                if (focused) Modifier.border(2.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                else Modifier.border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp)),
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = primary,
                color = if (focused) Color.White else Color(0xFFF0F0F0),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = secondary,
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (badge != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = badge,
                color = if (focused) TvColors.Accent else TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** m3u 解析出来的频道列表：上下选，OK 直接播。 */
@Composable
internal fun DirectChannelsScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val cursor = state.directChannelCursor
    val listState = rememberLazyListState()
    LaunchedEffect(cursor) {
        runCatching { listState.animateScrollToItem(cursor.coerceAtLeast(0)) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 52.dp, vertical = 22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "频道列表",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "共 ${state.directChannels.size} 个 · OK 播放 · 返回上一页",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(Modifier.height(16.dp))
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(state.directChannels) { index, channel ->
                val focused = index == cursor
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (focused) TvColors.Accent.copy(alpha = 0.20f) else Color.Transparent,
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = (index + 1).toString().padStart(3, ' '),
                        color = if (focused) TvColors.Accent else TvColors.TextSecondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = channel.title,
                        color = if (focused) Color.White else Color(0xFFE8E8E8),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
