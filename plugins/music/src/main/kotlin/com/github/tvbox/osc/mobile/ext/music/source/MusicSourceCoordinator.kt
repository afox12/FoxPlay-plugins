package com.github.tvbox.osc.mobile.ext.music.source

import android.content.Context
import android.util.Log
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.CustomAudioSource
import com.github.tvbox.osc.mobile.ext.music.model.CustomSourceKind
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import com.github.tvbox.osc.mobile.ext.music.provider.KugouMusicProvider
import com.github.tvbox.osc.mobile.ext.music.provider.MusicProviders
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class SourceOption(
    val id: String,
    val name: String,
    val badge: String,
)

/**
 * 多源聚合搜索、音频流解析与自动/手动换源协调器：
 * - 内置网易云音乐 (`wy`)、酷狗音乐 (`kg`)、QQ 音乐 (`tx`) 与可选 Navidrome 私有云搜索曲库
 * - 当启用了支持对应平台的自定义洛雪/JS/JSON音源时，优先调用自定义音源解析高品/无损完整流，失败再回退官方直连与跨平台同名曲目匹配
 */
object MusicSourceCoordinator {
    private const val TAG = "KoreplayMusic"

    fun availableSearchSources(): List<SourceOption> {
        val builtins = buildList {
            add(SourceOption("all", "全源聚合", "聚合"))
            add(SourceOption("netease", "网易云音乐", "官方"))
            add(SourceOption("kugou", "酷狗音乐", "官方"))
            add(SourceOption("qq", "QQ 音乐", "官方"))
            if (MusicStore.account("subsonic").isLoggedIn) {
                add(SourceOption("subsonic", "Navidrome", "私有云"))
            }
        }
        // 仅展示具备独立曲库搜索能力的自定义源（仅解析播放链接的洛雪音源不占用搜索过滤标签，避免空列表误导）
        val customs = MusicStore.customSources.value
            .filter { it.enabled && it.isSearchCapable }
            .map { SourceOption(it.id, it.name, it.kind.name) }
        return builtins + customs
    }

    fun availableSwitchSources(): List<SourceOption> {
        val customs = MusicStore.customSources.value
            .filter { it.enabled }
            .map { SourceOption(it.id, it.name, "自定义${it.kind.name}") }
        val builtins = buildList {
            add(SourceOption("netease", "网易云音乐", "官方源"))
            add(SourceOption("kugou", "酷狗音乐", "官方源"))
            add(SourceOption("qq", "QQ 音乐", "官方源"))
            if (MusicStore.account("subsonic").isLoggedIn) {
                add(SourceOption("subsonic", "Navidrome / Subsonic", "私有云"))
            }
        }
        return customs + builtins
    }

