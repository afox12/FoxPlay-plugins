package com.github.tvbox.osc.mobile.ext.manga.network

import org.mozilla.universalchardet.UniversalDetector
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class MangaHttpResponse(
    val statusCode: Int,
    val finalUrl: String,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
    val charsetName: String,
    val bodyText: String,
)

/**
 * 漫画独立 HTTP 与高清图流传输引擎：
 * - 基于原生 HttpURLConnection，完全隔离 :core 旧版 OkHttp 3.x 冲突
 * - 内置域名级 Cookie 会话罐（跨搜索 -> 目录 -> 话次防盗链自动携带 Cookie）
 * - 支持图片防盗链 Referer / User-Agent / Basic Auth / X-API-Key 自定义头
 * - 对证书过期或自签名的自建 Komga/第三方漫画图床自动降级容错 TLS
 */
object MangaHttp {
    const val DEFAULT_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    const val DEFAULT_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val HEADER_CHARSET_REGEX = Regex("""charset\s*=\s*["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
    private val HTML_META_CHARSET_REGEX = Regex(
        """<meta[^>]+charset\s*=\s*["']?\s*([A-Za-z0-9._-]+)""",
        RegexOption.IGNORE_CASE,
    )

    private val cookieJar = ConcurrentHashMap<String, MutableMap<String, String>>()

    private val permissiveSslFactory: SSLSocketFactory? by lazy {
        runCatching {
            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                },
            )
            SSLContext.getInstance("TLS").apply {
                init(null, trustAll, SecureRandom())
            }.socketFactory
        }.getOrNull()
    }
    private val permissiveHostnameVerifier = HostnameVerifier { _, _ -> true }

    init {
        if (CookieHandler.getDefault() == null) {
            runCatching { CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL)) }
        }
    }

    fun getCookieForUrl(url: String): String {
        val host = runCatching { URL(url).host.lowercase(Locale.ROOT) }.getOrNull() ?: return ""
        return cookieJar[host]?.entries?.joinToString("; ") { "${it.key}=${it.value}" }.orEmpty()
    }

    private fun saveCookiesFromConnection(url: String, conn: HttpURLConnection) {
        val host = runCatching { URL(url).host.lowercase(Locale.ROOT) }.getOrNull() ?: return
        val fields = conn.headerFields ?: return
        for ((k, values) in fields) {
            if (k != null && k.equals("Set-Cookie", ignoreCase = true) && !values.isNullOrEmpty()) {
                val hostMap = cookieJar.getOrPut(host) { ConcurrentHashMap() }
                for (rawCookie in values) {
                    val pair = rawCookie.substringBefore(';').trim()
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        hostMap[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
                    }
                }
            }
        }
    }

    fun originOf(url: String): String = runCatching {
        val u = URL(url)
        val port = if (u.port > 0 && u.port != u.defaultPort) ":${u.port}" else ""
        "${u.protocol}://${u.host}$port/"
    }.getOrDefault("")

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        forceCharset: String? = null,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 9_500,
    ): String = request(
        url = url,
        method = "GET",
        headers = headers,
        body = null,
        forceCharset = forceCharset,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        decodeBodyText = true,
    ).bodyText

    fun getImageBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 7_000,
        readTimeoutMs: Int = 18_000,
    ): ByteArray {
        val merged = LinkedHashMap<String, String>()
        merged["Accept"] = "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
        for ((k, v) in headers) merged[k] = v
        if (merged.keys.none { it.equals("Referer", ignoreCase = true) }) {
            val origin = originOf(url)
            if (origin.isNotEmpty()) merged["Referer"] = origin
        }
        val resp = request(
            url = url,
            method = "GET",
            headers = merged,
            body = null,
            forceCharset = null,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            decodeBodyText = false,
            maxBytes = 28 * 1024 * 1024,
        )
        if (resp.statusCode >= 400 || resp.bodyBytes.isEmpty()) {
            throw IllegalStateException("图片加载失败 (HTTP ${resp.statusCode})")
        }
        return resp.bodyBytes
    }

    fun getBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 7_000,
        readTimeoutMs: Int = 35_000,
        maxBytes: Int = 64 * 1024 * 1024,
    ): ByteArray = request(
        url = url,
        method = "GET",
        headers = headers,
        body = null,
        forceCharset = null,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        decodeBodyText = false,
        maxBytes = maxBytes,
    ).bodyBytes

    fun post(
        url: String,
        body: ByteArray,
        contentType: String = "application/x-www-form-urlencoded",
        headers: Map<String, String> = emptyMap(),
        forceCharset: String? = null,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 9_500,
    ): String {
        val merged = LinkedHashMap<String, String>(headers)
        if (merged.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
            merged["Content-Type"] = contentType
        }
        return request(
            url = url,
            method = "POST",
            headers = merged,
            body = body,
            forceCharset = forceCharset,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            decodeBodyText = true,
        ).bodyText
    }

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        forceCharset: String? = null,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 9_500,
        decodeBodyText: Boolean = true,
        maxBytes: Int = 20 * 1024 * 1024,
        relaxSsl: Boolean = false,
    ): MangaHttpResponse {
        return try {
            executeRequestInternal(
                url = url,
                method = method,
                headers = headers,
                body = body,
                forceCharset = forceCharset,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                decodeBodyText = decodeBodyText,
                maxBytes = maxBytes,
                relaxSsl = relaxSsl,
            )
        } catch (sslErr: javax.net.ssl.SSLException) {
            if (!relaxSsl && permissiveSslFactory != null) {
                executeRequestInternal(
                    url = url,
                    method = method,
                    headers = headers,
                    body = body,
                    forceCharset = forceCharset,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    decodeBodyText = decodeBodyText,
                    maxBytes = maxBytes,
                    relaxSsl = true,
                )
            } else {
                throw sslErr
            }
        }
    }

    private fun executeRequestInternal(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: ByteArray?,
        forceCharset: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        decodeBodyText: Boolean,
        maxBytes: Int,
        relaxSsl: Boolean,
    ): MangaHttpResponse {
        var currentUrl = sanitizeUrl(url)
        var currentMethod = method.uppercase(Locale.ROOT)
        var currentBody = body
        var redirects = 0

        while (redirects < 6) {
            val parsedUrl = URL(currentUrl)
            val conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                if (relaxSsl && this is HttpsURLConnection && permissiveSslFactory != null) {
                    sslSocketFactory = permissiveSslFactory
                    hostnameVerifier = permissiveHostnameVerifier
                }
                instanceFollowRedirects = false
                requestMethod = currentMethod
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml,application/json,*/*;q=0.8")
                setRequestProperty("Accept-Encoding", "gzip, deflate")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                setRequestProperty("User-Agent", DEFAULT_MOBILE_UA)
            }
            try {
                val storedCookie = getCookieForUrl(currentUrl)
                var hasExplicitCookie = false
                for ((rawK, rawV) in headers) {
                    val cleanKey = rawK.replace("\r", "").replace("\n", "").trim()
                    val cleanVal = rawV.replace("\r", "").replace("\n", " ").trim()
                    if (cleanKey.isNotEmpty()) {
                        if (cleanKey.equals("Cookie", ignoreCase = true)) hasExplicitCookie = true
                        runCatching { conn.setRequestProperty(cleanKey, cleanVal) }
                    }
                }
                if (!hasExplicitCookie && storedCookie.isNotEmpty()) {
                    runCatching { conn.setRequestProperty("Cookie", storedCookie) }
                }

                if (currentBody != null && (currentMethod == "POST" || currentMethod == "PUT")) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(currentBody) }
                }

                val code = conn.responseCode
                saveCookiesFromConnection(currentUrl, conn)

                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")?.trim()
                    if (!loc.isNullOrEmpty()) {
                        currentUrl = sanitizeUrl(resolveUrl(currentUrl, loc))
                        if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        redirects++
                        continue
                    }
                }

                val responseHeaders = LinkedHashMap<String, String>()
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null && !values.isNullOrEmpty()) {
                        responseHeaders[k] = values.joinToString("; ")
                    }
                }

                val rawStream = runCatching {
                    if (code in 200..399) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                }.getOrNull()

                val bytes = if (rawStream != null) {
                    val encoding = conn.contentEncoding?.lowercase(Locale.ROOT).orEmpty()
                    wrapCompressedStream(rawStream, encoding).use {
                        readAllBytesLimited(it, maxBytes = maxBytes)
                    }
                } else {
                    ByteArray(0)
                }

                if (code >= 400 && bytes.isEmpty()) {
                    throw IllegalStateException("HTTP $code")
                }

                if (!decodeBodyText) {
                    return MangaHttpResponse(
                        statusCode = code,
                        finalUrl = currentUrl,
                        headers = responseHeaders,
                        bodyBytes = bytes,
                        charsetName = "BINARY",
                        bodyText = "",
                    )
                }

                val contentTypeHeader = responseHeaders.entries
                    .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value.orEmpty()
                val detectedCharset = detectCharset(bytes, forceCharset, contentTypeHeader)
                val text = decodeBytes(bytes, detectedCharset)

                return MangaHttpResponse(
                    statusCode = code,
                    finalUrl = currentUrl,
                    headers = responseHeaders,
                    bodyBytes = bytes,
                    charsetName = detectedCharset.name(),
                    bodyText = text,
                )
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("重定向过多")
    }

    private fun sanitizeUrl(raw: String): String {
        val trimmed = raw.trim().replace("\r", "").replace("\n", "").replace("&amp;", "&")
        val sb = StringBuilder(trimmed.length + 16)
        for (ch in trimmed) {
            when {
                ch == ' ' -> sb.append("%20")
                ch.code > 127 -> sb.append(URLEncoder.encode(ch.toString(), "UTF-8"))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun wrapCompressedStream(stream: InputStream, contentEncoding: String): InputStream = when {
        contentEncoding.contains("gzip") -> runCatching { GZIPInputStream(stream) }.getOrDefault(stream)
        contentEncoding.contains("deflate") -> InflaterInputStream(stream, Inflater(true))
        else -> stream
    }

    private fun readAllBytesLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(8192)
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalStateException("响应体积超限 (${maxBytes / 1024 / 1024} MB)")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun detectCharset(
        bytes: ByteArray,
        forceCharset: String? = null,
        contentTypeHeader: String? = null,
    ): Charset {
        if (bytes.isEmpty()) return Charsets.UTF_8

        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return Charsets.UTF_8
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return Charsets.UTF_16LE
            if (b0 == 0xFE && b1 == 0xFF) return Charsets.UTF_16BE
        }

        resolveCharsetByName(forceCharset)?.let { return it }

        if (!contentTypeHeader.isNullOrBlank()) {
            HEADER_CHARSET_REGEX.find(contentTypeHeader)?.groupValues?.getOrNull(1)?.let { name ->
                resolveCharsetByName(name)?.let { return it }
            }
        }

        val headLen = minOf(bytes.size, 3072)
        val asciiHead = String(bytes, 0, headLen, Charsets.ISO_8859_1)
        HTML_META_CHARSET_REGEX.find(asciiHead)?.groupValues?.getOrNull(1)?.let { metaName ->
            resolveCharsetByName(metaName)?.let { return it }
        }

        if (isStrictlyValidUtf8(bytes, maxCheckBytes = minOf(bytes.size, 65536))) {
            return Charsets.UTF_8
        }

        runCatching {
            val detector = UniversalDetector(null)
            val sampleLen = minOf(bytes.size, 65536)
            detector.handleData(bytes, 0, sampleLen)
            detector.dataEnd()
            val detected = detector.detectedCharset
            detector.reset()
            resolveCharsetByName(detected)
        }.getOrNull()?.let { return it }

        return resolveCharsetByName("GB18030") ?: Charsets.UTF_8
    }

    fun decodeBytes(bytes: ByteArray, charset: Charset = detectCharset(bytes)): String {
        if (bytes.isEmpty()) return ""
        var offset = 0
        if (charset == Charsets.UTF_8 && bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            offset = 3
        }
        return String(bytes, offset, bytes.size - offset, charset)
    }

    fun resolveCharsetByName(rawName: String?): Charset? {
        val cleaned = rawName?.trim()?.lowercase(Locale.ROOT)?.removeSurrounding("\"")?.removeSurrounding("'")
            ?.takeIf { it.isNotEmpty() } ?: return null
        val mapped = when (cleaned) {
            "gb2312", "gbk", "gb18030", "x-euc-cn" -> "GB18030"
            "utf8", "utf-8" -> "UTF-8"
            "big5", "big5-hkscs" -> "Big5"
            "unicode", "utf-16le" -> "UTF-16LE"
            "utf-16be" -> "UTF-16BE"
            else -> cleaned
        }
        return runCatching { Charset.forName(mapped) }.getOrNull()
    }

    private fun isStrictlyValidUtf8(bytes: ByteArray, maxCheckBytes: Int): Boolean {
        var limit = minOf(bytes.size, maxCheckBytes)
        if (limit < bytes.size) {
            while (limit > 0 && (bytes[limit].toInt() and 0xC0) == 0x80) {
                limit--
            }
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, 0, limit))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resolveUrl(baseUrl: String, relativeOrAbs: String): String {
        val rawTarget = relativeOrAbs.trim().replace("&amp;", "&")
        if (rawTarget.isEmpty()) return baseUrl

        var target = rawTarget
        var optionSuffix = ""
        val optCommaIdx = findLegadoOptionComma(rawTarget)
        if (optCommaIdx > 0) {
            target = rawTarget.substring(0, optCommaIdx).trim()
            optionSuffix = rawTarget.substring(optCommaIdx)
        }

        val resolvedCore = when {
            target.isEmpty() -> baseUrl
            target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true) -> target
            target.startsWith("//") -> {
                val scheme = if (baseUrl.startsWith("http://", ignoreCase = true)) "http:" else "https:"
                "$scheme$target"
            }
            baseUrl.isBlank() -> target
            else -> runCatching {
                URI(sanitizeUrl(baseUrl)).resolve(sanitizeUrl(target)).toString()
            }.getOrElse {
                val cleanBase = baseUrl.trimEnd('/')
                if (target.startsWith("/")) {
                    runCatching {
                        val u = URL(baseUrl)
                        val portPart = if (u.port > 0 && u.port != u.defaultPort) ":${u.port}" else ""
                        "${u.protocol}://${u.host}$portPart$target"
                    }.getOrDefault("$cleanBase$target")
                } else {
                    "$cleanBase/$target"
                }
            }
        }
        return resolvedCore + optionSuffix
    }

    private fun findLegadoOptionComma(raw: String): Int {
        if (!raw.endsWith("}")) return -1
        var depth = 0
        var quoteChar = '\u0000'
        for (i in raw.length - 1 downTo 1) {
            val c = raw[i]
            if ((c == '"' || c == '\'') && raw[i - 1] != '\\') {
                if (quoteChar == '\u0000') quoteChar = c
                else if (quoteChar == c) quoteChar = '\u0000'
            } else if (quoteChar == '\u0000') {
                if (c == '}') depth++
                else if (c == '{') {
                    depth--
                    if (depth == 0) {
                        var commaIdx = i - 1
                        while (commaIdx >= 0 && raw[commaIdx].isWhitespace()) commaIdx--
                        return if (commaIdx > 0 && raw[commaIdx] == ',') commaIdx else -1
                    }
                }
            }
        }
        return -1
    }

    fun urlEncode(value: String, charsetName: String = "UTF-8"): String =
        runCatching { URLEncoder.encode(value, charsetName) }.getOrDefault(URLEncoder.encode(value, "UTF-8"))

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
