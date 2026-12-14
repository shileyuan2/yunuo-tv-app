package com.tvbox.app.data

import kotlinx.coroutines.CoroutineScope

/** 手机扫码添加视频接口：支持一次粘贴一整批（每行一条）。 */
internal fun videoApiConfigServer(
    scope: CoroutineScope,
    onSubmit: suspend (String) -> PhoneFormSubmission,
    onExpired: suspend () -> Unit = {},
    hostProvider: () -> String = ::phoneFormLocalAddress,
    ttlMillis: Long = PHONE_FORM_TTL_MILLIS,
): PhoneFormServer = PhoneFormServer(
    parentScope = scope,
    submitPath = "/save",
    renderForm = { token, values, error ->
        configPage(token, values["apiList"].orEmpty(), error)
    },
    savedPage = ::savedPage,
    onSubmit = { values -> onSubmit(values["apiList"].orEmpty()) },
    onExpired = onExpired,
    hostProvider = hostProvider,
    ttlMillis = ttlMillis,
)

private fun configPage(
    token: String,
    apiList: String = "",
    error: String? = null,
): String {
    return """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1" />
          <title>TVBox 视频接口配置</title>
          <style>
            body { margin: 0; font-family: sans-serif; background: #10141f; color: #f5f7fb; }
            main { max-width: 540px; margin: 0 auto; padding: 28px 18px; }
            h1 { font-size: 26px; margin: 0 0 10px; }
            p { color: #b8c0cf; line-height: 1.6; }
            .result { color: #9fe8c9; font-weight: 700; font-size: 17px; }
            label { display: block; margin: 18px 0 8px; font-weight: 700; }
            input, textarea { width: 100%; box-sizing: border-box; border: 1px solid #657084; border-radius: 10px; padding: 14px; font-size: 16px; background: #171d2a; color: #fff; }
            textarea { min-height: 220px; line-height: 1.6; font-family: ui-monospace, Menlo, monospace; font-size: 14px; }
            button { width: 100%; margin-top: 22px; border: 0; border-radius: 10px; padding: 15px; font-size: 18px; font-weight: 700; color: #051b17; background: #28d0b0; }
            .panel { background: #1a2130; border: 1px solid #2f3a4f; border-radius: 14px; padding: 18px; }
            .hint { font-size: 14px; color: #8f9bb0; }
            .error { color: #ffb4ab; font-weight: 700; }
            code { color: #9fe8c9; }
          </style>
        </head>
        <body>
          <main>
            <h1>批量添加视频接口</h1>
            <div class="panel">
              <p class="hint">每行一条，可以一次粘几十条。名称和地址用逗号或空格隔开；只写地址也行，会用域名当名称。</p>
              <p class="hint"><code>量子2,https://example.com/api.php/provide/vod/</code><br/>
              <code>如意2 https://yyy.com/api.php/provide/vod/</code><br/>
              <code>https://zzz.com/api.php/provide/vod/</code></p>
              <p class="hint">地址结尾少了斜杠也会自动补上；同一个地址重复粘贴会被跳过。一次最多 50 条。</p>
              ${error?.let { "<p class=\"error\">${it.phoneFormEscape()}</p>" }.orEmpty()}
              <form method="post" action="/save">
                <input type="hidden" name="token" value="$token" />
                <label for="apiList">接口列表</label>
                <textarea id="apiList" name="apiList" placeholder="名称,https://xxx.com/api.php/provide/vod/" maxlength="4000" required autofocus>${apiList.phoneFormEscape()}</textarea>
                <button type="submit">全部同步到电视</button>
              </form>
            </div>
          </main>
        </body>
        </html>
    """.trimIndent()
}

private fun savedPage(summary: String? = null): String {
    return """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1" />
          <title>已保存</title>
          <style>
            body { margin: 0; font-family: sans-serif; background: #10141f; color: #f5f7fb; }
            main { max-width: 520px; margin: 0 auto; padding: 34px 18px; }
            h1 { color: #28d0b0; }
            p { color: #b8c0cf; line-height: 1.6; }
            .result { color: #9fe8c9; font-weight: 700; font-size: 17px; }
          </style>
        </head>
        <body>
          <main>
            <h1>已同步到电视</h1>
            <p class="result">${(summary ?: "已添加").phoneFormEscape()}</p>
            <p>回到电视：设置 →「已添加的接口」能看到它们，用左右键控制每条是否参与搜索。</p>
          </main>
        </body>
        </html>
    """.trimIndent()
}
