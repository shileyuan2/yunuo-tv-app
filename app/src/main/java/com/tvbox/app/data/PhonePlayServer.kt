package com.tvbox.app.data

import kotlinx.coroutines.CoroutineScope

/** 仅在「直链播放」对话框打开时，给手机提供一个粘贴播放地址的网页。 */
class PhonePlayServer(
    parentScope: CoroutineScope,
    onSubmit: suspend (String) -> String?,
    onDelivered: suspend () -> Unit,
    onExpired: suspend () -> Unit = {},
    hostProvider: () -> String = ::phoneFormLocalAddress,
    ttlMillis: Long = PHONE_FORM_TTL_MILLIS,
) {
    private val server = PhoneFormServer(
        parentScope = parentScope,
        submitPath = "/play",
        renderForm = { token, _, error -> page(token, error) },
        savedPage = { _ ->
            phoneFormDocument(
                "<main class=panel><h1>已经送去播放</h1><p>电视上应该已经起播了。</p>" +
                    "<p>想换一个地址，回电视上点一次「直链播放」重新扫码。</p></main>",
            )
        },
        onSubmit = { values ->
            val url = values["url"].orEmpty().lineSequence().firstOrNull { it.isNotBlank() }
                .orEmpty().trim()
            if (url.length < 8 || url.length > 2000 ||
                !(url.startsWith("http://") || url.startsWith("https://"))
            ) {
                PhoneFormSubmission.Invalid("请填写完整的 http(s) 播放地址，例如 .m3u8 或 .mp4 链接。")
            } else {
                onSubmit(url)?.let { PhoneFormSubmission.Inactive(it) } ?: PhoneFormSubmission.Accepted()
            }
        },
        onDelivered = onDelivered,
        onExpired = onExpired,
        closeAfterDelivery = false,
        hostProvider = hostProvider,
        ttlMillis = ttlMillis,
    )

    val isSessionActive: Boolean get() = server.isSessionActive

    fun start(): PhoneSearchSession = PhoneSearchSession(server.start())

    fun stop() = server.stop()

    private fun page(token: String, error: String?): String = phoneFormDocument("""
        <main class="panel" role="dialog" aria-labelledby="title"><h1 id="title">在电视上播放</h1>
        <p>把视频直链粘到下面（.m3u8 或 .mp4 都可以），提交后电视立即开始播放。</p>${error?.let { "<p class=error>${it.phoneFormEscape()}</p>" }.orEmpty()}
        <form method="post" action="/play"><input type="hidden" name="token" value="$token">
        <label for="url">播放地址</label><textarea id="url" name="url" rows="4" placeholder="https://example.com/xxx/index.m3u8" maxlength="2000" required autofocus></textarea>
        <button type="submit">在电视上播放</button></form><p>请保持电视停留在扫码窗口。二维码 5 分钟有效。</p></main>
    """.trimIndent())
}