    suspend fun searchTracks(
        context: Context,
        keyword: String,
        sourceFilter: String = "all",
        page: Int = 1,
    ): List<MusicTrack> = coroutineScope {
        val query = keyword.trim()
        if (query.isEmpty()) return@coroutineScope emptyList()
        val targets = if (sourceFilter == "all") {
            availableSearchSources().filter { it.id != "all" }.map { it.id }
        } else {
            listOf(sourceFilter)
        }
        val jobs = targets.map { sourceId ->
            async {
                runCatching { searchSingleSource(context, sourceId, query, page) }
                    .onFailure { Log.w(TAG, "searchSingleSource($sourceId, '$query') failed", it) }
                    .getOrDefault(emptyList())
            }
        }
        val lists = jobs.awaitAll()
        // 交错混排各源搜索结果，让聚合搜索首屏同时呈现网易云、酷狗、QQ 音乐等多平台匹配项
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        val interleaved = ArrayList<MusicTrack>()
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) interleaved += list[i]
            }
        }
        Log.i(TAG, "searchTracks('$query', filter=$sourceFilter) -> ${interleaved.size} results")
        interleaved
    }

    private suspend fun searchSingleSource(
        context: Context,
        sourceId: String,
        keyword: String,
        page: Int,
    ): List<MusicTrack> {
        MusicProviders.of(sourceId)?.let { provider ->
            return provider.searchTracks(keyword, page, MusicStore.account(sourceId))
        }
        val custom = MusicStore.customSources.value.firstOrNull { it.id == sourceId && it.enabled }
            ?: return emptyList()
        return when (custom.kind) {
            CustomSourceKind.JSON -> JsonMusicSourceEngine.search(custom, keyword, page)
            CustomSourceKind.JS -> JsMusicSourceSandbox.search(context, custom, keyword, page)
        }
    }

    suspend fun resolvePlayableStream(
        context: Context,
        track: MusicTrack,
        quality: AudioQuality,
        forcedSourceId: String? = null,
    ): ResolvedAudioStream? {
        // 1. 用户在播放器「换源」面板中显式指定了某个音源
        if (!forcedSourceId.isNullOrBlank()) {
            return resolveViaSpecificSource(context, track, quality, forcedSourceId)
        }

        // 2. 直链曲目优先
        if (track.directUrl.startsWith("http://") || track.directUrl.startsWith("https://")) {
            return ResolvedAudioStream(
                url = track.directUrl,
                headers = track.headers,
                quality = quality,
                resolvedBySourceId = track.sourceId,
                resolvedBySourceName = track.sourceName,
            )
        }

        // 3. 在曲目所属平台内解析（若已启用支持该平台的洛雪/自定义音源且未登录官方 VIP，优先用自定义音源直取高品/无损完整流）
        resolveForTrackPlatform(context, track, quality)?.let { return it }

        // 4. 开启「自动换源兜底」时：尝试独立搜索型自定义源 + 跨官方平台匹配（结合自定义洛雪源）取流
        if (!MusicStore.prefs.value.autoFallbackSource) return null

        val searchCapableCustoms = MusicStore.customSources.value.filter { src ->
            src.enabled && src.isSearchCapable && src.id != track.sourceId
        }
        for (custom in searchCapableCustoms) {
            resolveWithCustomSource(context, custom, track, quality)?.let { return it }
        }

        // 5. 跨官方平台匹配兜底（优先尝试有已启用洛雪音源覆盖的平台，如酷狗/网易云，实现全网无版权自动换源播放）
        val enabledCustoms = MusicStore.customSources.value.filter { it.enabled }
        val candidatePlatforms = listOf("kugou", "netease", "qq", "subsonic")
            .filter { it != track.sourceId }
            .sortedByDescending { pid -> enabledCustoms.any { it.supportsPlatform(pid) } }

        val query = "${track.title} ${track.artist}".trim()
        for (platformId in candidatePlatforms) {
            if (platformId == "subsonic" && !MusicStore.account("subsonic").isLoggedIn) continue
            val provider = MusicProviders.of(platformId) ?: continue
            val candidates = runCatching {
                provider.searchTracks(query, 1, MusicStore.account(platformId))
            }.getOrDefault(emptyList())
            val best = pickBestMatch(track, candidates) ?: continue
            resolveForTrackPlatform(context, best, quality)?.let { resolved ->
                Log.i(TAG, "Cross-platform fallback matched ${track.sourceId}->${best.sourceId} via ${resolved.resolvedBySourceName}")
                return resolved
            }
        }
        return null
    }

    /**
     * 针对给定平台的曲目本身取流：
     * - 未登录官方 VIP 时：优先走支持该平台的自定义洛雪/JS/JSON音源（可直接解锁 320k/FLAC VIP 完整版），失败再尝试官方免费直连
     * - 已登录官方 VIP 时：优先走官方账号直连，遇到灰歌无版权时再用自定义音源补齐
     */
    private suspend fun resolveForTrackPlatform(
        context: Context,
        track: MusicTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? {
        val matchingCustoms = MusicStore.customSources.value.filter { src ->
            src.enabled && src.id != track.sourceId && src.supportsPlatform(track.sourceId)
        }
        val provider = MusicProviders.of(track.sourceId)
        val account = MusicStore.account(track.sourceId)
        val hasOfficialVip = account.isLoggedIn &&
            (account.vipLabel.contains("VIP", ignoreCase = true) || track.sourceId == "subsonic")

        if (hasOfficialVip && provider != null) {
            runCatching { provider.resolveStream(track, quality, account) }.getOrNull()?.let { return it }
            for (custom in matchingCustoms) {
                resolveDirectWithCustom(context, custom, track, quality)?.let { return it }
            }
            return null
        }

        // 默认优先使用用户启用的自定义音源（如自建洛雪音源）
        for (custom in matchingCustoms) {
            resolveDirectWithCustom(context, custom, track, quality)?.let { return it }
        }
        if (provider != null) {
            runCatching { provider.resolveStream(track, quality, account) }.getOrNull()?.let { return it }
        } else {
            // 曲目本身来自某个自定义搜索型音源
            MusicStore.customSources.value.firstOrNull { it.id == track.sourceId }?.let { ownCustom ->
                resolveDirectWithCustom(context, ownCustom, track, quality)?.let { return it }
            }
        }
        return null
    }

    private suspend fun resolveViaSpecificSource(
        context: Context,
        track: MusicTrack,
        quality: AudioQuality,
        targetSourceId: String,
    ): ResolvedAudioStream? {
        MusicProviders.of(targetSourceId)?.let { provider ->
            val account = MusicStore.account(targetSourceId)
            if (targetSourceId == track.sourceId) {
                return runCatching { provider.resolveStream(track, quality, account) }.getOrNull()
            }
            val query = "${track.title} ${track.artist}".trim()
            val candidates = runCatching { provider.searchTracks(query, 1, account) }.getOrDefault(emptyList())
            val best = pickBestMatch(track, candidates) ?: return null
            return resolveForTrackPlatform(context, best, quality)
        }
        val custom = MusicStore.customSources.value.firstOrNull { it.id == targetSourceId } ?: return null
        return resolveWithCustomSource(context, custom, track, quality)
    }

    private suspend fun resolveDirectWithCustom(
        context: Context,
        custom: CustomAudioSource,
        track: MusicTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? = runCatching {
        when (custom.kind) {
            CustomSourceKind.JSON -> JsonMusicSourceEngine.resolveStream(custom, track, quality)
            CustomSourceKind.JS -> JsMusicSourceSandbox.resolveStream(context, custom, track, quality)
        }
    }.onFailure {
        Log.w(TAG, "resolveDirectWithCustom(${custom.name}, ${track.uniqueKey}) error", it)
    }.getOrNull()

    private suspend fun resolveWithCustomSource(
        context: Context,
        custom: CustomAudioSource,
        track: MusicTrack,
        quality: AudioQuality,
    ): ResolvedAudioStream? {
        if (custom.supportsPlatform(track.sourceId)) {
            resolveDirectWithCustom(context, custom, track, quality)?.let { return it }
        } else if (custom.isLxStreamScript) {
            // 若用户手动指定了一个洛雪音源，但当前曲目属于其它平台（如把 QQ 曲目切到 wy+kg 洛雪源），
            // 自动在洛雪源支持的内置平台（如酷狗/网易云）检索匹配曲目再交由该洛雪源取流
            val supportedBuiltins = custom.detectedLxPlatforms().ifEmpty { setOf("kugou", "netease") }
            val query = "${track.title} ${track.artist}".trim()
            for (pid in supportedBuiltins) {
                val p = MusicProviders.of(pid) ?: continue
                val cands = runCatching { p.searchTracks(query, 1, MusicStore.account(pid)) }.getOrDefault(emptyList())
                val best = pickBestMatch(track, cands) ?: continue
                resolveDirectWithCustom(context, custom, best, quality)?.let { return it }
            }
        }

        if (custom.isSearchCapable && custom.id != track.sourceId) {
            val candidates = runCatching {
                when (custom.kind) {
                    CustomSourceKind.JSON -> JsonMusicSourceEngine.search(custom, "${track.title} ${track.artist}", 1)
                    CustomSourceKind.JS -> JsMusicSourceSandbox.search(context, custom, "${track.title} ${track.artist}", 1)
                }
            }.getOrDefault(emptyList())
            val best = pickBestMatch(track, candidates) ?: return null
            return resolveDirectWithCustom(context, custom, best, quality)
        }
        return null
    }

    suspend fun fetchLyric(context: Context, track: MusicTrack): LyricResult {
        var primary = LyricResult()
        MusicProviders.of(track.sourceId)?.let { provider ->
            primary = runCatching { provider.fetchLyric(track, MusicStore.account(track.sourceId)) }
                .getOrDefault(LyricResult())
        }
        if (primary.rawLrc.isBlank() && primary.wordByWordRaw.isBlank()) {
            MusicStore.customSources.value.firstOrNull { it.id == track.sourceId }?.let { custom ->
                primary = runCatching {
                    when (custom.kind) {
                        CustomSourceKind.JSON -> JsonMusicSourceEngine.fetchLyric(custom, track)
                        CustomSourceKind.JS -> JsMusicSourceSandbox.fetchLyric(context, custom, track)
                    }
                }.getOrDefault(LyricResult())
            }
        }
        // 自动补齐逐字 KRC 时间轴（如网易云/QQ 曲目保留原有双语译文的同时补齐酷狗 KRC 逐字卡拉OK进度）
        if (primary.wordByWordRaw.isBlank()) {
            val krc = KugouMusicProvider.fetchWordByWordKrc(
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                hash = track.extra["hash"].orEmpty(),
            )
            if (krc.isNotBlank()) {
                primary = primary.copy(
                    rawLrc = primary.rawLrc.ifBlank { krc },
                    wordByWordRaw = krc,
                )
            }
        }
        if (primary.rawLrc.isNotBlank() || primary.wordByWordRaw.isNotBlank()) {
            return primary
        }
        // 歌词跨平台补全：依次从网易云或酷狗匹配同名曲目歌词
        for (fallbackProvider in listOf(MusicProviders.netease, MusicProviders.kugou)) {
            if (fallbackProvider.id == track.sourceId) continue
            val matched = runCatching {
                val list = fallbackProvider.searchTracks(
                    "${track.title} ${track.artist}".trim(),
                    1,
                    MusicStore.account(fallbackProvider.id),
                )
                pickBestMatch(track, list)
            }.getOrNull() ?: continue
            val res = runCatching {
                fallbackProvider.fetchLyric(matched, MusicStore.account(fallbackProvider.id))
            }.getOrDefault(LyricResult())
            if (res.rawLrc.isNotBlank() || res.wordByWordRaw.isNotBlank()) return res
        }
        return LyricResult()
    }

    internal fun pickBestMatch(target: MusicTrack, candidates: List<MusicTrack>): MusicTrack? {
        if (candidates.isEmpty()) return null
        val normTitle = normalizeText(target.title)
        val normArtist = normalizeText(target.artist)
        val best = candidates.maxByOrNull { cand ->
            matchScore(normTitle, normArtist, target.durationMs, cand)
        } ?: return null
        return if (matchScore(normTitle, normArtist, target.durationMs, best) >= 35) best else null
    }

    private fun matchScore(
        normTitle: String,
        normArtist: String,
        targetDurationMs: Long,
        cand: MusicTrack,
    ): Int {
        var score = 0
        val cTitle = normalizeText(cand.title)
        val cArtist = normalizeText(cand.artist)
        if (cTitle == normTitle) score += 60
        else if (normTitle.isNotEmpty() && (cTitle.contains(normTitle) || normTitle.contains(cTitle))) score += 35
        if (normArtist.isNotEmpty() && normArtist != "未知歌手") {
            if (cArtist == normArtist) score += 30
            else if (cArtist.contains(normArtist) || normArtist.contains(cArtist)) score += 18
        }
        if (targetDurationMs > 0 && cand.durationMs > 0) {
            val diff = kotlin.math.abs(targetDurationMs - cand.durationMs)
            if (diff <= 3_000L) score += 15 else if (diff <= 8_000L) score += 8
        }
        if (!cand.vip) score += 4
        return score
    }

    private fun normalizeText(input: String): String =
        input.lowercase().replace(Regex("[\\s()（）\\[\\]【】·.,，。\\-_/]+"), "")
}
