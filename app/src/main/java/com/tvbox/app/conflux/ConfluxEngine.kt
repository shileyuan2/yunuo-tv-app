package com.tvbox.app.conflux

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Conflux 扩展引擎：用一个隐藏 WebView 当 JS 运行时，把 Conflux 协议（engine 1）
 * 的 widget / list / search / detail / playback 跑起来。
 *
 * 只做协议本身：脚本怎么取数据由扩展自己决定，我们只提供 ctx.http / ctx.storage / ctx.console。
 * 所有 WebView 操作都在主线程，调用按包串行，避免并发互相踩。
 */
class ConfluxEngine(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val httpExecutor = Executors.newFixedThreadPool(4)
    private val pendingHttp = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val sequence = AtomicInteger()
    private val mutex = Mutex()

    private var webView: WebView? = null
    private var pageReady: CompletableDeferred<Unit>? = null
    private var loadedPackageId: String? = null
    private var loadedScriptHash: Int? = null
    private var pageLoadingPackageId: String? = null

    /** 解析脚本里的 definePackage，拿到包描述，不保留运行时。 */
    suspend fun describe(script: String): JsonObject? {
        val raw = withContext(Dispatchers.Main) {
            ensureLoaded("__describe__", script)
            evalJsAwait("window.__cfDescribe ? window.__cfDescribe() : 'null'")
        } ?: return null
        return runCatching { json.parseToJsonElement(unescapeJsString(raw)).jsonObject }.getOrNull()
    }

    /** 调用扩展方法；method 为 search / load / tabs / sources。 */
    suspend fun invoke(
        packageId: String,
        script: String,
        extensionIndex: Int,
        method: String,
        input: JsonObject,
    ): JsonElement? = mutex.withLock {
        val callId = "c${sequence.incrementAndGet()}"
        val deferred = CompletableDeferred<JsonElement>()
        pendingCalls[callId] = deferred
        try {
            withContext(Dispatchers.Main) {
                ensureLoaded(packageId, script)
                val args = "window.__cfInvoke(${quote(callId)}, $extensionIndex, ${quote(method)}, ${quote(input.toString())});"
                evalJs(args)
            }
            val raw = withTimeoutOrNull(45_000) { deferred.await() }
                ?: throw IllegalStateException("扩展响应超时")
            val wrapper = runCatching { raw.jsonObject }.getOrNull() ?: return@withLock raw
            val ok = (wrapper["ok"] as? JsonPrimitive)?.booleanOrNull
            if (ok == false) {
                throw IllegalStateException((wrapper["message"] as? JsonPrimitive)?.content ?: "扩展执行失败")
            }
            wrapper["value"] ?: JsonNull
        } finally {
            pendingCalls.remove(callId)
        }
    }

    fun shutdown() {
        mainHandler.post {
            runCatching {
                webView?.removeJavascriptInterface("ConfluxHost")
                webView?.destroy()
            }
            webView = null
            loadedPackageId = null
        }
    }

    private suspend fun ensureLoaded(packageId: String, script: String) {
        val view = ensureWebView()
        pageReady?.await()
        // 同一个包名但脚本变了（比如连续 describe 不同包）必须重新注入，否则会读到上一个包的 definePackage。
        if (loadedPackageId == packageId && loadedScriptHash == script.hashCode()) return
        // 换包：重新注入脚本，清掉上一个包的全局状态。
        evalJs("window.__pkg = null; window.__pending = {}; window.__settings = {};")
        evalJs("(function(){ try { $script\n } catch (e) { console && console.error && console.error('load fail: ' + e); } })();")
        loadedPackageId = packageId
        loadedScriptHash = script.hashCode()
        pageLoadingPackageId = packageId
        if (view.url == null) return
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun ensureWebView(): WebView {
        webView?.let { if (pageReady != null) return it }
        val ready = CompletableDeferred<Unit>()
        val view = WebView(context)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.blockNetworkImage = true
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!ready.isCompleted) ready.complete(Unit)
            }
        }
        view.addJavascriptInterface(Bridge(), "ConfluxHost")
        webView = view
        pageReady = ready
        view.loadDataWithBaseURL("https://conflux.local/", BOOTSTRAP_HTML, "text/html", "utf-8", null)
        ready.await()
        evalJs(BOOTSTRAP_JS)
        return view
    }

    private fun evalJs(script: String) {
        val view = webView ?: return
        view.evaluateJavascript(script, null)
    }

    private suspend fun evalJsAwait(script: String): String? = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String>()
        webView?.evaluateJavascript(script) { value -> if (!deferred.isCompleted) deferred.complete(value ?: "null") }
            ?: deferred.complete("null")
        withTimeoutOrNull(10_000) { deferred.await() }
    }

    private fun unescapeJsString(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            val inner = trimmed.substring(1, trimmed.length - 1)
            return inner
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\/", "/")
        }
        return trimmed
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '<' -> append("\\u003c")
                '>' -> append("\\u003e")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }

    private fun postJs(script: String) {
        mainHandler.post { evalJs(script) }
    }

    @Suppress("unused")
    private inner class Bridge {

        @JavascriptInterface
        fun httpGet(requestId: String, url: String, optionsJson: String) {
            runHttp(requestId, "GET", url, null, optionsJson)
        }

        @JavascriptInterface
        fun httpPost(requestId: String, url: String, body: String, optionsJson: String) {
            runHttp(requestId, "POST", url, body, optionsJson)
        }

        @JavascriptInterface
        fun invokeResult(callId: String, payload: String) {
            val deferred = pendingCalls.remove(callId) ?: return
            val element = runCatching { json.parseToJsonElement(payload) }.getOrNull() ?: JsonNull
            if (!deferred.isCompleted) deferred.complete(element)
        }

        @JavascriptInterface
        fun log(level: String, message: String) {
            Log.d("Conflux", "[$level] $message")
        }

        @JavascriptInterface
        fun storageGet(packageId: String, key: String): String {
            val prefs = storagePrefs(packageId)
            return prefs.getString(key, "") ?: ""
        }

        @JavascriptInterface
        fun storageSet(packageId: String, key: String, value: String) {
            storagePrefs(packageId).edit().putString(key, value).apply()
        }

        @JavascriptInterface
        fun storageRemove(packageId: String, key: String) {
            storagePrefs(packageId).edit().remove(key).apply()
        }

        private fun storagePrefs(packageId: String) =
            context.getSharedPreferences("conflux_storage_${packageId.hashCode()}", Context.MODE_PRIVATE)

        private fun runHttp(
            requestId: String,
            method: String,
            url: String,
            body: String?,
            optionsJson: String,
        ) {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                postJs("window.__httpResult(${quote(requestId)}, ${quote("""{"error":"只允许 http/https 请求"}""")});")
                return
            }
            val options = runCatching { json.parseToJsonElement(optionsJson).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            // 插件普遍用 options.query 传分页/筛选参数，宿主必须自己拼到 URL 上，否则每页拿到的都是第一页。
            val requestUrl = buildString {
                append(url)
                val query = options["query"]?.let { element -> runCatching { element.jsonObject }.getOrNull() }
                if (query != null && query.isNotEmpty()) {
                    append(if (url.contains('?')) '&' else '?')
                    val parts = mutableListOf<String>()
                    query.entries.forEach { (key, value) ->
                        val encodedKey = java.net.URLEncoder.encode(key, "UTF-8")
                        val items: List<String> = runCatching { value.jsonArray }.getOrNull()
                            ?.map { element -> (element as? JsonPrimitive)?.content ?: element.toString() }
                            ?: listOf((value as? JsonPrimitive)?.content ?: value.toString())
                        items.forEach { text ->
                            parts += "$encodedKey=" + java.net.URLEncoder.encode(text, "UTF-8")
                        }
                    }
                    append(parts.joinToString("&"))
                }
            }
            val headers = options["headers"]?.let { element ->
                runCatching { element.jsonObject.entries }.getOrNull()
            }
            val timeoutMs = options["timeoutMs"]?.let { (it as? JsonPrimitive)?.intOrNull }?.coerceIn(3_000, 30_000) ?: 20_000
            httpExecutor.execute {
                val result = try {
                    val builder = Request.Builder().url(requestUrl)
                    headers?.forEach { (name, value) ->
                        val text = (value as? JsonPrimitive)?.content ?: return@forEach
                        runCatching { builder.header(name, text) }
                    }
                    val request = when (method) {
                        "POST" -> builder.post(
                            (body ?: options["body"]?.let { if (it is JsonPrimitive) it.content else it.toString() } ?: "")
                                .toRequestBody("application/json; charset=utf-8".toMediaType()),
                        ).build()
                        else -> builder.get().build()
                    }
                    val client = httpClient.newBuilder()
                        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .build()
                    client.newCall(request).execute().use { response ->
                        val payload = response.body?.string().orEmpty()
                        val headerJson = buildJsonObject {
                            response.headers.names().forEach { name ->
                                put(name.lowercase(), response.headers.get(name).orEmpty())
                            }
                        }
                        buildJsonObject {
                            put("status", response.code)
                            put("headers", headerJson)
                            put("data", payload)
                        }
                    }
                } catch (error: Throwable) {
                    ConfluxLog.add("HTTP $method $requestUrl -> ${error.message ?: "网络请求失败"}")
                    buildJsonObject { put("error", error.message ?: "网络请求失败") }
                }
                if (result["error"] == null) {
                    ConfluxLog.add("HTTP $method ${requestUrl.take(120)} -> ${(result["status"] as? JsonPrimitive)?.content ?: "?"}")
                }
                postJs("window.__httpResult(${quote(requestId)}, ${quote(result.toString())});")
            }
        }
    }

    private companion object {
        const val BOOTSTRAP_HTML = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>"

        val BOOTSTRAP_JS = """
(function () {
  if (window.__cfReady) return;
  window.__cfReady = true;
  window.__pkg = null;
  window.__pending = {};
  window.__seq = 0;
  window.__settings = {};
  window.definePackage = function (p) { window.__pkg = p; };
  /* 插件脚本会用全局 ExtensionError 抛业务错误，运行时必须提供，否则直接 ReferenceError。 */
  window.ExtensionError = function (payload) {
    payload = payload || {};
    this.name = 'ExtensionError';
    this.code = payload.code || 'internal';
    this.message = payload.message || ('扩展错误 ' + this.code);
    this.retryable = !!payload.retryable;
  };
  window.ExtensionError.prototype = Object.create(Error.prototype);
  ExtensionError = window.ExtensionError;
  function httpReq(method, url, body, options) {
    return new Promise(function (resolve, reject) {
      var id = 'h' + (++window.__seq);
      window.__pending[id] = { resolve: resolve, reject: reject };
      var opts = JSON.stringify(options || {});
      try {
        if (method === 'GET') ConfluxHost.httpGet(id, String(url), opts);
        else ConfluxHost.httpPost(id, String(url), body == null ? '' : String(body), opts);
      } catch (e) {
        delete window.__pending[id];
        reject(e);
      }
    });
  }
  window.__httpResult = function (id, payload) {
    var p = window.__pending[id];
    if (!p) return;
    delete window.__pending[id];
    var r;
    try { r = JSON.parse(payload); } catch (e) { p.reject(new Error('宿主返回格式错误')); return; }
    if (r && r.error) { p.reject(new Error(r.error)); return; }
    p.resolve({ status: r.status, headers: r.headers || {}, data: r.data });
  };
  function toText(args) {
    return Array.prototype.map.call(args, function (a) {
      return typeof a === 'string' ? a : JSON.stringify(a);
    }).join(' ');
  }
  window.__cfCtx = function () {
    return {
      locale: 'zh-CN',
      settings: window.__settings,
      http: {
        get: function (url, options) { return httpReq('GET', url, null, options); },
        post: function (url, body, options) { return httpReq('POST', url, body, options); }
      },
      storage: {
        get: function (k) {
          try {
            var v = ConfluxHost.storageGet(window.__pkg.id, String(k));
            return (v === '' || v == null) ? null : JSON.parse(v);
          } catch (e) { return null; }
        },
        set: function (k, v) { ConfluxHost.storageSet(window.__pkg.id, String(k), JSON.stringify(v)); },
        remove: function (k) { ConfluxHost.storageRemove(window.__pkg.id, String(k)); }
      },
      console: {
        log: function () { ConfluxHost.log('log', toText(arguments)); },
        info: function () { ConfluxHost.log('info', toText(arguments)); },
        warn: function () { ConfluxHost.log('warn', toText(arguments)); },
        error: function () { ConfluxHost.log('error', toText(arguments)); }
      },
      // 故意不提供 ctx.html.load：黑桃、磁力熊这些包只有在“没有原生解析器”时才走内置解析，
      // 给个抛错的假实现反而会让它们直接失败。
      html: {}
    };
  };
  window.__cfDescribe = function () {
    var p = window.__pkg;
    if (!p) return JSON.stringify(null);
    var exts = (p.extensions || []).map(function (e, i) {
      return {
        index: i, type: e.type, id: e.id, title: e.title, style: e.style || null,
        headerIntent: e.headerIntent || null,
        ref: (e.ref && e.ref.id) ? { source: e.ref.source || 'custom', id: e.ref.id } : null
      };
    });
    return JSON.stringify({
      id: p.id,
      title: p.title,
      version: p.version,
      engine: p.engine,
      network: (p.permissions && p.permissions.network) || [],
      extensions: exts
    });
  };
  window.__cfInvoke = function (callId, extIndex, method, inputJson) {
    try {
      var pkg = window.__pkg;
      if (!pkg || !pkg.extensions) {
        ConfluxHost.invokeResult(callId, JSON.stringify({ ok: false, message: '扩展未加载' }));
        return;
      }
      var ext = pkg.extensions[extIndex];
      var fn = ext && ext[method];
      if (typeof fn !== 'function') {
        ConfluxHost.invokeResult(callId, JSON.stringify({ ok: false, message: '扩展不支持 ' + method }));
        return;
      }
      var input = JSON.parse(inputJson || '{}');
      var ctx = window.__cfCtx();
      Promise.resolve(fn.call(ext, ctx, input)).then(function (value) {
        ConfluxHost.invokeResult(callId, JSON.stringify({ ok: true, value: value === undefined ? null : value }));
      }, function (error) {
        var msg = '';
        if (error && error.message) msg = String(error.message);
        else if (error && error.code) msg = '扩展错误 ' + error.code;
        else {
          try { msg = JSON.stringify(error); } catch (e) { msg = String(error); }
        }
        if (!msg || msg === 'undefined' || msg === 'null') msg = '扩展返回了空异常';
        ConfluxHost.invokeResult(callId, JSON.stringify({
          ok: false,
          message: msg,
          code: (error && error.code) || 'internal'
        }));
      });
    } catch (e) {
      ConfluxHost.invokeResult(callId, JSON.stringify({ ok: false, message: String((e && e.message) || e) }));
    }
  };
})();
"""

        fun emptyArray(): JsonArray = JsonArray(emptyList())
    }
}
