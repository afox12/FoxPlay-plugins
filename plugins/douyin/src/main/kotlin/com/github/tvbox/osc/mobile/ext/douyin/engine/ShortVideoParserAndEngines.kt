package com.github.tvbox.osc.mobile.ext.douyin.engine

import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoChannel
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSourceKind
import com.github.tvbox.osc.mobile.ext.douyin.model.parseHeaderMap
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 开放式短视频源导入解析器与声明式 JSON / 直链播放集引擎：
 * - 支持批量 JSON 源合集（`{ "sources": [...] }` 或 `[...]`）、单源 JSON、带 `@name` 注释头的 `.js` 脚本、以及 `.m3u` / `.txt` 直链集
 */
object ShortVideoSourceImporter {
    fun parseImportedSources(rawText: String, importUrl: String = ""): List<ShortVideoSource> {
        val trimmed = rawText.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList()

        // 1. JSON 对象或数组
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            runCatching {
                val out = ArrayList<ShortVideoSource>()
                if (trimmed.startsWith("[")) {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { parseSingleJsonSource(it, importUrl, i) }?.let { out += it }
                    }
                } else {
                    val root = JSONObject(trimmed)
                    val arr = root.optJSONArray("sources") ?: root.optJSONArray("platforms") ?: root.optJSONArray("items")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { parseSingleJsonSource(it, importUrl, i) }?.let { out += it }
                        }
                    } else {
                        parseSingleJsonSource(root, importUrl, 0)?.let { out += it }
                    }
                }
                if (out.isNotEmpty()) return out
            }
        }

        // 2. 独立 JS 脚本文件
        if (looksLikeJavaScript(trimmed)) {
            val meta = parseJsHeaderMeta(trimmed)
            val name = meta["name"]
                ?: importUrl.substringAfterLast('/').substringBefore('?').substringBeforeLast('.').takeIf { it.isNotBlank() }
                ?: "自定义短视频源"
            val id = meta["id"]
                ?.lowercase()
                ?.replace(Regex("[^a-z0-9_\\-]"), "_")
                ?.takeIf { it.isNotBlank() }
                ?: "js_${DouyinHttp.md5Hex(name + importUrl).take(10)}"
            val domains = meta["cookiedomains"]
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

            return listOf(
                ShortVideoSource(
                    id = id,
                    name = name,
                    kind = ShortVideoSourceKind.JS,
                    scriptOrConfig = trimmed,
                    importUrl = importUrl,
                    group = meta["group"] ?: "短视频",
                    accentColorHex = meta["color"] ?: "#FE2C55",
                    loginUrl = meta["loginurl"].orEmpty(),
                    cookieDomains = domains,
                    version = meta["version"] ?: "1.0.0",
                    author = meta["author"].orEmpty(),
                    description = meta["description"].orEmpty(),
                ),
            )
        }

        // 3. M3U / TXT 视频直链列表
        val playlistItems = DeclarativeShortVideoEngine.parsePlaylistEntries(trimmed, "tmp", "视频集")
        if (playlistItems.isNotEmpty()) {
            val baseName = importUrl.substringAfterLast('/').substringBefore('?').substringBeforeLast('.')
                .takeIf { it.isNotBlank() } ?: "直链短视频集 (${playlistItems.size})"
            val id = "pl_${DouyinHttp.md5Hex(trimmed.take(512)).take(10)}"
            return listOf(
                ShortVideoSource(
                    id = id,
                    name = baseName,
                    kind = ShortVideoSourceKind.PLAYLIST,
                    scriptOrConfig = trimmed,
                    importUrl = importUrl,
                    description = "共 ${playlistItems.size} 条直链视频",
                ),
            )
        }

        return emptyList()
    }

    private fun parseSingleJsonSource(obj: JSONObject, importUrl: String, index: Int): ShortVideoSource? {
        ShortVideoSource.fromJson(obj)?.let { parsed ->
            return if (parsed.importUrl.isBlank() && importUrl.isNotBlank()) {
                parsed.copy(importUrl = importUrl)
            } else {
                parsed
            }
        }
        // 兼容直接传入声明式 JSON 配置对象（含 feedUrl）
        if (obj.has("feedUrl") || obj.has("recommendUrl")) {
            val name = obj.optString("name").ifBlank { "JSON 视频源 ${index + 1}" }
            val id = obj.optString("id").ifBlank { "json_${DouyinHttp.md5Hex(name + obj.optString("feedUrl")).take(10)}" }
            return ShortVideoSource(
                id = id,
                name = name,
                kind = ShortVideoSourceKind.JSON,
                scriptOrConfig = obj.toString(),
                importUrl = importUrl,
                loginUrl = obj.optString("loginUrl"),
                description = obj.optString("description"),
            )
        }
        return null
    }

    private fun looksLikeJavaScript(text: String): Boolean =
        text.contains("module.exports") ||
            text.contains("export default") ||
            text.contains("getFeed") ||
            text.contains("kp.http") ||
            text.contains("kp.webFetch")

    private fun parseJsHeaderMeta(code: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        code.lineSequence().take(40).forEach { line ->
            val m = Regex("@([A-Za-z0-9_\\-]+)\\s+(.+)").find(line)
            if (m != null) {
                map[m.groupValues[1].lowercase()] = m.groupValues[2].trim().removeSuffix("*/").trim()
            }
        }
        return map
    }
}

