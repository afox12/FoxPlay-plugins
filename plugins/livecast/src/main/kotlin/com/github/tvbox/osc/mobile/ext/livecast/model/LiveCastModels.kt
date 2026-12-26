package com.github.tvbox.osc.mobile.ext.livecast.model

import org.json.JSONArray
import org.json.JSONObject

enum class LiveSourceKind(val label: String) {
    JS("JS平台插件"),
    JSON_API("JSON直播源"),
    M3U("M3U/直链订阅"),
    ;

    companion object {
        fun fromName(raw: String): LiveSourceKind =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: JS
    }
}

data class LivePlatformSource(
    val id: String,
    val name: String,
    val group: String = "综合直播",
    val kind: LiveSourceKind = LiveSourceKind.JS,
    val enabled: Boolean = true,
    val priority: Int = 0,
    val badgeColorHex: String = "",
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val importUrl: String = "",
    val homepage: String = "",
    val loginUrl: String = "",
    val cookieDomains: List<String> = emptyList(),
    val scriptOrConfig: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val lastCheckOk: Boolean? = null,
    val lastLatencyMs: Long = 0L,
    val lastError: String = "",
) {
    val supportsLogin: Boolean
        get() = loginUrl.isNotBlank() || cookieDomains.isNotEmpty()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("group", group)
        .put("kind", kind.name)
        .put("enabled", enabled)
        .put("priority", priority)
        .put("badgeColorHex", badgeColorHex)
        .put("version", version)
        .put("author", author)
        .put("description", description)
        .put("importUrl", importUrl)
        .put("homepage", homepage)
        .put("loginUrl", loginUrl)
        .put("cookieDomains", JSONArray(cookieDomains))
        .put("scriptOrConfig", scriptOrConfig)
        .put("updatedAt", updatedAt)
        .apply {
            if (lastCheckOk != null) put("lastCheckOk", lastCheckOk)
            put("lastLatencyMs", lastLatencyMs)
            put("lastError", lastError)
        }

    companion object {
        fun fromJson(obj: JSONObject): LivePlatformSource? {
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val domains = ArrayList<String>()
            obj.optJSONArray("cookieDomains")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val d = arr.optString(i).trim()
                    if (d.isNotEmpty()) domains += d
                }
            }
            val kindRaw = obj.optString("kind").ifBlank {
                when {
                    obj.has("script") || obj.optString("scriptOrConfig").contains("module.exports") -> "JS"
                    obj.has("m3u") -> "M3U"
                    else -> "JSON_API"
                }
            }
            val scriptOrConfig = obj.optString("scriptOrConfig")
                .ifBlank { obj.optString("script") }
                .ifBlank { obj.optString("code") }
                .ifBlank { obj.optJSONObject("config")?.toString().orEmpty() }
                .ifBlank { obj.optString("m3u") }
            val checkVal = if (obj.has("lastCheckOk") && !obj.isNull("lastCheckOk")) {
                obj.optBoolean("lastCheckOk")
            } else {
                null
            }
            return LivePlatformSource(
                id = id,
                name = name,
                group = obj.optString("group", "综合直播").ifBlank { "综合直播" },
                kind = LiveSourceKind.fromName(kindRaw),
                enabled = obj.optBoolean("enabled", true),
                priority = obj.optInt("priority", 0),
                badgeColorHex = obj.optString("badgeColorHex").ifBlank { obj.optString("color") },
                version = obj.optString("version", "1.0.0").ifBlank { "1.0.0" },
                author = obj.optString("author"),
                description = obj.optString("description"),
                importUrl = obj.optString("importUrl"),
                homepage = obj.optString("homepage"),
                loginUrl = obj.optString("loginUrl"),
                cookieDomains = domains,
                scriptOrConfig = scriptOrConfig,
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                lastCheckOk = checkVal,
                lastLatencyMs = obj.optLong("lastLatencyMs", 0L),
                lastError = obj.optString("lastError"),
            )
        }
    }
}

data class LivePlatformAccount(
    val sourceId: String,
    val cookie: String = "",
    val nickname: String = "",
    val extraHeaders: Map<String, String> = emptyMap(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val isLoggedIn: Boolean get() = cookie.isNotBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("sourceId", sourceId)
        .put("cookie", cookie)
        .put("nickname", nickname)
        .put("extraHeaders", JSONObject(extraHeaders))
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(obj: JSONObject): LivePlatformAccount? {
            val sourceId = obj.optString("sourceId").trim()
            if (sourceId.isEmpty()) return null
            val headers = LinkedHashMap<String, String>()
            obj.optJSONObject("extraHeaders")?.let { h ->
                val keys = h.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = h.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) headers[k] = v
                }
            }
            return LivePlatformAccount(
                sourceId = sourceId,
                cookie = obj.optString("cookie"),
                nickname = obj.optString("nickname"),
                extraHeaders = headers,
                updatedAt = obj.optLong("updatedAt", 0L),
            )
        }
    }
}

