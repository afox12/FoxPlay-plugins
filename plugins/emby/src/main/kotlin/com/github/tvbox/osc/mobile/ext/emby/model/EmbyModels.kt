package com.github.tvbox.osc.mobile.ext.emby.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** 媒体服务器类型：Emby 与 Jellyfin 共享 MediaBrowser 协议族，但在前缀路径、QuickConnect 与部分接口上存在差异 */
enum class MediaServerKind(val label: String, val badgeText: String) {
    EMBY("Emby", "EMBY"),
    JELLYFIN("Jellyfin", "JELLYFIN"),
    ;

    companion object {
        fun fromName(value: String?): MediaServerKind =
            entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: EMBY
    }
}

enum class EmbyAuthMode(val label: String) {
    PASSWORD("账号密码"),
    QUICK_CONNECT("Quick Connect"),
    API_KEY("API Key / Token"),
    ;

    companion object {
        fun fromName(value: String?): EmbyAuthMode =
            entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: PASSWORD
    }
}

enum class EmbyTranscodeProfile(
    val id: String,
    val label: String,
    val shortLabel: String,
    val maxBitrateBps: Int,
    val maxHeight: Int,
) {
    DIRECT("direct", "原画直连 (Direct)", "原画直连", 0, 0),
    FHD_20M("1080p_20m", "转码 · 1080P 20Mbps", "1080P 20M", 20_000_000, 1080),
    HD_8M("720p_8m", "转码 · 720P 8Mbps", "720P 8M", 8_000_000, 720),
    SD_3M("480p_3m", "转码 · 480P 3Mbps", "480P 3M", 3_000_000, 480),
    ;

    companion object {
        fun fromId(value: String?): EmbyTranscodeProfile =
            entries.firstOrNull { it.id.equals(value?.trim(), ignoreCase = true) } ?: DIRECT
    }
}

/** 单个 Emby / Jellyfin 服务器连接与账号配置 */
data class EmbyServerAccount(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val name: String = "",
    val kind: MediaServerKind = MediaServerKind.EMBY,
    val baseUrl: String = "",
    /** 可选独立推流/CDN线路地址（留空则使用 baseUrl） */
    val playbackBaseUrl: String = "",
    val username: String = "",
    val userId: String = "",
    val accessToken: String = "",
    val authMode: EmbyAuthMode = EmbyAuthMode.PASSWORD,
    val deviceId: String = UUID.randomUUID().toString().replace("-", ""),
    val remoteServerId: String = "",
    val serverVersion: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
    /** 是否同时挂载到宿主首页站源选择器与全局多源搜索 */
    val exposeAsGlobalSource: Boolean = true,
    val defaultProfile: EmbyTranscodeProfile = EmbyTranscodeProfile.DIRECT,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val isAuthenticated: Boolean
        get() = baseUrl.isNotBlank() && accessToken.isNotBlank() && userId.isNotBlank()

    val sourceKey: String
        get() = "emby_$id"

    val displayName: String
        get() = name.ifBlank {
            baseUrl.removePrefix("https://").removePrefix("http://").substringBefore('/')
                .ifBlank { kind.label }
        }

    val effectivePlaybackBaseUrl: String
        get() = playbackBaseUrl.trim().trimEnd('/').ifBlank { baseUrl.trim().trimEnd('/') }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("kind", kind.name)
        put("baseUrl", baseUrl)
        put("playbackBaseUrl", playbackBaseUrl)
        put("username", username)
        put("userId", userId)
        put("accessToken", accessToken)
        put("authMode", authMode.name)
        put("deviceId", deviceId)
        put("remoteServerId", remoteServerId)
        put("serverVersion", serverVersion)
        put("exposeAsGlobalSource", exposeAsGlobalSource)
        put("defaultProfile", defaultProfile.id)
        put("enabled", enabled)
        put("updatedAt", updatedAt)
        val headersObj = JSONObject()
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) headersObj.put(k, v) }
        put("customHeaders", headersObj)
    }

    companion object {
        fun fromJson(obj: JSONObject): EmbyServerAccount {
            val headers = LinkedHashMap<String, String>()
            val headersObj = obj.optJSONObject("customHeaders")
            headersObj?.keys()?.forEach { key ->
                val v = headersObj.optString(key).trim()
                if (key.isNotBlank() && v.isNotBlank()) headers[key] = v
            }
            return EmbyServerAccount(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) },
                name = obj.optString("name"),
                kind = MediaServerKind.fromName(obj.optString("kind")),
                baseUrl = normalizeServerUrl(obj.optString("baseUrl")),
                playbackBaseUrl = obj.optString("playbackBaseUrl").trim().let {
                    if (it.isBlank()) "" else normalizeServerUrl(it)
                },
                username = obj.optString("username"),
                userId = obj.optString("userId"),
                accessToken = obj.optString("accessToken"),
                authMode = EmbyAuthMode.fromName(obj.optString("authMode")),
                deviceId = obj.optString("deviceId").ifBlank { UUID.randomUUID().toString().replace("-", "") },
                remoteServerId = obj.optString("remoteServerId"),
                serverVersion = obj.optString("serverVersion"),
                customHeaders = headers,
                exposeAsGlobalSource = obj.optBoolean("exposeAsGlobalSource", true),
                defaultProfile = EmbyTranscodeProfile.fromId(obj.optString("defaultProfile")),
                enabled = obj.optBoolean("enabled", true),
                updatedAt = obj.optLong("updatedAt", 0L),
            )
        }
    }
}

