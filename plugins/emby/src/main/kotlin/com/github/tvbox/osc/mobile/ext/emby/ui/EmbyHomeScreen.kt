package com.github.tvbox.osc.mobile.ext.emby.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbySpiderRegistry
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyLibraryView
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaItem
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPerson
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import com.github.tvbox.osc.mobile.ui.adaptive.bottomNavClearance
import com.github.tvbox.osc.mobile.ui.adaptive.posterColumns
import com.github.tvbox.osc.mobile.ui.adaptive.tabContentPadding
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val VIEW_DASHBOARD = "__dashboard__"
private const val VIEW_FAVORITES = "__favorites__"
private const val PAGE_LIMIT = 36

private enum class EmbySortOption(val label: String, val apiValue: String) {
    DATE_ADDED("最新入库", "DateCreated,SortName"),
    PREMIERE_DATE("上映日期", "PremiereDate,SortName"),
    RATING("社区评分", "CommunityRating,SortName"),
    NAME("名称排序", "SortName"),
    DATE_PLAYED("最近播放", "DatePlayed,SortName"),
}

private enum class EmbyWatchFilter(val label: String, val apiFilter: String?) {
    ALL("全部", null),
    UNPLAYED("未看", "IsUnplayed"),
    PLAYED("已看", "IsPlayed"),
}

/**
 * 现代轻量 Emby / Jellyfin 媒体中心主界面（全窗口形态自适应：竖屏 / 横屏 / 悬浮小窗 / 分屏 / 平板 / 折叠屏）
 */
