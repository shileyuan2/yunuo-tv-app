package com.tvbox.app.data

import android.content.Context
import com.tvbox.app.TvBoxApplication
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 上次崩溃的遗言。
 *
 * 电视上闪退回桌面时，logcat 谁也拿不到，用户只能描述「按一下就退了」。
 * 这里把未捕获异常落到 SharedPreferences，下次在设置里点「上传诊断」会一并带上去。
 */
object CrashLog {
    private const val PREFS = "crash_log"
    private const val KEY = "last"

    private fun prefs() =
        TvBoxApplication.instance.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun record(throwable: Throwable) {
        runCatching {
            val text = buildString {
                append(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()))
                append(' ')
                append(throwable.javaClass.simpleName)
                append(": ")
                append(throwable.message)
                append('\n')
                append(throwable.stackTraceToString().take(4000))
            }
            prefs().edit().putString(KEY, text).apply()
        }
    }

    fun last(): String? = runCatching { prefs().getString(KEY, null) }.getOrNull()

    fun clear() {
        runCatching { prefs().edit().remove(KEY).apply() }
    }
}
