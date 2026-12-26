package com.github.tvbox.osc.mobile.ext.novel.provider

import android.content.Context
import com.github.tvbox.osc.mobile.ext.novel.engine.JsNovelSourceSandbox
import com.github.tvbox.osc.mobile.ext.novel.engine.LegadoBookSourceEngine
import com.github.tvbox.osc.mobile.ext.novel.engine.LocalBookParser
import com.github.tvbox.osc.mobile.ext.novel.engine.TextPurifier
import com.github.tvbox.osc.mobile.ext.novel.model.AlternativeSourceMatch
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ext.novel.store.SourceHealthResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

data class ExplorePageResult(
    val categories: List<ExploreCategory>,
    val books: List<NovelBook>,
    val hasMore: Boolean,
)

data class StreamingSearchSnapshot(
    val books: List<NovelBook>,
    val completedSources: Int,
    val totalSources: Int,
    val finished: Boolean,
)

enum class SearchMatchFilter(val label: String) {
    ALL("全部"),
    PRECISE("精准匹配"),
    EXACT_TITLE("同名"),
    HAS_CHAPTER("含最新章"),
}

enum class DiscoverSubFilter(val label: String) {
    ALL("全部"),
    FINISHED("已完结"),
    SERIAL("连载中"),
    HIGH_SCORE("高分"),
}

