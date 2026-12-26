package com.github.tvbox.osc.mobile.ext.livecast.network

import android.util.Base64
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class LiveHttpResponse(
    val statusCode: Int,
    val finalUrl: String,
    val headers: Map<String, String>,
    val setCookies: List<String>,
    val bodyBytes: ByteArray,
    val contentType: String,
) {
    fun text(charsetHint: String = ""): String = LiveCastHttp.decodeBytes(bodyBytes, contentType, charsetHint)
}

/**
 * 直播模块原生网络与二进制/压缩/哈希工具集：
 * - 免 CORS 支持自定义任意请求头（Referer / Origin / Cookie / User-Agent）的 HTTP/HTTPS 请求
 * - 内置 Zlib (raw/header) / Gzip 解压，满足哔哩哔哩 ver=2 压缩弹幕帧及二进制协议解析
 * - 内置多路复用 OkHttp WebSocket 管理器，支持文本帧与二进制 Base64 帧双向收发（满足斗鱼 STT 二进制帧、B站二进制包、虎牙/Twitch WS 弹幕等全平台协议）
 */
object LiveCastHttp {
    const val DEFAULT_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    const val DEFAULT_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 12_000,
        followRedirects: Boolean = true,
    ): String = request(
        url = url,
        method = "GET",
        headers = headers,
        timeoutMs = timeoutMs,
        followRedirects = followRedirects,
    ).text()

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        timeoutMs: Int = 12_000,
        followRedirects: Boolean = true,
    ): LiveHttpResponse {
        var currentUrl = url.trim()
        var currentMethod = method.uppercase()
        var currentBody = bodyBytes
        var redirects = 0

        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = currentMethod
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept-Encoding", "gzip, deflate")
                var hasUa = false
                for ((k, v) in headers) {
                    if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                    setRequestProperty(k, v)
                }
                if (!hasUa) {
                    setRequestProperty("User-Agent", DEFAULT_DESKTOP_UA)
                }
            }

            try {
                if (currentBody != null && currentMethod in listOf("POST", "PUT", "PATCH")) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(currentBody) }
                }

                val code = conn.responseCode
                if (followRedirects && code in listOf(301, 302, 303, 307, 308) && redirects < 6) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isNotEmpty()) {
                        val resolved = URL(URL(currentUrl), loc).toString()
                        conn.disconnect()
                        currentUrl = resolved
                        if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        redirects++
                        continue
                    }
                }

                val respHeaders = LinkedHashMap<String, String>()
                val setCookies = ArrayList<String>()
                for ((k, values) in conn.headerFields) {
                    if (k == null || values.isNullOrEmpty()) continue
                    if (k.equals("Set-Cookie", ignoreCase = true)) {
                        setCookies.addAll(values.filterNotNull())
                    }
                    respHeaders[k] = values.filterNotNull().joinToString("; ")
                }

                val encoding = conn.contentEncoding?.lowercase().orEmpty()
                val rawStream = try {
                    if (code in 200..399) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                } catch (_: Throwable) {
                    conn.errorStream
                }

                val rawBytes = rawStream?.use { stream ->
                    val decoded = when {
                        encoding.contains("gzip") -> GZIPInputStream(stream)
                        encoding.contains("deflate") -> InflaterInputStream(stream)
                        else -> stream
                    }
                    decoded.readBytes()
                } ?: ByteArray(0)

                val contentType = conn.contentType.orEmpty()
                return LiveHttpResponse(
                    statusCode = code,
                    finalUrl = currentUrl,
                    headers = respHeaders,
                    setCookies = setCookies,
                    bodyBytes = rawBytes,
                    contentType = contentType,
                )
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }

    fun decodeBytes(bytes: ByteArray, contentType: String = "", charsetHint: String = ""): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val explicit = charsetHint.ifBlank {
            Regex("charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE)
                .find(contentType)?.groupValues?.getOrNull(1).orEmpty()
        }
        if (explicit.isNotBlank()) {
            runCatching { Charset.forName(explicit) }.getOrNull()?.let { cs ->
                return String(bytes, cs)
            }
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        val replacementCount = utf8.count { it == '\uFFFD' }
        if (replacementCount > 2) {
            return runCatching { String(bytes, Charset.forName("GB18030")) }.getOrDefault(utf8)
        }
        return utf8
    }

    fun md5Hex(input: String): String = digestHex("MD5", input.toByteArray(Charsets.UTF_8))

    fun sha256Hex(input: String): String = digestHex("SHA-256", input.toByteArray(Charsets.UTF_8))

    fun hmacSha256Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return bytesToHex(mac.doFinal(data.toByteArray(Charsets.UTF_8)))
    }

    private fun digestHex(algorithm: String, bytes: ByteArray): String {
        val md = MessageDigest.getInstance(algorithm)
        return bytesToHex(md.digest(bytes))
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 16) sb.append('0')
            sb.append(v.toString(16))
        }
        return sb.toString()
    }

    /**
     * 解压 Zlib 字节流（兼容带 zlib header 与 raw deflate，例如 Bilibili WS 弹幕 ver=2）。
     */
    fun zlibInflate(compressed: ByteArray): ByteArray {
        if (compressed.isEmpty()) return ByteArray(0)
        return try {
            inflateInternal(compressed, nowrap = false)
        } catch (_: Throwable) {
            runCatching { inflateInternal(compressed, nowrap = true) }.getOrDefault(ByteArray(0))
        }
    }

    private fun inflateInternal(compressed: ByteArray, nowrap: Boolean): ByteArray {
        val inflater = Inflater(nowrap)
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 3)
            val buf = ByteArray(4096)
            var guard = 0
            while (!inflater.finished() && guard < 2048) {
                val count = inflater.inflate(buf)
                if (count > 0) {
                    out.write(buf, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
                guard++
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    fun gzipDecompress(compressed: ByteArray): ByteArray {
        if (compressed.isEmpty()) return ByteArray(0)
        return runCatching {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
        }.getOrDefault(ByteArray(0))
    }

    fun base64Encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    fun base64Decode(b64: String): ByteArray =
        runCatching { Base64.decode(b64.trim(), Base64.DEFAULT) }.getOrDefault(ByteArray(0))

    // ---------------------- 原生多路 WebSocket 桥接池 ----------------------

    interface WsCallback {
        fun onOpen(socketId: String)
        fun onText(socketId: String, text: String)
        fun onBinaryBase64(socketId: String, base64: String)
        fun onClosingOrClosed(socketId: String, code: Int, reason: String)
        fun onError(socketId: String, message: String)
    }

    private val wsSeq = AtomicLong(1L)
    private val activeSockets = ConcurrentHashMap<String, WebSocket>()

    fun openWebSocket(
        url: String,
        headers: Map<String, String> = emptyMap(),
        callback: WsCallback,
    ): String {
        val socketId = "ws_${wsSeq.getAndIncrement()}"
        val builder = Request.Builder().url(url.trim())
        var hasUa = false
        for ((k, v) in headers) {
            if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
            builder.header(k, v)
        }
        if (!hasUa) {
            builder.header("User-Agent", DEFAULT_DESKTOP_UA)
        }

        val ws = wsClient.newWebSocket(
            builder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    callback.onOpen(socketId)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    callback.onText(socketId, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    callback.onBinaryBase64(socketId, bytes.base64())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(code, reason) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    activeSockets.remove(socketId)
                    callback.onClosingOrClosed(socketId, code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    activeSockets.remove(socketId)
                    callback.onError(socketId, t.message ?: t.javaClass.simpleName)
                }
            },
        )
        activeSockets[socketId] = ws
        return socketId
    }

    fun sendWsText(socketId: String, text: String): Boolean =
        activeSockets[socketId]?.send(text) == true

    fun sendWsBinaryBase64(socketId: String, base64: String): Boolean {
        val bytes = base64Decode(base64)
        if (bytes.isEmpty()) return false
        return activeSockets[socketId]?.send(bytes.toByteString()) == true
    }

    fun closeWebSocket(socketId: String) {
        activeSockets.remove(socketId)?.let { ws ->
            runCatching { ws.close(1000, "closed") }
        }
    }

    fun closeAllWebSockets() {
        val ids = activeSockets.keys.toList()
        for (id in ids) {
            closeWebSocket(id)
        }
        val tcpIds = activeTcpSockets.keys.toList()
        for (id in tcpIds) {
            closeTcpSocket(id)
        }
    }

    // ---------------------- 原生异步二进制 TCP 弹幕套接字池 ----------------------

    interface TcpCallback {
        fun onOpen(socketId: String)
        fun onBinaryBase64(socketId: String, base64: String)
        fun onClosed(socketId: String)
        fun onError(socketId: String, message: String)
    }

    private val tcpSeq = AtomicLong(1L)
    private val activeTcpSockets = ConcurrentHashMap<String, java.net.Socket>()

    fun openTcpSocket(
        host: String,
        port: Int,
        callback: TcpCallback,
    ): String {
        val socketId = "tcp_${tcpSeq.getAndIncrement()}"
        Thread({
            val sock = java.net.Socket()
            try {
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.connect(java.net.InetSocketAddress(host.trim(), port), 10_000)
                activeTcpSockets[socketId] = sock
                callback.onOpen(socketId)
                val input = sock.getInputStream()
                val buf = ByteArray(8192)
                while (!sock.isClosed) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val slice = buf.copyOf(n)
                    callback.onBinaryBase64(socketId, base64Encode(slice))
                }
            } catch (t: Throwable) {
                if (activeTcpSockets.containsKey(socketId)) {
                    callback.onError(socketId, t.message ?: t.javaClass.simpleName)
                }
            } finally {
                activeTcpSockets.remove(socketId)
                runCatching { sock.close() }
                callback.onClosed(socketId)
            }
        }, "fp-livecast-tcp-$socketId").apply {
            isDaemon = true
            start()
        }
        return socketId
    }

    fun sendTcpBinaryBase64(socketId: String, base64: String): Boolean {
        val sock = activeTcpSockets[socketId] ?: return false
        val bytes = base64Decode(base64)
        if (bytes.isEmpty()) return false
        return runCatching {
            synchronized(sock) {
                val out = sock.getOutputStream()
                out.write(bytes)
                out.flush()
            }
            true
        }.getOrDefault(false)
    }

    fun closeTcpSocket(socketId: String) {
        activeTcpSockets.remove(socketId)?.let { sock ->
            runCatching { sock.close() }
        }
    }
}
