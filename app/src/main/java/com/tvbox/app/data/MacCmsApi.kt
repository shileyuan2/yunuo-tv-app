package com.tvbox.app.data

import com.tvbox.app.domain.ApiLine
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface MacCmsApi {
    @GET(".")
    suspend fun getVod(
        @Query("ac") action: String,
        @Query("pg") page: Int? = null,
        @Query("t") typeId: Int? = null,
        @Query("wd") keyword: String? = null,
        @Query("h") hours: Int? = null,
        @Query("ids") ids: String? = null,
    ): MacCmsResponse
}

object MacCmsNetwork {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    internal val client = OkHttpClient.Builder()
        .dns(com.tvbox.app.data.DohDns)
        .addInterceptor { chain ->
            val request = chain.request()
            val started = System.currentTimeMillis()
            try {
                val response = chain.proceed(request)
                com.tvbox.app.data.DiagLog.add(
                    "${response.code} ${request.url} ${System.currentTimeMillis() - started}ms len=${response.body?.contentLength() ?: -1}",
                )
                response
            } catch (error: Exception) {
                com.tvbox.app.data.DiagLog.add(
                    "ERR ${request.url} ${System.currentTimeMillis() - started}ms " +
                        "${error::class.java.simpleName}: ${error.message}",
                )
                throw error
            }
        }
        // 采集源质量参差：慢源拖着不放会把片库的续拉卡死在「转圈」。
        // 单次请求最多给它 14 秒，超了就当作这一页失败，交给上层跳页继续。
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .build()

    private val apis = ConcurrentHashMap<String, MacCmsApi>()

    fun api(baseUrl: String): MacCmsApi {
        return apis.computeIfAbsent(baseUrl) {
            Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(MacCmsApi::class.java)
        }
    }
}

object ApiLines {
    val defaults: List<ApiLine> by lazy {
        val content = checkNotNull(ApiLines::class.java.getResourceAsStream("/tvbox/default-video-sources.json")) {
            "Missing packaged video source catalog"
        }.bufferedReader().use { it.readText() }
        decodeVideoSourceCatalog(content).sources
    }
}