data class SearchSessionState(
    val query: String = "",
    val executedQuery: String = "",
    val searching: Boolean = false,
    val books: List<NovelBook> = emptyList(),
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val errorText: String = "",
    val matchFilter: SearchMatchFilter = SearchMatchFilter.ALL,
    val sourceFilterId: String = "",
    val categoryFilter: String = "",
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class DiscoverCacheEntry(
    val categories: List<ExploreCategory>,
    val books: List<NovelBook>,
    val page: Int,
    val hasMore: Boolean,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class FastStartTocResult(
    val book: NovelBook,
    val chapters: List<NovelChapter>,
    val loadingMorePagesInBackground: Boolean,
)

data class HealthCheckProgress(
    val running: Boolean = false,
    val checkedCount: Int = 0,
    val totalCount: Int = 0,
    val healthyCount: Int = 0,
    val failedCount: Int = 0,
    val currentSourceName: String = "",
)

data class CacheTaskProgress(
    val active: Boolean = false,
    val bookKey: String = "",
    val bookTitle: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
)

/**
 * 多源小说核心调度器：
 * - **流式增量聚合搜索 (`searchAllStreaming`)**：8 路并发，任意书源一有结果立刻增量吐出上屏（「出来几个放几个」），严格按 `bookKey` 去重防崩
 * - **10 路高并发全链路书源健康检测 (`startSourcesHealthCheck`)**：并发测试「搜索 + 详情目录解析」双链路，支持自动/一键关闭屏蔽异常源
 * - **发现页无限滚动分页 (`explore`)**：支持热门书城榜单与全分类书库、Legado `{{page}}` 发现页、TVBox 分页持续加载
 * - **跨源首胜极速换源与记忆 (`raceFirstWorkingContent`)**：阅读内置榜单书籍或遇到单源故障时，并发竞速匹配首个可用阅读3.0书源并记忆绑定，后续翻章秒开
 */
object NovelSourceCoordinator {
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _cacheProgress = MutableStateFlow(CacheTaskProgress())
    val cacheProgress: StateFlow<CacheTaskProgress> = _cacheProgress.asStateFlow()
    private var activeCacheJob: Job? = null

    private val _healthProgress = MutableStateFlow(HealthCheckProgress())
    val healthProgress: StateFlow<HealthCheckProgress> = _healthProgress.asStateFlow()
    private var activeHealthJob: Job? = null

    // ─────────────── Persistent UI Session (Survives tab/screen switches without re-searching!) ───────────────
    private val _searchSession = MutableStateFlow(SearchSessionState())
    val searchSession: StateFlow<SearchSessionState> = _searchSession.asStateFlow()
    private var activeSearchJob: Job? = null
    private var debounceSearchJob: Job? = null

    var savedPrimaryTab: Int? = null
    var savedSelectedSourceId: String = BuiltinNovelProviders.SOURCE_FANQIE_ID
    val savedCategoryIdxBySource = ConcurrentHashMap<String, Int>()
    var savedDiscoverSubFilter: DiscoverSubFilter = DiscoverSubFilter.ALL
    var savedDiscoverKeyword: String = ""
    private val discoverCache = ConcurrentHashMap<String, DiscoverCacheEntry>()

    // ─────────────── RAM TOC Cache, In-Flight Deduplication & Multi-Page Background Updates ───────────────
    private val ramTocCache = ConcurrentHashMap<String, Pair<NovelBook, List<NovelChapter>>>()
    private val inFlightTocTasks = ConcurrentHashMap<String, CompletableDeferred<Pair<NovelBook, List<NovelChapter>>>>()
    private val _tocBackgroundUpdates = MutableStateFlow<Pair<String, Pair<NovelBook, List<NovelChapter>>>?>(null)
    val tocBackgroundUpdates: StateFlow<Pair<String, Pair<NovelBook, List<NovelChapter>>>?> = _tocBackgroundUpdates.asStateFlow()

    /** 记忆热门书城或故障源书目已匹配成功的可用第三方书源书籍，避免重复全网搜源 */
    private val rememberedFallbackBooks = ConcurrentHashMap<String, NovelBook>()

    fun getDiscoverCache(sourceId: String, categoryUrl: String): DiscoverCacheEntry? =
        discoverCache["$sourceId::$categoryUrl"]

    fun putDiscoverCache(sourceId: String, categoryUrl: String, entry: DiscoverCacheEntry) {
        if (discoverCache.size > 48) discoverCache.clear()
        discoverCache["$sourceId::$categoryUrl"] = entry
    }

    fun updateDiscoverScroll(sourceId: String, categoryUrl: String, index: Int, offset: Int) {
        val key = "$sourceId::$categoryUrl"
        discoverCache[key]?.let {
            discoverCache[key] = it.copy(scrollIndex = index, scrollOffset = offset)
        }
    }

    fun updateSearchInput(context: Context?, newInput: String) {
        val trimmed = newInput.trim()
        if (trimmed.isEmpty()) {
            debounceSearchJob?.cancel()
            activeSearchJob?.cancel()
            _searchSession.value = SearchSessionState()
            return
        }
        val cur = _searchSession.value
        _searchSession.value = cur.copy(query = newInput)
        // Crucial: If input matches already-executed query, NEVER re-trigger search on recomposition or navigation back!
        if (trimmed == cur.executedQuery && (cur.searching || cur.books.isNotEmpty() || cur.completedSources > 0)) {
            return
        }
        val appCtx = context?.applicationContext
        debounceSearchJob?.cancel()
        debounceSearchJob = bgScope.launch {
            delay(400L)
            triggerPersistentSearchNow(appCtx, trimmed, force = false)
        }
    }

    fun triggerPersistentSearchNow(context: Context?, rawQuery: String = _searchSession.value.query, force: Boolean = false) {
        debounceSearchJob?.cancel()
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            activeSearchJob?.cancel()
            _searchSession.value = SearchSessionState()
            return
        }
        val cur = _searchSession.value
        if (!force && trimmed == cur.executedQuery && (cur.searching || cur.books.isNotEmpty())) {
            return
        }
        activeSearchJob?.cancel()
        val appCtx = context?.applicationContext
        _searchSession.value = SearchSessionState(
            query = rawQuery,
            executedQuery = trimmed,
            searching = true,
            books = emptyList(),
            completedSources = 0,
            totalSources = 0,
            errorText = "",
            matchFilter = cur.matchFilter,
            sourceFilterId = "",
            categoryFilter = "",
            scrollIndex = 0,
            scrollOffset = 0,
        )
        activeSearchJob = bgScope.launch {
            try {
                searchAllStreaming(appCtx, trimmed).collect { snap ->
                    _searchSession.value = _searchSession.value.copy(
                        books = snap.books,
                        completedSources = snap.completedSources,
                        totalSources = snap.totalSources,
                        searching = !snap.finished,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _searchSession.value = _searchSession.value.copy(
                    errorText = t.message ?: "搜索遇到异常",
                    searching = false,
                )
            }
        }
    }

    fun stopPersistentSearch() {
        debounceSearchJob?.cancel()
        activeSearchJob?.cancel()
        _searchSession.value = _searchSession.value.copy(searching = false)
    }

    fun updateSearchFilters(
        matchFilter: SearchMatchFilter = _searchSession.value.matchFilter,
        sourceFilterId: String = _searchSession.value.sourceFilterId,
        categoryFilter: String = _searchSession.value.categoryFilter,
    ) {
        _searchSession.value = _searchSession.value.copy(
            matchFilter = matchFilter,
            sourceFilterId = sourceFilterId,
            categoryFilter = categoryFilter,
            scrollIndex = 0,
            scrollOffset = 0,
        )
    }

    fun saveSearchScroll(index: Int, offset: Int) {
        val cur = _searchSession.value
        if (cur.scrollIndex != index || cur.scrollOffset != offset) {
            _searchSession.value = cur.copy(scrollIndex = index, scrollOffset = offset)
        }
    }

    fun allAvailableSources(includeDisabled: Boolean = false): List<NovelSourceRecord> {
        val builtins = BuiltinNovelProviders.builtinSources()
        val tvbox = TvBoxNovelBridge.availableTvBoxNovelSources()
        val userSources = NovelStore.sources.value
        val combined = builtins + tvbox + userSources
        return if (includeDisabled) combined else combined.filter { it.enabled }
    }

    /**
     * 按书源健康度与响应速度优先排序：
     * 已验证健康 (lastCheckOk == true) 且延迟低的排最前 -> 未检测的次之 -> 已导入外部源优先于仅索引内置源 -> 检测失败未屏蔽的垫底
     */
    private fun prioritizeSearchSources(sources: List<NovelSourceRecord>): List<NovelSourceRecord> =
        sources.sortedWith(
            compareByDescending<NovelSourceRecord> {
                when (it.lastCheckOk) {
                    true -> 2
                    null -> 1
                    false -> 0
                }
            }.thenByDescending { it.kind != NovelSourceKind.BUILTIN }
                .thenBy { if (it.lastLatencyMs > 0L) it.lastLatencyMs else 5_000L }
                .thenByDescending { it.weight },
        )

    fun exploreSources(): List<NovelSourceRecord> =
        allAvailableSources(includeDisabled = false).filter {
            it.exploreEnabled && (it.exploreCategories.isNotEmpty() || it.kind == NovelSourceKind.OPDS || it.kind == NovelSourceKind.TVBOX)
        }

    fun findSource(sourceId: String): NovelSourceRecord? {
        if (sourceId == LocalBookParser.LOCAL_SOURCE_ID) {
            return NovelSourceRecord(
                id = LocalBookParser.LOCAL_SOURCE_ID,
                name = LocalBookParser.LOCAL_SOURCE_NAME,
                kind = NovelSourceKind.LOCAL,
            )
        }
        return allAvailableSources(includeDisabled = true).firstOrNull { it.id == sourceId }
    }

    // ---------------------------------------------------------------- Explore / Discover with Infinite Paging

    suspend fun explore(
        context: Context?,
        source: NovelSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): ExplorePageResult = withContext(Dispatchers.IO) {
        when (source.id) {
            BuiltinNovelProviders.SOURCE_FANQIE_ID -> {
                val (books, hasMore) = BuiltinNovelProviders.fetchFanqieDiscover(categoryUrl, page)
                ExplorePageResult(source.exploreCategories, books, hasMore)
            }
            BuiltinNovelProviders.SOURCE_CLASSICS_ID -> {
                val books = if (page == 1) BuiltinNovelProviders.exploreClassics(categoryUrl) else emptyList()
                ExplorePageResult(source.exploreCategories, books, hasMore = false)
            }
            else -> when (source.kind) {
                NovelSourceKind.LEGADO -> {
                    val supportsPaging = categoryUrl.contains("{{page") || categoryUrl.contains("searchPage")
                    if (page > 1 && !supportsPaging) {
                        ExplorePageResult(source.exploreCategories, emptyList(), hasMore = false)
                    } else {
                        val books = LegadoBookSourceEngine.explore(context, source, categoryUrl, page)
                        ExplorePageResult(source.exploreCategories, books, hasMore = supportsPaging && books.isNotEmpty())
                    }
                }
                NovelSourceKind.JS -> {
                    val books = if (context != null) JsNovelSourceSandbox.explore(context, source, categoryUrl, page) else emptyList()
                    ExplorePageResult(source.exploreCategories, books, hasMore = books.size >= 10)
                }
                NovelSourceKind.OPDS -> {
                    val cats = source.exploreCategories.ifEmpty {
                        runCatching { OpdsNovelProvider.probeCatalogCategories(source) }.getOrDefault(emptyList())
                    }
                    val books = if (page == 1) OpdsNovelProvider.explore(source, categoryUrl) else emptyList()
                    ExplorePageResult(cats, books, hasMore = false)
                }
                NovelSourceKind.TVBOX -> {
                    val (cats, books) = TvBoxNovelBridge.fetchCategoriesAndHome(source, categoryUrl, page)
                    val resolvedCats = cats.ifEmpty { source.exploreCategories }
                    val canPage = categoryUrl != "__home__" && categoryUrl.isNotBlank() && books.isNotEmpty()
                    ExplorePageResult(resolvedCats, books, hasMore = canPage)
                }
                else -> ExplorePageResult(source.exploreCategories, emptyList(), hasMore = false)
            }
        }
    }

    // ---------------------------------------------------------------- Progressive Streaming Search (出来几个放几个!)

    fun searchAllStreaming(
        context: Context?,
        keyword: String,
        maxSources: Int = 180,
    ): Flow<StreamingSearchSnapshot> = channelFlow {
        val q = keyword.trim()
        if (q.isEmpty()) {
            send(StreamingSearchSnapshot(emptyList(), 0, 0, finished = true))
            return@channelFlow
        }

        val candidates = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false).filter { it.searchable },
        ).take(maxSources)

        val total = candidates.size
        if (total == 0) {
            send(StreamingSearchSnapshot(emptyList(), 0, 0, finished = true))
            return@channelFlow
        }

        send(StreamingSearchSnapshot(emptyList(), 0, total, finished = false))

        val batchChannel = Channel<Pair<NovelSourceRecord, List<NovelBook>>>(Channel.UNLIMITED)
        val semaphore = Semaphore(8)

        // Producer coroutines: 8 concurrent workers, each pushes results the instant it finishes
        val workersJob = launch(Dispatchers.IO) {
            coroutineScope {
                for (src in candidates) {
                    launch {
                        semaphore.withPermit {
                            val found = try {
                                withTimeoutOrNull(8_500L) {
                                    searchSingleSource(context, src, q)
                                } ?: emptyList()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                if (NovelStore.autoShieldBadSources && src.kind != NovelSourceKind.BUILTIN) {
                                    NovelStore.updateSourceCheckResult(
                                        sourceId = src.id,
                                        ok = false,
                                        latencyMs = 0L,
                                        message = "搜索异常已自动屏蔽",
                                        autoDisableIfFailed = true,
                                        persistNow = false,
                                    )
                                }
                                emptyList()
                            }
                            batchChannel.trySend(src to found)
                        }
                    }
                }
            }
            batchChannel.close()
        }

        // Aggregator: deduplicates strictly by bookKey and emits immediately when new books arrive!
        val exactMatches = ArrayList<NovelBook>()
        val otherMatches = ArrayList<NovelBook>()
        val seenKeys = HashSet<String>()
        var completed = 0

        for ((_, batch) in batchChannel) {
            completed++
            var addedNew = false
            for (book in batch) {
                if (book.title.isBlank()) continue
                if (seenKeys.add(book.bookKey)) {
                    addedNew = true
                    if (book.title.trim().equals(q, ignoreCase = true) &&
                        book.sourceId != BuiltinNovelProviders.SOURCE_FANQIE_ID
                    ) {
                        exactMatches += book
                    } else {
                        otherMatches += book
                    }
                }
            }
            // Emit immediately whenever new books arrive OR every 4 completed sources for live progress counter
            if (addedNew || completed == total || completed % 4 == 0) {
                val combined = ArrayList<NovelBook>(exactMatches.size + otherMatches.size)
                combined.addAll(exactMatches)
                combined.addAll(otherMatches)
                send(
                    StreamingSearchSnapshot(
                        books = combined,
                        completedSources = completed,
                        totalSources = total,
                        finished = completed >= total,
                    ),
                )
            }
        }

        workersJob.join()
        if (NovelStore.autoShieldBadSources) {
            withContext(Dispatchers.IO) { NovelStore.flushSourcesToDisk() }
        }
    }

    suspend fun searchSingleSource(
        context: Context?,
        source: NovelSourceRecord,
        keyword: String,
        page: Int = 1,
    ): List<NovelBook> = withContext(Dispatchers.IO) {
        when (source.id) {
            BuiltinNovelProviders.SOURCE_FANQIE_ID -> BuiltinNovelProviders.searchFanqie(keyword, page)
            BuiltinNovelProviders.SOURCE_CLASSICS_ID -> BuiltinNovelProviders.searchClassics(keyword)
            else -> when (source.kind) {
                NovelSourceKind.LEGADO -> LegadoBookSourceEngine.search(context, source, keyword, page)
                NovelSourceKind.JS -> if (context != null) JsNovelSourceSandbox.search(context, source, keyword, page) else emptyList()
                NovelSourceKind.OPDS -> OpdsNovelProvider.search(source, keyword)
                NovelSourceKind.TVBOX -> TvBoxNovelBridge.search(source, keyword)
                else -> emptyList()
            }
        }
    }

    // ---------------------------------------------------------------- High-Concurrency Source Health Check

    /**
     * 10 路并发书源健康检测：
     * - 同时验证「搜索有结果」+「首本书目录能成功解析出章节」，精准揪出空壳/失效/反爬死源
     * - 支持 `autoDisableBad = true` 边检边自动关闭屏蔽异常书源
     */
    fun startSourcesHealthCheck(
        context: Context?,
        targets: List<NovelSourceRecord>,
        concurrency: Int = 10,
        deepVerifyToc: Boolean = true,
        autoDisableBad: Boolean = false,
    ) {
        activeHealthJob?.cancel()
        val list = targets.filter { it.kind != NovelSourceKind.BUILTIN && it.kind != NovelSourceKind.LOCAL }
        if (list.isEmpty()) return

        activeHealthJob = bgScope.launch {
            val total = list.size
            val checkedAtom = AtomicInteger(0)
            val healthyAtom = AtomicInteger(0)
            val failedAtom = AtomicInteger(0)
            val pendingUpdates = ConcurrentHashMap<String, SourceHealthResult>()

            _healthProgress.value = HealthCheckProgress(
                running = true,
                checkedCount = 0,
                totalCount = total,
                healthyCount = 0,
                failedCount = 0,
                currentSourceName = "并发检测已启动 (${concurrency}线程)…",
            )

            val semaphore = Semaphore(concurrency.coerceIn(2, 16))

            try {
                coroutineScope {
                    list.map { src ->
                        async {
                            semaphore.withPermit {
                                coroutineContext.ensureActive()
                                val res = probeSingleSourceHealth(context, src, deepVerifyToc)
                                pendingUpdates[src.id] = res
                                val done = checkedAtom.incrementAndGet()
                                val okNow = if (res.ok) healthyAtom.incrementAndGet() else healthyAtom.get()
                                val failNow = if (!res.ok) failedAtom.incrementAndGet() else failedAtom.get()

                                _healthProgress.value = HealthCheckProgress(
                                    running = true,
                                    checkedCount = done,
                                    totalCount = total,
                                    healthyCount = okNow,
                                    failedCount = failNow,
                                    currentSourceName = src.name,
                                )

                                // Batch update StateFlow every 6 sources without blocking disk, flush disk at end
                                if (done % 6 == 0 || done == total) {
                                    val snapshot = HashMap(pendingUpdates)
                                    pendingUpdates.clear()
                                    NovelStore.batchUpdateSourceCheckResults(
                                        updates = snapshot,
                                        autoDisableFailed = autoDisableBad,
                                        persistToDisk = (done == total),
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                if (pendingUpdates.isNotEmpty()) {
                    NovelStore.batchUpdateSourceCheckResults(
                        updates = HashMap(pendingUpdates),
                        autoDisableFailed = autoDisableBad,
                        persistToDisk = true,
                    )
                } else {
                    NovelStore.flushSourcesToDisk()
                }
                _healthProgress.value = _healthProgress.value.copy(running = false)
            }
        }
    }

    fun stopHealthCheck() {
        activeHealthJob?.cancel()
        _healthProgress.value = _healthProgress.value.copy(running = false)
        bgScope.launch { NovelStore.flushSourcesToDisk() }
    }

    suspend fun checkSourceAvailability(context: Context?, source: NovelSourceRecord): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val res = probeSingleSourceHealth(context, source, deepVerifyToc = true)
            NovelStore.updateSourceCheckResult(source.id, res.ok, res.latencyMs, res.message)
            res.ok to res.message
        }

    private suspend fun probeSingleSourceHealth(
        context: Context?,
        source: NovelSourceRecord,
        deepVerifyToc: Boolean,
    ): SourceHealthResult {
        val t0 = System.currentTimeMillis()
        return try {
            val result = withTimeoutOrNull(10_000L) {
                var books = searchSingleSource(context, source, "剑")
                if (books.isEmpty()) {
                    books = searchSingleSource(context, source, "仙")
                }
                if (books.isEmpty()) {
                    val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    return@withTimeoutOrNull SourceHealthResult(false, lat, "搜索无返回 (${lat}ms)")
                }
                if (deepVerifyToc) {
                    val sampleBook = books.first()
                    val (_, chs) = loadBookDetailAndChapters(
                        context = context,
                        book = sampleBook,
                        forceRefresh = true,
                        allowAutoRescue = false,
                    )
                    val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (chs.isEmpty()) {
                        return@withTimeoutOrNull SourceHealthResult(false, lat, "搜到书但目录解析为空")
                    }
                    SourceHealthResult(true, lat, "健康 · ${chs.size}章 (${lat}ms)")
                } else {
                    val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    SourceHealthResult(true, lat, "可用 · ${books.size}条 (${lat}ms)")
                }
            }
            result ?: SourceHealthResult(false, 10_000L, "请求超时 (>10s)")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            SourceHealthResult(false, lat, "异常: ${e.message?.take(32) ?: e.javaClass.simpleName}")
        }
    }

    // ---------------------------------------------------------------- Detail & Chapters (TOC): Deduped, Fast-Start & 0-Chapter Rescue

    private fun cacheTocInMemoryAndDisk(book: NovelBook, chapters: List<NovelChapter>) {
        if (chapters.isEmpty()) return
        if (ramTocCache.size > 32) ramTocCache.clear()
        ramTocCache[book.bookKey] = book to chapters
        NovelStore.saveCachedToc(book.bookKey, chapters)
    }

    /**
     * 阅读器首屏极速加载入口：
     * - 命中内存或磁盘目录缓存时 0ms 秒回；
     * - 若该书在详情抽屉已有正在进行中的目录请求，直接复用同一个请求（避免重复下载 300KB 目录页）；
     * - 对于多页目录（`nextTocUrl` 含几十页），仅拉取第 1 页目录（~300ms）即立刻返回供阅读器秒开第一章，同时后台并发补全全部剩余目录分页并通过 `tocBackgroundUpdates` 无感刷新；
     * - 若当前源返回 0 章或 502 故障，自动并发竞速健康书源无缝救援目录！
     */
    suspend fun loadBookDetailAndChaptersFastStart(
        context: Context?,
        book: NovelBook,
        neededChapterIndex: Int = 0,
    ): FastStartTocResult = withContext(Dispatchers.IO) {
        val appCtx = context?.applicationContext ?: context
        ramTocCache[book.bookKey]?.let { (cachedBook, cachedChs) ->
            if (cachedChs.size > neededChapterIndex) {
                return@withContext FastStartTocResult(
                    book = book.copy(
                        totalChapters = cachedChs.size,
                        latestChapterTitle = cachedChs.lastOrNull()?.title ?: cachedBook.latestChapterTitle,
                        tocUrl = cachedBook.tocUrl.ifBlank { book.tocUrl },
                        extraJson = cachedBook.extraJson.ifBlank { book.extraJson },
                    ),
                    chapters = cachedChs,
                    loadingMorePagesInBackground = false,
                )
            }
        }

        val diskToc = NovelStore.loadCachedToc(book.bookKey)
        if (diskToc.isNotEmpty() && diskToc.size > neededChapterIndex) {
            val updated = book.copy(
                totalChapters = diskToc.size,
                latestChapterTitle = diskToc.lastOrNull()?.title ?: book.latestChapterTitle,
            )
            ramTocCache[book.bookKey] = updated to diskToc
            return@withContext FastStartTocResult(updated, diskToc, false)
        }

        // If NovelDetailSheet already started full TOC download, share it instead of double-fetching!
        inFlightTocTasks[book.bookKey]?.let { existing ->
            val (b, chs) = existing.await()
            if (chs.isNotEmpty()) return@withContext FastStartTocResult(b, chs, false)
        }

        val source = findSource(book.sourceId)
        if (source != null && source.kind == NovelSourceKind.LEGADO && neededChapterIndex < 15) {
            val firstPageOutcome = runCatching {
                LegadoBookSourceEngine.fetchDetailAndChaptersProgressive(
                    context = appCtx,
                    source = source,
                    book = book,
                    firstPageOnly = true,
                )
            }.getOrNull()

            if (firstPageOutcome != null && firstPageOutcome.chapters.isNotEmpty()) {
                if (!firstPageOutcome.hasMoreTocPages) {
                    cacheTocInMemoryAndDisk(firstPageOutcome.book, firstPageOutcome.chapters)
                    return@withContext FastStartTocResult(firstPageOutcome.book, firstPageOutcome.chapters, false)
                } else {
                    // Return Page 1 chapters IMMEDIATELY so Chapter 1 renders in ~300ms, and complete remaining pages in background!
                    val seedBook = firstPageOutcome.book
                    bgScope.launch {
                        runCatching {
                            val (fullBook, fullChs) = loadBookDetailAndChapters(
                                context = appCtx,
                                book = seedBook,
                                forceRefresh = true,
                                allowAutoRescue = false,
                            )
                            if (fullChs.size > firstPageOutcome.chapters.size) {
                                _tocBackgroundUpdates.value = book.bookKey to (fullBook to fullChs)
                            }
                        }
                    }
                    return@withContext FastStartTocResult(seedBook, firstPageOutcome.chapters, true)
                }
            }
        }

        val (fullBook, fullChs) = loadBookDetailAndChapters(
            context = appCtx,
            book = book,
            forceRefresh = false,
            allowAutoRescue = true,
        )
        FastStartTocResult(fullBook, fullChs, false)
    }

    suspend fun loadBookDetailAndChapters(
        context: Context?,
        book: NovelBook,
        forceRefresh: Boolean = false,
        allowAutoRescue: Boolean = true,
    ): Pair<NovelBook, List<NovelChapter>> = withContext(Dispatchers.IO) {
        val appCtx = context?.applicationContext ?: context
        if (!forceRefresh) {
            ramTocCache[book.bookKey]?.let { (cachedBook, cachedChs) ->
                if (cachedChs.isNotEmpty()) {
                    return@withContext book.copy(
                        totalChapters = cachedChs.size,
                        latestChapterTitle = cachedChs.lastOrNull()?.title ?: cachedBook.latestChapterTitle,
                        tocUrl = cachedBook.tocUrl.ifBlank { book.tocUrl },
                        extraJson = cachedBook.extraJson.ifBlank { book.extraJson },
                    ) to cachedChs
                }
            }
            val cachedToc = NovelStore.loadCachedToc(book.bookKey)
            if (cachedToc.isNotEmpty()) {
                val enrichedFromDisk = book.copy(
                    totalChapters = cachedToc.size,
                    latestChapterTitle = cachedToc.lastOrNull()?.title ?: book.latestChapterTitle,
                )
                ramTocCache[book.bookKey] = enrichedFromDisk to cachedToc
                return@withContext enrichedFromDisk to cachedToc
            }
            inFlightTocTasks[book.bookKey]?.let { existing ->
                return@withContext existing.await()
            }
        }

        val deferred = CompletableDeferred<Pair<NovelBook, List<NovelChapter>>>()
        val prior = if (!forceRefresh) inFlightTocTasks.putIfAbsent(book.bookKey, deferred) else null
        if (prior != null) {
            return@withContext prior.await()
        }

        try {
            val directPair = runCatching {
                fetchDirectTocFromBookSource(appCtx, book)
            }.getOrNull()

            if (directPair != null && directPair.second.isNotEmpty()) {
                cacheTocInMemoryAndDisk(directPair.first, directPair.second)
                deferred.complete(directPair)
                return@withContext directPair
            }

            // Automatic 0-chapter / 502 rescue across healthy sources!
            if (allowAutoRescue && book.title.isNotBlank() &&
                book.sourceId != LocalBookParser.LOCAL_SOURCE_ID &&
                book.sourceId != BuiltinNovelProviders.SOURCE_CLASSICS_ID
            ) {
                raceFirstWorkingToc(appCtx, book)?.let { rescued ->
                    deferred.complete(rescued)
                    return@withContext rescued
                }
            }

            val fallbackOutcome = directPair ?: (book to emptyList())
            deferred.complete(fallbackOutcome)
            fallbackOutcome
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightTocTasks.remove(book.bookKey, deferred)
        }
    }

    private suspend fun fetchDirectTocFromBookSource(
        context: Context?,
        book: NovelBook,
    ): Pair<NovelBook, List<NovelChapter>> {
        if (book.sourceId == LocalBookParser.LOCAL_SOURCE_ID || (book.localPath.isNotBlank() && book.sourceId.startsWith("local"))) {
            val chs = LocalBookParser.loadLocalChapters(book)
            return book.copy(
                totalChapters = chs.size,
                latestChapterTitle = chs.lastOrNull()?.title ?: book.latestChapterTitle,
            ) to chs
        }

        val source = findSource(book.sourceId) ?: error("找不到对应书源（${book.sourceName}），请尝试点击「换源」")

        return when (source.id) {
            BuiltinNovelProviders.SOURCE_FANQIE_ID -> {
                val chs = BuiltinNovelProviders.fetchFanqieChapters(book)
                book.copy(
                    totalChapters = chs.size,
                    latestChapterTitle = chs.lastOrNull()?.title ?: book.latestChapterTitle,
                ) to chs
            }
            BuiltinNovelProviders.SOURCE_CLASSICS_ID -> {
                val chs = BuiltinNovelProviders.fetchClassicChapters(book.id)
                book.copy(totalChapters = chs.size) to chs
            }
            else -> when (source.kind) {
                NovelSourceKind.LEGADO -> LegadoBookSourceEngine.fetchDetailAndChapters(context, source, book)
                NovelSourceKind.JS -> {
                    if (context == null) error("JS 书源需要宿主上下文")
                    val chs = JsNovelSourceSandbox.fetchChapters(context, source, book)
                    book.copy(
                        totalChapters = chs.size,
                        latestChapterTitle = chs.lastOrNull()?.title ?: book.latestChapterTitle,
                    ) to chs
                }
                NovelSourceKind.OPDS -> {
                    val chs = OpdsNovelProvider.fetchChapters(source, book)
                    book.copy(
                        totalChapters = chs.size,
                        latestChapterTitle = chs.lastOrNull()?.title ?: book.latestChapterTitle,
                    ) to chs
                }
                NovelSourceKind.TVBOX -> TvBoxNovelBridge.fetchDetailAndChapters(source, book)
                NovelSourceKind.LOCAL -> {
                    val chs = LocalBookParser.loadLocalChapters(book)
                    book.copy(totalChapters = chs.size) to chs
                }
                else -> book to emptyList()
            }
        }
    }

    /**
     * 当某书源出现 502 / 站点失效 / 目录解析 0 章时，自动在健康书源中 6 路并发竞速救援章节目录
     */
    private suspend fun raceFirstWorkingToc(
        context: Context?,
        book: NovelBook,
    ): Pair<NovelBook, List<NovelChapter>>? {
        rememberedFallbackBooks[book.bookKey]?.let { memo ->
            val pair = runCatching { fetchDirectTocFromBookSource(context, memo) }.getOrNull()
            if (pair != null && pair.second.isNotEmpty()) {
                cacheTocInMemoryAndDisk(pair.first, pair.second)
                return pair.first.copy(
                    inBookshelf = book.inBookshelf,
                    pinned = book.pinned,
                    lastReadChapterIndex = book.lastReadChapterIndex.coerceIn(0, pair.second.lastIndex),
                ) to pair.second
            }
        }

        val candidates = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false).filter {
                it.searchable &&
                    it.id != book.sourceId &&
                    it.id != BuiltinNovelProviders.SOURCE_CLASSICS_ID &&
                    it.id != BuiltinNovelProviders.SOURCE_FANQIE_ID &&
                    it.lastCheckOk != false
            },
        ).take(24)

        if (candidates.isEmpty()) return null

        val winner = CompletableDeferred<Pair<NovelBook, List<NovelChapter>>?>()
        val foundFlag = AtomicBoolean(false)
        val remaining = AtomicInteger(candidates.size)
        val sem = Semaphore(6)

        return coroutineScope {
            val jobs = candidates.map { src ->
                launch(Dispatchers.IO) {
                    try {
                        sem.withPermit {
                            if (foundFlag.get()) return@withPermit
                            val attempt = withTimeoutOrNull(6_500L) {
                                val found = searchSingleSource(context, src, book.title)
                                val best = pickBestBookMatch(book, found) ?: return@withTimeoutOrNull null
                                val (detailed, chs) = fetchDirectTocFromBookSource(context, best)
                                if (chs.isNotEmpty()) detailed to chs else null
                            }
                            if (attempt != null && foundFlag.compareAndSet(false, true)) {
                                winner.complete(attempt)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                            winner.complete(null)
                        }
                    }
                }
            }
            val won = winner.await()
            jobs.forEach { it.cancel() }
            if (won != null) {
                rememberedFallbackBooks[book.bookKey] = won.first
                cacheTocInMemoryAndDisk(won.first, won.second)
                val rescuedBook = won.first.copy(
                    inBookshelf = book.inBookshelf,
                    pinned = book.pinned,
                    lastReadChapterIndex = book.lastReadChapterIndex.coerceIn(0, won.second.lastIndex),
                )
                rescuedBook to won.second
            } else {
                null
            }
        }
    }

    // ---------------------------------------------------------------- Chapter Content & Fast-Race Cross-Source Fallback

    suspend fun loadChapterContent(
        context: Context?,
        book: NovelBook,
        chapter: NovelChapter,
        forceNetwork: Boolean = false,
        allowFallbackSwitch: Boolean = true,
    ): NovelChapterContent = withContext(Dispatchers.IO) {
        val style = NovelStore.readerStyle.value
        val replaceRules = NovelStore.replaceRules.value

        if (!forceNetwork) {
            NovelStore.loadCachedChapterText(book.bookKey, chapter.index)?.let { cachedRaw ->
                val paragraphs = TextPurifier.normalizeToParagraphs(
                    rawContent = cachedRaw,
                    chapterTitle = chapter.title,
                    autoPurifyAds = style.autoPurifyAds,
                    replaceRules = replaceRules,
                )
                if (paragraphs.isNotEmpty()) {
                    return@withContext NovelChapterContent(
                        chapterIndex = chapter.index,
                        title = chapter.title,
                        paragraphs = paragraphs,
                        sourceId = book.sourceId,
                        sourceName = book.sourceName,
                    )
                }
            }
        }

        if (book.sourceId == LocalBookParser.LOCAL_SOURCE_ID) {
            return@withContext LocalBookParser.loadLocalChapterContent(
                book = book,
                chapter = chapter,
                autoPurifyAds = false,
                replaceRules = replaceRules,
            )
        }

        val source = findSource(book.sourceId)

        // Direct fetch from book's own source
        var directError: Throwable? = null
        val directResult = try {
            when (book.sourceId) {
                BuiltinNovelProviders.SOURCE_CLASSICS_ID -> {
                    BuiltinNovelProviders.fetchClassicChapterContent(book.id, chapter.index)
                }
                BuiltinNovelProviders.SOURCE_FANQIE_ID -> {
                    BuiltinNovelProviders.tryFetchFanqieGatewayContent(
                        book = book,
                        chapter = chapter,
                        autoPurifyAds = style.autoPurifyAds,
                        replaceRules = replaceRules,
                    )
                }
                else -> {
                    val src = source ?: error("未找到书源 ${book.sourceName}")
                    when (src.kind) {
                        NovelSourceKind.LEGADO -> LegadoBookSourceEngine.fetchChapterContent(
                            context = context,
                            source = src,
                            book = book,
                            chapter = chapter,
                            autoPurifyAds = style.autoPurifyAds,
                            userReplaceRules = replaceRules,
                        )
                        NovelSourceKind.JS -> {
                            if (context == null) error("JS 书源需要上下文")
                            JsNovelSourceSandbox.fetchChapterContent(
                                context = context,
                                source = src,
                                book = book,
                                chapter = chapter,
                                autoPurifyAds = style.autoPurifyAds,
                                replaceRules = replaceRules,
                            )
                        }
                        NovelSourceKind.OPDS -> OpdsNovelProvider.fetchChapterContent(
                            source = src,
                            book = book,
                            chapter = chapter,
                            autoPurifyAds = false,
                            replaceRules = replaceRules,
                        )
                        NovelSourceKind.TVBOX -> TvBoxNovelBridge.fetchChapterContent(
                            source = src,
                            chapter = chapter,
                            autoPurifyAds = style.autoPurifyAds,
                            replaceRules = replaceRules,
                        )
                        else -> null
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            directError = t
            null
        }

        if (directResult != null && directResult.paragraphs.isNotEmpty()) {
            NovelStore.saveCachedChapterText(book.bookKey, chapter.index, directResult.plainText)
            return@withContext directResult
        }

        // Fast-race cross-source fallback: uses remembered winning source first, then races healthy sources!
        if (allowFallbackSwitch) {
            raceFirstWorkingContent(
                context = context,
                book = book,
                targetChapterIndex = chapter.index,
                targetChapterTitle = chapter.title,
            )?.let { resolved ->
                NovelStore.saveCachedChapterText(book.bookKey, chapter.index, resolved.plainText)
                return@withContext resolved
            }
        }

        if (book.sourceId == BuiltinNovelProviders.SOURCE_FANQIE_ID) {
            val enabledCustomCount = NovelStore.sources.value.count { it.enabled }
            val tipLines = buildList {
                if (book.intro.isNotBlank()) {
                    add("【作品简介】")
                    book.intro.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
                    add("────────────────────")
                }
                if (enabledCustomCount == 0) {
                    add("当前尚未导入任何已启用的小说书源。")
                    add("请点击下方「书源与网关设置」导入你的阅读 3.0 (Legado) JSON 书源（或配置自建正文网关），导入后即可自动跨源阅读《${book.title}》！")
                } else {
                    add("已在当前已启用的 $enabledCustomCount 个书源中尝试自动匹配《${book.title}》的「${chapter.title}」，暂未匹配到可用正文（可能当前书源合集中含有较多失效源，或未收录该书）。")
                    add("建议：点击「书源与网关设置」运行一次「并发健康检测 → 一键关闭异常源」，或点击「一键换源」手动挑选书源。")
                }
            }
            return@withContext NovelChapterContent(
                chapterIndex = chapter.index,
                title = chapter.title,
                paragraphs = tipLines,
                sourceId = book.sourceId,
                sourceName = book.sourceName,
                isPreviewOrLocked = true,
            )
        }

        throw IllegalStateException(
            "正文加载失败（${directError?.message ?: book.sourceName}），请点击顶部「换源」切换其它可用书源",
        )
    }

    /**
     * 跨源极速竞速取正文：
     * 1. 若该书此前已匹配过可用源，直接走记忆源 ~200ms 秒取；
     * 2. 否则按健康度排序全部可用书源，6 路并发竞速，**第一个成功取回正文的书源立即胜出返回并取消其余慢请求**！
     */
    private suspend fun raceFirstWorkingContent(
        context: Context?,
        book: NovelBook,
        targetChapterIndex: Int,
        targetChapterTitle: String,
    ): NovelChapterContent? {
        // 1. Try remembered winning source first!
        rememberedFallbackBooks[book.bookKey]?.let { memoBook ->
            val memoContent = runCatching {
                val (_, chs) = loadBookDetailAndChapters(context, memoBook, allowAutoRescue = false)
                if (chs.isNotEmpty()) {
                    val alignedIdx = alignChapterIndex(chs, targetChapterIndex, targetChapterTitle)
                    loadChapterContent(context, memoBook, chs[alignedIdx], forceNetwork = false, allowFallbackSwitch = false)
                } else null
            }.getOrNull()
            if (memoContent != null && !memoContent.isPreviewOrLocked && memoContent.paragraphs.isNotEmpty()) {
                return memoContent.copy(
                    chapterIndex = targetChapterIndex,
                    title = targetChapterTitle,
                    sourceName = "${memoBook.sourceName} (自动换源)",
                )
            } else {
                rememberedFallbackBooks.remove(book.bookKey)
            }
        }

        // 2. Race top healthy enabled sources (skip sources known to be broken `lastCheckOk == false`)
        val candidates = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false).filter {
                it.searchable &&
                    it.id != book.sourceId &&
                    it.id != BuiltinNovelProviders.SOURCE_CLASSICS_ID &&
                    it.id != BuiltinNovelProviders.SOURCE_FANQIE_ID &&
                    it.lastCheckOk != false
            },
        ).take(48)

        if (candidates.isEmpty()) return null

        val winner = CompletableDeferred<Pair<NovelBook, NovelChapterContent>?>()
        val foundFlag = AtomicBoolean(false)
        val remaining = AtomicInteger(candidates.size)
        val semaphore = Semaphore(6)

        return coroutineScope {
            val jobs = candidates.map { src ->
                launch(Dispatchers.IO) {
                    try {
                        semaphore.withPermit {
                            if (foundFlag.get()) return@withPermit
                            val attempt = withTimeoutOrNull(9_000L) {
                                val books = searchSingleSource(context, src, book.title)
                                val best = pickBestBookMatch(book, books) ?: return@withTimeoutOrNull null
                                val (detailed, chs) = loadBookDetailAndChapters(context, best, allowAutoRescue = false)
                                if (chs.isEmpty()) return@withTimeoutOrNull null
                                val alignedIdx = alignChapterIndex(chs, targetChapterIndex, targetChapterTitle)
                                val content = loadChapterContent(
                                    context = context,
                                    book = detailed,
                                    chapter = chs[alignedIdx],
                                    forceNetwork = false,
                                    allowFallbackSwitch = false,
                                )
                                if (!content.isPreviewOrLocked && content.paragraphs.isNotEmpty()) {
                                    detailed to content
                                } else null
                            }
                            if (attempt != null && foundFlag.compareAndSet(false, true)) {
                                winner.complete(attempt)
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                            winner.complete(null)
                        }
                    }
                }
            }

            val result = winner.await()
            jobs.forEach { it.cancel() }
            if (result != null) {
                rememberedFallbackBooks[book.bookKey] = result.first
                result.second.copy(
                    chapterIndex = targetChapterIndex,
                    title = targetChapterTitle,
                    sourceName = "${result.first.sourceName} (自动换源)",
                )
            } else {
                null
            }
        }
    }

    fun prefetchUpcomingChapters(
        context: Context?,
        book: NovelBook,
        chapters: List<NovelChapter>,
        currentIndex: Int,
        aheadCount: Int = 5,
    ) {
        if (book.sourceId == LocalBookParser.LOCAL_SOURCE_ID || book.sourceId == BuiltinNovelProviders.SOURCE_CLASSICS_ID) return
        bgScope.launch {
            // Also warm previous chapter for instant backward turn
            val prevIdx = currentIndex - 1
            if (prevIdx in chapters.indices && !NovelStore.isChapterCached(book.bookKey, prevIdx)) {
                runCatching { loadChapterContent(context, book, chapters[prevIdx], forceNetwork = false, allowFallbackSwitch = true) }
            }
            for (offset in 1..aheadCount) {
                val idx = currentIndex + offset
                if (idx !in chapters.indices) break
                if (NovelStore.isChapterCached(book.bookKey, idx)) continue
                val ok = runCatching {
                    val c = loadChapterContent(context, book, chapters[idx], forceNetwork = false, allowFallbackSwitch = true)
                    !c.isPreviewOrLocked
                }.getOrDefault(false)
                if (!ok) break
            }
        }
    }

    // ---------------------------------------------------------------- Streaming Alternative Sources Finder (换源抽屉)

    fun findAlternativeSourcesStreaming(
        context: Context?,
        book: NovelBook,
        targetChapterIndex: Int,
        targetChapterTitle: String,
        maxSourcesToScan: Int = 60,
    ): Flow<Pair<List<AlternativeSourceMatch>, Boolean>> = channelFlow {
        val otherSources = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false).filter {
                it.searchable &&
                    it.id != book.sourceId &&
                    it.id != BuiltinNovelProviders.SOURCE_CLASSICS_ID &&
                    (it.id != BuiltinNovelProviders.SOURCE_FANQIE_ID || NovelStore.fanqieContentApiTemplate.isNotBlank()) &&
                    it.lastCheckOk != false
            },
        ).take(maxSourcesToScan)

        if (otherSources.isEmpty()) {
            send(emptyList<AlternativeSourceMatch>() to true)
            return@channelFlow
        }

        val ch = Channel<AlternativeSourceMatch?>(Channel.UNLIMITED)
        val semaphore = Semaphore(6)

        val job = launch(Dispatchers.IO) {
            coroutineScope {
                for (src in otherSources) {
                    launch {
                        semaphore.withPermit {
                            val match = withTimeoutOrNull(10_000L) {
                                runCatching {
                                    val t0 = System.currentTimeMillis()
                                    val foundBooks = searchSingleSource(context, src, book.title)
                                    val bestBook = pickBestBookMatch(book, foundBooks) ?: return@runCatching null
                                    val (detailedBook, chs) = loadBookDetailAndChapters(context, bestBook, allowAutoRescue = false)
                                    if (chs.isEmpty()) return@runCatching null
                                    val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                    val alignedIdx = alignChapterIndex(chs, targetChapterIndex, targetChapterTitle)
                                    AlternativeSourceMatch(
                                        book = detailedBook,
                                        matchedChapterIndex = alignedIdx,
                                        matchedChapterTitle = chs[alignedIdx].title,
                                        totalChapters = chs.size,
                                        latencyMs = latency,
                                    )
                                }.getOrNull()
                            }
                            ch.trySend(match)
                        }
                    }
                }
            }
            ch.close()
        }

        val collected = ArrayList<AlternativeSourceMatch>()
        val seenKeys = HashSet<String>()
        var doneCount = 0
        for (item in ch) {
            doneCount++
            if (item != null && seenKeys.add(item.book.bookKey)) {
                collected += item
                send(collected.sortedBy { it.latencyMs } to (doneCount >= otherSources.size))
            } else if (doneCount >= otherSources.size) {
                send(collected.sortedBy { it.latencyMs } to true)
            }
        }
        job.join()
    }

    suspend fun findAlternativeSources(
        context: Context?,
        book: NovelBook,
        targetChapterIndex: Int,
        targetChapterTitle: String,
        maxCandidates: Int = 15,
    ): List<AlternativeSourceMatch> {
        var latest = emptyList<AlternativeSourceMatch>()
        findAlternativeSourcesStreaming(context, book, targetChapterIndex, targetChapterTitle)
            .collect { (list, _) -> latest = list.take(maxCandidates) }
        return latest
    }

    private fun pickBestBookMatch(target: NovelBook, candidates: List<NovelBook>): NovelBook? {
        if (candidates.isEmpty()) return null
        val wantTitle = TextPurifier.normalizeTitleForCompare(target.title)
        val wantAuthor = TextPurifier.normalizeTitleForCompare(target.author)

        return candidates
            .mapNotNull { c ->
                val cTitle = TextPurifier.normalizeTitleForCompare(c.title)
                val cAuthor = TextPurifier.normalizeTitleForCompare(c.author)
                var score = 0
                if (cTitle == wantTitle) score += 100
                else if (cTitle.contains(wantTitle) || wantTitle.contains(cTitle)) score += 45
                else return@mapNotNull null

                if (wantAuthor.isNotEmpty() && cAuthor.isNotEmpty()) {
                    if (cAuthor == wantAuthor) score += 60
                    else if (cAuthor.contains(wantAuthor) || wantAuthor.contains(cAuthor)) score += 30
                    else score -= 35
                }
                c to score
            }
            .filter { it.second >= 45 }
            .maxByOrNull { it.second }
            ?.first
    }

    fun alignChapterIndex(
        chapters: List<NovelChapter>,
        targetIndex: Int,
        targetTitle: String,
    ): Int {
        if (chapters.isEmpty()) return 0
        if (targetTitle.isBlank()) return targetIndex.coerceIn(0, chapters.lastIndex)

        val normTarget = TextPurifier.normalizeTitleForCompare(targetTitle)
        chapters.indexOfFirst { TextPurifier.normalizeTitleForCompare(it.title) == normTarget }
            .takeIf { it >= 0 }?.let { return it }

        val wantNum = TextPurifier.extractChapterNumber(targetTitle)
        val wantCore = TextPurifier.extractChapterCoreTitle(targetTitle)

        if (wantNum != null && wantCore.length >= 2) {
            chapters.indexOfFirst { ch ->
                TextPurifier.extractChapterNumber(ch.title) == wantNum &&
                    TextPurifier.extractChapterCoreTitle(ch.title).let { it == wantCore || it.contains(wantCore) || wantCore.contains(it) }
            }.takeIf { it >= 0 }?.let { return it }
        }

        if (wantNum != null) {
            val numMatches = chapters.filter { TextPurifier.extractChapterNumber(it.title) == wantNum }
            if (numMatches.isNotEmpty()) {
                return numMatches.minBy { kotlin.math.abs(it.index - targetIndex) }.index
            }
        }

        if (wantCore.length >= 2) {
            chapters.indexOfFirst { ch ->
                val core = TextPurifier.extractChapterCoreTitle(ch.title)
                core.isNotEmpty() && (core == wantCore || core.contains(wantCore) || wantCore.contains(core))
            }.takeIf { it >= 0 }?.let { return it }
        }

        return targetIndex.coerceIn(0, chapters.lastIndex)
    }

    // ---------------------------------------------------------------- Batch Offline Cache & Bookshelf Update Check

    fun startBatchCache(
        context: Context?,
        book: NovelBook,
        chapters: List<NovelChapter>,
        startIndex: Int,
        count: Int,
    ) {
        activeCacheJob?.cancel()
        val targetSlice = chapters.drop(startIndex.coerceAtLeast(0)).take(count.coerceAtLeast(1))
        if (targetSlice.isEmpty()) return

        activeCacheJob = bgScope.launch {
            _cacheProgress.value = CacheTaskProgress(
                active = true,
                bookKey = book.bookKey,
                bookTitle = book.title,
                completed = 0,
                total = targetSlice.size,
                failed = 0,
            )
            val semaphore = Semaphore(3)
            var done = 0
            var failed = 0

            for (chunk in targetSlice.chunked(6)) {
                coroutineContext.ensureActive()
                coroutineScope {
                    chunk.map { ch ->
                        async {
                            semaphore.withPermit {
                                val ok = if (NovelStore.isChapterCached(book.bookKey, ch.index)) {
                                    true
                                } else {
                                    runCatching {
                                        val content = loadChapterContent(context, book, ch, forceNetwork = false)
                                        !content.isPreviewOrLocked && content.paragraphs.isNotEmpty()
                                    }.getOrDefault(false)
                                }
                                synchronized(this@NovelSourceCoordinator) {
                                    if (ok) done++ else failed++
                                    _cacheProgress.value = _cacheProgress.value.copy(
                                        completed = done,
                                        failed = failed,
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            _cacheProgress.value = _cacheProgress.value.copy(active = false)
        }
    }

    fun cancelBatchCache() {
        activeCacheJob?.cancel()
        _cacheProgress.value = CacheTaskProgress(active = false)
    }

    suspend fun refreshBookshelfUpdates(context: Context?): Int = withContext(Dispatchers.IO) {
        val shelf = NovelStore.bookshelf.value.filter {
            it.sourceId != LocalBookParser.LOCAL_SOURCE_ID &&
                it.sourceId != BuiltinNovelProviders.SOURCE_CLASSICS_ID
        }
        if (shelf.isEmpty()) return@withContext 0
        var updatedBooks = 0
        val semaphore = Semaphore(4)
        coroutineScope {
            shelf.map { book ->
                async {
                    semaphore.withPermit {
                        runCatching {
                            val (freshBook, freshChapters) = loadBookDetailAndChapters(context, book, forceRefresh = true)
                            if (freshChapters.size > book.totalChapters && book.totalChapters > 0) {
                                val addedCount = freshChapters.size - book.totalChapters
                                NovelStore.upsertBookshelf(
                                    freshBook.copy(
                                        unreadUpdates = book.unreadUpdates + addedCount,
                                        lastReadChapterIndex = book.lastReadChapterIndex,
                                        lastReadChapterTitle = book.lastReadChapterTitle,
                                        lastReadPageIndex = book.lastReadPageIndex,
                                        lastReadCharOffset = book.lastReadCharOffset,
                                    ),
                                )
                                synchronized(this@NovelSourceCoordinator) { updatedBooks++ }
                            } else if (freshChapters.isNotEmpty() && book.totalChapters == 0) {
                                NovelStore.upsertBookshelf(freshBook)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        updatedBooks
    }
}
