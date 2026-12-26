package com.github.tvbox.osc.mobile.ext.douyin.provider

import android.content.Context
import com.github.tvbox.osc.mobile.ext.douyin.engine.DeclarativeShortVideoEngine
import com.github.tvbox.osc.mobile.ext.douyin.engine.JsShortVideoSandbox
import com.github.tvbox.osc.mobile.ext.douyin.model.SecondaryFeedQueue
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthorProfile
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoChannel
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoCommentPage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoHealthStatus
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoHotTopic
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSourceKind
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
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

data class ChannelFeedSession(
    val sourceId: String,
    val channelId: String,
    val items: List<ShortVideoItem> = emptyList(),
    val cursor: String = "",
    val hasMore: Boolean = true,
    val currentIndex: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String = "",
)

data class ShortVideoSearchSession(
    val query: String = "",
    val sortMode: String = "general",
    val sourceFilterId: String = "",
    val items: List<ShortVideoItem> = emptyList(),
    val searching: Boolean = false,
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val error: String = "",
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

/**
 * 短视频多源流式调度与全局会话保持协调器：
 * - 全局保持各源各频道的视频流列表与当前刷到的索引：切 Tab 或从设置/详情返回时 0ms 原位恢复，绝不重复刷新
 * - 接近列表尾部（剩余 <= 4 条）自动后台无感续拉下一页并按 uniqueKey 去重
 * - 8 路并发流式搜索（「出来几个放几个」）+ 10 路并发源健康测速 + 短链/口令直达解析
 */
object DouyinFeedCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var savedSourceId: String = ""
    var savedChannelId: String = "recommend"

    private val channelsCache = MutableStateFlow<Map<String, List<ShortVideoChannel>>>(emptyMap())
    val channelsBySource: StateFlow<Map<String, List<ShortVideoChannel>>> = channelsCache.asStateFlow()

    private val _feedSessions = MutableStateFlow<Map<String, ChannelFeedSession>>(emptyMap())
    val feedSessions: StateFlow<Map<String, ChannelFeedSession>> = _feedSessions.asStateFlow()

    private val _hotTopicsBySource = MutableStateFlow<Map<String, List<ShortVideoHotTopic>>>(emptyMap())
    val hotTopicsBySource: StateFlow<Map<String, List<ShortVideoHotTopic>>> = _hotTopicsBySource.asStateFlow()

    private val _searchSession = MutableStateFlow(ShortVideoSearchSession())
    val searchSession: StateFlow<ShortVideoSearchSession> = _searchSession.asStateFlow()

    private val _secondaryQueue = MutableStateFlow<SecondaryFeedQueue?>(null)
    val secondaryQueue: StateFlow<SecondaryFeedQueue?> = _secondaryQueue.asStateFlow()

    private val _checkingHealth = MutableStateFlow(false)
    val checkingHealth: StateFlow<Boolean> = _checkingHealth.asStateFlow()

    private val inFlightFeedJobs = HashMap<String, Job>()
    private var activeSearchJob: Job? = null
    private val feedLock = Any()

    fun sessionKey(sourceId: String, channelId: String): String = "$sourceId::$channelId"

    fun defaultChannels(): List<ShortVideoChannel> = listOf(
        ShortVideoChannel(id = "recommend", title = "推荐"),
    )

    fun openSecondaryQueue(queue: SecondaryFeedQueue) {
        _secondaryQueue.value = queue
    }

    fun closeSecondaryQueue() {
        _secondaryQueue.value = null
    }

    fun invalidateSourceCaches(sourceId: String) {
        JsShortVideoSandbox.invalidateSource(sourceId)
        channelsCache.value = channelsCache.value - sourceId
        _hotTopicsBySource.value = _hotTopicsBySource.value - sourceId
        synchronized(feedLock) {
            val filtered = _feedSessions.value.filterKeys { !it.startsWith("$sourceId::") }
            _feedSessions.value = filtered
        }
    }

    suspend fun ensureChannelsLoaded(context: Context, source: ShortVideoSource): List<ShortVideoChannel> {
        channelsCache.value[source.id]?.takeIf { it.isNotEmpty() }?.let { return it }
        val loaded = runCatching {
            when (source.kind) {
                ShortVideoSourceKind.JS -> JsShortVideoSandbox.getChannels(context, source)
                ShortVideoSourceKind.JSON, ShortVideoSourceKind.PLAYLIST -> DeclarativeShortVideoEngine.getChannels(source)
            }
        }.getOrDefault(emptyList()).ifEmpty { defaultChannels() }
        channelsCache.value = channelsCache.value + (source.id to loaded)
        return loaded
    }

    fun updateCurrentFeedIndex(sourceId: String, channelId: String, index: Int) {
        val key = sessionKey(sourceId, channelId)
        synchronized(feedLock) {
            val cur = _feedSessions.value[key] ?: return
            if (cur.currentIndex == index) return
            _feedSessions.value = _feedSessions.value + (key to cur.copy(currentIndex = index.coerceAtLeast(0)))
        }
    }

    fun loadOrRefreshChannelFeed(
        context: Context,
        source: ShortVideoSource,
        channelId: String,
        forceRefresh: Boolean = false,
    ) {
        val key = sessionKey(source.id, channelId)
        synchronized(feedLock) {
            val existing = _feedSessions.value[key]
            if (!forceRefresh && existing != null && (existing.items.isNotEmpty() || existing.loading)) {
                return
            }
            inFlightFeedJobs[key]?.cancel()
            val nextState = ChannelFeedSession(
                sourceId = source.id,
                channelId = channelId,
                items = if (forceRefresh) emptyList() else existing?.items.orEmpty(),
                currentIndex = 0,
                loading = true,
                error = "",
            )
            _feedSessions.value = _feedSessions.value + (key to nextState)

            inFlightFeedJobs[key] = scope.launch {
                try {
                    val page = fetchFeedPage(context.applicationContext, source, channelId, cursor = "")
                    synchronized(feedLock) {
                        _feedSessions.value = _feedSessions.value + (
                            key to ChannelFeedSession(
                                sourceId = source.id,
                                channelId = channelId,
                                items = page.items.distinctBy { it.uniqueKey },
                                cursor = page.cursor,
                                hasMore = page.hasMore,
                                currentIndex = 0,
                                loading = false,
                                error = if (page.items.isEmpty()) "暂无可用视频，请下拉刷新或检查网络/登录状态" else "",
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    synchronized(feedLock) {
                        val prev = _feedSessions.value[key]
                        _feedSessions.value = _feedSessions.value + (
                            key to (prev ?: ChannelFeedSession(source.id, channelId)).copy(
                                loading = false,
                                loadingMore = false,
                                error = e.message ?: "加载视频流失败",
                            )
                        )
                    }
                }
            }
        }
    }

    fun loadMoreChannelFeedIfNeeded(
        context: Context,
        source: ShortVideoSource,
        channelId: String,
        visibleIndex: Int,
        prefetchThreshold: Int = 5,
    ) {
        val key = sessionKey(source.id, channelId)
        val snapshot: ChannelFeedSession
        synchronized(feedLock) {
            val cur = _feedSessions.value[key] ?: return
            if (cur.loading || cur.loadingMore || !cur.hasMore) return
            if (cur.items.isNotEmpty() && visibleIndex < (cur.items.size - prefetchThreshold).coerceAtLeast(1)) return
            snapshot = cur.copy(loadingMore = true)
            _feedSessions.value = _feedSessions.value + (key to snapshot)
        }

        scope.launch {
            try {
                var nextCursor = snapshot.cursor
                var collectedNew = emptyList<ShortVideoItem>()
                var lastPageHasMore = true
                // 若单次批次偶发全重复，自动推进游标再试一轮，确保无限推荐流不断流
                for (attempt in 0 until 2) {
                    val page = fetchFeedPage(context.applicationContext, source, channelId, cursor = nextCursor)
                    nextCursor = page.cursor.ifBlank {
                        ((nextCursor.toIntOrNull() ?: 1) + 1).toString()
                    }
                    lastPageHasMore = page.hasMore
                    val existingKeys = synchronized(feedLock) {
                        _feedSessions.value[key]?.items?.mapTo(HashSet()) { it.uniqueKey }.orEmpty()
                    }
                    val fresh = page.items.filter { it.uniqueKey !in existingKeys }.distinctBy { it.uniqueKey }
                    if (fresh.isNotEmpty() || !page.hasMore) {
                        collectedNew = fresh
                        break
                    }
                }
                synchronized(feedLock) {
                    val latest = _feedSessions.value[key] ?: return@launch
                    val existingKeys = latest.items.mapTo(HashSet()) { it.uniqueKey }
                    val newItems = collectedNew.filter { existingKeys.add(it.uniqueKey) }
                    val merged = latest.items + newItems
                    _feedSessions.value = _feedSessions.value + (
                        key to latest.copy(
                            items = merged,
                            cursor = nextCursor,
                            hasMore = lastPageHasMore,
                            loadingMore = false,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                synchronized(feedLock) {
                    val latest = _feedSessions.value[key] ?: return@launch
                    _feedSessions.value = _feedSessions.value + (key to latest.copy(loadingMore = false))
                }
            }
        }
    }

    suspend fun fetchFeedPage(
        context: Context,
        source: ShortVideoSource,
        channelId: String,
        cursor: String,
    ): ShortVideoPage = when (source.kind) {
        ShortVideoSourceKind.JS -> JsShortVideoSandbox.getFeed(context, source, channelId, cursor)
        ShortVideoSourceKind.JSON, ShortVideoSourceKind.PLAYLIST -> DeclarativeShortVideoEngine.getFeed(source, channelId, cursor)
    }

    suspend fun fetchHotTopics(
        context: Context,
        source: ShortVideoSource,
        forceRefresh: Boolean = false,
    ): List<ShortVideoHotTopic> {
        if (!forceRefresh) {
            _hotTopicsBySource.value[source.id]?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        if (source.kind != ShortVideoSourceKind.JS) return emptyList()
        val list = runCatching { JsShortVideoSandbox.getHotTopics(context.applicationContext, source) }
            .getOrDefault(emptyList())
        if (list.isNotEmpty()) {
            _hotTopicsBySource.value = _hotTopicsBySource.value + (source.id to list)
        }
        return list
    }

    suspend fun fetchComments(
        context: Context,
        item: ShortVideoItem,
        cursor: String = "",
    ): ShortVideoCommentPage {
        val src = DouyinStore.sourceOf(item.sourceId) ?: return ShortVideoCommentPage(emptyList())
        if (src.kind != ShortVideoSourceKind.JS) return ShortVideoCommentPage(emptyList())
        return JsShortVideoSandbox.getComments(context.applicationContext, src, item.videoId, cursor)
    }

    suspend fun fetchCommentReplies(
        context: Context,
        item: ShortVideoItem,
        commentId: String,
        cursor: String = "",
    ): ShortVideoCommentPage {
        val src = DouyinStore.sourceOf(item.sourceId) ?: return ShortVideoCommentPage(emptyList())
        if (src.kind != ShortVideoSourceKind.JS) return ShortVideoCommentPage(emptyList())
        return JsShortVideoSandbox.getCommentReplies(context.applicationContext, src, item.videoId, commentId, cursor)
    }

    suspend fun fetchAuthorProfile(
        context: Context,
        author: ShortVideoAuthor,
        cursor: String = "",
    ): ShortVideoAuthorProfile {
        val src = DouyinStore.sourceOf(author.sourceId)
            ?: DouyinStore.sources.value.firstOrNull { it.enabled }
            ?: error("未找到对应短视频源")
        if (src.kind != ShortVideoSourceKind.JS) {
            return ShortVideoAuthorProfile(author = author, page = ShortVideoPage(emptyList()))
        }
        return JsShortVideoSandbox.getAuthorProfile(
            context = context.applicationContext,
            source = src,
            authorId = author.id,
            secUid = author.secUid,
            cursor = cursor,
            fallbackAuthor = author,
        )
    }

    /**
     * 8 路高并发流式检索（「出来几个放几个」），全局保留会话直到用户主动发起新检索。
     */
    fun startStreamingSearch(
        context: Context,
        keyword: String,
        sortMode: String = _searchSession.value.sortMode,
        forceRestart: Boolean = false,
    ) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        val cur = _searchSession.value
        if (!forceRestart && cur.query == trimmed && cur.sortMode == sortMode && (cur.items.isNotEmpty() || cur.searching)) {
            return
        }

        activeSearchJob?.cancel()
        val enabled = DouyinStore.sources.value.filter { it.enabled }
        if (enabled.isEmpty()) {
            _searchSession.value = ShortVideoSearchSession(
                query = trimmed,
                sortMode = sortMode,
                error = "尚未启用任何短视频源",
            )
            return
        }

        _searchSession.value = ShortVideoSearchSession(
            query = trimmed,
            sortMode = sortMode,
            sourceFilterId = cur.sourceFilterId,
            searching = true,
            totalSources = enabled.size,
        )

        val appCtx = context.applicationContext
        activeSearchJob = scope.launch {
            val sem = Semaphore(8)
            val seenKeys = HashSet<String>()
            val jobs = enabled.map { src ->
                launch {
                    sem.withPermit {
                        val result = runCatching {
                            when (src.kind) {
                                ShortVideoSourceKind.JS -> JsShortVideoSandbox.searchVideos(appCtx, src, trimmed, "", sortMode)
                                ShortVideoSourceKind.JSON, ShortVideoSourceKind.PLAYLIST ->
                                    DeclarativeShortVideoEngine.searchVideos(src, trimmed, "")
                            }
                        }.getOrNull()

                        synchronized(seenKeys) {
                            val session = _searchSession.value
                            val fresh = result?.items?.filter { seenKeys.add(it.uniqueKey) }.orEmpty()
                            val done = session.completedSources + 1
                            _searchSession.value = session.copy(
                                items = session.items + fresh,
                                completedSources = done,
                                searching = done < session.totalSources,
                            )
                        }
                    }
                }
            }
            jobs.forEach { it.join() }
            val end = _searchSession.value
            if (end.items.isEmpty()) {
                _searchSession.value = end.copy(
                    searching = false,
                    error = "未搜索到相关短视频，请尝试其他关键词或在源管理中登录账号",
                )
            } else {
                _searchSession.value = end.copy(searching = false)
            }
        }
    }

    fun stopSearch() {
        activeSearchJob?.cancel()
        _searchSession.value = _searchSession.value.copy(searching = false)
    }

    fun updateSearchSourceFilter(sourceId: String) {
        _searchSession.value = _searchSession.value.copy(sourceFilterId = sourceId)
    }

    fun updateSearchScroll(index: Int, offset: Int) {
        _searchSession.value = _searchSession.value.copy(scrollIndex = index, scrollOffset = offset)
    }

    suspend fun searchMoreSingleSource(
        context: Context,
        source: ShortVideoSource,
        keyword: String,
        cursor: String,
        sortMode: String = "general",
    ): ShortVideoPage = when (source.kind) {
        ShortVideoSourceKind.JS -> JsShortVideoSandbox.searchVideos(context.applicationContext, source, keyword, cursor, sortMode)
        ShortVideoSourceKind.JSON, ShortVideoSourceKind.PLAYLIST ->
            DeclarativeShortVideoEngine.searchVideos(source, keyword, cursor)
    }

    /**
     * 解析分享口令 / 短链 / 视频 ID（依次尝试已启用的 JS 视频源）。
     */
    suspend fun resolveSharedVideo(
        context: Context,
        rawInput: String,
        preferredSourceId: String = "",
    ): ShortVideoItem? {
        val cleaned = extractUrlOrId(rawInput)
        if (cleaned.isBlank()) return null
        val candidates = buildList {
            if (preferredSourceId.isNotBlank()) {
                DouyinStore.sourceOf(preferredSourceId)?.let { add(it) }
            }
            DouyinStore.sources.value.filter { it.enabled && it.kind == ShortVideoSourceKind.JS }.forEach {
                if (none { existing -> existing.id == it.id }) add(it)
            }
        }
        for (src in candidates) {
            val resolved = runCatching {
                JsShortVideoSandbox.resolveShareOrDetail(context.applicationContext, src, cleaned)
            }.getOrNull()
            if (resolved != null && (resolved.playUrl.isNotBlank() || resolved.qualities.isNotEmpty() || resolved.imageUrls.isNotEmpty())) {
                return resolved
            }
        }
        return null
    }

    fun extractUrlOrId(raw: String): String {
        val m = Regex("https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%\\-]+").find(raw)
        if (m != null) {
            return m.value.trimEnd(')', ']', '>', '，', '。', ',', ';', '！', '!')
        }
        val numMatch = Regex("\\b(\\d{18,21})\\b").find(raw)
        if (numMatch != null) return numMatch.groupValues[1]
        return raw.trim()
    }

    /**
     * 10 路高并发短视频源健康检测（验证推荐流拉取并统计真实耗时）。
     */
    suspend fun runConcurrentHealthCheck(context: Context): Pair<Int, Int> {
        val all = DouyinStore.sources.value
        if (all.isEmpty()) return 0 to 0
        _checkingHealth.value = true
        val appCtx = context.applicationContext
        val sem = Semaphore(10)
        return try {
            val results = coroutineScope {
                all.map { src ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val t0 = System.currentTimeMillis()
                            runCatching {
                                val channels = ensureChannelsLoaded(appCtx, src)
                                val firstChannel = channels.firstOrNull { !it.requiresLogin }?.id ?: "recommend"
                                val page = fetchFeedPage(appCtx, src, firstChannel, "")
                                if (page.items.isEmpty()) error("返回列表为空")
                                val cost = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                DouyinStore.updateSourceHealth(
                                    sourceId = src.id,
                                    status = ShortVideoHealthStatus.HEALTHY,
                                    latencyMs = cost,
                                    message = "可用 · 首屏 ${page.items.size} 条",
                                )
                                true
                            }.getOrElse { err ->
                                val cost = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                DouyinStore.updateSourceHealth(
                                    sourceId = src.id,
                                    status = ShortVideoHealthStatus.FAILED,
                                    latencyMs = cost,
                                    message = err.message?.take(64) ?: "连接失败",
                                )
                                false
                            }
                        }
                    }
                }.awaitAll()
            }
            val ok = results.count { it }
            val fail = results.size - ok
            ok to fail
        } finally {
            _checkingHealth.value = false
        }
    }
}
