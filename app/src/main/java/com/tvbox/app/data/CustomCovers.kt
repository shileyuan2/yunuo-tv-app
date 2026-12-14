package com.tvbox.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 用户自定义封面仓库。
 *
 * 按「片名」绑定：同一个片名在首页、搜索结果、详情页、历史里都显示同一张自定义图，
 * 不需要一张张重复替换。绑定关系存在 index.json，图片存在 covers/ 目录。
 *
 * 为什么按片名而不是按源站 ID：同一部剧在不同资源站的 ID 完全不同，
 * 按 ID 绑定会导致「在 A 站换过，换到 B 站又变回原图」。
 */
object CustomCovers {

    private const val TAG = "YonoCovers"
    private const val INDEX_FILE = "index.json"
    private const val BACKDROP_INDEX = "backdrops.json"
    /** 首页轮播背景最多存这么多张，再多没必要，电视解码也吃力。 */
    const val MAX_BACKDROPS = 10
    private const val MAX_EDGE = 1440
    private const val PREFERENCES = "custom_covers"
    private const val KEY_BACKDROP_ONLY = "backdrop_only_v1"
    private const val JPEG_QUALITY = 88

    private var dir: File? = null
    private val bindings = LinkedHashMap<String, String>()
    /** 首页轮播用的背景图文件名列表，按上传顺序播。 */
    private val backdrops = mutableListOf<String>()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    /** 变更计数，供 Compose 观察，保存后界面自动刷新。 */
    val revision = mutableIntStateOf(0)

