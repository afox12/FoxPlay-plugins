package com.github.tvbox.osc.mobile.ext.emby.bridge

import com.github.catvod.crawler.Spider
import com.github.tvbox.osc.bean.SourceBean
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaItem
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaSource
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyTranscodeProfile
import com.github.tvbox.osc.mobile.ext.emby.model.formatClockMs
import com.github.tvbox.osc.mobile.ext.emby.model.formatDurationTicks
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import com.github.tvbox.osc.mobile.extension.ExtensionVodSource
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * 将每个已登录的 Emby / Jellyfin 服务器适配为 Koreplay 标准 `Spider` 动态站源：
 * - 让扩展内点击任何电影、剧集或单集时都能无缝复用宿主旗舰级 `DetailScreen` + `PlayerSession`
 *   （享受 Media3/IJK 双内核、杜比视界/HDR、多音轨、外挂 ASS/SRT 字幕、弹幕自动匹配、画中画与投屏）
 * - 同时可选挂载到宿主首页切源器、全局多源聚合搜索以及 TMDB 优先播放源
 */
object EmbySpiderRegistry {
    private val spiders = ConcurrentHashMap<String, EmbySpider>()

    fun buildExtensionVodSources(): List<ExtensionVodSource> =
        EmbyStore.allAuthenticatedServers().map { server ->
            val bean = SourceBean().apply {
                key = server.sourceKey
                name = "[${server.kind.label}] ${server.displayName}"
                api = "csp_EmbyExtension_${server.id}"
                type = 3
                setSearchable(if (server.exposeAsGlobalSource) 1 else 0)
                setQuickSearch(if (server.exposeAsGlobalSource) 1 else 0)
                setFilterable(1)
                setChangeable(1)
                playerType = -1
                timeout = 25
                hide = if (server.exposeAsGlobalSource) 0 else 1
            }
            val spider = spiders.getOrPut(server.id) { EmbySpider(server.id) }
            ExtensionVodSource(sourceBean = bean, spider = spider)
        }

    /** 构造指定线路/转码档位的线路显示名称（与 detailContent 生成的 vod_play_from 严格对齐） */
    fun buildPlayFlagName(
        profile: EmbyTranscodeProfile,
        versionIndex: Int = 0,
        totalVersions: Int = 1,
        source: EmbyMediaSource? = null,
    ): String {
        val base = profile.shortLabel
        if (totalVersions <= 1 || source == null) {
            val hdr = if (profile == EmbyTranscodeProfile.DIRECT) source?.effectiveHdrBadge.orEmpty() else ""
            return if (hdr.isNotBlank()) "$base · $hdr" else base
        }
        val spec = listOfNotNull(
            source.videoStream?.resolutionBadge?.takeIf { it.isNotBlank() },
            (if (profile == EmbyTranscodeProfile.DIRECT) source.effectiveHdrBadge else "").takeIf { it.isNotBlank() },
            source.videoStream?.codecBadge?.takeIf { it.isNotBlank() },
        ).joinToString(" ").ifBlank { source.versionTitle }
        val clean = spec.replace('$', ' ').replace('#', ' ').trim().take(26)
        return "$base · V${versionIndex + 1}${if (clean.isNotBlank()) " $clean" else ""}"
    }
}

class EmbySpider(private val serverId: String) : Spider() {

    companion object {
        private const val CAT_RESUME = "__emby_resume__"
        private const val CAT_NEXT_UP = "__emby_nextup__"
        private const val CAT_FAVORITES = "__emby_favorites__"
        private const val TMDB_QUERY_PREFIX = "__tmdb__:"
        private const val PAGE_SIZE = 36

        fun encodePlayToken(vodId: String, itemId: String, mediaSourceId: String, profile: EmbyTranscodeProfile): String =
            "embyplay://$vodId/$itemId/${mediaSourceId.ifBlank { "-" }}/${profile.id}"

        fun decodePlayToken(token: String): DecodedPlayToken? {
            if (!token.startsWith("embyplay://")) return null
            val parts = token.removePrefix("embyplay://").split('/')
            if (parts.size < 4) return null
            return DecodedPlayToken(
                vodId = parts[0],
                itemId = parts[1],
                mediaSourceId = parts[2].takeIf { it != "-" }.orEmpty(),
                profile = EmbyTranscodeProfile.fromId(parts[3]),
            )
        }
    }

