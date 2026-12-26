package com.github.tvbox.osc.mobile.ext.manga.provider

import android.content.Context
import com.github.tvbox.osc.mobile.ext.manga.engine.JsMangaSourceSandbox
import com.github.tvbox.osc.mobile.ext.manga.engine.LegadoMangaSourceEngine
import com.github.tvbox.osc.mobile.ext.manga.engine.LocalMangaParser
import com.github.tvbox.osc.mobile.ext.manga.model.MangaAlternativeMatch
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaExploreCategory
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaImageLoader
import com.github.tvbox.osc.mobile.ext.manga.store.MangaHealthResult
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicInteger

data class MangaExploreResult(
    val categories: List<MangaExploreCategory>,
    val books: List<MangaBook>,
    val hasMore: Boolean,
)

data class MangaStreamingSearchSnapshot(
    val books: List<MangaBook>,
    val completedSources: Int,
    val totalSources: Int,
    val finished: Boolean,
)

enum class MangaSearchMatchFilter(val label: String) {
    ALL("全部"),
    PRECISE("精准匹配"),
    EXACT_TITLE("同名"),
    HAS_LATEST("含最新话"),
}

enum class MangaDiscoverSubFilter(val label: String) {
    ALL("全部"),
    SERIAL("连载中"),
    FINISHED("已完结"),
}

