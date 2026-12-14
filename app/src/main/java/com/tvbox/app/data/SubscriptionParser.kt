package com.tvbox.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * 订阅内容识别：同一个 json 可能是
 * 1) Conflux 扩展订阅（packages）
 * 2) 影视仓 / TVBox 的 sites 配置（api 指向 api.php/provide/vod）
 * 3) 订阅聚合（urls 里再套一层订阅地址）
 * 这里只做识别，不做网络请求。
 */
object SubscriptionParser {

    data class Parsed(
        val confluxJson: String? = null,
        val cmsSources: List<Pair<String, String>> = emptyList(),
        val nestedUrls: List<String> = emptyList(),
        val keys: List<String> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): Parsed {
        val root = runCatching { json.parseToJsonElement(text.trimStart('\uFEFF')) }.getOrNull()
            ?: return Parsed(keys = listOf("内容不是合法 JSON"))
        val obj = root as? JsonObject
        val keys = obj?.keys?.toList().orEmpty()

        // 1) Conflux
        val packages = obj?.get("packages") as? JsonArray
        if (packages != null && packages.isNotEmpty()) {
            return Parsed(confluxJson = text, keys = keys)
        }

        // 3) 聚合订阅：urls 里是子订阅
        val nested = mutableListOf<String>()
        val urls = obj?.get("urls")
        if (urls is JsonArray) {
            urls.forEach { item ->
                val url = when (item) {
                    is JsonPrimitive -> item.contentOrNull()
                    is JsonObject -> (item["url"] as? JsonPrimitive)?.contentOrNull()
                    else -> null
                }
                if (!url.isNullOrBlank()) nested += url
            }
        }
        if (nested.isNotEmpty()) return Parsed(nestedUrls = nested, keys = keys)

        // 2) CMS 站点：sites 数组，或直接的 {name, api} 数组
        val sites = when {
            obj?.get("sites") is JsonArray -> (obj["sites"] as JsonArray)
            root is JsonArray -> root
            else -> null
        }
        if (sites != null) {
            val entries = mutableListOf<Pair<String, String>>()
            sites.forEach { item ->
                val site = item as? JsonObject ?: return@forEach
                val api = (site["api"] as? JsonPrimitive)?.contentOrNull()?.trim().orEmpty()
                if (api.isBlank()) return@forEach
                if (!api.startsWith("http://", true) && !api.startsWith("https://", true)) return@forEach
                // type 1 = 苹果CMS JSON；没有 type 的按地址特征判断。spider(3)/xml(0) 不要。
                val type = (site["type"] as? JsonPrimitive)?.contentOrNull()
                val looksCms = api.contains("api.php", true) || api.contains("/provide/vod", true)
                if (type != null && type != "1" && !looksCms) return@forEach
                if (type == null && !looksCms) return@forEach
                val name = (site["name"] as? JsonPrimitive)?.contentOrNull()?.trim()
                    .orEmpty().ifBlank { api.substringAfter("://").substringBefore('/') }
                entries += name to api
            }
            if (entries.isNotEmpty()) return Parsed(cmsSources = entries.distinctBy { it.second.lowercase() }, keys = keys)
        }

        return Parsed(keys = keys)
    }

    private fun JsonPrimitive.contentOrNull(): String? =
        runCatching { content }.getOrNull()?.takeIf { it.isNotBlank() }

    fun summarize(parsed: Parsed): String = when {
        parsed.confluxJson != null -> "Conflux 扩展订阅"
        parsed.cmsSources.isNotEmpty() -> "影视仓/CMS 站点配置，共 ${parsed.cmsSources.size} 条"
        parsed.nestedUrls.isNotEmpty() -> "订阅聚合，含 ${parsed.nestedUrls.size} 个子订阅"
        parsed.keys.isNotEmpty() -> "无法识别的 JSON（字段：${parsed.keys.take(6).joinToString("、")}）"
        else -> "无法识别的内容"
    }

    @Suppress("unused")
    private fun JsonElement.asObj(): JsonObject? = runCatching { jsonObject }.getOrNull()
}
