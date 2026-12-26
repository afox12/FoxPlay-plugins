package com.github.tvbox.osc.mobile.ext.emby.api

import android.os.Build
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/**
 * Emby / Jellyfin 独立 HTTP 客户端（基于系统原生 HttpURLConnection）：
 * - 隔离 `:core` 旧版 OkHttp 3.x 类冲突与 TLS 套件限制
 * - 统一生成兼容 Emby 4.x 与 Jellyfin 10.8~10.10+ 的 MediaBrowser 鉴权头
 */
internal object EmbyHttp {
    const val CLIENT_NAME = "Koreplay"
    const val CLIENT_VERSION = "1.0.0"
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 12_000
    private const val DEFAULT_READ_TIMEOUT_MS = 22_000
    private const val MAX_REDIRECTS = 5

    data class HttpResponse(
        val code: Int,
        val body: String,
        val headers: Map<String, List<String>>,
    ) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    fun deviceName(): String {
        val model = runCatching { Build.MODEL?.trim().orEmpty() }.getOrDefault("")
            .replace("\"", "")
            .replace("\n", " ")
        return model.ifBlank { "Android" }
    }

    /**
     * 构造同时兼容 Emby 4.x 与 Jellyfin 10.8/10.9/10.10+ 的认证请求头：
     * - `X-Emby-Authorization`: MediaBrowser 标准认证头
     * - `Authorization`: Jellyfin 10.9+ 推荐头（若用户自定义了反向代理 Basic Auth 则不覆盖）
     * - `X-Emby-Token`: API Key / AccessToken 快捷认证头
     */
    fun buildAuthHeaders(
        deviceId: String,
        accessToken: String = "",
        customHeaders: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val safeDeviceId = deviceId.ifBlank { "koreplay-android" }.replace("\"", "")
        val mediaBrowserValue = buildString {
            append("MediaBrowser ")
            append("Client=\"").append(CLIENT_NAME).append("\", ")
            append("Device=\"").append(deviceName()).append("\", ")
            append("DeviceId=\"").append(safeDeviceId).append("\", ")
            append("Version=\"").append(CLIENT_VERSION).append("\"")
            if (accessToken.isNotBlank()) {
                append(", Token=\"").append(accessToken.replace("\"", "")).append("\"")
            }
        }
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        headers["User-Agent"] = "$CLIENT_NAME/$CLIENT_VERSION (Android)"
        headers["X-Emby-Authorization"] = mediaBrowserValue
        if (accessToken.isNotBlank()) {
            headers["X-Emby-Token"] = accessToken
        }
        customHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                headers[k.trim()] = v.trim()
            }
        }
        if (headers.keys.none { it.equals("Authorization", ignoreCase = true) }) {
            headers["Authorization"] = mediaBrowserValue
        }
        return headers
    }

    fun buildAuthHeaders(server: EmbyServerAccount): Map<String, String> =
        buildAuthHeaders(
            deviceId = server.deviceId,
            accessToken = server.accessToken,
            customHeaders = server.customHeaders,
        )

    fun buildUrl(baseUrl: String, path: String, query: Map<String, String?> = emptyMap()): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val nonEmpty = query.entries.filter { !it.value.isNullOrBlank() }
        if (nonEmpty.isEmpty()) return cleanBase + cleanPath
        val qs = nonEmpty.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v!!, "UTF-8")}"
        }
        val sep = if (cleanPath.contains('?')) "&" else "?"
        return "$cleanBase$cleanPath$sep$qs"
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    ): HttpResponse = withContext(Dispatchers.IO) {
        executeBlocking(
            url = url,
            method = "GET",
            headers = headers,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
    }

    suspend fun postJson(
        url: String,
        json: String = "{}",
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    ): HttpResponse = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap(headers)
        if (merged.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            merged["Content-Type"] = "application/json; charset=UTF-8"
        }
        executeBlocking(
            url = url,
            method = "POST",
            headers = merged,
            bodyBytes = json.toByteArray(Charsets.UTF_8),
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
    }

    suspend fun delete(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse = withContext(Dispatchers.IO) {
        executeBlocking(url = url, method = "DELETE", headers = headers)
    }

    fun executeBlocking(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    ): HttpResponse {
        var currentUrl = url
        var currentMethod = method.uppercase()
        var currentBody = bodyBytes
        var redirects = 0

        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = currentMethod
                useCaches = false
                setRequestProperty("Accept-Encoding", "gzip")
                headers.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) {
                        setRequestProperty(k, v)
                    }
                }
            }
            try {
                if (currentBody != null && currentMethod != "GET" && currentMethod != "HEAD") {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(currentBody.size)
                    conn.outputStream.use { out -> out.write(currentBody) }
                }

                val code = conn.responseCode
                val rawHeaders = LinkedHashMap<String, List<String>>()
                conn.headerFields?.forEach { (k, v) ->
                    if (k != null && v != null) rawHeaders[k] = v
                }

                if (code in intArrayOf(301, 302, 303, 307, 308) && redirects < MAX_REDIRECTS) {
                    val location = rawHeaders.entries
                        .firstOrNull { it.key.equals("Location", ignoreCase = true) }
                        ?.value?.firstOrNull()
                    if (!location.isNullOrBlank()) {
                        currentUrl = URL(URL(currentUrl), location).toString()
                        if (code == 301 || code == 302 || code == 303) {
                            if (currentMethod != "GET" && currentMethod != "HEAD") {
                                currentMethod = "GET"
                                currentBody = null
                            }
                        }
                        redirects++
                        conn.disconnect()
                        continue
                    }
                }

                val encoding = conn.contentEncoding.orEmpty()
                val stream: InputStream? = runCatching {
                    if (code in 200..399) conn.inputStream else conn.errorStream
                }.getOrElse { conn.errorStream }

                val text = if (stream != null) {
                    val decoded = if (encoding.contains("gzip", ignoreCase = true)) {
                        GZIPInputStream(stream)
                    } else {
                        stream
                    }
                    decoded.use { readUtf8(it) }
                } else {
                    ""
                }

                if (code !in 200..399 && text.isBlank() && code != 204) {
                    throw IOException("HTTP $code 请求失败 ($currentUrl)")
                }
                return HttpResponse(code = code, body = text, headers = rawHeaders)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readUtf8(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}
