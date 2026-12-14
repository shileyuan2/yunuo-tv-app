package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.domain.AiModelConfig
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.AppSettings
import com.tvbox.app.domain.CustomAiConfig
import com.tvbox.app.domain.DeviceMode
import com.tvbox.app.domain.CustomVideoApiLine
import com.tvbox.app.domain.TvSourceSettings
import com.tvbox.app.domain.TvFontScale
import com.tvbox.app.domain.TvTheme
import com.tvbox.app.domain.VideoScaleMode
import com.tvbox.app.domain.MAX_INTRO_SKIP_SECONDS
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withContext

interface AppSettingsRepository {
    suspend fun getSettings(): AppSettings
    suspend fun saveSettings(settings: AppSettings): AppSettings
}

class SharedAppSettingsRepository(context: Context) : AppSettingsRepository {
    private val prefs = context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    override suspend fun getSettings(): AppSettings = withContext(Dispatchers.IO) {
        // 一次性迁移：老版本默认「自动换线」，用户要求改成自己用遥控器上下键手动切源，
        // 这里把历史存下的 true 关掉，只做一次，之后用户在设置里手动开还能再开。
        if (!prefs.getBoolean(KEY_PLAYBACK_AGENT_AUTO_SWITCH_MIGRATED, false)) {
            prefs.edit()
                .putBoolean(KEY_PLAYBACK_AGENT_AUTO_SWITCH, false)
                .putBoolean(KEY_PLAYBACK_AGENT_AUTO_SWITCH_MIGRATED, true)
                .apply()
        }
        val aiProviderId = prefs.getString(KEY_AI_PROVIDER_ID, null) ?: AiProviders.default.id
        AppSettings(
            homeApiLineId = prefs.getString(KEY_HOME_API_LINE_ID, AppSettings().homeApiLineId)
                ?: AppSettings().homeApiLineId,
            homeSourcePromptHandled = prefs.getBoolean(KEY_HOME_SOURCE_PROMPT_HANDLED, false),
            customVideoApiLines = readCustomVideoApiLines(),
            confluxSourcesEnabled = prefs.getBoolean(KEY_CONFLUX_SOURCES_ENABLED, true),
            doubanLibraryEnabled = prefs.getBoolean(KEY_DOUBAN_LIBRARY_ENABLED, true),
            theme = TvTheme.Default, // 主题切换已移除：固定默认主题，启动不再闪一次换肤
            fontScale = TvFontScale.fromStorageKey(prefs.getString(KEY_FONT_SCALE, TvFontScale.Normal.storageKey)),
            aiProviderId = aiProviderId,
            aiModelConfigs = readAiModelConfigs(aiProviderId),
            customAiConfig = prefs.getString(KEY_CUSTOM_AI_CONFIG, null)?.let { raw ->
                runCatching { json.decodeFromString<CustomAiConfig>(raw) }.getOrNull()
            },
            checkUpdatesOnStartup = prefs.getBoolean(KEY_CHECK_UPDATES_ON_STARTUP, true),
            autoLaunchOnBoot = prefs.getBoolean(KEY_AUTO_LAUNCH_ON_BOOT, true),
            playbackAgentAutoSwitchEnabled = prefs.getBoolean(KEY_PLAYBACK_AGENT_AUTO_SWITCH, false),
            videoScaleMode = VideoScaleMode.fromStorageKey(prefs.getString(KEY_VIDEO_SCALE_MODE, null)),
            deviceMode = DeviceMode.fromStorageKey(prefs.getString(KEY_DEVICE_MODE, null)),
            defaultIntroSkipSeconds = prefs.getInt(KEY_INTRO_SKIP_DEFAULT, 0).coerceIn(0, MAX_INTRO_SKIP_SECONDS),
            smartIntroSkip = prefs.getBoolean(KEY_SMART_INTRO_SKIP, true),
            smartOutroSkip = prefs.getBoolean(KEY_SMART_OUTRO_SKIP, true),
            autoPlayNextEpisode = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true),
            outroSkipOverrides = runCatching {
                json.decodeFromString<Map<String, Int>>(prefs.getString(KEY_OUTRO_SKIP_OVERRIDES, "{}").orEmpty())
                    .mapValues { it.value.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
            }.getOrDefault(emptyMap()),
            adFilterEnabled = prefs.getBoolean(KEY_AD_FILTER, true),
            topAdMaskEnabled = prefs.getBoolean(KEY_TOP_AD_MASK, false),
            ledStocks = runCatching {
                json.decodeFromString<List<String>>(prefs.getString(KEY_LED_STOCKS, "[]").orEmpty())
            }.getOrDefault(emptyList()).take(IndexQuotes.MAX_LED_STOCKS),
            ledStocksVisible = prefs.getBoolean(KEY_LED_STOCKS_VISIBLE, true),
            ledClockVisible = prefs.getBoolean(KEY_LED_CLOCK_VISIBLE, true),
            aiWebSearch = prefs.getBoolean(KEY_AI_WEB_SEARCH, true),
            aiTasteStrict = prefs.getBoolean(KEY_AI_TASTE_STRICT, false),
            danmakuEnabled = prefs.getBoolean(KEY_DANMAKU, false),
            danmakuOverrides = runCatching {
                json.decodeFromString<Map<String, Boolean>>(
                    prefs.getString(KEY_DANMAKU_OVERRIDES, null).orEmpty().ifBlank { "{}" },
                )
            }.getOrDefault(emptyMap()),
            introSkipOverrides = runCatching {
                json.decodeFromString<Map<String, Int>>(prefs.getString(KEY_INTRO_SKIP_OVERRIDES, "{}").orEmpty())
                    .mapValues { it.value.coerceIn(0, MAX_INTRO_SKIP_SECONDS) }
            }.getOrDefault(emptyMap()),
            tvSources = runCatching {
                json.decodeFromString<TvSourceSettings>(prefs.getString(KEY_TV_SOURCES, "{}").orEmpty())
            }.getOrDefault(TvSourceSettings()),
        )
    }

