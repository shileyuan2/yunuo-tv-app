package com.tvbox.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tvbox.app.doorbell.DoorbellBus
import com.tvbox.app.doorbell.DoorbellConfig
import com.tvbox.app.doorbell.DoorbellLog
import com.tvbox.app.doorbell.DoorbellService
import com.tvbox.app.BuildConfig
import com.tvbox.app.data.HomeBackdrops
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.DeviceMode
import com.tvbox.app.domain.TvFontScale
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.ui.components.PageSurface

private const val OPEN_SOURCE_PROJECT_URL = "https://github.com/ZxxXinI/tvbox"

private enum class SettingsEditor {
    Device, Font, Statistics, ClearStatistics, Provider, DoorbellBroker,
}

@Composable
internal fun SettingsScreen(state: TvBoxUiState, actions: TvBoxViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = state.appSettings
    val provider = AiProviders.find(settings.aiProviderId)
    var editor by remember { mutableStateOf<SettingsEditor?>(null) }
    var tasteProfileOpen by remember { mutableStateOf(false) }
    val dismiss = { editor = null }
    val homeSourceFocus = remember { FocusRequester() }
    val aiProviderFocus = remember { FocusRequester() }
    LaunchedEffect(state.settingsReturnScreen) {
        if (state.settingsReturnScreen == TvScreen.AiRecommend) aiProviderFocus.requestPlayerControlFocus()
    }
    var sourcePickerOpened by remember { mutableStateOf(false) }
    LaunchedEffect(state.homeSourcePicker != null) {
        if (state.homeSourcePicker != null) {
            sourcePickerOpened = true
        } else if (sourcePickerOpened) {
            sourcePickerOpened = false
            homeSourceFocus.requestPlayerControlFocus()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, actions) {
        fun closePhoneForms() {
            actions.closeAiConfigDialog()
            actions.closeVideoApiConfigDialog()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) closePhoneForms()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            closePhoneForms()
        }
    }

    if (tasteProfileOpen) {
        TasteProfileDialog(onDismiss = { tasteProfileOpen = false })
    }
    if (state.aiSourceOpen) {
        AiSourceDialog(state = state, actions = actions)
    }

    if (state.confluxManagerVisible) {
        ConfluxManagerScreen(state = state, actions = actions)
        return
    }

    when (editor) {
        SettingsEditor.Device -> {
            val detectedMode = remember(context) { context.detectDeviceMode() }
            SettingsChoices(
                "设备模式", DeviceMode.entries, settings.deviceMode, DeviceMode::displayName, dismiss,
                onSelect = actions::updateDeviceMode,
                description = "系统识别为${detectedMode.displayName}，播放以你的选择为准。",
                optionDetail = DeviceMode::description,
            )
        }
        SettingsEditor.Font -> SettingsChoices(
            "字体大小", TvFontScale.entries, settings.fontScale, TvFontScale::displayName, dismiss,
            onSelect = actions::updateFontScale,
            description = "字体和内容卡片会一起调整。",
        )
        SettingsEditor.Provider -> SettingsChoices(
            "服务商", AiProviders.all, provider, { it.name }, dismiss,
            onSelect = { actions.updateAiProvider(it.id) },
            optionDetail = { if (it.isCustom) "OpenAI 兼容接口" else it.defaultModel },
        )
        SettingsEditor.DoorbellBroker -> {
            DoorbellBrokerDialog(
                initial = DoorbellConfig.read(context),
                onDismiss = dismiss,
                onConfirm = { host, port ->
                    DoorbellConfig.applyBroker(context, host, port)
                    dismiss()
                },
            )
        }
        SettingsEditor.Statistics -> {
            val health = state.playbackHealth
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("线路质量统计") },
                text = {
                    if (health.entryCount == 0) {
                        Text("暂无线路质量记录")
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("最近 30 天 · ${health.entryCount} 条线路记录")
                            Text("成功 ${health.successCount}   失败 ${health.failureCount}   卡顿 ${health.slowBufferCount}")
                        }
                    }
                },
                confirmButton = { SettingsActionButton("返回", dismiss) },
                dismissButton = {
                    if (health.entryCount > 0) {
                        SettingsActionButton("清空统计", { editor = SettingsEditor.ClearStatistics })
                    }
                },
            )
        }
        SettingsEditor.ClearStatistics -> {
            val backToStatistics = { editor = SettingsEditor.Statistics }
            AlertDialog(
                onDismissRequest = backToStatistics,
                title = { Text("清空线路统计") },
                text = { Text("清空后，播放管家会重新学习线路表现。") },
                confirmButton = {
                    SettingsActionButton("清空", {
                        actions.clearPlaybackStats()
                        backToStatistics()
                    })
                },
                dismissButton = { SettingsActionButton("取消", backToStatistics) },
            )
        }
        null -> Unit
    }

    if (state.aiConfigDialogVisible) AiConfigDialog(state, actions)
    if (state.playUrlDialogVisible) {
        PhoneConfigDialog(
            title = "手机扫码播放直链",
            instructions = "在手机上粘贴播放地址：m3u8 / mp4 直接播，m3u 频道表会列出频道让你选台。地址会自动存下来。",
            url = state.playUrlServerUrl,
            savedMessage = state.playUrlSavedMessage,
            error = state.playUrlServerError,
            onRegenerate = actions::openPlayUrlDialog,
            onClose = actions::closePlayUrlDialog,
        )
    }
    if (state.videoApiConfigDialogVisible) VideoApiConfigDialog(state, actions)
    if (state.ledStocksDialogVisible) {
        PhoneConfigDialog(
            title = "手机扫码设置 LED 股票",
            instructions = "在手机上填 1~4 个 A 股代码（6 位数字），提交后电视右下角就显示这几只的现价和涨跌幅。",
            url = state.ledStocksServerUrl,
            savedMessage = state.ledStocksSavedMessage,
            error = state.ledStocksServerError,
            onRegenerate = actions::openLedStocksDialog,
            onClose = actions::closeLedStocksDialog,
        )
    }

    PageSurface { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("设置", style = MaterialTheme.typography.headlineLarge)
            }
            Spacer(Modifier.height(18.dp))
            SettingsColumns(
                modifier = Modifier.weight(1f),
                left = {
                    SettingsGroup("设备与外观") {
                        SettingsRow("设备模式", settings.deviceMode.displayName) { editor = SettingsEditor.Device }
                        SettingsDivider()
                        SettingsRow("字体大小", settings.fontScale.displayName) { editor = SettingsEditor.Font }
                        SettingsDivider()
                        // 背景图来源两选一：本地上传 / 在线剧照（仓库下发，30 分钟自动拉一次清单）
                        // revision / busy / statusText 都是 Compose 状态，按键后界面才会立刻变
                        val onlineRevision = HomeBackdrops.revision.intValue
                        val onlineBusy = HomeBackdrops.busy.value
                        val onlineStatus = HomeBackdrops.statusText.value
                        val backdropOnline = HomeBackdrops.isOnline(context)
                        val onlineCount = if (backdropOnline) HomeBackdrops.cachedCount(context) else 0
                        SettingsRow(
                            "背景图来源",
                            when {
                                onlineBusy -> if (backdropOnline) "在线剧照 · 拉取中…" else "本地上传"
                                backdropOnline -> "在线剧照 · 按 OK 切回本地"
                                else -> "本地上传 · 按 OK 切到在线"
                            },
                        ) {
                            val next = if (backdropOnline) HomeBackdrops.MODE_LOCAL else HomeBackdrops.MODE_ONLINE
                            HomeBackdrops.setMode(context, next)
                            if (next == HomeBackdrops.MODE_ONLINE) {
                                scope.launch {
                                    HomeBackdrops.manualRefresh(context)
                                    actions.refreshBackdrops()
                                }
                            } else {
                                actions.refreshBackdrops()
                            }
                        }
                        SettingsDivider()
                        SettingsRow(
                            "在线剧照",
                            when {
                                onlineBusy -> "拉取中…"
                                onlineStatus.isNotBlank() -> onlineStatus
                                backdropOnline && onlineCount > 0 -> "$onlineCount 张已就绪 · 按 OK 立即刷新"
                                backdropOnline -> "0 张 · 按 OK 联网拉取"
                                else -> "未启用 · 按 OK 开启"
                            },
                        ) {
                            if (!backdropOnline) {
                                HomeBackdrops.setMode(context, HomeBackdrops.MODE_ONLINE)
                            }
                            scope.launch {
                                HomeBackdrops.manualRefresh(context)
                                actions.refreshBackdrops()
                            }
                        }
                        SettingsDivider()
                        SettingsRow("背景剧照库", "${state.backdropCount} 张") { actions.openBackdrops() }
                    }
                    SettingsGroup("门铃播报") {
                        val doorbell by DoorbellConfig.state.collectAsStateWithLifecycle()
                        val doorbellStatus by DoorbellBus.status.collectAsStateWithLifecycle()
                        SettingsSwitchRow("语音播报", doorbell.enabled) { on ->
                            DoorbellConfig.update(context) { it.copy(enabled = on) }
                        }
                        SettingsDivider()
                        SettingsSwitchRow("弹窗提醒", doorbell.popupEnabled) { on ->
                            DoorbellConfig.update(context) { it.copy(popupEnabled = on) }
                        }
                        SettingsDivider()
                        SettingsSwitchRow(
                            "免打扰时段",
                            doorbell.quietEnabled,
                        ) { on ->
                            DoorbellConfig.update(context) { it.copy(quietEnabled = on) }
                        }
                        if (doorbell.quietEnabled) {
                            SettingsRowContent(
                                "时段",
                                "%02d:00–%02d:00 只弹窗不出声".format(doorbell.quietStartHour, doorbell.quietEndHour),
                                enabled = false,
                                input = Modifier,
                            ) {}
                        }
                        SettingsDivider()
                        SettingsRow("Broker 地址", doorbell.brokerText) { editor = SettingsEditor.DoorbellBroker }
                        SettingsDivider()
                        SettingsRowContent(
                            "连接状态",
                            when {
                                doorbellStatus.connected -> "已连接 · ${doorbell.topic}"
                                doorbellStatus.text.isNotBlank() -> doorbellStatus.text
                                else -> "未连接"
                            },
                            enabled = false,
                            input = Modifier,
                        ) {}
                        SettingsDivider()
                        SettingsRow("测试门铃", "本地跑一遍：出横幅 + 出声") {
                            DoorbellService.testNow(context)
                            Toast.makeText(context, "已触发测试门铃", Toast.LENGTH_SHORT).show()
                        }
                        SettingsDivider()
                        SettingsRow("重新拉音频", "从 NAS 重取门铃音频") {
                            DoorbellService.refreshAudio(context)
                            Toast.makeText(context, "已清缓存，稍后重新下载", Toast.LENGTH_SHORT).show()
                        }
                        SettingsDivider()
                        SettingsRow("重新连接", "立即重连 MQTT") {
                            DoorbellService.reconnect(context)
                            Toast.makeText(context, "正在重连门铃服务", Toast.LENGTH_SHORT).show()
                        }
                        SettingsDivider()
                        // 日志两秒刷一次：按了「测试门铃」或真实门铃进来时，不用退出设置页就能看到断在哪
                        var logTick by remember { mutableIntStateOf(0) }
                        LaunchedEffect(Unit) {
                            while (true) {
                                delay(2_000)
                                logTick++
                            }
                        }
                        val logText = remember(logTick) { DoorbellLog.tail(context, 6) }
                        SettingsRowContent(
                            "最近日志",
                            logText,
                            enabled = false,
                            input = Modifier,
                        ) {}
                    }
                    SettingsGroup("首页 LED 行情") {
                        SettingsSwitchRow("显示股票行情", settings.ledStocksVisible, actions::updateLedStocksVisible)
                        SettingsDivider()
                        SettingsSwitchRow("显示时钟（首页 / 播放页）", settings.ledClockVisible, actions::updateLedClockVisible)
                        SettingsDivider()
                        SettingsRow(
                            "股票代码",
                            if (settings.ledStocks.isEmpty()) "未设置" else settings.ledStocks.size.toString() + " 只",
                            onClick = actions::openLedStocksDialog,
                        )
                    }
                    SettingsGroup("播放") {
                        SettingsSwitchRow("智能跳过片头", settings.smartIntroSkip, actions::updateSmartIntroSkip)
                        SettingsDivider()
                        SettingsSwitchRow("智能跳过片尾", settings.smartOutroSkip, actions::updateSmartOutroSkip)
                        SettingsDivider()
                        SettingsSwitchRow("自动播放下一集", settings.autoPlayNextEpisode, actions::updateAutoPlayNext)
                        SettingsDivider()
                        // 弹幕开关搬到播放页控制条了：按剧单独记忆，这里不再放全局开关
                        SettingsDivider()
                        SettingsSwitchRow("过滤源内广告", settings.adFilterEnabled, actions::updateAdFilter)
                        SettingsDivider()
                        SettingsSwitchRow("顶部遮蔽（盖跑马灯）", settings.topAdMaskEnabled, actions::updateTopAdMask)
                        SettingsDivider()
                        SettingsSwitchRow("自动换线", settings.playbackAgentAutoSwitchEnabled, actions::updatePlaybackAgentAutoSwitch)
                        SettingsDivider()
                        SettingsRow("线路质量统计", "查看") { editor = SettingsEditor.Statistics }
                        SettingsDivider()
                        SettingsRow(
                            "直链播放",
                            if (state.directUrls.isEmpty()) "手机扫码粘贴地址" else "${state.directUrls.size} 个地址已存",
                            onClick = actions::openDirectPlay,
                        )
                        SettingsDivider()
                        SettingsRow(
                            "直链播放",
                            if (state.playUrlDialogVisible) "扫码中" else "手机粘贴地址",
                            onClick = actions::openPlayUrlDialog,
                        )
                    }
                    // 「关于」模块已按要求移除（原本显示 QQ 群与开源项目地址）
                },
                right = {
                    SettingsGroup("视频接口") {
                        SettingsRow(
                            "首页数据源", state.preferredHomeApiLine?.name ?: "未选择",
                            enabled = state.apiLines.isNotEmpty(),
                            modifier = Modifier.focusRequester(homeSourceFocus)
                                .focusProperties { canFocus = state.apiLines.isNotEmpty() },
                            onClick = actions::openHomeSourcePicker,
                        )
                        SettingsDivider()
                        SettingsRow("扫码批量添加接口", onClick = actions::openVideoApiConfigDialog)
                        SettingsDivider()
                        SettingsRow(
                            "AI 推荐源",
                            "AI 每天扫，验过能播才给你",
                            onClick = actions::openAiSources,
                        )
                        SettingsDivider()
                        SettingsRow("弹幕自检", "运行", onClick = actions::runDanmakuSelfTest)
                        SettingsDivider()
                        SettingsRow(
                            "已添加的接口",
                            if (settings.customVideoApiLines.isEmpty()) "暂无" else "${settings.customVideoApiLines.size} 个 · 可删除",
                            onClick = actions::openApiManage,
                        )
                        SettingsDivider()
                        SettingsSwitchRow(
                            "豆瓣片库（片库页）",
                            settings.doubanLibraryEnabled,
                            actions::toggleDoubanLibraryEnabled,
                        )
                        SettingsDivider()
                        SettingsSwitchRow(
                            "启用扩展源（Conflux）",
                            settings.confluxSourcesEnabled,
                            actions::setConfluxSourcesEnabled,
                        )
                        SettingsDivider()
                        SettingsRow(
                            "管理扩展源",
                            "${state.confluxPackages.size} 个 · 订阅 / 开关 / 删除",
                            onClick = actions::openConfluxManager,
                        )
                        state.danmakuSelfTest?.let { detail ->
                            SettingsDivider()
                            Text(
                                detail,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                    SettingsGroup("大模型") {
                        SettingsRow("服务商", provider.name, modifier = Modifier.focusRequester(aiProviderFocus)) {
                            editor = SettingsEditor.Provider
                        }
                        SettingsDivider()
                        SettingsRow(
                            "AI 口味训练",
                            if (state.aiTastes.isEmpty()) "未设置" else "${state.aiTastes.size} 条",
                            onClick = actions::openTasteDialog,
                        )
                        SettingsDivider()
                        if (provider.isCustom) {
                            val config = settings.customAiConfig
                            SettingsRowContent("API 地址", config?.apiBaseUrl ?: "未配置", enabled = true, input = Modifier) {}
                            SettingsDivider()
                            SettingsRowContent("模型", config?.modelId ?: "未选择", enabled = true, input = Modifier) {}
                            SettingsDivider()
                            SettingsRow(
                                "手机扫码配置",
                                if (config?.apiKey.isNullOrBlank()) "API Key 未配置" else "API Key 已配置",
                                onClick = actions::openAiConfigDialog,
                            )
                        } else {
                            val config = settings.aiModelConfigs[provider.id]
                            SettingsRow("模型", config?.modelId.orEmpty().ifBlank { provider.defaultModel },
                                onClick = actions::openAiConfigDialog)
                            SettingsDivider()
                            SettingsRow("API Key", if (config?.apiKey.isNullOrBlank()) "未配置" else "已配置",
                                onClick = actions::openAiConfigDialog)
                        }
                    }
                    SettingsGroup("画像与备份") {
                        val learnedTypes = com.tvbox.app.data.TasteSignalStore.scores().size
                        SettingsRow(
                            "AI 学到的口味",
                            if (learnedTypes == 0) "还没攒到数据" else "$learnedTypes 个类型 · 查看",
                            onClick = { tasteProfileOpen = true },
                        )
                        SettingsDivider()
                        SettingsRow(
                            "立即备份到云端",
                            if (state.profileBackupBusy) "处理中…"
                            else com.tvbox.app.data.ProfileBackup.lastBackupText(),
                            enabled = !state.profileBackupBusy,
                            onClick = actions::backupProfileNow,
                        )
                        SettingsDivider()
                        SettingsRow(
                            "从云端恢复画像",
                            "覆盖本机口味/历史/追剧",
                            enabled = !state.profileBackupBusy,
                            onClick = actions::restoreProfileFromCloud,
                        )
                        SettingsDivider()
                        SettingsRowContent(
                            "备份状态",
                            state.profileBackupMessage.ifBlank { "口味 + 历史 + 追剧，每天自动同步" },
                            enabled = true,
                            input = Modifier,
                        ) {}
                    }
                    SettingsGroup("诊断") {
                        SettingsRow(
                            "上传播放诊断",
                            "点一下把最近请求记录发我",
                            onClick = actions::uploadDiagnostics,
                        )
                        if (state.homeDiag.isNotBlank()) {
                            Text(
                                state.homeDiag.take(180),
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 4,
                            )
                        }
                    }
                    SettingsGroup("更新") {
                        SettingsSwitchRow("启动时检查更新", settings.checkUpdatesOnStartup, actions::updateStartupUpdateCheck)
                        SettingsDivider()
                        // 注意：这里不能传 enabled = false。Compose 里禁用会取消 focusable，
                        // 电视上表现就是"按一下光标直接跳走"。改成保持可聚焦，仅忽略重复点击。
                        SettingsRow(
                            "立即检查更新", if (state.updateChecking) "检查中…" else "v${BuildConfig.VERSION_NAME}",
                        ) { if (!state.updateChecking) actions.checkForAppUpdate(showError = true) }
                        state.updateNotice?.let {
                            Text(
                                it,
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        state.updateError?.let {
                            Text(
                                it,
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    SettingsGroup("开机启动") {
                        // 无障碍开关是系统层面的，用户可能去设置里改完再回来，这里每 2 秒重读一次
                        var accessibilityGranted by remember { mutableStateOf(com.tvbox.app.AutoLaunchService.isAccessibilityGranted(context)) }
                        if (settings.autoLaunchOnBoot) {
                            LaunchedEffect(Unit) {
                                while (true) {
                                    accessibilityGranted = com.tvbox.app.AutoLaunchService.isAccessibilityGranted(context)
                                    kotlinx.coroutines.delay(2_000L)
                                }
                            }
                        }
                        SettingsSwitchRow(
                            "开机自动进入 YONOTV", settings.autoLaunchOnBoot,
                        ) { on -> actions.updateAutoLaunchOnBoot(on) }
                        Text(
                            "开启后只需在系统「无障碍」里允许一次（长期有效）。只在开机后一小段时间自动拉开，按 Home 仍回小米首页，不顶掉电视桌面。",
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (settings.autoLaunchOnBoot) {
                            SettingsDivider()
                            SettingsRow(
                                "无障碍权限",
                                if (accessibilityGranted) "已允许" else "未允许，点此去开启",
                            ) {
                                runCatching {
                                    context.startActivity(
                                        Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure {
                                    Toast.makeText(context, "无法打开无障碍设置", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    SettingsGroup("电视助手") {
                        // 独立开关，和「开机自动进入」互不影响；默认打开。
                        // 状态存自己的 SharedPreferences，不走 AppSettings，避免和主设置互相牵连。
                        var agentEnabled by remember { mutableStateOf(com.tvbox.app.tvagent.TvAgentConfig.enabled(context)) }
                        var agentAcc by remember { mutableStateOf(com.tvbox.app.AutoLaunchService.isAccessibilityGranted(context)) }
                        var agentReport by remember { mutableStateOf(com.tvbox.app.tvagent.TvAgentConfig.lastResult(context)) }
                        var agentShot by remember { mutableStateOf(com.tvbox.app.tvagent.TvAgentConfig.lastShotResult(context)) }
                        if (agentEnabled) {
                            LaunchedEffect(agentEnabled) {
                                while (true) {
                                    agentAcc = com.tvbox.app.AutoLaunchService.isAccessibilityGranted(context)
                                    agentReport = com.tvbox.app.tvagent.TvAgentConfig.lastResult(context)
                                    agentShot = com.tvbox.app.tvagent.TvAgentConfig.lastShotResult(context)
                                    delay(3_000L)
                                }
                            }
                        }
                        SettingsSwitchRow("电视助手", agentEnabled) { on ->
                            agentEnabled = on
                            com.tvbox.app.tvagent.TvAgentConfig.setEnabled(context, on)
                            if (on) {
                                com.tvbox.app.tvagent.TvAgentService.startIfEnabled(context)
                            } else {
                                com.tvbox.app.tvagent.TvAgentService.stop(context)
                            }
                        }
                        Text(
                            "每分钟把电视状态和当前画面报给家里的 NAS，手机面板就能看到真实数据。数据只在内网传输，不经任何第三方。",
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (agentEnabled) {
                            SettingsDivider()
                            SettingsRow(
                                "无障碍权限",
                                if (agentAcc) "已允许" else "未允许，点此去开启",
                            ) {
                                runCatching {
                                    context.startActivity(
                                        Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure {
                                    Toast.makeText(context, "无法打开无障碍设置", Toast.LENGTH_SHORT).show()
                                }
                            }
                            SettingsDivider()
                            SettingsRow(
                                "上报情况",
                                agentReport.ifBlank { "还没上报过" },
                                valueMaxLines = 2,
                            ) {}
                            if (agentShot.isNotBlank()) {
                                Text(
                                    agentShot,
                                    Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SettingsColumns(
    modifier: Modifier = Modifier,
    left: @Composable ColumnScope.() -> Unit,
    right: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val spacing = Arrangement.spacedBy(16.dp)
        val scroll = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)
        if (maxWidth >= 640.dp) {
            Row(scroll, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = spacing, content = left)
                Column(Modifier.weight(1f), verticalArrangement = spacing, content = right)
            }
        } else {
            Column(scroll, verticalArrangement = spacing) {
                left()
                right()
            }
        }
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(start = 2.dp), style = MaterialTheme.typography.titleSmall)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
        ) {
            Column(Modifier.padding(1.dp), content = content)
        }
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
}

@Composable
internal fun SettingsRow(
    title: String,
    value: String = "",
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    valueMaxLines: Int = 1,
    onClick: () -> Unit,
) {
    SettingsRowContent(
        title, value, enabled,
        input = Modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            // 电视上 Compose 的 clickable 经常收不到 OK 键，这里再兜一层物理确认键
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
        modifier = modifier,
        valueMaxLines = valueMaxLines,
    ) {
        Text("›", Modifier.clearAndSetSemantics { }, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SettingsSwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SettingsRowContent(
        title, if (checked) "开启" else "关闭", enabled = true,
        input = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        announceValue = false,
    ) {
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun SettingsRowContent(
    title: String,
    value: String,
    enabled: Boolean,
    input: Modifier,
    modifier: Modifier = Modifier,
    announceValue: Boolean = true,
    valueMaxLines: Int = 1,
    trailing: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.fillMaxWidth().clip(shape)
            .background(if (focused) colors.primary.copy(alpha = 0.13f) else Color.Transparent)
            .border(2.dp, if (focused) colors.primary else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .then(input)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, Modifier.weight(1f), color = colors.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (value.isNotEmpty()) {
            Box(Modifier.weight(0.9f), contentAlignment = Alignment.CenterEnd) {
                Text(
                    value,
                    if (announceValue) Modifier else Modifier.clearAndSetSemantics { },
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = valueMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
private fun <T> SettingsChoices(
    title: String,
    options: List<T>,
    selected: T?,
    optionTitle: (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    description: String? = null,
    optionDetail: ((T) -> String)? = null,
) {
    val initialIndex = options.indexOfFirst { it == selected }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val initialFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                LazyColumn(Modifier.heightIn(max = 280.dp), state = listState) {
                    itemsIndexed(options) { index, option ->
                        val checked = option == selected
                        val choice = Modifier
                            .then(if (index == initialIndex) Modifier.focusRequester(initialFocus) else Modifier)
                        SettingsChoiceRow(optionTitle(option), optionDetail?.invoke(option), checked, choice) {
                            onDismiss()
                            onSelect(option)
                        }
                    }
                }
            }
            if (options.isNotEmpty()) {
                LaunchedEffect(Unit) { initialFocus.requestPlayerControlFocus() }
            }
        },
        confirmButton = { SettingsActionButton("返回", onDismiss) },
    )
}

@Composable
private fun SettingsChoiceRow(
    title: String,
    description: String?,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().clip(shape)
            .background(if (selected || focused) colors.primary.copy(alpha = 0.13f) else Color.Transparent)
            .border(2.dp, if (focused) colors.primary else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        if (selected) Text("✓", color = colors.primary)
    }
}

/**
 * Broker 地址编辑：电视上没键盘，这里给一个「家里 NAS 默认」快捷项，
 * 需要改别的地址时才让用户手输 host:port。
 */
@Composable
private fun DoorbellBrokerDialog(
    initial: com.tvbox.app.doorbell.DoorbellSettings,
    onDismiss: () -> Unit,
    onConfirm: (String, Int) -> Unit,
) {
    var text by remember { mutableStateOf(initial.brokerText) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit(raw: String) {
        val trimmed = raw.trim()
        val host = trimmed.substringBefore(':').trim()
        val portText = trimmed.substringAfter(':', "").trim()
        val port = portText.toIntOrNull() ?: initial.port
        when {
            host.isBlank() -> error = "地址不能为空"
            port !in 1..65535 -> error = "端口要在 1~65535 之间"
            else -> onConfirm(host, port)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("门铃 Broker 地址") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("格式：主机:端口，例如 192.168.1.105:1883", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text("Broker") },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            SettingsActionButton("保存", { submit(text) })
        },
        dismissButton = {
            Row {
                SettingsActionButton("用家里默认", { submit("${com.tvbox.app.doorbell.DoorbellSettings.DEFAULT_HOST}:${com.tvbox.app.doorbell.DoorbellSettings.DEFAULT_PORT}") })
                SettingsActionButton("取消", onDismiss)
            }
        },
    )
}
