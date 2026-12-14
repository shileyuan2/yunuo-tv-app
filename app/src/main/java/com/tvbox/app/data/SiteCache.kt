package com.tvbox.app.data

import android.content.Context
import android.util.Log
import com.tvbox.app.domain.ApiLine
import com.tvbox.app.domain.Movie
import com.tvbox.app.domain.PagedMovies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 片库缓存（分类 / 列表 / 详情）。
 *
 * 四层结构：
 *  1. 电视内存（MovieRepository 里的 TimedLruCache，最快）
 *  2. 电视本地磁盘 filesDir/site_cache/<siteKey>/<key>.json（毫秒级）
 *  3. 电视本地"整类快照"：snap:<线路>:<类型> 一个文件装下该分类已缓存的全部页
 *  4. 家里 NAS 的共享目录（多台设备共用、永久保存 30 天）
 *
 * NAS 读走 8090 静态服务（GET），写走 8091 受限服务（PUT + X-Yono-Token）。
 * 局域网地址优先、公网 DDNS 兜底：8091 只允许局域网写，公网写必然 403，放前面只会白等一次往返。
 * NAS 不可达时全部操作静默跳过，不影响正常联网取数据。
 */
object SiteCache {
    private const val TAG = "SiteCache"

    /** 列表/分类缓存有效 24 小时（今天看过的片库，明天打开还是直读本地） */
    const val STALE_LIST_MS = 24L * 60 * 60 * 1000

    /** 详情带播放地址，地址会过期，保守用 6 小时 */
    const val STALE_DETAIL_MS = 6L * 60 * 60 * 1000

    private const val NAS_READ_BASE_LAN = "http://192.168.1.105:8090/yunuo/cache"
    private const val NAS_READ_BASE = "http://2kh4790031.wicp.vip:8090/yunuo/cache"
    private const val NAS_WRITE_BASE_LAN = "http://192.168.1.105:8091/cache"
    private const val NAS_WRITE_BASE = "http://2kh4790031.wicp.vip:8091/cache"
    private const val NAS_TOKEN = "yono-cache-2026"
    private const val KEEP_DAYS = 30L

    /** 一个整类快照最多保留多少页，防无限增长 */
    private const val MAX_SNAPSHOT_PAGES = 30

    /** 同一分类快照上传 NAS 的最小间隔，避免边翻页边反复传大文件 */
    private const val SNAPSHOT_UPLOAD_GAP_MS = 90_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val lastSnapshotUpload = mutableMapOf<String, Long>()
    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    private val jsonMedia = "application/json".toMediaType()

    @Volatile private var root: File? = null

    /** 磁盘上一条缓存的壳，updatedAt 用来判断新旧、决定要不要去 NAS 取新版本。 */
    @Serializable
    private class Envelope(val updatedAt: Long, val payload: JsonElement)

    /** 整类快照里的一页 */
    @Serializable
    data class PageSlot(val page: Int, val movies: List<Movie>)

    /** 整类快照本体：一个分类已缓存的所有页，一次请求全拿到 */
    @Serializable
    data class Snapshot(
        val pageCount: Int = 0,
        val total: Int = 0,
        val apiLine: ApiLine,
        val pages: List<PageSlot> = emptyList(),
    )

    data class Hit<T>(val value: T, val updatedAtMs: Long) {
        fun isStale(nowMs: Long, staleMs: Long = STALE_LIST_MS): Boolean = nowMs - updatedAtMs > staleMs
    }

    /** 从整类快照里取到的一页 */
    data class SnapshotPage(
        val movies: List<Movie>,
        val pageCount: Int,
        val total: Int,
        val apiLine: ApiLine,
        val updatedAtMs: Long,
    ) {
        fun isStale(nowMs: Long, staleMs: Long = STALE_LIST_MS): Boolean = nowMs - updatedAtMs > staleMs
    }

    val isReady: Boolean get() = root != null

    fun init(context: Context) {
        if (root != null) return
        root = File(context.filesDir, "site_cache").also { it.mkdirs() }
        scope.launch { pruneLocal() }
    }

