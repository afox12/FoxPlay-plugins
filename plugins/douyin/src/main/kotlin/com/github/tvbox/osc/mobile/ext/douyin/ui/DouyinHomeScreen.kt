package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.engine.ShortVideoSourceImporter
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortVideoSlotHolder
import com.github.tvbox.osc.mobile.ext.douyin.provider.ChannelFeedSession
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import com.github.tvbox.osc.mobile.ui.theme.SystemBarIconClaim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 抖音刷视频主页（严格壳源分离）：
 * - 未导入源时呈现清爽自适应引导页（链接导入 / 剪贴板导入 / 本地文件 / 源管理）
 * - 已启用源时直接进入全屏沉浸上下滑刷视频流，支持频道秒切、切 Tab 0ms 原位恢复、无限下拉续流
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DouyinHomeScreen(
    bottomPadding: Dp,
    onOpenSearch: (initialQuery: String) -> Unit,
    onOpenSources: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) { DouyinStore.init(context) }

    val allSources by DouyinStore.sources.collectAsStateWithLifecycle()
    val enabledSources = remember(allSources) { allSources.filter { it.enabled } }
    val channelsMap by DouyinFeedCoordinator.channelsBySource.collectAsStateWithLifecycle()
    val feedSessions by DouyinFeedCoordinator.feedSessions.collectAsStateWithLifecycle()
    val secondaryQueue by DouyinFeedCoordinator.secondaryQueue.collectAsStateWithLifecycle()

    // 空壳导入辅助状态
    var showUrlImportDialog by remember { mutableStateOf(false) }
    var importUrlInput by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val text = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }
                    val parsed = ShortVideoSourceImporter.parseImportedSources(text)
                    if (parsed.isEmpty()) error("未解析到有效的短视频源")
                    val count = DouyinStore.upsertSources(parsed)
                    parsed.forEach { DouyinFeedCoordinator.invalidateSourceCaches(it.id) }
                    Toast.makeText(context, "成功导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    if (enabledSources.isEmpty()) {
        // 纯净空壳态：跟随宿主浅色/深色主题
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.background)
                .padding(bottom = bottomPadding, start = 24.dp, end = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.surfaceContainerLow)
                    .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(DouyinRed.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SmartDisplay,
                        contentDescription = null,
                        tint = DouyinRed,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (allSources.isEmpty()) "尚未导入短视频源" else "已导入的短视频源均已停用",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "本模块严格遵循壳源分离，内置 0 第三方站点。请导入抖音等 JS/JSON 短视频源后即可开始沉浸上下滑刷视频。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(onClick = { showUrlImportDialog = true }) {
                        Icon(Icons.Rounded.AddLink, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("链接导入")
                    }
                    OutlinedButton(onClick = { filePicker.launch("*/*") }) {
                        Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("本地文件")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                            if (clip.isEmpty()) {
                                Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                            } else if (clip.startsWith("http://") || clip.startsWith("https://")) {
                                importUrlInput = clip
                                showUrlImportDialog = true
                            } else {
                                val parsed = ShortVideoSourceImporter.parseImportedSources(clip)
                                if (parsed.isEmpty()) {
                                    Toast.makeText(context, "剪贴板内容未识别为有效短视频源", Toast.LENGTH_SHORT).show()
                                } else {
                                    val count = DouyinStore.upsertSources(parsed)
                                    Toast.makeText(context, "已从剪贴板导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("剪贴板导入")
                    }
                    TextButton(onClick = onOpenSources) {
                        Icon(Icons.Rounded.Tune, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("源与账号管理")
                    }
                }
            }
        }

        if (showUrlImportDialog) {
            AlertDialog(
                onDismissRequest = { if (!importing) showUrlImportDialog = false },
                title = { Text("从链接导入短视频源") },
                text = {
                    OutlinedTextField(
                        value = importUrlInput,
                        onValueChange = { importUrlInput = it },
                        label = { Text("源 JSON / JS 订阅直链") },
                        placeholder = { Text("https://.../foxplay_douyin_sources.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    Button(
                        enabled = !importing && importUrlInput.trim().startsWith("http"),
                        onClick = {
                            val target = importUrlInput.trim()
                            importing = true
                            scope.launch {
                                runCatching {
                                    val raw = withContext(Dispatchers.IO) { DouyinHttp.get(target) }
                                    val parsed = ShortVideoSourceImporter.parseImportedSources(raw, importUrl = target)
                                    if (parsed.isEmpty()) error("链接内容未解析到可用短视频源")
                                    DouyinStore.upsertSources(parsed)
                                }.onSuccess { count ->
                                    importing = false
                                    showUrlImportDialog = false
                                    Toast.makeText(context, "成功导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    importing = false
                                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    ) {
                        Text(if (importing) "导入中..." else "导入")
                    }
                },
                dismissButton = {
                    TextButton(enabled = !importing, onClick = { showUrlImportDialog = false }) {
                        Text("取消")
                    }
                },
            )
        }
        return
    }

    // 沉浸暗色视频流：强制顶部状态栏白色图标，即使宿主当前是浅色主题也清晰可读
    SystemBarIconClaim(lightIcons = true)

    var activeSourceId by rememberSaveable { mutableStateOf(DouyinFeedCoordinator.savedSourceId) }
    val activeSource: ShortVideoSource = remember(enabledSources, activeSourceId) {
        enabledSources.firstOrNull { it.id == activeSourceId } ?: enabledSources.first()
    }
    LaunchedEffect(activeSource.id) {
        if (activeSourceId != activeSource.id) {
            activeSourceId = activeSource.id
        }
        DouyinFeedCoordinator.savedSourceId = activeSource.id
        DouyinFeedCoordinator.ensureChannelsLoaded(context, activeSource)
    }

    val channels = remember(channelsMap, activeSource.id) {
        channelsMap[activeSource.id]?.takeIf { it.isNotEmpty() } ?: DouyinFeedCoordinator.defaultChannels()
    }
    var activeChannelId by rememberSaveable { mutableStateOf(DouyinFeedCoordinator.savedChannelId) }
    LaunchedEffect(channels, activeChannelId) {
        if (channels.none { it.id == activeChannelId }) {
            activeChannelId = channels.first().id
        }
        DouyinFeedCoordinator.savedChannelId = activeChannelId
    }

    val sessionKey = DouyinFeedCoordinator.sessionKey(activeSource.id, activeChannelId)
    val session = feedSessions[sessionKey] ?: ChannelFeedSession(activeSource.id, activeChannelId)

    LaunchedEffect(activeSource.id, activeChannelId) {
        DouyinFeedCoordinator.loadOrRefreshChannelFeed(
            context = context,
            source = activeSource,
            channelId = activeChannelId,
            forceRefresh = false,
        )
    }

    // 响应式续流守护：不仅在切页回调时检查，当处于末尾附近且上一批刚合并完或偶发失败恢复时也自动续拉下一批
    LaunchedEffect(activeSource.id, activeChannelId, session.currentIndex, session.items.size, session.loadingMore) {
        if (session.items.isNotEmpty() && !session.loading && !session.loadingMore && session.hasMore) {
            if (session.currentIndex >= (session.items.size - 5).coerceAtLeast(1)) {
                DouyinFeedCoordinator.loadMoreChannelFeedIfNeeded(
                    context = context,
                    source = activeSource,
                    channelId = activeChannelId,
                    visibleIndex = session.currentIndex,
                    prefetchThreshold = 5,
                )
            }
        }
    }

    var cleanMode by rememberSaveable { mutableStateOf(false) }
    var showSourceDropdown by remember { mutableStateOf(false) }
    var showChannelDropdown by remember { mutableStateOf(false) }

    var commentTarget by remember { mutableStateOf<ShortVideoItem?>(null) }
    var authorTarget by remember { mutableStateOf<ShortVideoAuthor?>(null) }
    var moreTarget by remember { mutableStateOf<Pair<ShortVideoItem, ShortVideoSlotHolder?>?>(null) }
    var showMyLibrary by remember { mutableStateOf(false) }

    // 二级视频流或作者主页盖在上方时自动暂停主推荐流，评论抽屉打开时允许原视频继续播放（还原真实抖音体验）
    val homeFeedActive = secondaryQueue == null && authorTarget == null && !showMyLibrary

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        when {
            session.loading && session.items.isEmpty() -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = DouyinRed, strokeWidth = 2.8.dp, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "正在连接 ${activeSource.name}...",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                    )
                }
            }

            session.items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = session.error.ifBlank { "当前频道暂无内容" },
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                DouyinFeedCoordinator.loadOrRefreshChannelFeed(
                                    context = context,
                                    source = activeSource,
                                    channelId = activeChannelId,
                                    forceRefresh = true,
                                )
                            },
                        ) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新重试")
                        }
                        OutlinedButton(onClick = onOpenSources) {
                            Text("账号/源管理", color = Color.White)
                        }
                    }
                }
            }

            else -> {
                androidx.compose.runtime.key(sessionKey) {
                    ShortVideoFeedPager(
                        items = session.items,
                        initialIndex = session.currentIndex,
                        feedActive = homeFeedActive,
                        bottomClearance = bottomPadding,
                        cleanMode = cleanMode,
                        onToggleCleanMode = { cleanMode = !cleanMode },
                        onPageChanged = { pageIdx ->
                            DouyinFeedCoordinator.updateCurrentFeedIndex(activeSource.id, activeChannelId, pageIdx)
                            DouyinFeedCoordinator.loadMoreChannelFeedIfNeeded(
                                context = context,
                                source = activeSource,
                                channelId = activeChannelId,
                                visibleIndex = pageIdx,
                            )
                        },
                        onOpenComments = { commentTarget = it },
                        onOpenAuthor = { authorTarget = it },
                        onOpenMore = { item, slot -> moreTarget = item to slot },
                        onClickHashtag = { tag -> onOpenSearch(tag) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        // 顶部沉浸透明频道导航栏（清屏模式下自动隐藏）
        if (!cleanMode) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.62f), Color.Transparent),
                        ),
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 多源切换胶囊（仅在启用 >1 个短视频源时才出现，单源 0 冗余）
                    if (enabledSources.size > 1) {
                        Box {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .clickable { showSourceDropdown = true }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = activeSource.name,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showSourceDropdown,
                                onDismissRequest = { showSourceDropdown = false },
                            ) {
                                enabledSources.forEach { src ->
                                    DropdownMenuItem(
                                        text = { Text(src.name) },
                                        onClick = {
                                            showSourceDropdown = false
                                            activeSourceId = src.id
                                            DouyinFeedCoordinator.savedSourceId = src.id
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                    }

                    // 横向频道标签（推荐 · 精选 · 知识 · 游戏 · 关注...）
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        channels.forEach { ch ->
                            val selected = ch.id == activeChannelId
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clickable {
                                        if (selected) {
                                            // 再次点击当前频道直接刷新换一批新视频
                                            DouyinFeedCoordinator.loadOrRefreshChannelFeed(
                                                context = context,
                                                source = activeSource,
                                                channelId = ch.id,
                                                forceRefresh = true,
                                            )
                                        } else {
                                            activeChannelId = ch.id
                                            DouyinFeedCoordinator.savedChannelId = ch.id
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                Text(
                                    text = ch.title,
                                    color = if (selected) Color.White else Color.White.copy(alpha = 0.62f),
                                    fontSize = if (selected) 16.sp else 14.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    modifier = Modifier
                                        .width(18.dp)
                                        .height(2.2.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) Color.White else Color.Transparent),
                                )
                            }
                        }
                    }

                    if (channels.size > 4) {
                        Box {
                            TopGlassIconButton(
                                icon = Icons.Rounded.ArrowDropDown,
                                contentDesc = "全部频道",
                                onClick = { showChannelDropdown = true },
                            )
                            DropdownMenu(
                                expanded = showChannelDropdown,
                                onDismissRequest = { showChannelDropdown = false },
                            ) {
                                channels.forEach { ch ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = ch.title,
                                                fontWeight = if (ch.id == activeChannelId) FontWeight.Bold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            showChannelDropdown = false
                                            activeChannelId = ch.id
                                            DouyinFeedCoordinator.savedChannelId = ch.id
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                    }

                    // 换一批刷新、热榜/搜索、我的喜欢/收藏、源管理
                    TopGlassIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDesc = "换一批",
                        onClick = {
                            DouyinFeedCoordinator.loadOrRefreshChannelFeed(
                                context = context,
                                source = activeSource,
                                channelId = activeChannelId,
                                forceRefresh = true,
                            )
                        },
                    )
                    Spacer(Modifier.width(4.dp))
                    TopGlassIconButton(
                        icon = Icons.Rounded.Search,
                        contentDesc = "搜索与热榜",
                        onClick = { onOpenSearch("") },
                    )
                    Spacer(Modifier.width(4.dp))
                    TopGlassIconButton(
                        icon = Icons.Rounded.FavoriteBorder,
                        contentDesc = "我的喜欢与历史",
                        onClick = { showMyLibrary = true },
                    )
                    Spacer(Modifier.width(4.dp))
                    TopGlassIconButton(
                        icon = Icons.Rounded.Tune,
                        contentDesc = "源与登录设置",
                        onClick = onOpenSources,
                    )
                }
            }
        }
    }

    // 弹层：评论区 / 作者主页 / 我的短视频库 / 更多播放与下载
    commentTarget?.let { target ->
        DouyinCommentsSheet(
            item = target,
            onDismiss = { commentTarget = null },
        )
    }

    authorTarget?.let { author ->
        DouyinAuthorProfileSheet(
            initialAuthor = author,
            onDismiss = { authorTarget = null },
            onPlayAuthorQueue = { queue ->
                authorTarget = null
                DouyinFeedCoordinator.openSecondaryQueue(queue)
            },
        )
    }

    if (showMyLibrary) {
        DouyinMyLibrarySheet(
            onDismiss = { showMyLibrary = false },
            onOpenQueue = { queue -> DouyinFeedCoordinator.openSecondaryQueue(queue) },
            onOpenAuthor = { author -> authorTarget = author },
        )
    }

    moreTarget?.let { (item, slot) ->
        DouyinMoreOptionsSheet(
            item = item,
            slot = slot,
            cleanMode = cleanMode,
            onToggleCleanMode = { cleanMode = !cleanMode },
            onDismiss = { moreTarget = null },
        )
    }
}

@Composable
private fun TopGlassIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(33.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}
