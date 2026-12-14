package com.tvbox.app.data

import com.tvbox.app.domain.AiRecommendationResult
import com.tvbox.app.domain.AiProviders
import com.tvbox.app.domain.AppSettings
import com.tvbox.app.domain.parseAiRecommendationContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

interface AiRecommendationRepository {
    suspend fun getRecommendations(query: String, userConfig: AiRequestConfig): AiRecommendationResult
}

data class AiRequestConfig(
    val chatCompletionsUrl: String,
    val model: String,
    val apiKey: String,
    val isCustom: Boolean = false,
    /** 服务商标识，只有 deepseek 支持服务端联网搜索工具。 */
    val providerId: String = "",
    /** 是否允许这一次请求联网（仅 DeepSeek 生效）。 */
    val webSearch: Boolean = false,
)

internal fun AppSettings.userAiRequestConfigOrNull(): AiRequestConfig? {
    val provider = AiProviders.find(aiProviderId)
    if (provider.isCustom) {
        val config = customAiConfig ?: return null
        val endpoints = AiApiEndpoints.parse(config.apiBaseUrl) ?: return null
        if (!config.apiKey.isAiApiKey() || !config.modelId.isAiModelId()) return null
        return AiRequestConfig(
            endpoints.chatCompletionsUrl, config.modelId, config.apiKey,
            isCustom = true, providerId = "custom", webSearch = false,
        )
    }
    val config = aiModelConfigs[provider.id] ?: return null
    val apiKey = config.apiKey.trim()
    if (!apiKey.isAiApiKey()) return null
    val model = config.modelId.trim().ifEmpty { provider.defaultModel }
    if (!model.isAiModelId()) return null
    return AiRequestConfig(
        provider.chatCompletionsUrl, model, apiKey,
        providerId = provider.id, webSearch = aiWebSearch,
    )
}

