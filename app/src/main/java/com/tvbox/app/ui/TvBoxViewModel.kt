package com.tvbox.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tvbox.app.domain.PagedMovies
import com.tvbox.app.domain.PlayEpisode
import com.tvbox.app.domain.PlaySource
import com.tvbox.app.data.AppSettingsRepository
import com.tvbox.app.BuildConfig
import com.tvbox.app.data.AiRecommendationRepository
import com.tvbox.app.data.AppUpdateRepository
import com.tvbox.app.data.DefaultAiRecommendationRepository
import com.tvbox.app.data.DefaultMovieRepository
import com.tvbox.app.data.DefaultDoubanHotRepository
import com.tvbox.app.data.DoubanHotCategory
import com.tvbox.app.data.DoubanHotRepository
import com.tvbox.app.data.HistoryRepository
import com.tvbox.app.data.MovieRepository
import com.tvbox.app.data.MacCmsNetwork
import com.tvbox.app.data.NetPicksSnapshotStore
import com.tvbox.app.data.VideoSourceCatalogRepository
import com.tvbox.app.data.MovieDetailUpdate
import com.tvbox.app.data.PlaybackHealthRepository
import com.tvbox.app.data.M3uPlaylist
import com.tvbox.app.data.PhoneFormServer
import com.tvbox.app.data.PhoneFormSubmission
import com.tvbox.app.data.PhoneSearchServer
import com.tvbox.app.data.aiConfigServer
import com.tvbox.app.data.customAiConfigServer
import com.tvbox.app.data.userAiRequestConfigOrNull
import com.tvbox.app.data.IndexQuotes
import com.tvbox.app.data.ledStocksServer
import com.tvbox.app.data.videoApiConfigServer
import com.tvbox.app.data.getHomeCategoriesOrNull
import com.tvbox.app.data.loadAvailableHomeCatalog
import com.tvbox.app.data.probeHomeSources
import com.tvbox.app.domain.AiRecommendationItem
import com.tvbox.app.domain.AiModelConfig
import com.tvbox.app.domain.AppSettings
import com.tvbox.app.domain.danmakuEnabledFor
import com.tvbox.app.domain.introSkipKey
import com.tvbox.app.domain.seriesSkipKey
import com.tvbox.app.domain.withDanmakuOverride
import com.tvbox.app.domain.withDanmakuOverride
import com.tvbox.app.domain.withIntroSkipOverride
import com.tvbox.app.domain.withOutroSkipOverride
import com.tvbox.app.domain.DeviceMode
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.AppUpdate
import com.tvbox.app.domain.Category
import com.tvbox.app.domain.CustomVideoApiLine
import com.tvbox.app.domain.CustomTvSource
import com.tvbox.app.domain.DoubanHotItem
import com.tvbox.app.domain.LiveChannel
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PlaybackAgent
import com.tvbox.app.domain.PlaybackAgentDecision
import com.tvbox.app.domain.PlaybackHealthSnapshot
import com.tvbox.app.domain.PlaybackIssueType
import com.tvbox.app.domain.PlatformLiveCategory
import com.tvbox.app.domain.PlatformLiveParentCategory
import com.tvbox.app.domain.PlatformLiveRoom
import com.tvbox.app.domain.PlatformLiveSite
import com.tvbox.app.domain.ResolvedPlatformLiveStream
import com.tvbox.app.domain.WatchHistoryItem
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.domain.TvFontScale
import com.tvbox.app.domain.TvSourceSettings
import com.tvbox.app.domain.findBestTitleMatchIndex
import com.tvbox.app.domain.playbackHealthKey
import com.tvbox.app.domain.resumeEpisodeIndex
import com.tvbox.app.domain.toApiLines
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import com.tvbox.app.data.CustomCovers
import com.tvbox.app.data.CoverTransferServer

enum class TvScreen {
    Home,
    History,
    Search,
    Detail,
    Player,
    Settings,
    AiRecommend,
    NetPicks,
    Backdrops,
    DirectPlay,
    DirectChannels,
    ApiManage,
}

enum class HomeFeedMode {
    DoubanHot,
    Catalog,
}

enum class PlatformLiveDestination {
    Sites,
    Favorites,
    ParentCategories,
    Categories,
    Rooms,
    Player,
}

data class AiRecommendationUiItem(
    val recommendation: AiRecommendationItem,
)

data class HistoryResumeState(
    val item: WatchHistoryItem,
    val searching: Boolean = true,
    val recoveryEnabled: Boolean = true,
    val failedUrls: Set<String> = emptySet(),
    val failurePositionMs: Long? = null,
    /** 线路一找到就自动从上次进度起播，不用用户再按一次播放。 */
    val autoStart: Boolean = true,
    /** 静默重找线路的次数（从历史续播时旧地址失效用），防止无限重试。 */
    val silentRetryCount: Int = 0,
)

/** 「换海报」弹窗状态：url 是手机要打开的局域网地址，带一次性 token。 */
data class CoverEditorState(
    val movieName: String,
    val isBackdrop: Boolean = false,
    val url: String,
    val hasCustom: Boolean = false,
    val message: String? = null,
)

data class TvBoxUiState(
    /** 弹幕自检的诊断文本，null 表示没跑过。 */
    val danmakuSelfTest: String? = null,
    val screen: TvScreen = TvScreen.Home,
    val settingsReturnScreen: TvScreen = TvScreen.Home,
    val apiLines: List<ApiLine> = emptyList(),
    /** 源体检排名：键是源 id。只按速度排，画质只展示、不参与排序 */
    val sourceRanks: Map<String, com.tvbox.app.data.SourceRank> = emptyMap(),
    /** AI 推荐源弹窗 */
    val aiSourceOpen: Boolean = false,
    val aiSourceLoading: Boolean = false,
    val aiSourceCandidates: List<com.tvbox.app.data.AiSourceCandidate> = emptyList(),
    val aiSourceMessage: String = "",
    /** 卡片速览：焦点停在哪部片上，就是它的那句 AI 话 */
    val metaBriefKey: String = "",
    val metaBriefText: String? = null,
    /** 弃剧判断：播放中暂停时给一句「要不要继续」 */
    val playVerdict: String? = null,
    val selectedApiLineId: String = "",
    val homeSourcePicker: HomeSourcePickerState? = null,
    val categories: List<Category> = emptyList(),
    val homeFeedMode: HomeFeedMode = HomeFeedMode.Catalog,
    val selectedParentCategoryId: Int? = null,
    val selectedCategoryId: Int? = null,
    val movies: List<Movie> = emptyList(),
    val doubanHotMovies: List<DoubanHotItem> = emptyList(),
    val doubanHotFallbackActive: Boolean = false,
    val homeNotice: String? = null,
    val resolvingDoubanHotId: String? = null,
    val page: Int = 1,
    val pageCount: Int = 1,
    val total: Int = 0,
    val homeLoading: Boolean = false,
    val loadingMore: Boolean = false,
    val homeError: String? = null,
    /** 首页空白时三个按钮的选中位置：0 重新加载 / 1 换片源 / 2 豆瓣热播。由 Activity 拦按键驱动。 */
    val homeEmptyCursor: Int = 0,
    /**
     * 首页光标：0-5 顶部导航（历史/搜索/AI找片/电视/直播/设置），6-8 主按钮（立即播放/详情/换背景图），
     * [HOME_CARD_BASE]+i 表示底部卡片行第 i 张（100 起，避免和上面两排撞号）。
     */
    val homeNavCursor: Int = 0, // 开机默认停在第一项「全网推荐」
    /** 逐源取数结果，出问题时直接显示在电视上。 */
    val homeDiag: String = "",
    val homeLoadMoreFailed: Boolean = false,
    val historyItems: List<WatchHistoryItem> = emptyList(),
    // 清空历史的确认条：不用 Material 的 AlertDialog——那个弹窗在小米电视上收不到遥控器按键。
    val historyClearConfirm: Boolean = false,
    val historyClearCursor: Int = 0,
    // ---- Conflux 扩展源 ----
    val confluxManagerVisible: Boolean = false,
    val confluxPackages: List<com.tvbox.app.conflux.ConfluxPackage> = emptyList(),
    val confluxBusy: Boolean = false,
    val confluxMessage: String? = null,
    val confluxImportRequested: Boolean = false,
    // ---- 豆瓣片库 ----
    val doubanSections: List<com.tvbox.app.data.DoubanSectionInfo> = emptyList(),
    /** 片库顶部的切换：0 = 源站，1 = 豆瓣站。同一时间只显示一套分类。 */
    val doubanStation: Int = DOUBAN_STATION_SOURCE,
    val doubanSectionIndex: Int = 0,
    val doubanItems: List<com.tvbox.app.data.DoubanLibraryItem> = emptyList(),
    val doubanCursor: Int = 0,
    val doubanZone: Int = 0,
    val doubanLayout: Int = 0,
    /** 豆瓣看完了、正在从自己的源按分类往下补更多。 */
    val doubanAppending: Boolean = false,
    val doubanAppendPage: Int = 0,
    val doubanAppendEnded: Boolean = false,
    val doubanLoading: Boolean = false,
    val doubanStatus: String? = null,
    /** 页头三颗按钮的光标位置：0 = 源站，1 = 豆瓣站，2 = 更换源站。 */
    val doubanHeaderSlot: Int = 0,
    /** 「更换源站」下拉菜单是否展开。 */
    val doubanSourceMenuOpen: Boolean = false,
    val doubanSourceMenuIndex: Int = 0,
    /** 片库源站临时指定的线路；空 = 跟随首页线路（不动全局选中的源站）。 */
    val doubanSourceLineId: String = "",
    val searchQuery: String = "",
    val searchResults: List<Movie> = emptyList(),
    /**
     * 搜索页焦点区（照 TVBox 那种三栏搜索页做的）：
     * 0 = 左栏搜索历史，1 = 中栏输入框+字母键盘，2 = 右栏热门推荐，3 = 结果墙。
     */
    val searchZone: Int = 1,
    /** 每按一次「输入条 + OK」自增，界面据此弹系统输入法。 */
    val searchImeRequest: Int = 0,
    /** 键盘光标行列，见 SEARCH_KEY_ROWS（6 列字母数字 + 一行功能键）。 */
    val searchKeyRow: Int = 1,
    val searchKeyCol: Int = 0,
    val searchHistoryCursor: Int = 0,
    val searchHotCursor: Int = 0,
    /** 结果墙光标（扁平下标）。 */
    val searchResultCursor: Int = 0,
    /** 本地搜索历史，最新在前，最多 20 条（落盘，重启还在）。 */
    val searchHistory: List<String> = com.tvbox.app.data.SearchHistoryStore.load(),
    /** 是否处于结果墙视图（搜完自动进入，向上越界回键盘）。 */
    val searchShowResults: Boolean = false,
    // 右栏打字时的联想结果。来源是爱奇艺联想接口（见 SearchSuggestRepository），
    // id <= 0 的条目表示「只有片名、当前源里还没有」，选中后拿片名去搜，不能直开详情。
    val searchSuggestLoading: Boolean = false,
    val searchSuggestOnline: Boolean = false,
    val searchSuggestResults: List<Movie> = emptyList(),
    /** 联想条目的副标题（片名 → 「电视剧 · 2026 · 成毅/林更新」），右栏展示用。 */
    val searchSuggestSubtitles: Map<String, String> = emptyMap(),
    /** 右栏「热门推荐」：360kan 实时热榜，失败才退回源片单。 */
    val searchHotPool: List<Movie> = emptyList(),
    val searchHotFromRank: Boolean = false,
    val searchLoading: Boolean = false,
    val searchError: String? = null,
    // 模糊兜底：哪个写法真正搜出了结果；原词与它不同时用 note 告诉用户换了写法
    val favorites: List<com.tvbox.app.data.FavoriteItem> = com.tvbox.app.data.FavoritesStore.load(),
    val searchEffectiveQuery: String? = null,
    val searchFallbackNote: String? = null,
    val searchCompletedSources: Int = 0,
    val searchTotalSources: Int = 0,
    val searchFailedSources: Int = 0,
    /** 「全网推荐」= 片库筛选页：数据来自用户挂的采集源，全量分类可翻页。 */
    val netPicksTab: Int = 0,           // 0=全部 1=电影 2=剧集 3=综艺 4=动漫
    val netPicksItems: List<Movie> = emptyList(),
    val netPicksCats: List<com.tvbox.app.domain.Category> = emptyList(),
    val netPicksTypeId: Int = 0,        // 0 = 全部类型
    val netPicksArea: Int = 0,
    val netPicksYear: Int = 0,
    val netPicksSort: Int = 0,
    val netPicksTotal: Int = 0,
    val netPicksPageCount: Int = 1,
    val netPicksLoading: Boolean = false,
    val netPicksError: String? = null,
    val netPicksCursor: Int = 0,
    val netPicksZone: Int = 0,          // 0=筛选胶囊行 2=海报墙
    val netPicksRegion: Int = 0,        // 胶囊行光标：0分类 1类型 2地区 3年份 4排序
    val netPicksPage: Int = 1,
    val netPicksLoadingMore: Boolean = false,
    val netPicksEnd: Boolean = false,
    val netPicksGenre: Int = 0,         // 弹层里类型的落点（与 typeId 同步）
    val netPicksFilterOpen: Boolean = false,
    val netPicksFilterRow: Int = 0,
    val netPicksFilterCol: Int = 0,
    // 背景剧照库：0 = 新增按钮，1..N = 已有图片
    val backdropCursor: Int = 0,
    val backdropCount: Int = 0,
    /** 背景库的排序模式：菜单键进入后，左右键把这张图挪位，改完自动保存。 */
    val backdropMoveMode: Boolean = false,
    val detailMovie: Movie? = null,
    val historyResume: HistoryResumeState? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val detailCompletedSources: Int = 0,
    val detailTotalSources: Int = 0,
    val detailReturnScreen: TvScreen = TvScreen.Home,
    val selectedSourceIndex: Int = 0,
    val selectedEpisodeIndex: Int = 0,
    val playerSourceIndex: Int = 0,
    val playerEpisodeIndex: Int = 0,
    val playerStartPositionMs: Long = 0L,
    val playerCanSkipIntro: Boolean = false,
    /** 后台探测到更清晰的线路时挂在这里，播放页弹提示，用户按 OK 才切。 */
    val qualityHint: QualityUpgrade? = null,
    val qualityHintChecked: Boolean = false,
    val phoneSearchDialogVisible: Boolean = false,
    val phoneSearchUrl: String? = null,
    val phoneSearchError: String? = null,
    val phoneSearchCompletedNonce: Int = 0,
    val playerSpeed: Float = 1f, // 所有片默认 1.0 倍起播
    val playerPlayWhenReady: Boolean = true,
    val liveChannels: List<LiveChannel> = emptyList(),
    val liveChannelIndex: Int = 0,
    val liveLineIndex: Int = 0,
    val liveLoading: Boolean = false,
    val liveError: String? = null,
    val platformLiveDestination: PlatformLiveDestination = PlatformLiveDestination.Sites,
    val platformLiveSites: List<PlatformLiveSite> = emptyList(),
    val platformLiveFavorites: List<PlatformLiveRoom> = emptyList(),
    val platformLiveFavoriteError: String? = null,
    val platformLivePlayerReturnDestination: PlatformLiveDestination = PlatformLiveDestination.Rooms,
    val platformLiveSelectedSite: PlatformLiveSite? = null,
    val platformLiveParentCategories: List<PlatformLiveParentCategory> = emptyList(),
    val platformLiveSelectedParentCategory: PlatformLiveParentCategory? = null,
    val platformLiveCategories: List<PlatformLiveCategory> = emptyList(),
    val platformLiveSelectedCategory: PlatformLiveCategory? = null,
    val platformLiveRooms: List<PlatformLiveRoom> = emptyList(),
    val platformLiveRoomQuery: String = "",
    val platformLiveRoomIndex: Int = 0,
    val platformLiveRoomPage: Int = 1,
    val platformLiveRoomPageCount: Int = 1,
    val platformLiveLoading: Boolean = false,
    val platformLiveLoadingMore: Boolean = false,
    val platformLiveLoadMoreFailed: Boolean = false,
    val platformLiveResolving: Boolean = false,
    val platformLiveError: String? = null,
    val platformLiveStream: ResolvedPlatformLiveStream? = null,
    val availableUpdate: AppUpdate? = null,
    val updateDialogVisible: Boolean = false,
    val updateChecking: Boolean = false,
    val updateDownloading: Boolean = false,
    val updateDownloadProgress: Int? = null,
    val updateDownloadedApkPath: String? = null,
    val updateAutoInstallPath: String? = null,
    val updateAwaitingInstallPermission: Boolean = false,
    val updateExporting: Boolean = false,
    val updateExportMessage: String? = null,
    val updateError: String? = null,
    val updateNotice: String? = null,
    /** 个人画像云备份：最近一次结果提示；busy 用来把按钮置灰 */
    val profileBackupBusy: Boolean = false,
    val profileBackupMessage: String = "",
    val profileBackupAt: Long = 0L,
    val profileBackupHasToken: Boolean = false,
    /** 换海报弹窗：非空时展示二维码，手机扫码即可替换这张海报。 */
    val coverEditor: CoverEditorState? = null,
    // 首页背景图版本号：每次上传成功都 +1，逼首页立刻重新解码那张图
    val homeBackdropRevision: Int = 0,
    /** 首页「AI 今日推荐」：非空才在左下角浮现那张小字卡。 */
    val dailyPick: List<com.tvbox.app.data.AiDailyPick> = emptyList(),
    val dailyPickCursor: Int = 0,
    val dailyPickLoading: Boolean = false,
    val aiTastes: List<String> = emptyList(),
    /** 「AI 找片」自动攒下的行为条数，口味弹窗里展示。 */
    val aiSearchMemoryCount: Int = 0,
    val tasteDialogOpen: Boolean = false,
    val tasteAddOpen: Boolean = false,
    val appSettings: AppSettings = AppSettings(),
    val appSettingsLoaded: Boolean = false,
    val playbackHealth: PlaybackHealthSnapshot = PlaybackHealthSnapshot(),
    val aiQuery: String = "",
    val aiTitle: String = "推荐",
    val aiResults: List<AiRecommendationUiItem> = emptyList(),
    val aiLoading: Boolean = false,
    val aiVoiceListening: Boolean = false,
    val aiError: String? = null,
    val aiResolvingKeyword: String? = null,
    val aiConfigDialogVisible: Boolean = false,
    val aiConfigServerUrl: String? = null,
    val aiConfigServerError: String? = null,
    val aiConfigSavedMessage: String? = null,
    val videoApiConfigDialogVisible: Boolean = false,
    val videoApiConfigServerUrl: String? = null,
    val videoApiConfigServerError: String? = null,
    val videoApiConfigSavedMessage: String? = null,
    val ledStocksDialogVisible: Boolean = false,
    val ledStocksServerUrl: String? = null,
    val ledStocksServerError: String? = null,
    val ledStocksSavedMessage: String? = null,
    val playUrlDialogVisible: Boolean = false,
    val playUrlServerUrl: String? = null,
    val playUrlServerError: String? = null,
    val playUrlSavedMessage: String? = null,
    val directUrls: List<com.tvbox.app.data.DirectUrlEntry> = emptyList(),
    val directCursor: Int = 0,
    val directChannels: List<com.tvbox.app.domain.PlayEpisode> = emptyList(),
    val directChannelTitle: String = "",
    val directChannelCursor: Int = 0,
    val directLoading: Boolean = false,
    val directError: String? = null,
    val playerReturnScreen: TvScreen = TvScreen.Detail,
    /** -1 = 顶部「一键测试」按钮，0..n = 各条接口 */
    val apiManageCursor: Int = 0,
    val apiTestRunning: Boolean = false,
    val apiTestTotal: Int = 0,
    val apiTestDone: Int = 0,
    val apiTestFailedIds: List<String> = emptyList(),
    val apiTestReport: String? = null,
    val apiTestConfirmDelete: Boolean = false,
) {
    val canLoadMore: Boolean
        get() = page < pageCount && homeError == null && !homeLoading && !loadingMore

    val isShowingDoubanHot: Boolean
        get() = homeFeedMode == HomeFeedMode.DoubanHot && !doubanHotFallbackActive

    val homeItemCount: Int
        get() = if (isShowingDoubanHot) doubanHotMovies.size else movies.size

    val selectedApiLine: ApiLine?
        get() = apiLines.firstOrNull { it.id == selectedApiLineId }

    val visiblePlatformLiveRooms: List<PlatformLiveRoom>
        get() = if (platformLiveRoomQuery.isBlank()) platformLiveRooms else platformLiveRooms.filter { room ->
            room.anchor.contains(platformLiveRoomQuery, ignoreCase = true) ||
                room.title.contains(platformLiveRoomQuery, ignoreCase = true)
        }

    val preferredHomeApiLine: ApiLine?
        get() = apiLines.firstOrNull { it.id == appSettings.homeApiLineId }

    internal val aiConfigured: Boolean
        get() = appSettings.userAiRequestConfigOrNull() != null

    internal val showCinemaNavigation: Boolean
        get() = appSettings.theme == TvTheme.Cinema && when (screen) {
            TvScreen.Player -> false
            else -> true
        }
}

/** 首页底部卡片行的光标起点：homeNavCursor >= 100 表示卡片行第 (cursor-100) 张。 */
internal const val HOME_CARD_BASE = 100

/** 顶部导航入口数（历史/搜索/AI找片/电视/直播/设置），0..5 归顶部导航。 */
internal const val HOME_TOP_COUNT = 5
/** 首页光标落到「AI 今日推荐」区时用一个独立编号，避免和顶栏 0..4 撞号。 */
internal const val HOME_DAILY_FOCUS = 5

/** 主按钮行第一个光标值（立即播放/详情/换背景图/全网推荐）。 */
internal const val HOME_BUTTON_BASE = HOME_TOP_COUNT

/** 主按钮行最后一个光标值。 */
internal const val HOME_BUTTON_LAST = HOME_BUTTON_BASE + 2

/** 搜索页结果墙的列数，Activity 的方向键和这里必须用同一个数，否则上下会错位。 */
internal const val SEARCH_COLUMNS = 6

/** 全网推荐页海报墙列数。7 列正好一屏 3 行半，信息密度和遥控器手感折中。 */
internal const val NET_PICKS_COLUMNS = 7
/** 豆瓣片库海报墙的列数（6 列，1080p 上每张约 260×390）。 */
internal const val DOUBAN_COLUMNS = 6
/** 片库筛选栏的一行：左边是「电影 / 电视剧 / 综艺 / 动漫」，后面跟这一行的各个榜单。 */
internal data class DoubanFilterRow(val label: String, val sectionIndices: List<Int>)

/** 源站的两个层级：大分类行（电影片/连续剧…）和细分行（动作片/喜剧片…）。 */
internal const val DOUBAN_SOURCE_PARENT_PREFIX = "cat:"
internal const val DOUBAN_SOURCE_CHILD_PREFIX = "sub:"
internal const val DOUBAN_SOURCE_SECTION_PREFIX = DOUBAN_SOURCE_PARENT_PREFIX
internal const val DOUBAN_SOURCE_ROW_LABEL = "大分类"
internal const val DOUBAN_SOURCE_SUB_ROW_LABEL = "细分"
/** 一行里超过这么多 chip 就改成横向滚动，免得挤成一条缝。 */
internal const val DOUBAN_CHIP_VISIBLE_LIMIT = 8

/** 片库缓存保留 7 天；「有没有上新」的指纹核对一天最多一次。 */
internal const val DOUBAN_FRESHNESS_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000L

/** 源站一级：大分类 -> 它名下所有细分（含二级以下的子孙分类）。 */
internal data class DoubanSourceGroup(
    val name: String,
    val allTypeIds: List<Int>,
    val children: List<Pair<String, List<Int>>>,
)

/** 片库页的「源站 / 豆瓣站」两级切换：0 = 源站，1 = 豆瓣站。 */
internal const val DOUBAN_STATION_SOURCE = 0
internal const val DOUBAN_STATION_DOUBAN = 1

/** 开屏预热每个大分类 / 细分往后拉几页（3 页 ≈ 36 部，够滑两三屏）。 */
internal const val DOUBAN_PREWARM_PAGES = 3

/**
 * 源里的分类是否不往片库摆。
 * 2026-12-14 按用户要求解除屏蔽：漫剧 / 短剧 / AI 类分类不再隐藏，源里有什么就摆什么，
 * 只把真正的空名字挡掉。
 */
internal fun doubanHiddenSourceCategory(name: String): Boolean {
    return name.trim().isEmpty()
}

/** 一条榜单属于哪一行：电影 / 电视剧 / 综艺 / 动漫；源站则分大分类 / 细分两行。 */
internal fun doubanRowLabelFor(id: String, title: String): String {
    val lowered = id.lowercase()
    if (lowered.startsWith(DOUBAN_SOURCE_CHILD_PREFIX)) return DOUBAN_SOURCE_SUB_ROW_LABEL
    if (lowered.startsWith(DOUBAN_SOURCE_PARENT_PREFIX)) return DOUBAN_SOURCE_ROW_LABEL
    if (lowered.startsWith("all:")) return lowered.removePrefix("all:")
    return when {
        lowered.endsWith("_tv") || lowered.startsWith("rt_tv") || title.contains("剧") -> "电视剧"
        lowered == "variety" || title.contains("综艺") -> "综艺"
        lowered == "anime" || title.contains("动画") || title.contains("动漫") -> "动漫"
        else -> "电影"
    }
}

/**
 * 把豆瓣榜单按类型分行。上游榜单给什么就分什么，没有的类型自然不出现
 * （比如豆瓣没有短剧榜，就不会硬造一行空的）。
 */
internal fun doubanFilterRowsFor(sections: List<com.tvbox.app.data.DoubanSectionInfo>): List<DoubanFilterRow> {
    if (sections.isEmpty()) return emptyList()
    val groups = linkedMapOf<String, MutableList<Int>>()
    sections.forEachIndexed { index, section ->
        val group = doubanRowLabelFor(section.id, section.title)
        // 豆瓣榜单原样分行：电影、电视剧、综艺、动漫都按豆瓣给的行展示，不再砍类型
        groups.getOrPut(group) { mutableListOf() } += index
    }
    return groups.map { (label, indices) -> DoubanFilterRow(label, indices) }
}

/**
 * 每行前加一个「全部」，把这一行几个榜单的条数合起来：
 * 电视剧从 20 部变成一百多部，电影同理。不加「全部」的行还是按原榜单看。
 */
internal fun buildDoubanDisplaySections(
    sections: List<com.tvbox.app.data.DoubanSectionInfo>,
): List<com.tvbox.app.data.DoubanSectionInfo> {
    if (sections.isEmpty()) return emptyList()
    val rows = doubanFilterRowsFor(sections)
    val out = ArrayList<com.tvbox.app.data.DoubanSectionInfo>(sections.size + rows.size)
    rows.forEach { row ->
        val mergedIds = row.sectionIndices
            .flatMap { sections[it].itemIds }
            .distinct()
        out += com.tvbox.app.data.DoubanSectionInfo(
            id = "all:" + row.label,
            title = "全部",
            itemIds = mergedIds,
        )
        row.sectionIndices.forEach { out += sections[it] }
    }
    return out
}
/** 预热结果十分钟内算新鲜，进页面时不再重复打接口。 */
internal const val NET_PICKS_WARM_FRESH_MS = 10 * 60 * 1000L
internal const val NET_PICKS_MAX_PAGES = 400
/** 「全部」页用豆瓣热播榜驱动，最多回源匹配这么多部。 */
internal const val NET_PICKS_DOUBAN_LIMIT = 42
/** 打开「全网推荐」默认视图时，后台自动往下铺到这么多部，省得用户一屏一屏手动翻。 */
internal const val NET_PICKS_AUTOFILL_TARGET = 240
/** 自动铺片最多翻这么多页，翻完就停，别把源打死。 */
internal const val NET_PICKS_AUTOFILL_PAGES = 14

/** 胶囊行：分类 / 类型 / 地区 / 年份 / 排序（顺序必须与 applyNetPicksFilterSelection 的 row 一一对应）。 */
internal val NET_PICKS_PILLS = listOf("分类", "类型", "地区", "年份", "排序")
/** 顶部一级分类不再写死：TVBox / 影视仓的规矩是「源里有什么分类，界面就显示什么」，换源自动跟着变。 */
fun netPicksTabsFrom(cats: List<Category>): List<Pair<Int, String>> =
    listOf(0 to "全部") + cats.filter { it.parentId == 0 }
        // 2026-12-14 解除屏蔽：漫剧 / 动漫 / 动画 / AI 类不再从一级分类里剔掉
        .map { it.id to it.name }
internal val NET_PICKS_AREAS = listOf(
    "全部", "大陆", "香港", "台湾", "美国", "韩国", "日本", "泰国", "印度", "其他",
)
internal val NET_PICKS_YEARS = listOf(
    "全部", "2026", "2025", "2024", "2023", "2022", "2021", "2020", "2015-2019", "2010-2014", "更早",
)
/**
 * 片库排序。第一项是「我的口味」并且作为默认值：
 * 进片库就是按这家人自己的偏好排好的，不用每次手动挑。
 */
internal val NET_PICKS_SORTS = listOf("我的口味", "最新上架", "年份新→旧", "年份旧→新", "片名 A→Z")

/** 题材的常见程度顺序：找片的人先想看什么，就把它排前面。 */
internal val NET_PICKS_GENRE_ORDER = listOf(
    "喜剧", "爱情", "悬疑", "动作", "科幻", "古装", "犯罪", "家庭", "剧情", "青春",
    "恐怖", "惊悚", "战争", "历史", "武侠", "奇幻", "冒险", "职场", "校园", "谍战",
    "年代", "伦理", "纪录片", "真人秀", "脱口秀", "综艺", "动画", "动漫", "体育", "美食",
)

/** 采集源把地区当类型卖（国产剧 / 香港剧 / 日韩剧…）：这些留给「地区」行，不进类型。 */
internal fun netPicksIsRegionType(raw: String): Boolean {
    val name = raw.trim()
    if (name.isEmpty()) return false
    val bare = name
        .removeSuffix("电视剧").removeSuffix("电影").removeSuffix("剧").removeSuffix("片")
        .removeSuffix("动漫").removeSuffix("动画").removeSuffix("综艺")
        .trim()
    if (bare.isEmpty()) return false
    return REGION_WORDS.any { bare == it || bare == it + "剧" || bare == it + "片" }
}

private val REGION_WORDS = listOf(
    "国产", "大陆", "内地", "香港", "港剧", "台湾", "台剧", "港台", "华语",
    "韩国", "韩剧", "日本", "日剧", "日韩", "泰国", "泰剧", "印度", "欧美", "美国", "海外", "其他",
)

/** 筛选弹层一共 5 行：类型 / 地区 / 年份 / 排序 / 确定。 */
internal const val NET_PICKS_FILTER_ROWS = 5

/** 搜索页虚拟键盘：一行功能键 + 26 个字母和 0-9 排成 6 列，和参考的 TVBox 搜索页一致。 */
internal val SEARCH_KEY_ROWS: List<List<String>> = listOf(
    listOf("搜索", "删除", "清空"),
    "ABCDEF".map { it.toString() },
    "GHIJKL".map { it.toString() },
    "MNOPQR".map { it.toString() },
    "STUVWX".map { it.toString() },
    "YZ1234".map { it.toString() },
    "567890".map { it.toString() },
)

/** 右栏「热门推荐」：直接取首页已加载的片名，去重截断，不编数据。 */
internal fun searchHotWords(state: com.tvbox.app.ui.TvBoxUiState): List<String> =
    state.movies.asSequence().map { it.name }.filter { it.isNotBlank() }.distinct().take(18).toList()

/**
 * 右栏实时结果：没输入时是热门推荐（360kan 热榜），一打字就换成「本地命中 + 爱奇艺联想」。
 *
 * 2026-12-20 改：以前本地片单一条都对不上就整个右栏靠全网搜索，但采集站只认片名原文，
 * 错一个字就空。现在联想接口回来的标准片名一起并进来（id = -1，选中后拿片名去搜）。
 */
internal fun searchRightMovies(state: com.tvbox.app.ui.TvBoxUiState): List<com.tvbox.app.domain.Movie> {
    val q = state.searchQuery.trim()
    if (q.isEmpty()) {
        return state.searchHotPool.filter { it.name.isNotBlank() }.distinctBy { it.name }.take(18)
    }
    val local = searchRightHits(state)
    val suggested = state.searchSuggestResults.filter { it.name.isNotBlank() }
    return (local + suggested).distinctBy { it.name }.take(18)
}

/** 联想/热榜条目包装成 Movie：id = -1 表示「当前源里还没这部」，只能拿片名去搜，不能直开详情。 */
internal fun com.tvbox.app.data.SearchSuggestItem.toSearchOnlyMovie(): com.tvbox.app.domain.Movie =
    com.tvbox.app.domain.Movie(
        id = -1,
        apiLineId = "",
        apiLineName = "联想",
        name = name,
        typeId = 0,
        typeName = category,
        posterUrl = posterUrl,
        remarks = actors.ifBlank { year },
        year = year,
        area = "",
        language = "",
        actor = actors,
        director = director,
        duration = "",
        description = "",
        playSources = emptyList(),
    )

internal fun searchRightHits(state: com.tvbox.app.ui.TvBoxUiState): List<com.tvbox.app.domain.Movie> {
    val q = state.searchQuery.trim()
    if (q.isEmpty()) {
        val hot = state.searchHotPool.filter { it.name.isNotBlank() }.distinctBy { it.name }
        if (hot.isNotEmpty()) return hot.take(18)
    }
    val pool = state.movies.filter { it.name.isNotBlank() }.distinctBy { it.name }
    if (q.isEmpty()) return pool.take(18)
    val lower = q.lowercase()
    val ascii = q.all { it.code in 65..90 || it.code in 97..122 }
    val scored = pool.mapNotNull { movie ->
        val name = movie.name
        if (ascii) {
            val initials = com.tvbox.app.domain.PinyinIndex.initialsOf(name)
            when {
                initials == lower -> movie to 0
                initials.startsWith(lower) -> movie to 1
                name.lowercase().startsWith(lower) -> movie to 2
                name.lowercase().contains(lower) -> movie to 3
                else -> null
            }
        } else {
            when {
                name == q -> movie to 0
                name.startsWith(q) -> movie to 1
                name.contains(q) -> movie to 2
                else -> null
            }
        }
    }
    return scored.sortedBy { it.second }.map { it.first }.take(18)
}

