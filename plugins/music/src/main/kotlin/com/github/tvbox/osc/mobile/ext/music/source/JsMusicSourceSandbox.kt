package com.github.tvbox.osc.mobile.ext.music.source

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.CustomAudioSource
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 独立无界面 ES2022 JS 音源执行沙箱：
 * - 不直接链接可选 quickjs 二进制包，未装 quickjs 插件时也能 100% 独立运行
 * - 通过原生 MusicHttp (HttpURLConnection) 桥接免除浏览器 CORS 限制，支持任意请求头
 * - 完整兼容 MusicFree (`module.exports = { search, getMediaSource, getLyric }`)
 *   与 LX Music 自定义音源协议 (`globalThis.lx.on('request', ...)`，含 `wy`/`kg`/`tx` 多音质 `_types` 元数据)
 */
object JsMusicSourceSandbox {
    private const val TAG = "KoreplayMusic"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val httpPool = Executors.newCachedThreadPool { r ->
        Thread(r, "kp-music-js-http").apply { isDaemon = true }
    }
    private val callSeq = AtomicLong(1L)
    private val pendingCalls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val loadedSources = ConcurrentHashMap<String, String>()
    private val initMutex = Mutex()
    @Volatile private var webView: WebView? = null
    @Volatile private var bridgeReady: CompletableDeferred<Boolean>? = null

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
                addJavascriptInterface(NativeBridge(), "__kpNative")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!ready.isCompleted) ready.complete(true)
                    }
                }
                loadDataWithBaseURL(
                    "https://koreplay.local/",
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

    private suspend fun ensureSourceLoaded(context: Context, source: CustomAudioSource) {
        val wv = ensureSandbox(context)
        val digest = MusicHttp.md5Hex(source.content)
        if (loadedSources[source.id] == digest) return
        val resultJson = invokeJs(
            wv,
            "__kpLoadPlugin",
            JSONObject()
                .put("sourceId", source.id)
                .put("code", source.content),
            timeoutMs = 12_000L,
        )
        val res = JSONObject(resultJson)
        if (!res.optBoolean("ok", false)) {
            val errMsg = res.optString("error", "JS 音源脚本初始化失败")
            Log.w(TAG, "Failed to load JS source ${source.name}: $errMsg")
            error(errMsg)
        }
        loadedSources[source.id] = digest
        Log.i(TAG, "Loaded JS audio source: ${source.name} (${source.id})")
    }

    fun invalidateSource(sourceId: String) {
        loadedSources.remove(sourceId)
    }

    suspend fun search(
        context: Context,
        source: CustomAudioSource,
        keyword: String,
        page: Int,
    ): List<MusicTrack> {
        if (!source.isSearchCapable) return emptyList()
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val raw = invokeJs(
            wv,
            "__kpCallSearch",
            JSONObject()
                .put("sourceId", source.id)
                .put("query", keyword)
                .put("page", page),
            timeoutMs = 15_000L,
        )
        val root = JSONObject(raw)
        if (!root.optBoolean("ok", false)) return emptyList()
        val arr = root.optJSONArray("data") ?: return emptyList()
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = item.optString("title").ifBlank { item.optString("name") }
            if (title.isBlank()) continue
            val songId = item.optString("id").ifBlank { item.optString("songmid") }.ifBlank { "${source.id}_$i" }
            val extra = LinkedHashMap<String, String>()
            extra["rawItemJson"] = item.toString()
            list += MusicTrack(
                songId = songId,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                artist = item.optString("artist").ifBlank { item.optString("singer") }.ifBlank { "未知歌手" },
                album = item.optString("album"),
                coverUrl = item.optString("artwork").ifBlank { item.optString("pic") },
                durationMs = item.optLong("duration", 0L).let { if (it in 1..3000) it * 1000L else it },
                directUrl = item.optString("url"),
                extra = extra,
            )
        }
        return list
    }

    suspend fun resolveStream(
        context: Context,
        source: CustomAudioSource,
        track: MusicTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? {
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val lxSource = JsonMusicSourceEngine.toShortPlatformCode(track.sourceId)
        val musicItem = buildMusicItemJson(track, lxSource)

        // 若请求无损/Hi-Res 档位未返回地址，自动降级尝试 320k 高品档位
        val qualitiesToTry = buildList {
            add(quality)
            if (quality == AudioQuality.HIRES || quality == AudioQuality.LOSSLESS) {
                add(AudioQuality.HIGH)
            }
        }

        for (q in qualitiesToTry) {
            val raw = invokeJs(
                wv,
                "__kpCallResolveUrl",
                JSONObject()
                    .put("sourceId", source.id)
                    .put("lxSource", lxSource)
                    .put("quality", q.code)
                    .put("musicItem", musicItem),
                timeoutMs = 18_000L,
            )
            val res = JSONObject(raw)
            if (res.optBoolean("ok", false)) {
                val url = res.optString("url").trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val headers = LinkedHashMap<String, String>()
                    res.optJSONObject("headers")?.let { h ->
                        h.keys().forEach { k ->
                            val v = h.optString(k)
                            if (v.isNotBlank()) headers[k] = v
                        }
                    }
                    Log.i(TAG, "JS source [${source.name}] resolved $lxSource/${track.songId} (${q.code})")
                    return ResolvedAudioStream(
                        url = url,
                        headers = headers,
                        quality = q,
                        resolvedBySourceId = source.id,
                        resolvedBySourceName = source.name,
                    )
                }
            } else {
                val err = res.optString("error")
                if (err.isNotBlank()) {
                    Log.w(TAG, "JS source [${source.name}] failed for $lxSource/${track.songId} (${q.code}): $err")
                }
            }
        }
        return null
    }

    internal fun buildMusicItemJson(track: MusicTrack, lxSource: String): JSONObject {
        track.extra["rawItemJson"]?.let { raw ->
            runCatching { return JSONObject(raw) }
        }
        val baseHash = track.extra["hash"]?.takeIf { it.isNotBlank() } ?: track.songId
        val hash320 = track.extra["hash320"].orEmpty()
        val hashFlac = track.extra["hashFlac"].orEmpty()
        val albumId = track.extra["albumId"] ?: track.extra["albumMid"] ?: ""
        val albumAudioId = track.extra["albumAudioId"] ?: track.extra["mediaMid"] ?: ""
        val mediaMid = track.extra["mediaMid"] ?: albumAudioId.ifBlank { track.songId }

        val typesObj = JSONObject()
        typesObj.put("128k", JSONObject().put("hash", baseHash))
        if (hash320.isNotBlank()) {
            typesObj.put("320k", JSONObject().put("hash", hash320))
        }
        if (hashFlac.isNotBlank()) {
            typesObj.put("flac", JSONObject().put("hash", hashFlac))
            typesObj.put("flac24bit", JSONObject().put("hash", hashFlac))
        }

        val metaObj = JSONObject()
            .put("songId", track.songId)
            .put("hash", baseHash)
            .put("albumId", albumId)
            .put("albumAudioId", albumAudioId)
            .put("strMediaMid", mediaMid)

        return JSONObject()
            .put("id", track.songId)
            .put("songmid", track.songId)
            .put("hash", baseHash)
            .put("copyrightId", track.songId)
            .put("albumId", albumId)
            .put("albumAudioId", albumAudioId)
            .put("strMediaMid", mediaMid)
            .put("title", track.title)
            .put("name", track.title)
            .put("artist", track.artist)
            .put("singer", track.artist)
            .put("album", track.album)
            .put("albumName", track.album)
            .put("img", track.coverUrl)
            .put("interval", if (track.durationMs > 0) track.durationMs / 1000L else 0L)
            .put("duration", if (track.durationMs > 0) track.durationMs / 1000L else 0L)
            .put("platform", track.sourceId)
            .put("source", lxSource)
            .put("_types", typesObj)
            .put("meta", metaObj)
    }

    suspend fun fetchLyric(
        context: Context,
        source: CustomAudioSource,
        track: MusicTrack,
    ): LyricResult {
        if (source.isLxStreamScript) return LyricResult()
        ensureSourceLoaded(context, source)
        val wv = ensureSandbox(context)
        val lxSource = JsonMusicSourceEngine.toShortPlatformCode(track.sourceId)
        val musicItem = buildMusicItemJson(track, lxSource)
        val raw = invokeJs(
            wv,
            "__kpCallLyric",
            JSONObject().put("sourceId", source.id).put("musicItem", musicItem),
            timeoutMs = 10_000L,
        )
        val res = JSONObject(raw)
        if (!res.optBoolean("ok", false)) return LyricResult()
        return LyricResult(
            rawLrc = res.optString("rawLrc"),
            translatedLrc = res.optString("translation"),
        )
    }

    private suspend fun invokeJs(
        wv: WebView,
        fnName: String,
        arg: JSONObject,
        timeoutMs: Long,
    ): String {
        val callId = "c_${callSeq.getAndIncrement()}"
        val deferred = CompletableDeferred<String>()
        pendingCalls[callId] = deferred
        val encodedArg = Base64.encodeToString(arg.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        withContext(Dispatchers.Main) {
            wv.evaluateJavascript("window.$fnName('$callId', '$encodedArg');", null)
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: JSONObject().put("ok", false).put("error", "JS 脚本执行超时").toString()
        } finally {
            pendingCalls.remove(callId)
        }
    }

    private class NativeBridge {
        @JavascriptInterface
        fun onCallComplete(callId: String, resultJson: String) {
            pendingCalls.remove(callId)?.complete(resultJson)
        }

        @JavascriptInterface
        fun md5(text: String): String = MusicHttp.md5Hex(text)

        @JavascriptInterface
        fun base64Encode(text: String): String =
            Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        @JavascriptInterface
        fun base64Decode(b64: String): String = runCatching {
            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("")

        @JavascriptInterface
        fun httpRequestAsync(reqId: String, requestJson: String) {
            httpPool.execute {
                val reply = try {
                    val spec = JSONObject(requestJson)
                    val url = spec.getString("url")
                    val method = spec.optString("method", "GET").uppercase()
                    val headersObj = spec.optJSONObject("headers")
                    val bodyStr = if (spec.isNull("body")) null else spec.optString("body")

                    val headers = LinkedHashMap<String, String>()
                    headersObj?.keys()?.forEach { k ->
                        val v = headersObj.optString(k)
                        if (v.isNotBlank()) headers[k] = v
                    }
                    if (bodyStr != null && headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                        headers["Content-Type"] = "application/json; charset=utf-8"
                    }

                    val resp = MusicHttp.executeBlocking(
                        url = url,
                        method = method,
                        headers = headers,
                        bodyBytes = bodyStr?.toByteArray(Charsets.UTF_8),
                        followRedirects = true,
                    )
                    val respHeaders = JSONObject()
                    resp.headers.forEach { (name, values) ->
                        if (values.isNotEmpty()) {
                            respHeaders.put(name.lowercase(), values.joinToString(", "))
                        }
                    }
                    JSONObject()
                        .put("ok", true)
                        .put("statusCode", resp.code)
                        .put("headers", respHeaders)
                        .put("body", resp.body)
                } catch (e: Throwable) {
                    Log.w(TAG, "JS NativeBridge HTTP failed: ${e.message}")
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: e.javaClass.simpleName)
                }
                val b64 = Base64.encodeToString(reply.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                mainHandler.post {
                    webView?.evaluateJavascript("window.__kpOnHttpDone('$reqId', '$b64');", null)
                }
            }
        }
    }

    private val BOOTSTRAP_JS = """
        (function() {
          const plugins = {};
          const httpCallbacks = {};
          let httpSeq = 1;

          function b64ToUtf8(b64) {
            return __kpNative.base64Decode(b64);
          }

          window.__kpOnHttpDone = function(reqId, b64) {
            const cb = httpCallbacks[reqId];
            delete httpCallbacks[reqId];
            if (!cb) return;
            try {
              const res = JSON.parse(b64ToUtf8(b64));
              cb(res);
            } catch (e) {
              cb({ ok: false, error: String(e) });
            }
          };

          function nativeHttp(url, options) {
            options = options || {};
            return new Promise((resolve, reject) => {
              const reqId = 'h_' + (httpSeq++);
              let bodyStr = null;
              if (options.body !== undefined && options.body !== null) {
                bodyStr = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
              } else if (options.form) {
                const params = new URLSearchParams();
                Object.keys(options.form).forEach(k => params.append(k, options.form[k]));
                bodyStr = params.toString();
                options.headers = Object.assign({ 'Content-Type': 'application/x-www-form-urlencoded' }, options.headers || {});
              } else if (options.data !== undefined && options.data !== null) {
                bodyStr = typeof options.data === 'string' ? options.data : JSON.stringify(options.data);
              }
              httpCallbacks[reqId] = function(res) {
                if (!res.ok) return reject(new Error(res.error || 'HTTP failed'));
                let parsedBody = res.body;
                try { parsedBody = JSON.parse(res.body); } catch (_) {}
                resolve({
                  status: res.statusCode,
                  statusCode: res.statusCode,
                  headers: res.headers || {},
                  rawBody: res.body,
                  raw: res.body,
                  body: parsedBody,
                  data: parsedBody,
                  ok: res.statusCode >= 200 && res.statusCode < 300,
                  text: async () => res.body,
                  json: async () => typeof parsedBody === 'string' ? JSON.parse(parsedBody) : parsedBody
                });
              };
              __kpNative.httpRequestAsync(reqId, JSON.stringify({
                url: url,
                method: (options.method || 'GET').toUpperCase(),
                headers: options.headers || {},
                body: bodyStr
              }));
            });
          }

          window.fetch = function(url, init) { return nativeHttp(String(url), init || {}); };
          const axiosShim = function(cfg) {
            if (typeof cfg === 'string') return nativeHttp(cfg, {});
            return nativeHttp(cfg.url, cfg);
          };
          axiosShim.get = (url, cfg) => nativeHttp(url, Object.assign({}, cfg, { method: 'GET' }));
          axiosShim.post = (url, data, cfg) => nativeHttp(url, Object.assign({}, cfg, { method: 'POST', data: data }));
          axiosShim.default = axiosShim;

          const cryptoJsShim = {
            MD5: (s) => ({ toString: () => __kpNative.md5(String(s)) }),
            enc: {
              Utf8: { parse: (s) => String(s), stringify: (s) => String(s) },
              Base64: {
                stringify: (s) => __kpNative.base64Encode(String(s)),
                parse: (s) => __kpNative.base64Decode(String(s))
              }
            }
          };

          function customRequire(name) {
            if (name === 'axios') return axiosShim;
            if (name === 'crypto-js') return cryptoJsShim;
            return {};
          }

          window.__kpLoadPlugin = async function(callId, b64Arg) {
            try {
              const arg = JSON.parse(b64ToUtf8(b64Arg));
              let lxRequestHandler = null;
              let lxSources = null;
              const lxContext = {
                EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
                version: '2.0.0',
                env: 'mobile',
                currentScriptInfo: { name: arg.sourceId, rawScript: arg.code },
                on: function(eventName, handler) {
                  if (eventName === 'request') lxRequestHandler = handler;
                },
                send: function(eventName, data) {
                  if (eventName === 'inited' && data && data.sources) lxSources = data.sources;
                  return Promise.resolve();
                },
                request: function(url, options, callback) {
                  if (typeof options === 'function') { callback = options; options = {}; }
                  let cancelled = false;
                  nativeHttp(url, options || {}).then(res => {
                    if (!cancelled && callback) {
                      callback(
                        null,
                        { statusCode: res.statusCode, headers: res.headers, body: res.body, raw: res.rawBody },
                        res.body
                      );
                    }
                  }).catch(err => {
                    if (!cancelled && callback) callback(err, null, null);
                  });
                  return function() { cancelled = true; };
                },
                utils: {
                  crypto: {
                    md5: (s) => __kpNative.md5(String(s)),
                    randomBytes: (n) => Array.from({length: n || 16}, () => Math.floor(Math.random()*256))
                  },
                  buffer: {
                    from: (s) => String(s),
                    bufToString: (b, enc) => {
                      if (b instanceof Uint8Array || Array.isArray(b)) {
                        try {
                          const u8 = b instanceof Uint8Array ? b : new Uint8Array(b);
                          const txt = new TextDecoder('utf-8').decode(u8);
                          return enc === 'base64' ? __kpNative.base64Encode(txt) : txt;
                        } catch (_) {}
                      }
                      return enc === 'base64' ? __kpNative.base64Encode(String(b)) : String(b);
                    }
                  }
                }
              };
              const prevLx = globalThis.lx;
              globalThis.lx = lxContext;
              const module = { exports: {} };
              const fn = new Function('module', 'exports', 'require', 'kpHttp', 'CryptoJS', 'axios', arg.code);
              fn(module, module.exports, customRequire, nativeHttp, cryptoJsShim, axiosShim);
              await new Promise(r => setTimeout(r, 60));
              plugins[arg.sourceId] = {
                exports: module.exports || {},
                lxHandler: lxRequestHandler,
                lxSources: lxSources,
                lxContext: lxContext
              };
              if (prevLx) globalThis.lx = prevLx;
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: true }));
            } catch (e) {
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
          };

          window.__kpCallSearch = async function(callId, b64Arg) {
            try {
              const arg = JSON.parse(b64ToUtf8(b64Arg));
              const entry = plugins[arg.sourceId];
              if (!entry || typeof entry.exports.search !== 'function') {
                __kpNative.onCallComplete(callId, JSON.stringify({ ok: true, data: [] }));
                return;
              }
              const res = await entry.exports.search(arg.query, arg.page || 1, 'music');
              const list = Array.isArray(res) ? res : (res && Array.isArray(res.data) ? res.data : []);
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: true, data: list }));
            } catch (e) {
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
          };

          window.__kpCallResolveUrl = async function(callId, b64Arg) {
            try {
              const arg = JSON.parse(b64ToUtf8(b64Arg));
              const entry = plugins[arg.sourceId];
              if (!entry) throw new Error('Plugin not loaded');
              let url = '';
              let headers = {};
              if (typeof entry.exports.getMediaSource === 'function') {
                const qMap = { '128k': 'standard', '320k': 'high', 'flac': 'super', 'flac24bit': 'super' };
                let r = await entry.exports.getMediaSource(arg.musicItem, qMap[arg.quality] || arg.quality);
                if (!r || !r.url) r = await entry.exports.getMediaSource(arg.musicItem, arg.quality);
                if (typeof r === 'string') url = r;
                else if (r && r.url) { url = r.url; headers = r.headers || {}; }
              } else if (typeof entry.lxHandler === 'function') {
                if (entry.lxSources && !entry.lxSources[arg.lxSource]) {
                  throw new Error('Unsupported LX source: ' + arg.lxSource);
                }
                globalThis.lx = entry.lxContext;
                const r = await entry.lxHandler({
                  source: arg.lxSource,
                  action: 'musicUrl',
                  info: { type: arg.quality, musicInfo: arg.musicItem }
                });
                if (typeof r === 'string') url = r;
                else if (r && r.url) { url = r.url; headers = r.headers || {}; }
              }
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: !!url, url: url || '', headers: headers }));
            } catch (e) {
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
          };

          window.__kpCallLyric = async function(callId, b64Arg) {
            try {
              const arg = JSON.parse(b64ToUtf8(b64Arg));
              const entry = plugins[arg.sourceId];
              if (!entry || typeof entry.exports.getLyric !== 'function') {
                __kpNative.onCallComplete(callId, JSON.stringify({ ok: false }));
                return;
              }
              const r = await entry.exports.getLyric(arg.musicItem);
              __kpNative.onCallComplete(callId, JSON.stringify({
                ok: !!(r && (r.rawLrc || r.lyric)),
                rawLrc: (r && (r.rawLrc || r.lyric)) || '',
                translation: (r && (r.translation || r.tlyric)) || ''
              }));
            } catch (e) {
              __kpNative.onCallComplete(callId, JSON.stringify({ ok: false, error: String(e && e.message || e) }));
            }
          };
        })();
    """.trimIndent()
}
