package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tvbox.app.data.CustomCovers
import com.tvbox.app.domain.Movie
import com.tvbox.app.ui.theme.TvColors

/**
 * 搜索页（电视版，照 TVBox 那套三栏搜索页重做）。
 *
 * 布局：左「搜索历史」+ 中「输入框 / 功能键 / 字母数字键盘」+ 右「热门推荐」，
 * 一旦开始搜索就整屏切成结果海报墙。所有高亮都由 [TvBoxUiState.searchZone] 驱动，
 * 按键在 MainActivity 收，不依赖 Compose 焦点（小米电视上拿不到）。
 */
@Composable
fun SearchScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
) {
    if (state.phoneSearchDialogVisible) PhoneSearchDialog(state, actions)

    val grid = rememberLazyGridState()
    val revision = CustomCovers.revision.intValue
    LaunchedEffect(state.searchZone, state.searchResultCursor, state.searchResults.size) {
        if (state.searchZone == 3 && state.searchResults.isNotEmpty()) {
            val rowStart = (state.searchResultCursor / SEARCH_COLUMNS) * SEARCH_COLUMNS
            runCatching { grid.animateScrollToItem(rowStart.coerceAtLeast(0)) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF101A16), TvColors.Background, Color(0xFF0A0C0B)),
                ),
            ),
    ) {
        if (state.searchShowResults) {
            SearchResultsView(state, grid, revision)
        } else {
            SearchThreeColumns(state, actions)
        }
    }
}

@Composable
private fun SearchThreeColumns(state: TvBoxUiState, actions: TvBoxViewModel) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "搜索",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = "遥控器选字 · 输入条按 OK 可打中文 · 菜单键手机输入",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            SearchPanel(Modifier.weight(0.27f).fillMaxSize()) {
                HistoryColumn(state, Modifier.fillMaxSize())
            }
            SearchPanel(Modifier.weight(0.42f).fillMaxSize(), highlight = true) {
                KeyboardColumn(state, actions, Modifier.fillMaxSize())
            }
            SearchPanel(Modifier.weight(0.31f).fillMaxSize()) {
                HotColumn(state, Modifier.fillMaxSize())
            }
        }
    }
}

/** 统一的分区卡片：半透明底 + 细边框 + 内边距，三栏一眼能分开。 */
@Composable
private fun SearchPanel(
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.White.copy(alpha = if (highlight) 0.07f else 0.045f))
            .border(1.dp, if (highlight) TvColors.Accent.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        content()
    }
}

/* ---------------- 左栏：搜索历史 ---------------- */

