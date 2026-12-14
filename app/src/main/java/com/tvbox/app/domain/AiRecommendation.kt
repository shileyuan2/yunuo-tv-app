package com.tvbox.app.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class AiRecommendationResult(
    val title: String,
    val items: List<AiRecommendationItem>,
)

data class AiRecommendationItem(
    val name: String,
    val year: String,
    val area: String,
    val genre: String,
    val reason: String,
    val score: String,
    val searchKeyword: String,
)

internal fun parseAiRecommendationContent(
    raw: String,
    json: Json = aiRecommendationJson,
): AiRecommendationResult {
    // 联网模型的正文里常夹引用标记、代码围栏和开场白，先洗干净再取 JSON
    val cleaned = raw.cleanAiNoise()
    val body = runCatching { cleaned.extractJsonObject() }.getOrNull()
        ?: return AiRecommendationResult("AI 推荐", cleaned.extractQuotedTitles())
    val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        ?: return AiRecommendationResult("AI 推荐", cleaned.extractQuotedTitles())
    val title = root.stringField("title").ifBlank { "AI 推荐" }
    val items = root["items"]
        ?.jsonArray
        .orEmpty()
        .mapNotNull { element ->
            val item = element.jsonObject
            val name = item.stringField("name").ifBlank { item.stringField("title") }
            if (name.isBlank()) return@mapNotNull null
            val genre = item.stringField("type").ifBlank { item.stringField("genre") }
            val searchKeyword = item.stringField("searchKeyword").ifBlank { name }
            if (isBlockedContent(name, genre, searchKeyword)) return@mapNotNull null
            AiRecommendationItem(
                name = name,
                year = item.stringField("year"),
                area = item.stringField("area"),
                genre = genre,
                reason = item.stringField("reason"),
                score = item.stringField("score"),
                searchKeyword = searchKeyword,
            )
        }
        .take(MAX_AI_RECOMMENDATION_ITEMS)

    if (items.isEmpty()) {
        // 给了 JSON 但 items 是空的/格式不对：同样退回按《片名》兜底
        return AiRecommendationResult(title = title, items = cleaned.extractQuotedTitles())
    }
    return AiRecommendationResult(title = title, items = items)
}

/** 清掉模型输出里的引用标记与代码围栏，避免污染 JSON 结构。 */
private fun String.cleanAiNoise(): String {
    return this
        .replace(Regex("""\[citation:\d+\]"""), "")
        .replace(Regex("""【\d{1,3}】"""), "")
        .replace("```json", "")
        .replace("```JSON", "")
        .replace("```", "")
        .trim()
}

/** 最后的兜底：正文里出现的《片名》全部列出来，按出现顺序去重。 */
private fun String.extractQuotedTitles(): List<AiRecommendationItem> {
    return Regex("""《([^》\n]{1,30})》""")
        .findAll(this)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotBlank() && !isBlockedContent(it, "", it) }
        .distinct()
        .take(MAX_AI_RECOMMENDATION_ITEMS)
        .map {
            AiRecommendationItem(
                name = it,
                year = "",
                area = "",
                genre = "",
                reason = "",
                score = "",
                searchKeyword = it,
            )
        }
        .toList()
}

private fun String.extractJsonObject(): String {
    val withoutFence = trim()
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()
    val start = withoutFence.indexOf('{')
    require(start >= 0) { "AI 推荐结果格式不正确" }
    // 联网模式下模型可能返回多段 JSON 或带引用文字，按括号配平只取第一个完整对象
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until withoutFence.length) {
        val c = withoutFence[i]
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
        } else {
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return withoutFence.substring(start, i + 1)
                }
            }
        }
    }
    // 括号没配平（被截断）：退回到最后一个 } 兜底
    val end = withoutFence.lastIndexOf('}')
    require(end > start) { "AI 推荐结果格式不正确" }
    return withoutFence.substring(start, end + 1)
}

private fun JsonObject.stringField(name: String): String {
    return get(name)?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
}

private val aiRecommendationJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

private const val MAX_AI_RECOMMENDATION_ITEMS = 10
