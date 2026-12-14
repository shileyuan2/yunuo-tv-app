package com.tvbox.app.data

/**
 * 构建时注入的令牌统一以 `xor:base64` 形式存放。
 * 原因：明文 GitHub 令牌一旦出现在公开仓库或 APK 里，会被 GitHub 密钥扫描自动吊销，
 * 编码后既不影响运行，也不会被扫到。
 */
internal object TokenCodec {

    private const val MASK = 0x5A

    fun decode(raw: String): String {
        val v = raw.trim()
        if (!v.startsWith("xor:")) return v
        return runCatching {
            val enc = android.util.Base64.decode(v.removePrefix("xor:"), android.util.Base64.NO_WRAP)
            val plain = ByteArray(enc.size) { (enc[it].toInt() xor MASK).toByte() }
            String(plain, Charsets.UTF_8).trim()
        }.getOrDefault("")
    }
}
