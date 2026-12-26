package com.github.tvbox.osc.mobile.ext.douyin.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class ShortVideoSourceKind(val code: String, val label: String) {
    JS("js", "JS 平台脚本"),
    JSON("json", "JSON 声明源"),
    PLAYLIST("playlist", "直链视频集"),
    ;

    companion object {
        fun fromCode(raw: String?): ShortVideoSourceKind =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: JS
    }
}

enum class ShortVideoHealthStatus(val code: String, val label: String) {
    UNTESTED("untested", "未检测"),
    HEALTHY("healthy", "正常"),
    FAILED("failed", "异常"),
    ;

    companion object {
        fun fromCode(raw: String?): ShortVideoHealthStatus =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: UNTESTED
    }
}

data class ShortVideoSource(
    val id: String,
    val name: String,
    val kind: ShortVideoSourceKind = ShortVideoSourceKind.JS,
    val scriptOrConfig: String,
    val importUrl: String = "",
    val group: String = "短视频",
    val accentColorHex: String = "#FE2C55",
    val loginUrl: String = "",
    val cookieDomains: List<String> = emptyList(),
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val order: Int = 0,
    val healthStatus: ShortVideoHealthStatus = ShortVideoHealthStatus.UNTESTED,
    val healthLatencyMs: Long = 0L,
    val healthMessage: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("kind", kind.code)
        .put("scriptOrConfig", scriptOrConfig)
        .put("importUrl", importUrl)
        .put("group", group)
        .put("accentColorHex", accentColorHex)
        .put("loginUrl", loginUrl)
        .put("cookieDomains", JSONArray(cookieDomains))
        .put("version", version)
        .put("author", author)
        .put("description", description)
        .put("enabled", enabled)
        .put("order", order)
        .put("healthStatus", healthStatus.code)
        .put("healthLatencyMs", healthLatencyMs)
        .put("healthMessage", healthMessage)

    companion object {
        fun fromJson(obj: JSONObject): ShortVideoSource? {
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            val body = obj.optString("scriptOrConfig")
                .ifBlank { obj.optString("script") }
                .ifBlank { obj.optJSONObject("config")?.toString().orEmpty() }
                .trim()
            if (id.isEmpty() || name.isEmpty() || body.isEmpty()) return null
            val domains = ArrayList<String>()
            obj.optJSONArray("cookieDomains")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val d = arr.optString(i).trim()
                    if (d.isNotEmpty()) domains += d
                }
            }
            return ShortVideoSource(
                id = id,
                name = name,
                kind = ShortVideoSourceKind.fromCode(obj.optString("kind")),
                scriptOrConfig = body,
                importUrl = obj.optString("importUrl"),
                group = obj.optString("group", "短视频").ifBlank { "短视频" },
                accentColorHex = obj.optString("accentColorHex", "#FE2C55").ifBlank { "#FE2C55" },
                loginUrl = obj.optString("loginUrl"),
                cookieDomains = domains,
                version = obj.optString("version", "1.0.0").ifBlank { "1.0.0" },
                author = obj.optString("author"),
                description = obj.optString("description"),
                enabled = obj.optBoolean("enabled", true),
                order = obj.optInt("order", 0),
                healthStatus = ShortVideoHealthStatus.fromCode(obj.optString("healthStatus")),
                healthLatencyMs = obj.optLong("healthLatencyMs", 0L),
                healthMessage = obj.optString("healthMessage"),
            )
        }
    }
}

data class ShortVideoChannel(
    val id: String,
    val title: String,
    val group: String = "",
    val requiresLogin: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("group", group)
        .put("requiresLogin", requiresLogin)

    companion object {
        fun fromJson(obj: JSONObject): ShortVideoChannel? {
            val id = obj.optString("id").trim()
            val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
            if (id.isEmpty() || title.isEmpty()) return null
            return ShortVideoChannel(
                id = id,
                title = title,
                group = obj.optString("group"),
                requiresLogin = obj.optBoolean("requiresLogin", false),
            )
        }
    }
}

