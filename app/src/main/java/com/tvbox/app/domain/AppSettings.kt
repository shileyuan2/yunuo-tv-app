package com.tvbox.app.domain

import kotlinx.serialization.Serializable

data class AppSettings(
    val homeApiLineId: String = "liangzi",
    val homeSourcePromptHandled: Boolean = false,
    /** Conflux 扩展源总开关：和内置/自定义源互不影响，可以同时开、同时关。 */
    val confluxSourcesEnabled: Boolean = true,
    /** 片库页数据来源：true = 豆瓣榜单（默认），false = 老的内置接口片库。首页不受影响。 */
    val doubanLibraryEnabled: Boolean = true,
    val customVideoApiLines: List<CustomVideoApiLine> = emptyList(),
    val theme: TvTheme = TvTheme.Default,
    val fontScale: TvFontScale = TvFontScale.Normal,
    val aiProviderId: String = AiProviders.default.id,
    val aiModelConfigs: Map<String, AiModelConfig> = emptyMap(),
    val customAiConfig: CustomAiConfig? = null,
    val checkUpdatesOnStartup: Boolean = true,
    /** 开机自动进入：靠无障碍服务在开机后一小段时间内自己把主界面拉起来，不抢系统桌面。 */
    val autoLaunchOnBoot: Boolean = true,
    val playbackAgentAutoSwitchEnabled: Boolean = false,
    val videoScaleMode: VideoScaleMode = VideoScaleMode.Fit,
    val deviceMode: DeviceMode = DeviceMode.Television,
    val defaultIntroSkipSeconds: Int = 0,
    /** 智能跳过：同剧记忆 + 按分类给默认时长（动漫 90s / 剧集 75s）。 */
    val smartIntroSkip: Boolean = true,
    /** 智能跳过片尾：按分类给默认片尾长度（剧集/动漫 90s），电影不跳。 */
    val smartOutroSkip: Boolean = true,
    /** 到片尾自动进下一集，不用等人按。 */
    val autoPlayNextEpisode: Boolean = true,
    val outroSkipOverrides: Map<String, Int> = emptyMap(),
    /** 过滤源内贴片广告：播放时改写 m3u8，剔掉注入的广告分片。 */
    val adFilterEnabled: Boolean = true,
    /** 顶部遮蔽：盖掉采集站烧进画面顶端的跑马灯广告（8% 高度）。 */
    val topAdMaskEnabled: Boolean = false,
    /** 弹幕默认开关：只在某部剧还没单独设过时生效。 */
    val danmakuEnabled: Boolean = false,
    /**
     * 按剧记忆的弹幕开关（key 用 seriesSkipKey(剧名)）。
     * 播放页控制条上那一下写的是这里，不是全局默认——换部剧互不影响。
     */
    val danmakuOverrides: Map<String, Boolean> = emptyMap(),
    /** 首页 / 播放页右下角 LED 行情：用户自选股票代码，最多 4 只。 */
    val ledStocks: List<String> = emptyList(),
    val ledStocksVisible: Boolean = true,
    /** 首页 / 播放页右下角那个 LED 时钟的开关（和股票行情分开控）。 */
    val ledClockVisible: Boolean = true,
    /** AI 请求是否允许联网搜索（仅 DeepSeek 模型支持，消耗额度更大）。 */
    val aiWebSearch: Boolean = true,
    /** 口味严格模式：true 只推符合口味的，false 只是排前面。 */
    val aiTasteStrict: Boolean = false,
    val introSkipOverrides: Map<String, Int> = emptyMap(),
    val tvSources: TvSourceSettings = TvSourceSettings(),
)

@Serializable
data class TvSourceSettings(
    val useDefaultSources: Boolean = true,
    val customSources: List<CustomTvSource> = emptyList(),
)

@Serializable
data class CustomTvSource(
    val id: String,
    val name: String,
    val subscriptionUrl: String?,
    val selectedGroups: Set<String>,
    val channelCount: Int,
    val localChannels: List<LiveChannel> = emptyList(),
)