    override suspend fun saveSettings(settings: AppSettings): AppSettings = withContext(Dispatchers.IO) {
        prefs.edit()
            .putString(KEY_HOME_API_LINE_ID, settings.homeApiLineId)
            .putBoolean(KEY_HOME_SOURCE_PROMPT_HANDLED, settings.homeSourcePromptHandled)
            .putString(KEY_CUSTOM_VIDEO_API_LINES, json.encodeToString(settings.customVideoApiLines))
            .putBoolean(KEY_CONFLUX_SOURCES_ENABLED, settings.confluxSourcesEnabled)
            .putBoolean(KEY_DOUBAN_LIBRARY_ENABLED, settings.doubanLibraryEnabled)
            .putString(KEY_THEME, settings.theme.storageKey)
            .putString(KEY_FONT_SCALE, settings.fontScale.storageKey)
            .putString(KEY_AI_PROVIDER_ID, settings.aiProviderId)
            .putString(KEY_AI_MODEL_CONFIGS, json.encodeToString(settings.aiModelConfigs))
            .putString(KEY_CUSTOM_AI_CONFIG, settings.customAiConfig?.let { json.encodeToString(it) })
            .remove(KEY_AI_MODEL_NAME)
            .remove(KEY_AI_API_KEY)
            .putBoolean(KEY_CHECK_UPDATES_ON_STARTUP, settings.checkUpdatesOnStartup)
            .putBoolean(KEY_AUTO_LAUNCH_ON_BOOT, settings.autoLaunchOnBoot)
            .putBoolean(KEY_PLAYBACK_AGENT_AUTO_SWITCH, settings.playbackAgentAutoSwitchEnabled)
            .putString(KEY_VIDEO_SCALE_MODE, settings.videoScaleMode.storageKey)
            .putString(KEY_DEVICE_MODE, settings.deviceMode.storageKey)
            .putInt(KEY_INTRO_SKIP_DEFAULT, settings.defaultIntroSkipSeconds.coerceIn(0, MAX_INTRO_SKIP_SECONDS))
            .putBoolean(KEY_SMART_INTRO_SKIP, settings.smartIntroSkip)
            .putBoolean(KEY_SMART_OUTRO_SKIP, settings.smartOutroSkip)
            .putBoolean(KEY_AUTO_PLAY_NEXT, settings.autoPlayNextEpisode)
            .putString(KEY_OUTRO_SKIP_OVERRIDES, json.encodeToString(settings.outroSkipOverrides))
            .putBoolean(KEY_AD_FILTER, settings.adFilterEnabled)
            .putBoolean(KEY_TOP_AD_MASK, settings.topAdMaskEnabled)
            .putString(KEY_LED_STOCKS, json.encodeToString(settings.ledStocks.take(IndexQuotes.MAX_LED_STOCKS)))
            .putBoolean(KEY_LED_STOCKS_VISIBLE, settings.ledStocksVisible)
            .putBoolean(KEY_LED_CLOCK_VISIBLE, settings.ledClockVisible)
            .putBoolean(KEY_AI_WEB_SEARCH, settings.aiWebSearch)
            .putBoolean(KEY_AI_TASTE_STRICT, settings.aiTasteStrict)
            .putBoolean(KEY_DANMAKU, settings.danmakuEnabled)
            .putString(KEY_DANMAKU_OVERRIDES, json.encodeToString(settings.danmakuOverrides))
            .putString(KEY_INTRO_SKIP_OVERRIDES, json.encodeToString(settings.introSkipOverrides))
            .putString(KEY_TV_SOURCES, json.encodeToString(settings.tvSources))
            .apply()
        settings
    }

