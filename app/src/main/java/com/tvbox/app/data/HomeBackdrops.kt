package com.tvbox.app.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 首页背景图的两个来源。
 *
 * 1. LOCAL：用户在「背景剧照库」里自己上传的那几张（老逻辑，存在 covers/ 目录）。
 * 2. ONLINE：仓库 backdrops/ 目录里的一批高清氛围剧照，App 只读清单、按需下载缓存，
 *    清单每 30 分钟拉一次，图轮换由首页按 10 秒一张播放。
 *
 * 说明：在线图不做实时流式播放，先落到本地缓存再解码，
 * 这样网络抖动时画面不会一闪一闪，也不至于每次都重新下载。
 */
object HomeBackdrops {

    private const val TAG = "YonoBackdrop"
    private const val PREFS = "home_backdrops"
    private const val KEY_MODE = "mode"
    private const val KEY_LAST_FETCH = "last_fetch_ms"
    private const val DIR_NAME = "backdrops_online"
    private const val META_FILE = "online_meta.json"

    const val MODE_LOCAL = "local"
    const val MODE_ONLINE = "online"

    /** 首页最多同时持在内存里的背景张数，再多电视解码扛不住。 */
    const val MAX_LOADED = 10
    /** 首页轮播间隔。 */
    const val ROTATE_INTERVAL_MS = 10_000L
    /** 在线清单的重新拉取间隔。 */
    const val REFRESH_INTERVAL_MS = 30 * 60 * 1000L
    /** 单张图小于这个字节数基本是错误页而不是图片。 */
    private const val MIN_IMAGE_BYTES = 20_000L

    /**
     * 清单地址，按顺序尝试。
     * 家里 NAS 放最前（内网直连最快、内容每天更新）；
     * 出门在外 NAS 不可达时自动退到 GitHub 直链 / jsDelivr / gh-proxy 镜像。
     * 注意：不要再放「固定短链的静态副本」——那种链接内容永不更新，
     * 一旦排在最前会把老清单一直命中，表现就是「好几天都是同一批图」。
     */
    private val MANIFEST_URLS = listOf(
        "http://2kh4790031.wicp.vip:8090/yunuo/backdrops/index.json",
        "http://192.168.1.105:8090/yunuo/backdrops/index.json",
        "https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/backdrops/index.json",
        "https://cdn.jsdelivr.net/gh/shileyuan2/yunuo-tv-app@main/backdrops/index.json",
        "https://gh-proxy.com/https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/backdrops/index.json",
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** 变更计数，供 Compose 观察。 */
    val revision = mutableIntStateOf(0)

    /** 手动刷新时给设置页看的实时状态：是否在拉取 + 上一次结果文案。 */
    val busy = mutableStateOf(false)
    val statusText = mutableStateOf("")

    @Serializable
    private data class ManifestImage(
        val file: String = "",
        val url: String = "",
        val mirrors: List<String> = emptyList(),
    )

    @Serializable
    private data class Manifest(
        val version: Int = 0,
        val updated: String = "",
        val images: List<ManifestImage> = emptyList(),
    )

    @Serializable
    private data class Meta(
        val version: Int = 0,
        val updated: String = "",
        val files: List<String> = emptyList(),
        val fetchedAt: Long = 0L,
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    // ---------------------------------------------------------------- 来源切换

    /** 当前使用的是哪个来源，默认本地（保证老用户升级后一切照旧）。 */
    fun mode(context: Context): String =
        prefs(context).getString(KEY_MODE, MODE_LOCAL) ?: MODE_LOCAL

    fun isOnline(context: Context): Boolean = mode(context) == MODE_ONLINE

    fun setMode(context: Context, mode: String) {
        if (mode != MODE_LOCAL && mode != MODE_ONLINE) return
        if (mode(context) == mode) return
        prefs(context).edit().putString(KEY_MODE, mode).apply()
        revision.intValue += 1
        Log.i(TAG, "背景图来源切换为 $mode")
    }

    // ---------------------------------------------------------------- 在线缓存

    private fun readMeta(context: Context): Meta? {
        val file = File(dir(context), META_FILE)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<Meta>(file.readText()) }.getOrNull()
    }

    private fun writeMeta(context: Context, meta: Meta) {
        runCatching {
            File(dir(context), META_FILE).writeText(json.encodeToString(meta))
        }.onFailure { Log.w(TAG, "写入在线背景清单失败", it) }
    }

    /** 已缓存、且文件完好的在线背景，按清单顺序。 */
    fun cachedFiles(context: Context): List<File> {
        val meta = readMeta(context) ?: return emptyList()
        val target = dir(context)
        return meta.files.map { File(target, it) }
            .filter { it.isFile && it.length() > MIN_IMAGE_BYTES }
    }

    fun cachedCount(context: Context): Int = cachedFiles(context).size

    fun lastFetchMs(context: Context): Long =
        prefs(context).getLong(KEY_LAST_FETCH, 0L)

    private fun markFetched(context: Context, at: Long) {
        prefs(context).edit().putLong(KEY_LAST_FETCH, at).apply()
    }

    /**
     * 首页要播的在线背景。
     *
     * @param force 忽略 30 分钟节流，立刻联网拉清单（用户点「立即刷新」时用）。
     * 返回顺序即清单顺序；网络失败时退回本地已有的缓存，不会返回空而导致首页白屏。
     */
    suspend fun onlineFiles(context: Context, force: Boolean = false): List<File> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val cached = cachedFiles(context)
            if (!force && cached.isNotEmpty() && now - lastFetchMs(context) < REFRESH_INTERVAL_MS) {
                return@withContext cached.take(MAX_LOADED)
            }
            runCatching { syncOnce(context, now) }
                .onFailure { Log.w(TAG, "在线背景同步失败", it) }
            // 同步完（无论成功失败）都按最新缓存回读一次
            cachedFiles(context).take(MAX_LOADED)
        }

