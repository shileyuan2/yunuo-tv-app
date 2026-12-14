package com.tvbox.app.data

import kotlinx.coroutines.CoroutineScope

/**
 * 手机扫码填 LED 读数带的股票代码（最多 4 个）。
 * 电视上敲 6 位代码太难受，沿用「扫码在手机上填」这套表单服务。
 */
internal fun ledStocksServer(
    scope: CoroutineScope,
    initial: List<String> = emptyList(),
    onSubmit: suspend (String) -> PhoneFormSubmission,
    onExpired: suspend () -> Unit = {},
    hostProvider: () -> String = ::phoneFormLocalAddress,
    ttlMillis: Long = PHONE_FORM_TTL_MILLIS,
): PhoneFormServer = PhoneFormServer(
    parentScope = scope,
    submitPath = "/save",
    renderForm = { token, values, error ->
        val codes = List(4) { index ->
            values["stock${index + 1}"] ?: initial.getOrNull(index).orEmpty()
        }
        ledStocksPage(token, codes, error)
    },
    savedPage = ::ledStocksSavedPage,
    onSubmit = { values ->
        val codes = List(4) { index -> values["stock${index + 1}"].orEmpty().trim() }
            .filter { it.isNotEmpty() }
        onSubmit(codes.joinToString(","))
    },
    onExpired = onExpired,
    hostProvider = hostProvider,
    ttlMillis = ttlMillis,
)

private fun ledStocksPage(token: String, codes: List<String>, error: String?): String {
    val inputs = codes.mapIndexed { index, value ->
        """
        <label for="stock${index + 1}">第 ${index + 1} 只</label>
        <input id="stock${index + 1}" name="stock${index + 1}" value="${value.phoneFormEscape()}"
               inputmode="numeric" autocomplete="off" placeholder="例如 600519" maxlength="10" />
        """.trimIndent()
    }.joinToString("\n")
    return """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width, initial-scale=1" />
          <title>YONOTV 首页股票</title>
          <style>
            body { margin: 0; font-family: sans-serif; background: #10141f; color: #f5f7fb; }
            main { max-width: 540px; margin: 0 auto; padding: 28px 18px; }
            h1 { font-size: 24px; margin: 0 0 10px; }
            p { color: #b8c0cf; line-height: 1.6; }
            label { display: block; margin: 16px 0 8px; font-weight: 700; }
            input { width: 100%; box-sizing: border-box; border: 1px solid #657084; border-radius: 10px; padding: 14px; font-size: 17px; background: #171d2a; color: #fff; letter-spacing: 1px; }
            button { width: 100%; margin-top: 24px; border: 0; border-radius: 10px; padding: 15px; font-size: 18px; font-weight: 700; color: #051b17; background: #1ED760; }
            .panel { background: #1a2130; border: 1px solid #2f3a4f; border-radius: 14px; padding: 18px; }
            .hint { font-size: 14px; color: #8f9bb0; }
            .error { color: #ffb4ab; font-weight: 700; }
          </style>
        </head>
        <body>
          <main>
            <h1>首页 LED 显示的股票</h1>
            <div class="panel">
              <p>填 1~4 个 A 股代码，电视右下角就会显示「简称 + 现价 + 今日涨跌幅」。</p>
              <p class="hint">直接填 6 位数字就行，会自动补 sh/sz/bj 前缀。留空即表示不放。</p>
              ${error?.let { "<p class=\"error\">${it.phoneFormEscape()}</p>" }.orEmpty()}
              <form method="post" action="/save">
                <input type="hidden" name="token" value="$token" />
                $inputs
                <button type="submit">保存到电视</button>
              </form>
            </div>
          </main>
        </body>
        </html>
    """.trimIndent()
}

private fun ledStocksSavedPage(summary: String? = null): String {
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
            h1 { color: #1ED760; }
            p { color: #b8c0cf; line-height: 1.6; }
          </style>
        </head>
        <body>
          <main>
            <h1>已保存到电视</h1>
            <p>回到电视，首页右下角就会显示这几只股票。</p>
          </main>
        </body>
        </html>
    """.trimIndent()
}
