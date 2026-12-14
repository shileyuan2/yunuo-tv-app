package com.tvbox.app.tvagent

import android.content.Context
import com.tvbox.app.doorbell.DoorbellConfig

/**
 * 电视助手（原独立 App `com.yunuo.tvagent`）的配置。
 *
 * 合并进 YONO TV 之后只有一份数据：开关默认打开，服务器地址跟门铃共用，
 * 用户在设置里改过门铃的 NAS 地址，这里自动跟着走，不用配两遍。
 */
object TvAgentConfig {

    private const val PREFS = "tv_agent"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_HOST = "host"

    const val REPORT_PATH = "/api/tv/agent/report"
    const val SHOT_PATH = "/api/tv/agent/shot"

    /** 上报间隔：1 分钟，跟原来独立版一致（面板的保鲜窗口是 120 秒）。 */
    const val REPORT_INTERVAL_MS = 60_000L

    /** 面板 HTTP 端口，门铃的 1883 是 MQTT，别混。 */
    const val NAS_PORT = 8095

    private const val DEFAULT_IP = "192.168.1.105"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 默认打开：用户开机点开 YONO TV，面板就应该有数据。 */
    fun enabled(context: Context): Boolean = runCatching {
        prefs(context).getBoolean(KEY_ENABLED, true)
    }.getOrDefault(true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** 只读，给设置页显示"上报到哪"。 */
    fun hostText(context: Context): String = host(context)

    /**
     * 服务器地址 `ip:8095`。
     * 自己存过就用自己存的，否则跟随门铃配置里的 NAS 主机（内网兜底 192.168.1.105）。
     */
    fun host(context: Context): String {
        val own = prefs(context).getString(KEY_HOST, null)?.trim().orEmpty()
        val ip = own.ifBlank {
            runCatching { DoorbellConfig.read(context).host }
                .getOrDefault(DEFAULT_IP)
                .trim()
                .substringBefore(":")
                .ifBlank { DEFAULT_IP }
        }
        return "$ip:$NAS_PORT"
    }

    fun setHost(context: Context, value: String) {
        prefs(context).edit().putString(KEY_HOST, value.trim()).apply()
    }

    fun lastResult(context: Context): String =
        prefs(context).getString("last_result", "").orEmpty()

    fun setLastResult(context: Context, value: String) {
        prefs(context).edit().putString("last_result", value).apply()
    }

    fun lastShotResult(context: Context): String =
        prefs(context).getString("last_shot", "").orEmpty()

    fun setLastShotResult(context: Context, value: String) {
        prefs(context).edit().putString("last_shot", value).apply()
    }
}