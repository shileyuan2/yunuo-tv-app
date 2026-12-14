package com.tvbox.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log

/**
 * 亮屏/唤醒自动拉起。
 *
 * 小米电视的「彻底关机」实际还是待机，冷启动广播永远发不出来，
 * 所以除了 BOOT_COMPLETED 之外，再监听亮屏与解锁：
 * 只要电视从待机被唤醒、屏幕亮起，就把主界面拉到前台。
 *
 * 应用已在前台时不重复拉起；4 秒内只执行一次，避免开机时多个广播叠加。
 */
object WakeLaunch {

    @Volatile
    var isForeground: Boolean = false

    private var lastLaunchAt: Long = 0L

    fun launch(context: Context, reason: String) {
        if (isForeground) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchAt < 4_000L) return
        lastLaunchAt = now
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }.onFailure { Log.w("TVBoxWake", "launch blocked($reason): ${it.message}") }
    }

    fun installScreenWatcher(app: TvBoxApplication) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            app.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent?) {
                        launch(context, intent?.action ?: "screen")
                    }
                },
                filter,
            )
        }.onFailure { Log.w("TVBoxWake", "watch install failed: ${it.message}") }
    }
}
