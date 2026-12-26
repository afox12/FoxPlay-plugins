package com.github.tvbox.osc.mobile.ext.manga.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 独立无界面 ES2022 JS 漫画图源与 Legado 3.0 脚本沙箱：
 * - 通过 NativeBridge 内存槽位传递大体积 HTML/JSON，绝不拼入 evaluateJavascript 字面量，杜绝主线程/JNI 内存崩溃
 * - 支持自定义 JS 漫画模块 (`module.exports = { search, explore, chapters, pages }`)
 * - 完整兼容开源阅读 Legado 3.0 `@js:` / `<js>...</js>` 图源解密脚本 (`java.ajax`, `java.base64Decode`, `cookie`, `cache`)
 */
object JsMangaSourceSandbox {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val httpPool = Executors.newCachedThreadPool { r ->
        Thread(r, "fp-manga-js-http").apply { isDaemon = true }
    }
    private val callSeq = AtomicLong(1L)
    private val pendingPayloads = ConcurrentHashMap<String, String>()
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val loadedModules = ConcurrentHashMap<String, String>()
    private val kvStore = ConcurrentHashMap<String, String>()
    private val initMutex = Mutex()

    @Volatile private var webView: WebView? = null
    @Volatile private var bridgeReady: CompletableDeferred<Boolean>? = null

