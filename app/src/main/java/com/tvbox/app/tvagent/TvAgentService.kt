package com.tvbox.app.tvagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import com.tvbox.app.AutoLaunchService
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 电视助手：每 60 秒把电视状态 + 一张当前画面报给家里的 NAS 面板。
 *
 * 原来这是一个独立 App（com.yunuo.tvagent），现在合并进 YONO TV：
 *  - 少一个包，就少一处被小米电视管家在息屏时 force-stop 的地方；
 *  - 用户开机点开 YONO TV，这个服务随之启动，面板立刻有数据；
 *  - 设置里「电视助手」开关控制，默认打开，关掉就 stopSelf。
 *
 * 全部数据都在本机采集、只发内网 NAS，不经过任何第三方。
 */
class TvAgentService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler

    private val tick = object : Runnable {
        override fun run() {
            // 开关关掉就地停服，不等下一次开机
            if (!TvAgentConfig.enabled(this@TvAgentService)) {
                Log.i(TAG, "disabled by setting, stopping")
                stopSelf()
                return
            }
            try {
                doOnce()
            } catch (e: Throwable) {
                Log.w(TAG, "tick error: ${e.message}")
            }
            handler.postDelayed(this, TvAgentConfig.REPORT_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        alive = true
        createChannel()
        startForegroundCompat()
        thread = HandlerThread("tvagent-worker")
        thread.start()
        handler = Handler(thread.looper)
        handler.post(tick)
        Log.i(TAG, "service started, host=${TvAgentConfig.host(this)}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
        } catch (_: Throwable) {
        }
        Log.i(TAG, "service destroyed")
        alive = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 采集与上报 ----------------

    private fun doOnce() {
        val host = TvAgentConfig.host(this)
        val json = collectState()

        val report = TvAgentNet.post(
            host,
            TvAgentConfig.REPORT_PATH,
            "application/json; charset=utf-8",
            json.toString().toByteArray(Charsets.UTF_8),
        )
        TvAgentConfig.setLastResult(
            this,
            "${stamp()} 上报 ${if (report.ok) "成功" else "失败"} · ${report.detail}",
        )
        if (!report.ok) Log.w(TAG, "report fail: ${report.detail}")

        // 截图：屏幕灭了就跳过，省电也省流量
        if (json.optBoolean("awake", true)) {
            val shot = grabOnce()
            if (shot == null) {
                TvAgentConfig.setLastShotResult(this, "${stamp()} 截图跳过（无障碍未就绪或屏幕不可截）")
            } else {
                val bytes = TvAgentNet.toBytes(shot, Bitmap.CompressFormat.JPEG, 72)
                shot.recycle()
                val r = TvAgentNet.post(host, TvAgentConfig.SHOT_PATH, "image/jpeg", bytes, 20_000)
                TvAgentConfig.setLastShotResult(
                    this,
                    "${stamp()} 截图 ${bytes.size / 1024}KB ${if (r.ok) "上传成功" else "失败 " + r.detail}",
                )
            }
        }
    }

    private fun collectState(): JSONObject {
        val j = JSONObject()
        j.put("agent", AGENT_VERSION)
        j.put("ts", System.currentTimeMillis() / 1000)
        j.put("time", stamp())

        // 机型
        j.put("model", Build.MODEL ?: "")
        j.put("brand", Build.BRAND ?: "")
        j.put("device", Build.DEVICE ?: "")
        j.put("android", Build.VERSION.RELEASE ?: "")
        j.put("sdk", Build.VERSION.SDK_INT)

        // 分辨率 / 刷新率
        try {
            val dm = getSystemService(DisplayManager::class.java)
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
            val mode = display?.mode
            if (mode != null) {
                j.put("res", "${mode.physicalWidth}x${mode.physicalHeight}")
                j.put("fps", Math.round(mode.refreshRate))
            } else if (display != null) {
                val metrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
                j.put("res", "${metrics.widthPixels}x${metrics.heightPixels}")
            }
        } catch (_: Throwable) {
            j.put("res", "")
        }

        // 亮屏 / 音量 / 亮度
        try {
            val pm = getSystemService(PowerManager::class.java)
            j.put("awake", pm.isInteractive)
        } catch (_: Throwable) {
            j.put("awake", true)
        }
        try {
            val am = getSystemService(AudioManager::class.java)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            j.put("vol", "$cur/$max")
            j.put("vol_pct", if (max > 0) cur * 100 / max else 0)
            j.put("muted", am.isStreamMute(AudioManager.STREAM_MUSIC))
        } catch (_: Throwable) {
            j.put("vol", "")
        }
        try {
            val bright = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            j.put("bright", bright)
        } catch (_: Throwable) {
            j.put("bright", -1)
        }

        // 运行时长 / IP
        j.put("uptime_s", SystemClock.elapsedRealtime() / 1000)
        j.put("ip", localIp())

        // 前台应用（来自无障碍服务，和「开机自动进入」共用同一个服务）
        val acc = AutoLaunchService.instance
        j.put("acc", acc != null)
        j.put("shot_ready", acc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        j.put("package", acc?.foregroundPackage().orEmpty())
        j.put("label", AutoLaunchService.currentLabel.orEmpty())
        return j
    }

    private fun grabOnce(): Bitmap? {
        val acc = AutoLaunchService.instance ?: return null
        val latch = CountDownLatch(1)
        var bmp: Bitmap? = null
        acc.grabScreen { b ->
            bmp = b
            latch.countDown()
        }
        latch.await(8, TimeUnit.SECONDS)
        return bmp
    }

    private fun localIp(): String {
        try {
            val list = NetworkInterface.getNetworkInterfaces()
            while (list.hasMoreElements()) {
                val nif = list.nextElement()
                if (nif.isLoopback || !nif.isUp) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    private fun stamp(): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
            .format(java.util.Date())

    // ---------------- 前台通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "电视助手", NotificationManager.IMPORTANCE_MIN)
            ch.setShowBadge(false)
            ch.lockscreenVisibility = Notification.VISIBILITY_SECRET
            nm.createNotificationChannel(ch)
        }
    }

    private fun startForegroundCompat() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder.setContentTitle("电视助手运行中")
            .setContentText("每分钟上报电视状态到 NAS")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
        return builder.build()
    }

    companion object {
        private const val TAG = "YonoTvAgent"
        private const val CHANNEL_ID = "tvagent"
        private const val NOTIF_ID = 1001

        /** 上报服务是否活着；无障碍服务靠它判断需不需要补拉一次 */
        @Volatile
        var alive: Boolean = false
            private set

        const val ACTION_STOP = "com.yunuo.tv.STOP_TVAGENT"

        /** 上报里带的身份前缀，面板靠它区分"这是 YONO TV 内嵌的电视助手"。 */
        const val AGENT_VERSION = "yono-1.9.18"

        fun start(ctx: Context) {
            val i = Intent(ctx, TvAgentService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i)
                } else {
                    ctx.startService(i)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "start fail: ${e.message}")
            }
        }

        /** 开关打开才起服务；所有调用点统一走这个。 */
        fun startIfEnabled(ctx: Context) {
            if (!TvAgentConfig.enabled(ctx)) return
            start(ctx)
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, TvAgentService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(i) }
        }
    }
}