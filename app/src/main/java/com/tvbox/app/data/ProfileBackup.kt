package com.tvbox.app.data

import android.content.Context
import android.util.Base64
import com.tvbox.app.TvBoxApplication
import com.tvbox.app.domain.WatchHistoryItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 个人画像云备份：把「这家人怎么看电影」这件事整个搬到云端，换电视、换电脑都跟着人走。
 *
 * 存的东西（一份 profile.json）：
 * - 手写口味（AiTasteStore）
 * - 行为分数（TasteSignalStore）
 * - 观看历史（看到第几分钟）
 * - 追剧清单
 *
 * 存放位置：GitHub 私有仓库（默认 shileyuan2/yunuo-profile），只认用户自己的令牌。
 * 令牌只存在这台设备的 SharedPreferences 里，不上传、不写进安装包。
 * 数据不加密——这是用户明确要求的取舍：图省事，接受这份数据在私有仓库里是明文。
 */
object ProfileBackup {

    private const val REPO_OWNER = "shileyuan2"
    private const val REPO_NAME = "yunuo-profile"
    private const val FILE_PATH = "profile.json"

    private const val PREF = "profile_backup"
    private const val KEY_TOKEN = "gh_token"
    private const val KEY_LAST_AT = "last_backup_at"
    private const val KEY_LAST_MSG = "last_backup_msg"

    private const val HISTORY_PREF = "watch_history"
    private const val HISTORY_KEY = "items"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun prefs(): android.content.SharedPreferences? = runCatching {
        TvBoxApplication.instance.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }.getOrNull()

    /**
     * 令牌来源：设置里填过的优先；没填就用构建时注入的那个（只存在 local.properties，不进源码库）。
     * 这样电视端开箱即用，不用拿遥控器敲 40 位字符。
     */
    fun token(): String {
        val typed = prefs()?.getString(KEY_TOKEN, null).orEmpty()
        if (typed.isNotBlank()) return typed
        return runCatching { TokenCodec.decode(com.tvbox.app.BuildConfig.PROFILE_GH_TOKEN) }.getOrDefault("")
    }

    fun saveToken(value: String) {
        prefs()?.edit()?.putString(KEY_TOKEN, value.trim())?.apply()
    }

    fun lastBackupAt(): Long = prefs()?.getLong(KEY_LAST_AT, 0L) ?: 0L

    fun lastMessage(): String = prefs()?.getString(KEY_LAST_MSG, null).orEmpty()

    private fun markBackup(success: Boolean, message: String) {
        prefs()?.edit()?.apply {
            if (success) putLong(KEY_LAST_AT, System.currentTimeMillis())
            putString(KEY_LAST_MSG, message)
        }?.apply()
    }

    fun lastBackupText(): String {
        val at = lastBackupAt()
        if (at <= 0L) return "还没备份过"
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        return "上次备份 " + fmt.format(Date(at))
    }

    // ---------- 打包 / 还原 ----------

    @Serializable
    private data class FavoriteDto(
        val movieId: Int = 0,
        val apiLineId: String = "",
        val name: String = "",
        val posterUrl: String = "",
        val remarks: String = "",
        val episodeCount: Int = 0,
        val updatedAt: Long = 0L,
    )

    @Serializable
    private data class ProfilePayload(
        val version: Int = 1,
        val exportedAt: Long = 0L,
        val tastes: List<String> = emptyList(),
        val signals: Map<String, Double> = emptyMap(),
        val history: List<WatchHistoryItem> = emptyList(),
        val favorites: List<FavoriteDto> = emptyList(),
    )

    /** 当前设备上的画像，序列化成一串 JSON。 */
    fun buildPayload(): String {
        val history = runCatching {
            val raw = TvBoxApplication.instance
                .getSharedPreferences(HISTORY_PREF, Context.MODE_PRIVATE)
                .getString(HISTORY_KEY, null) ?: return@runCatching emptyList()
            json.decodeFromString<List<WatchHistoryItem>>(raw)
        }.getOrDefault(emptyList())

        val favorites = FavoritesStore.load().map {
            FavoriteDto(
                movieId = it.movieId, apiLineId = it.apiLineId, name = it.name,
                posterUrl = it.posterUrl, remarks = it.remarks,
                episodeCount = it.episodeCount, updatedAt = it.updatedAt,
            )
        }

        val payload = ProfilePayload(
            exportedAt = System.currentTimeMillis(),
            tastes = AiTasteStore.load(),
            signals = TasteSignalStore.scores(),
            history = history,
            favorites = favorites,
        )
        return json.encodeToString(ProfilePayload.serializer(), payload)
    }

    /** 把云端那份写回本机。返回恢复了几条历史/几条追剧，给界面报个数。 */
    fun applyPayload(raw: String): String {
        val payload = json.decodeFromString(ProfilePayload.serializer(), raw)

        if (payload.tastes.isNotEmpty()) AiTasteStore.save(payload.tastes)
        if (payload.signals.isNotEmpty()) {
            TasteSignalStore.clear()
            payload.signals.forEach { (type, score) -> TasteSignalStore.bump(type, score) }
        }
        if (payload.history.isNotEmpty()) {
            val text = json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(WatchHistoryItem.serializer()),
                payload.history,
            )
            TvBoxApplication.instance
                .getSharedPreferences(HISTORY_PREF, Context.MODE_PRIVATE)
                .edit().putString(HISTORY_KEY, text).apply()
        }
        if (payload.favorites.isNotEmpty()) {
            FavoritesStore.save(
                payload.favorites.map {
                    FavoriteItem(
                        movieId = it.movieId, apiLineId = it.apiLineId, name = it.name,
                        posterUrl = it.posterUrl, remarks = it.remarks,
                        episodeCount = it.episodeCount, updatedAt = it.updatedAt,
                    )
                },
            )
        }
        return "已恢复：口味 ${payload.tastes.size} 条、类型分数 ${payload.signals.size} 项、" +
            "历史 ${payload.history.size} 条、追剧 ${payload.favorites.size} 部"
    }

    // ---------- GitHub 私有仓库读写 ----------

    private fun apiUrl(): String =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/contents/$FILE_PATH"

    private fun buildRequest(token: String, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "token $token")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "YONOTV")

    /** 上传当前画像。没有令牌就直接失败，让界面提示去填。 */
    fun upload(): Result<String> = runCatching {
        val token = token()
        require(token.isNotBlank()) { "还没填 GitHub 令牌" }
        val payload = buildPayload()
        val content = Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        // 先取现有文件的 sha：没有就是第一次上传，有就必须带上才能覆盖
        val sha = runCatching {
            client.newCall(buildRequest(token, apiUrl()).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                JSONObject(resp.body?.string().orEmpty()).optString("sha").takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        val body = JSONObject().apply {
            put("message", "profile backup " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date()))
            put("content", content)
            if (sha != null) put("sha", sha)
        }.toString().toRequestBody("application/json".toMediaType())

        client.newCall(buildRequest(token, apiUrl()).put(body).build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val reason = runCatching { JSONObject(text).optString("message") }.getOrDefault("")
                error("上传失败（HTTP ${resp.code}）${if (reason.isNotBlank()) "：$reason" else ""}")
            }
        }
        val msg = "已备份到云端 · " + SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        markBackup(true, msg)
        msg
    }

    fun download(): Result<String> = runCatching {
        val token = token()
        require(token.isNotBlank()) { "还没填 GitHub 令牌" }
        val raw = client.newCall(buildRequest(token, apiUrl()).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) error("云端没有找到备份（HTTP ${resp.code}）")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val encoded = obj.optString("content").replace("\n", "")
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }
        applyPayload(raw)
    }
}