data class EmbyPreferencesState(
    val showNavTab: Boolean = true,
    val openAtStartup: Boolean = false,
    val activeServerId: String = "",
    /** 点击海报卡片时直接进入全屏播放详情页（false 则先打开媒体库富详情面板） */
    val directPlayOnTap: Boolean = false,
    /** 播放过程中实时回传进度与完播状态到 Emby / Jellyfin 服务端 */
    val syncWatchProgress: Boolean = true,
    /** 将当前激活的 Emby / Jellyfin 服务器作为 TMDB 详情页优先播放站源 */
    val preferGlobalPlaySource: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("showNavTab", showNavTab)
        put("openAtStartup", openAtStartup)
        put("activeServerId", activeServerId)
        put("directPlayOnTap", directPlayOnTap)
        put("syncWatchProgress", syncWatchProgress)
        put("preferGlobalPlaySource", preferGlobalPlaySource)
    }

    companion object {
        fun fromJson(obj: JSONObject): EmbyPreferencesState = EmbyPreferencesState(
            showNavTab = obj.optBoolean("showNavTab", true),
            openAtStartup = obj.optBoolean("openAtStartup", false),
            activeServerId = obj.optString("activeServerId"),
            directPlayOnTap = obj.optBoolean("directPlayOnTap", false),
            syncWatchProgress = obj.optBoolean("syncWatchProgress", true),
            preferGlobalPlaySource = obj.optBoolean("preferGlobalPlaySource", false),
        )
    }
}

/** 探测到的公开服务器信息（/System/Info/Public） */
data class EmbyServerProbeResult(
    val canonicalBaseUrl: String,
    val serverName: String,
    val version: String,
    val serverId: String,
    val kind: MediaServerKind,
    val quickConnectEnabled: Boolean = false,
    val latencyMs: Long = 0L,
)

/** Jellyfin Quick Connect 会话 */
data class QuickConnectSession(
    val code: String,
    val secret: String,
    val authenticated: Boolean = false,
)

/** 用户媒体库视图（/Users/{userId}/Views） */
data class EmbyLibraryView(
    val id: String,
    val name: String,
    val collectionType: String, // movies, tvshows, musicvideos, boxsets, playlists, homevideos, mixed
    val primaryImageTag: String = "",
    val backdropImageTag: String = "",
) {
    val defaultIncludeItemTypes: String
        get() = when (collectionType.lowercase(Locale.ROOT)) {
            "movies" -> "Movie"
            "tvshows" -> "Series"
            "boxsets" -> "BoxSet"
            "musicvideos" -> "MusicVideo,Video"
            "playlists" -> "Playlist"
            "homevideos" -> "Video,Movie"
            else -> "Movie,Series,Video,BoxSet"
        }
}