object DeclarativeShortVideoEngine {
    fun getChannels(source: ShortVideoSource): List<ShortVideoChannel> {
        if (source.kind == ShortVideoSourceKind.PLAYLIST) {
            return listOf(ShortVideoChannel(id = "recommend", title = "推荐"))
        }
        return runCatching {
            val cfg = JSONObject(source.scriptOrConfig)
            val arr = cfg.optJSONArray("channels")
            if (arr != null && arr.length() > 0) {
                val list = ArrayList<ShortVideoChannel>(arr.length())
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { ShortVideoChannel.fromJson(it) }?.let { list += it }
                }
                if (list.isNotEmpty()) return list
            }
            listOf(ShortVideoChannel(id = "recommend", title = "推荐"))
        }.getOrDefault(listOf(ShortVideoChannel(id = "recommend", title = "推荐")))
    }

    fun getFeed(source: ShortVideoSource, channelId: String, cursor: String): ShortVideoPage {
        if (source.kind == ShortVideoSourceKind.PLAYLIST) {
            val all = parsePlaylistEntries(source.scriptOrConfig, source.id, source.name)
            val offset = cursor.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val pageSize = 20
            val slice = all.drop(offset).take(pageSize)
            val next = offset + slice.size
            return ShortVideoPage(
                items = slice,
                cursor = next.toString(),
                hasMore = next < all.size,
            )
        }

        val cfg = JSONObject(source.scriptOrConfig)
        val pageNum = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val template = cfg.optJSONObject("channelUrls")?.optString(channelId)?.takeIf { it.isNotBlank() }
            ?: cfg.optString("feedUrl").ifBlank { cfg.optString("recommendUrl") }
        if (template.isBlank()) error("JSON 视频源未配置 feedUrl")

        val url = template
            .replace("{cursor}", URLEncoder.encode(cursor.ifBlank { "0" }, "UTF-8"))
            .replace("{page}", pageNum.toString())
            .replace("{channel}", URLEncoder.encode(channelId, "UTF-8"))
        return fetchAndMapJsonPage(source, cfg, url, pageNum)
    }

    fun searchVideos(source: ShortVideoSource, keyword: String, cursor: String): ShortVideoPage {
        if (source.kind == ShortVideoSourceKind.PLAYLIST) {
            val q = keyword.trim().lowercase()
            val matched = parsePlaylistEntries(source.scriptOrConfig, source.id, source.name)
                .filter { it.title.lowercase().contains(q) || it.author.name.lowercase().contains(q) }
            return ShortVideoPage(items = matched, cursor = "", hasMore = false)
        }
        val cfg = JSONObject(source.scriptOrConfig)
        val template = cfg.optString("searchUrl")
        if (template.isBlank()) return ShortVideoPage(emptyList(), "", false)
        val pageNum = cursor.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val encodedKw = URLEncoder.encode(keyword, "UTF-8")
        val url = template
            .replace("{keyword}", encodedKw)
            .replace("{query}", encodedKw)
            .replace("{cursor}", URLEncoder.encode(cursor.ifBlank { "0" }, "UTF-8"))
            .replace("{page}", pageNum.toString())
        return fetchAndMapJsonPage(source, cfg, url, pageNum)
    }

    private fun fetchAndMapJsonPage(
        source: ShortVideoSource,
        cfg: JSONObject,
        url: String,
        currentPage: Int,
    ): ShortVideoPage {
        val headers = parseHeaderMap(cfg.optJSONObject("headers"))
        val raw = DouyinHttp.get(url, headers = headers)
        val trimmed = raw.trim()

        // 支持直接返回单条重定向/直链或 JSON
        val listPath = cfg.optString("listPath")
        val fieldMap = cfg.optJSONObject("fields") ?: JSONObject()
        val arr: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val root = JSONObject(trimmed)
                if (listPath.isNotBlank()) {
                    resolveDotPath(root, listPath) as? JSONArray ?: JSONArray()
                } else {
                    root.optJSONArray("items")
                        ?: root.optJSONArray("data")
                        ?: root.optJSONArray("list")
                        ?: root.optJSONArray("aweme_list")
                        ?: root.optJSONObject("data")?.optJSONArray("items")
                        ?: root.optJSONObject("data")?.optJSONArray("list")
                        ?: root.optJSONObject("data")?.optJSONArray("aweme_list")
                        ?: JSONArray().apply { put(root) }
                }
            }
            else -> JSONArray()
        }

        val playHeaders = parseHeaderMap(cfg.optJSONObject("playHeaders")).ifEmpty { headers }
        val items = ArrayList<ShortVideoItem>(arr.length())
        for (i in 0 until arr.length()) {
            val itemObj = arr.optJSONObject(i) ?: continue
            mapDeclarativeItem(itemObj, fieldMap, source, playHeaders, i)?.let { items += it }
        }
        return ShortVideoPage(
            items = items,
            cursor = (currentPage + 1).toString(),
            hasMore = items.isNotEmpty(),
        )
    }

    private fun mapDeclarativeItem(
        obj: JSONObject,
        fields: JSONObject,
        source: ShortVideoSource,
        playHeaders: Map<String, String>,
        index: Int,
    ): ShortVideoItem? {
        ShortVideoItem.fromJson(obj, source.id, source.name)?.let { direct ->
            if (direct.playUrl.isNotBlank() || direct.imageUrls.isNotEmpty()) {
                return if (direct.headers.isEmpty() && playHeaders.isNotEmpty()) {
                    direct.copy(headers = playHeaders)
                } else {
                    direct
                }
            }
        }

        fun pickStr(fieldKey: String, vararg fallbacks: String): String {
            val customPath = fields.optString(fieldKey)
            if (customPath.isNotBlank()) {
                val v = resolveDotPath(obj, customPath)?.toString()?.trim().orEmpty()
                if (v.isNotEmpty() && v != "null") return v
            }
            for (fb in fallbacks) {
                val v = resolveDotPath(obj, fb)?.toString()?.trim().orEmpty()
                if (v.isNotEmpty() && v != "null") return v
            }
            return ""
        }

        val playUrl = pickStr("playUrl", "video_url", "play_url", "url", "video.play_addr.url_list.0")
        if (playUrl.isBlank()) return null
        val vid = pickStr("videoId", "aweme_id", "video_id", "id").ifBlank {
            DouyinHttp.md5Hex(playUrl).take(14)
        }
        val title = pickStr("title", "desc", "title", "content").ifBlank { "短视频 #${index + 1}" }
        val cover = pickStr("coverUrl", "cover", "pic", "video.cover.url_list.0")
        val authorName = pickStr("authorName", "author.nickname", "author", "nickname").ifBlank { source.name }
        val authorAvatar = pickStr("authorAvatar", "author.avatar_thumb.url_list.0", "avatar")

        return ShortVideoItem(
            sourceId = source.id,
            sourceName = source.name,
            videoId = vid,
            title = title,
            coverUrl = cover,
            playUrl = playUrl,
            headers = playHeaders,
            author = ShortVideoAuthor(
                id = pickStr("authorId", "author.uid", "uid"),
                secUid = pickStr("authorSecUid", "author.sec_uid"),
                name = authorName,
                avatar = authorAvatar,
                sourceId = source.id,
                sourceName = source.name,
            ),
            likeCount = pickStr("likeCount", "statistics.digg_count", "digg_count").toLongOrNull() ?: 0L,
            commentCount = pickStr("commentCount", "statistics.comment_count", "comment_count").toLongOrNull() ?: 0L,
        )
    }

    private fun resolveDotPath(root: Any?, path: String): Any? {
        var cur: Any? = root ?: return null
        for (seg in path.split('.')) {
            if (seg.isEmpty()) continue
            cur = when (val c = cur) {
                is JSONObject -> c.opt(seg)
                is JSONArray -> seg.toIntOrNull()?.let { idx -> if (idx in 0 until c.length()) c.opt(idx) else null }
                else -> null
            } ?: return null
        }
        return cur
    }

    fun parsePlaylistEntries(raw: String, sourceId: String, sourceName: String): List<ShortVideoItem> {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val items = ArrayList<ShortVideoItem>()
        var pendingTitle = ""
        var pendingGroup = ""
        var pendingCover = ""

        for (line in lines) {
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingTitle = line.substringAfter(',', "").trim()
                pendingCover = Regex("tvg-logo=\"([^\"]+)\"").find(line)?.groupValues?.get(1).orEmpty()
                pendingGroup = Regex("group-title=\"([^\"]+)\"").find(line)?.groupValues?.get(1).orEmpty()
                continue
            }
            if (line.startsWith("#")) continue

            val commaIdx = line.indexOf(',')
            val title: String
            val url: String
            if (commaIdx > 0 && line.substring(commaIdx + 1).trim().startsWith("http")) {
                title = line.substring(0, commaIdx).trim()
                url = line.substring(commaIdx + 1).trim()
            } else if (line.startsWith("http://") || line.startsWith("https://")) {
                title = pendingTitle.ifBlank { "短视频 #${items.size + 1}" }
                url = line
            } else {
                continue
            }

            items += ShortVideoItem(
                sourceId = sourceId,
                sourceName = sourceName,
                videoId = DouyinHttp.md5Hex(url).take(14),
                title = title,
                coverUrl = pendingCover,
                playUrl = url,
                author = ShortVideoAuthor(
                    id = pendingGroup.ifBlank { sourceId },
                    name = pendingGroup.ifBlank { sourceName },
                    sourceId = sourceId,
                    sourceName = sourceName,
                ),
            )
            pendingTitle = ""
            pendingCover = ""
            pendingGroup = ""
        }
        return items
    }
}
