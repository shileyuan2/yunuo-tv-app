package com.tvbox.app.tvagent

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 极简 HTTP 客户端（原电视助手里的同一份实现）。
 * 故意不引 OkHttp：这里只有两条请求、一分钟一次，越少依赖越不容易被系统清理。
 */
internal object TvAgentNet {

    data class Result(val ok: Boolean, val detail: String)

    fun post(
        host: String,
        path: String,
        contentType: String,
        body: ByteArray,
        timeoutMs: Int = 10_000,
    ): Result {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://$host$path")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", contentType)
                setRequestProperty("User-Agent", "YONOTV-TVAgent/2.0")
                setFixedLengthStreamingMode(body.size)
            }
            conn.outputStream.use { out ->
                out.write(body)
                out.flush()
            }
            val code = conn.responseCode
            val text = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }?.take(200).orEmpty()
            } catch (_: Throwable) {
                ""
            }
            Result(code in 200..299, "HTTP $code $text")
        } catch (e: Throwable) {
            Result(false, e.javaClass.simpleName + ": " + (e.message ?: ""))
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    fun toBytes(
        bmp: android.graphics.Bitmap,
        format: android.graphics.Bitmap.CompressFormat,
        quality: Int,
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        bmp.compress(format, quality, bos)
        return bos.toByteArray()
    }
}