/** 音视频与字幕轨道元数据 */
data class EmbyMediaStream(
    val index: Int,
    val type: String, // Video | Audio | Subtitle
    val codec: String = "",
    val language: String = "",
    val displayTitle: String = "",
    val title: String = "",
    val profile: String = "",
    val videoRange: String = "",
    val videoRangeType: String = "",
    val videoDoViTitle: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val channels: Int = 0,
    val channelLayout: String = "",
    val bitRate: Long = 0L,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isExternal: Boolean = false,
    val deliveryUrl: String = "",
    val isTextSubtitleStream: Boolean = false,
) {
    val isEmbeddedImageCodec: Boolean
        get() = codec.lowercase(Locale.ROOT) in setOf("mjpeg", "png", "bmp", "webp", "gif")

    val resolutionBadge: String
        get() = when {
            width >= 3800 || height >= 2000 -> "4K"
            width >= 2500 || height >= 1400 -> "2K"
            width >= 1900 || height >= 1000 -> "1080P"
            width >= 1200 || height >= 700 -> "720P"
            height > 0 -> "${height}P"
            else -> ""
        }

    val hdrBadge: String
        get() {
            val combined = "$videoDoViTitle $videoRangeType $videoRange $displayTitle $profile".uppercase(Locale.ROOT)
            return when {
                combined.contains("DOVI") || combined.contains("DOLBY VISION") || combined.contains("DVHE") -> "Dolby Vision"
                combined.contains("HDR10+") || combined.contains("HDR10PLUS") -> "HDR10+"
                combined.contains("HDR10") || (combined.contains("HDR") && !combined.contains("SDR")) -> "HDR10"
                combined.contains("HLG") -> "HLG"
                else -> ""
            }
        }

    val codecBadge: String
        get() = when (codec.lowercase(Locale.ROOT)) {
            "hevc", "h265" -> "HEVC"
            "h264", "avc" -> "H.264"
            "av1" -> "AV1"
            "vp9" -> "VP9"
            "truehd" -> if (displayTitle.contains("Atmos", ignoreCase = true) || profile.contains("Atmos", ignoreCase = true)) "TrueHD Atmos" else "TrueHD"
            "eac3" -> if (displayTitle.contains("Atmos", ignoreCase = true) || profile.contains("Atmos", ignoreCase = true)) "DD+ Atmos" else "EAC3"
            "ac3" -> "AC3"
            "dts", "dca" -> if (profile.contains("MA", ignoreCase = true) || displayTitle.contains("DTS-HD", ignoreCase = true)) "DTS-HD" else "DTS"
            "flac" -> "FLAC"
            "aac" -> "AAC"
            "opus" -> "OPUS"
            "ass", "ssa" -> "ASS"
            "subrip", "srt" -> "SRT"
            "vtt", "webvtt" -> "VTT"
            "pgssub", "pgs" -> "PGS"
            else -> codec.uppercase(Locale.ROOT)
        }

    val readableSubtitleLabel: String
        get() {
            val langText = when (language.lowercase(Locale.ROOT)) {
                "chi", "zho", "zh", "zh-cn", "chs", "cn" -> "简中"
                "zh-tw", "zh-hk", "cht", "tc" -> "繁中"
                "eng", "en" -> "英语"
                "jpn", "ja" -> "日语"
                "kor", "ko" -> "韩语"
                else -> language.uppercase(Locale.ROOT)
            }
            val base = displayTitle.ifBlank {
                listOf(title, langText, codecBadge).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            }.ifBlank { "字幕 #$index" }
            val tags = buildList {
                if (isExternal && !base.contains("外挂") && !base.contains("External", ignoreCase = true)) add("外挂")
                if (isForced && !base.contains("强制") && !base.contains("Forced", ignoreCase = true)) add("强制")
            }
            return if (tags.isEmpty()) base else "$base (${tags.joinToString("/")})"
        }
}

