package com.github.tvbox.osc.mobile.ext.manga.ui.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import androidx.compose.foundation.gestures.scrollBy
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.manga.model.MangaAlternativeMatch
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaImageFit
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReadMode
import com.github.tvbox.osc.mobile.ext.manga.network.DecodedMangaImage
import com.github.tvbox.osc.mobile.ext.manga.network.MangaImageLoader
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaSourceCoordinator
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import com.github.tvbox.osc.mobile.ext.manga.ui.CompactMangaSearchBar
import com.github.tvbox.osc.mobile.ext.manga.ui.MangaTagPill
import com.github.tvbox.osc.mobile.extension.GlobalOverlayContext
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private sealed interface WebtoonStreamItem {
    val itemKey: String

    data class ChapterDivider(
        val chapterIndex: Int,
        val chapterTitle: String,
        val pageCount: Int,
    ) : WebtoonStreamItem {
        override val itemKey: String = "div_$chapterIndex"
    }

    data class PageItem(
        val chapterIndex: Int,
        val chapterTitle: String,
        val pageIndex: Int,
        val totalPagesInChapter: Int,
        val page: MangaPage,
    ) : WebtoonStreamItem {
        override val itemKey: String = "p_${chapterIndex}_${pageIndex}_${page.imageUrl.hashCode()}"
    }

    data class ChapterError(
        val chapterIndex: Int,
        val chapterTitle: String,
        val message: String,
    ) : WebtoonStreamItem {
        override val itemKey: String = "err_$chapterIndex"
    }
}

@Composable
fun MangaGlobalOverlay(
    overlayCtx: GlobalOverlayContext,
    onOpenSourcesPage: () -> Unit,
) {
    val activeBook by MangaStore.activeReaderBook.collectAsStateWithLifecycle()
    val book = activeBook ?: return

    androidx.compose.runtime.key(book.mangaKey) {
        MangaReaderFullOverlay(
            initialBook = book,
            onClose = { MangaStore.closeReader() },
            onOpenSourcesPage = {
                MangaStore.closeReader()
                onOpenSourcesPage()
            },
        )
    }
}

