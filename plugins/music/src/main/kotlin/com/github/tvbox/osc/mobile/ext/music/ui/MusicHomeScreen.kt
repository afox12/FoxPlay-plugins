package com.github.tvbox.osc.mobile.ext.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicPlaylist
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlayerController
import com.github.tvbox.osc.mobile.ext.music.provider.MusicProviders
import com.github.tvbox.osc.mobile.ext.music.source.MusicSourceCoordinator
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.github.tvbox.osc.mobile.ext.music.ui.player.TrackArtwork
import com.github.tvbox.osc.mobile.ext.music.ui.player.formatTimeMs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SECTION_MINE = "mine"
private const val MINE_FAVORITES_ID = "__mine_favorites__"
private const val MINE_HISTORY_ID = "__mine_history__"
private const val DAILY_RECOMMEND_ID = "__daily_recommend__"

/**
 * 现代轻量音乐主页：
 * - 摒弃大卡片二级跳转：采用「顶栏极简胶囊搜索 + 一级曲库切换 + 二级下拉/侧栏/胶囊榜单切换 + 首页直出曲目列表」
 * - 进入音乐页即可直接浏览和点播任意榜单、歌单、红心收藏与最近播放
 */
@Composable
fun MusicHomeScreen(
    bottomPadding: Dp,
    onOpenAccounts: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) { MusicPlayerController.init(context) }

    val playback by MusicPlayerController.state.collectAsStateWithLifecycle()
    val accounts by MusicStore.accounts.collectAsStateWithLifecycle()
    val favorites by MusicStore.favorites.collectAsStateWithLifecycle()
    val history by MusicStore.history.collectAsStateWithLifecycle()
    val customSources by MusicStore.customSources.collectAsStateWithLifecycle()

    var activePlatform by rememberSaveable { mutableStateOf("netease") } // netease | kugou | qq | subsonic | mine
    var showSideRail by rememberSaveable { mutableStateOf(false) }

    // 搜索状态
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSearchKeyword by rememberSaveable { mutableStateOf("") }
    var searchSourceFilter by rememberSaveable { mutableStateOf("all") }
    var searchResults by remember { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    // 平台榜单/歌单缓存与当前选中的子榜单 ID
    val playlistsCache = remember { mutableStateMapOf<String, List<MusicPlaylist>>() }
    val selectedCollectionBySection = remember { mutableStateMapOf<String, String>() }
    val tracksCache = remember { mutableStateMapOf<String, List<MusicTrack>>() }
    var loadingPlaylists by remember { mutableStateOf(false) }
    var loadingTracks by remember { mutableStateOf(false) }

    val extraMiniBarClearance = if (playback.currentTrack != null && !playback.miniBarDismissed) 70.dp else 0.dp
    val listBottomInset = bottomPadding + extraMiniBarClearance + 14.dp

    fun triggerSearch(
        kw: String = searchQuery,
        filter: String = searchSourceFilter,
        hideKeyboard: Boolean = true,
    ) {
        val trimmed = kw.trim()
        searchJob?.cancel()
        if (trimmed.isEmpty()) {
            activeSearchKeyword = ""
            searchResults = emptyList()
            searching = false
            return
        }
        if (hideKeyboard) focusManager.clearFocus()
        activeSearchKeyword = trimmed
        searching = true
        searchJob = scope.launch {
            val res = runCatching {
                MusicSourceCoordinator.searchTracks(context, trimmed, sourceFilter = filter, page = 1)
            }.getOrDefault(emptyList())
            searchResults = res
            searching = false
        }
    }

    LaunchedEffect(searchQuery) {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) return@LaunchedEffect
        delay(500L)
        if (trimmed != activeSearchKeyword) {
            triggerSearch(kw = trimmed, filter = searchSourceFilter, hideKeyboard = false)
        }
    }

    // 加载当前一级分区的子榜单/歌单目录（使用稳定 updatedAt 戳记，杜绝未登录默认对象每次重组刷新时间戳导致协程无限重启）
    val activeAccount = remember(accounts, activePlatform) {
        accounts[activePlatform] ?: MusicAccount(platformId = activePlatform, updatedAt = 0L)
    }
    val loggedAccountsSignature = remember(accounts) {
        accounts.values.filter { it.isLoggedIn }
            .sortedBy { it.platformId }
            .joinToString("|") { "${it.platformId}:${it.updatedAt}" }
    }
    var trackReloadTick by remember { mutableStateOf(0) }
    var trackLoadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activePlatform, activeAccount.updatedAt, loggedAccountsSignature) {
        if (activePlatform == SECTION_MINE) {
            val logged = accounts.values.filter { it.isLoggedIn }
            val synced = ArrayList<MusicPlaylist>()
            if (logged.isNotEmpty()) {
                loadingPlaylists = true
                try {
                    for (acc in logged) {
                        val p = MusicProviders.of(acc.platformId) ?: continue
                        synced += runCatching { p.fetchUserPlaylists(acc) }.getOrDefault(emptyList())
                    }
                } finally {
                    loadingPlaylists = false
                }
            } else {
                loadingPlaylists = false
            }
            playlistsCache[SECTION_MINE] = synced
            if (selectedCollectionBySection[SECTION_MINE].isNullOrBlank()) {
                selectedCollectionBySection[SECTION_MINE] = MINE_FAVORITES_ID
            }
        } else {
            val provider = MusicProviders.of(activePlatform) ?: return@LaunchedEffect
            val cacheKey = "${provider.id}:${activeAccount.updatedAt}"
            if (playlistsCache[cacheKey].isNullOrEmpty()) {
                loadingPlaylists = true
                try {
                    val fetched = runCatching { provider.fetchFeaturedPlaylists(activeAccount) }
                        .getOrDefault(emptyList())
                    val merged = buildList {
                        if (activeAccount.isLoggedIn) {
                            add(
                                MusicPlaylist(
                                    playlistId = DAILY_RECOMMEND_ID,
                                    sourceId = provider.id,
                                    sourceName = provider.displayName,
                                    name = "每日推荐",
                                    description = "账号个性化日推",
                                ),
                            )
                        }
                        addAll(fetched)
                    }
                    playlistsCache[cacheKey] = merged
                } finally {
                    loadingPlaylists = false
                }
            }
            val list = playlistsCache[cacheKey].orEmpty()
            val curSelected = selectedCollectionBySection[activePlatform]
            if (curSelected.isNullOrBlank() || list.none { it.playlistId == curSelected }) {
                list.firstOrNull()?.let { selectedCollectionBySection[activePlatform] = it.playlistId }
            }
        }
    }

    val currentPlaylists: List<MusicPlaylist> = remember(
        activePlatform,
        activeAccount.updatedAt,
        playlistsCache.toMap(),
        favorites.size,
        history.size,
    ) {
        if (activePlatform == SECTION_MINE) {
            buildList {
                add(
                    MusicPlaylist(
                        playlistId = MINE_FAVORITES_ID,
                        sourceId = SECTION_MINE,
                        sourceName = "本地收藏",
                        name = "红心收藏",
                        description = "${favorites.size} 首",
                        trackCount = favorites.size,
                    ),
                )
                add(
                    MusicPlaylist(
                        playlistId = MINE_HISTORY_ID,
                        sourceId = SECTION_MINE,
                        sourceName = "本地历史",
                        name = "最近播放",
                        description = "${history.size} 首",
                        trackCount = history.size,
                    ),
                )
                addAll(playlistsCache[SECTION_MINE].orEmpty())
            }
        } else {
            playlistsCache["$activePlatform:${activeAccount.updatedAt}"].orEmpty()
        }
    }

    val selectedCollectionId = selectedCollectionBySection[activePlatform]
        ?: currentPlaylists.firstOrNull()?.playlistId.orEmpty()
    val selectedCollection = currentPlaylists.firstOrNull { it.playlistId == selectedCollectionId }

    val targetTrackSourceId = selectedCollection?.sourceId ?: activePlatform
    val targetTrackAccountStamp = accounts[targetTrackSourceId]?.updatedAt ?: 0L

    // 加载当前选中榜单/歌单的直出歌曲列表
    LaunchedEffect(activePlatform, selectedCollectionId, targetTrackSourceId, targetTrackAccountStamp, trackReloadTick) {
        trackLoadError = null
        if (selectedCollectionId.isBlank() ||
            selectedCollectionId == MINE_FAVORITES_ID ||
            selectedCollectionId == MINE_HISTORY_ID
        ) {
            loadingTracks = false
            return@LaunchedEffect
        }
        val provider = MusicProviders.of(targetTrackSourceId) ?: return@LaunchedEffect
        val acc = accounts[targetTrackSourceId] ?: MusicAccount(platformId = targetTrackSourceId, updatedAt = 0L)
        val trackCacheKey = "$targetTrackSourceId:$selectedCollectionId:$targetTrackAccountStamp"
        if (!tracksCache[trackCacheKey].isNullOrEmpty()) {
            loadingTracks = false
            return@LaunchedEffect
        }

        loadingTracks = true
        try {
            val loaded = runCatching {
                if (selectedCollectionId == DAILY_RECOMMEND_ID) {
                    provider.fetchDailyRecommend(acc)
                } else {
                    provider.fetchPlaylistTracks(selectedCollectionId, acc)
                }
            }.onFailure { err ->
                trackLoadError = err.message ?: "网络请求失败"
            }.getOrDefault(emptyList())
            if (loaded.isNotEmpty()) {
                tracksCache[trackCacheKey] = loaded
            }
        } finally {
            loadingTracks = false
        }
    }

    val activeTracks: List<MusicTrack> = when (selectedCollectionId) {
        MINE_FAVORITES_ID -> favorites
        MINE_HISTORY_ID -> history
        else -> tracksCache["$targetTrackSourceId:$selectedCollectionId:$targetTrackAccountStamp"].orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding(),
    ) {
        // 1. 极简和谐顶栏：标题 + 中间磨砂胶囊搜索框 + 右侧轻量图标
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "音乐",
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onBackground,
            )
            Spacer(Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.65f))
                    .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "搜索歌曲/歌手",
                                fontSize = 12.5.sp,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                if (it.isBlank()) {
                                    searchJob?.cancel()
                                    activeSearchKeyword = ""
                                    searchResults = emptyList()
                                    searching = false
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                color = scheme.onSurface,
                            ),
                            cursorBrush = SolidColor(scheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { triggerSearch() },
                                onDone = { triggerSearch() },
                                onGo = { triggerSearch() },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.Clear,
                            contentDescription = "清空",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(15.dp)
                                .clip(CircleShape)
                                .clickable {
                                    searchJob?.cancel()
                                    searchQuery = ""
                                    activeSearchKeyword = ""
                                    searchResults = emptyList()
                                    searching = false
                                },
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            val loggedInCount = accounts.values.count { it.isLoggedIn }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenAccounts),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.PersonOutline,
                    contentDescription = "账号登录",
                    tint = if (loggedInCount > 0) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenSources),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Tune,
                    contentDescription = "音源与歌词设置",
                    tint = if (customSources.any { it.enabled }) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        // 搜索结果态
        if (activeSearchKeyword.isNotEmpty()) {
            BackHandler {
                activeSearchKeyword = ""
                searchQuery = ""
                searchResults = emptyList()
            }
            val filterOptions = remember(accounts, customSources) {
                MusicSourceCoordinator.availableSearchSources()
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filterOptions, key = { it.id }) { opt ->
                    val selected = searchSourceFilter == opt.id
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) scheme.primary else scheme.surfaceVariant.copy(alpha = 0.6f))
                            .clickable {
                                searchSourceFilter = opt.id
                                triggerSearch(activeSearchKeyword, opt.id)
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = opt.name,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (searching) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                }
            } else if (searchResults.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("未找到相关歌曲", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = listBottomInset),
                ) {
                    itemsIndexed(searchResults, key = { idx, t -> "${t.uniqueKey}#$idx" }) { index, track ->
                        RefinedTrackRow(
                            index = index,
                            track = track,
                            showSourceBadge = true,
                            playing = playback.currentTrack?.uniqueKey == track.uniqueKey,
                            favorite = favorites.any { it.uniqueKey == track.uniqueKey },
                            onClick = { MusicPlayerController.playQueue(context, searchResults, index) },
                            onToggleFavorite = { MusicStore.toggleFavorite(track) },
                        )
                    }
                }
            }
            return@Column
        }

        // 2. 一级平台与我的导航条（轻盈分段胶囊 + 侧栏开关）
        val platformTabs = remember(accounts) {
            buildList {
                add("netease" to "网易云")
                add("kugou" to "酷狗")
                add("qq" to "QQ音乐")
                if (accounts["subsonic"]?.isLoggedIn == true) add("subsonic" to "私有云")
                add(SECTION_MINE to "我的")
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                platformTabs.forEach { (pid, label) ->
                    val selected = activePlatform == pid
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (selected) scheme.primaryContainer
                                else Color.Transparent,
                            )
                            .clickable { activePlatform = pid }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 一键切换左侧榜单侧边栏模式 vs 顶部下拉+胶囊模式
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (showSideRail) scheme.primaryContainer.copy(alpha = 0.7f) else Color.Transparent)
                    .clickable { showSideRail = !showSideRail },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.ViewSidebar,
                    contentDescription = "切换侧边榜单栏",
                    tint = if (showSideRail) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        // 3. 二级子层级：支持「顶部下拉菜单 + 横向快捷子标签」（默认）以及「左侧紧凑侧边栏」两种丝滑切换体验
        if (!showSideRail) {
            TopSubHierarchyBar(
                playlists = currentPlaylists,
                selectedId = selectedCollectionId,
                trackCount = activeTracks.size,
                onSelect = { id -> selectedCollectionBySection[activePlatform] = id },
                onPlayAll = {
                    if (activeTracks.isNotEmpty()) {
                        MusicPlayerController.playQueue(context, activeTracks, 0)
                    }
                },
            )
        }

        // 4. 主体内容区：可选左侧紧凑榜单栏 + 右侧直出歌曲列表
        Row(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = showSideRail,
                enter = expandHorizontally() + fadeIn(),
                exit = shrinkHorizontally() + fadeOut(),
            ) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    CompactPlaylistSideRail(
                        playlists = currentPlaylists,
                        selectedId = selectedCollectionId,
                        bottomInset = listBottomInset,
                        onSelect = { id -> selectedCollectionBySection[activePlatform] = id },
                    )
                    VerticalDivider(
                        thickness = 0.5.dp,
                        color = scheme.outlineVariant.copy(alpha = 0.55f),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (showSideRail && selectedCollection != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = selectedCollection.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (activeTracks.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(scheme.primary.copy(alpha = 0.12f))
                                    .clickable {
                                        MusicPlayerController.playQueue(context, activeTracks, 0)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, tint = scheme.primary, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("播放 (${activeTracks.size})", fontSize = 11.sp, color = scheme.primary, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }

                when {
                    (loadingPlaylists || loadingTracks) && activeTracks.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                        }
                    }
                    activeTracks.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                val hint = when {
                                    activePlatform == SECTION_MINE && selectedCollectionId == MINE_FAVORITES_ID ->
                                        "暂无红心收藏歌曲，点击歌曲右侧 ♡ 即可跨平台收藏"
                                    activePlatform == SECTION_MINE && selectedCollectionId == MINE_HISTORY_ID ->
                                        "暂无最近播放记录"
                                    trackLoadError != null -> "榜单加载失败：$trackLoadError"
                                    else -> "当前列表暂无曲目"
                                }
                                Text(
                                    text = hint,
                                    fontSize = 13.sp,
                                    color = scheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (activePlatform != SECTION_MINE && selectedCollectionId.isNotBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(scheme.primaryContainer)
                                            .clickable { trackReloadTick++ }
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text("点击重新加载", fontSize = 12.sp, color = scheme.onPrimaryContainer, fontWeight = FontWeight.Medium)
                                    }
                                }
                                if (activePlatform == SECTION_MINE && accounts.values.none { it.isLoggedIn }) {
                                    Spacer(Modifier.height(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(scheme.primaryContainer)
                                            .clickable(onClick = onOpenAccounts)
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                    ) {
                                        Text("登录官方账号同步歌单", fontSize = 12.sp, color = scheme.onPrimaryContainer, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = if (showSideRail) 6.dp else 12.dp,
                                end = 12.dp,
                                top = 2.dp,
                                bottom = listBottomInset,
                            ),
                        ) {
                            itemsIndexed(activeTracks, key = { idx, t -> "${t.uniqueKey}#$idx" }) { index, track ->
                                RefinedTrackRow(
                                    index = index,
                                    track = track,
                                    showSourceBadge = activePlatform == SECTION_MINE,
                                    compact = showSideRail,
                                    playing = playback.currentTrack?.uniqueKey == track.uniqueKey,
                                    favorite = favorites.any { it.uniqueKey == track.uniqueKey },
                                    onClick = { MusicPlayerController.playQueue(context, activeTracks, index) },
                                    onToggleFavorite = { MusicStore.toggleFavorite(track) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopSubHierarchyBar(
    playlists: List<MusicPlaylist>,
    selectedId: String,
    trackCount: Int,
    onSelect: (String) -> Unit,
    onPlayAll: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var dropdownExpanded by remember { mutableStateOf(false) }
    val current = playlists.firstOrNull { it.playlistId == selectedId }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 榜单/歌单下拉选择器
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.surfaceVariant.copy(alpha = 0.65f))
                        .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .clickable { if (playlists.isNotEmpty()) dropdownExpanded = true }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!current?.coverUrl.isNullOrBlank()) {
                        TrackArtwork(
                            coverUrl = current?.coverUrl.orEmpty(),
                            modifier = Modifier
                                .size(16.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = current?.name ?: "选择榜单",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 128.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "展开榜单菜单",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                    modifier = Modifier
                        .widthIn(min = 210.dp, max = 280.dp)
                        .heightIn(max = 360.dp),
                ) {
                    playlists.forEach { pl ->
                        val active = pl.playlistId == selectedId
                        DropdownMenuItem(
                            leadingIcon = if (pl.coverUrl.isNotBlank()) {
                                {
                                    TrackArtwork(
                                        coverUrl = pl.coverUrl,
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(RoundedCornerShape(6.dp)),
                                    )
                                }
                            } else null,
                            text = {
                                Column {
                                    Text(
                                        text = pl.name,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) scheme.primary else scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (pl.description.isNotBlank()) {
                                        Text(
                                            text = pl.description,
                                            fontSize = 11.sp,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            onClick = {
                                dropdownExpanded = false
                                onSelect(pl.playlistId)
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            // 横向快捷切换胶囊（常用前排榜单直接点按切换）
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(playlists.take(10), key = { it.playlistId }) { pl ->
                    val selected = pl.playlistId == selectedId
                    if (!selected) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(scheme.surface)
                                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                                .clickable { onSelect(pl.playlistId) }
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = pl.name,
                                fontSize = 11.5.sp,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 92.dp),
                            )
                        }
                    }
                }
            }

            if (trackCount > 0) {
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(scheme.primary.copy(alpha = 0.12f))
                        .clickable(onClick = onPlayAll)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "播放全部",
                        tint = scheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        text = "$trackCount",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactPlaylistSideRail(
    playlists: List<MusicPlaylist>,
    selectedId: String,
    bottomInset: Dp,
    onSelect: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier
            .width(92.dp)
            .fillMaxHeight()
            .background(scheme.surface.copy(alpha = 0.55f)),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomInset, start = 6.dp, end = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(playlists, key = { it.playlistId }) { pl ->
            val selected = pl.playlistId == selectedId
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) scheme.primaryContainer else Color.Transparent)
                    .clickable { onSelect(pl.playlistId) }
                    .padding(horizontal = 8.dp, vertical = 9.dp),
            ) {
                Text(
                    text = pl.name,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RefinedTrackRow(
    index: Int,
    track: MusicTrack,
    playing: Boolean,
    favorite: Boolean,
    showSourceBadge: Boolean = false,
    compact: Boolean = false,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (playing) scheme.primary.copy(alpha = 0.08f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 序号 / 正在播放律动指示
        Box(
            modifier = Modifier.width(if (compact) 22.dp else 26.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (playing) {
                Icon(
                    Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(15.dp),
                )
            } else {
                val rankColor = if (index < 3) scheme.primary else scheme.outline
                Text(
                    text = "%02d".format(index + 1),
                    fontSize = 11.5.sp,
                    fontWeight = if (index < 3) FontWeight.SemiBold else FontWeight.Normal,
                    color = rankColor,
                )
            }
        }

        Spacer(Modifier.width(6.dp))

        TrackArtwork(
            coverUrl = track.coverUrl,
            modifier = Modifier
                .size(if (compact) 38.dp else 42.dp)
                .clip(RoundedCornerShape(9.dp)),
        )

        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.title,
                    fontSize = 14.sp,
                    fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (playing) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (track.vip) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "VIP",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFFD97706),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFFD97706).copy(alpha = 0.12f))
                            .padding(horizontal = 4.dp, vertical = 0.5.dp),
                    )
                }
            }
            Spacer(Modifier.height(1.dp))
            val meta = buildString {
                if (showSourceBadge) append("${track.sourceName} · ")
                append(track.subtitleText)
            }
            Text(
                text = meta,
                fontSize = 11.5.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!compact && track.durationMs > 0L) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = formatTimeMs(track.durationMs),
                fontSize = 11.sp,
                color = scheme.outline,
            )
        }

        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onToggleFavorite),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = "收藏",
                tint = if (favorite) Color(0xFFEF4444) else scheme.outline.copy(alpha = 0.75f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
