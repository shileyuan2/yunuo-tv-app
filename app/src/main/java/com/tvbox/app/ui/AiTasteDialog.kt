package com.tvbox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tvbox.app.data.AiTasteStore
import kotlinx.coroutines.delay

/**
 * 「AI 口味训练」：用户自己写几句看片习惯，存本地，天天带进推荐 prompt。
 *
 * 遥控器操作要点：
 * - 列表里「删除」是独立可聚焦按钮，按右键就能挪到它上面；
 * - 输入弹窗只有「输入框 + 存下 + 取消」三处焦点，按下键从输入框直接跳到按钮；
 * - 输入法收起时按 OK 直接保存，不用非得挪到按钮上。
 */
@Composable
internal fun AiTasteDialog(
    tastes: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (Int) -> Unit,
    onDismiss: () -> Unit,
    strict: Boolean = false,
    onToggleStrict: (Boolean) -> Unit = {},
    memoryCount: Int = 0,
    onClearMemory: () -> Unit = {},
) {
    var addOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val firstFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme

    if (addOpen) {
        TasteInputDialog(
            onConfirm = { text ->
                addOpen = false
                onAdd(text)
            },
            onDismiss = { addOpen = false },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        // 底色必须不透明：半透明时后面的设置列表会透上来，整个页面像糊了
        containerColor = colors.surface,
        title = {
            Column(Modifier.width(860.dp)) {
                Text("AI 口味训练", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "下面这几句会跟着候选片单一起发给 AI。写得越具体，它每天推的越像你们家想看的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                Modifier.width(860.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (tastes.isEmpty()) {
                    Text(
                        "还没写任何口味。先加一条，比如「晚上九点后只看轻松的」「三个人一起看不要恐怖片」。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    // 电视屏幕只有 540dp 高：列表限死 180dp（约 3 条），超出的滚动查看，
                    // 否则「＋ 新增一条」和底部的返回会被顶出屏幕，用户根本点不到。
                    LazyColumn(Modifier.heightIn(max = 180.dp), state = listState) {
                        itemsIndexed(tastes) { index, text ->
                            val modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier
                            TasteRow(text = text, onRemove = { onRemove(index) }, modifier = modifier)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TasteAction("＋ 新增一条", primary = true, modifier = Modifier.focusRequester(addFocus)) { addOpen = true }
                }
                Text(
                    "共 ${tastes.size}/${AiTasteStore.MAX_ITEMS} 条 · 只存在这台电视上",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                AiToggleRow(
                    title = if (strict) "口味严格模式 · 开" else "口味严格模式 · 关",
                    subtitle = if (strict) {
                        "只推符合口味的，候选里没有对口的就少推几部"
                    } else {
                        "口味只用来把片子排前面，不会把候选筛光"
                    },
                    checked = strict,
                    enabled = true,
                    onCheckedChange = onToggleStrict,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "AI 找片自动记录 $memoryCount 条（问过什么、点开了什么）",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (memoryCount > 0) {
                        TasteAction("清空记录") { onClearMemory() }
                    }
                }
            }
            LaunchedEffect(Unit) {
                if (tastes.isEmpty()) addFocus.requestPlayerControlFocus() else firstFocus.requestPlayerControlFocus()
            }
        },
        confirmButton = { SettingsActionButton("返回", onDismiss) },
    )
}

@Composable
private fun TasteRow(text: String, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    var rowFocused by remember { mutableStateOf(false) }
    var delFocused by remember { mutableStateOf(false) }
    // 删除要按两下：第一下只是把按钮变成「再按一次」，3 秒内没再按就自动撤回
    var pendingRemove by remember { mutableStateOf(false) }
    LaunchedEffect(pendingRemove) {
        if (pendingRemove) {
            delay(3_000)
            pendingRemove = false
        }
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(
                when {
                    delFocused -> colors.primary.copy(alpha = 0.16f)
                    rowFocused -> colors.primary.copy(alpha = 0.22f)
                    else -> Color.White.copy(alpha = 0.04f)
                },
                shape,
            )
            .border(
                when {
                    rowFocused || delFocused -> 3.dp
                    else -> 1.dp
                },
                when {
                    delFocused -> colors.error
                    rowFocused -> colors.primary
                    else -> Color.White.copy(alpha = 0.10f)
                },
                shape,
            )
            .heightIn(min = 60.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 左侧光标条：选中时拉起一根亮绿/亮红的粗条，一眼能看出当前停在哪一行
        Box(
            Modifier
                .width(if (rowFocused || delFocused) 8.dp else 3.dp)
                .height(if (rowFocused || delFocused) 46.dp else 26.dp)
                .background(
                    when {
                        delFocused -> colors.error
                        rowFocused -> colors.primary
                        else -> Color.White.copy(alpha = 0.18f)
                    },
                    RoundedCornerShape(3.dp),
                ),
        )
        Text(
            text = text,
            modifier = Modifier
                .weight(1f)
                // 文字这一栏只能停留、不能直接删；删一条必须走到右边的「删除」再确认一次
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = {})
                .onFocusChanged { rowFocused = it.isFocused },
            style = MaterialTheme.typography.bodyMedium,
            color = if (rowFocused) Color.White else Color.White.copy(alpha = 0.72f),
            fontWeight = if (rowFocused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // 独立的大按钮，按右键就能挪过来，不用在文字上猜
        Box(
            Modifier
                .background(
                    when {
                        pendingRemove -> colors.error
                        delFocused -> colors.error.copy(alpha = 0.35f)
                        else -> colors.error.copy(alpha = 0.18f)
                    },
                    RoundedCornerShape(8.dp),
                )
                .border(
                    when {
                        pendingRemove || delFocused -> 3.dp
                        else -> 1.dp
                    },
                    when {
                        pendingRemove -> Color.White
                        delFocused -> colors.error
                        else -> colors.error.copy(alpha = 0.35f)
                    },
                    RoundedCornerShape(8.dp),
                )
                .clickable {
                    if (pendingRemove) onRemove() else pendingRemove = true
                }
                .onFocusChanged {
                    delFocused = it.isFocused
                    if (!it.isFocused) pendingRemove = false
                }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            if (pendingRemove) onRemove() else pendingRemove = true
                            true
                        }
                        else -> false
                    }
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                if (pendingRemove) "再按一次" else "删除",
                color = if (pendingRemove) Color.Black else if (delFocused) Color.White else colors.error,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun TasteAction(
    label: String,
    primary: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .background(
                if (focused) colors.primary else colors.primary.copy(alpha = if (primary) 0.16f else 0.08f),
                shape,
            )
            .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else colors.primary.copy(alpha = 0.45f), shape)
            .clickable(onClick = onClick)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        onClick()
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 22.dp, vertical = 13.dp),
    ) {
        Text(
            label,
            color = if (focused) Color.Black else colors.primary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * 写一条口味。
 *
 * 电视上最难受的是「输入框 → 按钮」这段路：输入法一弹出来，方向键全被键盘吃掉。
 * 所以这里做三件事：输入法收起时按下键直接跳按钮、按 OK 直接保存、按钮做得又大又亮。
 */
@Composable
private fun TasteInputDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val inputFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val imeVisible = androidx.compose.foundation.layout.WindowInsets.isImeVisible
    val colors = MaterialTheme.colorScheme
    var focusedButton by remember { mutableStateOf("input") }

    fun submit() {
        if (text.isNotBlank()) onConfirm(text)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .widthIn(min = 640.dp, max = 760.dp)
                .background(Color(0xFF15181C), RoundedCornerShape(16.dp))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                .padding(horizontal = 28.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("写一条口味", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "一句话就够。例：晚上九点后只看轻松的 / 三个人一起看不要恐怖片 / 女儿喜欢日本动漫。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= AiTasteStore.MAX_LEN) text = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(inputFocus)
                    .onFocusChanged { if (it.isFocused) focusedButton = "input" }
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val confirmKey = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                        when {
                            // 输入法已经收起：下键/OK 都能直接往下走，不用在键盘上死磕
                            !imeVisible && e.key == Key.DirectionDown -> {
                                saveFocus.requestFocus()
                                true
                            }
                            !imeVisible && confirmKey -> {
                                submit()
                                true
                            }
                            else -> false
                        }
                    },
                singleLine = true,
                textStyle = TextStyle(fontSize = MaterialTheme.typography.titleMedium.fontSize),
                placeholder = { Text("例如：晚上九点后只看轻松的") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (imeVisible) "先按「返回」收起键盘，再用方向键" else "按 OK 直接存下",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TasteButton(
                    "取消",
                    filled = false,
                    enabled = true,
                    modifier = Modifier
                        .focusRequester(cancelFocus)
                        .onFocusChanged { if (it.isFocused) focusedButton = "cancel" },
                    onClick = onDismiss,
                )
                TasteButton(
                    "存下",
                    filled = true,
                    enabled = text.isNotBlank(),
                    modifier = Modifier
                        .focusRequester(saveFocus)
                        .onFocusChanged { if (it.isFocused) focusedButton = "save" },
                    onClick = { submit() },
                )
            }
        }
        LaunchedEffect(Unit) { inputFocus.requestPlayerControlFocus() }
    }
}

@Composable
private fun TasteButton(
    label: String,
    filled: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        !enabled -> Color.White.copy(alpha = 0.08f)
        focused -> colors.primary
        filled -> colors.primary.copy(alpha = 0.20f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    Box(
        modifier
            .widthIn(min = 132.dp)
            .height(52.dp)
            .background(bg, shape)
            .border(
                2.dp,
                when {
                    focused -> Color.White
                    filled && enabled -> colors.primary.copy(alpha = 0.65f)
                    else -> Color.White.copy(alpha = 0.12f)
                },
                shape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        onClick()
                        true
                    }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = when {
                !enabled -> Color.White.copy(alpha = 0.35f)
                focused -> Color.Black
                filled -> colors.primary
                else -> Color.White
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}
