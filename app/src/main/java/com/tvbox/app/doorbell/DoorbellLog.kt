package com.tvbox.app.doorbell

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 门铃链路的小日志。
 *
 * 电视上没法随时 adb logcat（5555 平时是关的），所以除了 Logcat 之外，
 * 同时往 filesDir/doorbell.log 追加几行，设置页「最近日志」直接把最后两行显示出来。
 * 这样现场出问题时，用户不用接电脑就能告诉我们断在 messageArrived / 解析 / 去重 / 播放 哪一步。
 */
object DoorbellLog {

    private const val TAG = "DoorbellService"
    private const val FILE_NAME = "doorbell.log"
    private const val MAX_LINES = 300
    private const val MAX_DISPLAY = 200

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
    private val lock = Any()

    fun d(context: Context?, message: String) {
        Log.d(TAG, message)
        append(context, "D", message)
    }

    fun w(context: Context?, message: String) {
        Log.w(TAG, message)
        append(context, "W", message)
    }

    /** 设置页用：返回最近 n 行，最新的在最后。 */
    fun tail(context: Context, n: Int = 3): String {
        val file = fileOf(context)
        if (!file.exists()) return "（暂无记录）"
        return runCatching {
            file.readLines().takeLast(n).map { line ->
                // 去掉过长 payload，只保留前 120 字符，免得设置页被撑爆
                if (line.length > MAX_DISPLAY) line.take(MAX_DISPLAY) + "…" else line
            }.joinToString("\n")
        }.getOrElse { "（读取失败）" }
    }

    private fun fileOf(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    private fun append(context: Context?, level: String, message: String) {
        if (context == null) return
        val line = "${stamp.format(Date())} $level $message\n"
        synchronized(lock) {
            runCatching {
                val file = fileOf(context)
                file.appendText(line)
                // 粗放瘦身：超过上限就把前半截删掉，不至于把电视存储写满
                if (file.length() > 64 * 1024) {
                    val kept = file.readLines().takeLast(MAX_LINES)
                    file.writeText(kept.joinToString("\n", postfix = "\n"))
                }
            }
        }
    }
}
