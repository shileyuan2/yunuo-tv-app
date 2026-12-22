package com.tvbox.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 全局图片加载器。
 *
 * 豆瓣的剧照 CDN（img1/2/3.doubanio.com）有防盗链：不带 Referer 一律返回 403，
 * 表现就是「全网推荐」里整屏海报全是黑的。这里统一补上 Referer 和一个正常的 UA，
 * 顺带把常见采集站的图片也带上 Referer，避免别的源也出空图。
 */
class TvBoxApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        instance = this
        installCrashRecorder()
        WakeLaunch.installScreenWatcher(this)
        // 开机就把首页/全网推荐的快照读进内存，点进去那一刻是零 IO
        runCatching { com.tvbox.app.data.HomeSnapshotStore.warm() }
        runCatching { com.tvbox.app.data.NetPicksSnapshotStore.warm() }
        // 一句话速览/弃剧判断的缓存要落盘，否则每次重启都重新烧 token
        runCatching { com.tvbox.app.data.AiMetaBrief.init(this) }
        // 片库缓存：本地磁盘 + 家里 NAS 共享目录，切源时直接读，不再等网络
        runCatching { com.tvbox.app.data.SiteCache.init(this) }
        // 已落盘分片的线路索引（续播要认回当初播的那条线，否则缓存命中不了）
        runCatching { com.tvbox.app.data.MediaCachePins.init(this) }
    }

    /**
     * 把未捕获异常先写进 CrashLog 再交给系统处理。
     * 电视上闪退没有 logcat，有了这份遗言，设置里的「上传诊断」就能带上来。
     */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { com.tvbox.app.data.CrashLog.record(throwable) }
            previous?.uncaughtException(thread, throwable) ?: kotlin.system.exitProcess(2)
        }
    }

    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val origin = chain.request()
                val host = origin.url.host.lowercase()
                val builder: Request.Builder = origin.newBuilder()
                when {
                    host.endsWith("doubanio.com") || host.endsWith("douban.com") -> builder
                        .header("User-Agent", BROWSER_UA)
                        .header("Referer", "https://movie.douban.com/")

                    else -> builder.header("User-Agent", BROWSER_UA)
                }
                chain.proceed(builder.build())
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(true)
            .build()
    }

    companion object {
        /** 有些地方（比如抖音直播的「最近看过」）只需要一个 context 存小数据。 */
        lateinit var instance: TvBoxApplication
            private set

        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; MiTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