/** 单个媒体文件源（支持同一电影下的多版本：如 4K DoVi 版 / 1080P 蓝光版） */
data class EmbyMediaSource(
    val id: String,
    val name: String = "",
    val path: String = "",
    val protocol: String = "File",
    val container: String = "",
    val sizeBytes: Long = 0L,
    val bitrate: Long = 0L,
    val runTimeTicks: Long = 0L,
    val supportsDirectPlay: Boolean = true,
    val supportsDirectStream: Boolean = true,
    val supportsTranscoding: Boolean = true,
    val directStreamUrl: String = "",
    val transcodingUrl: String = "",
    val eTag: String = "",
    val playSessionId: String = "",
    val streams: List<EmbyMediaStream> = emptyList(),
) {
    val videoStream: EmbyMediaStream?
        get() {
            val videos = streams.filter { it.type.equals("Video", ignoreCase = true) }
            return videos.firstOrNull { !it.isEmbeddedImageCodec } ?: videos.firstOrNull()
        }

    /** 兼容 STRM / 302 网盘直链未探测出 VideoRangeType 时从文件名/路径推断杜比视界与 HDR 规格 */
    val effectiveHdrBadge: String
        get() {
            val fromStream = videoStream?.hdrBadge.orEmpty()
            if (fromStream.isNotBlank()) return fromStream
            return inferHdrBadgeFromFilename("$name $path")
        }

    val audioStreams: List<EmbyMediaStream>
        get() = streams.filter { it.type.equals("Audio", ignoreCase = true) }

    val subtitleStreams: List<EmbyMediaStream>
        get() = streams.filter { it.type.equals("Subtitle", ignoreCase = true) }

    val sizeText: String
        get() = formatBytes(sizeBytes)

    val bitrateText: String
        get() = if (bitrate > 0) String.format(Locale.US, "%.1f Mbps", bitrate / 1_000_000.0) else ""

    val techBadges: List<String>
        get() = buildList {
            val hdr = effectiveHdrBadge
            videoStream?.let { v ->
                if (v.resolutionBadge.isNotBlank()) add(v.resolutionBadge)
                if (hdr.isNotBlank()) add(hdr)
                if (v.codecBadge.isNotBlank()) add(v.codecBadge)
            } ?: run {
                if (hdr.isNotBlank()) add(hdr)
            }
            audioStreams.firstOrNull()?.let { a ->
                val ch = when (a.channels) {
                    8 -> "7.1"
                    6 -> "5.1"
                    2 -> "2.0"
                    else -> ""
                }
                val label = listOf(a.codecBadge, ch).filter { it.isNotBlank() }.joinToString(" ")
                if (label.isNotBlank()) add(label)
            }
            if (container.isNotBlank()) add(container.uppercase(Locale.ROOT))
            if (sizeText.isNotBlank()) add(sizeText)
            val extSubs = subtitleStreams.count { it.isExternal }
            if (extSubs > 0) add("外挂字幕×$extSubs")
        }

    val versionTitle: String
        get() {
            val cleanName = name.trim()
            val v = videoStream
            val hdr = effectiveHdrBadge
            val spec = listOfNotNull(
                v?.resolutionBadge?.takeIf { it.isNotBlank() },
                hdr.takeIf { it.isNotBlank() },
                v?.codecBadge?.takeIf { it.isNotBlank() },
            ).joinToString(" ")
            return when {
                cleanName.isNotBlank() && spec.isNotBlank() &&
                    (!cleanName.contains(v?.resolutionBadge.orEmpty(), ignoreCase = true) ||
                        (hdr.isNotBlank() && !cleanName.contains(hdr, ignoreCase = true))) ->
                    "$cleanName ($spec)"
                cleanName.isNotBlank() -> cleanName
                spec.isNotBlank() -> spec
                else -> "默认版本"
            }
        }
}

