package com.github.tvbox.osc.mobile.ext.douyin.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthorProfile
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoChannel
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoComment
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoCommentPage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoHotTopic
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 壳源分离无界面 ES2022 短视频 JS 沙箱 + 通用同源 WebSession 签名桥接器：
 * - APK 内 0 硬编码第三方短视频域名，所有站点地址与规则均由外部导入脚本声明
 * - 采用原生内存槽位传递大体积 JSON 载荷，杜绝 evaluateJavascript 超长字符串内存溢出
 * - 提供通用 OriginWebSessionPool：允许外部脚本声明 entryUrl 并在零图像/零音视频流开销的同源 WebView 上下文中执行
 *   XHR/fetch（自动完成动态 Cookie 挑战与官方前端签名 SDK 调用，同时共享内置网页登录 Cookie）
 */
object JsShortVideoSandbox {
    private const val TAG = "FoxPlayDouyinJS"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val ioPool = Executors.newCachedThreadPool { r ->
        Thread(r, "fp-douyin-js-io").apply { isDaemon = true }
    }

    private val callSeq = AtomicLong(1L)
    private val slotSeq = AtomicLong(1L)
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val memorySlots = ConcurrentHashMap<String, String>()
    private val loadedDigests = ConcurrentHashMap<String, String>()
    private val initMutex = Mutex()

    @Volatile private var sandboxWebView: WebView? = null
    @Volatile private var bridgeReady: CompletableDeferred<Boolean>? = null

    // 通用同源会话池：key = "$sourceId::$originHost"
    private val originSessions = ConcurrentHashMap<String, OriginSessionHolder>()
    private val webFetchPending = ConcurrentHashMap<String, CompletableDeferred<String>>()

    fun invalidateSource(sourceId: String) {
        loadedDigests.remove(sourceId)
        val keys = originSessions.keys.filter { it.startsWith("$sourceId::") }
        if (keys.isNotEmpty()) {
            mainHandler.post {
                keys.forEach { k ->
                    originSessions.remove(k)?.destroy()
                }
            }
        }
    }

