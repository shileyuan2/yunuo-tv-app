package com.tvbox.app.doorbell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.File
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tvbox.app.BuildConfig
import com.tvbox.app.MainActivity
import com.tvbox.app.R
import org.json.JSONObject
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID

/**
 * 门铃播报常驻服务。
 *
 * 职责只有四件事：
 * 1. 用前台 Service 守住一条 MQTT 长连接（App 退到后台、电视待机醒来都还能收）；
 * 2. 收到消息后 1 秒内把横幅推给界面、同时播 assets 里那段「叮咚——有客人来了」；
 * 3. 一条事件响应一次；去重交给服务器端（15 秒窗口），App 不再自己拦重复播报；
 * 4. 断线按指数退避重连，连接状态写到 DoorbellBus 给设置页看。
 */
class DoorbellService : Service() {

    private var client: MqttAsyncClient? = null
    private var audioThread: HandlerThread? = null
    private var audioHandler: Handler? = null
    private var player: MediaPlayer? = null
    private var foregroundStarted = false

    /**
     * 已处理过的事件：ts -> 处理时刻（毫秒）。
     *
     * 只在 [DEDUPE_TTL_MS] 内算重发（防 QoS1 重投、防重连后把旧消息再响一遍）；
     * 超过这个窗口同一个 ts 再来就当成新事件。联调时大家习惯复制同一条命令反复发，
     * 原来的「同 ts 永久只处理一次」会让后续几次全部静默丢弃，看起来就像功能坏了。
     */
    private val handledTimestamps = object : LinkedHashMap<Long, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean =
            size > MAX_HANDLED
    }
    private var lastSoundAtMillis = 0L

    /** 测试消息经 broker 回环的窗口与回执标志（见 ACTION_TEST）。 */
    private var testRoundTripUntil = 0L
    private var testRoundTripSeen = false

    /**
     * 所有「收到一条消息」的入口都收敛到 [handleIncoming]，再统一切到主线程处理。
     *
     * 之前测试按钮直接调 [onPayload]、真实消息走 Paho 接收线程调 [onPayload]，
     * 两条路径不是一回事：Paho 线程上任何一次抛出（或耗时）都会表现成「没弹窗没声音」，
     * 而 PUBACK 已经回了，从服务器看像是消息到了没问题。现在两条都走这里，行为一致，
     * 异常一律记进 doorbell.log。
     */
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun handleIncoming(raw: String, topic: String?, source: String, forceSound: Boolean) {
        mainHandler.post {
            try {
                onPayload(raw, forceSound, source)
            } catch (t: Throwable) {
                DoorbellLog.w(
                    this,
                    "[$source] 处理异常 ${t.javaClass.simpleName}: ${t.message} @" +
                        (t.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" } ?: "?"),
                )
                diag("step" to "error", "source" to source, "err" to "${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    /**
     * 现场取证通道：把处理过程与日志通过 MQTT 发到 [DIAG_TOPIC]。
     * 电视上没法随时看屏幕/接 adb，这条通道让我在 PC 侧就能确认
     * 到底是没收到、没解析、没弹窗还是没出声，不用再靠猜。
     */
    private fun diag(vararg pairs: Pair<String, Any?>) {
        val mqtt = client ?: return
        if (!mqtt.isConnected) return
        val obj = JSONObject()
        obj.put("src", "app")
        obj.put("ver", "${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}")
        obj.put("at", System.currentTimeMillis())
        pairs.forEach { (k, v) -> obj.put(k, v ?: JSONObject.NULL) }
        runCatching { mqtt.publish(DIAG_TOPIC, obj.toString().toByteArray(Charsets.UTF_8), 0, false) }
    }

    private fun handleCommand(raw: String) {
        DoorbellLog.d(this, "[cmd] 收到指令 ${raw.take(80)}")
        val cmd = runCatching { JSONObject(raw).optString("cmd") }.getOrNull().orEmpty()
        when (cmd) {
            "dump" -> {
                val n = runCatching { JSONObject(raw).optInt("n", 40) }.getOrDefault(40).coerceIn(1, 120)
                val text = DoorbellLog.tail(this, n)
                diag("step" to "log", "lines" to n, "text" to text)
                DoorbellLog.d(this, "[cmd] 已回传最近 $n 行日志")
            }
            "ping" -> diag("step" to "pong", "fg" to DoorbellBus.appForeground, "connected" to (client?.isConnected ?: false))
            "test" -> {
                val payload = runCatching { JSONObject(raw).optString("payload") }
                    .getOrNull().orEmpty()
                    .ifBlank { DEFAULT_TEST_PAYLOAD }
                handleIncoming(payload, DoorbellConfig.read(this).topic, "cmd-test", forceSound = true)
            }
            "voice" -> {
                val o = runCatching { JSONObject(raw) }.getOrNull()
                if (o == null) {
                    diag("step" to "voice-bad-json")
                } else {
                    playVoice(
                        id = o.optString("id"),
                        url = o.optString("url"),
                        ms = o.optLong("ms", 0L),
                        ackUrl = o.optString("ack"),
                    )
                }
            }
            else -> diag("step" to "unknown-cmd", "raw" to raw.take(80))
        }
    }

    override fun onCreate() {
        super.onCreate()
        DoorbellConfig.install(this)
        createChannels()
        audioThread = HandlerThread("doorbell-audio").also { it.start() }
        audioHandler = Handler(audioThread!!.looper)
        prefetchAudio()
        startForegroundSafely()
        startHeartbeat()
    }

    /** 30 秒一次心跳（走 diag 主题）：确认电视上到底跑的是哪个版本、连着没有、在前台没有。 */
    private fun startHeartbeat() {
        val tick = object : Runnable {
            override fun run() {
                diag(
                    "step" to "hb",
                    "connect" to (client?.isConnected ?: false),
                    "fg" to DoorbellBus.appForeground,
                    "lastEvent" to DoorbellBus.status.value.lastEventAtMillis,
                )
                mainHandler.postDelayed(this, 30_000L)
            }
        }
        mainHandler.postDelayed(tick, 3_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()
        when (intent?.action) {
            ACTION_RECONNECT -> restartConnection("配置变更")
            ACTION_TEST -> {
                // 设置页的「测试门铃」：优先真发一条到 broker，让它从 messageArrived 回来，
                // 这条链路和真实门铃一模一样（只差一个人按门铃）；
                // 连不上才退化成本地注入，也走同一个入口 handleIncoming。
                val payload = intent.getStringExtra(EXTRA_TEST_PAYLOAD) ?: DEFAULT_TEST_PAYLOAD
                val topic = DoorbellConfig.read(this).topic
                val mqtt = client
                var roundTrip = false
                if (mqtt != null && mqtt.isConnected) {
                    testRoundTripUntil = System.currentTimeMillis() + 10_000L
                    testRoundTripSeen = false
                    roundTrip = runCatching {
                        DoorbellLog.d(this, "测试消息经 broker 回环（topic=$topic ${payload.length}B）")
                        mqtt.publish(topic, payload.toByteArray(Charsets.UTF_8), QOS, false).waitForCompletion(3000)
                        true
                    }.getOrElse {
                        DoorbellLog.w(this, "测试消息发布失败: ${it.message}，改用本地注入")
                        false
                    }
                    if (roundTrip) {
                        // 发了却没回来 = 订阅/回调这条链断了，这种情况必须兜底出声，不能点了没反应
                        mainHandler.postDelayed({
                            if (!testRoundTripSeen) {
                                DoorbellLog.w(this, "回环 4 秒内没收到消息，退回本地注入（订阅链路可能有问题）")
                                handleIncoming(payload, topic, "test-fallback", forceSound = true)
                            }
                        }, 4000L)
                    }
                }
                if (!roundTrip) {
                    DoorbellLog.d(this, "本地测试门铃触发（模拟 topic=$topic ${payload.length}B）")
                    handleIncoming(payload, topic, "test", forceSound = true)
                }
                ensureConnection()
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> ensureConnection()
        }
        // 被系统杀掉后自动拉回来，连接重建由 ensureConnection 负责
        return START_STICKY
    }

    override fun onDestroy() {
        // 服务消失必须留痕：区分「自己 stopSelf」和「被系统停掉」，
        // 否则下次只能靠猜。前台标志能直接看出它有没有真正进过前台。
        DoorbellLog.w(
            this,
            "服务 onDestroy（前台=$foregroundStarted，MQTT连接=${client?.isConnected ?: false}，" +
                "开机=${android.os.SystemClock.elapsedRealtime() / 1000}s）",
        )
        // 主动停服时先自己把 online 改成 offline：优雅断开不会触发遗嘱，
        // 不补这一下，后端会一直以为电视还在线。
        runCatching {
            val mqtt = client
            if (mqtt != null && mqtt.isConnected) {
                mqtt.publish(STATUS_TOPIC, PAYLOAD_OFFLINE.toByteArray(Charsets.UTF_8), QOS, true)
                    .waitForCompletion(800)
            }
        }
        runCatching { client?.disconnectForcibly(1000, 1000, false) }
        runCatching { client?.close() }
        client = null
        runCatching {
            player?.release()
        }
        player = null
        audioThread?.quitSafely()
        audioThread = null
        audioHandler = null
        DoorbellBus.setConnected(false, "服务已停止")
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DoorbellLog.w(this, "任务被移除（清理后台），服务仍存活：前台=$foregroundStarted")
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------- 连接 ----------

    private fun ensureConnection() {
        val current = client
        if (current != null) {
            if (current.isConnected) DoorbellBus.setConnected(true, "已连接") else runCatching { current.connect(connectOptions(), null, connectListener) }
            return
        }
        val cfg = DoorbellConfig.read(this)
        val clientId = "yunuo-tv-" + UUID.randomUUID().toString().take(8)
        val mqtt = MqttAsyncClient(cfg.serverUri, clientId, MemoryPersistence())
        mqtt.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                DoorbellLog.d(this@DoorbellService, "MQTT 已连接 (reconnect=$reconnect) $serverURI")
                DoorbellBus.setConnected(true, "已连接")
                publishOnline(mqtt)
                subscribe(mqtt)
            }

            override fun connectionLost(cause: Throwable?) {
                DoorbellLog.w(this@DoorbellService, "MQTT 断开: ${cause?.message}")
                DoorbellBus.setConnected(false, "连接断开，重连中…")
            }

            override fun messageArrived(topic: String?, message: MqttMessage?) {
                // Paho 这个回调跑在它自己的接收线程上：这里只做「记录 + 转交」，
                // 立刻返回让 PUBACK 尽快发出去，真正的解析/弹窗/播报丢给主线程。
                val thread = Thread.currentThread().name
                val qos = message?.qos ?: -1
                val payload = message?.payload
                DoorbellLog.d(
                    this@DoorbellService,
                    "[mqtt] arrived topic=$topic qos=$qos bytes=${payload?.size ?: 0} thread=$thread",
                )
                if (payload == null || payload.isEmpty()) {
                    DoorbellLog.w(this@DoorbellService, "[mqtt] 空消息 topic=$topic，忽略")
                    return
                }
                val raw = String(payload, Charsets.UTF_8)
                if (topic == CMD_TOPIC) {
                    handleCommand(raw)
                    return
                }
                val head = payload.take(24).joinToString(" ") { "%02x".format(it) }
                DoorbellLog.d(this@DoorbellService, "[mqtt] 首字节 $head")
                // 刚发过测试消息的那 10 秒内进来的，按测试处理：绕过节流，保证点一次响一次
                val isTestRoundTrip = System.currentTimeMillis() < testRoundTripUntil
                if (isTestRoundTrip) {
                    testRoundTripUntil = 0L
                    testRoundTripSeen = true
                }
                diag(
                    "step" to "arrived", "topic" to topic, "bytes" to payload.size,
                    "qos" to qos, "raw" to raw.take(140),
                )
                handleIncoming(
                    raw,
                    topic,
                    if (isTestRoundTrip) "test→mqtt" else "mqtt",
                    forceSound = isTestRoundTrip,
                )
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
        })
        client = mqtt
        runCatching { mqtt.connect(connectOptions(), null, connectListener) }
            .onFailure {
                DoorbellBus.setConnected(false, "连接失败：${it.message ?: it.javaClass.simpleName}")
            }
    }

    private fun connectOptions(): MqttConnectOptions {
        val cfg = DoorbellConfig.read(this)
        return MqttConnectOptions().apply {
            isCleanSession = true
            userName = cfg.user
            password = cfg.password.toCharArray()
            keepAliveInterval = 30
            connectionTimeout = 8
            isAutomaticReconnect = true
            maxInflight = 10
            // 遗嘱：只要 App 异常掉线（进程被杀、网络断、电视断电），broker 会替我们发
            // yototv/status=offline（retain），后端据此知道电视上没人接收通知了。
            setWill(STATUS_TOPIC, PAYLOAD_OFFLINE.toByteArray(Charsets.UTF_8), QOS, true)
        }
    }

    private val connectListener = object : IMqttActionListener {
        override fun onSuccess(asyncActionToken: IMqttToken?) {
            DoorbellBus.setConnected(true, "已连接")
            client?.let {
                publishOnline(it)
                subscribe(it)
            }
        }

        override fun onFailure(token: IMqttToken?, exception: Throwable?) {
            Log.w(TAG, "connect failed: ${exception?.message}")
            DoorbellBus.setConnected(false, "连接失败：${exception?.message ?: "未知原因"}")
        }
    }

    /** 连上就宣告在线（retain）：后端看到 online 就把门锁事件全交给电视自己处理。 */
    private fun publishOnline(mqtt: MqttAsyncClient) {
        if (!mqtt.isConnected) return
        runCatching {
            mqtt.publish(STATUS_TOPIC, PAYLOAD_ONLINE.toByteArray(Charsets.UTF_8), QOS, true)
        }.onFailure { Log.w(TAG, "publish online failed: ${it.message}") }
    }

    private fun subscribe(mqtt: MqttAsyncClient) {
        if (!mqtt.isConnected) return
        val topic = DoorbellConfig.read(this).topic
        runCatching {
            mqtt.subscribe(topic, QOS, null, object : IMqttActionListener {
                override fun onSuccess(t: IMqttToken?) {
                    DoorbellLog.d(this@DoorbellService, "订阅成功 $topic")
                    DoorbellBus.setConnected(true, "已连接 · 已订阅")
                }

                override fun onFailure(t: IMqttToken?, e: Throwable?) {
                    DoorbellLog.w(this@DoorbellService, "订阅失败: ${e?.message}")
                    DoorbellBus.setConnected(false, "订阅失败：${e?.message ?: "未知原因"}")
                }
            })
            // 取证/指令通道单独订阅，失败不影响主流程
            mqtt.subscribe(CMD_TOPIC, QOS, null, object : IMqttActionListener {
                override fun onSuccess(t: IMqttToken?) {
                    DoorbellLog.d(this@DoorbellService, "订阅成功 $CMD_TOPIC")
                }

                override fun onFailure(t: IMqttToken?, e: Throwable?) {
                    DoorbellLog.w(this@DoorbellService, "订阅 $CMD_TOPIC 失败: ${e?.message}")
                }
            })
        }.onFailure {
            Log.w(TAG, "subscribe failed: ${it.message}")
        }
    }

    private fun restartConnection(reason: String) {        DoorbellBus.setConnected(false, "重连中（$reason）…")
        val old = client
        client = null
        runCatching { old?.disconnectForcibly(500, 500, false) }
        runCatching { old?.close() }
        ensureConnection()
    }

    // ---------- 消息 ----------

    /**
     * @param forceSound 测试按钮用：无视播报开关和免打扰，点一次响一次；
     *                   真实门铃事件也不再被 App 节流——去重统一由服务器端 15 秒窗口负责。
     * @param source 日志来源标记，mqtt / test，现场排查时一眼看出是哪条路径进来的。
     */
    private fun onPayload(raw: String, forceSound: Boolean = false, source: String = "mqtt") {
        val now = System.currentTimeMillis()
        val cfg = DoorbellConfig.read(this)
        DoorbellLog.d(this, "[$source] 原文 ${raw.length}B: ${raw.replace('\n', ' ').take(160)}")
        // 解析失败也要弹窗：报文格式以后一定会变，宁可把原文摊在横幅上，也不能静默吞掉
        val parsed = DoorbellParser.parse(raw)
        if (parsed == null) {
            val hex = raw.toByteArray(Charsets.UTF_8).take(40).joinToString(" ") { "%02x".format(it) }
            DoorbellLog.w(this, "[$source] 解析失败 hex=$hex")
        }
        val event = parsed ?: DoorbellEvent(
            ts = now / 1000,
            title = "门锁消息",
            message = raw.take(60).ifBlank { "收到一条无法解析的消息" },
            device = "原始报文",
        ).also { DoorbellLog.w(this, "[$source] 解析失败，按原文兜底展示") }
        diag("step" to "parsed", "source" to source, "ok" to (parsed != null), "ts" to event.ts)
        val duplicated = synchronized(handledTimestamps) {
            val last = handledTimestamps[event.ts]
            val isDup = last != null && now - last < DEDUPE_TTL_MS && !forceSound
            handledTimestamps[event.ts] = now
            isDup
        }
        if (duplicated) {
            DoorbellLog.d(this, "[$source] 同 ts 重发（${event.ts}），忽略")
            diag("step" to "dedupe-drop", "source" to source, "ts" to event.ts)
            return
        }

        val quiet = cfg.inQuietPeriod()
        // 去重只做一层：服务器端（NAS 监控）已把一次门铃动作的多波流量合并到 15 秒窗口内。
        // App 不再自己拦「60 秒内不重复响」，收到的每条消息都要完整响应（弹窗 + 出声）。
        val muteReason = when {
            !cfg.enabled -> "播报开关已关"
            quiet && !forceSound -> "免打扰时段"
            else -> ""
        }
        val willSound = muteReason.isEmpty()

        DoorbellBus.markEvent(now)
        DoorbellLog.d(
            this,
            "[$source] 事件 ts=${event.ts} popup=${cfg.popupEnabled} sound=${cfg.enabled} " +
                "quiet=$quiet muted=\"$muteReason\" foreground=${DoorbellBus.appForeground}",
        )
        if (cfg.popupEnabled) {
            DoorbellBus.showBanner(DoorbellBanner(event, now, 1, muteReason))
            DoorbellLog.d(this, "[$source] 横幅已推送")
            // 真正让人看见的是独立窗口：Compose 那道横幅会被播放器的 SurfaceView 盖掉
            val footer = buildString {
                append(event.device)
                if (muteReason.isNotBlank()) append(" · 未出声：").append(muteReason)
            }
            val overlayOk = DoorbellAlertActivity.show(this, event.title, event.message, footer)
            DoorbellLog.d(this, "[$source] 横幅窗口 $overlayOk")
            if (!overlayOk) {
                runCatching {
                    android.widget.Toast.makeText(this, "${event.title}：${event.message}", android.widget.Toast.LENGTH_LONG).show()
                }.onFailure { DoorbellLog.w(this, "[$source] Toast 也失败: ${it.message}") }
            }
            diag(
                "step" to "banner", "source" to source,
                "muted" to muteReason, "overlay" to overlayOk,
            )
            // 前台也有通知做双保险：横幅依赖 Compose 正在渲染，通知依赖系统，
            // 电视上这两个渠道至少要有一个能让用户看到，不能全黑。
            runCatching { postHeadsUpNotification(event) }
                .onFailure { DoorbellLog.w(this, "[$source] 通知推送失败: ${it.message}") }
        } else {
            DoorbellLog.w(this, "[$source] 弹窗开关已关（设置页「弹窗提醒」）")
            diag("step" to "popup-off", "source" to source)
        }
        if (willSound) {
            lastSoundAtMillis = now
            diag("step" to "sound", "source" to source, "decision" to "play")
            playSound()
        } else {
            DoorbellLog.d(this, "[$source] 本条不播报：$muteReason")
            diag("step" to "sound", "source" to source, "decision" to "muted", "reason" to muteReason)
        }
    }

    /**
     * 音频来源。优先级：缓存文件（从 NAS 的 /local/doorbell.mp3 预下）> 打包 assets。
     *
     * 电视上没声音最常见的原因不是文件坏，而是 USAGE_ALARM 走的 STREAM_ALARM 被系统静音：
     * 电视的闹铃流默认音量往往很低甚至 0，而且和遥控器音量键不是同一条流。
     * 所以这里改用 USAGE_MEDIA / STREAM_MUSIC——和看视频同一条音量流，用户按音量键就能调。
     */
    private val audioFile: File by lazy { File(cacheDir, CACHE_AUDIO) }

    /** Service 一起来就把 NAS 上那版音频拉到本地，成功就用它，失败退回打包的那份。 */
    private fun prefetchAudio() {
        val handler = audioHandler ?: return
        handler.post {
            if (audioFile.exists() && audioFile.length() > 0) return@post
            val ok = runCatching {
                val conn = java.net.URL(REMOTE_AUDIO_URL).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 6000
                conn.inputStream.use { input ->
                    audioFile.outputStream().use { output -> input.copyTo(output) }
                }
                conn.disconnect()
                audioFile.length() > 0
            }.getOrElse {
                DoorbellLog.w(this, "预下载音频失败: ${it.message}")
                false
            }
            DoorbellLog.d(this, if (ok) "音频已从 NAS 缓存（${audioFile.length()}B）" else "音频改用内置 assets")
            if (!ok && audioFile.exists()) audioFile.delete()
        }
    }

    /** 确保本地有一份可播放的音频文件：优先网络缓存，其次 assets 解包。 */
    private fun ensureAudioFile(): File? {
        if (audioFile.exists() && audioFile.length() > 0) return audioFile
        return runCatching {
            assets.open(ASSET_AUDIO).use { input ->
                audioFile.outputStream().use { output -> input.copyTo(output) }
            }
            DoorbellLog.d(this, "音频已从 assets 解包（${audioFile.length()}B）")
            audioFile
        }.getOrElse {
            DoorbellLog.w(this, "音频解包失败: ${it.message}")
            null
        }
    }

    private fun musicVolumeLog(): String {
        val am = getSystemService(android.media.AudioManager::class.java)
        return "music=${am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}/" +
            "${am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)} " +
            "alarm=${am.getStreamVolume(android.media.AudioManager.STREAM_ALARM)}/" +
            "${am.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)}"
    }

    private fun ensurePlayer(): MediaPlayer? {
        player?.let { return it }
        val file = ensureAudioFile() ?: return null
        val mp = MediaPlayer()
        return runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            // 双保险：老接口的 stream 类型也显式指到 MUSIC
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC)
            mp.setDataSource(file.absolutePath)
            mp.setOnErrorListener { _, what, extra ->
                DoorbellLog.w(this, "门铃音频播放失败 what=$what extra=$extra")
                runCatching { player?.release() }
                player = null
                runCatching { fallbackSound() }
                true
            }
            mp.prepare()
            player = mp
            mp
        }.getOrElse {
            DoorbellLog.w(this, "门铃音频准备失败: ${it.javaClass.simpleName} ${it.message}")
            runCatching { mp.release() }
            null
        }
    }

    private fun playSound() {
        val handler = audioHandler ?: run {
            DoorbellLog.w(this, "音频线程未就绪")
            return
        }
        handler.post {
            DoorbellLog.d(this, "音量状态 ${musicVolumeLog()}")
            // 电视上 music 音量经常只有 10%~13%，门铃播出来等于没播。
            // 这里临时把 STREAM_MUSIC 抬到不低于 60%，播完恢复原值，不动用户的设置。
            raiseVolumeIfTooLow()
            // 正在播视频时也要能听见：拿一个短暂的 duck 焦点，不打断播放但能让门铃压过去。
            // 焦点请求要存下来，播完/异常/兜底都必须 abandon，否则会一直挂着 MAY_DUCK。
            val focus = runCatching { requestAudioFocus() }.getOrDefault(false)
            DoorbellLog.d(this, "音频焦点=$focus")
            try {
                val mp = ensurePlayer()
                if (mp == null) {
                    fallbackSound()
                    releaseBellAudio()
                    return@post
                }
                if (mp.isPlaying) mp.pause()
                mp.seekTo(0)
                mp.start()
                val holdMs = (mp.duration.coerceAtLeast(2500).toLong()) + 800L
                DoorbellLog.d(this, "开始播报门铃（isPlaying=${mp.isPlaying} 时长=${mp.duration}ms）")
                handler.postDelayed({ releaseBellAudio() }, holdMs)
            } catch (t: Throwable) {
                DoorbellLog.w(this, "播报异常: ${t.javaClass.simpleName} ${t.message}")
                runCatching { player?.release() }
                player = null
                releaseBellAudio()
                runCatching { fallbackSound() }
            }
        }
    }

    private var savedMusicVolume = -1

    private fun raiseVolumeIfTooLow() {
        runCatching {
            val am = getSystemService(android.media.AudioManager::class.java)
            val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            val cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            // 只在"几乎听不见"时才补偿：低于 12% 才抬，且最多抬到 35%。
            // 用户正常音量（如 19%）完全不动，避免门铃一响音量突然猛跳。
            val silentLine = (max * 0.12f).toInt().coerceAtLeast(2)
            val floor = (max * 0.35f).toInt().coerceAtLeast(1)
            if (cur < silentLine) {
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, floor, 0)
                savedMusicVolume = cur
                DoorbellLog.d(this, "音量偏低（$cur/$max），临时抬到 $floor，播完恢复")
            }
        }.onFailure { DoorbellLog.w(this, "调音量失败: ${it.message}") }
    }

    private fun restoreVolume() {
        val saved = savedMusicVolume
        if (saved < 0) return
        savedMusicVolume = -1
        runCatching {
            val am = getSystemService(android.media.AudioManager::class.java)
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, saved, 0)
            DoorbellLog.d(this, "音量已恢复到 $saved")
        }.onFailure { DoorbellLog.w(this, "恢复音量失败: ${it.message}") }
    }

    /** 门铃播报用的焦点请求，拿到后必须由 releaseBellAudio() 释放。 */
    private var bellFocusRequest: android.media.AudioFocusRequest? = null

    /** 门铃播报收尾：恢复音量 + 释放焦点，三条路径（正常结束/异常/兜底）都要走到这里。 */
    private fun releaseBellAudio() {
        restoreVolume()
        abandonBellAudioFocus()
    }

    private fun abandonBellAudioFocus() {
        val req = bellFocusRequest ?: return
        bellFocusRequest = null
        runCatching {
            val am = getSystemService(android.media.AudioManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am.abandonAudioFocusRequest(req)
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
            DoorbellLog.d(this, "门铃焦点已释放")
        }.onFailure { DoorbellLog.w(this, "释放焦点失败: ${it.message}") }
    }

    private fun requestAudioFocus(): Boolean {
        val am = getSystemService(android.media.AudioManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            val ok = am.requestAudioFocus(req) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (ok) bellFocusRequest = req
            ok
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) ==
                android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    /** 最后兜底：系统提示音，走通知流。 */
    private fun fallbackSound() {
        runCatching {
            val r = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val ringtone = RingtoneManager.getRingtone(applicationContext, r) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = false
            ringtone.play()
            DoorbellLog.d(this, "已回退到系统提示音")
        }.onFailure { DoorbellLog.w(this, "系统提示音也失败: ${it.message}") }
    }

    // ---------- 手机语音留言（不打断电视当前播放） ----------

    private var voicePlayer: MediaPlayer? = null

    /**
     * 收到 voice 指令：下载到缓存 -> 主线程起播。
     * 播放只做「叠加播放」：不申请音频焦点、不动 STREAM_MUSIC 音量，
     * 与电视当前播放自然混音，播完电视原声大小不变，也不留 MAY_DUCK 焦点。
     */
    private fun playVoice(id: String, url: String, ms: Long, ackUrl: String) {
        if (url.isBlank()) {
            ackVoice(ackUrl, id, false, "url 为空")
            return
        }
        DoorbellLog.d(this, "[voice] 收到语音 id=$id ${ms}ms $url")
        diag("step" to "voice-recv", "id" to id, "ms" to ms)
        Thread {
            try {
                val f = downloadVoice(url)
                DoorbellLog.d(this, "[voice] 下载完成 ${f.length()} 字节")
                mainHandler.post { startVoicePlayback(f, id, ms, ackUrl) }
            } catch (t: Throwable) {
                DoorbellLog.w(this, "[voice] 下载失败 ${t.message}")
                ackVoice(ackUrl, id, false, "下载失败：${t.message}")
                diag("step" to "voice-dl-fail", "id" to id, "err" to "${t.message}")
            }
        }.start()
    }

    private fun downloadVoice(url: String): File {
        val dir = File(cacheDir, "voice").apply { mkdirs() }
        val out = File(dir, "v-" + System.currentTimeMillis() + ".m4a")
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 8000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            conn.inputStream.use { input -> out.outputStream().use { o -> input.copyTo(o) } }
            if (out.length() <= 0L) throw IllegalStateException("空文件")
        } finally {
            runCatching { conn.disconnect() }
        }
        return out
    }

    private fun startVoicePlayback(file: File, id: String, ms: Long, ackUrl: String) {
        val handler = audioHandler
        if (handler == null) {
            ackVoice(ackUrl, id, false, "音频线程未就绪")
            return
        }
        handler.post {
            try {
                showVoiceBanner(ms)
                // 语音留言只做「叠加播放」：不申请音频焦点、不动 STREAM_MUSIC 音量，
                // 和电视正在播的视频自然混音，播完也不会让电视原声变小。
                voicePlayer?.let { runCatching { it.release() } }
                val mp = MediaPlayer()
                voicePlayer = mp
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnPreparedListener {
                    it.start()
                    DoorbellLog.d(this, "[voice] 开始播放 id=$id 时长=${it.duration}ms")
                    ackVoice(ackUrl, id, true, "")
                    diag("step" to "voice-play", "id" to id, "dur" to it.duration)
                }
                mp.setOnCompletionListener {
                    runCatching { it.release() }
                    if (voicePlayer === it) voicePlayer = null
                    cancelVoiceBanner()
                    file.delete()
                }
                mp.setOnErrorListener { p, what, extra ->
                    DoorbellLog.w(this, "[voice] 播放错误 what=$what extra=$extra")
                    if (voicePlayer === p) voicePlayer = null
                    runCatching { p.release() }
                    cancelVoiceBanner()
                    file.delete()
                    ackVoice(ackUrl, id, false, "解码/播放失败 $what/$extra")
                    true
                }
                mp.prepareAsync()
            } catch (t: Throwable) {
                DoorbellLog.w(this, "[voice] 起播失败 ${t.message}")
                cancelVoiceBanner()
                ackVoice(ackUrl, id, false, "起播失败：${t.message}")
            }
        }
    }

    /** 电视上的文字提醒：heads-up 通知，只在屏幕上方滑一条，不抢焦点、不打断播放 */
    private fun showVoiceBanner(ms: Long) {
        runCatching { createChannels() }
        val secs = ms / 1000.0
        val label = if (secs >= 0.5) String.format(" · %.1f 秒", secs) else ""
        val open = PendingIntent.getActivity(
            this, 3,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_VOICE)
            .setSmallIcon(R.mipmap.yono_launcher)
            .setContentTitle("📱 手机语音留言")
            .setContentText("正在播放$label")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(20000L)
            .setContentIntent(open)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID_VOICE, n) }
        if (DoorbellBus.appForeground) {
            mainHandler.post {
                runCatching {
                    android.widget.Toast.makeText(
                        this, "📱 手机语音留言$label", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun cancelVoiceBanner() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_ID_VOICE) }
    }

    /** 回执给 NAS：ok=true 表示真的开始播了，NAS 据此给手机显示「已接收」 */
    private fun ackVoice(ackUrl: String, id: String, ok: Boolean, why: String) {
        if (ackUrl.isBlank() || id.isBlank()) return
        Thread {
            try {
                val body = JSONObject().apply {
                    put("id", id)
                    put("ok", ok)
                    if (why.isNotEmpty()) put("why", why)
                }.toString().toByteArray(Charsets.UTF_8)
                val conn = (java.net.URL(ackUrl).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 4000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                runCatching { conn.inputStream.close() }
                conn.disconnect()
                DoorbellLog.d(this, "[voice] 回执 ok=$ok code=$code")
            } catch (t: Throwable) {
                DoorbellLog.w(this, "[voice] 回执失败 ${t.message}")
            }
        }.start()
    }

    // ---------- 通知 ----------

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_STATUS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_STATUS, "门铃播报服务", NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                    description = "保持门铃连接的常驻状态条"
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_VOICE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_VOICE, "手机语音留言", NotificationManager.IMPORTANCE_HIGH).apply {
                    setShowBadge(true)
                    description = "手机发来的语音留言，播放时在屏幕上方提示"
                    // 语音内容自己播，系统通知不要叠声音，也不震
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERT, "门铃提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                    setShowBadge(true)
                    description = "有人按门铃或开门时的提醒"
                    // 声音由 App 自己播（一手叮咚录音），系统通知不再叠一份
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
    }

    private fun serviceNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val status = DoorbellBus.status.value
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.yono_launcher)
            .setContentTitle("门铃播报")
            .setContentText(status.text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open)
            .build()
    }

    /**
     * 进入前台。
     *
     * 关键点：**只有真正成功才置 foregroundStarted**。
     * 之前的写法先置位再尝试，一旦 startForeground 抛异常（小米电视的
     * AppsRelaunchController 会在 setServiceForegroundLocked 上直接拒绝第三方 App），
     * 之后每次 onStartCommand 都只走 notify 分支、再也不重试，
     * 服务就永久退化成普通后台服务，App 一退后台就被系统停掉。
     * 现在失败会重试一次并写日志，下次 onStartCommand 还会再试。
     */
    private fun startForegroundSafely() {
        val nm = getSystemService(NotificationManager::class.java)
        if (foregroundStarted) {
            runCatching { nm.notify(NOTIF_ID_STATUS, serviceNotification()) }
            return
        }
        val first = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID_STATUS, serviceNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID_STATUS, serviceNotification())
            }
        }
        first.exceptionOrNull()?.let {
            DoorbellLog.w(this, "startForeground 被拒: ${it.javaClass.simpleName}: ${it.message}")
        }
        if (first.isSuccess) {
            foregroundStarted = true
            return
        }
        // 重试一次：换成最简通知，排除通知内容本身导致失败的可能
        val second = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID_STATUS, minimalStatusNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID_STATUS, minimalStatusNotification())
            }
        }
        second.exceptionOrNull()?.let {
            DoorbellLog.w(this, "startForeground 重试仍失败: ${it.javaClass.simpleName}: ${it.message}")
        }
        foregroundStarted = second.isSuccess
        if (!second.isSuccess) {
            // 进不了前台时至少把通知挂上，让用户/排查者知道服务在工作
            runCatching { nm.notify(NOTIF_ID_STATUS, serviceNotification()) }
        }
    }

    /** 最简通知：只求能过 startForeground，不带任何可能被 ROM 挑剔的字段。 */
    private fun minimalStatusNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.yono_launcher)
            .setContentTitle("门铃播报")
            .setContentText("运行中")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

    private fun postHeadsUpNotification(event: DoorbellEvent) {
        createChannels()
        val time = android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()).toString()
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.mipmap.yono_launcher)
            .setContentTitle("🔔 ${event.title}")
            .setContentText("${event.message} · $time")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${event.message}\n${event.device} · $time"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID_ALERT, notification)
        }
    }

    companion object {
        private const val TAG = "DoorbellService"
        private const val ASSET_AUDIO = "doorbell.mp3"
        private const val CACHE_AUDIO = "doorbell_cache_v2.mp3"
        /** 服务器上长留的那份音频，改文案只换这一个文件，App 不用重装。 */
        private const val REMOTE_AUDIO_URL = "http://192.168.1.105:8123/local/doorbell.mp3"
        private const val QOS = 1
        private const val MAX_HANDLED = 200
        /** 同一 ts 在这个窗口内才算「重发」（防 QoS1 重投）；和服务器端 15 秒去重对齐。 */
        private const val DEDUPE_TTL_MS = 15_000L
        /** App 在线状态主题：遗嘱写 offline，连上后写 online，都带 retain。 */
        private const val CHANNEL_VOICE = "doorbell_voice"
        private const val NOTIF_ID_VOICE = 4103
        private const val STATUS_TOPIC = "yototv/status"
        private const val PAYLOAD_ONLINE = "online"
        private const val PAYLOAD_OFFLINE = "offline"
        /** 现场取证通道：App 把每条消息的处理结果发到这里，PC 侧订阅即可看到。 */
        private const val DIAG_TOPIC = "yototv/diag"
        /** 指令通道：dump（回传日志）/ ping / test（注入一条测试报文）。 */
        private const val CMD_TOPIC = "yototv/cmd"
        const val ACTION_START = "com.tvbox.app.doorbell.START"
        const val ACTION_RECONNECT = "com.tvbox.app.doorbell.RECONNECT"
        const val ACTION_TEST = "com.tvbox.app.doorbell.TEST"
        const val ACTION_STOP = "com.tvbox.app.doorbell.STOP"
        const val EXTRA_TEST_PAYLOAD = "test_payload"
        private const val DEFAULT_TEST_PAYLOAD =
            "{\"event\":\"doorbell\",\"ts\":0,\"title\":\"门铃（测试）\",\"message\":\"有客人来了\",\"device\":\"本地测试\"}"
        private const val CHANNEL_STATUS = "doorbell_status"
        private const val CHANNEL_ALERT = "doorbell_alert"
        private const val NOTIF_ID_STATUS = 2026
        private const val NOTIF_ID_ALERT = 2027

        fun start(context: Context) {
            val ctx = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    ctx,
                    Intent(ctx, DoorbellService::class.java).setAction(ACTION_START),
                )
            }
        }

        fun reconnect(context: Context) {
            val ctx = context.applicationContext
            runCatching {
                ctx.startService(Intent(ctx, DoorbellService::class.java).setAction(ACTION_RECONNECT))
            }
        }

        /** 设置页「测试门铃」：本地跑一遍完整处理链路，不经过 broker。 */
        fun testNow(context: Context) {
            val ctx = context.applicationContext
            val payload = "{\"event\":\"doorbell\",\"ts\":0,\"title\":\"门铃（测试）\"," +
                "\"message\":\"有客人来了\",\"device\":\"本地测试\"}"
            runCatching {
                ContextCompat.startForegroundService(
                    ctx,
                    Intent(ctx, DoorbellService::class.java)
                        .setAction(ACTION_TEST)
                        .putExtra(EXTRA_TEST_PAYLOAD, payload),
                )
            }
        }

        /** 设置页「重新拉音频」：扔掉本地缓存，下次播报重新从 NAS 取。 */
        fun refreshAudio(context: Context) {
            val ctx = context.applicationContext
            runCatching { File(ctx.cacheDir, CACHE_AUDIO).delete() }
            runCatching {
                ContextCompat.startForegroundService(
                    ctx,
                    Intent(ctx, DoorbellService::class.java).setAction(ACTION_START),
                )
            }
        }
    }
}