data class ShortVideoQuality(
    val id: String,
    val label: String,
    val url: String,
    val backupUrls: List<String> = emptyList(),
    val codec: String = "",
    val bitrate: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val headers: Map<String, String> = emptyMap(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("label", label)
        .put("url", url)
        .put("backupUrls", JSONArray(backupUrls))
        .put("codec", codec)
        .put("bitrate", bitrate)
        .put("width", width)
        .put("height", height)
        .put("headers", JSONObject(headers))

    companion object {
        fun fromJson(obj: JSONObject): ShortVideoQuality? {
            val url = obj.optString("url").trim()
            if (url.isEmpty()) return null
            val id = obj.optString("id").ifBlank { obj.optString("gearName") }.ifBlank { "default" }.trim()
            val label = obj.optString("label").ifBlank { obj.optString("name") }.ifBlank { id }.trim()
            val backups = ArrayList<String>()
            obj.optJSONArray("backupUrls")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i).trim()
                    if (u.isNotEmpty() && u != url) backups += u
                }
            }
            return ShortVideoQuality(
                id = id,
                label = label,
                url = url,
                backupUrls = backups,
                codec = obj.optString("codec"),
                bitrate = obj.optLong("bitrate", 0L),
                width = obj.optInt("width", 0),
                height = obj.optInt("height", 0),
                headers = parseHeaderMap(obj.optJSONObject("headers")),
            )
        }
    }
}

data class ShortVideoAuthor(
    val id: String,
    val secUid: String = "",
    val name: String,
    val avatar: String = "",
    val signature: String = "",
    val uniqueId: String = "",
    val ipLocation: String = "",
    val followerCount: Long = 0L,
    val followingCount: Long = 0L,
    val totalFavorited: Long = 0L,
    val awemeCount: Int = 0,
    val sourceId: String = "",
    val sourceName: String = "",
) {
    val effectiveUid: String get() = secUid.ifBlank { id }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("secUid", secUid)
        .put("name", name)
        .put("avatar", avatar)
        .put("signature", signature)
        .put("uniqueId", uniqueId)
        .put("ipLocation", ipLocation)
        .put("followerCount", followerCount)
        .put("followingCount", followingCount)
        .put("totalFavorited", totalFavorited)
        .put("awemeCount", awemeCount)
        .put("sourceId", sourceId)
        .put("sourceName", sourceName)

    companion object {
        fun fromJson(obj: JSONObject?, defaultSourceId: String = "", defaultSourceName: String = ""): ShortVideoAuthor {
            if (obj == null) {
                return ShortVideoAuthor(
                    id = "",
                    name = "创作者",
                    sourceId = defaultSourceId,
                    sourceName = defaultSourceName,
                )
            }
            val secUid = obj.optString("secUid").ifBlank { obj.optString("sec_uid") }.trim()
            val id = obj.optString("id").ifBlank { obj.optString("uid") }.ifBlank { secUid }.trim()
            val name = obj.optString("name").ifBlank { obj.optString("nickname") }.ifBlank { "创作者" }.trim()
            return ShortVideoAuthor(
                id = id,
                secUid = secUid,
                name = name,
                avatar = obj.optString("avatar").ifBlank { obj.optString("avatarUrl") }.trim(),
                signature = obj.optString("signature").ifBlank { obj.optString("desc") }.trim(),
                uniqueId = obj.optString("uniqueId").ifBlank { obj.optString("unique_id") }.trim(),
                ipLocation = obj.optString("ipLocation").ifBlank { obj.optString("ip_location") }.trim(),
                followerCount = obj.optLong("followerCount", obj.optLong("follower_count", 0L)),
                followingCount = obj.optLong("followingCount", obj.optLong("following_count", 0L)),
                totalFavorited = obj.optLong("totalFavorited", obj.optLong("total_favorited", 0L)),
                awemeCount = obj.optInt("awemeCount", obj.optInt("aweme_count", 0)),
                sourceId = obj.optString("sourceId").ifBlank { defaultSourceId },
                sourceName = obj.optString("sourceName").ifBlank { defaultSourceName },
            )
        }
    }
}

