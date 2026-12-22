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
    /**
     * 总上限。原来给到 2GB，等于“看两部 1080P 电影就满”，机器长期背着一坨没用的数据。
     * 现在改成“只留退出点往后一小段”（见 pruneKeeping），单部片 20~40MB，
     * 256MB 足够同时保住最近七八部片的续播窗口；超了按时间先后（最久未用先走）淘汰。
     */
    private const val MAX_BYTES = 256L * 1024 * 1024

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

    /**
     * 退出播放时把缓存瘦身成“只剩退出点往后那一小段”。
     *
     * keep 就是要保住的分片 URL（见 MediaWindow）。其余全部删掉——因为那都是已经看过的，
     * 再留着只会白占空间、还拖慢机器。删完这部片通常只占 20~40MB。
     *
     * 必须等播放器 release 之后再调用，避免删掉正在读的分片。
     * 返回 (删除的片数, 释放的字节)。
     */
    fun pruneKeeping(keep: Collection<String>): Pair<Int, Long> {
        val c = instance ?: return 0 to 0L
        if (keep.isEmpty()) return 0 to 0L
        val keepSet = java.util.HashSet(keep)
        var removedCount = 0
        val before = sizeBytes()
        try {
            val all = c.keys.toList()
            for (key in all) {
                if (keepSet.contains(key)) continue
                c.removeResource(key)
                removedCount++
            }
        } catch (t: Throwable) {
            android.util.Log.d("YonoPlay", "CACHE_PRUNE_FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
        val freed = before - sizeBytes()
        val msg = "CACHE_PRUNE 保留${keepSet.size}片 清理${removedCount}片/${freed / 1024}KB 现占${sizeBytes() / 1024 / 1024}MB"
        android.util.Log.d("YonoPlay", msg)
        runCatching { DiagLog.add(msg) }
        return removedCount to freed
    }
}