    /**
     * 读缓存：本地有就直接给；本地没有或已经过期太久，去 NAS 找，NAS 有更新的版本就用 NAS 的。
     * 返回 null 表示这条数据真的没有，调用方回源。
     */
    suspend fun <T> read(
        siteKey: String,
        key: String,
        serializer: KSerializer<T>,
        staleMs: Long = STALE_LIST_MS,
    ): Hit<T>? {
        val base = root ?: return null
        val file = fileOf(base, siteKey, key)
        val now = System.currentTimeMillis()
        val cached = readFile(file, serializer)

        if (cached != null && !cached.isStale(now, staleMs)) return cached

        // 本地没有，或者已经过期：去 NAS 看看有没有更新的版本（内网优先）
        val nasHit = readNas(siteKey, key, serializer)
        if (nasHit != null && (cached == null || nasHit.updatedAtMs > cached.updatedAtMs)) {
            writeLocal(file, nasHit, serializer)
            return nasHit
        }
        return cached
    }

    /** 写缓存：先落本地（下一次切源立刻可用），再异步传 NAS。 */
    fun <T> write(siteKey: String, key: String, value: T, serializer: KSerializer<T>) {
        val base = root ?: return
        val file = fileOf(base, siteKey, key)
        val hit = Hit(value, System.currentTimeMillis())
        writeLocal(file, hit, serializer)
        val body = encodeBody(hit, serializer) ?: return
        scope.launch {
            uploadMutex.withLock { putNas(siteKey, key, body) }
        }
    }

    // ---------------- 整类快照 ----------------

    /**
     * 从整类快照里读某一页。顺序：本地快照 → NAS 快照（一次请求拿整个分类）。
     * 返回 null 表示这个分类还没有快照，调用方走单页缓存或回源。
     */
    suspend fun readSnapshotPage(
        siteKey: String,
        snapKey: String,
        page: Int,
        staleMs: Long = STALE_LIST_MS,
    ): SnapshotPage? {
        val base = root ?: return null
        val file = fileOf(base, siteKey, snapKey)
        val local = readFile(file, Snapshot.serializer())
        val nas = if (local == null) readNas(siteKey, snapKey, Snapshot.serializer()) else null
        val snap = when {
            local == null -> nas
            nas != null && nas.updatedAtMs > local.updatedAtMs -> nas
            else -> local
        } ?: return null
        if (local == null) writeLocal(file, snap, Snapshot.serializer())
        val slot = snap.value.pages.firstOrNull { it.page == page } ?: return null
        return SnapshotPage(
            movies = slot.movies,
            pageCount = snap.value.pageCount,
            total = snap.value.total,
            apiLine = snap.value.apiLine,
            updatedAtMs = snap.updatedAtMs,
        )
    }

    /**
     * 把刚取回来的这一页并进整类快照：本地立即更新，NAS 侧按分类节流上传。
     * 空页（0 条）不入快照，避免以后命中空数据。
     */
    fun mergeSnapshot(siteKey: String, snapKey: String, paged: PagedMovies) {
        val base = root ?: return
        if (paged.movies.isEmpty()) return
        scope.launch {
            snapshotMutex.withLock {
                val file = fileOf(base, siteKey, snapKey)
                val current = readFile(file, Snapshot.serializer())?.value
                val slot = PageSlot(paged.page.coerceAtLeast(1), paged.movies)
                val merged = (current?.pages?.filterNot { it.page == slot.page } ?: emptyList()) + slot
                val capped = merged.sortedBy { it.page }.take(MAX_SNAPSHOT_PAGES)
                val snap = Snapshot(
                    pageCount = maxOf(paged.pageCount, capped.size),
                    total = maxOf(paged.total, capped.sumOf { it.movies.size }),
                    apiLine = paged.apiLine,
                    pages = capped,
                )
                val now = System.currentTimeMillis()
                writeLocal(file, Hit(snap, now), Snapshot.serializer())
                val id = siteKey + "|" + snapKey
                val last = lastSnapshotUpload[id] ?: 0L
                if (now - last < SNAPSHOT_UPLOAD_GAP_MS) return@withLock
                lastSnapshotUpload[id] = now
                val body = encodeBody(Hit(snap, now), Snapshot.serializer()) ?: return@withLock
                uploadMutex.withLock { putNas(siteKey, snapKey, body) }
            }
        }
    }

