package com.github.tvbox.osc.mobile.ext.douyin.network

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 独立短视频网络与无水印媒体下载客户端：
 * - 基于原生 HttpURLConnection，彻底隔离 :core 旧版 OkHttp 3.x 符号依赖
 * - 支持跨协议 301/302/307/308 重定向追踪（用于短链口令还原）、Cookie 会话记忆、GZIP/Deflate 自动解压
 * - 支持无水印 MP4 / 图集照片流式保存至系统相册 Movies/FoxPlay 目录
 */
object DouyinHttp {
    const val DEFAULT_UA_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A.240205.004) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    const val DEFAULT_UA_DESKTOP =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val hostCookieJar = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private val permissiveSslFactory by lazy {
        val trustAll = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }.socketFactory
    }

    data class HttpResponse(
        val statusCode: Int,
        val finalUrl: String,
        val headers: Map<String, String>,
        val setCookies: List<String>,
        val bodyBytes: ByteArray,
    ) {
        fun text(charsetHint: String = ""): String {
            if (bodyBytes.isEmpty()) return ""
            val cs = runCatching {
                when {
                    charsetHint.isNotBlank() -> Charset.forName(charsetHint.trim())
                    else -> {
                        val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value.orEmpty()
                        val m = Regex("charset=([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(ct)
                        if (m != null) Charset.forName(m.groupValues[1]) else Charsets.UTF_8
                    }
                }
            }.getOrDefault(Charsets.UTF_8)
            return String(bodyBytes, cs)
        }
    }

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 15_000,
    ): String {
        val resp = request(
            url = url,
            method = "GET",
            headers = headers,
            timeoutMs = timeoutMs,
            followRedirects = true,
        )
        if (resp.statusCode >= 400) {
            error("HTTP ${resp.statusCode}: ${url.take(96)}")
        }
        return resp.text()
    }

    fun resolveRedirectUrl(
        shortUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 10_000,
    ): String {
        val resp = request(
            url = shortUrl,
            method = "GET",
            headers = headers,
            timeoutMs = timeoutMs,
            followRedirects = true,
            maxBytes = 32 * 1024,
        )
        return resp.finalUrl.ifBlank { shortUrl }
    }

    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        timeoutMs: Int = 15_000,
        followRedirects: Boolean = true,
        useJarCookies: Boolean = true,
        maxBytes: Int = 16 * 1024 * 1024,
    ): HttpResponse {
        return try {
            executeRequest(
                url = url,
                method = method,
                headers = headers,
                bodyBytes = bodyBytes,
                timeoutMs = timeoutMs,
                followRedirects = followRedirects,
                useJarCookies = useJarCookies,
                permissiveTls = false,
                maxBytes = maxBytes,
            )
        } catch (_: SSLHandshakeException) {
            executeRequest(
                url = url,
                method = method,
                headers = headers,
                bodyBytes = bodyBytes,
                timeoutMs = timeoutMs,
                followRedirects = followRedirects,
                useJarCookies = useJarCookies,
                permissiveTls = true,
                maxBytes = maxBytes,
            )
        }
    }

    private fun executeRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        timeoutMs: Int,
        followRedirects: Boolean,
        useJarCookies: Boolean,
        permissiveTls: Boolean,
        maxBytes: Int,
    ): HttpResponse {
        var currentUrl = url.trim()
        var currentMethod = method.uppercase()
        var currentBody = bodyBytes
        var redirects = 0
        val collectedSetCookies = ArrayList<String>()

        while (true) {
            val parsedUrl = URL(currentUrl)
            val conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = currentMethod
                useCaches = false
                if (permissiveTls && this is HttpsURLConnection) {
                    sslSocketFactory = permissiveSslFactory
                    hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                }
            }

            try {
                var hasUa = false
                var hasAcceptEncoding = false
                var explicitCookie = ""
                for ((rawK, rawV) in headers) {
                    val k = sanitizeHeaderToken(rawK, isName = true)
                    val v = sanitizeHeaderToken(rawV, isName = false)
                    if (k.isEmpty() || v.isEmpty()) continue
                    if (k.equals("User-Agent", true)) hasUa = true
                    if (k.equals("Accept-Encoding", true)) hasAcceptEncoding = true
                    if (k.equals("Cookie", true)) {
                        explicitCookie = if (explicitCookie.isEmpty()) v else "$explicitCookie; $v"
                    } else {
                        conn.setRequestProperty(k, v)
                    }
                }
                if (!hasUa) {
                    conn.setRequestProperty("User-Agent", DEFAULT_UA_DESKTOP)
                }
                if (!hasAcceptEncoding) {
                    conn.setRequestProperty("Accept-Encoding", "gzip, deflate")
                }

                val mergedCookie = mergeCookiesForHost(parsedUrl.host, explicitCookie, useJarCookies)
                if (mergedCookie.isNotEmpty()) {
                    conn.setRequestProperty("Cookie", mergedCookie)
                }

                if (currentBody != null && (currentMethod == "POST" || currentMethod == "PUT" || currentMethod == "PATCH")) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(currentBody) }
                }

                val code = conn.responseCode
                val respHeaders = LinkedHashMap<String, String>()
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null && values != null) {
                        if (k.equals("Set-Cookie", true)) {
                            values.forEach { sc ->
                                if (!sc.isNullOrBlank()) {
                                    collectedSetCookies += sc
                                    storeSetCookie(parsedUrl.host, sc)
                                }
                            }
                        } else {
                            respHeaders[k] = values.joinToString("; ")
                        }
                    }
                }

                if (followRedirects && code in intArrayOf(301, 302, 303, 307, 308) && redirects < 8) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isNotEmpty()) {
                        conn.disconnect()
                        currentUrl = URL(parsedUrl, location).toString()
                        if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        redirects++
                        continue
                    }
                }

                val rawStream = runCatching {
                    if (code >= 400) conn.errorStream ?: conn.inputStream else conn.inputStream
                }.getOrNull()

                val rawBytes = if (rawStream != null) {
                    rawStream.use { ins ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                val allowed = (maxBytes - total).coerceAtMost(n)
                                if (allowed > 0) out.write(buf, 0, allowed)
                                total += n
                                if (total >= maxBytes) break
                            }
                        }
                        out.toByteArray()
                    }
                } else {
                    ByteArray(0)
                }

                val contentEncoding = respHeaders.entries
                    .firstOrNull { it.key.equals("Content-Encoding", true) }
                    ?.value?.lowercase().orEmpty()

                val decoded = when {
                    rawBytes.isEmpty() -> rawBytes
                    contentEncoding.contains("gzip") || isGzipMagic(rawBytes) ->
                        runCatching { gzipDecompress(rawBytes) }.getOrDefault(rawBytes)
                    contentEncoding.contains("deflate") ->
                        runCatching { zlibInflate(rawBytes) }.getOrDefault(rawBytes)
                    else -> rawBytes
                }

                return HttpResponse(
                    statusCode = code,
                    finalUrl = currentUrl,
                    headers = respHeaders,
                    setCookies = collectedSetCookies,
                    bodyBytes = decoded,
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * 流式下载无水印短视频到系统相册 Movies/FoxPlay 目录，返回保存后的可读路径提示。
     */
    fun downloadVideoToGallery(
        context: Context,
        videoUrl: String,
        headers: Map<String, String>,
        fileNameHint: String,
        onProgress: ((Float) -> Unit)? = null,
    ): String {
        val cleanName = fileNameHint
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .take(48)
            .trim('_')
            .ifBlank { "foxplay_video_${System.currentTimeMillis()}" }
        val finalFileName = if (cleanName.endsWith(".mp4", true)) cleanName else "$cleanName.mp4"

        var currentUrl = videoUrl.trim()
        var redirects = 0
        while (true) {
            val parsed = URL(currentUrl)
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
            }
            try {
                var hasUa = false
                headers.forEach { (k, v) ->
                    val sk = sanitizeHeaderToken(k, true)
                    val sv = sanitizeHeaderToken(v, false)
                    if (sk.isNotEmpty() && sv.isNotEmpty()) {
                        if (sk.equals("User-Agent", true)) hasUa = true
                        conn.setRequestProperty(sk, sv)
                    }
                }
                if (!hasUa) conn.setRequestProperty("User-Agent", DEFAULT_UA_MOBILE)

                val code = conn.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308) && redirects < 8) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isNotEmpty()) {
                        currentUrl = URL(parsed, loc).toString()
                        redirects++
                        continue
                    }
                }
                if (code >= 400) error("下载失败 HTTP $code")
                val totalLen = conn.contentLengthLong

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, finalFileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FoxPlay")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("无法创建相册视频文件")
                    try {
                        conn.inputStream.use { ins ->
                            resolver.openOutputStream(uri)?.use { outs ->
                                val buf = ByteArray(16 * 1024)
                                var written = 0L
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n < 0) break
                                    if (n > 0) {
                                        outs.write(buf, 0, n)
                                        written += n
                                        if (totalLen > 0) {
                                            onProgress?.invoke((written.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f))
                                        }
                                    }
                                }
                            } ?: error("无法写入相册输出流")
                        }
                        values.clear()
                        values.put(MediaStore.Video.Media.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                        return "Movies/FoxPlay/$finalFileName"
                    } catch (e: Throwable) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "FoxPlay")
                    dir.mkdirs()
                    val target = File(dir, finalFileName)
                    conn.inputStream.use { ins ->
                        FileOutputStream(target).use { outs ->
                            val buf = ByteArray(16 * 1024)
                            var written = 0L
                            while (true) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    outs.write(buf, 0, n)
                                    written += n
                                    if (totalLen > 0) {
                                        onProgress?.invoke((written.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f))
                                    }
                                }
                            }
                        }
                    }
                    return target.absolutePath
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun sanitizeHeaderToken(raw: String, isName: Boolean): String {
        val cleaned = raw.replace("\r", "").replace("\n", "").trim()
        if (isName) {
            return cleaned.filter { it.code in 33..126 && it != ':' }
        }
        return cleaned
    }

    private fun storeSetCookie(host: String, setCookieHeader: String) {
        val firstPair = setCookieHeader.substringBefore(';').trim()
        val eq = firstPair.indexOf('=')
        if (eq <= 0) return
        val name = firstPair.substring(0, eq).trim()
        val value = firstPair.substring(eq + 1).trim()
        if (name.isEmpty()) return
        val domainAttr = Regex("(?:^|;)\\s*domain=([^;]+)", RegexOption.IGNORE_CASE)
            .find(setCookieHeader)?.groupValues?.get(1)?.trim()?.trimStart('.')?.lowercase()
        val bucketKey = domainAttr?.takeIf { it.isNotEmpty() } ?: host.lowercase()
        val bucket = hostCookieJar.getOrPut(bucketKey) { ConcurrentHashMap() }
        bucket[name] = value
    }

    private fun mergeCookiesForHost(host: String, explicitCookie: String, useJar: Boolean): String {
        val merged = LinkedHashMap<String, String>()
        if (useJar) {
            val lowerHost = host.lowercase()
            for ((domain, map) in hostCookieJar) {
                if (lowerHost == domain || lowerHost.endsWith(".$domain")) {
                    map.forEach { (k, v) -> merged[k] = v }
                }
            }
        }
        if (explicitCookie.isNotBlank()) {
            explicitCookie.split(';').forEach { seg ->
                val pair = seg.trim()
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    merged[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun getJarCookieString(host: String): String = mergeCookiesForHost(host, "", useJar = true)

    private fun isGzipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x1F && (bytes[1].toInt() and 0xFF) == 0x8B

    fun gzipDecompress(bytes: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

    fun zlibInflate(bytes: ByteArray): ByteArray {
        return runCatching {
            InflaterInputStream(ByteArrayInputStream(bytes), Inflater(false)).use { it.readBytes() }
        }.getOrElse {
            InflaterInputStream(ByteArrayInputStream(bytes), Inflater(true)).use { it.readBytes() }
        }
    }

    fun base64Encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    fun base64Decode(b64: String): ByteArray = Base64.decode(b64.trim(), Base64.DEFAULT)

    fun md5Hex(text: String): String = digestHex("MD5", text.toByteArray(Charsets.UTF_8))

    fun sha256Hex(text: String): String = digestHex("SHA-256", text.toByteArray(Charsets.UTF_8))

    fun hmacSha256Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun digestHex(algo: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }
}
