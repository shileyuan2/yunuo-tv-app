package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tvbox.app.ui.theme.TvColors

private val DoubanAccent = Color(0xFF1ED760)
private val DoubanCardBg = Color(0xFF181818)
private val DoubanMuted = Color(0xFF9AA0A6)

/**
 * 片库页：
 * 页头「片库」后面是「源站 / 豆瓣站」分段开关，同一时间只摆一套分类（源站 = 大分类行 + 细分行，
 * 豆瓣站 = 电影 / 电视剧两行），下面是 6 列海报墙。
 * 光标由 Activity 收键驱动（zone -1 = 页头开关，zone 0 = 筛选栏，zone 1 = 海报墙）。
 */
@Composable
internal fun DoubanLibraryHome(state: TvBoxUiState, actions: TvBoxViewModel) {
    Box(Modifier.fillMaxSize().background(TvColors.Background)) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("片库", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            Spacer(Modifier.width(16.dp))
            DoubanStationSwitch(
                station = state.doubanStation,
                headerSlot = state.doubanHeaderSlot,
                sourceName = state.doubanSourceLineId.ifBlank {
                    state.preferredHomeApiLine?.name ?: state.selectedApiLine?.name.orEmpty()
                },
                menuOpen = state.doubanSourceMenuOpen,
                focused = state.doubanZone < 0 && !state.doubanSourceMenuOpen,
            )
            Spacer(Modifier.width(16.dp))
            state.doubanStatus?.let {
                Text(it, fontSize = 13.sp, color = DoubanMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = when {
                    state.doubanSourceMenuOpen -> "↑ ↓ 选源站 · OK 确认 · 返回收起"
                    state.doubanItems.isEmpty() && state.doubanLoading -> "正在同步片库…"
                    state.doubanZone < 0 -> "← → 选按钮 · OK 确认 · ↓ 回到分类"
                    state.doubanZone == 0 -> "← → 选分类 · ↑ ↓ 换行 · ↓ 到底进海报墙"
                    else -> "← → ↑ ↓ 选片 · OK 进详情 · 返回回首页"
                },
                fontSize = 13.sp,
                color = DoubanMuted,
            )
        }

        Spacer(Modifier.height(14.dp))

        // 当前站只有一套分类。豆瓣站按上游榜单原样分行：电影、电视剧、综艺、动漫都显示。
        val filterRows = doubanFilterRowsFor(state.doubanSections)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            filterRows.forEach { filterRow ->
                DoubanFilterRowLine(filterRow, state)
            }
        }

        Spacer(Modifier.height(16.dp))

        when {
            state.doubanItems.isEmpty() && state.doubanLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("正在同步豆瓣榜单…", color = DoubanMuted, fontSize = 20.sp)
            }
            state.doubanItems.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(state.doubanStatus ?: "豆瓣榜单暂时取不到，联网后自动重试", color = DoubanMuted, fontSize = 20.sp)
            }
            else -> {
                val gridState = rememberLazyGridState()
                LaunchedEffect(state.doubanCursor, state.doubanZone) {
                    if (state.doubanZone == 1) {
                        runCatching { gridState.animateScrollToItem((state.doubanCursor / DOUBAN_COLUMNS) * DOUBAN_COLUMNS) }
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(DOUBAN_COLUMNS),
                    state = gridState,
                    contentPadding = PaddingValues(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(state.doubanItems, key = { _, item -> item.entry.id }) { index, item ->
                        val focused = state.doubanZone == 1 && index == state.doubanCursor
                        DoubanPosterCard(item = item, rank = index + 1, focused = focused)
                    }
                }
            }
        }
    }
    if (state.doubanSourceMenuOpen) {
        DoubanSourceLineMenu(state, onSelect = { actions.selectDoubanSourceLine(it) })
    }
    }
}

/** 页头的「源站 / 豆瓣站」分段开关：选中那颗绿底黑字，光标停在页头时整组描白边。 */
@Composable
private fun DoubanStationSwitch(
    station: Int,
    headerSlot: Int,
    sourceName: String,
    menuOpen: Boolean,
    focused: Boolean,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .then(if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(10.dp)) else Modifier)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf("源站" to DOUBAN_STATION_SOURCE, "豆瓣站" to DOUBAN_STATION_DOUBAN).forEachIndexed { slot, pair ->
            val (label, value) = pair
            val selected = station == value
            val slotFocused = focused && headerSlot == slot
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) DoubanAccent else Color.Transparent)
                    .then(if (slotFocused) Modifier.border(1.dp, DoubanAccent, RoundedCornerShape(8.dp)) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) Color(0xFF121212) else DoubanMuted,
                    maxLines = 1,
                )
            }
        }
        // 第三颗：更换源站。只换片库这一页看哪个站的分类，不动全局选中的源站。
        val slotFocused = focused && headerSlot == 2
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (menuOpen) DoubanAccent.copy(alpha = 0.22f) else Color.Transparent)
                .then(
                    if (slotFocused || menuOpen) Modifier.border(1.dp, DoubanAccent, RoundedCornerShape(8.dp))
                    else Modifier,
                )
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                text = if (sourceName.isBlank()) "更换源站 ▾" else "更换源站 · $sourceName ▾",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (menuOpen) DoubanAccent else DoubanMuted,
                maxLines = 1,
            )
        }
    }
}