class DefaultAiRecommendationRepository(
    private val client: OkHttpClient = defaultAiClient,
) : AiRecommendationRepository {
    private val customClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    override suspend fun getRecommendations(
        query: String,
        userConfig: AiRequestConfig,
    ): AiRecommendationResult = withContext(Dispatchers.IO) {
        val trimmedQuery = query.trim()
        require(trimmedQuery.isNotBlank()) { "请输入找片需求" }
        require(userConfig.apiKey.isAiApiKey() && userConfig.model.isAiModelId()) {
            "请先在设置中配置大模型和 API Key"
        }

        val messages = listOf(
            ChatMessage(role = "system", content = buildSystemPrompt()),
            ChatMessage(role = "user", content = trimmedQuery),
        )
        // 只有 DeepSeek 官方接口支持服务端联网搜索工具，且要走 deepseek-flash。
        val webCapable = userConfig.webSearch && userConfig.providerId == "deepseek"
        val baseClient = if (userConfig.isCustom) customClient else client
        // 联网请求单独限时：30 秒还回不来就直接降级，别让用户干等
        val webClient = baseClient.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()


        fun call(useWeb: Boolean): String {
            val requestBody = ChatCompletionRequest(
                model = if (useWeb) WEB_SEARCH_MODEL else userConfig.model,
                messages = messages,
                temperature = 0.4,
                maxTokens = 2000,
                tools = if (useWeb) listOf(AiTool("deepseek_web_search")) else null,
                // 不联网时强制 JSON 输出，减少模型自由发挥
                responseFormat = if (useWeb) null else JsonFormat("json_object"),
            )
            val request = Request.Builder()
                .url(userConfig.chatCompletionsUrl)
                .header("Authorization", "Bearer ${userConfig.apiKey}")
                .header("Content-Type", "application/json")
                .post(aiJson.encodeToString(requestBody).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            (if (useWeb) webClient else baseClient).newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    throw IllegalStateException("AI 请求失败：HTTP ${response.code}")
                }
                return body.extractAssistantContent()
            }
        }

        val content = if (webCapable) {
            // 联网失败（模型不支持、额度不足、参数被拒）就退回不联网，宁可慢一步也别整页报错
            runCatching { call(useWeb = true) }.getOrElse {
                com.tvbox.app.data.DiagLog.add("AI 联网失败，降级普通请求：${it.message}")
                call(useWeb = false)
            }
        } else {
            call(useWeb = false)
        }
        runCatching { parseAiRecommendationContent(content) }.getOrElse { first ->
            // 联网返回的内容更容易夹带引用或多段 JSON，解析不了就退回普通请求重发一次
            if (webCapable) {
                com.tvbox.app.data.DiagLog.add("AI 联网结果解析失败，降级普通请求：${first.message}")
                runCatching { parseAiRecommendationContent(call(useWeb = false)) }.getOrElse {
                    throw IllegalStateException("AI 返回格式异常，请重试")
                }
            } else {
                throw IllegalStateException("AI 返回格式异常，请重试")
            }
        }
    }

    private fun buildSystemPrompt(): String {
        return """
            [角色]
            你是 TVBox 的 AI 观影助手，擅长把用户一句话找片需求转成可搜索的影视推荐列表。

            [任务]
            根据用户需求推荐影视作品，并为每部作品给出可用于影视资源站搜索的关键词。
            数量规则：
            - 用户点名某个演员、导演、系列或“全部作品”时，尽量列全（8 到 12 部），按年份从新到旧排列，必须包含最近两年内的作品；
            - 其他泛需求（类型、情绪、场景、评分）推荐 4 到 6 部。

            [上下文]
            用户在 Android TV 应用中找片，应用会拿你的 searchKeyword 去影视资源站搜索可播放资源。
            用户可能会说“悬疑电视剧推荐”“最近高分电影”“适合小孩看的动画电影”“郭京飞演的电视剧”等。

            [要求]
            优先推荐口碑较好、热度较高、比较容易在资源站搜索到的作品。
            如果用户提到“最近”，优先选择近几年作品。
            涉及某个演员或导演时，只列你有把握确实由他出演或执导的作品；不确定的不要写，宁可少列。
            每条 year 必须是该作品准确的年份，不要用猜测值填空。
            不要推荐伦理、电影解说、新闻资讯、演员个人资料页；但用户点名演员时，可以推荐他演的作品。
            reason 用不超过 15 个字的中文说明推荐理由。
            searchKeyword 只写片名，不要带年份、季数、标点或额外说明。
            不要输出 Markdown，不要输出解释性文字。
            只输出一个 JSON 对象，不要输出多个对象、不要分段、不要在 JSON 前后加任何说明或引用来源。

            [输出格式]
            只输出 JSON，格式如下：
            {
              "title": "为你推荐的悬疑电视剧",
              "items": [
                {
                  "name": "片名",
                  "year": "年份",
                  "area": "地区",
                  "type": "类型",
                  "reason": "推荐理由",
                  "score": "评分或口碑描述",
                  "searchKeyword": "片名"
                }
              ]
            }
        """.trimIndent()
    }
}

private fun String.extractAssistantContent(): String {
    val root = aiJson.parseToJsonElement(this).jsonObject
    return root["choices"]
        ?.jsonArray
        ?.firstOrNull()
        ?.jsonObject
        ?.get("message")
        ?.jsonObject
        ?.get("content")
        ?.jsonPrimitive
        ?.contentOrNull
        ?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("AI 响应为空")
}

@Serializable
private data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double,
    @SerialName("max_tokens") val maxTokens: Int,
    val tools: List<AiTool>? = null,
    @SerialName("response_format") val responseFormat: JsonFormat? = null,
)

@Serializable
private data class AiTool(val type: String)

@Serializable
private data class JsonFormat(val type: String)

/** DeepSeek 联网工具只在 deepseek-flash 上开放。 */
private const val WEB_SEARCH_MODEL = "deepseek-flash"

@Serializable
private data class ChatMessage(
    val role: String,
    val content: String,
)

private val defaultAiClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .writeTimeout(20, TimeUnit.SECONDS)
    .build()

private val aiJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

private val JSON_MEDIA_TYPE = "application/json".toMediaType()
