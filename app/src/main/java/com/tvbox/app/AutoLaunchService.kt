package com.tvbox.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent

/**
 * 一个无障碍服务，两个互不干扰的职责。
 *
 * 1) 开机自动进入 YONO TV。
 *    为什么不用默认桌面：改成默认桌面会连带把小米首页替换掉，按 Home 键回不来，
 *    用户没法再用小米自己的内容。用无障碍只在「开机那一小段时间」里帮一次忙：
 *     - 服务随开机自启（无障碍服务由系统拉起，不受电视管家自启动白名单限制）；
 *     - 只在服务连接后 90 秒内、且前台是小桌面时才拉起主界面；
 *     - 之后按 Home 回小米首页不会再被抢回 YONO TV，开关一关立即恢复原样。
 *    关键细节：开机时系统桌面可能先于本服务出现，等不到新的窗口事件，
 *    所以在开机 5 分钟内会主动触发一次 HOME 动作，把桌面窗口事件"逼"出来再判断。
 *
 * 2) 电视助手的前台应用识别 + 按需截屏（原独立 App 的功能，已合并进来）。
 *    用无障碍的 takeScreenshot 而不是 MediaProjection：后者每次重启都要在电视上
 *    弹授权框、还得用遥控器点一次；无障碍只需在设置里开一次（Android 11+）。
 *    这两块能力解耦：把「开机自动进入」关掉，截图照常可用。
 */
class AutoLaunchService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var connectedAtMs = 0L
    private var launched = false

    private val homeNudge = Runnable {
        // 只是回到桌面，不会产生副作用：若已经在桌面则等于什么都没发生，
        // 但系统会因此再发一次窗口事件，让我们有机会判断并拉起 App。
        runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        connectedAtMs = SystemClock.elapsedRealtime()
        launched = false
        Log.i(TAG, "service connected")
        // 不管「开机自动进入」开不开，电视助手都可能要用截图能力
        runCatching { com.tvbox.app.tvagent.TvAgentService.startIfEnabled(applicationContext) }
        if (!autoLaunchEnabled(this)) return
        // 只在「刚开机」的场景做这次 HOME 推动，避免服务被系统重启时打扰正在看电视的人
        if (SystemClock.elapsedRealtime() < 5 * 60_000L) {
            mainHandler.removeCallbacks(homeNudge)
            mainHandler.postDelayed(homeNudge, 4_000L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        // —— 电视助手：先记下当前前台应用（纯内存，不受任何开关影响） ——
        // 这里不过滤自家包名：面板要显示的"电视现在在干什么"，正在看 YONO TV 也是有效信息。
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty()) {
            currentPackage = pkg
            val label = event.contentDescription?.toString().orEmpty()
            if (label.isNotEmpty()) currentLabel = label
        }
        // 上报服务若被系统清掉，窗口事件是唯一还能碰到的时机，顺手补拉（20 秒节流）
        if (!com.tvbox.app.tvagent.TvAgentService.alive) {
            ensureAgent("event")
        }

        // —— 开机自动进入（跟电视助手互不影响） ——
        if (launched) return
        if (!autoLaunchEnabled(this)) return
        if (SystemClock.elapsedRealtime() - connectedAtMs > WINDOW_MS) return
        if (pkg.isEmpty()) return
        if (pkg == packageName) {
            // 已经在自家界面上，说明不用再拉
            launched = true
            return
        }
        if (!isHomePackage(pkg)) return
        launched = true
        Log.i(TAG, "home detected ($pkg), launching")
        WakeLaunch.launch(this, "accessibility")
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacks(homeNudge)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun isHomePackage(pkg: String): Boolean {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?: return false
        return resolved.activityInfo?.packageName == pkg
    }

    /** 拉起电视助手上报服务，20 秒内只试一次，避免窗口事件频繁触发 */
    private fun ensureAgent(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastStartTry < 20_000L) return
        lastStartTry = now
        runCatching {
            com.tvbox.app.tvagent.TvAgentService.startIfEnabled(applicationContext)
            Log.i(TAG, "start tvagent ($reason)")
        }
    }

    // ---------------- 给电视助手用的能力 ----------------

    /**
     * 当前前台包名：优先读活动窗口（比事件缓存准，事件漏掉时也能拿到），
     * 拿不到再退回最近一次窗口事件。
     */
    fun foregroundPackage(): String {
        try {
            val p = rootInActiveWindow?.packageName?.toString().orEmpty()
            if (p.isNotEmpty()) return p
        } catch (_: Throwable) {
        }
        return currentPackage.orEmpty()
    }

    /** 抓一张当前屏幕，失败回调 null。 */
    fun grabScreen(onResult: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var bmp: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                            bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        } catch (e: Throwable) {
                            Log.w(TAG, "wrap fail: ${e.message}")
                        } finally {
                            try {
                                result.hardwareBuffer.close()
                            } catch (_: Throwable) {
                            }
                        }
                        onResult(bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "takeScreenshot fail code=$errorCode")
                        onResult(null)
                    }
                },
            )
        } catch (e: Throwable) {
            Log.w(TAG, "takeScreenshot throw: ${e.message}")
            onResult(null)
        }
    }

    companion object {
        private const val TAG = "YonoAutoLaunch"

        /** 服务连接后多久之内允许自动拉起。 */
        private const val WINDOW_MS = 90_000L

        /** 设置页与系统无障碍列表里都用这个组件名判断是否已授权。 */
        const val COMPONENT = "com.yunuo.tv/com.tvbox.app.AutoLaunchService"

        /** 上次尝试拉起电视助手的时刻，做节流用 */
        @Volatile
        private var lastStartTry = 0L

        /** 当前前台应用（电视助手读取，只在内存里） */
        @Volatile
        var currentPackage: String? = null
            private set

        @Volatile
        var currentLabel: String? = null
            private set

        @Volatile
        var instance: AutoLaunchService? = null
            private set

        fun isReady(): Boolean = instance != null

        fun autoLaunchEnabled(context: Context): Boolean = runCatching {
            context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                .getBoolean("auto_launch_on_boot", true)
        }.getOrDefault(false)

        /** 是否已在系统的无障碍服务里被允许（用于设置页显示状态）。 */
        fun isAccessibilityGranted(context: Context): Boolean {
            val raw = runCatching {
                android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            return raw.split(':').any {
                it.equals(COMPONENT, ignoreCase = true) ||
                    it.endsWith("com.tvbox.app.AutoLaunchService")
            }
        }
    }
}