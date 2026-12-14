package com.tvbox.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 一句话速览 / 弃剧判断。
 *
 * 铁律：模型不确定就闭嘴（返回 "?"），绝不编剧情。
 * 一部片只算一次，结果落盘缓存——同一部片全家看三遍也只花一次钱。
 */
object AiMetaBrief {
    private const val PREFS = "ai_meta_brief_v1"
    private const val SILENT = "?"

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val memory = ConcurrentHashMap<String, String>()
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun cached(key: String): String? {
        memory[key]?.let { return it }
        val stored = prefs?.getString(key, null) ?: return null
        memory[key] = stored
        return stored
    }

    private fun save(key: String, value: String) {
        memory[key] = value
        prefs?.edit()?.putString(key, value)?.apply()
    }

    /** 卡片速览：说风格、情绪、雷点，不说剧情 */
    suspend fun brief(
        config: AiRequestConfig,
        name: String,
        year: String,
        typeName: String = "",
        description: String = "",
    ): String? {
        val key = "b2:${name}|$year"
        cached(key)?.let { return it.takeIf { v -> v != SILENT } }
        val prompt = buildString {
            appendLine("你是一个懂片的老观众。用一句中文（28 字以内）说这部片看起来的观看体验：风格、节奏、适合什么心情、有没有雷点。")
            appendLine("片名：《$name》${if (year.isNotBlank()) "（$year）" else ""}")
            if (typeName.isNotBlank()) appendLine("类型：$typeName")
            if (description.isNotBlank()) {
                appendLine("简介（可以直接依据它总结，不算猜）：${description.take(160)}")
            }
            appendLine("禁止编造演员名单、评分、获奖。")
            appendLine("只有在片名、类型、简介全都没有信息、完全判断不出来时，才回复一个字符：?")
        }
        val answer = chat(config, prompt)?.trim().orEmpty()
        // 失败/沉默不落盘：以前这里把 "?" 永久写进缓存，一部片一旦第一次没答出来，
        // 以后永远显示「没把握就不猜」，整库都是这句。
        if (answer.isBlank() || answer.startsWith("?") || answer.length > 60) return null
        save(key, answer)
        return answer
    }

    /** 弃剧判断：只看"值不值得继续"，同样允许闭嘴 */
    suspend fun verdict(
        config: AiRequestConfig,
        name: String,
        totalMinutes: Int,
        watchedMinutes: Int,
    ): String? {
        val bucket = watchedMinutes / 10
        val key = "v:${name}|$totalMinutes|$bucket"
        cached(key)?.let { return it.takeIf { v -> v != SILENT } }
        val prompt = buildString {
            appendLine("观众在看《$name》，全长约 ${totalMinutes} 分钟，已经看了 ${watchedMinutes} 分钟，还在犹豫要不要继续。")
            appendLine("用一句中文（25 字以内）给判断：值得撑着看，还是可以弃，并给一个理由（节奏/后半段质量）。")
            appendLine("严禁描述具体剧情。不确定这部片就只回复一个字符：?")
        }
        val answer = chat(config, prompt)?.trim().orEmpty()
        if (answer.isBlank() || answer.startsWith("?") || answer.length > 50) {
            save(key, SILENT)
            return null
        }
        save(key, answer)
        return answer
    }

    private suspend fun chat(config: AiRequestConfig, prompt: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val body = json.parseToJsonElement(
                """
                {"model":"${config.model}","temperature":0.3,"max_tokens":80,
                 "messages":[{"role":"user","content":${jsonString(prompt)}}]}
                """.trimIndent(),
            )
            val request = Request.Builder()
                .url(config.chatCompletionsUrl)
                .header("Authorization", "Bearer ${config.apiKey}")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val text = response.body.string()
                json.parseToJsonElement(text)
                    .jsonObject["choices"]?.jsonArray?.firstOrNull()
                    ?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}
