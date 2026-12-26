package com.github.tvbox.osc.mobile.ext.music.source

import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.CustomAudioSource
import com.github.tvbox.osc.mobile.ext.music.model.CustomSourceKind
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/**
 * 声明式 JSON 音源解析引擎 + 脚本头部元数据识别。
 */
object JsonMusicSourceEngine {

    const val SAMPLE_JSON_TEMPLATE = """{
  "id": "custom_demo_json",
  "name": "示例 JSON 音源",
  "version": "1.0.0",
  "author": "Koreplay",
  "description": "通过 JSON 配置自定义搜索与音频流解析接口",
  "supportedPlatforms": ["netease", "qq", "*"],
  "headers": {
    "User-Agent": "Mozilla/5.0"
  },
  "playUrl": {
    "url": "https://example.com/api/music/url?source={platform}&id={songId}&br={quality}",
    "urlPath": "data.url"
  },
  "search": {
    "url": "https://example.com/api/music/search?kw={keyword}&page={page}",
    "listPath": "data.list",
    "fields": {
      "songId": "id",
      "title": "name",
      "artist": "artist",
      "album": "album",
      "coverUrl": "pic",
      "directUrl": "url"
    }
  }
}"""

    const val SAMPLE_JS_TEMPLATE = """/**
 * @name 示例 JS 自定义音源
 * @version 1.0.0
 * @author Koreplay
 * @description 兼容 MusicFree (module.exports) 与 LX Music (globalThis.lx) 两种音源脚本协议
 */
module.exports = {
  platform: "自定义JS源",
  version: "1.0.0",
  supportedPlatforms: ["netease", "qq", "*"],
  async search(query, page) {
    // 使用内置免跨域 fetch / kpHttp 请求任意接口
    return { isEnd: true, data: [] };
  },
  async getMediaSource(musicItem, quality) {
    // quality: '128k' | '320k' | 'flac' | 'flac24bit'
    // 返回 { url: 'https://...', headers: {} }
    return null;
  }
};"""

