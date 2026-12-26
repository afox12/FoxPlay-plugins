package com.github.tvbox.osc.mobile.ext.music.provider

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * 独立轻量 HTTP 客户端（基于系统原生 HttpURLConnection / BoringSSL）：
 * - 彻底隔离 `:core` 旧版 OkGo (okhttp3 3.x) 类路径与旧 TLS 套件限制
 * - 支持跨协议 (HTTP <-> HTTPS) 自动重定向与 GZIP 解压
 */
internal object MusicHttp {
    const val DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_REDIRECTS = 5

    data class HttpResponse(
        val code: Int,
        val body: String,
        val headers: Map<String, List<String>>,
    ) {
        val setCookies: List<String>
            get() = headers.entries
                .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value }

        fun firstHeader(name: String): String =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
                ?.value?.firstOrNull().orEmpty()
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String = getResponse(url, headers).body

    suspend fun getResponse(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse = withContext(Dispatchers.IO) {
        executeBlocking(url = url, method = "GET", headers = headers)
    }

    suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse = withContext(Dispatchers.IO) {
        val encoded = form.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val mergedHeaders = LinkedHashMap<String, String>()
        mergedHeaders.putAll(headers)
        if (mergedHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            mergedHeaders["Content-Type"] = "application/x-www-form-urlencoded; charset=UTF-8"
        }
        executeBlocking(
            url = url,
            method = "POST",
            headers = mergedHeaders,
            bodyBytes = encoded.toByteArray(Charsets.UTF_8),
        )
    }

    suspend fun postJson(
        url: String,
        json: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse = withContext(Dispatchers.IO) {
        val mergedHeaders = LinkedHashMap<String, String>()
        mergedHeaders.putAll(headers)
        if (mergedHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            mergedHeaders["Content-Type"] = "application/json; charset=UTF-8"
        }
        executeBlocking(
            url = url,
            method = "POST",
            headers = mergedHeaders,
            bodyBytes = json.toByteArray(Charsets.UTF_8),
        )
    }

    fun executeBlocking(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        followRedirects: Boolean = true,
    ): HttpResponse {
        var currentUrl = url
        var currentMethod = method.uppercase()
        var currentBody = bodyBytes
        var redirects = 0

        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = currentMethod
                useCaches = false
                setRequestProperty("Accept-Encoding", "gzip")
                val hasUa = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
                if (!hasUa) {
                    setRequestProperty("User-Agent", DEFAULT_UA)
                }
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
                    if (k != null && v != null) {
                        rawHeaders[k] = v
                    }
                }

                if (followRedirects && code in intArrayOf(301, 302, 303, 307, 308) && redirects < MAX_REDIRECTS) {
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

                val contentEncoding = conn.contentEncoding.orEmpty()
                val stream: InputStream? = runCatching {
                    if (code in 200..399) conn.inputStream else conn.errorStream
                }.getOrElse { conn.errorStream }

                val text = if (stream != null) {
                    val decoded = if (contentEncoding.contains("gzip", ignoreCase = true)) {
                        GZIPInputStream(stream)
                    } else {
                        stream
                    }
                    decoded.use { readUtf8(it) }
                } else {
                    ""
                }

                if (code !in 200..399 && text.isBlank()) {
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

    fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun mergeSetCookies(existing: String, setCookieHeaders: List<String>): String {
        val map = parseCookieMap(existing).toMutableMap()
        for (raw in setCookieHeaders) {
            val pair = raw.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val key = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                if (
                    value.isNotEmpty() &&
                    !key.equals("Max-Age", true) &&
                    !key.equals("Path", true) &&
                    !key.equals("Expires", true) &&
                    !key.equals("Domain", true)
                ) {
                    map[key] = value
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun parseCookieMap(cookieHeader: String): Map<String, String> {
        if (cookieHeader.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        cookieHeader.split(';', '\n').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) result[k] = v
            }
        }
        return result
    }
}
