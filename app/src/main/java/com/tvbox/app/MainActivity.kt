package com.tvbox.app

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.util.Log
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import com.tvbox.app.data.DefaultAppUpdateRepository
import com.tvbox.app.data.videoSourceCatalogRepository
import com.tvbox.app.data.DefaultDoubanHotRepository
import com.tvbox.app.data.DefaultMovieRepository
import com.tvbox.app.data.SharedAppSettingsRepository
import com.tvbox.app.data.SharedDoubanHotCache
import com.tvbox.app.data.SharedHistoryRepository
import com.tvbox.app.data.SharedPlaybackHealthRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tvbox.app.ui.TvBoxApp
import com.tvbox.app.ui.TvBoxViewModel
import com.tvbox.app.ui.TvScreen

import com.tvbox.app.ui.SearchMenuShortcut
import com.tvbox.app.ui.theme.TVBoxTheme
import java.io.File

class MainActivity : ComponentActivity() {

    /** 首页连按两次返回才退出，第一次只回到首页/提示。 */
    private var lastBackPressedAt = 0L

    private val searchMenuShortcut = SearchMenuShortcut()
    private val viewModel: TvBoxViewModel by viewModels {
        TvBoxViewModelFactory(this)
    }
    private var pendingInstallPermissionAction: InstallPermissionAction? = null
    private var permissionSettingsOpen = false
    private var pendingExportApkPath: String? = null
    private val saveApkLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(APK_MIME_TYPE)) { uri ->
        val path = pendingExportApkPath ?: return@registerForActivityResult
        pendingExportApkPath = null
        if (uri != null) viewModel.saveUpdateApk(path, uri) else viewModel.cancelUpdateApkExport()
    }
    private val exportStoragePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val path = pendingExportApkPath ?: return@registerForActivityResult
        pendingExportApkPath = null
        if (granted) viewModel.saveUpdateApk(path, null)
        else viewModel.cancelUpdateApkExport("未获得存储权限，无法保存到下载目录；安装包仍保留，可重试")
    }
    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        permissionSettingsOpen = false
        val action = pendingInstallPermissionAction ?: return@registerForActivityResult
        pendingInstallPermissionAction = null
        handleInstallPermissionResult(action)
    }
    private var speechRecognizer: SpeechRecognizer? = null
    /** Conflux 订阅 JSON 从文件安装。 */
    private val importConfluxFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.consumeConfluxImportRequest()
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val text = runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }
            }.getOrNull()
            if (text.isNullOrBlank()) {
                Toast.makeText(this@MainActivity, "文件读不到内容", Toast.LENGTH_LONG).show()
                return@launch
            }
            viewModel.installConfluxFromText(text)
        }
    }

    private val speechPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startInAppSpeechRecognition()
        } else {
            viewModel.showAiMessage("没有麦克风权限，无法语音找片")
        }
    }

    /** 门铃后台提醒要用通知，Android 13 起必须先拿到这个权限。不给也不影响前台横幅。 */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 自定义封面仓库需要尽早初始化，首页第一帧就要能读到用户换过的图
        com.tvbox.app.data.CustomCovers.init(applicationContext)
        // 门铃播报：读配置 → 申请通知权限 → 拉起常驻服务（未开启也不影响，服务只守连接）
        com.tvbox.app.doorbell.DoorbellConfig.install(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        com.tvbox.app.doorbell.DoorbellService.start(this)
        // 电视助手：只要开关打开就开始每分钟上报（默认打开），面板立刻有数据
        com.tvbox.app.tvagent.TvAgentService.startIfEnabled(this)
        pendingExportApkPath = savedInstanceState?.getString("pendingExportApk")
        pendingInstallPermissionAction = savedInstanceState?.getString("pendingUpdateApk")
            ?.let { InstallPermissionAction.InstallDownloadedApk(it) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Some TV settings apps return without an ActivityResult callback.
                permissionSettingsOpen = false
                viewModel.state.map {
                    it.updateAutoInstallPath to it.updateDownloadedApkPath.takeIf { _ -> it.updateAwaitingInstallPermission }
                }.distinctUntilChanged().collect { (automatic, awaitingPermission) ->
                    if (automatic != null) installUpdateApk(automatic)
                    else if (awaitingPermission != null && canInstallUnknownApps()) installUpdateApk(awaitingPermission)
                }
            }
        }
        setContent {
            val state = viewModel.state.collectAsStateWithLifecycle().value
            TVBoxTheme(
                theme = state.appSettings.theme,
                fontScale = state.appSettings.fontScale,
            ) {
                BackHandler {
                    if (state.confluxManagerVisible) {
                        // 扩展源管理页：返回只回设置页，不要直接退到首页
                        viewModel.closeConfluxManager()
                    } else if (state.screen != com.tvbox.app.ui.TvScreen.Home) {
                        viewModel.goBack()
                    } else if (viewModel.homeBackFromDaily()) {
                        // 光标还在 AI 推荐区：第一下返回只把光标送回顶栏「片库」
                    } else {
                        // 首页：第一次按返回只提示，再按一次才退出
                        val now = System.currentTimeMillis()
                        if (now - lastBackPressedAt < 2000L) {
                            finish()
                        } else {
                            lastBackPressedAt = now
                            android.widget.Toast.makeText(
                                this@MainActivity,
                                "再按一次返回退出 YONOTV",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                TvBoxApp(
                    state = state,
                    actions = viewModel,
                    onStartAiVoiceInput = ::startAiVoiceInput,
                    onStartUpdateDownload = ::startBackgroundUpdateDownload,
                    onInstallUpdate = ::installUpdateApk,
                    onOpenUpdateSettings = ::openUpdateSystemSettings,
                    onSaveUpdateApk = ::saveUpdateApk,
                )
            }
        }
    }

    /** 背景库的「长按 OK 删除」：按下去计时，700ms 还没松手才算数。 */
    private val longPressHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var backdropLongPressTask: Runnable? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 遥控器上的麦克风键：在 AI 找片页直接起 App 自己的语音识别，
        // 识别完自动提交，不用再按「找片」。
        if (event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
            if (event.action == KeyEvent.ACTION_DOWN && viewModel.state.value.screen == TvScreen.AiRecommend) {
                startAiVoiceInput()
            }
            return true
        }
        // 片库（豆瓣榜单）页：所有按键在这里就地处理，放在最前面，
        // 避免被首页/历史/搜索等分支提前吃掉，出现“按什么都没反应”。
        val doubanSnap = viewModel.state.value
        if (doubanSnap.screen == TvScreen.NetPicks && doubanSnap.appSettings.doubanLibraryEnabled) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDoubanCursor(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDoubanCursor(1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDoubanCursor(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDoubanCursor(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runDoubanCursor()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    // 海报墙里先退回筛选栏，再按一次才退出片库
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.doubanBack()
                    return true
                }
            }
        }
        // 更新弹窗：Compose 的按键在小米电视上不稳，这里直接兜一层，确认=立即更新，返回=关掉
        val updateSnap = viewModel.state.value
        if (updateSnap.updateDialogVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        updateSnap.updateDownloadedApkPath == null && !updateSnap.updateDownloading
                    ) {
                        viewModel.startUpdateDownload()
                    }
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN && !updateSnap.updateDownloading) {
                        viewModel.dismissUpdateDialog()
                    }
                    return true
                }
            }
        }
        // 历史页的清空确认条：左右选「清空/取消」，OK 执行，返回 = 取消
        if (viewModel.isHistoryClearConfirming()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHistoryClearCursor(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHistoryClearCursor(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runHistoryClearCursor()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.dismissHistoryClearConfirm()
                    return true
                }
            }
        }
        // 首页空白态的按键兜底：Compose 里那套焦点在电视上抢不到，
        // 直接从 Activity 收键，必定能收到。
        if (viewModel.isHomeEmpty()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeEmptyCursor(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeEmptyCursor(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runHomeEmptyAction()
                    return true
                }
            }
        }
        // 首页有内容时同样由 Activity 收方向键，Compose 的焦点在电视上不可靠。
        if (viewModel.isHomeInteractive()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeNavCursor(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeNavCursor(1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeNavCursor(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveHomeNavCursor(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runHomeNavCursor(this)
                    return true
                }
            }
        }
        // 搜索页也一样：输入条 / 虚拟键盘 / 结果墙三块由状态驱动，Activity 只负责收键。
        if (viewModel.isSearchTvInteractive()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveSearchCursor(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveSearchCursor(1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveSearchCursor(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveSearchCursor(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // 历史条目上按住 650ms 删除，抬手前松开才算短按。
                    // 按住时系统会连发 repeat 的 DOWN，必须忽略它们，否则计时器被反复重置永远到不了 650ms。
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> viewModel.pressSearchOk(this)
                        KeyEvent.ACTION_UP -> viewModel.releaseSearchOk(this)
                        else -> Unit
                    }
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    // 停在历史条目上按菜单键：直接删掉这一条（长按删不掉时的备选）
                    if (event.action == KeyEvent.ACTION_DOWN && viewModel.deleteSearchHistoryAtCursor()) return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    // 键盘弹着就先收键盘，别一下退出搜索页
                    if (event.action == KeyEvent.ACTION_DOWN && viewModel.closeSearchKeyboardIfOpen()) return true
                }
            }
        }
        // 已添加的视频接口：短按切换、长按删除
        if (viewModel.isApiManageScreen()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveApiManageCursor(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveApiManageCursor(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // 左右键切换这一条「参与搜索 / 不参与搜索」；停在顶部测试条上时不响应
                    if (event.action == KeyEvent.ACTION_DOWN && viewModel.apiManageOnLine()) {
                        viewModel.toggleApiManageSearchEnabled()
                    }
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    // 删除确认态：返回键先取消，别直接退出页面
                    if (event.action == KeyEvent.ACTION_DOWN && viewModel.cancelApiTestConfirm()) return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> viewModel.pressApiManageOk()
                        KeyEvent.ACTION_UP -> viewModel.releaseApiManageOk()
                        else -> Unit
                    }
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.deleteApiManageAtCursor()
                    return true
                }
            }
        }
        // 直链播放：手机粘过的地址列表，OK 播放、长按删一条，返回退出
        if (viewModel.isDirectPlayScreen()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDirectCursor(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDirectCursor(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // 按住 650ms 才删；按住时系统连发 repeat DOWN，必须忽略，否则计时器一直被重置
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> viewModel.pressDirectOk()
                        KeyEvent.ACTION_UP -> viewModel.releaseDirectOk()
                        else -> Unit
                    }
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    // 长按不灵时的第二条路：菜单键直接删当前这条
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.deleteDirectAtCursor()
                    return true
                }
            }
        }
        // m3u 频道表：上下选台，OK 起播
        if (viewModel.isDirectChannelsScreen()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDirectChannelCursor(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveDirectChannelCursor(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runDirectChannelCursor()
                    return true
                }
            }
        }
        // 背景剧照库：左右上下挪光标，OK 新增或删除，返回回首页
        if (viewModel.isBackdropsInteractive()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveBackdropsCursor(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveBackdropsCursor(1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveBackdropsCursor(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveBackdropsCursor(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // 遥控器按住不放会连续发 repeat 的 DOWN：这些重复事件绝不能重置计时器，
                    // 否则每次重启 700ms 倒计时，长按永远等不到触发（之前删不掉图就是这个原因）。
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0) return true
                    when {
                        event.action == KeyEvent.ACTION_DOWN -> {
                            val cursor = viewModel.state.value.backdropCursor
                            if (cursor == 0) {
                                // 第一格是「上传新图」，短按即可
                                viewModel.runBackdropsCursor(this)
                            } else {
                                // 已存的图：绝对不能短按就删，按住 700ms 才删。
                                // 计时已经在排队时说明这是长按连发的重复按下，直接忽略，别再重启计时
                                if (backdropLongPressTask != null) return true
                                backdropLongPressTask?.let { longPressHandler.removeCallbacks(it) }
                                val task = Runnable {
                                    backdropLongPressTask = null
                                    viewModel.deleteBackdropAtCursor()
                                }
                                backdropLongPressTask = task
                                longPressHandler.postDelayed(task, 700)
                            }
                        }
                        event.action == KeyEvent.ACTION_UP -> {
                            backdropLongPressTask?.let { longPressHandler.removeCallbacks(it) }
                            backdropLongPressTask = null
                        }
                    }
                    return true
                }
                // 菜单键：进入/退出排序模式，进入后左右键挪这张图的位置
                KeyEvent.KEYCODE_MENU -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.toggleBackdropMoveMode()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN && viewModel.state.value.backdropMoveMode) {
                        viewModel.exitBackdropMoveMode()
                        return true
                    }
                }
            }
        }
        // 全网推荐的筛选面板不再单独抢按键：面板和片墙共用一个光标，
        // 统一交给下面的 moveNetPicksCursor 处理，才能从面板一路按到海报上。

        // 全网推荐页：顶部三个榜 + 6 列海报墙，同样由状态驱动
        if (viewModel.isNetPicksInteractive()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveNetPicksCursor(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveNetPicksCursor(1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.moveNetPicksCursor(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val beforeZone = viewModel.state.value.netPicksZone
                        val beforeCursor = viewModel.state.value.netPicksCursor
                        viewModel.moveNetPicksCursor(0, 1)
                        val after = viewModel.state.value
                        // 本来就在片墙里、光标也没动，说明已经到底：继续往下就是加载下一页
                        if (beforeZone == 2 && after.netPicksZone == 2 && after.netPicksCursor == beforeCursor) {
                            viewModel.loadMoreNetPicksIfNeeded()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN) viewModel.runNetPicksCursor()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    // 第一下：收起筛选列表，光标落到刚筛出来的那张海报上；第二下：回主页。
                    // 这里必须自己调 goBack()，不能 return false 交给系统——电视上这条路走不通，
                    // 表现就是「按多少次返回都停在原页面」。
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (viewModel.isNetPicksPanelOpen()) {
                            viewModel.collapseNetPicksPanel()
                        } else {
                            viewModel.goBack()
                        }
                    }
                    return true
                }
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU) {
            val current = viewModel.state.value
            val onSearch = current.screen == TvScreen.Search
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (searchMenuShortcut.keyDown(onSearch, event.repeatCount)) return true
                KeyEvent.ACTION_UP -> {
                    val result = searchMenuShortcut.keyUp(onSearch, current.phoneSearchDialogVisible, event.isCanceled)
                    if (result.openScanner) viewModel.openPhoneSearchDialog()
                    if (result.consumed) return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        WakeLaunch.isForeground = true
        com.tvbox.app.doorbell.DoorbellBus.appForeground = true
        if (viewModel.state.value.confluxImportRequested) {
            viewModel.consumeConfluxImportRequest()
            importConfluxFileLauncher.launch(arrayOf("application/json", "text/plain", "text/*", "application/octet-stream"))
        }
        viewModel.syncVideoSources()
        val now = System.currentTimeMillis()
        if (lastTvlogPauseAt == 0L || now - lastTvlogPauseAt > 5_000L) {
            com.tvbox.app.data.PlaybackEventReporter.reportAppOpen()
        }
    }

    private var lastTvlogPauseAt = 0L

    override fun onPause() {
        lastTvlogPauseAt = System.currentTimeMillis()
        if (viewModel.state.value.screen == TvScreen.Player) {
            viewModel.reportPlayExitIfAny()
        }
        WakeLaunch.isForeground = false
        com.tvbox.app.doorbell.DoorbellBus.appForeground = false
        searchMenuShortcut.reset()
        super.onPause()
    }

    private fun startAiVoiceInput() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            viewModel.showAiMessage("请允许麦克风权限后再语音找片")
            speechPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startInAppSpeechRecognition()
    }

    private fun startInAppSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            viewModel.showAiMessage("当前设备不支持语音识别，请使用文字输入")
            return
        }
        val speechServicePackage = resolveSpeechRecognitionServicePackage()
        if (speechServicePackage != null && !hasMicrophonePermission(speechServicePackage)) {
            viewModel.showAiMessage("系统语音服务缺少麦克风权限，请允许后再试")
            openSpeechServiceSettings(speechServicePackage)
            return
        }

        releaseSpeechRecognizer()
        viewModel.startAiVoiceListening()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(createSpeechRecognitionListener())
            startListening(createSpeechRecognitionIntent())
        }
    }

    private fun createSpeechRecognitionIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "说出你的找片需求")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
    }

    private fun createSpeechRecognitionListener(): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                viewModel.startAiVoiceListening()
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                releaseSpeechRecognizer(cancel = false)
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    resolveSpeechRecognitionServicePackage()
                        ?.takeIf { !hasMicrophonePermission(it) }
                        ?.let(::openSpeechServiceSettings)
                }
                viewModel.showAiMessage(speechErrorMessage(error))
            }

            override fun onResults(results: Bundle?) {
                releaseSpeechRecognizer(cancel = false)
                handleSpeechResults(results)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
    }

    private fun handleSpeechResults(results: Bundle?) {
        val text = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()
        if (text.isBlank()) {
            viewModel.showAiMessage("没有听清，请再说一次")
        } else {
            viewModel.submitAiRecommendation(text)
        }
    }

    private fun releaseSpeechRecognizer(cancel: Boolean = true) {
        if (cancel) {
            speechRecognizer?.cancel()
        }
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    private fun resolveSpeechRecognitionServicePackage(): String? {
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, 0)
        }
        return services.firstOrNull()?.serviceInfo?.packageName
    }

    private fun hasMicrophonePermission(packageName: String): Boolean {
        return packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, packageName) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun openSpeechServiceSettings(packageName: String) {
        Toast.makeText(this, "请允许系统语音服务使用麦克风", Toast.LENGTH_LONG).show()
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, "无法打开系统语音服务设置，请在系统设置中手动允许麦克风权限", Toast.LENGTH_LONG).show()
            }
    }

    private fun saveUpdateApk(apkPath: String) {
        if (!viewModel.beginUpdateApkExport(apkPath)) return
        pendingInstallPermissionAction = null
        pendingExportApkPath = apkPath
        val version = viewModel.state.value.availableUpdate?.versionName.orEmpty()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        try {
            saveApkLauncher.launch("TVBox-v$version.apk")
        } catch (error: Exception) {
            Log.w("TVBoxUpdate", "No document picker; exporting to public Downloads", error)
            Toast.makeText(this, "系统没有可用的文件选择器，将保存到下载目录的 TVBox 文件夹", Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                try { exportStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
                catch (permissionError: Exception) {
                    Log.w("TVBoxUpdate", "Cannot request legacy export storage permission", permissionError)
                    pendingExportApkPath = null
                    viewModel.cancelUpdateApkExport("无法申请保存所需的存储权限，安装包仍保留")
                }
            } else {
                pendingExportApkPath = null
                viewModel.saveUpdateApk(apkPath, null)
            }
        }
    }

    private fun startBackgroundUpdateDownload() {
        viewModel.startUpdateDownload()
    }

    private fun installUpdateApk(apkPath: String) {
        if (permissionSettingsOpen && !canInstallUnknownApps()) return
        if (!viewModel.beginUpdateInstallAttempt(apkPath)) return
        val apkFile = File(apkPath)
        if (!apkFile.isFile || apkFile.length() == 0L) {
            pendingInstallPermissionAction = null
            viewModel.reportUpdateInstallFailure(apkPath, "安装包不存在，请重新下载", fileMissing = true)
            return
        }
        if (!canInstallUnknownApps()) {
            requestInstallPermission(
                action = InstallPermissionAction.InstallDownloadedApk(apkPath),
                message = "请允许 TVBox 安装未知应用，允许后将继续安装更新。",
            )
            return
        }
        pendingInstallPermissionAction = null
        permissionSettingsOpen = false
        openSystemInstaller(apkFile)
    }

    @Suppress("DEPRECATION")
    private fun openSystemInstaller(apkFile: File) {
        val apkUri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
        } catch (error: Exception) {
            Log.e("TVBoxUpdate", "Unable to share update APK", error)
            viewModel.reportUpdateInstallFailure(apkFile.absolutePath, "无法读取安装包，请重新下载", fileMissing = true)
            return
        }
        for (action in listOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)) {
            val intent = Intent(action).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                clipData = ClipData.newRawUri("TVBox update", apkUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(intent)
                viewModel.markUpdateInstallPrompted(apkFile.absolutePath)
                return
            } catch (error: Exception) {
                Log.w("TVBoxUpdate", "Unable to open installer: $action", error)
            }
        }
        val message = "无法打开系统安装器，安装包已保留，可重试安装"
        viewModel.reportUpdateInstallFailure(apkFile.absolutePath, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun openUpdateSystemSettings() {
        val apkPath = viewModel.state.value.updateDownloadedApkPath ?: return
        if (permissionSettingsOpen) return
        requestInstallPermission(InstallPermissionAction.InstallDownloadedApk(apkPath),
            "请在系统设置中允许 TVBox 安装未知应用，授权后返回即可继续安装", generalSettingsOnly = true)
    }

    private fun requestInstallPermission(
        action: InstallPermissionAction,
        message: String,
        generalSettingsOnly: Boolean = false,
    ) {
        val apkPath = (action as InstallPermissionAction.InstallDownloadedApk).apkPath
        viewModel.awaitUpdateInstallPermission(apkPath)
        pendingInstallPermissionAction = action
        if (canInstallUnknownApps()) {
            viewModel.resumeUpdateInstallAfterPermission(apkPath)
            return
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        val packageUri = Uri.parse("package:$packageName")
        val candidates = if (generalSettingsOnly) listOf(
            Intent(Settings.ACTION_SETTINGS),
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
        ) else listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        // Try launching directly: package visibility can make resolveActivity unreliable.
        for (intent in candidates) {
            try {
                permissionSettingsOpen = true
                installPermissionLauncher.launch(intent)
                Log.i("TVBoxUpdate", "Opened install permission settings: ${intent.action}")
                return
            } catch (error: Exception) {
                permissionSettingsOpen = false
                Log.w("TVBoxUpdate", "Unable to open permission settings: ${intent.action}", error)
            }
        }
        val failureMessage = "无法打开安装权限设置。安装包已保留，请在系统设置中允许 TVBox 安装未知应用"
        viewModel.awaitUpdateInstallPermission(apkPath, failureMessage)
        Toast.makeText(this, failureMessage, Toast.LENGTH_LONG).show()
    }

    private fun handleInstallPermissionResult(action: InstallPermissionAction) {
        val apkPath = (action as InstallPermissionAction.InstallDownloadedApk).apkPath
        val state = viewModel.state.value
        if (state.updateDownloadedApkPath != apkPath || !state.updateAwaitingInstallPermission) return
        if (canInstallUnknownApps()) {
            // The RESUMED collector launches the installer, never this STARTED callback.
            viewModel.resumeUpdateInstallAfterPermission(apkPath)
            return
        }

        val message = "尚未获得安装授权，安装包已保留。授权后返回应用即可继续安装"
        viewModel.awaitUpdateInstallPermission(apkPath, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun canInstallUnknownApps(): Boolean {
        return try {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
        } catch (error: Exception) {
            Log.w("TVBoxUpdate", "Unable to check unknown-app installation permission", error)
            false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingExportApk", pendingExportApkPath)
        val action = pendingInstallPermissionAction as? InstallPermissionAction.InstallDownloadedApk
        outState.putString("pendingUpdateApk", action?.apkPath)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        releaseSpeechRecognizer()
        super.onDestroy()
    }
}

private sealed class InstallPermissionAction {
    data class InstallDownloadedApk(val apkPath: String) : InstallPermissionAction()
}

private class TvBoxViewModelFactory(
    private val activity: ComponentActivity,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val doubanCatalog = com.tvbox.app.data.DoubanCatalog(activity.applicationContext)
        val confluxStore = com.tvbox.app.conflux.ConfluxStore(activity.applicationContext)
        val confluxEngine = com.tvbox.app.conflux.ConfluxEngine(activity.applicationContext)
        val confluxSource = com.tvbox.app.conflux.ConfluxSource(confluxStore, confluxEngine)
        return TvBoxViewModel(
            repository = DefaultMovieRepository(conflux = confluxSource),
            confluxSource = confluxSource,
            doubanCatalog = doubanCatalog,
            doubanSourcePrewarmStore = com.tvbox.app.data.DoubanSourcePrewarmStore(activity.applicationContext),
            doubanHotRepository = DefaultDoubanHotRepository(
                cache = SharedDoubanHotCache(activity.applicationContext),
            ),
            appUpdateRepository = DefaultAppUpdateRepository(activity.applicationContext),
            videoSourceCatalogRepository = videoSourceCatalogRepository(activity.applicationContext),
            appSettingsRepository = SharedAppSettingsRepository(activity.applicationContext),
            playbackHealthRepository = SharedPlaybackHealthRepository(activity.applicationContext),
            historyRepository = SharedHistoryRepository(activity.applicationContext),
        ) as T
    }
}

private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

private fun speechErrorMessage(error: Int): String {
    return when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "麦克风录音异常，请检查权限"
        SpeechRecognizer.ERROR_CLIENT -> "语音识别已取消，请再试一次"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "系统语音服务缺少麦克风权限，请允许后再试"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER,
        -> "语音识别网络异常，请稍后再试"
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        -> "没有听清，请再说一次"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别正在准备，请稍后再试"
        else -> "语音识别失败，请再试一次"
    }
}