    data class DecodedPlayToken(
        val vodId: String,
        val itemId: String,
        val mediaSourceId: String,
        val profile: EmbyTranscodeProfile,
    )

    private fun requireServer(): EmbyServerAccount? =
        EmbyStore.serverById(serverId)?.takeIf { it.isAuthenticated }

    override fun homeContent(filter: Boolean): String {
        val server = requireServer() ?: return emptyResultJson()
        return runBlocking {
            runCatching {
                val views = EmbyApiClient.getUserViews(server)
                val classes = JSONArray()
                val filtersObj = JSONObject()

                views.forEach { v ->
                    classes.put(JSONObject().put("type_id", "${v.id}|${v.defaultIncludeItemTypes}").put("type_name", v.name))
                    if (filter) {
                        filtersObj.put("${v.id}|${v.defaultIncludeItemTypes}", buildCategoryFilterSpec())
                    }
                }
                classes.put(JSONObject().put("type_id", CAT_RESUME).put("type_name", "继续观看"))
                classes.put(JSONObject().put("type_id", CAT_NEXT_UP).put("type_name", "接下来"))
                classes.put(JSONObject().put("type_id", CAT_FAVORITES).put("type_name", "我的收藏"))

                val homeVideos = ArrayList<EmbyMediaItem>()
                homeVideos.addAll(EmbyApiClient.getResumeItems(server, limit = 10))
                views.take(3).forEach { v ->
                    homeVideos.addAll(EmbyApiClient.getLatestItems(server, parentId = v.id, limit = 8))
                }
                val listArr = JSONArray()
                val seen = HashSet<String>()
                for (item in homeVideos) {
                    val vodId = canonicalVodId(item)
                    if (seen.add(vodId)) {
                        listArr.put(toVodCardJson(server, item))
                    }
                }

                JSONObject().apply {
                    put("class", classes)
                    if (filter) put("filters", filtersObj)
                    put("list", listArr)
                }.toString()
            }.getOrElse { emptyResultJson() }
        }
    }

    override fun homeVideoContent(): String = JSONObject().put("list", JSONArray()).toString()

    override fun categoryContent(
        tid: String?,
        pg: String?,
        filter: Boolean,
        extend: HashMap<String, String>?,
    ): String {
        val server = requireServer() ?: return emptyResultJson()
        val page = pg?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val rawTid = tid?.trim().orEmpty()
        return runBlocking {
            runCatching {
                when (rawTid) {
                    CAT_RESUME -> {
                        val list = EmbyApiClient.getResumeItems(server, limit = 40)
                        pagedVodJson(server, list, page = 1, total = list.size)
                    }
                    CAT_NEXT_UP -> {
                        val list = EmbyApiClient.getNextUpItems(server, limit = 40)
                        pagedVodJson(server, list, page = 1, total = list.size)
                    }
                    CAT_FAVORITES -> {
                        val result = EmbyApiClient.getItems(
                            server = server,
                            includeItemTypes = "Movie,Series,Video,BoxSet",
                            filters = "IsFavorite",
                            sortBy = extend?.get("sortBy").orEmpty().ifBlank { "DateCreated,SortName" },
                            sortOrder = extend?.get("sortOrder").orEmpty().ifBlank { "Descending" },
                            startIndex = (page - 1) * PAGE_SIZE,
                            limit = PAGE_SIZE,
                        )
                        pagedVodJson(server, result.items, page = page, total = result.totalRecordCount)
                    }
                    else -> {
                        val parentId = rawTid.substringBefore('|').takeIf { it.isNotBlank() }
                        val includeTypes = rawTid.substringAfter('|', "Movie,Series").ifBlank { "Movie,Series" }
                        val statusFilter = extend?.get("status").orEmpty().takeIf { it.isNotBlank() && it != "all" }
                        val result = EmbyApiClient.getItems(
                            server = server,
                            parentId = parentId,
                            includeItemTypes = includeTypes,
                            sortBy = extend?.get("sortBy").orEmpty().ifBlank { "DateCreated,SortName" },
                            sortOrder = extend?.get("sortOrder").orEmpty().ifBlank { "Descending" },
                            filters = statusFilter,
                            startIndex = (page - 1) * PAGE_SIZE,
                            limit = PAGE_SIZE,
                        )
                        pagedVodJson(server, result.items, page = page, total = result.totalRecordCount)
                    }
                }
            }.getOrElse { emptyResultJson() }
        }
    }

