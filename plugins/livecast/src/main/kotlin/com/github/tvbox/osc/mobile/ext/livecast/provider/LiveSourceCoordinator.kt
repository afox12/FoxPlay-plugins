package com.github.tvbox.osc.mobile.ext.livecast.provider

import android.content.Context
import com.github.tvbox.osc.mobile.ext.livecast.engine.JsLivePlatformSandbox
import com.github.tvbox.osc.mobile.ext.livecast.engine.JsonLivePlatformEngine
import com.github.tvbox.osc.mobile.ext.livecast.engine.M3uLiveSourceEngine
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveCategoryGroup
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveDanmakuMessage
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveResolvedPlayback
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomPage
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSourceKind
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveSourceHealthResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class LiveSearchStatusFilter(val label: String) {
    ALL("全部"),
    LIVE_ONLY("直播中"),
    HIGH_HEAT("高热度"),
}

data class LiveSearchSessionState(
    val query: String = "",
    val executedQuery: String = "",
    val searching: Boolean = false,
    val rooms: List<LiveRoomItem> = emptyList(),
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val errorText: String = "",
    val statusFilter: LiveSearchStatusFilter = LiveSearchStatusFilter.ALL,
    val platformFilterId: String = "",
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class LiveDiscoverCacheEntry(
    val rooms: List<LiveRoomItem>,
    val page: Int,
    val hasMore: Boolean,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class LiveHealthCheckProgress(
    val running: Boolean = false,
    val checkedCount: Int = 0,
    val totalCount: Int = 0,
    val healthyCount: Int = 0,
    val failedCount: Int = 0,
    val currentSourceName: String = "",
)

/**
 * 多平台可插拔直播核心调度器：
 * 1. 全局持久会话 (`searchSession` & `discoverCache` & `categoriesCache`)：切换底部导航或从直播间/源管理返回时 0ms 原位恢复结果与滚动位置，绝不重复检索
 * 2. 8 路高并发流式跨平台搜索 (`startStreamingSearch`)：「出来几个放几个」，任一平台（虎牙/斗鱼/B站/抖音/Twitch…）返回结果立刻上屏，严格按 `roomKey` 去重防崩溃
 * 3. 并发关注列表开播状态监控 (`refreshFollowsStatus`)：一键并发校验所有已关注主播当前是否开播、实时标题与热度
 * 4. 8 路并发平台源健康检测 (`startSourcesHealthCheck`)：实时进度、自动屏蔽异常源、一键治理
 * 5. 统一弹幕桥接：兼容 JS 平台自定义二进制/WS/轮询弹幕引擎与标准 `ws://` JSON 弹幕流
 */
object LiveSourceCoordinator {
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var savedPrimaryMode: Int = 0 // 0=推荐/分区, 1=关注, 2=历史
    var savedPlatformId: String = ""
    var savedGroupId: String = ""
    var savedSubCategoryId: String = ""

    private val _searchSession = MutableStateFlow(LiveSearchSessionState())
    val searchSession: StateFlow<LiveSearchSessionState> = _searchSession.asStateFlow()

    private val _healthProgress = MutableStateFlow(LiveHealthCheckProgress())
    val healthProgress: StateFlow<LiveHealthCheckProgress> = _healthProgress.asStateFlow()

    private val _refreshingFollows = MutableStateFlow(false)
    val refreshingFollows: StateFlow<Boolean> = _refreshingFollows.asStateFlow()

    private val discoverCache = ConcurrentHashMap<String, LiveDiscoverCacheEntry>()
    private val categoriesCache = ConcurrentHashMap<String, List<LiveCategoryGroup>>()

    private var searchJob: Job? = null
    private var healthJob: Job? = null
    private var genericWsId: String? = null
    private val genericDanmakuSeq = AtomicLong(1_000_000L)

    // ---------------------- 发现与分区缓存 ----------------------

    private fun discoverKey(sourceId: String, categoryId: String): String = "$sourceId::$categoryId"

    fun getDiscoverCache(sourceId: String, categoryId: String): LiveDiscoverCacheEntry? =
        discoverCache[discoverKey(sourceId, categoryId)]

    fun putDiscoverCache(
        sourceId: String,
        categoryId: String,
        entry: LiveDiscoverCacheEntry,
    ) {
        discoverCache[discoverKey(sourceId, categoryId)] = entry
    }

    fun updateDiscoverScroll(sourceId: String, categoryId: String, index: Int, offset: Int) {
        val key = discoverKey(sourceId, categoryId)
        val cur = discoverCache[key] ?: return
        discoverCache[key] = cur.copy(scrollIndex = index, scrollOffset = offset)
    }

    fun getCachedCategories(sourceId: String): List<LiveCategoryGroup>? = categoriesCache[sourceId]

    fun invalidateSourceCaches(sourceId: String) {
        categoriesCache.remove(sourceId)
        discoverCache.keys.filter { it.startsWith("$sourceId::") }.forEach { discoverCache.remove(it) }
        JsLivePlatformSandbox.invalidateSource(sourceId)
    }

    fun clearAllRuntimeCaches() {
        categoriesCache.clear()
        discoverCache.clear()
    }

    // ---------------------- 统一平台调用路由 ----------------------

    suspend fun fetchRecommendRooms(
        context: Context,
        source: LivePlatformSource,
        page: Int,
    ): LiveRoomPage = withContext(Dispatchers.IO) {
        when (source.kind) {
            LiveSourceKind.JS -> JsLivePlatformSandbox.getRecommendRooms(context, source, page)
            LiveSourceKind.JSON_API -> JsonLivePlatformEngine.getRecommendRooms(source, page)
            LiveSourceKind.M3U -> M3uLiveSourceEngine.getRecommendRooms(source, page)
        }
    }

    suspend fun fetchCategories(
        context: Context,
        source: LivePlatformSource,
        forceRefresh: Boolean = false,
    ): List<LiveCategoryGroup> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            categoriesCache[source.id]?.let { if (it.isNotEmpty()) return@withContext it }
        }
        val loaded = when (source.kind) {
            LiveSourceKind.JS -> JsLivePlatformSandbox.getCategories(context, source)
            LiveSourceKind.JSON_API -> JsonLivePlatformEngine.getCategories(source)
            LiveSourceKind.M3U -> M3uLiveSourceEngine.getCategories(source)
        }
        if (loaded.isNotEmpty()) {
            categoriesCache[source.id] = loaded
        }
        loaded
    }

    suspend fun fetchCategoryRooms(
        context: Context,
        source: LivePlatformSource,
        categoryId: String,
        parentId: String,
        page: Int,
    ): LiveRoomPage = withContext(Dispatchers.IO) {
        when (source.kind) {
            LiveSourceKind.JS -> JsLivePlatformSandbox.getCategoryRooms(context, source, categoryId, parentId, page)
            LiveSourceKind.JSON_API -> JsonLivePlatformEngine.getCategoryRooms(source, categoryId, page)
            LiveSourceKind.M3U -> M3uLiveSourceEngine.getCategoryRooms(source, categoryId, page)
        }
    }

    suspend fun searchSourceRooms(
        context: Context,
        source: LivePlatformSource,
        keyword: String,
        page: Int = 1,
    ): LiveRoomPage = withContext(Dispatchers.IO) {
        when (source.kind) {
            LiveSourceKind.JS -> JsLivePlatformSandbox.searchRooms(context, source, keyword, page)
            LiveSourceKind.JSON_API -> JsonLivePlatformEngine.searchRooms(source, keyword, page)
            LiveSourceKind.M3U -> M3uLiveSourceEngine.searchRooms(source, keyword, page)
        }
    }

    suspend fun resolvePlayback(
        context: Context,
        room: LiveRoomItem,
        preferredQualityId: String = "",
    ): LiveResolvedPlayback = withContext(Dispatchers.IO) {
        val source = LiveCastStore.sourceOf(room.sourceId)
        if (source == null) {
            if (room.directPlayUrl.isNotBlank()) {
                return@withContext M3uLiveSourceEngine.resolvePlayback(
                    LivePlatformSource(id = room.sourceId, name = room.sourceName, kind = LiveSourceKind.M3U),
                    room,
                )
            }
            error("找不到平台源 [${room.sourceName}]，请先导入或启用对应平台插件")
        }
        when (source.kind) {
            LiveSourceKind.JS -> JsLivePlatformSandbox.resolvePlayback(context, source, room, preferredQualityId)
            LiveSourceKind.JSON_API -> JsonLivePlatformEngine.resolvePlayback(source, room, preferredQualityId)
            LiveSourceKind.M3U -> M3uLiveSourceEngine.resolvePlayback(source, room)
        }
    }

    // ---------------------- 8 路并发流式聚合搜索 ----------------------

    fun updateSearchQueryText(text: String) {
        _searchSession.value = _searchSession.value.copy(query = text)
    }

    fun updateSearchFilters(
        statusFilter: LiveSearchStatusFilter = _searchSession.value.statusFilter,
        platformFilterId: String = _searchSession.value.platformFilterId,
    ) {
        _searchSession.value = _searchSession.value.copy(
            statusFilter = statusFilter,
            platformFilterId = platformFilterId,
            scrollIndex = 0,
            scrollOffset = 0,
        )
    }

    fun updateSearchScroll(index: Int, offset: Int) {
        _searchSession.value = _searchSession.value.copy(scrollIndex = index, scrollOffset = offset)
    }

    fun clearSearchSession() {
        searchJob?.cancel()
        _searchSession.value = LiveSearchSessionState()
    }

    fun startStreamingSearch(context: Context, rawKeyword: String) {
        val kw = rawKeyword.trim()
        if (kw.isEmpty()) return
        val enabled = LiveCastStore.enabledSources()
        if (enabled.isEmpty()) {
            _searchSession.value = LiveSearchSessionState(
                query = kw,
                executedQuery = kw,
                searching = false,
                errorText = "尚未启用任何直播平台源，请先在右上角平台源管理中导入",
            )
            return
        }

        searchJob?.cancel()
        _searchSession.value = LiveSearchSessionState(
            query = kw,
            executedQuery = kw,
            searching = true,
            rooms = emptyList(),
            completedSources = 0,
            totalSources = enabled.size,
        )

        val appCtx = context.applicationContext
        searchJob = bgScope.launch {
            val semaphore = Semaphore(8)
            val lock = Any()
            val accumulated = LinkedHashMap<String, LiveRoomItem>()
            val completed = AtomicInteger(0)

            val tasks = enabled.map { src ->
                async {
                    semaphore.withPermit {
                        val pageRes = runCatching {
                            withTimeoutOrNull(14_000L) {
                                searchSourceRooms(appCtx, src, kw, page = 1)
                            }
                        }.getOrNull()

                        val doneNow = completed.incrementAndGet()
                        synchronized(lock) {
                            pageRes?.rooms?.forEach { room ->
                                if (!accumulated.containsKey(room.roomKey)) {
                                    accumulated[room.roomKey] = room
                                }
                            }
                            val sorted = sortSearchResults(accumulated.values.toList(), kw)
                            _searchSession.value = _searchSession.value.copy(
                                rooms = sorted,
                                completedSources = doneNow,
                                totalSources = enabled.size,
                            )
                        }
                    }
                }
            }
            tasks.awaitAll()
            val finalRooms = synchronized(lock) { sortSearchResults(accumulated.values.toList(), kw) }
            _searchSession.value = _searchSession.value.copy(
                searching = false,
                rooms = finalRooms,
                completedSources = enabled.size,
                errorText = if (finalRooms.isEmpty()) "未检索到与「$kw」相关的直播间" else "",
            )
        }
    }

    private fun sortSearchResults(list: List<LiveRoomItem>, kw: String): List<LiveRoomItem> {
        val lower = kw.lowercase()
        return list.sortedWith(
            compareByDescending<LiveRoomItem> { it.isLive }
                .thenByDescending {
                    it.streamerName.equals(kw, ignoreCase = true) ||
                        it.roomId.equals(kw, ignoreCase = true)
                }
                .thenByDescending {
                    it.streamerName.lowercase().contains(lower) ||
                        it.title.lowercase().contains(lower)
                }
                .thenByDescending { it.onlineCount },
        )
    }

    // ---------------------- 关注主播开播状态并发刷新 ----------------------

    fun refreshFollowsStatus(context: Context) {
        val currentFollows = LiveCastStore.follows.value
        if (currentFollows.isEmpty() || _refreshingFollows.value) return
        _refreshingFollows.value = true
        val appCtx = context.applicationContext
        bgScope.launch {
            try {
                val sem = Semaphore(6)
                val updatedMap = ConcurrentHashMap<String, LiveRoomItem>()
                coroutineScope {
                    currentFollows.map { item ->
                        async {
                            sem.withPermit {
                                val src = LiveCastStore.sourceOf(item.sourceId) ?: return@withPermit
                                if (src.kind == LiveSourceKind.JS) {
                                    runCatching {
                                        withTimeoutOrNull(10_000L) {
                                            JsLivePlatformSandbox.getRoomDetail(appCtx, src, item.roomId)
                                        }
                                    }.getOrNull()?.let { detail ->
                                        updatedMap[item.roomKey] = detail
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (updatedMap.isNotEmpty()) {
                    LiveCastStore.updateFollowLiveStatuses(updatedMap)
                }
            } finally {
                _refreshingFollows.value = false
            }
        }
    }

    // ---------------------- 8 路高并发平台源健康检测 ----------------------

    fun startSourcesHealthCheck(context: Context, autoDisableFailed: Boolean) {
        if (_healthProgress.value.running) return
        val targets = LiveCastStore.sources.value
        if (targets.isEmpty()) return

        healthJob?.cancel()
        _healthProgress.value = LiveHealthCheckProgress(
            running = true,
            checkedCount = 0,
            totalCount = targets.size,
        )

        val appCtx = context.applicationContext
        healthJob = bgScope.launch {
            val sem = Semaphore(8)
            val checked = AtomicInteger(0)
            val healthy = AtomicInteger(0)
            val failed = AtomicInteger(0)

            try {
                coroutineScope {
                    targets.map { src ->
                        async {
                            sem.withPermit {
                                _healthProgress.value = _healthProgress.value.copy(currentSourceName = src.name)
                                val t0 = System.currentTimeMillis()
                                val checkRes = try {
                                    val page = withTimeoutOrNull(14_000L) {
                                        fetchRecommendRooms(appCtx, src, page = 1)
                                    } ?: error("响应超时 (>14s)")
                                    if (page.rooms.isEmpty()) error("返回房间数为 0")
                                    LiveSourceHealthResult(
                                        sourceId = src.id,
                                        ok = true,
                                        latencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L),
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Throwable) {
                                    LiveSourceHealthResult(
                                        sourceId = src.id,
                                        ok = false,
                                        latencyMs = System.currentTimeMillis() - t0,
                                        error = (e.message ?: e.javaClass.simpleName).take(80),
                                    )
                                }

                                LiveCastStore.applyHealthResults(listOf(checkRes), autoDisableFailed)
                                if (checkRes.ok) healthy.incrementAndGet() else failed.incrementAndGet()
                                val done = checked.incrementAndGet()
                                _healthProgress.value = _healthProgress.value.copy(
                                    checkedCount = done,
                                    healthyCount = healthy.get(),
                                    failedCount = failed.get(),
                                )
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                _healthProgress.value = _healthProgress.value.copy(running = false, currentSourceName = "")
            }
        }
    }

    fun stopSourcesHealthCheck() {
        healthJob?.cancel()
        _healthProgress.value = _healthProgress.value.copy(running = false, currentSourceName = "")
    }

    // ---------------------- 实时弹幕统一启动与关闭 ----------------------

    suspend fun startRoomDanmaku(
        context: Context,
        resolved: LiveResolvedPlayback,
        onMessage: (LiveDanmakuMessage) -> Unit,
    ) {
        stopRoomDanmaku(context, resolved.room.sourceId, resolved.room.roomId)
        val room = resolved.room
        val source = LiveCastStore.sourceOf(room.sourceId)

        if (source?.kind == LiveSourceKind.JS) {
            JsLivePlatformSandbox.bindDanmakuListener(room.roomKey, onMessage)
            val handled = runCatching {
                JsLivePlatformSandbox.startDanmaku(context, source, room.roomId, resolved.danmakuExtra)
            }.getOrDefault(false)
            if (handled) return
        }

        val wsUrl = resolved.danmakuWsUrl.trim()
        if (wsUrl.startsWith("ws://", true) || wsUrl.startsWith("wss://", true)) {
            genericWsId = LiveCastHttp.openWebSocket(
                url = wsUrl,
                callback = object : LiveCastHttp.WsCallback {
                    override fun onOpen(socketId: String) {
                        if (resolved.danmakuHeartbeat.isNotBlank()) {
                            LiveCastHttp.sendWsText(socketId, resolved.danmakuHeartbeat)
                        }
                    }

                    override fun onText(socketId: String, text: String) {
                        parseGenericJsonDanmaku(text).forEach(onMessage)
                    }

                    override fun onBinaryBase64(socketId: String, base64: String) = Unit
                    override fun onClosingOrClosed(socketId: String, code: Int, reason: String) = Unit
                    override fun onError(socketId: String, message: String) = Unit
                },
            )
        }
    }

    suspend fun stopRoomDanmaku(context: Context, sourceId: String, roomId: String) {
        JsLivePlatformSandbox.bindDanmakuListener("", null)
        genericWsId?.let { LiveCastHttp.closeWebSocket(it) }
        genericWsId = null
        if (sourceId.isNotBlank() && roomId.isNotBlank()) {
            JsLivePlatformSandbox.stopDanmaku(context, sourceId, roomId)
        }
    }

    private fun parseGenericJsonDanmaku(raw: String): List<LiveDanmakuMessage> {
        val t = raw.trim()
        if (t.isEmpty()) return emptyList()
        if (!t.startsWith("{") && !t.startsWith("[")) {
            return listOf(LiveDanmakuMessage(id = genericDanmakuSeq.getAndIncrement(), text = t))
        }
        val out = ArrayList<LiveDanmakuMessage>()
        runCatching {
            if (t.startsWith("[")) {
                val arr = JSONArray(t)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { extractGenericItem(it)?.let(out::add) }
                }
            } else {
                val obj = JSONObject(t)
                extractGenericItem(obj)?.let(out::add)
            }
        }
        return out
    }

    private fun extractGenericItem(obj: JSONObject): LiveDanmakuMessage? {
        val text = obj.optString("text")
            .ifBlank { obj.optString("content") }
            .ifBlank { obj.optString("msg") }
            .trim()
        if (text.isEmpty()) return null
        return LiveDanmakuMessage(
            id = genericDanmakuSeq.getAndIncrement(),
            user = obj.optString("user").ifBlank { obj.optString("nickname") },
            text = text,
            color = obj.optInt("color", 0xFFFFFF).let { if (it == 0) 0xFFFFFF else it and 0xFFFFFF },
            mode = obj.optInt("mode", 1),
        )
    }
}
