package com.github.tvbox.osc.mobile.ext.livecast.engine

import com.github.tvbox.osc.mobile.ext.livecast.model.LiveCategoryGroup
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayLine
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveQualityOption
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveResolvedPlayback
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomPage
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSourceKind
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSubCategory
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 统一可插拔直播源导入解析器：
 * 自动识别并支持以下 4 种生态源格式：
 * 1. FoxPlay 直播平台合集导出包 (`{ "sources": [ ... ] }`) 或 JSON 数组 (`[ { "id": ..., "kind": "JS" | "JSON_API" | "M3U" } ]`)
 * 2. 单个 JSON 声明式直播平台配置 (`{ "id": "...", "name": "...", "recommendUrl": "..." }`)
 * 3. 独立 JS 平台插件脚本 (`// @id huya` / `module.exports = { id: 'huya', name: '虎牙直播', ... }`)
 * 4. M3U / M3U8 (`#EXTM3U`) 或 TVBox 直播分组文本 (`分组,#genre#` + `频道,https://...`)
 */
object LiveSourceImporter {
    fun parseImportedSources(rawText: String, importUrl: String = ""): List<LivePlatformSource> {
        val trimmed = rawText.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return emptyList()

        // 1. JSON array or object
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            val fromJson = runCatching { parseJsonSources(trimmed, importUrl) }.getOrNull()
            if (!fromJson.isNullOrEmpty()) return fromJson
        }

        // 2. Standalone JS platform plugin
        if (trimmed.contains("module.exports") || trimmed.contains("exports.")) {
            parseSingleJsScript(trimmed, importUrl)?.let { return listOf(it) }
        }

        // 3. M3U or genre TXT subscription
        if (trimmed.startsWith("#EXTM3U", ignoreCase = true) ||
            trimmed.contains("#EXTINF", ignoreCase = true) ||
            trimmed.contains(",#genre#", ignoreCase = true) ||
            Regex("^[^,\\r\\n]+,https?://", RegexOption.MULTILINE).containsMatchIn(trimmed)
        ) {
            val parsedRooms = M3uLiveSourceEngine.parseRoomsFromContent(trimmed, "tmp", "tmp")
            if (parsedRooms.isNotEmpty()) {
                val idSeed = importUrl.ifBlank { trimmed.take(256) }
                val id = "m3u_" + LiveCastHttp.md5Hex(idSeed).take(10)
                val inferredName = extractHeaderComment(trimmed, "name")
                    .ifBlank { importUrl.substringAfterLast('/').substringBefore('?').substringBeforeLast('.') }
                    .ifBlank { "直播订阅 (${parsedRooms.size}频道)" }
                return listOf(
                    LivePlatformSource(
                        id = id,
                        name = inferredName,
                        group = "M3U直链",
                        kind = LiveSourceKind.M3U,
                        importUrl = importUrl,
                        description = "共 ${parsedRooms.size} 个直播流",
                        scriptOrConfig = trimmed,
                    ),
                )
            }
        }

