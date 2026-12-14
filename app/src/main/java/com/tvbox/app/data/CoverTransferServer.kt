package com.tvbox.app.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 封面「取原图 → 手机修图 → 传回电视」的局域网通道。
 *
 * 手机扫码后打开一个网页：
 *   - 上面是这部片的海报原图，长按可以直接存进手机相册；
 *   - 下面是选择新图上传，传完电视上立刻生效。
 *
 * 原图由电视端自己下载再转发给手机，不走手机直连影视站：
 * 那些站大多有防盗链和 UA 校验，手机浏览器直连十有八九是 403 或者一个缩略图。
 *
 * 与 PhoneFormServer 分开实现，因为那个只接受 4KB 表单，传不了图片。
 */
class CoverTransferServer(
    private val cacheDir: File,
    private val movieName: String,
    private val posterUrl: String,
    private val pageTitle: String = "YONOTV",
    private val onSaved: (ByteArray) -> Unit,
    private val onClosed: () -> Unit = {},
    parentScope: CoroutineScope,
    private val ttlMillis: Long = 10 * 60_000L,
) {

    private val scope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) +
            Dispatchers.IO,
    )
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val closed = AtomicBoolean(false)
    private val transferred = AtomicBoolean(false)
    private val received = AtomicInteger(0)
    private val lock = Any()
    private var listener: ServerSocket? = null
    private var cachedOriginal: File? = null
    private val token = java.util.UUID.randomUUID().toString().replace("-", "")

    val isActive: Boolean get() = !closed.get()

    /** 启动并从手机可访问的地址返回二维码内容。 */
    fun start(): String {
        val socket = ServerSocket()
        try {
            val host = phoneFormLocalAddress()
            // 绑通配地址：手机从哪块网卡进来都能连，不再只认某一根网线
            socket.bind(InetSocketAddress(0), 8)
            synchronized(lock) { listener = socket }
            scope.launch {
                while (scope.isActive && !socket.isClosed) {
                    val client = try { socket.accept() } catch (_: Exception) { break }
                    if (closed.get() || clients.size >= 6) {
                        runCatching { client.close() }
                        continue
                    }
                    clients.add(client)
                    launch { handle(client) }
                }
            }
            scope.launch {
                delay(ttlMillis)
                stop()
            }
            return "http://$host:${socket.localPort}/?t=$token"
        } catch (error: Throwable) {
            runCatching { socket.close() }
            stop()
            throw error
        }
    }

    fun stop() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            runCatching { listener?.close() }
            listener = null
        }
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        scope.launch { onClosed() }
    }

    private suspend fun handle(socket: Socket) {
        try {
            socket.soTimeout = 20_000
            val input = socket.getInputStream()
            val head = readLine(input, 4096)
            val parts = head.split(' ')
            if (parts.size < 3) return
            val method = parts[0]
            val target = parts[1]
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "")
            val headers = readHeaders(input)

            if (!queryContainsToken(query)) {
                respondText(socket, 403, "链接已过期，请在电视上重新打开二维码。")
                return
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") ->
                    respondHtml(socket, page())

                method == "GET" && path == "/img" -> serveOriginal(socket)

                method == "POST" && path == "/upload" -> receiveUpload(socket, input, headers)

                method == "GET" && path == "/favicon.ico" -> respondText(socket, 204, "")
                else -> respondText(socket, 404, "页面不存在。")
            }
        } catch (error: Throwable) {
            Log.w("YonoCover", "请求处理失败", error)
        } finally {
            clients.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun queryContainsToken(query: String): Boolean =
        query.split('&').any { it == "t=$token" }

    /** 把海报原图下到本地缓存，再原样吐给手机。 */
    private suspend fun serveOriginal(socket: Socket) {
        val file = withContext(Dispatchers.IO) { ensureOriginal() }
        if (file == null || !file.isFile) {
            respondText(socket, 404, "拿不到这张海报的原图，可能源站已失效。")
            return
        }
        val bytes = file.readBytes()
        respondBinary(socket, "image/jpeg", bytes)
    }

    private fun ensureOriginal(): File? {
        cachedOriginal?.let { if (it.isFile && it.length() > 0) return it }
        if (posterUrl.isBlank()) return null
        val target = File(cacheDir, "cover_source_$token.jpg")
        return runCatching {
            val client = OkHttpClient.Builder()
                .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            // 很多资源站校验 UA 和 Referer，不带会直接 403 或只给缩略图
            val origin = runCatching {
                val uri = java.net.URI(posterUrl)
                "${uri.scheme}://${uri.host}/"
            }.getOrDefault("")
            val builder = Request.Builder()
                .url(posterUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
            if (origin.isNotBlank()) builder.header("Referer", origin)
            val request = builder.build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                target.outputStream().use { out -> body.byteStream().copyTo(out) }
            }
            if (target.length() > 0) {
                cachedOriginal = target
                target
            } else null
        }.getOrNull()
    }

    private fun receiveUpload(socket: Socket, input: InputStream, headers: Map<String, String>) {
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length <= 0) {
            respondJson(socket, 400, """{"ok":false,"message":"没有收到图片"}""")
            return
        }
        if (length > MAX_UPLOAD_BYTES) {
            respondJson(socket, 413, """{"ok":false,"message":"图片太大，请控制在 20MB 以内"}""")
            return
        }
        val buffer = ByteArrayOutputStream(length.toInt().coerceAtMost(1 shl 20))
        val chunk = ByteArray(64 * 1024)
        var total = 0L
        while (total < length) {
            val read = input.read(chunk, 0, minOf(chunk.size.toLong(), length - total).toInt())
            if (read <= 0) break
            buffer.write(chunk, 0, read)
            total += read
            received.set(total.toInt())
        }
        val bytes = buffer.toByteArray()
        if (bytes.isEmpty()) {
            respondJson(socket, 400, """{"ok":false,"message":"图片内容为空"}""")
            return
        }
        runCatching { onSaved(bytes) }
            .onSuccess {
                transferred.set(true)
                respondJson(socket, 200, """{"ok":true,"message":"已替换，回电视上看看"}""")
            }
            .onFailure {
                Log.w("YonoCover", "保存封面失败", it)
                respondJson(socket, 500, """{"ok":false,"message":"电视端保存失败：${it.message}"}""")
            }
    }

    private fun page(): String = """
<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>$pageTitle · 换封面</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { margin:0; background:#0A0A0C; color:#EDEAE4;
         font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;
         padding:24px 18px 40px; }
  h1 { font-size:19px; font-weight:600; margin:0 0 4px; }
  .sub { color:#8A857C; font-size:13px; margin-bottom:20px; }
  .card { background:#141416; border:1px solid #232326; border-radius:18px;
          padding:14px; margin-bottom:16px; }
  .poster { width:100%; border-radius:12px; display:block; background:#1B1B1F; min-height:180px; object-fit:contain; }
  .hint { color:#8A857C; font-size:12px; margin-top:10px; text-align:center; }
  .btn { display:block; width:100%; padding:15px; border-radius:14px; border:none;
         background:#FFC24B; color:#14120C; font-size:16px; font-weight:600;
         text-align:center; margin-top:8px; }
  .btn:disabled { opacity:.45; }
  .ghost { background:#1E1E22; color:#EDEAE4; border:1px solid #2C2C31; }
  input[type=file] { display:none; }
  .bar { height:3px; background:#232326; border-radius:3px; overflow:hidden; margin-top:12px; display:none; }
  .bar > i { display:block; height:100%; width:0; background:#FFC24B; transition:width .2s; }
  .msg { font-size:13px; margin-top:10px; text-align:center; min-height:18px; }
  .ok { color:#7FD1A0; } .err { color:#FF7B72; }
  .label { font-size:13px; color:#8A857C; margin-bottom:8px; }
</style></head>
<body>
  <h1>$pageTitle · 换封面</h1>
  <div class="sub">$movieName</div>

  <div class="card">
    <div class="label">原图（长按可直接存到相册）</div>
    <img class="poster" src="/img?t=$token" alt="原海报">
    <div class="hint">在电脑上修好这张图，再从下面传回来</div>
  </div>

  <div class="card">
    <div class="label">上传修好的图</div>
    <input id="f" type="file" accept="image/*">
    <button class="btn ghost" id="pick">选择图片</button>
    <button class="btn" id="send" disabled>上传并替换</button>
    <div class="bar" id="bar"><i id="barIn"></i></div>
    <div class="msg" id="msg"></div>
  </div>

<script>
const T = "$token";
const f = document.getElementById('f');
const pick = document.getElementById('pick');
const send = document.getElementById('send');
const msg = document.getElementById('msg');
const bar = document.getElementById('bar');
const barIn = document.getElementById('barIn');

pick.onclick = () => f.click();
f.onchange = () => {
  if (f.files.length) {
    send.disabled = false;
    pick.textContent = f.files[0].name;
  } else {
    send.disabled = true;
    pick.textContent = '选择图片';
  }
};

send.onclick = async () => {
  if (!f.files.length) return;
  send.disabled = true;
  msg.className = 'msg';
  msg.textContent = '上传中…';
  bar.style.display = 'block';
  barIn.style.width = '10%';

  try {
    const file = f.files[0];
    const xhr = new XMLHttpRequest();
    const done = new Promise((resolve, reject) => {
      xhr.upload.onprogress = e => {
        if (e.lengthComputable) barIn.style.width = (e.loaded / e.total * 90) + '%';
      };
      xhr.onload = () => resolve(xhr);
      xhr.onerror = () => reject(new Error('网络中断'));
      xhr.open('POST', '/upload?t=' + T);
      xhr.setRequestHeader('Content-Type', 'application/octet-stream');
      xhr.send(file);
    });
    const res = await done;
    barIn.style.width = '100%';
    const data = JSON.parse(res.responseText || '{}');
    if (data.ok) {
      msg.className = 'msg ok';
      msg.textContent = data.message || '已替换';
    } else {
      msg.className = 'msg err';
      msg.textContent = data.message || '上传失败';
      send.disabled = false;
    }
  } catch (e) {
    msg.className = 'msg err';
    msg.textContent = '上传失败：' + e.message;
    send.disabled = false;
  }
};
</script>
</body></html>
""".trimIndent()

    // ---------- HTTP 基础设施 ----------

    private fun readLine(input: InputStream, limit: Int): String {
        val out = StringBuilder()
        while (out.length < limit) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) out.append(b.toChar())
        }
        return out.toString()
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        var count = 0
        while (count < 64) {
            val line = readLine(input, 4096)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            count++
        }
        return headers
    }

    private fun respondText(socket: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code ${statusText(code)}\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(header); write(bytes); flush()
        }
    }

    private fun respondHtml(socket: Socket, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(header); write(bytes); flush()
        }
    }

    private fun respondJson(socket: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $code ${statusText(code)}\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(header); write(bytes); flush()
        }
    }

    private fun respondBinary(socket: Socket, mime: String, bytes: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: $mime\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(header); write(bytes); flush()
        }
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    private companion object {
        const val MAX_UPLOAD_BYTES = 20L * 1024 * 1024
    }
}
