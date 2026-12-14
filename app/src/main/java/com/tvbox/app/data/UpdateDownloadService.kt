package com.tvbox.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.tvbox.app.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal data class AppDownloadStatus(
    val received: Long = 0,
    val total: Long = 0,
    val complete: Boolean = false,
    val error: String? = null,
)

/** Fallback for devices whose ROM has removed or disabled DownloadProvider. */
class UpdateDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var activePath: String? = null
    private var activeStartId = 0
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val path = intent?.getStringExtra("path")
        val url = intent?.getStringExtra("url")
        if (path == null || url == null) { stopSelf(startId); return START_NOT_STICKY }
        if (activePath == path && job?.isActive == true) return START_REDELIVER_INTENT
        job?.cancel()
        activePath = path
        activeStartId = startId
        val size = intent.getLongExtra("size", 0)
        val sha = intent.getStringExtra("sha").orEmpty()
        states[path] = AppDownloadStatus(total = size)
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "应用更新下载", NotificationManager.IMPORTANCE_LOW))
            startForeground(NOTIFICATION_ID, notification(0, size))
        } catch (error: Exception) {
            Log.e("TVBoxUpdate", "Unable to start foreground download", error)
            states[path] = AppDownloadStatus(error = "无法启动后台下载，请回到应用后重试")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        job = scope.launch {
            try {
                val target = File(path)
                if (!target.isFile || runCatching { verifyUpdateApk(target, size, sha) }.isFailure) {
                    val partial = File("$path.part")
                    val directory = target.parentFile ?: throw IOException("下载目录不可用")
                    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建下载目录")
                    // 优先 4 段并发：CDN 与镜像通常支持 Range，单线程 250KB/s 的线
                    // 并发后能到 1MB/s 上下，5MB 的包从 20 秒压到 5 秒左右。
                    var ok = false
                    if (size > 0) {
                        ok = runCatching { downloadParallel(url, partial, size, path) }
                            .onFailure { Log.w("TVBoxUpdate", "parallel failed, fallback: ${it.message}") }
                            .getOrDefault(false)
                    }
                    if (!ok) {
                        partial.delete()
                        downloadSingle(url, partial, path, size)
                    }
                    verifyUpdateApk(partial, size, sha)
                    if (!partial.renameTo(target)) throw IOException("无法保存已下载的安装包")
                }
                states[path] = AppDownloadStatus(target.length(), target.length(), complete = true)
                Log.i("TVBoxUpdate", "download completed and verified")
            } catch (cancelled: CancellationException) {
                if (states[path]?.error == null) states[path] = AppDownloadStatus(error = "下载已中断，请重试")
                throw cancelled
            } catch (error: Exception) {
                Log.e("TVBoxUpdate", "Fallback download failed", error)
                states[path] = AppDownloadStatus(error = error.message ?: "更新下载失败，请重试")
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (activeStartId == startId) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_REDELIVER_INTENT
    }


    /** 4 段并发下载；服务器不支持 Range 或任何一段失败就返回 false，由调用方回退单线程。 */
    private suspend fun downloadParallel(url: String, partial: File, total: Long, path: String): Boolean =
        coroutineScope {
            val segments = 4
            val segSize = (total + segments - 1) / segments
            val raf = java.io.RandomAccessFile(partial, "rw")
            try {
                raf.setLength(total)
                val received = java.util.concurrent.atomic.AtomicLong(0)
                val lastNotify = java.util.concurrent.atomic.AtomicLong(0)
                (0 until segments).map { index ->
                    async {
                        val start = index * segSize
                        val end = minOf(total - 1, start + segSize - 1)
                        if (start > end) return@async
                        val request = Request.Builder().url(url)
                            .header("User-Agent", "TVBox-Android")
                            .header("Range", "bytes=$start-$end")
                            .build()
                        client.newCall(request).execute().use { response ->
                            if (response.code != 206) throw IOException("分段下载不支持：HTTP ${response.code}")
                            response.body.byteStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var pos = start
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    synchronized(raf) {
                                        raf.seek(pos)
                                        raf.write(buffer, 0, count)
                                    }
                                    pos += count
                                    val now = received.addAndGet(count.toLong())
                                    states[path] = AppDownloadStatus(now, total)
                                    val clock = android.os.SystemClock.elapsedRealtime()
                                    if (clock - lastNotify.get() >= 1_000 &&
                                        lastNotify.compareAndSet(lastNotify.get(), clock)
                                    ) {
                                        runCatching {
                                            getSystemService(NotificationManager::class.java)
                                                .notify(NOTIFICATION_ID, notification(now, total))
                                        }
                                    }
                                }
                                if (pos != end + 1) throw IOException("分段长度不符")
                            }
                        }
                    }
                }.awaitAll()
                true
            } finally {
                runCatching { raf.close() }
            }
        }

    /** 单线程兜底，协议最保守。 */
    private fun downloadSingle(url: String, partial: File, path: String, size: Long) {
        val request = Request.Builder().url(url).header("User-Agent", "TVBox-Android").build()
        val call = client.newCall(request)
        call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("更新下载失败：HTTP ${response.code}")
            val total = response.body.contentLength().takeIf { it > 0 } ?: size
            var received = 0L
            var notifiedAt = 0L
            response.body.byteStream().use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        states[path] = AppDownloadStatus(received, total)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - notifiedAt >= 1_000) {
                            getSystemService(NotificationManager::class.java)
                                .notify(NOTIFICATION_ID, notification(received, total))
                            notifiedAt = now
                        }
                    }
                }
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activePath?.let { states[it] = AppDownloadStatus(error = "后台下载超时，请回到应用重试") }
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification(received: Long, total: Long): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val progress = if (total > 0) ((received * 100) / total).toInt().coerceIn(0, 99) else 0
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("TVBox 更新下载").setContentText(if (total > 0) "$progress%" else "正在下载")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, progress, total <= 0).build()
    }

    companion object {
        private const val CHANNEL = "tvbox_update_download"
        private const val NOTIFICATION_ID = 10311
        private val states = ConcurrentHashMap<String, AppDownloadStatus>()
        internal fun status(path: String): AppDownloadStatus? = states[path]
        internal fun start(context: Context, url: String, path: String, size: Long, sha: String) {
            states.remove(path)
            ContextCompat.startForegroundService(context, Intent(context, UpdateDownloadService::class.java)
                .putExtra("url", url).putExtra("path", path).putExtra("size", size).putExtra("sha", sha))
        }
    }
}