data class ShortVideoItem(
    val sourceId: String,
    val sourceName: String,
    val videoId: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val coverUrl: String = "",
    val dynamicCoverUrl: String = "",
    val durationMs: Long = 0L,
    val createTimeSec: Long = 0L,
    val author: ShortVideoAuthor = ShortVideoAuthor(id = "", name = "创作者"),
    val likeCount: Long = 0L,
    val commentCount: Long = 0L,
    val collectCount: Long = 0L,
    val shareCount: Long = 0L,
    val playUrl: String = "",
    val backupUrls: List<String> = emptyList(),
    val qualities: List<ShortVideoQuality> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val imageUrls: List<String> = emptyList(),
    val bgmTitle: String = "",
    val bgmAuthor: String = "",
    val bgmUrl: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val shareUrl: String = "",
    val watchedAtMs: Long = 0L,
    val resumePositionMs: Long = 0L,
) {
    val uniqueKey: String get() = "$sourceId::$videoId"
    val isImagePost: Boolean get() = imageUrls.isNotEmpty() && playUrl.isBlank() && qualities.isEmpty()
    val isLandscapeVideo: Boolean get() = width > 0 && height > 0 && width > height * 1.12f

    fun allCandidateUrls(preferredQualityId: String = "", preferHevc: Boolean = false): List<Pair<String, Map<String, String>>> {
        val result = ArrayList<Pair<String, Map<String, String>>>()
        val seen = HashSet<String>()
        fun push(u: String, h: Map<String, String>) {
            val trimmed = u.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed)) {
                result += trimmed to (headers + h)
            }
        }

        if (preferredQualityId.isNotBlank()) {
            qualities.firstOrNull { it.id == preferredQualityId }?.let { q ->
                push(q.url, q.headers)
                q.backupUrls.forEach { push(it, q.headers) }
            }
        }

        val sortedQualities = if (preferHevc) {
            qualities.sortedWith(
                compareByDescending<ShortVideoQuality> { it.codec.contains("265") || it.codec.contains("hevc", true) || it.codec.contains("bytevc1", true) }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bitrate },
            )
        } else {
            qualities.sortedWith(
                compareByDescending<ShortVideoQuality> { !it.codec.contains("265") && !it.codec.contains("bytevc1", true) }
                    .thenByDescending { it.height }
                    .thenByDescending { it.bitrate },
            )
        }

        sortedQualities.forEach { q ->
            push(q.url, q.headers)
            q.backupUrls.forEach { push(it, q.headers) }
        }
        push(playUrl, emptyMap())
        backupUrls.forEach { push(it, emptyMap()) }
        return result
    }

    fun toJson(): JSONObject = JSONObject()
        .put("sourceId", sourceId)
        .put("sourceName", sourceName)
        .put("videoId", videoId)
        .put("title", title)
        .put("tags", JSONArray(tags))
        .put("coverUrl", coverUrl)
        .put("dynamicCoverUrl", dynamicCoverUrl)
        .put("durationMs", durationMs)
        .put("createTimeSec", createTimeSec)
        .put("author", author.toJson())
        .put("likeCount", likeCount)
        .put("commentCount", commentCount)
        .put("collectCount", collectCount)
        .put("shareCount", shareCount)
        .put("playUrl", playUrl)
        .put("backupUrls", JSONArray(backupUrls))
        .put("qualities", JSONArray().apply { qualities.forEach { put(it.toJson()) } })
        .put("headers", JSONObject(headers))
        .put("imageUrls", JSONArray(imageUrls))
        .put("bgmTitle", bgmTitle)
        .put("bgmAuthor", bgmAuthor)
        .put("bgmUrl", bgmUrl)
        .put("width", width)
        .put("height", height)
        .put("shareUrl", shareUrl)
        .put("watchedAtMs", watchedAtMs)
        .put("resumePositionMs", resumePositionMs)

    companion object {
        fun fromJson(
            obj: JSONObject,
            defaultSourceId: String,
            defaultSourceName: String,
        ): ShortVideoItem? {
            val vid = obj.optString("videoId")
                .ifBlank { obj.optString("awemeId") }
                .ifBlank { obj.optString("aweme_id") }
                .ifBlank { obj.optString("id") }
                .trim()
            if (vid.isEmpty()) return null

            val srcId = obj.optString("sourceId").ifBlank { defaultSourceId }
            val srcName = obj.optString("sourceName").ifBlank { defaultSourceName }

            val rawTitle = obj.optString("title").ifBlank { obj.optString("desc") }.trim()
            val tags = ArrayList<String>()
            obj.optJSONArray("tags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val t = arr.optString(i).trim().removePrefix("#")
                    if (t.isNotEmpty() && t !in tags) tags += t
                }
            }
            if (tags.isEmpty() && rawTitle.contains("#")) {
                Regex("#([^#\\s@]{1,28})").findAll(rawTitle).forEach { m ->
                    val tag = m.groupValues[1].trim()
                    if (tag.isNotEmpty() && tag !in tags) tags += tag
                }
            }

            val backups = ArrayList<String>()
            obj.optJSONArray("backupUrls")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i).trim()
                    if (u.isNotEmpty()) backups += u
                }
            }

            val qualities = ArrayList<ShortVideoQuality>()
            obj.optJSONArray("qualities")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val qObj = arr.optJSONObject(i) ?: continue
                    ShortVideoQuality.fromJson(qObj)?.let { qualities += it }
                }
            }

            val images = ArrayList<String>()
            obj.optJSONArray("imageUrls")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i).trim()
                    if (u.isNotEmpty()) images += u
                }
            }

            val playUrl = obj.optString("playUrl")
                .ifBlank { obj.optString("videoUrl") }
                .ifBlank { obj.optString("url") }
                .ifBlank { qualities.firstOrNull()?.url.orEmpty() }
                .trim()

            val coverUrl = obj.optString("coverUrl")
                .ifBlank { obj.optString("cover") }
                .ifBlank { images.firstOrNull().orEmpty() }
                .trim()

            val authorObj = obj.optJSONObject("author")
            val author = if (authorObj != null) {
                ShortVideoAuthor.fromJson(authorObj, srcId, srcName)
            } else {
                ShortVideoAuthor(
                    id = obj.optString("authorId"),
                    secUid = obj.optString("authorSecUid"),
                    name = obj.optString("authorName").ifBlank { "创作者" },
                    avatar = obj.optString("authorAvatar"),
                    sourceId = srcId,
                    sourceName = srcName,
                )
            }

            return ShortVideoItem(
                sourceId = srcId,
                sourceName = srcName,
                videoId = vid,
                title = rawTitle,
                tags = tags,
                coverUrl = coverUrl,
                dynamicCoverUrl = obj.optString("dynamicCoverUrl").trim(),
                durationMs = obj.optLong("durationMs", obj.optLong("duration", 0L)),
                createTimeSec = obj.optLong("createTimeSec", obj.optLong("createTime", obj.optLong("create_time", 0L))),
                author = author,
                likeCount = obj.optLong("likeCount", obj.optLong("diggCount", 0L)),
                commentCount = obj.optLong("commentCount", 0L),
                collectCount = obj.optLong("collectCount", 0L),
                shareCount = obj.optLong("shareCount", 0L),
                playUrl = playUrl,
                backupUrls = backups,
                qualities = qualities,
                headers = parseHeaderMap(obj.optJSONObject("headers")),
                imageUrls = images,
                bgmTitle = obj.optString("bgmTitle").trim(),
                bgmAuthor = obj.optString("bgmAuthor").trim(),
                bgmUrl = obj.optString("bgmUrl").trim(),
                width = obj.optInt("width", 0),
                height = obj.optInt("height", 0),
                shareUrl = obj.optString("shareUrl").trim(),
                watchedAtMs = obj.optLong("watchedAtMs", 0L),
                resumePositionMs = obj.optLong("resumePositionMs", 0L),
            )
        }
    }
}