    override fun searchContent(key: String?, quick: Boolean): String =
        searchContent(key, quick, "1")

    override fun searchContent(key: String?, quick: Boolean, pg: String?): String {
        val keyword = key?.trim().orEmpty()
        if (keyword.isEmpty()) return emptyResultJson()
        val server = requireServer() ?: return emptyResultJson()
        if (keyword.startsWith(TMDB_QUERY_PREFIX)) {
            return runBlocking {
                runCatching {
                    searchByTmdbSpec(server, keyword.removePrefix(TMDB_QUERY_PREFIX))
                }.getOrElse { emptyResultJson() }
            }
        }
        val page = pg?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val limit = if (quick) 20 else PAGE_SIZE
        return runBlocking {
            runCatching {
                val res = EmbyApiClient.searchMedia(
                    server = server,
                    keyword = keyword,
                    startIndex = (page - 1) * limit,
                    limit = limit,
                )
                pagedVodJson(server, res.items, page = page, total = res.totalRecordCount)
            }.getOrElse { emptyResultJson() }
        }
    }

    /**
     * TMDB 详情页跨服精确搜索协议：
     * 格式：`__tmdb__:<tmdbId>|<movie|tv>|<year>|<imdbId>|<primaryTitle>|<originalTitle>`
     * 优先校验 Emby/Jellyfin 刮削的 `ProviderIds.Tmdb` 与 `ProviderIds.Imdb`，
     * 若服务端条目尚未刮削 ProviderIds，则按清洗后的片名 + 原名 + 续集号 + 年份 + 媒体类型严格匹配。
     */
    private suspend fun searchByTmdbSpec(server: EmbyServerAccount, spec: String): String {
        val parts = spec.split('|')
        val targetTmdbId = parts.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() && it != "0" && !it.startsWith("-") }.orEmpty()
        val isMovie = parts.getOrNull(1)?.trim() != "tv"
        val targetYear = parts.getOrNull(2)?.trim()?.toIntOrNull()?.takeIf { it in 1900..2100 } ?: 0
        val targetImdbId = parts.getOrNull(3)?.trim().orEmpty()
        val primaryTitle = parts.getOrNull(4)?.trim().orEmpty()
        val originalTitle = parts.getOrNull(5)?.trim().orEmpty()

        val searchTerms = LinkedHashSet<String>().apply {
            if (primaryTitle.isNotEmpty()) add(primaryTitle)
            if (originalTitle.isNotEmpty() && !originalTitle.equals(primaryTitle, ignoreCase = true)) {
                add(originalTitle)
            }
            // 处理副标题/续集冒号差异（如「沙丘：第二部」与 Emby 库内的「沙丘2」）以召回后再按 ProviderIds.Tmdb 精确过滤
            val baseBeforeColon = primaryTitle.substringBefore('：').substringBefore(':').trim()
            if (baseBeforeColon.length >= 2 && baseBeforeColon != primaryTitle) {
                add(baseBeforeColon)
            }
            val strippedDigits = primaryTitle.replace(Regex("[0-9]+$"), "").trim()
            if (strippedDigits.length >= 2 && strippedDigits != primaryTitle) {
                add(strippedDigits)
            }
        }
        if (searchTerms.isEmpty()) return emptyResultJson()