    fun init(context: Context) {
        if (dir != null) return
        val target = File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }
        dir = target
        runCatching { loadIndex(target) }.onFailure { Log.w(TAG, "读取封面索引失败", it) }
        runCatching { loadBackdrops(target) }.onFailure { Log.w(TAG, "读取背景图索引失败", it) }
        runCatching { migrateToBackdropOnly(context, target) }.onFailure { Log.w(TAG, "背景图迁移失败", it) }
    }

    /**
     * 早期版本点「换背景图」是把图存成「当时那部片子的自定义封面」，
     * 结果是背景换了、那部剧的海报也被顶掉了。现在只保留首页背景这一个用途，
     * 所以首次升级时把历史上所有按片名存的图清掉，让剧集恢复片源自带的剧照。
     */
    private fun migrateToBackdropOnly(context: Context, target: File) {
        val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BACKDROP_ONLY, false)) return
        val legacy = bindings.keys.filter { it != HOME_BACKDROP }
        legacy.forEach { key ->
            bindings.remove(key)?.let { file -> runCatching { File(target, file).delete() } }
        }
        persist()
        revision.intValue += 1
        prefs.edit().putBoolean(KEY_BACKDROP_ONLY, true).apply()
        Log.i(TAG, "已清理 ${legacy.size} 条旧的单剧封面，只保留首页背景")
    }

    private fun loadIndex(target: File) {
        val index = File(target, INDEX_FILE)
        if (!index.isFile) return
        val map = json.decodeFromString<Map<String, String>>(index.readText())
        bindings.clear()
        map.forEach { (name, file) ->
            if (File(target, file).isFile) bindings[name] = file
        }
    }

    private fun loadBackdrops(target: File) {
        val index = File(target, BACKDROP_INDEX)
        if (index.isFile) {
            json.decodeFromString<List<String>>(index.readText()).forEach { name ->
                if (File(target, name).isFile) backdrops.add(name)
            }
        }
        // 旧版单张背景并入轮播列表，保证升级后原来那张还在
        bindings.remove(HOME_BACKDROP)?.let { legacy ->
            if (File(target, legacy).isFile && backdrops.none { it == legacy }) {
                backdrops.add(0, legacy)
            }
        }
        persistBackdrops()
    }

    private fun persistBackdrops() {
        val target = dir ?: return
        runCatching {
            File(target, BACKDROP_INDEX).writeText(json.encodeToString(backdrops))
        }.onFailure { Log.w(TAG, "写入背景图索引失败", it) }
    }

    /** 首页要轮播的全部背景图，按上传顺序。 */
    fun homeBackdropFiles(): List<File> {
        val target = dir ?: return emptyList()
        return backdrops.map { File(target, it) }.filter { it.isFile && it.length() > 0 }
    }

    /** 追加一张轮播背景，超出上限就顶掉最旧的一张。 */
    fun addHomeBackdrop(bytes: ByteArray): File {
        val target = dir ?: throw IllegalStateException("封面目录未初始化")
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalArgumentException("图片无法解析")
        val scaled = scaleDown(decoded)
        val fileName = "backdrop_${System.currentTimeMillis()}.jpg"
        val out = File(target, fileName)
        out.outputStream().use { stream ->
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
        }
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        backdrops.add(fileName)
        while (backdrops.size > MAX_BACKDROPS) {
            backdrops.removeAt(0)?.let { old -> runCatching { File(target, old).delete() } }
        }
        persistBackdrops()
        revision.intValue += 1
        Log.i(TAG, "新增背景图 $fileName，共 ${backdrops.size} 张")
        return out
    }

    /** 删掉指定下标的背景图。 */
    fun removeHomeBackdrop(index: Int) {
        val target = dir ?: return
        val name = backdrops.getOrNull(index) ?: return
        backdrops.removeAt(index)
        runCatching { File(target, name).delete() }
        persistBackdrops()
        revision.intValue += 1
    }

    /** 把第 from 张挪到 to 的位置（排序用，超出范围就忽略）。 */
    fun moveHomeBackdrop(from: Int, to: Int) {
        if (from == to) return
        if (from !in backdrops.indices || to !in backdrops.indices) return
        val name = backdrops.removeAt(from)
        backdrops.add(to, name)
        persistBackdrops()
        revision.intValue += 1
    }

    fun clearHomeBackdrops() {
        val target = dir ?: return
        backdrops.forEach { runCatching { File(target, it).delete() } }
        backdrops.clear()
        persistBackdrops()
        revision.intValue += 1
    }

    private fun persist() {
        val target = dir ?: return
        runCatching {
            File(target, INDEX_FILE).writeText(json.encodeToString(bindings))
        }.onFailure { Log.w(TAG, "写入封面索引失败", it) }
    }

    /** 首页整屏背景图的固定 key：不跟任何一部片子绑定，用户传一次就一直用这张。 */
    const val HOME_BACKDROP = "__home_backdrop__"

    fun homeBackdropFile(): File? = fileFor(HOME_BACKDROP)

    /** 该片名是否已有自定义封面。 */
    fun has(name: String): Boolean = fileFor(name) != null

    /** 取得自定义封面文件，没有则返回 null。 */
    fun fileFor(name: String): File? {
        val target = dir ?: return null
        val file = bindings[normalize(name)] ?: return null
        val candidate = File(target, file)
        return if (candidate.isFile && candidate.length() > 0) candidate else null
    }

    /**
     * 保存一张自定义封面。
     *
     * 统一压到长边 1440、JPEG 88 质量：用户从电脑传上来的原图经常是 4K，
     * 一张就几十兆，电视上解码也慢，没必要。
     */
    fun save(name: String, bytes: ByteArray): File {
        val target = dir ?: throw IllegalStateException("封面目录未初始化")
        val key = normalize(name)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalArgumentException("图片无法解析")
        val scaled = scaleDown(decoded)
        val fileName = "cover_${System.currentTimeMillis()}.jpg"
        val out = File(target, fileName)
        out.outputStream().use { stream ->
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
        }
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()

        bindings[key]?.let { old -> File(target, old).takeIf { it.isFile }?.delete() }
        bindings[key] = fileName
        persist()
        revision.intValue += 1
        Log.i(TAG, "保存封面 $key -> $fileName (${out.length()} bytes)")
        return out
    }

    /** 恢复默认封面（删掉自定义图，不动原站图片）。 */
    fun remove(name: String): Boolean {
        val target = dir ?: return false
        val key = normalize(name)
        val file = bindings.remove(key) ?: return false
        File(target, file).takeIf { it.isFile }?.delete()
        persist()
        revision.intValue += 1
        return true
    }

    fun count(): Int = bindings.size

    private fun scaleDown(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= MAX_EDGE) return source
        val ratio = MAX_EDGE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun normalize(name: String): String = name.trim()
}
