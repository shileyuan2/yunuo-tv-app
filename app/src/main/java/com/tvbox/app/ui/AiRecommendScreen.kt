package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tvbox.app.ui.components.ErrorState
import com.tvbox.app.ui.components.LoadingState
import com.tvbox.app.ui.components.PageSurface
import com.tvbox.app.ui.components.tvFocusScale
import com.tvbox.app.ui.theme.TvLayout

@Composable
fun AiRecommendScreen(
    state: TvBoxUiState,
    actions: TvBoxViewModel,
    onStartVoiceInput: () -> Unit,
) {
    if (!state.appSettingsLoaded || !state.aiConfigured) {
        PageSurface { padding ->
            if (state.appSettingsLoaded) {
                AiSetupRequiredState(
                    modifier = Modifier.padding(padding),
                    onConfigure = actions::openAiSettings,
                    onBack = actions::goBack,
                )
            } else {
                LoadingState("正在读取大模型设置", Modifier.padding(padding))
            }
        }
        return
    }

    val findFocusRequester = remember { FocusRequester() }
    // 进页面时焦点直接落在输入框，不用先按一下「找片」再往左挪
    val inputFocusRequester = remember { FocusRequester() }
    // 本次找片结束后离开页面就把输入框清掉，下次进入是空白，不残留上次的关键词
    DisposableEffect(Unit) {
        onDispose { actions.clearAiQuery() }
    }
    val inputEnabled = !state.aiLoading && !state.aiVoiceListening && state.aiResolvingKeyword == null

    LaunchedEffect(Unit) {
        // 优先把焦点给输入框；拿不到时再退回「找片」按钮，至少不会一个焦点都没有
        val ok = runCatching { inputFocusRequester.requestFocus() }.isSuccess
        if (!ok) runCatching { findFocusRequester.requestFocus() }
    }

    // 出结果后把上面的搜索区收起来，整屏留给海报；按返回键再放下来
    var headerExpanded by rememberSaveable { mutableStateOf(true) }
    val collapsed = !headerExpanded && state.aiResults.isNotEmpty()
    LaunchedEffect(state.aiResults.size, state.aiLoading) {
        if (!state.aiLoading && state.aiResults.isNotEmpty()) headerExpanded = false
    }
    LaunchedEffect(state.aiResults.isEmpty()) {
        if (state.aiResults.isEmpty()) headerExpanded = true
    }
    BackHandler(enabled = collapsed) { headerExpanded = true }
    val firstCardFocusRequester = remember { FocusRequester() }
    LaunchedEffect(collapsed) {
        if (collapsed) runCatching { firstCardFocusRequester.requestFocus() }
    }

    PageSurface { padding ->
        // 没出结果时：标题 + 输入框 + 关键词整屏居中，底部留出键盘位；
        // 出了结果：恢复成常规布局，让海报铺满。
        val centered = state.aiResults.isEmpty() &&
            !state.aiLoading && state.aiError == null && !state.aiVoiceListening

        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (centered) Modifier.padding(bottom = 168.dp) else Modifier),
                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = if (centered) Arrangement.Center else Arrangement.Top,
            ) {
                if (collapsed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(text = state.aiTitle, style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "共 ${state.aiResults.size} 部 · 方向键选片，OK 打开 · 按返回键重新搜索",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        AiWebSearchPill(
                            checked = state.appSettings.aiWebSearch,
                            enabled = state.appSettings.aiProviderId == "deepseek" && inputEnabled,
                            onCheckedChange = actions::updateAiWebSearch,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.aiTitle,
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        AiWebSearchPill(
                            checked = state.appSettings.aiWebSearch,
                            enabled = state.appSettings.aiProviderId == "deepseek" && inputEnabled,
                            onCheckedChange = actions::updateAiWebSearch,
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedTextField(
                        value = state.aiQuery,
                        onValueChange = actions::updateAiQuery,
                        modifier = Modifier
                            .widthIn(max = 820.dp)
                            .fillMaxWidth()
                            .focusRequester(inputFocusRequester)
                            .onPreviewKeyEvent { key ->
                                // 删掉「找片」按钮后，输入框上直接按 OK 就是开始找
                                val isOk = key.key == Key.DirectionCenter || key.key == Key.Enter ||
                                    key.key == Key.NumPadEnter
                                if (isOk && key.type == KeyEventType.KeyDown && inputEnabled) {
                                    actions.submitAiRecommendation()
                                    true
                                } else {
                                    false
                                }
                            },
                        enabled = inputEnabled,
                        singleLine = true,
                        label = { Text("说出或输入找片需求，按 OK 开始") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { actions.submitAiRecommendation() }),
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }
                when {
                    state.aiVoiceListening -> LoadingState(text = "正在听，请说出找片需求")
                    state.aiLoading -> LoadingState(
                        text = if (state.appSettings.aiWebSearch && state.appSettings.aiProviderId == "deepseek") {
                            "AI 联网搜索中，通常 10~30 秒"
                        } else {
                            "AI 正在生成推荐"
                        }
                    )
                    state.aiError != null && state.aiResults.isEmpty() -> ErrorState(
                        message = state.aiError,
                        onRetry = { actions.submitAiRecommendation() },
                    )
                    state.aiResults.isEmpty() -> Text(
                        text = "直接说出你想看的片子或类型，按 OK 开始",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    else -> Column(modifier = Modifier.fillMaxSize()) {
                        if (state.aiResolvingKeyword != null) {
                            Text(
                                text = "正在查找资源：${state.aiResolvingKeyword}",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        } else if (state.aiError != null) {
                            Text(
                                text = state.aiError,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = TvLayout.PosterGridMinWidth),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalArrangement = Arrangement.spacedBy(22.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(state.aiResults) { index, item ->
                                AiRecommendationCard(
                                    modifier = if (index == 0) Modifier.focusRequester(firstCardFocusRequester) else Modifier,
                                    item = item,
                                    resolving = state.aiResolvingKeyword == item.recommendation.searchKeyword.ifBlank {
                                        item.recommendation.name
                                    },
                                    onClick = { actions.openAiRecommendation(item.recommendation) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiSetupRequiredState(
    modifier: Modifier,
    onConfigure: () -> Unit,
    onBack: () -> Unit,
) {
    val configureFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { configureFocus.requestPlayerControlFocus() }
    Column(modifier.fillMaxSize()) {
        Text("AI 推荐", style = MaterialTheme.typography.headlineLarge)
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text("请先配置大模型", style = MaterialTheme.typography.titleLarge)
            Text(
                "在「设置 → 大模型」配置模型和 API Key 后，即可使用 AI 推荐。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AiActionButton("去配置", onConfigure, modifier = Modifier.focusRequester(configureFocus))
                AiActionButton("返回", onBack)
            }
        }
    }
}

@Composable
private fun AiActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .then(
                if (enabled) {
                    Modifier.tvFocusScale(
                        shape = shape,
                        idleBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.42f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .onFocusChanged { focused = enabled && (it.isFocused || it.hasFocus) }
            .clickable(enabled = enabled, onClick = onClick)
            .focusable(enabled = enabled),
        shape = shape,
        color = when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            focused -> MaterialTheme.colorScheme.primary
            else -> Color(0xFF1F1F1F)
        },
        contentColor = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            focused -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onSurface
        },
        tonalElevation = if (focused) 8.dp else 0.dp,
        shadowElevation = if (focused) 10.dp else 0.dp,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyAiRecommendState() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("说出或输入你的找片需求", style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "例如：悬疑电视剧推荐 / 最近高分电影 / 适合小孩看的动画电影",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AiRecommendationCard(
    item: AiRecommendationUiItem,
    resolving: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val recommendation = item.recommendation
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .tvFocusScale(shape = shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .background(if (focused) Color(0xFF252525) else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Text(
                text = recommendation.name,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
                shape = RoundedCornerShape(4.dp),
                color = if (resolving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                contentColor = if (resolving) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = if (resolving) "查找中" else "AI推荐",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            text = recommendation.name,
            modifier = Modifier.padding(start = 12.dp, top = 12.dp, end = 12.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = recommendation.metaText(),
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, end = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = recommendation.reason.ifBlank { "AI 推荐" },
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 14.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun com.tvbox.app.domain.AiRecommendationItem.metaText(): String {
    return listOf(year, area, genre, score)
        .filter { it.isNotBlank() }
        .joinToString(" / ")
        .ifBlank { "AI 推荐" }
}

/** 右上角的联网开关胶囊：整块可聚焦，按 OK 直接切换。 */
@Composable
private fun AiWebSearchPill(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF20242B))
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) { onCheckedChange(it) }
            .padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (checked) "AI 联网 · 开" else "AI 联网 · 关",
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** TV 上通用的开关行：整行可聚焦，按 OK 切换。 */
@Composable
internal fun AiToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.35f else 0.15f))
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