        val candidatesById = LinkedHashMap<String, EmbyMediaItem>()
        for (term in searchTerms) {
            val res = runCatching { EmbyApiClient.searchMedia(server, term, startIndex = 0, limit = 30) }.getOrNull()
            res?.items?.forEach { item ->
                val cid = canonicalVodId(item)
                if (cid.isNotEmpty() && !candidatesById.containsKey(cid)) {
                    candidatesById[cid] = item
                }
            }
            // 若已直接命中 ProviderIds.Tmdb 精确匹配且已扫完主片名，无需继续发衍生词请求
            if (targetTmdbId.isNotEmpty() && candidatesById.values.any { itemProviderId(it, "Tmdb") == targetTmdbId }) {
                break
            }
        }

        val normPrimary = normalizeEmbyMatchTitle(primaryTitle, stripSeason = !isMovie)
        val normOriginal = normalizeEmbyMatchTitle(originalTitle, stripSeason = !isMovie)

        data class ScoredEmbyItem(val item: EmbyMediaItem, val score: Int, val tag: String)
        val matched = ArrayList<ScoredEmbyItem>()

        for (rawCandidate in candidatesById.values) {
            // 若来自 /Search/Hints 降级且缺少 providerIds，补拉一次单条目详情以便精确核对 TMDB ID
            val item = if (rawCandidate.providerIds.isEmpty() && targetTmdbId.isNotEmpty() && candidatesById.size <= 12) {
                runCatching { EmbyApiClient.getItemDetail(server, canonicalVodId(rawCandidate)) }.getOrDefault(rawCandidate)
            } else {
                rawCandidate
            }

            val itemTmdb = itemProviderId(item, "Tmdb")
            val itemImdb = itemProviderId(item, "Imdb")
            val exactTmdb = targetTmdbId.isNotEmpty() && itemTmdb == targetTmdbId
            val exactImdb = targetImdbId.isNotEmpty() && itemImdb.equals(targetImdbId, ignoreCase = true)

            // 如果 Emby 已明确刮削了另一个不同的 TMDB ID，直接排除（杜绝同系列第1部/第2部串台）
            if (!exactTmdb && !exactImdb && targetTmdbId.isNotEmpty() && itemTmdb.isNotEmpty() && itemTmdb != targetTmdbId) {
                continue
            }

            // 媒体类型校验
            val typeOk = if (isMovie) {
                item.isMovie || item.type.equals("Video", ignoreCase = true) || (exactTmdb && item.isBoxSet)
            } else {
                item.isSeries || item.isSeason || item.isEpisode
            }
            if (!typeOk) continue

            if (exactTmdb || exactImdb) {
                matched.add(ScoredEmbyItem(item, 1000, "tmdb_id_exact"))
                continue
            }

            // 未刮削 ProviderIds 时的严格片名 + 续集号 + 年份兜底
            val candName = normalizeEmbyMatchTitle(item.name, stripSeason = !isMovie)
            val candOrig = normalizeEmbyMatchTitle(item.originalTitle, stripSeason = !isMovie)
            val nameExact = (normPrimary.isNotEmpty() && (candName == normPrimary || candOrig == normPrimary)) ||
                (normOriginal.isNotEmpty() && (candName == normOriginal || candOrig == normOriginal))
            if (!nameExact) continue

            val itemYear = if (item.productionYear > 0) item.productionYear else item.premiereDate.take(4).toIntOrNull() ?: 0
            if (targetYear > 0 && itemYear in 1900..2100) {
                val maxDiff = if (isMovie) 1 else 6
                if (kotlin.math.abs(targetYear - itemYear) > maxDiff) continue
            }
            val yearBonus = if (targetYear > 0 && itemYear == targetYear) 20 else 0
            matched.add(ScoredEmbyItem(item, 900 + yearBonus, "tmdb_title_exact"))
        }

