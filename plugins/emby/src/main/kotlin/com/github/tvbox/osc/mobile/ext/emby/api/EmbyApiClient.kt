package com.github.tvbox.osc.mobile.ext.emby.api

import android.os.SystemClock
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyAuthMode
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyLibraryView
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaItem
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaSource
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaStream
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPagedResult
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPerson
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyResolvedStream
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerProbeResult
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyTranscodeProfile
import com.github.tvbox.osc.mobile.ext.emby.model.MediaServerKind
import com.github.tvbox.osc.mobile.ext.emby.model.QuickConnectSession
import com.github.tvbox.osc.mobile.ext.emby.model.normalizeServerUrl
import com.github.tvbox.osc.mobile.ext.emby.model.ticksToMs
import com.github.tvbox.osc.mobile.ext.emby.model.toStringList
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Emby 4.x 与 Jellyfin 10.8~10.10+ 统一 REST 协议客户端
 */
object EmbyApiClient {

    private const val ITEM_DETAIL_FIELDS =
        "Overview,Genres,MediaSources,MediaStreams,People,ProviderIds,Studios,Taglines," +
            "ChildCount,RecursiveItemCount,PrimaryImageAspectRatio,DateCreated,PremiereDate," +
            "CommunityRating,OfficialRating,CriticRating,OriginalTitle"

    private const val ITEM_LIST_FIELDS =
        "Overview,Genres,MediaSources,MediaStreams,ProviderIds,ChildCount,RecursiveItemCount," +
            "PrimaryImageAspectRatio,PremiereDate,CommunityRating,OfficialRating,OriginalTitle"