    /** 本地超过 30 天的缓存清掉，NAS 那边由服务自己每小时清一次。 */
    fun pruneLocal() {
        val base = root ?: return
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24 * 60 * 60 * 1000L
        runCatching {
            base.walkTopDown().filter { it.isFile }.forEach { f ->
                if (f.lastModified() < cutoff) f.delete()
            }
            base.walkBottomUp().filter { it.isDirectory && it != base && it.listFiles()?.isEmpty() == true }
                .forEach { it.delete() }
        }
    }

    // ---- 内部实现 ----

    private fun siteDir(base: File, siteKey: String): File =
        File(base, sha1(siteKey).take(16))

    private fun fileOf(base: File, siteKey: String, key: String): File =
        File(siteDir(base, siteKey), sha1(key).take(32) + ".json")

    private fun <T> readFile(file: File, serializer: KSerializer<T>): Hit<T>? {
        if (!file.isFile) return null
        return runCatching {
            val text = file.readText()
            decode(text, serializer)
        }.onFailure { Log.w(TAG, "本地缓存解析失败 ${file.name}: ${it.message}") }.getOrNull()
    }

    private fun <T> writeLocal(file: File, hit: Hit<T>, serializer: KSerializer<T>) {
        val body = encodeBody(hit, serializer) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(body)
        }.onFailure { Log.w(TAG, "写本地缓存失败 ${file.name}: ${it.message}") }
    }

    private fun <T> encodeBody(hit: Hit<T>, serializer: KSerializer<T>): String? =
        runCatching {
            val env = Envelope(hit.updatedAtMs, json.encodeToJsonElement(serializer, hit.value))
            json.encodeToString(Envelope.serializer(), env)
        }.onFailure { Log.w(TAG, "缓存序列化失败: ${it.message}") }.getOrNull()

    private fun <T> decode(text: String, serializer: KSerializer<T>): Hit<T>? =
        runCatching {
            val env = json.decodeFromString(Envelope.serializer(), text)
            Hit(json.decodeFromJsonElement(serializer, env.payload), env.updatedAt)
        }.getOrNull()

    private suspend fun <T> readNas(siteKey: String, key: String, serializer: KSerializer<T>): Hit<T>? {
        val path = "/${sha1(siteKey).take(16)}/${sha1(key).take(32)}.json"
        for (base in listOf(NAS_READ_BASE_LAN, NAS_READ_BASE)) {
            val hit = runCatching {
                val request = Request.Builder().url(base + path).get().build()
                http.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string() ?: return@use null
                    decode(text, serializer)
                }
            }.getOrNull()
            if (hit != null) return hit
        }
        return null
    }

    private fun putNas(siteKey: String, key: String, body: String) {
        val path = "/${sha1(siteKey).take(16)}/${sha1(key).take(32)}.json"
        var lastMsg = ""
        for (base in listOf(NAS_WRITE_BASE_LAN, NAS_WRITE_BASE)) {
            val done = runCatching {
                val request = Request.Builder()
                    .url(base + path)
                    .header("X-Yono-Token", NAS_TOKEN)
                    .put(body.toRequestBody(jsonMedia))
                    .build()
                http.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) return@use true
                    lastMsg = "NAS 上传失败 ${resp.code} ${base + path}"
                    false
                }
            }.getOrDefault(false)
            if (done) return
        }
        if (lastMsg.isNotEmpty()) Log.w(TAG, lastMsg) else Log.w(TAG, "NAS 上传异常（内网与域名均不可达）")
    }

    private fun sha1(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
