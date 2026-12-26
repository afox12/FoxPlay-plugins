package com.github.tvbox.osc.mobile.ext.manga.ui

import android.widget.Toast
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.manga.model.MangaAlternativeMatch
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaSourceCoordinator
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import kotlinx.coroutines.launch

/**
 * 漫画详情、选话、分卷区间快筛、离线缓存与跨源切换面板
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MangaDetailSheet(
    initialBook: MangaBook,
    onDismiss: () -> Unit,
    onStartReading: (MangaBook) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val shelfBooks by MangaStore.bookshelf.collectAsStateWithLifecycle()
    val shelfMatch = shelfBooks.firstOrNull { it.mangaKey == initialBook.mangaKey }

    var book by remember(initialBook.mangaKey) { mutableStateOf(shelfMatch ?: initialBook) }
    var chapters by remember(initialBook.mangaKey) { mutableStateOf<List<MangaChapter>>(emptyList()) }
    var loadingToc by remember(initialBook.mangaKey) { mutableStateOf(true) }
    var errorMsg by remember(initialBook.mangaKey) { mutableStateOf("") }
    var expandIntro by remember { mutableStateOf(false) }

    var reverseOrder by remember { mutableStateOf(false) }
    var rangeChunkIdx by remember { mutableIntStateOf(-1) } // -1 means All
    var chapterFilterQuery by remember { mutableStateOf("") }

    var showSwitchSourcePanel by remember { mutableStateOf(false) }
    var searchingAlts by remember { mutableStateOf(false) }
    var altMatches by remember { mutableStateOf<List<MangaAlternativeMatch>>(emptyList()) }

    var showCacheOptions by remember { mutableStateOf(false) }

    LaunchedEffect(book.mangaKey) {
        loadingToc = true
        errorMsg = ""
        runCatching {
            MangaSourceCoordinator.loadDetailAndChapters(context, book)
        }.onSuccess { (updated, chs) ->
            val currentShelf = MangaStore.findInBookshelf(updated.mangaKey)
            book = if (currentShelf != null) {
                updated.copy(
                    inBookshelf = true,
                    pinned = currentShelf.pinned,
                    lastReadChapterIndex = currentShelf.lastReadChapterIndex,
                    lastReadChapterTitle = currentShelf.lastReadChapterTitle,
                    lastReadPageIndex = currentShelf.lastReadPageIndex,
                    lastReadAt = currentShelf.lastReadAt,
                )
            } else {
                updated
            }
            chapters = chs
            loadingToc = false
        }.onFailure { err ->
            errorMsg = err.message ?: "加载漫画目录失败"
            loadingToc = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = adaptiveSheetHeight(0.86f))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            // Header: Cover + Meta
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                MangaCoverImage(
                    title = book.title,
                    author = book.author,
                    coverUrl = book.coverUrl,
                    coverHeaders = book.coverHeaders,
                    modifier = Modifier
                        .width(86.dp)
                        .height(118.dp),
                    cornerRadius = 10.dp,
                )
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = book.title,
                        color = scheme.onSurface,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val authorLine = buildList {
                        if (book.author.isNotBlank()) add(book.author)
                        if (book.region.isNotBlank()) add(book.region)
                        if (book.status.isNotBlank()) add(book.status)
                    }.joinToString(" · ")
                    if (authorLine.isNotEmpty()) {
                        Text(
                            text = authorLine,
                            color = scheme.onSurfaceVariant,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (book.category.isNotBlank()) {
                        Text(
                            text = book.category,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MangaTagPill(text = book.sourceName, accent = scheme.primary)
                        if (chapters.isNotEmpty()) {
                            MangaTagPill(text = "共 ${chapters.size} 话", accent = Color(0xFF8B5CF6))
                        }
                    }
                }
            }

            if (book.intro.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = book.intro.trim(),
                    color = scheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    maxLines = if (expandIntro) 10 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandIntro = !expandIntro },
                )
            }

            Spacer(Modifier.height(12.dp))

            // Primary Action Row
            val inShelf = shelfMatch != null
            val resumeIdx = (shelfMatch?.lastReadChapterIndex ?: book.lastReadChapterIndex)
                .coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        val targetBook = (shelfMatch ?: book).copy(
                            totalChapters = chapters.size.takeIf { it > 0 } ?: book.totalChapters,
                        )
                        onStartReading(targetBook)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    val btnLabel = if ((shelfMatch?.lastReadAt ?: book.lastReadAt) > 0L && chapters.isNotEmpty()) {
                        "续读 第${resumeIdx + 1}话"
                    } else {
                        "立即阅读"
                    }
                    Text(btnLabel, fontSize = 13.5.sp, maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        if (inShelf) {
                            MangaStore.removeFromBookshelf(book.mangaKey)
                            Toast.makeText(context, "已移出漫架", Toast.LENGTH_SHORT).show()
                        } else {
                            MangaStore.upsertBookshelf(
                                book.copy(
                                    inBookshelf = true,
                                    totalChapters = chapters.size.takeIf { it > 0 } ?: book.totalChapters,
                                    latestChapterTitle = chapters.lastOrNull()?.title ?: book.latestChapterTitle,
                                ),
                            )
                            Toast.makeText(context, "已加入漫架", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (inShelf) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (inShelf) "已收藏" else "加漫架", fontSize = 13.sp)
                }
            }

            // Secondary Quick Tools Row (Pin / Offline Cache / Switch Source / Remove)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (inShelf) {
                    TextButton(onClick = { MangaStore.togglePinned(book.mangaKey) }) {
                        Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(if (shelfMatch?.pinned == true) "取消置顶" else "置顶", fontSize = 12.sp)
                    }
                }
                if (chapters.isNotEmpty()) {
                    TextButton(onClick = { showCacheOptions = !showCacheOptions }) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("离线缓存", fontSize = 12.sp)
                    }
                }
                TextButton(
                    onClick = {
                        showSwitchSourcePanel = !showSwitchSourcePanel
                        if (showSwitchSourcePanel && altMatches.isEmpty() && !searchingAlts) {
                            searchingAlts = true
                            scope.launch {
                                val curTitle = chapters.getOrNull(resumeIdx)?.title.orEmpty()
                                altMatches = runCatching {
                                    MangaSourceCoordinator.findAlternativeSources(context, book, resumeIdx, curTitle)
                                }.getOrDefault(emptyList())
                                searchingAlts = false
                            }
                        }
                    },
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("换图源", fontSize = 12.sp)
                }
                if (inShelf) {
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            MangaStore.removeFromBookshelf(book.mangaKey)
                            onDismiss()
                        },
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = scheme.error,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("移除", color = scheme.error, fontSize = 12.sp)
                    }
                }
            }

            if (showCacheOptions && chapters.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.onSurface.copy(alpha = 0.05f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("缓存原图：", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                    listOf("后 5 话" to 5, "后 20 话" to 20, "全部话次" to chapters.size).forEach { (label, count) ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.14f))
                                .clickable {
                                    val sub = chapters.drop(resumeIdx).take(count)
                                    MangaSourceCoordinator.startBatchDownload(context, book, sub)
                                    showCacheOptions = false
                                    Toast.makeText(context, "已开始后台缓存 ${sub.size} 话高清原图", Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(label, fontSize = 11.5.sp, color = scheme.primary, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            if (showSwitchSourcePanel) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.onSurface.copy(alpha = 0.045f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("可用替代图源", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    if (searchingAlts) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在并发匹配同名漫画与话次...", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                        }
                    } else if (altMatches.isEmpty()) {
                        Text("暂无其它可用同名图源（可在「漫画与图源」导入更多图源）", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                    } else {
                        altMatches.forEach { alt ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        val switched = alt.book.copy(
                                            lastReadChapterIndex = alt.matchedChapterIndex,
                                            lastReadChapterTitle = alt.chapters.getOrNull(alt.matchedChapterIndex)?.title.orEmpty(),
                                            lastReadPageIndex = 0,
                                        )
                                        if (inShelf) {
                                            MangaStore.replaceBookshelfSource(book.mangaKey, switched)
                                        }
                                        book = switched
                                        chapters = alt.chapters
                                        showSwitchSourcePanel = false
                                        Toast.makeText(context, "已切换至 ${alt.source.name}", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(alt.source.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                                    Text(
                                        "共 ${alt.chapters.size} 话 · 最新：${alt.chapters.lastOrNull()?.title.orEmpty()}",
                                        fontSize = 11.sp,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                MangaTagPill(text = "${alt.latencyMs}ms", accent = Color(0xFF10B981))
                            }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = scheme.onSurface.copy(alpha = 0.08f))

            // Chapter Toolbar: Title + Search + Range Chunks + Sort
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (chapters.isNotEmpty()) "话次目录 (${chapters.size})" else "话次目录",
                    color = scheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                CompactMangaSearchBar(
                    query = chapterFilterQuery,
                    onQueryChange = { chapterFilterQuery = it },
                    onSearch = {},
                    placeholder = "筛话次",
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = 0.06f))
                        .clickable { reverseOrder = !reverseOrder }
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(14.dp), tint = scheme.onSurfaceVariant)
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = if (reverseOrder) "倒序" else "正序",
                        fontSize = 11.5.sp,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            // 50-chapter range pills for long series
            if (chapters.size > 60 && chapterFilterQuery.isBlank()) {
                val chunkSize = 50
                val chunkCount = (chapters.size + chunkSize - 1) / chunkSize
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val allSelected = rangeChunkIdx == -1
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (allSelected) scheme.primary else scheme.onSurface.copy(alpha = 0.06f))
                            .clickable { rangeChunkIdx = -1 }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "全部",
                            fontSize = 11.sp,
                            color = if (allSelected) scheme.onPrimary else scheme.onSurfaceVariant,
                        )
                    }
                    for (c in 0 until chunkCount) {
                        val start = c * chunkSize + 1
                        val end = minOf((c + 1) * chunkSize, chapters.size)
                        val selected = rangeChunkIdx == c
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) scheme.primary else scheme.onSurface.copy(alpha = 0.06f))
                                .clickable { rangeChunkIdx = c }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "$start-$end",
                                fontSize = 11.sp,
                                color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            when {
                loadingToc -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.4.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("正在读取话次列表...", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                    }
                }
                errorMsg.isNotEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(errorMsg, color = scheme.error, fontSize = 13.sp)
                    }
                }
                else -> {
                    val displayedChapters = remember(chapters, reverseOrder, rangeChunkIdx, chapterFilterQuery) {
                        val base = when {
                            chapterFilterQuery.isNotBlank() ->
                                chapters.filter { it.title.contains(chapterFilterQuery.trim(), ignoreCase = true) }
                            rangeChunkIdx >= 0 -> {
                                val from = (rangeChunkIdx * 50).coerceAtMost(chapters.size)
                                val to = minOf(from + 50, chapters.size)
                                chapters.subList(from, to)
                            }
                            else -> chapters
                        }
                        if (reverseOrder) base.reversed() else base
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .heightIn(min = 160.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(displayedChapters, key = { "ch_${it.index}" }) { ch ->
                            val isCurrent = ch.index == resumeIdx && (shelfMatch?.lastReadAt ?: book.lastReadAt) > 0L
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (isCurrent) scheme.primary.copy(alpha = 0.16f)
                                        else scheme.onSurface.copy(alpha = 0.045f),
                                    )
                                    .border(
                                        width = if (isCurrent) 1.dp else 0.5.dp,
                                        color = if (isCurrent) scheme.primary else scheme.onSurface.copy(alpha = 0.08f),
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable {
                                        val jumpBook = (shelfMatch ?: book).copy(
                                            lastReadChapterIndex = ch.index,
                                            lastReadChapterTitle = ch.title,
                                            lastReadPageIndex = 0,
                                            lastReadAt = System.currentTimeMillis(),
                                            totalChapters = chapters.size,
                                        )
                                        MangaStore.saveReadingProgress(
                                            book = jumpBook,
                                            chapterIndex = ch.index,
                                            chapterTitle = ch.title,
                                            pageIndex = 0,
                                            totalChapters = chapters.size,
                                        )
                                        onStartReading(jumpBook)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = ch.title,
                                    color = if (isCurrent) scheme.primary else scheme.onSurface,
                                    fontSize = 12.sp,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
