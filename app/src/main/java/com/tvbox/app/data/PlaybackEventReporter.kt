package com.tvbox.app.data

import android.util.Log
import com.tvbox.app.domain.WatchHistoryItem
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 个人观看时间线上报：把「打开 App / 开始看某剧第几集 / 换集 / 退出播放」发给家里 NAS。
 *
 * NAS 8091 的 POST /events 负责落库（仅局域网可写），存档 30 天，面板上展示。
 * 全程静默：网络不通或 NAS 关机时只记一行日志，绝不影响正常播放。
 */
object PlaybackEventReporter {
    private const val TAG = "YonoTvLog"
    private const val URL = "http://192.168.1.105:8091/events"
    private const val TOKEN = "yono-cache-2026"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .writeTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "yono-tvlog").apply { isDaemon = true }
    }

    @Volatile
    private var lastAppOpenAt = 0L

    /** App 回到前台（60 秒内只报一次）。 */
    fun reportAppOpen() {
        val now = System.currentTimeMillis()
        if (now - lastAppOpenAt < 60_000L) return
        lastAppOpenAt = now
        val o = JSONObject()
            .put("type", "app_open")
            .put("ts", now)
        send(o)
    }

    /** 开始看 / 换集。 */
    fun reportPlayStart(item: WatchHistoryItem, episodeChanged: Boolean) {
        val o = JSONObject()
            .put("type", if (episodeChanged) "episode_change" else "play_start")
            .put("ts", System.currentTimeMillis())
            .put("title", item.movieName)
            .put("movie_id", item.movieId)
            .put("episode", item.episodeIndex)
            .put("episode_title", item.episodeTitle)
            .put("position_ms", item.positionMs)
            .put("duration_ms", item.durationMs)
            .put("type_name", item.typeName)
            .put("api_line", item.apiLineName)
        send(o)
    }

    /** 退出播放（带最后看到的进度）。 */
    fun reportPlayExit(item: WatchHistoryItem?) {
        if (item == null) return
        val o = JSONObject()
            .put("type", "play_exit")
            .put("ts", System.currentTimeMillis())
            .put("title", item.movieName)
            .put("movie_id", item.movieId)
            .put("episode", item.episodeIndex)
            .put("episode_title", item.episodeTitle)
            .put("position_ms", item.positionMs)
            .put("duration_ms", item.durationMs)
            .put("type_name", item.typeName)
            .put("api_line", item.apiLineName)
        send(o)
    }

    private fun send(o: JSONObject) {
        val body = o.toString().toByteArray(Charsets.UTF_8)
        executor.execute {
            runCatching {
                val req = Request.Builder()
                    .url(URL)
                    .header("X-Yono-Token", TOKEN)
                    .post(body.toRequestBody(JSON))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) Log.w(TAG, "report failed http=" + resp.code)
                }
            }.onFailure { Log.w(TAG, "report failed: " + it.message) }
        }
    }
}