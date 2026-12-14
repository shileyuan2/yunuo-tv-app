package com.tvbox.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 首页「AI 今日推荐」的单条：片名 + 一句话理由 + 搜索用关键词。
 *
 * 只让模型「在给定候选里挑」，不让它自由发挥——自由发挥出来的片名大概率在源里搜不到，
 * 用户点了就是「暂无资源」，体验比没有还差。
 */
data class AiDailyPick(
    val name: String,
    val reason: String,
    val keyword: String,
)

object AiDailyPickRepository {

    private const val WANT = 10

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }
    private val mediaType = "application/json".toMediaType()

    suspend fun fetch(
        config: AiRequestConfig,
        candidates: List<String>,
        recent: List<String>,
        weekday: String,
        tastes: List<String> = emptyList(),
        memory: List<String> = emptyList(),
        strictTaste: Boolean = false,
    ): List<AiDailyPick> = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) return@withContext emptyList()
        val requestBody = ChatRequest(
            model = config.model,
            messages = listOf(
                ChatMsg("system", systemPrompt(strictTaste)),
                ChatMsg(
                    "user",
                    buildString {
                        append("今天是").append(weekday).append("。\n")
                        append("候选片单：").append(candidates.joinToString("、")).append("\n")
                        append("我最近看过：")
                        append(recent.joinToString("、").ifBlank { "暂时没有记录" }).append("\n")
                        if (tastes.isNotEmpty()) {
                            append("这家人长期的口味（用户自己写的，优先级最高）：\n")
                            tastes.forEach { append("· ").append(it).append("\n") }
                        }
                        if (memory.isNotEmpty()) {
                            append("他们在「AI 找片」里问过这些（自动记录的偏好证据）：\n")
                            memory.forEach { append("· ").append(it).append("\n") }
                        }
                    },
                ),
            ),
            temperature = 0.85,
            maxTokens = 480,
        )
        val request = Request.Builder()
            .url(config.chatCompletionsUrl)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Content-Type", "application/json")
            .post(json.encodeToString(requestBody).toRequestBody(mediaType))
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val content = extractContent(response.body.string()) ?: return@withContext emptyList()
                parsePicks(content, candidates)
            }
        }.getOrDefault(emptyList())
    }

    private fun systemPrompt(strictTaste: Boolean): String = """
        [角色]
        你是家庭电视 App 里的观影推荐员，负责每天给这一家人挑几部今晚能看的片子。

        [任务]
        从用户给出的「候选片单」里挑 ${WANT} 部，按「今晚最想看」从高到低排序，各写一句口语化理由（30 字以内）。

        [要求]
        1. 片名必须从候选片单里原样选，不许自己编，不许改字，也不许重复。
        2. 理由要具体、彼此不重复：说清适合今天看的点（节奏快、适合一家人、周末时长够、下饭、今晚降温适合窝着看等）。
        3. 参考「最近看过」判断口味，但别推荐正在追的同一部。
        4. 用户写了「长期的口味」，那是硬约束：撞了禁忌就不要选，哪怕它很热门。
        5. 用户给了「AI 找片里的提问记录」，说明这家人最近在想什么：和它相关的优先排前面。
        ${if (strictTaste) "6. 只有符合长期口味的才可选：候选里没有对口的，宁可从候选里少挑几部，也不要凑数。" else "6. 长期口味用来排序和写理由，不要因为不完全对口就整部跳过。"}
        7. 不要输出 Markdown，不要解释，只输出 JSON。

        [输出格式]
        {"items":[{"name":"片名","reason":"一句话理由","keyword":"搜索用片名"}]}
    """.trimIndent()

    private fun parsePicks(content: String, candidates: List<String>): List<AiDailyPick> {
        val cleaned = content.replace("```json", "").replace("```", "").trim()
        val obj: JsonObject = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
            ?: return emptyList()
        val array = obj["items"]?.jsonArray ?: return emptyList()
        val used = HashSet<String>()
        val out = ArrayList<AiDailyPick>(WANT)
        for (item in array) {
            val row = item.jsonObject
            val rawName = row["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (rawName.isBlank()) continue
            // 模型偶尔会自己发挥，落到候选之外的片名一律不接受
            val safeName = candidates.firstOrNull { it == rawName }
                ?: candidates.firstOrNull { it.contains(rawName) || rawName.contains(it) }
                ?: continue
            if (!used.add(safeName)) continue
            val reason = row["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { "今天就想推这部给你" }
            val keyword = row["keyword"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { safeName }
            out.add(AiDailyPick(safeName, reason, keyword))
            if (out.size >= WANT) break
        }
        return out
    }

    private fun extractContent(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["choices"]
            ?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    @Serializable
    private data class ChatRequest(
        val model: String,
        val messages: List<ChatMsg>,
        val temperature: Double,
        @SerialName("max_tokens") val maxTokens: Int,
    )

    @Serializable
    private data class ChatMsg(val role: String, val content: String)
}