data class ShortVideoPage(
    val items: List<ShortVideoItem>,
    val cursor: String = "",
    val hasMore: Boolean = false,
)

data class ShortVideoComment(
    val id: String,
    val userName: String,
    val userAvatar: String = "",
    val text: String,
    val likeCount: Long = 0L,
    val replyCount: Int = 0,
    val createTimeSec: Long = 0L,
    val ipLabel: String = "",
    val imageUrl: String = "",
    val isHot: Boolean = false,
    val replies: List<ShortVideoComment> = emptyList(),
) {
    companion object {
        fun fromJson(obj: JSONObject): ShortVideoComment? {
            val id = obj.optString("id").ifBlank { obj.optString("cid") }.trim()
            val text = obj.optString("text").ifBlank { obj.optString("content") }.trim()
            val img = obj.optString("imageUrl").ifBlank { obj.optString("stickerUrl") }.trim()
            if (id.isEmpty() && text.isEmpty() && img.isEmpty()) return null
            val subReplies = ArrayList<ShortVideoComment>()
            obj.optJSONArray("replies")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it) }?.let { subReplies += it }
                }
            }
            return ShortVideoComment(
                id = id.ifEmpty { "c_${text.hashCode()}" },
                userName = obj.optString("userName").ifBlank { obj.optString("nickname") }.ifBlank { "用户" },
                userAvatar = obj.optString("userAvatar").ifBlank { obj.optString("avatar") },
                text = text,
                likeCount = obj.optLong("likeCount", obj.optLong("diggCount", 0L)),
                replyCount = obj.optInt("replyCount", obj.optInt("reply_comment_total", subReplies.size)),
                createTimeSec = obj.optLong("createTimeSec", obj.optLong("createTime", 0L)),
                ipLabel = obj.optString("ipLabel").ifBlank { obj.optString("ip_label") },
                imageUrl = img,
                isHot = obj.optBoolean("isHot", false),
                replies = subReplies,
            )
        }
    }
}

