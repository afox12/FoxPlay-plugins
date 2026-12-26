package com.github.tvbox.osc.mobile.ext.novel.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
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
 * 独立无界面 ES2022 JS 书源与 Legado 3.0 脚本沙箱：
 * - 通过 NativeBridge 内存槽位传递大文本，绝不在 evaluateJavascript 字面量中拼接 MB 级字符串，彻底避免主线程/JNI 内存崩溃
 * - 完整注入开源阅读 Legado 3.0 上下文变量：`result`, `baseUrl`, `src`, `key`, `page`, `source`, `book`, `chapter`, `java`, `cookie`, `cache`
 * - 支持 `java.ajax`（含 `,{"method":"POST",...}` 复合请求规格）、`java.connect`、`java.getString`、`java.getElements`、`java.setContent`、
 *   `java.base64Decode/Encode`、`java.hexDecodeToString`、`java.timeFormat`、`java.md5Encode`、`java.put/get`
 */
object JsNovelSourceSandbox {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val httpPool = Executors.newCachedThreadPool { r ->
        Thread(r, "fp-novel-js-http").apply { isDaemon = true }
    }
    private val callSeq = AtomicLong(1L)
    private val pendingPayloads = ConcurrentHashMap<String, String>()
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val loadedModules = ConcurrentHashMap<String, String>()
    private val sourceVariables = ConcurrentHashMap<String, String>()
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
                addJavascriptInterface(NativeBridge(), "__fpNovelNative")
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

