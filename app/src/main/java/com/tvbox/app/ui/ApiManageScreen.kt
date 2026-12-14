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

/** 已添加的视频接口：OK 切成首页源，长按 OK 删掉这一条，左右键切换是否参与搜索。 */
@Composable
internal fun ApiManageScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val lines = state.appSettings.customVideoApiLines
    val cursor = state.apiManageCursor
    val rankOrder = androidx.compose.runtime.remember(state.sourceRanks) {
        com.tvbox.app.data.rankIndexMap(state.sourceRanks)
    }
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
                text = "已添加的接口",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "共 ${lines.size} 个 · 按速度排序，最快的排最前 · OK 设为首页源 · 长按 OK 删除 · 左右键开关搜索",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(Modifier.height(12.dp))
        MasterSearchBar(state = state)
        Spacer(Modifier.height(10.dp))
        ApiTestBar(state = state)
        Spacer(Modifier.height(12.dp))
        if (lines.isEmpty()) {
            Text(
                text = "还没有自己添加的接口。回设置 →「扫码添加接口」，用手机扫二维码加一个。",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodyLarge,
            )
            return@Column
        }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(lines) { index, line ->
                val focused = index == cursor
                val inUse = state.appSettings.homeApiLineId == line.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (focused) TvColors.Accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.05f),
                        )
                        .then(
                            if (focused) Modifier.border(2.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                            else Modifier.border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp)),
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = line.name,
                            color = if (focused) Color.White else Color(0xFFF0F0F0),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = line.baseUrl,
                            color = TvColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (inUse) {
                        Spacer(Modifier.width(12.dp))
                        Text("当前使用", color = TvColors.Accent, style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.width(12.dp))
                    state.sourceRanks[line.id]?.takeIf { it.measured }?.let { rank ->
                        SourceRankBadge(order = rankOrder[line.id], rank = rank)
                        Spacer(Modifier.width(10.dp))
                    }
                    ApiTestBadge(
                        running = state.apiTestRunning,
                        failed = state.apiTestFailedIds.contains(line.id),
                        finished = state.apiTestReport != null,
                    )
                    Spacer(Modifier.width(10.dp))
                    // 搜索开关：聚焦时按左右键切换
                    SearchToggleChip(
                        enabled = line.searchEnabled,
                        highlighted = focused,
                    )
                }
            }
        }
    }
}

/** 一条接口的搜索开关状态：绿=参与搜索，灰=不参与 */
@Composable
private fun SearchToggleChip(enabled: Boolean, highlighted: Boolean) {
    val bg = if (enabled) TvColors.Accent.copy(alpha = if (highlighted) 0.95f else 0.75f)
    else Color.White.copy(alpha = 0.10f)
    val fg = if (enabled) Color(0xFF06220F) else TvColors.TextSecondary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(
                1.dp,
                if (enabled) TvColors.Accent else Color.White.copy(alpha = 0.18f),
                RoundedCornerShape(50),
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            text = if (enabled) "搜索 开" else "搜索 关",
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** 顶部一键测试条：测试中显示进度，测完提示再按 OK 删除不通的 */
@Composable
private fun ApiTestBar(state: TvBoxUiState) {
    val focused = state.apiManageCursor == -1
    val title = when {
        state.apiTestRunning -> "测试中… ${state.apiTestDone}/${state.apiTestTotal}"
        state.apiTestConfirmDelete -> "确定删除 ${state.apiTestFailedIds.size} 个连不上的接口？按 OK 确认，返回取消"
        state.apiTestReport != null && state.apiTestFailedIds.isNotEmpty() ->
            "${state.apiTestReport} · 再按 OK 删除这些"
        state.apiTestReport != null -> state.apiTestReport
        else -> "一键体检（测连通、测速度、按速度排好序）"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) TvColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f))
            .then(
                if (focused) Modifier.border(2.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                else Modifier.border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp)),
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "⚡",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            color = if (focused) Color.White else Color(0xFFF0F0F0),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

/** 一条接口的体检结果：#排名 · 画质 · 速度。速度决定排名，画质只做参考 */
@Composable
private fun SourceRankBadge(order: Int?, rank: com.tvbox.app.data.SourceRank) {
    val color = when {
        rank.okCount == 0 -> Color(0xFFFF6B6B)
        rank.speedScore >= 82f -> TvColors.Accent
        else -> Color(0xFF9AA3B2)
    }
    Text(
        text = buildString {
            if (order != null) append("#").append(order).append("  ")
            append(rank.qualityLabel).append("  ").append(rank.speedLabel)
        },
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
    )
}

/** 每条接口右侧的连通结果：绿=通，红=不通，灰=还没测 */
@Composable
private fun ApiTestBadge(running: Boolean, failed: Boolean, finished: Boolean) {
    val (label, color) = when {
        running -> "测试中" to TvColors.TextSecondary
        finished && failed -> "不通" to Color(0xFFFF6B6B)
        finished -> "通" to TvColors.Accent
        else -> return
    }
    Text(
        text = label,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
    )
}

/** 顶部搜索总开关：只要有一条关着就提示「全部打开」，全开时提示「全部关掉」 */
@Composable
private fun MasterSearchBar(state: TvBoxUiState) {
    val lines = state.appSettings.customVideoApiLines
    val onCount = lines.count { it.searchEnabled }
    val allOn = lines.isNotEmpty() && onCount == lines.size
    val focused = state.apiManageCursor == -2
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) TvColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f))
            .then(
                if (focused) Modifier.border(2.dp, TvColors.Accent, RoundedCornerShape(10.dp))
                else Modifier.border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp)),
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 开关本体：全开时绿灯推右，否则灰灯推左
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(50))
                .background(if (allOn) TvColors.Accent else Color.White.copy(alpha = 0.16f))
                .border(1.dp, if (allOn) TvColors.Accent else Color.White.copy(alpha = 0.24f), RoundedCornerShape(50)),
        ) {
            Box(
                modifier = Modifier
                    .align(if (allOn) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 3.dp)
                    .size(width = 22.dp, height = 22.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (allOn) Color(0xFF06220F) else Color(0xFF9AA3B2)),
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            text = if (allOn) "全部参与搜索 · 按 OK 全部关掉" else "全部停止搜索 · 按 OK 全部打开",
            color = if (focused) Color.White else Color(0xFFF0F0F0),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "已开 $onCount/${lines.size}",
            color = TvColors.TextSecondary,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
