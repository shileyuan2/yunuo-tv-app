package com.tvbox.app.conflux

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class ConfluxExtensionInfo(
    val index: Int,
    val type: String = "",
    val id: String = "",
    val title: String = "",
    val style: String? = null,
    val headerIntent: String? = null,
    val refId: String? = null,
    val refSource: String? = null,
)

@Serializable
data class ConfluxPackage(
    val id: String,
    val title: String,
    val version: String = "",
    val icon: String? = null,
    val sourceUrl: String? = null,
    /** 这个包是从哪个订阅 JSON 装进来的，用来「刷新」时回原地址重新拉一遍。 */
    val subscriptionUrl: String? = null,
    val network: List<String> = emptyList(),
    val extensions: List<ConfluxExtensionInfo> = emptyList(),
    val enabled: Boolean = true,
    val installedAt: Long = 0L,
) {
    val fileName: String get() = id.replace('.', '_').replace('/', '_') + ".js"
    val capabilityLabel: String
        get() = extensions.map { it.type }.distinct().joinToString(" / ")
    val canSearch: Boolean get() = extensions.any { it.type == "search" }
    val canList: Boolean get() = extensions.any { it.type == "list" }
    val canDetail: Boolean get() = extensions.any { it.type == "detail" }
    val canPlay: Boolean get() = extensions.any { it.type == "playback" }

    /** 列表/分类请求必须用包自己声明的 ref，写死别的值脚本会直接返回空。 */
    val listRefId: String?
        get() = (extensions.firstOrNull { it.type == "widget" && it.headerIntent == "list" && !it.refId.isNullOrBlank() }
            ?: extensions.firstOrNull { it.type == "widget" && !it.refId.isNullOrBlank() })?.refId

    val listRefSource: String
        get() = (extensions.firstOrNull { it.type == "widget" && it.headerIntent == "list" && !it.refId.isNullOrBlank() }
            ?: extensions.firstOrNull { it.type == "widget" && !it.refId.isNullOrBlank() })?.refSource ?: "custom"
}

/**
 * 站点换域名时，脚本里写死的接口域名可以在这一层替换，不用等上游更新脚本。
 * 只在安装/读取脚本时做文本替换，md5 校验仍按原始文件比对。
 */
object ConfluxMirrors {
    val HOSTS: List<Pair<String, String>> = listOf(
        "https://huangguoai.com" to "https://mxz58.rxzfszht.cc",
        "http://huangguoai.com" to "https://mxz58.rxzfszht.cc",
    )

    fun apply(script: String): String {
        var out = script
        HOSTS.forEach { (from, to) -> out = out.replace(from, to) }
        return out
    }
}

