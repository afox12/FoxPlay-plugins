package com.github.tvbox.osc.mobile.ext.music.model

enum class AudioQuality(val code: String, val label: String, val shortLabel: String, val neteaseBr: Int) {
    STANDARD("128k", "标准 128k", "标准", 128000),
    HIGH("320k", "高品 320k", "HQ", 320000),
    LOSSLESS("flac", "无损 FLAC", "SQ", 999000),
    HIRES("flac24bit", "Hi-Res 无损", "Hi-Res", 1999000);

    companion object {
        fun fromCode(code: String?): AudioQuality =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: HIGH
    }
}

enum class PlayRepeatMode(val label: String) {
    LOOP_ALL("列表循环"),
    LOOP_ONE("单曲循环"),
    SHUFFLE("随机播放"),
    SEQUENCE("顺序播放");

    fun next(): PlayRepeatMode = entries[(ordinal + 1) % entries.size]
}

data class MusicTrack(
    val songId: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0L,
    val directUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val vip: Boolean = false,
    val extra: Map<String, String> = emptyMap(),
) {
    val uniqueKey: String get() = "$sourceId:$songId"
    val subtitleText: String
        get() = listOf(artist.trim(), album.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
}

data class MusicPlaylist(
    val playlistId: String,
    val sourceId: String,
    val sourceName: String,
    val name: String,
    val coverUrl: String = "",
    val description: String = "",
    val trackCount: Int = 0,
    val creator: String = "",
) {
    val uniqueKey: String get() = "$sourceId:$playlistId"
}

data class ResolvedAudioStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val quality: AudioQuality = AudioQuality.HIGH,
    val resolvedBySourceId: String,
    val resolvedBySourceName: String,
)

data class LyricResult(
    val rawLrc: String = "",
    val translatedLrc: String = "",
    val wordByWordRaw: String = "",
)

data class LyricWord(
    val startMs: Long,
    val durationMs: Long,
    val text: String,
) {
    val endMs: Long get() = startMs + durationMs
}

data class LyricLine(
    val timeMs: Long,
    val durationMs: Long = 0L,
    val text: String,
    val translation: String = "",
    val words: List<LyricWord> = emptyList(),
)

data class MusicAccount(
    val platformId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val userId: String = "",
    val vipLabel: String = "",
    val cookie: String = "",
    val apiBaseUrl: String = "",
    val username: String = "",
    val secret: String = "",
    val updatedAt: Long = 0L,
) {
    val isLoggedIn: Boolean
        get() = when (platformId) {
            "subsonic" -> apiBaseUrl.isNotBlank() && username.isNotBlank() && secret.isNotBlank()
            else -> cookie.isNotBlank()
        }
}

enum class CustomSourceKind { JS, JSON }

data class CustomAudioSource(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val kind: CustomSourceKind = CustomSourceKind.JS,
    val enabled: Boolean = true,
    val priority: Int = 0,
    /** 支持为哪些平台做解灰/换源（如 netease, kugou, qq, kw, mg 或 * 代表通用搜索换源） */
    val supportedPlatforms: List<String> = listOf("*"),
    val content: String,
    val importUrl: String = "",
) {
    /** 是否为仅解析播放流地址（musicUrl）的 LX Music 协议脚本 */
    val isLxStreamScript: Boolean
        get() = kind == CustomSourceKind.JS &&
            (content.contains("globalThis.lx") || content.contains("lx.EVENT_NAMES")) &&
            !content.contains("module.exports")

    /** 是否具备独立关键词曲目搜索能力（MusicFree 搜索插件或配置了 search 节点的 JSON 源） */
    val isSearchCapable: Boolean
        get() = when (kind) {
            CustomSourceKind.JSON -> content.contains("\"search\"")
            CustomSourceKind.JS -> !isLxStreamScript && content.contains("search")
        }

    /** 从 LX 脚本 `sources: { wy: ..., kg: ..., tx: ... }` 声明中精确提取支持的平台 ID */
    fun detectedLxPlatforms(): Set<String> {
        if (!isLxStreamScript) return emptySet()
        val matches = LX_SOURCE_KEY_REGEX.findAll(content)
        val result = LinkedHashSet<String>()
        for (m in matches) {
            when (m.groupValues[1].lowercase()) {
                "wy" -> result += "netease"
                "kg" -> result += "kugou"
                "tx" -> result += "qq"
                "kw" -> result += "kuwo"
                "mg" -> result += "migu"
            }
        }
        return result
    }

    fun supportsPlatform(platformId: String): Boolean {
        if (isLxStreamScript) {
            val detected = detectedLxPlatforms()
            if (detected.isNotEmpty()) return platformId in detected
        }
        return "*" in supportedPlatforms || platformId in supportedPlatforms
    }

    companion object {
        private val LX_SOURCE_KEY_REGEX = Regex("""\b(wy|tx|kg|kw|mg)\s*:\s*\{""")
    }
}