    /**
     * 自动探测服务器地址、类型（Emby vs Jellyfin）、版本及 Quick Connect 支持情况。
     * 依次尝试用户输入根路径、`/emby` 子路径与 `/jellyfin` 子路径。
     */
    suspend fun probeServer(
        rawUrl: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): EmbyServerProbeResult {
        val base = normalizeServerUrl(rawUrl)
        if (base.isBlank()) throw IOException("请输入服务器地址")

        val candidates = LinkedHashSet<String>().apply {
            add(base)
            if (!base.endsWith("/emby", ignoreCase = true) && !base.endsWith("/jellyfin", ignoreCase = true)) {
                add("$base/emby")
                add("$base/jellyfin")
            }
        }

        var lastError: Throwable? = null
        val headers = EmbyHttp.buildAuthHeaders(deviceId = "koreplay-probe", customHeaders = customHeaders)

        for (candidate in candidates) {
            try {
                val startMs = SystemClock.elapsedRealtime()
                val resp = EmbyHttp.get(
                    url = EmbyHttp.buildUrl(candidate, "/System/Info/Public"),
                    headers = headers,
                    connectTimeoutMs = 7_000,
                    readTimeoutMs = 8_000,
                )
                val latency = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful || !resp.body.trimStart().startsWith("{")) continue
                val json = JSONObject(resp.body)
                val serverName = json.optString("ServerName").trim()
                val version = json.optString("Version").trim()
                val serverId = json.optString("Id").trim()
                val productName = json.optString("ProductName").trim()
                if (serverName.isEmpty() && version.isEmpty() && serverId.isEmpty()) continue

                val isJellyfin = when {
                    productName.contains("Jellyfin", ignoreCase = true) -> true
                    productName.contains("Emby", ignoreCase = true) -> false
                    candidate.endsWith("/jellyfin", ignoreCase = true) -> true
                    candidate.endsWith("/emby", ignoreCase = true) -> false
                    json.has("StartupWizardCompleted") && !version.startsWith("4.") -> true
                    else -> checkQuickConnectSupported(candidate, headers) != null
                }

                val qcEnabled = if (isJellyfin) {
                    checkQuickConnectSupported(candidate, headers) ?: false
                } else {
                    false
                }

                return EmbyServerProbeResult(
                    canonicalBaseUrl = candidate,
                    serverName = serverName.ifBlank { if (isJellyfin) "Jellyfin" else "Emby" },
                    version = version,
                    serverId = serverId,
                    kind = if (isJellyfin) MediaServerKind.JELLYFIN else MediaServerKind.EMBY,
                    quickConnectEnabled = qcEnabled,
                    latencyMs = latency,
                )
            } catch (err: Throwable) {
                lastError = err
            }
        }
        throw IOException("无法连接 Emby/Jellyfin 服务器：${lastError?.message ?: "未识别到 /System/Info/Public"}")
    }

    private suspend fun checkQuickConnectSupported(
        baseUrl: String,
        headers: Map<String, String>,
    ): Boolean? = runCatching {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(baseUrl, "/QuickConnect/Enabled"),
            headers = headers,
            connectTimeoutMs = 4_000,
            readTimeoutMs = 4_000,
        )
        if (!resp.isSuccessful) return@runCatching null
        val trimmed = resp.body.trim().lowercase(Locale.ROOT)
        when (trimmed) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }.getOrNull()

    /** 测试已保存服务器的连通性与延迟（毫秒） */
    suspend fun pingServer(server: EmbyServerAccount): Long {
        val start = SystemClock.elapsedRealtime()
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(server.baseUrl, "/Users/${server.userId}"),
            headers = EmbyHttp.buildAuthHeaders(server),
            connectTimeoutMs = 6_000,
            readTimeoutMs = 8_000,
        )
        if (!resp.isSuccessful) {
            throw IOException("HTTP ${resp.code}：认证失效或服务不可用")
        }
        return (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
    }

    /** 账号密码登录（兼容 Emby 与 Jellyfin，支持空密码本地账户） */
    suspend fun authenticateByName(
        baseUrl: String,
        username: String,
        password: String,
        preferredKind: MediaServerKind? = null,
        existingAccount: EmbyServerAccount? = null,
        customHeaders: Map<String, String> = emptyMap(),
    ): EmbyServerAccount {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty()) throw IOException("请输入用户名")

        val probe = runCatching { probeServer(baseUrl, customHeaders) }.getOrNull()
        val resolvedBase = probe?.canonicalBaseUrl ?: normalizeServerUrl(baseUrl)
        if (resolvedBase.isEmpty()) throw IOException("服务器地址无效")

        val deviceId = existingAccount?.deviceId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "")
        val payload = JSONObject().apply {
            put("Username", cleanUser)
            put("Pw", password)
            put("Password", password)
        }
        val resp = EmbyHttp.postJson(
            url = EmbyHttp.buildUrl(resolvedBase, "/Users/AuthenticateByName"),
            json = payload.toString(),
            headers = EmbyHttp.buildAuthHeaders(deviceId = deviceId, customHeaders = customHeaders),
        )
        if (!resp.isSuccessful) {
            val detail = extractServerError(resp.body)
            throw IOException("登录失败 (HTTP ${resp.code})${if (detail.isNotBlank()) "：$detail" else ""}")
        }
        val json = JSONObject(resp.body)
        val token = json.optString("AccessToken").trim()
        val userObj = json.optJSONObject("User")
        val userId = userObj?.optString("Id")?.trim().orEmpty()
        val resolvedUsername = userObj?.optString("Name")?.trim().orEmpty().ifBlank { cleanUser }
        val serverId = json.optString("ServerId").ifBlank { probe?.serverId.orEmpty() }
        if (token.isEmpty() || userId.isEmpty()) {
            throw IOException("登录响应缺少 AccessToken 或 User.Id")
        }

        val kind = preferredKind ?: probe?.kind ?: MediaServerKind.EMBY
        return (existingAccount ?: EmbyServerAccount(deviceId = deviceId)).copy(
            name = existingAccount?.name?.takeIf { it.isNotBlank() }
                ?: probe?.serverName?.takeIf { it.isNotBlank() }
                ?: kind.label,
            kind = kind,
            baseUrl = resolvedBase,
            username = resolvedUsername,
            userId = userId,
            accessToken = token,
            authMode = EmbyAuthMode.PASSWORD,
            deviceId = deviceId,
            remoteServerId = serverId,
            serverVersion = probe?.version.orEmpty(),
            customHeaders = customHeaders,
        )
    }

    /** 发起 Jellyfin Quick Connect 快速连接，获取 6 位验证码与 Secret */
    suspend fun initiateQuickConnect(
        rawUrl: String,
        deviceId: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): Pair<String, QuickConnectSession> {
        val probe = runCatching { probeServer(rawUrl, customHeaders) }.getOrNull()
        val resolvedBase = probe?.canonicalBaseUrl ?: normalizeServerUrl(rawUrl)
        val headers = EmbyHttp.buildAuthHeaders(deviceId = deviceId, customHeaders = customHeaders)
        var resp = EmbyHttp.postJson(
            url = EmbyHttp.buildUrl(resolvedBase, "/QuickConnect/Initiate"),
            json = "{}",
            headers = headers,
        )
        if (!resp.isSuccessful) {
            resp = EmbyHttp.get(
                url = EmbyHttp.buildUrl(resolvedBase, "/QuickConnect/Initiate"),
                headers = headers,
            )
        }
        if (!resp.isSuccessful) {
            throw IOException("该服务器未开启或不支持 Quick Connect (HTTP ${resp.code})")
        }
        val json = JSONObject(resp.body)
        val code = json.optString("Code").trim()
        val secret = json.optString("Secret").trim()
        if (code.isEmpty() || secret.isEmpty()) {
            throw IOException("未获取到 Quick Connect 授权码")
        }
        return resolvedBase to QuickConnectSession(
            code = code,
            secret = secret,
            authenticated = json.optBoolean("Authenticated", false),
        )
    }

    /** 轮询 Quick Connect 授权状态 */
    suspend fun pollQuickConnect(
        baseUrl: String,
        secret: String,
        deviceId: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): QuickConnectSession {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(baseUrl, "/QuickConnect/Connect", mapOf("Secret" to secret)),
            headers = EmbyHttp.buildAuthHeaders(deviceId = deviceId, customHeaders = customHeaders),
        )
        if (!resp.isSuccessful) {
            throw IOException("Quick Connect 状态查询失败 (HTTP ${resp.code})")
        }
        val json = JSONObject(resp.body)
        return QuickConnectSession(
            code = json.optString("Code"),
            secret = json.optString("Secret").ifBlank { secret },
            authenticated = json.optBoolean("Authenticated", false),
        )
    }

    /** 使用已批准的 Quick Connect Secret 完成登录换取 AccessToken */
    suspend fun authenticateWithQuickConnect(
        baseUrl: String,
        secret: String,
        existingAccount: EmbyServerAccount? = null,
        customHeaders: Map<String, String> = emptyMap(),
    ): EmbyServerAccount {
        val probe = runCatching { probeServer(baseUrl, customHeaders) }.getOrNull()
        val resolvedBase = probe?.canonicalBaseUrl ?: normalizeServerUrl(baseUrl)
        val deviceId = existingAccount?.deviceId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "")
        val payload = JSONObject().put("Secret", secret)
        val resp = EmbyHttp.postJson(
            url = EmbyHttp.buildUrl(resolvedBase, "/Users/AuthenticateWithQuickConnect"),
            json = payload.toString(),
            headers = EmbyHttp.buildAuthHeaders(deviceId = deviceId, customHeaders = customHeaders),
        )
        if (!resp.isSuccessful) {
            throw IOException("Quick Connect 登录换票失败 (HTTP ${resp.code})")
        }
        val json = JSONObject(resp.body)
        val token = json.optString("AccessToken").trim()
        val userObj = json.optJSONObject("User")
        val userId = userObj?.optString("Id")?.trim().orEmpty()
        val username = userObj?.optString("Name")?.trim().orEmpty().ifBlank { "Jellyfin User" }
        if (token.isEmpty() || userId.isEmpty()) {
            throw IOException("Quick Connect 响应缺少 AccessToken 或 User.Id")
        }
        return (existingAccount ?: EmbyServerAccount(deviceId = deviceId)).copy(
            name = existingAccount?.name?.takeIf { it.isNotBlank() }
                ?: probe?.serverName?.takeIf { it.isNotBlank() }
                ?: "Jellyfin",
            kind = MediaServerKind.JELLYFIN,
            baseUrl = resolvedBase,
            username = username,
            userId = userId,
            accessToken = token,
            authMode = EmbyAuthMode.QUICK_CONNECT,
            deviceId = deviceId,
            remoteServerId = json.optString("ServerId").ifBlank { probe?.serverId.orEmpty() },
            serverVersion = probe?.version.orEmpty(),
            customHeaders = customHeaders,
        )
    }

    /** 使用 API Key 或现成 AccessToken 登录（支持自动匹配 User.Id） */
    suspend fun authenticateWithApiKey(
        rawUrl: String,
        apiKey: String,
        preferredUsernameOrId: String = "",
        preferredKind: MediaServerKind? = null,
        existingAccount: EmbyServerAccount? = null,
        customHeaders: Map<String, String> = emptyMap(),
    ): EmbyServerAccount {
        val cleanToken = apiKey.trim()
        if (cleanToken.isEmpty()) throw IOException("请输入 API Key 或 AccessToken")

        val probe = runCatching { probeServer(rawUrl, customHeaders) }.getOrNull()
        val resolvedBase = probe?.canonicalBaseUrl ?: normalizeServerUrl(rawUrl)
        val deviceId = existingAccount?.deviceId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "")
        val headers = EmbyHttp.buildAuthHeaders(
            deviceId = deviceId,
            accessToken = cleanToken,
            customHeaders = customHeaders,
        )

        var resolvedUserId = ""
        var resolvedUserName = ""

        // 1. 如果是用户级 AccessToken，/Users/Me 可直接返回当前用户
        val meResp = runCatching {
            EmbyHttp.get(EmbyHttp.buildUrl(resolvedBase, "/Users/Me"), headers = headers)
        }.getOrNull()
        if (meResp != null && meResp.isSuccessful && meResp.body.trimStart().startsWith("{")) {
            val me = JSONObject(meResp.body)
            resolvedUserId = me.optString("Id").trim()
            resolvedUserName = me.optString("Name").trim()
        }

        // 2. 如果是管理员全局 API Key，查询 /Users 列表匹配目标用户
        if (resolvedUserId.isEmpty()) {
            val usersResp = EmbyHttp.get(EmbyHttp.buildUrl(resolvedBase, "/Users"), headers = headers)
            if (usersResp.isSuccessful && usersResp.body.trimStart().startsWith("[")) {
                val arr = JSONArray(usersResp.body)
                val targetHint = preferredUsernameOrId.trim()
                for (i in 0 until arr.length()) {
                    val u = arr.optJSONObject(i) ?: continue
                    val id = u.optString("Id").trim()
                    val name = u.optString("Name").trim()
                    if (targetHint.isNotEmpty() &&
                        (id.equals(targetHint, ignoreCase = true) || name.equals(targetHint, ignoreCase = true))
                    ) {
                        resolvedUserId = id
                        resolvedUserName = name
                        break
                    }
                    if (resolvedUserId.isEmpty() && id.isNotEmpty()) {
                        resolvedUserId = id
                        resolvedUserName = name
                    }
                }
            }
        }

        // 3. 若用户显式填入了 UserId，直接按 /Users/{id} 验证
        if (resolvedUserId.isEmpty() && preferredUsernameOrId.isNotBlank()) {
            val directResp = EmbyHttp.get(
                EmbyHttp.buildUrl(resolvedBase, "/Users/${preferredUsernameOrId.trim()}"),
                headers = headers,
            )
            if (directResp.isSuccessful && directResp.body.trimStart().startsWith("{")) {
                val u = JSONObject(directResp.body)
                resolvedUserId = u.optString("Id").trim()
                resolvedUserName = u.optString("Name").trim()
            }
        }

        if (resolvedUserId.isEmpty()) {
            throw IOException("API Key 验证失败，请检查 Token 权限或填入对应的用户 ID")
        }

        val kind = preferredKind ?: probe?.kind ?: MediaServerKind.EMBY
        return (existingAccount ?: EmbyServerAccount(deviceId = deviceId)).copy(
            name = existingAccount?.name?.takeIf { it.isNotBlank() }
                ?: probe?.serverName?.takeIf { it.isNotBlank() }
                ?: kind.label,
            kind = kind,
            baseUrl = resolvedBase,
            username = resolvedUserName.ifBlank { "API Key" },
            userId = resolvedUserId,
            accessToken = cleanToken,
            authMode = EmbyAuthMode.API_KEY,
            deviceId = deviceId,
            remoteServerId = probe?.serverId.orEmpty(),
            serverVersion = probe?.version.orEmpty(),
            customHeaders = customHeaders,
        )
    }

    /** 获取用户媒体库分类视图（/Users/{userId}/Views） */
    suspend fun getUserViews(server: EmbyServerAccount): List<EmbyLibraryView> {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(server.baseUrl, "/Users/${server.userId}/Views"),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) throw IOException("获取媒体库失败 (HTTP ${resp.code})")
        return parseUserViewsJson(resp.body)
    }

    internal fun parseUserViewsJson(jsonText: String): List<EmbyLibraryView> {
        val root = JSONObject(jsonText)
        val items = root.optJSONArray("Items") ?: return emptyList()
        val views = ArrayList<EmbyLibraryView>(items.length())
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val colType = obj.optString("CollectionType").trim()
            // 排除纯直播电视或书籍库之外不支持播放的配置项（保留 movies/tvshows/boxsets/playlists/musicvideos/homevideos 及空类型的混合媒体库）
            if (colType.equals("livetv", ignoreCase = true) || colType.equals("books", ignoreCase = true)) continue
            val id = obj.optString("Id").trim()
            val name = obj.optString("Name").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val imageTags = obj.optJSONObject("ImageTags")
            val backdropTags = obj.optJSONArray("BackdropImageTags")
            views.add(
                EmbyLibraryView(
                    id = id,
                    name = name,
                    collectionType = colType,
                    primaryImageTag = imageTags?.optString("Primary").orEmpty(),
                    backdropImageTag = backdropTags?.optString(0).orEmpty(),
                ),
            )
        }
        return views
    }

    /** 继续观看（Resume）条目 */
    suspend fun getResumeItems(server: EmbyServerAccount, limit: Int = 16): List<EmbyMediaItem> {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Users/${server.userId}/Items/Resume",
                mapOf(
                    "Limit" to limit.toString(),
                    "Recursive" to "true",
                    "Fields" to ITEM_LIST_FIELDS,
                    "ImageTypeLimit" to "1",
                    "EnableImageTypes" to "Primary,Backdrop,Thumb,Logo",
                    "MediaTypes" to "Video",
                ),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) return emptyList()
        return parseItemsResponse(resp.body, server.id).items
    }

    /** 剧集接下来观看（Next Up） */
    suspend fun getNextUpItems(
        server: EmbyServerAccount,
        seriesId: String? = null,
        limit: Int = 16,
    ): List<EmbyMediaItem> {
        val resp = runCatching {
            EmbyHttp.get(
                url = EmbyHttp.buildUrl(
                    server.baseUrl,
                    "/Shows/NextUp",
                    mapOf(
                        "UserId" to server.userId,
                        "SeriesId" to seriesId,
                        "Limit" to limit.toString(),
                        "Fields" to ITEM_LIST_FIELDS,
                        "ImageTypeLimit" to "1",
                        "EnableImageTypes" to "Primary,Backdrop,Thumb",
                    ),
                ),
                headers = EmbyHttp.buildAuthHeaders(server),
            )
        }.getOrNull()
        if (resp == null || !resp.isSuccessful) return emptyList()
        return parseItemsResponse(resp.body, server.id).items
    }

    /** 指定媒体库最新入库条目（注意：/Items/Latest 直接返回 JSONArray 而非 {Items:[]}） */
    suspend fun getLatestItems(
        server: EmbyServerAccount,
        parentId: String? = null,
        limit: Int = 16,
    ): List<EmbyMediaItem> {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Users/${server.userId}/Items/Latest",
                mapOf(
                    "ParentId" to parentId,
                    "Limit" to limit.toString(),
                    "Fields" to ITEM_LIST_FIELDS,
                    "ImageTypeLimit" to "1",
                    "EnableImageTypes" to "Primary,Backdrop,Thumb",
                ),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) return emptyList()
        return parseItemsResponse(resp.body, server.id).items
    }

    /** 通用媒体列表查询（支持分页、排序、类型筛选、已看/未看/收藏状态与演职员过滤） */
    suspend fun getItems(
        server: EmbyServerAccount,
        parentId: String? = null,
        includeItemTypes: String? = "Movie,Series",
        sortBy: String = "DateCreated,SortName",
        sortOrder: String = "Descending",
        filters: String? = null, // IsUnplayed | IsPlayed | IsFavorite | IsResumable
        genres: String? = null,
        personIds: String? = null,
        searchTerm: String? = null,
        startIndex: Int = 0,
        limit: Int = 36,
        recursive: Boolean = true,
    ): EmbyPagedResult<EmbyMediaItem> {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Users/${server.userId}/Items",
                mapOf(
                    "ParentId" to parentId,
                    "IncludeItemTypes" to includeItemTypes,
                    "SortBy" to sortBy,
                    "SortOrder" to sortOrder,
                    "Filters" to filters,
                    "Genres" to genres,
                    "PersonIds" to personIds,
                    "SearchTerm" to searchTerm,
                    "StartIndex" to startIndex.coerceAtLeast(0).toString(),
                    "Limit" to limit.coerceAtLeast(1).toString(),
                    "Recursive" to recursive.toString(),
                    "Fields" to ITEM_LIST_FIELDS,
                    "ImageTypeLimit" to "1",
                    "EnableImageTypes" to "Primary,Backdrop,Thumb",
                ),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) throw IOException("读取媒体列表失败 (HTTP ${resp.code})")
        return parseItemsResponse(resp.body, server.id)
    }

    /**
     * 高召回媒体搜索：同时覆盖 /Users/{userId}/Items?SearchTerm=... 与 /Search/Hints 补充检索，
     * 自动过滤纯单集干扰并按 ID 去重（同时兼容 Emby 4.x 与 Jellyfin 10.8+）。
     */
    suspend fun searchMedia(
        server: EmbyServerAccount,
        keyword: String,
        startIndex: Int = 0,
        limit: Int = 36,
    ): EmbyPagedResult<EmbyMediaItem> {
        val clean = keyword.trim()
        if (clean.isEmpty()) return EmbyPagedResult(emptyList(), 0)
        val primary = runCatching {
            getItems(
                server = server,
                includeItemTypes = "Movie,Series,BoxSet",
                searchTerm = clean,
                sortBy = "SortName",
                sortOrder = "Ascending",
                startIndex = startIndex,
                limit = limit,
                recursive = true,
            )
        }.getOrNull()
        if (primary != null && (primary.items.isNotEmpty() || startIndex > 0)) {
            return primary
        }
        // Fallback to /Search/Hints for Emby/Jellyfin deployments where SearchTerm on /Items is restricted
        val hintsResp = runCatching {
            EmbyHttp.get(
                url = EmbyHttp.buildUrl(
                    server.baseUrl,
                    "/Search/Hints",
                    mapOf(
                        "UserId" to server.userId,
                        "SearchTerm" to clean,
                        "IncludeItemTypes" to "Movie,Series,BoxSet",
                        "Limit" to limit.coerceAtLeast(1).toString(),
                    ),
                ),
                headers = EmbyHttp.buildAuthHeaders(server),
            )
        }.getOrNull()
        if (hintsResp == null || !hintsResp.isSuccessful || !hintsResp.body.trimStart().startsWith("{")) {
            return primary ?: EmbyPagedResult(emptyList(), 0)
        }
        val root = JSONObject(hintsResp.body)
        val arr = root.optJSONArray("SearchHints") ?: return primary ?: EmbyPagedResult(emptyList(), 0)
        val items = ArrayList<EmbyMediaItem>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val h = arr.optJSONObject(i) ?: continue
            val id = h.optString("ItemId").ifBlank { h.optString("Id") }.trim()
            val name = h.optString("Name").trim()
            val type = h.optString("Type").trim()
            if (id.isEmpty() || name.isEmpty() || !seen.add(id)) continue
            items.add(
                EmbyMediaItem(
                    id = id,
                    serverId = server.id,
                    name = name,
                    type = type.ifBlank { "Movie" },
                    productionYear = h.optInt("ProductionYear", 0),
                    primaryImageTag = h.optString("PrimaryImageTag"),
                    backdropImageTag = h.optString("BackdropImageTag"),
                    thumbImageTag = h.optString("ThumbImageTag"),
                    runTimeTicks = h.optLong("RunTimeTicks", 0L),
                    seriesId = h.optString("SeriesId"),
                    seriesName = h.optString("Series"),
                ),
            )
        }
        return EmbyPagedResult(items, root.optInt("TotalRecordCount", items.size).coerceAtLeast(items.size))
    }

    /** 获取媒体库下的所有流派标签（/Genres） */
    suspend fun getGenres(server: EmbyServerAccount, parentId: String? = null): List<String> = runCatching {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Genres",
                mapOf(
                    "UserId" to server.userId,
                    "ParentId" to parentId,
                    "SortBy" to "SortName",
                    "SortOrder" to "Ascending",
                    "Recursive" to "true",
                ),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) return@runCatching emptyList()
        val arr = JSONObject(resp.body).optJSONArray("Items") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val name = arr.optJSONObject(i)?.optString("Name")?.trim().orEmpty()
                if (name.isNotEmpty()) add(name)
            }
        }
    }.getOrDefault(emptyList())

    /** 获取单个条目的完整详情（含多版本 MediaSources、音视频字幕流、演员表、ProviderIds） */
    suspend fun getItemDetail(server: EmbyServerAccount, itemId: String): EmbyMediaItem {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Users/${server.userId}/Items/$itemId",
                mapOf("Fields" to ITEM_DETAIL_FIELDS),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) throw IOException("获取影片详情失败 (HTTP ${resp.code})")
        return parseMediaItemJson(JSONObject(resp.body), server.id)
    }

    /** 获取剧集的全部季列表 */
    suspend fun getSeasons(server: EmbyServerAccount, seriesId: String): List<EmbyMediaItem> {
        val resp = runCatching {
            EmbyHttp.get(
                url = EmbyHttp.buildUrl(
                    server.baseUrl,
                    "/Shows/$seriesId/Seasons",
                    mapOf(
                        "UserId" to server.userId,
                        "Fields" to "Overview,ChildCount,RecursiveItemCount,PrimaryImageAspectRatio",
                    ),
                ),
                headers = EmbyHttp.buildAuthHeaders(server),
            )
        }.getOrNull()
        val parsed = if (resp != null && resp.isSuccessful) {
            parseItemsResponse(resp.body, server.id).items
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty()) return parsed
        return getItems(
            server = server,
            parentId = seriesId,
            includeItemTypes = "Season",
            sortBy = "IndexNumber,SortName",
            sortOrder = "Ascending",
            limit = 100,
            recursive = false,
        ).items
    }

    /** 获取某部剧（或指定季）的全部单集 */
    suspend fun getEpisodes(
        server: EmbyServerAccount,
        seriesId: String,
        seasonId: String? = null,
    ): List<EmbyMediaItem> {
        val resp = runCatching {
            EmbyHttp.get(
                url = EmbyHttp.buildUrl(
                    server.baseUrl,
                    "/Shows/$seriesId/Episodes",
                    mapOf(
                        "UserId" to server.userId,
                        "SeasonId" to seasonId,
                        "Fields" to "Overview,MediaSources,MediaStreams,PrimaryImageAspectRatio,PremiereDate,CommunityRating",
                        "Limit" to "1000",
                    ),
                ),
                headers = EmbyHttp.buildAuthHeaders(server),
            )
        }.getOrNull()
        val parsed = if (resp != null && resp.isSuccessful) {
            parseItemsResponse(resp.body, server.id).items
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty()) return parsed
        return getItems(
            server = server,
            parentId = seasonId ?: seriesId,
            includeItemTypes = "Episode,Video",
            sortBy = "ParentIndexNumber,IndexNumber,SortName",
            sortOrder = "Ascending",
            limit = 1000,
            recursive = seasonId == null,
        ).items
    }

    /** 相似影片推荐 */
    suspend fun getSimilarItems(
        server: EmbyServerAccount,
        itemId: String,
        limit: Int = 12,
    ): List<EmbyMediaItem> = runCatching {
        val resp = EmbyHttp.get(
            url = EmbyHttp.buildUrl(
                server.baseUrl,
                "/Items/$itemId/Similar",
                mapOf(
                    "UserId" to server.userId,
                    "Limit" to limit.toString(),
                    "Fields" to "PrimaryImageAspectRatio,ProductionYear,CommunityRating",
                ),
            ),
            headers = EmbyHttp.buildAuthHeaders(server),
        )
        if (!resp.isSuccessful) return@runCatching emptyList()
        parseItemsResponse(resp.body, server.id).items
    }.getOrDefault(emptyList())

    /** 切换红心收藏状态（同步至 Emby / Jellyfin 服务端） */
    suspend fun setFavorite(server: EmbyServerAccount, itemId: String, favorite: Boolean): Boolean {
        val url = EmbyHttp.buildUrl(server.baseUrl, "/Users/${server.userId}/FavoriteItems/$itemId")
        val headers = EmbyHttp.buildAuthHeaders(server)
        val resp = if (favorite) EmbyHttp.postJson(url, "{}", headers) else EmbyHttp.delete(url, headers)
        return resp.isSuccessful
    }

    /** 切换已看 / 未看状态（同步至 Emby / Jellyfin 服务端） */
    suspend fun setPlayed(server: EmbyServerAccount, itemId: String, played: Boolean): Boolean {
        val url = EmbyHttp.buildUrl(server.baseUrl, "/Users/${server.userId}/PlayedItems/$itemId")
        val headers = EmbyHttp.buildAuthHeaders(server)
        val resp = if (played) EmbyHttp.postJson(url, "{}", headers) else EmbyHttp.delete(url, headers)
        return resp.isSuccessful
    }

    /**
     * 解析实际可播放的视频流地址（支持原画直连、STRM 302 直链、HLS 自适应实时转码以及外挂字幕提取）
     */
    suspend fun resolvePlaybackStream(
        server: EmbyServerAccount,
        itemId: String,
        mediaSourceId: String? = null,
        profile: EmbyTranscodeProfile = server.defaultProfile,
    ): EmbyResolvedStream {
        val headers = EmbyHttp.buildAuthHeaders(server)
        val forceTranscode = profile != EmbyTranscodeProfile.DIRECT
        val playbackReq = buildPlaybackInfoPayload(
            userId = server.userId,
            mediaSourceId = mediaSourceId,
            profile = profile,
        )
        val pbResp = runCatching {
            EmbyHttp.postJson(
                url = EmbyHttp.buildUrl(
                    server.baseUrl,
                    "/Items/$itemId/PlaybackInfo",
                    mapOf(
                        "UserId" to server.userId,
                        "AutoOpenLiveStream" to "true",
                        "IsPlayback" to "true",
                        "MediaSourceId" to mediaSourceId,
                        "MaxStreamingBitrate" to if (forceTranscode) profile.maxBitrateBps.toString() else "140000000",
                    ),
                ),
                json = playbackReq.toString(),
                headers = headers,
            )
        }.getOrNull()

        var playSessionId = UUID.randomUUID().toString().replace("-", "")
        val playbackSources = if (pbResp != null && pbResp.isSuccessful && pbResp.body.trimStart().startsWith("{")) {
            val root = JSONObject(pbResp.body)
            playSessionId = root.optString("PlaySessionId").ifBlank { playSessionId }
            parseMediaSources(root.optJSONArray("MediaSources"), playSessionId)
        } else {
            emptyList()
        }

        // 若 PlaybackInfo 被精简反代拦截，回退到条目详情中的 MediaSources
        val detailItem = runCatching { getItemDetail(server, itemId) }.getOrNull()
        val candidates = playbackSources.ifEmpty { detailItem?.mediaSources.orEmpty() }
        val chosenSource = candidates.firstOrNull { !mediaSourceId.isNullOrBlank() && it.id == mediaSourceId }
            ?: candidates.firstOrNull()

        val resolvedSourceId = chosenSource?.id?.takeIf { it.isNotBlank() } ?: mediaSourceId.orEmpty().ifBlank { itemId }
        val playBase = server.effectivePlaybackBaseUrl

        val (finalUrl, isTranscoding) = buildStreamUrl(
            server = server,
            playBase = playBase,
            itemId = itemId,
            source = chosenSource,
            resolvedSourceId = resolvedSourceId,
            playSessionId = playSessionId,
            profile = profile,
        )

        val subtitles = extractExternalSubtitles(
            server = server,
            playBase = playBase,
            itemId = itemId,
            resolvedSourceId = resolvedSourceId,
            source = chosenSource,
            includeEmbedded = isTranscoding,
        )

        val playHeaders = LinkedHashMap<String, String>().apply {
            put("User-Agent", "${EmbyHttp.CLIENT_NAME}/${EmbyHttp.CLIENT_VERSION} (Android)")
            // 若最终播放地址仍然指向当前服务器域名，附带认证头；若是 STRM 302 网盘外部直链则避免污染签名头
            if (isSameHost(finalUrl, playBase) || isSameHost(finalUrl, server.baseUrl)) {
                put("X-Emby-Token", server.accessToken)
                server.customHeaders.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
            }
        }

        return EmbyResolvedStream(
            playUrl = finalUrl,
            headers = playHeaders,
            subtitles = subtitles,
            startPositionMs = detailItem?.resumePositionMs ?: 0L,
            mediaSourceId = resolvedSourceId,
            playSessionId = playSessionId,
            isTranscoding = isTranscoding,
        )
    }

    internal fun buildStreamUrl(
        server: EmbyServerAccount,
        playBase: String,
        itemId: String,
        source: EmbyMediaSource?,
        resolvedSourceId: String,
        playSessionId: String,
        profile: EmbyTranscodeProfile,
    ): Pair<String, Boolean> {
        val forceTranscode = profile != EmbyTranscodeProfile.DIRECT
        if (forceTranscode) {
            if (source != null && source.transcodingUrl.isNotBlank()) {
                return ensureApiKeyOnServerUrl(playBase, source.transcodingUrl, server.accessToken) to true
            }
            val hlsUrl = EmbyHttp.buildUrl(
                playBase,
                "/Videos/$itemId/master.m3u8",
                mapOf(
                    "MediaSourceId" to resolvedSourceId,
                    "DeviceId" to server.deviceId,
                    "PlaySessionId" to playSessionId,
                    "VideoCodec" to "h264",
                    "AudioCodec" to "aac",
                    "VideoBitrate" to (profile.maxBitrateBps - 192_000).coerceAtLeast(500_000).toString(),
                    "AudioBitrate" to "192000",
                    "MaxHeight" to profile.maxHeight.takeIf { it > 0 }?.toString(),
                    "TranscodingMaxAudioChannels" to "2",
                    "SegmentContainer" to "ts",
                    "MinSegments" to "1",
                    "BreakOnNonKeyFrames" to "true",
                    "api_key" to server.accessToken,
                ),
            )
            return hlsUrl to true
        }

        // 1. STRM / HTTP 外部直链源（如 Alist / 115 / 网盘 302）
        if (source != null && source.protocol.equals("Http", ignoreCase = true) &&
            (source.path.startsWith("http://", ignoreCase = true) || source.path.startsWith("https://", ignoreCase = true))
        ) {
            return source.path to false
        }

        // 2. PlaybackInfo 返回的 DirectStreamUrl
        if (source != null && source.directStreamUrl.isNotBlank()) {
            return ensureApiKeyOnServerUrl(playBase, source.directStreamUrl, server.accessToken) to false
        }

        // 3. 标准静态原画直连（保留容器后缀以帮助 ExoPlayer / Media3 精准识别 MKV/MP4/TS 提取器）
        val ext = source?.container
            ?.substringBefore(',')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.matches(Regex("[a-z0-9]{2,5}")) }
            ?: "mkv"
        val directUrl = EmbyHttp.buildUrl(
            playBase,
            "/Videos/$itemId/stream.$ext",
            mapOf(
                "Static" to "true",
                "mediaSourceId" to resolvedSourceId,
                "DeviceId" to server.deviceId,
                "PlaySessionId" to playSessionId,
                "api_key" to server.accessToken,
            ),
        )
        return directUrl to false
    }

    internal fun extractExternalSubtitles(
        server: EmbyServerAccount,
        playBase: String,
        itemId: String,
        resolvedSourceId: String,
        source: EmbyMediaSource?,
        includeEmbedded: Boolean = true,
    ): List<Pair<String, String>> {
        if (source == null) return emptyList()
        val supportedTextSubCodecs = setOf("ass", "ssa", "srt", "subrip", "vtt", "webvtt", "smi", "sami", "ttml")
        val list = ArrayList<Pair<String, String>>()
        for (stream in source.subtitleStreams) {
            // 原画直连 (Static=true) 模式下容器内嵌字幕直接由 ExoPlayer / MPV 原生解复用，无需再走服务端 /Subtitles 提取接口（反代/STRM 服常返回 404）
            if (!includeEmbedded && !stream.isExternal && stream.deliveryUrl.isBlank()) {
                continue
            }
            val codecLower = stream.codec.lowercase(Locale.ROOT)
            val isText = stream.isTextSubtitleStream || stream.isExternal || codecLower in supportedTextSubCodecs
            if (!isText || codecLower.contains("pgs") || codecLower.contains("dvdsub") || codecLower.contains("dvbsub")) {
                continue
            }
            val ext = when (codecLower) {
                "subrip", "srt" -> "srt"
                "ass" -> "ass"
                "ssa" -> "ssa"
                "webvtt", "vtt" -> "vtt"
                else -> if (codecLower.matches(Regex("[a-z0-9]{2,5}"))) codecLower else "srt"
            }
            val subUrl = if (stream.deliveryUrl.isNotBlank()) {
                ensureApiKeyOnServerUrl(playBase, stream.deliveryUrl, server.accessToken)
            } else {
                EmbyHttp.buildUrl(
                    playBase,
                    "/Videos/$itemId/$resolvedSourceId/Subtitles/${stream.index}/Stream.$ext",
                    mapOf("api_key" to server.accessToken),
                )
            }
            list.add(subUrl to stream.readableSubtitleLabel)
        }
        return list
    }

    /** 回传起播会话到 Emby / Jellyfin 服务端（/Sessions/Playing） */
    suspend fun reportPlaybackStart(
        server: EmbyServerAccount,
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        isTranscoding: Boolean,
    ) {
        val body = JSONObject().apply {
            put("ItemId", itemId)
            if (mediaSourceId.isNotBlank()) put("MediaSourceId", mediaSourceId)
            if (playSessionId.isNotBlank()) put("PlaySessionId", playSessionId)
            put("PositionTicks", positionTicks.coerceAtLeast(0L))
            put("CanSeek", true)
            put("IsPaused", false)
            put("IsMuted", false)
            put("PlayMethod", if (isTranscoding) "Transcode" else "DirectStream")
        }
        runCatching {
            EmbyHttp.postJson(
                url = EmbyHttp.buildUrl(server.baseUrl, "/Sessions/Playing"),
                json = body.toString(),
                headers = EmbyHttp.buildAuthHeaders(server),
                connectTimeoutMs = 5_000,
                readTimeoutMs = 6_000,
            )
        }
    }

    /** 实时回传播放进度（/Sessions/Playing/Progress） */
    suspend fun reportPlaybackProgress(
        server: EmbyServerAccount,
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        isPaused: Boolean = false,
        isTranscoding: Boolean = false,
    ) {
        val body = JSONObject().apply {
            put("ItemId", itemId)
            if (mediaSourceId.isNotBlank()) put("MediaSourceId", mediaSourceId)
            if (playSessionId.isNotBlank()) put("PlaySessionId", playSessionId)
            put("PositionTicks", positionTicks.coerceAtLeast(0L))
            put("CanSeek", true)
            put("IsPaused", isPaused)
            put("EventName", "TimeUpdate")
            put("PlayMethod", if (isTranscoding) "Transcode" else "DirectStream")
        }
        runCatching {
            EmbyHttp.postJson(
                url = EmbyHttp.buildUrl(server.baseUrl, "/Sessions/Playing/Progress"),
                json = body.toString(),
                headers = EmbyHttp.buildAuthHeaders(server),
                connectTimeoutMs = 5_000,
                readTimeoutMs = 6_000,
            )
        }
    }

    /** 回传停止播放会话（/Sessions/Playing/Stopped） */
    suspend fun reportPlaybackStopped(
        server: EmbyServerAccount,
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
    ) {
        val body = JSONObject().apply {
            put("ItemId", itemId)
            if (mediaSourceId.isNotBlank()) put("MediaSourceId", mediaSourceId)
            if (playSessionId.isNotBlank()) put("PlaySessionId", playSessionId)
            put("PositionTicks", positionTicks.coerceAtLeast(0L))
        }
        runCatching {
            EmbyHttp.postJson(
                url = EmbyHttp.buildUrl(server.baseUrl, "/Sessions/Playing/Stopped"),
                json = body.toString(),
                headers = EmbyHttp.buildAuthHeaders(server),
                connectTimeoutMs = 5_000,
                readTimeoutMs = 6_000,
            )
        }
    }

    // ====================== 海报 / 剧照 / 演员头像地址生成 ======================

    fun posterUrl(server: EmbyServerAccount, item: EmbyMediaItem, maxWidth: Int = 480): String {
        val targetId: String
        val tag: String
        if (item.isEpisode && item.seriesId.isNotBlank() && item.seriesPrimaryImageTag.isNotBlank()) {
            targetId = item.seriesId
            tag = item.seriesPrimaryImageTag
        } else if (item.primaryImageTag.isNotBlank()) {
            targetId = item.id
            tag = item.primaryImageTag
        } else if (item.seriesId.isNotBlank()) {
            targetId = item.seriesId
            tag = item.seriesPrimaryImageTag
        } else {
            return backdropOrThumbUrl(server, item, maxWidth)
        }
        return EmbyHttp.buildUrl(
            server.baseUrl,
            "/Items/$targetId/Images/Primary",
            mapOf(
                "maxWidth" to maxWidth.toString(),
                "quality" to "90",
                "tag" to tag.takeIf { it.isNotBlank() },
                "api_key" to server.accessToken,
            ),
        )
    }

    /** 16:9 横版缩略图/剧照地址（适合「继续观看」、单集封面及详情头图） */
    fun backdropOrThumbUrl(server: EmbyServerAccount, item: EmbyMediaItem, maxWidth: Int = 960): String {
        val (targetId, imgType, tag) = when {
            item.isEpisode && item.primaryImageTag.isNotBlank() ->
                Triple(item.id, "Primary", item.primaryImageTag)
            item.backdropImageTag.isNotBlank() ->
                Triple(item.id, "Backdrop/0", item.backdropImageTag)
            item.thumbImageTag.isNotBlank() ->
                Triple(item.id, "Thumb", item.thumbImageTag)
            item.parentBackdropItemId.isNotBlank() ->
                Triple(item.parentBackdropItemId, "Backdrop/0", item.parentBackdropImageTag)
            item.parentThumbItemId.isNotBlank() ->
                Triple(item.parentThumbItemId, "Thumb", item.parentThumbImageTag)
            item.primaryImageTag.isNotBlank() ->
                Triple(item.id, "Primary", item.primaryImageTag)
            else -> return ""
        }
        return EmbyHttp.buildUrl(
            server.baseUrl,
            "/Items/$targetId/Images/$imgType",
            mapOf(
                "maxWidth" to maxWidth.toString(),
                "quality" to "86",
                "tag" to tag.takeIf { it.isNotBlank() },
                "api_key" to server.accessToken,
            ),
        )
    }

    fun logoUrl(server: EmbyServerAccount, item: EmbyMediaItem, maxWidth: Int = 500): String {
        val (targetId, tag) = when {
            item.logoImageTag.isNotBlank() -> item.id to item.logoImageTag
            item.parentLogoItemId.isNotBlank() -> item.parentLogoItemId to item.parentLogoImageTag
            else -> return ""
        }
        return EmbyHttp.buildUrl(
            server.baseUrl,
            "/Items/$targetId/Images/Logo",
            mapOf(
                "maxWidth" to maxWidth.toString(),
                "tag" to tag.takeIf { it.isNotBlank() },
                "api_key" to server.accessToken,
            ),
        )
    }

    fun personImageUrl(server: EmbyServerAccount, person: EmbyPerson, maxWidth: Int = 240): String {
        if (person.primaryImageTag.isBlank()) return ""
        return EmbyHttp.buildUrl(
            server.baseUrl,
            "/Items/${person.id}/Images/Primary",
            mapOf(
                "maxWidth" to maxWidth.toString(),
                "quality" to "85",
                "tag" to person.primaryImageTag,
                "api_key" to server.accessToken,
            ),
        )
    }

    // ====================== JSON 解析辅助 ======================

    internal fun parseItemsResponse(jsonText: String, serverId: String): EmbyPagedResult<EmbyMediaItem> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return EmbyPagedResult(emptyList(), 0)
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            val list = ArrayList<EmbyMediaItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(parseMediaItemJson(obj, serverId))
            }
            return EmbyPagedResult(list, list.size)
        }
        val root = JSONObject(trimmed)
        val arr = root.optJSONArray("Items") ?: JSONArray()
        val list = ArrayList<EmbyMediaItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(parseMediaItemJson(obj, serverId))
        }
        val total = root.optInt("TotalRecordCount", list.size).coerceAtLeast(list.size)
        return EmbyPagedResult(list, total)
    }

    internal fun parseMediaItemJson(obj: JSONObject, serverId: String): EmbyMediaItem {
        val userData = obj.optJSONObject("UserData")
        val imageTags = obj.optJSONObject("ImageTags")
        val backdropTags = obj.optJSONArray("BackdropImageTags")
        val parentBackdropTags = obj.optJSONArray("ParentBackdropImageTags")

        val providerIds = LinkedHashMap<String, String>()
        val providersObj = obj.optJSONObject("ProviderIds")
        providersObj?.keys()?.forEach { key ->
            val value = providersObj.optString(key).trim()
            if (key.isNotBlank() && value.isNotBlank()) providerIds[key] = value
        }

        val studios = ArrayList<String>()
        val studiosArr = obj.optJSONArray("Studios")
        if (studiosArr != null) {
            for (i in 0 until studiosArr.length()) {
                val s = studiosArr.optJSONObject(i)?.optString("Name")?.trim()
                    ?: studiosArr.optString(i).trim()
                if (s.isNotBlank()) studios.add(s)
            }
        }

        val people = ArrayList<EmbyPerson>()
        val peopleArr = obj.optJSONArray("People")
        if (peopleArr != null) {
            for (i in 0 until minOf(peopleArr.length(), 24)) {
                val p = peopleArr.optJSONObject(i) ?: continue
                val pid = p.optString("Id").trim()
                val pname = p.optString("Name").trim()
                if (pid.isEmpty() || pname.isEmpty()) continue
                people.add(
                    EmbyPerson(
                        id = pid,
                        name = pname,
                        role = p.optString("Role").trim(),
                        type = p.optString("Type", "Actor"),
                        primaryImageTag = p.optString("PrimaryImageTag").trim(),
                    ),
                )
            }
        }

        val mediaSources = parseMediaSources(obj.optJSONArray("MediaSources"))

        return EmbyMediaItem(
            id = obj.optString("Id").trim(),
            serverId = serverId,
            name = obj.optString("Name").trim(),
            originalTitle = obj.optString("OriginalTitle").trim(),
            type = obj.optString("Type", "Movie").trim(),
            seriesId = obj.optString("SeriesId").trim(),
            seriesName = obj.optString("SeriesName").trim(),
            seasonId = obj.optString("SeasonId").trim(),
            seasonName = obj.optString("SeasonName").trim(),
            parentIndexNumber = if (obj.has("ParentIndexNumber") && !obj.isNull("ParentIndexNumber")) obj.optInt("ParentIndexNumber") else null,
            indexNumber = if (obj.has("IndexNumber") && !obj.isNull("IndexNumber")) obj.optInt("IndexNumber") else null,
            productionYear = obj.optInt("ProductionYear", 0),
            premiereDate = obj.optString("PremiereDate").take(10),
            communityRating = obj.optDouble("CommunityRating", 0.0).let { if (it.isNaN()) 0.0 else it },
            criticRating = obj.optInt("CriticRating", 0),
            officialRating = obj.optString("OfficialRating").trim(),
            overview = obj.optString("Overview").trim(),
            tagline = obj.optJSONArray("Taglines")?.optString(0)?.trim().orEmpty(),
            genres = obj.optJSONArray("Genres").toStringList(),
            studios = studios,
            runTimeTicks = obj.optLong("RunTimeTicks", 0L),
            played = userData?.optBoolean("Played", false) ?: false,
            playCount = userData?.optInt("PlayCount", 0) ?: 0,
            isFavorite = userData?.optBoolean("IsFavorite", false) ?: false,
            playbackPositionTicks = userData?.optLong("PlaybackPositionTicks", 0L) ?: 0L,
            playedPercentage = userData?.optDouble("PlayedPercentage", 0.0)?.let { if (it.isNaN()) 0.0 else it } ?: 0.0,
            unplayedItemCount = userData?.optInt("UnplayedItemCount", 0) ?: 0,
            childCount = obj.optInt("ChildCount", 0),
            recursiveItemCount = obj.optInt("RecursiveItemCount", 0),
            primaryImageTag = imageTags?.optString("Primary").orEmpty(),
            backdropImageTag = backdropTags?.optString(0).orEmpty(),
            parentBackdropItemId = obj.optString("ParentBackdropItemId").trim(),
            parentBackdropImageTag = parentBackdropTags?.optString(0).orEmpty(),
            thumbImageTag = imageTags?.optString("Thumb").orEmpty(),
            parentThumbItemId = obj.optString("ParentThumbItemId").trim(),
            parentThumbImageTag = obj.optString("ParentThumbImageTag").trim(),
            seriesPrimaryImageTag = obj.optString("SeriesPrimaryImageTag").trim(),
            logoImageTag = imageTags?.optString("Logo").orEmpty(),
            parentLogoItemId = obj.optString("ParentLogoItemId").trim(),
            parentLogoImageTag = obj.optString("ParentLogoImageTag").trim(),
            mediaSources = mediaSources,
            people = people,
            providerIds = providerIds,
        )
    }

    private fun parseMediaSources(arr: JSONArray?, fallbackSessionId: String = ""): List<EmbyMediaSource> {
        if (arr == null) return emptyList()
        val list = ArrayList<EmbyMediaSource>(arr.length())
        for (i in 0 until arr.length()) {
            val ms = arr.optJSONObject(i) ?: continue
            val streamsArr = ms.optJSONArray("MediaStreams")
            val streams = ArrayList<EmbyMediaStream>(streamsArr?.length() ?: 0)
            if (streamsArr != null) {
                for (j in 0 until streamsArr.length()) {
                    val st = streamsArr.optJSONObject(j) ?: continue
                    streams.add(
                        EmbyMediaStream(
                            index = st.optInt("Index", j),
                            type = st.optString("Type"),
                            codec = st.optString("Codec"),
                            language = st.optString("Language"),
                            displayTitle = st.optString("DisplayTitle"),
                            title = st.optString("Title"),
                            profile = st.optString("Profile"),
                            videoRange = st.optString("VideoRange"),
                            videoRangeType = st.optString("VideoRangeType"),
                            videoDoViTitle = st.optString("VideoDoViTitle"),
                            width = st.optInt("Width", 0),
                            height = st.optInt("Height", 0),
                            channels = st.optInt("Channels", 0),
                            channelLayout = st.optString("ChannelLayout"),
                            bitRate = st.optLong("BitRate", 0L),
                            isDefault = st.optBoolean("IsDefault", false),
                            isForced = st.optBoolean("IsForced", false),
                            isExternal = st.optBoolean("IsExternal", false),
                            deliveryUrl = st.optString("DeliveryUrl"),
                            isTextSubtitleStream = st.optBoolean("IsTextSubtitleStream", false),
                        ),
                    )
                }
            }
            list.add(
                EmbyMediaSource(
                    id = ms.optString("Id").trim(),
                    name = ms.optString("Name").trim(),
                    path = ms.optString("Path").trim(),
                    protocol = ms.optString("Protocol", "File"),
                    container = ms.optString("Container").trim(),
                    sizeBytes = ms.optLong("Size", 0L),
                    bitrate = ms.optLong("Bitrate", 0L),
                    runTimeTicks = ms.optLong("RunTimeTicks", 0L),
                    supportsDirectPlay = ms.optBoolean("SupportsDirectPlay", true),
                    supportsDirectStream = ms.optBoolean("SupportsDirectStream", true),
                    supportsTranscoding = ms.optBoolean("SupportsTranscoding", true),
                    directStreamUrl = ms.optString("DirectStreamUrl").trim(),
                    transcodingUrl = ms.optString("TranscodingUrl").trim(),
                    eTag = ms.optString("ETag").trim(),
                    playSessionId = fallbackSessionId,
                    streams = streams,
                ),
            )
        }
        return list
    }

    private fun buildPlaybackInfoPayload(
        userId: String,
        mediaSourceId: String?,
        profile: EmbyTranscodeProfile,
    ): JSONObject {
        val forceTranscode = profile != EmbyTranscodeProfile.DIRECT
        val directPlayProfiles = JSONArray()
        if (!forceTranscode) {
            directPlayProfiles.put(
                JSONObject().apply {
                    put("Type", "Video")
                    put("Container", "mkv,mp4,m4v,mov,avi,ts,m2ts,webm,flv,mpg,mpeg,ogv,3gp")
                },
            )
        }
        val transcodingProfiles = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("Container", "ts")
                    put("Type", "Video")
                    put("VideoCodec", "h264")
                    put("AudioCodec", "aac,mp3")
                    put("Protocol", "hls")
                    put("Context", "Streaming")
                    put("MaxAudioChannels", "2")
                    put("MinSegments", 1)
                    put("BreakOnNonKeyFrames", true)
                },
            )
        }
        val subtitleProfiles = JSONArray().apply {
            listOf("srt", "ass", "ssa", "vtt", "subrip").forEach { fmt ->
                put(JSONObject().put("Format", fmt).put("Method", "External"))
                put(JSONObject().put("Format", fmt).put("Method", "Embed"))
            }
        }
        val deviceProfile = JSONObject().apply {
            put("Name", "Koreplay Android")
            put("MaxStreamingBitrate", if (forceTranscode) profile.maxBitrateBps else 140_000_000)
            put("DirectPlayProfiles", directPlayProfiles)
            put("TranscodingProfiles", transcodingProfiles)
            put("SubtitleProfiles", subtitleProfiles)
        }
        return JSONObject().apply {
            put("UserId", userId)
            if (!mediaSourceId.isNullOrBlank()) put("MediaSourceId", mediaSourceId)
            put("AutoOpenLiveStream", true)
            put("DeviceProfile", deviceProfile)
        }
    }

    private fun ensureApiKeyOnServerUrl(playBase: String, rawPathOrUrl: String, accessToken: String): String {
        val trimmed = rawPathOrUrl.trim()
        val full = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else if (trimmed.startsWith("/")) {
            // 若 playBase 已带 /emby 或 /jellyfin 前缀，且 DirectStreamUrl 也重复带了同名前缀，避免双拼
            val baseClean = playBase.trimEnd('/')
            val baseTail = baseClean.substringAfterLast('/', "")
            if (baseTail.equals("emby", ignoreCase = true) && trimmed.startsWith("/emby/", ignoreCase = true)) {
                baseClean + trimmed.removePrefix("/emby").removePrefix("/EMBY")
            } else if (baseTail.equals("jellyfin", ignoreCase = true) && trimmed.startsWith("/jellyfin/", ignoreCase = true)) {
                baseClean + trimmed.removePrefix("/jellyfin").removePrefix("/JELLYFIN")
            } else {
                baseClean + trimmed
            }
        } else {
            "${playBase.trimEnd('/')}/$trimmed"
        }
        if (accessToken.isBlank() || full.contains("api_key=", ignoreCase = true) || !isSameHost(full, playBase)) {
            return full
        }
        val sep = if (full.contains('?')) "&" else "?"
        return "${full}${sep}api_key=$accessToken"
    }

    private fun isSameHost(urlA: String, urlB: String): Boolean = runCatching {
        val a = java.net.URL(urlA)
        val b = java.net.URL(urlB)
        a.host.equals(b.host, ignoreCase = true)
    }.getOrDefault(false)

    private fun extractServerError(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = JSONObject(trimmed)
                for (k in listOf("Message", "message", "detail", "title", "ErrorMessage")) {
                    val v = obj.optString(k).trim()
                    if (v.isNotEmpty()) return v.take(120)
                }
            }
        }
        return if (trimmed.startsWith("<")) "" else trimmed.lineSequence().firstOrNull().orEmpty().take(120)
    }
}