data class LiveSubCategory(
    val id: String,
    val parentId: String = "",
    val title: String,
    val coverUrl: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("parentId", parentId)
        .put("title", title)
        .put("coverUrl", coverUrl)

    companion object {
        fun fromJson(obj: JSONObject): LiveSubCategory? {
            val id = obj.optString("id").trim()
            val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
            if (id.isEmpty() || title.isEmpty()) return null
            return LiveSubCategory(
                id = id,
                parentId = obj.optString("parentId"),
                title = title,
                coverUrl = obj.optString("coverUrl").ifBlank { obj.optString("pic") },
            )
        }
    }
}

data class LiveCategoryGroup(
    val id: String,
    val title: String,
    val children: List<LiveSubCategory> = emptyList(),
)

data class LiveRoomItem(
    val sourceId: String,
    val sourceName: String,
    val roomId: String,
    val title: String,
    val streamerName: String = "",
    val streamerAvatar: String = "",
    val coverUrl: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
    val categoryName: String = "",
    val onlineCount: Long = 0L,
    val onlineCountText: String = "",
    val isLive: Boolean = true,
    val announcement: String = "",
    val directPlayUrl: String = "",
    val streamHeaders: Map<String, String> = emptyMap(),
    val pinned: Boolean = false,
    val followedAt: Long = 0L,
    val lastWatchedAt: Long = 0L,
) {
    val roomKey: String get() = "$sourceId::$roomId"

    val displayOnline: String
        get() = when {
            onlineCountText.isNotBlank() -> onlineCountText
            onlineCount >= 10_000L -> String.format(java.util.Locale.US, "%.1f万", onlineCount / 10_000.0)
            onlineCount > 0L -> onlineCount.toString()
            else -> ""
        }

    fun toJson(): JSONObject = JSONObject()
        .put("sourceId", sourceId)
        .put("sourceName", sourceName)
        .put("roomId", roomId)
        .put("title", title)
        .put("streamerName", streamerName)
        .put("streamerAvatar", streamerAvatar)
        .put("coverUrl", coverUrl)
        .put("coverHeaders", JSONObject(coverHeaders))
        .put("categoryName", categoryName)
        .put("onlineCount", onlineCount)
        .put("onlineCountText", onlineCountText)
        .put("isLive", isLive)
        .put("announcement", announcement)
        .put("directPlayUrl", directPlayUrl)
        .put("streamHeaders", JSONObject(streamHeaders))
        .put("pinned", pinned)
        .put("followedAt", followedAt)
        .put("lastWatchedAt", lastWatchedAt)

    companion object {
        fun parseHeaderMap(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
            return map
        }

        fun parseOnlineCount(raw: Any?): Pair<Long, String> {
            if (raw == null) return 0L to ""
            val str = raw.toString().trim()
            if (str.isEmpty() || str == "null") return 0L to ""
            str.toLongOrNull()?.let { n ->
                return n to ""
            }
            val wanMatch = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*[万wW]").find(str)
            if (wanMatch != null) {
                val v = (wanMatch.groupValues[1].toDoubleOrNull() ?: 0.0) * 10_000.0
                return v.toLong() to str
            }
            val yiMatch = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*亿").find(str)
            if (yiMatch != null) {
                val v = (yiMatch.groupValues[1].toDoubleOrNull() ?: 0.0) * 100_000_000.0
                return v.toLong() to str
            }
            val digits = Regex("[0-9]+").find(str)?.value?.toLongOrNull() ?: 0L
            return digits to str
        }

        fun fromJson(obj: JSONObject, fallbackSourceId: String = "", fallbackSourceName: String = ""): LiveRoomItem? {
            val sourceId = obj.optString("sourceId").ifBlank { fallbackSourceId }.trim()
            val roomId = obj.optString("roomId").ifBlank { obj.optString("id") }.trim()
            if (sourceId.isEmpty() || roomId.isEmpty()) return null
            val title = obj.optString("title")
                .ifBlank { obj.optString("roomName") }
                .ifBlank { obj.optString("name") }
                .ifBlank { "直播间 $roomId" }
                .trim()
            val streamer = obj.optString("streamerName")
                .ifBlank { obj.optString("anchor") }
                .ifBlank { obj.optString("userName") }
                .ifBlank { obj.optString("uname") }
                .trim()
            val (parsedNum, parsedTxt) = parseOnlineCount(
                if (obj.has("onlineCountText") && obj.optString("onlineCountText").isNotBlank()) {
                    obj.optString("onlineCountText")
                } else {
                    obj.opt("online") ?: obj.opt("onlineCount")
                },
            )
            val explicitCount = obj.optLong("onlineCount", parsedNum)
            return LiveRoomItem(
                sourceId = sourceId,
                sourceName = obj.optString("sourceName").ifBlank { fallbackSourceName }.ifBlank { sourceId },
                roomId = roomId,
                title = title,
                streamerName = streamer,
                streamerAvatar = obj.optString("streamerAvatar").ifBlank { obj.optString("avatar") },
                coverUrl = obj.optString("coverUrl").ifBlank { obj.optString("cover") }.ifBlank { obj.optString("pic") },
                coverHeaders = parseHeaderMap(obj.optJSONObject("coverHeaders")),
                categoryName = obj.optString("categoryName").ifBlank { obj.optString("category") },
                onlineCount = explicitCount,
                onlineCountText = obj.optString("onlineCountText").ifBlank { parsedTxt },
                isLive = obj.optBoolean("isLive", true),
                announcement = obj.optString("announcement").ifBlank { obj.optString("intro") },
                directPlayUrl = obj.optString("directPlayUrl").ifBlank { obj.optString("playUrl") },
                streamHeaders = parseHeaderMap(obj.optJSONObject("streamHeaders") ?: obj.optJSONObject("headers")),
                pinned = obj.optBoolean("pinned", false),
                followedAt = obj.optLong("followedAt", 0L),
                lastWatchedAt = obj.optLong("lastWatchedAt", 0L),
            )
        }
    }
}

