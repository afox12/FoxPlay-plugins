package com.github.tvbox.osc.mobile.ext.novel.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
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
import com.github.tvbox.osc.mobile.ext.novel.engine.LocalBookParser
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.provider.BuiltinNovelProviders
import com.github.tvbox.osc.mobile.ext.novel.provider.DiscoverCacheEntry
import com.github.tvbox.osc.mobile.ext.novel.provider.DiscoverSubFilter
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.provider.SearchMatchFilter
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ext.novel.tts.NovelTtsController
import com.github.tvbox.osc.mobile.ui.adaptive.bottomNavClearance
import com.github.tvbox.osc.mobile.ui.adaptive.posterColumns
import com.github.tvbox.osc.mobile.ui.adaptive.tabContentPadding
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 轻量自适应小说主页：
 * - 流式增量聚合搜索（8路并发，出来几个立刻放几个，唯一键严格去重防闪退，支持随时停止）
 * - 发现榜单与全分类书库无限滚动分页（滑到底部前 5 条自动加载下一页）
 * - 书架网格/列表双视图与一键追更
 */
@Composable
fun NovelHomeScreen(
    bottomPadding: Dp,
    onOpenSources: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()

    LaunchedEffect(Unit) { NovelStore.init(context) }

    val bookshelf by NovelStore.bookshelf.collectAsStateWithLifecycle()
    val history by NovelStore.history.collectAsStateWithLifecycle()
    val userSources by NovelStore.sources.collectAsStateWithLifecycle()
    val gridMode by NovelStore.shelfGridMode.collectAsStateWithLifecycle()
    val cacheProgress by NovelSourceCoordinator.cacheProgress.collectAsStateWithLifecycle()
    val searchSession by NovelSourceCoordinator.searchSession.collectAsStateWithLifecycle()

    var primaryTab by rememberSaveable {
        mutableIntStateOf(NovelSourceCoordinator.savedPrimaryTab ?: if (bookshelf.isEmpty()) 1 else 0)
    }
    LaunchedEffect(primaryTab) {
        NovelSourceCoordinator.savedPrimaryTab = primaryTab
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
            NovelSourceCoordinator.saveSearchScroll(
                index = searchListState.firstVisibleItemIndex,
                offset = searchListState.firstVisibleItemScrollOffset,
            )
        }
    }

    var sourceFilterMenuOpen by remember { mutableStateOf(false) }
    var categoryFilterMenuOpen by remember { mutableStateOf(false) }

    // Discover & Infinite Scroll States (Cached across tab/screen navigation!)
    val exploreSources = remember(userSources) { NovelSourceCoordinator.exploreSources() }
    var selectedSourceId by rememberSaveable { mutableStateOf(NovelSourceCoordinator.savedSelectedSourceId) }
    val activeSource = exploreSources.firstOrNull { it.id == selectedSourceId }
        ?: exploreSources.firstOrNull()
        ?: BuiltinNovelProviders.fanqieRecord

    LaunchedEffect(activeSource.id) {
        NovelSourceCoordinator.savedSelectedSourceId = activeSource.id
    }

    var dynamicCategories by remember(activeSource.id) { mutableStateOf(activeSource.exploreCategories) }
    var selectedCategoryIdx by rememberSaveable(activeSource.id) {
        mutableIntStateOf(NovelSourceCoordinator.savedCategoryIdxBySource[activeSource.id] ?: 0)
    }
    LaunchedEffect(activeSource.id, selectedCategoryIdx) {
        NovelSourceCoordinator.savedCategoryIdxBySource[activeSource.id] = selectedCategoryIdx
    }

    var discoverSubFilter by remember { mutableStateOf(NovelSourceCoordinator.savedDiscoverSubFilter) }
    var discoverInlineQuery by remember { mutableStateOf(NovelSourceCoordinator.savedDiscoverKeyword) }
    var showDiscoverInlineFilterBox by remember { mutableStateOf(NovelSourceCoordinator.savedDiscoverKeyword.isNotEmpty()) }

    val currentCategories = dynamicCategories.ifEmpty { activeSource.exploreCategories }
    val safeCatIndex = selectedCategoryIdx.coerceIn(0, (currentCategories.size - 1).coerceAtLeast(0))
    val currentCategory: ExploreCategory? = currentCategories.getOrNull(safeCatIndex)
    val currentCatUrl = currentCategory?.url.orEmpty()
    val initialCachedDiscover = remember(activeSource.id, currentCatUrl) {
        NovelSourceCoordinator.getDiscoverCache(activeSource.id, currentCatUrl)
    }

    var discoverBooks by remember(activeSource.id, currentCatUrl) {
        mutableStateOf(initialCachedDiscover?.books ?: emptyList())
    }
    var discoverPage by remember(activeSource.id, currentCatUrl) {
        mutableIntStateOf(initialCachedDiscover?.page ?: 1)
    }
    var discoverHasMore by remember(activeSource.id, currentCatUrl) {
        mutableStateOf(initialCachedDiscover?.hasMore ?: true)
    }
    var discoverLoading by remember { mutableStateOf(false) }
    var discoverLoadingMore by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf("") }
    var discoverLoadMoreError by remember { mutableStateOf("") }
    val discoverListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialCachedDiscover?.scrollIndex ?: 0,
        initialFirstVisibleItemScrollOffset = initialCachedDiscover?.scrollOffset ?: 0,
    )

    DisposableEffect(activeSource.id, currentCatUrl, discoverListState) {
        onDispose {
            NovelSourceCoordinator.updateDiscoverScroll(
                sourceId = activeSource.id,
                categoryUrl = currentCatUrl,
                index = discoverListState.firstVisibleItemIndex,
                offset = discoverListState.firstVisibleItemScrollOffset,
            )
        }
    }

    var sidebarMode by rememberSaveable { mutableStateOf(false) }
    var categoryDropdownOpen by remember { mutableStateOf(false) }

    var checkingShelfUpdates by remember { mutableStateOf(false) }
    var detailSheetBook by remember { mutableStateOf<NovelBook?>(null) }

    val bottomClearance = bottomNavClearance(portrait = bottomPadding + 24.dp)

    val localBookPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { LocalBookParser.importFromUri(context, uri) }
                }.onSuccess { imported ->
                    NovelStore.upsertBookshelf(imported)
                    primaryTab = 0
                    Toast.makeText(context, "已导入《${imported.title}》（共 ${imported.totalChapters} 章）", Toast.LENGTH_SHORT).show()
                    NovelTtsController.openReader(imported)
                }.onFailure { err ->
                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    BackHandler(enabled = searchQuery.isNotEmpty()) {
        NovelSourceCoordinator.updateSearchInput(context, "")
    }

    fun loadDiscoverFirstPage(forceNetwork: Boolean = false) {
        val catUrl = currentCategory?.url.orEmpty()
        if (!forceNetwork) {
            val cached = NovelSourceCoordinator.getDiscoverCache(activeSource.id, catUrl)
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
        discoverLoadMoreError = ""
        discoverPage = 1
        discoverHasMore = true
        scope.launch {
            try {
                val res = NovelSourceCoordinator.explore(context, activeSource, catUrl, page = 1)
                if (res.categories.isNotEmpty() && dynamicCategories.isEmpty()) {
                    dynamicCategories = res.categories
                }
                val deduped = res.books.distinctBy { it.bookKey }
                discoverBooks = deduped
                discoverHasMore = res.hasMore
                discoverLoading = false
                NovelSourceCoordinator.putDiscoverCache(
                    sourceId = activeSource.id,
                    categoryUrl = catUrl,
                    entry = DiscoverCacheEntry(
                        categories = dynamicCategories.ifEmpty { activeSource.exploreCategories },
                        books = deduped,
                        page = 1,
                        hasMore = res.hasMore,
                    ),
                )
                if (forceNetwork) {
                    discoverListState.scrollToItem(0)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                discoverError = t.message ?: "加载书单失败"
                discoverLoading = false
            }
        }
    }

    fun loadDiscoverNextPage() {
        if (discoverLoading || discoverLoadingMore || !discoverHasMore) return
        val nextPage = discoverPage + 1
        val catUrl = currentCategory?.url.orEmpty()
        discoverLoadingMore = true
        discoverLoadMoreError = ""
        scope.launch {
            try {
                val res = NovelSourceCoordinator.explore(context, activeSource, catUrl, page = nextPage)
                val existingKeys = discoverBooks.asSequence().map { it.bookKey }.toHashSet()
                val fresh = res.books.filter { existingKeys.add(it.bookKey) }
                val newHasMore: Boolean
                if (fresh.isEmpty()) {
                    newHasMore = false
                    discoverHasMore = false
                } else {
                    val combined = discoverBooks + fresh
                    discoverBooks = combined
                    discoverPage = nextPage
                    newHasMore = res.hasMore
                    discoverHasMore = newHasMore
                    NovelSourceCoordinator.putDiscoverCache(
                        sourceId = activeSource.id,
                        categoryUrl = catUrl,
                        entry = DiscoverCacheEntry(
                            categories = dynamicCategories.ifEmpty { activeSource.exploreCategories },
                            books = combined,
                            page = nextPage,
                            hasMore = newHasMore,
                            scrollIndex = discoverListState.firstVisibleItemIndex,
                            scrollOffset = discoverListState.firstVisibleItemScrollOffset,
                        ),
                    )
                }
                discoverLoadingMore = false
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                discoverLoadMoreError = t.message ?: "加载下一页失败"
                discoverLoadingMore = false
            }
        }
    }

    LaunchedEffect(activeSource.id, currentCategory?.url, primaryTab) {
        if (primaryTab == 1 && searchQuery.isBlank()) {
            loadDiscoverFirstPage(forceNetwork = false)
        }
    }

    // Automatic infinite scroll trigger when user scrolls within 5 items of the bottom
    val shouldLoadMoreDiscover by remember {
        derivedStateOf {
            val layoutInfo = discoverListState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisible >= totalItems - 5
        }
    }
    LaunchedEffect(shouldLoadMoreDiscover, discoverHasMore, discoverLoading, discoverLoadingMore) {
        if (primaryTab == 1 && searchQuery.isBlank() && shouldLoadMoreDiscover &&
            discoverHasMore && !discoverLoading && !discoverLoadingMore && discoverLoadMoreError.isEmpty()
        ) {
            loadDiscoverNextPage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .tabContentPadding(),
    ) {
        // ──────────────────── Compact Top Bar ────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(scheme.onSurface.copy(alpha = 0.07f))
                    .padding(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(0 to "书架", 1 to "发现").forEach { (idx, label) ->
                    val selected = primaryTab == idx && searchQuery.isBlank()
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(CircleShape)
                            .background(if (selected) scheme.primary else Color.Transparent)
                            .clickable {
                                NovelSourceCoordinator.updateSearchInput(context, "")
                                primaryTab = idx
                            }
                            .padding(horizontal = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) scheme.onPrimary else scheme.onSurface,
                        )
                    }
                }
            }

            CompactNovelSearchBar(
                query = searchQuery,
                onQueryChange = { NovelSourceCoordinator.updateSearchInput(context, it) },
                onSearch = {
                    focusManager.clearFocus()
                    NovelSourceCoordinator.triggerPersistentSearchNow(context, searchQuery, force = false)
                },
                placeholder = "搜书/作者",
                modifier = Modifier.weight(1f),
            )

            IconButton(
                onClick = { localBookPicker.launch(arrayOf("text/plain", "application/epub+zip", "*/*")) },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.UploadFile,
                    contentDescription = "导入本地 TXT/EPUB",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }

            if (primaryTab == 1 && searchQuery.isBlank() && !layout.split) {
                IconButton(
                    onClick = { sidebarMode = !sidebarMode },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ViewSidebar,
                        contentDescription = "切换侧边栏模式",
                        tint = if (sidebarMode) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            IconButton(
                onClick = onOpenSources,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "书源与小说设置",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (cacheProgress.active) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(scheme.primary.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "正在缓存《${cacheProgress.bookTitle}》 ${cacheProgress.completed}/${cacheProgress.total} 章",
                    fontSize = 12.sp,
                    color = scheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "取消",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.error,
                    modifier = Modifier.clickable { NovelSourceCoordinator.cancelBatchCache() },
                )
            }
        }

        // ──────────────────── Body Content ────────────────────
        when {
            // 1. Streaming Multi-Source Search Mode (出来几个放几个 + 跨页面持久保留 + 多维即时筛选!)
            searchQuery.isNotBlank() -> {
                val kwTrimmed = searchQuery.trim()
                val sourceFacetCounts = remember(searchResults) {
                    searchResults.groupingBy { it.sourceId to it.sourceName }
                        .eachCount()
                        .entries
                        .sortedByDescending { it.value }
                }
                val categoryFacetCounts = remember(searchResults) {
                    val counts = LinkedHashMap<String, Int>()
                    for (b in searchResults) {
                        extractCleanGenreTokens(b.category).forEach { tag ->
                            counts[tag] = (counts[tag] ?: 0) + 1
                        }
                    }
                    counts.entries.sortedByDescending { it.value }.take(16)
                }

                val filteredSearchResults = remember(
                    searchResults,
                    kwTrimmed,
                    searchSession.matchFilter,
                    searchSession.sourceFilterId,
                    searchSession.categoryFilter,
                ) {
                    searchResults.filter { b ->
                        val passMatch = when (searchSession.matchFilter) {
                            SearchMatchFilter.ALL -> true
                            SearchMatchFilter.PRECISE -> {
                                b.title.contains(kwTrimmed, ignoreCase = true) ||
                                    b.author.contains(kwTrimmed, ignoreCase = true)
                            }
                            SearchMatchFilter.EXACT_TITLE -> b.title.trim().equals(kwTrimmed, ignoreCase = true)
                            SearchMatchFilter.HAS_CHAPTER -> b.latestChapterTitle.isNotBlank() || b.totalChapters > 0
                        }
                        val passSource = searchSession.sourceFilterId.isEmpty() || b.sourceId == searchSession.sourceFilterId
                        val passCat = searchSession.categoryFilter.isEmpty() ||
                            b.category.contains(searchSession.categoryFilter, ignoreCase = true) ||
                            b.status.contains(searchSession.categoryFilter, ignoreCase = true)
                        passMatch && passSource && passCat
                    }
                }

                val hasActiveSearchFilter = searchSession.matchFilter != SearchMatchFilter.ALL ||
                    searchSession.sourceFilterId.isNotEmpty() ||
                    searchSession.categoryFilter.isNotEmpty()

                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (searching) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = when {
                                searching -> "正在检索 $searchCompletedSources/$searchTotalSources 源 · 显示 ${filteredSearchResults.size}/${searchResults.size} 条"
                                searchErrorText.isNotEmpty() -> searchErrorText
                                hasActiveSearchFilter -> "已筛选 ${filteredSearchResults.size} / 共 ${searchResults.size} 条 ($searchTotalSources 源)"
                                else -> "检索完毕 ($searchTotalSources 源) · 共 ${searchResults.size} 条结果"
                            },
                            fontSize = 12.sp,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (searching) {
                            Text(
                                text = "停止",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.error,
                                modifier = Modifier
                                    .clickable { NovelSourceCoordinator.stopPersistentSearch() }
                                    .padding(horizontal = 6.dp),
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        NovelSourceCoordinator.triggerPersistentSearchNow(
                                            context = context,
                                            rawQuery = searchQuery,
                                            force = true,
                                        )
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "重新搜索", tint = scheme.primary, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("重搜", fontSize = 12.sp, color = scheme.primary)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "书源检测",
                            fontSize = 12.sp,
                            color = scheme.primary,
                            modifier = Modifier.clickable(onClick = onOpenSources),
                        )
                    }

                    // Multi-Dimensional Filter Bar (匹配模式 + 书源下拉/快捷胶囊 + 分类筛选)
                    if (searchResults.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SearchMatchFilter.entries.forEach { mf ->
                                val selected = searchSession.matchFilter == mf
                                MiniFilterPill(
                                    label = mf.label,
                                    selected = selected,
                                    onClick = { NovelSourceCoordinator.updateSearchFilters(matchFilter = mf) },
                                )
                            }

                            // Source Dropdown Filter
                            Box {
                                val activeSrcName = sourceFacetCounts
                                    .firstOrNull { it.key.first == searchSession.sourceFilterId }
                                    ?.let { "${it.key.second} (${it.value})" }
                                    ?: "来源 (${sourceFacetCounts.size})"
                                MiniFilterPill(
                                    label = "$activeSrcName ▾",
                                    selected = searchSession.sourceFilterId.isNotEmpty(),
                                    onClick = { sourceFilterMenuOpen = true },
                                )
                                DropdownMenu(
                                    expanded = sourceFilterMenuOpen,
                                    onDismissRequest = { sourceFilterMenuOpen = false },
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "全部书源 (${searchResults.size})",
                                                fontWeight = if (searchSession.sourceFilterId.isEmpty()) FontWeight.Bold else FontWeight.Normal,
                                                color = if (searchSession.sourceFilterId.isEmpty()) scheme.primary else scheme.onSurface,
                                            )
                                        },
                                        onClick = {
                                            NovelSourceCoordinator.updateSearchFilters(sourceFilterId = "")
                                            sourceFilterMenuOpen = false
                                        },
                                    )
                                    sourceFacetCounts.forEach { entry ->
                                        val (sid, sname) = entry.key
                                        val sel = searchSession.sourceFilterId == sid
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "$sname (${entry.value})",
                                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (sel) scheme.primary else scheme.onSurface,
                                                )
                                            },
                                            onClick = {
                                                NovelSourceCoordinator.updateSearchFilters(sourceFilterId = sid)
                                                sourceFilterMenuOpen = false
                                            },
                                        )
                                    }
                                }
                            }

                            // Genre/Category Dropdown Filter
                            if (categoryFacetCounts.isNotEmpty()) {
                                Box {
                                    val catLabel = if (searchSession.categoryFilter.isEmpty()) "题材分类 ▾"
                                    else "${searchSession.categoryFilter} ▾"
                                    MiniFilterPill(
                                        label = catLabel,
                                        selected = searchSession.categoryFilter.isNotEmpty(),
                                        onClick = { categoryFilterMenuOpen = true },
                                    )
                                    DropdownMenu(
                                        expanded = categoryFilterMenuOpen,
                                        onDismissRequest = { categoryFilterMenuOpen = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "全部题材",
                                                    fontWeight = if (searchSession.categoryFilter.isEmpty()) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (searchSession.categoryFilter.isEmpty()) scheme.primary else scheme.onSurface,
                                                )
                                            },
                                            onClick = {
                                                NovelSourceCoordinator.updateSearchFilters(categoryFilter = "")
                                                categoryFilterMenuOpen = false
                                            },
                                        )
                                        categoryFacetCounts.forEach { entry ->
                                            val sel = searchSession.categoryFilter == entry.key
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = "${entry.key} (${entry.value})",
                                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (sel) scheme.primary else scheme.onSurface,
                                                    )
                                                },
                                                onClick = {
                                                    NovelSourceCoordinator.updateSearchFilters(categoryFilter = entry.key)
                                                    categoryFilterMenuOpen = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            if (hasActiveSearchFilter) {
                                Text(
                                    text = "重置筛选",
                                    fontSize = 11.5.sp,
                                    color = scheme.primary,
                                    modifier = Modifier
                                        .clickable {
                                            NovelSourceCoordinator.updateSearchFilters(
                                                matchFilter = SearchMatchFilter.ALL,
                                                sourceFilterId = "",
                                                categoryFilter = "",
                                            )
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }

                        // Quick One-Tap Source Chips Row when >= 2 sources hit
                        if (sourceFacetCounts.size >= 2) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MiniFilterPill(
                                    label = "全部源 ${searchResults.size}",
                                    selected = searchSession.sourceFilterId.isEmpty(),
                                    onClick = { NovelSourceCoordinator.updateSearchFilters(sourceFilterId = "") },
                                )
                                sourceFacetCounts.take(18).forEach { entry ->
                                    val (sid, sname) = entry.key
                                    MiniFilterPill(
                                        label = "$sname ${entry.value}",
                                        selected = searchSession.sourceFilterId == sid,
                                        onClick = {
                                            val next = if (searchSession.sourceFilterId == sid) "" else sid
                                            NovelSourceCoordinator.updateSearchFilters(sourceFilterId = next)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (searching && searchResults.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(strokeWidth = 2.4.dp)
                                Text("多书源并发搜索中，出结果即刻展示…", fontSize = 12.5.sp, color = scheme.onSurfaceVariant)
                            }
                        }
                    } else if (searchResults.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("未搜索到《$kwTrimmed》相关小说", fontSize = 14.sp, color = scheme.onSurfaceVariant)
                                OutlinedButton(onClick = onOpenSources) {
                                    Text("书源管理 / 并发健康检测")
                                }
                            }
                        }
                    } else if (filteredSearchResults.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("当前筛选条件下暂无匹配结果（共搜到 ${searchResults.size} 条）", fontSize = 13.5.sp, color = scheme.onSurfaceVariant)
                                OutlinedButton(
                                    onClick = {
                                        NovelSourceCoordinator.updateSearchFilters(
                                            matchFilter = SearchMatchFilter.ALL,
                                            sourceFilterId = "",
                                            categoryFilter = "",
                                        )
                                    },
                                ) {
                                    Text("清除筛选查看全部 ${searchResults.size} 条")
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = searchListState,
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 4.dp,
                                bottom = bottomClearance,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = filteredSearchResults,
                                key = { idx, book -> "${book.bookKey}#$idx" },
                            ) { _, book ->
                                val withShelfState = book.copy(
                                    inBookshelf = bookshelf.any {
                                        it.bookKey == book.bookKey ||
                                            (it.title.equals(book.title, true) && it.author.equals(book.author, true))
                                    },
                                )
                                NovelListBookRow(
                                    book = withShelfState,
                                    onClick = { detailSheetBook = withShelfState },
                                )
                            }
                        }
                    }
                }
            }

            // 2. Bookshelf View (`书架`)
            primaryTab == 0 -> {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (bookshelf.isEmpty()) "我的书架" else "共 ${bookshelf.size} 本藏书（长按管理，点击即读）",
                            fontSize = 12.sp,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (bookshelf.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(enabled = !checkingShelfUpdates) {
                                        checkingShelfUpdates = true
                                        scope.launch {
                                            val updated = runCatching { NovelSourceCoordinator.refreshBookshelfUpdates(context) }.getOrDefault(0)
                                            checkingShelfUpdates = false
                                            val msg = if (updated > 0) "检测到 $updated 本书有新章节" else "书架已是最新章节"
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (checkingShelfUpdates) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "追更刷新",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text("追更", fontSize = 12.sp, color = scheme.primary)
                            }
                        }
                        IconButton(
                            onClick = { NovelStore.setShelfGridMode(!gridMode) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = if (gridMode) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                contentDescription = "切换网格/列表",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    if (bookshelf.isEmpty()) {
                        EmptyBookshelfGuide(
                            recentHistory = history.take(3),
                            onBrowseDiscover = { primaryTab = 1 },
                            onBrowseClassics = {
                                selectedSourceId = BuiltinNovelProviders.SOURCE_CLASSICS_ID
                                selectedCategoryIdx = 0
                                primaryTab = 1
                            },
                            onImportLocal = { localBookPicker.launch(arrayOf("text/plain", "application/epub+zip", "*/*")) },
                            onOpenSources = onOpenSources,
                            onResumeHistory = { NovelTtsController.openReader(it) },
                        )
                    } else if (gridMode) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val cols = when {
                                maxWidth < 300.dp -> 2
                                else -> posterColumns(maxWidth, portrait = 3, cell = 110.dp)
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(cols),
                                contentPadding = PaddingValues(
                                    start = 10.dp,
                                    end = 10.dp,
                                    top = 4.dp,
                                    bottom = bottomClearance,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                itemsIndexed(
                                    items = bookshelf,
                                    key = { idx, b -> "${b.bookKey}#$idx" },
                                ) { _, book ->
                                    ShelfGridBookCard(
                                        book = book,
                                        onClick = { NovelTtsController.openReader(book) },
                                        onLongClick = { detailSheetBook = book },
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 4.dp,
                                bottom = bottomClearance,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = bookshelf,
                                key = { idx, b -> "${b.bookKey}#$idx" },
                            ) { _, book ->
                                NovelListBookRow(
                                    book = book,
                                    showMoreButton = true,
                                    onClick = { NovelTtsController.openReader(book) },
                                    onMoreClick = { detailSheetBook = book },
                                )
                            }
                        }
                    }
                }
            }

            // 3. Discover & Infinite-Scroll Categories View (`发现`)
            else -> {
                val useSplitSidebar = layout.split || sidebarMode

                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        exploreSources.forEach { src ->
                            val selected = src.id == activeSource.id
                            Box(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) scheme.primary.copy(alpha = 0.14f)
                                        else scheme.onSurface.copy(alpha = 0.05f),
                                    )
                                    .border(
                                        width = 0.8.dp,
                                        color = if (selected) scheme.primary else Color.Transparent,
                                        shape = CircleShape,
                                    )
                                    .clickable {
                                        selectedSourceId = src.id
                                        selectedCategoryIdx = 0
                                    }
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = src.name,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(CircleShape)
                                .border(0.8.dp, scheme.onSurface.copy(alpha = 0.14f), CircleShape)
                                .clickable(onClick = onOpenSources)
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("书源管理", fontSize = 12.sp, color = scheme.primary)
                            }
                        }
                    }

                    if (!useSplitSidebar && currentCategories.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box {
                                Row(
                                    modifier = Modifier
                                        .height(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(scheme.primary.copy(alpha = 0.11f))
                                        .clickable { categoryDropdownOpen = true }
                                        .padding(horizontal = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = currentCategory?.title ?: "分类",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.primary,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = categoryDropdownOpen,
                                    onDismissRequest = { categoryDropdownOpen = false },
                                ) {
                                    currentCategories.forEachIndexed { idx, cat ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = cat.title,
                                                    fontWeight = if (idx == safeCatIndex) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (idx == safeCatIndex) scheme.primary else scheme.onSurface,
                                                )
                                            },
                                            onClick = {
                                                selectedCategoryIdx = idx
                                                categoryDropdownOpen = false
                                            },
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                currentCategories.forEachIndexed { idx, cat ->
                                    if (idx == safeCatIndex) return@forEachIndexed
                                    Box(
                                        modifier = Modifier
                                            .height(26.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(scheme.onSurface.copy(alpha = 0.045f))
                                            .clickable { selectedCategoryIdx = idx }
                                            .padding(horizontal = 9.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(cat.title, fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    // Discover Secondary Filter Bar (状态/高分筛选 + 页内关键词筛选 + 手动刷新)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DiscoverSubFilter.entries.forEach { sf ->
                            MiniFilterPill(
                                label = sf.label,
                                selected = discoverSubFilter == sf,
                                onClick = {
                                    discoverSubFilter = sf
                                    NovelSourceCoordinator.savedDiscoverSubFilter = sf
                                },
                            )
                        }
                        MiniFilterPill(
                            label = if (discoverInlineQuery.isBlank()) "页内筛选" else "筛选: $discoverInlineQuery",
                            selected = showDiscoverInlineFilterBox || discoverInlineQuery.isNotBlank(),
                            onClick = { showDiscoverInlineFilterBox = !showDiscoverInlineFilterBox },
                        )
                        Row(
                            modifier = Modifier
                                .height(25.dp)
                                .clip(CircleShape)
                                .background(scheme.onSurface.copy(alpha = 0.05f))
                                .clickable { loadDiscoverFirstPage(forceNetwork = true) }
                                .padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新当前分类", tint = scheme.primary, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("刷新", fontSize = 11.5.sp, color = scheme.primary)
                        }
                    }

                    if (showDiscoverInlineFilterBox) {
                        CompactNovelSearchBar(
                            query = discoverInlineQuery,
                            onQueryChange = {
                                discoverInlineQuery = it
                                NovelSourceCoordinator.savedDiscoverKeyword = it
                            },
                            onSearch = { focusManager.clearFocus() },
                            placeholder = "在当前分类书单内筛选书名 / 作者 / 题材标签…",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 3.dp),
                        )
                    }

                    val filteredDiscoverBooks = remember(discoverBooks, discoverSubFilter, discoverInlineQuery) {
                        discoverBooks.filter { b ->
                            val passSub = when (discoverSubFilter) {
                                DiscoverSubFilter.ALL -> true
                                DiscoverSubFilter.FINISHED -> b.status.contains("完结") || b.status.contains("完本") || b.category.contains("完结")
                                DiscoverSubFilter.SERIAL -> b.status.contains("连载") || (!b.status.contains("完结") && b.status.isNotBlank())
                                DiscoverSubFilter.HIGH_SCORE -> (b.score.toFloatOrNull() ?: 0f) >= 8.5f
                            }
                            val kw = discoverInlineQuery.trim()
                            val passKw = kw.isEmpty() ||
                                b.title.contains(kw, ignoreCase = true) ||
                                b.author.contains(kw, ignoreCase = true) ||
                                b.category.contains(kw, ignoreCase = true) ||
                                b.intro.contains(kw, ignoreCase = true)
                            passSub && passKw
                        }
                    }

                    // If sub-filter narrowed current items below 8 and more pages exist, automatically fetch next page!
                    LaunchedEffect(filteredDiscoverBooks.size, discoverBooks.size, discoverSubFilter, discoverHasMore, discoverLoading, discoverLoadingMore) {
                        if (discoverSubFilter != DiscoverSubFilter.ALL &&
                            filteredDiscoverBooks.size < 8 &&
                            discoverBooks.isNotEmpty() &&
                            discoverBooks.size < 150 &&
                            discoverHasMore &&
                            !discoverLoading &&
                            !discoverLoadingMore &&
                            discoverLoadMoreError.isEmpty()
                        ) {
                            loadDiscoverNextPage()
                        }
                    }

                    Row(Modifier.fillMaxSize()) {
                        AnimatedVisibility(
                            visible = useSplitSidebar && currentCategories.isNotEmpty(),
                            enter = expandHorizontally() + fadeIn(),
                            exit = shrinkHorizontally() + fadeOut(),
                        ) {
                            Row(Modifier.fillMaxHeight()) {
                                LazyColumn(
                                    modifier = Modifier
                                        .width(if (layout.wide) 144.dp else 112.dp)
                                        .fillMaxHeight(),
                                    contentPadding = PaddingValues(
                                        start = 10.dp,
                                        end = 6.dp,
                                        top = 6.dp,
                                        bottom = bottomClearance,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    itemsIndexed(currentCategories) { idx, cat ->
                                        val selected = idx == safeCatIndex
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(
                                                    if (selected) scheme.primary.copy(alpha = 0.14f)
                                                    else Color.Transparent,
                                                )
                                                .clickable { selectedCategoryIdx = idx }
                                                .padding(horizontal = 10.dp, vertical = 9.dp),
                                        ) {
                                            Text(
                                                text = cat.title,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                VerticalDivider(color = scheme.onSurface.copy(alpha = 0.06f))
                            }
                        }

                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            when {
                                discoverLoading -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(strokeWidth = 2.4.dp)
                                    }
                                }
                                discoverError.isNotEmpty() -> {
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(discoverError, fontSize = 13.5.sp, color = scheme.error)
                                            Button(onClick = { loadDiscoverFirstPage(forceNetwork = true) }) {
                                                Text("点击重新加载")
                                            }
                                        }
                                    }
                                }
                                discoverBooks.isEmpty() -> {
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text("当前分类暂无书目", fontSize = 13.5.sp, color = scheme.onSurfaceVariant)
                                    }
                                }
                                filteredDiscoverBooks.isEmpty() -> {
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = if (discoverLoadingMore) "正在继续加载更多页面以匹配筛选条件…" else "当前筛选条件下暂无书目（已加载 ${discoverBooks.size} 本）",
                                                fontSize = 13.sp,
                                                color = scheme.onSurfaceVariant,
                                            )
                                            OutlinedButton(
                                                onClick = {
                                                    discoverSubFilter = DiscoverSubFilter.ALL
                                                    discoverInlineQuery = ""
                                                    NovelSourceCoordinator.savedDiscoverSubFilter = DiscoverSubFilter.ALL
                                                    NovelSourceCoordinator.savedDiscoverKeyword = ""
                                                },
                                            ) {
                                                Text("重置筛选")
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    LazyColumn(
                                        state = discoverListState,
                                        contentPadding = PaddingValues(
                                            start = 12.dp,
                                            end = 12.dp,
                                            top = 4.dp,
                                            bottom = bottomClearance,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        itemsIndexed(
                                            items = filteredDiscoverBooks,
                                            key = { idx, b -> "${b.bookKey}#$idx" },
                                        ) { idx, book ->
                                            val merged = book.copy(
                                                inBookshelf = bookshelf.any {
                                                    it.bookKey == book.bookKey ||
                                                        (it.title.equals(book.title, true) && it.author.equals(book.author, true))
                                                },
                                            )
                                            NovelListBookRow(
                                                book = merged,
                                                rankNumber = idx + 1,
                                                onClick = {
                                                    if (merged.sourceId == BuiltinNovelProviders.SOURCE_CLASSICS_ID) {
                                                        NovelTtsController.openReader(merged)
                                                    } else {
                                                        detailSheetBook = merged
                                                    }
                                                },
                                                onMoreClick = { detailSheetBook = merged },
                                            )
                                        }

                                        // Infinite-scroll Pagination Footer
                                        item(key = "__discover_footer__") {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 12.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                when {
                                                    discoverLoadingMore -> {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                                            Spacer(Modifier.width(8.dp))
                                                            Text("正在加载更多书目…", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                                                        }
                                                    }
                                                    discoverLoadMoreError.isNotEmpty() -> {
                                                        TextButton(onClick = { loadDiscoverNextPage() }) {
                                                            Text("加载失败，点击继续加载更多", fontSize = 12.5.sp)
                                                        }
                                                    }
                                                    discoverHasMore -> {
                                                        TextButton(onClick = { loadDiscoverNextPage() }) {
                                                            Text("继续下滑加载更多", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                                                        }
                                                    }
                                                    else -> {
                                                        Text(
                                                            text = "— 已展示该分类全部 ${discoverBooks.size} 本书目 —",
                                                            fontSize = 11.5.sp,
                                                            color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                                                        )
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
    }

    detailSheetBook?.let { sheetBook ->
        NovelDetailSheet(
            initialBook = sheetBook,
            onDismiss = { detailSheetBook = null },
            onStartReading = { targetBook, chIdx ->
                detailSheetBook = null
                val withChapter = targetBook.copy(lastReadChapterIndex = chIdx)
                NovelStore.recordReadingProgress(withChapter)
                NovelTtsController.openReader(withChapter)
            },
        )
    }
}

@Composable
private fun EmptyBookshelfGuide(
    recentHistory: List<NovelBook>,
    onBrowseDiscover: () -> Unit,
    onBrowseClassics: () -> Unit,
    onImportLocal: () -> Unit,
    onOpenSources: () -> Unit,
    onResumeHistory: (NovelBook) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoStories,
            contentDescription = null,
            tint = scheme.primary.copy(alpha = 0.78f),
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = "书架还没有藏书",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
        )
        Text(
            text = "支持阅读3.0 (Legado) JSON 书源、JS 书源、OPDS 私有书库及本地 TXT / EPUB",
            fontSize = 12.5.sp,
            color = scheme.onSurfaceVariant,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onBrowseDiscover, shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Rounded.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("浏览热门书城")
            }
            OutlinedButton(onClick = onImportLocal, shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("导入 TXT / EPUB")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onBrowseClassics) {
                Text("试读传世经典")
            }
            TextButton(onClick = onOpenSources) {
                Text("导入阅读3.0书源")
            }
        }

        if (recentHistory.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("最近阅读记录", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
            recentHistory.forEach { h ->
                NovelListBookRow(
                    book = h,
                    onClick = { onResumeHistory(h) },
                )
            }
        }
    }
}

@Composable
private fun MiniFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .height(25.dp)
            .clip(CircleShape)
            .background(
                if (selected) scheme.primary.copy(alpha = 0.15f)
                else scheme.onSurface.copy(alpha = 0.055f),
            )
            .border(
                width = 0.7.dp,
                color = if (selected) scheme.primary else Color.Transparent,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

private fun extractCleanGenreTokens(rawCategory: String): List<String> {
    if (rawCategory.isBlank()) return emptyList()
    return rawCategory
        .split(Regex("""[\s,，·/|、;；\[\]【】()（）]+"""))
        .map { it.trim() }
        .filter { tok ->
            tok.length in 2..6 &&
                !tok.any { it.isDigit() } &&
                tok !in setOf("小说", "其他", "其它", "未知", "默认")
        }
        .distinct()
}