    private fun readCustomVideoApiLines(): List<CustomVideoApiLine> {
        val raw = prefs.getString(KEY_CUSTOM_VIDEO_API_LINES, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<CustomVideoApiLine>>(raw) }
            .getOrDefault(emptyList())
    }

    private fun readAiModelConfigs(providerId: String): Map<String, AiModelConfig> {
        val raw = prefs.getString(KEY_AI_MODEL_CONFIGS, null)
        if (raw != null) {
            return runCatching { json.decodeFromString<Map<String, AiModelConfig>>(raw) }
                .getOrDefault(emptyMap())
        }
        val model = prefs.getString(KEY_AI_MODEL_NAME, null)
        val key = prefs.getString(KEY_AI_API_KEY, null)
        val provider = AiProviders.find(providerId)
        if (provider.isCustom || (model == null && key == null)) return emptyMap()
        return mapOf(provider.id to AiModelConfig(model.orEmpty(), key.orEmpty()))
    }

    private companion object {
        const val KEY_PLAYBACK_AGENT_AUTO_SWITCH_MIGRATED = "playback_agent_auto_switch_migrated_v167"
        const val KEY_HOME_API_LINE_ID = "home_api_line_id"
        const val KEY_HOME_SOURCE_PROMPT_HANDLED = "home_source_prompt_handled"
        const val KEY_CUSTOM_VIDEO_API_LINES = "custom_video_api_lines"
        const val KEY_THEME = "theme"
        const val KEY_FONT_SCALE = "font_scale"
        const val KEY_AI_PROVIDER_ID = "ai_provider_id"
        const val KEY_AI_MODEL_NAME = "ai_model_name"
        const val KEY_AI_API_KEY = "ai_api_key"
        const val KEY_AI_MODEL_CONFIGS = "ai_model_configs"
        const val KEY_CUSTOM_AI_CONFIG = "custom_ai_config"
        const val KEY_CHECK_UPDATES_ON_STARTUP = "check_updates_on_startup"
        const val KEY_AUTO_LAUNCH_ON_BOOT = "auto_launch_on_boot"
        const val KEY_PLAYBACK_AGENT_AUTO_SWITCH = "playback_agent_auto_switch"
        const val KEY_VIDEO_SCALE_MODE = "video_scale_mode"
        const val KEY_DEVICE_MODE = "device_mode"
        const val KEY_INTRO_SKIP_DEFAULT = "intro_skip_default_seconds"
        const val KEY_SMART_INTRO_SKIP = "smart_intro_skip"
        const val KEY_SMART_OUTRO_SKIP = "smart_outro_skip"
        const val KEY_AUTO_PLAY_NEXT = "auto_play_next_episode"
        const val KEY_OUTRO_SKIP_OVERRIDES = "outro_skip_overrides"
        const val KEY_AD_FILTER = "ad_filter_enabled"
        const val KEY_TOP_AD_MASK = "top_ad_mask_enabled"
        const val KEY_LED_STOCKS = "led_stocks"
        const val KEY_LED_STOCKS_VISIBLE = "led_stocks_visible"
        const val KEY_LED_CLOCK_VISIBLE = "led_clock_visible"
        const val KEY_AI_WEB_SEARCH = "ai_web_search"
        const val KEY_AI_TASTE_STRICT = "ai_taste_strict"
        // 换一个 key：老版本默认是「开」，旧偏好里已经存成 true，改默认值救不回来，这里让旧值作废、统一从关起始。
        const val KEY_DANMAKU = "danmaku_enabled_default_off"
        // 单剧的开关记忆也一起作废，保证装完就是全关。
        const val KEY_DANMAKU_OVERRIDES = "danmaku_overrides_v2"
        const val KEY_INTRO_SKIP_OVERRIDES = "intro_skip_movie_overrides"
        const val KEY_TV_SOURCES = "tv_sources"
        const val KEY_CONFLUX_SOURCES_ENABLED = "conflux_sources_enabled"
        const val KEY_DOUBAN_LIBRARY_ENABLED = "douban_library_enabled"
    }
}