data class ShortVideoCommentPage(
    val comments: List<ShortVideoComment>,
    val cursor: String = "",
    val hasMore: Boolean = false,
    val total: Long = 0L,
)

data class ShortVideoHotTopic(
    val id: String,
    val word: String,
    val hotValue: Long = 0L,
    val label: String = "",
    val position: Int = 0,
    val coverUrl: String = "",
    val videoId: String = "",
    val sourceId: String = "",
) {
    companion object {
        fun fromJson(obj: JSONObject, sourceId: String = ""): ShortVideoHotTopic? {
            val word = obj.optString("word").ifBlank { obj.optString("title") }.trim()
            if (word.isEmpty()) return null
            return ShortVideoHotTopic(
                id = obj.optString("id").ifBlank { obj.optString("sentenceId") }.ifBlank { word },
                word = word,
                hotValue = obj.optLong("hotValue", obj.optLong("hot_value", 0L)),
                label = obj.optString("label"),
                position = obj.optInt("position", 0),
                coverUrl = obj.optString("coverUrl"),
                videoId = obj.optString("videoId").ifBlank { obj.optString("groupId") },
                sourceId = sourceId,
            )
        }
    }
}

data class ShortVideoAuthorProfile(
    val author: ShortVideoAuthor,
    val page: ShortVideoPage,
)

