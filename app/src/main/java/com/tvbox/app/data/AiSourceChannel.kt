package com.tvbox.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * AI 推荐源通道。
 *
 * 云端侦察器（tools/ai_source_scout.py）每天把「验过能列片、能出播放地址」的源写进
 * ai_sources.json，这里负责拉下来给用户一键导入。图片说明不了什么，能播才算数。
 */
@Serializable
data class AiSourceCandidate(
    val id: String = "",
    val name: String = "",
    val baseUrls: List<String> = emptyList(),
    val score: Int = 0,
    val note: String = "",
)

@Serializable
private data class AiSourcePayload(
    val revision: Long = 0,
    val sources: List<AiSourceCandidate> = emptyList(),
)

class AiSourceChannel(
    private val client: OkHttpClient = defaultClient,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun fetch(): List<AiSourceCandidate> = withContext(Dispatchers.IO) {
        for (endpoint in ENDPOINTS) {
            val text = runCatching { get(endpoint) }.getOrNull() ?: continue
            val payload = runCatching { json.decodeFromString<AiSourcePayload>(text) }.getOrNull() ?: continue
            val valid = payload.sources.mapNotNull(::sanitize)
            if (valid.isNotEmpty()) return@withContext valid
        }
        emptyList()
    }

    /** 只认 https、以 / 结尾、不带 query 的根地址，和 App 里 AddApiLine 的要求保持一致 */
    private fun sanitize(candidate: AiSourceCandidate): AiSourceCandidate? {
        val base = candidate.baseUrls.firstOrNull() ?: return null
        val url = base.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.query != null || url.fragment != null) return null
        if (!base.endsWith("/")) return null
        val id = candidate.id.ifBlank { url.host.replace('.', '_') }
        val name = candidate.name.ifBlank { url.host }.take(24)
        return candidate.copy(id = id.take(48), name = name, baseUrls = listOf(base))
    }

    private fun get(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "okhttp/4.12.0")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body.string()
        }
    }

    private companion object {
        const val RAW = "https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/ai_sources.json"
        val ENDPOINTS = listOf(RAW, "https://ghfast.top/$RAW")

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(14, TimeUnit.SECONDS)
                .build()
        }
    }
}
