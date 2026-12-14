package com.tvbox.app.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 电视上看不到 logcat，出问题时只能靠屏幕上那几行。
 * 这里把所有请求的 状态码 / 耗时 / 异常 记在内存里，用户点一下就能整份传上来。
 */
object DiagLog {

    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(message: String) {
        lines.addLast("${timeFormat.format(Date())} $message")
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() = lines.clear()

    @Synchronized
    fun size(): Int = lines.size
}
