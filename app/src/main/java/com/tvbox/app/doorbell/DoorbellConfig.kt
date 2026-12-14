package com.tvbox.app.doorbell

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime

/**
 * 门铃播报的配置。放在单独的 SharedPreferences 里，不塞进 AppSettings：
 * 这两块数据生命周期不一样，Service 每次收到消息都要读一遍，越轻越好。
 */
data class DoorbellSettings(
    /** 播报开关：控制是否出声。 */
    val enabled: Boolean = true,
    /** 弹窗 / 通知开关：控制是否弹横幅、发通知。 */
    val popupEnabled: Boolean = true,
    /** 免打扰时段：只弹窗不出声。 */
    val quietEnabled: Boolean = false,
    val quietStartHour: Int = 22,
    val quietEndHour: Int = 7,
    val host: String = "192.168.1.105",
    val port: Int = 1883,
    val user: String = "yototv",
    val password: String = "YotoTV2026",
    val topic: String = "yototv/doorbell",
) {
    val serverUri: String get() = "tcp://$host:$port"

    val brokerText: String get() = "$host:$port"

    fun inQuietPeriod(now: LocalTime = LocalTime.now()): Boolean {
        if (!quietEnabled) return false
        val h = now.hour
        return if (quietStartHour <= quietEndHour) {
            h in quietStartHour until quietEndHour
        } else {
            // 跨零点：22:00 → 次日 07:00
            h >= quietStartHour || h < quietEndHour
        }
    }

    companion object {
        const val DEFAULT_HOST = "192.168.1.105"
        const val DEFAULT_PORT = 1883
    }
}

object DoorbellConfig {
    private const val PREFS = "doorbell_settings"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_POPUP = "popup_enabled"
    private const val KEY_QUIET = "quiet_enabled"
    private const val KEY_QUIET_START = "quiet_start"
    private const val KEY_QUIET_END = "quiet_end"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"

    private val _state = MutableStateFlow(DoorbellSettings())
    val state: StateFlow<DoorbellSettings> = _state.asStateFlow()

    @Volatile
    private var installed = false

    /** 启动时调一次，把落盘的配置读进内存，设置页与 Service 共用这份。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        _state.value = read(context.applicationContext)
    }

    fun read(context: Context): DoorbellSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = DoorbellSettings()
        return d.copy(
            enabled = prefs.getBoolean(KEY_ENABLED, d.enabled),
            popupEnabled = prefs.getBoolean(KEY_POPUP, d.popupEnabled),
            quietEnabled = prefs.getBoolean(KEY_QUIET, d.quietEnabled),
            quietStartHour = prefs.getInt(KEY_QUIET_START, d.quietStartHour).coerceIn(0, 23),
            quietEndHour = prefs.getInt(KEY_QUIET_END, d.quietEndHour).coerceIn(0, 23),
            host = prefs.getString(KEY_HOST, d.host)?.trim().orEmpty().ifBlank { d.host },
            port = prefs.getInt(KEY_PORT, d.port).takeIf { it in 1..65535 } ?: d.port,
        )
    }

    fun update(context: Context, transform: (DoorbellSettings) -> DoorbellSettings): DoorbellSettings {
        val ctx = context.applicationContext
        val next = transform(read(ctx))
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_POPUP, next.popupEnabled)
            .putBoolean(KEY_QUIET, next.quietEnabled)
            .putInt(KEY_QUIET_START, next.quietStartHour)
            .putInt(KEY_QUIET_END, next.quietEndHour)
            .putString(KEY_HOST, next.host)
            .putInt(KEY_PORT, next.port)
            .apply()
        _state.value = next
        return next
    }

    /** Broker 变了要立刻重连，不能等下一次掉线。 */
    fun applyBroker(context: Context, host: String, port: Int): DoorbellSettings {
        val next = update(context) { it.copy(host = host.trim(), port = port) }
        DoorbellService.reconnect(context)
        return next
    }
}
