package com.tvbox.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机自启：收到 BOOT_COMPLETED（以及部分国产 ROM 的 QUICKBOOT_POWERON）就把主界面拉起来。
 *
 * 说明：
 * 1. Android 10 以后对"后台启动 Activity"有约束，部分 ROM 会静默拦掉；
 *    这里用 runCatching 兜住，拦掉也不会崩，只是不自动进应用。
 * 2. 小米电视还需要在 设置 → 应用 → 应用管理 → YONOTV → 自启动 里放行，
 *    否则广播收得到、界面起不来。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val bootActions = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
        )
        if (action !in bootActions) return
        WakeLaunch.launch(context, action)
        // 门铃播报要在开机后就把 MQTT 连接挂上，不能等用户手动点开 App
        runCatching {
            com.tvbox.app.doorbell.DoorbellConfig.install(context.applicationContext)
            com.tvbox.app.doorbell.DoorbellService.start(context.applicationContext)
        }
    }
}
