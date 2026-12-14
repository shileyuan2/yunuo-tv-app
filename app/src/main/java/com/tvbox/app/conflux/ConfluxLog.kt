package com.tvbox.app.conflux

/**
 * 扩展运行时的环形日志。手机上出问题时，用户可以直接在「扩展管理」里复制出来，
 * 不用连电脑抓 logcat。
 */
object ConfluxLog {
    private const val MAX_LINES = 300
    private val buffer = ArrayDeque<String>()

    @Synchronized
    fun add(line: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        buffer.addLast("$stamp $line")
        while (buffer.size > MAX_LINES) buffer.removeFirst()
    }

    @Synchronized
    fun dump(): String = buffer.joinToString("\n")

    @Synchronized
    fun clear() = buffer.clear()
}