    private suspend fun ensureModuleLoaded(context: Context, source: NovelSourceRecord) {
        val wv = ensureSandbox(context)
        val digest = NovelHttp.md5Hex(source.rawContent)
        if (loadedModules[source.id] == digest) return
        val resJson = invokeJs(
            wv,
            "__fpLoadNovelModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("code", source.rawContent),
            timeoutMs = 10_000L,
        )
        val res = JSONObject(resJson)
        if (!res.optBoolean("ok", false)) {
            error(res.optString("error", "JS 书源初始化失败"))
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
        source: NovelSourceRecord,
        keyword: String,
        page: Int = 1,
    ): List<NovelBook> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallNovelModule",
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
        source: NovelSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): List<NovelBook> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallNovelModule",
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
        source: NovelSourceRecord,
        book: NovelBook,
    ): List<NovelChapter> {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallNovelModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "chapters")
                .put("book", book.toJson()),
        )
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", false)) error(obj.optString("error", "获取目录失败"))
        val arr = obj.optJSONArray("data") ?: JSONArray()
        val out = ArrayList<NovelChapter>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val url = item.optString("url")
            out += NovelChapter(
                index = i,
                id = item.optString("id").ifEmpty { NovelHttp.md5Hex("$url#$i").take(12) },
                title = item.optString("title").ifEmpty { "第${i + 1}章" },
                url = url,
                volumeName = item.optString("volume"),
                isVip = item.optBoolean("isVip", false),
            )
        }
        return out
    }

    suspend fun fetchChapterContent(
        context: Context,
        source: NovelSourceRecord,
        book: NovelBook,
        chapter: NovelChapter,
        autoPurifyAds: Boolean,
        replaceRules: List<ReplaceRule>,
    ): NovelChapterContent {
        ensureModuleLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__fpCallNovelModule",
            JSONObject()
                .put("sourceId", source.id)
                .put("action", "content")
                .put("book", book.toJson())
                .put("chapter", chapter.toJson()),
        )
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok", false)) error(obj.optString("error", "获取正文失败"))
        val text = obj.optString("data")
        val paragraphs = TextPurifier.normalizeToParagraphs(
            rawContent = text,
            chapterTitle = chapter.title,
            autoPurifyAds = autoPurifyAds,
            replaceRules = replaceRules,
        )
        if (paragraphs.isEmpty()) error("JS 书源返回正文为空")
        return NovelChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun parseBooksResponse(rawJson: String, source: NovelSourceRecord): List<NovelBook> {
        val obj = JSONObject(rawJson)
        if (!obj.optBoolean("ok", false)) return emptyList()
        val arr = obj.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<NovelBook>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = item.optString("title").ifEmpty { item.optString("name") }.trim()
            if (title.isEmpty()) continue
            val detailUrl = item.optString("detailUrl").ifEmpty { item.optString("url") }
            val author = item.optString("author")
            val id = item.optString("id").ifEmpty { NovelHttp.md5Hex("$detailUrl|$title|$author|$i").take(16) }
            out += NovelBook(
                id = id,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = author,
                coverUrl = item.optString("coverUrl").ifEmpty { item.optString("cover") },
                intro = item.optString("intro").ifEmpty { item.optString("description") },
                category = item.optString("category"),
                status = item.optString("status"),
                detailUrl = detailUrl,
                tocUrl = item.optString("tocUrl").ifEmpty { detailUrl },
                latestChapterTitle = item.optString("latestChapter"),
            )
        }
        return out
    }

    /**
     * 通过 pendingPayloads 字典传递请求体，evaluateJavascript 只传短 callId，零 JNI 字符串膨胀风险
     */
    private suspend fun invokeJs(
        wv: WebView,
        fnName: String,
        payload: JSONObject,
        timeoutMs: Long = 12_000L,
    ): String {
        val callId = "nc_" + callSeq.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        pendingPayloads[callId] = payload.toString()
        pendingCalls[callId] = deferred
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript("window.$fnName('$callId');", null)
        }
        val res = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pendingPayloads.remove(callId)
        pendingCalls.remove(callId)
        return res ?: JSONObject().put("ok", false).put("error", "JS 执行超时").toString()
    }

    private class NativeBridge {
        @JavascriptInterface
        fun takePayload(callId: String): String = pendingPayloads.remove(callId).orEmpty()

        @JavascriptInterface
        fun finishCall(callId: String, resultJson: String) {
            pendingCalls.remove(callId)?.complete(resultJson)
        }

        @JavascriptInterface
        fun putVar(key: String, value: String) {
            kvStore[key] = value
        }

        @JavascriptInterface
        fun getVar(key: String): String = kvStore[key].orEmpty()

        @JavascriptInterface
        fun setSourceVariable(sourceId: String, value: String) {
            sourceVariables[sourceId] = value
        }

        @JavascriptInterface
        fun getSourceVariable(sourceId: String): String = sourceVariables[sourceId].orEmpty()

        @JavascriptInterface
        fun getCookie(url: String): String = NovelHttp.getCookieForUrl(url)

        @JavascriptInterface
        fun md5Hex(text: String): String = NovelHttp.md5Hex(text)

        @JavascriptInterface
        fun timeFormat(timestampMs: Long): String =
            runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs)) }
                .getOrDefault("")

        @JavascriptInterface
        fun hexDecodeToString(hex: String): String = runCatching {
            val clean = hex.trim().replace(" ", "")
            val bytes = ByteArray(clean.length / 2)
            for (i in bytes.indices) {
                bytes[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            NovelHttp.decodeBytes(bytes)
        }.getOrDefault("")

        /**
         * 支持在 JS 中调用 Legado 规则提取（供 `java.getString(rule)` 与 `java.getElements(rule)` 使用）
         */
        @JavascriptInterface
        fun evalRuleString(content: String, rule: String, baseUrl: String, isUrl: Boolean): String =
            runCatching {
                LegadoRuleEvaluator.extractString(content, rule, baseUrl = baseUrl, isUrl = isUrl)
            }.getOrDefault("")

        @JavascriptInterface
        fun evalRuleListJson(content: String, rule: String, baseUrl: String): String =
            runCatching {
                val list = LegadoRuleEvaluator.extractList(content, rule, baseUrl = baseUrl)
                val arr = JSONArray()
                list.forEach { item ->
                    when (item) {
                        is org.jsoup.nodes.Element -> arr.put(item.outerHtml())
                        else -> arr.put(item.toString())
                    }
                }
                arr.toString()
            }.getOrDefault("[]")

        /**
         * 支持标准请求对象，也支持 Legado `url,{"method":"POST",...}` 复合规格直传 `java.ajax(...)`
         */
        @JavascriptInterface
        fun legadoAjax(rawUrlOrSpec: String, baseUrl: String): String {
            return runCatching {
                val spec = LegadoBookSourceEngine.buildRequestSpec(
                    rawUrlTemplate = rawUrlOrSpec,
                    baseUrl = baseUrl,
                )
                LegadoBookSourceEngine.executeSpec(spec).first
            }.getOrDefault("")
        }

        @JavascriptInterface
        fun syncHttp(reqJson: String): String {
            return runCatching {
                val req = JSONObject(reqJson)
                val url = req.getString("url")
                val method = req.optString("method", "GET")
                val charset = req.optString("charset").takeIf { it.isNotBlank() }
                val headers = LinkedHashMap<String, String>()
                req.optJSONObject("headers")?.let { h ->
                    h.keys().forEach { k -> headers[k] = h.optString(k) }
                }
                val body = req.optString("body").takeIf { req.has("body") && !req.isNull("body") }
                    ?.toByteArray(NovelHttp.resolveCharsetByName(charset) ?: Charsets.UTF_8)
                val resp = NovelHttp.request(
                    url = url,
                    method = method,
                    headers = headers,
                    body = body,
                    forceCharset = charset,
                )
                JSONObject()
                    .put("ok", true)
                    .put("status", resp.statusCode)
                    .put("url", resp.finalUrl)
                    .put("body", resp.bodyText)
                    .toString()
            }.getOrElse { e ->
                JSONObject().put("ok", false).put("error", e.message ?: "HTTP 请求异常").toString()
            }
        }

        @JavascriptInterface
        fun asyncHttp(cbId: String, reqJson: String) {
            httpPool.execute {
                val respStr = syncHttp(reqJson)
                val slotId = "hr_" + callSeq.getAndIncrement()
                pendingPayloads[slotId] = respStr
                mainHandler.post {
                    webView?.evaluateJavascript("window.__fpResolveHttp('$cbId', '$slotId');", null)
                }
            }
        }
    }

    private const val BOOTSTRAP_JS = """
        (function() {
            const modules = Object.create(null);
            const httpCallbacks = Object.create(null);
            let httpSeq = 1;

            function decodeB64Utf8(b64) {
                const bin = atob(b64);
                const bytes = new Uint8Array(bin.length);
                for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                return new TextDecoder('utf-8').decode(bytes);
            }

            function encodeB64Utf8(str) {
                const bytes = new TextEncoder().encode(String(str));
                let bin = '';
                for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
                return btoa(bin);
            }

            window.__fpResolveHttp = function(cbId, slotId) {
                const cb = httpCallbacks[cbId];
                delete httpCallbacks[cbId];
                const raw = __fpNovelNative.takePayload(slotId);
                if (cb) {
                    try { cb(JSON.parse(raw)); } catch (e) { cb({ ok: false, error: String(e) }); }
                }
            };

            const fpHttp = {
                request(opts) {
                    return new Promise((resolve, reject) => {
                        const cbId = 'h_' + (httpSeq++);
                        httpCallbacks[cbId] = (res) => res.ok ? resolve(res) : reject(new Error(res.error || 'HTTP failed'));
                        __fpNovelNative.asyncHttp(cbId, JSON.stringify(opts));
                    });
                },
                async get(url, headers, charset) {
                    const r = await this.request({ url, method: 'GET', headers: headers || {}, charset: charset || '' });
                    return r.body;
                },
                async post(url, body, headers, charset) {
                    const r = await this.request({
                        url, method: 'POST',
                        body: typeof body === 'string' ? body : JSON.stringify(body),
                        headers: headers || {}, charset: charset || ''
                    });
                    return r.body;
                }
            };
            window.fpHttp = fpHttp;

            function makeLegadoContext(p) {
                const sourceId = p.sourceId || 'default';
                const sourceUrl = p.sourceUrl || p.baseUrl || '';
                let currentContent = String(p.result ?? '');

                const source = {
                    bookSourceUrl: sourceUrl,
                    key: sourceUrl,
                    getKey() { return sourceUrl; },
                    getVariable() { return __fpNovelNative.getSourceVariable(sourceId); },
                    setVariable(v) { __fpNovelNative.setSourceVariable(sourceId, String(v ?? '')); }
                };

                const rawBook = p.book || {};
                const book = Object.assign({
                    name: rawBook.title || '',
                    author: rawBook.author || '',
                    bookUrl: rawBook.detailUrl || '',
                    tocUrl: rawBook.tocUrl || rawBook.detailUrl || '',
                    getVariable(k) { return __fpNovelNative.getVar(sourceId + ':b:' + (k || 'default')); },
                    putVariable(k, v) { __fpNovelNative.putVar(sourceId + ':b:' + (k || 'default'), String(v ?? '')); }
                }, rawBook);

                const rawChapter = p.chapter || {};
                const chapter = Object.assign({
                    title: rawChapter.title || '',
                    url: rawChapter.url || '',
                    index: rawChapter.index || 0
                }, rawChapter);

                const cookie = {
                    getCookie(u) { return __fpNovelNative.getCookie(String(u || sourceUrl)); },
                    getKey(u, k) {
                        const all = __fpNovelNative.getCookie(String(u || sourceUrl));
                        const m = new RegExp('(?:^|;\\s*)' + k + '=([^;]*)').exec(all);
                        return m ? m[1] : '';
                    }
                };

                const cache = {
                    get(k) { return __fpNovelNative.getVar('cache:' + k); },
                    put(k, v) { __fpNovelNative.putVar('cache:' + k, String(v ?? '')); },
                    getMemory(k) { return __fpNovelNative.getVar('mem:' + k); },
                    putMemory(k, v) { __fpNovelNative.putVar('mem:' + k, String(v ?? '')); }
                };

                const java = {
                    ajax(url) {
                        if (Array.isArray(url)) return url.map(u => __fpNovelNative.legadoAjax(String(u), sourceUrl));
                        return __fpNovelNative.legadoAjax(String(url), sourceUrl);
                    },
                    connect(url) {
                        const body = __fpNovelNative.legadoAjax(String(url), sourceUrl);
                        return { body: () => body, text: () => body };
                    },
                    setContent(src) {
                        if (src !== undefined && src !== null) currentContent = String(src);
                        return this;
                    },
                    getString(rule, isUrl) {
                        return __fpNovelNative.evalRuleString(currentContent, String(rule || ''), String(p.baseUrl || sourceUrl), !!isUrl);
                    },
                    getElements(rule) {
                        try { return JSON.parse(__fpNovelNative.evalRuleListJson(currentContent, String(rule || ''), String(p.baseUrl || sourceUrl))); }
                        catch (e) { return []; }
                    },
                    get(keyOrUrl, headers) {
                        if (headers !== undefined || /^https?:\/\//i.test(String(keyOrUrl))) {
                            const r = JSON.parse(__fpNovelNative.syncHttp(JSON.stringify({ url: String(keyOrUrl), method: 'GET', headers: headers || {} })));
                            return { body: () => (r.ok ? r.body : '') };
                        }
                        return __fpNovelNative.getVar(sourceId + ':' + keyOrUrl);
                    },
                    post(url, body, headers) {
                        const r = JSON.parse(__fpNovelNative.syncHttp(JSON.stringify({ url: String(url), method: 'POST', body: String(body || ''), headers: headers || {} })));
                        return { body: () => (r.ok ? r.body : '') };
                    },
                    put(key, val) {
                        __fpNovelNative.putVar(sourceId + ':' + key, String(val ?? ''));
                        return val;
                    },
                    getVar(key) { return __fpNovelNative.getVar(sourceId + ':' + key); },
                    base64Decode(s) { try { return decodeB64Utf8(String(s)); } catch (e) { return ''; } },
                    base64Encode(s) { try { return encodeB64Utf8(String(s)); } catch (e) { return ''; } },
                    hexDecodeToString(s) { return __fpNovelNative.hexDecodeToString(String(s ?? '')); },
                    timeFormat(ts) { return __fpNovelNative.timeFormat(Number(ts || Date.now())); },
                    md5Encode(s) { return __fpNovelNative.md5Hex(String(s ?? '')); },
                    md5Encode16(s) { return __fpNovelNative.md5Hex(String(s ?? '')).substring(8, 24); },
                    encodeURI(s) { return encodeURIComponent(String(s ?? '')); },
                    t2s(s) { return String(s ?? ''); },
                    s2t(s) { return String(s ?? ''); },
                    log(s) { return s; }
                };

                return { source, book, chapter, cookie, cache, java };
            }

            window.__fpEvalLegadoJs = function(callId) {
                try {
                    const p = JSON.parse(__fpNovelNative.takePayload(callId));
                    const ctx = makeLegadoContext(p);
                    const fn = new Function(
                        'result', 'baseUrl', 'src', 'key', 'page', 'source', 'book', 'chapter', 'java', 'cookie', 'cache',
                        'let __out = eval(' + JSON.stringify(p.code) + '); return __out !== undefined ? __out : result;'
                    );
                    let out = fn(
                        p.result, p.baseUrl, p.result, p.key || '', p.page || 1,
                        ctx.source, ctx.book, ctx.chapter, ctx.java, ctx.cookie, ctx.cache
                    );
                    if (typeof out === 'object' && out !== null) out = JSON.stringify(out);
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: true, data: String(out ?? '') }));
                } catch (err) {
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: false, error: String(err && err.message || err) }));
                }
            };

            window.__fpLoadNovelModule = function(callId) {
                try {
                    const p = JSON.parse(__fpNovelNative.takePayload(callId));
                    const module = { exports: {} };
                    const fn = new Function('module', 'exports', 'fpHttp', p.code);
                    fn(module, module.exports, fpHttp);
                    modules[p.sourceId] = module.exports;
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: true }));
                } catch (err) {
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: false, error: String(err && err.message || err) }));
                }
            };

            window.__fpCallNovelModule = async function(callId) {
                try {
                    const p = JSON.parse(__fpNovelNative.takePayload(callId));
                    const mod = modules[p.sourceId];
                    if (!mod) throw new Error('书源模块未加载');
                    let data = null;
                    if (p.action === 'search') {
                        data = await mod.search(p.keyword, p.page || 1);
                    } else if (p.action === 'explore') {
                        data = mod.explore ? await mod.explore(p.url, p.page || 1) : [];
                    } else if (p.action === 'chapters') {
                        const fn = mod.getChapters || mod.toc;
                        data = await fn(p.book);
                    } else if (p.action === 'content') {
                        const fn = mod.getChapterContent || mod.content;
                        data = await fn(p.book, p.chapter);
                    }
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: true, data }));
                } catch (err) {
                    __fpNovelNative.finishCall(callId, JSON.stringify({ ok: false, error: String(err && err.message || err) }));
                }
            };
        })();
    """
}