enum class DeviceMode(val storageKey: String, val displayName: String, val description: String) {
    Television("tv", "电视模式", "电视和盒子保持横屏，竖屏短剧在横屏窗口中显示。"),
    Mobile("mobile", "手机模式", "点播按影片比例切换横竖屏，电视直播使用手机布局。"),
    ;

    companion object {
        fun fromStorageKey(value: String?): DeviceMode =
            entries.firstOrNull { it.storageKey == value } ?: Television
    }
}

enum class VideoScaleMode(val storageKey: String, val displayName: String, val description: String) {
    Fit("fit", "自适应", "保持原始比例并完整显示；影片与屏幕比例不同时可能留黑边。"),
    Zoom("zoom", "裁剪铺满", "保持原始比例铺满屏幕；画面边缘可能被裁剪。"),
    Fill("fill", "拉伸铺满", "铺满屏幕并完整显示；人物和画面比例可能变形。"),
    ;

    companion object {
        fun fromStorageKey(value: String?): VideoScaleMode =
            entries.firstOrNull { it.storageKey == value } ?: Fit
    }
}

enum class TvTheme(
    val storageKey: String,
    val displayName: String,
) {
    Default("default", "默认主题"),
    Cinema("cinema", "影院主题"),
    ;

    companion object {
        fun fromStorageKey(value: String?): TvTheme =
            entries.firstOrNull { it.storageKey == value } ?: Default
    }
}

enum class TvFontScale(
    val storageKey: String,
    val displayName: String,
    val typographyScale: Float,
) {
    Normal("normal", "正常", 1f),
    Large("large", "大", 1.18f),
    ExtraLarge("extra_large", "超大", 1.36f),
    ;

    companion object {
        fun fromStorageKey(value: String?): TvFontScale =
            entries.firstOrNull { it.storageKey == value } ?: Normal
    }
}

@Serializable
data class CustomVideoApiLine(
    val id: String,
    val name: String,
    val baseUrl: String,
    /** 设置页「已添加的接口」里的搜索开关，默认参与搜索 */
    val searchEnabled: Boolean = true,
) {
    fun toApiLine(): ApiLine {
        return ApiLine(
            id = id,
            name = name,
            baseUrls = listOf(baseUrl),
            searchEnabled = searchEnabled,
        )
    }
}

fun List<CustomVideoApiLine>.toApiLines(): List<ApiLine> {
    return map { it.toApiLine() }
}

@Serializable
data class AiModelConfig(val modelId: String, val apiKey: String)

@Serializable
data class CustomAiConfig(val apiBaseUrl: String, val modelId: String, val apiKey: String)

data class AiProvider(
    val id: String,
    val name: String,
    val apiBaseUrl: String,
    val defaultModel: String,
    val isCustom: Boolean = false,
) {
    val chatCompletionsUrl: String
        get() {
            val normalized = apiBaseUrl.trim().trimEnd('/')
            return if (normalized.endsWith("/chat/completions")) {
                normalized
            } else {
                "$normalized/chat/completions"
            }
        }
}

object AiProviders {
    val custom = AiProvider("custom", "自定义", "", "", isCustom = true)

    val all = listOf(
        // DeepSeek 排第一位并作为默认：模型名必须是官方真实的
        // deepseek-chat / deepseek-reasoner，之前写的 deepseek-v4-flash 官方并不存在，填了必然报错。
        AiProvider(
            id = "deepseek",
            name = "DeepSeek",
            apiBaseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
        ),
        AiProvider(
            id = "siliconflow",
            name = "SiliconFlow",
            apiBaseUrl = "https://api.siliconflow.cn/v1",
            defaultModel = "Qwen/Qwen2.5-7B-Instruct",
        ),
        AiProvider(
            id = "qwen",
            name = "Qwen",
            apiBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModel = "qwen-plus",
        ),
        AiProvider(
            id = "agnes",
            name = "Agnes",
            apiBaseUrl = "https://apihub.agnes-ai.com/v1",
            defaultModel = "agnes-2.5-flash",
        ),
        custom,
    )

    val default: AiProvider = all.first()

    fun find(id: String): AiProvider = all.firstOrNull { it.id == id } ?: default
}