data class EmbyPerson(
    val id: String,
    val name: String,
    val role: String = "",
    val type: String = "Actor", // Actor | Director | Writer
    val primaryImageTag: String = "",
)

/** Emby / Jellyfin 统一媒体条目模型（Movie / Series / Season / Episode / BoxSet / Video） */
data class EmbyMediaItem(
    val id: String,
    val serverId: String,
    val name: String,
    val originalTitle: String = "",
    val type: String = "Movie",
    val seriesId: String = "",
    val seriesName: String = "",
    val seasonId: String = "",
    val seasonName: String = "",
    val parentIndexNumber: Int? = null, // 季号
    val indexNumber: Int? = null, // 集号
    val productionYear: Int = 0,
    val premiereDate: String = "",
    val communityRating: Double = 0.0,
    val criticRating: Int = 0,
    val officialRating: String = "",
    val overview: String = "",
    val tagline: String = "",
    val genres: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val runTimeTicks: Long = 0L,
    val played: Boolean = false,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val playbackPositionTicks: Long = 0L,
    val playedPercentage: Double = 0.0,
    val unplayedItemCount: Int = 0,
    val childCount: Int = 0,
    val recursiveItemCount: Int = 0,
    val primaryImageTag: String = "",
    val backdropImageTag: String = "",
    val parentBackdropItemId: String = "",
    val parentBackdropImageTag: String = "",
    val thumbImageTag: String = "",
    val parentThumbItemId: String = "",
    val parentThumbImageTag: String = "",
    val seriesPrimaryImageTag: String = "",
    val logoImageTag: String = "",
    val parentLogoItemId: String = "",
    val parentLogoImageTag: String = "",
    val mediaSources: List<EmbyMediaSource> = emptyList(),
    val people: List<EmbyPerson> = emptyList(),
    val providerIds: Map<String, String> = emptyMap(),
) {
    val isSeries: Boolean get() = type.equals("Series", ignoreCase = true)
    val isSeason: Boolean get() = type.equals("Season", ignoreCase = true)
    val isEpisode: Boolean get() = type.equals("Episode", ignoreCase = true)
    val isMovie: Boolean get() = type.equals("Movie", ignoreCase = true)
    val isBoxSet: Boolean get() = type.equals("BoxSet", ignoreCase = true)
    val isFolderLike: Boolean get() = isSeries || isSeason || isBoxSet || type.equals("Folder", ignoreCase = true) || type.equals("CollectionFolder", ignoreCase = true)

    val durationMs: Long get() = ticksToMs(runTimeTicks)
    val resumePositionMs: Long get() = ticksToMs(playbackPositionTicks)

    val progressFraction: Float
        get() = when {
            playedPercentage > 0.0 -> (playedPercentage / 100.0).toFloat().coerceIn(0.01f, 1f)
            runTimeTicks > 0L && playbackPositionTicks > 0L ->
                (playbackPositionTicks.toDouble() / runTimeTicks.toDouble()).toFloat().coerceIn(0.01f, 1f)
            else -> 0f
        }

    val episodeCode: String
        get() {
            val s = parentIndexNumber
            val e = indexNumber
            return when {
                s != null && e != null -> String.format(Locale.US, "S%02dE%02d", s, e)
                e != null -> "E$e"
                else -> ""
            }
        }

    val displayTitle: String
        get() = if (isEpisode && seriesName.isNotBlank()) seriesName else name

    val displaySubtitle: String
        get() = when {
            isEpisode -> listOf(episodeCode, name).filter { it.isNotBlank() }.joinToString(" · ")
            isSeries && unplayedItemCount > 0 -> "未看 $unplayedItemCount 集"
            isSeries && recursiveItemCount > 0 -> "共 $recursiveItemCount 集"
            productionYear > 0 -> "$productionYear"
            else -> genres.firstOrNull().orEmpty()
        }

    val badgeRemark: String
        get() {
            val primarySource = mediaSources.firstOrNull()
            val res = primarySource?.videoStream?.resolutionBadge.orEmpty()
            val hdr = primarySource?.effectiveHdrBadge.orEmpty()
            return when {
                isEpisode && episodeCode.isNotBlank() -> episodeCode
                isSeries && unplayedItemCount > 0 -> "未看 $unplayedItemCount"
                isSeries && childCount > 0 -> "${childCount}季"
                res.isNotBlank() && hdr.isNotBlank() -> "$res $hdr"
                res.isNotBlank() -> res
                communityRating > 0.0 -> String.format(Locale.US, "★ %.1f", communityRating)
                else -> ""
            }
        }

    val tmdbId: String?
        get() = providerIds.entries.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }?.value
}