/** 「更换源站」下拉：列出所有可用线路，遥控上下选、OK 确认。 */
@Composable
private fun DoubanSourceLineMenu(state: TvBoxUiState, onSelect: (String) -> Unit) {
    val current = state.doubanSourceLineId.ifBlank {
        state.preferredHomeApiLine?.id ?: state.selectedApiLineId
    }
    val listState = rememberLazyListState()
    LaunchedEffect(state.doubanSourceMenuIndex) {
        runCatching { listState.animateScrollToItem(state.doubanSourceMenuIndex) }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.TopStart,
    ) {
        Column(
            Modifier
                .padding(start = 200.dp, top = 84.dp)
                .width(420.dp)
                .heightIn(max = 420.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1F1F1F))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = "只换片库分类的源站，不改当前播放线路",
                fontSize = 12.sp,
                color = DoubanMuted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyColumn(state = listState) {
                lazyItemsIndexed(state.apiLines, key = { _, line -> line.id }) { index, line ->
                    val focused = index == state.doubanSourceMenuIndex
                    val isCurrent = line.id == current
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (focused) DoubanAccent.copy(alpha = 0.18f) else Color.Transparent)
                            .then(if (focused) Modifier.border(1.dp, DoubanAccent, RoundedCornerShape(6.dp)) else Modifier)
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = line.name.ifBlank { line.id },
                            fontSize = 14.sp,
                            color = if (focused) Color.White else DoubanMuted,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isCurrent) {
                            Text("当前", fontSize = 11.sp, color = DoubanAccent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DoubanFilterRowLabel(row: DoubanFilterRow, state: TvBoxUiState) {
    Text(
        text = row.label,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = if (row.sectionIndices.contains(state.doubanSectionIndex)) DoubanAccent else DoubanMuted,
        modifier = Modifier.width(76.dp),
        maxLines = 1,
    )
}

/** 一行里分类多（源站的细分行）就改用横向懒加载，选中项自动滚进可视区。 */
@Composable
private fun DoubanFilterRowChips(
    row: DoubanFilterRow,
    state: TvBoxUiState,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    if (row.sectionIndices.size > DOUBAN_CHIP_VISIBLE_LIMIT) {
        val chipState = rememberLazyListState()
        val slot = row.sectionIndices.indexOf(state.doubanSectionIndex).coerceAtLeast(0)
        LaunchedEffect(state.doubanSectionIndex, row.sectionIndices.size, row.label) {
            runCatching { chipState.animateScrollToItem(slot.coerceIn(0, row.sectionIndices.size - 1)) }
        }
        LazyRow(
            state = chipState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier,
        ) {
            lazyItemsIndexed(row.sectionIndices) { _, sectionIndex ->
                val section = state.doubanSections.getOrNull(sectionIndex) ?: return@lazyItemsIndexed
                DoubanFilterChip(
                    title = section.title,
                    selected = sectionIndex == state.doubanSectionIndex,
                    focused = sectionIndex == state.doubanSectionIndex && state.doubanZone == 0,
                )
            }
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier,
        ) {
            row.sectionIndices.forEach { sectionIndex ->
                val section = state.doubanSections.getOrNull(sectionIndex) ?: return@forEach
                DoubanFilterChip(
                    title = section.title,
                    selected = sectionIndex == state.doubanSectionIndex,
                    focused = sectionIndex == state.doubanSectionIndex && state.doubanZone == 0,
                )
            }
        }
    }
}

@Composable
private fun DoubanFilterRowLine(row: DoubanFilterRow, state: TvBoxUiState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DoubanFilterRowLabel(row, state)
        DoubanFilterRowChips(row, state)
    }
}

@Composable
private fun DoubanFilterChip(title: String, selected: Boolean, focused: Boolean) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    selected -> DoubanAccent
                    focused -> Color.White.copy(alpha = 0.28f)
                    else -> Color.White.copy(alpha = 0.10f)
                },
            )
            .then(if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(8.dp)) else Modifier)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color(0xFF121212) else Color(0xFFEDEDED),
            maxLines = 1,
        )
    }
}

@Composable
private fun DoubanPosterCard(item: com.tvbox.app.data.DoubanLibraryItem, rank: Int, focused: Boolean) {
    val entry = item.entry
    val poster = item.movie?.posterUrl?.takeIf { it.isNotBlank() } ?: entry.poster
    Column(Modifier.width(232.dp)) {
        Box(
            Modifier
                .width(232.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(DoubanCardBg)
                .then(if (focused) Modifier.border(3.dp, Color.White, RoundedCornerShape(10.dp)) else Modifier),
        ) {
            if (poster.isNotBlank()) {
                AsyncImage(
                    model = poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(entry.title.take(2), color = DoubanMuted, fontSize = 15.sp)
                }
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)), startY = 260f),
                ),
            )
            Text(
                text = entry.title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp),
            )
            // 豆瓣条目显示评分 + 榜单序号；
            // 从源续拉补进来的条目没有豆瓣评分，标一个「源」字，也不硬编序号。
            val fromSource = entry.id.startsWith("src:")
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = when {
                        fromSource -> "源"
                        entry.rating > 0f -> String.format("%.1f", entry.rating)
                        else -> "—"
                    },
                    color = DoubanAccent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            if (!fromSource) {
                // 榜单序号（不做可播性标注：能不能播取决于用户自己的源）
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "#" + rank,
                        color = Color(0xFFEDEDED),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = listOfNotNull(
                entry.year.takeIf { it > 0 }?.toString(),
                entry.genres.replace(" ", "·").takeIf { it.isNotBlank() },
            ).joinToString(" · "),
            color = DoubanMuted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}