        matched.sortByDescending { it.score }
        val arr = JSONArray()
        for (entry in matched) {
            val card = toVodCardJson(server, entry.item)
            card.put("vod_tag", entry.tag)
            arr.put(card)
        }
        return JSONObject().apply {
            put("page", 1)
            put("pagecount", 1)
            put("limit", PAGE_SIZE)
            put("total", matched.size)
            put("list", arr)
        }.toString()
    }

    private fun itemProviderId(item: EmbyMediaItem, key: String): String =
        item.providerIds.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.trim().orEmpty()

    private fun normalizeEmbyMatchTitle(raw: String, stripSeason: Boolean): String {
        if (raw.isBlank()) return ""
        var s = raw.trim().lowercase(Locale.ROOT)
        if (stripSeason) {
            s = s.replace(Regex("(?:第\\s*[一二三四五六七八九十百0-9]+\\s*季|season\\s*\\d+|\\bs\\d{1,2}\\b)"), " ")
        }
        s = s.replace(Regex("[:：·•\\-_—–()（）\\[\\]【】《》\"'‘’“”,，.。!！?？/\\\\\\s]+"), "")
        s = s.replace(Regex("第([二三四五六七八九十2-9])部$")) { m ->
            when (m.groupValues[1]) {
                "二" -> "2"; "三" -> "3"; "四" -> "4"; "五" -> "5"
                "六" -> "6"; "七" -> "7"; "八" -> "8"; "九" -> "9"; "十" -> "10"
                else -> m.groupValues[1]
            }
        }
        return s
    }

    override fun detailContent(ids: MutableList<String>?): String {
        val requestedId = ids?.firstOrNull()?.trim().orEmpty()
        if (requestedId.isEmpty()) return emptyResultJson()
        val server = requireServer() ?: return emptyResultJson()
        return runBlocking {
            runCatching {
                val item = EmbyApiClient.getItemDetail(server, requestedId)
                val detailJson = buildVodDetailJson(server, item)
                JSONObject().put("list", JSONArray().put(detailJson)).toString()
            }.getOrElse { err ->
                JSONObject()
                    .put("list", JSONArray())
                    .put("msg", "Emby/Jellyfin 详情加载失败：${err.message}")
                    .toString()
            }
        }
    }

    override fun playerContent(flag: String?, id: String?, vipFlags: MutableList<String>?): String {
        val token = id?.trim().orEmpty()
        val server = requireServer() ?: return JSONObject().toString()
        val decoded = decodePlayToken(token)
        val itemId = decoded?.itemId ?: token
        val vodId = decoded?.vodId ?: itemId
        val mediaSourceId = decoded?.mediaSourceId
        val profile = decoded?.profile ?: server.defaultProfile

        return runBlocking {
            runCatching {
                val resolved = EmbyApiClient.resolvePlaybackStream(
                    server = server,
                    itemId = itemId,
                    mediaSourceId = mediaSourceId,
                    profile = profile,
                )
                EmbyPlaybackTracker.onStreamResolved(
                    server = server,
                    vodId = vodId,
                    episodeItemId = itemId,
                    resolved = resolved,
                )

                val headersObj = JSONObject()
                resolved.headers.forEach { (k, v) -> headersObj.put(k, v) }

                val subsArr = JSONArray()
                resolved.subtitles.forEach { (subUrl, subLabel) ->
                    subsArr.put(
                        JSONObject()
                            .put("url", subUrl)
                            .put("name", subLabel),
                    )
                }

                JSONObject().apply {
                    put("parse", 0)
                    put("url", resolved.playUrl)
                    put("header", headersObj)
                    if (subsArr.length() > 0) {
                        put("subtitles", subsArr)
                    }
                    if (resolved.startPositionMs > 0L) {
                        put("startPositionMs", resolved.startPositionMs)
                    }
                }.toString()
            }.getOrElse {
                JSONObject().put("parse", 0).put("url", "").toString()
            }
        }
    }

    // ====================== TVBox JSON 转换 ======================

    internal suspend fun buildVodDetailJson(server: EmbyServerAccount, rawItem: EmbyMediaItem): JSONObject {
        // 如果从「继续观看 / 接下来」点进来的是单集 Episode，且具有 SeriesId，自动升级为整部剧集详情（保留所有集与续播能力）
        val item = if (rawItem.isEpisode && rawItem.seriesId.isNotBlank()) {
            runCatching { EmbyApiClient.getItemDetail(server, rawItem.seriesId) }.getOrDefault(rawItem)
        } else {
            rawItem
        }

        val orderedProfiles = buildList {
            add(server.defaultProfile)
            EmbyTranscodeProfile.entries.forEach { if (it != server.defaultProfile) add(it) }
        }

        val playFromList = ArrayList<String>()
        val playUrlGroups = ArrayList<String>()
        val vodFlagsSources = JSONArray()

        if (item.isSeries || item.isSeason) {
            val seriesId = if (item.isSeason && item.seriesId.isNotBlank()) item.seriesId else item.id
            val seasonFilter = if (item.isSeason) item.id else null
            val episodes = EmbyApiClient.getEpisodes(server, seriesId = seriesId, seasonId = seasonFilter)
                .filterNot { it.parentIndexNumber == 0 && episodesHasRegularSeasons(it) }
                .let { list ->
                    // 正常正片排前面，S00 特别篇排后面，保证集号顺序自然
                    val regular = list.filter { (it.parentIndexNumber ?: 1) > 0 }
                    val specials = list.filter { (it.parentIndexNumber ?: 1) == 0 }
                    regular + specials
                }

            episodes.forEachIndexed { idx, ep ->
                EmbyPlaybackTracker.registerEpisodeMapping(server.sourceKey, item.id, idx, ep.id)
            }

            val seriesDoViSource = episodes.firstNotNullOfOrNull { ep ->
                ep.mediaSources.firstOrNull { it.effectiveHdrBadge == "Dolby Vision" }
            }
            for (profile in orderedProfiles) {
                val flagName = EmbySpiderRegistry.buildPlayFlagName(profile, source = seriesDoViSource)
                val epStrings = ArrayList<String>(episodes.size)
                val richEpisodes = JSONArray()

                for (ep in episodes) {
                    val cleanEpTitle = buildEpisodeButtonName(ep)
                    val playToken = encodePlayToken(
                        vodId = item.id,
                        itemId = ep.id,
                        mediaSourceId = ep.mediaSources.firstOrNull()?.id.orEmpty(),
                        profile = profile,
                    )
                    epStrings.add("$cleanEpTitle$$playToken")

                    val subtitleParts = buildList {
                        if (ep.name.isNotBlank() && !cleanEpTitle.contains(ep.name)) add(ep.name)
                        val dur = formatDurationTicks(ep.runTimeTicks)
                        if (dur.isNotBlank()) add(dur)
                        if (ep.resumePositionMs > 15_000L && !ep.played) {
                            add("续播 ${formatClockMs(ep.resumePositionMs)}")
                        } else if (ep.played) {
                            add("已看")
                        }
                        if (ep.communityRating > 0.0) {
                            add(String.format(Locale.US, "★%.1f", ep.communityRating))
                        }
                    }
                    richEpisodes.put(
                        JSONObject().apply {
                            put("name", cleanEpTitle)
                            put("url", playToken)
                            put("subtitle", subtitleParts.joinToString(" · "))
                            put("desc", ep.overview)
                            put("pic", EmbyApiClient.backdropOrThumbUrl(server, ep, maxWidth = 480))
                        },
                    )
                }

                if (epStrings.isNotEmpty()) {
                    playFromList.add(flagName)
                    playUrlGroups.add(epStrings.joinToString("#"))
                    vodFlagsSources.put(
                        JSONObject()
                            .put("flag", flagName)
                            .put("episodes", richEpisodes),
                    )
                }
            }
        } else if (item.isBoxSet) {
            val children = EmbyApiClient.getItems(
                server = server,
                parentId = item.id,
                includeItemTypes = "Movie,Video",
                sortBy = "PremiereDate,SortName",
                sortOrder = "Ascending",
                limit = 200,
                recursive = true,
            ).items
            children.forEachIndexed { idx, child ->
                EmbyPlaybackTracker.registerEpisodeMapping(server.sourceKey, item.id, idx, child.id)
            }
            val boxSetDoViSource = children.firstNotNullOfOrNull { child ->
                child.mediaSources.firstOrNull { it.effectiveHdrBadge == "Dolby Vision" }
            }
            for (profile in orderedProfiles) {
                val flagName = EmbySpiderRegistry.buildPlayFlagName(profile, source = boxSetDoViSource)
                val epStrings = ArrayList<String>(children.size)
                val richEpisodes = JSONArray()
                for (child in children) {
                    val cleanName = sanitizePlayLabel(
                        if (child.productionYear > 0) "${child.name} (${child.productionYear})" else child.name,
                    )
                    val token = encodePlayToken(
                        vodId = item.id,
                        itemId = child.id,
                        mediaSourceId = child.mediaSources.firstOrNull()?.id.orEmpty(),
                        profile = profile,
                    )
                    epStrings.add("$cleanName$$token")
                    richEpisodes.put(
                        JSONObject().apply {
                            put("name", cleanName)
                            put("url", token)
                            put("subtitle", formatDurationTicks(child.runTimeTicks))
                            put("desc", child.overview)
                            put("pic", EmbyApiClient.backdropOrThumbUrl(server, child, maxWidth = 480))
                        },
                    )
                }
                if (epStrings.isNotEmpty()) {
                    playFromList.add(flagName)
                    playUrlGroups.add(epStrings.joinToString("#"))
                    vodFlagsSources.put(JSONObject().put("flag", flagName).put("episodes", richEpisodes))
                }
            }
        } else {
            // Movie / Video / 单集独立播放：支持同一电影的多版本 MediaSources × 多转码档位
            val sources = item.mediaSources.ifEmpty { listOf(EmbyMediaSource(id = item.id, name = "正片")) }
            EmbyPlaybackTracker.registerEpisodeMapping(server.sourceKey, item.id, 0, item.id)

            for (profile in orderedProfiles) {
                sources.forEachIndexed { idx, ms ->
                    val flagName = EmbySpiderRegistry.buildPlayFlagName(
                        profile = profile,
                        versionIndex = idx,
                        totalVersions = sources.size,
                        source = ms,
                    )
                    val buttonTitle = sanitizePlayLabel(
                        ms.techBadges.take(3).joinToString(" · ").ifBlank { "正片" },
                    )
                    val token = encodePlayToken(
                        vodId = item.id,
                        itemId = item.id,
                        mediaSourceId = ms.id,
                        profile = profile,
                    )
                    playFromList.add(flagName)
                    playUrlGroups.add("$buttonTitle$$token")
                }
            }
        }

        val directors = item.people.filter { it.type.equals("Director", ignoreCase = true) }.joinToString(" / ") { it.name }
        val actors = item.people.filter { it.type.equals("Actor", ignoreCase = true) }.take(12).joinToString(" / ") {
            if (it.role.isNotBlank()) "${it.name} (${it.role})" else it.name
        }
        val primaryTech = item.mediaSources.firstOrNull()?.techBadges.orEmpty().joinToString(" · ")
        val summaryLines = buildList {
            if (primaryTech.isNotBlank()) add("【媒体规格】$primaryTech")
            if (item.tagline.isNotBlank()) add("“${item.tagline}”")
            if (item.overview.isNotBlank()) add(item.overview)
        }

        return JSONObject().apply {
            put("vod_id", item.id)
            put("vod_name", item.displayTitle)
            put("vod_pic", EmbyApiClient.posterUrl(server, item, maxWidth = 640))
            put("vod_year", if (item.productionYear > 0) item.productionYear.toString() else item.premiereDate.take(4))
            put("vod_area", item.studios.take(2).joinToString(" / "))
            put("type_name", item.genres.joinToString(" / "))
            put(
                "vod_remarks",
                listOfNotNull(
                    item.badgeRemark.takeIf { it.isNotBlank() },
                    formatDurationTicks(item.runTimeTicks).takeIf { it.isNotBlank() },
                    item.officialRating.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
            )
            put("vod_actor", actors)
            put("vod_director", directors)
            put("vod_content", summaryLines.joinToString("\n\n"))
            put("vod_play_from", playFromList.joinToString("$$$"))
            put("vod_play_url", playUrlGroups.joinToString("$$$"))
            if (vodFlagsSources.length() > 0) {
                put("vod_flags", JSONObject().put("sources", vodFlagsSources))
            }
        }
    }

    private fun episodesHasRegularSeasons(@Suppress("UNUSED_PARAMETER") ep: EmbyMediaItem): Boolean = false

    private fun buildEpisodeButtonName(ep: EmbyMediaItem): String {
        val code = ep.episodeCode
        val rawTitle = ep.name.trim()
        val combined = when {
            code.isNotBlank() && rawTitle.isNotBlank() && !rawTitle.equals(code, ignoreCase = true) ->
                "$code $rawTitle"
            code.isNotBlank() -> code
            rawTitle.isNotBlank() -> rawTitle
            else -> "正片"
        }
        return sanitizePlayLabel(combined).take(38)
    }

    private fun sanitizePlayLabel(value: String): String =
        value.replace('$', ' ').replace('#', ' ').replace('\n', ' ').trim().ifBlank { "播放" }

    private fun canonicalVodId(item: EmbyMediaItem): String =
        if (item.isEpisode && item.seriesId.isNotBlank()) item.seriesId else item.id

    private fun toVodCardJson(server: EmbyServerAccount, item: EmbyMediaItem): JSONObject =
        JSONObject().apply {
            put("vod_id", canonicalVodId(item))
            put("vod_name", item.displayTitle)
            put("vod_pic", EmbyApiClient.posterUrl(server, item, maxWidth = 420))
            put("vod_remarks", item.badgeRemark)
            if (item.productionYear > 0) put("vod_year", item.productionYear.toString())
        }

    private fun pagedVodJson(
        server: EmbyServerAccount,
        items: List<EmbyMediaItem>,
        page: Int,
        total: Int,
    ): String {
        val arr = JSONArray()
        items.forEach { arr.put(toVodCardJson(server, it)) }
        val pageCount = if (total <= 0) 1 else ceil(total.toDouble() / PAGE_SIZE.toDouble()).toInt().coerceAtLeast(1)
        return JSONObject().apply {
            put("page", page)
            put("pagecount", pageCount)
            put("limit", PAGE_SIZE)
            put("total", total)
            put("list", arr)
        }.toString()
    }

    private fun buildCategoryFilterSpec(): JSONArray = JSONArray().apply {
        put(
            JSONObject().apply {
                put("key", "sortBy")
                put("name", "排序")
                put(
                    "value",
                    JSONArray()
                        .put(JSONObject().put("n", "最新入库").put("v", "DateCreated,SortName"))
                        .put(JSONObject().put("n", "上映时间").put("v", "PremiereDate,SortName"))
                        .put(JSONObject().put("n", "社区评分").put("v", "CommunityRating,SortName"))
                        .put(JSONObject().put("n", "影片名称").put("v", "SortName"))
                        .put(JSONObject().put("n", "最近观看").put("v", "DatePlayed,SortName")),
                )
            },
        )
        put(
            JSONObject().apply {
                put("key", "sortOrder")
                put("name", "方向")
                put(
                    "value",
                    JSONArray()
                        .put(JSONObject().put("n", "降序").put("v", "Descending"))
                        .put(JSONObject().put("n", "升序").put("v", "Ascending")),
                )
            },
        )
        put(
            JSONObject().apply {
                put("key", "status")
                put("name", "状态")
                put(
                    "value",
                    JSONArray()
                        .put(JSONObject().put("n", "全部").put("v", "all"))
                        .put(JSONObject().put("n", "未观看").put("v", "IsUnplayed"))
                        .put(JSONObject().put("n", "已观看").put("v", "IsPlayed"))
                        .put(JSONObject().put("n", "已收藏").put("v", "IsFavorite")),
                )
            },
        )
    }

    private fun emptyResultJson(): String =
        JSONObject().put("list", JSONArray()).toString()
}