/**
 * 旗舰全屏漫画阅读器：
 * - **条漫上下无缝连读 (`WEBTOON_VERTICAL`)**：多话自动拼接进同一连续长卷流，无需手动点下一话；提前自动预取 3 话目录与后续 10 张高清原图落盘；超长条漫自动无损分片不爆显存
 * - **日漫右翻左 (`PAGED_RTL`) / 左右翻页 (`PAGED_LTR`) / 极速翻页 (`PAGED_INSTANT`)**：滑过章末最后一页自动平滑跨入下一话，滑过首页自动回退上一话末页
 * - **双指无极捏合缩放 (`1.0x~3.5x`) + 双击焦点放大/还原**（`1.0x` 时丝滑透传单指上下滚动与左右翻页）
 * - **音量键翻页/滚屏、独立亮度、护眼暖光滤镜、深夜压暗、阅读常亮、一键换图源、离线缓存**
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaReaderFullOverlay(
    initialBook: MangaBook,
    onClose: () -> Unit,
    onOpenSourcesPage: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val config by MangaStore.readerConfig.collectAsStateWithLifecycle()
    val shelfBooks by MangaStore.bookshelf.collectAsStateWithLifecycle()

    var book by remember(initialBook.mangaKey) { mutableStateOf(initialBook) }
    val inShelf = shelfBooks.any { it.mangaKey == book.mangaKey }

    var chapters by remember(book.mangaKey) { mutableStateOf<List<MangaChapter>>(emptyList()) }
    var loadingToc by remember(book.mangaKey) { mutableStateOf(true) }
    var tocError by remember(book.mangaKey) { mutableStateOf("") }

    var activeChapterIdx by remember(book.mangaKey) { mutableIntStateOf(book.lastReadChapterIndex.coerceAtLeast(0)) }
    var activePageIdx by remember(book.mangaKey) { mutableIntStateOf(book.lastReadPageIndex.coerceAtLeast(0)) }
    var pendingLastPageChapter by remember(book.mangaKey) { mutableIntStateOf(-1) }
    var jumpAnchorToken by remember(book.mangaKey) { mutableIntStateOf(0) }
    var jumpSettled by remember(book.mangaKey) { mutableStateOf(false) }

    val loadedChapters = remember(book.mangaKey) { mutableStateMapOf<Int, MangaChapterPages>() }
    val loadingChapterSet = remember(book.mangaKey) { mutableStateMapOf<Int, Boolean>() }
    val chapterErrors = remember(book.mangaKey) { mutableStateMapOf<Int, String>() }
    var highestAppendedChapter by remember(book.mangaKey) { mutableIntStateOf(activeChapterIdx) }
    var lowestPrependedChapter by remember(book.mangaKey) { mutableIntStateOf(activeChapterIdx) }

    var showHud by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showWorkbench by remember { mutableStateOf(false) }
    var showSwitchSourceSheet by remember { mutableStateOf(false) }

    // Zoom & Pan State (1.0f..3.5f)
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val webtoonListState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }

    // Clock for floating bottom-right status pill
    var clockText by remember {
        mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()))
    }
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        while (isActive) {
            clockText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            delay(20_000L)
        }
    }

    // Keep screen on & custom window brightness
    DisposableEffect(config.keepScreenOn) {
        val prevKeep = view.keepScreenOn
        view.keepScreenOn = config.keepScreenOn
        onDispose { view.keepScreenOn = prevKeep }
    }
    DisposableEffect(config.customBrightness) {
        val activity = context.findActivity()
        val window = activity?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (config.customBrightness in 0.01f..1f) {
                config.customBrightness
            } else {
                -1f
            }
            window.attributes = lp
        }
        onDispose {
            val w = context.findActivity()?.window
            if (w != null) {
                val lp = w.attributes
                lp.screenBrightness = -1f
                w.attributes = lp
            }
        }
    }

    BackHandler {
        when {
            showWorkbench -> showWorkbench = false
            showTocSheet -> showTocSheet = false
            showSwitchSourceSheet -> showSwitchSourceSheet = false
            zoomScale > 1.05f -> {
                zoomScale = 1f
                panOffset = Offset.Zero
            }
            else -> onClose()
        }
    }

    fun requestLoadChapter(chIdx: Int, force: Boolean = false) {
        if (chIdx !in chapters.indices) return
        if (!force && (loadedChapters.containsKey(chIdx) || loadingChapterSet[chIdx] == true)) return
        loadingChapterSet[chIdx] = true
        chapterErrors.remove(chIdx)
        val targetCh = chapters[chIdx]
        scope.launch {
            runCatching {
                MangaSourceCoordinator.loadChapterPages(context, book, targetCh, forceRefresh = force)
            }.onSuccess { pagesData ->
                loadedChapters[chIdx] = pagesData
                if (pendingLastPageChapter == chIdx && activeChapterIdx == chIdx && pagesData.pages.isNotEmpty()) {
                    activePageIdx = pagesData.pages.lastIndex
                    pendingLastPageChapter = -1
                }
                // Prefetch images for active chapter, start of next chapter, and end of previous chapter
                // so scrolling/flipping either downwards OR upwards renders cached images immediately!
                when (chIdx) {
                    activeChapterIdx -> {
                        MangaImageLoader.prefetchPagesToDisk(pagesData.pages.drop(activePageIdx).take(6))
                    }
                    activeChapterIdx + 1 -> {
                        MangaImageLoader.prefetchPagesToDisk(pagesData.pages.take(3))
                    }
                    activeChapterIdx - 1 -> {
                        MangaImageLoader.prefetchPagesToDisk(pagesData.pages.takeLast(4))
                    }
                }
            }.onFailure { err ->
                if (pendingLastPageChapter == chIdx) pendingLastPageChapter = -1
                chapterErrors[chIdx] = err.message ?: "该话加载失败"
            }
            loadingChapterSet.remove(chIdx)
        }
    }

    fun preloadBidirectionalNeighbors(centerIdx: Int) {
        if (chapters.isEmpty()) return
        val aheadMax = config.preloadChaptersAhead.coerceAtLeast(2)
        val behindMax = config.preloadChaptersAhead.coerceAtLeast(3)
        val maxSpan = maxOf(aheadMax, behindMax)
        requestLoadChapter(centerIdx)
        for (step in 1..maxSpan) {
            if (step <= behindMax && centerIdx - step >= 0) {
                requestLoadChapter(centerIdx - step)
            }
            if (step <= aheadMax && centerIdx + step <= chapters.lastIndex) {
                requestLoadChapter(centerIdx + step)
            }
        }
    }

    // 1. Load TOC on open
    LaunchedEffect(book.mangaKey) {
        loadingToc = true
        tocError = ""
        loadedChapters.clear()
        chapterErrors.clear()
        jumpSettled = false
        runCatching {
            MangaSourceCoordinator.loadDetailAndChapters(context, book)
        }.onSuccess { (updatedBook, chList) ->
            book = updatedBook
            chapters = chList
            val safeIdx = activeChapterIdx.coerceIn(0, (chList.size - 1).coerceAtLeast(0))
            activeChapterIdx = safeIdx
            lowestPrependedChapter = safeIdx
            highestAppendedChapter = (safeIdx + config.preloadChaptersAhead).coerceAtMost((chList.size - 1).coerceAtLeast(0))
            loadingToc = false
            jumpAnchorToken++
            preloadBidirectionalNeighbors(safeIdx)
        }.onFailure { err ->
            tocError = err.message ?: "加载漫画目录失败"
            loadingToc = false
        }
    }

    // Build continuous stream items for Webtoon mode (always emitting invariant `div_$cIdx` per chapter for zero-jump upward prepending)
    val webtoonItems: List<WebtoonStreamItem> by remember(book.mangaKey) {
        derivedStateOf {
            if (chapters.isEmpty()) return@derivedStateOf emptyList()
            val list = ArrayList<WebtoonStreamItem>(160)
            val from = lowestPrependedChapter.coerceIn(0, chapters.lastIndex)
            val to = highestAppendedChapter.coerceIn(from, chapters.lastIndex)
            for (cIdx in from..to) {
                val chMeta = chapters[cIdx]
                val loaded = loadedChapters[cIdx]
                val err = chapterErrors[cIdx]
                if (loaded != null && loaded.pages.isNotEmpty()) {
                    list += WebtoonStreamItem.ChapterDivider(
                        chapterIndex = cIdx,
                        chapterTitle = chMeta.title,
                        pageCount = loaded.pages.size,
                    )
                    loaded.pages.forEachIndexed { pIdx, pg ->
                        list += WebtoonStreamItem.PageItem(
                            chapterIndex = cIdx,
                            chapterTitle = chMeta.title,
                            pageIndex = pIdx,
                            totalPagesInChapter = loaded.pages.size,
                            page = pg,
                        )
                    }
                } else if (err != null) {
                    list += WebtoonStreamItem.ChapterError(
                        chapterIndex = cIdx,
                        chapterTitle = chMeta.title,
                        message = err,
                    )
                }
            }
            list
        }
    }

    // Restore initial / jumped chapter & page offset in Webtoon mode, then unlock seamless upward prepending
    val activeChapterReadyInWebtoon = loadedChapters.containsKey(activeChapterIdx) || chapterErrors.containsKey(activeChapterIdx)
    LaunchedEffect(jumpAnchorToken, activeChapterReadyInWebtoon, config.readMode, chapters.size) {
        if (chapters.isEmpty()) return@LaunchedEffect
        if (config.readMode != MangaReadMode.WEBTOON_VERTICAL) {
            jumpSettled = true
            return@LaunchedEffect
        }
        if (!jumpSettled && activeChapterReadyInWebtoon && webtoonItems.isNotEmpty()) {
            val desiredPage = if (pendingLastPageChapter == activeChapterIdx) {
                (loadedChapters[activeChapterIdx]?.pages?.lastIndex ?: 0).coerceAtLeast(0)
            } else {
                activePageIdx
            }
            val targetListIdx = webtoonItems.indexOfFirst {
                it is WebtoonStreamItem.PageItem &&
                    it.chapterIndex == activeChapterIdx &&
                    it.pageIndex == desiredPage
            }.takeIf { it >= 0 }
                ?: webtoonItems.indexOfFirst {
                    it.itemKey == "div_$activeChapterIdx" || it.itemKey == "err_$activeChapterIdx"
                }
            if (targetListIdx >= 0) {
                webtoonListState.scrollToItem(targetListIdx, 0)
                // Wait one frame so LazyListState commits `lastKnownFirstItemKey` before upward prepending unlocks
                withFrameNanos { }
                jumpSettled = true
            }
        }
    }

    // Track current visible chapter & page in Webtoon continuous scroll + auto-append & bidirectional prefetch!
    val currentVisibleWebtoonItem by remember {
        derivedStateOf {
            val visible = webtoonListState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf null
            val viewportCenter = webtoonListState.layoutInfo.viewportEndOffset / 3
            val centerInfo = visible.minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - viewportCenter) }
                ?: visible.first()
            webtoonItems.getOrNull(centerInfo.index)
        }
    }

    val nearWebtoonTop by remember {
        derivedStateOf {
            val firstVis = webtoonListState.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: Int.MAX_VALUE
            webtoonItems.isNotEmpty() && firstVis <= 24
        }
    }

    val nearWebtoonBottom by remember {
        derivedStateOf {
            val info = webtoonListState.layoutInfo
            val total = info.totalItemsCount
            val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVis >= total - 12
        }
    }

    LaunchedEffect(currentVisibleWebtoonItem, config.readMode, jumpSettled) {
        if (config.readMode == MangaReadMode.WEBTOON_VERTICAL && jumpSettled) {
            val item = currentVisibleWebtoonItem
            if (item is WebtoonStreamItem.PageItem) {
                if (activeChapterIdx != item.chapterIndex || activePageIdx != item.pageIndex) {
                    activeChapterIdx = item.chapterIndex
                    activePageIdx = item.pageIndex
                    MangaStore.saveReadingProgress(
                        book = book,
                        chapterIndex = item.chapterIndex,
                        chapterTitle = item.chapterTitle,
                        pageIndex = item.pageIndex,
                        totalChapters = chapters.size,
                    )
                    val curPages = loadedChapters[item.chapterIndex]?.pages.orEmpty()
                    MangaImageLoader.prefetchPagesToDisk(curPages.drop(item.pageIndex + 1).take(6))
                    if (item.pageIndex > 0) {
                        val upFrom = (item.pageIndex - 5).coerceAtLeast(0)
                        MangaImageLoader.prefetchPagesToDisk(curPages.subList(upFrom, item.pageIndex.coerceAtMost(curPages.size)))
                    }
                    if (item.pageIndex <= 5 && item.chapterIndex > 0) {
                        loadedChapters[item.chapterIndex - 1]?.pages?.takeLast(6)?.let {
                            MangaImageLoader.prefetchPagesToDisk(it)
                        }
                    }
                }
                val targetMax = (item.chapterIndex + config.preloadChaptersAhead).coerceAtMost((chapters.size - 1).coerceAtLeast(0))
                if (targetMax > highestAppendedChapter) {
                    for (nextCh in (highestAppendedChapter + 1)..targetMax) {
                        requestLoadChapter(nextCh)
                    }
                    highestAppendedChapter = targetMax
                }
            }
        }
    }

    // Seamless Upward Infinite Chapter Prepending (never stalls even after jumping to mid/late chapters and scrolling all the way up)
    val prevWebtoonCandidateIdx = (lowestPrependedChapter - 1).coerceAtLeast(0)
    val prevWebtoonCandidateReady = lowestPrependedChapter > 0 &&
        (loadedChapters.containsKey(prevWebtoonCandidateIdx) || chapterErrors.containsKey(prevWebtoonCandidateIdx))

    LaunchedEffect(
        config.readMode,
        jumpSettled,
        nearWebtoonTop,
        lowestPrependedChapter,
        prevWebtoonCandidateReady,
        chapters.size,
    ) {
        if (config.readMode != MangaReadMode.WEBTOON_VERTICAL || !jumpSettled || chapters.isEmpty()) return@LaunchedEffect
        if (lowestPrependedChapter <= 0) return@LaunchedEffect

        val prevIdx = lowestPrependedChapter - 1
        requestLoadChapter(prevIdx)
        if (nearWebtoonTop) {
            if (prevIdx - 1 >= 0) requestLoadChapter(prevIdx - 1)
            if (prevIdx - 2 >= 0) requestLoadChapter(prevIdx - 2)
            if (prevIdx - 3 >= 0) requestLoadChapter(prevIdx - 3)
        }

        if (nearWebtoonTop && (loadedChapters.containsKey(prevIdx) || chapterErrors.containsKey(prevIdx))) {
            val savedAnchorKey = webtoonListState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.toString()
            val savedScrollOffset = webtoonListState.firstVisibleItemScrollOffset
            loadedChapters[prevIdx]?.pages?.takeLast(6)?.let { MangaImageLoader.prefetchPagesToDisk(it) }
            lowestPrependedChapter = prevIdx
            withFrameNanos { }
            val afterFirstKey = webtoonListState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.toString()
            if (savedAnchorKey != null && afterFirstKey != savedAnchorKey) {
                val restoredIdx = webtoonItems.indexOfFirst { it.itemKey == savedAnchorKey }
                if (restoredIdx >= 0) {
                    webtoonListState.scrollToItem(restoredIdx, savedScrollOffset)
                }
            }
        }
    }

    LaunchedEffect(nearWebtoonBottom, highestAppendedChapter, chapters.size, config.readMode, jumpSettled) {
        if (config.readMode == MangaReadMode.WEBTOON_VERTICAL && jumpSettled && nearWebtoonBottom && chapters.isNotEmpty()) {
            val nextTarget = (highestAppendedChapter + 2).coerceAtMost(chapters.lastIndex)
            if (nextTarget > highestAppendedChapter) {
                for (c in (highestAppendedChapter + 1)..nextTarget) {
                    requestLoadChapter(c)
                }
                highestAppendedChapter = nextTarget
            }
        }
    }

    // Bidirectional preloading across both Webtoon & Paged Modes whenever `activeChapterIdx` moves!
    LaunchedEffect(activeChapterIdx, chapters.size, config.preloadChaptersAhead) {
        if (chapters.isNotEmpty()) {
            preloadBidirectionalNeighbors(activeChapterIdx)
        }
    }

    fun jumpToChapter(newChapterIdx: Int, startAtLastPage: Boolean = false) {
        if (newChapterIdx !in chapters.indices) {
            Toast.makeText(
                context,
                if (newChapterIdx < 0) "已经是第一话了" else "已经是最后一话了",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        zoomScale = 1f
        panOffset = Offset.Zero
        activeChapterIdx = newChapterIdx
        val loaded = loadedChapters[newChapterIdx]
        if (startAtLastPage) {
            if (loaded != null && loaded.pages.isNotEmpty()) {
                activePageIdx = loaded.pages.lastIndex
                pendingLastPageChapter = -1
            } else {
                activePageIdx = 0
                pendingLastPageChapter = newChapterIdx
            }
        } else {
            activePageIdx = 0
            pendingLastPageChapter = -1
        }
        lowestPrependedChapter = newChapterIdx
        highestAppendedChapter = (newChapterIdx + config.preloadChaptersAhead).coerceAtMost(chapters.lastIndex)
        jumpSettled = false
        jumpAnchorToken++
        preloadBidirectionalNeighbors(newChapterIdx)
        MangaStore.saveReadingProgress(
            book = book,
            chapterIndex = newChapterIdx,
            chapterTitle = chapters[newChapterIdx].title,
            pageIndex = activePageIdx,
            totalChapters = chapters.size,
        )
    }

    fun stepForwardOrBackward(forward: Boolean) {
        if (config.readMode == MangaReadMode.WEBTOON_VERTICAL) {
            val delta = (viewportSize.height * 0.78f).coerceAtLeast(360f) * (if (forward) 1f else -1f)
            scope.launch { webtoonListState.scrollBy(delta) }
        } else {
            val curPages = loadedChapters[activeChapterIdx]?.pages.orEmpty()
            if (forward) {
                if (activePageIdx + 1 < curPages.size) {
                    activePageIdx++
                } else if (activeChapterIdx + 1 < chapters.size) {
                    jumpToChapter(activeChapterIdx + 1, startAtLastPage = false)
                } else {
                    Toast.makeText(context, "已读完最新一话", Toast.LENGTH_SHORT).show()
                }
            } else {
                if (activePageIdx > 0) {
                    activePageIdx--
                } else if (activeChapterIdx > 0) {
                    jumpToChapter(activeChapterIdx - 1, startAtLastPage = true)
                }
            }
        }
    }

    val canvasBgColor = Color(config.canvasBg.bgArgb)
    val canvasFgColor = Color(config.canvasBg.fgArgb)
    val currentChapterObj = chapters.getOrNull(activeChapterIdx)
    val currentChapterPages = loadedChapters[activeChapterIdx]?.pages.orEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasBgColor)
            .onSizeChanged { viewportSize = it }
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (!config.volumeKeyTurn) return@onPreviewKeyEvent false
                val code = ev.nativeKeyEvent.keyCode
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) {
                    if (ev.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                        stepForwardOrBackward(forward = code == KeyEvent.KEYCODE_VOLUME_DOWN)
                    }
                    true
                } else {
                    false
                }
            },
    ) {
        // ─────────────────────── Main Comic Viewport (with Pinch-Zoom & Tap Zones) ───────────────────────
        Box(
            modifier = Modifier
                .fillMaxSize()
                .mangaZoomAndPanGesture(
                    zoomScale = zoomScale,
                    panOffset = panOffset,
                    viewportSize = viewportSize,
                    onTransform = { newScale, newOffset ->
                        zoomScale = newScale
                        panOffset = newOffset
                    },
                )
                .pointerInput(config.readMode, config.tapZoneTurn, zoomScale) {
                    detectTapGestures(
                        onDoubleTap = { tapPos ->
                            if (zoomScale > 1.15f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            } else {
                                val targetScale = 2.25f
                                val cx = viewportSize.width / 2f
                                val cy = viewportSize.height / 2f
                                val dx = ((cx - tapPos.x) * (targetScale - 1f)).coerceIn(-cx, cx)
                                val dy = ((cy - tapPos.y) * (targetScale - 1f)).coerceIn(-cy, cy)
                                zoomScale = targetScale
                                panOffset = Offset(dx, dy)
                            }
                        },
                        onTap = { pos ->
                            if (showHud) {
                                showHud = false
                                return@detectTapGestures
                            }
                            if (!config.tapZoneTurn || zoomScale > 1.08f) {
                                showHud = !showHud
                                return@detectTapGestures
                            }
                            val w = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val h = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val xFrac = pos.x / w
                            val yFrac = pos.y / h

                            if (config.readMode == MangaReadMode.WEBTOON_VERTICAL) {
                                when {
                                    yFrac < 0.20f -> stepForwardOrBackward(forward = false)
                                    yFrac > 0.80f -> stepForwardOrBackward(forward = true)
                                    else -> showHud = true
                                }
                            } else {
                                val isRtl = config.readMode == MangaReadMode.PAGED_RTL
                                when {
                                    xFrac < 0.28f -> stepForwardOrBackward(forward = isRtl)
                                    xFrac > 0.72f -> stepForwardOrBackward(forward = !isRtl)
                                    else -> showHud = true
                                }
                            }
                        },
                    )
                }
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x
                    translationY = panOffset.y
                },
        ) {
            when {
                loadingToc -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(12.dp))
                            Text("正在加载《${book.title}》目录...", color = canvasFgColor.copy(alpha = 0.8f), fontSize = 13.sp)
                        }
                    }
                }
                tocError.isNotEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Text(tocError, color = Color(0xFFEF5350), fontSize = 13.5.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { showSwitchSourceSheet = true }) {
                                    Text("一键换图源")
                                }
                                Button(onClick = onOpenSourcesPage) {
                                    Text("图源管理")
                                }
                            }
                        }
                    }
                }
                config.readMode == MangaReadMode.WEBTOON_VERTICAL -> {
                    // ═════════ Seamless Multi-Chapter Vertical Strip Reader ═════════
                    if (webtoonItems.isEmpty() && loadingChapterSet[activeChapterIdx] == true) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "正在加载 ${currentChapterObj?.title ?: "漫画画面"}...",
                                    color = canvasFgColor.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = webtoonListState,
                            userScrollEnabled = zoomScale <= 1.04f,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = config.horizontalPaddingDp.dp),
                            verticalArrangement = Arrangement.spacedBy(config.stripGapDp.dp),
                        ) {
                            items(
                                items = webtoonItems,
                                key = { it.itemKey },
                                contentType = {
                                    when (it) {
                                        is WebtoonStreamItem.PageItem -> "page"
                                        is WebtoonStreamItem.ChapterDivider -> "divider"
                                        is WebtoonStreamItem.ChapterError -> "error"
                                    }
                                },
                            ) { item ->
                                when (item) {
                                    is WebtoonStreamItem.ChapterDivider -> {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 18.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "— ${item.chapterTitle}（共 ${item.pageCount} 页） —",
                                                color = canvasFgColor.copy(alpha = 0.55f),
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                    is WebtoonStreamItem.PageItem -> {
                                        MangaSinglePageRenderer(
                                            page = item.page,
                                            pageNumber = item.pageIndex + 1,
                                            imageFit = MangaImageFit.FIT_WIDTH,
                                            fgColor = canvasFgColor,
                                            isWebtoonStrip = true,
                                        )
                                    }
                                    is WebtoonStreamItem.ChapterError -> {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 36.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = "${item.chapterTitle}：${item.message}",
                                                color = Color(0xFFEF5350),
                                                fontSize = 12.5.sp,
                                            )
                                            OutlinedButton(
                                                onClick = { requestLoadChapter(item.chapterIndex, force = true) },
                                            ) { Text("重试该话") }
                                        }
                                    }
                                }
                            }

                            if (loadingChapterSet[highestAppendedChapter] == true || highestAppendedChapter < chapters.lastIndex) {
                                item(key = "tail_loader") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 24.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (highestAppendedChapter < chapters.lastIndex) {
                                            LaunchedEffect(highestAppendedChapter) {
                                                val next = highestAppendedChapter + 1
                                                if (next in chapters.indices) {
                                                    highestAppendedChapter = next
                                                    requestLoadChapter(next)
                                                }
                                            }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "无缝衔接下一话...",
                                                color = canvasFgColor.copy(alpha = 0.65f),
                                                fontSize = 12.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Subtle floating top loading pill when scrolling up faster than network into an uncached previous chapter
                        if (!showHud &&
                            jumpSettled &&
                            lowestPrependedChapter > 0 &&
                            webtoonListState.firstVisibleItemIndex <= 2 &&
                            loadingChapterSet[lowestPrependedChapter - 1] == true
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(top = 8.dp),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.64f))
                                        .padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 1.8.dp,
                                        color = Color.White,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "正在衔接上一话：${chapters.getOrNull(lowestPrependedChapter - 1)?.title.orEmpty()}",
                                        color = Color.White.copy(alpha = 0.9f),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    // ═════════ Paged Reader (LTR / RTL Japanese / Instant) ═════════
                    val chErr = chapterErrors[activeChapterIdx]
                    when {
                        loadingChapterSet[activeChapterIdx] == true && currentChapterPages.isEmpty() -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        chErr != null && currentChapterPages.isEmpty() -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(chErr, color = Color(0xFFEF5350), fontSize = 13.sp)
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedButton(onClick = { requestLoadChapter(activeChapterIdx, force = true) }) {
                                        Text("重新加载")
                                    }
                                }
                            }
                        }
                        currentChapterPages.isNotEmpty() -> {
                            val safePage = if (pendingLastPageChapter == activeChapterIdx) {
                                currentChapterPages.lastIndex
                            } else {
                                activePageIdx.coerceIn(0, currentChapterPages.lastIndex)
                            }
                            if (config.readMode == MangaReadMode.PAGED_INSTANT) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = config.horizontalPaddingDp.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MangaSinglePageRenderer(
                                        page = currentChapterPages[safePage],
                                        pageNumber = safePage + 1,
                                        imageFit = config.imageFit,
                                        fgColor = canvasFgColor,
                                        isWebtoonStrip = false,
                                    )
                                }
                                LaunchedEffect(activeChapterIdx, safePage) {
                                    MangaStore.saveReadingProgress(
                                        book = book,
                                        chapterIndex = activeChapterIdx,
                                        chapterTitle = currentChapterObj?.title.orEmpty(),
                                        pageIndex = safePage,
                                        totalChapters = chapters.size,
                                    )
                                    MangaImageLoader.prefetchPagesToDisk(
                                        currentChapterPages.drop(safePage + 1).take(6),
                                    )
                                    if (safePage <= 3 && activeChapterIdx > 0) {
                                        loadedChapters[activeChapterIdx - 1]?.pages?.takeLast(4)?.let {
                                            MangaImageLoader.prefetchPagesToDisk(it)
                                        }
                                    }
                                }
                            } else {
                                // Key `PagerState` on `activeChapterIdx` so crossing chapter boundaries starts immediately on the target page without re-triggering sentinel slot 0!
                                androidx.compose.runtime.key(activeChapterIdx) {
                                    val hasPrevCh = activeChapterIdx > 0
                                    val hasNextCh = activeChapterIdx < chapters.lastIndex
                                    val leadOffset = if (hasPrevCh) 1 else 0
                                    val totalSlots = currentChapterPages.size + leadOffset + (if (hasNextCh) 1 else 0)
                                    val pagerState = rememberPagerState(
                                        initialPage = (safePage + leadOffset).coerceIn(0, (totalSlots - 1).coerceAtLeast(0)),
                                        pageCount = { totalSlots },
                                    )

                                    LaunchedEffect(safePage, currentChapterPages.size) {
                                        val desiredSlot = safePage + leadOffset
                                        if (pagerState.currentPage != desiredSlot && !pagerState.isScrollInProgress && desiredSlot in 0 until totalSlots) {
                                            pagerState.scrollToPage(desiredSlot)
                                        }
                                    }

                                    LaunchedEffect(pagerState.settledPage, currentChapterPages.size) {
                                        val slot = pagerState.settledPage
                                        if (hasPrevCh && slot == 0) {
                                            jumpToChapter(activeChapterIdx - 1, startAtLastPage = true)
                                        } else if (hasNextCh && slot == totalSlots - 1) {
                                            jumpToChapter(activeChapterIdx + 1, startAtLastPage = false)
                                        } else {
                                            val realPage = (slot - leadOffset).coerceIn(0, currentChapterPages.lastIndex)
                                            activePageIdx = realPage
                                            MangaStore.saveReadingProgress(
                                                book = book,
                                                chapterIndex = activeChapterIdx,
                                                chapterTitle = currentChapterObj?.title.orEmpty(),
                                                pageIndex = realPage,
                                                totalChapters = chapters.size,
                                            )
                                            MangaImageLoader.prefetchPagesToDisk(
                                                currentChapterPages.drop(realPage + 1).take(6),
                                            )
                                            if (realPage <= 3 && activeChapterIdx > 0) {
                                                loadedChapters[activeChapterIdx - 1]?.pages?.takeLast(4)?.let {
                                                    MangaImageLoader.prefetchPagesToDisk(it)
                                                }
                                            }
                                        }
                                    }

                                    HorizontalPager(
                                        state = pagerState,
                                        reverseLayout = config.readMode == MangaReadMode.PAGED_RTL,
                                        userScrollEnabled = zoomScale <= 1.04f,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = config.horizontalPaddingDp.dp),
                                    ) { slot ->
                                        when {
                                            hasPrevCh && slot == 0 -> {
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    Text("释放进入上一话", color = canvasFgColor.copy(alpha = 0.7f), fontSize = 13.sp)
                                                }
                                            }
                                            hasNextCh && slot == totalSlots - 1 -> {
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    Text("释放进入下一话", color = canvasFgColor.copy(alpha = 0.7f), fontSize = 13.sp)
                                                }
                                            }
                                            else -> {
                                                val realIdx = (slot - leadOffset).coerceIn(0, currentChapterPages.lastIndex)
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    MangaSinglePageRenderer(
                                                        page = currentChapterPages[realIdx],
                                                        pageNumber = realIdx + 1,
                                                        imageFit = config.imageFit,
                                                        fgColor = canvasFgColor,
                                                        isWebtoonStrip = false,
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

        // ─────────────────────── Eye-Care Warm Filter & Night Dim Overlays ───────────────────────
        if (config.warmEyeCare > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFB74D).copy(alpha = config.warmEyeCare * 0.36f)),
            )
        }
        if (config.nightDim > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = config.nightDim)),
            )
        }

        // ─────────────────────── Bottom-End Floating Status Capsule ───────────────────────
        if (config.showFloatingStatus && !showHud && !loadingToc) {
            val pageCount = currentChapterPages.size
            val statusText = buildString {
                append(currentChapterObj?.title?.take(14) ?: "第 ${activeChapterIdx + 1} 话")
                if (pageCount > 0) {
                    append(" · ")
                    append("${(activePageIdx + 1).coerceAtMost(pageCount)}/$pageCount")
                }
                append(" · ")
                append(clockText)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = 6.dp)
                    .clip(RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 4.dp, bottomEnd = 4.dp))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusText,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 10.5.sp,
                    maxLines = 1,
                )
            }
        }

        // ─────────────────────── Top Floating HUD Bar ───────────────────────
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xE6121418))
                    .statusBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${currentChapterObj?.title ?: "加载中"} · ${book.sourceName}",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = {
                        if (inShelf) {
                            MangaStore.removeFromBookshelf(book.mangaKey)
                            Toast.makeText(context, "已移出漫架", Toast.LENGTH_SHORT).show()
                        } else {
                            MangaStore.upsertBookshelf(
                                book.copy(
                                    inBookshelf = true,
                                    totalChapters = chapters.size,
                                    lastReadChapterIndex = activeChapterIdx,
                                    lastReadChapterTitle = currentChapterObj?.title.orEmpty(),
                                    lastReadPageIndex = activePageIdx,
                                    lastReadAt = System.currentTimeMillis(),
                                ),
                            )
                            Toast.makeText(context, "已加入漫架", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (inShelf) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                        contentDescription = "漫架收藏",
                        tint = if (inShelf) Color(0xFFFFD54F) else Color.White,
                    )
                }

                IconButton(
                    onClick = {
                        showHud = false
                        showSwitchSourceSheet = true
                    },
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = "换图源", tint = Color.White)
                }

                IconButton(
                    onClick = {
                        val toCache = chapters.drop(activeChapterIdx).take(10)
                        if (toCache.isNotEmpty()) {
                            MangaSourceCoordinator.startBatchDownload(context, book, toCache)
                            Toast.makeText(context, "开始后台缓存后续 ${toCache.size} 话高清原图", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = "缓存后续话次", tint = Color.White)
                }
            }
        }

        // ─────────────────────── Bottom Floating HUD Bar ───────────────────────
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xEB121418))
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Page Scrubbing Slider for current chapter
                if (currentChapterPages.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        IconButton(
                            enabled = activeChapterIdx > 0,
                            onClick = { jumpToChapter(activeChapterIdx - 1) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.SkipPrevious,
                                contentDescription = "上一话",
                                tint = if (activeChapterIdx > 0) Color.White else Color.White.copy(alpha = 0.35f),
                            )
                        }

                        val totalP = currentChapterPages.size
                        val curP = activePageIdx.coerceIn(0, totalP - 1)
                        Slider(
                            value = curP.toFloat(),
                            onValueChange = { raw ->
                                val targetP = raw.roundToInt().coerceIn(0, totalP - 1)
                                activePageIdx = targetP
                                if (config.readMode == MangaReadMode.WEBTOON_VERTICAL) {
                                    val idxInStream = webtoonItems.indexOfFirst {
                                        it is WebtoonStreamItem.PageItem &&
                                            it.chapterIndex == activeChapterIdx &&
                                            it.pageIndex == targetP
                                    }
                                    if (idxInStream >= 0) {
                                        scope.launch { webtoonListState.scrollToItem(idxInStream) }
                                    }
                                }
                            },
                            valueRange = 0f..(totalP - 1).toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${curP + 1}/$totalP",
                            color = Color.White,
                            fontSize = 12.sp,
                        )

                        IconButton(
                            enabled = activeChapterIdx < chapters.lastIndex,
                            onClick = { jumpToChapter(activeChapterIdx + 1) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.SkipNext,
                                contentDescription = "下一话",
                                tint = if (activeChapterIdx < chapters.lastIndex) Color.White else Color.White.copy(alpha = 0.35f),
                            )
                        }
                    }
                }

                // Bottom Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudBottomButton(
                        icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                        label = "目录 (${chapters.size})",
                        onClick = {
                            showHud = false
                            showTocSheet = true
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.SwapHoriz,
                        label = config.readMode.label,
                        onClick = {
                            val modes = MangaReadMode.entries
                            val nextMode = modes[(modes.indexOf(config.readMode) + 1) % modes.size]
                            MangaStore.updateReaderConfig { it.copy(readMode = nextMode) }
                            Toast.makeText(context, "已切换：${nextMode.label} (${nextMode.subtitle})", Toast.LENGTH_SHORT).show()
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.Refresh,
                        label = "重载本话",
                        onClick = {
                            showHud = false
                            requestLoadChapter(activeChapterIdx, force = true)
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.Tune,
                        label = "阅读工作台",
                        onClick = {
                            showHud = false
                            showWorkbench = true
                        },
                    )
                }
            }
        }
    }

    // ─────────────────────── Quick Chapter Drawer Sheet ───────────────────────
    if (showTocSheet) {
        var tocFilter by remember { mutableStateOf("") }
        var tocReverse by remember { mutableStateOf(false) }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val scheme = MaterialTheme.colorScheme
        val tocListState = rememberLazyListState(
            initialFirstVisibleItemIndex = (activeChapterIdx - 3).coerceAtLeast(0),
        )

        ModalBottomSheet(
            onDismissRequest = { showTocSheet = false },
            sheetState = sheetState,
            containerColor = scheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = adaptiveSheetHeight(0.76f))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "目录 (${chapters.size} 话)",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                    )
                    CompactMangaSearchBar(
                        query = tocFilter,
                        onQueryChange = { tocFilter = it },
                        onSearch = {},
                        placeholder = "搜话次",
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (tocReverse) "倒序" else "正序",
                        fontSize = 12.5.sp,
                        color = scheme.primary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { tocReverse = !tocReverse }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                val shown = remember(chapters, tocFilter, tocReverse) {
                    val base = if (tocFilter.isBlank()) chapters else chapters.filter { it.title.contains(tocFilter.trim(), true) }
                    if (tocReverse) base.reversed() else base
                }
                LazyColumn(
                    state = tocListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(shown, key = { "drawer_ch_${it.index}" }) { ch ->
                        val isCur = ch.index == activeChapterIdx
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isCur) scheme.primary.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable {
                                    showTocSheet = false
                                    jumpToChapter(ch.index)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = ch.title,
                                fontSize = 13.5.sp,
                                fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCur) scheme.primary else scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (loadedChapters.containsKey(ch.index)) {
                                MangaTagPill(text = "已预载", accent = Color(0xFF10B981))
                            }
                        }
                    }
                }
            }
        }
    }

    // ─────────────────────── Reader Workbench Sheet ───────────────────────
    if (showWorkbench) {
        MangaWorkbenchSheet(
            config = config,
            onDismiss = { showWorkbench = false },
        )
    }

    // ─────────────────────── Switch Source Sheet ───────────────────────
    if (showSwitchSourceSheet) {
        var loadingAlts by remember { mutableStateOf(true) }
        var alts by remember { mutableStateOf<List<MangaAlternativeMatch>>(emptyList()) }
        val scheme = MaterialTheme.colorScheme
        LaunchedEffect(book.mangaKey, activeChapterIdx) {
            loadingAlts = true
            val curTitle = currentChapterObj?.title.orEmpty()
            alts = runCatching {
                MangaSourceCoordinator.findAlternativeSources(context, book, activeChapterIdx, curTitle)
            }.getOrDefault(emptyList())
            loadingAlts = false
        }

        ModalBottomSheet(
            onDismissRequest = { showSwitchSourceSheet = false },
            containerColor = scheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = adaptiveSheetHeight(0.60f))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("跨图源无缝换源", fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                if (loadingAlts) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 20.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在全网已启用图源并发匹配同名话次...", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                    }
                } else if (alts.isEmpty()) {
                    Text(
                        "未匹配到其它同名漫画图源，可前往「漫画与图源」导入更多阅读 3.0 图源或 JS 图源。",
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                    ) {
                        items(alts, key = { it.source.id }) { alt ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(scheme.onSurface.copy(alpha = 0.045f))
                                    .clickable {
                                        val switched = alt.book.copy(
                                            lastReadChapterIndex = alt.matchedChapterIndex,
                                            lastReadChapterTitle = alt.chapters.getOrNull(alt.matchedChapterIndex)?.title.orEmpty(),
                                            lastReadPageIndex = 0,
                                        )
                                        if (inShelf) {
                                            MangaStore.replaceBookshelfSource(book.mangaKey, switched)
                                        }
                                        showSwitchSourceSheet = false
                                        MangaStore.openReader(switched)
                                        Toast.makeText(context, "已切换至 ${alt.source.name}", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(alt.source.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                                    Text(
                                        text = "共 ${alt.chapters.size} 话 · 对齐至：${alt.chapters.getOrNull(alt.matchedChapterIndex)?.title.orEmpty()}",
                                        fontSize = 11.5.sp,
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
        }
    }
}

/**
 * 单张漫画页渲染器（支持超长条漫多纹理分片无缝拼接 + 记忆真实宽高比零跳帧 + 单页失败原位重试）
 */
