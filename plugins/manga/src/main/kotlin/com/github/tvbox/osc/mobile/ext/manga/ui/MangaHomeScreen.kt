package com.github.tvbox.osc.mobile.ext.manga.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.manga.engine.LocalMangaParser
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaExploreCategory
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaDiscoverCacheEntry
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaDiscoverSubFilter
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaSearchMatchFilter
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaSourceCoordinator
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import com.github.tvbox.osc.mobile.ui.adaptive.bottomNavClearance
import com.github.tvbox.osc.mobile.ui.adaptive.posterColumns
import com.github.tvbox.osc.mobile.ui.adaptive.tabContentPadding
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 轻量自适应漫画主页：
 * - 全局会话保持：切换底部导航或打开图源管理再返回时 0ms 原位恢复搜索结果与发现海报墙，绝不重搜
 * - 8 路并发流式聚合搜索（「出来几个放几个」）+ 多维即时筛选（匹配度 / 单击图源胶囊 / 题材）
 * - 发现海报墙无限滚动加载（距底部 6 部自动翻页）+ 侧栏/顶栏双分类导航
 * - 漫架网格/列表双视图、一键追更与本地 CBZ/ZIP/EPUB 一键导入
 */
@Composable
fun MangaHomeScreen(
    bottomPadding: Dp,
    onOpenSources: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()

    LaunchedEffect(Unit) { MangaStore.init(context) }

    val bookshelf by MangaStore.bookshelf.collectAsStateWithLifecycle()
    val history by MangaStore.history.collectAsStateWithLifecycle()
    val userSources by MangaStore.sources.collectAsStateWithLifecycle()
    val gridMode by MangaStore.shelfGridMode.collectAsStateWithLifecycle()
    val downloadProgress by MangaSourceCoordinator.downloadProgress.collectAsStateWithLifecycle()
    val searchSession by MangaSourceCoordinator.searchSession.collectAsStateWithLifecycle()

    var primaryTab by rememberSaveable {
        mutableIntStateOf(MangaSourceCoordinator.savedPrimaryTab ?: if (bookshelf.isEmpty()) 1 else 0)
    }
    LaunchedEffect(primaryTab) {
        MangaSourceCoordinator.savedPrimaryTab = primaryTab
    }

    val searchQuery = searchSession.query
    val searching = searchSession.searching
    val searchResults = searchSession.books
    val searchCompletedSources = searchSession.completedSources
    val searchTotalSources = searchSession.totalSources
    val searchErrorText = searchSession.errorText

    val searchListState = rememberLazyListState(
        initialFirstVisibleItemIndex = searchSession.scrollIndex,
        initialFirstVisibleItemScrollOffset = searchSession.scrollOffset,
    )
    DisposableEffect(searchListState) {
        onDispose {
            MangaSourceCoordinator.saveSearchScroll(
                index = searchListState.firstVisibleItemIndex,
                offset = searchListState.firstVisibleItemScrollOffset,
            )
        }
    }

    // Discover & Infinite Scroll States (Cached across navigation; pure shell-source separation when exploreSources is empty)
    val exploreSources = remember(userSources) { MangaSourceCoordinator.exploreSources() }
    var selectedSourceId by rememberSaveable { mutableStateOf(MangaSourceCoordinator.savedSelectedSourceId) }
    val activeSource = exploreSources.firstOrNull { it.id == selectedSourceId }
        ?: exploreSources.firstOrNull()
    val activeSourceKey = activeSource?.id.orEmpty()

    LaunchedEffect(activeSourceKey) {
        if (activeSourceKey.isNotEmpty()) {
            MangaSourceCoordinator.savedSelectedSourceId = activeSourceKey
        }
    }

    var dynamicCategories by remember(activeSourceKey) { mutableStateOf(activeSource?.exploreCategories ?: emptyList()) }
    var selectedCategoryIdx by rememberSaveable(activeSourceKey) {
        mutableIntStateOf(MangaSourceCoordinator.savedCategoryIdxBySource[activeSourceKey] ?: 0)
    }
    LaunchedEffect(activeSourceKey, selectedCategoryIdx) {
        if (activeSourceKey.isNotEmpty()) {
            MangaSourceCoordinator.savedCategoryIdxBySource[activeSourceKey] = selectedCategoryIdx
        }
    }

    var discoverSubFilter by remember { mutableStateOf(MangaSourceCoordinator.savedDiscoverSubFilter) }
    var discoverInlineQuery by remember { mutableStateOf(MangaSourceCoordinator.savedDiscoverKeyword) }
    var showDiscoverInlineFilter by remember { mutableStateOf(MangaSourceCoordinator.savedDiscoverKeyword.isNotEmpty()) }

    val currentCategories = dynamicCategories.ifEmpty { activeSource?.exploreCategories ?: emptyList() }
    val safeCatIndex = selectedCategoryIdx.coerceIn(0, (currentCategories.size - 1).coerceAtLeast(0))
    val currentCategory: MangaExploreCategory? = currentCategories.getOrNull(safeCatIndex)
    val currentCatUrl = currentCategory?.url.orEmpty()
    val initialCachedDiscover = remember(activeSourceKey, currentCatUrl) {
        if (activeSourceKey.isEmpty()) null else MangaSourceCoordinator.getDiscoverCache(activeSourceKey, currentCatUrl)
    }

    var discoverBooks by remember(activeSourceKey, currentCatUrl) {
        mutableStateOf(initialCachedDiscover?.books ?: emptyList())
    }
    var discoverPage by remember(activeSourceKey, currentCatUrl) {
        mutableIntStateOf(initialCachedDiscover?.page ?: 1)
    }
    var discoverHasMore by remember(activeSourceKey, currentCatUrl) {
        mutableStateOf(initialCachedDiscover?.hasMore ?: true)
    }
    var discoverLoading by remember { mutableStateOf(false) }
    var discoverLoadingMore by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf("") }

    val discoverGridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = initialCachedDiscover?.scrollIndex ?: 0,
        initialFirstVisibleItemScrollOffset = initialCachedDiscover?.scrollOffset ?: 0,
    )
    DisposableEffect(activeSourceKey, currentCatUrl, discoverGridState) {
        onDispose {
            if (activeSourceKey.isNotEmpty()) {
                MangaSourceCoordinator.updateDiscoverScroll(
                    sourceId = activeSourceKey,
                    categoryUrl = currentCatUrl,
                    index = discoverGridState.firstVisibleItemIndex,
                    offset = discoverGridState.firstVisibleItemScrollOffset,
                )
            }
        }
    }

    var sidebarMode by rememberSaveable { mutableStateOf(false) }
    var categoryDropdownOpen by remember { mutableStateOf(false) }
    var checkingShelfUpdates by remember { mutableStateOf(false) }
    var detailSheetBook by remember { mutableStateOf<MangaBook?>(null) }

    val bottomClearance = bottomNavClearance(portrait = bottomPadding + 24.dp)

    val localArchivePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { LocalMangaParser.importFromUri(context, uri) }
                }.onSuccess { imported ->
                    MangaStore.upsertBookshelf(imported)
                    primaryTab = 0
                    Toast.makeText(context, "已导入《${imported.title}》（共 ${imported.totalChapters} 话）", Toast.LENGTH_SHORT).show()
                    MangaStore.openReader(imported)
                }.onFailure { err ->
                    Toast.makeText(context, "导入漫画失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    BackHandler(enabled = searchQuery.isNotEmpty()) {
        MangaSourceCoordinator.updateSearchInput(context, "")
    }

    fun loadDiscoverFirstPage(forceNetwork: Boolean = false) {
        val src = activeSource ?: run {
            discoverBooks = emptyList()
            discoverLoading = false
            discoverError = ""
            return
        }
        val catUrl = currentCategory?.url.orEmpty()
        if (!forceNetwork) {
            val cached = MangaSourceCoordinator.getDiscoverCache(src.id, catUrl)
            if (cached != null && cached.books.isNotEmpty()) {
                if (cached.categories.isNotEmpty() && dynamicCategories.isEmpty()) {
                    dynamicCategories = cached.categories
                }
                discoverBooks = cached.books
                discoverPage = cached.page
                discoverHasMore = cached.hasMore
                discoverLoading = false
                discoverError = ""
                return
            }
        }
        discoverLoading = true
        discoverLoadingMore = false
        discoverError = ""
        discoverPage = 1
        discoverHasMore = true
        scope.launch {
            try {
                val res = MangaSourceCoordinator.explore(context, src, catUrl, page = 1)
                if (res.categories.isNotEmpty() && dynamicCategories.isEmpty()) {
                    dynamicCategories = res.categories
                }
                val deduped = res.books.distinctBy { it.mangaKey }
                discoverBooks = deduped
                discoverHasMore = res.hasMore
                MangaSourceCoordinator.putDiscoverCache(
                    sourceId = src.id,
                    categoryUrl = catUrl,
                    entry = MangaDiscoverCacheEntry(
                        categories = if (res.categories.isNotEmpty()) res.categories else dynamicCategories,
                        books = deduped,
                        page = 1,
                        hasMore = res.hasMore,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                discoverError = t.message ?: "加载发现漫库失败"
            } finally {
                discoverLoading = false
            }
        }
    }

    fun loadDiscoverNextPage() {
        val src = activeSource ?: return
        if (discoverLoading || discoverLoadingMore || !discoverHasMore) return
        val catUrl = currentCategory?.url.orEmpty()
        val nextPage = discoverPage + 1
        discoverLoadingMore = true
        scope.launch {
            try {
                val res = MangaSourceCoordinator.explore(context, src, catUrl, page = nextPage)
                val merged = (discoverBooks + res.books).distinctBy { it.mangaKey }
                val grew = merged.size > discoverBooks.size
                discoverBooks = merged
                discoverPage = nextPage
                discoverHasMore = res.hasMore && grew
                MangaSourceCoordinator.putDiscoverCache(
                    sourceId = src.id,
                    categoryUrl = catUrl,
                    entry = MangaDiscoverCacheEntry(
                        categories = dynamicCategories,
                        books = merged,
                        page = nextPage,
                        hasMore = discoverHasMore,
                        scrollIndex = discoverGridState.firstVisibleItemIndex,
                        scrollOffset = discoverGridState.firstVisibleItemScrollOffset,
                    ),
                )
            } catch (_: Throwable) {
                discoverHasMore = false
            } finally {
                discoverLoadingMore = false
            }
        }
    }

    LaunchedEffect(primaryTab, activeSourceKey, currentCatUrl) {
        if (primaryTab == 1 && searchQuery.isBlank() && activeSource != null) {
            loadDiscoverFirstPage(forceNetwork = false)
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val info = discoverGridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total >= 10 && lastVisible >= total - 6
        }
    }
    LaunchedEffect(shouldLoadMore, discoverHasMore, discoverLoading, discoverLoadingMore, primaryTab, searchQuery) {
        if (primaryTab == 1 && searchQuery.isBlank() && shouldLoadMore && discoverHasMore && !discoverLoading && !discoverLoadingMore) {
            loadDiscoverNextPage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .tabContentPadding(),
    ) {
        // ─────────────────────── Top Header Bar ───────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Segmented Tabs: 漫架 / 发现 / 历史
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.onSurface.copy(alpha = 0.06f))
                    .padding(2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf("漫架", "发现", "历史").forEachIndexed { idx, label ->
                    val selected = searchQuery.isEmpty() && primaryTab == idx
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) scheme.primary else Color.Transparent)
                            .clickable {
                                if (searchQuery.isNotEmpty()) {
                                    MangaSourceCoordinator.updateSearchInput(context, "")
                                }
                                primaryTab = idx
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }

            CompactMangaSearchBar(
                query = searchQuery,
                onQueryChange = { MangaSourceCoordinator.updateSearchInput(context, it) },
                onSearch = {
                    focusManager.clearFocus()
                    MangaSourceCoordinator.triggerPersistentSearchNow(context, searchQuery, force = true)
                },
                placeholder = "搜漫画",
                modifier = Modifier.weight(1f),
            )

            IconButton(
                onClick = {
                    localArchivePicker.launch(
                        arrayOf("application/vnd.comicbook+zip", "application/zip", "application/epub+zip", "*/*"),
                    )
                },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.UploadFile,
                    contentDescription = "导入本地 CBZ/ZIP/EPUB 漫画",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            IconButton(
                onClick = onOpenSources,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "漫画与图源管理",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Active offline download banner
        if (downloadProgress.active) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.primary.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "正在缓存《${downloadProgress.mangaTitle}》 ${downloadProgress.completedChapters}/${downloadProgress.totalChapters} 话 (${downloadProgress.completedImages}P)",
                        fontSize = 11.5.sp,
                        color = scheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "停止",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.error,
                        modifier = Modifier
                            .clickable { MangaSourceCoordinator.stopBatchDownload() }
                            .padding(start = 8.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                val frac = if (downloadProgress.totalChapters > 0) {
                    downloadProgress.completedChapters.toFloat() / downloadProgress.totalChapters.toFloat()
                } else 0f
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape),
                )
            }
        }

        // ─────────────────────── Body Area ───────────────────────
        if (searchQuery.isNotBlank()) {
            // ═════════ 1. Streaming Multi-Source Search View ═════════
            val kw = searchSession.executedQuery.ifBlank { searchQuery.trim() }
            val sourceHitCounts = remember(searchResults) {
                searchResults.groupingBy { it.sourceId to it.sourceName }.eachCount()
                    .entries.sortedByDescending { it.value }
            }
            val genreTags = remember(searchResults) {
                searchResults.flatMap { it.category.split("·", ",", " ", "/").map { s -> s.trim() } }
                    .filter { it.length in 2..6 }
                    .groupingBy { it }.eachCount()
                    .entries.sortedByDescending { it.value }
                    .take(10)
                    .map { it.key }
            }

            val filteredSearch = remember(
                searchResults,
                searchSession.matchFilter,
                searchSession.sourceFilterId,
                searchSession.categoryFilter,
                kw,
            ) {
                searchResults.filter { b ->
                    val matchOk = when (searchSession.matchFilter) {
                        MangaSearchMatchFilter.ALL -> true
                        MangaSearchMatchFilter.PRECISE ->
                            b.title.contains(kw, ignoreCase = true) || b.author.contains(kw, ignoreCase = true)
                        MangaSearchMatchFilter.EXACT_TITLE ->
                            b.title.equals(kw, ignoreCase = true)
                        MangaSearchMatchFilter.HAS_LATEST ->
                            b.latestChapterTitle.isNotBlank()
                    }
                    val srcOk = searchSession.sourceFilterId.isEmpty() || b.sourceId == searchSession.sourceFilterId
                    val catOk = searchSession.categoryFilter.isEmpty() || b.category.contains(searchSession.categoryFilter, ignoreCase = true)
                    matchOk && srcOk && catOk
                }
            }

            Column(Modifier.fillMaxSize()) {
                // Search status bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (searching) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = if (searching) {
                                "流式检索 ${searchCompletedSources}/${searchTotalSources} 源 · 已出 ${filteredSearch.size} 部"
                            } else {
                                "共检索 ${searchTotalSources} 个图源 · 展示 ${filteredSearch.size}/${searchResults.size} 部"
                            },
                            fontSize = 11.5.sp,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (searching) {
                            Text(
                                text = "停止",
                                fontSize = 12.sp,
                                color = scheme.error,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { MangaSourceCoordinator.stopPersistentSearch() },
                            )
                        } else {
                            Text(
                                text = "重搜",
                                fontSize = 12.sp,
                                color = scheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable {
                                    MangaSourceCoordinator.triggerPersistentSearchNow(context, searchQuery, force = true)
                                },
                            )
                        }
                    }
                }

                // Multi-dimensional Filter Capsules
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MangaSearchMatchFilter.entries.forEach { mf ->
                        val active = searchSession.matchFilter == mf
                        FilterPillChip(
                            label = mf.label,
                            selected = active,
                            onClick = { MangaSourceCoordinator.updateSearchFilters(matchFilter = mf) },
                        )
                    }
                    if (genreTags.isNotEmpty()) {
                        Spacer(Modifier.width(4.dp))
                        genreTags.forEach { tag ->
                            val active = searchSession.categoryFilter == tag
                            FilterPillChip(
                                label = tag,
                                selected = active,
                                onClick = {
                                    MangaSourceCoordinator.updateSearchFilters(
                                        categoryFilter = if (active) "" else tag,
                                    )
                                },
                            )
                        }
                    }
                }

                // Per-source hit-count filter row
                if (sourceHitCounts.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilterPillChip(
                            label = "全部图源 (${searchResults.size})",
                            selected = searchSession.sourceFilterId.isEmpty(),
                            onClick = { MangaSourceCoordinator.updateSearchFilters(sourceFilterId = "") },
                        )
                        sourceHitCounts.forEach { (pair, cnt) ->
                            val (sid, sname) = pair
                            FilterPillChip(
                                label = "$sname ($cnt)",
                                selected = searchSession.sourceFilterId == sid,
                                onClick = {
                                    MangaSourceCoordinator.updateSearchFilters(
                                        sourceFilterId = if (searchSession.sourceFilterId == sid) "" else sid,
                                    )
                                },
                            )
                        }
                    }
                }

                if (searchErrorText.isNotEmpty() && filteredSearch.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(searchErrorText, color = scheme.error, fontSize = 13.sp)
                    }
                } else if (!searching && filteredSearch.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未找到匹配的漫画，可切换筛选条件或导入更多图源", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        state = searchListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = 6.dp,
                            bottom = bottomClearance,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(filteredSearch, key = { _, b -> "sr_${b.mangaKey}" }) { _, book ->
                            MangaListRow(
                                book = book,
                                showMoreButton = true,
                                onClick = { MangaStore.openReader(book) },
                                onMoreClick = { detailSheetBook = book },
                            )
                        }
                    }
                }
            }
        } else {
            when (primaryTab) {
                // ═════════ 2. Bookshelf Tab ═════════
                0 -> {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "收藏漫架 (${bookshelf.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    enabled = !checkingShelfUpdates && bookshelf.isNotEmpty(),
                                    onClick = {
                                        checkingShelfUpdates = true
                                        scope.launch {
                                            val updated = runCatching {
                                                MangaSourceCoordinator.checkBookshelfUpdates(context)
                                            }.getOrDefault(0)
                                            checkingShelfUpdates = false
                                            val msg = if (updated > 0) "发现 $updated 部漫画有新话更新" else "漫架均已是最新话"
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    if (checkingShelfUpdates) {
                                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                                    } else {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text("追更", fontSize = 12.sp)
                                }

                                IconButton(
                                    onClick = { MangaStore.setShelfGridMode(!gridMode) },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = if (gridMode) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                        contentDescription = "切换视图",
                                        tint = scheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        if (bookshelf.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = bottomClearance),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text("漫架还是空的", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                                    Text(
                                        "去「发现」浏览热门国漫/日漫/韩漫，或导入本地 CBZ/ZIP 漫画",
                                        fontSize = 12.5.sp,
                                        color = scheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = { primaryTab = 1 }) {
                                            Icon(Icons.Rounded.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("逛逛漫库")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                localArchivePicker.launch(
                                                    arrayOf("application/vnd.comicbook+zip", "application/zip", "application/epub+zip", "*/*"),
                                                )
                                            },
                                        ) {
                                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(5.dp))
                                            Text("导入 CBZ/ZIP")
                                        }
                                    }
                                }
                            }
                        } else if (gridMode) {
                            val cols = posterColumns(layout.widthDp.dp)
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(cols),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = 4.dp,
                                    bottom = bottomClearance,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                itemsIndexed(bookshelf, key = { _, b -> "shelf_g_${b.mangaKey}" }) { _, book ->
                                    MangaPosterGridCard(
                                        book = book,
                                        isShelfMode = true,
                                        onClick = { MangaStore.openReader(book) },
                                        onLongClick = { detailSheetBook = book },
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 14.dp,
                                    end = 14.dp,
                                    top = 4.dp,
                                    bottom = bottomClearance,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(bookshelf, key = { _, b -> "shelf_l_${b.mangaKey}" }) { _, book ->
                                    MangaListRow(
                                        book = book,
                                        showMoreButton = true,
                                        onClick = { MangaStore.openReader(book) },
                                        onMoreClick = { detailSheetBook = book },
                                    )
                                }
                            }
                        }
                    }
                }

                // ═════════ 3. Discover Poster Wall Tab ═════════
                1 -> {
                    if (activeSource == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp)
                                .padding(bottom = bottomClearance),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("尚未加载漫画图源", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                                Text(
                                    "本模块采用壳源分离设计，不内置任何在线站点；请先导入外部阅读 3.0 / JS 漫画图源、连接 Komga/OPDS，或直接导入本地 CBZ/ZIP 漫画",
                                    fontSize = 12.5.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = onOpenSources) {
                                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("导入外部图源")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            localArchivePicker.launch(
                                                arrayOf("application/vnd.comicbook+zip", "application/zip", "application/epub+zip", "*/*"),
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("导入 CBZ/ZIP")
                                    }
                                }
                            }
                        }
                    } else {
                    val filteredDiscoverBooks = remember(discoverBooks, discoverSubFilter, discoverInlineQuery) {
                        discoverBooks.filter { b ->
                            val statusOk = when (discoverSubFilter) {
                                MangaDiscoverSubFilter.ALL -> true
                                MangaDiscoverSubFilter.FINISHED -> b.status.contains("完")
                                MangaDiscoverSubFilter.SERIAL -> !b.status.contains("完")
                            }
                            val kwOk = discoverInlineQuery.isBlank() ||
                                b.title.contains(discoverInlineQuery.trim(), true) ||
                                b.category.contains(discoverInlineQuery.trim(), true) ||
                                b.author.contains(discoverInlineQuery.trim(), true)
                            statusOk && kwOk
                        }
                    }

                    Column(Modifier.fillMaxSize()) {
                        // Source Switcher Bar + Actions
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                exploreSources.forEach { src ->
                                    val selected = src.id == activeSource.id
                                    FilterPillChip(
                                        label = src.name,
                                        selected = selected,
                                        onClick = { selectedSourceId = src.id },
                                    )
                                }
                            }

                            IconButton(
                                onClick = { showDiscoverInlineFilter = !showDiscoverInlineFilter },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FilterList,
                                    contentDescription = "页内筛选",
                                    tint = if (showDiscoverInlineFilter) scheme.primary else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            IconButton(
                                onClick = { sidebarMode = !sidebarMode },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ViewSidebar,
                                    contentDescription = "侧栏分类",
                                    tint = if (sidebarMode) scheme.primary else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            IconButton(
                                onClick = { loadDiscoverFirstPage(forceNetwork = true) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新",
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }

                        // Horizontal Category Chips (when not in sidebar mode)
                        if (!sidebarMode && currentCategories.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    currentCategories.forEachIndexed { idx, cat ->
                                        FilterPillChip(
                                            label = cat.title,
                                            selected = idx == safeCatIndex,
                                            onClick = { selectedCategoryIdx = idx },
                                        )
                                    }
                                }
                                if (currentCategories.size > 6) {
                                    Box {
                                        IconButton(
                                            onClick = { categoryDropdownOpen = true },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                Icons.Rounded.KeyboardArrowDown,
                                                contentDescription = "全部分类",
                                                tint = scheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = categoryDropdownOpen,
                                            onDismissRequest = { categoryDropdownOpen = false },
                                        ) {
                                            currentCategories.forEachIndexed { idx, cat ->
                                                DropdownMenuItem(
                                                    text = { Text(cat.title) },
                                                    onClick = {
                                                        selectedCategoryIdx = idx
                                                        categoryDropdownOpen = false
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Optional Inline Filter Bar
                        if (showDiscoverInlineFilter) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MangaDiscoverSubFilter.entries.forEach { sf ->
                                    FilterPillChip(
                                        label = sf.label,
                                        selected = discoverSubFilter == sf,
                                        onClick = {
                                            discoverSubFilter = sf
                                            MangaSourceCoordinator.savedDiscoverSubFilter = sf
                                        },
                                    )
                                }
                                CompactMangaSearchBar(
                                    query = discoverInlineQuery,
                                    onQueryChange = {
                                        discoverInlineQuery = it
                                        MangaSourceCoordinator.savedDiscoverKeyword = it
                                    },
                                    onSearch = {},
                                    placeholder = "筛当前分类题材/标题",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Row(Modifier.fillMaxSize()) {
                            if (sidebarMode && currentCategories.isNotEmpty()) {
                                LazyColumn(
                                    modifier = Modifier
                                        .width(86.dp)
                                        .fillMaxHeight(),
                                    contentPadding = PaddingValues(top = 6.dp, bottom = bottomClearance),
                                ) {
                                    itemsIndexed(currentCategories) { idx, cat ->
                                        val sel = idx == safeCatIndex
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { selectedCategoryIdx = idx }
                                                .background(if (sel) scheme.primary.copy(alpha = 0.14f) else Color.Transparent)
                                                .padding(horizontal = 8.dp, vertical = 10.dp),
                                        ) {
                                            Text(
                                                text = cat.title,
                                                fontSize = 12.sp,
                                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                color = if (sel) scheme.primary else scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                VerticalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                            }

                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                when {
                                    discoverLoading && discoverBooks.isEmpty() -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.4.dp)
                                                Spacer(Modifier.width(10.dp))
                                                Text("正在加载漫库...", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                    discoverError.isNotEmpty() && discoverBooks.isEmpty() -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(discoverError, color = scheme.error, fontSize = 13.sp)
                                                Spacer(Modifier.height(8.dp))
                                                OutlinedButton(onClick = { loadDiscoverFirstPage(forceNetwork = true) }) {
                                                    Text("重试")
                                                }
                                            }
                                        }
                                    }
                                    else -> {
                                        val baseCols = posterColumns((if (sidebarMode) layout.widthDp - 86 else layout.widthDp).dp)
                                        val cols = baseCols.coerceAtLeast(2)
                                        LazyVerticalGrid(
                                            state = discoverGridState,
                                            columns = GridCells.Fixed(cols),
                                            modifier = Modifier.fillMaxSize(),
                                            contentPadding = PaddingValues(
                                                start = 12.dp,
                                                end = 12.dp,
                                                top = 6.dp,
                                                bottom = bottomClearance,
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            itemsIndexed(
                                                filteredDiscoverBooks,
                                                key = { _, b -> "disc_${b.mangaKey}" },
                                            ) { _, book ->
                                                MangaPosterGridCard(
                                                    book = book,
                                                    isShelfMode = false,
                                                    onClick = { detailSheetBook = book },
                                                    onLongClick = { MangaStore.openReader(book) },
                                                )
                                            }
                                            if (discoverLoadingMore) {
                                                item(span = { GridItemSpan(maxLineSpan) }) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 12.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                                            Spacer(Modifier.width(8.dp))
                                                            Text("正在加载下一页漫画...", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }
                }

                // ═════════ 4. Reading History Tab ═════════
                else -> {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "最近阅读 (${history.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurfaceVariant,
                            )
                            if (history.isNotEmpty()) {
                                TextButton(onClick = { MangaStore.clearHistory() }) {
                                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("清空历史", fontSize = 12.sp)
                                }
                            }
                        }

                        if (history.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("暂无阅读历史", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 14.dp,
                                    end = 14.dp,
                                    top = 4.dp,
                                    bottom = bottomClearance,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(history, key = { _, b -> "hist_${b.mangaKey}" }) { _, book ->
                                    MangaListRow(
                                        book = book,
                                        showMoreButton = true,
                                        onClick = { MangaStore.openReader(book) },
                                        onMoreClick = { detailSheetBook = book },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    detailSheetBook?.let { target ->
        MangaDetailSheet(
            initialBook = target,
            onDismiss = { detailSheetBook = null },
            onStartReading = { toRead ->
                detailSheetBook = null
                MangaStore.openReader(toRead)
            },
        )
    }
}

@Composable
private fun FilterPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (selected) scheme.primary.copy(alpha = 0.16f)
                else scheme.onSurface.copy(alpha = 0.055f),
            )
            .border(
                width = 0.7.dp,
                color = if (selected) scheme.primary else Color.Transparent,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