@Composable
fun EmbyHomeScreen(
    bottomPadding: Dp,
    onOpenServers: () -> Unit,
    onPlayVod: (sourceKey: String, vodId: String, title: String, posterUrl: String, playFlag: String?, episodeIndex: Int) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()

    LaunchedEffect(Unit) { EmbyStore.init(context) }

    val servers by EmbyStore.servers.collectAsStateWithLifecycle()
    val prefs by EmbyStore.prefs.collectAsStateWithLifecycle()

    val authedServers = remember(servers) { servers.filter { it.enabled && it.isAuthenticated } }
    val activeServer: EmbyServerAccount? = remember(authedServers, prefs.activeServerId) {
        authedServers.firstOrNull { it.id == prefs.activeServerId } ?: authedServers.firstOrNull()
    }

    var showServerMenu by remember { mutableStateOf(false) }
    var showSideRail by rememberSaveable { mutableStateOf(false) }
    var selectedViewId by rememberSaveable(activeServer?.id) { mutableStateOf(VIEW_DASHBOARD) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    var searchInput by rememberSaveable { mutableStateOf("") }
    var activeSearchTerm by rememberSaveable { mutableStateOf("") }
    var activePersonFilter by remember { mutableStateOf<EmbyPerson?>(null) }
    var searchResults by remember { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    var views by remember(activeServer?.id) { mutableStateOf<List<EmbyLibraryView>>(emptyList()) }
    var resumeItems by remember(activeServer?.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var nextUpItems by remember(activeServer?.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    val latestByView = remember(activeServer?.id) { mutableStateMapOf<String, List<EmbyMediaItem>>() }
    var dashboardLoading by remember { mutableStateOf(false) }
    var dashboardError by remember { mutableStateOf("") }

    var sortOption by rememberSaveable { mutableStateOf(EmbySortOption.DATE_ADDED) }
    var sortDescending by rememberSaveable { mutableStateOf(true) }
    var watchFilter by rememberSaveable { mutableStateOf(EmbyWatchFilter.ALL) }
    var selectedGenre by rememberSaveable(activeServer?.id, selectedViewId) { mutableStateOf("") }
    var genres by remember(activeServer?.id, selectedViewId) { mutableStateOf<List<String>>(emptyList()) }

    var libraryItems by remember(activeServer?.id, selectedViewId) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var libraryTotalCount by remember(activeServer?.id, selectedViewId) { mutableIntStateOf(0) }
    var libraryLoading by remember { mutableStateOf(false) }
    var libraryLoadingMore by remember { mutableStateOf(false) }

    var detailSheetItem by remember { mutableStateOf<EmbyMediaItem?>(null) }

    BackHandler(enabled = activeSearchTerm.isNotBlank() || activePersonFilter != null || selectedViewId != VIEW_DASHBOARD) {
        when {
            activeSearchTerm.isNotBlank() || searchInput.isNotBlank() -> {
                searchInput = ""
                activeSearchTerm = ""
                searchResults = emptyList()
            }
            activePersonFilter != null -> activePersonFilter = null
            selectedViewId != VIEW_DASHBOARD -> selectedViewId = VIEW_DASHBOARD
        }
    }

    fun triggerPlayDirect(server: EmbyServerAccount, item: EmbyMediaItem) {
        val canonicalVodId = if (item.isEpisode && item.seriesId.isNotBlank()) item.seriesId else item.id
        val defaultFlag = EmbySpiderRegistry.buildPlayFlagName(server.defaultProfile)
        if (item.isEpisode && item.seriesId.isNotBlank()) {
            scope.launch {
                val eps = runCatching { EmbyApiClient.getEpisodes(server, item.seriesId) }.getOrDefault(emptyList())
                val ordered = eps.filter { (it.parentIndexNumber ?: 1) > 0 } + eps.filter { (it.parentIndexNumber ?: 1) == 0 }
                val idx = ordered.indexOfFirst { it.id == item.id }
                onPlayVod(
                    server.sourceKey,
                    canonicalVodId,
                    item.displayTitle,
                    EmbyApiClient.posterUrl(server, item, maxWidth = 640),
                    defaultFlag,
                    idx,
                )
            }
        } else {
            onPlayVod(
                server.sourceKey,
                canonicalVodId,
                item.displayTitle,
                EmbyApiClient.posterUrl(server, item, maxWidth = 640),
                defaultFlag,
                -1,
            )
        }
    }

    fun handleItemClick(server: EmbyServerAccount, item: EmbyMediaItem) {
        if (prefs.directPlayOnTap && !item.isBoxSet) {
            triggerPlayDirect(server, item)
        } else {
            detailSheetItem = item
        }
    }

    fun performSearch(keyword: String, hideKeyboard: Boolean = false) {
        val server = activeServer ?: return
        val trimmed = keyword.trim()
        searchJob?.cancel()
        if (trimmed.isEmpty()) {
            activeSearchTerm = ""
            searchResults = emptyList()
            searching = false
            return
        }
        if (hideKeyboard) focusManager.clearFocus()
        activeSearchTerm = trimmed
        searching = true
        searchJob = scope.launch {
            val res = runCatching {
                EmbyApiClient.getItems(
                    server = server,
                    includeItemTypes = "Movie,Series,Video,BoxSet",
                    searchTerm = trimmed,
                    sortBy = "SortName",
                    sortOrder = "Ascending",
                    limit = 60,
                    recursive = true,
                ).items
            }.getOrDefault(emptyList())
            searchResults = res
            searching = false
        }
    }

    LaunchedEffect(searchInput, activeServer?.id) {
        val trimmed = searchInput.trim()
        if (trimmed.isEmpty()) {
            if (activeSearchTerm.isNotEmpty()) {
                activeSearchTerm = ""
                searchResults = emptyList()
            }
            return@LaunchedEffect
        }
        delay(420L)
        if (trimmed != activeSearchTerm) {
            performSearch(trimmed, hideKeyboard = false)
        }
    }

    LaunchedEffect(activeServer?.id, activeServer?.updatedAt, refreshNonce) {
        val server = activeServer ?: return@LaunchedEffect
        dashboardLoading = true
        dashboardError = ""
        runCatching {
            coroutineScope {
                val viewsDeferred = async { EmbyApiClient.getUserViews(server) }
                val resumeDeferred = async { EmbyApiClient.getResumeItems(server, limit = 16) }
                val nextUpDeferred = async { EmbyApiClient.getNextUpItems(server, limit = 16) }

                val loadedViews = viewsDeferred.await()
                views = loadedViews
                resumeItems = resumeDeferred.await()
                nextUpItems = nextUpDeferred.await()

                loadedViews.take(6).map { view ->
                    async {
                        val latest = runCatching {
                            EmbyApiClient.getLatestItems(server, parentId = view.id, limit = 14)
                        }.getOrDefault(emptyList())
                        view.id to latest
                    }
                }.forEach { job ->
                    val (vid, list) = job.await()
                    latestByView[vid] = list
                }
            }
        }.onFailure { err ->
            dashboardError = err.message ?: "无法连接媒体服务器"
        }
        dashboardLoading = false
    }

    LaunchedEffect(activeServer?.id, selectedViewId) {
        val server = activeServer ?: return@LaunchedEffect
        if (selectedViewId == VIEW_DASHBOARD) return@LaunchedEffect
        val parentId = selectedViewId.takeIf { it != VIEW_FAVORITES }
        genres = EmbyApiClient.getGenres(server, parentId = parentId)
    }

    LaunchedEffect(
        activeServer?.id,
        selectedViewId,
        sortOption,
        sortDescending,
        watchFilter,
        selectedGenre,
        activePersonFilter?.id,
        refreshNonce,
    ) {
        val server = activeServer ?: return@LaunchedEffect
        if (selectedViewId == VIEW_DASHBOARD && activePersonFilter == null) return@LaunchedEffect

        libraryLoading = true
        val activeView = views.firstOrNull { it.id == selectedViewId }
        val combinedFilters = buildList {
            if (selectedViewId == VIEW_FAVORITES && activePersonFilter == null) add("IsFavorite")
            watchFilter.apiFilter?.let { add(it) }
        }.joinToString(",").takeIf { it.isNotBlank() }

        runCatching {
            EmbyApiClient.getItems(
                server = server,
                parentId = if (activePersonFilter != null || selectedViewId == VIEW_FAVORITES) null else selectedViewId,
                includeItemTypes = if (activePersonFilter != null) "Movie,Series,Video" else (activeView?.defaultIncludeItemTypes ?: "Movie,Series,Video,BoxSet"),
                sortBy = sortOption.apiValue,
                sortOrder = if (sortDescending) "Descending" else "Ascending",
                filters = combinedFilters,
                genres = selectedGenre.takeIf { it.isNotBlank() },
                personIds = activePersonFilter?.id,
                startIndex = 0,
                limit = PAGE_LIMIT,
                recursive = true,
            )
        }.onSuccess { paged ->
            libraryItems = paged.items
            libraryTotalCount = paged.totalRecordCount
        }.onFailure { err ->
            Toast.makeText(context, "读取列表失败：${err.message}", Toast.LENGTH_SHORT).show()
        }
        libraryLoading = false
    }

    fun loadMoreLibraryItems() {
        val server = activeServer ?: return
        if (libraryLoading || libraryLoadingMore || libraryItems.size >= libraryTotalCount) return
        libraryLoadingMore = true
        val activeView = views.firstOrNull { it.id == selectedViewId }
        val combinedFilters = buildList {
            if (selectedViewId == VIEW_FAVORITES && activePersonFilter == null) add("IsFavorite")
            watchFilter.apiFilter?.let { add(it) }
        }.joinToString(",").takeIf { it.isNotBlank() }

        scope.launch {
            runCatching {
                EmbyApiClient.getItems(
                    server = server,
                    parentId = if (activePersonFilter != null || selectedViewId == VIEW_FAVORITES) null else selectedViewId,
                    includeItemTypes = if (activePersonFilter != null) "Movie,Series,Video" else (activeView?.defaultIncludeItemTypes ?: "Movie,Series,Video,BoxSet"),
                    sortBy = sortOption.apiValue,
                    sortOrder = if (sortDescending) "Descending" else "Ascending",
                    filters = combinedFilters,
                    genres = selectedGenre.takeIf { it.isNotBlank() },
                    personIds = activePersonFilter?.id,
                    startIndex = libraryItems.size,
                    limit = PAGE_LIMIT,
                    recursive = true,
                )
            }.onSuccess { next ->
                if (next.items.isNotEmpty()) {
                    val existingIds = libraryItems.asSequence().map { it.id }.toHashSet()
                    val appended = next.items.filter { existingIds.add(it.id) }
                    libraryItems = libraryItems + appended
                    libraryTotalCount = next.totalRecordCount
                }
            }
            libraryLoadingMore = false
        }
    }

    val listBottomPadding = bottomNavClearance(bottomPadding + 16.dp)
    val serverPillMaxWidth = when {
        layout.widthDp < 360 -> 78.dp
        layout.wide -> 180.dp
        else -> 114.dp
    }
    val horizontalPad = if (layout.landscape) 18.dp else 12.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .tabContentPadding()
            .statusBarsPadding(),
    ) {
        // ====================== 自适应紧凑顶栏 ======================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPad, vertical = if (layout.shortHeight) 5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.surfaceContainerHigh.copy(alpha = 0.85f))
                        .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                        .clickable {
                            if (authedServers.isEmpty()) onOpenServers() else showServerMenu = true
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (activeServer != null) {
                        val activeIdx = authedServers.indexOfFirst { it.id == activeServer.id }
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(activeServer.kind.brandColor()),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = activeServer.displayName,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = serverPillMaxWidth),
                        )
                        if (authedServers.size > 1 && activeIdx >= 0) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${activeIdx + 1}/${authedServers.size}",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = scheme.primary,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(Icons.Rounded.Add, null, tint = scheme.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (layout.widthDp < 360) "连接" else "连接服务器",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary,
                        )
                    }
                }

                DropdownMenu(expanded = showServerMenu, onDismissRequest = { showServerMenu = false }) {
                    Text(
                        text = "切换媒体服（已连接 ${authedServers.size} 个）",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    authedServers.forEach { srv ->
                        val isCurrent = srv.id == activeServer?.id
                        val hostShort = srv.baseUrl
                            .removePrefix("https://")
                            .removePrefix("http://")
                            .trimEnd('/')
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ServerKindBadge(srv.kind)
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = srv.displayName,
                                            fontSize = 13.sp,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isCurrent) scheme.primary else scheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${srv.username} · $hostShort",
                                            fontSize = 11.sp,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            trailingIcon = if (isCurrent) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else null,
                            onClick = {
                                showServerMenu = false
                                activePersonFilter = null
                                EmbyStore.setActiveServer(srv.id)
                            },
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp)
                    DropdownMenuItem(
                        text = {
                            Text("+ 添加 / 管理多个服务器…", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
                        },
                        onClick = {
                            showServerMenu = false
                            onOpenServers()
                        },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.surfaceContainerHigh.copy(alpha = 0.78f))
                    .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.38f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchInput.isEmpty()) {
                        Text(
                            text = "搜索影片/剧集",
                            fontSize = 12.5.sp,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchInput,
                        onValueChange = { searchInput = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { performSearch(searchInput, hideKeyboard = true) }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchInput.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Clear,
                        contentDescription = "清除",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .clickable {
                                searchInput = ""
                                activeSearchTerm = ""
                                searchResults = emptyList()
                            },
                    )
                }
            }

            if (activeServer != null) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (showSideRail) scheme.primary.copy(alpha = 0.16f)
                            else scheme.surfaceContainerHigh.copy(alpha = 0.78f),
                        )
                        .clickable { showSideRail = !showSideRail },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ViewSidebar,
                        contentDescription = "侧边栏切换",
                        tint = if (showSideRail) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh.copy(alpha = 0.78f))
                    .clickable(onClick = onOpenServers),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Dns, "服务器设置", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }

        if (activeServer == null) {
            EmbyEmptyOnboarding(bottomPadding = listBottomPadding, onAddServer = onOpenServers)
            return@Column
        }

        val navEntries = remember(views) {
            buildList {
                add(VIEW_DASHBOARD to "聚合首页")
                views.forEach { add(it.id to it.name) }
                add(VIEW_FAVORITES to "红心收藏")
            }
        }

        if (!showSideRail && activeSearchTerm.isBlank() && activePersonFilter == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = horizontalPad),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    items(navEntries, key = { it.first }) { (id, title) ->
                        val selected = selectedViewId == id
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (selected) scheme.primary
                                    else scheme.surfaceContainerHigh.copy(alpha = 0.65f),
                                )
                                .clickable { selectedViewId = id }
                                .padding(horizontal = 13.dp, vertical = 5.5.dp),
                        ) {
                            Text(
                                text = title,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(end = horizontalPad)
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable { refreshNonce++ },
                )
            }
        }

        Row(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = showSideRail && activeSearchTerm.isBlank(),
                enter = fadeIn() + expandHorizontally(),
                exit = fadeOut() + shrinkHorizontally(),
            ) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    LazyColumn(
                        modifier = Modifier
                            .width(if (layout.wide) 124.dp else 104.dp)
                            .fillMaxHeight()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        contentPadding = PaddingValues(bottom = listBottomPadding),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(navEntries, key = { it.first }) { (id, title) ->
                            val selected = selectedViewId == id && activePersonFilter == null
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) scheme.primary.copy(alpha = 0.15f) else Color.Transparent)
                                    .clickable {
                                        activePersonFilter = null
                                        selectedViewId = id
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = title,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    VerticalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.4f))
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    activeSearchTerm.isNotBlank() -> {
                        SearchResultsGrid(
                            keyword = activeSearchTerm,
                            items = searchResults,
                            searching = searching,
                            server = activeServer,
                            horizontalPad = horizontalPad,
                            bottomInset = listBottomPadding,
                            onItemClick = { handleItemClick(activeServer, it) },
                        )
                    }

                    activePersonFilter != null || selectedViewId != VIEW_DASHBOARD -> {
                        LibraryBrowserGrid(
                            server = activeServer,
                            items = libraryItems,
                            totalCount = libraryTotalCount,
                            loading = libraryLoading,
                            loadingMore = libraryLoadingMore,
                            personFilter = activePersonFilter,
                            onClearPersonFilter = { activePersonFilter = null },
                            sortOption = sortOption,
                            onSortChange = { sortOption = it },
                            sortDescending = sortDescending,
                            onToggleSortDirection = { sortDescending = !sortDescending },
                            watchFilter = watchFilter,
                            onWatchFilterChange = { watchFilter = it },
                            genres = genres,
                            selectedGenre = selectedGenre,
                            onGenreChange = { selectedGenre = it },
                            horizontalPad = horizontalPad,
                            bottomInset = listBottomPadding,
                            onLoadMore = ::loadMoreLibraryItems,
                            onItemClick = { handleItemClick(activeServer, it) },
                        )
                    }

                    else -> {
                        DashboardContent(
                            server = activeServer,
                            views = views,
                            resumeItems = resumeItems,
                            nextUpItems = nextUpItems,
                            latestByView = latestByView,
                            loading = dashboardLoading,
                            errorMessage = dashboardError,
                            horizontalPad = horizontalPad,
                            bottomInset = listBottomPadding,
                            onRetry = { refreshNonce++ },
                            onOpenView = { viewId -> selectedViewId = viewId },
                            onItemClick = { handleItemClick(activeServer, it) },
                            onQuickPlay = { triggerPlayDirect(activeServer, it) },
                        )
                    }
                }
            }
        }
    }

    val sheetTarget = detailSheetItem
    if (sheetTarget != null && activeServer != null) {
        EmbyItemDetailSheet(
            initialItem = sheetTarget,
            server = activeServer,
            onDismiss = { detailSheetItem = null },
            onPlayVod = { vodId, title, posterUrl, playFlag, episodeIndex ->
                detailSheetItem = null
                onPlayVod(activeServer.sourceKey, vodId, title, posterUrl, playFlag, episodeIndex)
            },
            onSelectPerson = { person -> activePersonFilter = person },
            onItemMutated = { refreshNonce++ },
        )
    }
}

