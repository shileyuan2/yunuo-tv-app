package com.tvbox.app.data

import android.content.Context
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File

 /**
 * 播放分片的磁盘缓存（全进程单例）。
 *
 * 为什么加：HLS 每看一秒都要现下分片，而 ExoPlayer 默认只在内存里攒 30~90 秒。
 * 回拖、重试、重看同一集、以及“换软解重建播放器”这些动作，过去全都等于重新下一遍。
 * 影视仓那种“秒开、不卡”的另一半就在这：分片落到磁盘，下次直接从本地读。
 *
 * 上限 2GB，按最近最少使用淘汰；目录放 filesDir（cacheDir 会被系统清掉）。
 */
object MediaCache {
    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    @Volatile
    private var instance: SimpleCache? = null

    fun get(context: Context): SimpleCache {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: run {
                val dir = File(context.filesDir, "media_cache")
                val evictor: CacheEvictor = LeastRecentlyUsedCacheEvictor(MAX_BYTES)
                val created = SimpleCache(
                    dir,
                    evictor,
                    StandaloneDatabaseProvider(context.applicationContext),
                )
                instance = created
                created
            }
        }
    }

    /** 当前占用字节数，用于界面/日志展示。 */
    fun sizeBytes(): Long {
        val c = instance ?: return 0L
        return try {
            c.cacheSpace
        } catch (t: Throwable) {
            0L
        }
    }
}
