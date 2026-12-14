package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.tvbox.app.domain.Movie
import com.tvbox.app.ui.theme.TvColors

/**
 * 「全网推荐」= 源自己的分类筛选页。
 *
 * 结构照用户给的东曦影视 / TVBox / 影视仓：
 * 顶部一排一级分类（完全照抄当前源 ac=list 的顶级分类，换源自动跟着变），
 * 下面 类型 / 地区 / 年份 / 排序 四行一起平铺在半透明面板里，
 * 遥控器上下换行、左右换值、按 OK 立刻筛，片墙始终在上半部露着。
 */
@Composable
internal fun NetPicksScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    val gridState = rememberLazyGridState()
    val cursor = state.netPicksCursor
    LaunchedEffect(cursor, state.netPicksItems.size) {
        if (state.netPicksItems.isEmpty() || state.netPicksZone != 2) return@LaunchedEffect
        runCatching { gridState.animateScrollToItem((cursor / NET_PICKS_COLUMNS) * NET_PICKS_COLUMNS) }
    }

    val tabs = actions.netPicksTabs()
    val typeOptions = actions.netPicksTypeOptionsFor(state.netPicksTab)
    val tabLabel = tabs.getOrNull(state.netPicksTab)?.second ?: "全部"
    val typeLabel = typeOptions.firstOrNull { it.first == state.netPicksTypeId }?.second ?: "全部"

    Box(modifier = Modifier.fillMaxSize().background(TvColors.Background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 40.dp, end = 40.dp, top = 14.dp, bottom = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "片库",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = buildString {
                        append("已加载 ").append(state.netPicksItems.size).append(" 部")
                        if (state.netPicksTotal > state.netPicksItems.size) {
                            append(" / 源共 ").append(state.netPicksTotal).append(" 部")
                        }
                        if (state.netPicksLoading) append(" · 正在筛选")
                        else if (state.netPicksLoadingMore) append(" · 正在加载")
                        append(" · ").append(tabLabel)
                        if (state.netPicksTypeId > 0) append(" / ").append(typeLabel)
                        if (state.netPicksArea > 0) append(" / ").append(NET_PICKS_AREAS.getOrElse(state.netPicksArea) { "" })
                        if (state.netPicksYear > 0) append(" / ").append(NET_PICKS_YEARS.getOrElse(state.netPicksYear) { "" })
                    },
                    color = TvColors.TextSecondary,
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(modifier = Modifier.width(14.dp))
                Text(
                    text = if (state.netPicksZone == 2) "↑ 回到筛选 · OK 进详情" else "↑ 上海报墙 · 返回收起筛选",
                    color = TvColors.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when {
                    state.netPicksItems.isEmpty() && state.netPicksLoading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = TvColors.Accent)
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("正在从片源拉片库…", color = Color.White)
                        }
                    }

                    state.netPicksItems.isEmpty() -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = state.netPicksError ?: "这个分类这次没拉到片，换个分类或按返回重进",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }

                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(NET_PICKS_COLUMNS),
                        state = gridState,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        // 筛选面板常驻底部，给片墙留出让位空间，最后一行不被挡住
                        contentPadding = PaddingValues(
                            bottom = if (state.netPicksFilterOpen) NET_PICKS_PANEL_RESERVE else 16.dp,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            state.netPicksItems,
                            key = { _, item -> "${item.apiLineId}-${item.id}" },
                        ) { index, item ->
                            NetPickCard(
                                item = item,
                                selected = state.netPicksZone == 2 && cursor == index,
                                onClick = {
                                    actions.moveNetPicksCursorTo(index)
                                    actions.runNetPicksCursor()
                                },
                            )
                        }
                        if (state.netPicksLoadingMore) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        color = TvColors.Accent,
                                        modifier = Modifier.width(28.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.netPicksFilterOpen) {
            FilterPanel(
                state = state,
                actions = actions,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(start = 40.dp, end = 40.dp, bottom = 12.dp),
            )
        }
    }
}

private val NET_PICKS_PANEL_RESERVE = 250.dp