data class LiveRoomPage(
    val rooms: List<LiveRoomItem>,
    val hasMore: Boolean,
)

data class LiveQualityOption(
    val id: String,
    val label: String,
    val sortOrder: Int = 0,
)

data class LivePlayLine(
    val name: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val formatHint: String = "",
)

data class LiveResolvedPlayback(
    val room: LiveRoomItem,
    val qualities: List<LiveQualityOption>,
    val activeQualityId: String,
    val lines: List<LivePlayLine>,
    val danmakuWsUrl: String = "",
    val danmakuHeartbeat: String = "",
    val danmakuExtra: Map<String, String> = emptyMap(),
)

data class LiveDanmakuMessage(
    val id: Long,
    val user: String = "",
    val text: String,
    val color: Int = 0xFFFFFF,
    val mode: Int = 1,
    val badge: String = "",
    val isSystem: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class LivePlayerConfig(
    /** 0=默认等比适应屏幕(保持长宽比贴边), 1=16:9, 2=4:3, 3=填充拉伸, 4=原始尺寸, 5=居中裁剪 */
    val scaleMode: Int = 0,
    /** 0=跟随宿主默认, 1=Media3(EXO), 2=IJK硬解, 3=IJK软解, 4=MPV内核 */
    val decoderMode: Int = 0,
    val danmakuEnabled: Boolean = true,
    /** 0.25f, 0.5f, 0.75f, 1.0f */
    val danmakuAreaFraction: Float = 0.5f,
    val danmakuAlpha: Float = 0.88f,
    val danmakuScale: Float = 1.0f,
    val danmakuSpeed: Float = 1.0f,
    val preferHighestQuality: Boolean = true,
    val autoSwitchLineOnStall: Boolean = true,
    val stallTimeoutSec: Int = 12,
    val backgroundAudioPlay: Boolean = false,
    val autoMiniWindowOnBack: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("scaleMode", scaleMode)
        .put("decoderMode", decoderMode)
        .put("danmakuEnabled", danmakuEnabled)
        .put("danmakuAreaFraction", danmakuAreaFraction.toDouble())
        .put("danmakuAlpha", danmakuAlpha.toDouble())
        .put("danmakuScale", danmakuScale.toDouble())
        .put("danmakuSpeed", danmakuSpeed.toDouble())
        .put("preferHighestQuality", preferHighestQuality)
        .put("autoSwitchLineOnStall", autoSwitchLineOnStall)
        .put("stallTimeoutSec", stallTimeoutSec)
        .put("backgroundAudioPlay", backgroundAudioPlay)
        .put("autoMiniWindowOnBack", autoMiniWindowOnBack)

    companion object {
        fun fromJson(obj: JSONObject): LivePlayerConfig = LivePlayerConfig(
            scaleMode = obj.optInt("scaleMode", 0).coerceIn(0, 5),
            decoderMode = obj.optInt("decoderMode", 0).coerceIn(0, 4),
            danmakuEnabled = obj.optBoolean("danmakuEnabled", true),
            danmakuAreaFraction = obj.optDouble("danmakuAreaFraction", 0.5).toFloat().coerceIn(0.2f, 1.0f),
            danmakuAlpha = obj.optDouble("danmakuAlpha", 0.88).toFloat().coerceIn(0.15f, 1.0f),
            danmakuScale = obj.optDouble("danmakuScale", 1.0).toFloat().coerceIn(0.6f, 1.8f),
            danmakuSpeed = obj.optDouble("danmakuSpeed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            preferHighestQuality = obj.optBoolean("preferHighestQuality", true),
            autoSwitchLineOnStall = obj.optBoolean("autoSwitchLineOnStall", true),
            stallTimeoutSec = obj.optInt("stallTimeoutSec", 12).coerceIn(5, 30),
            backgroundAudioPlay = obj.optBoolean("backgroundAudioPlay", false),
            autoMiniWindowOnBack = obj.optBoolean("autoMiniWindowOnBack", false),
        )
    }
}