data class EmbyPagedResult<T>(
    val items: List<T>,
    val totalRecordCount: Int,
)

/** PlaybackInfo 解析出的最终可播放流集合 */
data class EmbyResolvedStream(
    val playUrl: String,
    val headers: Map<String, String>,
    val subtitles: List<Pair<String, String>>, // (url, label)
    val startPositionMs: Long,
    val mediaSourceId: String,
    val playSessionId: String,
    val isTranscoding: Boolean,
)

fun ticksToMs(ticks: Long): Long = if (ticks <= 0L) 0L else ticks / 10_000L

fun msToTicks(ms: Long): Long = if (ms <= 0L) 0L else ms * 10_000L

fun formatDurationTicks(ticks: Long): String {
    val totalMinutes = (ticksToMs(ticks) / 60_000L).toInt()
    if (totalMinutes <= 0) return ""
    val hours = totalMinutes / 60
    val mins = totalMinutes % 60
    return if (hours > 0) {
        if (mins > 0) "${hours}小时${mins}分" else "${hours}小时"
    } else {
        "${mins}分钟"
    }
}

fun formatClockMs(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format(Locale.US, "%.1f GB", gb)
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.0f MB", mb)
}

/** 规范化用户输入的 Emby / Jellyfin 地址（补齐协议、去除末尾 /web/index.html 等管理端尾巴） */
fun normalizeServerUrl(raw: String): String {
    var trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        trimmed = "http://$trimmed"
    }
    trimmed = trimmed.substringBefore('#').substringBefore('?')
    val webSuffixes = listOf(
        "/web/index.html",
        "/web/",
        "/web",
    )
    for (suffix in webSuffixes) {
        if (trimmed.lowercase(Locale.ROOT).endsWith(suffix)) {
            trimmed = trimmed.dropLast(suffix.length)
            break
        }
    }
    return trimmed.trimEnd('/')
}

private val DOVI_TOKEN_REGEX = Regex("(?i)(?:^|[.\\s_\\-\\[\\(/])(dovi|dolby[.\\s_-]*vision|dvhe|dvh1|dv)(?:$|[.\\s_\\-\\]\\)/])")
private val HDR10_PLUS_REGEX = Regex("(?i)hdr10\\+|hdr10plus")
private val HDR_TOKEN_REGEX = Regex("(?i)(?:^|[.\\s_\\-\\[\\(/])(hdr10|hdr)(?:$|[.\\s_\\-\\]\\)/])")
private val HLG_TOKEN_REGEX = Regex("(?i)(?:^|[.\\s_\\-\\[\\(/])hlg(?:$|[.\\s_\\-\\]\\)/])")

internal fun inferHdrBadgeFromFilename(text: String): String {
    if (text.isBlank()) return ""
    return when {
        DOVI_TOKEN_REGEX.containsMatchIn(text) || text.contains("杜比视界") -> "Dolby Vision"
        HDR10_PLUS_REGEX.containsMatchIn(text) -> "HDR10+"
        HDR_TOKEN_REGEX.containsMatchIn(text) -> "HDR10"
        HLG_TOKEN_REGEX.containsMatchIn(text) -> "HLG"
        else -> ""
    }
}

/** 解析 JSONArray 为字符串列表 */
internal fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val list = ArrayList<String>(length())
    for (i in 0 until length()) {
        val v = optString(i).trim()
        if (v.isNotEmpty()) list.add(v)
    }
    return list
}