@Composable
private fun MangaSinglePageRenderer(
    page: MangaPage,
    pageNumber: Int,
    imageFit: MangaImageFit,
    fgColor: Color,
    isWebtoonStrip: Boolean,
) {
    val cacheKey = remember(page.imageUrl, page.localArchivePath, page.archiveEntryName) {
        MangaImageLoader.cacheKeyForPage(page)
    }
    var decoded by remember(cacheKey) {
        mutableStateOf<DecodedMangaImage?>(MangaImageLoader.getCachedDecoded(cacheKey))
    }
    var loadError by remember(cacheKey) { mutableStateOf("") }
    var retryTick by remember(cacheKey) { mutableIntStateOf(0) }

    LaunchedEffect(cacheKey, retryTick) {
        if (decoded == null || retryTick > 0) {
            loadError = ""
            runCatching {
                MangaImageLoader.loadPage(page, forceReload = retryTick > 0)
            }.onSuccess { img ->
                decoded = img
            }.onFailure { err ->
                loadError = err.message ?: "加载失败"
            }
        }
    }

    val current = decoded
    if (current != null && current.tiles.isNotEmpty()) {
        if (isWebtoonStrip || imageFit == MangaImageFit.FIT_WIDTH) {
            Column(Modifier.fillMaxWidth()) {
                for (tile in current.tiles) {
                    val tileRatio = (tile.width.toFloat() / tile.height.toFloat().coerceAtLeast(1f))
                        .coerceIn(0.05f, 8f)
                    Image(
                        bitmap = tile,
                        contentDescription = "第 $pageNumber 页",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(tileRatio),
                    )
                }
            }
        } else {
            val firstTile = current.tiles.first()
            val scaleMode = when (imageFit) {
                MangaImageFit.FIT_CONTAIN -> ContentScale.Fit
                MangaImageFit.FIT_HEIGHT -> ContentScale.FillHeight
                MangaImageFit.FIT_WIDTH -> ContentScale.FillWidth
            }
            Image(
                bitmap = firstTile,
                contentDescription = "第 $pageNumber 页",
                contentScale = scaleMode,
                modifier = if (imageFit == MangaImageFit.FIT_HEIGHT) {
                    Modifier.fillMaxHeight()
                } else {
                    Modifier.fillMaxSize()
                },
            )
        }
    } else {
        val rememberedRatio = MangaImageLoader.getRememberedAspectRatio(cacheKey, fallback = 0.70f)
        Box(
            modifier = if (isWebtoonStrip) {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(rememberedRatio)
            } else {
                Modifier.fillMaxSize()
            },
            contentAlignment = Alignment.Center,
        ) {
            if (loadError.isNotEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .border(0.8.dp, fgColor.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                        .clickable { retryTick++ }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text("第 $pageNumber 页加载失败", color = Color(0xFFEF5350), fontSize = 12.5.sp)
                    Text("点击重试", color = fgColor.copy(alpha = 0.75f), fontSize = 11.5.sp)
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "$pageNumber",
                        color = fgColor.copy(alpha = 0.28f),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = fgColor.copy(alpha = 0.45f),
                    )
                }
            }
        }
    }
}

