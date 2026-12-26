package com.github.tvbox.osc.mobile.ext.livecast.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveCategoryGroup
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveDanmakuMessage
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayLine
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveQualityOption
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveResolvedPlayback
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomPage
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSubCategory
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 独立无界面 ES2022 JS 直播平台沙箱：
 * - 零外部插件依赖（无需安装 quickjs 即可运行任意直播平台适配器脚本，如虎牙、斗鱼、B站、抖音、CC、YY、Twitch 等）
 * - 原生桥接免 CORS HTTP 请求、Zlib/Gzip 解压、MD5/SHA256/HMAC 签名，以及双向二进制/文本 WebSocket 实时弹幕通道
 */
object JsLivePlatformSandbox {
    private const val TAG = "FoxPlayLiveJS"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val httpPool = Executors.newCachedThreadPool { r ->
        Thread(r, "fp-livecast-js-io").apply { isDaemon = true }
    }
    private val tcpWriteExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fp-livecast-tcp-write").apply { isDaemon = true }
    }

    private val callSeq = AtomicLong(1L)
    private val danmakuSeq = AtomicLong(1L)
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val loadedDigests = ConcurrentHashMap<String, String>()
    private val initMutex = Mutex()

    @Volatile private var webView: WebView? = null
    @Volatile private var bridgeReady: CompletableDeferred<Boolean>? = null

    /** 当前活跃直播间的弹幕回调目标（sourceId::roomId -> listener） */
    @Volatile private var activeDanmakuRoomKey: String = ""
    @Volatile private var danmakuListener: ((LiveDanmakuMessage) -> Unit)? = null

    fun bindDanmakuListener(roomKey: String, listener: ((LiveDanmakuMessage) -> Unit)?) {
        activeDanmakuRoomKey = roomKey
        danmakuListener = listener
    }

    fun invalidateSource(sourceId: String) {
        loadedDigests.remove(sourceId)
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
                addJavascriptInterface(NativeBridge(), "__fpLiveNative")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!ready.isCompleted) ready.complete(true)
                    }
                }
                loadDataWithBaseURL(
                    "https://foxplay.live.local/",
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

    private suspend fun ensureSourceLoaded(context: Context, source: LivePlatformSource) {
        val wv = ensureSandbox(context)
        val code = source.scriptOrConfig
        if (code.isBlank()) error("平台源 [${source.name}] 脚本为空")
        val digest = LiveCastHttp.md5Hex(code)
        if (loadedDigests[source.id] == digest) return

        val raw = invokeJs(
            wv = wv,
            fnName = "__fpLoadPlatform",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("code", code),
            timeoutMs = 12_000L,
        )
        val res = JSONObject(raw)
        if (!res.optBoolean("ok", false)) {
            val err = res.optString("error", "直播平台脚本加载失败")
            Log.w(TAG, "Failed to load JS live platform ${source.name}: $err")
            error(err)
        }
        loadedDigests[source.id] = digest
    }

    suspend fun getRecommendRooms(
        context: Context,
        source: LivePlatformSource,
        page: Int,
    ): LiveRoomPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallMethod",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getRecommendRooms")
                .put("args", JSONArray().put(page)),
            timeoutMs = 15_000L,
        )
        return parseRoomPageResponse(raw, source, page)
    }

    suspend fun getCategories(
        context: Context,
        source: LivePlatformSource,
    ): List<LiveCategoryGroup> {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallMethod",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getCategories")
                .put("args", JSONArray()),
            timeoutMs = 15_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "获取平台分区失败"))
        }
        val arr = root.optJSONArray("data") ?: return emptyList()
        val result = ArrayList<LiveCategoryGroup>(arr.length())
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val gid = g.optString("id").trim()
            val gTitle = g.optString("title").ifBlank { g.optString("name") }.trim()
            if (gid.isEmpty() || gTitle.isEmpty()) continue
            val subArr = g.optJSONArray("children") ?: g.optJSONArray("subCategories")
            val subs = ArrayList<LiveSubCategory>()
            if (subArr != null) {
                for (j in 0 until subArr.length()) {
                    val s = subArr.optJSONObject(j) ?: continue
                    val sub = LiveSubCategory.fromJson(
                        if (s.optString("parentId").isBlank()) JSONObject(s.toString()).put("parentId", gid) else s,
                    )
                    if (sub != null) subs += sub
                }
            }
            result += LiveCategoryGroup(
                id = gid,
                title = gTitle,
                children = subs,
            )
        }
        return result
    }

    suspend fun getCategoryRooms(
        context: Context,
        source: LivePlatformSource,
        categoryId: String,
        parentId: String,
        page: Int,
    ): LiveRoomPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallMethod",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getCategoryRooms")
                .put("args", JSONArray().put(categoryId).put(parentId).put(page)),
            timeoutMs = 15_000L,
        )
        return parseRoomPageResponse(raw, source, page)
    }

    suspend fun searchRooms(
        context: Context,
        source: LivePlatformSource,
        keyword: String,
        page: Int,
    ): LiveRoomPage {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallMethod",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "searchRooms")
                .put("args", JSONArray().put(keyword).put(page)),
            timeoutMs = 15_000L,
        )
        return parseRoomPageResponse(raw, source, page)
    }

    suspend fun getRoomDetail(
        context: Context,
        source: LivePlatformSource,
        roomId: String,
    ): LiveRoomItem? {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpCallMethod",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("method", "getRoomDetail")
                .put("args", JSONArray().put(roomId)),
            timeoutMs = 12_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) return null
        val data = root.optJSONObject("data") ?: return null
        return LiveRoomItem.fromJson(data, source.id, source.name)
    }

    suspend fun resolvePlayback(
        context: Context,
        source: LivePlatformSource,
        room: LiveRoomItem,
        preferredQualityId: String,
    ): LiveResolvedPlayback {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpResolvePlayback",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("roomId", room.roomId)
                .put("qualityId", preferredQualityId),
            timeoutMs = 18_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "解析直播流失败"))
        }
        val data = root.optJSONObject("data") ?: error("直播流返回格式为空")

        val updatedRoom = data.optJSONObject("room")?.let {
            LiveRoomItem.fromJson(it, source.id, source.name)
        }?.let { detail ->
            room.copy(
                title = detail.title.ifBlank { room.title },
                streamerName = detail.streamerName.ifBlank { room.streamerName },
                streamerAvatar = detail.streamerAvatar.ifBlank { room.streamerAvatar },
                coverUrl = detail.coverUrl.ifBlank { room.coverUrl },
                categoryName = detail.categoryName.ifBlank { room.categoryName },
                onlineCount = if (detail.onlineCount > 0) detail.onlineCount else room.onlineCount,
                onlineCountText = detail.onlineCountText.ifBlank { room.onlineCountText },
                isLive = detail.isLive,
                announcement = detail.announcement.ifBlank { room.announcement },
            )
        } ?: room

        val qualities = ArrayList<LiveQualityOption>()
        data.optJSONArray("qualities")?.let { qArr ->
            for (i in 0 until qArr.length()) {
                val q = qArr.optJSONObject(i) ?: continue
                val qId = q.optString("id").ifBlank { q.optString("qn") }.trim()
                val qLabel = q.optString("label").ifBlank { q.optString("name") }.ifBlank { qId }.trim()
                if (qId.isNotEmpty()) {
                    qualities += LiveQualityOption(
                        id = qId,
                        label = qLabel,
                        sortOrder = q.optInt("sortOrder", i),
                    )
                }
            }
        }

        val lines = ArrayList<LivePlayLine>()
        data.optJSONArray("lines")?.let { lArr ->
            for (i in 0 until lArr.length()) {
                val item = lArr.opt(i)
                when (item) {
                    is JSONObject -> {
                        val url = item.optString("url").trim()
                        if (url.isNotEmpty()) {
                            lines += LivePlayLine(
                                name = item.optString("name").ifBlank { "线路 ${i + 1}" },
                                url = url,
                                headers = LiveRoomItem.parseHeaderMap(item.optJSONObject("headers")),
                                formatHint = item.optString("formatHint").ifBlank { item.optString("format") },
                            )
                        }
                    }
                    is String -> {
                        val url = item.trim()
                        if (url.isNotEmpty()) {
                            lines += LivePlayLine(name = "线路 ${i + 1}", url = url)
                        }
                    }
                }
            }
        }
        if (lines.isEmpty()) {
            data.optJSONArray("urls")?.let { uArr ->
                val sharedHeaders = LiveRoomItem.parseHeaderMap(data.optJSONObject("headers"))
                for (i in 0 until uArr.length()) {
                    val url = uArr.optString(i).trim()
                    if (url.isNotEmpty()) {
                        lines += LivePlayLine(
                            name = "线路 ${i + 1}",
                            url = url,
                            headers = sharedHeaders,
                        )
                    }
                }
            }
        }
        val singleUrl = data.optString("url").trim()
        if (lines.isEmpty() && singleUrl.isNotEmpty()) {
            lines += LivePlayLine(
                name = "主线路",
                url = singleUrl,
                headers = LiveRoomItem.parseHeaderMap(data.optJSONObject("headers")),
            )
        }

        val activeQ = data.optString("activeQualityId")
            .ifBlank { preferredQualityId }
            .ifBlank { qualities.firstOrNull()?.id.orEmpty() }

        val extraMap = LinkedHashMap<String, String>()
        data.optJSONObject("danmakuExtra")?.let { ex ->
            val keys = ex.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                extraMap[k] = ex.optString(k)
            }
        }

        return LiveResolvedPlayback(
            room = updatedRoom,
            qualities = qualities,
            activeQualityId = activeQ,
            lines = lines,
            danmakuWsUrl = data.optString("danmakuWsUrl"),
            danmakuHeartbeat = data.optString("danmakuHeartbeat"),
            danmakuExtra = extraMap,
        )
    }

    suspend fun startDanmaku(
        context: Context,
        source: LivePlatformSource,
        roomId: String,
        extra: Map<String, String>,
    ): Boolean {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv = wv,
            fnName = "__fpStartDanmaku",
            payload = JSONObject()
                .put("sourceId", source.id)
                .put("roomId", roomId)
                .put("extra", JSONObject(extra)),
            timeoutMs = 10_000L,
        )
        val root = JSONObject(raw)
        return root.optBoolean("ok", false) && root.optBoolean("handled", false)
    }

    suspend fun stopDanmaku(context: Context, sourceId: String, roomId: String) {
        val wv = webView ?: return
        runCatching {
            invokeJs(
                wv = wv,
                fnName = "__fpStopDanmaku",
                payload = JSONObject()
                    .put("sourceId", sourceId)
                    .put("roomId", roomId),
                timeoutMs = 3_000L,
            )
        }
    }

    private fun parseRoomPageResponse(
        rawJson: String,
        source: LivePlatformSource,
        page: Int,
    ): LiveRoomPage {
        val root = JSONObject(rawJson)
        if (!root.optBoolean("ok", false)) {
            error(root.optString("error", "请求直播列表失败"))
        }
        val data = root.opt("data")
        val arr: JSONArray?
        val hasMore: Boolean
        when (data) {
            is JSONArray -> {
                arr = data
                hasMore = data.length() >= 10
            }
            is JSONObject -> {
                arr = data.optJSONArray("rooms") ?: data.optJSONArray("list") ?: data.optJSONArray("items")
                hasMore = if (data.has("hasMore")) {
                    data.optBoolean("hasMore", false)
                } else {
                    val totalPage = data.optInt("pageCount", data.optInt("totalPage", 0))
                    if (totalPage > 0) page < totalPage else (arr?.length() ?: 0) >= 10
                }
            }
            else -> {
                arr = null
                hasMore = false
            }
        }
        if (arr == null) return LiveRoomPage(emptyList(), false)
        val list = ArrayList<LiveRoomItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            LiveRoomItem.fromJson(obj, source.id, source.name)?.let { list += it }
        }
        return LiveRoomPage(rooms = list, hasMore = hasMore && list.isNotEmpty())
    }

    private suspend fun invokeJs(
        wv: WebView,
        fnName: String,
        payload: JSONObject,
        timeoutMs: Long,
    ): String {
        val callId = "c_${callSeq.getAndIncrement()}"
        val deferred = CompletableDeferred<String>()
        pendingCalls[callId] = deferred
        val argQuoted = JSONObject.quote(payload.toString())
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript("window.$fnName('$callId', $argQuoted);", null)
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: JSONObject().put("ok", false).put("error", "脚本执行超时 (${timeoutMs}ms)").toString()
        } finally {
            pendingCalls.remove(callId)
        }
    }

    private fun dispatchJsEvent(script: String) {
        val wv = webView ?: return
        mainHandler.post {
            runCatching { wv.evaluateJavascript(script, null) }
        }
    }

    private class NativeBridge {
        @JavascriptInterface
        fun resolveCall(callId: String, jsonResult: String) {
            pendingCalls.remove(callId)?.complete(jsonResult)
        }

        @JavascriptInterface
        fun getAccountCookie(sourceId: String): String =
            LiveCastStore.accountOf(sourceId).cookie

        @JavascriptInterface
        fun md5(text: String): String = LiveCastHttp.md5Hex(text)

        @JavascriptInterface
        fun sha256(text: String): String = LiveCastHttp.sha256Hex(text)

        @JavascriptInterface
        fun hmacSha256(key: String, data: String): String = LiveCastHttp.hmacSha256Hex(key, data)

        @JavascriptInterface
        fun zlibInflateBase64ToUtf8(b64: String): String {
            val inflated = LiveCastHttp.zlibInflate(LiveCastHttp.base64Decode(b64))
            return String(inflated, Charsets.UTF_8)
        }

        @JavascriptInterface
        fun zlibInflateBase64ToBase64(b64: String): String {
            val inflated = LiveCastHttp.zlibInflate(LiveCastHttp.base64Decode(b64))
            return LiveCastHttp.base64Encode(inflated)
        }

        @JavascriptInterface
        fun gzipDecompressBase64ToUtf8(b64: String): String {
            val out = LiveCastHttp.gzipDecompress(LiveCastHttp.base64Decode(b64))
            return String(out, Charsets.UTF_8)
        }

        @JavascriptInterface
        fun httpAsync(reqId: String, optionsJson: String) {
            httpPool.execute {
                val reply = try {
                    val opt = JSONObject(optionsJson)
                    val url = opt.optString("url").trim()
                    val method = opt.optString("method", "GET").uppercase()
                    val timeoutMs = opt.optInt("timeoutMs", 12_000).coerceIn(2_000, 30_000)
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
                        val savedCookie = LiveCastStore.accountOf(sourceId).cookie.trim()
                        if (savedCookie.isNotEmpty()) {
                            val existingCookieKey = headers.keys.firstOrNull { it.equals("Cookie", true) }
                            if (existingCookieKey == null) {
                                headers["Cookie"] = savedCookie
                            } else {
                                headers[existingCookieKey] = "${headers[existingCookieKey]}; $savedCookie"
                            }
                        }
                    }

                    val bodyBytes: ByteArray? = when {
                        opt.has("bodyBase64") && opt.optString("bodyBase64").isNotEmpty() ->
                            LiveCastHttp.base64Decode(opt.optString("bodyBase64"))
                        opt.has("body") && !opt.isNull("body") ->
                            opt.optString("body").toByteArray(Charsets.UTF_8)
                        else -> null
                    }

                    val resp = LiveCastHttp.request(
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
                                put("bodyBase64", LiveCastHttp.base64Encode(resp.bodyBytes))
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
                val quoted = JSONObject.quote(reply)
                dispatchJsEvent("window.__fpOnHttpDone('$reqId', $quoted);")
            }
        }

        @JavascriptInterface
        fun wsOpen(url: String, headersJson: String): String {
            val headers = runCatching {
                LiveRoomItem.parseHeaderMap(JSONObject(headersJson))
            }.getOrDefault(emptyMap())

            return LiveCastHttp.openWebSocket(
                url = url,
                headers = headers,
                callback = object : LiveCastHttp.WsCallback {
                    override fun onOpen(socketId: String) {
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'open', '');")
                    }

                    override fun onText(socketId: String, text: String) {
                        val q = JSONObject.quote(text)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'text', $q);")
                    }

                    override fun onBinaryBase64(socketId: String, base64: String) {
                        val q = JSONObject.quote(base64)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'binary', $q);")
                    }

                    override fun onClosingOrClosed(socketId: String, code: Int, reason: String) {
                        val q = JSONObject.quote(reason)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'close', $q);")
                    }

                    override fun onError(socketId: String, message: String) {
                        val q = JSONObject.quote(message)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'error', $q);")
                    }
                },
            )
        }

        @JavascriptInterface
        fun wsSendText(socketId: String, text: String): Boolean =
            LiveCastHttp.sendWsText(socketId, text)

        @JavascriptInterface
        fun wsSendBase64(socketId: String, base64: String): Boolean =
            LiveCastHttp.sendWsBinaryBase64(socketId, base64)

        @JavascriptInterface
        fun wsClose(socketId: String) {
            LiveCastHttp.closeWebSocket(socketId)
        }

        @JavascriptInterface
        fun tcpOpen(host: String, port: Int): String {
            return LiveCastHttp.openTcpSocket(
                host = host,
                port = port,
                callback = object : LiveCastHttp.TcpCallback {
                    override fun onOpen(socketId: String) {
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'open', '');")
                    }

                    override fun onBinaryBase64(socketId: String, base64: String) {
                        val q = JSONObject.quote(base64)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'binary', $q);")
                    }

                    override fun onClosed(socketId: String) {
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'close', '');")
                    }

                    override fun onError(socketId: String, message: String) {
                        val q = JSONObject.quote(message)
                        dispatchJsEvent("window.__fpOnWsEvent('$socketId', 'error', $q);")
                    }
                },
            )
        }

        @JavascriptInterface
        fun tcpSendBase64(socketId: String, base64: String): Boolean {
            tcpWriteExecutor.execute { LiveCastHttp.sendTcpBinaryBase64(socketId, base64) }
            return true
        }

        @JavascriptInterface
        fun tcpClose(socketId: String) {
            LiveCastHttp.closeTcpSocket(socketId)
        }

        @JavascriptInterface
        fun emitDanmaku(sourceId: String, roomId: String, payloadJson: String) {
            val key = "$sourceId::$roomId"
            val listener = danmakuListener ?: return
            if (activeDanmakuRoomKey != key) return
            runCatching {
                val parsed = JSONObject(payloadJson)
                val arr = parsed.optJSONArray("items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        deliverSingleDanmaku(obj, listener)
                    }
                } else {
                    deliverSingleDanmaku(parsed, listener)
                }
            }
        }

        private fun deliverSingleDanmaku(
            obj: JSONObject,
            listener: (LiveDanmakuMessage) -> Unit,
        ) {
            val text = obj.optString("text").ifBlank { obj.optString("content") }.trim()
            if (text.isEmpty()) return
            val colorRaw = obj.opt("color")
            val colorInt = when (colorRaw) {
                is Number -> colorRaw.toInt() and 0xFFFFFF
                is String -> colorRaw.removePrefix("#").removePrefix("0x").toIntOrNull(16) ?: 0xFFFFFF
                else -> 0xFFFFFF
            }.let { if (it == 0) 0xFFFFFF else it }

            val msg = LiveDanmakuMessage(
                id = danmakuSeq.getAndIncrement(),
                user = obj.optString("user").ifBlank { obj.optString("nickname") },
                text = text,
                color = colorInt,
                mode = obj.optInt("mode", 1),
                badge = obj.optString("badge"),
                isSystem = obj.optBoolean("isSystem", false),
            )
            mainHandler.post { listener(msg) }
        }
    }

    private const val BOOTSTRAP_JS = """
(function() {
  const platforms = Object.create(null);
  const activeDanmakuSessions = Object.create(null);
  const httpCallbacks = Object.create(null);
  const wsHandlers = Object.create(null);
  let httpSeq = 1;

  function b64ToBytes(b64) {
    const bin = atob(b64 || '');
    const arr = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    return arr;
  }

  function bytesToB64(bytes) {
    const u8 = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    let bin = '';
    const chunk = 0x8000;
    for (let i = 0; i < u8.length; i += chunk) {
      bin += String.fromCharCode.apply(null, u8.subarray(i, i + chunk));
    }
    return btoa(bin);
  }

  window.__fpOnHttpDone = function(reqId, rawJson) {
    const cb = httpCallbacks[reqId];
    delete httpCallbacks[reqId];
    if (!cb) return;
    try {
      const res = JSON.parse(rawJson);
      if (res.ok) cb.resolve(res);
      else cb.reject(new Error(res.error || 'HTTP request failed'));
    } catch (e) {
      cb.reject(e);
    }
  };

  window.__fpOnWsEvent = function(socketId, type, payload) {
    const h = wsHandlers[socketId];
    if (!h) return;
    try {
      if (type === 'open') { if (h.onOpen) h.onOpen(); }
      else if (type === 'text') { if (h.onText) h.onText(payload); }
      else if (type === 'binary') {
        if (h.onBytes) h.onBytes(b64ToBytes(payload), payload);
      } else if (type === 'close') {
        delete wsHandlers[socketId];
        if (h.onClose) h.onClose(payload);
      } else if (type === 'error') {
        delete wsHandlers[socketId];
        if (h.onError) h.onError(payload);
      }
    } catch (e) {}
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
      const reqId = 'h_' + (httpSeq++);
      return new Promise((resolve, reject) => {
        httpCallbacks[reqId] = { resolve, reject };
        __fpLiveNative.httpAsync(reqId, JSON.stringify(opt));
      });
    }

    return {
      sourceId: sourceId,
      http: http,
      get: function(url, headers, extra) {
        return http(Object.assign({ url: url, method: 'GET', headers: headers || {} }, extra || {})).then(r => r.body || '');
      },
      getJson: function(url, headers, extra) {
        return http(Object.assign({ url: url, method: 'GET', headers: headers || {} }, extra || {})).then(r => JSON.parse(r.body || '{}'));
      },
      post: function(url, body, headers, extra) {
        return http(Object.assign({ url: url, method: 'POST', body: typeof body === 'string' ? body : JSON.stringify(body), headers: headers || {} }, extra || {})).then(r => r.body || '');
      },
      postForm: function(url, formObj, headers, extra) {
        return http(Object.assign({ url: url, method: 'POST', form: formObj, headers: headers || {} }, extra || {})).then(r => r.body || '');
      },
      getCookie: function() {
        return String(__fpLiveNative.getAccountCookie(sourceId) || '');
      },
      md5: function(s) { return String(__fpLiveNative.md5(String(s ?? ''))); },
      sha256: function(s) { return String(__fpLiveNative.sha256(String(s ?? ''))); },
      hmacSha256: function(k, s) { return String(__fpLiveNative.hmacSha256(String(k ?? ''), String(s ?? ''))); },
      base64ToBytes: b64ToBytes,
      bytesToBase64: bytesToB64,
      zlibInflateToString: function(bytesOrB64) {
        const b64 = typeof bytesOrB64 === 'string' ? bytesOrB64 : bytesToB64(bytesOrB64);
        return String(__fpLiveNative.zlibInflateBase64ToUtf8(b64) || '');
      },
      zlibInflateToBytes: function(bytesOrB64) {
        const b64 = typeof bytesOrB64 === 'string' ? bytesOrB64 : bytesToB64(bytesOrB64);
        const outB64 = String(__fpLiveNative.zlibInflateBase64ToBase64(b64) || '');
        return b64ToBytes(outB64);
      },
      gzipDecompressToString: function(bytesOrB64) {
        const b64 = typeof bytesOrB64 === 'string' ? bytesOrB64 : bytesToB64(bytesOrB64);
        return String(__fpLiveNative.gzipDecompressBase64ToUtf8(b64) || '');
      },
      wsOpen: function(url, headers, handlers) {
        const socketId = String(__fpLiveNative.wsOpen(String(url), JSON.stringify(headers || {})));
        wsHandlers[socketId] = handlers || {};
        return {
          id: socketId,
          sendText: function(t) { return __fpLiveNative.wsSendText(socketId, String(t)); },
          sendBytes: function(u8) { return __fpLiveNative.wsSendBase64(socketId, bytesToB64(u8)); },
          sendBase64: function(b64) { return __fpLiveNative.wsSendBase64(socketId, String(b64)); },
          close: function() {
            delete wsHandlers[socketId];
            __fpLiveNative.wsClose(socketId);
          }
        };
      },
      tcpOpen: function(host, port, handlers) {
        const socketId = String(__fpLiveNative.tcpOpen(String(host), Number(port)));
        wsHandlers[socketId] = handlers || {};
        return {
          id: socketId,
          sendBytes: function(u8) { return __fpLiveNative.tcpSendBase64(socketId, bytesToB64(u8)); },
          sendBase64: function(b64) { return __fpLiveNative.tcpSendBase64(socketId, String(b64)); },
          close: function() {
            delete wsHandlers[socketId];
            __fpLiveNative.tcpClose(socketId);
          }
        };
      },
      emitDanmaku: function(roomId, itemOrList) {
        const payload = Array.isArray(itemOrList) ? { items: itemOrList } : itemOrList;
        __fpLiveNative.emitDanmaku(sourceId, String(roomId), JSON.stringify(payload || {}));
      }
    };
  }

  function finish(callId, obj) {
    __fpLiveNative.resolveCall(callId, JSON.stringify(obj));
  }

  window.__fpLoadPlatform = async function(callId, rawPayload) {
    try {
      const p = JSON.parse(rawPayload);
      const kp = createRuntime(p.sourceId);
      const module = { exports: {} };
      const exports = module.exports;
      const fn = new Function('module', 'exports', 'kp', p.code + '\n;return module.exports;');
      const mod = await fn(module, exports, kp);
      const resolved = (mod && typeof mod === 'object' && mod.default) ? mod.default : mod;
      if (!resolved || typeof resolved !== 'object') {
        throw new Error('插件未导出有效的 module.exports 对象');
      }
      resolved.__kp = kp;
      platforms[p.sourceId] = resolved;
      finish(callId, { ok: true });
    } catch (e) {
      finish(callId, { ok: false, error: String(e && e.message ? e.message : e) });
    }
  };

  window.__fpCallMethod = async function(callId, rawPayload) {
    try {
      const p = JSON.parse(rawPayload);
      const mod = platforms[p.sourceId];
      if (!mod) throw new Error('平台未初始化: ' + p.sourceId);
      const fn = mod[p.method];
      if (typeof fn !== 'function') {
        if (p.method === 'getCategories') {
          finish(callId, { ok: true, data: [] });
          return;
        }
        throw new Error('该平台暂未实现接口: ' + p.method);
      }
      const data = await fn.apply(mod, p.args || []);
      finish(callId, { ok: true, data: data });
    } catch (e) {
      finish(callId, { ok: false, error: String(e && e.message ? e.message : e) });
    }
  };

  window.__fpResolvePlayback = async function(callId, rawPayload) {
    try {
      const p = JSON.parse(rawPayload);
      const mod = platforms[p.sourceId];
      if (!mod) throw new Error('平台未初始化: ' + p.sourceId);
      if (typeof mod.resolvePlayback === 'function') {
        const data = await mod.resolvePlayback(p.roomId, p.qualityId || '');
        finish(callId, { ok: true, data: data });
        return;
      }
      let qualities = [];
      if (typeof mod.getPlayQualities === 'function') {
        qualities = (await mod.getPlayQualities(p.roomId)) || [];
      }
      const targetQ = p.qualityId || (qualities[0] && (qualities[0].id || qualities[0].qn)) || '';
      if (typeof mod.getPlayUrls !== 'function') {
        throw new Error('平台插件未实现 resolvePlayback 或 getPlayUrls');
      }
      const playRes = await mod.getPlayUrls(p.roomId, targetQ);
      const data = Array.isArray(playRes)
        ? { qualities: qualities, activeQualityId: targetQ, lines: playRes }
        : Object.assign({ qualities: qualities, activeQualityId: targetQ }, playRes || {});
      finish(callId, { ok: true, data: data });
    } catch (e) {
      finish(callId, { ok: false, error: String(e && e.message ? e.message : e) });
    }
  };

  window.__fpStartDanmaku = async function(callId, rawPayload) {
    try {
      const p = JSON.parse(rawPayload);
      const mod = platforms[p.sourceId];
      if (!mod || typeof mod.startDanmaku !== 'function') {
        finish(callId, { ok: true, handled: false });
        return;
      }
      const key = p.sourceId + '::' + p.roomId;
      if (activeDanmakuSessions[key]) {
        try { activeDanmakuSessions[key](); } catch (e) {}
        delete activeDanmakuSessions[key];
      }
      const stopHandle = await mod.startDanmaku(p.roomId, p.extra || {}, function(dm) {
        mod.__kp.emitDanmaku(p.roomId, dm);
      });
      if (typeof stopHandle === 'function') {
        activeDanmakuSessions[key] = stopHandle;
      } else if (stopHandle && typeof stopHandle.stop === 'function') {
        activeDanmakuSessions[key] = function() { stopHandle.stop(); };
      }
      finish(callId, { ok: true, handled: true });
    } catch (e) {
      finish(callId, { ok: false, error: String(e && e.message ? e.message : e) });
    }
  };

  window.__fpStopDanmaku = async function(callId, rawPayload) {
    try {
      const p = JSON.parse(rawPayload);
      const key = p.sourceId + '::' + p.roomId;
      if (activeDanmakuSessions[key]) {
        try { activeDanmakuSessions[key](); } catch (e) {}
        delete activeDanmakuSessions[key];
      }
      const mod = platforms[p.sourceId];
      if (mod && typeof mod.stopDanmaku === 'function') {
        await mod.stopDanmaku(p.roomId);
      }
      finish(callId, { ok: true });
    } catch (e) {
      finish(callId, { ok: false, error: String(e) });
    }
  };
})();
"""
}