@Composable
private fun HistoryColumn(state: TvBoxUiState, modifier: Modifier = Modifier) {
    // 两列一行铺：20 条 = 10 行，一屏放不下，必须能一路往下滚。
    // 用 LazyColumn（可滚动容器）替掉原来那个静态 Column——鼠标滚轮和遥控上下都能滑到底，
    // 光标往下走到看不见的行时自动滚过去，不会出现「停在底部还看不见下面」。
    val rows = remember(state.searchHistory) { state.searchHistory.chunked(2) }
    val listState = rememberLazyListState()
    LaunchedEffect(state.searchZone, state.searchHistoryCursor, rows.size) {
        if (state.searchZone == 0 && rows.isNotEmpty()) {
            val row = (state.searchHistoryCursor / 2).coerceIn(0, rows.lastIndex)
            runCatching { listState.animateScrollToItem(row) }
        }
    }
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "搜索历史",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "长按 OK / 菜单键删除  ·  ${state.searchHistory.size} 条",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        if (state.searchHistory.isEmpty()) {
            Text(
                text = "还没有搜索记录。\n中间键盘输入片名，右边也能直接点热门。",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(rows.size) { rowIndex ->
                val pair = rows[rowIndex]
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEachIndexed { colIndex, word ->
                        val index = rowIndex * 2 + colIndex
                        SearchTag(
                            text = word,
                            selected = state.searchZone == 0 && state.searchHistoryCursor == index,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/* ---------------- 中栏：输入框 + 键盘 ---------------- */

@Composable
private fun KeyboardColumn(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        val inputFocused = state.searchZone == 1 && state.searchKeyRow < 0
        val inputShape = RoundedCornerShape(12.dp)
        val ime = LocalSoftwareKeyboardController.current
        val inputFieldFocus = remember { FocusRequester() }
        // 光标停在输入条上按 OK：焦点交给真输入框，弹系统输入法打中文
        LaunchedEffect(state.searchImeRequest) {
            if (state.searchImeRequest > 0) {
                runCatching { inputFieldFocus.requestFocus() }
                ime?.show()
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .clip(inputShape)
                .background(if (inputFocused) Color(0xFF1D2A22) else Color(0xFF15171A))
                .then(if (inputFocused) Modifier.border(2.dp, TvColors.Accent, inputShape) else Modifier)
                .padding(horizontal = 18.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(TvColors.Accent),
            )
            Spacer(modifier = Modifier.width(12.dp))
            BasicTextField(
                value = state.searchQuery,
                onValueChange = { actions.updateSearchQuery(it.take(24)) },
                modifier = Modifier.weight(1f).focusRequester(inputFieldFocus),
                singleLine = true,
                textStyle = TextStyle(
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(TvColors.Accent),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (state.searchQuery.isEmpty()) {
                            Text(
                                text = "片名 / 拼音 / 中文都能打",
                                color = TvColors.TextSecondary,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        innerTextField()
                    }
                },
            )
        }
        Spacer(modifier = Modifier.height(9.dp))
        SEARCH_KEY_ROWS.forEachIndexed { rowIndex, keys ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                keys.forEachIndexed { colIndex, label ->
                    val functional = rowIndex == 0
                    SearchKey(
                        label = label,
                        selected = state.searchZone == 1 && state.searchKeyRow >= 0 &&
                            state.searchKeyRow == rowIndex && state.searchKeyCol == colIndex,
                        functional = functional,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (keys.size < SEARCH_COLUMNS) {
                    repeat(SEARCH_COLUMNS - keys.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "菜单键 · 手机扫码输入",
            color = TvColors.TextSecondary,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun SearchKey(
    label: String,
    selected: Boolean,
    functional: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .height(if (functional) 36.dp else 43.dp)
            .clip(shape)
            .background(
                when {
                    selected -> TvColors.Accent
                    functional -> Color(0xFF2A2F33)
                    else -> Color.White.copy(alpha = 0.09f)
                },
            )
            .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            style = if (functional) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
            fontWeight = if (selected || functional) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/* ---------------- 右栏：热门推荐 ---------------- */

@Composable
private fun HotColumn(state: TvBoxUiState, modifier: Modifier = Modifier) {
    // 一打字就换成实时匹配结果，字越多越精准；没输入时才是热门推荐
    val filtering = state.searchQuery.isNotBlank()
    val names = remember(
        state.movies, state.searchQuery, state.searchSuggestResults, state.searchHotPool,
    ) {
        searchRightMovies(state).map { it.name }
    }
    val cursor = state.searchHotCursor.coerceIn(0, (names.size - 1).coerceAtLeast(0))
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (filtering) "匹配结果" else "热门推荐",
                color = if (filtering) TvColors.Accent else Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = when {
                    !filtering -> if (state.searchHotFromRank) "360kan 热榜 ${names.size} 部" else "片库热榜 ${names.size} 部"
                    state.searchSuggestLoading -> "联想中…"
                    state.searchSuggestOnline -> "联想 ${names.size} 条"
                    else -> "全网 ${names.size} 部"
                },
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        if (names.isEmpty()) {
            Text(
                text = if (filtering) {
                    if (state.searchSuggestLoading) "正在联想……" else "没联想到相关的，直接按「搜索」试试。"
                } else if (state.searchHotPool.isEmpty()) {
                    "正在取热榜……"
                } else {
                    "热榜暂时没取到，稍后回车刷新。"
                },
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }
        names.chunked(2).forEachIndexed { rowIndex, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEachIndexed { colIndex, word ->
                    val index = rowIndex * 2 + colIndex
                    SearchTag(
                        text = word,
                        selected = state.searchZone == 2 && cursor == index,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        if (filtering) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "按确认直接看这部的详情",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun SearchTag(text: String, selected: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(if (selected) TvColors.Accent else Color.White.copy(alpha = 0.08f))
            .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            color = if (selected) Color.Black else Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* ---------------- 结果墙 ---------------- */

@Composable
private fun SearchResultsView(state: TvBoxUiState, grid: LazyGridState, revision: Int) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 52.dp, vertical = 22.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "「${state.searchEffectiveQuery ?: state.searchQuery}」的搜索结果",
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(20.dp))
            Text(
                text = buildString {
                    append(if (state.searchLoading) "搜索中…" else "共 ${state.searchResults.size} 个结果")
                    if (state.searchTotalSources > 0) {
                        append("　线路 ${state.searchCompletedSources}/${state.searchTotalSources}")
                    }
                    if (state.searchFailedSources > 0) append("　${state.searchFailedSources} 条失败")
                },
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "按「上」到顶回键盘",
                color = TvColors.TextSecondary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        state.searchFallbackNote?.let { note ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = note,
                color = TvColors.Accent,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        when {
            state.searchResults.isEmpty() && state.searchLoading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "正在搜索多个影视来源…",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            state.searchResults.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = state.searchError ?: "没有找到相关影片",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "按「上」回键盘，换个片名或拼音首字母再试",
                        color = TvColors.TextSecondary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            else -> BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val gap = 12.dp
                val cardWidth = (maxWidth - gap * (SEARCH_COLUMNS - 1)) / SEARCH_COLUMNS
                val cardHeight = cardWidth * 1.42f
                LazyVerticalGrid(
                    columns = GridCells.Fixed(SEARCH_COLUMNS),
                    state = grid,
                    contentPadding = PaddingValues(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.searchResults.size) { index ->
                        SearchResultCard(
                            movie = state.searchResults[index],
                            revision = revision,
                            cardWidth = cardWidth,
                            cardHeight = cardHeight,
                            selected = state.searchZone == 3 && state.searchResultCursor == index,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    movie: Movie,
    revision: Int,
    cardWidth: Dp,
    cardHeight: Dp,
    selected: Boolean,
) {
    val shape = RoundedCornerShape(10.dp)
    val model = remember(movie.name, revision) {
        CustomCovers.fileFor(movie.name) ?: movie.posterUrl.takeIf { it.isNotBlank() }
    }
    Box(
        modifier = Modifier
            .width(cardWidth)
            .height(cardHeight)
            .clip(shape)
            .background(TvColors.Surface)
            .then(if (selected) Modifier.border(3.dp, TvColors.Accent, shape) else Modifier),
    ) {
        if (model != null) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(model)
                    .size(480, 720)
                    .build(),
                contentDescription = movie.name,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.62f to Color.Transparent,
                        0.82f to Color(0xB3000000),
                        1f to Color(0xF0000000),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
            Text(
                text = movie.name,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (movie.typeName.isNotBlank()) {
                Text(
                    text = movie.typeName,
                    color = Color(0xFFBDBDBD),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