@Composable
private fun HudBottomButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = Color.White.copy(alpha = 0.86f), fontSize = 11.sp)
    }
}

/**
 * 双指捏合缩放 + 放大态单指拖拽平移手势（在 `1.0x` 未放大且仅单指滑动时 **完全不消费事件**，确保 LazyColumn / HorizontalPager 原生惯性滚动 100% 丝滑）
 */
private fun Modifier.mangaZoomAndPanGesture(
    zoomScale: Float,
    panOffset: Offset,
    viewportSize: IntSize,
    onTransform: (Float, Offset) -> Unit,
): Modifier = pointerInput(viewportSize) {
    var currentScale = zoomScale
    var currentOffset = panOffset
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        currentScale = zoomScale
        currentOffset = panOffset
        do {
            val event = awaitPointerEvent()
            val pointerCount = event.changes.count { it.pressed }
            if (pointerCount >= 2 || currentScale > 1.04f) {
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                if (zoomChange != 1f || panChange != Offset.Zero) {
                    val newScale = (currentScale * zoomChange).coerceIn(1f, 3.6f)
                    val maxX = (viewportSize.width * (newScale - 1f)) / 2f
                    val maxY = (viewportSize.height * (newScale - 1f)) / 2f
                    val newOffset = if (newScale <= 1.02f) {
                        Offset.Zero
                    } else {
                        Offset(
                            x = (currentOffset.x + panChange.x).coerceIn(-maxX, maxX),
                            y = (currentOffset.y + panChange.y).coerceIn(-maxY, maxY),
                        )
                    }
                    currentScale = newScale
                    currentOffset = newOffset
                    onTransform(newScale, newOffset)
                    event.changes.forEach { ch ->
                        if (ch.positionChanged()) ch.consume()
                    }
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