/** Conflux 扩展包的安装、启用与脚本落盘。 */
class ConfluxStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("conflux_packages", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun packages(): List<ConfluxPackage> = runCatching {
        val raw = prefs.getString(KEY_PACKAGES, null)
        if (raw.isNullOrBlank()) emptyList() else json.decodeFromString<List<ConfluxPackage>>(raw)
    }.getOrDefault(emptyList())

    private fun save(items: List<ConfluxPackage>) {
        prefs.edit().putString(KEY_PACKAGES, json.encodeToString(items)).apply()
    }

    fun setEnabled(packageId: String, enabled: Boolean) {
        save(packages().map { if (it.id == packageId) it.copy(enabled = enabled) else it })
    }

    fun remove(packageId: String) {
        save(packages().filterNot { it.id == packageId })
        scriptFile(packageId).delete()
    }

    fun scriptFile(packageId: String): File =
        File(confluxDir(), packageId.replace('.', '_').replace('/', '_') + ".js")

    private fun confluxDir(): File = File(appContext.filesDir, "conflux").apply { mkdirs() }

    fun readScript(pkg: ConfluxPackage): String? = runCatching {
        val file = scriptFile(pkg.id).takeIf { it.isFile } ?: return@runCatching null
        val raw = file.readText()
        val patched = ConfluxMirrors.apply(raw)
        // 老版本装的包里还是旧域名，读到时顺手改掉并存回去，不用重装。
        if (patched != raw) runCatching { file.writeText(patched) }
        patched
    }.getOrNull()

    /** 从订阅 JSON 文本安装；返回成功安装的数量，失败原因放 second。 */
    suspend fun installFromSubscriptionJson(
        raw: String,
        engine: ConfluxEngine,
        onProgress: (String) -> Unit = {},
        subscriptionUrl: String? = null,
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val root = runCatching { json.parseToJsonElement(raw.trimStart('\uFEFF')).jsonObject }.getOrNull()
            ?: return@withContext 0 to "订阅内容不是合法 JSON"
        val list = root["packages"]?.jsonArray ?: return@withContext 0 to "订阅里没有 packages 字段"
        if (list.isEmpty()) return@withContext 0 to "订阅里没有扩展包"
        val installed = packages().toMutableList()
        var success = 0
        var lastError: String? = null
        list.forEach { element ->
            val item = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
            val id = item.str("id") ?: return@forEach
            val title = item.str("title") ?: id
            val url = item.str("url") ?: return@forEach
            onProgress("正在下载 $title")
            val script = runCatching { download(url) }.getOrNull()
            if (script.isNullOrBlank()) {
                lastError = "$title 下载失败"
                return@forEach
            }
            val expectedMd5 = item.str("md5")
            if (!expectedMd5.isNullOrBlank() && !md5(script).equals(expectedMd5, ignoreCase = true)) {
                lastError = "$title 校验失败，已跳过"
                return@forEach
            }
            onProgress("正在解析 $title")
            val descriptor = engine.describe(script)
            if (descriptor == null) {
                lastError = "$title 不是 Conflux 扩展（没有 definePackage）"
                return@forEach
            }
            val pid = descriptor.str("id") ?: id
            val exts = descriptor["extensions"]?.jsonArray?.mapNotNull { ext ->
                runCatching {
                    val obj = ext.jsonObject
                    ConfluxExtensionInfo(
                        index = obj["index"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                        type = obj.str("type").orEmpty(),
                        id = obj.str("id").orEmpty(),
                        title = obj.str("title").orEmpty(),
                        style = obj.str("style"),
                        headerIntent = obj.str("headerIntent"),
                        refId = obj["ref"]?.let { ref ->
                            runCatching { ref.jsonObject.str("id") }.getOrNull()
                        },
                        refSource = obj["ref"]?.let { ref ->
                            runCatching { ref.jsonObject.str("source") }.getOrNull()
                        },
                    )
                }.getOrNull()
            }.orEmpty()
            if (exts.isEmpty()) {
                lastError = "$title 没有可用的扩展"
                return@forEach
            }
            scriptFile(pid).writeText(ConfluxMirrors.apply(script))
            val pkg = ConfluxPackage(
                id = pid,
                title = descriptor.str("title") ?: title,
                version = descriptor.str("version") ?: item.str("version").orEmpty(),
                icon = item.str("icon"),
                sourceUrl = url,
                subscriptionUrl = subscriptionUrl,
                network = descriptor["network"]?.jsonArray?.mapNotNull { it.jsonPrimitive.content }.orEmpty(),
                extensions = exts,
                enabled = installed.firstOrNull { it.id == pid }?.enabled ?: true,
                installedAt = System.currentTimeMillis(),
            )
            installed.removeAll { it.id == pid }
            installed.add(pkg)
            success += 1
        }
        save(installed)
        success to lastError
    }

    suspend fun installFromUrl(url: String, engine: ConfluxEngine, onProgress: (String) -> Unit): Pair<Int, String?> =
        withContext(Dispatchers.IO) {
            val fetched = runCatching { download(url) }
            val raw = fetched.getOrNull()
                ?: return@withContext 0 to "订阅地址打不开：${fetched.exceptionOrNull()?.let { describeError(it) } ?: "网络错误"}"
            val result = installFromSubscriptionJson(raw, engine, onProgress, subscriptionUrl = url.trim())
            if (result.first > 0) rememberSubscriptionUrl(url.trim())
            result
        }

    /** 记下装过的订阅地址，刷新时回这些地址重新拉 JSON。 */
    fun subscriptionUrls(): List<String> = prefs.getString(KEY_SUBSCRIPTION_URLS, null)
        ?.split('\n')?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct().orEmpty()

    fun rememberSubscriptionUrl(url: String) {
        val merged = (subscriptionUrls() + url).distinct()
        prefs.edit().putString(KEY_SUBSCRIPTION_URLS, merged.joinToString("\n")).apply()
    }

    /**
     * 刷新所有扩展：有订阅地址的整份订阅重新拉一遍（上游改脚本、升版本都会跟上）；
     * 没有订阅地址（粘贴 JSON / 从文件装的）就按每个包自己的脚本地址单独再拉一次。
     */
    suspend fun refreshAll(engine: ConfluxEngine, onProgress: (String) -> Unit = {}): Pair<Int, String?> =
        withContext(Dispatchers.IO) {
            var updated = 0
            var error: String? = null
            val urls = subscriptionUrls()
            urls.forEach { url ->
                onProgress("正在重新读取订阅…")
                val raw = runCatching { download(url) }.getOrNull()
                if (raw.isNullOrBlank()) {
                    error = "订阅地址打不开：$url"
                    return@forEach
                }
                val result = installFromSubscriptionJson(raw, engine, onProgress, subscriptionUrl = url)
                updated += result.first
                result.second?.let { error = it }
            }
            val known = urls.toSet()
            packages()
                .filter { it.subscriptionUrl.isNullOrBlank() || it.subscriptionUrl !in known }
                .filter { !it.sourceUrl.isNullOrBlank() }
                .forEach { pkg ->
                    onProgress("正在更新 ${pkg.title}")
                    val mini = buildJsonObject {
                        put("packages", buildJsonArray {
                            add(buildJsonObject {
                                put("id", JsonPrimitive(pkg.id))
                                put("title", JsonPrimitive(pkg.title))
                                put("url", JsonPrimitive(pkg.sourceUrl ?: ""))
                                put("version", JsonPrimitive(pkg.version))
                                pkg.icon?.let { put("icon", JsonPrimitive(it)) }
                            })
                        })
                    }.toString()
                    val result = installFromSubscriptionJson(mini, engine, onProgress)
                    updated += result.first
                    result.second?.let { error = it }
                }
            updated to error
        }

    private fun describeError(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            message.contains("SSL", true) || message.contains("certificate", true) -> "证书校验失败"
            message.contains("timed out", true) || message.contains("timeout", true) -> "连接超时"
            message.contains("Unable to resolve host", true) -> "域名解析失败"
            message.contains("Connection refused", true) -> "对方拒绝连接"
            message.contains("reset", true) -> "连接被重置"
            message.isBlank() -> error.javaClass.simpleName
            else -> message.take(60)
        }
    }

    /** 抓订阅原文，供上层自己判断格式。 */
    fun fetchText(url: String): String = download(url)

    private fun download(url: String): String {
        val normalized = normalizeUrl(url)
        val first = runCatching { downloadWithOkHttp(normalized) }
        first.getOrNull()?.let { return it }
        // 有的站只给浏览器放行，换成系统自带连接再试一次。
        val second = runCatching { downloadWithConnection(normalized) }
        second.getOrNull()?.let { return it }
        throw first.exceptionOrNull() ?: second.exceptionOrNull() ?: IllegalStateException("下载失败")
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
    }

    private fun downloadWithOkHttp(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "application/json,text/plain,*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.string().orEmpty()
        }
    }

    private fun downloadWithConnection(url: String): String {
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept", "application/json,text/plain,*/*")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content.isNotBlank() }?.content

    private companion object {
        const val KEY_PACKAGES = "packages_v1"
        const val KEY_SUBSCRIPTION_URLS = "subscription_urls_v1"
        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 12; SM-S9080) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}

fun confluxLineId(packageId: String): String = "conflux:$packageId"

fun confluxLineName(pkg: ConfluxPackage): String = pkg.title