        return emptyList()
    }

    private fun parseJsonSources(trimmed: String, importUrl: String): List<LivePlatformSource> {
        val out = ArrayList<LivePlatformSource>()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parseJsonSourceObject(obj, importUrl)?.let { out += it }
            }
        } else {
            val obj = JSONObject(trimmed)
            val arr = obj.optJSONArray("sources") ?: obj.optJSONArray("platforms") ?: obj.optJSONArray("list")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    parseJsonSourceObject(item, importUrl)?.let { out += it }
                }
            } else {
                parseJsonSourceObject(obj, importUrl)?.let { out += it }
            }
        }
        return out
    }

    private fun parseJsonSourceObject(obj: JSONObject, importUrl: String): LivePlatformSource? {
        // Check if this is already a LivePlatformSource record or a declarative JSON API definition
        val hasRuleFields = obj.has("recommendUrl") || obj.has("searchUrl") || obj.has("rooms") || obj.has("apiBase")
        if (hasRuleFields && !obj.has("scriptOrConfig") && !obj.has("script")) {
            val id = obj.optString("id").trim().ifBlank {
                "json_" + LiveCastHttp.md5Hex(obj.optString("name") + obj.optString("recommendUrl")).take(8)
            }
            val name = obj.optString("name").trim()
            if (name.isEmpty()) return null
            return LivePlatformSource(
                id = id,
                name = name,
                group = obj.optString("group", "JSON平台").ifBlank { "JSON平台" },
                kind = LiveSourceKind.JSON_API,
                priority = obj.optInt("priority", 0),
                badgeColorHex = obj.optString("badgeColorHex").ifBlank { obj.optString("color") },
                version = obj.optString("version", "1.0.0"),
                author = obj.optString("author"),
                description = obj.optString("description"),
                importUrl = obj.optString("importUrl").ifBlank { importUrl },
                loginUrl = obj.optString("loginUrl"),
                scriptOrConfig = obj.toString(),
            )
        }
        val parsed = LivePlatformSource.fromJson(obj) ?: return null
        return if (parsed.importUrl.isBlank() && importUrl.isNotBlank()) {
            parsed.copy(importUrl = importUrl)
        } else {
            parsed
        }
    }

    private fun parseSingleJsScript(code: String, importUrl: String): LivePlatformSource? {
        fun findField(key: String): String {
            val headerVal = extractHeaderComment(code, key)
            if (headerVal.isNotBlank()) return headerVal
            val propMatch = Regex("""\b$key\s*:\s*['"]([^'"]+)['"]""").find(code)
            return propMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }

        val name = findField("name").ifBlank {
            importUrl.substringAfterLast('/').substringBefore('?').removeSuffix(".js")
        }.trim()
        if (name.isEmpty()) return null
        val id = findField("id").ifBlank {
            "js_" + LiveCastHttp.md5Hex(name + code.take(128)).take(8)
        }
        val domainsRaw = findField("cookieDomains")
        val domains = if (domainsRaw.isNotBlank()) {
            domainsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            Regex("""cookieDomains\s*:\s*\[([^\]]+)]""").find(code)?.groupValues?.getOrNull(1)
                ?.split(',')
                ?.map { it.trim().trim('\'', '"') }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        }

        return LivePlatformSource(
            id = id,
            name = name,
            group = findField("group").ifBlank { "JS平台" },
            kind = LiveSourceKind.JS,
            badgeColorHex = findField("badgeColorHex").ifBlank { findField("color") },
            version = findField("version").ifBlank { "1.0.0" },
            author = findField("author"),
            description = findField("description"),
            importUrl = importUrl,
            loginUrl = findField("loginUrl"),
            cookieDomains = domains,
            scriptOrConfig = code,
        )
    }

    private fun extractHeaderComment(text: String, key: String): String =
        Regex("""^\s*(?://|#)\s*@$key\s+(.+)$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
            .find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
}

/**
 * JSON 声明式直播平台引擎：
 * 支持静态 JSON 直播间清单与 REST 模板接口（`${page}` / `${keyword}` / `${categoryId}` / `${roomId}` / `${qualityId}`）
 */
object JsonLivePlatformEngine {
    fun getRecommendRooms(source: LivePlatformSource, page: Int): LiveRoomPage {
        val cfg = JSONObject(source.scriptOrConfig.ifBlank { "{}" })
        cfg.optJSONArray("rooms")?.let { staticArr ->
            if (page > 1) return LiveRoomPage(emptyList(), false)
            val rooms = (0 until staticArr.length()).mapNotNull { i ->
                staticArr.optJSONObject(i)?.let { LiveRoomItem.fromJson(it, source.id, source.name) }
            }
            return LiveRoomPage(rooms, false)
        }
        val tpl = cfg.optString("recommendUrl").trim()
        if (tpl.isEmpty()) return LiveRoomPage(emptyList(), false)
        return fetchRoomListByTemplate(source, cfg, tpl.replace("\${page}", page.toString()))
    }

    fun getCategories(source: LivePlatformSource): List<LiveCategoryGroup> {
        val cfg = JSONObject(source.scriptOrConfig.ifBlank { "{}" })
        cfg.optJSONArray("categories")?.let { arr ->
            return parseCategoryArray(arr)
        }
        val url = cfg.optString("categoriesUrl").trim()
        if (url.isEmpty()) return emptyList()
        val body = LiveCastHttp.get(url, buildHeaders(source, cfg))
        val root = runCatching { JSONObject(body) }.getOrNull()
        val arr = if (root != null) {
            extractArrayByPath(root, cfg.optString("categoriesListPath", "data"))
        } else {
            runCatching { JSONArray(body) }.getOrNull()
        } ?: return emptyList()
        return parseCategoryArray(arr)
    }

    fun getCategoryRooms(source: LivePlatformSource, categoryId: String, page: Int): LiveRoomPage {
        val cfg = JSONObject(source.scriptOrConfig.ifBlank { "{}" })
        cfg.optJSONArray("rooms")?.let { staticArr ->
            if (page > 1) return LiveRoomPage(emptyList(), false)
            val rooms = (0 until staticArr.length()).mapNotNull { i ->
                staticArr.optJSONObject(i)?.let { LiveRoomItem.fromJson(it, source.id, source.name) }
            }.filter { categoryId.isBlank() || it.categoryName == categoryId }
            return LiveRoomPage(rooms, false)
        }
        val tpl = cfg.optString("categoryRoomsUrl").trim()
        if (tpl.isEmpty()) return LiveRoomPage(emptyList(), false)
        val url = tpl
            .replace("\${categoryId}", URLEncoder.encode(categoryId, "UTF-8"))
            .replace("\${page}", page.toString())
        return fetchRoomListByTemplate(source, cfg, url)
    }

    fun searchRooms(source: LivePlatformSource, keyword: String, page: Int): LiveRoomPage {
        val cfg = JSONObject(source.scriptOrConfig.ifBlank { "{}" })
        cfg.optJSONArray("rooms")?.let { staticArr ->
            if (page > 1) return LiveRoomPage(emptyList(), false)
            val kw = keyword.trim().lowercase()
            val rooms = (0 until staticArr.length()).mapNotNull { i ->
                staticArr.optJSONObject(i)?.let { LiveRoomItem.fromJson(it, source.id, source.name) }
            }.filter {
                it.title.lowercase().contains(kw) ||
                    it.streamerName.lowercase().contains(kw) ||
                    it.categoryName.lowercase().contains(kw) ||
                    it.roomId.lowercase().contains(kw)
            }
            return LiveRoomPage(rooms, false)
        }
        val tpl = cfg.optString("searchUrl").trim()
        if (tpl.isEmpty()) return LiveRoomPage(emptyList(), false)
        val url = tpl
            .replace("\${keyword}", URLEncoder.encode(keyword, "UTF-8"))
            .replace("\${page}", page.toString())
        return fetchRoomListByTemplate(source, cfg, url)
    }

    fun resolvePlayback(
        source: LivePlatformSource,
        room: LiveRoomItem,
        preferredQualityId: String,
    ): LiveResolvedPlayback {
        val cfg = JSONObject(source.scriptOrConfig.ifBlank { "{}" })
        val headers = buildHeaders(source, cfg) + room.streamHeaders
        if (room.directPlayUrl.isNotBlank()) {
            val urls = room.directPlayUrl.split('#').map { it.trim() }.filter { it.isNotEmpty() }
            val lines = urls.mapIndexed { idx, u ->
                LivePlayLine(name = if (urls.size == 1) "直连线路" else "线路 ${idx + 1}", url = u, headers = headers)
            }
            return LiveResolvedPlayback(
                room = room,
                qualities = listOf(LiveQualityOption("origin", "原画")),
                activeQualityId = "origin",
                lines = lines,
            )
        }

        val tpl = cfg.optString("playUrl").trim()
        if (tpl.isEmpty()) error("该 JSON 直播源未配置 playUrl 或房间直链")
        val targetUrl = tpl
            .replace("\${roomId}", URLEncoder.encode(room.roomId, "UTF-8"))
            .replace("\${qualityId}", URLEncoder.encode(preferredQualityId, "UTF-8"))
        val body = LiveCastHttp.get(targetUrl, headers)
        val obj = JSONObject(body)
        val urlPath = cfg.optString("playStreamPath", "data.url")
        val resolvedStream = extractStringByPath(obj, urlPath)
            .ifBlank { obj.optString("url") }
        val lines = ArrayList<LivePlayLine>()
        extractArrayByPath(obj, cfg.optString("playLinesPath", "data.lines"))?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                if (item is JSONObject) {
                    val u = item.optString("url").trim()
                    if (u.isNotEmpty()) {
                        lines += LivePlayLine(
                            name = item.optString("name").ifBlank { "线路 ${i + 1}" },
                            url = u,
                            headers = headers + LiveRoomItem.parseHeaderMap(item.optJSONObject("headers")),
                        )
                    }
                } else if (item is String && item.isNotBlank()) {
                    lines += LivePlayLine(name = "线路 ${i + 1}", url = item.trim(), headers = headers)
                }
            }
        }
        if (lines.isEmpty() && resolvedStream.isNotBlank()) {
            lines += LivePlayLine(name = "主线路", url = resolvedStream, headers = headers)
        }
        val wsTpl = cfg.optString("danmakuWsUrl").replace("\${roomId}", room.roomId)
        return LiveResolvedPlayback(
            room = room,
            qualities = listOf(LiveQualityOption("origin", "原画")),
            activeQualityId = "origin",
            lines = lines,
            danmakuWsUrl = wsTpl,
        )
    }

    private fun fetchRoomListByTemplate(
        source: LivePlatformSource,
        cfg: JSONObject,
        url: String,
    ): LiveRoomPage {
        val body = LiveCastHttp.get(url, buildHeaders(source, cfg))
        val listPath = cfg.optString("listPath", "data")
        val arr = if (body.trimStart().startsWith("[")) {
            JSONArray(body)
        } else {
            val root = JSONObject(body)
            extractArrayByPath(root, listPath)
                ?: root.optJSONArray("rooms")
                ?: root.optJSONArray("list")
        } ?: return LiveRoomPage(emptyList(), false)

        val fieldMap = cfg.optJSONObject("fields")
        val rooms = ArrayList<LiveRoomItem>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val normalized = if (fieldMap != null) remapRoomFields(item, fieldMap) else item
            LiveRoomItem.fromJson(normalized, source.id, source.name)?.let { rooms += it }
        }
        return LiveRoomPage(rooms = rooms, hasMore = rooms.size >= 12)
    }

    private fun remapRoomFields(raw: JSONObject, fields: JSONObject): JSONObject {
        val out = JSONObject(raw.toString())
        for (targetKey in listOf("roomId", "title", "streamerName", "streamerAvatar", "coverUrl", "categoryName", "online", "directPlayUrl")) {
            val path = fields.optString(targetKey)
            if (path.isNotBlank()) {
                val v = extractStringByPath(raw, path)
                if (v.isNotBlank()) out.put(targetKey, v)
            }
        }
        return out
    }

    private fun parseCategoryArray(arr: JSONArray): List<LiveCategoryGroup> {
        val groups = ArrayList<LiveCategoryGroup>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val id = g.optString("id").trim()
            val title = g.optString("title").ifBlank { g.optString("name") }.trim()
            if (id.isEmpty() || title.isEmpty()) continue
            val childrenArr = g.optJSONArray("children")
            val subs = ArrayList<LiveSubCategory>()
            if (childrenArr != null) {
                for (j in 0 until childrenArr.length()) {
                    childrenArr.optJSONObject(j)?.let { s ->
                        LiveSubCategory.fromJson(JSONObject(s.toString()).put("parentId", id))?.let { subs += it }
                    }
                }
            } else {
                subs += LiveSubCategory(id = id, parentId = id, title = title)
            }
            groups += LiveCategoryGroup(id = id, title = title, children = subs)
        }
        return groups
    }

    private fun buildHeaders(source: LivePlatformSource, cfg: JSONObject): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers.putAll(LiveRoomItem.parseHeaderMap(cfg.optJSONObject("headers")))
        val cookie = LiveCastStore.accountOf(source.id).cookie
        if (cookie.isNotBlank() && headers.keys.none { it.equals("Cookie", true) }) {
            headers["Cookie"] = cookie
        }
        return headers
    }

    private fun extractByPath(root: JSONObject, path: String): Any? {
        if (path.isBlank()) return root
        var cur: Any? = root
        for (seg in path.split('.')) {
            cur = when (cur) {
                is JSONObject -> cur.opt(seg)
                is JSONArray -> seg.toIntOrNull()?.let { cur.opt(it) }
                else -> null
            } ?: return null
        }
        return cur
    }

    private fun extractArrayByPath(root: JSONObject, path: String): JSONArray? =
        extractByPath(root, path) as? JSONArray

    private fun extractStringByPath(root: JSONObject, path: String): String =
        extractByPath(root, path)?.toString()?.takeIf { it != "null" }.orEmpty()
}

/**
 * M3U / M3U8 / TVBox 分组直链订阅解析与分组播放引擎（支持多源同名频道自动合并多线路！）
 */
object M3uLiveSourceEngine {
    fun parseRoomsFromContent(
        content: String,
        sourceId: String,
        sourceName: String,
    ): List<LiveRoomItem> {
        val lines = content.lines()
        val mergedByKey = LinkedHashMap<String, MutableList<String>>()
        val metaByKey = LinkedHashMap<String, LiveRoomItem>()

        var currentGroup = "默认分组"
        var pendingName = ""
        var pendingLogo = ""
        var pendingGroup = ""
        val pendingHeaders = LinkedHashMap<String, String>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue

            if (line.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                val kv = line.substringAfter(':')
                when {
                    kv.startsWith("http-user-agent=", true) ->
                        pendingHeaders["User-Agent"] = kv.substringAfter('=')
                    kv.startsWith("http-referrer=", true) ->
                        pendingHeaders["Referer"] = kv.substringAfter('=')
                }
                continue
            }

            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                pendingLogo = Regex("""tvg-logo="([^"]+)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                pendingGroup = Regex("""group-title="([^"]+)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                pendingName = line.substringAfterLast(',').trim()
                continue
            }

            if (line.startsWith("#")) continue

            if (line.endsWith(",#genre#", ignoreCase = true)) {
                currentGroup = line.substringBefore(",#genre#").trim().ifBlank { "默认分组" }
                continue
            }

            // Format: Name,http://... OR standalone URL following #EXTINF
            if (!line.startsWith("http://", true) &&
                !line.startsWith("https://", true) &&
                !line.startsWith("rtmp://", true) &&
                !line.startsWith("rtsp://", true) &&
                line.contains(',')
            ) {
                val name = line.substringBefore(',').trim()
                val urlPart = line.substringAfter(',').trim()
                if (name.isNotEmpty() && urlPart.isNotEmpty()) {
                    val key = "$currentGroup|$name"
                    val urls = urlPart.split('#').map { it.trim() }.filter { it.isNotEmpty() }
                    mergedByKey.getOrPut(key) { ArrayList() }.addAll(urls)
                    if (!metaByKey.containsKey(key)) {
                        val roomId = LiveCastHttp.md5Hex(key).take(12)
                        metaByKey[key] = LiveRoomItem(
                            sourceId = sourceId,
                            sourceName = sourceName,
                            roomId = roomId,
                            title = name,
                            streamerName = currentGroup,
                            categoryName = currentGroup,
                            isLive = true,
                        )
                    }
                }
                continue
            }

            if (line.contains("://")) {
                val group = pendingGroup.ifBlank { currentGroup }
                val name = pendingName.ifBlank { "直播频道 ${metaByKey.size + 1}" }
                val key = "$group|$name"
                mergedByKey.getOrPut(key) { ArrayList() }.add(line)
                if (!metaByKey.containsKey(key)) {
                    val roomId = LiveCastHttp.md5Hex(key).take(12)
                    metaByKey[key] = LiveRoomItem(
                        sourceId = sourceId,
                        sourceName = sourceName,
                        roomId = roomId,
                        title = name,
                        streamerName = group,
                        streamerAvatar = pendingLogo,
                        coverUrl = pendingLogo,
                        categoryName = group,
                        isLive = true,
                        streamHeaders = LinkedHashMap(pendingHeaders),
                    )
                }
                pendingName = ""
                pendingLogo = ""
                pendingGroup = ""
                pendingHeaders.clear()
            }
        }

        return metaByKey.map { (k, base) ->
            val urls = mergedByKey[k].orEmpty().distinct()
            base.copy(directPlayUrl = urls.joinToString("#"))
        }
    }

    private fun loadAllRooms(source: LivePlatformSource): List<LiveRoomItem> {
        val raw = if (source.scriptOrConfig.isNotBlank()) {
            source.scriptOrConfig
        } else if (source.importUrl.startsWith("http")) {
            LiveCastHttp.get(source.importUrl)
        } else {
            ""
        }
        if (raw.isBlank()) return emptyList()
        return parseRoomsFromContent(raw, source.id, source.name)
    }

    fun getRecommendRooms(source: LivePlatformSource, page: Int): LiveRoomPage {
        if (page > 1) return LiveRoomPage(emptyList(), false)
        return LiveRoomPage(loadAllRooms(source), false)
    }

    fun getCategories(source: LivePlatformSource): List<LiveCategoryGroup> {
        val rooms = loadAllRooms(source)
        val groups = rooms.map { it.categoryName.ifBlank { "全部" } }.distinct()
        if (groups.isEmpty()) return emptyList()
        return listOf(
            LiveCategoryGroup(
                id = "m3u_groups",
                title = "频道分组",
                children = groups.map { g -> LiveSubCategory(id = g, parentId = "m3u_groups", title = g) },
            ),
        )
    }

    fun getCategoryRooms(source: LivePlatformSource, categoryId: String, page: Int): LiveRoomPage {
        if (page > 1) return LiveRoomPage(emptyList(), false)
        val rooms = loadAllRooms(source).filter {
            categoryId.isBlank() || it.categoryName == categoryId
        }
        return LiveRoomPage(rooms, false)
    }

    fun searchRooms(source: LivePlatformSource, keyword: String, page: Int): LiveRoomPage {
        if (page > 1) return LiveRoomPage(emptyList(), false)
        val kw = keyword.trim().lowercase()
        val rooms = loadAllRooms(source).filter {
            it.title.lowercase().contains(kw) || it.categoryName.lowercase().contains(kw)
        }
        return LiveRoomPage(rooms, false)
    }

    fun resolvePlayback(source: LivePlatformSource, room: LiveRoomItem): LiveResolvedPlayback {
        val actual = if (room.directPlayUrl.isNotBlank()) {
            room
        } else {
            loadAllRooms(source).firstOrNull { it.roomId == room.roomId } ?: room
        }
        val urls = actual.directPlayUrl.split('#').map { it.trim() }.filter { it.isNotEmpty() }
        val lines = urls.mapIndexed { i, u ->
            LivePlayLine(
                name = if (urls.size == 1) "直连源" else "线路 ${i + 1}",
                url = u,
                headers = actual.streamHeaders,
            )
        }
        return LiveResolvedPlayback(
            room = actual,
            qualities = listOf(LiveQualityOption("origin", "原画")),
            activeQualityId = "origin",
            lines = lines,
        )
    }
}