    /**
     * 设置页「按 OK 立即刷新」走这里：把结果（成功张数 / 失败原因）回传给界面，
     * 免得用户按了键却看不到任何反应。
     */
    suspend fun manualRefresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        busy.value = true
        statusText.value = "正在拉取清单…"
        val result = runCatching { syncOnce(context, System.currentTimeMillis()) }
        statusText.value = result.getOrElse { "刷新失败：" + (it.message ?: "网络异常") }
        busy.value = false
        revision.intValue += 1
        result.isSuccess
    }

    /** 拉清单 + 补齐缺图 + 清掉清单里已下架的旧图，返回一句给用户看的结论。 */
    private fun syncOnce(context: Context, now: Long): String {
        val manifest = fetchManifest() ?: return "清单拉不到：GitHub 直连与镜像都不通"
        if (manifest.images.isEmpty()) return "清单是空的"
        val target = dir(context)
        val keep = ArrayList<String>(manifest.images.size)

        var failed = 0
        manifest.images.forEach { image ->
            val name = image.file.ifBlank { return@forEach }
            if (!name.endsWith(".jpg", true) && !name.endsWith(".jpeg", true)) return@forEach
            val file = File(target, name)
            keep.add(name)
            if (file.isFile && file.length() > MIN_IMAGE_BYTES) return@forEach
            if (downloadWithMirrors(name, image.url, image.mirrors, file)) {
                Log.i(TAG, "下载 $name 完成")
            } else {
                failed += 1
                keep.remove(name)
            }
        }

        // 清掉清单之外的历史文件，避免缓存目录越攒越大
        runCatching {
            target.listFiles()?.forEach { f ->
                if (f.isFile && f.name != META_FILE && f.name !in keep) {
                    if (f.name.startsWith("backdrop_") || f.name.endsWith(".jpg", true) || f.name.endsWith(".tmp", true)) {
                        f.delete()
                    }
                }
            }
        }

        writeMeta(
            context,
            Meta(
                version = manifest.version,
                updated = manifest.updated,
                files = keep,
                fetchedAt = now,
            ),
        )
        markFetched(context, now)
        revision.intValue += 1
        Log.i(TAG, "在线背景同步完成：清单 ${manifest.images.size} 张，落地 ${keep.size} 张，失败 $failed 张")
        return when {
            kept0(keep, failed) -> "清单拉到但一张也没下下来（网络被墙？）"
            failed > 0 -> "清单 ${manifest.images.size} 张，落地 ${keep.size} 张，${failed} 张下载失败"
            else -> "清单 ${manifest.images.size} 张，全部就位"
        }
    }

    private fun kept0(keep: List<String>, failed: Int): Boolean = keep.isEmpty() && failed > 0

    /** 单图下载：直连失败就换镜像，电视上单条链路经常抽风。 */
    private fun downloadWithMirrors(name: String, url: String, mirrors: List<String>, file: File): Boolean {
        val candidates = buildList {
            if (url.isNotBlank()) add(url)
            addAll(mirrors)
            add("https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/backdrops/$name")
            add("https://cdn.jsdelivr.net/gh/shileyuan2/yunuo-tv-app@main/backdrops/$name")
            add("https://gh-proxy.com/https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/backdrops/$name")
        }
        return candidates.any { candidate ->
            runCatching { download(candidate, file) }
                .onFailure { Log.w(TAG, "下载 $name 失败（$candidate）", it) }
                .isSuccess
        }
    }

    private fun fetchManifest(): Manifest? {
        MANIFEST_URLS.forEach { url ->
            val hit = runCatching {
                val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string() ?: return@use null
                    json.decodeFromString<Manifest>(body)
                }
            }.getOrNull()
            if (hit != null && hit.images.isNotEmpty()) return hit
        }
        return null
    }

    private fun download(url: String, file: File) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val bytes = response.body?.bytes() ?: throw IllegalStateException("响应为空")
            if (bytes.size < MIN_IMAGE_BYTES) throw IllegalStateException("图片过小 ${bytes.size}B")
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(bytes)
            if (file.isFile) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** 清空在线缓存（设置页「清空在线缓存」用）。 */
    fun clearCache(context: Context) {
        runCatching {
            dir(context).listFiles()?.forEach { it.delete() }
        }
        markFetched(context, 0L)
        revision.intValue += 1
    }

    /**
     * 首页该播哪些文件：在线模式取在线缓存，本地模式取用户上传的。
     * 在线模式下一张都没缓存成功时，自动退回用户上传的那几张，避免整屏纯黑。
     */
    fun activeFiles(context: Context): List<File> = when {
        // 在线模式只认在线缓存，哪怕一张都没有也不拿用户上传的图顶上去，
        // 两个来源必须各走各的，不能混。
        isOnline(context) -> cachedFiles(context).take(MAX_LOADED)
        else -> CustomCovers.homeBackdropFiles().take(MAX_LOADED)
    }

    /** 设置页展示用：当前来源下实际会播的张数。 */
    fun activeCount(context: Context): Int = activeFiles(context).size
}