data class ShortVideoAccount(
    val sourceId: String,
    val cookie: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val userId: String = "",
    /** 固定常量 0L 作为空态默认值，避免重组循环 */
    val updatedAt: Long = 0L,
) {
    val isLoggedIn: Boolean get() = cookie.isNotBlank()

    fun toJson(): JSONObject = JSONObject()
        .put("sourceId", sourceId)
        .put("cookie", cookie)
        .put("nickname", nickname)
        .put("avatarUrl", avatarUrl)
        .put("userId", userId)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(obj: JSONObject): ShortVideoAccount? {
            val sid = obj.optString("sourceId").trim()
            if (sid.isEmpty()) return null
            return ShortVideoAccount(
                sourceId = sid,
                cookie = obj.optString("cookie").trim(),
                nickname = obj.optString("nickname").trim(),
                avatarUrl = obj.optString("avatarUrl").trim(),
                userId = obj.optString("userId").trim(),
                updatedAt = obj.optLong("updatedAt", 0L),
            )
        }
    }
}

/**
 * scaleMode:
 * - 0: 智能短视频模式（竖屏视频居中裁剪铺满全屏，横屏视频等比适应居中不裁字幕）
 * - 1: 始终等比适应屏幕
 * - 2: 始终居中裁剪铺满
 */
data class ShortVideoPlayerConfig(
    val decoderMode: Int = 1,
    val scaleMode: Int = 0,
    val autoPlayNext: Boolean = false,
    val defaultSpeed: Float = 1.0f,
    val longPressSpeed: Float = 2.0f,
    val preloadNeighbors: Boolean = true,
    val preferHevc: Boolean = false,
    val showBottomProgress: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("decoderMode", decoderMode)
        .put("scaleMode", scaleMode)
        .put("autoPlayNext", autoPlayNext)
        .put("defaultSpeed", defaultSpeed.toDouble())
        .put("longPressSpeed", longPressSpeed.toDouble())
        .put("preloadNeighbors", preloadNeighbors)
        .put("preferHevc", preferHevc)
        .put("showBottomProgress", showBottomProgress)

    companion object {
        fun fromJson(obj: JSONObject?): ShortVideoPlayerConfig {
            if (obj == null) return ShortVideoPlayerConfig()
            return ShortVideoPlayerConfig(
                decoderMode = obj.optInt("decoderMode", 1).coerceIn(0, 4),
                scaleMode = obj.optInt("scaleMode", 0).coerceIn(0, 2),
                autoPlayNext = obj.optBoolean("autoPlayNext", false),
                defaultSpeed = obj.optDouble("defaultSpeed", 1.0).toFloat().coerceIn(0.5f, 3.0f),
                longPressSpeed = obj.optDouble("longPressSpeed", 2.0).toFloat().coerceIn(1.25f, 3.5f),
                preloadNeighbors = obj.optBoolean("preloadNeighbors", true),
                preferHevc = obj.optBoolean("preferHevc", false),
                showBottomProgress = obj.optBoolean("showBottomProgress", true),
            )
        }
    }
}

data class SecondaryFeedQueue(
    val title: String,
    val items: List<ShortVideoItem>,
    val initialIndex: Int = 0,
    val cursor: String = "",
    val hasMore: Boolean = false,
    val loadMoreLoader: (suspend (cursor: String) -> ShortVideoPage)? = null,
)

fun parseHeaderMap(obj: JSONObject?): Map<String, String> {
    if (obj == null) return emptyMap()
    val map = LinkedHashMap<String, String>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next().trim()
        val v = obj.optString(k).trim()
        if (k.isNotEmpty() && v.isNotEmpty()) {
            map[k] = v
        }
    }
    return map
}

fun formatCompactCount(count: Long): String {
    if (count <= 0L) return "0"
    return when {
        count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
        count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
        else -> count.toString()
    }
}

fun formatDurationClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

fun formatRelativePublishTime(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    val normalizedSec = if (epochSec > 10_000_000_000L) epochSec / 1000L else epochSec
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - normalizedSec).coerceAtLeast(0L)
    return when {
        diff < 60L -> "刚刚"
        diff < 3600L -> "${diff / 60L}分钟前"
        diff < 86400L -> "${diff / 3600L}小时前"
        diff < 86400L * 30L -> "${diff / 86400L}天前"
        else -> {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
            sdf.format(java.util.Date(normalizedSec * 1000L))
        }
    }
}
