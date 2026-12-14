package com.tvbox.app.doorbell

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * MQTT 上收到的一条门锁事件。
 *
 * 后端约定：未知 event 也要正常展示，所以 event / device 都给了兜底值，
 * 真正给人看的是 title 与 message。
 */
@Serializable
data class DoorbellEvent(
    val event: String = "doorbell",
    val ts: Long = 0L,
    val title: String = "门铃",
    val message: String = "有客人来了",
    val device: String = "智能门锁",
)

object DoorbellParser {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    fun parse(raw: String): DoorbellEvent? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return runCatching { json.decodeFromString<DoorbellEvent>(text) }.getOrNull()
            ?.let { ev ->
                // 服务端偶尔只给 ts=0，这种用本地时间顶上，避免被去重逻辑当成重复丢掉
                val sec = when {
                    ev.ts <= 0L -> System.currentTimeMillis() / 1000
                    // 有的后端习惯给毫秒（1.7e12 那种），统一压回秒，否则去重和日志都对不上
                    ev.ts > 10_000_000_000L -> ev.ts / 1000
                    else -> ev.ts
                }
                ev.copy(
                    ts = sec,
                    title = ev.title.ifBlank { "门铃" },
                    message = ev.message.ifBlank { "有客人来了" },
                    device = ev.device.ifBlank { "智能门锁" },
                )
            }
    }
}

/** 横幅要展示的一条事件，repeatCount 预留（现固定 1），muteReason 非空时说明这条为什么没出声。 */
data class DoorbellBanner(
    val event: DoorbellEvent,
    val receivedAtMillis: Long,
    val repeatCount: Int = 1,
    val muteReason: String = "",
)

data class DoorbellStatus(
    val connected: Boolean = false,
    val text: String = "未连接",
    val lastEventAtMillis: Long = 0L,
)

/**
 * Service 与界面之间的一条极简通道。
 * 同一个进程里，直接用 StateFlow 比广播省事，也不会被系统限制。
 */
object DoorbellBus {
    private val _banner = MutableStateFlow<DoorbellBanner?>(null)
    val banner: StateFlow<DoorbellBanner?> = _banner.asStateFlow()

    private val _status = MutableStateFlow(DoorbellStatus())
    val status: StateFlow<DoorbellStatus> = _status.asStateFlow()

    /** MainActivity 在前台时置 true：这种情况下不弹系统通知，只弹横幅。 */
    @Volatile
    var appForeground: Boolean = false

    fun showBanner(banner: DoorbellBanner) {
        _banner.value = banner
    }

    fun clearBanner(receivedAtMillis: Long) {
        val current = _banner.value ?: return
        if (current.receivedAtMillis == receivedAtMillis) _banner.value = null
    }

    fun setConnected(connected: Boolean, text: String) {
        _status.value = _status.value.copy(connected = connected, text = text)
    }

    fun markEvent(nowMillis: Long) {
        _status.value = _status.value.copy(lastEventAtMillis = nowMillis)
    }
}