/** 底部常驻筛选面板：一行一级分类 + 类型 / 地区 / 年份 / 排序，全部一起摊开。 */
@Composable
private fun FilterPanel(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val tabSelected = state.netPicksTab
    Column(
        modifier = modifier
            .clip(shape)
            .background(Color(0xF00C0E13))
            .border(1.dp, Color.White.copy(alpha = 0.10f), shape)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 第一行：一级分类，直接取源的顶级分类
        FilterLine(
            label = "分类",
            values = actions.netPicksTabs().map { it.second },
            selectedIndex = tabSelected,
            row = 0,
            state = state,
            onPick = { col -> actions.applyNetPicksFilterSelection(0, col) },
            emphasize = true,
        )
        FilterLine(
            label = "类型",
            values = actions.netPicksTypeOptionsFor(state.netPicksTab).map { it.second },
            selectedIndex = state.netPicksGenre,
            row = 1,
            state = state,
            onPick = { col -> actions.applyNetPicksFilterSelection(1, col) },
        )
        FilterLine(
            label = "地区",
            values = NET_PICKS_AREAS,
            selectedIndex = state.netPicksArea,
            row = 2,
            state = state,
            onPick = { col -> actions.applyNetPicksFilterSelection(2, col) },
        )
        FilterLine(
            label = "年份",
            values = NET_PICKS_YEARS,
            selectedIndex = state.netPicksYear,
            row = 3,
            state = state,
            onPick = { col -> actions.applyNetPicksFilterSelection(3, col) },
        )
        FilterLine(
            label = "排序",
            values = NET_PICKS_SORTS,
            selectedIndex = state.netPicksSort,
            row = 4,
            state = state,
            onPick = { col -> actions.applyNetPicksFilterSelection(4, col) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterLine(
    label: String,
    values: List<String>,
    selectedIndex: Int,
    row: Int,
    state: TvBoxUiState,
    onPick: (Int) -> Unit,
    emphasize: Boolean = false,
) {
    if (values.isEmpty()) return
    val rowFocused = state.netPicksZone != 2 && state.netPicksFilterRow == row
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            color = if (rowFocused) TvColors.Accent else Color.White.copy(alpha = 0.55f),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (rowFocused) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.width(48.dp),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            values.forEachIndexed { index, value ->
                val isSelected = index == selectedIndex
                val isCursor = rowFocused && index == state.netPicksFilterCol
                val chip = RoundedCornerShape(8.dp)
                val focusedShape = RoundedCornerShape(8.dp)
                Box(
                    modifier = Modifier
                        .clip(chip)
                        .background(
                            when {
                                isCursor -> TvColors.Accent.copy(alpha = 0.28f)
                                isSelected -> TvColors.Accent.copy(alpha = 0.16f)
                                else -> Color.White.copy(alpha = 0.06f)
                            },
                        )
                        .then(
                            when {
                                isCursor -> Modifier.border(2.dp, TvColors.Accent, focusedShape)
                                isSelected -> Modifier.border(1.dp, TvColors.Accent.copy(alpha = 0.8f), focusedShape)
                                else -> Modifier
                            },
                        )
                        .clickable { onPick(index) }
                        .padding(
                            horizontal = if (emphasize) 14.dp else 10.dp,
                            vertical = if (emphasize) 5.dp else 3.dp,
                        ),
                ) {
                    Text(
                        text = value,
                        color = if (isSelected || isCursor) TvColors.Accent else Color.White.copy(alpha = 0.86f),
                        style = if (emphasize) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected || isCursor) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun NetPickCard(
    item: Movie,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f)
            .graphicsLayer {
                val s = if (selected) 1.035f else 1f
                scaleX = s
                scaleY = s
            }
            .then(
                if (selected) {
                    Modifier
                        .shadow(
                            elevation = 16.dp,
                            shape = shape,
                            ambientColor = TvColors.Accent,
                            spotColor = TvColors.Accent,
                        )
                        .border(3.dp, TvColors.Accent, shape)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(Color(0xFF1A1D23))
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(item.posterUrl)
                .size(420, 630)
                .crossfade(160)
                .build(),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(84.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF0000000)))),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
            Text(
                text = item.name,
                color = if (selected) TvColors.Accent else Color.White,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(item.year, item.typeName).filter { it.isNotBlank() }.joinToString(" · "),
                color = Color.White.copy(alpha = 0.72f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.remarks.isNotBlank()) {
            Text(
                text = item.remarks,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xB3000000))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}
