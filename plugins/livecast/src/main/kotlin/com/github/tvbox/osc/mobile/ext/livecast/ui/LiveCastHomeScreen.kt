package com.github.tvbox.osc.mobile.ext.livecast.ui

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.livecast.engine.JsLivePlatformSandbox
import com.github.tvbox.osc.mobile.ext.livecast.engine.LiveSourceImporter
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveCategoryGroup
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSourceKind
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSubCategory
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveDiscoverCacheEntry
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSearchStatusFilter
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSourceCoordinator
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveColumns
import com.github.tvbox.osc.mobile.ui.adaptive.bottomNavClearance
import com.github.tvbox.osc.mobile.ui.adaptive.tabContentPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 极简自适应聚合直播主页：
 * - 顶栏仅保留「发现 / 关注 / 历史」分段滑块 + 胶囊搜索框 + 源管理按钮（未启用的平台绝不在顶栏占位）
 * - 全局会话保持：切换导航或从直播间返回时 0ms 原位恢复搜索/分区列表与滚动位置，不重复检索
 * - 8 路并发流式搜索（「出来几个放几个」）+ 状态/平台单击胶囊即时筛选
 * - 16:9 直播卡片墙支持无限滚动自动翻页、关注主播一键并发刷新开播状态、输入房间号直达
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveCastHomeScreen(
    bottomPadding: Dp,
    onOpenSources: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) { LiveCastStore.init(context) }

    val allSources by LiveCastStore.sources.collectAsStateWithLifecycle()
    val enabledSources = remember(allSources) { allSources.filter { it.enabled } }
    val follows by LiveCastStore.follows.collectAsStateWithLifecycle()
    val history by LiveCastStore.history.collectAsStateWithLifecycle()
    val searchSession by LiveSourceCoordinator.searchSession.collectAsStateWithLifecycle()
    val refreshingFollows by LiveSourceCoordinator.refreshingFollows.collectAsStateWithLifecycle()

    var primaryMode by rememberSaveable { mutableIntStateOf(LiveSourceCoordinator.savedPrimaryMode) }
    LaunchedEffect(primaryMode) { LiveSourceCoordinator.savedPrimaryMode = primaryMode }

    var activePlatformId by rememberSaveable { mutableStateOf(LiveSourceCoordinator.savedPlatformId) }
    var activeGroupId by rememberSaveable { mutableStateOf(LiveSourceCoordinator.savedGroupId) }
    var activeSubCatId by rememberSaveable { mutableStateOf(LiveSourceCoordinator.savedSubCategoryId) }

    // Keep activePlatformId synced with enabled sources
    val activePlatform: LivePlatformSource? = remember(enabledSources, activePlatformId) {
        enabledSources.firstOrNull { it.id == activePlatformId } ?: enabledSources.firstOrNull()
    }
    LaunchedEffect(activePlatform?.id) {
        val pid = activePlatform?.id.orEmpty()
        if (pid.isNotEmpty() && pid != activePlatformId) {
            activePlatformId = pid
            LiveSourceCoordinator.savedPlatformId = pid
            activeGroupId = ""
            activeSubCatId = ""
        }
    }

    var categories by remember(activePlatform?.id) {
        mutableStateOf(activePlatform?.let { LiveSourceCoordinator.getCachedCategories(it.id) }.orEmpty())
    }
    var discoverRooms by remember { mutableStateOf<List<LiveRoomItem>>(emptyList()) }
    var discoverPage by remember { mutableIntStateOf(1) }
    var discoverHasMore by remember { mutableStateOf(false) }
    var discoverLoading by remember { mutableStateOf(false) }
    var discoverLoadingMore by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf("") }

    var showCategorySheet by remember { mutableStateOf(false) }
    var showJumpRoomDialog by remember { mutableStateOf(false) }
    var contextMenuRoom by remember { mutableStateOf<LiveRoomItem?>(null) }

    val effectiveCatKey = remember(activeGroupId, activeSubCatId) {
        if (activeSubCatId.isNotBlank()) "$activeGroupId/$activeSubCatId" else "__recommend__"
    }

    val discoverGridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = searchSession.scrollIndex,
        initialFirstVisibleItemScrollOffset = searchSession.scrollOffset,
    )

    DisposableEffect(searchGridState) {
        onDispose {
            LiveSourceCoordinator.updateSearchScroll(
                searchGridState.firstVisibleItemIndex,
                searchGridState.firstVisibleItemScrollOffset,
            )
        }
    }

    DisposableEffect(activePlatform?.id, effectiveCatKey) {
        val pid = activePlatform?.id.orEmpty()
        val ck = effectiveCatKey
        onDispose {
            if (pid.isNotEmpty()) {
                LiveSourceCoordinator.updateDiscoverScroll(
                    pid,
                    ck,
                    discoverGridState.firstVisibleItemIndex,
                    discoverGridState.firstVisibleItemScrollOffset,
                )
            }
        }
    }

    fun loadDiscoverPage(page: Int, forceRefresh: Boolean = false) {
        val src = activePlatform ?: return
        if (!forceRefresh && page == 1) {
            val cached = LiveSourceCoordinator.getDiscoverCache(src.id, effectiveCatKey)
            if (cached != null && cached.rooms.isNotEmpty()) {
                discoverRooms = cached.rooms
                discoverPage = cached.page
                discoverHasMore = cached.hasMore
                discoverError = ""
                scope.launch {
                    runCatching { discoverGridState.scrollToItem(cached.scrollIndex, cached.scrollOffset) }
                }
                return
            }
        }

        if (page == 1) {
            discoverLoading = true
            discoverError = ""
        } else {
            if (discoverLoadingMore || !discoverHasMore) return
            discoverLoadingMore = true
        }

        scope.launch {
            try {
                val res = if (activeSubCatId.isBlank()) {
                    LiveSourceCoordinator.fetchRecommendRooms(context, src, page)
                } else {
                    LiveSourceCoordinator.fetchCategoryRooms(context, src, activeSubCatId, activeGroupId, page)
                }
                val merged = if (page == 1) {
                    res.rooms.distinctBy { it.roomKey }
                } else {
                    (discoverRooms + res.rooms).distinctBy { it.roomKey }
                }
                discoverRooms = merged
                discoverPage = page
                discoverHasMore = res.hasMore
                LiveSourceCoordinator.putDiscoverCache(
                    sourceId = src.id,
                    categoryId = effectiveCatKey,
                    entry = LiveDiscoverCacheEntry(
                        rooms = merged,
                        page = page,
                        hasMore = res.hasMore,
                    ),
                )
                if (page == 1) {
                    discoverGridState.scrollToItem(0)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (page == 1) {
                    discoverError = e.message ?: "加载失败"
                }
            } finally {
                discoverLoading = false
                discoverLoadingMore = false
            }
        }
    }

    // Load categories + initial rooms whenever platform or category changes
    LaunchedEffect(activePlatform?.id) {
        val src = activePlatform ?: return@LaunchedEffect
        val cachedCats = LiveSourceCoordinator.getCachedCategories(src.id)
        if (cachedCats != null) {
            categories = cachedCats
        } else {
            categories = emptyList()
            runCatching { LiveSourceCoordinator.fetchCategories(context, src) }
                .getOrNull()?.let { categories = it }
        }
    }

    LaunchedEffect(activePlatform?.id, effectiveCatKey) {
        if (activePlatform != null) {
            loadDiscoverPage(page = 1, forceRefresh = false)
        }
    }

    // Infinite scroll trigger for Discover grid
    val shouldLoadNextPage by remember {
        derivedStateOf {
            val info = discoverGridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total >= 8 && lastVisible >= total - 6
        }
    }
    LaunchedEffect(shouldLoadNextPage, discoverHasMore, discoverLoading, discoverLoadingMore) {
        if (shouldLoadNextPage && discoverHasMore && !discoverLoading && !discoverLoadingMore && primaryMode == 0 && searchSession.executedQuery.isBlank()) {
            loadDiscoverPage(page = discoverPage + 1)
        }
    }

    // Quick file picker for empty-state onboarding
    val quickFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val count = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("无法读取所选文件")
                        val parsed = LiveSourceImporter.parseImportedSources(LiveCastHttp.decodeBytes(bytes))
                        if (parsed.isEmpty()) error("未识别出有效的直播平台源（支持 JSON / JS / M3U）")
                        val c = LiveCastStore.upsertSources(parsed)
                        parsed.filter { it.kind == LiveSourceKind.JS }.forEach { JsLivePlatformSandbox.invalidateSource(it.id) }
                        c
                    }
                    Toast.makeText(context, "已导入 $count 个直播平台源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val searchActive = searchSession.executedQuery.isNotBlank()
    if (searchActive) {
        BackHandler {
            LiveSourceCoordinator.clearSearchSession()
            focusManager.clearFocus()
        }
    }

    val followedKeySet = remember(follows) { follows.map { it.roomKey }.toHashSet() }
    val sourceColorById = remember(allSources) { allSources.associate { it.id to it.badgeColorHex } }
    val bottomClearance = bottomNavClearance(bottomPadding + 16.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .tabContentPadding(),
    ) {
        // 1. Minimalist Single-Row Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Segmented Mode Slider (发现 / 关注 / 历史)
            val liveFollowCount = remember(follows) { follows.count { it.isLive } }
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.onSurface.copy(alpha = 0.06f))
                    .padding(2.dp),
            ) {
                val tabs = listOf(
                    "发现",
                    if (liveFollowCount > 0) "关注 $liveFollowCount" else "关注",
                    "历史",
                )
                tabs.forEachIndexed { idx, label ->
                    val selected = !searchActive && primaryMode == idx
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) scheme.primary else Color.Transparent)
                            .clickable {
                                if (searchActive) LiveSourceCoordinator.clearSearchSession()
                                primaryMode = idx
                                if (idx == 1 && follows.isNotEmpty()) {
                                    LiveSourceCoordinator.refreshFollowsStatus(context)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }

            CompactLiveSearchBar(
                value = searchSession.query,
                onValueChange = { LiveSourceCoordinator.updateSearchQueryText(it) },
                onSearch = {
                    focusManager.clearFocus()
                    LiveSourceCoordinator.startStreamingSearch(context, searchSession.query)
                },
                onClear = {
                    LiveSourceCoordinator.clearSearchSession()
                    focusManager.clearFocus()
                },
                modifier = Modifier.weight(1f),
            )

            IconButton(
                onClick = onOpenSources,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "直播源管理",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // 2. Main Body
        if (searchActive) {
            LiveStreamingSearchSection(
                session = searchSession,
                gridState = searchGridState,
                followedKeySet = followedKeySet,
                sourceColorById = sourceColorById,
                bottomClearance = bottomClearance,
                onOpenRoom = { LiveCastStore.openRoom(it) },
                onLongClickRoom = { contextMenuRoom = it },
            )
        } else {
            when (primaryMode) {
                0 -> {
                    if (enabledSources.isEmpty()) {
                        EmptyShellOnboardingView(
                            hasDisabledSources = allSources.isNotEmpty(),
                            onImportClipboard = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (clip.isEmpty()) {
                                    Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                                    return@EmptyShellOnboardingView
                                }
                                scope.launch {
                                    runCatching {
                                        val count = withContext(Dispatchers.IO) {
                                            val raw = if (clip.startsWith("http://") || clip.startsWith("https://")) {
                                                LiveCastHttp.get(clip)
                                            } else {
                                                clip
                                            }
                                            val parsed = LiveSourceImporter.parseImportedSources(
                                                raw,
                                                importUrl = if (clip.startsWith("http")) clip else "",
                                            )
                                            if (parsed.isEmpty()) error("剪贴板内容未识别出有效直播平台源")
                                            LiveCastStore.upsertSources(parsed)
                                        }
                                        Toast.makeText(context, "已导入 $count 个直播平台源", Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onPickFile = { quickFilePicker.launch(arrayOf("*/*")) },
                            onOpenSources = onOpenSources,
                        )
                    } else {
                        // Row 1: Enabled Platform Slider Pills (hidden if unconfigured!)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            enabledSources.forEach { src ->
                                val selected = src.id == activePlatform?.id
                                val accent = parsePlatformAccentColor(src.badgeColorHex, src.id)
                                LiveFilterPill(
                                    label = src.name,
                                    selected = selected,
                                    accentColor = accent,
                                    onClick = {
                                        if (!selected) {
                                            activePlatformId = src.id
                                            LiveSourceCoordinator.savedPlatformId = src.id
                                            activeGroupId = ""
                                            activeSubCatId = ""
                                            LiveSourceCoordinator.savedGroupId = ""
                                            LiveSourceCoordinator.savedSubCategoryId = ""
                                        }
                                    },
                                )
                            }
                        }

                        // Row 2: Category Slider + All Categories Sheet button + Quick Room Jump
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LiveFilterPill(
                                    label = "热门",
                                    selected = activeSubCatId.isBlank(),
                                    onClick = {
                                        activeGroupId = ""
                                        activeSubCatId = ""
                                        LiveSourceCoordinator.savedGroupId = ""
                                        LiveSourceCoordinator.savedSubCategoryId = ""
                                    },
                                )
                                val quickSubs = remember(categories) {
                                    categories.flatMap { g ->
                                        g.children.take(4).map { sub -> g.id to sub }
                                    }.take(14)
                                }
                                quickSubs.forEach { (gid, sub) ->
                                    LiveFilterPill(
                                        label = sub.title,
                                        selected = activeSubCatId == sub.id,
                                        onClick = {
                                            activeGroupId = gid
                                            activeSubCatId = sub.id
                                            LiveSourceCoordinator.savedGroupId = gid
                                            LiveSourceCoordinator.savedSubCategoryId = sub.id
                                        },
                                    )
                                }
                            }

                            if (categories.isNotEmpty()) {
                                IconButton(
                                    onClick = { showCategorySheet = true },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GridView,
                                        contentDescription = "全部分区",
                                        tint = scheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { loadDiscoverPage(page = 1, forceRefresh = true) },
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

                        // Room Grid
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val cols = adaptiveColumns(maxWidth, minCell = 168.dp, spacing = 10.dp, min = 2, max = 6)
                            when {
                                discoverLoading && discoverRooms.isEmpty() -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                                    }
                                }
                                discoverError.isNotEmpty() && discoverRooms.isEmpty() -> {
                                    Column(
                                        modifier = Modifier.fillMaxSize().padding(24.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(discoverError, fontSize = 13.sp, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                                        Spacer(Modifier.height(10.dp))
                                        OutlinedButton(onClick = { loadDiscoverPage(1, forceRefresh = true) }) {
                                            Text("重试", fontSize = 12.5.sp)
                                        }
                                    }
                                }
                                discoverRooms.isEmpty() -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("当前分区暂无开播房间", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                                    }
                                }
                                else -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(cols),
                                        state = discoverGridState,
                                        contentPadding = PaddingValues(
                                            start = 12.dp,
                                            end = 12.dp,
                                            top = 4.dp,
                                            bottom = bottomClearance,
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        items(discoverRooms, key = { it.roomKey }) { room ->
                                            LiveRoomCard(
                                                room = room,
                                                badgeColorHex = sourceColorById[room.sourceId].orEmpty(),
                                                isFollowed = followedKeySet.contains(room.roomKey),
                                                showPlatformBadge = false,
                                                onClick = { LiveCastStore.openRoom(room) },
                                                onLongClick = { contextMenuRoom = room },
                                            )
                                        }
                                        if (discoverLoadingMore) {
                                            item(span = { GridItemSpan(maxLineSpan) }) {
                                                Box(
                                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    FollowsSection(
                        follows = follows,
                        refreshing = refreshingFollows,
                        sourceColorById = sourceColorById,
                        bottomClearance = bottomClearance,
                        onRefreshStatus = { LiveSourceCoordinator.refreshFollowsStatus(context) },
                        onOpenJumpDialog = { showJumpRoomDialog = true },
                        onOpenRoom = { LiveCastStore.openRoom(it) },
                        onLongClickRoom = { contextMenuRoom = it },
                    )
                }

                2 -> {
                    HistorySection(
                        history = history,
                        followedKeySet = followedKeySet,
                        sourceColorById = sourceColorById,
                        bottomClearance = bottomClearance,
                        onClearHistory = {
                            LiveCastStore.clearHistory()
                            Toast.makeText(context, "已清空直播观看记录", Toast.LENGTH_SHORT).show()
                        },
                        onOpenRoom = { LiveCastStore.openRoom(it) },
                        onLongClickRoom = { contextMenuRoom = it },
                    )
                }
            }
        }
    }

    // All Categories Picker Bottom Sheet
    if (showCategorySheet && categories.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { showCategorySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            CategoryPickerSheetContent(
                platformName = activePlatform?.name.orEmpty(),
                categories = categories,
                activeSubCatId = activeSubCatId,
                onSelect = { gid, sub ->
                    activeGroupId = gid
                    activeSubCatId = sub?.id.orEmpty()
                    LiveSourceCoordinator.savedGroupId = gid
                    LiveSourceCoordinator.savedSubCategoryId = sub?.id.orEmpty()
                    showCategorySheet = false
                },
            )
        }
    }

    // Direct Room ID Jump Dialog
    if (showJumpRoomDialog) {
        DirectRoomJumpDialog(
            sources = enabledSources,
            defaultSourceId = activePlatform?.id.orEmpty(),
            onDismiss = { showJumpRoomDialog = false },
            onOpen = { src, roomId ->
                showJumpRoomDialog = false
                LiveCastStore.openRoom(
                    LiveRoomItem(
                        sourceId = src.id,
                        sourceName = src.name,
                        roomId = roomId,
                        title = "${src.name} 房间 $roomId",
                    ),
                )
            },
        )
    }

    // Long-press Room Quick Action Dialog
    contextMenuRoom?.let { target ->
        val followed = followedKeySet.contains(target.roomKey)
        AlertDialog(
            onDismissRequest = { contextMenuRoom = null },
            title = { Text(target.streamerName.ifBlank { target.title }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${target.sourceName} · 房间号 ${target.roomId}", fontSize = 12.5.sp, color = scheme.onSurfaceVariant)
                    Text(target.title, fontSize = 13.sp)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val now = LiveCastStore.toggleFollow(target)
                        Toast.makeText(context, if (now) "已加入关注" else "已取消关注", Toast.LENGTH_SHORT).show()
                        contextMenuRoom = null
                    },
                ) {
                    Text(if (followed) "取消关注" else "关注主播")
                }
            },
            dismissButton = {
                if (followed) {
                    TextButton(
                        onClick = {
                            LiveCastStore.togglePinFollow(target.roomKey)
                            contextMenuRoom = null
                        },
                    ) {
                        Text(if (target.pinned) "取消置顶" else "置顶主播")
                    }
                } else {
                    TextButton(onClick = { contextMenuRoom = null }) {
                        Text("关闭")
                    }
                }
            },
        )
    }
}

@Composable
private fun LiveStreamingSearchSection(
    session: com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSearchSessionState,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    followedKeySet: Set<String>,
    sourceColorById: Map<String, String>,
    bottomClearance: Dp,
    onOpenRoom: (LiveRoomItem) -> Unit,
    onLongClickRoom: (LiveRoomItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val platformCounts = remember(session.rooms) {
        session.rooms.groupingBy { it.sourceId to it.sourceName }.eachCount()
            .entries.sortedByDescending { it.value }
    }
    val filteredRooms = remember(session.rooms, session.statusFilter, session.platformFilterId) {
        session.rooms.filter { r ->
            val okPlatform = session.platformFilterId.isBlank() || r.sourceId == session.platformFilterId
            val okStatus = when (session.statusFilter) {
                LiveSearchStatusFilter.ALL -> true
                LiveSearchStatusFilter.LIVE_ONLY -> r.isLive
                LiveSearchStatusFilter.HIGH_HEAT -> r.isLive && r.onlineCount >= 10_000L
            }
            okPlatform && okStatus
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (session.searching) {
            LinearProgressIndicator(
                progress = {
                    if (session.totalSources > 0) session.completedSources.toFloat() / session.totalSources else 0f
                },
                modifier = Modifier.fillMaxWidth().height(2.dp),
            )
        }

        // Compact Status & Filter Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (session.searching) {
                    "检索中 ${session.completedSources}/${session.totalSources} · ${filteredRooms.size}间"
                } else {
                    "共 ${filteredRooms.size} 间"
                },
                fontSize = 11.5.sp,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp),
            )
            LiveSearchStatusFilter.entries.forEach { sf ->
                LiveFilterPill(
                    label = sf.label,
                    selected = session.statusFilter == sf,
                    onClick = { LiveSourceCoordinator.updateSearchFilters(statusFilter = sf) },
                )
            }
            if (platformCounts.size > 1) {
                LiveFilterPill(
                    label = "全部平台",
                    selected = session.platformFilterId.isBlank(),
                    onClick = { LiveSourceCoordinator.updateSearchFilters(platformFilterId = "") },
                )
                platformCounts.forEach { (pair, count) ->
                    val (sid, sname) = pair
                    LiveFilterPill(
                        label = "$sname $count",
                        selected = session.platformFilterId == sid,
                        accentColor = parsePlatformAccentColor(sourceColorById[sid].orEmpty(), sid),
                        onClick = {
                            val next = if (session.platformFilterId == sid) "" else sid
                            LiveSourceCoordinator.updateSearchFilters(platformFilterId = next)
                        },
                    )
                }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val cols = adaptiveColumns(maxWidth, minCell = 168.dp, spacing = 10.dp, min = 2, max = 6)
            if (filteredRooms.isEmpty() && !session.searching) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = session.errorText.ifBlank { "没有符合筛选条件的直播间" },
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    state = gridState,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottomClearance),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(filteredRooms, key = { it.roomKey }) { room ->
                        LiveRoomCard(
                            room = room,
                            badgeColorHex = sourceColorById[room.sourceId].orEmpty(),
                            isFollowed = followedKeySet.contains(room.roomKey),
                            showPlatformBadge = true,
                            onClick = { onOpenRoom(room) },
                            onLongClick = { onLongClickRoom(room) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowsSection(
    follows: List<LiveRoomItem>,
    refreshing: Boolean,
    sourceColorById: Map<String, String>,
    bottomClearance: Dp,
    onRefreshStatus: () -> Unit,
    onOpenJumpDialog: () -> Unit,
    onOpenRoom: (LiveRoomItem) -> Unit,
    onLongClickRoom: (LiveRoomItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val liveCount = follows.count { it.isLive }
            Text(
                text = "已关注 ${follows.size} 位 · 正在直播 $liveCount 位",
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                LiveFilterPill(
                    label = "房号直达",
                    selected = false,
                    onClick = onOpenJumpDialog,
                )
                LiveFilterPill(
                    label = if (refreshing) "刷新中…" else "刷新状态",
                    selected = refreshing,
                    onClick = onRefreshStatus,
                )
            }
        }

        if (follows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("点击直播间关注按钮或长按卡片即可添加关注", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val cols = adaptiveColumns(maxWidth, minCell = 168.dp, spacing = 10.dp, min = 2, max = 6)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = bottomClearance),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(follows, key = { it.roomKey }) { room ->
                        LiveRoomCard(
                            room = room,
                            badgeColorHex = sourceColorById[room.sourceId].orEmpty(),
                            isFollowed = true,
                            showPlatformBadge = true,
                            onClick = { onOpenRoom(room) },
                            onLongClick = { onLongClickRoom(room) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySection(
    history: List<LiveRoomItem>,
    followedKeySet: Set<String>,
    sourceColorById: Map<String, String>,
    bottomClearance: Dp,
    onClearHistory: () -> Unit,
    onOpenRoom: (LiveRoomItem) -> Unit,
    onLongClickRoom: (LiveRoomItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        if (history.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("最近观看 ${history.size} 间", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onClearHistory)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                    Text("清空", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                }
            }
        }

        if (history.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无直播观看记录", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val cols = adaptiveColumns(maxWidth, minCell = 168.dp, spacing = 10.dp, min = 2, max = 6)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = bottomClearance),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(history, key = { it.roomKey }) { room ->
                        LiveRoomCard(
                            room = room,
                            badgeColorHex = sourceColorById[room.sourceId].orEmpty(),
                            isFollowed = followedKeySet.contains(room.roomKey),
                            showPlatformBadge = true,
                            onClick = { onOpenRoom(room) },
                            onLongClick = { onLongClickRoom(room) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyShellOnboardingView(
    hasDisabledSources: Boolean,
    onImportClipboard: () -> Unit,
    onPickFile: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(scheme.surfaceContainerLow)
                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Sensors,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = if (hasDisabledSources) "已导入的平台源均处于停用状态" else "尚未配置直播平台源",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )
            Text(
                text = "支持按需导入 JS 平台插件（如虎牙、斗鱼、B站、抖音、CC、Twitch 等）、JSON 直播接口或 M3U 订阅",
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onImportClipboard) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("剪贴板导入", fontSize = 12.5.sp)
                }
                OutlinedButton(onClick = onPickFile) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("本地文件", fontSize = 12.5.sp)
                }
            }
            Button(onClick = onOpenSources) {
                Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("平台源管理", fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun CategoryPickerSheetContent(
    platformName: String,
    categories: List<LiveCategoryGroup>,
    activeSubCatId: String,
    onSelect: (groupId: String, sub: LiveSubCategory?) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var selectedGroupIdx by remember { mutableIntStateOf(0) }
    val group = categories.getOrNull(selectedGroupIdx)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("$platformName · 全部分区", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = { onSelect("", null) }) {
                Text("回到热门", fontSize = 12.5.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            categories.forEachIndexed { idx, g ->
                LiveFilterPill(
                    label = g.title,
                    selected = idx == selectedGroupIdx,
                    onClick = { selectedGroupIdx = idx },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val children = group?.children.orEmpty()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp),
        ) {
            items(children, key = { "${group?.id}_${it.id}" }) { sub ->
                val sel = sub.id == activeSubCatId
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) scheme.primary.copy(alpha = 0.14f) else scheme.surfaceContainerLow)
                        .border(
                            width = if (sel) 1.dp else 0.5.dp,
                            color = if (sel) scheme.primary else scheme.outlineVariant.copy(alpha = 0.3f),
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable { onSelect(group?.id.orEmpty(), sub) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = sub.title,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) scheme.primary else scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectRoomJumpDialog(
    sources: List<LivePlatformSource>,
    defaultSourceId: String,
    onDismiss: () -> Unit,
    onOpen: (LivePlatformSource, String) -> Unit,
) {
    var selectedSource by remember {
        mutableStateOf(sources.firstOrNull { it.id == defaultSourceId } ?: sources.firstOrNull())
    }
    var roomIdInput by remember { mutableStateOf("") }
    var expandDropdown by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("房间号直达") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box {
                    OutlinedButton(
                        onClick = { expandDropdown = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.MeetingRoom, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(selectedSource?.name ?: "请先启用平台源")
                    }
                    DropdownMenu(
                        expanded = expandDropdown,
                        onDismissRequest = { expandDropdown = false },
                    ) {
                        sources.forEach { s ->
                            DropdownMenuItem(
                                text = { Text(s.name) },
                                onClick = {
                                    selectedSource = s
                                    expandDropdown = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = roomIdInput,
                    onValueChange = { roomIdInput = it.trim() },
                    label = { Text("输入房间号或主播短号") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedSource != null && roomIdInput.isNotBlank(),
                onClick = { selectedSource?.let { onOpen(it, roomIdInput) } },
            ) {
                Text("进入直播间")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