data class MangaSearchSessionState(
    val query: String = "",
    val executedQuery: String = "",
    val searching: Boolean = false,
    val books: List<MangaBook> = emptyList(),
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val errorText: String = "",
    val matchFilter: MangaSearchMatchFilter = MangaSearchMatchFilter.ALL,
    val sourceFilterId: String = "",
    val categoryFilter: String = "",
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class MangaDiscoverCacheEntry(
    val categories: List<MangaExploreCategory>,
    val books: List<MangaBook>,
    val page: Int,
    val hasMore: Boolean,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

data class MangaHealthCheckProgress(
    val running: Boolean = false,
    val checkedCount: Int = 0,
    val totalCount: Int = 0,
    val healthyCount: Int = 0,
    val failedCount: Int = 0,
    val currentSourceName: String = "",
)

data class MangaDownloadProgress(
    val active: Boolean = false,
    val mangaKey: String = "",
    val mangaTitle: String = "",
    val completedChapters: Int = 0,
    val totalChapters: Int = 0,
    val completedImages: Int = 0,
)

/**
 * 多源漫画核心调度器（完整吸纳前序模块实测沉淀的最佳工程实践）：
 * 1. **全局持久搜索与发现会话 (`searchSession` & `discoverCache`)**：切换底部导航或进入设置/详情返回时 **0ms 原位恢复结果与滚动坐标，绝不重复检索**
 * 2. **8 路并发流式搜索 (`searchAllStreaming`)**：「出来几个放几个」，任一图源命中即刻推流上屏，严格按 `mangaKey` 去重防闪退
 * 3. **10 线程高并发双阶图源健康检测 (`startSourcesHealthCheck`)**：并发验证「搜索 + 话次目录」，支持边检边自动屏蔽异常源与一键关闭异常
 * 4. **进行中目录去重与 0 话跨源自动救援 (`loadDetailAndChapters`)**：详情页点开读直接复用在途请求；单源 502 或 0 话时自动在健康图源中并发竞速补救
 * 5. **后台离线缓存原图 (`startBatchDownload`)**：支持批量离线缓存后 N 话 / 全本高清漫画图片至本地磁盘
 */
object MangaSourceCoordinator {
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _searchSession = MutableStateFlow(MangaSearchSessionState())
    val searchSession: StateFlow<MangaSearchSessionState> = _searchSession.asStateFlow()
    private var activeSearchJob: Job? = null
    private var debounceSearchJob: Job? = null

    private val _healthProgress = MutableStateFlow(MangaHealthCheckProgress())
    val healthProgress: StateFlow<MangaHealthCheckProgress> = _healthProgress.asStateFlow()
    private var activeHealthJob: Job? = null

    private val _downloadProgress = MutableStateFlow(MangaDownloadProgress())
    val downloadProgress: StateFlow<MangaDownloadProgress> = _downloadProgress.asStateFlow()
    private var activeDownloadJob: Job? = null

    // Persistent Discover UI Session across tab switches
    var savedPrimaryTab: Int? = null
    var savedSelectedSourceId: String = ""
    val savedCategoryIdxBySource = ConcurrentHashMap<String, Int>()
    var savedDiscoverSubFilter: MangaDiscoverSubFilter = MangaDiscoverSubFilter.ALL
    var savedDiscoverKeyword: String = ""
    private val discoverCache = ConcurrentHashMap<String, MangaDiscoverCacheEntry>()

    // RAM TOC Cache & In-Flight Request Deduplication
    private val ramTocCache = ConcurrentHashMap<String, Pair<MangaBook, List<MangaChapter>>>()
    private val inFlightTocTasks = ConcurrentHashMap<String, CompletableDeferred<Pair<MangaBook, List<MangaChapter>>>>()
    private val inFlightChapterPageTasks = ConcurrentHashMap<String, CompletableDeferred<MangaChapterPages>>()

    // Cross-source rescue memory
    private val rememberedRescueBooks = ConcurrentHashMap<String, MangaBook>()

    fun getDiscoverCache(sourceId: String, categoryUrl: String): MangaDiscoverCacheEntry? =
        discoverCache["$sourceId::$categoryUrl"]

    fun putDiscoverCache(sourceId: String, categoryUrl: String, entry: MangaDiscoverCacheEntry) {
        if (discoverCache.size > 48) discoverCache.clear()
        discoverCache["$sourceId::$categoryUrl"] = entry
    }

    fun updateDiscoverScroll(sourceId: String, categoryUrl: String, index: Int, offset: Int) {
        val key = "$sourceId::$categoryUrl"
        discoverCache[key]?.let {
            discoverCache[key] = it.copy(scrollIndex = index, scrollOffset = offset)
        }
    }

    // ─────────────────────── Persistent Streaming Search ───────────────────────

    fun updateSearchInput(context: Context?, newInput: String) {
        val trimmed = newInput.trim()
        if (trimmed.isEmpty()) {
            debounceSearchJob?.cancel()
            activeSearchJob?.cancel()
            _searchSession.value = MangaSearchSessionState()
            return
        }
        val cur = _searchSession.value
        _searchSession.value = cur.copy(query = newInput)
        if (trimmed == cur.executedQuery && (cur.searching || cur.books.isNotEmpty() || cur.completedSources > 0)) {
            return
        }
        val appCtx = context?.applicationContext
        debounceSearchJob?.cancel()
        debounceSearchJob = bgScope.launch {
            delay(380L)
            triggerPersistentSearchNow(appCtx, trimmed, force = false)
        }
    }

    fun triggerPersistentSearchNow(
        context: Context?,
        rawQuery: String = _searchSession.value.query,
        force: Boolean = false,
    ) {
        debounceSearchJob?.cancel()
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            activeSearchJob?.cancel()
            _searchSession.value = MangaSearchSessionState()
            return
        }
        val cur = _searchSession.value
        if (!force && trimmed == cur.executedQuery && (cur.searching || cur.books.isNotEmpty())) {
            return
        }
        activeSearchJob?.cancel()
        val appCtx = context?.applicationContext
        _searchSession.value = MangaSearchSessionState(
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
                    val emptySourcesMsg = if (snap.finished && snap.totalSources == 0) {
                        "尚未加载漫画图源，请点右上角「图源管理」导入外部图源"
                    } else {
                        ""
                    }
                    _searchSession.value = _searchSession.value.copy(
                        books = snap.books,
                        completedSources = snap.completedSources,
                        totalSources = snap.totalSources,
                        searching = !snap.finished,
                        errorText = emptySourcesMsg,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _searchSession.value = _searchSession.value.copy(
                    errorText = t.message ?: "搜索异常",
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
        matchFilter: MangaSearchMatchFilter = _searchSession.value.matchFilter,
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

    // ─────────────────────── Sources Registry ───────────────────────

    fun allAvailableSources(includeDisabled: Boolean = false): List<MangaSourceRecord> {
        val tvbox = TvBoxMangaBridge.availableTvBoxMangaSources()
        val userSources = MangaStore.sources.value
        val combined = tvbox + userSources
        return if (includeDisabled) combined else combined.filter { it.enabled }
    }

    fun exploreSources(): List<MangaSourceRecord> =
        allAvailableSources(includeDisabled = false).filter {
            it.exploreEnabled && (
                it.exploreCategories.isNotEmpty() ||
                    it.kind == MangaSourceKind.KOMGA_OPDS ||
                    it.kind == MangaSourceKind.TVBOX
                )
        }

    fun findSource(sourceId: String): MangaSourceRecord? {
        if (sourceId == LocalMangaParser.LOCAL_SOURCE_ID) {
            return MangaSourceRecord(
                id = LocalMangaParser.LOCAL_SOURCE_ID,
                name = LocalMangaParser.LOCAL_SOURCE_NAME,
                kind = MangaSourceKind.LOCAL,
            )
        }
        return allAvailableSources(includeDisabled = true).firstOrNull { it.id == sourceId }
    }

    private fun prioritizeSearchSources(sources: List<MangaSourceRecord>): List<MangaSourceRecord> =
        sources.sortedWith(
            compareByDescending<MangaSourceRecord> {
                when (it.lastCheckOk) {
                    true -> 2
                    null -> 1
                    false -> 0
                }
            }
                .thenBy { if (it.lastLatencyMs > 0L) it.lastLatencyMs else 5_000L }
                .thenByDescending { it.weight },
        )

    // ─────────────────────── Explore / Infinite Paging ───────────────────────

    suspend fun explore(
        context: Context?,
        source: MangaSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): MangaExploreResult = withContext(Dispatchers.IO) {
        val shelfKeys = MangaStore.bookshelf.value.map { it.mangaKey }.toSet()
        fun markShelf(list: List<MangaBook>): List<MangaBook> =
            list.map { if (it.mangaKey in shelfKeys) it.copy(inBookshelf = true) else it }

        when (source.kind) {
            MangaSourceKind.TVBOX -> {
                val (cats, books) = TvBoxMangaBridge.fetchCategoriesAndHome(source, categoryUrl, page)
                MangaExploreResult(cats, markShelf(books), books.size >= 12)
            }
            MangaSourceKind.KOMGA_OPDS -> {
                val cats = if (source.exploreCategories.isEmpty() && page == 1) {
                    runCatching { KomgaOpdsMangaProvider.probeCatalogCategories(source) }.getOrDefault(emptyList())
                } else {
                    source.exploreCategories
                }
                val targetCat = categoryUrl.ifBlank { cats.firstOrNull()?.url.orEmpty() }
                val (books, hasMore) = KomgaOpdsMangaProvider.explore(source, targetCat, page)
                MangaExploreResult(cats, markShelf(books), hasMore)
            }
            MangaSourceKind.JS -> {
                if (context == null) error("JS 沙箱需要 Context")
                val books = JsMangaSourceSandbox.explore(context, source, categoryUrl, page)
                MangaExploreResult(source.exploreCategories, markShelf(books), books.size >= 10)
            }
            MangaSourceKind.LEGADO -> {
                val supportsPaging = categoryUrl.contains("searchPage") || categoryUrl.contains("{{page")
                if (page > 1 && !supportsPaging) {
                    MangaExploreResult(source.exploreCategories, emptyList(), false)
                } else {
                    val books = LegadoMangaSourceEngine.explore(context, source, categoryUrl, page)
                    MangaExploreResult(source.exploreCategories, markShelf(books), supportsPaging && books.size >= 8)
                }
            }
            MangaSourceKind.LOCAL -> MangaExploreResult(emptyList(), emptyList(), false)
        }
    }

    // ─────────────────────── 8-Way Streaming Search ───────────────────────

    fun searchAllStreaming(
        context: Context?,
        keyword: String,
    ): Flow<MangaStreamingSearchSnapshot> = channelFlow {
        val cleanKw = keyword.trim()
        val candidateSources = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false).filter { it.searchable && it.kind != MangaSourceKind.LOCAL },
        )
        val total = candidateSources.size
        if (cleanKw.isEmpty() || total == 0) {
            send(MangaStreamingSearchSnapshot(emptyList(), 0, total, finished = true))
            return@channelFlow
        }

        val shelfKeys = MangaStore.bookshelf.value.map { it.mangaKey }.toSet()
        val stateLock = Any()
        val seenKeys = LinkedHashSet<String>()
        val aggregated = ArrayList<MangaBook>()
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(8)

        send(MangaStreamingSearchSnapshot(emptyList(), 0, total, finished = false))

        coroutineScope {
            candidateSources.map { src ->
                launch(Dispatchers.IO) {
                    val hits: List<MangaBook> = semaphore.withPermit {
                        withTimeoutOrNull(10_500L) {
                            runCatching { searchSingleSource(context, src, cleanKw) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                    val doneNow = completed.incrementAndGet()
                    val snapshotList = synchronized(stateLock) {
                        for (b in hits) {
                            if (seenKeys.add(b.mangaKey)) {
                                aggregated += if (b.mangaKey in shelfKeys) b.copy(inBookshelf = true) else b
                            }
                        }
                        sortSearchResults(aggregated, cleanKw)
                    }
                    send(
                        MangaStreamingSearchSnapshot(
                            books = snapshotList,
                            completedSources = doneNow,
                            totalSources = total,
                            finished = doneNow >= total,
                        ),
                    )
                }
            }
        }
    }

    suspend fun searchSingleSource(
        context: Context?,
        source: MangaSourceRecord,
        keyword: String,
    ): List<MangaBook> = withContext(Dispatchers.IO) {
        when (source.kind) {
            MangaSourceKind.TVBOX -> TvBoxMangaBridge.search(source, keyword)
            MangaSourceKind.KOMGA_OPDS -> KomgaOpdsMangaProvider.search(source, keyword)
            MangaSourceKind.JS -> {
                if (context == null) emptyList()
                else JsMangaSourceSandbox.search(context, source, keyword)
            }
            MangaSourceKind.LEGADO -> LegadoMangaSourceEngine.search(context, source, keyword)
            MangaSourceKind.LOCAL -> emptyList()
        }
    }

    private fun sortSearchResults(list: List<MangaBook>, keyword: String): List<MangaBook> =
        list.sortedWith(
            compareByDescending<MangaBook> { it.title.equals(keyword, ignoreCase = true) }
                .thenByDescending { it.title.startsWith(keyword, ignoreCase = true) }
                .thenByDescending { it.title.contains(keyword, ignoreCase = true) }
                .thenByDescending { it.inBookshelf },
        )

    // ─────────────────────── Detail, Chapters & 0-Chapter Cross-Source Rescue ───────────────────────

    suspend fun loadDetailAndChapters(
        context: Context?,
        book: MangaBook,
        forceRefresh: Boolean = false,
    ): Pair<MangaBook, List<MangaChapter>> = withContext(Dispatchers.IO) {
        val key = book.mangaKey
        if (!forceRefresh) {
            ramTocCache[key]?.takeIf { it.second.isNotEmpty() }?.let { return@withContext it }
            if (book.sourceId == LocalMangaParser.LOCAL_SOURCE_ID) {
                val disk = MangaStore.loadCachedToc(key)
                if (disk.isNotEmpty()) return@withContext book.copy(totalChapters = disk.size) to disk
            }
        }

        inFlightTocTasks[key]?.let { existing ->
            return@withContext existing.await()
        }

        val deferred = CompletableDeferred<Pair<MangaBook, List<MangaChapter>>>()
        val prev = inFlightTocTasks.putIfAbsent(key, deferred)
        if (prev != null) return@withContext prev.await()

        try {
            val primaryResult = runCatching {
                fetchDirectDetailAndChapters(context, book)
            }.getOrNull()

            val finalPair = if (primaryResult != null && primaryResult.second.isNotEmpty()) {
                primaryResult
            } else {
                // Disk cache fallback before cross-source rescue
                val diskCached = if (!forceRefresh) MangaStore.loadCachedToc(key) else emptyList()
                if (diskCached.isNotEmpty()) {
                    book.copy(totalChapters = diskCached.size) to diskCached
                } else {
                    // 0-Chapter / 502 Automatic Cross-Source Rescue!
                    raceRescueChapters(context, book)
                        ?: error("当前图源暂无法读取目录（0 话），建议点右上角「换源」或导入其它图源")
                }
            }

            if (finalPair.second.isNotEmpty()) {
                ramTocCache[key] = finalPair
                MangaStore.saveCachedToc(key, finalPair.second)
            }
            deferred.complete(finalPair)
            finalPair
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightTocTasks.remove(key, deferred)
        }
    }

    private suspend fun fetchDirectDetailAndChapters(
        context: Context?,
        book: MangaBook,
    ): Pair<MangaBook, List<MangaChapter>> {
        val source = findSource(book.sourceId) ?: error("找不到漫画源: ${book.sourceId}")
        return when (source.kind) {
            MangaSourceKind.LOCAL -> {
                val cached = MangaStore.loadCachedToc(book.mangaKey)
                if (cached.isNotEmpty()) {
                    book.copy(totalChapters = cached.size) to cached
                } else {
                    val reparsed = LocalMangaParser.importFromFile(java.io.File(book.localPath), book.title)
                    val chs = MangaStore.loadCachedToc(reparsed.mangaKey)
                    reparsed to chs
                }
            }
            MangaSourceKind.TVBOX -> TvBoxMangaBridge.fetchDetailAndChapters(source, book)
            MangaSourceKind.KOMGA_OPDS -> KomgaOpdsMangaProvider.fetchChapters(source, book)
            MangaSourceKind.JS -> {
                if (context == null) error("JS 图源需要 Context")
                JsMangaSourceSandbox.fetchChapters(context, source, book)
            }
            MangaSourceKind.LEGADO -> LegadoMangaSourceEngine.fetchDetailAndChapters(context, source, book)
        }
    }

    private suspend fun raceRescueChapters(
        context: Context?,
        brokenBook: MangaBook,
    ): Pair<MangaBook, List<MangaChapter>>? = coroutineScope {
        rememberedRescueBooks[brokenBook.mangaKey]?.let { remembered ->
            val hit = runCatching { fetchDirectDetailAndChapters(context, remembered) }.getOrNull()
            if (hit != null && hit.second.isNotEmpty()) return@coroutineScope hit
        }

        val candidates = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false)
                .filter { it.searchable && it.id != brokenBook.sourceId && it.kind != MangaSourceKind.LOCAL },
        ).take(6)

        if (candidates.isEmpty()) return@coroutineScope null
        val results = candidates.map { src ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(9_000L) {
                    runCatching {
                        val hits = searchSingleSource(context, src, brokenBook.title)
                        val matched = hits.firstOrNull { it.title.equals(brokenBook.title, ignoreCase = true) }
                            ?: hits.firstOrNull { it.title.contains(brokenBook.title, ignoreCase = true) }
                            ?: return@runCatching null
                        val pair = fetchDirectDetailAndChapters(context, matched)
                        pair.takeIf { it.second.isNotEmpty() }
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()

        val best = results.maxByOrNull { it.second.size } ?: return@coroutineScope null
        rememberedRescueBooks[brokenBook.mangaKey] = best.first
        best
    }

    // ─────────────────────── Chapter Image Pages Loading ───────────────────────

    suspend fun loadChapterPages(
        context: Context?,
        book: MangaBook,
        chapter: MangaChapter,
        forceRefresh: Boolean = false,
    ): MangaChapterPages = withContext(Dispatchers.IO) {
        val effectiveBook = rememberedRescueBooks[book.mangaKey] ?: book
        val taskKey = "${effectiveBook.mangaKey}::ch_${chapter.index}"

        if (!forceRefresh && effectiveBook.sourceId != LocalMangaParser.LOCAL_SOURCE_ID) {
            MangaStore.loadCachedChapterPages(effectiveBook.mangaKey, chapter.index)?.let { return@withContext it }
        }

        inFlightChapterPageTasks[taskKey]?.let { return@withContext it.await() }

        val deferred = CompletableDeferred<MangaChapterPages>()
        val prev = inFlightChapterPageTasks.putIfAbsent(taskKey, deferred)
        if (prev != null) return@withContext prev.await()

        try {
            val source = findSource(effectiveBook.sourceId) ?: error("图源不存在: ${effectiveBook.sourceId}")
            val pagesResult = when (source.kind) {
                MangaSourceKind.LOCAL -> LocalMangaParser.loadLocalChapterPages(effectiveBook, chapter)
                MangaSourceKind.TVBOX -> TvBoxMangaBridge.fetchChapterPages(source, chapter)
                MangaSourceKind.KOMGA_OPDS -> KomgaOpdsMangaProvider.fetchChapterPages(source, effectiveBook, chapter)
                MangaSourceKind.JS -> {
                    if (context == null) error("JS 图源需要 Context")
                    JsMangaSourceSandbox.fetchChapterPages(context, source, effectiveBook, chapter)
                }
                MangaSourceKind.LEGADO -> LegadoMangaSourceEngine.fetchChapterPages(context, source, effectiveBook, chapter)
            }

            if (pagesResult.pages.isNotEmpty() && source.kind != MangaSourceKind.LOCAL) {
                MangaStore.saveCachedChapterPages(effectiveBook.mangaKey, chapter.index, pagesResult)
            }
            deferred.complete(pagesResult)
            pagesResult
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightChapterPageTasks.remove(taskKey, deferred)
        }
    }

    // ─────────────────────── Alternative Source Matching (One-Click Switch Source) ───────────────────────

    suspend fun findAlternativeSources(
        context: Context?,
        currentBook: MangaBook,
        currentChapterIndex: Int,
        currentChapterTitle: String,
    ): List<MangaAlternativeMatch> = withContext(Dispatchers.IO) {
        val candidates = prioritizeSearchSources(
            allAvailableSources(includeDisabled = false)
                .filter { it.searchable && it.id != currentBook.sourceId && it.kind != MangaSourceKind.LOCAL },
        ).take(10)

        val sem = Semaphore(6)
        coroutineScope {
            candidates.map { src ->
                async {
                    sem.withPermit {
                        withTimeoutOrNull(10_000L) {
                            runCatching {
                                val t0 = System.currentTimeMillis()
                                val hits = searchSingleSource(context, src, currentBook.title)
                                val hit = hits.firstOrNull { it.title.equals(currentBook.title, ignoreCase = true) }
                                    ?: hits.firstOrNull {
                                        it.title.contains(currentBook.title, ignoreCase = true) ||
                                            currentBook.title.contains(it.title, ignoreCase = true)
                                    } ?: return@runCatching null

                                val (detailBook, chs) = fetchDirectDetailAndChapters(context, hit)
                                if (chs.isEmpty()) return@runCatching null
                                val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)

                                val cleanTarget = normalizeChapterTitleForMatch(currentChapterTitle)
                                val matchedIdx = chs.indexOfFirst {
                                    normalizeChapterTitleForMatch(it.title) == cleanTarget
                                }.takeIf { it >= 0 }
                                    ?: currentChapterIndex.coerceIn(0, chs.lastIndex)

                                MangaAlternativeMatch(
                                    source = src,
                                    book = detailBook,
                                    chapters = chs,
                                    matchedChapterIndex = matchedIdx,
                                    latencyMs = latency,
                                )
                            }.getOrNull()
                        }
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.latencyMs }
        }
    }

    private fun normalizeChapterTitleForMatch(title: String): String =
        title.lowercase().replace(Regex("""[\s·:：\-_()（）【】]"""), "")

    // ─────────────────────── 10-Thread Concurrent Source Health Check ───────────────────────

    fun startSourcesHealthCheck(
        context: Context?,
        targets: List<MangaSourceRecord> = MangaStore.sources.value,
        autoDisableFailed: Boolean = true,
    ) {
        if (_healthProgress.value.running) return
        if (targets.isEmpty()) return
        val appCtx = context?.applicationContext
        activeHealthJob?.cancel()
        activeHealthJob = bgScope.launch {
            _healthProgress.value = MangaHealthCheckProgress(
                running = true,
                checkedCount = 0,
                totalCount = targets.size,
                healthyCount = 0,
                failedCount = 0,
            )

            val sem = Semaphore(10)
            val checked = AtomicInteger(0)
            val healthy = AtomicInteger(0)
            val failed = AtomicInteger(0)
            val pendingFlush = ArrayList<MangaHealthResult>()
            val flushLock = Any()

            try {
                coroutineScope {
                    targets.map { src ->
                        launch {
                            val result = sem.withPermit {
                                checkSingleSourceHealth(appCtx, src)
                            }
                            if (result.ok) healthy.incrementAndGet() else failed.incrementAndGet()
                            val c = checked.incrementAndGet()

                            var batchToApply: List<MangaHealthResult>? = null
                            synchronized(flushLock) {
                                pendingFlush += result
                                if (pendingFlush.size >= 12 || c >= targets.size) {
                                    batchToApply = pendingFlush.toList()
                                    pendingFlush.clear()
                                }
                            }
                            batchToApply?.let { MangaStore.applyHealthBatch(it, autoDisableFailed) }

                            _healthProgress.value = MangaHealthCheckProgress(
                                running = c < targets.size,
                                checkedCount = c,
                                totalCount = targets.size,
                                healthyCount = healthy.get(),
                                failedCount = failed.get(),
                                currentSourceName = src.name,
                            )
                        }
                    }
                }
            } finally {
                val leftover = synchronized(flushLock) {
                    val copy = pendingFlush.toList()
                    pendingFlush.clear()
                    copy
                }
                if (leftover.isNotEmpty()) {
                    MangaStore.applyHealthBatch(leftover, autoDisableFailed)
                }
                _healthProgress.value = _healthProgress.value.copy(running = false)
            }
        }
    }

    fun stopSourcesHealthCheck() {
        activeHealthJob?.cancel()
        _healthProgress.value = _healthProgress.value.copy(running = false)
    }

    private suspend fun checkSingleSourceHealth(
        context: Context?,
        source: MangaSourceRecord,
    ): MangaHealthResult {
        val t0 = System.currentTimeMillis()
        return withTimeoutOrNull(11_000L) {
            runCatching {
                val books = if (source.searchable) {
                    searchSingleSource(context, source, "一人")
                        .ifEmpty { searchSingleSource(context, source, "斗罗") }
                } else if (source.exploreCategories.isNotEmpty()) {
                    explore(context, source, source.exploreCategories.first().url, 1).books
                } else {
                    emptyList()
                }
                if (books.isEmpty()) error("搜索/发现返回 0 部漫画")
                // Try up to first 3 matched books (and fallback to explore[0]) so a single copyright-deleted entry never falsely fails a healthy source
                var validChaptersCount = 0
                for (candidate in books.take(3)) {
                    val chs = runCatching { fetchDirectDetailAndChapters(context, candidate).second }.getOrDefault(emptyList())
                    if (chs.isNotEmpty()) {
                        validChaptersCount = chs.size
                        break
                    }
                }
                if (validChaptersCount == 0 && source.exploreCategories.isNotEmpty()) {
                    val expBook = runCatching { explore(context, source, source.exploreCategories.first().url, 1).books.firstOrNull() }.getOrNull()
                    if (expBook != null) {
                        validChaptersCount = runCatching { fetchDirectDetailAndChapters(context, expBook).second.size }.getOrDefault(0)
                    }
                }
                if (validChaptersCount == 0) error("章节目录解析为 0 话")
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                MangaHealthResult(sourceId = source.id, ok = true, latencyMs = elapsed)
            }.getOrElse { err ->
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                MangaHealthResult(
                    sourceId = source.id,
                    ok = false,
                    latencyMs = elapsed,
                    error = (err.message ?: "校验失败").take(80),
                )
            }
        } ?: MangaHealthResult(
            sourceId = source.id,
            ok = false,
            latencyMs = 11_000L,
            error = "连接或解析超时 (>11s)",
        )
    }

    // ─────────────────────── Bookshelf Update Check & Batch Offline Image Caching ───────────────────────

    suspend fun checkBookshelfUpdates(context: Context?): Int = withContext(Dispatchers.IO) {
        val shelf = MangaStore.bookshelf.value.filter { it.sourceId != LocalMangaParser.LOCAL_SOURCE_ID }
        if (shelf.isEmpty()) return@withContext 0
        val sem = Semaphore(4)
        var updatedBooks = 0
        coroutineScope {
            shelf.map { book ->
                async {
                    sem.withPermit {
                        runCatching {
                            val (freshBook, chs) = fetchDirectDetailAndChapters(context, book)
                            if (chs.size > book.totalChapters && book.totalChapters > 0) {
                                val diff = chs.size - book.totalChapters
                                MangaStore.upsertBookshelf(
                                    book.copy(
                                        totalChapters = chs.size,
                                        latestChapterTitle = chs.last().title,
                                        unreadUpdates = book.unreadUpdates + diff,
                                        coverUrl = freshBook.coverUrl.ifBlank { book.coverUrl },
                                    ),
                                )
                                MangaStore.saveCachedToc(book.mangaKey, chs)
                                updatedBooks++
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        updatedBooks
    }

    fun startBatchDownload(
        context: Context?,
        book: MangaBook,
        chapters: List<MangaChapter>,
    ) {
        if (chapters.isEmpty()) return
        activeDownloadJob?.cancel()
        val appCtx = context?.applicationContext
        activeDownloadJob = bgScope.launch {
            _downloadProgress.value = MangaDownloadProgress(
                active = true,
                mangaKey = book.mangaKey,
                mangaTitle = book.title,
                completedChapters = 0,
                totalChapters = chapters.size,
                completedImages = 0,
            )
            var doneCh = 0
            val imgCounter = AtomicInteger(0)
            val imgSem = Semaphore(5)
            try {
                for (ch in chapters) {
                    val chPages = runCatching {
                        loadChapterPages(appCtx, book, ch, forceRefresh = false)
                    }.getOrNull()
                    if (chPages != null) {
                        coroutineScope {
                            chPages.pages.map { p ->
                                async {
                                    imgSem.withPermit {
                                        if (MangaImageLoader.downloadPageToDiskBlocking(p)) {
                                            val imgs = imgCounter.incrementAndGet()
                                            _downloadProgress.value = _downloadProgress.value.copy(completedImages = imgs)
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                    doneCh++
                    _downloadProgress.value = _downloadProgress.value.copy(
                        completedChapters = doneCh,
                        completedImages = imgCounter.get(),
                    )
                }
            } finally {
                delay(1200L)
                _downloadProgress.value = MangaDownloadProgress()
            }
        }
    }

    fun stopBatchDownload() {
        activeDownloadJob?.cancel()
        _downloadProgress.value = MangaDownloadProgress()
    }
}
