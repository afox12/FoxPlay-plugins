package com.github.tvbox.osc.mobile.ext.novel.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.novel.model.AlternativeSourceMatch
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import kotlinx.coroutines.launch

/**
 * 书籍详情、选章预览、离线批量缓存与跨源切换自适应面板：
 * - 竖屏：全宽上下分层抽屉
 * - 横屏 / 平板 / 宽窗：解除默认窄宽度限制，自动切换为左右双栏（左栏封面/简介/操作/缓存，右栏独立滚动目录与换源列表）
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NovelDetailSheet(
    initialBook: NovelBook,
    onDismiss: () -> Unit,
    onStartReading: (NovelBook, Int) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val bookshelf by NovelStore.bookshelf.collectAsStateWithLifecycle()
    val shelfEntry = bookshelf.firstOrNull {
        it.bookKey == initialBook.bookKey ||
            (it.title.equals(initialBook.title, true) && (it.author.isBlank() || initialBook.author.isBlank() || it.author.equals(initialBook.author, true)))
    }

    var book by remember(initialBook.bookKey) {
        mutableStateOf(shelfEntry ?: initialBook)
    }
    var chapters by remember(initialBook.bookKey) { mutableStateOf<List<NovelChapter>>(emptyList()) }
    var loadingToc by remember(initialBook.bookKey) { mutableStateOf(true) }
    var tocError by remember(initialBook.bookKey) { mutableStateOf("") }
    var reverseToc by remember { mutableStateOf(false) }
    var chapterFilterQuery by remember(initialBook.bookKey) { mutableStateOf("") }

    var showSourceSwitchMode by remember { mutableStateOf(false) }
    var searchingSources by remember { mutableStateOf(false) }
    var sourceMatches by remember { mutableStateOf<List<AlternativeSourceMatch>>(emptyList()) }
    val bgTocUpdate by NovelSourceCoordinator.tocBackgroundUpdates.collectAsStateWithLifecycle()
    val cachedIndices = remember(book.bookKey, chapters.size) { NovelStore.cachedChapterIndices(book.bookKey) }

    LaunchedEffect(bgTocUpdate) {
        val upd = bgTocUpdate ?: return@LaunchedEffect
        if (upd.first == book.bookKey && upd.second.second.size > chapters.size) {
            book = upd.second.first.copy(
                inBookshelf = shelfEntry != null,
                pinned = shelfEntry?.pinned ?: upd.second.first.pinned,
                lastReadChapterIndex = shelfEntry?.lastReadChapterIndex ?: book.lastReadChapterIndex,
            )
            chapters = upd.second.second
        }
    }

    LaunchedEffect(book.bookKey) {
        loadingToc = true
        tocError = ""
        runCatching {
            NovelSourceCoordinator.loadBookDetailAndChapters(context, book)
        }.onSuccess { (detailed, chs) ->
            book = detailed.copy(
                inBookshelf = shelfEntry != null,
                pinned = shelfEntry?.pinned ?: detailed.pinned,
                lastReadChapterIndex = shelfEntry?.lastReadChapterIndex ?: detailed.lastReadChapterIndex,
                lastReadChapterTitle = shelfEntry?.lastReadChapterTitle ?: detailed.lastReadChapterTitle,
            )
            chapters = chs
            loadingToc = false
        }.onFailure { err ->
            tocError = err.message ?: "目录加载失败"
            loadingToc = false
        }
    }

    fun triggerSourceSearch() {
        showSourceSwitchMode = true
        searchingSources = true
        sourceMatches = emptyList()
        scope.launch {
            val currentIdx = book.lastReadChapterIndex.coerceAtLeast(0)
            val currentTitle = chapters.getOrNull(currentIdx)?.title ?: book.lastReadChapterTitle
            runCatching {
                NovelSourceCoordinator.findAlternativeSourcesStreaming(
                    context = context,
                    book = book,
                    targetChapterIndex = currentIdx,
                    targetChapterTitle = currentTitle,
                ).collect { (list, done) ->
                    sourceMatches = list
                    searchingSources = !done
                }
            }.onFailure {
                searchingSources = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 1040.dp,
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        dragHandle = null,
    ) {
        val maxHeight = adaptiveSheetHeight(portraitFraction = 0.84f, landscapeFraction = 0.90f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .navigationBarsPadding(),
        ) {
            // Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (showSourceSwitchMode) "跨书源匹配 · 《${book.title}》" else "书籍详情",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (shelfEntry != null) {
                    IconButton(
                        onClick = { NovelStore.togglePinBook(shelfEntry.bookKey) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "置顶",
                            tint = if (shelfEntry.pinned) Color(0xFFF59E0B) else scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            NovelStore.removeFromBookshelf(shelfEntry.bookKey)
                            Toast.makeText(context, "已移出书架", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "移出书架",
                            tint = scheme.error,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = scheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.07f))

            @Composable
            fun BookMetadataPane(modifier: Modifier = Modifier) {
                Column(
                    modifier = modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        NovelBookCover(
                            title = book.title,
                            author = book.author,
                            coverUrl = book.coverUrl,
                            modifier = Modifier
                                .width(84.dp)
                                .height(116.dp),
                            cornerRadius = 9.dp,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = book.title,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (book.author.isNotBlank()) {
                                Text(
                                    text = "作者：${book.author}",
                                    fontSize = 13.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                NovelTagPill(text = book.sourceName, accent = scheme.primary)
                                if (book.category.isNotBlank()) {
                                    NovelTagPill(text = book.category, accent = Color(0xFF0EA5E9))
                                }
                                if (book.status.isNotBlank()) {
                                    NovelTagPill(text = book.status, accent = Color(0xFF10B981))
                                }
                                if (book.score.isNotBlank()) {
                                    NovelTagPill(text = "${book.score}分", accent = Color(0xFFF59E0B))
                                }
                            }
                            if (chapters.isNotEmpty()) {
                                Text(
                                    text = "共 ${chapters.size} 章 · 已缓存 ${cachedIndices.size} 章",
                                    fontSize = 11.5.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // Primary Actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val resumeIndex = (shelfEntry?.lastReadChapterIndex ?: book.lastReadChapterIndex).coerceAtLeast(0)
                        Button(
                            onClick = { onStartReading(book, resumeIndex) },
                            modifier = Modifier.weight(1.25f),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.MenuBook, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if ((shelfEntry?.lastReadAt ?: book.lastReadAt) > 0L) {
                                    "继续阅读 (第${resumeIndex + 1}章)"
                                } else {
                                    "立即阅读"
                                },
                                fontSize = 13.5.sp,
                                maxLines = 1,
                            )
                        }

                        val inShelf = shelfEntry != null
                        OutlinedButton(
                            onClick = {
                                if (inShelf) {
                                    NovelStore.removeFromBookshelf(shelfEntry!!.bookKey)
                                    Toast.makeText(context, "已从书架移除", Toast.LENGTH_SHORT).show()
                                } else {
                                    NovelStore.upsertBookshelf(book.copy(totalChapters = chapters.size))
                                    Toast.makeText(context, "已加入书架", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(0.9f),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(
                                imageVector = if (inShelf) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(if (inShelf) "已在书架" else "加入书架", fontSize = 13.sp)
                        }
                    }

                    // Secondary Quick Actions: Switch Source & Offline Batch Cache
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SecondaryActionChip(
                            icon = Icons.Rounded.SwapHoriz,
                            label = if (showSourceSwitchMode) "返回目录" else "一键换源",
                            onClick = {
                                if (showSourceSwitchMode) showSourceSwitchMode = false else triggerSourceSearch()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (chapters.isNotEmpty()) {
                            SecondaryActionChip(
                                icon = Icons.Rounded.Download,
                                label = "缓存后50章",
                                onClick = {
                                    val start = (shelfEntry?.lastReadChapterIndex ?: 0).coerceAtLeast(0)
                                    NovelSourceCoordinator.startBatchCache(context, book, chapters, start, 50)
                                    Toast.makeText(context, "已开始后台缓存后续 50 章", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            SecondaryActionChip(
                                icon = Icons.Rounded.Download,
                                label = "缓存全本",
                                onClick = {
                                    NovelSourceCoordinator.startBatchCache(context, book, chapters, 0, chapters.size)
                                    Toast.makeText(context, "已开始后台缓存全本 ${chapters.size} 章", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    if (book.intro.isNotBlank()) {
                        Text(
                            text = book.intro.trim(),
                            fontSize = 12.5.sp,
                            lineHeight = 18.5.sp,
                            color = scheme.onSurfaceVariant,
                            maxLines = if (layout.split) 7 else 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            @Composable
            fun ChaptersOrSourcesPane(modifier: Modifier = Modifier) {
                if (showSourceSwitchMode) {
                    Column(modifier = modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        if (searchingSources && sourceMatches.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("正在并发检索所有健康书源并对齐章节…", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                            }
                        } else if (!searchingSources && sourceMatches.isEmpty()) {
                            Text(
                                text = "暂未在其它已启用书源中检索到《${book.title}》。可在「书源与设置」中导入更多阅读3.0 (Legado) 书源。",
                                fontSize = 13.sp,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        } else {
                            if (searchingSources) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("继续检索更多书源中（已匹配 ${sourceMatches.size} 个）…", fontSize = 11.5.sp, color = scheme.primary)
                                }
                            }
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                items(sourceMatches, key = { it.book.bookKey }) { match ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(scheme.onSurface.copy(alpha = 0.04f))
                                            .clickable {
                                                val oldKey = book.bookKey
                                                val newBook = match.book.copy(
                                                    lastReadChapterIndex = match.matchedChapterIndex,
                                                    lastReadChapterTitle = match.matchedChapterTitle,
                                                )
                                                NovelStore.replaceBookSource(oldKey, newBook)
                                                book = newBook
                                                chapters = NovelStore.loadCachedToc(newBook.bookKey)
                                                showSourceSwitchMode = false
                                                Toast.makeText(context, "已切换至：${newBook.sourceName}", Toast.LENGTH_SHORT).show()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    text = match.book.sourceName,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = scheme.onSurface,
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                NovelTagPill(text = "${match.latencyMs}ms", accent = Color(0xFF10B981))
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    text = "共 ${match.totalChapters} 章",
                                                    fontSize = 11.sp,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                            }
                                            Text(
                                                text = "对齐章节：${match.matchedChapterTitle}",
                                                fontSize = 12.sp,
                                                color = scheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text("切换", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(modifier = modifier) {
                        val tocListState = rememberLazyListState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (loadingToc) "正在极速解析目录…" else "章节目录 (${chapters.size})",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            if (chapters.size > 12) {
                                CompactNovelSearchBar(
                                    query = chapterFilterQuery,
                                    onQueryChange = { chapterFilterQuery = it },
                                    onSearch = {},
                                    placeholder = "搜章节名 / 第几章",
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (chapters.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable { reverseToc = !reverseToc }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.SwapVert,
                                        contentDescription = "倒序",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = if (reverseToc) "倒序" else "正序",
                                        fontSize = 12.sp,
                                        color = scheme.primary,
                                    )
                                }
                            }
                        }

                        // Range Jump Chips for long novels (>120 chapters)
                        if (!loadingToc && chapters.size > 120 && chapterFilterQuery.isBlank() && !reverseToc) {
                            val step = when {
                                chapters.size > 1500 -> 300
                                chapters.size > 600 -> 150
                                else -> 100
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                var start = 0
                                while (start < chapters.size) {
                                    val targetStart = start
                                    val end = (start + step).coerceAtMost(chapters.size)
                                    Box(
                                        modifier = Modifier
                                            .height(23.dp)
                                            .clip(CircleShape)
                                            .background(scheme.onSurface.copy(alpha = 0.055f))
                                            .clickable {
                                                scope.launch { tocListState.scrollToItem(targetStart) }
                                            }
                                            .padding(horizontal = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("${targetStart + 1}-$end", fontSize = 11.sp, color = scheme.onSurfaceVariant)
                                    }
                                    start += step
                                }
                            }
                        }

                        when {
                            loadingToc -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 28.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.2.dp)
                                }
                            }
                            tocError.isNotEmpty() || chapters.isEmpty() -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = if (tocError.isNotEmpty()) tocError else "当前书源站点未返回有效章节（可能目标站维护或无目录）",
                                        fontSize = 12.5.sp,
                                        color = scheme.onSurfaceVariant,
                                    )
                                    Button(onClick = { triggerSourceSearch() }, shape = RoundedCornerShape(10.dp)) {
                                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("一键换源匹配可用章节", fontSize = 13.sp)
                                    }
                                }
                            }
                            else -> {
                                val displayed = remember(chapters, reverseToc, chapterFilterQuery) {
                                    val kw = chapterFilterQuery.trim()
                                    val base = if (kw.isEmpty()) {
                                        chapters
                                    } else {
                                        val numKw = kw.toIntOrNull()
                                        chapters.filter { ch ->
                                            ch.title.contains(kw, ignoreCase = true) ||
                                                (numKw != null && (ch.index + 1) == numKw)
                                        }
                                    }
                                    if (reverseToc) base.asReversed() else base
                                }
                                val currentReadIdx = shelfEntry?.lastReadChapterIndex ?: book.lastReadChapterIndex
                                LazyColumn(
                                    state = tocListState,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    items(displayed, key = { it.index }) { ch ->
                                        val isCurrent = ch.index == currentReadIdx
                                        val isCached = ch.index in cachedIndices
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onStartReading(book, ch.index) }
                                                .padding(horizontal = 10.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = ch.title,
                                                fontSize = 13.sp,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isCurrent) scheme.primary else scheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (isCached) {
                                                Spacer(Modifier.width(6.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .size(6.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xFF10B981)),
                                                )
                                            }
                                            if (ch.isVip) {
                                                Spacer(Modifier.width(6.dp))
                                                NovelTagPill(text = "VIP", accent = Color(0xFFF59E0B))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (layout.split) {
                Row(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    BookMetadataPane(
                        modifier = Modifier
                            .widthIn(min = 300.dp, max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                    VerticalDivider(color = scheme.onSurface.copy(alpha = 0.07f))
                    ChaptersOrSourcesPane(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            } else {
                BookMetadataPane()
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.07f))
                ChaptersOrSourcesPane(modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}

@Composable
private fun SecondaryActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(scheme.onSurface.copy(alpha = 0.05f))
            .border(0.6.dp, scheme.onSurface.copy(alpha = 0.09f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