class TvBoxViewModel(
    private val repository: MovieRepository = DefaultMovieRepository(),
    private val doubanHotRepository: DoubanHotRepository = DefaultDoubanHotRepository(),
    private val aiRecommendationRepository: AiRecommendationRepository = DefaultAiRecommendationRepository(),
    private val appUpdateRepository: AppUpdateRepository = DefaultAppUpdateRepositoryPlaceholder(),
    private val appSettingsRepository: AppSettingsRepository = DefaultAppSettingsRepositoryPlaceholder(),
    private val confluxSource: com.tvbox.app.conflux.ConfluxSource? = null,
    private val doubanCatalog: com.tvbox.app.data.DoubanCatalog? = null,
    private val doubanSourcePrewarmStore: com.tvbox.app.data.DoubanSourcePrewarmStore? = null,
    private val videoSourceCatalogRepository: VideoSourceCatalogRepository? = null,
    private val playbackHealthRepository: PlaybackHealthRepository = DefaultPlaybackHealthRepositoryPlaceholder(),
    private val searchSuggestRepository: com.tvbox.app.data.SearchSuggestRepository =
        com.tvbox.app.data.DefaultSearchSuggestRepository(),
    private val historyRepository: HistoryRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val _state = MutableStateFlow(TvBoxUiState())
    val state: StateFlow<TvBoxUiState> = _state.asStateFlow()

    init {
        // 片库预热：开机空闲时把常用源的分类和首屏列表写进本地 + NAS 缓存
        runCatching { com.tvbox.app.data.Prewarm.schedule(this.repository) }
    }

    private var homeJob: Job? = null
    /** 首屏快照只在进程生命周期里用一次：换源/切分类时绝不能再把旧源列表铺回去。 */
    private var homeSeedUsed = false
    /** AI 今日推荐按天缓存：同一天反复回首页不重复烧 token。 */
    private var dailyPickDay: String = ""
    private var dailyPickJob: Job? = null
    private var homeSourceProbeJob: Job? = null
    private var videoSourceSyncJob: Job? = null
    private var videoSourceSettingsLoaded = false
    private var pendingDefaultVideoSources: List<ApiLine>? = null
    private var doubanHotResolveJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var historyResumeJob: Job? = null
    /** 历史页后台给每张卡补线路缓存的任务。 */
    private var historyCacheWarmJob: Job? = null
    /** 续播线路落盘缓存（5 天有效）：命中就直接进播放页，不再现场找线路。 */
    private val resumeCache by lazy { com.tvbox.app.data.ResumeCache(com.tvbox.app.TvBoxApplication.instance) }
    private var retryDetailRequest: (() -> Unit)? = null
    private var liveJob: Job? = null
    private var douyinJob: Job? = null
    private var douyinPhoneServer: PhoneFormServer? = null
    private var tvSourcePreviewJob: Job? = null
    private var activeTvSourceForm: PhoneFormServer? = null
    private var platformLiveJob: Job? = null
    private var platformLiveResolveJob: Job? = null
    private var platformLiveRecoveryCount = 0
    private var platformLiveRecoveryInProgress = false
    private val platformLiveFavoritesMutex = Mutex()
    private val historyWriteMutex = Mutex()
    private var aiJob: Job? = null
    private var updateJob: Job? = null
    private var coverTransferServer: CoverTransferServer? = null

    // 观看时间线上报（NAS 8091 /events）：只在「开始看/换集/退出」时各报一次
    private var tvlogLastKey: String? = null
    private var tvlogLastItem: WatchHistoryItem? = null
    private var tvlogExitReported: Boolean = false
    @Volatile private var tvlogLiveExporter: (() -> Unit)? = null

    /** 播放页注册"退出前强制同步播放器真实集数/进度"的出口，避免退出记录停留在旧的一集。 */
    fun setPlaybackLiveExporter(exporter: (() -> Unit)?) {
        tvlogLiveExporter = exporter
    }

    /**
     * 打开「换海报」。
     *
     * 电视端起一个局域网小服务，屏幕上给二维码；手机扫码打开网页，
     * 上面是这张海报的原图（可长按存相册），下面是上传新图，传完电视立即换上。
     */
    fun openCoverEditor(
        movieName: String,
        posterUrl: String,
        context: android.content.Context,
        isBackdrop: Boolean = false,
    ) {
        closeCoverEditor()
        // 背景图存到一个固定 key 上，跟片名无关，这样拉哪部片子背景都不动
        val storeKey = if (isBackdrop) com.tvbox.app.data.CustomCovers.HOME_BACKDROP else movieName
        val server = CoverTransferServer(
            cacheDir = context.cacheDir,
            movieName = movieName,
            posterUrl = posterUrl,
            onSaved = { bytes ->
                viewModelScope.launch(Dispatchers.Main) {
                    val result = runCatching {
                        if (isBackdrop) CustomCovers.addHomeBackdrop(bytes) else CustomCovers.save(storeKey, bytes)
                    }
                    _state.update {
                        it.copy(
                            homeBackdropRevision = if (isBackdrop && result.isSuccess) it.homeBackdropRevision + 1
                            else it.homeBackdropRevision,
                            coverEditor = it.coverEditor?.copy(
                                hasCustom = CustomCovers.has(storeKey),
                                message = if (result.isSuccess) {
                                    if (isBackdrop) {
                                        "已添加背景图，现在共 ${CustomCovers.homeBackdropFiles().size} 张，每 5 秒自动轮一张"
                                    } else {
                                        "已换好，返回就能看到新海报"
                                    }
                                } else "这张图读不出来，换一张试试",
                            ),
                        )
                    }
                }
            },
            onClosed = {
                viewModelScope.launch(Dispatchers.Main) {
                    coverTransferServer = null
                    _state.update { it.copy(coverEditor = null) }
                }
            },
            parentScope = viewModelScope,
        )
        val url = runCatching { server.start() }.getOrNull()
        if (url == null) {
            coverTransferServer = null
            return
        }
        coverTransferServer = server
        _state.update {
            it.copy(
                coverEditor = CoverEditorState(
                    movieName = movieName,
                    isBackdrop = isBackdrop,
                    url = url,
                    hasCustom = CustomCovers.has(storeKey),
                ),
            )
        }
    }

    /** 关掉换海报弹窗，同时收掉局域网服务。 */
    fun closeCoverEditor() {
        coverTransferServer?.stop()
        coverTransferServer = null
        _state.update { it.copy(coverEditor = null) }
    }

    /** 放弃自定义图，恢复片源自带海报。 */
    fun clearHomeBackdrops() {
        CustomCovers.clearHomeBackdrops()
        _state.update {
            it.copy(
                homeBackdropRevision = it.homeBackdropRevision + 1,
                coverEditor = it.coverEditor?.copy(hasCustom = false, message = "背景图已全部清空，恢复默认剧照"),
            )
        }
    }

    fun resetCover(movieName: String) {
        CustomCovers.remove(movieName)
        if (movieName == com.tvbox.app.data.CustomCovers.HOME_BACKDROP) {
            _state.update { it.copy(homeBackdropRevision = it.homeBackdropRevision + 1) }
        }
        _state.update {
            it.copy(coverEditor = it.coverEditor?.copy(hasCustom = false, message = "已恢复默认海报"))
        }
    }

    private var updateDownloadJob: Job? = null
    private var updateInstallStateJob: Job? = null
    private var settingsWriteJob: Job? = null
    private var activeAiConfigServer: PhoneFormServer? = null
    private var activeVideoConfigServer: PhoneFormServer? = null
    private var activeLedStocksServer: PhoneFormServer? = null
    private var activePlayUrlServer: com.tvbox.app.data.PhonePlayServer? = null
    private var apiTestJob: Job? = null
    private var searchOkHoldJob: kotlinx.coroutines.Job? = null
    private var directOkHoldJob: kotlinx.coroutines.Job? = null
    private var apiManageHoldJob: kotlinx.coroutines.Job? = null
    private var phoneSearchServer: PhoneSearchServer? = null
    private var phoneSearchStartJob: Job? = null
    private var phoneSearchGeneration = 0L
    private val playbackAgent = PlaybackAgent()

    private val sourceRankStore by lazy {
        com.tvbox.app.data.SourceRankStore(com.tvbox.app.TvBoxApplication.instance)
    }
    private val sourceProbe by lazy { com.tvbox.app.data.SourceProbe() }
    private val aiSourceChannel by lazy { com.tvbox.app.data.AiSourceChannel() }
    private var metaBriefJob: Job? = null

    init {
        _state.update {
            it.copy(
                aiTastes = com.tvbox.app.data.AiTasteStore.load(),
                sourceRanks = runCatching { sourceRankStore.all() }.getOrDefault(emptyMap()),
            )
        }
        restorePendingUpdateDownload()
        val defaultApiLineId = repository.apiLines.firstOrNull()?.id.orEmpty()
        _state.update {
            it.copy(
                apiLines = repository.apiLines,
                selectedApiLineId = defaultApiLineId,
                searchHotPool = run {
                    // 冷启动先秒出上次的热榜（360kan 那份，6 小时内有效），没有才用旧片单缓存
                    val rank = com.tvbox.app.data.SearchRankCache.load()
                    if (rank.isNotEmpty()) rank.map { it.toSearchOnlyMovie() }
                    else com.tvbox.app.data.SearchHotStore.load()
                },
                searchHotFromRank = com.tvbox.app.data.SearchRankCache.load().isNotEmpty(),
            )
        }
        viewModelScope.launch {
            val settings = runCatching { appSettingsRepository.getSettings() }
                .getOrDefault(AppSettings())
            videoSourceCatalogRepository?.loadCachedSources()?.let(repository::replaceDefaultApiLines)
            repository.updateCustomApiLines(settings.customVideoApiLines.toApiLines())
            repository.setConfluxSourcesEnabled(settings.confluxSourcesEnabled)
            if (settings.doubanLibraryEnabled) loadDoubanLibrary()
            val availableApiLines = repository.apiLines
            val selectedApiLineId = settings.homeApiLineId
                .takeIf { apiLineId -> availableApiLines.any { it.id == apiLineId } }
                ?: availableApiLines.firstOrNull()?.id.orEmpty()
            val playbackHealth = runCatching { playbackHealthRepository.getSnapshot() }
                .getOrDefault(PlaybackHealthSnapshot())
            _state.update {
                it.copy(
                    apiLines = availableApiLines,
                    selectedApiLineId = selectedApiLineId,
                    appSettings = settings,
                    appSettingsLoaded = true,
                    playbackHealth = playbackHealth,
                )
            }
            // 豆瓣公开接口 2020 年后就要求 apikey，留着"豆瓣热播"当默认只会让首页一直空转。
            if (_state.value.homeFeedMode == HomeFeedMode.DoubanHot) {
                _state.update { it.copy(homeFeedMode = HomeFeedMode.Catalog, doubanHotFallbackActive = false) }
            }
            loadHistory()
            videoSourceSettingsLoaded = true
            syncVideoSources()
            // 片库开着就趁首页这会儿后台把源站数据悄悄预热，用户点进片库时已经就绪。
            if (settings.doubanLibraryEnabled) prewarmDoubanLibrary()
            if (settings.homeSourcePromptHandled) {
                // 首页已经不放片单了，启动时没必要再打一轮首页接口：
                // 开机直接就是背景 + 导航，进「全网推荐」才联网。
            } else {
                _state.update { it.copy(homeSourcePicker = HomeSourcePickerState(onboarding = true)) }
                startHomeSourceProbe()
            }
            if (settings.checkUpdatesOnStartup) {
                // 静默：检查到就后台下载，不打断任何操作
                checkForAppUpdateInBackground()
            }
            // 画像云备份：开机一分钟后再动，别和起播/首页抢网络；超过 12 小时没备份就补一次
            refreshProfileBackupState()
            viewModelScope.launch {
                kotlinx.coroutines.delay(60_000L)
                val sinceLast = System.currentTimeMillis() - com.tvbox.app.data.ProfileBackup.lastBackupAt()
                if (com.tvbox.app.data.ProfileBackup.token().isNotBlank() && sinceLast > 12 * 3600_000L) {
                    backupProfileNow()
                }
            }
            // 看片过程中也每隔 20 分钟摸一次版本，有新包就在后台悄悄拉下来；
            // 顺手兜底画像云备份：超过 12 小时没传成功就补一次（失败了下轮继续重试）
            viewModelScope.launch {
                while (true) {
                    kotlinx.coroutines.delay(20 * 60 * 1000L)
                    if (_state.value.appSettings.checkUpdatesOnStartup) checkForAppUpdateInBackground()
                    runCatching {
                        if (com.tvbox.app.data.ProfileBackup.token().isNotBlank() &&
                            _state.value.profileBackupBusy.not()
                        ) {
                            val since = System.currentTimeMillis() - com.tvbox.app.data.ProfileBackup.lastBackupAt()
                            if (since > 12 * 3600_000L) backupProfileNow()
                        }
                    }
                }
            }
        }
    }

    fun syncVideoSources() {
        val catalog = videoSourceCatalogRepository ?: return
        if (!videoSourceSettingsLoaded || videoSourceSyncJob?.isActive == true) return
        videoSourceSyncJob = viewModelScope.launch {
            try {
                catalog.refreshSources()?.let { pendingDefaultVideoSources = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A network or verification failure leaves the active list intact.
            }
        }
    }

    // Apply only at navigation or refresh boundaries so a scan or playback keeps its source set.
    private fun applyPendingVideoSources(): Boolean {
        val pending = pendingDefaultVideoSources ?: return false
        val state = _state.value
        if (state.homeSourcePicker != null) return false
        pendingDefaultVideoSources = null
        repository.replaceDefaultApiLines(pending)
        val lines = repository.apiLines
        if (lines == state.apiLines) return false
        val active = lines.firstOrNull { it.id == state.selectedApiLineId }
            ?: lines.firstOrNull { it.id == state.appSettings.homeApiLineId }
            ?: lines.firstOrNull()
        val homeChanged = active != state.selectedApiLine
        if (homeChanged) homeJob?.cancel()
        _state.update {
            if (homeChanged) {
                it.copy(
                    apiLines = lines,
                    selectedApiLineId = active?.id.orEmpty(),
                    selectedParentCategoryId = null,
                    selectedCategoryId = null,
                    categories = emptyList(),
                    movies = emptyList(),
                    doubanHotMovies = emptyList(),
                    page = 1,
                    pageCount = 1,
                    total = 0,
                    homeError = null,
                    homeNotice = null,
                )
            } else it.copy(apiLines = lines)
        }
        return homeChanged
    }

    fun refreshHome(forceRefresh: Boolean = false) {
        if (forceRefresh) com.tvbox.app.data.DohDns.clearCache()
        if (_state.value.screen == TvScreen.Home) applyPendingVideoSources()
        _state.update { state ->
            if (state.homeFeedMode == HomeFeedMode.DoubanHot) {
                state.copy(doubanHotFallbackActive = false, homeNotice = null)
            } else {
                state
            }
        }
        loadHomePage(reset = true, forceRefresh = forceRefresh)
    }

    fun selectDoubanHot() {
        val current = _state.value
        if (current.isShowingDoubanHot && current.doubanHotMovies.isNotEmpty()) return
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.DoubanHot,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                movies = emptyList(),
                doubanHotMovies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectParentCategory(parentCategoryId: Int) {
        val current = _state.value
        if (current.selectedParentCategoryId == parentCategoryId && current.selectedCategoryId == null) return
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.Catalog,
                selectedParentCategoryId = parentCategoryId,
                selectedCategoryId = null,
                movies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectChildCategory(categoryId: Int) {
        val current = _state.value
        if (current.selectedCategoryId == categoryId) return
        val parentCategoryId = current.categories
            .firstOrNull { it.id == categoryId }
            ?.parentId
            ?.takeIf { it > 0 }
            ?: current.selectedParentCategoryId
        _state.update {
            it.copy(
                homeFeedMode = HomeFeedMode.Catalog,
                selectedParentCategoryId = parentCategoryId,
                selectedCategoryId = categoryId,
                movies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
            )
        }
        loadHomePage(reset = true)
    }

    fun selectApiLine(apiLineId: String) {
        updateHomeApiLine(apiLineId)
    }

    /** 首页没内容时，遥控器左右移动选中项。 */
    fun moveHomeEmptyCursor(delta: Int) {
        _state.update { it.copy(homeEmptyCursor = ((it.homeEmptyCursor + delta) % 4 + 4) % 4) }
    }

    /** 首页没内容时，确认键执行当前选中项。 */
    fun runHomeEmptyAction() {
        when (_state.value.homeEmptyCursor) {
            0 -> refreshHome(forceRefresh = true)
            1 -> openHomeSourcePicker()
            2 -> selectDoubanHot()
            else -> uploadDiagnostics()
        }
    }

    /** 首页只剩一排导航：左右切换，按确认才进页面（用户明确要求恢复这个手感）。 */
    fun moveHomeNavCursor(dx: Int, dy: Int) {
        val s = _state.value
        val inDaily = s.homeNavCursor == HOME_DAILY_FOCUS
        if (dy > 0) {
            // 顶栏按「下」落到 AI 推荐区；已在推荐区就往下切一部，到底停住
            if (!inDaily && s.dailyPick.isNotEmpty()) {
                _state.update { it.copy(homeNavCursor = HOME_DAILY_FOCUS, dailyPickCursor = 0) }
            } else if (inDaily && s.dailyPick.isNotEmpty()) {
                // 到尾部就绕回第一条，一直按下去能循环看
                _state.update { it.copy(dailyPickCursor = (it.dailyPickCursor + 1) % it.dailyPick.size) }
            }
            return
        }
        if (dy < 0) {
            if (inDaily) {
                if (s.dailyPickCursor > 0) {
                    _state.update { it.copy(dailyPickCursor = it.dailyPickCursor - 1) }
                } else {
                    _state.update { it.copy(homeNavCursor = 0) }
                }
            }
            return
        }
        if (dx == 0 || inDaily) return
        _state.update { state ->
            val next = (state.homeNavCursor + dx).coerceIn(0, HOME_TOP_COUNT - 1)
            state.copy(homeNavCursor = next)
        }
    }

    /** 首页按返回：光标在 AI 推荐区时先退回顶栏第一项「片库」，别直接把 App 退了。 */
    fun homeBackFromDaily(): Boolean {
        val s = _state.value
        if (s.screen != TvScreen.Home || s.homeNavCursor != HOME_DAILY_FOCUS) return false
        _state.update { it.copy(homeNavCursor = 0, dailyPickCursor = 0) }
        return true
    }

    /** 首页确认键：按新的导航顺序执行。 */
    fun runHomeNavCursor(context: android.content.Context) {
        if (_state.value.homeNavCursor == HOME_DAILY_FOCUS) {
            openDailyPickAt(_state.value.dailyPickCursor)
            return
        }
        when (_state.value.homeNavCursor) {
            0 -> openNetPicks()
            1 -> openHistory()
            2 -> openSearch()
            3 -> openAiRecommend()
            4 -> openSettings()
            else -> openSettings()
        }
    }

    /** 首页遥控器当前停留的那部：停在卡片行就取那张卡，停在顶部/按钮行就取主视觉。 */
    private fun focusedHomeMovie(s: TvBoxUiState): Movie? {
        val strip = s.movies.drop(1)
        val index = s.homeNavCursor - HOME_CARD_BASE
        return if (index >= 0 && strip.isNotEmpty()) strip[index % strip.size] else s.movies.firstOrNull()
    }

    /** 首页已经有内容、并且没有弹窗时，才接管方向键。 */
    fun isHomeInteractive(): Boolean {
        val current = _state.value
        return current.screen == TvScreen.Home &&
            current.homeSourcePicker == null &&
            current.coverEditor == null &&
            !current.homeLoading
    }

    /** 把现场日志整份传到 GitHub issue，用户在电视上点一下就够，不用拍照。 */
    fun uploadDiagnostics() {
        viewModelScope.launch {
            val crash = com.tvbox.app.data.CrashLog.last()
            val snapshot = buildString {
                append(com.tvbox.app.data.DiagLog.dump())
                if (!crash.isNullOrBlank()) append("\n\n[上次崩溃]\n").append(crash)
            }
            val tail = snapshot.takeLast(260).replace("\n", "  |  ")
            _state.update { it.copy(homeDiag = "上传中… 最近一条：$tail") }
            // OkHttp 的同步调用必须离开主线程，上一版就是漏了这层才报 NetworkOnMainThreadException
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val report = buildString {
                        append("version=").append(com.tvbox.app.BuildConfig.VERSION_NAME).append('\n')
                        append("sdk=").append(android.os.Build.VERSION.SDK_INT).append('\n')
                        append("device=").append(android.os.Build.MODEL).append('\n')
                        append("apiLine=").append(_state.value.selectedApiLineId).append('\n')
                        append("dns=").append(com.tvbox.app.data.DohDns.lastMode).append('\n')
                        append("\n").append(snapshot)
                    }
                    com.tvbox.app.data.DiagUploader.upload(report)
                }
            }
            _state.update {
                it.copy(
                    homeDiag = result.getOrElse { error ->
                        "上传失败：" + (error.message ?: error::class.java.simpleName) + "  最近：$tail"
                    },
                )
            }
        }
    }

    /** 首页当前是否处在"没内容、等用户点按钮"的空态。 */
    fun isHomeEmpty(): Boolean {
        val cur = _state.value
        // 首页已经不再展示片单，没有"空态引导"这回事了
        return false
    }

    /* ---------------- 全网推荐：全量片库 + 强筛选（数据全从用户挂的采集源拉） ---------------- */

    private var netPicksJob: Job? = null
    /** 续拉时连续跳过的坏页数量：慢源卡住就不等它，跳过去接着拉，超过 3 次才认输。 */
    private var netPicksSkipStreak = 0
    private var netPicksCatsLine: String = ""
    private var netPicksWarmJob: Job? = null

    /**
     * 开机静默预取「全网推荐」首屏。
     *
     * 以前每次进这个页面都要现场拉分类 + 第一页，转好几秒；现在进程起来后就在后台抓一次，
     * 落盘 + 进内存，用户真正点进去时直接铺满。十分钟内已经抓过就不再重复打接口。
     */
    fun warmNetPicksInBackground() {
        val lineId = netPicksLineId()
        if (lineId.isBlank()) return
        if (_state.value.screen == TvScreen.NetPicks) return
        if (netPicksWarmJob?.isActive == true) return
        val fresh = NetPicksSnapshotStore.ageMs() < NET_PICKS_WARM_FRESH_MS &&
            NetPicksSnapshotStore.savedApiLineId() == lineId
        if (fresh) return
        netPicksWarmJob = viewModelScope.launch {
            runCatching {
                if (netPicksCatsLine != lineId || _state.value.netPicksCats.isEmpty()) {
                    val cats = repository.getCategories(lineId)
                    if (cats.isNotEmpty()) {
                        netPicksCatsLine = lineId
                        NetPicksSnapshotStore.saveCats(lineId, cats)
                        _state.update { it.copy(netPicksCats = cats) }
                    }
                }
                val page = repository.getMovies(lineId, 1, null)
                if (page.movies.isNotEmpty()) {
                    NetPicksSnapshotStore.save(lineId, page.movies)
                    _state.update { s ->
                        // 用户已经在页面里翻别的分类/页了，就不要拿预热结果去覆盖
                        if (s.screen == TvScreen.NetPicks || s.netPicksItems.isNotEmpty() || s.netPicksTab != 0) {
                            s
                        } else {
                            s.copy(
                                netPicksItems = page.movies,
                                netPicksPage = 1,
                                netPicksPageCount = page.pageCount,
                                netPicksTotal = page.total,
                                netPicksLoading = false,
                                netPicksError = null,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun netPicksLineId(): String =
        _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId

    /** 顶部一级分类列表：完全照抄当前源 ac=list 返回的顶级分类。 */
    fun netPicksTabs(): List<Pair<Int, String>> = netPicksTabsFrom(_state.value.netPicksCats)

    /** 当前选中的一级分类在源里的 type_id（0 = 全部）。 */
    fun netPicksTabTypeId(tab: Int): Int = netPicksTabs().getOrNull(tab)?.first ?: 0

    fun netPicksTabLabel(tab: Int): String = netPicksTabs().getOrNull(tab)?.second ?: "全部"

    /**
     * 弹层「类型」那组的候选：跟着一级分类变，全部 tab 时把所有二级分类都摊开。
     *
     * 采集源自己的分类很脏：把「国产剧 / 香港剧 / 韩国剧 / 欧美剧」这种地区也塞在类型里，
     * 和下面的「地区」行完全重复。这里按地区词剔掉，只留真正的题材（喜剧 / 悬疑 / 古装…），
     * 再按常见程度排序，找片时一眼看到的是「看什么类型」而不是「哪个国家拍的」。
     */
    fun netPicksTypeOptionsFor(tab: Int): List<Pair<Int, String>> {
        val cats = _state.value.netPicksCats
        val tops = cats.filter { it.parentId == 0 }
        val subs = if (tab == 0) {
            val topIds = tops.map { it.id }.toSet()
            cats.filter { it.parentId in topIds }
        } else {
            val top = netPicksTabTypeId(tab)
            cats.filter { it.parentId == top }
        }
        val genres = subs.distinctBy { it.id }.filterNot { netPicksIsRegionType(it.name) }
        val sorted = genres.sortedBy { p -> NET_PICKS_GENRE_ORDER.indexOfFirst { p.name.startsWith(it) }.let { if (it < 0) 99 else it } }
        return listOf(0 to "全部类型") + sorted.map { it.id to it.name }
    }

    private fun filterOptionCount(s: TvBoxUiState, row: Int): Int = when (row) {
        0 -> netPicksTabs().size
        1 -> netPicksTypeOptionsFor(s.netPicksTab).size
        2 -> NET_PICKS_AREAS.size
        3 -> NET_PICKS_YEARS.size
        4 -> NET_PICKS_SORTS.size
        else -> 1
    }

    fun openNetPicks() {
        val lineId = netPicksLineId()
        val s0 = _state.value
        // 首屏优先用开机预取的快照：有内容就立刻铺，网络刷新在后面悄悄跑
        val seed = if (s0.netPicksItems.isEmpty()) NetPicksSnapshotStore.load(lineId) else emptyList()
        val cachedCats = if (s0.netPicksCats.isEmpty()) NetPicksSnapshotStore.loadCats() else s0.netPicksCats
        val items = if (s0.netPicksItems.isEmpty()) seed else s0.netPicksItems
        // 快照是「全部 / 全部类型 / 全部地区年份」的第一页；用它铺屏时筛选条件也一并回到默认，才对得上
        val resetFilter = s0.netPicksItems.isEmpty() && seed.isNotEmpty()
        _state.update {
            it.copy(
                screen = TvScreen.NetPicks,
                netPicksCursor = 0,
                netPicksZone = 1,
                netPicksRegion = 0,
                netPicksError = null,
                netPicksLoading = false,
                netPicksFilterOpen = true,
                netPicksFilterRow = 0,
                netPicksFilterCol = if (resetFilter) 0 else it.netPicksTab,
                netPicksCats = cachedCats,
                netPicksItems = items,
                netPicksTab = if (resetFilter) 0 else it.netPicksTab,
                netPicksTypeId = if (resetFilter) 0 else it.netPicksTypeId,
                netPicksArea = if (resetFilter) 0 else it.netPicksArea,
                netPicksYear = if (resetFilter) 0 else it.netPicksYear,
                netPicksSort = if (resetFilter) 0 else it.netPicksSort,
            )
        }
        if (cachedCats.isNotEmpty()) netPicksCatsLine = lineId
        val cachedPage = NetPicksSnapshotStore.savedPage()
        if (seed.isNotEmpty() && cachedPage > 0 && cachedPage < NET_PICKS_AUTOFILL_PAGES) {
            // 有缓存：先照旧铺屏，然后从上次停下的那一页之后接着拉，只补新增的
            _state.update { it.copy(netPicksPage = cachedPage) }
            loadNetPicks(reset = false, silent = true)
        } else {
            loadNetPicks(reset = true, silent = items.isNotEmpty(), keepExisting = true)
        }
    }

    fun switchNetPicksTab(index: Int) {
        val tab = index.coerceIn(0, (netPicksTabs().size - 1).coerceAtLeast(0))
        if (_state.value.netPicksTab == tab) return
        _state.update {
            it.copy(
                netPicksTab = tab,
                netPicksTypeId = 0,
                netPicksGenre = 0,
                netPicksItems = emptyList(),
                netPicksCursor = 0,
                netPicksEnd = false,
            )
        }
        loadNetPicks(reset = true)
    }

    private fun loadNetPicks(reset: Boolean, silent: Boolean = false, keepExisting: Boolean = false) {
        netPicksJob?.cancel()
        if (reset) netPicksSkipStreak = 0
        val lineId = netPicksLineId()
        if (lineId.isBlank()) {
            _state.update {
                it.copy(
                    netPicksLoading = false,
                    netPicksLoadingMore = false,
                    netPicksError = "还没选片源，先去设置里加一个源",
                )
            }
            return
        }
        val firstPage = if (reset) 1 else _state.value.netPicksPage + 1
        netPicksJob = viewModelScope.launch {
            _state.update {
                if (reset) {
                    it.copy(
                        // 已有快照铺屏时静默刷新：不显示「正在筛选」，用户感觉不到在联网
                        netPicksLoading = !silent,
                        netPicksError = null,
                        netPicksPage = 1,
                        netPicksEnd = false,
                    )
                } else {
                    it.copy(netPicksLoadingMore = true)
                }
            }
            runCatching {
                if (netPicksCatsLine != lineId || _state.value.netPicksCats.isEmpty()) {
                    val cats = repository.getCategories(lineId)
                    netPicksCatsLine = lineId
                    _state.update { it.copy(netPicksCats = cats) }
                }
                val snapshot = _state.value
                val pickedTypeId = snapshot.netPicksTypeId.takeIf { it > 0 }
                val topId = netPicksTabTypeId(snapshot.netPicksTab).takeIf { it > 0 }
                // 采集源只认最末级分类：「电影片」「连续剧」这些父分类下几乎没直挂内容，
                // 按父分类拉只有个位数。所以选一个大类时，把它和它的子分类一起并发抓，合并成一片墙。
                val sectionTypeIds: List<Int> = when {
                    pickedTypeId != null -> listOf(pickedTypeId)
                    topId != null -> listOf(topId) +
                        snapshot.netPicksCats.filter { it.parentId == topId }.map { it.id }.take(12)
                    else -> emptyList()
                }
                val filtering = snapshot.netPicksArea > 0 || snapshot.netPicksYear > 0
                // 2026-12-14 解除屏蔽：短剧 / 漫剧 / 动漫 / 动画 的子分类也一起进 goodTypeIds
                val goodTypeIds: List<Int> = snapshot.netPicksCats
                    .filter { it.parentId == 0 }
                    .filter { top ->
                        val n = top.name
                        n.contains("电影") || n.contains("剧") || n.contains("综艺") ||
                            n.contains("动漫") || n.contains("动画")
                    }
                    .flatMap { top -> snapshot.netPicksCats.filter { it.parentId == top.id }.map { it.id }.take(4) }
                val result: PagedMovies = when {
                    sectionTypeIds.isNotEmpty() ->
                        repository.getMoviesByTypeIds(lineId, firstPage, sectionTypeIds)
                    firstPage == 1 -> {
                        // 「全部」不再拿源的全站最新：那个列表长期被 AI 短剧刷屏。
                        // 换成豆瓣热播榜片名，回源按片名搜索匹配，匹配到的才铺上来。
                        val (picked, line) = doubanDrivenPicks(lineId, NET_PICKS_DOUBAN_LIMIT)
                        if (picked.isEmpty()) {
                            // 豆瓣没匹配上就退回源最新多抓几页
                            null
                        } else {
                            PagedMovies(
                                page = 1,
                                // 不写 1：写 1 会让翻页立刻判定到底，后面就拉不动了
                                pageCount = NET_PICKS_AUTOFILL_PAGES,
                                // 不写 42：这个数只是豆瓣榜匹配到的量，会被误读成「源里就这么多片」
                                total = 0,
                                apiLine = line ?: snapshot.netPicksCats.let { com.tvbox.app.domain.ApiLine(lineId, lineId, emptyList()) },
                                categories = snapshot.netPicksCats,
                                movies = picked,
                            )
                        }
                    }
                    // 默认视图往后翻：只从电影/剧/综艺的子分类里抓，避开漫剧刷屏的那批
                    goodTypeIds.isNotEmpty() ->
                        repository.getMoviesByTypeIds(lineId, firstPage, goodTypeIds)
                    else -> repository.getMovies(lineId, firstPage, null)
                } ?: run {
                    // 兜底：源最新连抓 4 页
                    coroutineScope {
                        (1..4).map { p ->
                            async { runCatching { repository.getMovies(lineId, p, null) } }
                        }.awaitAll().mapNotNull { it.getOrNull() }.firstOrNull()
                            ?: throw IllegalStateException("分类数据加载失败")
                    }
                }
                result
            }.onSuccess { paged ->
                netPicksSkipStreak = 0
                val raw = paged.movies
                val gotPage = paged.page
                _state.update { s ->
                    val incoming = applyNetPicksFilters(raw, s)
                    val merged = if (reset && !keepExisting) {
                        // 换分类 / 换筛选：整片墙换掉
                        incoming
                    } else {
                        // 打开页面或后台续拉：已经铺好的片原样留在前面，新拉到的接在最后。
                        // 片墙只往下长，不顶动用户正在看的那一屏，光标也不会被顶走。
                        (s.netPicksItems + incoming).distinctBy { "${it.apiLineId}-${it.id}" }
                    }
                    s.copy(
                        netPicksItems = merged,
                        netPicksLoading = false,
                        netPicksLoadingMore = false,
                        netPicksPage = gotPage,
                        netPicksPageCount = paged.pageCount,
                        netPicksTotal = paged.total,
                        netPicksCats = paged.categories.ifEmpty { s.netPicksCats },
                        netPicksEnd = gotPage >= paged.pageCount || gotPage >= NET_PICKS_MAX_PAGES,
                        netPicksError = if (reset && merged.isEmpty()) {
                            if (raw.isNotEmpty()) {
                                "这个分类这批没拉上来：按右键去片墙继续往后翻，或换个分类"
                            } else {
                                "这个源这个分类没片，换个类型或换片源"
                            }
                        } else {
                            null
                        },
                    )
                }
                // 只把「默认视图的第一页」当快照：用户自己筛过的结果不能污染开机预取
                val after = _state.value
                // 默认视图不筛任何条件时，把已经铺出来的整墙都落盘：下次冷启动直接有，不用重新拉
                if (after.netPicksTab == 0 && after.netPicksTypeId == 0 && after.netPicksArea == 0 &&
                    after.netPicksYear == 0 && after.netPicksSort == 0 &&
                    after.netPicksItems.isNotEmpty()
                ) {
                    NetPicksSnapshotStore.save(lineId, after.netPicksItems, after.netPicksPage)
                }
                // 默认视图：首屏铺出来后继续在后台一页页往下拉，打开就是一大墙，随便挑
                // 不管默认视图还是用户自己筛过，都在后台继续往下铺：
                // 年份/排序是本地过滤，只拿第一页筛当然只剩十几部，必须把页数拉够。
                val cur = _state.value
                if (cur.netPicksError == null && !cur.netPicksEnd &&
                    cur.netPicksItems.size < NET_PICKS_AUTOFILL_TARGET &&
                    cur.netPicksPage < NET_PICKS_AUTOFILL_PAGES
                ) {
                    val tabAt = cur.netPicksTab
                    val typeAt = cur.netPicksTypeId
                    val areaAt = cur.netPicksArea
                    val yearAt = cur.netPicksYear
                    val sortAt = cur.netPicksSort
                    viewModelScope.launch {
                        kotlinx.coroutines.delay(150)
                        val now = _state.value
                        if (now.netPicksTab == tabAt && now.netPicksTypeId == typeAt &&
                            now.netPicksArea == areaAt && now.netPicksYear == yearAt &&
                            now.netPicksSort == sortAt &&
                            !now.netPicksLoading && !now.netPicksLoadingMore && !now.netPicksEnd
                        ) {
                            loadNetPicks(reset = false, silent = true)
                        }
                    }
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                val now = _state.value
                // 已经铺出内容时，某一页卡住/超时不让它把整个片库卡死：
                // 直接跳过这一页继续往下拉，连续跳 3 次还不行才把错误抛给用户。
                if (now.netPicksItems.isNotEmpty() && !now.netPicksEnd &&
                    netPicksSkipStreak < 3 && now.netPicksPage < NET_PICKS_AUTOFILL_PAGES
                ) {
                    netPicksSkipStreak++
                    val nextPage = now.netPicksPage + 1
                    _state.update {
                        it.copy(
                            netPicksLoading = false,
                            netPicksLoadingMore = false,
                            netPicksPage = nextPage,
                            netPicksError = null,
                        )
                    }
                    loadNetPicks(reset = false, silent = true)
                    return@onFailure
                }
                _state.update {
                    it.copy(
                        netPicksLoading = false,
                        netPicksLoadingMore = false,
                        netPicksError = error.userMessage(),
                    )
                }
            }
        }
    }

    /** 地区 / 年份 / 排序都是本地条件，接口只认分类和页码。 */
    private fun applyNetPicksFilters(list: List<Movie>, s: TvBoxUiState): List<Movie> {
        var out = list
        if (s.netPicksArea > 0) {
            val area = NET_PICKS_AREAS.getOrNull(s.netPicksArea).orEmpty()
            val known = NET_PICKS_AREAS.drop(1).dropLast(1)
            out = out.filter { m ->
                val a = m.area
                when (area) {
                    "大陆" -> a.contains("大陆") || a.contains("内地")
                    "香港" -> a.contains("香港")
                    "台湾" -> a.contains("台湾")
                    "其他" -> a.isNotBlank() && known.none { a.contains(it) }
                    else -> a.contains(area)
                }
            }
        }
        if (s.netPicksYear > 0) {
            val label = NET_PICKS_YEARS.getOrNull(s.netPicksYear).orEmpty()
            out = out.filter { m ->
                val y = m.year.toIntOrNull() ?: 0
                when (label) {
                    "2015-2019" -> y in 2015..2019
                    "2010-2014" -> y in 2010..2014
                    "更早" -> y in 1..2009
                    else -> m.year.contains(label)
                }
            }
        }
        // 2026-12-14 按用户要求解除压制：短剧 / 漫剧 / 动漫 不再从默认视图里挡掉，
        // 片源给什么就展示什么，排序也只剩口味/年份/片名这几档。
        return when (s.netPicksSort) {
            // 0 = 我的口味（默认）：按口味库 + 观看历史打分
            0 -> com.tvbox.app.data.TasteRanker.rank(
                movies = out,
                tastes = com.tvbox.app.data.AiTasteStore.load(),
                history = s.historyItems,
                favorites = s.favorites,
                typeSignals = com.tvbox.app.data.TasteSignalStore.scores(),
            )
            // 1 = 最新上架：源接口原顺序（采集站本来就按更新时间倒序给）
            1 -> out
            2 -> out.sortedByDescending { it.year.toIntOrNull() ?: 0 }
            3 -> out.sortedBy { it.year.toIntOrNull() ?: 9999 }
            else -> out.sortedBy { it.name }
        }
    }

    fun openNetPicksFilter(row: Int = 0) {
        _state.update {
            val r = row.coerceIn(0, NET_PICKS_FILTER_ROWS - 1)
            it.copy(
                netPicksFilterOpen = true,
                netPicksFilterRow = r,
                netPicksFilterCol = when (r) {
                    0 -> it.netPicksTab
                    1 -> it.netPicksGenre
                    2 -> it.netPicksArea
                    3 -> it.netPicksYear
                    else -> it.netPicksSort
                },
            )
        }
    }

    /** 点一下就生效：写值 + 立刻重拉列表，不需要再点确定。 */
    fun applyNetPicksFilterSelection(row: Int, col: Int) {
        _state.update { st ->
            val updated = when (row) {
                0 -> st.copy(
                    netPicksTab = col.coerceIn(0, (netPicksTabs().size - 1).coerceAtLeast(0)),
                    netPicksTypeId = 0,
                    netPicksGenre = 0,
                )
                1 -> {
                    val option = netPicksTypeOptionsFor(st.netPicksTab).getOrNull(col)
                    st.copy(netPicksGenre = col, netPicksTypeId = option?.first ?: 0)
                }
                2 -> st.copy(netPicksArea = col.coerceIn(0, NET_PICKS_AREAS.size - 1))
                3 -> st.copy(netPicksYear = col.coerceIn(0, NET_PICKS_YEARS.size - 1))
                else -> st.copy(netPicksSort = col.coerceIn(0, NET_PICKS_SORTS.size - 1))
            }
            updated.copy(netPicksFilterRow = row, netPicksFilterCol = col, netPicksCursor = 0)
        }
        // 面板保持展开，下面的列表直接换；旧列表先留着，新数据到了再替换，不闪白
        loadNetPicks(reset = true)
    }

    fun resetNetPicksFilters() {
        _state.update {
            it.copy(
                netPicksTab = 0,
                netPicksTypeId = 0,
                netPicksGenre = 0,
                netPicksArea = 0,
                netPicksYear = 0,
                netPicksSort = 0,
                netPicksFilterRow = 0,
                netPicksFilterCol = 0,
                netPicksCursor = 0,
                netPicksEnd = false,
            )
        }
        loadNetPicks(reset = true)
    }

    /** 返回键第一下：收起筛选面板，让整屏还给海报墙，光标落到图上。 */
    fun collapseNetPicksPanel() {
        _state.update {
            it.copy(
                netPicksFilterOpen = false,
                netPicksZone = if (it.netPicksItems.isNotEmpty()) 2 else 1,
                netPicksCursor = it.netPicksCursor.coerceIn(0, (it.netPicksItems.size - 1).coerceAtLeast(0)),
            )
        }
    }

    fun isNetPicksPanelOpen(): Boolean =
        _state.value.screen == TvScreen.NetPicks && !_state.value.appSettings.doubanLibraryEnabled && _state.value.netPicksFilterOpen

    fun closeNetPicksFilter(apply: Boolean = true) {
        _state.update { it.copy(netPicksFilterOpen = false) }
    }

    /** 面板方向键：上下换组（分类/类型/地区/年份/排序），左右选值；选中即生效不再等确定。 */
    fun moveNetPicksFilter(dx: Int, dy: Int) {
        _state.update { st ->
            if (dy != 0) {
                val row = (st.netPicksFilterRow + if (dy > 0) 1 else -1)
                    .coerceIn(0, NET_PICKS_FILTER_ROWS - 1)
                val size = filterOptionCount(st, row)
                val cur = when (row) {
                    0 -> st.netPicksTab
                    1 -> st.netPicksGenre
                    2 -> st.netPicksArea
                    3 -> st.netPicksYear
                    else -> st.netPicksSort
                }
                st.copy(netPicksFilterRow = row, netPicksFilterCol = cur.coerceIn(0, (size - 1).coerceAtLeast(0)))
            } else {
                val row = st.netPicksFilterRow
                val size = filterOptionCount(st, row)
                val col = (st.netPicksFilterCol + if (dx > 0) 1 else -1).coerceIn(0, (size - 1).coerceAtLeast(0))
                st.copy(netPicksFilterCol = col)
            }
        }
    }

    /** 遥控器在某个值上按 OK：直接按这个值筛，不关面板。 */
    fun runNetPicksFilter() {
        val s = _state.value
        applyNetPicksFilterSelection(s.netPicksFilterRow, s.netPicksFilterCol)
    }

    fun isNetPicksFiltering(): Boolean =
        _state.value.screen == TvScreen.NetPicks && !_state.value.appSettings.doubanLibraryEnabled && _state.value.netPicksFilterOpen

    fun openBackdrops() {
        _state.update {
            it.copy(screen = TvScreen.Backdrops, backdropCursor = 0, backdropMoveMode = false,
                backdropCount = com.tvbox.app.data.CustomCovers.homeBackdropFiles().size)
        }
    }

    fun refreshBackdrops() {
        _state.update {
            it.copy(backdropCount = com.tvbox.app.data.CustomCovers.homeBackdropFiles().size,
                backdropCursor = it.backdropCursor.coerceAtMost(
                    com.tvbox.app.data.CustomCovers.homeBackdropFiles().size,
                ))
        }
    }

    fun isBackdropsInteractive(): Boolean = _state.value.screen == TvScreen.Backdrops

    fun moveBackdropsCursor(dx: Int, dy: Int) {
        val snap = _state.value
        // 排序模式：左右直接把这幅图跟邻居换位置，换完立刻存盘，界面按新顺序重排
        if (snap.backdropMoveMode && dx != 0) {
            val from = snap.backdropCursor - 1
            val to = from + dx
            val count = com.tvbox.app.data.CustomCovers.homeBackdropFiles().size
            if (from in 0 until count && to in 0 until count) {
                com.tvbox.app.data.CustomCovers.moveHomeBackdrop(from, to)
                _state.update {
                    it.copy(
                        backdropCursor = to + 1,
                        backdropCount = com.tvbox.app.data.CustomCovers.homeBackdropFiles().size,
                        homeBackdropRevision = it.homeBackdropRevision + 1,
                    )
                }
            }
            return
        }
        _state.update { s ->
            val max = s.backdropCount
            val perRow = 4
            var cur = s.backdropCursor
            if (dx != 0) cur = (cur + dx).coerceIn(0, max) else if (dy != 0) cur = (cur + dy * perRow).coerceIn(0, max)
            s.copy(backdropCursor = cur)
        }
    }

    fun toggleBackdropMoveMode() {
        _state.update {
            if (it.backdropCursor == 0) it.copy(backdropMoveMode = false) else it.copy(backdropMoveMode = !it.backdropMoveMode)
        }
    }

    fun exitBackdropMoveMode() {
        _state.update { it.copy(backdropMoveMode = false) }
    }

    /** OK：第一格是新增（扫码上传），其余格是删掉这张。 */
    fun runBackdropsCursor(context: android.content.Context) {
        val s = _state.value
        if (s.backdropMoveMode) {
            exitBackdropMoveMode()
            return
        }
        if (s.backdropCursor == 0) {
            openCoverEditor(
                movieName = "首页背景",
                posterUrl = "",
                context = context,
                isBackdrop = true,
            )
        }
    }

    /** 长按 OK 才会走到这里：删掉光标所在的那张背景图。 */
    fun deleteBackdropAtCursor() {
        val s = _state.value
        if (s.backdropCursor == 0) return
        com.tvbox.app.data.CustomCovers.removeHomeBackdrop(s.backdropCursor - 1)
        _state.update {
            it.copy(
                homeBackdropRevision = it.homeBackdropRevision + 1,
                backdropCursor = (it.backdropCursor - 1).coerceAtLeast(0),
                backdropCount = com.tvbox.app.data.CustomCovers.homeBackdropFiles().size,
            )
        }
    }

    fun isNetPicksInteractive(): Boolean =
        _state.value.screen == TvScreen.NetPicks && !_state.value.appSettings.doubanLibraryEnabled && !_state.value.phoneSearchDialogVisible

    /**
     * 全网推荐页方向键，按用户给的东曦影视那套走：
     * 上面一排一级分类 + 下面 类型/地区/年份/排序 四行同时平铺，
     * 上下换行、左右换值，一路按到片墙就去看片。
     */
    fun moveNetPicksCursor(dx: Int, dy: Int) {
        _state.update { s ->
            val count = s.netPicksItems.size
            when (s.netPicksZone) {
                // 0 / 1 都在筛选面板上：0 是最上面那行一级分类
                0, 1 -> {
                    if (dy > 0 && s.netPicksFilterRow >= NET_PICKS_FILTER_ROWS - 1) {
                        if (count > 0) s.copy(netPicksZone = 2, netPicksCursor = 0) else s
                    } else if (dy < 0 && s.netPicksFilterRow <= 0) {
                        // 已经在最上面一行，再往上就是海报墙
                        if (count > 0) s.copy(netPicksZone = 2, netPicksCursor = 0) else s
                    } else if (dy != 0) {
                        val row = (s.netPicksFilterRow + if (dy > 0) 1 else -1)
                            .coerceIn(0, NET_PICKS_FILTER_ROWS - 1)
                        val size = filterOptionCount(s, row)
                        val cur = when (row) {
                            0 -> s.netPicksTab
                            1 -> s.netPicksGenre
                            2 -> s.netPicksArea
                            3 -> s.netPicksYear
                            else -> s.netPicksSort
                        }
                        s.copy(
                            netPicksZone = 1,
                            netPicksFilterOpen = true,
                            netPicksFilterRow = row,
                            netPicksFilterCol = cur.coerceIn(0, (size - 1).coerceAtLeast(0)),
                        )
                    } else {
                        val row = s.netPicksFilterRow.coerceIn(0, NET_PICKS_FILTER_ROWS - 1)
                        val size = filterOptionCount(s, row)
                        val col = (s.netPicksFilterCol + if (dx > 0) 1 else -1)
                            .coerceIn(0, (size - 1).coerceAtLeast(0))
                        s.copy(netPicksZone = 1, netPicksFilterOpen = true, netPicksFilterCol = col)
                    }
                }

                else -> {
                    var cur = s.netPicksCursor.coerceIn(0, (count - 1).coerceAtLeast(0))
                    var zone = 2
                    when {
                        dx < 0 -> if (count > 0 && cur % NET_PICKS_COLUMNS > 0) cur -= 1
                        dx > 0 -> if (count > 0 && cur % NET_PICKS_COLUMNS < NET_PICKS_COLUMNS - 1 && cur < count - 1) cur += 1
                        dy < 0 -> if (cur - NET_PICKS_COLUMNS >= 0) cur -= NET_PICKS_COLUMNS else {
                            zone = 1
                            return@update s.copy(
                                netPicksZone = 1,
                                netPicksFilterOpen = true,
                                netPicksFilterRow = NET_PICKS_FILTER_ROWS - 1,
                                netPicksFilterCol = when (NET_PICKS_FILTER_ROWS - 1) {
                                    0 -> s.netPicksTab
                                    1 -> s.netPicksGenre
                                    2 -> s.netPicksArea
                                    3 -> s.netPicksYear
                                    else -> s.netPicksSort
                                },
                            )
                        }
                        dy > 0 -> if (cur + NET_PICKS_COLUMNS <= count - 1) cur += NET_PICKS_COLUMNS
                        else -> Unit
                    }
                    s.copy(netPicksCursor = cur, netPicksZone = zone)
                }
            }
        }
    }

    /** 遥控器点某张卡时把光标挪到它，再执行。 */
    fun moveNetPicksCursorTo(index: Int) {
        _state.update {
            val max = (it.netPicksItems.size - 1).coerceAtLeast(0)
            it.copy(netPicksCursor = index.coerceIn(0, max), netPicksZone = 2)
        }
    }

    /** 确认键：胶囊行上打开筛选弹层，海报上直接进详情（带上是哪个源找到的）。 */
    fun runNetPicksCursor() {
        val s = _state.value
        if (s.netPicksZone != 2) {
            runNetPicksFilter()
            return
        }
        val item = s.netPicksItems.getOrNull(s.netPicksCursor) ?: return
        openDetail(item.id, item.apiLineId)
    }

    /** 海报墙滑到底再往下按，就继续加载下一页。 */
    fun loadMoreNetPicksIfNeeded() {
        val s = _state.value
        if (s.netPicksZone != 2 || s.netPicksLoading || s.netPicksLoadingMore || s.netPicksEnd) return
        if (s.netPicksCursor + NET_PICKS_COLUMNS > s.netPicksItems.size - 1) loadNetPicks(reset = false)
    }

    /** 搜索页可接管方向键：没有扫码弹窗、也不是详情/播放。 */
    fun isSearchTvInteractive(): Boolean {
        val s = _state.value
        return s.screen == TvScreen.Search && !s.phoneSearchDialogVisible
    }

    /**
     * 搜索页方向键。三栏布局：左历史 / 中键盘 / 右热词，搜完切成结果墙。
     * 只在键盘最左/最右列时才跨栏，避免在键盘中间乱跳。
     */
    fun moveSearchCursor(dx: Int, dy: Int) {
        _state.update { s ->
            when (s.searchZone) {
                0 -> {
                    // 搜索历史是两列网格：左右在同一行内走，上下整行跳（±2）
                    val historyMax = (s.searchHistory.size - 1).coerceAtLeast(0)
                    val cursor = s.searchHistoryCursor.coerceIn(0, historyMax)
                    when {
                        dx < 0 -> if (cursor % 2 == 1) {
                            s.copy(searchHistoryCursor = cursor - 1)
                        } else {
                            s
                        }
                        dx > 0 -> if (cursor % 2 == 0 && cursor + 1 <= historyMax) {
                            s.copy(searchHistoryCursor = cursor + 1)
                        } else {
                            s.copy(searchZone = 1, searchKeyRow = -1)
                        }
                        dy < 0 -> s.copy(searchHistoryCursor = (cursor - 2).coerceAtLeast(0))
                        dy > 0 -> s.copy(searchHistoryCursor = (cursor + 2).coerceAtMost(historyMax))
                        else -> s
                    }
                }

                2 -> {
                    val total = searchRightMovies(s).size
                    val max = (total - 1).coerceAtLeast(0)
                    when {
                        // 热榜是两列网格：左右在同一行里换，上下整行跳，比一个个挪快一倍
                        dx < 0 -> if (s.searchHotCursor % 2 == 1) {
                            s.copy(searchHotCursor = (s.searchHotCursor - 1).coerceAtLeast(0))
                        } else {
                            s.copy(searchZone = 1, searchKeyRow = -1)
                        }
                        dx > 0 -> if (s.searchHotCursor % 2 == 0 && s.searchHotCursor + 1 <= max) {
                            s.copy(searchHotCursor = s.searchHotCursor + 1)
                        } else {
                            s
                        }
                        dy < 0 -> s.copy(searchHotCursor = (s.searchHotCursor - 2).coerceAtLeast(0))
                        dy > 0 -> s.copy(searchHotCursor = (s.searchHotCursor + 2).coerceAtMost(max))
                        else -> s
                    }
                }

                3 -> moveSearchResult(s, dx, dy)

                else -> moveSearchKey(s, dx, dy)
            }
        }
    }

    private fun moveSearchKey(s: TvBoxUiState, dx: Int, dy: Int): TvBoxUiState {
        // row = -1 是输入框那一行：右键直接去热门推荐，下键进键盘第一行
        if (s.searchKeyRow < 0) {
            return when {
                // 热榜还没拉回来时也必须能走过去，不然按右像"没反应"
                dx > 0 -> s.copy(searchZone = 2, searchHotCursor = s.searchHotCursor)
                dx < 0 -> if (s.searchHistory.isNotEmpty()) s.copy(searchZone = 0) else s
                dy > 0 -> s.copy(searchKeyRow = 0, searchKeyCol = s.searchKeyCol.coerceIn(0, SEARCH_KEY_ROWS[0].lastIndex))
                else -> s
            }
        }
        var row = s.searchKeyRow.coerceIn(0, SEARCH_KEY_ROWS.lastIndex)
        var col = s.searchKeyCol.coerceIn(0, SEARCH_KEY_ROWS[row].lastIndex)
        when {
            dx < 0 -> when {
                col > 0 -> col -= 1
                row >= 1 -> return s.copy(searchZone = 0, searchHistoryCursor = s.searchHistoryCursor)
                else -> Unit
            }

            dx > 0 -> when {
                col < SEARCH_KEY_ROWS[row].lastIndex -> col += 1
                row >= 1 -> return s.copy(searchZone = 2, searchHotCursor = s.searchHotCursor)
                else -> Unit
            }

            dy < 0 -> if (row > 0) {
                row -= 1
                col = col.coerceAtMost(SEARCH_KEY_ROWS[row].lastIndex)
            } else {
                return s.copy(searchKeyRow = -1)
            }

            dy > 0 -> if (row < SEARCH_KEY_ROWS.lastIndex) {
                row += 1
                col = col.coerceAtMost(SEARCH_KEY_ROWS[row].lastIndex)
            }
        }
        return s.copy(searchKeyRow = row, searchKeyCol = col)
    }

    private fun moveSearchResult(s: TvBoxUiState, dx: Int, dy: Int): TvBoxUiState {
        val count = s.searchResults.size
        if (count == 0) return s.copy(searchShowResults = false, searchZone = 1)
        var cur = s.searchResultCursor.coerceIn(0, count - 1)
        when {
            dx < 0 -> if (cur % SEARCH_COLUMNS > 0) cur -= 1
            dx > 0 -> if (cur % SEARCH_COLUMNS < SEARCH_COLUMNS - 1 && cur < count - 1) cur += 1
            dy < 0 -> if (cur - SEARCH_COLUMNS >= 0) {
                cur -= SEARCH_COLUMNS
            } else {
                // 第一行再往上就退回搜索键盘
                return s.copy(searchShowResults = false, searchZone = 1)
            }

            dy > 0 -> if (cur + SEARCH_COLUMNS <= count - 1) cur += SEARCH_COLUMNS
        }
        return s.copy(searchResultCursor = cur)
    }

    /** 搜索页确认键：历史/热词直接开搜，键盘敲字符，结果墙打开详情。 */
    fun runSearchCursor(context: android.content.Context, longPress: Boolean = false) {
        val s = _state.value
        when (s.searchZone) {
            0 -> {
                val word = s.searchHistory.getOrNull(s.searchHistoryCursor)
                if (word != null && longPress) {
                    // 长按 OK：删掉这条历史，光标往上收一格
                    val left = com.tvbox.app.data.SearchHistoryStore.forget(word)
                    _state.update {
                        it.copy(
                            searchHistory = left,
                            searchHistoryCursor = it.searchHistoryCursor.coerceAtMost((left.size - 1).coerceAtLeast(0)),
                        )
                    }
                } else if (word != null) {
                    applySearchWord(word)
                }
            }

            2 -> searchRightMovies(s).getOrNull(s.searchHotCursor)?.let { hit ->
                // 联想/热榜条目（id = -1）片源里还没有这部，拿片名去搜；
                // 已经是源里的片子（id > 0）直接进详情，不用再回去按「搜索」。
                if (hit.id <= 0 || hit.apiLineId.isBlank()) {
                    applySearchWord(hit.name)
                } else {
                    _state.update {
                        it.copy(
                            searchQuery = hit.name,
                            searchHistory = com.tvbox.app.data.SearchHistoryStore.remember(hit.name),
                        )
                    }
                    openDetail(hit.id, hit.apiLineId)
                }
            }

            3 -> s.searchResults.getOrNull(s.searchResultCursor)?.let { openDetail(it.id, it.apiLineId) }

            else -> {
                // 光标停在输入条上：按 OK 弹出系统输入法，中文直接打，不用一个个点字母
                if (s.searchKeyRow < 0) {
                    _state.update { it.copy(searchImeRequest = it.searchImeRequest + 1) }
                    return
                }
                val label = SEARCH_KEY_ROWS.getOrNull(s.searchKeyRow)?.getOrNull(s.searchKeyCol) ?: return
                when (label) {
                    "删除" -> updateSearchQuery(s.searchQuery.dropLast(1))
                    "清空" -> updateSearchQuery("")
                    "搜索" -> submitSearchFromTv()
                    else -> if (s.searchQuery.length < 24) updateSearchQuery(s.searchQuery + label)
                }
            }
        }
    }

    /** 点历史/热词：填进输入框、记历史、切到结果墙开始搜。 */
    private fun applySearchWord(word: String) {
        _state.update {
            it.copy(
                searchQuery = word,
                searchHistory = com.tvbox.app.data.SearchHistoryStore.remember(word),
                searchShowResults = true,
                searchZone = 3,
                searchResultCursor = 0,
            )
        }
        submitSearch()
    }

    /** 返回键：结果视图先退回搜索三栏；不再有键盘浮层需要单独收。 */
    fun closeSearchKeyboardIfOpen(): Boolean {
        val s = _state.value
        if (s.screen != TvScreen.Search || !s.searchShowResults) return false
        _state.update { it.copy(searchShowResults = false, searchZone = 1) }
        return true
    }

    /** 电视上点「搜索」：纯字母输入先按拼音换成中文片名再搜，省一次手动挑候选。 */
    fun submitSearchFromTv() {
        val q = _state.value.searchQuery.trim()
        if (q.isEmpty()) return
        val isAsciiLetters = q.all { it.code in 65..90 || it.code in 97..122 }
        if (isAsciiLetters && q.length >= 2) {
            val guess = runCatching {
                if (com.tvbox.app.domain.PinyinIndex.shouldSuggest(q)) {
                    com.tvbox.app.domain.PinyinIndex.suggest(q).firstOrNull()
                } else {
                    null
                }
            }.getOrNull()
            if (guess != null) updateSearchQuery(guess)
        }
        val keyword = _state.value.searchQuery.trim()
        // 记历史并切到结果墙，搜完用户直接看结果
        _state.update {
            it.copy(
                searchHistory = com.tvbox.app.data.SearchHistoryStore.remember(keyword),
                searchShowResults = true,
                searchZone = 3,
                searchResultCursor = 0,
            )
        }
        submitSearch()
    }

    fun openHomeSourcePicker() {
        if (_state.value.homeSourcePicker != null) return
        if (applyPendingVideoSources()) refreshHome()
        // 每次打开都从仓库现拼一次（默认源 + 自定义源 + Conflux 扩展源），
        // 避免刚装的扩展还停在旧快照里、在列表里找不到。
        val fresh = repository.apiLines
        _state.update {
            it.copy(
                apiLines = fresh,
                homeSourcePicker = HomeSourcePickerState(onboarding = false),
            )
        }
    }

    fun startHomeSourceProbe() {
        val picker = _state.value.homeSourcePicker ?: return
        if (picker.testing) return
        val lines = _state.value.apiLines.distinctBy { it.id }
        _state.update {
            it.copy(homeSourcePicker = picker.copy(testing = true, tested = false, probes = emptyMap()))
        }
        homeSourceProbeJob = viewModelScope.launch {
            repository.probeHomeSources(lines).collect { result ->
                currentCoroutineContext().ensureActive()
                _state.update { state ->
                    val active = state.homeSourcePicker ?: return@update state
                    state.copy(homeSourcePicker = active.copy(probes = active.probes + (result.apiLineId to result)))
                }
            }
            currentCoroutineContext().ensureActive()
            _state.update { state ->
                state.copy(homeSourcePicker = state.homeSourcePicker?.copy(testing = false, tested = true))
            }
        }
    }

    fun dismissHomeSourcePicker() = finishHomeSourcePicker(null)

    fun selectHomeSource(apiLineId: String) {
        val current = _state.value
        if (current.homeSourcePicker?.testing != false || current.apiLines.none { it.id == apiLineId }) return
        finishHomeSourcePicker(apiLineId)
    }

    private fun finishHomeSourcePicker(apiLineId: String?) {
        val picker = _state.value.homeSourcePicker ?: return
        homeSourceProbeJob?.cancel()
        val current = _state.value
        val nextSettings = current.appSettings.copy(
            homeSourcePromptHandled = current.appSettings.homeSourcePromptHandled || picker.onboarding,
            homeApiLineId = apiLineId ?: current.appSettings.homeApiLineId,
        )
        if (nextSettings != current.appSettings) saveSettings(nextSettings)
        _state.update { it.copy(homeSourcePicker = null, appSettings = nextSettings) }
        if (apiLineId != null) {
            updateHomeApiLine(
                apiLineId,
                forceRefresh = picker.onboarding || apiLineId != current.appSettings.homeApiLineId,
            )
        } else if (picker.onboarding) {
            refreshHome()
        }
    }

    fun updateHomeApiLine(apiLineId: String, forceRefresh: Boolean = false) {
        val current = _state.value
        if (current.apiLines.none { it.id == apiLineId }) return
        if (!forceRefresh && current.appSettings.homeApiLineId == apiLineId && current.selectedApiLineId == apiLineId &&
            current.homeError == null
        ) return
        val settings = current.appSettings.copy(homeApiLineId = apiLineId)
        if (settings != current.appSettings) saveSettings(settings)
        _state.update {
            it.copy(
                appSettings = settings,
                selectedApiLineId = apiLineId,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                categories = emptyList(),
                movies = emptyList(),
                doubanHotMovies = emptyList(),
                doubanHotFallbackActive = false,
                homeNotice = null,
                page = 1,
                pageCount = 1,
                total = 0,
                homeError = null,
            )
        }
        refreshHome()
    }

    fun loadNextPage() {
        val current = _state.value
        if (!current.canLoadMore) return
        loadHomePage(reset = false, forceRefresh = current.homeLoadMoreFailed || current.homeNotice != null)
    }

    fun openHome() {
        _state.update {
            it.copy(
                screen = TvScreen.Home,
                detailReturnScreen = TvScreen.Home,
                platformLiveDestination = PlatformLiveDestination.Sites,
                platformLiveStream = null,
            )
        }
        if (applyPendingVideoSources()) refreshHome()
    }

    fun openSearch() {
        // 每次进来都把光标放回键盘首行，别接着上次的残值
        _state.update {
            it.copy(
                screen = TvScreen.Search,
                searchError = null,
                searchZone = 1,
                searchShowResults = false,
                searchQuery = "",
                // -1 = 光标停在最上面的片名输入框，按右直接去右侧热门推荐
                searchKeyRow = -1,
                searchKeyCol = 0,
            )
        }
        refreshSearchHot()
    }

    private var searchHotJob: Job? = null

    /**
     * 豆瓣榜单驱动：先取豆瓣「热门电影 / 热门剧集」榜的片名，再回用户挂的采集源按片名搜索，
     * 只留下真能在源里搜到的那一条。这样露出来的是真正点播靠前的片子，不是源里最新堆上来的短剧。
     *
     * @return 匹配到的影片（已按豆瓣榜单顺序），以及源线路信息（用于构造分页对象）。
     */
    private suspend fun doubanDrivenPicks(
        lineId: String,
        want: Int,
    ): Pair<List<Movie>, com.tvbox.app.domain.ApiLine?> {
        val titles = withContext(Dispatchers.IO) {
            buildList {
                // 豆瓣 App 的「实时热播」榜（movie/tv real_time_hotest）比网页版热门列表更准，
                // 就是我们平时在豆瓣上看到的那个热播榜，标题、评分、简介都对得上。
                runCatching {
                    doubanHotRepository.getRecentHot(1, category = DoubanHotCategory.Movie)
                }.getOrNull()?.items?.forEach { add(it.title) }
                runCatching {
                    doubanHotRepository.getRecentHot(1, category = DoubanHotCategory.Tv)
                }.getOrNull()?.items?.forEach { add(it.title) }
            }
        }.map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (titles.isEmpty()) return emptyList<Movie>() to null

        val picked = mutableListOf<Movie>()
        var apiLine: com.tvbox.app.domain.ApiLine? = null
        for (batch in titles.chunked(6)) {
            val found = coroutineScope {
                batch.map { title ->
                    async {
                        runCatching { repository.getMovies(lineId, 1, null, title) }
                            .getOrNull()
                            ?.let { page ->
                                if (apiLine == null) apiLine = page.apiLine
                                pickDoubanMatch(page.movies, title)
                            }
                    }
                }.awaitAll()
            }
            picked += found.filterNotNull()
            if (picked.size >= want) break
        }
        return picked.distinctBy { "${it.apiLineId}-${it.id}" }.take(want) to apiLine
    }

    /** 片名归一后完全相等优先，其次互相包含；都对不上就不要，宁可少显示也不拿错片。 */
    private fun pickDoubanMatch(candidates: List<Movie>, title: String): Movie? {
        val key = title.lowercase().filter { it.isLetterOrDigit() }
        if (key.isEmpty()) return null
        return candidates.firstOrNull { it.name.lowercase().filter { c -> c.isLetterOrDigit() } == key }
            ?: candidates.firstOrNull {
                val name = it.name.lowercase().filter { c -> c.isLetterOrDigit() }
                name.isNotEmpty() && (name.startsWith(key) || key.startsWith(name))
            }
    }

    /**
     * 右栏热门榜：豆瓣热播榜片名 → 回源按片名搜索匹配，取 36 条落盘；
     * 豆瓣不可用或一部都没匹配上时，才退回源的最新片单。
     */
    /**
     * 右栏「热门推荐」。
     *
     * 2026-12-20 改成先取 360kan 实时热榜（FongMi/TV 同款接口）——之前拿首页片单前 36 个
     * 当热榜，源给什么就是什么，跟真正在火的片子完全不搭。
     * 热榜取不到（断网/接口挂了）才退回原来的豆瓣选片 + 源片单，不能留空。
     */
    private fun refreshSearchHot() {
        val lineId = _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
        searchHotJob?.cancel()
        searchHotJob = viewModelScope.launch {
            val rank = runCatching { searchSuggestRepository.hotRank() }.getOrNull().orEmpty()
            val rankMovies = rank.map { it.toSearchOnlyMovie() }
            if (rankMovies.size >= 6) {
                com.tvbox.app.data.SearchRankCache.save(rank)
                _state.update { it.copy(searchHotPool = rankMovies, searchHotFromRank = true) }
                return@launch
            }
            if (lineId.isBlank()) return@launch
            val fromDouban = runCatching { doubanDrivenPicks(lineId, 36) }.getOrNull()?.first.orEmpty()
            val fetched = if (fromDouban.size >= 6) {
                fromDouban
            } else {
                runCatching {
                    listOf(1, 2)
                        .map { page -> repository.getMovies(apiLineId = lineId, page = page) }
                        .flatMap { it.movies }
                        .filter { it.name.isNotBlank() }
                        .distinctBy { it.name }
                        .take(36)
                }.getOrNull().orEmpty().ifEmpty { fromDouban }
            }
            if (fetched.isNotEmpty()) {
                com.tvbox.app.data.SearchHotStore.save(fetched)
                _state.update { it.copy(searchHotPool = fetched, searchHotFromRank = false) }
            }
        }
    }

    fun openAiRecommend() {
        _state.update { it.copy(screen = TvScreen.AiRecommend, aiVoiceListening = false, aiError = null) }
    }

    // ───────────────────────── 抖音直播 ─────────────────────────

    /** 首页「直播」进来默认落在抖音直播间，电视源从这一页右上角另开。 */

    fun openSettings() {
        openSettings(returnTo = TvScreen.Home)
    }

    fun openAiSettings() {
        if (_state.value.screen == TvScreen.AiRecommend) openSettings(returnTo = TvScreen.AiRecommend)
    }

    private fun openSettings(returnTo: TvScreen) {
        _state.update { it.copy(screen = TvScreen.Settings, settingsReturnScreen = returnTo, updateError = null) }
        refreshPlaybackHealth()
    }

    fun checkForAppUpdate(showError: Boolean = false) {
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            _state.update { it.copy(updateChecking = true, updateError = null, updateNotice = null) }
            runCatching { appUpdateRepository.checkForUpdate(BuildConfig.VERSION_CODE.toLong()) }
                .onSuccess { update ->
                    if (update == null) {
                        // 没有新版本时必须有可见反馈，否则用户以为按钮坏了
                        _state.update {
                            it.copy(
                                updateChecking = false,
                                updateNotice = "已是最新版本 v${BuildConfig.VERSION_NAME}",
                                updateError = null,
                            )
                        }
                        return@onSuccess
                    }
                    val state = _state.value
                    val blocked = state.updateDownloading || state.updateDownloadedApkPath != null
                    if (blocked) {
                        // 手里压着另一版（很可能是上一版没装上）的下载或文件时，不能一声不响地吞掉这次结果，
                        // 否则用户点「立即检查更新」永远没反应。版本不同就丢掉旧的，按新版本重新弹框。
                        val stale = state.availableUpdate?.versionCode
                        if (stale == null || stale == update.versionCode) {
                            _state.update { it.copy(updateChecking = false) }
                            return@onSuccess
                        }
                        state.updateDownloadedApkPath?.let { path ->
                            runCatching { appUpdateRepository.forgetDownload(path) }
                        }
                    }
                    _state.update {
                        it.copy(
                            availableUpdate = update,
                            updateDialogVisible = true,
                            updateChecking = false,
                            updateDownloading = false,
                            updateDownloadProgress = null,
                            updateDownloadedApkPath = null,
                            updateAutoInstallPath = null,
                            updateError = null,
                            updateNotice = null,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            updateChecking = false,
                            updateNotice = null,
                            updateDialogVisible = showError && it.availableUpdate != null,
                            updateError = if (showError) error.userMessage() else null,
                        )
                    }
                }
        }
    }

    /**
     * 后台静默更新：检查到新版本就不弹框，直接开始下载，下完在播放页浮一条提示等用户按确认。
     * 用户正在看片时也不打断——下载走 DownloadManager，跟播放互不干扰。
     */
    fun checkForAppUpdateInBackground() {
        if (updateJob?.isActive == true || _state.value.updateDownloading) return
        if (_state.value.updateDownloadedApkPath != null) return
        updateJob = viewModelScope.launch {
            val update = runCatching {
                appUpdateRepository.checkForUpdate(BuildConfig.VERSION_CODE.toLong())
            }.getOrNull() ?: return@launch
            _state.update { it.copy(availableUpdate = update) }
            // 已经在下载同一个包就不重复开
            if (!_state.value.updateDownloading && _state.value.updateDownloadedApkPath == null) {
                startUpdateDownload()
            }
        }
    }

    // ---------- 个人画像云备份 ----------

    fun updateProfileBackupToken(value: String) {
        com.tvbox.app.data.ProfileBackup.saveToken(value)
        _state.update { it.copy(profileBackupHasToken = value.isNotBlank()) }
    }

    fun refreshProfileBackupState() {
        _state.update {
            it.copy(
                profileBackupAt = com.tvbox.app.data.ProfileBackup.lastBackupAt(),
                profileBackupHasToken = com.tvbox.app.data.ProfileBackup.token().isNotBlank(),
                profileBackupMessage = it.profileBackupMessage.ifBlank {
                    com.tvbox.app.data.ProfileBackup.lastBackupText()
                },
            )
        }
    }

    fun backupProfileNow() {
        if (_state.value.profileBackupBusy) return
        _state.update { it.copy(profileBackupBusy = true, profileBackupMessage = "正在备份…") }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { com.tvbox.app.data.ProfileBackup.upload() }
            result.exceptionOrNull()?.let { android.util.Log.w("YonoProfile", "画像备份失败", it) }
            _state.update {
                it.copy(
                    profileBackupBusy = false,
                    profileBackupMessage = result.getOrElse { e -> "备份失败：" + (e.message ?: "未知错误") },
                    profileBackupAt = com.tvbox.app.data.ProfileBackup.lastBackupAt(),
                )
            }
        }
    }

    fun restoreProfileFromCloud() {
        if (_state.value.profileBackupBusy) return
        _state.update { it.copy(profileBackupBusy = true, profileBackupMessage = "正在从云端恢复…") }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { com.tvbox.app.data.ProfileBackup.download() }
            // 恢复完把历史重新读一遍，界面上立刻能看到
            if (result.isSuccess) loadHistory()
            _state.update {
                it.copy(
                    profileBackupBusy = false,
                    profileBackupMessage = result.getOrElse { e -> "恢复失败：" + (e.message ?: "未知错误") },
                )
            }
        }
    }

    /** 画像有变动就标记，攒够一段时间再传，别每看一集就往云上写一次。 */
    private var profileDirtyAt = 0L
    private var profileUploadJob: kotlinx.coroutines.Job? = null

    /** 看片进度也算画像变动：看了超过 1 分钟就标记一下。
     *  内部限流——已有待传的变动就攒着，刚传成功不到 30 分钟也不再触发，避免边看边频繁上传。 */
    private fun markProfileDirtyFromPlayback() {
        if (profileDirtyAt > 0L) return
        val sinceLast = System.currentTimeMillis() - com.tvbox.app.data.ProfileBackup.lastBackupAt()
        if (sinceLast < 30 * 60 * 1000L) return
        markProfileDirty()
    }

    fun markProfileDirty() {
        profileDirtyAt = System.currentTimeMillis()
        if (profileUploadJob?.isActive == true) return
        profileUploadJob = viewModelScope.launch {
            kotlinx.coroutines.delay(5 * 60 * 1000L)
            if (profileDirtyAt > 0 && com.tvbox.app.data.ProfileBackup.token().isNotBlank()) {
                withContext(Dispatchers.IO) { com.tvbox.app.data.ProfileBackup.upload() }
                profileDirtyAt = 0L
                _state.update { it.copy(profileBackupAt = com.tvbox.app.data.ProfileBackup.lastBackupAt()) }
            }
        }
    }

    /** 这个类型已经计过正分，别每 5 秒保存一次进度就加一次分 */
    private val tastePositiveKeys = mutableSetOf<String>()

    /** 用户点「不感兴趣」：这个类型重扣一次，立刻影响排序/推荐 */
    fun markNotInterested(typeName: String) {
        if (typeName.isBlank()) return
        com.tvbox.app.data.TasteSignalStore.bump(typeName, -3.0)
        markProfileDirty()
    }

    fun dismissUpdateDialog() {
        if (_state.value.availableUpdate?.force == true) return
        _state.update { it.copy(updateDialogVisible = false, updateError = null) }
    }

    fun startUpdateDownload() {
        val update = _state.value.availableUpdate ?: return
        if (_state.value.updateDownloading) return
        updateDownloadJob?.cancel()
        _state.update {
            it.copy(updateDialogVisible = false, updateDownloading = true,
                updateDownloadProgress = 0, updateDownloadedApkPath = null,
                updateAutoInstallPath = null, updateAwaitingInstallPermission = false, updateError = null,
                updateExporting = false, updateExportMessage = null)
        }
        updateDownloadJob = viewModelScope.launch {
            try {
                updateInstallStateJob?.join()
                val apkFile = appUpdateRepository.downloadUpdate(update) { progress ->
                    _state.update { it.copy(updateDownloadProgress = progress.takeIf { value -> value >= 0 }) }
                }
                val autoInstall = appUpdateRepository.shouldAutoInstall(apkFile.absolutePath)
                val awaitingPermission = appUpdateRepository.isAwaitingInstallPermission(apkFile.absolutePath)
                _state.update {
                    it.copy(updateDownloading = false, updateDownloadProgress = 100,
                        updateDownloadedApkPath = apkFile.absolutePath,
                        updateAwaitingInstallPermission = awaitingPermission,
                        updateAutoInstallPath = apkFile.absolutePath.takeIf { autoInstall }, updateError = null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                _state.update {
                    it.copy(updateDownloading = false, updateDownloadProgress = null,
                        updateDownloadedApkPath = null, updateAutoInstallPath = null,
                        updateAwaitingInstallPermission = false, updateError = error.userMessage())
                }
            }
        }
    }

    private fun restorePendingUpdateDownload() {
        viewModelScope.launch {
            val pending = runCatching { appUpdateRepository.pendingDownload() }.getOrNull() ?: return@launch
            if (_state.value.updateDownloading) return@launch
            _state.update { it.copy(availableUpdate = pending, updateDialogVisible = false) }
            startUpdateDownload()
        }
    }

    fun markUpdateInstallPrompted(apkPath: String) {
        _state.update { it.copy(updateAutoInstallPath = null, updateDialogVisible = false,
            updateAwaitingInstallPermission = false, updateError = null) }
        persistUpdateInstallState { appUpdateRepository.markInstallPrompted(apkPath) }
    }

    /**
     * 播放页按 OK 装更新：把「已下载的包」交给 MainActivity 的安装监听去拉起系统安装器。
     * 走的是和设置页同一个入口，安装权限/失败回执都一样处理。
     */
    fun requestInstallDownloadedUpdate() {
        val path = _state.value.updateDownloadedApkPath ?: return
        _state.update { it.copy(updateAutoInstallPath = path, updateError = null) }
    }

    fun beginUpdateInstallAttempt(apkPath: String): Boolean {
        if (_state.value.updateDownloadedApkPath != apkPath || _state.value.updateExporting) return false
        // Consume only the UI event, not the persistent successful-launch marker.
        _state.update { it.copy(updateAutoInstallPath = null, updateDialogVisible = false,
            updateAwaitingInstallPermission = false, updateError = null) }
        return true
    }

    fun awaitUpdateInstallPermission(apkPath: String, message: String? = null) {
        if (_state.value.updateDownloadedApkPath != apkPath) return
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = true,
            updateError = message) }
        persistUpdateInstallState { appUpdateRepository.setAwaitingInstallPermission(apkPath, true) }
    }

    fun resumeUpdateInstallAfterPermission(apkPath: String) {
        _state.update {
            if (it.updateDownloadedApkPath == apkPath && it.updateAwaitingInstallPermission)
                it.copy(updateAutoInstallPath = apkPath, updateError = null) else it
        }
    }

    fun reportUpdateInstallFailure(apkPath: String, message: String, fileMissing: Boolean = false) {
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = false,
            updateDownloadedApkPath = if (fileMissing) null else it.updateDownloadedApkPath, updateError = message) }
        persistUpdateInstallState {
            if (fileMissing) appUpdateRepository.forgetDownload(apkPath)
            else appUpdateRepository.setAwaitingInstallPermission(apkPath, false)
        }
    }

    fun beginUpdateApkExport(apkPath: String): Boolean {
        if (_state.value.updateDownloadedApkPath != apkPath || _state.value.updateExporting) return false
        _state.update { it.copy(updateAutoInstallPath = null, updateAwaitingInstallPermission = false,
            updateExporting = true, updateExportMessage = null, updateError = null) }
        persistUpdateInstallState { appUpdateRepository.chooseManualInstall(apkPath) }
        return true
    }

    fun cancelUpdateApkExport(message: String = "已取消保存，安装包仍保留") {
        _state.update { it.copy(updateExporting = false, updateExportMessage = message) }
    }

    fun saveUpdateApk(apkPath: String, destination: android.net.Uri?) {
        _state.update { it.copy(updateExporting = true, updateExportMessage = null) }
        viewModelScope.launch {
            try {
                updateInstallStateJob?.join()
                val location = appUpdateRepository.exportUpdateApk(apkPath, destination)
                _state.update { it.copy(updateExporting = false,
                    updateExportMessage = "已保存：$location。请通过文件管理器打开安装") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("TVBoxUpdate", "Unable to export update APK", error)
                _state.update { it.copy(updateExporting = false, updateExportMessage = "保存失败：${error.userMessage()}") }
            }
        }
    }

    private fun persistUpdateInstallState(write: suspend () -> Unit) {
        val previous = updateInstallStateJob
        updateInstallStateJob = viewModelScope.launch {
            previous?.join()
            try { write() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("TVBoxUpdate", "Unable to persist install state", error) }
        }
    }

    fun openHistory() {
        loadHistory()
        _state.update { it.copy(screen = TvScreen.History) }
        prewarmLatestHistory()
        warmHistoryCaches()
    }

    /**
     * 历史页一开始就在后台把「这一屏的卡片」（ResumeCache 最多存 12 条）逐条解析线路并落盘。
     *
     * 为什么放在后台：没有落盘缓存的卡片，原来是在点卡那一刻才去采集站找线路，
     * 用户看到的是一段时间的黑屏/等待——这比直接拉还慢。现在把这份活提前到历史页停留期间，
     * 串行、每条限时 6 秒、失败就跳过，绝不挡用户操作；点卡时命中缓存就直接进播放页。
     */
    private fun warmHistoryCaches() {
        historyCacheWarmJob?.cancel()
        historyCacheWarmJob = viewModelScope.launch {
            val items = _state.value.historyItems.take(12)
            for (item in items) {
                if (!isActive) return@launch
                val key = resumeCacheKey(item)
                if (resumeCache.get(key) != null) continue
                val found = runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                        repository.findResumeSources(item).first { it.hasPlayableResumeEpisode(item) }
                    }
                }.getOrNull()
                if (found != null) {
                    resumeCache.put(key, found)
                    android.util.Log.d("YonoPlay", "HISTORY_WARM 已落盘 ${item.movieName}（${item.episodeTitle}）")
                } else {
                    android.util.Log.d("YonoPlay", "HISTORY_WARM 跳过 ${item.movieName}（没找到可播线路）")
                }
            }
        }
    }

    /**
     * 进历史页就开始预热「最近退出的那一部」：用户下一步十有八九就是点它。
     * 在历史页停留的这几秒足够把 playlist 解析、seek 到断点、解码器起来全部跑完，
     * 点卡时直接接管一个已经 READY 的播放器，第一帧早就在解码器里，画面贴着就上来。
     */
    private fun prewarmLatestHistory() {
        runCatching {
            val latest = _state.value.historyItems
                .filter { it.positionMs > 0 }
                .maxByOrNull { it.updatedAtEpochMs } ?: return
            val candidate = resumeCache.get(resumeCacheKey(latest)) ?: return
            val playIndex = candidate.resumePlaySourceIndex(latest)
            if (playIndex < 0) return
            val source = candidate.playSources[playIndex]
            val episodeIndex = source.resumeEpisodeIndex(latest) ?: return
            if (source.episodes.getOrNull(episodeIndex)?.url.isNullOrBlank()) return
            val warmState = _state.value.copy(
                detailMovie = candidate,
                playerSourceIndex = playIndex,
                selectedSourceIndex = playIndex,
                selectedEpisodeIndex = episodeIndex,
                playerEpisodeIndex = 0,
            )
            com.tvbox.app.data.PlayerPrewarm.start(
                com.tvbox.app.TvBoxApplication.instance,
                source.episodes.map { it.url },
                source.episodes.indices.map { i ->
                    warmState.copy(playerEpisodeIndex = i).currentPlaybackKey().orEmpty()
                },
                episodeIndex,
                latest.positionMs,
                _state.value.appSettings.adFilterEnabled,
            )
        }
    }

    /**
     * 左侧导航栏的统一入口。
     *
     * 设置页要记住「从哪来」，否则从 AI 找片进设置再返回会掉回首页。
     */
    fun navigateTo(target: TvScreen) {
        when (target) {
            TvScreen.Home -> openHome()
            TvScreen.AiRecommend -> openAiRecommend()
            TvScreen.Search -> openSearch()
            TvScreen.History -> openHistory()
            TvScreen.Settings -> {
                val origin = _state.value.screen
                openSettings(returnTo = if (origin == TvScreen.Settings) TvScreen.Home else origin)
            }
            else -> Unit
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            runCatching { historyRepository.clearHistory() }
                .onSuccess { history ->
                    _state.update { it.copy(historyItems = history) }
                }
        }
    }

    fun updateStartupUpdateCheck(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(checkUpdatesOnStartup = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateAutoLaunchOnBoot(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(autoLaunchOnBoot = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updatePlaybackAgentAutoSwitch(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(playbackAgentAutoSwitchEnabled = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateVideoScaleMode(mode: com.tvbox.app.domain.VideoScaleMode) {
        val settings = _state.value.appSettings.copy(videoScaleMode = mode)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateAiProvider(providerId: String) {
        val provider = AiProviders.find(providerId)
        val current = _state.value.appSettings
        if (current.aiProviderId == provider.id) return
        closeAiConfigDialog()
        val settings = current.copy(aiProviderId = provider.id)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings, aiError = null) }
    }

    fun openAiConfigDialog() {
        closeAiConfigDialog(stopOnly = true)
        val current = _state.value.appSettings
        val provider = AiProviders.find(current.aiProviderId)
        lateinit var server: PhoneFormServer
        suspend fun acceptConfig(update: (AppSettings) -> AppSettings): PhoneFormSubmission =
            withContext(Dispatchers.Main.immediate) {
                val state = _state.value
                if (activeAiConfigServer !== server || !server.isSessionActive ||
                    state.screen != TvScreen.Settings || AiProviders.find(state.appSettings.aiProviderId) != provider
                ) {
                    PhoneFormSubmission.Inactive("电视已离开此配置会话，请重新扫码。")
                } else {
                    val settings = update(state.appSettings)
                    saveSettings(settings)
                    _state.update {
                        it.copy(
                            appSettings = settings,
                            aiError = null,
                            aiConfigServerUrl = null,
                            aiConfigServerError = null,
                            aiConfigSavedMessage = "大模型配置已保存。",
                        )
                    }
                    PhoneFormSubmission.Accepted()
                }
            }
        val onExpired: suspend () -> Unit = {
            withContext(Dispatchers.Main.immediate) {
                if (activeAiConfigServer === server && _state.value.aiConfigSavedMessage == null) {
                    _state.update {
                        it.copy(aiConfigServerUrl = null, aiConfigServerError = "二维码已过期，请重新生成。")
                    }
                }
            }
        }
        server = if (provider.isCustom) {
            customAiConfigServer(
                scope = viewModelScope,
                saved = current.customAiConfig,
                onSubmit = { config -> acceptConfig { it.copy(customAiConfig = config) } },
                onExpired = onExpired,
            )
        } else {
            aiConfigServer(
                scope = viewModelScope,
                provider = provider,
                modelName = current.aiModelConfigs[provider.id]?.modelId.orEmpty().ifBlank { provider.defaultModel },
                onSubmit = { model, apiKey ->
                    acceptConfig {
                        it.copy(aiModelConfigs = it.aiModelConfigs + (provider.id to AiModelConfig(model, apiKey)))
                    }
                },
                onExpired = onExpired,
            )
        }
        activeAiConfigServer = server
        _state.update {
            it.copy(
                aiConfigDialogVisible = true,
                aiConfigServerUrl = null,
                aiConfigServerError = null,
                aiConfigSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { server.start() } }.onSuccess { url ->
                if (activeAiConfigServer === server && server.isSessionActive) {
                    _state.update {
                        if (it.aiConfigSavedMessage != null) it
                        else it.copy(aiConfigServerUrl = url, aiConfigServerError = null)
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (activeAiConfigServer === server) {
                    _state.update {
                        it.copy(aiConfigServerUrl = null, aiConfigServerError = "启动配置服务失败：${error.userMessage()}")
                    }
                }
            }
        }
    }

    fun closeAiConfigDialog() {
        closeAiConfigDialog(stopOnly = false)
    }

    fun openVideoApiConfigDialog() {
        closeVideoApiConfigDialog(stopOnly = true)
        lateinit var server: PhoneFormServer
        server = videoApiConfigServer(
            scope = viewModelScope,
            onSubmit = { rawList ->
                withContext(Dispatchers.Main.immediate) {
                    if (activeVideoConfigServer !== server || !server.isSessionActive ||
                        _state.value.screen != TvScreen.Settings
                    ) {
                        PhoneFormSubmission.Inactive("电视已离开此配置会话，请重新扫码。")
                    } else {
                        applyCustomVideoApisFromPhone(rawList).let { result ->
                            result.error?.let { PhoneFormSubmission.Invalid(it) }
                                ?: PhoneFormSubmission.Accepted(result.summary)
                        }
                    }
                }
            },
            onExpired = {
                withContext(Dispatchers.Main.immediate) {
                    if (activeVideoConfigServer === server && _state.value.videoApiConfigSavedMessage == null) {
                        _state.update {
                            it.copy(videoApiConfigServerUrl = null, videoApiConfigServerError = "二维码已过期，请重新生成。")
                        }
                    }
                }
            },
        )
        activeVideoConfigServer = server
        _state.update {
            it.copy(
                videoApiConfigDialogVisible = true,
                videoApiConfigServerUrl = null,
                videoApiConfigServerError = null,
                videoApiConfigSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { server.start() } }
                .onSuccess { url ->
                    if (activeVideoConfigServer === server && server.isSessionActive) {
                        _state.update {
                            if (it.videoApiConfigSavedMessage != null) it
                            else it.copy(videoApiConfigServerUrl = url, videoApiConfigServerError = null)
                        }
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    if (activeVideoConfigServer === server) {
                        _state.update {
                            it.copy(videoApiConfigServerUrl = null, videoApiConfigServerError = "启动配置服务失败：${error.userMessage()}")
                        }
                    }
                }
        }
    }

    fun closeVideoApiConfigDialog() {
        closeVideoApiConfigDialog(stopOnly = false)
    }

    fun updateLedStocksVisible(visible: Boolean) {
        if (_state.value.appSettings.ledStocksVisible == visible) return
        val settings = _state.value.appSettings.copy(ledStocksVisible = visible)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    /** 首页 / 播放页右下角的 LED 时钟开关。 */
    fun updateLedClockVisible(visible: Boolean) {
        if (_state.value.appSettings.ledClockVisible == visible) return
        val settings = _state.value.appSettings.copy(ledClockVisible = visible)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    /** 手机扫码填 4 个代码 → 归一化、去重、最多 4 个。 */
    fun openLedStocksDialog() {
        closeLedStocksDialog(stopOnly = true)
        lateinit var server: PhoneFormServer
        server = ledStocksServer(
            scope = viewModelScope,
            initial = _state.value.appSettings.ledStocks,
            onSubmit = { rawCodes ->
                withContext(Dispatchers.Main.immediate) {
                    if (activeLedStocksServer !== server || !server.isSessionActive ||
                        _state.value.screen != TvScreen.Settings
                    ) {
                        PhoneFormSubmission.Inactive("电视已离开此设置页，请重新扫码。")
                    } else {
                        applyLedStocksFromPhone(rawCodes)?.let { PhoneFormSubmission.Invalid(it) }
                            ?: PhoneFormSubmission.Accepted()
                    }
                }
            },
            onExpired = {
                withContext(Dispatchers.Main.immediate) {
                    if (activeLedStocksServer === server && _state.value.ledStocksSavedMessage == null) {
                        _state.update {
                            it.copy(ledStocksServerUrl = null, ledStocksServerError = "二维码已过期，请重新生成。")
                        }
                    }
                }
            },
        )
        activeLedStocksServer = server
        _state.update {
            it.copy(
                ledStocksDialogVisible = true,
                ledStocksServerUrl = null,
                ledStocksServerError = null,
                ledStocksSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { server.start() } }
                .onSuccess { url ->
                    if (activeLedStocksServer === server && server.isSessionActive) {
                        _state.update {
                            if (it.ledStocksSavedMessage != null) it
                            else it.copy(ledStocksServerUrl = url, ledStocksServerError = null)
                        }
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    if (activeLedStocksServer === server) {
                        _state.update {
                            it.copy(ledStocksServerUrl = null, ledStocksServerError = "启动配置服务失败：${error.userMessage()}")
                        }
                    }
                }
        }
    }

    fun closeLedStocksDialog() {
        closeLedStocksDialog(stopOnly = false)
    }

    private fun closeLedStocksDialog(stopOnly: Boolean) {
        activeLedStocksServer?.stop()
        activeLedStocksServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    ledStocksDialogVisible = false,
                    ledStocksServerUrl = null,
                    ledStocksServerError = null,
                    ledStocksSavedMessage = null,
                )
            }
        }
    }

    private fun applyLedStocksFromPhone(rawCodes: String): String? {
        val parts = rawCodes.split(",", "，", " ", "\n", "、", "；", ";")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "至少填一个股票代码。"
        val normalized = ArrayList<String>()
        for (part in parts) {
            val code = IndexQuotes.normalizeCode(part) ?: return "「$part」不是有效的 6 位股票代码。"
            if (!normalized.contains(code)) normalized.add(code)
            if (normalized.size >= IndexQuotes.MAX_LED_STOCKS) break
        }
        if (normalized.isEmpty()) return "至少填一个股票代码。"
        val settings = _state.value.appSettings.copy(ledStocks = normalized)
        _state.update { it.copy(appSettings = settings, ledStocksSavedMessage = "已保存 ${normalized.size} 只股票") }
        saveSettings(settings)
        return null
    }

    private fun closeAiConfigDialog(stopOnly: Boolean) {
        activeAiConfigServer?.stop()
        activeAiConfigServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    aiConfigDialogVisible = false,
                    aiConfigServerUrl = null,
                    aiConfigServerError = null,
                    aiConfigSavedMessage = null,
                )
            }
        }
    }

    private fun closeVideoApiConfigDialog(stopOnly: Boolean) {
        activeVideoConfigServer?.stop()
        activeVideoConfigServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    videoApiConfigDialogVisible = false,
                    videoApiConfigServerUrl = null,
                    videoApiConfigServerError = null,
                    videoApiConfigSavedMessage = null,
                )
            }
        }
    }

    /**
     * 手机扫码粘贴的整批接口：每行一条，支持「名称,地址」「名称 地址」「只有地址」。
     * 新增不动首页源，重复跳过，单次最多加 [MAX_BATCH_API_LINES] 条。
     */
    private fun applyCustomVideoApisFromPhone(rawList: String): ApiBatchApplyResult {
        val parsed = parseCustomApiBatch(rawList)
        if (parsed.entries.isEmpty()) {
            return ApiBatchApplyResult(
                error = if (parsed.unclearLines.isNotEmpty()) {
                    "有 ${parsed.unclearLines.size} 行没认出接口地址（第 ${parsed.unclearLines.joinToString("、")} 行），请检查后重试。"
                } else {
                    "没有读到任何接口地址，请每行粘一条。"
                },
            )
        }

        val currentSettings = _state.value.appSettings
        val existingUrls = currentSettings.customVideoApiLines.map { it.baseUrl.lowercase() }.toMutableSet()
        val existingIds = currentSettings.customVideoApiLines.map { it.id }.toMutableSet()
        val added = mutableListOf<CustomVideoApiLine>()
        var skippedDuplicates = 0
        var skippedOverflow = 0

        parsed.entries.forEach { (name, url) ->
            val normalizedUrl = normalizeMacCmsApiUrl(url) ?: return@forEach
            val id = customVideoApiLineId(normalizedUrl)
            if (!existingUrls.add(normalizedUrl.lowercase()) || !existingIds.add(id)) {
                skippedDuplicates += 1
                return@forEach
            }
            if (currentSettings.customVideoApiLines.size + added.size >= MAX_BATCH_API_LINES) {
                skippedOverflow += 1
                return@forEach
            }
            added += CustomVideoApiLine(
                id = id,
                name = name.ifBlank { fallbackApiLineName(normalizedUrl) },
                baseUrl = normalizedUrl,
                searchEnabled = true,
            )
        }

        if (added.isEmpty()) {
            return ApiBatchApplyResult(
                error = if (skippedDuplicates > 0) "这些接口都已经添加过了，没有新增。" else "没有可添加的接口。",
            )
        }

        val settings = currentSettings.copy(
            customVideoApiLines = currentSettings.customVideoApiLines + added,
        )
        saveSettings(settings)
        repository.updateCustomApiLines(settings.customVideoApiLines.toApiLines())
        val summary = buildString {
            append("已添加 ${added.size} 个接口")
            if (skippedDuplicates > 0) append("，跳过重复 $skippedDuplicates 条")
            if (parsed.unclearLines.isNotEmpty()) append("，第 ${parsed.unclearLines.joinToString("、")} 行看不清已跳过")
            if (skippedOverflow > 0) append("，超出上限 $skippedOverflow 条未加")
        }
        // 首页源保持不动：批量加源不该把你正在用的那条顶掉
        _state.update {
            it.copy(
                apiLines = repository.apiLines,
                appSettings = settings,
                videoApiConfigServerUrl = null,
                videoApiConfigServerError = null,
                videoApiConfigSavedMessage = summary,
            )
        }
        return ApiBatchApplyResult(summary = summary)
    }

    fun updateSearchQuery(query: String) {
        // 每敲一个字右栏结果就换一批，光标回到第一条，避免停在越界位置
        _state.update { it.copy(searchQuery = query, searchHotCursor = 0) }
        scheduleSuggestSearch(query)
    }

    private var suggestJob: Job? = null

    /**
     * 右栏实时联想。
     *
     * 旧做法：本地片名一个都没对上时，才把原样的几个字丢给全部片源去搜。两个硬伤：
     * ① 采集站搜索基本是片名 LIKE，错一个字/漏一个字直接 0 结果；
     * ② 电视遥控器打拼音（最常见）根本没救。
     * 现在照 FongMi/TV 的做法：停手 300ms 就打爱奇艺联想接口，它自己认拼音、错字、别名，
     * 回来的是能直接拿去搜源的「标准片名」。联想接口没结果时才退回原来的全网搜索兜底。
     */
    private fun scheduleSuggestSearch(rawQuery: String) {
        suggestJob?.cancel()
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            _state.update {
                it.copy(
                    searchSuggestResults = emptyList(),
                    searchSuggestSubtitles = emptyMap(),
                    searchSuggestLoading = false,
                    searchSuggestOnline = false,
                )
            }
            return
        }
        suggestJob = viewModelScope.launch {
            delay(300)
            _state.update { it.copy(searchSuggestLoading = true) }
            val suggestions = runCatching { searchSuggestRepository.suggest(query) }.getOrNull().orEmpty()
            if (suggestions.isNotEmpty()) {
                _state.update { s ->
                    // 用户又改了字，这批联想已经过期，丢掉
                    if (s.searchQuery.trim() != query) s
                    else s.copy(
                        searchSuggestResults = suggestions.map { it.toSearchOnlyMovie() },
                        searchSuggestSubtitles = suggestions.associate { it.name to it.subtitle },
                        searchSuggestLoading = false,
                        searchSuggestOnline = true,
                    )
                }
                return@launch
            }
            _state.update { it.copy(searchSuggestOnline = false) }
            try {
                repository.searchProgressively(
                    apiLineId = _state.value.let { it.preferredHomeApiLine?.id ?: it.selectedApiLineId },
                    page = 1,
                    keyword = query,
                    retryUnavailableSources = false,
                ).collect { update ->
                    val finished = update.completedSources == update.totalSources
                    _state.update { s ->
                        // 用户又改了字，落地的结果已经过期，丢掉
                        if (s.searchQuery.trim() != query) s
                        else s.copy(
                            searchSuggestResults = update.movies.take(18),
                            searchSuggestLoading = !finished,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.update { it.copy(searchSuggestLoading = false) }
            }
        }
    }

    fun openPhoneSearchDialog() {
        closePhoneSearchDialog()
        if (_state.value.screen != TvScreen.Search) return
        val generation = phoneSearchGeneration
        _state.update { it.copy(phoneSearchDialogVisible = true) }
        val server = PhoneSearchServer(viewModelScope,
            onSubmit = { query ->
                withContext(Dispatchers.Main.immediate) {
                    if (generation != phoneSearchGeneration || !_state.value.phoneSearchDialogVisible ||
                        _state.value.screen != TvScreen.Search || phoneSearchServer?.isSessionActive != true)
                        "扫码窗口已关闭或过期，请重新扫码。"
                    else { updateSearchQuery(query); submitSearch(); null }
                }
            },
            onDelivered = {
                withContext(Dispatchers.Main.immediate) {
                    if (generation == phoneSearchGeneration) {
                        _state.update { it.copy(phoneSearchCompletedNonce = it.phoneSearchCompletedNonce + 1) }
                        closePhoneSearchDialog()
                    }
                }
            },
            onExpired = {
                withContext(Dispatchers.Main.immediate) {
                    if (generation == phoneSearchGeneration) _state.update {
                        it.copy(phoneSearchUrl = null, phoneSearchError = "二维码已过期，请重新生成。")
                    }
                }
            },
        )
        phoneSearchServer = server
        phoneSearchStartJob = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) { server.start() }
                if (generation != phoneSearchGeneration) server.stop()
                else _state.update { it.copy(phoneSearchUrl = session.url) }
            } catch (cancelled: CancellationException) {
                server.stop()
                throw cancelled
            } catch (error: Exception) {
                server.stop()
                if (generation == phoneSearchGeneration) _state.update { it.copy(phoneSearchError = error.userMessage()) }
            }
        }
    }

    fun closePhoneSearchDialog() {
        phoneSearchGeneration++
        phoneSearchStartJob?.cancel()
        phoneSearchStartJob = null
        phoneSearchServer?.stop()
        phoneSearchServer = null
        _state.update { it.copy(phoneSearchDialogVisible = false, phoneSearchUrl = null, phoneSearchError = null) }
    }

    /** 离开找片页时清空输入框，避免下一次进来还挂着上一次的关键词。 */
    fun clearAiQuery() {
        _state.update { if (it.aiQuery.isEmpty()) it else it.copy(aiQuery = "") }
    }

    private var aiAutoSubmitJob: Job? = null

    fun updateAiQuery(query: String) {
        _state.update { it.copy(aiQuery = query, aiVoiceListening = false, aiError = null) }
        // 语音键把文字直接塞进输入框时（系统语音面板走的就是这条路），
        // 等用户说完停手 900ms 就自己开搜，不用再去按「找片」。
        aiAutoSubmitJob?.cancel()
        if (query.isNotBlank() && _state.value.screen == TvScreen.AiRecommend) {
            aiAutoSubmitJob = viewModelScope.launch {
                delay(900)
                val s = _state.value
                if (s.aiQuery == query && !s.aiLoading && s.screen == TvScreen.AiRecommend) {
                    submitAiRecommendation(query)
                }
            }
        }
    }

    fun submitAiRecommendation() {
        submitAiRecommendation(query = _state.value.aiQuery)
    }

    fun submitAiRecommendation(query: String) {
        submitAiRecommendationInternal(query = query, refreshBatch = false)
    }

    fun refreshAiRecommendationBatch() {
        submitAiRecommendationInternal(query = _state.value.aiQuery, refreshBatch = true)
    }

    fun showAiMessage(message: String) {
        _state.update {
            it.copy(
                screen = TvScreen.AiRecommend,
                aiLoading = false,
                aiVoiceListening = false,
                aiResolvingKeyword = null,
                aiError = message,
            )
        }
    }

    fun startAiVoiceListening() {
        _state.update {
            it.copy(
                screen = TvScreen.AiRecommend,
                aiLoading = false,
                aiVoiceListening = true,
                aiResolvingKeyword = null,
                aiError = null,
            )
        }
    }

    private fun submitAiRecommendationInternal(query: String, refreshBatch: Boolean) {
        val config = _state.value.appSettings.userAiRequestConfigOrNull() ?: return
        val trimmedQuery = query.trim()
        if (trimmedQuery.isBlank()) {
            _state.update { it.copy(aiVoiceListening = false, aiResults = emptyList(), aiError = "请输入找片需求") }
            return
        }
        val excludedNames = if (refreshBatch) {
            _state.value.aiResults.map { it.recommendation.name }
        } else {
            emptyList()
        }
        val requestQuery = buildAiRecommendationRequest(
            trimmedQuery, excludedNames, _state.value.aiTastes,
            com.tvbox.app.data.TasteSignalStore.topLiked(6).map { it.first },
        )
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    aiQuery = trimmedQuery,
                    aiLoading = true,
                    aiVoiceListening = false,
                    aiError = null,
                    aiResults = emptyList(),
                    aiResolvingKeyword = null,
                    aiTitle = if (refreshBatch) "AI 正在换一批" else "AI 正在找片",
                )
            }
            runCatching {
                val recommendations = aiRecommendationRepository.getRecommendations(
                    query = requestQuery,
                    userConfig = config,
                )
                recommendations.title to recommendations.items.map { AiRecommendationUiItem(recommendation = it) }
            }.onSuccess { (title, items) ->
                runCatching {
                    com.tvbox.app.data.AiSearchMemory.add(trimmedQuery)
                    _state.update { it.copy(aiSearchMemoryCount = com.tvbox.app.data.AiSearchMemory.load().size) }
                }
                _state.update {
                    it.copy(
                        aiLoading = false,
                        aiVoiceListening = false,
                        aiTitle = title.ifBlank { "AI 推荐" },
                        aiResults = items,
                        aiError = if (items.isEmpty()) "AI 没有返回可展示的推荐" else null,
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        aiLoading = false,
                        aiVoiceListening = false,
                        aiResults = emptyList(),
                        aiResolvingKeyword = null,
                        aiError = error.userMessage(),
                    )
                }
            }
        }
    }

    fun openAiRecommendation(item: AiRecommendationItem) {
        val keyword = item.searchKeyword.ifBlank { item.name }.trim()
        if (keyword.isBlank()) {
            _state.update { it.copy(aiError = "暂无该视频资源") }
            return
        }
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    aiError = null,
                    aiResolvingKeyword = keyword,
                )
            }
            runCatching { findPlayableMovie(item) }
                .onSuccess { movie ->
                    if (movie == null) {
                        _state.update {
                            it.copy(
                                screen = TvScreen.AiRecommend,
                                aiResolvingKeyword = null,
                                aiError = "暂无该视频资源",
                            )
                        }
                    } else {
                        runCatching {
                            com.tvbox.app.data.AiSearchMemory.add(
                                _state.value.aiQuery.ifBlank { item.name }, item.name,
                            )
                        }
                        _state.update { it.copy(aiResolvingKeyword = null, aiError = null) }
                        // 必须带上是「哪条线路」搜到的这部片：默认走 selectedApiLineId 时，
                        // 一旦 AI 用的源和当前选中源不是同一个，详情就会拿错源去查 id，直接查不到。
                        openDetail(movie.id, movie.apiLineId)
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            screen = TvScreen.AiRecommend,
                            aiResolvingKeyword = null,
                            aiError = error.userMessage(),
                        )
                    }
                }
        }
    }

    fun openDoubanHotDetail(item: DoubanHotItem) {
        val current = _state.value
        if (current.resolvingDoubanHotId == item.doubanId) return

        val apiLineId = current.selectedApiLineId
        doubanHotResolveJob?.cancel()
        doubanHotResolveJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    homeNotice = null,
                    resolvingDoubanHotId = item.doubanId,
                )
            }
            runCatching { findPlayableDoubanMovie(item.title, apiLineId) }
                .onSuccess { movie ->
                    _state.update { it.copy(resolvingDoubanHotId = null) }
                    if (movie == null) {
                        _state.update { it.copy(homeNotice = "暂无该视频资源") }
                    } else {
                        openDetail(movie.id, apiLineId)
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            resolvingDoubanHotId = null,
                            homeNotice = error.userMessage(),
                        )
                    }
                }
        }
    }

    fun submitSearch() = search(retryUnavailableSources = false)

    fun retrySearch() = search(retryUnavailableSources = true)

    private fun search(retryUnavailableSources: Boolean) {
        val rawQuery = _state.value.searchQuery.trim()
        if (rawQuery.isBlank()) {
            _state.update { it.copy(searchResults = emptyList(), searchError = "请输入搜索关键词") }
            return
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    searchLoading = true,
                    searchError = null,
                    searchResults = emptyList(),
                    searchCompletedSources = 0,
                    searchTotalSources = 0,
                    searchFailedSources = 0,
                    searchResultCursor = 0,
                    searchZone = 3,
                    searchShowResults = true,
                    searchEffectiveQuery = null,
                    searchFallbackNote = null,
                )
            }
            // 先把联想拉一次（错字 / 拼音 / 简称都靠它）。
            val suggestions = runCatching { searchSuggestRepository.suggest(rawQuery).map { it.name } }
                .getOrDefault(emptyList())
            val isAsciiInput = rawQuery.all { it.code in 65..90 || it.code in 97..122 }
            // 纯字母输入 = 电视遥控器打的拼音首字母（xmg → 新迷宫）。
            // 采集站不认识拉丁字母，把 "xmg" 丢过去它们会直接吐首页列表（足球 / 篮球那些）。
            // 所以这里先把拼音还原成中文片名，只用中文名去搜，字母本身一条都不发出去。
            val pinyinNames = if (isAsciiInput) {
                val q = rawQuery.lowercase()
                suggestions.filter { name ->
                    val initials = com.tvbox.app.domain.PinyinIndex.initialsOf(name).lowercase()
                    initials.isNotEmpty() && (initials == q || initials.startsWith(q))
                }.take(3)
            } else {
                emptyList()
            }
            // 原词搜不到时自动换写法（去副标题 / 去括号 / 去「第N季」/ 拆词 / 去标点）再搜，
            // 很多片子在采集站里存的名字和用户输入差一个字就直接 0 结果。
            val baseVariants = runCatching { searchQueryVariants(rawQuery) }.getOrDefault(listOf(rawQuery))
            val variants = when {
                // 拼音还原成功：直接用中文片名搜，拉丁字母不参与
                pinyinNames.isNotEmpty() -> pinyinNames
                // 字母没还原出来：不再拿字母去喂采集站，直接提示用户
                isAsciiInput -> emptyList()
                else -> {
                    val suggestVariants = suggestions
                        .filter { it != rawQuery && similarToQuery(it, rawQuery) }
                        .take(2)
                    (listOf(baseVariants.first()) + suggestVariants + baseVariants.drop(1))
                        .distinct().take(5)
                }
            }
            if (variants.isEmpty()) {
                _state.update {
                    it.copy(
                        searchLoading = false,
                        searchResults = emptyList(),
                        searchError = "「$rawQuery」没对上片名，打全拼（如 xinmigong）或直接打中文试试",
                        searchFallbackNote = if (suggestions.isNotEmpty()) "右边联想里点一条，直接就能搜到" else null,
                    )
                }
                return@launch
            }
            var lastError: String? = null
            for ((index, attempt) in variants.withIndex()) {
                var attemptMovies: List<Movie> = emptyList()
                var attemptError: String? = null
                val isLast = index == variants.lastIndex
                try {
                    repository.searchProgressively(
                        apiLineId = _state.value.let { it.preferredHomeApiLine?.id ?: it.selectedApiLineId },
                        page = 1,
                        keyword = attempt,
                        retryUnavailableSources = retryUnavailableSources,
                    ).collect { update ->
                        val finished = update.completedSources == update.totalSources
                        val failedSources = update.completedSources - update.successfulSources
                        attemptMovies = update.movies
                        // 采集站偶尔会把首页列表当搜索结果吐回来（片名跟关键词一点关系都没有）。
                        // 这里只认片名真含关键词的，一条都不沾就算这一轮没搜到，继续换写法。
                        val relevant = relevantSearchHits(update.movies, attempt)
                        val hasHit = relevant.isNotEmpty()
                        attemptError = when {
                            !finished -> null
                            update.movies.isEmpty() && update.successfulSources == 0 -> "暂时无法连接视频源，请重试"
                            failedSources > 0 && update.movies.isEmpty() -> "可用视频源未找到相关影片，部分视频源请求失败"
                            else -> "没有找到相关影片"
                        }
                        // 还有下一个写法要试时不能把 loading 关掉，否则界面会先闪一下「没找到」
                        val keepLoading = !finished || (!isLast && !hasHit)
                        _state.update {
                            it.copy(
                                searchLoading = keepLoading,
                                searchResults = if (hasHit) relevant else emptyList(),
                                searchCompletedSources = update.completedSources,
                                searchTotalSources = update.totalSources,
                                searchFailedSources = failedSources,
                                searchError = if (keepLoading) null else attemptError,
                                searchEffectiveQuery = if (hasHit) attempt else it.searchEffectiveQuery,
                            )
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    _state.update {
                        it.copy(searchLoading = false, searchError = error.userMessage())
                    }
                    return@launch
                }
                lastError = attemptError
                val relevant = relevantSearchHits(attemptMovies, attempt)
                if (relevant.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            searchLoading = false,
                            searchError = null,
                            searchResults = relevant,
                            searchEffectiveQuery = attempt,
                            searchFallbackNote = when {
                                attempt == rawQuery -> null
                                isAsciiInput -> "按拼音「${rawQuery}」对应到「$attempt」，已用中文片名搜"
                                else -> "「$rawQuery」没搜到，已自动改成「$attempt」再搜"
                            },
                        )
                    }
                    return@launch
                }
            }
            _state.update {
                it.copy(
                    searchLoading = false,
                    searchResults = emptyList(),
                    searchError = lastError ?: "没有找到相关影片",
                    searchFallbackNote = if (variants.size > 1) "换了 ${variants.size} 种写法都没搜到，换个片名试试" else null,
                )
            }
        }
    }

    /** 当前详情页这部片是不是已经在追剧清单里。 */
    fun isCurrentMovieFavorite(): Boolean {
        val movie = _state.value.detailMovie ?: return false
        return com.tvbox.app.data.FavoritesStore.isFavorite(_state.value.favorites, movie.id, movie.apiLineId)
    }

    /** 追剧 / 取消追剧。片在播也能用，控制条和详情页共用。 */
    fun toggleCurrentMovieFavorite() {
        val movie = _state.value.detailMovie ?: return
        val current = _state.value.favorites
        val already = com.tvbox.app.data.FavoritesStore.isFavorite(current, movie.id, movie.apiLineId)
        val next = if (already) {
            com.tvbox.app.data.FavoritesStore.remove(current, movie.id, movie.apiLineId)
        } else {
            val episodes = movie.playSources.maxOfOrNull { it.episodes.size } ?: 0
            com.tvbox.app.data.FavoritesStore.add(
                current,
                com.tvbox.app.data.FavoriteItem(
                    movieId = movie.id,
                    apiLineId = movie.apiLineId,
                    name = movie.name,
                    posterUrl = movie.posterUrl,
                    remarks = movie.remarks,
                    episodeCount = episodes,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        _state.update {
            it.copy(
                favorites = next,
                homeNotice = if (already) "已从「我在追的剧」移除" else "已加入「我在追的剧」",
            )
        }
    }

    /** 首页追剧卡片点进去：按原来那个源打开详情。 */
    fun openFavorite(item: com.tvbox.app.data.FavoriteItem) {
        openDetail(item.movieId, item.apiLineId)
    }

    fun openDetail(movieId: Int, apiLineId: String = _state.value.selectedApiLineId) {
        historyResumeJob?.cancel()
        detailJob?.cancel()
        retryDetailRequest = { openDetail(movieId, apiLineId) }
        val current = _state.value
        val returnScreen = when (current.screen) {
            TvScreen.AiRecommend -> TvScreen.AiRecommend
            TvScreen.Search -> TvScreen.Search
            TvScreen.History -> TvScreen.History
            TvScreen.NetPicks -> TvScreen.NetPicks
            TvScreen.Detail -> current.detailReturnScreen
            else -> TvScreen.Home
        }
        _state.update {
            it.copy(
                screen = TvScreen.Detail,
                detailReturnScreen = returnScreen,
                detailMovie = null,
                historyResume = null,
                detailLoading = true,
                detailError = null,
                detailCompletedSources = 0,
                detailTotalSources = 0,
                selectedSourceIndex = 0,
                selectedEpisodeIndex = 0,
                playerSourceIndex = 0,
                playerEpisodeIndex = 0,
                playerStartPositionMs = 0L,
            )
        }
        detailJob = viewModelScope.launch {
            var receivedPrimary = false
            try {
                repository.getDetailProgressively(apiLineId = apiLineId, id = movieId).collect { update ->
                    currentCoroutineContext().ensureActive()
                    if (receivedPrimary) {
                        _state.update { it.appendDetailSources(update) }
                    } else {
                        // 追剧中的片：源里集数变多就刷新记录，首页会显示「更新至 N 集」
                        val favoriteEpisodeCount = update.movie.playSources.maxOfOrNull { it.episodes.size } ?: 0
                        val favoriteNext = com.tvbox.app.data.FavoritesStore.updateEpisodeCount(
                            _state.value.favorites,
                            update.movie.id,
                            apiLineId,
                            favoriteEpisodeCount,
                            update.movie.remarks,
                        )
                        _state.update { state ->
                            val sourceIndex = resolveBestPlaybackSourceIndex(
                                state, update.movie, update.movie.preferredSourceIndex(), episodeIndex = 0,
                            )
                            state.copy(
                                detailMovie = update.movie,
                                detailLoading = false,
                                detailError = null,
                                detailCompletedSources = update.completedSources,
                                detailTotalSources = update.totalSources,
                                selectedSourceIndex = sourceIndex,
                                playerSourceIndex = sourceIndex,
                                favorites = favoriteNext,
                            )
                        }
                        receivedPrimary = true
                    }
                }
                if (!receivedPrimary) {
                    _state.update {
                        it.copy(detailLoading = false, detailError = "影片详情不存在")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                _state.update {
                    if (receivedPrimary) it.copy(detailTotalSources = 0)
                    else it.copy(detailLoading = false, detailError = error.userMessage())
                }
            }
        }
    }

    fun selectPlaySource(index: Int) {
        _state.update { state ->
            val maxIndex = (state.detailMovie?.playSources?.lastIndex ?: 0).coerceAtLeast(0)
            state.copy(
                selectedSourceIndex = index.coerceIn(0, maxIndex),
                selectedEpisodeIndex = 0,
            )
        }
    }

    fun openPlayer(
        sourceIndex: Int,
        episodeIndex: Int,
        startPositionMs: Long = 0L,
        returnTo: TvScreen = TvScreen.Detail,
    ) {
        val movie = _state.value.detailMovie
        if (movie != null && movie.apiLineId.startsWith("conflux:")) {
            // 扩展源的播放地址是按集现取的：先把这一集的地址解析出来，再进播放页
            viewModelScope.launch {
                val prepared = runCatching {
                    repository.prepareEpisode(movie, sourceIndex, episodeIndex)
                }.getOrDefault(movie)
                if (prepared != movie) _state.update { it.copy(detailMovie = prepared) }
                openPlayerNow(sourceIndex, episodeIndex, startPositionMs, returnTo)
            }
            return
        }
        openPlayerNow(sourceIndex, episodeIndex, startPositionMs, returnTo)
    }

    private fun openPlayerNow(
        sourceIndex: Int,
        episodeIndex: Int,
        startPositionMs: Long = 0L,
        returnTo: TvScreen = TvScreen.Detail,
    ) {
        stopHistoryRecovery()
        _state.update { state ->
            val movie = state.detailMovie
            val maxSourceIndex = (movie?.playSources?.lastIndex ?: 0).coerceAtLeast(0)
            val requestedSourceIndex = sourceIndex.coerceIn(0, maxSourceIndex)
            val requestedSource = movie?.playSources?.getOrNull(requestedSourceIndex)
            val requestedEpisodeIndex = episodeIndex.coerceIn(
                0,
                (requestedSource?.episodes?.lastIndex ?: 0).coerceAtLeast(0),
            )
            val selectedSourceIndex = movie?.let {
                resolveBestPlaybackSourceIndex(
                    state = state,
                    movie = it,
                    requestedSourceIndex = requestedSourceIndex,
                    episodeIndex = requestedEpisodeIndex,
                )
            } ?: requestedSourceIndex
            val selectedSource = movie?.playSources?.getOrNull(selectedSourceIndex)
            val selectedEpisodeIndex = requestedEpisodeIndex.coerceIn(
                0,
                (selectedSource?.episodes?.lastIndex ?: 0).coerceAtLeast(0),
            )
            // 从历史点进来：只要还是同一部片的同一集，就从上次看到的位置接着放。
            // 以前 resumeHistory 找不到备用线路时会停在详情页，这时手动点「播放」是 0，
            // 于是又从头开始——这里兜住这条路径。
            val selectedEpisode = selectedSource?.episodes?.getOrNull(selectedEpisodeIndex)
            // 从历史页点进来有 historyResume；但从首页/搜索/推荐直接进详情时它是空的，
            // 以前就一路 0 开始播。这里再从观看历史里按「同一部片」捞一条兜底，
            // 并且跨源也认：源不同 id 不同，就按剧名 + 集标题/集序号对齐。
            val resumeItem = state.historyResume?.item ?: run {
                val sameMovie = state.historyItems.filter {
                    it.positionMs > 0L && movie != null && it.movieName == movie.name
                }
                sameMovie.firstOrNull { it.movieId == movie?.id && it.apiLineId == movie?.apiLineId }
                    ?: sameMovie.firstOrNull {
                        (selectedEpisode?.title?.isNotBlank() == true && it.episodeTitle == selectedEpisode.title) ||
                            it.episodeIndex == selectedEpisodeIndex
                    }
            }
            val startAt = if (startPositionMs <= 0L && resumeItem != null && selectedEpisode != null) {
                val sameUrl = resumeItem.episodeUrl.isNotBlank() && resumeItem.episodeUrl == selectedEpisode.url
                val sameEpisodeTitle = resumeItem.episodeTitle.isNotBlank() &&
                    resumeItem.episodeTitle == selectedEpisode.title
                val sameSlot = resumeItem.movieName == movie?.name &&
                    resumeItem.episodeIndex == selectedEpisodeIndex
                if ((sameUrl || sameEpisodeTitle || sameSlot) && resumeItem.positionMs > 0L) {
                    resumeItem.positionMs
                } else {
                    0L
                }
            } else {
                startPositionMs
            }
            state.copy(
                screen = TvScreen.Player,
                selectedSourceIndex = selectedSourceIndex,
                selectedEpisodeIndex = selectedEpisodeIndex,
                playerSourceIndex = selectedSourceIndex,
                playerEpisodeIndex = selectedEpisodeIndex,
                playerStartPositionMs = startAt.coerceAtLeast(0L),
                playerCanSkipIntro = startAt <= 0L,
                playerPlayWhenReady = true,
                playerReturnScreen = returnTo,
            )
        }
    }

    // ---------- 直链播放：手机上粘地址，电视直接起播 ----------

    fun openPlayUrlDialog() {
        closePlayUrlDialog(stopOnly = true)
        lateinit var server: com.tvbox.app.data.PhonePlayServer
        server = com.tvbox.app.data.PhonePlayServer(
            parentScope = viewModelScope,
            onSubmit = { url ->
                withContext(Dispatchers.Main.immediate) {
                    if (activePlayUrlServer !== server || !server.isSessionActive) {
                        "电视已关掉这个窗口，请重新扫码。"
                    } else {
                        viewModelScope.launch { acceptDirectUrl(url) }
                        null
                    }
                }
            },
            onDelivered = {
                withContext(Dispatchers.Main.immediate) {
                    if (activePlayUrlServer === server) {
                        _state.update { it.copy(playUrlSavedMessage = "已收到地址，电视开始播放。") }
                    }
                }
            },
            onExpired = {
                withContext(Dispatchers.Main.immediate) {
                    if (activePlayUrlServer === server && _state.value.playUrlSavedMessage == null) {
                        _state.update {
                            it.copy(playUrlServerUrl = null, playUrlServerError = "二维码已过期，请重新生成。")
                        }
                    }
                }
            },
        )
        activePlayUrlServer = server
        _state.update {
            it.copy(
                playUrlDialogVisible = true,
                playUrlServerUrl = null,
                playUrlServerError = null,
                playUrlSavedMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { server.start() } }
                .onSuccess { session ->
                    if (activePlayUrlServer === server && server.isSessionActive) {
                        _state.update {
                            if (it.playUrlSavedMessage != null) it
                            else it.copy(playUrlServerUrl = session.url, playUrlServerError = null)
                        }
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    if (activePlayUrlServer === server) {
                        _state.update {
                            it.copy(playUrlServerUrl = null, playUrlServerError = "启动扫码服务失败：${error.userMessage()}")
                        }
                    }
                }
        }
    }

    fun closePlayUrlDialog() {
        closePlayUrlDialog(stopOnly = false)
    }

    private fun closePlayUrlDialog(stopOnly: Boolean) {
        activePlayUrlServer?.stop()
        activePlayUrlServer = null
        if (!stopOnly) {
            _state.update {
                it.copy(
                    playUrlDialogVisible = false,
                    playUrlServerUrl = null,
                    playUrlServerError = null,
                )
            }
        }
    }

    // ---------- 直链播放：历史地址 + 频道表 ----------

    // ---------- 已添加的视频接口：单条删除 ----------

    fun isApiManageScreen(): Boolean = _state.value.screen == TvScreen.ApiManage

    fun openApiManage() {
        _state.update {
            it.copy(
                screen = TvScreen.ApiManage,
                apiManageCursor = 0,
                apiTestRunning = false,
                apiTestTotal = 0,
                apiTestDone = 0,
                apiTestFailedIds = emptyList(),
                apiTestReport = null,
                apiTestConfirmDelete = false,
            )
        }
    }

    fun moveApiManageCursor(delta: Int) {
        _state.update {
            val list = it.appSettings.customVideoApiLines
            it.copy(apiManageCursor = (it.apiManageCursor + delta).coerceIn(-2, list.lastIndex.coerceAtLeast(-2)))
        }
    }

    /** 短按设成首页源；按住 650ms 删掉这个接口。 */
    fun pressApiManageOk() {
        if (apiManageHoldJob?.isActive == true) return
        val s = _state.value
        if (s.apiManageCursor == -2) {
            toggleAllApiSearchEnabled()
            return
        }
        if (s.apiManageCursor < 0) {
            when {
                s.apiTestConfirmDelete -> deleteFailedApiLines()
                s.apiTestRunning -> Unit
                s.apiTestFailedIds.isNotEmpty() -> _state.update { it.copy(apiTestConfirmDelete = true) }
                s.apiTestReport != null -> startApiManageTest()
                else -> startApiManageTest()
            }
            return
        }
        val line = s.appSettings.customVideoApiLines.getOrNull(s.apiManageCursor) ?: return
        apiManageHoldJob?.cancel()
        apiManageHoldJob = viewModelScope.launch {
            delay(650)
            deleteCustomApiLine(line.id)
            apiManageHoldJob = null
        }
    }

    fun releaseApiManageOk() {
        val job = apiManageHoldJob ?: return
        apiManageHoldJob = null
        if (job.isActive && _state.value.apiManageCursor >= 0) {
            job.cancel()
            val s = _state.value
            val line = s.appSettings.customVideoApiLines.getOrNull(s.apiManageCursor) ?: return
            switchHomeApiLine(line.id)
        }
    }

    fun deleteApiManageAtCursor() {
        val s = _state.value
        val line = s.appSettings.customVideoApiLines.getOrNull(s.apiManageCursor) ?: return
        deleteCustomApiLine(line.id)
    }

    /** 打开「AI 推荐源」：AI 每天扫出来的、验过能播的源，一键导入 */
    fun openAiSources() {
        _state.update { it.copy(aiSourceOpen = true, aiSourceMessage = "") }
        refreshAiSources()
    }

    fun closeAiSources() {
        _state.update { it.copy(aiSourceOpen = false) }
    }

    fun refreshAiSources() {
        if (_state.value.aiSourceLoading) return
        _state.update {
            it.copy(aiSourceLoading = true, aiSourceCandidates = emptyList(), aiSourceMessage = "")
        }
        viewModelScope.launch {
            val list = runCatching { aiSourceChannel.fetch() }.getOrDefault(emptyList())
            val existing = _state.value.appSettings.customVideoApiLines
                .map { it.baseUrl.lowercase() }
                .toSet()
            val fresh = list.filter { it.baseUrls.firstOrNull()?.lowercase().orEmpty() !in existing }
            _state.update {
                it.copy(
                    aiSourceLoading = false,
                    aiSourceCandidates = fresh,
                    aiSourceMessage = when {
                        list.isEmpty() -> "这次没拉到可用源，过会儿再试"
                        fresh.isEmpty() -> "AI 找到的源你都已经添加过了"
                        else -> "AI 验过 ${fresh.size} 个能用的新源"
                    },
                )
            }
        }
    }

    /** 一键导入 AI 找到的全部源，重复的自动跳过 */
    fun importAiSources() {
        val candidates = _state.value.aiSourceCandidates
        if (candidates.isEmpty()) return
        val current = _state.value.appSettings
        val existingUrls = current.customVideoApiLines.map { it.baseUrl.lowercase() }.toMutableSet()
        val existingIds = current.customVideoApiLines.map { it.id }.toMutableSet()
        var duplicate = 0
        var invalid = 0
        val added = mutableListOf<CustomVideoApiLine>()
        candidates.forEach { candidate ->
            val normalized = normalizeMacCmsApiUrl(candidate.baseUrls.firstOrNull().orEmpty())
            if (normalized == null) {
                invalid++
                return@forEach
            }
            val id = customVideoApiLineId(normalized)
            if (!existingUrls.add(normalized.lowercase()) || !existingIds.add(id)) {
                duplicate++
                return@forEach
            }
            if (current.customVideoApiLines.size + added.size >= MAX_BATCH_API_LINES) {
                duplicate++
                return@forEach
            }
            added += CustomVideoApiLine(
                id = id,
                name = candidate.name.ifBlank { fallbackApiLineName(normalized) },
                baseUrl = normalized,
                searchEnabled = true,
            )
        }
        if (added.isEmpty()) {
            // 失败也要说清楚原因，不能点了没反应
            _state.update {
                it.copy(
                    aiSourceMessage = buildString {
                        append("没导入成功：")
                        if (duplicate > 0) append("$duplicate 个你已经有；")
                        if (invalid > 0) append("$invalid 个地址格式不对；")
                        if (current.customVideoApiLines.size >= MAX_BATCH_API_LINES) {
                            append("自定义接口已满 ${MAX_BATCH_API_LINES} 条，删几条再试；")
                        }
                        append("可以点「重新扫描」换一批")
                    },
                )
            }
            return
        }
        val settings = current.copy(customVideoApiLines = current.customVideoApiLines + added)
        val ok = runCatching {
            saveSettings(settings)
            repository.updateCustomApiLines(settings.customVideoApiLines.toApiLines())
        }.isFailure
        _state.update {
            it.copy(
                appSettings = settings,
                apiLines = repository.apiLines,
                // 导入后列表明细清掉，把结果留在提示行上，用户按返回即可回设置页看到新接口
                aiSourceCandidates = emptyList(),
                aiSourceLoading = false,
                aiSourceMessage = if (ok) {
                    "导入失败，写配置出错，请再试一次"
                } else {
                    buildString {
                        append("✅ 已导入 ${added.size} 个源")
                        if (duplicate > 0) append("，重复跳过 $duplicate 个")
                        if (invalid > 0) append("，格式不对 $invalid 个")
                        append("。按返回回到设置页，点「一键体检」就会按速度排序")
                    }
                },
            )
        }
    }

    /** 光标停到某部片上：有缓存立刻显示，没有就等 0.6 秒再问模型，避免划过几十张卡就烧几十次钱 */
    fun onMovieFocused(name: String, year: String, typeName: String = "", description: String = "") {
        if (name.isBlank()) return
        val key = "$name|$year"
        if (_state.value.metaBriefKey == key) return
        val cached = runCatching { com.tvbox.app.data.AiMetaBrief.cached("b2:$key") }.getOrNull()
        _state.update {
            it.copy(
                metaBriefKey = key,
                metaBriefText = cached?.takeIf { text -> text != "?" },
            )
        }
        if (cached != null) return
        val config = _state.value.appSettings.userAiRequestConfigOrNull() ?: return
        metaBriefJob?.cancel()
        metaBriefJob = viewModelScope.launch {
            kotlinx.coroutines.delay(600)
            val text = runCatching {
                com.tvbox.app.data.AiMetaBrief.brief(config, name, year, typeName, description)
            }.getOrNull()
            if (_state.value.metaBriefKey == key) {
                _state.update { it.copy(metaBriefText = text) }
            }
        }
    }

    /** 暂停在片中段：问一句值不值得继续，只问一次，一次片子最多打扰一次 */
    fun requestPlayVerdict(positionMs: Long, durationMs: Long) {
        val snap = _state.value
        if (snap.playVerdict != null) return
        val totalMinutes = (durationMs / 60_000L).toInt()
        val watchedMinutes = (positionMs / 60_000L).toInt()
        if (totalMinutes < 40 || watchedMinutes < 8 || watchedMinutes > totalMinutes - 10) return
        val name = snap.detailMovie?.name ?: return
        val config = snap.appSettings.userAiRequestConfigOrNull() ?: return
        viewModelScope.launch {
            val text = runCatching {
                com.tvbox.app.data.AiMetaBrief.verdict(config, name, totalMinutes, watchedMinutes)
            }.getOrNull() ?: return@launch
            _state.update { it.copy(playVerdict = text) }
        }
    }

    fun dismissPlayVerdict() {
        if (_state.value.playVerdict != null) _state.update { it.copy(playVerdict = null) }
    }

    /** 一键体检：连通 → 测速 → 测真实画质，测完按「速度优先」把源重排，并把最快的设为默认源。 */
    fun startApiManageTest() {
        val s = _state.value
        if (s.apiTestRunning) return
        val lines = s.appSettings.customVideoApiLines
        if (lines.isEmpty()) {
            _state.update { it.copy(apiTestReport = "没有可测试的接口") }
            return
        }
        apiTestJob?.cancel()
        _state.update {
            it.copy(
                apiTestRunning = true,
                apiTestTotal = lines.size,
                apiTestDone = 0,
                apiTestFailedIds = emptyList(),
                apiTestReport = null,
                apiTestConfirmDelete = false,
            )
        }
        apiTestJob = viewModelScope.launch {
            val finished = AtomicInteger(0)
            val ranks = sourceProbe.probeAll(lines.map { it.toApiLine() }) {
                _state.update { state -> state.copy(apiTestDone = finished.incrementAndGet()) }
            }
            sourceRankStore.putAll(ranks)
            val allRanks = sourceRankStore.all()
            val failed = lines.filter { allRanks[it.id]?.okCount == 0 }.map { it.id }

            // 速度优先重排并落库：谁快谁排前面，没测到的保持原顺序跟在后头
            val ranked = com.tvbox.app.data.rankApiLines(lines.map { it.toApiLine() }, allRanks)
            val orderById = ranked.mapIndexed { index, apiLine -> apiLine.id to index }.toMap()
            val sortedLines = lines.sortedBy { orderById[it.id] ?: Int.MAX_VALUE }
            if (sortedLines.map { it.id } != lines.map { it.id }) {
                val latest = _state.value.appSettings
                val nextSettings = latest.copy(customVideoApiLines = sortedLines)
                saveSettings(nextSettings)
                _state.update { it.copy(appSettings = nextSettings) }
            }

            // 最快且连通的那条设为首页源，打开就是它先放
            val fastest = ranked.firstOrNull {
                val rank = allRanks[it.id]
                rank != null && rank.measured && rank.okCount > 0
            }
            val fastestRank = fastest?.let { allRanks[it.id] }
            val fastestMs = fastestRank?.latencyMs ?: 0
            val report = when {
                failed.isEmpty() -> "${lines.size} 个接口全部连得上 · 已按速度排好，最快 ${fastestMs}ms"
                else -> "${lines.size} 个里 ${failed.size} 个连不上 · 其余已按速度排好"
            }
            _state.update {
                it.copy(
                    apiTestRunning = false,
                    apiTestDone = lines.size,
                    apiTestFailedIds = failed,
                    apiTestReport = report,
                    sourceRanks = allRanks,
                )
            }
        }
    }

    /** 确认删除所有测不通的接口 */
    private fun deleteFailedApiLines() {
        val ids = _state.value.apiTestFailedIds
        ids.forEach { deleteCustomApiLine(it, refresh = false) }
        val left = _state.value.appSettings.customVideoApiLines.size
        _state.update {
            it.copy(
                apiTestFailedIds = emptyList(),
                apiTestConfirmDelete = false,
                apiTestReport = "已删除 ${ids.size} 个连不上的接口，还剩 $left 个",
                apiManageCursor = -1,
            )
        }
        refreshHome()
    }

    /** 返回键：取消删除确认。返回 true 表示这次按键被吃掉，不退出页面 */
    fun cancelApiTestConfirm(): Boolean {
        if (!_state.value.apiTestConfirmDelete) return false
        _state.update { it.copy(apiTestConfirmDelete = false) }
        return true
    }

    /** 光标是否落在某条接口上（而不是顶部测试条） */
    fun apiManageOnLine(): Boolean = _state.value.apiManageCursor >= 0

    /** 顶部总开关：只要有一条关着就全部打开，全开状态下则全部关掉 */
    fun toggleAllApiSearchEnabled() {
        val s = _state.value
        val lines = s.appSettings.customVideoApiLines
        if (lines.isEmpty()) {
            _state.update { it.copy(videoApiConfigSavedMessage = "还没有可切换的接口") }
            return
        }
        val anythingOff = lines.any { !it.searchEnabled }
        val target = anythingOff
        val updated = lines.map { it.copy(searchEnabled = target) }
        val settings = s.appSettings.copy(customVideoApiLines = updated)
        saveSettings(settings)
        repository.updateCustomApiLines(updated.toApiLines())
        _state.update {
            it.copy(
                appSettings = settings,
                apiLines = repository.apiLines,
                videoApiConfigSavedMessage = if (target) {
                    "已把 ${updated.size} 个接口全部改为参与搜索"
                } else {
                    "已把 ${updated.size} 个接口全部改为不参与搜索"
                },
            )
        }
    }

    /** 接口列表里左右键切换这一条「参与搜索 / 不参与搜索」 */
    fun toggleApiManageSearchEnabled() {
        val s = _state.value
        val line = s.appSettings.customVideoApiLines.getOrNull(s.apiManageCursor) ?: return
        val updated = s.appSettings.customVideoApiLines.map {
            if (it.id == line.id) it.copy(searchEnabled = !it.searchEnabled) else it
        }
        val settings = s.appSettings.copy(customVideoApiLines = updated)
        saveSettings(settings)
        repository.updateCustomApiLines(updated.toApiLines())
        val nowEnabled = updated.first { it.id == line.id }.searchEnabled
        _state.update {
            it.copy(
                appSettings = settings,
                apiLines = repository.apiLines,
                videoApiConfigSavedMessage = if (nowEnabled) {
                    "「${line.name}」已参与搜索"
                } else {
                    "「${line.name}」已停止参与搜索"
                },
            )
        }
    }

    private fun switchHomeApiLine(lineId: String) {
        val current = _state.value.appSettings
        if (current.homeApiLineId == lineId) return
        val settings = current.copy(homeApiLineId = lineId)
        saveSettings(settings)
        _state.update {
            it.copy(
                appSettings = settings,
                selectedApiLineId = lineId,
                selectedParentCategoryId = null,
                selectedCategoryId = null,
                movies = emptyList(),
                page = 1,
            )
        }
        refreshHome()
    }

    private fun deleteCustomApiLine(lineId: String, refresh: Boolean = true) {
        val current = _state.value.appSettings
        val target = current.customVideoApiLines.firstOrNull { it.id == lineId } ?: return
        val left = current.customVideoApiLines.filterNot { it.id == lineId }
        val wasHome = current.homeApiLineId == lineId
        val nextHome = if (wasHome) {
            left.firstOrNull()?.id ?: "liangzi"
        } else {
            current.homeApiLineId
        }
        val settings = current.copy(customVideoApiLines = left, homeApiLineId = nextHome)
        saveSettings(settings)
        runCatching { repository.updateCustomApiLines(left.toApiLines()) }
        _state.update {
            it.copy(
                appSettings = settings,
                apiLines = repository.apiLines,
                selectedApiLineId = if (wasHome) nextHome else it.selectedApiLineId,
                apiManageCursor = it.apiManageCursor.coerceAtMost((left.size - 1).coerceAtLeast(0)),
                videoApiConfigSavedMessage = "已删除接口：${target.name}",
            )
        }
        if (wasHome && refresh) refreshHome()
    }

    fun isDirectPlayScreen(): Boolean = _state.value.screen == TvScreen.DirectPlay

    fun isDirectChannelsScreen(): Boolean = _state.value.screen == TvScreen.DirectChannels

    /** 直链页 OK：按住 650ms 删掉这条历史，抬手前松开才是播放。 */
    fun pressDirectOk() {
        if (directOkHoldJob?.isActive == true) return
        val s = _state.value
        if (s.directCursor <= 0) {
            openPlayUrlDialog()
            return
        }
        directOkHoldJob?.cancel()
        directOkHoldJob = viewModelScope.launch {
            delay(650)
            deleteDirectAtCursor()
            directOkHoldJob = null
        }
    }

    fun releaseDirectOk() {
        val job = directOkHoldJob ?: return
        directOkHoldJob = null
        if (job.isActive) {
            job.cancel()
            runDirectCursor()
        }
    }

    fun openDirectPlay() {
        _state.update {
            it.copy(
                screen = TvScreen.DirectPlay,
                directUrls = com.tvbox.app.data.DirectUrlStore.load(),
                directCursor = 0,
                directError = null,
                directLoading = false,
            )
        }
    }

    fun moveDirectCursor(delta: Int) {
        _state.update {
            val count = it.directUrls.size + 1
            it.copy(directCursor = (it.directCursor + delta).coerceIn(0, (count - 1).coerceAtLeast(0)))
        }
    }

    /** 光标在「＋ 粘贴新地址」上是扫码；落在历史条目上就播它。 */
    fun runDirectCursor() {
        val s = _state.value
        if (s.directCursor <= 0) {
            openPlayUrlDialog()
            return
        }
        s.directUrls.getOrNull(s.directCursor - 1)?.let { openDirectEntry(it) }
    }

    fun deleteDirectAtCursor() {
        val s = _state.value
        if (s.directCursor <= 0) return
        val entry = s.directUrls.getOrNull(s.directCursor - 1) ?: return
        val left = com.tvbox.app.data.DirectUrlStore.forget(entry.url)
        _state.update {
            it.copy(
                directUrls = left,
                directCursor = it.directCursor.coerceAtMost(left.size),
            )
        }
    }

    fun moveDirectChannelCursor(delta: Int) {
        _state.update {
            if (it.directChannels.isEmpty()) it
            else it.copy(
                directChannelCursor = (it.directChannelCursor + delta)
                    .coerceIn(0, it.directChannels.lastIndex),
            )
        }
    }

    /** 播放页里上下键换台：循环切，越界就绕回去。 */
    fun switchDirectChannel(delta: Int) {
        val s = _state.value
        if (s.directChannels.isEmpty()) return
        val size = s.directChannels.size
        val next = ((s.directChannelCursor + delta) % size + size) % size
        val channel = s.directChannels.getOrNull(next) ?: return
        _state.update { it.copy(directChannelCursor = next) }
        playDirectUrl(channel.url, channel.title, TvScreen.DirectChannels)
    }

    fun runDirectChannelCursor() {
        val s = _state.value
        val channel = s.directChannels.getOrNull(s.directChannelCursor) ?: return
        playDirectUrl(channel.url, channel.title, TvScreen.DirectChannels)
    }

    private fun openDirectEntry(entry: com.tvbox.app.data.DirectUrlEntry) {
        if (entry.isPlaylist) {
            loadDirectPlaylist(entry.url, entry.title)
        } else {
            playDirectUrl(entry.url, entry.title, TvScreen.DirectPlay)
        }
    }

    private fun loadDirectPlaylist(url: String, title: String) {
        _state.update { it.copy(directLoading = true, directError = null) }
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { M3uPlaylist.fetchChannels(url) } }
                .getOrNull()
            if (result.isNullOrEmpty()) {
                _state.update {
                    it.copy(directLoading = false, directError = "这个地址没解析出频道，检查一下链接是不是 m3u 列表")
                }
                return@launch
            }
            _state.update {
                it.copy(
                    screen = TvScreen.DirectChannels,
                    directChannels = result,
                    directChannelTitle = title,
                    directChannelCursor = 0,
                    directLoading = false,
                    directError = null,
                )
            }
        }
    }

    /** 手机提交过来的地址：先探一眼是频道表还是单条流，落历史，再决定怎么播。 */
    private suspend fun acceptDirectUrl(url: String) {
        _state.update { it.copy(directLoading = true, directError = null, screen = TvScreen.DirectPlay) }
        val head = runCatching { withContext(Dispatchers.IO) { M3uPlaylist.peek(url) } }.getOrDefault("")
        val isPlaylist = runCatching { M3uPlaylist.looksLikePlaylist(url, head) }.getOrDefault(false)
        val title = if (isPlaylist) "频道表 · " + url.substringAfterLast('/').take(24)
        else url.substringAfterLast('/').take(40).ifBlank { url }
        val list = com.tvbox.app.data.DirectUrlStore.remember(
            url = url,
            title = title,
            kind = if (isPlaylist) com.tvbox.app.data.DirectUrlStore.KIND_PLAYLIST
            else com.tvbox.app.data.DirectUrlStore.KIND_STREAM,
        )
        _state.update { it.copy(directUrls = list, directLoading = false) }
        if (isPlaylist) loadDirectPlaylist(url, title) else playDirectUrl(url, title, TvScreen.DirectPlay)
    }

    /** 把一条直链拼成临时影片，直接进播放器（HLS / mp4 都走 ExoPlayer）。 */
    private fun playDirectUrl(url: String, title: String = "直链播放", returnTo: TvScreen = TvScreen.DirectPlay) {
        val movie = Movie(
            id = -9000,
            apiLineId = "direct",
            apiLineName = "直链",
            name = title.ifBlank { "直链播放" },
            typeId = 0,
            typeName = "直链",
            posterUrl = "",
            remarks = "",
            year = "",
            area = "",
            language = "",
            actor = "",
            director = "",
            duration = "",
            description = "",
            playSources = listOf(
                PlaySource(
                    name = "直链",
                    episodes = listOf(PlayEpisode(title = "正片", url = url)),
                    lineId = "direct",
                    lineName = "直链",
                ),
            ),
        )
        _state.update {
            it.copy(
                detailMovie = movie,
                detailLoading = false,
                selectedSourceIndex = 0,
                selectedEpisodeIndex = 0,
                playUrlDialogVisible = false,
                playUrlServerUrl = null,
            )
        }
        closePlayUrlDialog(stopOnly = true)
        openPlayer(0, 0, returnTo = returnTo)
    }

    // ---------- 搜索页 OK：短按搜索，长按删历史 ----------

    /**
     * 遥控器按下 OK。只有停在「搜索历史」条目上才需要等：按住 650ms 删掉这条，
     * 抬手前就松开则按短按处理（用这条历史去搜）。
     */
    fun pressSearchOk(context: android.content.Context) {
        // 这台遥控器长按会一直发 repeatCount=0 的 DOWN，不能每次都重启计时，否则永远到不了 650ms
        if (searchOkHoldJob?.isActive == true) return
        val s = _state.value
        if (s.searchZone != 0) {
            runSearchCursor(context)
            return
        }
        searchOkHoldJob?.cancel()
        searchOkHoldJob = viewModelScope.launch {
            delay(650)
            val cur = _state.value
            val word = cur.searchHistory.getOrNull(cur.searchHistoryCursor) ?: return@launch
            val left = com.tvbox.app.data.SearchHistoryStore.forget(word)
            _state.update {
                it.copy(
                    searchHistory = left,
                    searchHistoryCursor = it.searchHistoryCursor.coerceAtMost((left.size - 1).coerceAtLeast(0)),
                )
            }
            searchOkHoldJob = null
        }
    }

    /** 菜单键：删掉光标所在的这条历史，返回 true 表示确实删了。 */
    fun deleteSearchHistoryAtCursor(): Boolean {
        val s = _state.value
        if (s.searchZone != 0) return false
        val word = s.searchHistory.getOrNull(s.searchHistoryCursor) ?: return false
        val left = com.tvbox.app.data.SearchHistoryStore.forget(word)
        _state.update {
            it.copy(
                searchHistory = left,
                searchHistoryCursor = it.searchHistoryCursor.coerceAtMost((left.size - 1).coerceAtLeast(0)),
            )
        }
        return true
    }

    /** 遥控器抬起 OK：计时还没到就是短按。 */
    fun releaseSearchOk(context: android.content.Context) {
        if (_state.value.searchZone != 0) return
        val job = searchOkHoldJob ?: return
        searchOkHoldJob = null
        if (job.isActive) {
            job.cancel()
            runSearchCursor(context)
        }
    }

    /** 光标进入推荐区时，把高亮对齐到正在显示的那一条。 */
    fun syncDailyPickCursor(index: Int) {
        val s = _state.value
        if (s.dailyPick.isEmpty()) return
        if (index !in s.dailyPick.indices) return
        if (s.dailyPickCursor == index) return
        _state.update { it.copy(dailyPickCursor = index) }
    }

    /** 首页推荐条自动往下挪一条（不抢用户光标）。 */
    fun advanceDailyPickAuto() {
        val s = _state.value
        if (s.screen != TvScreen.Home) return
        if (s.dailyPick.size <= 2) return
        if (s.homeNavCursor == HOME_DAILY_FOCUS) return
        _state.update { it.copy(dailyPickCursor = (it.dailyPickCursor + 1) % it.dailyPick.size) }
    }

    fun clearPlaybackStats() {
        viewModelScope.launch {
            runCatching { playbackHealthRepository.clear() }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    fun resumeHistory(item: WatchHistoryItem, returnScreen: TvScreen = TvScreen.Home) {
        historyResumeJob?.cancel()
        detailJob?.cancel()
        retryDetailRequest = { resumeHistory(item, returnScreen) }

        // 落盘缓存（5 天）命中时，不在进播放前做联网验活——那是一次完整的网络往返，
        // 实测要 0.5~1.5 秒，正好把「秒开」吃掉。用户的要求很明确：先用本地缓存立刻起播，
        // 网络在后面同时接；地址真死了由静默换线接住（reportHistoryPlaybackFailure/recoverHistoryPlayback）。
        // 所以这里直接起播，验活放到后台做：验不通只把缓存抹掉，不影响当前这一播。
        val cachedCandidate = resumeCache.get(resumeCacheKey(item))

        if (cachedCandidate != null) {
            _state.update { it.startResumeFromCache(item, cachedCandidate, returnScreen) }
            resumeCache.put(resumeCacheKey(item), cachedCandidate)
            val cachedUrl = cachedCandidate.playSources.firstNotNullOfOrNull { source ->
                val index = source.resumeEpisodeIndex(item)
                index?.let { source.episodes.getOrNull(it)?.url }
            }
            if (cachedUrl != null) {
                historyResumeJob = viewModelScope.launch {
                    if (!cachedUrlAlive(cachedUrl)) {
                        resumeCache.remove(resumeCacheKey(item))
                    }
                }
            }
            return
        }

        startResumeLookup(item, returnScreen)
    }

    /** 缓存不可用时的兜底：等页面上等后台把当前有效线路找出来，找到就直接从上次进度起播。 */
    private fun startResumeLookup(item: WatchHistoryItem, returnScreen: TvScreen) {
        // 历史里只有「上次那一集」的旧地址，这种地址大多是短时有效的（采集站每次请求都会换 token），
        // 直接拿它起播必然 Source error。所以：先把状态摆成「正在接上次的线路」，
        // 后台去找这条当前有效的线路，找到就直接从上次进度起播。
        val instantMovie = instantMovieFromHistory(item)
        _state.update {
            it.copy(
                screen = TvScreen.Detail,
                detailReturnScreen = returnScreen,
                detailMovie = instantMovie,
                historyResume = HistoryResumeState(item),
                detailLoading = false,
                detailError = null,
                detailCompletedSources = 0,
                detailTotalSources = 0,
                selectedSourceIndex = 0,
                selectedEpisodeIndex = 0,
            )
        }
        historyResumeJob = viewModelScope.launch {
            // 这条历史如果指向的源已经失效，全源逐个找最长能拖十几秒，用户看到的就是「一直转圈」。
            // 给整趟查找一个总时限，到点就收，宁可给出「找不到」也不让界面无限等。
            var latestCandidate: com.tvbox.app.domain.Movie? = null
            try {
                kotlinx.coroutines.withTimeoutOrNull(RESUME_LOOKUP_TIMEOUT_MS) {
                    repository.findResumeSources(item).collect { candidate ->
                        currentCoroutineContext().ensureActive()
                        latestCandidate = candidate
                        if (candidate.hasPlayableResumeEpisode(item)) {
                            resumeCache.put(resumeCacheKey(item), candidate)
                        }
                        _state.update { it.applyResumeCandidate(item, candidate) }
                    }
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            } catch (_: Exception) {
                // Finish this lookup just as when all candidate sources have failed.
            }
            currentCoroutineContext().ensureActive()
            _state.update { state ->
                val resume = state.historyResume ?: return@update state
                val foundNothing = state.detailMovie == null || state.detailMovie.playSources.isEmpty()
                state.copy(
                    historyResume = resume.copy(searching = false),
                    detailLoading = false,
                    detailError = if (foundNothing && state.screen == TvScreen.Detail) {
                        if (latestCandidate != null) "这一集没找到可用的播放地址，按 OK 重试"
                        else "这部片的源可能已经失效了，按 OK 重试，或返回用片名重新搜一次"
                    } else null,
                )
            }
        }
    }

    /**
     * 历史页预取已去掉：改成「播放过的线路落盘缓存 5 天」，不再每次进历史页去骚扰采集站。
     */
    /** 快速验活：只取地址的前 1 个字节，能拿到 2xx/206 就认为这条地址现在还能用。 */
    private suspend fun cachedUrlAlive(url: String): Boolean = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.IO
    ) {
        runCatching {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", com.tvbox.app.data.MediaUaInterceptor.PLAYER_UA)
                .header("Range", "bytes=0-1")
                .build()
            client.newCall(request).execute().use { response ->
                val code = response.code
                code in 200..299 && !response.header("Content-Type").orEmpty().contains("text/html", true)
            }
        }.getOrDefault(false)
    }

    private fun resumeCacheKey(item: WatchHistoryItem): String =
        "${item.apiLineId}:${item.movieId}:${item.episodeTitle}"

    private fun Movie.hasPlayableResumeEpisode(item: WatchHistoryItem): Boolean =
        playSources.any { source ->
            val index = source.resumeEpisodeIndex(item)
            index != null && source.episodes.getOrNull(index)?.url?.isNotBlank() == true
        }

    /**
     * 把一条观看历史转成「只有上次那一集」的片子，用来秒开续播。
     * 历史里没存播放地址（很老的记录）就返回 null，退回原来的详情页加载流程。
     */
    private fun instantMovieFromHistory(item: WatchHistoryItem): Movie? {
        if (item.movieName.isBlank() && item.posterUrl.isBlank()) return null
        return Movie(
            id = item.movieId,
            apiLineId = item.apiLineId,
            apiLineName = item.apiLineName,
            name = item.movieName,
            typeId = 0,
            typeName = item.typeName,
            posterUrl = item.posterUrl,
            remarks = item.remarks,
            year = item.movieYear.orEmpty(),
            area = "",
            language = "",
            actor = "",
            director = "",
            duration = "",
            description = "",
            // 故意不给占位剧集：旧地址多半已经失效，点它只会再报一次 Source error。
            // 等后台找到当前有效的线路，applyResumeCandidate 会自动接上并起播。
            playSources = emptyList(),
        )
    }

    private fun stopHistoryRecovery() {
        val resume = _state.value.historyResume ?: return
        historyResumeJob?.cancel()
        _state.update {
            it.copy(historyResume = resume.copy(searching = false, recoveryEnabled = false, failurePositionMs = null))
        }
    }

    /**
     * 后台偷偷比一遍线路清晰度：不拖慢进播放，播放稳定几秒后才开始，
     * 只读 m3u8 头部、不下载视频，发现明显更清晰的再弹提示，用户不同意就不切。
     */
    internal fun probeQualityUpgrade() {
        val snap = _state.value
        if (snap.qualityHintChecked || snap.qualityHint != null) return
        _state.update { it.copy(qualityHintChecked = true) }
        val movie = snap.detailMovie ?: return
        val sources = movie.playSources
        if (sources.size < 2) return
        val currentIndex = snap.playerSourceIndex.coerceIn(0, sources.lastIndex)
        viewModelScope.launch {
            runCatching {
                val currentHeight = com.tvbox.app.data.StreamQualityProbe.qualityOf(sources[currentIndex])
                val probed = coroutineScope {
                    sources.mapIndexed { index, source ->
                        async { index to com.tvbox.app.data.StreamQualityProbe.qualityOf(source) }
                    }.awaitAll()
                }
                val best = probed
                    .filter { it.first != currentIndex && it.second > 0 }
                    .maxByOrNull { it.second }
                    ?: return@runCatching
                // 只在高出一档以上才打扰用户：720 → 1080、1080 → 4K
                if (best.second >= currentHeight + 200) {
                    val line = sources[best.first]
                    _state.update {
                        if (it.screen != TvScreen.Player) it
                        else it.copy(
                            qualityHint = QualityUpgrade(
                                sourceIndex = best.first,
                                lineName = line.lineName.ifBlank { line.name },
                                height = best.second,
                                currentHeight = currentHeight,
                            ),
                        )
                    }
                }
            }
        }
    }

    /** 用户按 OK：切到更清晰的那条线，保持当前进度。 */
    internal fun applyQualityUpgrade(positionMs: Long) {
        val hint = _state.value.qualityHint ?: return
        _state.update {
            it.copy(
                qualityHint = null,
                selectedSourceIndex = hint.sourceIndex,
                playerSourceIndex = hint.sourceIndex,
                playerStartPositionMs = positionMs.coerceAtLeast(0L),
                playerCanSkipIntro = false,
            )
        }
    }

    /** 用户不换：直接丢掉提示，本片不再打扰。 */
    internal fun dismissQualityUpgrade() {
        _state.update { it.copy(qualityHint = null) }
    }

    internal fun reportHistoryPlaybackFailure(positionMs: Long, issueType: PlaybackIssueType?): Boolean {
        val current = _state.value
        val resume = current.historyResume ?: return false
        // 历史续播的容错不受「播放管家自动换线」开关限制：用户关掉那个开关的意思是
        // 正常看片时别偷偷给我换线路，但从历史点进来的这条旧地址一旦失效，
        // 就该在后台静默换到能播的线路上接着播，而不是甩一句 Source error 让片停住。
        if (!resume.recoveryEnabled || current.screen != TvScreen.Player) return false
        val url = current.detailMovie?.playSources?.getOrNull(current.playerSourceIndex)
            ?.episodes?.getOrNull(current.playerEpisodeIndex)?.url ?: return false
        if (issueType != null) recordPlaybackIssue(current, issueType)
        _state.update {
            it.copy(historyResume = resume.copy(
                failedUrls = resume.failedUrls + url,
                failurePositionMs = positionMs.coerceAtLeast(0L),
            ))
        }
        // 手上这份线路全试过了（没有别的线可切）：悄悄回采集站再拿一遍最新线路，
        // 拿到就交给上面的换线逻辑接着播；全程不打扰用户。
        val afterFail = _state.value
        if (afterFail.historyPlaybackTarget() == null && resume.silentRetryCount < 2) {
            _state.update { state ->
                state.copy(historyResume = state.historyResume?.copy(silentRetryCount = resume.silentRetryCount + 1))
            }
            historyResumeJob?.cancel()
            historyResumeJob = viewModelScope.launch {
                var retried = false
                try {
                    kotlinx.coroutines.withTimeoutOrNull(RESUME_LOOKUP_TIMEOUT_MS) {
                        repository.findResumeSources(resume.item).collect { candidate ->
                            currentCoroutineContext().ensureActive()
                            if (candidate.hasPlayableResumeEpisode(resume.item)) {
                                retried = true
                                resumeCache.put(resumeCacheKey(resume.item), candidate)
                            }
                            _state.update { state -> state.applyResumeCandidate(resume.item, candidate) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancelled
                } catch (_: Exception) {
                    // 静默重找失败就算了，下面还会照常给出错误提示。
                }
                if (!retried) {
                    _state.update { state ->
                        val r = state.historyResume ?: return@update state
                        state.copy(historyResume = r.copy(recoveryEnabled = false))
                    }
                }
            }
        }
        return true
    }

    internal fun recoverHistoryPlayback(): Boolean {
        val current = _state.value
        val resume = current.historyResume ?: return false
        val position = resume.failurePositionMs ?: return false
        if (current.screen != TvScreen.Player || !current.playerPlayWhenReady ||
            !resume.recoveryEnabled
        ) return false
        val target = current.historyPlaybackTarget() ?: return false
        _state.update {
            it.copy(
                historyResume = resume.copy(failurePositionMs = null),
                selectedSourceIndex = target.first, playerSourceIndex = target.first,
                selectedEpisodeIndex = target.second, playerEpisodeIndex = target.second,
                playerStartPositionMs = position, playerCanSkipIntro = false,
            )
        }
        return true
    }

    internal fun clearHistoryPlaybackFailure() {
        _state.update { state ->
            val resume = state.historyResume ?: return@update state
            if (resume.failurePositionMs == null && resume.failedUrls.isEmpty()) return@update state
            state.copy(historyResume = resume.copy(failurePositionMs = null, failedUrls = emptySet()))
        }
    }

    internal fun retryHistoryPlayback() {
        val current = _state.value
        val resume = current.historyResume ?: return
        val position = resume.failurePositionMs ?: return
        if (current.screen == TvScreen.Player && !resume.searching) {
            val latest = current.historyItems.firstOrNull {
                it.apiLineId == resume.item.apiLineId && it.movieId == resume.item.movieId
            } ?: resume.item
            resumeHistory(latest.copy(positionMs = position), current.detailReturnScreen)
        }
    }

    fun playNextEpisode() {
        val current = _state.value
        val episodes = current.detailMovie
            ?.playSources
            ?.getOrNull(current.playerSourceIndex)
            ?.episodes
            .orEmpty()
        if (current.playerEpisodeIndex < episodes.lastIndex) {
            stopHistoryRecovery()
            _state.update {
                val nextEpisodeIndex = it.playerEpisodeIndex + 1
                it.copy(
                    selectedSourceIndex = it.playerSourceIndex,
                    selectedEpisodeIndex = nextEpisodeIndex,
                    playerEpisodeIndex = nextEpisodeIndex,
                    playerStartPositionMs = 0L,
                    playerCanSkipIntro = true,
                )
            }
        }
    }

    fun playPreviousEpisode() {
        if (_state.value.playerEpisodeIndex > 0) {
            stopHistoryRecovery()
            _state.update {
                val previousEpisodeIndex = it.playerEpisodeIndex - 1
                it.copy(
                    selectedSourceIndex = it.playerSourceIndex,
                    selectedEpisodeIndex = previousEpisodeIndex,
                    playerEpisodeIndex = previousEpisodeIndex,
                    playerStartPositionMs = 0L,
                    playerCanSkipIntro = true,
                )
            }
        }
    }

    fun switchToNextPlayableSource(
        blockedSourceIndexes: Set<Int>,
        positionMs: Long,
        playWhenReady: Boolean,
        issueType: PlaybackIssueType? = null,
        autoTriggered: Boolean = true,
    ): PlaybackAgentDecision {
        val current = _state.value
        if (issueType != null) {
            recordPlaybackIssue(current, issueType)
        }
        if (autoTriggered && !current.appSettings.playbackAgentAutoSwitchEnabled) {
            return PlaybackAgentDecision(nextSourceIndex = null)
        }
        val movie = current.detailMovie ?: return PlaybackAgentDecision(nextSourceIndex = null)
        val decision = playbackAgent.selectNextSource(
            movie = movie,
            currentSourceIndex = current.playerSourceIndex,
            episodeIndex = current.playerEpisodeIndex,
            blockedSourceIndexes = blockedSourceIndexes,
            healthSnapshot = current.playbackHealth,
        )
        val nextSourceIndex = decision.nextSourceIndex ?: return decision

        if (!switchPlayerSource(nextSourceIndex, positionMs, playWhenReady)) {
            return PlaybackAgentDecision(nextSourceIndex = null)
        }
        return decision
    }

    fun recordPlaybackSuccess() {
        val current = _state.value
        val key = current.playbackHealthKeyOrNull() ?: return
        viewModelScope.launch {
            runCatching { playbackHealthRepository.recordSuccess(key, System.currentTimeMillis()) }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    fun updateDeviceMode(mode: DeviceMode) {
        if (_state.value.appSettings.deviceMode == mode) return
        val settings = _state.value.appSettings.copy(deviceMode = mode)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateDefaultIntroSkipSeconds(seconds: Int) {
        val settings = _state.value.appSettings.copy(defaultIntroSkipSeconds = seconds.coerceIn(0, 600))
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun consumeIntroStartRequest(playbackKey: String?) {
        _state.update {
            if (playbackKey != null && it.currentPlaybackKey() == playbackKey) it.copy(playerCanSkipIntro = false) else it
        }
    }

    /**
     * 手动设跳过秒数时，除了这一集，还写一条「剧集级记忆」：
     * 同一部剧后面的集、换个源再看，都直接沿用这个位置，不用每集重设。
     */
    fun updateMovieIntroSkipSeconds(seconds: Int?) {
        val movie = _state.value.detailMovie ?: return
        var settings = _state.value.appSettings.withIntroSkipOverride(introSkipKey(movie.apiLineId, movie.id), seconds)
        if (seconds != null && movie.name.isNotBlank()) {
            settings = settings.withIntroSkipOverride(seriesSkipKey(movie.name), seconds)
        }
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    /**
     * 手动在片尾开始处点一下：记「离结尾还剩多少秒」，同剧所有集共用。
     * 下一集播到剩这么久就弹倒计时、自动进下一集。
     */
    fun updateMovieOutroSkipSeconds(seconds: Int?) {
        val movie = _state.value.detailMovie ?: return
        var settings = _state.value.appSettings.withOutroSkipOverride(introSkipKey(movie.apiLineId, movie.id), seconds)
        if (seconds != null && movie.name.isNotBlank()) {
            settings = settings.withOutroSkipOverride(seriesSkipKey(movie.name), seconds)
        }
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateSmartOutroSkip(enabled: Boolean) {
        if (_state.value.appSettings.smartOutroSkip == enabled) return
        val settings = _state.value.appSettings.copy(smartOutroSkip = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateAutoPlayNext(enabled: Boolean) {
        if (_state.value.appSettings.autoPlayNextEpisode == enabled) return
        val settings = _state.value.appSettings.copy(autoPlayNextEpisode = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateSmartIntroSkip(enabled: Boolean) {
        if (_state.value.appSettings.smartIntroSkip == enabled) return
        val settings = _state.value.appSettings.copy(smartIntroSkip = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    /**
     * 首页「AI 今日推荐」：每天让模型从豆瓣热播里挑一部，配一句话理由。
     * 没配 AI、没网、模型抽风都静默失败——首页少一行字，不影响任何功能。
     */
    fun openTasteDialog() = _state.update { it.copy(tasteDialogOpen = true, tasteAddOpen = false) }

    fun closeTasteDialog() = _state.update { it.copy(tasteDialogOpen = false, tasteAddOpen = false) }

    fun openTasteAdd() = _state.update { it.copy(tasteAddOpen = true) }

    fun closeTasteAdd() = _state.update { it.copy(tasteAddOpen = false) }

    fun addAiTaste(text: String) {
        val list = com.tvbox.app.data.AiTasteStore.add(text)
        com.tvbox.app.data.AiDailyPickStore.clear()
        _state.update { it.copy(aiTastes = list, tasteAddOpen = false, dailyPick = emptyList()) }
        // 口味变了，今天这条推荐不再算数，下次进首页重算
        dailyPickDay = ""
    }

    fun removeAiTaste(index: Int) {
        val list = com.tvbox.app.data.AiTasteStore.remove(index)
        com.tvbox.app.data.AiDailyPickStore.clear()
        _state.update { it.copy(aiTastes = list, dailyPick = emptyList()) }
        dailyPickDay = ""
    }

    fun clearAiTaste() {
        val list = com.tvbox.app.data.AiTasteStore.clear()
        _state.update { it.copy(aiTastes = list) }
        dailyPickDay = ""
    }

    fun loadDailyPick(force: Boolean = false) {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            .format(java.util.Date())
        if (!force && _state.value.dailyPick.isNotEmpty() && dailyPickDay == today) return
        if (_state.value.dailyPickLoading) return
        // 今天算过就先用落盘结果秒铺，首页不用等网络
        if (!force && _state.value.dailyPick.isEmpty()) {
            val cached = com.tvbox.app.data.AiDailyPickStore.load(today)
            if (cached.isNotEmpty()) {
                dailyPickDay = today
                _state.update { it.copy(dailyPick = cached) }
                return
            }
        }
        val config = _state.value.appSettings.userAiRequestConfigOrNull()
        dailyPickJob?.cancel()
        dailyPickJob = viewModelScope.launch {
            _state.update { it.copy(dailyPickLoading = true) }
            try {
                // 首页通常已经预取过豆瓣热播，能复用就不再单独请求一次，省掉一整次网络往返
                val localHot = _state.value.doubanHotMovies.map { it.title }
                val hotMovies = if (localHot.isEmpty()) {
                    runCatching {
                        doubanHotRepository.getRecentHot(page = 1, forceRefresh = false, category = DoubanHotCategory.Tv)
                    }.getOrNull()
                } else {
                    null
                }
                val hotCandidates: List<String> = (
                    if (localHot.isNotEmpty()) localHot
                    else hotMovies?.items.orEmpty().map { it.title }
                    )
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(24)
                    // 豆瓣有时会挂：退到首页已经拉到的片名，保证还有东西可推
                    .ifEmpty { _state.value.movies.map { it.name }.filter { it.isNotBlank() }.distinct().take(24) }
                // 用户写了口味，就用口味里的关键词去源里真搜一批，补进候选池：
                // 不然「女儿爱看日本动漫」这种口味，在豆瓣电视剧热播里根本找不到落点。
                val tasteExtra = runCatching {
                    val keywords = _state.value.aiTastes
                        .flatMap { tasteSearchKeywords(it) }
                        .distinct()
                        .take(3)
                    if (keywords.isEmpty()) return@runCatching emptyList()
                    val lineId = _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
                    keywords.mapNotNull { keyword ->
                        kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                            repository.searchProgressively(lineId, 1, keyword)
                                .first().movies.take(8).map { it.name }
                        }
                    }.flatten()
                }.getOrDefault(emptyList())
                val candidates: List<String> = (hotCandidates + tasteExtra)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(28)
                if (candidates.isEmpty()) {
                    _state.update { it.copy(dailyPickLoading = false) }
                    return@launch
                }
                val recent = _state.value.historyItems.take(5).map { it.movieName }.distinct()
                val weekday = java.text.SimpleDateFormat("EEEE", java.util.Locale.CHINA)
                    .format(java.util.Date())
                val picks = if (config != null) {
                    com.tvbox.app.data.AiDailyPickRepository.fetch(
                        config, candidates, recent, weekday, _state.value.aiTastes,
                        memory = com.tvbox.app.data.AiSearchMemory.summary(),
                        strictTaste = _state.value.appSettings.aiTasteStrict,
                    )
                } else {
                    emptyList()
                }
                // AI 没配 / 请求超时 / 返回格式不对：给一份本地兜底，别让首页永远空着
                val finalPicks = picks.ifEmpty { localDailyPicks(candidates, recent) }
                dailyPickDay = today
                com.tvbox.app.data.AiDailyPickStore.save(today, finalPicks)
                com.tvbox.app.data.DiagLog.add(
                    "dailyPick ai=${picks.size} final=${finalPicks.size} cand=${candidates.size}",
                )
                _state.update { it.copy(dailyPick = finalPicks, dailyPickCursor = 0) }
            } finally {
                _state.update { it.copy(dailyPickLoading = false) }
            }
        }
    }

    /** AI 不可用时的兜底推荐：候选里挑几部给固定理由，至少首页不是空的。 */
    private fun localDailyPicks(
        candidates: List<String>,
        recent: List<String>,
    ): List<com.tvbox.app.data.AiDailyPick> {
        val reasons = listOf(
            "今天热播里排最前的，先看这部",
            "口碑不错，没看过可以试试",
            "留着当备选，今晚随便挑一部",
            "节奏挺快，适合今晚放松",
            "这部评价稳，看的人都说好",
            "剧情紧凑，适合一口气看两集",
            "评分不低，值得排进今晚的片单",
            "适合边吃饭边看，不用太烧脑",
            "看完能聊两句，话题度挺高",
            "冷门但好看，捡个漏",
        )
        return candidates
            .filterNot { name -> recent.any { it == name } }
            .take(10)
            .mapIndexed { index, name ->
                com.tvbox.app.data.AiDailyPick(
                    name = name,
                    reason = reasons.getOrElse(index) { "今天就看这部" },
                    keyword = name,
                )
            }
    }

    /** 首页推荐区按 OK：直接按推荐片名去源里找，找到就进详情。 */
    fun openDailyPick() {
        openDailyPickAt(_state.value.dailyPickCursor)
    }

    fun openDailyPickAt(index: Int) {
        val list = _state.value.dailyPick
        val pick = list.getOrNull(index) ?: run {
            loadDailyPick(force = true)
            return
        }
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _state.update { it.copy(aiError = null, aiResolvingKeyword = pick.name) }
            val item = AiRecommendationItem(
                name = pick.name,
                year = "",
                area = "",
                genre = "",
                reason = pick.reason,
                score = "",
                searchKeyword = pick.keyword,
            )
            runCatching { findPlayableMovie(item) }
                .onSuccess { movie ->
                    _state.update { it.copy(aiResolvingKeyword = null) }
                    if (movie != null) openDetail(movie.id, movie.apiLineId)
                    else _state.update { it.copy(aiError = "「${pick.name}」当前源里没资源") }
                }
                .onFailure { error ->
                    _state.update { it.copy(aiResolvingKeyword = null, aiError = error.userMessage()) }
                }
        }
    }

    fun runDanmakuSelfTest() {
        viewModelScope.launch {
            _state.update { it.copy(danmakuSelfTest = "正在自检…") }
            val detail = runCatching { com.tvbox.app.data.DanmakuRepository.selfTest() }
                .getOrElse { "自检崩了：${it.javaClass.simpleName} ${it.message}" }
            _state.update { it.copy(danmakuSelfTest = detail) }
        }
    }

    fun clearDanmakuSelfTest() {
        _state.update { it.copy(danmakuSelfTest = null) }
    }

    /**
     * 播放页控制条上的弹幕开关：只改「这部剧」，不动全局默认。
     * 同一部剧的所有集、换源再看，都沿用这一次的选择。
     */
    fun toggleDanmakuForMovie(name: String) {
        val st = _state.value
        if (name.isBlank()) {
            updateDanmaku(!st.appSettings.danmakuEnabled)
            return
        }
        val next = !st.appSettings.danmakuEnabledFor(name)
        val settings = st.appSettings.withDanmakuOverride(name, next)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateDanmaku(enabled: Boolean) {
        if (_state.value.appSettings.danmakuEnabled == enabled) return
        val settings = _state.value.appSettings.copy(danmakuEnabled = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateAiWebSearch(enabled: Boolean) {
        if (_state.value.appSettings.aiWebSearch == enabled) return
        val settings = _state.value.appSettings.copy(aiWebSearch = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateAiTasteStrict(strict: Boolean) {
        if (_state.value.appSettings.aiTasteStrict == strict) return
        val settings = _state.value.appSettings.copy(aiTasteStrict = strict)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
        // 严格模式变了，今天的推荐作废，下次进首页按新规则重算
        com.tvbox.app.data.AiDailyPickStore.clear()
        dailyPickDay = ""
    }

    fun clearAiSearchMemory() {
        com.tvbox.app.data.AiSearchMemory.clear()
        com.tvbox.app.data.AiDailyPickStore.clear()
        dailyPickDay = ""
        _state.update { it.copy(aiSearchMemoryCount = 0) }
    }

    fun updateAdFilter(enabled: Boolean) {
        if (_state.value.appSettings.adFilterEnabled == enabled) return
        val settings = _state.value.appSettings.copy(adFilterEnabled = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    /** 顶部遮蔽：只改显示，不动播放，切换即时生效 */
    fun updateTopAdMask(enabled: Boolean) {
        if (_state.value.appSettings.topAdMaskEnabled == enabled) return
        val settings = _state.value.appSettings.copy(topAdMaskEnabled = enabled)
        _state.update { it.copy(appSettings = settings) }
        saveSettings(settings)
    }

    fun updateTheme(theme: TvTheme) {
        if (_state.value.appSettings.theme == theme) return
        val settings = _state.value.appSettings.copy(theme = theme)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun updateFontScale(fontScale: TvFontScale) {
        if (_state.value.appSettings.fontScale == fontScale) return
        val settings = _state.value.appSettings.copy(fontScale = fontScale)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
    }

    fun switchPlayerSource(index: Int, positionMs: Long, playWhenReady: Boolean): Boolean {
        val current = _state.value
        val movie = current.detailMovie ?: return false
        val target = com.tvbox.app.domain.resolvePlaybackSourceSwitch(
            movie, current.playerSourceIndex, current.playerEpisodeIndex, index, positionMs, playWhenReady,
        ) ?: return false
        if (index != current.playerSourceIndex) stopHistoryRecovery()
        _state.update {
            it.copy(
                playerSourceIndex = target.sourceIndex,
                selectedSourceIndex = target.sourceIndex,
                playerEpisodeIndex = target.episodeIndex,
                selectedEpisodeIndex = target.episodeIndex,
                playerStartPositionMs = target.positionMs,
                playerCanSkipIntro = false,
                playerPlayWhenReady = target.playWhenReady,
            )
        }
        return true
    }

    fun updatePlaybackSpeed(speed: Float) {
        if (speed <= 0f || _state.value.playerSpeed == speed) return
        _state.update { it.copy(playerSpeed = speed) }
    }

    fun updatePlayerPlayIntent(playWhenReady: Boolean) {
        _state.update { it.copy(playerPlayWhenReady = playWhenReady) }
    }

    fun savePlaybackProgress(positionMs: Long, durationMs: Long, snapshot: TvBoxUiState = _state.value) {
        val current = snapshot
        val movie = current.detailMovie ?: return
        val source = movie.playSources.getOrNull(current.playerSourceIndex) ?: return
        val episode = source.episodes.getOrNull(current.playerEpisodeIndex) ?: return
        if (episode.url.isBlank()) return

        val history = current.historyResume?.item
        val item = WatchHistoryItem(
            movieId = history?.movieId ?: movie.id,
            apiLineId = history?.apiLineId ?: movie.apiLineId,
            apiLineName = history?.apiLineName ?: movie.apiLineName,
            movieName = movie.name,
            posterUrl = movie.posterUrl,
            typeName = movie.typeName,
            remarks = movie.remarks,
            sourceIndex = current.playerSourceIndex,
            sourceName = source.sourceName,
            episodeIndex = current.playerEpisodeIndex,
            episodeTitle = episode.title,
            episodeUrl = episode.url,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAtEpochMs = System.currentTimeMillis(),
            playedApiLineId = source.lineId.ifBlank { movie.apiLineId },
            playedMovieId = source.movieId ?: movie.id,
            movieYear = movie.year.ifBlank { history?.movieYear.orEmpty() },
        )
        // 观看时间线上报：同一部剧同一集只报一次 play_start，换集报 episode_change
        runCatching {
            val key = "${item.apiLineId}:${item.movieId}:${item.episodeIndex}"
            val prev = tvlogLastItem
            if (key != tvlogLastKey) {
                val episodeChanged = prev != null && prev.movieId == item.movieId && prev.episodeIndex != item.episodeIndex
                tvlogLastKey = key
                tvlogExitReported = false
                com.tvbox.app.data.PlaybackEventReporter.reportPlayStart(item, episodeChanged)
            }
            tvlogLastItem = item
        }
        // 行为信号：这一集看了一半以上，就说明这类片子不是误点，给它加一分（每集只加一次）
        runCatching {
            val typeName = movie.typeName.trim()
            if (typeName.isNotEmpty() && durationMs > 0L &&
                positionMs.toDouble() / durationMs >= 0.5 &&
                tastePositiveKeys.add("${movie.name}#${current.playerEpisodeIndex}")
            ) {
                com.tvbox.app.data.TasteSignalStore.bump(typeName, 1.0)
                markProfileDirty()
            }
        }
        // 画像云备份：看了超过 1 分钟就算真在看，标记画像变动（内部限流，攒 5 分钟后上传）
        runCatching { if (positionMs > 60_000L) markProfileDirtyFromPlayback() }
        viewModelScope.launch {
            historyWriteMutex.withLock {
                runCatching { historyRepository.saveProgress(item) }
                    .onSuccess { history ->
                        _state.update { it.copy(historyItems = history) }
                    }
            }
        }
    }

    /** 退出播放时上报 play_exit（带最后进度）；退出前先从播放器同步一次真实集数和进度。 */
    fun reportPlayExitIfAny() {
        runCatching { tvlogLiveExporter?.invoke() }
        if (tvlogExitReported) return
        val item = tvlogLastItem ?: return
        if (tvlogLastKey == null) return
        tvlogExitReported = true
        tvlogLastKey = null
        runCatching { com.tvbox.app.data.PlaybackEventReporter.reportPlayExit(item) }
    }

    /** 历史页长按 OK：删掉这一条记录。 */
    fun removeHistoryEntry(apiLineId: String, movieId: Int) {
        viewModelScope.launch {
            historyWriteMutex.withLock {
                runCatching { historyRepository.removeEntry(apiLineId, movieId) }
                    .onSuccess { list -> _state.update { it.copy(historyItems = list) } }
            }
        }
    }

    fun openHistoryClearConfirm() {
        if (_state.value.historyItems.isEmpty()) return
        _state.update { it.copy(historyClearConfirm = true, historyClearCursor = 0) }
    }

    fun dismissHistoryClearConfirm() {
        _state.update { it.copy(historyClearConfirm = false) }
    }

    fun moveHistoryClearCursor(dx: Int) {
        _state.update { it.copy(historyClearCursor = if (dx < 0) 0 else 1) }
    }

    fun runHistoryClearCursor() {
        val s = _state.value
        if (s.historyClearCursor == 0) {
            _state.update { it.copy(historyClearConfirm = false) }
            clearHistory()
        } else {
            _state.update { it.copy(historyClearConfirm = false) }
        }
    }

    fun isHistoryClearConfirming(): Boolean =
        _state.value.screen == TvScreen.History && _state.value.historyClearConfirm

    fun retryCurrent() {
        when (_state.value.screen) {
            TvScreen.Home -> refreshHome(forceRefresh = true)
            TvScreen.History -> loadHistory()
            TvScreen.Search -> retrySearch()
            TvScreen.Detail -> if (_state.value.detailError != null) retryDetailRequest?.invoke()
            TvScreen.Player -> Unit
            TvScreen.Settings -> checkForAppUpdate(showError = true)
            TvScreen.AiRecommend -> submitAiRecommendation()
            TvScreen.NetPicks -> loadNetPicks(reset = true)
            TvScreen.DirectPlay -> openDirectPlay()
            TvScreen.ApiManage -> openApiManage()
            TvScreen.DirectChannels -> loadDirectPlaylist(
                _state.value.directUrls.firstOrNull { it.isPlaylist }?.url.orEmpty(),
                _state.value.directChannelTitle,
            )
            TvScreen.Backdrops -> refreshBackdrops()
        }
    }

    fun goBack(): Boolean {
        val current = _state.value
        val handled = when (current.screen) {
            TvScreen.Player -> {
                reportPlayExitIfAny()
                stopHistoryRecovery()
                _state.update {
                    it.copy(
                        screen = it.playerReturnScreen,
                        playerReturnScreen = TvScreen.Detail,
                        selectedSourceIndex = it.playerSourceIndex,
                        selectedEpisodeIndex = it.playerEpisodeIndex,
                    )
                }
                true
            }
            TvScreen.Detail -> {
                historyResumeJob?.cancel()
                detailJob?.cancel()
                retryDetailRequest = null
                _state.update {
                    val back = it.detailReturnScreen
                    if (back == TvScreen.Search) {
                        // 按返回回到搜索页：输入框清空，光标回输入框，方便直接重新输
                        it.copy(
                            screen = back,
                            searchQuery = "",
                            searchShowResults = false,
                            searchZone = 1,
                            searchKeyRow = -1,
                            searchKeyCol = 0,
                        )
                    } else {
                        it.copy(screen = back)
                    }
                }
                true
            }
            TvScreen.Settings -> {
                _state.update { it.copy(screen = current.settingsReturnScreen, settingsReturnScreen = TvScreen.Home) }
                true
            }
            TvScreen.DirectChannels -> {
                _state.update { it.copy(screen = TvScreen.DirectPlay, directLoading = false) }
                true
            }
            TvScreen.DirectPlay -> {
                _state.update { it.copy(screen = TvScreen.Settings, directError = null) }
                true
            }
            TvScreen.ApiManage -> {
                _state.update { it.copy(screen = TvScreen.Settings) }
                true
            }
            // 剧照库是从设置里点进来的，返回要回设置，不能直接甩回首页
            TvScreen.Backdrops -> {
                _state.update { it.copy(screen = TvScreen.Settings) }
                true
            }
            TvScreen.Search, TvScreen.History, TvScreen.AiRecommend, TvScreen.NetPicks -> {
                netPicksJob?.cancel()
                _state.update {
                    it.copy(
                        screen = TvScreen.Home,
                        searchQuery = if (it.screen == TvScreen.Search) "" else it.searchQuery,
                    )
                }
                true
            }
            TvScreen.Home -> false
        }
        if (handled && _state.value.screen == TvScreen.Home && applyPendingVideoSources()) refreshHome()
        return handled
    }

    private fun loadHomePage(reset: Boolean, forceRefresh: Boolean = false) {
        homeJob?.cancel()
        val current = _state.value
        val nextPage = if (reset) 1 else current.page + 1
        // 冷启动首屏：屏幕先铺上一次成功抓到的首页快照，网络刷新在后台跑，
        // 用户不再盯着「正在加载推荐」等十几秒。
        val canSeed = reset && !current.isShowingDoubanHot &&
            current.selectedCategoryId == null && current.selectedParentCategoryId == null &&
            current.movies.isEmpty()
        // 启动阶段 refreshHome 可能被调用好几次（设置加载、源同步、界面兜底各一次）。
        // 以前每次 reset 都清空列表，第一次铺上的缓存马上又被清掉，于是屏幕闪回「正在加载推荐」。
        // 现在：已经有内容就一直留着，新数据回来再整体替换；只有真的空着才显示加载态。
        val alreadyHasContent = current.movies.isNotEmpty() || current.doubanHotMovies.isNotEmpty()
        val seed = if (canSeed && !homeSeedUsed) {
            homeSeedUsed = true
            com.tvbox.app.data.HomeSnapshotStore.load()
        } else {
            emptyList()
        }
        val showingCached = alreadyHasContent || seed.isNotEmpty()
        homeJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    homeLoading = reset && !showingCached,
                    loadingMore = !reset,
                    homeError = null,
                    homeLoadMoreFailed = false,
                    page = if (reset) 1 else it.page,
                    pageCount = if (reset) 1 else it.pageCount,
                    total = if (reset) 0 else it.total,
                    homeNotice = if (reset) null else it.homeNotice,
                    movies = if (reset) {
                        when {
                            seed.isNotEmpty() -> seed
                            alreadyHasContent -> it.movies
                            else -> emptyList()
                        }
                    } else {
                        it.movies
                    },
                    doubanHotMovies = if (reset && current.isShowingDoubanHot) emptyList() else it.doubanHotMovies,
                )
            }
            // 已经有画面了就先让首帧渲染完，800ms 后再去联网，别跟界面抢资源。
            if (showingCached && !forceRefresh) kotlinx.coroutines.delay(800)
            if (current.isShowingDoubanHot) {
                loadDoubanHotPage(current, nextPage, reset, forceRefresh)
            } else {
                loadCatalogHomePage(current, nextPage, reset)
            }
        }
    }

    fun syncPlayerEpisode(episodeIndex: Int) {
        val current = _state.value
        if (episodeIndex != current.playerEpisodeIndex &&
            current.detailMovie?.playSources?.getOrNull(current.playerSourceIndex)?.episodes?.getOrNull(episodeIndex) != null
        ) stopHistoryRecovery()
        _state.update { state ->
            val episodes = state.detailMovie
                ?.playSources
                ?.getOrNull(state.playerSourceIndex)
                ?.episodes
                .orEmpty()
            if (episodeIndex !in episodes.indices) {
                state
            } else {
                state.copy(
                    selectedSourceIndex = state.playerSourceIndex,
                    selectedEpisodeIndex = episodeIndex,
                    playerEpisodeIndex = episodeIndex,
                    playerStartPositionMs = 0L,
                )
            }
        }
    }

    private suspend fun loadDoubanHotPage(
        current: TvBoxUiState,
        nextPage: Int,
        reset: Boolean,
        forceRefresh: Boolean,
    ): Unit = coroutineScope {
        val categoryRequest = if (reset) {
            async { repository.getHomeCategoriesOrNull(current.selectedApiLineId) }
        } else {
            null
        }
        val result = try {
            doubanHotRepository.getRecentHot(page = nextPage, forceRefresh = forceRefresh)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        val doubanUnavailable = result?.items.isNullOrEmpty()
        val categories = if (doubanUnavailable) {
            categoryRequest?.cancel()
            null
        } else {
            categoryRequest?.await()
        }
        currentCoroutineContext().ensureActive()
        if (reset && (doubanUnavailable || categories.isNullOrEmpty())) {
            loadCatalogHomePage(
                current = current,
                nextPage = 1,
                reset = true,
                fromDouban = true,
                doubanUnavailable = doubanUnavailable,
            )
        } else if (result == null) {
            _state.update {
                it.copy(loadingMore = false, homeLoadMoreFailed = true)
            }
        } else {
            _state.update {
                it.copy(
                    categories = categories ?: it.categories,
                    doubanHotMovies = if (reset) {
                        result.items
                    } else {
                        (it.doubanHotMovies + result.items)
                            .distinctBy { item -> item.doubanId.ifBlank { item.title } }
                    },
                    page = result.page,
                    pageCount = result.pageCount,
                    total = result.total,
                    homeLoading = false,
                    loadingMore = false,
                    homeNotice = null,
                )
            }
        }
    }

    private suspend fun loadCatalogHomePage(
        current: TvBoxUiState,
        nextPage: Int,
        reset: Boolean,
        fromDouban: Boolean = false,
        doubanUnavailable: Boolean = false,
    ) {
        val result = try {
            val selectedTypeId = current.selectedCategoryId
            val parentTypeIds = current.childCategoryIdsForSelectedParent()
            when {
                selectedTypeId != null -> repository.getMovies(
                    apiLineId = current.selectedApiLineId,
                    page = nextPage,
                    typeId = selectedTypeId,
                )
                parentTypeIds.isNotEmpty() -> repository.getMoviesByTypeIds(
                    apiLineId = current.selectedApiLineId,
                    page = nextPage,
                    typeIds = parentTypeIds,
                )
                current.selectedParentCategoryId != null -> repository.getMovies(
                    apiLineId = current.selectedApiLineId,
                    page = nextPage,
                    typeId = current.selectedParentCategoryId,
                )
                reset -> repository.loadAvailableHomeCatalog(current.selectedApiLineId)
                else -> repository.getHomeCatalogMovies(current.selectedApiLineId, nextPage)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            _state.update {
                if (reset) it.copy(homeLoading = false, homeError = error.userMessage())
                else it.copy(loadingMore = false, homeLoadMoreFailed = true)
            }
            return
        }
        currentCoroutineContext().ensureActive()
        if (result == null) {
            val diag = com.tvbox.app.data.lastHomeDiagnostics
            _state.update {
                it.copy(
                    homeLoading = false,
                    loadingMore = false,
                    doubanHotFallbackActive = fromDouban || it.doubanHotFallbackActive,
                    homeError = "所有源都没拿到内容",
                    homeDiag = (com.tvbox.app.data.DiagLog.dump().takeLast(300).replace("\n", " | "))
                        .ifBlank { diag.ifBlank { "没有可用源" } },
                )
            }
            return
        }

        val lineChanged = result.apiLine.id != current.selectedApiLineId
        val categories = result.categories.ifEmpty {
            val existing = if (lineChanged) emptyList() else current.categories
            if (reset && existing.isEmpty()) {
                repository.getHomeCategoriesOrNull(result.apiLine.id).orEmpty()
            } else {
                existing
            }
        }
        currentCoroutineContext().ensureActive()
        if (result.movies.isNotEmpty()) {
            runCatching { com.tvbox.app.data.HomeSnapshotStore.save(result.apiLine.id, result.movies) }
        }
        val notice = when {
            doubanUnavailable -> "豆瓣热播暂时不可用，已显示${result.apiLine.name}最近更新"
            lineChanged -> "已切换到${result.apiLine.name}"
            else -> null
        }
        _state.update {
            it.copy(
                selectedApiLineId = result.apiLine.id,
                categories = categories,
                movies = if (reset) {
                    result.movies
                } else {
                    (it.movies + result.movies).distinctBy { movie -> "${movie.apiLineId}-${movie.id}" }
                },
                page = result.page,
                pageCount = result.pageCount,
                total = result.total,
                homeLoading = false,
                loadingMore = false,
                doubanHotFallbackActive = fromDouban || it.doubanHotFallbackActive,
                homeNotice = if (reset) notice else it.homeNotice,
                homeError = if (result.movies.isEmpty() && reset) "当前没有影片" else null,
                homeDiag = if (result.movies.isEmpty()) com.tvbox.app.data.lastHomeDiagnostics else "",
            )
        }
    }

    private suspend fun findPlayableMovie(item: AiRecommendationItem): Movie? {
        val keyword = item.searchKeyword.ifBlank { item.name }.trim()
        if (keyword.isBlank()) return null
        val movies = repository.getMovies(
            apiLineId = _state.value.let { it.preferredHomeApiLine?.id ?: it.selectedApiLineId },
            page = 1,
            keyword = keyword,
        ).movies
        if (movies.isEmpty()) return null

        val normalizedKeyword = keyword.normalizeAiMatchText()
        val normalizedName = item.name.normalizeAiMatchText()
        return movies.firstOrNull { movie ->
            val candidate = movie.name.normalizeAiMatchText()
            candidate == normalizedKeyword || candidate == normalizedName
        } ?: movies.firstOrNull { movie ->
            val candidate = movie.name.normalizeAiMatchText()
            candidate.isNotBlank() &&
                (candidate.contains(normalizedKeyword) || normalizedKeyword.contains(candidate))
        } ?: movies.first()
    }

    private suspend fun findPlayableDoubanMovie(title: String, apiLineId: String): Movie? {
        val keyword = title.trim()
        if (keyword.isBlank()) return null
        val movies = repository.getMovies(
            apiLineId = apiLineId,
            page = 1,
            keyword = keyword,
        ).movies
        val matchedIndex = findBestTitleMatchIndex(keyword, movies.map { it.name }) ?: return null
        return movies.getOrNull(matchedIndex)
    }

    private fun buildAiRecommendationRequest(
        query: String,
        excludedNames: List<String>,
        tastes: List<String>,
        learnedTypes: List<String> = emptyList(),
    ): String {
        val distinctNames = excludedNames
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
        val tasteLines = tastes.map { it.trim() }.filter { it.isNotBlank() }.take(12)
        // 「学到的」偏好：手写口味之外，按实际观看行为自动累出来的类型，权重仅次于手写
        val learnedLines = learnedTypes.map { it.trim() }.filter { it.isNotBlank() }.take(6)
        if (distinctNames.isEmpty() && tasteLines.isEmpty() && learnedLines.isEmpty()) return query
        return buildString {
            append(query)
            if (tasteLines.isNotEmpty()) {
                append("\n这家人长期看片口味（优先遵守）：")
                append(tasteLines.joinToString("；"))
                append("。")
            }
            if (learnedLines.isNotEmpty()) {
                append("\n这人实际看得最多的是：")
                append(learnedLines.joinToString("、"))
                append(" 这类，可以顺着给。")
            }
            if (distinctNames.isNotEmpty()) {
                append("\n请换一批推荐，不要重复这些作品：")
                append(distinctNames.joinToString("、"))
                append("。")
            }
        }
    }

    private fun loadHistory() {
        viewModelScope.launch {
            runCatching { historyRepository.getHistory() }
                .onSuccess { history ->
                    _state.update { it.copy(historyItems = history) }
                }
        }
    }

    private fun refreshPlaybackHealth() {
        viewModelScope.launch {
            runCatching { playbackHealthRepository.getSnapshot() }
                .onSuccess { snapshot ->
                    _state.update { it.copy(playbackHealth = snapshot) }
                }
        }
    }

    // ---- Conflux 扩展源管理 ----

    fun openConfluxManager() {
        _state.update { it.copy(confluxManagerVisible = true, confluxPackages = confluxSource?.packages().orEmpty()) }
    }

    fun closeConfluxManager() {
        _state.update { it.copy(confluxManagerVisible = false, confluxMessage = null, confluxBusy = false) }
    }

    fun requestConfluxImportFile() {
        _state.update { it.copy(confluxImportRequested = true) }
    }

    fun consumeConfluxImportRequest() {
        _state.update { it.copy(confluxImportRequested = false) }
    }

    fun setConfluxSourcesEnabled(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(confluxSourcesEnabled = enabled)
        saveSettings(settings)
        repository.setConfluxSourcesEnabled(enabled)
        refreshApiLinesAfterConfluxChange()
        _state.update { it.copy(appSettings = settings) }
    }

    fun installConfluxFromText(raw: String) {
        val source = confluxSource ?: return
        viewModelScope.launch {
            _state.update { it.copy(confluxBusy = true, confluxMessage = "正在识别订阅…") }
            val parsed = withContext(Dispatchers.IO) { com.tvbox.app.data.SubscriptionParser.parse(raw) }
            when {
                parsed.confluxJson != null -> {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            source.installJson(parsed.confluxJson) { step ->
                                _state.update { it.copy(confluxMessage = step) }
                            }
                        }.getOrElse { 0 to (it.message ?: "安装失败") }
                    }
                    finishConfluxInstall(result.first, result.second)
                }
                parsed.cmsSources.isNotEmpty() -> {
                    val text = parsed.cmsSources.joinToString("\n") { (name, url) ->
                        if (name.isBlank()) url else "$name,$url"
                    }
                    val result = applyCustomVideoApisFromPhone(text)
                    _state.update {
                        it.copy(
                            confluxBusy = false,
                            confluxPackages = confluxSource?.packages().orEmpty(),
                            confluxMessage = result.error
                                ?: "这是影视仓/CMS 订阅，已作为自定义数据源加入 ${parsed.cmsSources.size} 条",
                        )
                    }
                }
                parsed.nestedUrls.isNotEmpty() -> installNestedSubscriptions(parsed.nestedUrls)
                else -> _state.update {
                    it.copy(confluxBusy = false, confluxMessage = com.tvbox.app.data.SubscriptionParser.summarize(parsed))
                }
            }
        }
    }

    private suspend fun installNestedSubscriptions(urls: List<String>) {
        val source = confluxSource ?: return
        _state.update { it.copy(confluxBusy = true, confluxMessage = "订阅里有 ${urls.size} 个子订阅，正在逐个读取…") }
        var added = 0
        var failed = ""
        withContext(Dispatchers.IO) {
            urls.take(8).forEachIndexed { index, url ->
                _state.update { it.copy(confluxMessage = "读取第 ${index + 1}/${minOf(urls.size, 8)} 个子订阅…") }
                val text = runCatching { source.fetchText(url) }.getOrNull()
                if (text == null) {
                    if (failed.isEmpty()) failed = "有子订阅打不开"
                    return@forEachIndexed
                }
                val parsed = com.tvbox.app.data.SubscriptionParser.parse(text)
                if (parsed.confluxJson != null) {
                    val result = runCatching { source.installJson(parsed.confluxJson) { } }.getOrElse { 0 to null }
                    added += result.first
                } else if (parsed.cmsSources.isNotEmpty()) {
                    val lines = parsed.cmsSources.joinToString("\n") { (name, url) ->
                        if (name.isBlank()) url else "$name,$url"
                    }
                    applyCustomVideoApisFromPhone(lines)
                    added += parsed.cmsSources.size
                }
            }
        }
        _state.update {
            it.copy(
                confluxBusy = false,
                confluxPackages = confluxSource?.packages().orEmpty(),
                confluxMessage = if (added > 0) "子订阅已导入 $added 条" else (failed.ifBlank { "子订阅里没有可用内容" }),
            )
        }
        refreshApiLinesAfterConfluxChange()
    }

    fun installConfluxFromUrl(url: String) {
        val source = confluxSource ?: return
        if (url.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(confluxBusy = true, confluxMessage = "正在读取订阅…") }
            val fetched = withContext(Dispatchers.IO) { runCatching { source.fetchText(url.trim()) } }
            val text = fetched.getOrNull()
            if (text.isNullOrBlank()) {
                _state.update {
                    it.copy(
                        confluxBusy = false,
                        confluxMessage = "订阅地址打不开：${fetched.exceptionOrNull()?.message?.take(60) ?: "网络错误"}",
                    )
                }
                return@launch
            }
            installConfluxFromText(text)
        }
    }

    fun refreshConfluxPackages() {
        val source = confluxSource ?: return
        if (_state.value.confluxBusy) return
        val before = source.packages().associate { it.id to it.version }
        viewModelScope.launch {
            _state.update { it.copy(confluxBusy = true, confluxMessage = "正在刷新扩展…") }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    source.refreshAll { step -> _state.update { it.copy(confluxMessage = step) } }
                }.getOrElse { 0 to (it.message ?: "刷新失败") }
            }
            val after = source.packages()
            val changed = after.count { pkg ->
                val old = before[pkg.id]
                old != null && old != pkg.version
            }
            val added = after.count { before[it.id] == null }
            val message = when {
                result.first == 0 -> result.second ?: "没有可更新的扩展"
                else -> buildString {
                    append("已刷新 ${result.first} 个扩展")
                    if (changed > 0) append("，版本有更新 $changed 个")
                    if (added > 0) append("，新增 $added 个")
                    result.second?.let { append("；").append(it) }
                }
            }
            _state.update { it.copy(confluxBusy = false, confluxMessage = message, confluxPackages = after) }
            refreshApiLinesAfterConfluxChange()
        }
    }

    private fun finishConfluxInstall(success: Int, error: String?) {
        val message = when {
            success > 0 && error == null -> "已安装 $success 个扩展"
            success > 0 -> "已安装 $success 个，另有失败：$error"
            else -> error ?: "没有安装任何扩展"
        }
        _state.update {
            it.copy(
                confluxBusy = false,
                confluxMessage = message,
                confluxPackages = confluxSource?.packages().orEmpty(),
            )
        }
        refreshApiLinesAfterConfluxChange()
    }

    fun setConfluxPackageEnabled(packageId: String, enabled: Boolean) {
        confluxSource?.setPackageEnabled(packageId, enabled)
        _state.update { it.copy(confluxPackages = confluxSource?.packages().orEmpty()) }
        refreshApiLinesAfterConfluxChange()
    }

    fun removeConfluxPackage(packageId: String) {
        confluxSource?.removePackage(packageId)
        _state.update { it.copy(confluxPackages = confluxSource?.packages().orEmpty()) }
        refreshApiLinesAfterConfluxChange()
    }

    private fun refreshApiLinesAfterConfluxChange() {
        val settings = _state.value.appSettings
        repository.setConfluxSourcesEnabled(settings.confluxSourcesEnabled)
        val visible = repository.apiLines
        val keep = _state.value.selectedApiLineId.takeIf { id -> visible.any { it.id == id } }
        val next = keep ?: visible.firstOrNull()?.id.orEmpty()
        val changed = next != _state.value.selectedApiLineId
        _state.update {
            it.copy(
                apiLines = visible,
                selectedApiLineId = next,
                categories = if (changed) emptyList() else it.categories,
                movies = if (changed) emptyList() else it.movies,
            )
        }
    }

    // ---- 豆瓣片库（内容目录与评分来自豆瓣，播放地址来自本地 CMS 源） ----

    fun isDoubanLibraryActive(): Boolean {
        val s = _state.value
        return s.screen == TvScreen.NetPicks && s.appSettings.doubanLibraryEnabled
    }

    fun isDoubanLibraryInteractive(): Boolean = isDoubanLibraryActive()

    fun toggleDoubanLibraryEnabled(enabled: Boolean) {
        val settings = _state.value.appSettings.copy(doubanLibraryEnabled = enabled)
        saveSettings(settings)
        _state.update { it.copy(appSettings = settings) }
        if (enabled) loadDoubanLibrary()
    }

    fun loadDoubanLibrary(force: Boolean = false) {
        val catalog = doubanCatalog ?: return
        // 源站那一行跟豆瓣榜单互不依赖：豆瓣挂了源站也该在。
        ensureDoubanSourceRows()
        // 从详情页返回时片库会重新组合一次：这里已经有海报墙了就别再跑一遍，
        // 否则会把光标和列表一起重置回第一格——用户翻到后面看简介，一返回就得重新往下翻。
        if (!force && !_state.value.doubanLoading && _state.value.doubanItems.isNotEmpty()) return
        if (_state.value.doubanLoading) return
        val cached = catalog.cached()
        if (cached != null) {
            applyDoubanDoc(cached, keepCursor = false)
            // 停在源站这一站时，进页面就把当前分类摆出来（预热过的话这里直接命中缓存）。
            if (_state.value.doubanStation == DOUBAN_STATION_SOURCE) {
                resolveDoubanSection(_state.value.doubanSectionIndex)
            }
            if (!force) return
        }
        viewModelScope.launch {
            _state.update { it.copy(doubanLoading = cached == null, doubanStatus = "正在同步豆瓣片库…") }
            val fresh = catalog.refresh()
            if (fresh != null) {
                applyDoubanDoc(fresh, keepCursor = false)
            } else if (cached == null) {
                _state.update { it.copy(doubanLoading = false, doubanStatus = "豆瓣片库暂时取不到") }
            } else {
                _state.update { it.copy(doubanStatus = "已用本地缓存 · 联网后自动更新") }
            }
        }
    }

    /** 豆瓣那部分（含每行合成的「全部」）与源站两级分类分开存，界面上的 doubanSections 按当前站拼。 */
    private var doubanDocSections: List<com.tvbox.app.data.DoubanSectionInfo> = emptyList()
    private var doubanSourceGroups: List<DoubanSourceGroup> = emptyList()
    private var doubanSourceParents: List<com.tvbox.app.data.DoubanSectionInfo> = emptyList()
    private var doubanSourceChildren: List<com.tvbox.app.data.DoubanSectionInfo> = emptyList()
    private var doubanSourceParentIndex: Int = 0
    private var doubanSourceChildIndex: Int = 0
    private var doubanDocIndex: Int = 0
    private var doubanSourceLoadedLine: String = ""
    private var doubanSourceJob: Job? = null

    /** 源站分类表：首页那条线路自己的分类，去掉 AI 漫剧 / 漫剧 / 短剧，并整理成大分类 + 细分两级。 */
    private fun ensureDoubanSourceRows() {
        val line = doubanSourceLine()
        if (line.isBlank() || doubanSourceLoadedLine == line) return
        doubanSourceLoadedLine = line
        viewModelScope.launch {
            buildDoubanSourceRows(line)
            composeDoubanSections()
            // 停着的那一格如果正好是源站，分类刚到位就补一次数据。
            val s = _state.value
            val current = s.doubanSections.getOrNull(s.doubanSectionIndex)
            if (current != null && isDoubanSourceSectionId(current.id)) {
                resolveDoubanSection(s.doubanSectionIndex)
            }
        }
    }

    /** 真正去源取分类并整理成两级结构；预热和正式进片库都走这里。 */
    private suspend fun buildDoubanSourceRows(line: String) {
        val categories = doubanSourceCategories[line]
            ?: runCatching { repository.getCategories(line) }.getOrDefault(emptyList())
                .also { doubanSourceCategories[line] = it }
        val parents = categories
            .filter { !doubanHiddenSourceCategory(it.name) }
            .filter { it.parentId == 0 }
            .ifEmpty { categories.filter { !doubanHiddenSourceCategory(it.name) } }
            .distinctBy { it.id }
        // 一个分类名下的全部子孙分类：父子分类可能有两级也可能更多。
        fun descendantsOf(id: Int): List<Int> {
            val out = mutableSetOf<Int>()
            var frontier = setOf(id)
            while (frontier.isNotEmpty()) {
                val next = categories.filter {
                    it.parentId in frontier && !doubanHiddenSourceCategory(it.name) && it.id !in out
                }
                if (next.isEmpty()) break
                out += next.map { it.id }
                frontier = next.map { it.id }.toSet()
            }
            return out.toList()
        }
        doubanSourceGroups = parents.map { parent ->
            val all = (listOf(parent.id) + descendantsOf(parent.id)).distinct()
            val children = all.drop(1).map { childId ->
                val childName = categories.firstOrNull { it.id == childId }?.name.orEmpty()
                val grand = descendantsOf(childId)
                childName to (listOf(childId) + grand).distinct()
            }
            DoubanSourceGroup(name = parent.name, allTypeIds = all, children = children)
        }
        doubanSourceParents = doubanSourceGroups.map { group ->
            com.tvbox.app.data.DoubanSectionInfo(
                id = DOUBAN_SOURCE_PARENT_PREFIX + group.allTypeIds.joinToString(","),
                title = group.name,
                itemIds = emptyList(),
            )
        }
        if (doubanSourceParentIndex > doubanSourceParents.lastIndex) doubanSourceParentIndex = 0
        rebuildDoubanSourceChildren()
    }

    /** 某个大分类下的细分行：第一个「全部」= 这个大类整组合并，后面是各细分分类。 */
    private fun rebuildDoubanSourceChildren() {
        val group = doubanSourceGroups.getOrNull(doubanSourceParentIndex)
        doubanSourceChildren = if (group == null || group.children.isEmpty()) {
            emptyList()
        } else {
            listOf(
                com.tvbox.app.data.DoubanSectionInfo(
                    id = DOUBAN_SOURCE_CHILD_PREFIX + group.allTypeIds.joinToString(","),
                    title = "全部",
                    itemIds = emptyList(),
                ),
            ) + group.children.map { (name, ids) ->
                com.tvbox.app.data.DoubanSectionInfo(
                    id = DOUBAN_SOURCE_CHILD_PREFIX + ids.joinToString(","),
                    title = name,
                    itemIds = emptyList(),
                )
            }
        }
        if (doubanSourceChildIndex > doubanSourceChildren.lastIndex) doubanSourceChildIndex = 0
    }

    private fun isDoubanSourceSectionId(id: String): Boolean =
        id.startsWith(DOUBAN_SOURCE_PARENT_PREFIX) || id.startsWith(DOUBAN_SOURCE_CHILD_PREFIX)

    /**
     * 按当前站拼筛选栏：源站 = 大分类行 + 细分行；豆瓣站 = 豆瓣那几行。
     * 同一时间只摆一套，所以一屏不会堆成两三层。
     */
    private fun composeDoubanSections(selectIndex: Int? = null) {
        val station = _state.value.doubanStation
        val sections = if (station == DOUBAN_STATION_DOUBAN) {
            doubanDocSections
        } else {
            doubanSourceParents + doubanSourceChildren
        }
        val index = selectIndex ?: if (station == DOUBAN_STATION_DOUBAN) {
            doubanDocIndex
        } else if (doubanSourceChildren.isEmpty()) {
            doubanSourceParentIndex
        } else {
            doubanSourceParents.size + doubanSourceChildIndex
        }
        val safe = index.coerceIn(0, sections.lastIndex.coerceAtLeast(0))
        _state.update {
            it.copy(
                doubanSections = sections,
                doubanStation = station,
                doubanSectionIndex = safe,
            )
        }
    }

    private fun applyDoubanDoc(doc: com.tvbox.app.data.DoubanCatalogDoc, keepCursor: Boolean) {
        if (doc.sections.isEmpty()) return
        // 每行合成一个「全部」榜单，片库里一个分类就不止 20 部了。
        doubanDocSections = buildDoubanDisplaySections(doc.sections)
        if (!keepCursor) doubanDocIndex = 0
        if (doubanDocIndex > doubanDocSections.lastIndex) doubanDocIndex = 0
        composeDoubanSections()
        _state.update {
            it.copy(doubanLoading = false, doubanStatus = "豆瓣 · " + doc.updated.ifBlank { "每日更新" })
        }
        if (_state.value.doubanStation == DOUBAN_STATION_DOUBAN) {
            resolveDoubanSection(_state.value.doubanSectionIndex)
        }
        ensureDoubanSourceRows()
    }

    /** 顶部切站：0 → 1 → 0，切过去就把那一站记住的分类重新摆出来并加载。 */
    fun toggleDoubanStation() {
        val station = if (_state.value.doubanStation == DOUBAN_STATION_SOURCE) {
            DOUBAN_STATION_DOUBAN
        } else {
            DOUBAN_STATION_SOURCE
        }
        switchDoubanStation(station)
    }

    private fun switchDoubanStation(station: Int) {
        if (_state.value.doubanStation == station) return
        if (station == DOUBAN_STATION_SOURCE && doubanSourceParents.isEmpty()) ensureDoubanSourceRows()
        _state.update {
            it.copy(
                doubanStation = station,
                doubanHeaderSlot = if (station == DOUBAN_STATION_DOUBAN) 1 else 0,
                doubanSourceMenuOpen = false,
                doubanZone = 0,
                doubanCursor = 0,
                doubanItems = emptyList(),
                doubanStatus = null,
                doubanAppending = false,
                doubanAppendPage = 0,
                doubanAppendEnded = false,
            )
        }
        composeDoubanSections()
        resolveDoubanSection(_state.value.doubanSectionIndex)
    }

    /**
     * 片库「源站」用的线路：默认跟着首页线路走，
     * 用户在下拉菜单里临时点了别的源站，就只在这个页面用那个站，不动全局选中的线路。
     */
    private fun doubanSourceLine(): String =
        _state.value.doubanSourceLineId.ifBlank {
            _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
        }

    /** 「更换源站」按钮：展开下拉，光标停到当前用的那颗上。 */
    fun openDoubanSourceMenu() {
        val lines = _state.value.apiLines
        val current = doubanSourceLine()
        val index = lines.indexOfFirst { it.id == current }.coerceAtLeast(0)
        _state.update { it.copy(doubanSourceMenuOpen = true, doubanSourceMenuIndex = index) }
    }

    fun closeDoubanSourceMenu() {
        _state.update { it.copy(doubanSourceMenuOpen = false) }
    }

    /** 下拉里上下走：绕圈，走到头回来。 */
    fun moveDoubanSourceMenu(dy: Int) {
        val lines = _state.value.apiLines
        if (lines.isEmpty()) return
        _state.update {
            val next = (it.doubanSourceMenuIndex + dy).coerceIn(0, lines.lastIndex)
            it.copy(doubanSourceMenuIndex = next)
        }
    }

    /**
     * 选中某个源站：只换片库这一页的分类来源，重新拉这个站的分类表，
     * 摆回第一个大分类的第一页。全局「当前使用的源站」一点不动。
     */
    fun selectDoubanSourceLine(lineId: String) {
        if (_state.value.apiLines.none { it.id == lineId }) return
        if (lineId == doubanSourceLine()) {
            _state.update { it.copy(doubanSourceMenuOpen = false) }
            return
        }
        doubanSourceJob?.cancel()
        doubanSourceLoadedLine = ""
        doubanSourceGroups = emptyList()
        doubanSourceParents = emptyList()
        doubanSourceChildren = emptyList()
        doubanSourceParentIndex = 0
        doubanSourceChildIndex = 0
        _state.update {
            it.copy(
                doubanSourceLineId = lineId,
                doubanSourceMenuOpen = false,
                doubanStation = DOUBAN_STATION_SOURCE,
                doubanSectionIndex = 0,
                doubanCursor = 0,
                doubanZone = 0,
                doubanItems = emptyList(),
                doubanStatus = "正在读这个源的分类…",
                doubanAppending = false,
                doubanAppendPage = 0,
                doubanAppendEnded = false,
            )
        }
        viewModelScope.launch {
            val line = doubanSourceLine()
            if (line.isBlank()) return@launch
            doubanSourceLoadedLine = line
            buildDoubanSourceRows(line)
            composeDoubanSections()
            if (doubanSourceParents.isEmpty()) {
                _state.update {
                    it.copy(
                        doubanStatus = "这个源没给出分类，换一个源站试试",
                        doubanLoading = false,
                    )
                }
                return@launch
            }
            val name = _state.value.apiLines.firstOrNull { it.id == line }?.name.orEmpty()
            _state.update { it.copy(doubanStatus = "源站：${name.ifBlank { line }}") }
            resolveDoubanSection(0)
        }
    }

    fun setDoubanSection(index: Int) {
        val sections = _state.value.doubanSections
        if (index !in sections.indices) return
        if (_state.value.doubanStation == DOUBAN_STATION_DOUBAN) {
            doubanDocIndex = index
            _state.update { it.copy(doubanSectionIndex = index, doubanCursor = 0, doubanZone = 0) }
            resolveDoubanSection(index)
            return
        }
        if (index < doubanSourceParents.size) {
            // 换了大分类：细分行整体换一套，光标仍停在大分类上。
            doubanSourceParentIndex = index
            doubanSourceChildIndex = 0
            rebuildDoubanSourceChildren()
            _state.update { it.copy(doubanCursor = 0, doubanZone = 0) }
            composeDoubanSections(selectIndex = index)
            resolveDoubanSection(index)
        } else {
            doubanSourceChildIndex = index - doubanSourceParents.size
            _state.update { it.copy(doubanSectionIndex = index, doubanCursor = 0, doubanZone = 0) }
            resolveDoubanSection(index)
        }
    }

    fun toggleDoubanLayout() {
        _state.update { it.copy(doubanLayout = if (it.doubanLayout == 0) 1 else 0) }
    }

    private var doubanResolveJob: Job? = null

    private fun resolveDoubanSection(index: Int) {
        val section = _state.value.doubanSections.getOrNull(index) ?: return
        // 源站分类：没有豆瓣条目，直接按 typeId 去自己的源拉第一页。
        if (isDoubanSourceSectionId(section.id)) {
            val typeIds = parseDoubanSourceTypeIds(section.id)
            if (typeIds.isEmpty()) return
            loadDoubanSourcePage(typeIds = typeIds, title = section.title, page = 1, replace = true)
            return
        }
        val doc = doubanCatalog?.cached() ?: return
        val items = section.itemIds.mapNotNull { id ->
            doc.entries[id]?.let { com.tvbox.app.data.DoubanLibraryItem(entry = it) }
        }
        // 片库只负责展示豆瓣榜单，不做任何可播源校验：能不能播由用户自己的源决定，
        // 校验会在按 OK 进详情时现场做一次，避免整页逐条搜源导致翻页卡顿。
        doubanResolveJob?.cancel()
        _state.update {
            it.copy(
                doubanItems = items,
                doubanCursor = 0,
                doubanAppendPage = 0,
                doubanAppendEnded = false,
                doubanAppending = false,
                doubanStatus = "豆瓣榜单 · " + items.size + " 部",
            )
        }
    }

    private suspend fun matchDoubanEntry(entry: com.tvbox.app.data.DoubanEntry): Pair<com.tvbox.app.domain.Movie?, Int> {
        val preferred = _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
        if (preferred.isBlank()) return null to 0
        val found = mutableListOf<com.tvbox.app.domain.Movie>()
        runCatching {
            kotlinx.coroutines.withTimeoutOrNull(9_000L) {
                repository.searchProgressively(preferred, 1, entry.title).collect { update ->
                    found.clear()
                    found.addAll(update.movies)
                }
            }
        }
        val wanted = normalizeDoubanName(entry.title)
        val exact = found.filter { normalizeDoubanName(it.name) == wanted }
        val loose = found.filter {
            val n = normalizeDoubanName(it.name)
            n.contains(wanted) || wanted.contains(n)
        }
        val picked = exact.ifEmpty { loose }
        val lines = picked.map { it.apiLineId }.distinct().size
        val best = picked.firstOrNull { m -> m.playSources.any { it.episodes.isNotEmpty() } } ?: picked.firstOrNull()
        return best to lines
    }

    private fun normalizeDoubanName(name: String): String = name
        .replace(Regex("[（(【\\[].*?[）)】\\]]"), "")
        .replace(Regex("[·:：!！?？、,，.\\-—_\\s]"), "")
        .lowercase()

    fun moveDoubanCursor(dx: Int, dy: Int) {
        val s = _state.value
        if (s.doubanSections.isEmpty()) return
        // 页头那一格（负一区）：三颗按钮 —— 源站 / 豆瓣站 / 更换源站，左右移动光标。
        // 「更换源站」展开下拉后，这几颗键就交给下拉列表用。
        if (s.doubanSourceMenuOpen) {
            if (dy != 0) moveDoubanSourceMenu(dy)
            return
        }
        if (s.doubanZone < 0) {
            when {
                dx != 0 -> _state.update {
                    it.copy(doubanHeaderSlot = (it.doubanHeaderSlot + dx).coerceIn(0, 2))
                }
                dy > 0 -> _state.update { it.copy(doubanZone = 0) }
            }
            return
        }
        if (s.doubanZone == 0) {
            // 筛选栏已经拆成「电影 / 电视剧 / 综艺 / 动漫」几行：
            // 左右在行内换榜单，上下换行，最下面一行再往下才进海报墙。
            val rows = doubanFilterRowsFor(s.doubanSections)
            val rowIndex = rows.indexOfFirst { s.doubanSectionIndex in it.sectionIndices }.coerceAtLeast(0)
            val row = rows.getOrNull(rowIndex)
            val slot = row?.sectionIndices?.indexOf(s.doubanSectionIndex) ?: 0
            when {
                dy > 0 -> {
                    val nextRow = rows.getOrNull(rowIndex + 1)
                    if (nextRow == null) {
                        _state.update { it.copy(doubanZone = 1, doubanCursor = 0, doubanStatus = null) }
                    } else {
                        setDoubanSection(nextRow.sectionIndices[slot.coerceIn(0, nextRow.sectionIndices.lastIndex)])
                    }
                }
                dy < 0 -> {
                    val prevRow = rows.getOrNull(rowIndex - 1)
                    if (prevRow == null) {
                        _state.update { it.copy(doubanZone = -1) }
                    } else {
                        setDoubanSection(prevRow.sectionIndices[slot.coerceIn(0, prevRow.sectionIndices.lastIndex)])
                    }
                }
                dx != 0 -> {
                    if (row != null) {
                        val nextSlot = (slot + dx).coerceIn(0, row.sectionIndices.lastIndex)
                        setDoubanSection(row.sectionIndices[nextSlot])
                    } else {
                        setDoubanSection((s.doubanSectionIndex + dx).coerceIn(0, s.doubanSections.lastIndex))
                    }
                }
            }
            return
        }
        if (s.doubanItems.isEmpty()) return
        // 海报墙：6 列网格，按格子走，未校验的也能停上去（OK 时再现场校验）
        val last = s.doubanItems.lastIndex
        val col = s.doubanCursor % DOUBAN_COLUMNS
        val row = s.doubanCursor / DOUBAN_COLUMNS
        when {
            dx != 0 -> {
                val newCol = (col + dx).coerceIn(0, DOUBAN_COLUMNS - 1)
                val target = row * DOUBAN_COLUMNS + newCol
                if (target in 0..last) _state.update { it.copy(doubanCursor = target) }
            }
            dy < 0 -> {
                if (row == 0) {
                    _state.update { it.copy(doubanZone = 0) }
                } else {
                    val target = (row - 1) * DOUBAN_COLUMNS + col
                    if (target in 0..last) _state.update { it.copy(doubanCursor = target) }
                }
            }
            dy > 0 -> {
                val target = (row + 1) * DOUBAN_COLUMNS + col
                if (target in 0..last) {
                    _state.update { it.copy(doubanCursor = target) }
                } else if (target > last) {
                    // 已经翻到海报墙最后一排：豆瓣这几天就这么多，
                    // 顺手按当前分类去自己的源拉下一页，接着往下看。
                    appendDoubanSourcePage()
                }
            }
        }
    }

    fun runDoubanCursor(playNow: Boolean = false) {
        val s = _state.value
        // 下拉展开时按 OK：选中的那个源站成为片库的视角
        if (s.doubanSourceMenuOpen) {
            val line = s.apiLines.getOrNull(s.doubanSourceMenuIndex)
            if (line != null) selectDoubanSourceLine(line.id) else closeDoubanSourceMenu()
            return
        }
        if (s.doubanZone < 0) {
            when (s.doubanHeaderSlot) {
                0 -> switchDoubanStation(DOUBAN_STATION_SOURCE)
                1 -> switchDoubanStation(DOUBAN_STATION_DOUBAN)
                else -> openDoubanSourceMenu()
            }
            return
        }
        if (s.doubanZone == 0) {
            _state.update { it.copy(doubanZone = 1, doubanCursor = 0, doubanStatus = null) }
            return
        }
        openDoubanItem(s.doubanCursor, playNow)
    }

    /** 片库返回键：先退回筛选栏，再按一次才退出片库回桌面。 */
    fun doubanBack() {
        val s = _state.value
        when {
            s.doubanSourceMenuOpen -> closeDoubanSourceMenu()
            s.doubanZone == 1 -> _state.update { it.copy(doubanZone = 0) }
            s.doubanZone < 0 -> _state.update { it.copy(doubanZone = 0) }
            else -> goBack()
        }
    }

    /** 源分类表按线路缓存：每次续拉都重新拉一次分类太慢。 */
    private val doubanSourceCategories = mutableMapOf<String, List<Category>>()

    /** 把源里的 movie 转成片库条目：自带播放地址，点开直接进详情。 */
    private fun doubanItemFromSourceMovie(movie: com.tvbox.app.domain.Movie): com.tvbox.app.data.DoubanLibraryItem =
        com.tvbox.app.data.DoubanLibraryItem(
            entry = com.tvbox.app.data.DoubanEntry(
                id = "src:${movie.apiLineId}:${movie.id}",
                title = movie.name,
                year = movie.year.toIntOrNull() ?: 0,
                kind = "",
                genres = movie.typeName,
                area = movie.area,
                rating = 0f,
                director = movie.director,
                intro = movie.description,
                poster = movie.posterUrl,
            ),
            movie = movie,
            sourceCount = 1,
            resolved = true,
        )

    /** 源站 chip 的 id 形如 cat:12,13,14 / sub:13,14（typeId 集合）。 */
    private fun parseDoubanSourceTypeIds(sectionId: String): List<Int> =
        sectionId
            .removePrefix(DOUBAN_SOURCE_CHILD_PREFIX)
            .removePrefix(DOUBAN_SOURCE_PARENT_PREFIX)
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .distinct()

    /**
     * 源站分类第 1 页的内存缓存：App 一起来就在后台预热，等用户点进片库时直接拿这份，
     * 不用再当场等网络。key = 线路 + typeId 组。
     */
    private data class DoubanSourcePageCache(
        val items: List<com.tvbox.app.data.DoubanLibraryItem>,
        val pageCount: Int,
    )

    private val doubanSourcePageCache = mutableMapOf<String, DoubanSourcePageCache>()
    /** 每页的指纹：判断源上有没有上新，指纹一致就不重新拉。 */
    private val doubanSourceFingerprints = mutableMapOf<String, String>()
    private var doubanPrewarmCheckedAt = 0L
    private var doubanPrewarmJob: Job? = null
    private var doubanPrewarmSaveJob: Job? = null

    private fun doubanSourceCacheKey(line: String, typeIds: List<Int>, page: Int): String =
        line + "|" + typeIds.sorted().joinToString(",") + "|" + page

    /** 一页的指纹：前 6 条 id + 条数。源上一上新，前几条就会变，够用了。 */
    private fun doubanPageFingerprint(items: List<com.tvbox.app.data.DoubanLibraryItem>): String =
        items.take(6).joinToString(",") { it.entry.id } + "#" + items.size

    /**
     * 开屏预热：首页一出来就在后台把源站分类表 + 各大分类 / 细分的头几页悄悄拉好，
     * 全程不动界面状态，用户感觉不到。结果落盘，6 小时内再开 App 直接读盘。
     *
     * 顺序是「大分类第 1 页 → 所有细分第 1 页 → 再补第 2、3 页」：
     * 先保证随便切到哪个分类都有一屏墙，再往后补厚度。
     */
    fun prewarmDoubanLibrary() {
        if (doubanPrewarmJob?.isActive == true) return
        doubanPrewarmJob = viewModelScope.launch {
            kotlinx.coroutines.delay(400L)
            // 用户在片库里临时换了别的源站时，预热别再拿首页线路的分类覆盖回去。
            if (_state.value.doubanSourceLineId.isNotBlank()) return@launch
            val line = _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
            if (line.isBlank()) return@launch
            restoreDoubanSourcePrewarm(line)
            if (doubanSourceLoadedLine != line) {
                doubanSourceLoadedLine = line
                buildDoubanSourceRows(line)
            }
            if (doubanSourceGroups.isEmpty()) return@launch

            val groups = doubanSourceGroups
            // 从盘里读回来的缓存先摆好，然后做一次「源上有没有上新」的核对：
            // 一天最多核对一次，指纹一致就一页都不重拉。
            verifyDoubanSourceFreshness(line, groups)
            // 第一轮：每个大分类第 1 页，进片库切哪颗都有墙。
            for (group in groups) {
                warmSourcePage(line, group.allTypeIds, 1)
                kotlinx.coroutines.delay(250L)
            }
            saveDoubanSourcePrewarm(line)
            // 第二轮：所有细分第 1 页。
            for (group in groups) {
                for ((_, ids) in group.children) {
                    warmSourcePage(line, ids, 1)
                    kotlinx.coroutines.delay(250L)
                }
            }
            saveDoubanSourcePrewarm(line)
            // 第三轮：把第 2、3 页补齐，先大分类再细分。
            for (page in 2..DOUBAN_PREWARM_PAGES) {
                for (group in groups) {
                    warmSourcePage(line, group.allTypeIds, page)
                    kotlinx.coroutines.delay(250L)
                }
                for (group in groups) {
                    for ((_, ids) in group.children) {
                        warmSourcePage(line, ids, page)
                        kotlinx.coroutines.delay(250L)
                    }
                }
                saveDoubanSourcePrewarm(line)
            }
            saveDoubanSourcePrewarm(line)
        }
    }

    /** 预热结果读盘：线路对得上、且没超过 7 天，就直接灌进内存缓存。 */
    private fun restoreDoubanSourcePrewarm(line: String) {
        if (doubanSourcePageCache.isNotEmpty()) return
        val store = doubanSourcePrewarmStore ?: return
        val doc = store.load() ?: return
        if (doc.line != line) return
        doubanPrewarmCheckedAt = doc.checkedAt
        doc.pages.forEach { page ->
            if (page.items.isEmpty()) return@forEach
            val items = page.items.map { it.toLibraryItem() }
            val key = doubanSourceCacheKey(line, page.typeIds, page.page)
            doubanSourcePageCache[key] = DoubanSourcePageCache(items = items, pageCount = page.pageCount)
            doubanSourceFingerprints[key] = page.fingerprint.ifBlank { doubanPageFingerprint(items) }
        }
    }

    /**
     * 「有新内容才抓」的核对：只拿各大分类第 1 页跟缓存比指纹。
     * 一样 = 源上没上新，什么都不动，只记一下核对时间；
     * 变了 = 只把第 1 页换成新拉的（后面已翻过的页保留）。
     */
    private suspend fun verifyDoubanSourceFreshness(
        line: String,
        groups: List<DoubanSourceGroup>,
    ) {
        if (doubanSourcePageCache.isEmpty()) return
        if (System.currentTimeMillis() - doubanPrewarmCheckedAt < DOUBAN_FRESHNESS_CHECK_INTERVAL_MS) return
        var checked = false
        var changed = false
        for (group in groups) {
            val key = doubanSourceCacheKey(line, group.allTypeIds, 1)
            if (!doubanSourcePageCache.containsKey(key)) continue
            val result = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                    repository.getMoviesByTypeIds(apiLineId = line, page = 1, typeIds = group.allTypeIds)
                }
            }.getOrNull() ?: continue
            if (result.movies.isEmpty()) continue
            val freshItems = result.movies.map { doubanItemFromSourceMovie(it) }
            val freshFingerprint = doubanPageFingerprint(freshItems)
            val oldFingerprint = doubanSourceFingerprints[key]
                ?: doubanPageFingerprint(doubanSourcePageCache.getValue(key).items)
            if (freshFingerprint != oldFingerprint) {
                doubanSourcePageCache[key] = DoubanSourcePageCache(items = freshItems, pageCount = result.pageCount)
                doubanSourceFingerprints[key] = freshFingerprint
                changed = true
            }
            checked = true
            kotlinx.coroutines.delay(200L)
        }
        if (checked) {
            doubanPrewarmCheckedAt = System.currentTimeMillis()
            saveDoubanSourcePrewarm(line)
            if (changed) {
                _state.update { it.copy(doubanStatus = "源上有新片，已更新第一页") }
            }
        }
    }

    /** 把当前线路的内存缓存整理成落盘结构，节流写一次。 */
    private fun saveDoubanSourcePrewarm(line: String) {
        val store = doubanSourcePrewarmStore ?: return
        if (doubanPrewarmSaveJob?.isActive == true) return
        doubanPrewarmSaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            val pages = doubanSourcePageCache.mapNotNull { (key, value) ->
                val parts = key.split("|")
                if (parts.size != 3 || parts[0] != line) return@mapNotNull null
                val page = parts[2].toIntOrNull() ?: return@mapNotNull null
                val typeIds = parts[1].split(",").mapNotNull { it.trim().toIntOrNull() }
                if (typeIds.isEmpty()) return@mapNotNull null
                com.tvbox.app.data.DoubanSourcePrewarmPage(
                    typeIds = typeIds,
                    page = page,
                    pageCount = value.pageCount,
                    fingerprint = doubanSourceFingerprints[key]
                        ?: doubanPageFingerprint(value.items),
                    items = value.items.map { it.toPrewarmItem() },
                )
            }
            if (pages.isEmpty()) return@launch
            store.save(
                com.tvbox.app.data.DoubanSourcePrewarmDoc(
                    savedAt = System.currentTimeMillis(),
                    checkedAt = doubanPrewarmCheckedAt,
                    line = line,
                    pages = pages,
                ),
            )
        }
    }

    private suspend fun warmSourcePage(line: String, typeIds: List<Int>, page: Int) {
        if (typeIds.isEmpty()) return
        val key = doubanSourceCacheKey(line, typeIds, page)
        if (doubanSourcePageCache.containsKey(key)) return
        val result = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(25_000L) {
                repository.getMoviesByTypeIds(apiLineId = line, page = page, typeIds = typeIds)
            }
        }.getOrNull() ?: return
        if (result.movies.isEmpty()) return
        val items = result.movies.map { doubanItemFromSourceMovie(it) }
        doubanSourcePageCache[key] = DoubanSourcePageCache(items = items, pageCount = result.pageCount)
        doubanSourceFingerprints[key] = doubanPageFingerprint(items)
    }

    private fun com.tvbox.app.data.DoubanSourcePrewarmItem.toLibraryItem(): com.tvbox.app.data.DoubanLibraryItem {
        val movie = com.tvbox.app.domain.Movie(
            id = id,
            apiLineId = apiLineId,
            apiLineName = apiLineName,
            name = name,
            typeId = typeId,
            typeName = typeName,
            posterUrl = posterUrl,
            remarks = remarks,
            year = year,
            area = area,
            language = "",
            actor = "",
            director = "",
            duration = "",
            description = "",
            playSources = emptyList(),
        )
        return com.tvbox.app.data.DoubanLibraryItem(
            entry = com.tvbox.app.data.DoubanEntry(
                id = "src:$apiLineId:$id",
                title = name,
                year = year.toIntOrNull() ?: 0,
                kind = "",
                genres = typeName,
                area = area,
                rating = 0f,
                director = "",
                intro = "",
                poster = posterUrl,
            ),
            movie = movie,
            sourceCount = 1,
            resolved = true,
        )
    }

    private fun com.tvbox.app.data.DoubanLibraryItem.toPrewarmItem(): com.tvbox.app.data.DoubanSourcePrewarmItem {
        val m = movie
        return com.tvbox.app.data.DoubanSourcePrewarmItem(
            id = m?.id ?: 0,
            apiLineId = m?.apiLineId ?: entry.id.substringAfter("src:").substringBeforeLast(":"),
            apiLineName = m?.apiLineName ?: "",
            name = m?.name ?: entry.title,
            typeId = m?.typeId ?: 0,
            typeName = m?.typeName ?: entry.genres,
            posterUrl = m?.posterUrl ?: entry.poster,
            remarks = m?.remarks ?: "",
            year = m?.year ?: entry.year.toString(),
            area = m?.area ?: entry.area,
        )
    }

    /**
     * 源站分类的翻页：第一页替换整墙，翻到底之后按同一组 typeId 往下续。
     * 父分类 + 子分类一起拉，解决「父分类只有一两条片」的问题。
     */
    private fun loadDoubanSourcePage(typeIds: List<Int>, title: String, page: Int, replace: Boolean) {
        val line = doubanSourceLine()
        if (line.isBlank() || typeIds.isEmpty()) return
        // 预热过（开屏时拉的第 1~3 页，或上次会话从盘里读回来的）：直接把缓存摆上去，不转圈。
        val cached = doubanSourcePageCache[doubanSourceCacheKey(line, typeIds, page)]
        if (cached != null && cached.items.isNotEmpty()) {
            doubanSourceJob?.cancel()
            if (replace) {
                _state.update {
                    it.copy(
                        doubanItems = cached.items,
                        doubanCursor = 0,
                        doubanLoading = false,
                        doubanAppending = false,
                        doubanAppendPage = page,
                        doubanAppendEnded = page >= cached.pageCount,
                        doubanStatus = "源 · $title · 已拿 ${cached.items.size} 部" +
                            if (page >= cached.pageCount) " · 已到底" else "",
                    )
                }
            } else {
                val knownTitles = _state.value.doubanItems.mapTo(mutableSetOf()) { it.entry.title }
                val appended = cached.items.filter { knownTitles.add(it.entry.title) }
                _state.update {
                    it.copy(
                        doubanItems = it.doubanItems + appended,
                        doubanAppending = false,
                        doubanAppendPage = page,
                        doubanAppendEnded = page >= cached.pageCount,
                        doubanStatus = if (appended.isEmpty()) {
                            "「$title」在源里就这么多，已经到底了"
                        } else {
                            "已从源补 ${appended.size} 部 · 共 ${it.doubanItems.size + appended.size} 部"
                        },
                    )
                }
            }
            return
        }
        doubanSourceJob?.cancel()
        _state.update {
            it.copy(
                doubanAppending = true,
                doubanLoading = false,
                doubanStatus = if (replace) "正在从源加载「$title」…" else "正在往下翻「$title」…",
                doubanCursor = if (replace) 0 else it.doubanCursor,
                doubanItems = if (replace) emptyList() else it.doubanItems,
                doubanAppendPage = if (replace) 0 else it.doubanAppendPage,
                doubanAppendEnded = if (replace) false else it.doubanAppendEnded,
            )
        }
        doubanSourceJob = viewModelScope.launch {
            val result = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                    repository.getMoviesByTypeIds(apiLineId = line, page = page, typeIds = typeIds)
                }
            }.getOrNull()
            if (result == null) {
                _state.update {
                    it.copy(
                        doubanAppending = false,
                        doubanStatus = if (replace) "「$title」没拉下来，往下再按一次重试" else "翻页超时了，往下再按一次重试",
                    )
                }
                return@launch
            }
            val converted = result.movies.map { doubanItemFromSourceMovie(it) }
            if (converted.isNotEmpty()) {
                // 顺手存一份（内存 + 盘），切回这个分类、下次开 App 都立刻有。
                val cacheKey = doubanSourceCacheKey(line, typeIds, page)
                doubanSourcePageCache[cacheKey] = DoubanSourcePageCache(converted, result.pageCount)
                doubanSourceFingerprints[cacheKey] = doubanPageFingerprint(converted)
                saveDoubanSourcePrewarm(line)
            }
            if (replace) {
                _state.update {
                    it.copy(
                        doubanItems = converted,
                        doubanCursor = 0,
                        doubanAppending = false,
                        doubanAppendPage = page,
                        doubanAppendEnded = page >= result.pageCount || result.movies.isEmpty(),
                        doubanStatus = if (converted.isEmpty()) {
                            "源里这个分类是空的"
                        } else {
                            "源 · $title · 已拿 ${converted.size} 部" + if (page >= result.pageCount) " · 已到底" else ""
                        },
                    )
                }
            } else {
                val knownTitles = _state.value.doubanItems.mapTo(mutableSetOf()) { it.entry.title }
                val appended = converted.filter { knownTitles.add(it.entry.title) }
                _state.update {
                    it.copy(
                        doubanItems = it.doubanItems + appended,
                        doubanAppending = false,
                        doubanAppendPage = page,
                        doubanAppendEnded = page >= result.pageCount || result.movies.isEmpty(),
                        doubanStatus = when {
                            appended.isEmpty() && page >= result.pageCount -> "「$title」在源里就这么多，已经到底了"
                            appended.isEmpty() -> "这一页都是墙上已有的，往下再按一次继续"
                            else -> "已从源补 ${appended.size} 部 · 共 ${it.doubanItems.size + appended.size} 部"
                        },
                    )
                }
            }
        }
    }

    /**
     * 豆瓣榜单翻到底之后，按当前分类去自己的源继续翻页补片。
     * 只有清单到头了才会走到这里，补进来的条目自带播放地址（movie），点开直接进详情。
     */
    private fun appendDoubanSourcePage() {
        val s = _state.value
        if (s.doubanAppending || s.doubanAppendEnded) return
        if (s.doubanSections.isEmpty() || s.doubanZone != 1) return
        val line = s.preferredHomeApiLine?.id ?: s.selectedApiLineId
        if (line.isBlank()) return
        val section = s.doubanSections.getOrNull(s.doubanSectionIndex) ?: return
        // 源站分类：同一分类往下续页，不用再猜类型。
        if (isDoubanSourceSectionId(section.id)) {
            val typeIds = parseDoubanSourceTypeIds(section.id)
            if (typeIds.isEmpty()) return
            loadDoubanSourcePage(typeIds = typeIds, title = section.title, page = s.doubanAppendPage + 1, replace = false)
            return
        }
        val label = doubanRowLabelFor(section.id, section.title)
        val nextPage = s.doubanAppendPage + 1

        _state.update { it.copy(doubanAppending = true, doubanStatus = "正在从源补更多${label}…") }
        viewModelScope.launch {
            val categories = doubanSourceCategories[line]
                ?: runCatching { repository.getCategories(line) }.getOrDefault(emptyList())
                    .also { doubanSourceCategories[line] = it }
            val typeId = categories.firstOrNull { it.name.contains(label) }?.id
            if (typeId == null) {
                _state.update {
                    it.copy(doubanAppending = false, doubanAppendEnded = true, doubanStatus = "这个源里没有「${label}」分类，换条线路再试")
                }
                return@launch
            }
            val page = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                    repository.getMovies(apiLineId = line, page = nextPage, typeId = typeId)
                }
            }.getOrNull()
            if (page == null) {
                _state.update { it.copy(doubanAppending = false, doubanStatus = "补片超时了，往下再按一次重试") }
                return@launch
            }
            val knownTitles = _state.value.doubanItems.mapTo(mutableSetOf()) { it.entry.title }
            val appended = page.movies
                .filter { knownTitles.add(it.name) }
                .map { movie ->
                    com.tvbox.app.data.DoubanLibraryItem(
                        entry = com.tvbox.app.data.DoubanEntry(
                            id = "src:${movie.apiLineId}:${movie.id}",
                            title = movie.name,
                            year = movie.year.toIntOrNull() ?: 0,
                            kind = "",
                            genres = movie.typeName,
                            area = movie.area,
                            rating = 0f,
                            director = movie.director,
                            intro = movie.description,
                            poster = movie.posterUrl,
                        ),
                        movie = movie,
                        sourceCount = 1,
                        resolved = true,
                    )
                }
            _state.update {
                it.copy(
                    doubanItems = it.doubanItems + appended,
                    doubanAppending = false,
                    doubanAppendPage = nextPage,
                    doubanAppendEnded = appended.isEmpty() && page.page >= page.pageCount,
                    doubanStatus = if (appended.isEmpty()) {
                        "这个分类在源里就这么多，已经到底了"
                    } else {
                        "已从源补 ${appended.size} 部 · 继续往下还有"
                    },
                )
            }
        }
    }

    fun openDoubanItem(index: Int, playNow: Boolean = false) {
        val item = _state.value.doubanItems.getOrNull(index) ?: return
        _state.update { it.copy(doubanCursor = index) }
        // 从源续拉补进来的条目自带 id 和线路，不用再按片名去搜一遍。
        val sourceMovie = item.movie
        if (sourceMovie != null) {
            openDetail(sourceMovie.id, sourceMovie.apiLineId)
            return
        }
        openDoubanDetail(item)
    }

    /**
     * 豆瓣条目没有源里的 id，只有一个片名。这里先立刻切到详情页（显示加载中），
     * 同时在后台用片名在你自己的源里找第一条匹配，找到就补进详情。
     * 不再做"先把整页都校验一遍"这种多余动作。
     */
    private fun openDoubanDetail(item: com.tvbox.app.data.DoubanLibraryItem) {
        val entry = item.entry
        val previousReturn = when (_state.value.screen) {
            TvScreen.NetPicks -> TvScreen.NetPicks
            else -> TvScreen.Home
        }
        detailJob?.cancel()
        _state.update {
            it.copy(
                screen = TvScreen.Detail,
                detailReturnScreen = previousReturn,
                detailMovie = null,
                historyResume = null,
                detailLoading = true,
                detailError = null,
                detailCompletedSources = 0,
                detailTotalSources = 0,
                selectedSourceIndex = 0,
                selectedEpisodeIndex = 0,
                playerSourceIndex = 0,
                playerEpisodeIndex = 0,
                playerStartPositionMs = 0L,
                doubanStatus = null,
            )
        }
        detailJob = viewModelScope.launch {
            val line = _state.value.preferredHomeApiLine?.id ?: _state.value.selectedApiLineId
            if (line.isBlank()) {
                _state.update { it.copy(detailLoading = false, detailError = "还没有可用的源线路") }
                return@launch
            }
            val match = withTimeoutOrNull(12_000L) {
                repository.searchProgressively(line, 1, entry.title)
                    .mapNotNull { update -> pickDoubanMatch(update.movies, entry.title) }
                    .first()
            }
            if (match == null) {
                _state.update {
                    it.copy(detailLoading = false, detailError = "源里没有《${entry.title}》，换条线路试试")
                }
                return@launch
            }
            openDetail(match.id, match.apiLineId)
        }
    }

    private fun saveSettings(settings: AppSettings) {
        val previous = settingsWriteJob
        settingsWriteJob = viewModelScope.launch {
            previous?.join()
            runCatching { appSettingsRepository.saveSettings(settings) }
        }
    }

    private fun recordPlaybackIssue(state: TvBoxUiState, issueType: PlaybackIssueType) {
        val key = state.playbackHealthKeyOrNull() ?: return
        viewModelScope.launch {
            runCatching {
                playbackHealthRepository.recordIssue(
                    key = key,
                    issueType = issueType,
                    nowMs = System.currentTimeMillis(),
                )
            }.onSuccess { snapshot ->
                _state.update { it.copy(playbackHealth = snapshot) }
            }
        }
    }

    private fun resolveBestPlaybackSourceIndex(
        state: TvBoxUiState,
        movie: Movie,
        requestedSourceIndex: Int,
        episodeIndex: Int,
    ): Int {
        val safeRequestedSourceIndex = requestedSourceIndex.coerceIn(
            0,
            movie.playSources.lastIndex.coerceAtLeast(0),
        )
        if (!state.appSettings.playbackAgentAutoSwitchEnabled) {
            return safeRequestedSourceIndex
        }
        return playbackAgent.selectBestSource(
            movie = movie,
            requestedSourceIndex = safeRequestedSourceIndex,
            episodeIndex = episodeIndex,
            healthSnapshot = state.playbackHealth,
        )?.sourceIndex ?: safeRequestedSourceIndex
    }

    override fun onCleared() {
        closePhoneSearchDialog()
        activeAiConfigServer?.stop()
        activeAiConfigServer = null
        activeVideoConfigServer?.stop()
        activeVideoConfigServer = null
        super.onCleared()
    }
}

internal fun TvBoxUiState.historyPlaybackTarget(): Pair<Int, Int>? {
    val resume = historyResume ?: return null
    return detailMovie?.playSources.orEmpty().withIndex().firstNotNullOfOrNull { (index, source) ->
        val episodeIndex = source.resumeEpisodeIndex(resume.item)
        if (index != playerSourceIndex && episodeIndex != null &&
            source.episodes[episodeIndex].url !in resume.failedUrls
        ) index to episodeIndex else null
    }
}

/**
 * 落盘缓存验活通过后的「直通」路径：直接把状态切到播放页，不经过详情页、不经过任何等待页。
 * 播放页只负责把画面上来，用户感知就是点一下、画面直接开始。
 */
/**
 * 续播该选哪条线：
 * ① 分片缓存里“有存档”的那条线——只有它能让下次续播直接从本地起播；
 * ② 直连 m3u8 的线——采集站那种 /play/xxx 网页地址进播放器必报 extractor 错误；
 * ③ 兜底第一条有地址的。
 * 历史页预热和点卡续播都走这一份，保证预热的就是待会儿真正要播的那条线。
 */
internal fun Movie.resumePlaySourceIndex(item: WatchHistoryItem): Int {
    val pinned = playSources.indexOfFirst { source ->
        val index = source.resumeEpisodeIndex(item) ?: return@indexOfFirst false
        val url = source.episodes.getOrNull(index)?.url
        url != null && com.tvbox.app.data.MediaCachePins.has(url)
    }
    if (pinned >= 0) return pinned
    val direct = playSources.indexOfFirst { source ->
        val index = source.resumeEpisodeIndex(item) ?: return@indexOfFirst false
        source.episodes.getOrNull(index)?.url?.contains(".m3u8") == true
    }
    if (direct >= 0) return direct
    return playSources.indexOfFirst { source ->
        val index = source.resumeEpisodeIndex(item) ?: return@indexOfFirst false
        source.episodes.getOrNull(index)?.url?.isNotBlank() == true
    }
}

private fun TvBoxUiState.startResumeFromCache(
    item: WatchHistoryItem,
    candidate: Movie,
    returnScreen: TvScreen,
): TvBoxUiState {
    // 选哪条线：见 resumePlaySourceIndex（历史页预热用的是同一份判断）。
    val playIndex = candidate.resumePlaySourceIndex(item)
    if (playIndex < 0) return this
    runCatching {
        val url = candidate.playSources[playIndex].episodes.getOrNull(
            candidate.playSources[playIndex].resumeEpisodeIndex(item) ?: 0,
        )?.url.orEmpty()
        android.util.Log.d(
            "YonoPlay",
            "RESUME_PICK source=#$playIndex pinned=${com.tvbox.app.data.MediaCachePins.has(url)} url=${url.takeLast(46)}",
        )
    }
    val episodeIndex = candidate.playSources[playIndex].resumeEpisodeIndex(item) ?: 0
    // 返回链路要逐层退，不能跳层：播放页 → 影片详情页 → 历史页 → 首页 → 退出 App。
    // 所以播放页的返回目标是详情页，详情页的返回目标是当初进来的那一页（从历史进来就是历史页）。
    val detailBackTo = if (returnScreen == TvScreen.History) TvScreen.History else returnScreen
    // 点卡这一刻就把播放器预热到断点：解析 playlist、seek 到断点、建解码器解出首帧，
    // 这些原本发生在播放页上（表现成一屏黑），现在挪到用户还在历史页的这几百毫秒里。
    runCatching {
        val warmState = copy(
            playerSourceIndex = playIndex,
            playerEpisodeIndex = 0,
            selectedSourceIndex = playIndex,
            selectedEpisodeIndex = episodeIndex,
        )
        val episodes = candidate.playSources[playIndex].episodes
        com.tvbox.app.data.PlayerPrewarm.start(
            com.tvbox.app.TvBoxApplication.instance,
            episodes.map { it.url },
            episodes.indices.map { i ->
                // mediaId 必须和播放页里 MediaItem 的 mediaId 同源，否则 isCurrentPlayback() 认不出来：
                // 进度就存不进去，自动换线/静默恢复也会失联。
                warmState.copy(playerEpisodeIndex = i).currentPlaybackKey().orEmpty()
            },
            episodeIndex,
            item.positionMs,
            appSettings.adFilterEnabled,
        )
    }
    return copy(
        screen = TvScreen.Player,
        detailMovie = candidate,
        detailLoading = false,
        detailError = null,
        // searching=false 表示不再有「正在接上次线路」的等待态；recovery 仍开着，播中失效时静默换线。
        historyResume = HistoryResumeState(item, searching = false, autoStart = false),
        selectedSourceIndex = playIndex,
        playerSourceIndex = playIndex,
        selectedEpisodeIndex = episodeIndex,
        playerEpisodeIndex = episodeIndex,
        playerStartPositionMs = item.positionMs.coerceAtLeast(0L),
        playerCanSkipIntro = false,
        playerPlayWhenReady = true,
        playerReturnScreen = TvScreen.Detail,
        detailReturnScreen = detailBackTo,
    )
}

private fun TvBoxUiState.applyResumeCandidate(item: WatchHistoryItem, candidate: Movie): TvBoxUiState {
    val resume = historyResume ?: return this
    if (!resume.recoveryEnabled || (screen != TvScreen.Detail && screen != TvScreen.Player)) return this
    val active = detailMovie
    val knownUrls = active?.playSources.orEmpty().mapNotNull { source ->
        source.resumeEpisodeIndex(item)?.let { source.episodes[it].url }
    }.toMutableSet()
    val matches = candidate.playSources.filter { source ->
        source.resumeEpisodeIndex(item)?.let { knownUrls.add(source.episodes[it].url) } == true
    }
    if (matches.isEmpty()) return this
    if (active != null) {
        // 秒开续播时 active 是占位片子（没有可播集数）：同一条线路拿到更全的集数就原地替换，
        // 不能简单往后追加，否则线路列表里会出现两条同名线路、选集错位。
        val merged = active.playSources.map { existing ->
            val sameLine = matches.firstOrNull { it.lineId == existing.lineId && it.episodes.size > existing.episodes.size }
                ?: candidate.playSources.firstOrNull { it.lineId == existing.lineId && it.episodes.size > existing.episodes.size }
            sameLine ?: existing
        }
        val extra = matches.filter { m -> active.playSources.none { it.lineId == m.lineId } }
        // 占位片子是空的简介/演职员，这里用真详情补上，详情页才不是一片空白。
        val filled = active.copy(
            playSources = merged + extra,
            description = active.description.ifBlank { candidate.description },
            actor = active.actor.ifBlank { candidate.actor },
            director = active.director.ifBlank { candidate.director },
            area = active.area.ifBlank { candidate.area },
            language = active.language.ifBlank { candidate.language },
            year = active.year.ifBlank { candidate.year },
        )
        // 秒开续播：用户还在详情页等着，线路一找到就自动从上次进度起播。
        if (resume.autoStart && screen == TvScreen.Detail) {
            val playIndex = filled.playSources.indexOfFirst { src ->
                val index = src.resumeEpisodeIndex(item) ?: return@indexOfFirst false
                src.episodes.getOrNull(index)?.url?.isNotBlank() == true && src.episodes[index].url !in resume.failedUrls
            }
            if (playIndex >= 0) {
                val episodeIndex = filled.playSources[playIndex].resumeEpisodeIndex(item) ?: 0
                return copy(
                    detailMovie = filled,
                    detailLoading = false,
                    detailError = null,
                    historyResume = resume.copy(autoStart = false),
                    screen = TvScreen.Player,
                    selectedSourceIndex = playIndex,
                    playerSourceIndex = playIndex,
                    selectedEpisodeIndex = episodeIndex,
                    playerEpisodeIndex = episodeIndex,
                    playerStartPositionMs = item.positionMs.coerceAtLeast(0L),
                    playerCanSkipIntro = false,
                    playerPlayWhenReady = true,
                    playerReturnScreen = TvScreen.Detail,
                )
            }
        }
        return copy(detailMovie = filled)
    }

    val episodeIndex = matches.first().resumeEpisodeIndex(item) ?: return this
    return copy(
        detailMovie = candidate.copy(playSources = matches),
        detailLoading = false, detailError = null,
        selectedSourceIndex = 0, playerSourceIndex = 0,
        selectedEpisodeIndex = episodeIndex, playerEpisodeIndex = episodeIndex,
        playerStartPositionMs = item.positionMs.coerceAtLeast(0L),
        playerCanSkipIntro = false, playerPlayWhenReady = true,
        screen = TvScreen.Player,
    )
}

private fun TvBoxUiState.appendDetailSources(update: MovieDetailUpdate): TvBoxUiState {
    val active = detailMovie ?: return this
    if (active.id != update.movie.id || active.apiLineId != update.movie.apiLineId ||
        (screen != TvScreen.Player && screen != TvScreen.Detail)
    ) return this

    // Keep every existing playlist at its original index so the player never reloads it.
    val knownPlaylists = active.playSources.mapTo(mutableSetOf()) { source -> source.episodes.map { it.url } }
    val newSources = update.movie.playSources.filter { source ->
        knownPlaylists.add(source.episodes.map { it.url })
    }
    return copy(
        detailMovie = if (newSources.isEmpty()) active else active.copy(playSources = active.playSources + newSources),
        detailCompletedSources = update.completedSources,
        detailTotalSources = update.totalSources,
    )
}

private fun Throwable.userMessage(): String {
    return localizedMessage?.takeIf { it.isNotBlank() } ?: "网络请求失败，请稍后重试"
}

private fun TvBoxUiState.childCategoryIdsForSelectedParent(): List<Int> {
    val parentId = selectedParentCategoryId ?: return emptyList()
    return categories
        .filter { it.parentId == parentId }
        .map { it.id }
}

private fun TvBoxUiState.playbackHealthKeyOrNull(): String? {
    val movie = detailMovie ?: return null
    val source = movie.playSources.getOrNull(playerSourceIndex) ?: return null
    if (source.episodes.getOrNull(playerEpisodeIndex)?.url.isNullOrBlank()) return null
    return playbackHealthKey(
        movieId = movie.id,
        episodeIndex = playerEpisodeIndex,
        source = source,
    )
}

private fun String.normalizeAiMatchText(): String {
    return lowercase().filter { it.isLetterOrDigit() }
}

private fun normalizeMacCmsApiUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) &&
        !trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
    if (withoutQuery.length <= "http://".length) return null
    return "$withoutQuery/"
}

/** 一次批量导入最多保留多少条自定义接口（含之前已有的） */
private const val MAX_BATCH_API_LINES = 50

/** 一键测试单条接口的超时；主站常年慢，给 6 秒 */
private const val API_TEST_TIMEOUT_MS = 6_000L

private data class ApiBatchApplyResult(
    val error: String? = null,
    val summary: String? = null,
)

private data class ParsedApiBatch(
    val entries: List<Pair<String, String>>,
    val unclearLines: List<Int>,
)

/**
 * 逐行解析手机粘进来的接口清单。
 * 认得的写法：`名称,地址`、`名称 地址`、`地址`；`#` 或 `//` 开头的行当注释跳过。
 */
private fun parseCustomApiBatch(raw: String): ParsedApiBatch {
    val entries = mutableListOf<Pair<String, String>>()
    val unclear = mutableListOf<Int>()
    raw.lineSequence().forEachIndexed { index, rawLine ->
        val line = rawLine.trim().trimStart('\uFEFF')
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
        val marker = when {
            line.contains("https://", ignoreCase = true) -> line.indexOf("https://", ignoreCase = true)
            line.contains("http://", ignoreCase = true) -> line.indexOf("http://", ignoreCase = true)
            else -> -1
        }
        if (marker < 0) {
            unclear += index + 1
            return@forEachIndexed
        }
        val url = line.substring(marker).trim().substringBefore('\n').split(' ').firstOrNull()
            .orEmpty().trim().trimEnd(',', ';')
        if (url.length < 8) {
            unclear += index + 1
            return@forEachIndexed
        }
        val rawName = line.substring(0, marker).trim().trimEnd(',', ';', '|', '\t', ' ')
        val name = rawName.substringBefore(',').substringBefore('，').trim()
            .ifBlank { rawName.trim() }
        entries += name to url
    }
    return ParsedApiBatch(entries, unclear)
}

/** 没有写名称时，用域名第一段兜底：https://360zy.com/api.php/provide/vod/ → 360zy */
private fun fallbackApiLineName(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').substringAfterLast('@')
        .substringBefore(':').removePrefix("www.")
    val first = host.substringBefore('.')
    return if (first.isBlank()) host.ifBlank { "自定义接口" } else first
}

private fun customVideoApiLineId(baseUrl: String): String {
    return "custom_" + Integer.toUnsignedString(baseUrl.lowercase().hashCode(), 36)
}

private const val PLATFORM_LIVE_SEARCH_PAGES_PER_BATCH = 5
private const val PLATFORM_LIVE_RETRY_PER_LINE = 2
private const val PLATFORM_LIVE_SECOND_RETRY_DELAY_MS = 1_000L

private class DefaultAppUpdateRepositoryPlaceholder : AppUpdateRepository {
    override suspend fun checkForUpdate(currentVersionCode: Long): AppUpdate? = null
    override suspend fun downloadUpdate(update: AppUpdate, onProgress: (Int) -> Unit): java.io.File {
        error("AppUpdateRepository is not configured")
    }
}

private class DefaultAppSettingsRepositoryPlaceholder : AppSettingsRepository {
    override suspend fun getSettings(): AppSettings = AppSettings()
    override suspend fun saveSettings(settings: AppSettings): AppSettings = settings
}

private class DefaultPlaybackHealthRepositoryPlaceholder : PlaybackHealthRepository {
    override suspend fun getSnapshot(): PlaybackHealthSnapshot = PlaybackHealthSnapshot()
    override suspend fun recordIssue(
        key: String,
        issueType: PlaybackIssueType,
        nowMs: Long,
    ): PlaybackHealthSnapshot = PlaybackHealthSnapshot()

    override suspend fun recordSuccess(key: String, nowMs: Long): PlaybackHealthSnapshot = PlaybackHealthSnapshot()

    override suspend fun clear(): PlaybackHealthSnapshot = PlaybackHealthSnapshot()
}

/** 后台探测到的「更清晰的线路」建议。 */
data class QualityUpgrade(
    val sourceIndex: Int,
    val lineName: String,
    val height: Int,
    val currentHeight: Int,
)

/**
 * 把用户输入的关键词派生出几个「更像采集站里存的名字」的写法。
 * 采集站的片名常带副标题、季数、括号、标点，用户只记得主名时字面匹配会直接 0 条。
 */
internal fun searchQueryVariants(raw: String): List<String> {
    val base = raw.trim()
    if (base.isEmpty()) return emptyList()
    // 这个函数在搜索按钮的协程里跑，任何正则异常都会把整个 App 带走（v1.5.64 就栽在这）。
    // 所以标点只按字符判断，不写复杂的正则，外层再兜一层 runCatching。
    return runCatching {
        val variants = LinkedHashSet<String>()
        variants.add(base)
        val stripped = base
            .replace(Regex("（[^）]*）"), " ")
            .replace(Regex("【[^】]*】"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("(?i)season\\s*\\d+"), " ")
            .replace(Regex("第[一二三四五六七八九十0-9]+[季部集期]"), " ")
            .filterNot { it in SEARCH_NAME_PUNCTUATION }
            .replace(Regex("\\s+"), " ")
            .trim()
        if (stripped.isNotEmpty()) variants.add(stripped)
        val main = stripped.split(':', '：', '-', '—', '|').firstOrNull()?.trim().orEmpty()
        if (main.length >= 2) variants.add(main)
        val joined = stripped.replace(" ", "")
        if (joined.length >= 2) variants.add(joined)
        val longestWord = stripped.split(" ").maxByOrNull { it.length }?.trim().orEmpty()
        if (longestWord.length >= 2) variants.add(longestWord)
        variants.filter { it.isNotBlank() }.take(4).toList()
    }.getOrDefault(listOf(base))
}

/** 采集站片名里常见的标点。用字符集合判断，不交给正则，避免「?」这种在 alternation 里是非法量词。 */
/** 历史续播找源的总时限：超过这么久就别再转圈了，直接告诉用户。 */
internal const val RESUME_LOOKUP_TIMEOUT_MS = 10_000L

internal val SEARCH_NAME_PUNCTUATION: Set<Char> = buildSet {
    "《》“”\"'".forEach(::add)
    "。，、！？：·；…".forEach(::add)
    "_/|~.!,?".forEach(::add)
}

/** 把「我女儿喜欢看一些日本的这种动漫」这类口语，压成能直接丢给片源搜索的关键词。 */
internal fun tasteSearchKeywords(taste: String): List<String> {
    var s = taste
    TASTE_STOPWORDS.sortedByDescending { it.length }.forEach { w -> s = s.replace(w, " ") }
    return s.split(Regex("[\\s，。、,.;；:：!！?？()（）\\[\\]【】\"'“”‘’]+"))
        .map { it.trim() }
        .filter { it.length in 2..8 }
        .distinct()
        .take(2)
}

private val TASTE_STOPWORDS = listOf(
    "我们", "我家", "家里", "全家", "一家人", "女儿", "儿子", "孩子", "小孩", "宝宝",
    "爸爸", "妈妈", "老婆", "老公", "老人", "父母",
    "喜欢", "爱看", "想看", "要看", "只看", "不看", "不要", "适合", "可以", "能够",
    "一些", "一点", "这种", "这类", "那种", "那类", "之类", "方面", "类型", "题材",
    "晚上", "白天", "下班", "周末", "平时", "经常", "总是", "一起",
    "还是", "或者", "还有", "以及", "但是", "不过",
    "我们", "他们", "她们", "这个", "那个", "什么", "怎么",
    "我", "你", "他", "她", "的", "了", "着", "过", "都", "很", "最", "更",
    "和", "与", "看", "要", "不", "别", "些", "个", "点", "后", "前", "时",
)

/**
 * 联想片名值不值得当备用搜索词。
 *
 * 联想接口经常把同类型的其它热片一起返回，全塞进搜索队列会搜出一堆不相干的。
 * 判断口径：包含关系 → 收；纯字母输入按拼音首字母前缀对 → 收；
 * 其它情况要求输入里七成以上的字在这部片名里出现过。
 */
internal fun similarToQuery(candidate: String, raw: String): Boolean {
    val a = candidate.trim()
    val b = raw.trim()
    if (a.isEmpty() || b.isEmpty()) return false
    if (b.all { it.code in 65..90 || it.code in 97..122 }) {
        val initials = com.tvbox.app.domain.PinyinIndex.initialsOf(a).lowercase()
        return initials.isNotEmpty() && (initials == b.lowercase() || initials.startsWith(b.lowercase()))
    }
    if (a.contains(b) || b.contains(a)) return true
    val hits = b.count { it in a }
    return hits >= 2 && hits.toFloat() / b.length >= 0.7f
}

/**
 * 只留片名真含关键词的结果。
 *
 * 采集站有个通病：关键词搜不到时它并不返回空，而是把首页/最新列表整段吐回来，
 * 于是屏幕上出现一堆「12月19日 26-2… 足球」这种跟片名毫无关系的垃圾。
 * 这里按「片名里有没有这几个字」过一遍，一条都不沾就当这轮没搜到。
 * 关键词去掉标点后为空（比如纯符号）时不筛，原样返回。
 */
internal fun relevantSearchHits(
    movies: List<com.tvbox.app.domain.Movie>,
    keyword: String,
): List<com.tvbox.app.domain.Movie> {
    val key = keyword.lowercase().filter { it.isLetterOrDigit() }
    if (key.isEmpty()) return movies
    return movies.filter { movie ->
        val name = movie.name.lowercase().filter { it.isLetterOrDigit() }
        name.contains(key)
    }
}