    fun parseImportedSource(rawText: String, importUrl: String = ""): CustomAudioSource {
        val text = rawText.trim().removePrefix("\uFEFF")
        require(text.isNotEmpty()) { "音源内容不能为空" }
        if (text.startsWith("{")) {
            val obj = JSONObject(text)
            val id = obj.optString("id")
                .takeIf { it.matches(Regex("[a-zA-Z0-9_-]{2,48}")) }
                ?: "json_${UUID.randomUUID().toString().take(8)}"
            val name = obj.optString("name").ifBlank { "JSON 音源 ($id)" }
            val platforms = ArrayList<String>()
            obj.optJSONArray("supportedPlatforms")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let(platforms::add)
                }
            }
            return CustomAudioSource(
                id = id,
                name = name,
                version = obj.optString("version", "1.0.0"),
                author = obj.optString("author"),
                description = obj.optString("description"),
                kind = CustomSourceKind.JSON,
                supportedPlatforms = platforms.ifEmpty { listOf("*") },
                content = text,
                importUrl = importUrl,
            )
        }
        // JS 脚本：提取头部 @name / @version / @author / @description 元数据
        fun findTag(tag: String): String =
            Regex("""@$tag\s+([^\r\n*]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        val name = findTag("name")
            .ifBlank {
                Regex("""platform\s*:\s*['"]([^'"]+)['"]""").find(text)?.groupValues?.getOrNull(1).orEmpty()
            }
            .ifBlank {
                importUrl.substringAfterLast('/').substringBefore('?').removeSuffix(".js")
            }
            .ifBlank { "JS 音源" }
        val version = findTag("version").ifBlank { "1.0.0" }
        val author = findTag("author")
        val desc = findTag("description")
        val stableSeed = if (importUrl.isNotBlank()) importUrl else "$name|$author"
        val id = "js_" + MusicHttp.md5Hex(stableSeed).take(10)
        val isLxScript = text.contains("globalThis.lx") || text.contains("lx.EVENT_NAMES")
        val detectedLx = if (isLxScript) {
            Regex("""\b(wy|tx|kg|kw|mg)\s*:\s*\{""").findAll(text).mapNotNull { m ->
                when (m.groupValues[1].lowercase()) {
                    "wy" -> "netease"
                    "kg" -> "kugou"
                    "tx" -> "qq"
                    "kw" -> "kuwo"
                    "mg" -> "migu"
                    else -> null
                }
            }.distinct().toList()
        } else emptyList()
        val platforms = when {
            detectedLx.isNotEmpty() -> detectedLx
            isLxScript -> listOf("netease", "kugou", "qq", "*")
            else -> listOf("*")
        }
        return CustomAudioSource(
            id = id,
            name = name,
            version = version,
            author = author,
            description = desc.ifBlank { if (isLxScript) "LX 协议自定义音源脚本" else "JS 自定义音源脚本" },
            kind = CustomSourceKind.JS,
            supportedPlatforms = platforms,
            content = text,
            importUrl = importUrl,
        )
    }

    suspend fun search(source: CustomAudioSource, keyword: String, page: Int): List<MusicTrack> {
        val root = JSONObject(source.content)
        val searchCfg = root.optJSONObject("search") ?: return emptyList()
        val urlTemplate = searchCfg.optString("url")
        if (urlTemplate.isBlank()) return emptyList()
        val url = fillPlaceholders(
            urlTemplate,
            mapOf("keyword" to keyword, "page" to page.toString()),
        )
        val headers = mergeHeaders(root.optJSONObject("headers"), searchCfg.optJSONObject("headers"))
        val respText = MusicHttp.get(url, headers)
        val parsed = JSONObject(respText)
        val listNode = extractNode(parsed, searchCfg.optString("listPath", "data"))
        val arr = when (listNode) {
            is JSONArray -> listNode
            is JSONObject -> listNode.optJSONArray("list") ?: listNode.optJSONArray("songs") ?: JSONArray()
            else -> JSONArray()
        }
        val fields = searchCfg.optJSONObject("fields") ?: JSONObject()
        val idPath = fields.optString("songId", "id")
        val titlePath = fields.optString("title", "name")
        val artistPath = fields.optString("artist", "artist")
        val albumPath = fields.optString("album", "album")
        val coverPath = fields.optString("coverUrl", "pic")
        val urlPath = fields.optString("directUrl", "url")
        val durPath = fields.optString("durationSec", "duration")

        val results = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = extractString(item, titlePath)
            if (title.isBlank()) continue
            val songId = extractString(item, idPath).ifBlank { "${source.id}_$i" }
            val direct = extractString(item, urlPath)
            val durSec = extractString(item, durPath).toLongOrNull() ?: 0L
            results += MusicTrack(
                songId = songId,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                artist = extractString(item, artistPath).ifBlank { "未知歌手" },
                album = extractString(item, albumPath),
                coverUrl = extractString(item, coverPath),
                durationMs = if (durSec > 10_000L) durSec else durSec * 1_000L,
                directUrl = direct,
                headers = headers,
            )
        }
        return results
    }

    suspend fun resolveStream(
        source: CustomAudioSource,
        track: MusicTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? {
        if (track.sourceId == source.id && track.directUrl.startsWith("http")) {
            return ResolvedAudioStream(
                url = track.directUrl,
                headers = track.headers,
                quality = quality,
                resolvedBySourceId = source.id,
                resolvedBySourceName = source.name,
            )
        }
        val root = JSONObject(source.content)
        val playCfg = root.optJSONObject("playUrl") ?: return null
        val template = playCfg.optString("url")
        if (template.isBlank()) return null
        val lxPlatform = toShortPlatformCode(track.sourceId)
        val url = fillPlaceholders(
            template,
            mapOf(
                "platform" to track.sourceId,
                "lxPlatform" to lxPlatform,
                "songId" to track.songId,
                "title" to track.title,
                "artist" to track.artist,
                "quality" to quality.code,
                "br" to quality.neteaseBr.toString(),
            ),
        )
        val headers = mergeHeaders(root.optJSONObject("headers"), playCfg.optJSONObject("headers"))
        val raw = MusicHttp.get(url, headers).trim()
        val resolvedUrl = if (raw.startsWith("http://") || raw.startsWith("https://")) {
            raw
        } else {
            val json = JSONObject(raw)
            extractString(json, playCfg.optString("urlPath", "data.url"))
                .ifBlank { extractString(json, "url") }
                .ifBlank { extractString(json, "data") }
        }
        if (!resolvedUrl.startsWith("http")) return null
        return ResolvedAudioStream(
            url = resolvedUrl,
            headers = headers,
            quality = quality,
            resolvedBySourceId = source.id,
            resolvedBySourceName = source.name,
        )
    }

    suspend fun fetchLyric(source: CustomAudioSource, track: MusicTrack): LyricResult {
        val root = JSONObject(source.content)
        val lyricCfg = root.optJSONObject("lyric") ?: return LyricResult()
        val template = lyricCfg.optString("url")
        if (template.isBlank()) return LyricResult()
        val url = fillPlaceholders(
            template,
            mapOf(
                "platform" to track.sourceId,
                "lxPlatform" to toShortPlatformCode(track.sourceId),
                "songId" to track.songId,
                "title" to track.title,
                "artist" to track.artist,
            ),
        )
        val headers = mergeHeaders(root.optJSONObject("headers"), lyricCfg.optJSONObject("headers"))
        val raw = MusicHttp.get(url, headers).trim()
        return if (raw.startsWith("{")) {
            val obj = JSONObject(raw)
            LyricResult(
                rawLrc = extractString(obj, lyricCfg.optString("lrcPath", "data.lyric")),
                translatedLrc = extractString(obj, lyricCfg.optString("transPath", "data.tlyric")),
            )
        } else {
            LyricResult(rawLrc = raw)
        }
    }

    internal fun toShortPlatformCode(sourceId: String): String = when (sourceId.lowercase()) {
        "netease", "wy" -> "wy"
        "qq", "tx" -> "tx"
        "kuwo", "kw" -> "kw"
        "kugou", "kg" -> "kg"
        "migu", "mg" -> "mg"
        else -> sourceId
    }

    internal fun extractNode(root: Any?, path: String): Any? {
        if (root == null || path.isBlank()) return root
        var current: Any? = root
        for (segment in path.split('.')) {
            if (segment.isEmpty()) continue
            current = when (current) {
                is JSONObject -> current.opt(segment)
                is JSONArray -> segment.toIntOrNull()?.let { idx -> current.opt(idx) }
                else -> null
            }
            if (current == null || current === JSONObject.NULL) return null
        }
        return current
    }

    internal fun extractString(root: Any?, path: String): String {
        val node = extractNode(root, path) ?: return ""
        return when (node) {
            is String -> node
            is Number, is Boolean -> node.toString()
            is JSONArray -> {
                val names = ArrayList<String>()
                for (i in 0 until node.length()) {
                    val item = node.opt(i)
                    when (item) {
                        is String -> names += item
                        is JSONObject -> item.optString("name").takeIf { it.isNotBlank() }?.let(names::add)
                    }
                }
                names.joinToString(" / ")
            }
            else -> ""
        }
    }

    private fun fillPlaceholders(template: String, values: Map<String, String>): String {
        var out = template
        values.forEach { (k, v) ->
            out = out.replace("{$k}", URLEncoder.encode(v, "UTF-8"))
        }
        return out
    }

    private fun mergeHeaders(base: JSONObject?, overrideObj: JSONObject?): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        base?.keys()?.forEach { k -> map[k] = base.optString(k) }
        overrideObj?.keys()?.forEach { k -> map[k] = overrideObj.optString(k) }
        return map
    }
}
