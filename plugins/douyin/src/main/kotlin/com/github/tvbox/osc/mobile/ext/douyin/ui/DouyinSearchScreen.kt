package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.model.SecondaryFeedQueue
import com.github.tvbox.osc.mobile.ext.douyin.model.formatCompactCount
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import kotlinx.coroutines.launch

/**
 * 抖音热榜、8 路流式并发视频搜索与分享口令直达解析页：
 * - 顶栏 36dp 紧凑搜索框 + 「口令直达」一键解析分享文本（如 v.douyin.com 短链）
 * - 默认展示实时抖音热搜榜（带爆/热/新标签与热度值），点击任一热榜词直接流式检索对应视频
 * - 全局会话保持：返回或切页后 0ms 原位恢复搜索列表与滚动位置，绝不重复发起搜索
 */
@Composable
fun DouyinSearchScreen(
    initialQuery: String = "",
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    val sources by DouyinStore.sources.collectAsStateWithLifecycle()
    val enabledSources = remember(sources) { sources.filter { it.enabled } }
    val searchSession by DouyinFeedCoordinator.searchSession.collectAsStateWithLifecycle()
    val hotMap by DouyinFeedCoordinator.hotTopicsBySource.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf(initialQuery.ifBlank { searchSession.query }) }
    var resolvingShare by remember { mutableStateOf(false) }
    var loadingHot by remember { mutableStateOf(false) }

    val primarySource = remember(enabledSources) {
        enabledSources.firstOrNull { it.id == DouyinFeedCoordinator.savedSourceId } ?: enabledSources.firstOrNull()
    }
    val hotTopics = remember(hotMap, primarySource?.id) {
        primarySource?.let { hotMap[it.id] }.orEmpty()
    }

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) {
            input = initialQuery
            DouyinFeedCoordinator.startStreamingSearch(context, initialQuery, forceRestart = false)
        }
    }

    LaunchedEffect(primarySource?.id) {
        val src = primarySource ?: return@LaunchedEffect
        if (hotTopics.isEmpty()) {
            loadingHot = true
            DouyinFeedCoordinator.fetchHotTopics(context, src, forceRefresh = false)
            loadingHot = false
        }
    }

    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = searchSession.scrollIndex,
        initialFirstVisibleItemScrollOffset = searchSession.scrollOffset,
    )
    DisposableEffect(gridState) {
        onDispose {
            DouyinFeedCoordinator.updateSearchScroll(
                gridState.firstVisibleItemIndex,
                gridState.firstVisibleItemScrollOffset,
            )
        }
    }

    fun submitInput(raw: String, force: Boolean = false) {
        val text = raw.trim()
        if (text.isEmpty()) return
        focusManager.clearFocus()
        // 若输入包含 http 分享短链或纯 19 位作品 ID，自动走口令直达解析
        if (text.contains("http://") || text.contains("https://") || text.matches(Regex("\\d{18,21}"))) {
            resolvingShare = true
            scope.launch {
                val resolved = DouyinFeedCoordinator.resolveSharedVideo(context, text, primarySource?.id.orEmpty())
                resolvingShare = false
                if (resolved != null) {
                    DouyinFeedCoordinator.openSecondaryQueue(
                        SecondaryFeedQueue(
                            title = "口令直达 · @${resolved.author.name}",
                            items = listOf(resolved),
                            initialIndex = 0,
                        ),
                    )
                } else {
                    Toast.makeText(context, "未解析到直达视频，已转为关键词搜索", Toast.LENGTH_SHORT).show()
                    DouyinFeedCoordinator.startStreamingSearch(context, text, forceRestart = true)
                }
            }
        } else {
            DouyinFeedCoordinator.startStreamingSearch(context, text, forceRestart = force)
        }
    }

    val filteredItems = remember(searchSession.items, searchSession.sourceFilterId) {
        if (searchSession.sourceFilterId.isBlank()) {
            searchSession.items
        } else {
            searchSession.items.filter { it.sourceId == searchSession.sourceFilterId }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 紧凑顶栏：返回 + 36dp 搜索胶囊 + 搜索/停止 + 口令解析
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            CompactDouyinSearchBar(
                value = input,
                onValueChange = { input = it },
                onSearch = { submitInput(input) },
                onClear = { input = "" },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            if (searchSession.searching) {
                TextButton(onClick = { DouyinFeedCoordinator.stopSearch() }) {
                    Text("停止", fontSize = 13.sp)
                }
            } else {
                TextButton(
                    enabled = input.isNotBlank() && !resolvingShare,
                    onClick = { submitInput(input, force = input.trim() == searchSession.query) },
                ) {
                    Text("搜索", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            IconButton(
                enabled = !resolvingShare,
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                    val candidate = if (input.contains("http") || input.matches(Regex("\\d{18,21}"))) input else clip
                    if (candidate.isBlank()) {
                        Toast.makeText(context, "请先复制抖音分享链接或口令", Toast.LENGTH_SHORT).show()
                    } else {
                        input = candidate
                        submitInput(candidate)
                    }
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Icons.Rounded.Link, contentDescription = "粘贴口令直达", tint = scheme.primary)
            }
        }

        if (searchSession.searching || resolvingShare) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        val showHotView = input.isBlank() && searchSession.items.isEmpty()
        if (showHotView) {
            // 实时热榜视图
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.LocalFireDepartment, null, tint = DouyinRed, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${primarySource?.name ?: "短视频"}实时热榜",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    enabled = !loadingHot && primarySource != null,
                    onClick = {
                        val src = primarySource ?: return@IconButton
                        scope.launch {
                            loadingHot = true
                            DouyinFeedCoordinator.fetchHotTopics(context, src, forceRefresh = true)
                            loadingHot = false
                        }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新热榜", modifier = Modifier.size(18.dp))
                }
            }

            if (loadingHot && hotTopics.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                }
            } else if (hotTopics.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("输入关键词搜索短视频，或点击右上角链条图标解析分享口令", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(hotTopics, key = { idx, t -> "${t.id}_$idx" }) { index, topic ->
                        val rank = if (topic.position > 0) topic.position else index + 1
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    input = topic.word
                                    DouyinFeedCoordinator.startStreamingSearch(context, topic.word, forceRestart = true)
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = rank.toString(),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = when (rank) {
                                    1 -> DouyinRed
                                    2 -> Color(0xFFFF6B00)
                                    3 -> DouyinGold
                                    else -> scheme.onSurfaceVariant
                                },
                                modifier = Modifier.width(28.dp),
                            )
                            Text(
                                text = topic.word,
                                fontSize = 14.sp,
                                fontWeight = if (rank <= 3) FontWeight.SemiBold else FontWeight.Normal,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (topic.label.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                val badgeColor = when (topic.label) {
                                    "爆" -> Color(0xFFD90429)
                                    "热" -> DouyinRed
                                    "新" -> Color(0xFF10B981)
                                    else -> scheme.primary
                                }
                                Text(
                                    text = topic.label,
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(badgeColor)
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                            if (topic.hotValue > 0L) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = formatCompactCount(topic.hotValue),
                                    color = scheme.onSurfaceVariant,
                                    fontSize = 11.5.sp,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // 搜索排序 & 来源筛选栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sorts = listOf("general" to "综合排序", "most_liked" to "最多点赞", "latest" to "最新发布")
                sorts.forEach { (code, label) ->
                    DouyinFilterPill(
                        label = label,
                        selected = searchSession.sortMode == code,
                        onClick = {
                            if (searchSession.query.isNotBlank() && searchSession.sortMode != code) {
                                DouyinFeedCoordinator.startStreamingSearch(
                                    context = context,
                                    keyword = searchSession.query,
                                    sortMode = code,
                                    forceRestart = true,
                                )
                            }
                        },
                    )
                }

                if (enabledSources.size > 1) {
                    DouyinFilterPill(
                        label = "全部源 (${searchSession.items.size})",
                        selected = searchSession.sourceFilterId.isEmpty(),
                        onClick = { DouyinFeedCoordinator.updateSearchSourceFilter("") },
                    )
                    enabledSources.forEach { src ->
                        val cnt = searchSession.items.count { it.sourceId == src.id }
                        DouyinFilterPill(
                            label = "${src.name} ($cnt)",
                            selected = searchSession.sourceFilterId == src.id,
                            onClick = { DouyinFeedCoordinator.updateSearchSourceFilter(src.id) },
                        )
                    }
                }

                if (hotTopics.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = { input = "" },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp),
                    ) {
                        Text("看热榜", fontSize = 11.5.sp)
                    }
                }
            }

            if (filteredItems.isEmpty() && !searchSession.searching) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = searchSession.error.ifBlank { "暂无匹配的短视频结果" },
                        color = scheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 152.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(filteredItems, key = { _, it -> it.uniqueKey }) { idx, video ->
                        DouyinVideoGridCard(
                            item = video,
                            onClick = {
                                val singleSrc = DouyinStore.sourceOf(video.sourceId)
                                val qWord = searchSession.query
                                val sMode = searchSession.sortMode
                                DouyinFeedCoordinator.openSecondaryQueue(
                                    SecondaryFeedQueue(
                                        title = "搜索：$qWord",
                                        items = filteredItems,
                                        initialIndex = idx,
                                        cursor = filteredItems.size.toString(),
                                        hasMore = singleSrc != null,
                                        loadMoreLoader = if (singleSrc != null) {
                                            { nextCur ->
                                                DouyinFeedCoordinator.searchMoreSingleSource(
                                                    context = context,
                                                    source = singleSrc,
                                                    keyword = qWord,
                                                    cursor = nextCur,
                                                    sortMode = sMode,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