    fun invalidateSource(sourceId: String) {
        loadedModules.remove(sourceId)
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun ensureSandbox(context: Context): WebView = initMutex.withLock {
        webView?.let { existing ->
            if (bridgeReady?.await() == true) return existing
        }
        val ready = CompletableDeferred<Boolean>()
        bridgeReady = ready
        val created = withContext(Dispatchers.Main) {
            WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.blockNetworkImage = true
                addJavascriptInterface(NativeBridge(), "__fpMangaNative")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!ready.isCompleted) ready.complete(true)
                    }
                }
                loadDataWithBaseURL(
                    "https://foxplay.local/",
                    "<!DOCTYPE html><html><head><meta charset='utf-8'><script>$BOOTSTRAP_JS</script></head><body></body></html>",
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        }
        withTimeoutOrNull(8_000L) { ready.await() }
        webView = created
        created
    }

    private suspend fun ensureModuleLoaded(context: Context, source: MangaSourceRecord) {
        val wv = ensureSandbox(context)
        val digest = MangaHttp.md5Hex(source.rawContent)
        if (loadedModules[source.id] == digest) return
        val resJson = invokeJs(
            wv,
            "__fpLoadMangaModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("code", source.rawContent),
            timeoutMs = 10_000L,
        )
        val res = JSONObject(resJson)
        if (!res.optBoolean("ok", false)) {
            error(res.optString("error", "JS 图源初始化失败"))
        }
        loadedModules[source.id] = digest
    }

    fun evalLegadoSnippetBlocking(
        context: Context,
        sourceId: String,
        sourceUrl: String = "",
        code: String,
        resultValue: String,
        baseUrl: String,
        keyword: String = "",
        page: Int = 1,
        bookJson: JSONObject? = null,
        chapterJson: JSONObject? = null,
    ): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return resultValue
        return runBlocking(Dispatchers.IO) {
            runCatching {
                val wv = ensureSandbox(context)
                val payload = JSONObject()
                    .put("sourceId", sourceId)
                    .put("sourceUrl", sourceUrl)
                    .put("code", code)
                    .put("result", resultValue)
                    .put("baseUrl", baseUrl)
                    .put("key", keyword)
                    .put("page", page)
                if (bookJson != null) payload.put("book", bookJson)
                if (chapterJson != null) payload.put("chapter", chapterJson)

                val raw = invokeJs(
                    wv = wv,
                    fnName = "__fpEvalLegadoJs",
                    payload = payload,
                    timeoutMs = 9_000L,
                )
                val obj = JSONObject(raw)
                if (obj.optBoolean("ok", false)) obj.optString("data", resultValue) else resultValue
            }.getOrDefault(resultValue)
        }
    }

    suspend fun search(
        context: Context,
        source: MangaSourceRecord,
        keyword: String,
        page: Int = 1,
    ): List<MangaBook> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallMangaModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "search")
                .put("keyword", keyword)
                .put("page", page),
        )
        return parseBooksResponse(raw, source)
    }

    suspend fun explore(
        context: Context,
        source: MangaSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): List<MangaBook> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallMangaModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "explore")
                .put("url", categoryUrl)
                .put("page", page),
        )
        return parseBooksResponse(raw, source)
    }

    suspend fun fetchChapters(
        context: Context,
        source: MangaSourceRecord,
        book: MangaBook,
    ): Pair<MangaBook, List<MangaChapter>> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallMangaModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "chapters")
                .put("book", book.toJson()),
        )
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", false)) error(obj.optString("error", "获取漫画目录失败"))
        val dataNode = obj.opt("data")
        var enrichedBook = book
        val arr: JSONArray = when (dataNode) {
            is JSONArray -> dataNode
            is JSONObject -> {
                val hdrs = LinkedHashMap<String, String>(book.coverHeaders)
                dataNode.optJSONObject("headers")?.let { hObj ->
                    val keys = hObj.keys()
                    while (keys.hasNext()) {
                        val hk = keys.next()
                        val hv = hObj.optString(hk).trim()
                        if (hk.isNotEmpty() && hv.isNotEmpty()) hdrs[hk] = hv
                    }
                }
                enrichedBook = book.copy(
                    title = dataNode.optString("title").trim().ifEmpty { book.title },
                    author = dataNode.optString("author").trim().ifEmpty { book.author },
                    intro = dataNode.optString("intro").trim().ifEmpty { book.intro },
                    coverUrl = dataNode.optString("cover").trim().ifEmpty { book.coverUrl },
                    coverHeaders = hdrs,
                    category = dataNode.optString("category").trim().ifEmpty { book.category },
                    status = dataNode.optString("status").trim().ifEmpty { book.status },
                )
                dataNode.optJSONArray("chapters") ?: JSONArray()
            }
            else -> JSONArray()
        }
        val out = ArrayList<MangaChapter>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val url = item.optString("url")
            out += MangaChapter(
                index = i,
                id = item.optString("id").ifEmpty { MangaHttp.md5Hex("$url#$i").take(12) },
                title = item.optString("title").ifEmpty { "第 ${i + 1} 话" },
                url = url,
                volumeName = item.optString("volume"),
                updateTime = item.optString("updateTime"),
                isVip = item.optBoolean("isVip", false),
            )
        }
        return enrichedBook.copy(
            totalChapters = out.size,
            latestChapterTitle = out.lastOrNull()?.title ?: enrichedBook.latestChapterTitle,
        ) to out
    }

    suspend fun fetchChapterPages(
        context: Context,
        source: MangaSourceRecord,
        book: MangaBook,
        chapter: MangaChapter,
    ): MangaChapterPages {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallMangaModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "pages")
                .put("book", book.toJson())
                .put("chapter", chapter.toJson()),
        )
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", false)) error(obj.optString("error", "获取漫画图片失败"))
        val defaultHeaders = LinkedHashMap<String, String>()
        if (source.baseUrl.isNotBlank()) defaultHeaders["Referer"] = source.baseUrl
        obj.optJSONObject("headers")?.let { hObj ->
            val keys = hObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                defaultHeaders[k] = hObj.optString(k)
            }
        }

        var dataNode = obj.opt("data")
        if (dataNode is JSONObject) {
            dataNode.optJSONObject("headers")?.let { hObj ->
                val keys = hObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    defaultHeaders[k] = hObj.optString(k)
                }
            }
            dataNode = dataNode.opt("images") ?: dataNode.opt("pages") ?: dataNode.opt("urls") ?: dataNode
        }
        val pages = ArrayList<MangaPage>()
        when (dataNode) {
            is JSONArray -> {
                for (i in 0 until dataNode.length()) {
                    val elem = dataNode.opt(i)
                    when (elem) {
                        is String -> {
                            val abs = MangaHttp.resolveUrl(source.baseUrl, elem)
                            if (abs.startsWith("http", true)) {
                                pages += MangaPage(index = pages.size, imageUrl = abs, headers = defaultHeaders)
                            }
                        }
                        is JSONObject -> {
                            val u = MangaHttp.resolveUrl(
                                source.baseUrl,
                                elem.optString("url").ifBlank { elem.optString("imageUrl") }.ifBlank { elem.optString("src") },
                            )
                            if (u.startsWith("http", true)) {
                                val h = LinkedHashMap<String, String>(defaultHeaders)
                                elem.optJSONObject("headers")?.let { eh ->
                                    val ks = eh.keys()
                                    while (ks.hasNext()) {
                                        val k = ks.next()
                                        h[k] = eh.optString(k)
                                    }
                                }
                                pages += MangaPage(index = pages.size, imageUrl = u, headers = h)
                            }
                        }
                    }
                }
            }
            is String -> {
                val urls = MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(dataNode, source.baseUrl)
                urls.forEachIndexed { idx, u ->
                    pages += MangaPage(index = idx, imageUrl = u, headers = defaultHeaders)
                }
            }
        }
        if (pages.isEmpty()) error("JS 图源未返回任何有效漫画页")
        return MangaChapterPages(
            chapterIndex = chapter.index,
            title = chapter.title,
            pages = pages,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun parseBooksResponse(raw: String, source: MangaSourceRecord): List<MangaBook> {
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", false)) error(obj.optString("error", "JS 图源执行失败"))
        val arr = obj.optJSONArray("data") ?: JSONArray()
        val out = ArrayList<MangaBook>(arr.length())
        val defaultHeaders = if (source.baseUrl.isNotBlank()) mapOf("Referer" to source.baseUrl) else emptyMap()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = item.optString("title").ifBlank { item.optString("name") }.trim()
            if (title.isEmpty()) continue
            val detailUrl = MangaHttp.resolveUrl(source.baseUrl, item.optString("url").ifBlank { item.optString("detailUrl") })
            val id = item.optString("id").ifBlank { MangaHttp.md5Hex(detailUrl.ifBlank { title }).take(14) }
            val cover = MangaHttp.resolveUrl(source.baseUrl, item.optString("cover").ifBlank { item.optString("coverUrl") })
            val itemHeaders = LinkedHashMap<String, String>(defaultHeaders)
            item.optJSONObject("headers")?.let { hObj ->
                val keys = hObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    itemHeaders[k] = hObj.optString(k)
                }
            }
            out += MangaBook(
                id = id,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = item.optString("author").trim(),
                coverUrl = cover,
                coverHeaders = itemHeaders,
                intro = item.optString("intro").ifBlank { item.optString("description") }.trim(),
                category = item.optString("category").ifBlank { item.optString("tags") }.trim(),
                status = item.optString("status").trim(),
                latestChapterTitle = item.optString("latestChapter").trim(),
                detailUrl = detailUrl,
                tocUrl = MangaHttp.resolveUrl(source.baseUrl, item.optString("tocUrl").ifBlank { detailUrl }),
            )
        }
        return out
    }

    private suspend fun invokeJs(
        wv: WebView,
        fnName: String,
        payload: JSONObject,
        timeoutMs: Long = 12_000L,
    ): String {
        val callId = "mc_" + callSeq.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        pendingPayloads[callId] = payload.toString()
        pendingCalls[callId] = deferred
        try {
            mainHandler.post {
                wv.evaluateJavascript("window.$fnName('$callId')", null)
            }
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: JSONObject().put("ok", false).put("error", "JS 图源执行超时").toString()
        } finally {
            pendingPayloads.remove(callId)
            pendingCalls.remove(callId)
        }
    }

    private class NativeBridge {
        @JavascriptInterface
        fun takePayload(callId: String): String = pendingPayloads.remove(callId).orEmpty()

        @JavascriptInterface
        fun finishCall(callId: String, jsonResult: String) {
            pendingCalls.remove(callId)?.complete(jsonResult)
        }

        @JavascriptInterface
        fun httpRequestAsync(reqId: String, specJson: String) {
            httpPool.execute {
                val resObj = runCatching {
                    val spec = JSONObject(specJson)
                    val url = spec.optString("url")
                    val method = spec.optString("method", "GET")
                    val bodyStr = spec.optString("body", "")
                    val charset = spec.optString("charset").takeIf { it.isNotBlank() }
                    val headers = LinkedHashMap<String, String>()
                    spec.optJSONObject("headers")?.let { hObj ->
                        val keys = hObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            headers[k] = hObj.optString(k)
                        }
                    }
                    val resp = MangaHttp.request(
                        url = url,
                        method = method,
                        headers = headers,
                        body = if (bodyStr.isNotEmpty() && method.equals("POST", true)) bodyStr.toByteArray(Charsets.UTF_8) else null,
                        forceCharset = charset,
                    )
                    JSONObject()
                        .put("ok", true)
                        .put("status", resp.statusCode)
                        .put("url", resp.finalUrl)
                        .put("body", resp.bodyText)
                }.getOrElse { err ->
                    JSONObject().put("ok", false).put("error", err.message ?: "HTTP error")
                }
                val slotId = "http_$reqId"
                pendingPayloads[slotId] = resObj.toString()
                mainHandler.post {
                    webView?.evaluateJavascript("window.__fpResolveHttp('$reqId', '$slotId')", null)
                }
            }
        }

        @JavascriptInterface
        fun kvPut(key: String, value: String) {
            kvStore[key] = value
        }

        @JavascriptInterface
        fun kvGet(key: String): String = kvStore[key].orEmpty()

        @JavascriptInterface
        fun md5(text: String): String = MangaHttp.md5Hex(text)

        @JavascriptInterface
        fun base64Decode(text: String): String = runCatching {
            String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("")

        @JavascriptInterface
        fun base64Encode(text: String): String = runCatching {
            Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }.getOrDefault("")

        @JavascriptInterface
        fun timeFormat(ts: Long): String = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(ts))
        }.getOrDefault("")

        @JavascriptInterface
        fun getCookie(url: String): String = MangaHttp.getCookieForUrl(url)
    }

    private const val BOOTSTRAP_JS = """
        window.__fpModules = {};
        window.__fpHttpCallbacks = {};
        window.__fpHttpSeq = 1;

        window.__fpResolveHttp = function(reqId, slotId) {
            var raw = __fpMangaNative.takePayload(slotId);
            var cb = window.__fpHttpCallbacks[reqId];
            delete window.__fpHttpCallbacks[reqId];
            if (cb) {
                try { cb(JSON.parse(raw)); } catch (e) { cb({ok: false, error: String(e)}); }
            }
        };

        window.__fpFetch = function(url, opts) {
            opts = opts || {};
            return new Promise(function(resolve, reject) {
                var reqId = 'r_' + (window.__fpHttpSeq++);
                window.__fpHttpCallbacks[reqId] = function(res) {
                    if (res && res.ok) resolve(res); else reject(new Error((res && res.error) || 'HTTP failed'));
                };
                __fpMangaNative.httpRequestAsync(reqId, JSON.stringify({
                    url: url,
                    method: opts.method || 'GET',
                    headers: opts.headers || {},
                    body: opts.body || '',
                    charset: opts.charset || ''
                }));
            });
        };

        window.__fpLoadMangaModule = function(callId) {
            try {
                var payload = JSON.parse(__fpMangaNative.takePayload(callId));
                var module = { exports: {} };
                var exports = module.exports;
                var fn = new Function('module', 'exports', 'http', payload.code);
                fn(module, exports, {
                    get: function(u, h) { return window.__fpFetch(u, { method: 'GET', headers: h || {} }).then(function(r){ return r.body; }); },
                    post: function(u, b, h) { return window.__fpFetch(u, { method: 'POST', body: b || '', headers: h || {} }).then(function(r){ return r.body; }); },
                    request: window.__fpFetch
                });
                window.__fpModules[payload.sourceId] = module.exports;
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: true }));
            } catch (e) {
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
        };

        window.__fpCallMangaModule = async function(callId) {
            try {
                var p = JSON.parse(__fpMangaNative.takePayload(callId));
                var mod = window.__fpModules[p.sourceId];
                if (!mod) throw new Error('Module not loaded');
                var data;
                if (p.action === 'search') {
                    data = await mod.search(p.keyword, p.page || 1);
                } else if (p.action === 'explore') {
                    data = await mod.explore(p.url || '', p.page || 1);
                } else if (p.action === 'chapters') {
                    data = await mod.chapters(p.book);
                } else if (p.action === 'pages') {
                    var fn = mod.pages || mod.images || mod.content;
                    data = await fn.call(mod, p.chapter, p.book);
                }
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: true, data: data }));
            } catch (e) {
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
        };

        window.__fpEvalLegadoJs = async function(callId) {
            try {
                var p = JSON.parse(__fpMangaNative.takePayload(callId));
                var result = p.result;
                var src = p.result;
                var baseUrl = p.baseUrl || p.sourceUrl || '';
                var key = p.key || '';
                var page = p.page || 1;
                var book = p.book || {};
                var chapter = p.chapter || {};
                var source = { key: p.sourceUrl || baseUrl, getKey: function(){ return p.sourceUrl || baseUrl; }, getVariable: function(){ return __fpMangaNative.kvGet('sv_' + p.sourceId); }, setVariable: function(v){ __fpMangaNative.kvPut('sv_' + p.sourceId, String(v)); } };
                var cookie = { getCookie: function(u){ return __fpMangaNative.getCookie(u || baseUrl); } };
                var cache = { get: function(k){ return __fpMangaNative.kvGet(String(k)); }, put: function(k, v){ __fpMangaNative.kvPut(String(k), String(v)); } };
                var java = {
                    ajax: function(u) {
                        var rawU = String(u || '');
                        var method = 'GET', body = '', headers = {};
                        var cIdx = rawU.indexOf(',{');
                        if (cIdx > 0) {
                            try {
                                var opt = JSON.parse(rawU.substring(cIdx + 1));
                                rawU = rawU.substring(0, cIdx);
                                method = opt.method || 'GET';
                                body = typeof opt.body === 'object' ? JSON.stringify(opt.body) : (opt.body || '');
                                headers = opt.headers || {};
                            } catch (_) {}
                        }
                        return window.__fpFetch(rawU, { method: method, body: body, headers: headers }).then(function(r){ return r.body; });
                    },
                    put: function(k, v){ __fpMangaNative.kvPut('put_' + k, String(v)); return v; },
                    get: function(k){ return __fpMangaNative.kvGet('put_' + k); },
                    base64Decode: function(s){ return __fpMangaNative.base64Decode(String(s || '')); },
                    base64Encode: function(s){ return __fpMangaNative.base64Encode(String(s || '')); },
                    md5Encode: function(s){ return __fpMangaNative.md5(String(s || '')); },
                    md5Encode16: function(s){ return __fpMangaNative.md5(String(s || '')).substring(8, 24); },
                    timeFormat: function(t){ return __fpMangaNative.timeFormat(Number(t) || Date.now()); },
                    encodeURI: function(s){ return encodeURIComponent(String(s || '')); }
                };
                var code = p.code;
                if (code.indexOf('java.ajax(') >= 0 && code.indexOf('await ') < 0) {
                    code = code.replace(/java\.ajax\s*\(/g, '(await java.ajax(').replace(/\)/g, function(m){ return ')'; });
                }
                var AsyncFunction = Object.getPrototypeOf(async function(){}).constructor;
                var runner = new AsyncFunction('result', 'src', 'baseUrl', 'key', 'page', 'book', 'chapter', 'source', 'java', 'cookie', 'cache',
                    'var __out = eval(' + JSON.stringify(p.code) + '); if (__out && typeof __out.then === "function") __out = await __out; return __out === undefined ? result : __out;'
                );
                var out = await runner(result, src, baseUrl, key, page, book, chapter, source, java, cookie, cache);
                var serialized = (typeof out === 'object' && out !== null) ? JSON.stringify(out) : String(out);
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: true, data: serialized }));
            } catch (e) {
                __fpMangaNative.finishCall(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
        };
    """
}
