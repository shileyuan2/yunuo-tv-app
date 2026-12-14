package com.tvbox.app.data

import com.tvbox.app.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 把诊断日志以 issue 形式发到项目仓库。用户只要在电视上按一下，
 * 不用拍照、不用连电脑，日志原文就到了。
 */
object DiagUploader {

    private val client = OkHttpClient.Builder()
        .dns(DohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun upload(report: String): String {
        val token = TokenCodec.decode(BuildConfig.DIAG_TOKEN)
        require(token.isNotBlank()) { "未配置诊断上传令牌" }
        val payload = JSONObject().apply {
            put("title", "诊断 ${System.currentTimeMillis()}")
            put("body", "```\n" + report.take(60000) + "\n```")
            put("labels", org.json.JSONArray().put("diag"))
        }.toString()
        val request = Request.Builder()
            .url("https://api.github.com/repos/shileyuan2/yunuo-tv-app/issues")
            .header("Authorization", "token $token")
            .header("Accept", "application/vnd.github+json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("HTTP ${response.code} ${body.take(120)}")
            }
            val number = runCatching { JSONObject(body).optInt("number") }.getOrDefault(0)
            DiagLog.add("diag uploaded #$number")
            return "日志已上传（#$number），跟我说一声就行"
        }
    }
}