@Composable
private fun DashboardContent(
    server: EmbyServerAccount,
    views: List<EmbyLibraryView>,
    resumeItems: List<EmbyMediaItem>,
    nextUpItems: List<EmbyMediaItem>,
    latestByView: Map<String, List<EmbyMediaItem>>,
    loading: Boolean,
    errorMessage: String,
    horizontalPad: Dp,
    bottomInset: Dp,
    onRetry: () -> Unit,
    onOpenView: (String) -> Unit,
    onItemClick: (EmbyMediaItem) -> Unit,
    onQuickPlay: (EmbyMediaItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val resumeCardWidth = when {
        layout.shortHeight -> 196.dp
        layout.wide -> 244.dp
        else -> 224.dp
    }
    val posterCardWidth = when {
        layout.shortHeight -> 102.dp
        layout.wide -> 126.dp
        else -> 114.dp
    }

    if (loading && views.isEmpty() && resumeItems.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 2.6.dp)
        }
        return
    }

    if (errorMessage.isNotBlank() && views.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(errorMessage, fontSize = 13.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.primary)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 20.dp, vertical = 9.dp),
                ) {
                    Text("重新连接", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onPrimary)
                }
            }
        }
        return
    }

    val resumeIds = remember(resumeItems) { resumeItems.asSequence().map { it.id }.toHashSet() }
    val filteredNextUp = remember(nextUpItems, resumeIds) { nextUpItems.filterNot { it.id in resumeIds } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomInset),
        verticalArrangement = Arrangement.spacedBy(if (layout.shortHeight) 12.dp else 18.dp),
    ) {
        if (resumeItems.isNotEmpty()) {
            item(key = "resume_row") {
                Column {
                    SectionHeader(title = "继续观看", subtitle = "${resumeItems.size} 项进行中", horizontalPad = horizontalPad)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalPad),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(resumeItems, key = { "resume_${it.id}" }) { item ->
                            EmbyLandscapeResumeCard(
                                item = item,
                                server = server,
                                cardWidth = resumeCardWidth,
                                onClick = { onItemClick(item) },
                                onQuickPlay = { onQuickPlay(item) },
                            )
                        }
                    }
                }
            }
        }

        if (filteredNextUp.isNotEmpty()) {
            item(key = "next_up_row") {
                Column {
                    SectionHeader(title = "接下来", subtitle = "追更剧集下一集", horizontalPad = horizontalPad)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalPad),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(filteredNextUp, key = { "nextup_${it.id}" }) { item ->
                            EmbyLandscapeResumeCard(
                                item = item,
                                server = server,
                                cardWidth = resumeCardWidth,
                                onClick = { onItemClick(item) },
                                onQuickPlay = { onQuickPlay(item) },
                            )
                        }
                    }
                }
            }
        }

        items(views, key = { "shelf_${it.id}" }) { view ->
            val latest = latestByView[view.id].orEmpty()
            if (latest.isNotEmpty()) {
                Column {
                    SectionHeader(
                        title = "最新 · ${view.name}",
                        horizontalPad = horizontalPad,
                        actionLabel = "全部",
                        onAction = { onOpenView(view.id) },
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalPad),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(latest, key = { "${view.id}_${it.id}" }) { item ->
                            EmbyPosterCard(
                                item = item,
                                server = server,
                                modifier = Modifier.width(posterCardWidth),
                                onClick = { onItemClick(item) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String = "",
    horizontalPad: Dp = 14.dp,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(subtitle, fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.weight(1f))
        if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = scheme.primary)
                Spacer(Modifier.width(2.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForwardIos, null, tint = scheme.primary, modifier = Modifier.size(11.dp))
            }
        }
    }
}

@Composable
private fun LibraryBrowserGrid(
    server: EmbyServerAccount,
    items: List<EmbyMediaItem>,
    totalCount: Int,
    loading: Boolean,
    loadingMore: Boolean,
    personFilter: EmbyPerson?,
    onClearPersonFilter: () -> Unit,
    sortOption: EmbySortOption,
    onSortChange: (EmbySortOption) -> Unit,
    sortDescending: Boolean,
    onToggleSortDirection: () -> Unit,
    watchFilter: EmbyWatchFilter,
    onWatchFilterChange: (EmbyWatchFilter) -> Unit,
    genres: List<String>,
    selectedGenre: String,
    onGenreChange: (String) -> Unit,
    horizontalPad: Dp,
    bottomInset: Dp,
    onLoadMore: () -> Unit,
    onItemClick: (EmbyMediaItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val gridState = rememberLazyGridState()
    var showSortMenu by remember { mutableStateOf(false) }
    var showGenreMenu by remember { mutableStateOf(false) }

    val shouldLoadMore by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 8
        }
    }

    LaunchedEffect(shouldLoadMore, items.size, totalCount) {
        if (shouldLoadMore && items.size < totalCount) {
            onLoadMore()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (personFilter != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPad, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.primary.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "演职员筛选：${personFilter.name}",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "退出筛选",
                    tint = scheme.primary,
                    modifier = Modifier.size(18.dp).clip(CircleShape).clickable(onClick = onClearPersonFilter),
                )
            }
        }

        // 二级筛选工具条：支持横向滚动，在极窄分屏/悬浮小窗下绝不挤压裁切
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = horizontalPad, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.surfaceContainerHigh.copy(alpha = 0.72f))
                        .clickable { showSortMenu = true }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(sortOption.label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                    Icon(Icons.Rounded.KeyboardArrowDown, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    EmbySortOption.entries.forEach { opt ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = opt.label,
                                    fontWeight = if (opt == sortOption) FontWeight.Bold else FontWeight.Normal,
                                    color = if (opt == sortOption) scheme.primary else scheme.onSurface,
                                )
                            },
                            onClick = {
                                showSortMenu = false
                                onSortChange(opt)
                            },
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(scheme.surfaceContainerHigh.copy(alpha = 0.72f))
                    .clickable(onClick = onToggleSortDirection),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (sortDescending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                    contentDescription = "排序方向",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }

            if (genres.isNotEmpty() && personFilter == null) {
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selectedGenre.isNotBlank()) scheme.primary.copy(alpha = 0.15f)
                                else scheme.surfaceContainerHigh.copy(alpha = 0.72f),
                            )
                            .clickable { showGenreMenu = true }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = selectedGenre.ifBlank { "全部类型" },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selectedGenre.isNotBlank()) scheme.primary else scheme.onSurface,
                            maxLines = 1,
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = if (selectedGenre.isNotBlank()) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    DropdownMenu(expanded = showGenreMenu, onDismissRequest = { showGenreMenu = false }) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "全部类型",
                                    fontWeight = if (selectedGenre.isBlank()) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selectedGenre.isBlank()) scheme.primary else scheme.onSurface,
                                )
                            },
                            onClick = { showGenreMenu = false; onGenreChange("") },
                        )
                        genres.forEach { g ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = g,
                                        fontWeight = if (selectedGenre == g) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selectedGenre == g) scheme.primary else scheme.onSurface,
                                    )
                                },
                                onClick = { showGenreMenu = false; onGenreChange(g) },
                            )
                        }
                    }
                }
            }

            EmbyWatchFilter.entries.forEach { wf ->
                val active = watchFilter == wf
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) scheme.primary.copy(alpha = 0.16f) else scheme.surfaceContainerHigh.copy(alpha = 0.55f))
                        .clickable { onWatchFilterChange(wf) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = wf.label,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) scheme.primary else scheme.onSurfaceVariant,
                    )
                }
            }

            if (totalCount > 0) {
                Text("共 $totalCount 部", fontSize = 11.sp, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
            }
        }

        if (loading && items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.4.dp)
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无匹配的媒体内容", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val availableWidth = (maxWidth - horizontalPad * 2).coerceAtLeast(160.dp)
                val cols = posterColumns(
                    available = availableWidth,
                    portrait = if (availableWidth < 310.dp) 2 else 3,
                    cell = 118.dp,
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = horizontalPad,
                        end = horizontalPad,
                        top = 6.dp,
                        bottom = bottomInset,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(items, key = { _, it -> it.id }) { _, item ->
                        EmbyPosterCard(
                            item = item,
                            server = server,
                            onClick = { onItemClick(item) },
                        )
                    }
                    if (loadingMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultsGrid(
    keyword: String,
    items: List<EmbyMediaItem>,
    searching: Boolean,
    server: EmbyServerAccount,
    horizontalPad: Dp,
    bottomInset: Dp,
    onItemClick: (EmbyMediaItem) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = if (searching) "正在检索“$keyword”…" else "“$keyword” 共找到 ${items.size} 项结果",
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 6.dp),
        )
        if (searching && items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.4.dp)
            }
        } else if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当前服务器未找到匹配影片", fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val availableWidth = (maxWidth - horizontalPad * 2).coerceAtLeast(160.dp)
                val cols = posterColumns(
                    available = availableWidth,
                    portrait = if (availableWidth < 310.dp) 2 else 3,
                    cell = 118.dp,
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = horizontalPad,
                        end = horizontalPad,
                        top = 4.dp,
                        bottom = bottomInset,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(items, key = { _, it -> it.id }) { _, item ->
                        EmbyPosterCard(
                            item = item,
                            server = server,
                            onClick = { onItemClick(item) },
                        )
                    }
                }
            }
        }
    }
}