    private fun putSlot(data: String): String {
        val id = "s_${slotSeq.getAndIncrement()}"
        memorySlots[id] = data
        return id
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun ensureSandbox(context: Context): WebView = initMutex.withLock {
        sandboxWebView?.let { existing ->
            if (bridgeReady?.await() == true) return existing
        }
        val ready = CompletableDeferred<Boolean>()
        bridgeReady = ready
        val created = withContext(Dispatchers.Main) {
            WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.blockNetworkImage = true
                settings.mediaPlaybackRequiresUserGesture = true
                addJavascriptInterface(SandboxNativeBridge(context.applicationContext), "__fpShortNative")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!ready.isCompleted) ready.complete(true)
                    }
                }
                loadDataWithBaseURL(
                    "https://foxplay.shortvideo.local/",
                    "<!DOCTYPE html><html><head><meta charset='utf-8'><script>$BOOTSTRAP_JS</script></head><body></body></html>",
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        }
        withTimeoutOrNull(8_000L) { ready.await() }
        sandboxWebView = created
        created
    }

    private suspend fun ensureSourceLoaded(context: Context, source: ShortVideoSource) {
        val wv = ensureSandbox(context)
        val code = source.scriptOrConfig
        if (code.isBlank()) error("视频源 [${source.name}] 脚本为空")
        val digest = DouyinHttp.md5Hex(code)
        if (loadedDigests[source.id] == digest) return

        val raw = invokeJs(
            wv = wv,
            fnName = "__fpLoadSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("code", code),
            timeoutMs = 15_000L,
        )
        val res = JSONObject(raw)
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("error", "视频源脚本加载失败")
            Log.w(TAG, "Failed to load JS short-video source ${source.name}: $err")
            error(err)
        }
        loadedDigests[source.id] = digest
    }

    suspend fun getChannels(context: Context, source: ShortVideoSource): List<ShortVideoChannel> {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getChannels")
                .put("args", JSONArray()),
            timeoutMs = 12_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) return emptyList()
        val arr = root.optJSONArray("data") ?: return emptyList()
        val list = ArrayList<ShortVideoChannel>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { ShortVideoChannel.fromJson(it) }?.let { list += it }
        }
        return list
    }

    suspend fun getFeed(
        context: Context,
        source: ShortVideoSource,
        channelId: String,
        cursor: String,
    ): ShortVideoPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getFeed")
                .put("args", JSONArray().put(channelId).put(cursor)),
            timeoutMs = 28_000L,
        )
        return parseVideoPage(raw, source)
    }

    suspend fun searchVideos(
        context: Context,
        source: ShortVideoSource,
        keyword: String,
        cursor: String,
        sortMode: String = "general",
    ): ShortVideoPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "searchVideos")
                .put("args", JSONArray().put(keyword).put(cursor).put(sortMode)),
            timeoutMs = 28_000L,
        )
        return parseVideoPage(raw, source)
    }

    suspend fun getHotTopics(
        context: Context,
        source: ShortVideoSource,
    ): List<ShortVideoHotTopic> {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getHotTopics")
                .put("args", JSONArray()),
            timeoutMs = 15_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "获取热榜失败"))
        }
        val arr = when (val d = root.opt("data")) {
            is JSONArray -> d
            is JSONObject -> d.optJSONArray("items") ?: d.optJSONArray("list")
            else -> null
        } ?: return emptyList()
        val out = ArrayList<ShortVideoHotTopic>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { ShortVideoHotTopic.fromJson(it, source.id) }?.let { out += it }
        }
        return out
    }

    suspend fun getComments(
        context: Context,
        source: ShortVideoSource,
        videoId: String,
        cursor: String,
    ): ShortVideoCommentPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getComments")
                .put("args", JSONArray().put(videoId).put(cursor)),
            timeoutMs = 20_000L,
        )
        return parseCommentPage(raw)
    }

    suspend fun getCommentReplies(
        context: Context,
        source: ShortVideoSource,
        videoId: String,
        commentId: String,
        cursor: String,
    ): ShortVideoCommentPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getCommentReplies")
                .put("args", JSONArray().put(videoId).put(commentId).put(cursor)),
            timeoutMs = 20_000L,
        )
        return parseCommentPage(raw)
    }

    suspend fun getAuthorProfile(
        context: Context,
        source: ShortVideoSource,
        authorId: String,
        secUid: String,
        cursor: String,
        fallbackAuthor: ShortVideoAuthor,
    ): ShortVideoAuthorProfile {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getAuthorWorks")
                .put("args", JSONArray().put(authorId).put(secUid).put(cursor)),
            timeoutMs = 25_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "获取作者作品失败"))
        }
        val dataObj = root.optJSONObject("data")
        val parsedAuthor = dataObj?.optJSONObject("author")?.let {
            val a = ShortVideoAuthor.fromJson(it, source.id, source.name)
            fallbackAuthor.copy(
                id = a.id.ifBlank { fallbackAuthor.id },
                secUid = a.secUid.ifBlank { fallbackAuthor.secUid },
                name = a.name.takeIf { n -> n != "创作者" && n.isNotBlank() } ?: fallbackAuthor.name,
                avatar = a.avatar.ifBlank { fallbackAuthor.avatar },
                signature = a.signature.ifBlank { fallbackAuthor.signature },
                uniqueId = a.uniqueId.ifBlank { fallbackAuthor.uniqueId },
                ipLocation = a.ipLocation.ifBlank { fallbackAuthor.ipLocation },
                followerCount = if (a.followerCount > 0) a.followerCount else fallbackAuthor.followerCount,
                followingCount = if (a.followingCount > 0) a.followingCount else fallbackAuthor.followingCount,
                totalFavorited = if (a.totalFavorited > 0) a.totalFavorited else fallbackAuthor.totalFavorited,
                awemeCount = if (a.awemeCount > 0) a.awemeCount else fallbackAuthor.awemeCount,
                sourceId = source.id,
                sourceName = source.name,
            )
        } ?: fallbackAuthor

        val page = parseVideoPage(raw, source)
        return ShortVideoAuthorProfile(author = parsedAuthor, page = page)
    }

    suspend fun resolveShareOrDetail(
        context: Context,
        source: ShortVideoSource,
        inputOrVideoId: String,
    ): ShortVideoItem? {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallSource",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "resolveVideo")
                .put("args", JSONArray().put(inputOrVideoId)),
            timeoutMs = 24_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) return null
        val obj = root.optJSONObject("data") ?: return null
        return ShortVideoItem.fromJson(obj, source.id, source.name)
    }

    private fun parseVideoPage(rawJson: String, source: ShortVideoSource): ShortVideoPage {
        val root = JSONObject(rawJson)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "请求短视频列表失败"))
        }
        val data = root.opt("data")
        val arr: JSONArray?
        val cursor: String
        val hasMore: Boolean
        when (data) {
            is JSONArray -> {
                arr = data
                cursor = ""
                hasMore = data.length() >= 5
            }
            is JSONObject -> {
                arr = data.optJSONArray("items")
                    ?: data.optJSONArray("videos")
                    ?: data.optJSONArray("list")
                    ?: data.optJSONArray("aweme_list")
                cursor = data.optString("cursor", data.optString("maxCursor", ""))
                hasMore = if (data.has("hasMore")) {
                    data.optBoolean("hasMore", false)
                } else {
                    (arr?.length() ?: 0) >= 5
                }
            }
            else -> {
                arr = null
                cursor = ""
                hasMore = false
            }
        }
        if (arr == null) return ShortVideoPage(emptyList(), "", false)
        val items = ArrayList<ShortVideoItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            ShortVideoItem.fromJson(obj, source.id, source.name)?.let { item ->
                if (item.playUrl.isNotBlank() || item.qualities.isNotEmpty() || item.imageUrls.isNotEmpty()) {
                    items += item
                }
            }
        }
        return ShortVideoPage(
            items = items,
            cursor = cursor,
            hasMore = hasMore && items.isNotEmpty(),
        )
    }

    private fun parseCommentPage(rawJson: String): ShortVideoCommentPage {
        val root = JSONObject(rawJson)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "获取评论失败"))
        }
        val data = root.optJSONObject("data") ?: return ShortVideoCommentPage(emptyList())
        val arr = data.optJSONArray("comments") ?: data.optJSONArray("items") ?: JSONArray()
        val list = ArrayList<ShortVideoComment>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { ShortVideoComment.fromJson(it) }?.let { list += it }
        }
        return ShortVideoCommentPage(
            comments = list,
            cursor = data.optString("cursor"),
            hasMore = data.optBoolean("hasMore", false),
            total = data.optLong("total", list.size.toLong()),
        )
    }

    private suspend fun invokeJs(
        wv: WebView,
        fnName: String,
        payload: JSONObject,
        timeoutMs: Long,
    ): String {
        val callId = "c_${callSeq.getAndIncrement()}"
        val slotId = putSlot(payload.toString())
        val deferred = CompletableDeferred<String>()
        pendingCalls[callId] = deferred
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript("window.$fnName('$callId', '$slotId');", null)
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: JSONObject().put("ok", false).put("error", "脚本执行超时 (${timeoutMs}ms)").toString()
        } finally {
            pendingCalls.remove(callId)
            memorySlots.remove(slotId)
        }
    }

    private fun dispatchSandboxEvent(script: String) {
        val wv = sandboxWebView ?: return
        mainHandler.post {
            runCatching { wv.evaluateJavascript(script, null) }
        }
    }

    // ==================== OriginWebSessionPool (零媒体流开销同源签名会话) ====================

    private class OriginSessionHolder(
        val appContext: Context,
        val sourceId: String,
        val entryUrl: String,
        val userAgent: String,
    ) {
        private val readyMutex = Mutex()
        @Volatile var webView: WebView? = null
        @Volatile private var lastPageReadyAt: Long = 0L
        @Volatile private var currentLoadSignal = CompletableDeferred<Boolean>()

        @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
        suspend fun ensureReady(forceReload: Boolean = false): WebView = readyMutex.withLock {
            syncSavedCookiesToWebKit(sourceId, entryUrl)
            val existing = webView
            if (existing != null && !forceReload && lastPageReadyAt > 0L) {
                return existing
            }

            val firstSignal = CompletableDeferred<Boolean>()
            currentLoadSignal = firstSignal

            val wv = existing ?: withContext(Dispatchers.Main) {
                WebView(appContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.blockNetworkImage = true
                    settings.loadsImagesAutomatically = false
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    if (userAgent.isNotBlank()) {
                        settings.userAgentString = userAgent
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    addJavascriptInterface(OriginJsBridge(), "__fpOriginBridge")

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString()?.lowercase().orEmpty()
                            val dest = request?.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }
                                ?.value?.lowercase().orEmpty()
                            if (dest in BLOCKED_FETCH_DESTS || shouldBlockHeavyAsset(reqUrl)) {
                                return WebResourceResponse(
                                    "text/plain",
                                    "UTF-8",
                                    204,
                                    "No Content",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            view?.evaluateJavascript(ORIGIN_HOOK_JS, null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            view?.evaluateJavascript(ORIGIN_HOOK_JS, null)
                            if (!currentLoadSignal.isCompleted) {
                                currentLoadSignal.complete(true)
                            }
                        }
                    }
                }
            }
            webView = wv

            withContext(Dispatchers.Main) {
                wv.loadUrl(entryUrl)
            }
            withTimeoutOrNull(12_000L) { firstSignal.await() }

            // 等待可能的动态挑战自刷新（如 __ac_nonce -> __ac_signature 二次刷新）及首包 API 捕获完成
            var stableChecks = 0
            for (attempt in 0 until 18) {
                delay(320L)
                val probeState = evalSyncString(
                    wv,
                    "(function(){ try { if(window.__fpSilenceMedia) window.__fpSilenceMedia(); return document.readyState + '|' + (window.__fpHookInstalled ? '1' : '0') + '|' + ((window.__fpCapturedQueue && window.__fpCapturedQueue.length) || 0) + '|' + (document.cookie ? document.cookie.length : 0); } catch(e){ return 'err'; } })()",
                )
                if (probeState.startsWith("complete|1|") || probeState.startsWith("interactive|1|")) {
                    stableChecks++
                    val capturedCount = probeState.split('|').getOrNull(2)?.toIntOrNull() ?: 0
                    if (capturedCount > 0 || stableChecks >= 11) {
                        break
                    }
                }
            }
            lastPageReadyAt = System.currentTimeMillis()
            wv
        }

        suspend fun executeInOrigin(jsBody: String, timeoutMs: Long): String {
            val wv = ensureReady(forceReload = false)
            val reqId = "wf_${callSeq.getAndIncrement()}"
            val deferred = CompletableDeferred<String>()
            webFetchPending[reqId] = deferred
            val wrapped = """
                (async function() {
                  try {
                    if (window.__fpSilenceMedia) window.__fpSilenceMedia();
                    const __fn = async function(reqId) { $jsBody };
                    const __res = await __fn('$reqId');
                    __fpOriginBridge.onWebFetchResult('$reqId', JSON.stringify({ ok: true, data: __res }));
                  } catch (err) {
                    __fpOriginBridge.onWebFetchResult('$reqId', JSON.stringify({ ok: false, error: String((err && err.message) || err) }));
                  }
                })();
            """.trimIndent()
            withContext(Dispatchers.Main) {
                wv.evaluateJavascript(wrapped, null)
            }
            return try {
                withTimeoutOrNull(timeoutMs) { deferred.await() }
                    ?: JSONObject().put("ok", false).put("error", "同源会话请求超时 (${timeoutMs}ms)").toString()
            } finally {
                webFetchPending.remove(reqId)
            }
        }

        private suspend fun evalSyncString(wv: WebView, expr: String): String {
            val d = CompletableDeferred<String>()
            withContext(Dispatchers.Main) {
                wv.evaluateJavascript(expr) { raw ->
                    val unquoted = raw?.trim()?.let {
                        if (it.startsWith("\"") && it.endsWith("\"") && it.length >= 2) {
                            it.substring(1, it.length - 1)
                        } else {
                            it
                        }
                    }.orEmpty()
                    d.complete(unquoted)
                }
            }
            return withTimeoutOrNull(2_500L) { d.await() }.orEmpty()
        }

        fun destroy() {
            runCatching {
                webView?.stopLoading()
                webView?.loadUrl("about:blank")
                webView?.destroy()
            }
            webView = null
            lastPageReadyAt = 0L
        }
    }

    private val BLOCKED_FETCH_DESTS = setOf("video", "audio", "image", "font")

    class OriginJsBridge {
        @JavascriptInterface
        fun onWebFetchResult(reqId: String, payload: String) {
            webFetchPending.remove(reqId)?.complete(payload)
        }
    }

    private fun shouldBlockHeavyAsset(lowerUrl: String): Boolean {
        val path = lowerUrl.substringBefore('?')
        return path.endsWith(".mp4") ||
            path.endsWith(".m4s") ||
            path.endsWith(".flv") ||
            path.endsWith(".ts") ||
            path.endsWith(".mp3") ||
            path.endsWith(".aac") ||
            path.endsWith(".ogg") ||
            path.endsWith(".webp") ||
            path.endsWith(".jpg") ||
            path.endsWith(".jpeg") ||
            path.endsWith(".png") ||
            path.endsWith(".gif") ||
            path.endsWith(".avif") ||
            path.endsWith(".woff2") ||
            path.endsWith(".ttf")
    }

    fun syncSavedCookiesToWebKit(sourceId: String, targetUrl: String) {
        val cookieStr = DouyinStore.accountOf(sourceId).cookie.trim()
        if (cookieStr.isEmpty()) return
        runCatching {
            val uri = URI(targetUrl)
            val host = uri.host ?: return
            val scheme = uri.scheme ?: "https"
            val baseOrigin = "$scheme://$host"
            val rootDomain = host.split('.').let { parts ->
                if (parts.size >= 2) ".${parts.takeLast(2).joinToString(".")}" else host
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cookieStr.split(';').forEach { part ->
                val pair = part.trim()
                if (pair.contains('=')) {
                    cm.setCookie(baseOrigin, "$pair; Domain=$rootDomain; Path=/")
                    cm.setCookie(baseOrigin, "$pair; Path=/")
                }
            }
            cm.flush()
        }
    }

    private fun getOrCreateOriginSession(
        appContext: Context,
        sourceId: String,
        entryUrl: String,
        userAgent: String,
    ): OriginSessionHolder {
        val host = runCatching { URI(entryUrl).host.orEmpty() }.getOrDefault(entryUrl)
        val key = "$sourceId::$host"
        return originSessions.getOrPut(key) {
            OriginSessionHolder(
                appContext = appContext,
                sourceId = sourceId,
                entryUrl = entryUrl,
                userAgent = userAgent.ifBlank { DouyinHttp.DEFAULT_UA_DESKTOP },
            )
        }
    }

    private class SandboxNativeBridge(private val appContext: Context) {
        @JavascriptInterface
        fun takeSlot(slotId: String): String = memorySlots.remove(slotId).orEmpty()

        @JavascriptInterface
        fun resolveCall(callId: String, jsonResult: String) {
            pendingCalls.remove(callId)?.complete(jsonResult)
        }

        @JavascriptInterface
        fun getAccountCookie(sourceId: String): String =
            DouyinStore.accountOf(sourceId).cookie

        @JavascriptInterface
        fun getWebKitCookie(url: String): String =
            runCatching { CookieManager.getInstance().getCookie(url).orEmpty() }.getOrDefault("")

        @JavascriptInterface
        fun md5(text: String): String = DouyinHttp.md5Hex(text)

        @JavascriptInterface
        fun sha256(text: String): String = DouyinHttp.sha256Hex(text)

        @JavascriptInterface
        fun hmacSha256(key: String, data: String): String = DouyinHttp.hmacSha256Hex(key, data)

        @JavascriptInterface
        fun gzipDecompressBase64ToUtf8(b64: String): String =
            String(DouyinHttp.gzipDecompress(DouyinHttp.base64Decode(b64)), Charsets.UTF_8)

        @JavascriptInterface
        fun zlibInflateBase64ToUtf8(b64: String): String =
            String(DouyinHttp.zlibInflate(DouyinHttp.base64Decode(b64)), Charsets.UTF_8)

        @JavascriptInterface
        fun httpAsync(reqId: String, optionsJson: String) {
            ioPool.execute {
                val reply = try {
                    val opt = JSONObject(optionsJson)
                    val url = opt.optString("url").trim()
                    val method = opt.optString("method", "GET").uppercase()
                    val timeoutMs = opt.optInt("timeoutMs", 14_000).coerceIn(2_000, 30_000)
                    val followRedirects = opt.optBoolean("followRedirects", true)
                    val responseBinary = opt.optBoolean("binary", false)
                    val charsetHint = opt.optString("charset")
                    val sourceId = opt.optString("sourceId")
                    val useAccountCookie = opt.optBoolean("useAccountCookie", true)

                    val headers = LinkedHashMap<String, String>()
                    opt.optJSONObject("headers")?.let { hObj ->
                        val keys = hObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = hObj.optString(k)
                            if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                        }
                    }

                    if (useAccountCookie && sourceId.isNotBlank()) {
                        val savedCookie = DouyinStore.accountOf(sourceId).cookie.trim()
                        val webCookie = runCatching { CookieManager.getInstance().getCookie(url).orEmpty() }.getOrDefault("")
                        val combined = listOf(webCookie, savedCookie).filter { it.isNotBlank() }.joinToString("; ")
                        if (combined.isNotEmpty()) {
                            val existingKey = headers.keys.firstOrNull { it.equals("Cookie", true) }
                            if (existingKey == null) {
                                headers["Cookie"] = combined
                            } else {
                                headers[existingKey] = "${headers[existingKey]}; $combined"
                            }
                        }
                    }

                    val bodyBytes: ByteArray? = when {
                        opt.has("bodyBase64") && opt.optString("bodyBase64").isNotEmpty() ->
                            DouyinHttp.base64Decode(opt.optString("bodyBase64"))
                        opt.has("body") && !opt.isNull("body") ->
                            opt.optString("body").toByteArray(Charsets.UTF_8)
                        else -> null
                    }

                    val resp = DouyinHttp.request(
                        url = url,
                        method = method,
                        headers = headers,
                        bodyBytes = bodyBytes,
                        timeoutMs = timeoutMs,
                        followRedirects = followRedirects,
                    )

                    JSONObject()
                        .put("ok", true)
                        .put("status", resp.statusCode)
                        .put("url", resp.finalUrl)
                        .put("headers", JSONObject(resp.headers))
                        .put("setCookies", JSONArray(resp.setCookies))
                        .apply {
                            if (responseBinary) {
                                put("bodyBase64", DouyinHttp.base64Encode(resp.bodyBytes))
                            } else {
                                put("body", resp.text(charsetHint))
                            }
                        }
                        .toString()
                } catch (e: Throwable) {
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: e.javaClass.simpleName)
                        .toString()
                }
                val slotId = putSlot(reply)
                dispatchSandboxEvent("window.__fpOnNativeCallback('$reqId', '$slotId');")
            }
        }

        @JavascriptInterface
        fun webSessionAsync(reqId: String, optionsJson: String) {
            ioPool.execute {
                val reply = try {
                    val opt = JSONObject(optionsJson)
                    val sourceId = opt.optString("sourceId")
                    val entryUrl = opt.optString("entryUrl").trim()
                    if (entryUrl.isEmpty()) error("webSession requires entryUrl")
                    val ua = opt.optString("userAgent", DouyinHttp.DEFAULT_UA_DESKTOP)
                    val timeoutMs = opt.optLong("timeoutMs", 20_000L).coerceIn(3_000L, 30_000L)
                    val action = opt.optString("action", "fetch")
                    val holder = getOrCreateOriginSession(appContext, sourceId, entryUrl, ua)

                    kotlinx.coroutines.runBlocking {
                        if (opt.optBoolean("reload", false)) {
                            holder.ensureReady(forceReload = true)
                        }
                        when (action) {
                            "drainCaptured" -> {
                                val patternQuoted = JSONObject.quote(opt.optString("pattern", ""))
                                holder.executeInOrigin(
                                    """
                                    const pat = $patternQuoted;
                                    const q = window.__fpCapturedQueue || [];
                                    const matched = [];
                                    const remain = [];
                                    for (let i = 0; i < q.length; i++) {
                                      if (!pat || (q[i].url && q[i].url.indexOf(pat) >= 0)) matched.push(q[i]);
                                      else remain.push(q[i]);
                                    }
                                    window.__fpCapturedQueue = remain;
                                    return matched;
                                    """.trimIndent(),
                                    timeoutMs,
                                )
                            }

                            "eval" -> {
                                val scriptBody = opt.optString("script", "return null;")
                                holder.executeInOrigin(scriptBody, timeoutMs)
                            }

                            else -> {
                                // 默认在同源页面上下文中执行 XHR（兼容前端页面对 XMLHttpRequest/fetch 的自动签名拦截器）
                                val targetUrlQuoted = JSONObject.quote(opt.optString("url"))
                                val methodQuoted = JSONObject.quote(opt.optString("method", "GET").uppercase())
                                val headersJson = opt.optJSONObject("headers")?.toString() ?: "{}"
                                val bodyVal = if (opt.has("body") && !opt.isNull("body")) {
                                    JSONObject.quote(opt.optString("body"))
                                } else {
                                    "null"
                                }
                                val transport = opt.optString("transport", "xhr")
                                if (transport == "fetch") {
                                    holder.executeInOrigin(
                                        """
                                        const hdrs = $headersJson;
                                        const init = { method: $methodQuoted, credentials: 'include', headers: hdrs };
                                        const b = $bodyVal;
                                        if (b !== null && init.method !== 'GET') init.body = b;
                                        const resp = await window.fetch($targetUrlQuoted, init);
                                        const text = await resp.text();
                                        return { status: resp.status, url: resp.url || $targetUrlQuoted, body: text };
                                        """.trimIndent(),
                                        timeoutMs,
                                    )
                                } else {
                                    holder.executeInOrigin(
                                        """
                                        return await new Promise((resolve, reject) => {
                                          const xhr = new XMLHttpRequest();
                                          xhr.open($methodQuoted, $targetUrlQuoted, true);
                                          xhr.withCredentials = true;
                                          const hdrs = $headersJson;
                                          for (const k of Object.keys(hdrs)) {
                                            try { xhr.setRequestHeader(k, hdrs[k]); } catch (e) {}
                                          }
                                          xhr.timeout = ${timeoutMs - 1500L};
                                          xhr.onload = () => resolve({
                                            status: xhr.status,
                                            url: xhr.responseURL || $targetUrlQuoted,
                                            body: xhr.responseText || ''
                                          });
                                          xhr.onerror = () => reject(new Error('XHR network error'));
                                          xhr.ontimeout = () => reject(new Error('XHR timeout'));
                                          xhr.send($bodyVal);
                                        });
                                        """.trimIndent(),
                                        timeoutMs,
                                    )
                                }
                            }
                        }
                    }
                } catch (e: Throwable) {
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: e.javaClass.simpleName)
                        .toString()
                }
                val slotId = putSlot(reply)
                dispatchSandboxEvent("window.__fpOnNativeCallback('$reqId', '$slotId');")
            }
        }
    }

    private const val ORIGIN_HOOK_JS = """
(function() {
  window.__fpSilenceMedia = function() {
    try {
      const els = document.querySelectorAll('video, audio');
      for (let i = 0; i < els.length; i++) {
        try {
          els[i].muted = true;
          els[i].volume = 0;
          if (!els[i].paused) els[i].pause();
          els[i].removeAttribute('src');
        } catch (e) {}
      }
    } catch (e) {}
  };
  if (window.__fpHookInstalled) {
    window.__fpSilenceMedia();
    return;
  }
  window.__fpHookInstalled = true;
  window.__fpCapturedQueue = window.__fpCapturedQueue || [];

  try {
    if (window.HTMLMediaElement && HTMLMediaElement.prototype) {
      HTMLMediaElement.prototype.play = function() {
        try { this.muted = true; this.pause(); } catch (e) {}
        return Promise.resolve();
      };
    }
  } catch (e) {}

  function recordCapture(url, body) {
    try {
      if (!url || !body || typeof body !== 'string' || body.length < 32) return;
      if (body.charAt(0) !== '{' && body.charAt(0) !== '[') return;
      const q = window.__fpCapturedQueue;
      if (q.length > 24) q.shift();
      q.push({ url: String(url), body: body, ts: Date.now() });
    } catch (e) {}
  }

  try {
    const rawOpen = XMLHttpRequest.prototype.open;
    const rawSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, url) {
      this.__fpUrl = url;
      return rawOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function() {
      this.addEventListener('load', function() {
        try {
          if (this.responseType === '' || this.responseType === 'text') {
            recordCapture(this.__fpUrl, this.responseText);
          }
        } catch (e) {}
      });
      return rawSend.apply(this, arguments);
    };
  } catch (e) {}

  try {
    if (window.fetch) {
      const rawFetch = window.fetch;
      window.fetch = function(input, init) {
        const u = (typeof input === 'string') ? input : (input && input.url) || '';
        return rawFetch.apply(this, arguments).then(function(resp) {
          try {
            const cloned = resp.clone();
            cloned.text().then(function(txt) { recordCapture(u, txt); }).catch(function(){});
          } catch (e) {}
          return resp;
        });
      };
    }
  } catch (e) {}

  setInterval(window.__fpSilenceMedia, 800);
})();
"""

    private const val BOOTSTRAP_JS = """
(function() {
  const sources = Object.create(null);
  const callbacks = Object.create(null);
  let reqSeq = 1;

  window.__fpOnNativeCallback = function(reqId, slotId) {
    const cb = callbacks[reqId];
    delete callbacks[reqId];
    const raw = __fpShortNative.takeSlot(slotId);
    if (!cb) return;
    try {
      const res = JSON.parse(raw);
      if (res.ok) cb.resolve(res);
      else cb.reject(new Error(res.error || 'Native call failed'));
    } catch (e) {
      cb.reject(e);
    }
  };

  function createRuntime(sourceId) {
    function http(options) {
      const opt = Object.assign({ sourceId: sourceId }, options || {});
      if (opt.form && typeof opt.form === 'object') {
        const params = [];
        for (const k of Object.keys(opt.form)) {
          params.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(opt.form[k] ?? '')));
        }
        opt.body = params.join('&');
        opt.headers = Object.assign({ 'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8' }, opt.headers || {});
        delete opt.form;
      } else if (opt.json && typeof opt.json === 'object') {
        opt.body = JSON.stringify(opt.json);
        opt.headers = Object.assign({ 'Content-Type': 'application/json; charset=UTF-8' }, opt.headers || {});
        delete opt.json;
      }
      return new Promise((resolve, reject) => {
        const reqId = 'r_' + (reqSeq++);
        callbacks[reqId] = {
          resolve: function(res) {
            res.json = function() { return JSON.parse(res.body || '{}'); };
            resolve(res);
          },
          reject: reject
        };
        __fpShortNative.httpAsync(reqId, JSON.stringify(opt));
      });
    }

    function webSession(options) {
      const opt = Object.assign({ sourceId: sourceId }, options || {});
      return new Promise((resolve, reject) => {
        const reqId = 'w_' + (reqSeq++);
        callbacks[reqId] = {
          resolve: function(res) { resolve(res.data); },
          reject: reject
        };
        __fpShortNative.webSessionAsync(reqId, JSON.stringify(opt));
      });
    }

    return {
      sourceId: sourceId,
      http: http,
      get: (url, headers) => http({ url: url, method: 'GET', headers: headers }),
      post: (url, body, headers) => http({ url: url, method: 'POST', body: body, headers: headers }),
      webFetch: (options) => webSession(Object.assign({ action: 'fetch' }, options || {})),
      webEval: (options) => webSession(Object.assign({ action: 'eval' }, options || {})),
      webDrainCaptured: (entryUrl, pattern) => webSession({ action: 'drainCaptured', entryUrl: entryUrl, pattern: pattern || '' }),
      getCookie: () => String(__fpShortNative.getAccountCookie(sourceId) || ''),
      getWebCookie: (url) => String(__fpShortNative.getWebKitCookie(url || '') || ''),
      md5: (s) => String(__fpShortNative.md5(String(s ?? ''))),
      sha256: (s) => String(__fpShortNative.sha256(String(s ?? ''))),
      hmacSha256: (k, d) => String(__fpShortNative.hmacSha256(String(k ?? ''), String(d ?? ''))),
      gzipToUtf8: (b64) => String(__fpShortNative.gzipDecompressBase64ToUtf8(String(b64 ?? ''))),
      zlibToUtf8: (b64) => String(__fpShortNative.zlibInflateBase64ToUtf8(String(b64 ?? ''))),
      qs: function(params) {
        const parts = [];
        for (const k of Object.keys(params || {})) {
          const v = params[k];
          if (v !== undefined && v !== null) {
            parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)));
          }
        }
        return parts.join('&');
      }
    };
  }

  window.__fpLoadSource = async function(callId, slotId) {
    try {
      const payload = JSON.parse(__fpShortNative.takeSlot(slotId));
      const sourceId = payload.sourceId;
      let code = String(payload.code || '').trim();
      code = code.replace(/^\uFEFF/, '');
      code = code.replace(/export\s+default\s+/g, 'module.exports = ');
      const kp = createRuntime(sourceId);
      const module = { exports: {} };
      const exports = module.exports;
      const fn = new Function('kp', 'foxplay', 'module', 'exports', code + '\n;return module.exports;');
      let exported = fn(kp, kp, module, exports);
      if (typeof exported === 'function') {
        exported = await exported(kp);
      }
      if (!exported || typeof exported !== 'object') {
        throw new Error('脚本未导出有效的对象 (module.exports)');
      }
      sources[sourceId] = { instance: exported, kp: kp };
      __fpShortNative.resolveCall(callId, JSON.stringify({ ok: true }));
    } catch (e) {
      __fpShortNative.resolveCall(callId, JSON.stringify({ ok: false, error: String((e && e.message) || e) }));
    }
  };

  window.__fpCallSource = async function(callId, slotId) {
    try {
      const payload = JSON.parse(__fpShortNative.takeSlot(slotId));
      const entry = sources[payload.sourceId];
      if (!entry) throw new Error('Source not loaded: ' + payload.sourceId);
      const inst = entry.instance;
      const method = payload.method;
      const fn = inst[method];
      if (typeof fn !== 'function') {
        throw new Error('源未实现方法: ' + method);
      }
      const args = Array.isArray(payload.args) ? payload.args : [];
      const data = await fn.apply(inst, args.concat([entry.kp]));
      __fpShortNative.resolveCall(callId, JSON.stringify({ ok: true, data: data ?? null }));
    } catch (e) {
      __fpShortNative.resolveCall(callId, JSON.stringify({ ok: false, error: String((e && e.message) || e) }));
    }
  };
})();
"""
}
