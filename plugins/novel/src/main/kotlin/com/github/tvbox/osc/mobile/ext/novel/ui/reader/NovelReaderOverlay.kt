package com.github.tvbox.osc.mobile.ext.novel.ui.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TextFormat
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.novel.model.AlternativeSourceMatch
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBookmark
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.PageTurnMode
import com.github.tvbox.osc.mobile.ext.novel.model.ReaderThemePreset
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ext.novel.tts.NovelTtsController
import com.github.tvbox.osc.mobile.ext.novel.ui.CompactNovelSearchBar
import com.github.tvbox.osc.mobile.ext.novel.ui.NovelBookCover
import com.github.tvbox.osc.mobile.ext.novel.ui.NovelTagPill
import com.github.tvbox.osc.mobile.extension.GlobalOverlayContext
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import com.github.tvbox.osc.mobile.ui.adaptive.horizontalSafePadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val PRELOAD_CHAPTERS_AHEAD = 5
private const val PRELOAD_CHAPTERS_BEHIND = 3

@Composable
fun NovelGlobalOverlay(
    overlayCtx: GlobalOverlayContext,
    onOpenSourcesPage: () -> Unit,
) {
    val activeBook by NovelTtsController.activeReaderBook.collectAsStateWithLifecycle()
    val ttsState by NovelTtsController.state.collectAsStateWithLifecycle()

    LaunchedEffect(overlayCtx.hostMediaActive) {
        if (overlayCtx.hostMediaActive) {
            NovelTtsController.onHostMediaBecameActive()
        }
    }

    if (activeBook != null) {
        NovelReaderFullOverlay(
            initialBook = activeBook!!,
            onClose = { NovelTtsController.closeReader() },
            onOpenSourcesPage = {
                NovelTtsController.closeReader()
                onOpenSourcesPage()
            },
        )
    } else if (ttsState.active && !ttsState.miniBarDismissed && !overlayCtx.hostMediaActive && ttsState.book != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = overlayCtx.sideStartClearance + 12.dp,
                    end = overlayCtx.sideEndClearance + 12.dp,
                    bottom = overlayCtx.bottomClearance + 8.dp,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            NovelTtsMiniBar(
                ttsState = ttsState,
                onOpenReader = { ttsState.book?.let { NovelTtsController.openReader(it) } },
            )
        }
    }
}

@Composable
private fun NovelTtsMiniBar(
    ttsState: com.github.tvbox.osc.mobile.ext.novel.tts.NovelTtsState,
    onOpenReader: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val book = ttsState.book ?: return

    var rotationDeg by remember(book.bookKey) { mutableFloatStateOf(0f) }
    LaunchedEffect(ttsState.playing, book.bookKey) {
        if (ttsState.playing) {
            while (isActive) {
                delay(32L)
                rotationDeg = (rotationDeg + 0.75f) % 360f
            }
        }
    }

    val progress = if (ttsState.paragraphs.isEmpty()) {
        0f
    } else {
        ((ttsState.paragraphIndex + 1).toFloat() / ttsState.paragraphs.size.toFloat()).coerceIn(0f, 1f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .shadow(10.dp, CircleShape)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHigh.copy(alpha = 0.96f))
            .border(0.8.dp, scheme.onSurface.copy(alpha = 0.10f), CircleShape)
            .clickable(onClick = onOpenReader)
            .padding(start = 7.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(42.dp),
            contentAlignment = Alignment.Center,
        ) {
            val ringTrack = scheme.onSurface.copy(alpha = 0.12f)
            val ringPrimary = scheme.primary
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 2.4.dp.toPx()
                drawArc(
                    color = ringTrack,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawArc(
                    color = ringPrimary,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            NovelBookCover(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                cornerRadius = 17.dp,
                modifier = Modifier
                    .size(33.dp)
                    .graphicsLayer { rotationZ = rotationDeg },
            )
        }

        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${book.title} · ${ttsState.chapterTitle}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = ttsState.currentParagraphText.ifBlank { "听书就绪，点击返回阅读器" },
                fontSize = 11.sp,
                color = scheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = { NovelTtsController.togglePlayPause(context) },
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = if (ttsState.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (ttsState.playing) "暂停听书" else "继续听书",
                tint = scheme.onSurface,
                modifier = Modifier.size(21.dp),
            )
        }

        IconButton(
            onClick = { NovelTtsController.dismissMiniBarAndStop() },
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "关闭听书状态条",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

/**
 * 沉浸式全屏小说阅读器：
 * - **上下滚动模式 (`SCROLL`)**：真正的无限连续章节长卷流！后续章节自动无缝拼接在下方，无需手动点「下一章」，滑入新章节时实时更新标题与阅读进度；
 * - **左右滑动 / 覆盖翻页 / 极速模式**：内存 + 磁盘双层提前预加载后续 5 章（+ 上一章），章末继续翻页 0ms 瞬切下一章首屏，零转圈等待！
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NovelReaderFullOverlay(
    initialBook: NovelBook,
    onClose: () -> Unit,
    onOpenSourcesPage: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val focusRequester = remember { FocusRequester() }

    val style by NovelStore.readerStyle.collectAsStateWithLifecycle()
    val bookshelf by NovelStore.bookshelf.collectAsStateWithLifecycle()
    val bookmarks by NovelStore.bookmarks.collectAsStateWithLifecycle()
    val ttsState by NovelTtsController.state.collectAsStateWithLifecycle()
    val cacheProgress by NovelSourceCoordinator.cacheProgress.collectAsStateWithLifecycle()
    val bgTocUpdate by NovelSourceCoordinator.tocBackgroundUpdates.collectAsStateWithLifecycle()

    var book by remember(initialBook.bookKey) {
        mutableStateOf(NovelStore.findBook(initialBook.bookKey) ?: initialBook)
    }
    val inShelf = bookshelf.any { it.bookKey == book.bookKey }

    var chapters by remember(book.bookKey) { mutableStateOf<List<NovelChapter>>(emptyList()) }
    var chapterIndex by remember(book.bookKey) { mutableIntStateOf(book.lastReadChapterIndex.coerceAtLeast(0)) }
    var currentPageIndex by remember(book.bookKey) { mutableIntStateOf(book.lastReadPageIndex.coerceAtLeast(0)) }
    var jumpToLastPageOnLoad by remember { mutableStateOf(false) }

    // Multi-chapter RAM cache (`chapterIndex -> NovelChapterContent`) + Continuous Stream Window
    val loadedChapters = remember(book.bookKey) { mutableStateMapOf<Int, NovelChapterContent>() }
    val failedPreloadChapters = remember(book.bookKey) { mutableStateMapOf<Int, String>() }
    val inFlightChapters = remember(book.bookKey) { mutableStateMapOf<Int, Boolean>() }
    val preloadSemaphore = remember(book.bookKey) { Semaphore(2) }
    var streamStartChapter by remember(book.bookKey) { mutableIntStateOf(book.lastReadChapterIndex.coerceAtLeast(0)) }
    var streamEndChapter by remember(book.bookKey) { mutableIntStateOf(book.lastReadChapterIndex.coerceAtLeast(0)) }
    var jumpGeneration by remember(book.bookKey) { mutableIntStateOf(0) }

    var loadingInitial by remember(book.bookKey) { mutableStateOf(true) }
    var loadingMoreTocInBg by remember(book.bookKey) { mutableStateOf(false) }
    var errorMsg by remember(book.bookKey) { mutableStateOf("") }

    // Seamlessly absorb remaining multi-page TOC chapters loaded in background without interrupting active reading!
    LaunchedEffect(bgTocUpdate) {
        val upd = bgTocUpdate ?: return@LaunchedEffect
        if (upd.first == book.bookKey && upd.second.second.size > chapters.size) {
            chapters = upd.second.second
            loadingMoreTocInBg = false
            book = book.copy(
                totalChapters = upd.second.second.size,
                latestChapterTitle = upd.second.second.lastOrNull()?.title ?: book.latestChapterTitle,
            )
        }
    }

    var showHud by remember { mutableStateOf(false) }
    var showTocDrawer by remember { mutableStateOf(false) }
    var showWorkbench by remember { mutableStateOf(false) }
    var showTtsSheet by remember { mutableStateOf(false) }
    var showSourceSwitchSheet by remember { mutableStateOf(false) }

    val (bgColor, fgColor) = resolveReaderColors(style)
    val isDarkReader = bgColor.luminance() < 0.35f
    val fontFamily = remember(style.fontChoice, style.activeCustomFontPath) { resolveReaderFontFamily(style) }

    var clockText by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        while (isActive) {
            clockText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            delay(15_000L)
        }
    }

    DisposableEffect(style.keepScreenOn, style.customBrightness) {
        val prevKeepOn = view.keepScreenOn
        view.keepScreenOn = style.keepScreenOn
        val activity = context.findActivity()
        val lp = activity?.window?.attributes
        val prevBrightness = lp?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (activity != null && lp != null) {
            lp.screenBrightness = if (style.customBrightness < 0f) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                style.customBrightness.coerceIn(0.03f, 1f)
            }
            activity.window.attributes = lp
        }
        onDispose {
            view.keepScreenOn = prevKeepOn
            if (activity != null) {
                val restoreLp = activity.window.attributes
                restoreLp.screenBrightness = prevBrightness
                activity.window.attributes = restoreLp
            }
        }
    }

    fun persistProgress(chIdx: Int = chapterIndex, pageIdx: Int = currentPageIndex) {
        val chTitle = loadedChapters[chIdx]?.title ?: chapters.getOrNull(chIdx)?.title ?: book.lastReadChapterTitle
        val updated = book.copy(
            totalChapters = chapters.size.coerceAtLeast(book.totalChapters),
            lastReadChapterIndex = chIdx,
            lastReadChapterTitle = chTitle,
            lastReadPageIndex = pageIdx,
        )
        book = updated
        NovelStore.recordReadingProgress(updated)
    }

    BackHandler {
        when {
            showWorkbench -> showWorkbench = false
            showTocDrawer -> showTocDrawer = false
            showTtsSheet -> showTtsSheet = false
            showSourceSwitchSheet -> showSourceSwitchSheet = false
            showHud -> showHud = false
            else -> {
                persistProgress()
                onClose()
            }
        }
    }

    // Explicit Jump (TOC / HUD Slider / Paginated Chapter Boundary)
    fun jumpToChapter(targetIdx: Int, startAtLastPage: Boolean = false, resetScrollStream: Boolean = true) {
        if (chapters.isEmpty()) return
        if (targetIdx < 0) {
            Toast.makeText(context, "已经是第一章", Toast.LENGTH_SHORT).show()
            return
        }
        if (targetIdx > chapters.lastIndex) {
            Toast.makeText(context, "已经是最后一章", Toast.LENGTH_SHORT).show()
            return
        }
        jumpToLastPageOnLoad = startAtLastPage
        currentPageIndex = 0
        chapterIndex = targetIdx
        if (resetScrollStream) {
            streamStartChapter = targetIdx
            streamEndChapter = targetIdx
            jumpGeneration++
        }
    }

    // Sync chapter index when background TTS auto-advances
    LaunchedEffect(ttsState.chapterIndex, ttsState.book?.bookKey) {
        if (ttsState.active && ttsState.book?.bookKey == book.bookKey && ttsState.chapterIndex != chapterIndex) {
            jumpToChapter(ttsState.chapterIndex, resetScrollStream = style.pageTurnMode != PageTurnMode.SCROLL)
        }
    }

    // Helper to preload a single chapter into RAM (`loadedChapters`) + Disk (`NovelStore`).
    // `urgent = true` bypasses the background semaphore when the user actively reaches a stream boundary!
    fun requestPreloadChapter(idx: Int, urgent: Boolean = false, forceRetry: Boolean = false) {
        if (chapters.isEmpty() || idx !in chapters.indices) return
        if (!forceRetry && (loadedChapters.containsKey(idx) || inFlightChapters[idx] == true)) return
        if (forceRetry) failedPreloadChapters.remove(idx)
        inFlightChapters[idx] = true
        val targetCh = chapters[idx]
        val currentBookSnapshot = book
        scope.launch {
            try {
                if (urgent) {
                    if (!loadedChapters.containsKey(idx) || forceRetry) {
                        val content = NovelSourceCoordinator.loadChapterContent(context, currentBookSnapshot, targetCh)
                        loadedChapters[idx] = content
                        failedPreloadChapters.remove(idx)
                    }
                } else {
                    preloadSemaphore.withPermit {
                        if (!loadedChapters.containsKey(idx)) {
                            val content = NovelSourceCoordinator.loadChapterContent(context, currentBookSnapshot, targetCh)
                            loadedChapters[idx] = content
                            failedPreloadChapters.remove(idx)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                failedPreloadChapters[idx] = err.message ?: "章节加载失败"
            } finally {
                inFlightChapters.remove(idx)
            }
        }
    }

    fun preloadBidirectionalNeighbors(centerIdx: Int) {
        if (chapters.isEmpty()) return
        val maxSpan = maxOf(PRELOAD_CHAPTERS_AHEAD, PRELOAD_CHAPTERS_BEHIND)
        for (step in 1..maxSpan) {
            if (step <= PRELOAD_CHAPTERS_BEHIND && centerIdx - step >= 0) {
                requestPreloadChapter(centerIdx - step)
            }
            if (step <= PRELOAD_CHAPTERS_AHEAD && centerIdx + step <= chapters.lastIndex) {
                requestPreloadChapter(centerIdx + step)
            }
        }
    }

    // 1. Fast-Start TOC + Active `chapterIndex` Content (Page 1 of TOC renders Chapter 1 in ~350ms!)
    LaunchedEffect(book.bookKey, chapterIndex, jumpGeneration) {
        errorMsg = ""
        if (chapters.isNotEmpty() && loadedChapters.containsKey(chapterIndex)) {
            loadingInitial = false
            persistProgress(chapterIndex, if (jumpToLastPageOnLoad) 0 else currentPageIndex)
        } else {
            loadingInitial = true
            try {
                val allChs = if (chapters.isEmpty()) {
                    val fastToc = NovelSourceCoordinator.loadBookDetailAndChaptersFastStart(
                        context = context,
                        book = book,
                        neededChapterIndex = chapterIndex,
                    )
                    book = fastToc.book
                    chapters = fastToc.chapters
                    loadingMoreTocInBg = fastToc.loadingMorePagesInBackground
                    fastToc.chapters
                } else {
                    chapters
                }
                if (allChs.isEmpty()) error("当前书源未返回章节目录，请点击下方「一键换源」切换可用书源")
                val safeIdx = chapterIndex.coerceIn(0, allChs.lastIndex)
                if (safeIdx != chapterIndex) {
                    chapterIndex = safeIdx
                    streamStartChapter = safeIdx
                    streamEndChapter = safeIdx
                }
                val content = loadedChapters[safeIdx]
                    ?: NovelSourceCoordinator.loadChapterContent(context, book, allChs[safeIdx]).also {
                        loadedChapters[safeIdx] = it
                    }
                loadingInitial = false
                persistProgress(safeIdx, if (jumpToLastPageOnLoad) 0 else currentPageIndex)
                if (content.isPreviewOrLocked) return@LaunchedEffect
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                errorMsg = err.message ?: "章节正文加载失败"
                loadingInitial = false
                return@LaunchedEffect
            }
        }

        // 2. ONLY AFTER active chapter is rendered (`loadingInitial == false`), interleave bidirectional preloads (-1, +1, -2, +2, -3, +3..+5)
        // so scrolling/flipping either UPWARDS or DOWNWARDS after jumping to any chapter always has preloaded chapters ready!
        val currentContent = loadedChapters[chapterIndex]
        if (currentContent != null && !currentContent.isPreviewOrLocked && chapters.isNotEmpty()) {
            preloadBidirectionalNeighbors(chapterIndex)
        }
    }

    // Automatically extend continuous `streamEndChapter` whenever the next chapter after `streamEndChapter` is ready
    // and is within `chapterIndex + 2`, so scrolling down ALWAYS has at least 2 full upcoming chapters seamlessly attached!
    val nextAfterStreamReady = loadedChapters.containsKey(streamEndChapter + 1)
    LaunchedEffect(style.pageTurnMode, chapterIndex, streamEndChapter, nextAfterStreamReady, chapters.size) {
        if (style.pageTurnMode == PageTurnMode.SCROLL && chapters.isNotEmpty()) {
            val currentStreamTailContent = loadedChapters[streamEndChapter]
            if (currentStreamTailContent != null && !currentStreamTailContent.isPreviewOrLocked) {
                val desiredTail = (chapterIndex + 2).coerceAtMost(chapters.lastIndex)
                if (streamEndChapter < desiredTail) {
                    val nextIdx = streamEndChapter + 1
                    if (loadedChapters.containsKey(nextIdx)) {
                        streamEndChapter = nextIdx
                    } else {
                        requestPreloadChapter(nextIdx)
                    }
                }
            }
        }
    }

    val bodyTextStyle = remember(style.fontSizeSp, style.fontWeight, style.letterSpacingSp, style.lineHeightMultiplier, fontFamily, fgColor) {
        TextStyle(
            color = fgColor,
            fontSize = style.fontSizeSp.sp,
            fontWeight = FontWeight(style.fontWeight),
            fontFamily = fontFamily,
            letterSpacing = style.letterSpacingSp.sp,
            lineHeight = (style.fontSizeSp * style.lineHeightMultiplier).sp,
        )
    }
    val titleTextStyle = remember(style.fontSizeSp, fontFamily, fgColor) {
        TextStyle(
            color = fgColor,
            fontSize = (style.fontSizeSp * 1.24f).sp,
            fontWeight = FontWeight.Bold,
            fontFamily = fontFamily,
            lineHeight = (style.fontSizeSp * 1.65f).sp,
        )
    }

    val activeChapterContent = loadedChapters[chapterIndex]
    val activeTtsChapter = if (ttsState.active && ttsState.book?.bookKey == book.bookKey) ttsState.chapterIndex else -2
    val activeTtsParagraph = if (activeTtsChapter >= 0) ttsState.paragraphIndex else -2

    var pageTurnAction by remember { mutableStateOf<((Int) -> Unit)?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (style.volumeKeyPageTurn &&
                    !showHud && !showTocDrawer && !showWorkbench && !showTtsSheet && !showSourceSwitchSheet
                ) {
                    val code = keyEvent.nativeKeyEvent.keyCode
                    if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP) {
                        if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                            val dir = if (code == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1
                            pageTurnAction?.invoke(dir)
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                false
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .horizontalSafePadding(),
        ) {
            if (style.showStatusFooter) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = style.horizontalPaddingDp.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeChapterContent?.title ?: chapters.getOrNull(chapterIndex)?.title ?: book.title,
                        color = fgColor.copy(alpha = 0.48f),
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (cacheProgress.active && cacheProgress.bookKey == book.bookKey) {
                        Text(
                            text = "缓存 ${cacheProgress.completed}/${cacheProgress.total}",
                            color = fgColor.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                        )
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(
                        horizontal = style.horizontalPaddingDp.dp,
                        vertical = (style.verticalPaddingDp * 0.5f).dp,
                    ),
            ) {
                val widthPx = with(density) { maxWidth.roundToPx() }
                val heightPx = with(density) { maxHeight.roundToPx() }
                val lineHeightPx = with(density) { (style.fontSizeSp * style.lineHeightMultiplier).sp.toPx() }
                val paraSpacingPx = with(density) { style.paragraphSpacingDp.dp.toPx() }

                when {
                    loadingInitial && activeChapterContent == null -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = fgColor.copy(alpha = 0.7f), strokeWidth = 2.4.dp)
                                Spacer(Modifier.height(10.dp))
                                Text("正在加载章节正文…", color = fgColor.copy(alpha = 0.65f), fontSize = 13.sp)
                            }
                        }
                    }
                    errorMsg.isNotEmpty() && activeChapterContent == null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { showHud = !showHud },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Text(errorMsg, color = fgColor.copy(alpha = 0.8f), fontSize = 14.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(onClick = { jumpGeneration++ }) {
                                        Text("重试")
                                    }
                                    Button(onClick = { showSourceSwitchSheet = true }) {
                                        Text("一键换源")
                                    }
                                }
                            }
                        }
                    }
                    activeChapterContent != null -> {
                        if (style.pageTurnMode == PageTurnMode.SCROLL) {
                            // ──────────────────── Seamless Bidirectional Multi-Chapter Scroll Stream ────────────────────
                            val listState = rememberLazyListState()
                            var scrollJumpSettled by remember(jumpGeneration) { mutableStateOf(false) }
                            LaunchedEffect(jumpGeneration) {
                                scrollJumpSettled = false
                                listState.scrollToItem(0, 0)
                                withFrameNanos { }
                                scrollJumpSettled = true
                            }

                            // Track visible chapter index automatically as user scrolls up or down across chapters!
                            val visibleChapterFromScroll by remember {
                                derivedStateOf {
                                    val visible = listState.layoutInfo.visibleItemsInfo
                                    if (visible.isEmpty()) return@derivedStateOf null
                                    val focusY = listState.layoutInfo.viewportEndOffset / 3
                                    val best = visible
                                        .filter { it.key.toString().startsWith("ch_") }
                                        .minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - focusY) }
                                        ?: visible.firstOrNull { it.key.toString().startsWith("ch_") }
                                    best?.key?.toString()?.removePrefix("ch_")?.substringBefore('_')?.toIntOrNull()
                                }
                            }
                            LaunchedEffect(visibleChapterFromScroll, scrollJumpSettled) {
                                val vis = visibleChapterFromScroll
                                if (scrollJumpSettled && vis != null && vis != chapterIndex && vis in chapters.indices) {
                                    chapterIndex = vis
                                    persistProgress(vis, 0)
                                }
                            }

                            // Detect approaching top of current stream to seamlessly prepend earlier chapters infinitely back to Chapter 1!
                            val nearStreamTop by remember {
                                derivedStateOf {
                                    val info = listState.layoutInfo
                                    val firstVis = info.visibleItemsInfo.firstOrNull()?.index ?: Int.MAX_VALUE
                                    info.totalItemsCount > 0 && firstVis <= 32
                                }
                            }
                            val prevStreamCandidateIdx = (streamStartChapter - 1).coerceAtLeast(0)
                            val prevStreamCandidateReady = streamStartChapter > 0 &&
                                (loadedChapters.containsKey(prevStreamCandidateIdx) || failedPreloadChapters.containsKey(prevStreamCandidateIdx))

                            LaunchedEffect(
                                scrollJumpSettled,
                                nearStreamTop,
                                streamStartChapter,
                                prevStreamCandidateReady,
                                chapters.size,
                            ) {
                                if (!scrollJumpSettled || chapters.isEmpty() || streamStartChapter <= 0) return@LaunchedEffect
                                val prevIdx = streamStartChapter - 1
                                requestPreloadChapter(prevIdx, urgent = nearStreamTop)
                                if (nearStreamTop) {
                                    if (prevIdx - 1 >= 0) requestPreloadChapter(prevIdx - 1)
                                    if (prevIdx - 2 >= 0) requestPreloadChapter(prevIdx - 2)
                                    if (prevIdx - 3 >= 0) requestPreloadChapter(prevIdx - 3)
                                }
                                if (nearStreamTop && (loadedChapters.containsKey(prevIdx) || failedPreloadChapters.containsKey(prevIdx))) {
                                    val savedAnchorKey = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.toString()
                                    val savedScrollOffset = listState.firstVisibleItemScrollOffset
                                    streamStartChapter = prevIdx
                                    withFrameNanos { }
                                    val afterFirstKey = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.toString()
                                    if (savedAnchorKey != null && afterFirstKey != savedAnchorKey) {
                                        // Locate exact new index of `savedAnchorKey` in the prepended stream
                                        var targetIdx = 0
                                        var found = false
                                        for (c in streamStartChapter..streamEndChapter) {
                                            val cc = loadedChapters[c]
                                            if (cc != null) {
                                                if ("ch_${c}_title" == savedAnchorKey) { found = true; break }
                                                targetIdx += 1
                                                val pMatch = cc.paragraphs.indices.firstOrNull { "ch_${c}_p_$it" == savedAnchorKey }
                                                if (pMatch != null) {
                                                    targetIdx += pMatch
                                                    found = true
                                                    break
                                                }
                                                targetIdx += cc.paragraphs.size
                                                if (cc.isPreviewOrLocked) {
                                                    if ("ch_${c}_guide" == savedAnchorKey) { found = true; break }
                                                    targetIdx += 1
                                                }
                                            } else if (failedPreloadChapters.containsKey(c)) {
                                                if ("ch_${c}_title" == savedAnchorKey) { found = true; break }
                                                targetIdx += 1
                                            }
                                        }
                                        if (found) {
                                            listState.scrollToItem(targetIdx, savedScrollOffset)
                                        }
                                    }
                                }
                            }

                            // Also detect approaching tail of current stream to immediately append next preloaded chapter
                            val nearStreamBottom by remember {
                                derivedStateOf {
                                    val info = listState.layoutInfo
                                    val total = info.totalItemsCount
                                    val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                                    total > 0 && lastVis >= total - 18
                                }
                            }
                            val nextStreamReady = chapters.isNotEmpty() &&
                                streamEndChapter < chapters.lastIndex &&
                                loadedChapters.containsKey(streamEndChapter + 1)
                            LaunchedEffect(nearStreamBottom, streamEndChapter, nextStreamReady, chapters.size) {
                                if (nearStreamBottom && chapters.isNotEmpty() && streamEndChapter < chapters.lastIndex) {
                                    val tailContent = loadedChapters[streamEndChapter]
                                    if (tailContent != null && !tailContent.isPreviewOrLocked) {
                                        val nextIdx = streamEndChapter + 1
                                        if (loadedChapters.containsKey(nextIdx)) {
                                            streamEndChapter = nextIdx
                                        } else {
                                            requestPreloadChapter(nextIdx, urgent = true)
                                        }
                                    }
                                }
                            }

                            pageTurnAction = { dir ->
                                scope.launch {
                                    val delta = if (dir > 0) 1 else -1
                                    val target = (listState.firstVisibleItemIndex + delta * 5).coerceAtLeast(0)
                                    listState.animateScrollToItem(target)
                                }
                            }

                            val indentPrefix = if (style.firstLineIndent) "\u3000\u3000" else ""

                            Box(Modifier.fillMaxSize()) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            detectTapGestures { offset ->
                                                val h = size.height.toFloat()
                                                if (offset.y in (h * 0.30f)..(h * 0.70f)) {
                                                    showHud = !showHud
                                                }
                                            }
                                        },
                                    verticalArrangement = Arrangement.spacedBy(style.paragraphSpacingDp.dp),
                                    contentPadding = PaddingValues(vertical = 8.dp),
                                ) {
                                    // Render every consecutive chapter in `streamStartChapter .. streamEndChapter` seamlessly
                                    // with invariant item keys per chapter so upward prepending never causes layout jumps!
                                    for (cIdx in streamStartChapter..streamEndChapter) {
                                        val cContent = loadedChapters[cIdx]
                                        val failErr = failedPreloadChapters[cIdx]
                                        if (cContent == null) {
                                            if (failErr != null) {
                                                item(key = "ch_${cIdx}_title") {
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(vertical = 18.dp),
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Text(
                                                            text = "${chapters.getOrNull(cIdx)?.title.orEmpty()}：$failErr",
                                                            color = fgColor.copy(alpha = 0.65f),
                                                            fontSize = 12.5.sp,
                                                        )
                                                        OutlinedButton(
                                                            onClick = { requestPreloadChapter(cIdx, urgent = true, forceRetry = true) },
                                                        ) {
                                                            Text("重试该章")
                                                        }
                                                    }
                                                }
                                            }
                                            continue
                                        }

                                        item(key = "ch_${cIdx}_title") {
                                            Column(Modifier.fillMaxWidth()) {
                                                if (cIdx > streamStartChapter) {
                                                    HorizontalDivider(
                                                        color = fgColor.copy(alpha = 0.12f),
                                                        modifier = Modifier.padding(top = 20.dp, bottom = 14.dp),
                                                    )
                                                }
                                                Text(
                                                    text = cContent.title,
                                                    style = titleTextStyle,
                                                    modifier = Modifier.padding(bottom = 10.dp),
                                                )
                                            }
                                        }

                                    itemsIndexed(
                                        items = cContent.paragraphs,
                                        key = { pIdx, _ -> "ch_${cIdx}_p_$pIdx" },
                                    ) { pIdx, para ->
                                        val isSpeaking = (cIdx == activeTtsChapter && pIdx == activeTtsParagraph)
                                        Text(
                                            text = indentPrefix + para,
                                            style = bodyTextStyle,
                                            modifier = if (isSpeaking) {
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(fgColor.copy(alpha = 0.10f))
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            } else {
                                                Modifier.fillMaxWidth()
                                            },
                                        )
                                    }

                                    if (cContent.isPreviewOrLocked) {
                                        item(key = "ch_${cIdx}_guide") {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Button(onClick = { showSourceSwitchSheet = true }) {
                                                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("换源阅读")
                                                }
                                                OutlinedButton(onClick = onOpenSourcesPage) {
                                                    Text("导入书源 / 健康检测")
                                                }
                                            }
                                        }
                                    }
                                }

                                // Stream Tail Status (auto-loading next chapter or end of book)
                                item(key = "stream_tail_status") {
                                    val tailContent = loadedChapters[streamEndChapter]
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 22.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        when {
                                            tailContent?.isPreviewOrLocked == true -> {}
                                            chapters.isNotEmpty() && streamEndChapter < chapters.lastIndex -> {
                                                LaunchedEffect(streamEndChapter) {
                                                    requestPreloadChapter(streamEndChapter + 1)
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    CircularProgressIndicator(
                                                        color = fgColor.copy(alpha = 0.55f),
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp,
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                    Text(
                                                        text = "正在衔接下一章：${chapters.getOrNull(streamEndChapter + 1)?.title.orEmpty()}",
                                                        color = fgColor.copy(alpha = 0.55f),
                                                        fontSize = 12.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            else -> {
                                                Text(
                                                    text = "— 已读至全书最新章节 —",
                                                    color = fgColor.copy(alpha = 0.45f),
                                                    fontSize = 12.sp,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // Floating top loading capsule when scrolling upwards faster than network into an uncached earlier chapter
                            if (!showHud &&
                                scrollJumpSettled &&
                                streamStartChapter > 0 &&
                                listState.firstVisibleItemIndex <= 2 &&
                                inFlightChapters[streamStartChapter - 1] == true
                            ) {
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 6.dp)
                                        .clip(CircleShape)
                                        .background(fgColor.copy(alpha = 0.10f))
                                        .padding(horizontal = 12.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        color = fgColor.copy(alpha = 0.65f),
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 1.8.dp,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "正在衔接上一章：${chapters.getOrNull(streamStartChapter - 1)?.title.orEmpty()}",
                                        color = fgColor.copy(alpha = 0.72f),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            }
                        } else {
                            // ──────────────────── 2D Exact Paginated Modes: COVER / SLIDE / INSTANT ────────────────────
                            val content = activeChapterContent
                            val pages = remember(
                                content.chapterIndex,
                                content.paragraphs,
                                widthPx,
                                heightPx,
                                bodyTextStyle,
                                titleTextStyle,
                                style.firstLineIndent,
                                paraSpacingPx,
                            ) {
                                ReaderPaginator.paginateWithMeasurer(
                                    measurer = measurer,
                                    chapterIndex = content.chapterIndex,
                                    chapterTitle = content.title,
                                    paragraphs = content.paragraphs,
                                    bodyStyle = bodyTextStyle,
                                    titleStyle = titleTextStyle,
                                    availableWidthPx = widthPx,
                                    availableHeightPx = heightPx,
                                    lineHeightPx = lineHeightPx,
                                    titleBottomGapPx = paraSpacingPx * 1.4f,
                                    paragraphSpacingPx = paraSpacingPx,
                                    firstLineIndent = style.firstLineIndent,
                                )
                            }

                            LaunchedEffect(pages.size, content.chapterIndex) {
                                if (pages.isNotEmpty()) {
                                    if (jumpToLastPageOnLoad) {
                                        currentPageIndex = pages.lastIndex
                                        jumpToLastPageOnLoad = false
                                    } else {
                                        currentPageIndex = currentPageIndex.coerceIn(0, pages.lastIndex)
                                    }
                                }
                            }

                            val currentChTtsPara = if (activeTtsChapter == chapterIndex) activeTtsParagraph else -2
                            LaunchedEffect(currentChTtsPara, pages) {
                                if (currentChTtsPara >= 0 && pages.isNotEmpty()) {
                                    val matchPage = pages.indexOfFirst { slice ->
                                        slice.lines.any { it.paragraphIndex == currentChTtsPara }
                                    }
                                    if (matchPage >= 0 && matchPage != currentPageIndex) {
                                        currentPageIndex = matchPage
                                    }
                                }
                            }

                            fun stepPage(delta: Int) {
                                if (pages.isEmpty()) return
                                if (showHud) {
                                    showHud = false
                                    return
                                }
                                val next = currentPageIndex + delta
                                when {
                                    next in pages.indices -> {
                                        currentPageIndex = next
                                        persistProgress(chapterIndex, next)
                                    }
                                    next < 0 -> jumpToChapter(chapterIndex - 1, startAtLastPage = true)
                                    else -> jumpToChapter(chapterIndex + 1, startAtLastPage = false)
                                }
                            }

                            pageTurnAction = { dir -> stepPage(dir) }

                            val effectivePageIndex = if (jumpToLastPageOnLoad && pages.isNotEmpty()) {
                                pages.lastIndex
                            } else {
                                currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                            }

                            if (style.pageTurnMode == PageTurnMode.SLIDE && pages.isNotEmpty()) {
                                androidx.compose.runtime.key(content.chapterIndex) {
                                    val pagerState = rememberPagerState(
                                        initialPage = effectivePageIndex,
                                        pageCount = { pages.size },
                                    )
                                    LaunchedEffect(effectivePageIndex) {
                                        if (pagerState.currentPage != effectivePageIndex) {
                                            pagerState.scrollToPage(effectivePageIndex)
                                        }
                                    }
                                    LaunchedEffect(pagerState.currentPage) {
                                        if (!jumpToLastPageOnLoad && currentPageIndex != pagerState.currentPage) {
                                            currentPageIndex = pagerState.currentPage
                                            persistProgress(chapterIndex, pagerState.currentPage)
                                        }
                                    }
                                    // Seamless swipe across chapter boundary at first/last page!
                                    var edgeSwipeDx by remember(currentPageIndex) { mutableFloatStateOf(0f) }
                                    HorizontalPager(
                                        state = pagerState,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .pointerInput(pages.size, chapterIndex, currentPageIndex) {
                                                detectTapGestures { pos ->
                                                    val w = size.width.toFloat()
                                                    when {
                                                        pos.x < w * 0.30f -> stepPage(-1)
                                                        pos.x > w * 0.70f -> stepPage(1)
                                                        else -> showHud = !showHud
                                                    }
                                                }
                                            }
                                            .pointerInput(pages.size, chapterIndex, pagerState.currentPage) {
                                                detectHorizontalDragGestures(
                                                    onDragStart = { edgeSwipeDx = 0f },
                                                    onHorizontalDrag = { _, dragAmount -> edgeSwipeDx += dragAmount },
                                                    onDragEnd = {
                                                        val threshold = size.width * 0.15f
                                                        if (pagerState.currentPage == pages.lastIndex && edgeSwipeDx < -threshold) {
                                                            stepPage(1)
                                                        } else if (pagerState.currentPage == 0 && edgeSwipeDx > threshold) {
                                                            stepPage(-1)
                                                        }
                                                    },
                                                )
                                            },
                                    ) { pIdx ->
                                        PaginatedPageCanvas(
                                            slice = pages[pIdx],
                                            bodyStyle = bodyTextStyle,
                                            titleStyle = titleTextStyle,
                                            fgColor = fgColor,
                                            paragraphSpacingDp = style.paragraphSpacingDp,
                                            activeTtsParagraph = currentChTtsPara,
                                            isPreviewGuide = content.isPreviewOrLocked,
                                            onSwitchSource = { showSourceSwitchSheet = true },
                                            onOpenSourcesPage = onOpenSourcesPage,
                                        )
                                    }
                                }
                            } else if (pages.isNotEmpty()) {
                                val coverDragPx = remember { Animatable(0f) }
                                var dragDirection by remember { mutableIntStateOf(0) }
                                val safeIdx = effectivePageIndex

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(pages.size, safeIdx, style.pageTurnMode, chapterIndex) {
                                            detectTapGestures { pos ->
                                                val w = size.width.toFloat()
                                                val h = size.height.toFloat()
                                                val goPrev = pos.x < w * 0.30f || (pos.x in (w * 0.30f)..(w * 0.70f) && pos.y < h * 0.20f)
                                                val goNext = pos.x > w * 0.70f || (pos.x in (w * 0.30f)..(w * 0.70f) && pos.y > h * 0.80f)
                                                when {
                                                    goPrev -> {
                                                        if (style.pageTurnMode == PageTurnMode.COVER && safeIdx > 0) {
                                                            scope.launch {
                                                                dragDirection = -1
                                                                coverDragPx.snapTo(-w)
                                                                coverDragPx.animateTo(0f, tween(200, easing = LinearEasing))
                                                                dragDirection = 0
                                                                stepPage(-1)
                                                            }
                                                        } else {
                                                            stepPage(-1)
                                                        }
                                                    }
                                                    goNext -> {
                                                        if (style.pageTurnMode == PageTurnMode.COVER && safeIdx + 1 < pages.size) {
                                                            scope.launch {
                                                                dragDirection = 1
                                                                coverDragPx.snapTo(0f)
                                                                coverDragPx.animateTo(-w, tween(200, easing = LinearEasing))
                                                                coverDragPx.snapTo(0f)
                                                                dragDirection = 0
                                                                stepPage(1)
                                                            }
                                                        } else {
                                                            stepPage(1)
                                                        }
                                                    }
                                                    else -> showHud = !showHud
                                                }
                                            }
                                        }
                                        .pointerInput(pages.size, safeIdx, style.pageTurnMode, chapterIndex) {
                                            if (style.pageTurnMode != PageTurnMode.COVER) return@pointerInput
                                            var accDx = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = { accDx = 0f },
                                                onHorizontalDrag = { _, dragAmount ->
                                                    accDx += dragAmount
                                                    val w = size.width.toFloat()
                                                    if (accDx < 0f && safeIdx + 1 < pages.size) {
                                                        dragDirection = 1
                                                        scope.launch { coverDragPx.snapTo(accDx.coerceIn(-w, 0f)) }
                                                    } else if (accDx > 0f && safeIdx > 0) {
                                                        dragDirection = -1
                                                        scope.launch { coverDragPx.snapTo((-w + accDx).coerceIn(-w, 0f)) }
                                                    }
                                                },
                                                onDragEnd = {
                                                    val w = size.width.toFloat()
                                                    scope.launch {
                                                        if (accDx < -w * 0.15f) {
                                                            if (safeIdx + 1 < pages.size) {
                                                                coverDragPx.animateTo(-w, tween(150))
                                                            }
                                                            coverDragPx.snapTo(0f)
                                                            dragDirection = 0
                                                            stepPage(1)
                                                        } else if (accDx > w * 0.15f) {
                                                            if (safeIdx > 0) {
                                                                coverDragPx.animateTo(0f, tween(150))
                                                            }
                                                            coverDragPx.snapTo(0f)
                                                            dragDirection = 0
                                                            stepPage(-1)
                                                        } else {
                                                            val snapBack = if (dragDirection == -1) -w else 0f
                                                            coverDragPx.animateTo(snapBack, tween(130))
                                                            coverDragPx.snapTo(0f)
                                                            dragDirection = 0
                                                        }
                                                    }
                                                },
                                                onDragCancel = {
                                                    scope.launch {
                                                        coverDragPx.snapTo(0f)
                                                        dragDirection = 0
                                                    }
                                                },
                                            )
                                        },
                                ) {
                                    if (dragDirection == 1 && safeIdx + 1 < pages.size) {
                                        Box(Modifier.fillMaxSize().background(bgColor)) {
                                            PaginatedPageCanvas(
                                                slice = pages[safeIdx + 1],
                                                bodyStyle = bodyTextStyle,
                                                titleStyle = titleTextStyle,
                                                fgColor = fgColor,
                                                paragraphSpacingDp = style.paragraphSpacingDp,
                                                activeTtsParagraph = currentChTtsPara,
                                                isPreviewGuide = content.isPreviewOrLocked,
                                                onSwitchSource = { showSourceSwitchSheet = true },
                                                onOpenSourcesPage = onOpenSourcesPage,
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .offset { IntOffset(coverDragPx.value.roundToInt(), 0) }
                                                .shadow(14.dp)
                                                .background(bgColor),
                                        ) {
                                            PaginatedPageCanvas(
                                                slice = pages[safeIdx],
                                                bodyStyle = bodyTextStyle,
                                                titleStyle = titleTextStyle,
                                                fgColor = fgColor,
                                                paragraphSpacingDp = style.paragraphSpacingDp,
                                                activeTtsParagraph = currentChTtsPara,
                                                isPreviewGuide = content.isPreviewOrLocked,
                                                onSwitchSource = { showSourceSwitchSheet = true },
                                                onOpenSourcesPage = onOpenSourcesPage,
                                            )
                                        }
                                    } else if (dragDirection == -1 && safeIdx > 0) {
                                        Box(Modifier.fillMaxSize().background(bgColor)) {
                                            PaginatedPageCanvas(
                                                slice = pages[safeIdx],
                                                bodyStyle = bodyTextStyle,
                                                titleStyle = titleTextStyle,
                                                fgColor = fgColor,
                                                paragraphSpacingDp = style.paragraphSpacingDp,
                                                activeTtsParagraph = currentChTtsPara,
                                                isPreviewGuide = content.isPreviewOrLocked,
                                                onSwitchSource = { showSourceSwitchSheet = true },
                                                onOpenSourcesPage = onOpenSourcesPage,
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .offset { IntOffset(coverDragPx.value.roundToInt(), 0) }
                                                .shadow(14.dp)
                                                .background(bgColor),
                                        ) {
                                            PaginatedPageCanvas(
                                                slice = pages[safeIdx - 1],
                                                bodyStyle = bodyTextStyle,
                                                titleStyle = titleTextStyle,
                                                fgColor = fgColor,
                                                paragraphSpacingDp = style.paragraphSpacingDp,
                                                activeTtsParagraph = currentChTtsPara,
                                                isPreviewGuide = content.isPreviewOrLocked,
                                                onSwitchSource = { showSourceSwitchSheet = true },
                                                onOpenSourcesPage = onOpenSourcesPage,
                                            )
                                        }
                                    } else {
                                        PaginatedPageCanvas(
                                            slice = pages[safeIdx],
                                            bodyStyle = bodyTextStyle,
                                            titleStyle = titleTextStyle,
                                            fgColor = fgColor,
                                            paragraphSpacingDp = style.paragraphSpacingDp,
                                            activeTtsParagraph = currentChTtsPara,
                                            isPreviewGuide = content.isPreviewOrLocked,
                                            onSwitchSource = { showSourceSwitchSheet = true },
                                            onOpenSourcesPage = onOpenSourcesPage,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (style.showStatusFooter) {
                val bookPercent = if (chapters.isEmpty()) 0f else ((chapterIndex + 1) * 100f / chapters.size)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = style.horizontalPaddingDp.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = clockText,
                        color = fgColor.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = buildString {
                            if (style.pageTurnMode != PageTurnMode.SCROLL) {
                                append("第 ${currentPageIndex + 1} 页 · ")
                            } else if (chapters.isNotEmpty()) {
                                append("${chapterIndex + 1}/${chapters.size}章 · ")
                            }
                            append(String.format(Locale.US, "%.1f%%", bookPercent))
                        },
                        color = fgColor.copy(alpha = 0.48f),
                        fontSize = 11.sp,
                    )
                }
            }
        }

        if (style.warmFilterAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFA000).copy(alpha = style.warmFilterAlpha * 0.42f)),
            )
        }

        val hudSurface = if (isDarkReader) Color(0xFF1A1C21).copy(alpha = 0.96f) else Color(0xFFFDFCF8).copy(alpha = 0.97f)
        val hudText = if (isDarkReader) Color(0xFFE6E9EF) else Color(0xFF1E2228)

        AnimatedVisibility(
            visible = showHud,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(8.dp)
                    .background(hudSurface)
                    .statusBarsPadding()
                    .horizontalSafePadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        persistProgress()
                        onClose()
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = hudText)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = book.title,
                            color = hudText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "来源：${activeChapterContent?.sourceName ?: book.sourceName}",
                            color = hudText.copy(alpha = 0.62f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .height(30.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .clickable {
                                showHud = false
                                showSourceSwitchSheet = true
                            }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = "换源",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(3.dp))
                        Text("换源", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                    }

                    IconButton(onClick = {
                        val snippet = activeChapterContent?.paragraphs?.firstOrNull()?.take(48).orEmpty()
                        val chTitle = activeChapterContent?.title ?: chapters.getOrNull(chapterIndex)?.title ?: "第${chapterIndex + 1}章"
                        val bmId = NovelHttp.md5Hex("${book.bookKey}|$chapterIndex|$currentPageIndex").take(14)
                        NovelStore.addBookmark(
                            NovelBookmark(
                                id = bmId,
                                bookKey = book.bookKey,
                                bookTitle = book.title,
                                chapterIndex = chapterIndex,
                                chapterTitle = chTitle,
                                charOffset = currentPageIndex,
                                snippet = snippet,
                            ),
                        )
                        Toast.makeText(context, "已添加书签：$chTitle", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Rounded.Bookmarks, contentDescription = "添加书签", tint = hudText, modifier = Modifier.size(20.dp))
                    }

                    IconButton(onClick = {
                        if (inShelf) {
                            NovelStore.removeFromBookshelf(book.bookKey)
                            Toast.makeText(context, "已移出书架", Toast.LENGTH_SHORT).show()
                        } else {
                            NovelStore.upsertBookshelf(book.copy(totalChapters = chapters.size))
                            Toast.makeText(context, "已加入书架", Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(
                            imageVector = if (inShelf) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                            contentDescription = "书架",
                            tint = if (inShelf) MaterialTheme.colorScheme.primary else hudText,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showHud,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(12.dp)
                    .background(hudSurface)
                    .navigationBarsPadding()
                    .horizontalSafePadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { jumpToChapter(chapterIndex - 1) },
                        enabled = chapterIndex > 0,
                    ) {
                        Text("上一章", color = if (chapterIndex > 0) hudText else hudText.copy(alpha = 0.35f), fontSize = 13.sp)
                    }
                    if (chapters.size > 1) {
                        var draggingIdx by remember(chapterIndex) { mutableFloatStateOf(chapterIndex.toFloat()) }
                        Slider(
                            value = draggingIdx.coerceIn(0f, chapters.lastIndex.toFloat()),
                            onValueChange = { draggingIdx = it },
                            onValueChangeFinished = {
                                val target = draggingIdx.roundToInt().coerceIn(0, chapters.lastIndex)
                                if (target != chapterIndex) jumpToChapter(target)
                            },
                            valueRange = 0f..chapters.lastIndex.toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = { jumpToChapter(chapterIndex + 1) },
                        enabled = chapterIndex + 1 < chapters.size,
                    ) {
                        Text("下一章", color = if (chapterIndex + 1 < chapters.size) hudText else hudText.copy(alpha = 0.35f), fontSize = 13.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround,
                ) {
                    HudBottomButton(
                        icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                        label = "目录",
                        tint = hudText,
                        onClick = {
                            showHud = false
                            showTocDrawer = true
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.Headphones,
                        label = if (ttsState.playing && ttsState.book?.bookKey == book.bookKey) "听书中" else "听书",
                        tint = if (ttsState.playing && ttsState.book?.bookKey == book.bookKey) MaterialTheme.colorScheme.primary else hudText,
                        onClick = {
                            showHud = false
                            showTtsSheet = true
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.Download,
                        label = "缓存",
                        tint = hudText,
                        onClick = {
                            if (chapters.isNotEmpty()) {
                                NovelSourceCoordinator.startBatchCache(context, book, chapters, chapterIndex, 50)
                                Toast.makeText(context, "开始后台缓存后续 50 章", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                    HudBottomButton(
                        icon = if (isDarkReader) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                        label = if (isDarkReader) "日间" else "夜间",
                        tint = hudText,
                        onClick = {
                            NovelStore.updateReaderStyle { s ->
                                s.copy(
                                    preset = if (isDarkReader) ReaderThemePreset.PARCHMENT else ReaderThemePreset.INK_DARK,
                                )
                            }
                        },
                    )
                    HudBottomButton(
                        icon = Icons.Rounded.TextFormat,
                        label = "排版",
                        tint = hudText,
                        onClick = {
                            showHud = false
                            showWorkbench = true
                        },
                    )
                }
            }
        }
    }

    if (showWorkbench) {
        ReaderWorkbenchSheet(onDismiss = { showWorkbench = false })
    }

    if (showTocDrawer) {
        ReaderTocAndBookmarksSheet(
            book = book,
            chapters = chapters,
            currentChapterIndex = chapterIndex,
            bookmarks = bookmarks.filter { it.bookKey == book.bookKey },
            onSelectChapter = { idx ->
                showTocDrawer = false
                jumpToChapter(idx)
            },
            onSelectBookmark = { bm ->
                showTocDrawer = false
                currentPageIndex = bm.charOffset.coerceAtLeast(0)
                jumpToChapter(bm.chapterIndex)
            },
            onDeleteBookmark = { NovelStore.removeBookmark(it.id) },
            onDismiss = { showTocDrawer = false },
        )
    }

    if (showTtsSheet) {
        ReaderTtsControlSheet(
            book = book,
            chapters = chapters,
            chapterIndex = chapterIndex,
            chapterContent = activeChapterContent,
            onDismiss = { showTtsSheet = false },
        )
    }

    if (showSourceSwitchSheet) {
        ReaderSourceSwitchSheet(
            book = book,
            currentChapterIndex = chapterIndex,
            currentChapterTitle = activeChapterContent?.title ?: chapters.getOrNull(chapterIndex)?.title.orEmpty(),
            onSwitched = { newBook, newChapters, alignedIndex ->
                loadedChapters.clear()
                inFlightChapters.clear()
                book = newBook
                chapters = newChapters
                currentPageIndex = 0
                chapterIndex = alignedIndex
                streamStartChapter = alignedIndex
                streamEndChapter = alignedIndex
                jumpGeneration++
                showSourceSwitchSheet = false
            },
            onOpenSourcesPage = onOpenSourcesPage,
            onDismiss = { showSourceSwitchSheet = false },
        )
    }
}

@Composable
private fun PaginatedPageCanvas(
    slice: ReaderPageSlice,
    bodyStyle: TextStyle,
    titleStyle: TextStyle,
    fgColor: Color,
    paragraphSpacingDp: Float,
    activeTtsParagraph: Int,
    isPreviewGuide: Boolean,
    onSwitchSource: () -> Unit,
    onOpenSourcesPage: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        for (line in slice.lines) {
            val isSpeaking = !line.isTitle && line.paragraphIndex == activeTtsParagraph
            Text(
                text = line.text,
                style = if (line.isTitle) titleStyle else bodyStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Visible,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isSpeaking) {
                            Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(fgColor.copy(alpha = 0.11f))
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        bottom = when {
                            line.isTitle && line.isParagraphEnd -> (paragraphSpacingDp * 1.3f).dp
                            line.isParagraphEnd -> paragraphSpacingDp.dp
                            else -> 0.dp
                        },
                    ),
            )
        }

        if (isPreviewGuide) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSwitchSource) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("一键换源")
                }
                OutlinedButton(onClick = onOpenSourcesPage) {
                    Text("书源与健康检测")
                }
            }
        }
    }
}

@Composable
private fun HudBottomButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = tint, fontSize = 11.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderTocAndBookmarksSheet(
    book: NovelBook,
    chapters: List<NovelChapter>,
    currentChapterIndex: Int,
    bookmarks: List<NovelBookmark>,
    onSelectChapter: (Int) -> Unit,
    onSelectBookmark: (NovelBookmark) -> Unit,
    onDeleteBookmark: (NovelBookmark) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by remember { mutableIntStateOf(0) }
    var filterQuery by remember { mutableStateOf("") }
    var reversed by remember { mutableStateOf(false) }
    val cachedIndices = remember(book.bookKey, chapters.size) { NovelStore.cachedChapterIndices(book.bookKey) }

    val filteredChapters = remember(chapters, filterQuery, reversed) {
        val base = if (filterQuery.isBlank()) chapters else chapters.filter { it.title.contains(filterQuery.trim(), true) }
        if (reversed) base.asReversed() else base
    }
    val listState = rememberLazyListState()
    LaunchedEffect(tab, reversed) {
        if (tab == 0 && filterQuery.isBlank() && filteredChapters.isNotEmpty()) {
            val pos = filteredChapters.indexOfFirst { it.index == currentChapterIndex }
            if (pos > 2) listState.scrollToItem(pos - 2)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 720.dp,
        containerColor = scheme.surface,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = adaptiveSheetHeight(0.80f, 0.88f))
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    label = { Text("目录 (${chapters.size})") },
                )
                FilterChip(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    label = { Text("书签 (${bookmarks.size})") },
                )
                if (tab == 0) {
                    CompactNovelSearchBar(
                        query = filterQuery,
                        onQueryChange = { filterQuery = it },
                        onSearch = {},
                        placeholder = "搜章节",
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { reversed = !reversed }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.SwapVert, contentDescription = "正倒序", tint = scheme.primary)
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.07f))

            if (tab == 0) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    items(filteredChapters, key = { it.index }) { ch ->
                        val active = ch.index == currentChapterIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) scheme.primary.copy(alpha = 0.10f) else Color.Transparent)
                                .clickable { onSelectChapter(ch.index) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = ch.title,
                                fontSize = 13.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) scheme.primary else scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (ch.index in cachedIndices) {
                                Text("已缓存", fontSize = 10.5.sp, color = Color(0xFF10B981))
                            }
                        }
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("暂无书签，可在阅读器顶栏点击书签图标添加", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(scheme.onSurface.copy(alpha = 0.04f))
                                    .clickable { onSelectBookmark(bm) }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(bm.chapterTitle, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                    if (bm.snippet.isNotBlank()) {
                                        Text(bm.snippet, fontSize = 12.sp, color = scheme.onSurfaceVariant, maxLines = 2)
                                    }
                                }
                                IconButton(onClick = { onDeleteBookmark(bm) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = scheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderTtsControlSheet(
    book: NovelBook,
    chapters: List<NovelChapter>,
    chapterIndex: Int,
    chapterContent: NovelChapterContent?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val ttsState by NovelTtsController.state.collectAsStateWithLifecycle()
    val isThisBookActive = ttsState.active && ttsState.book?.bookKey == book.bookKey

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetMaxWidth = 640.dp,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AI / 系统语音听书", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (ttsState.sleepRemainingSeconds > 0) {
                    val m = ttsState.sleepRemainingSeconds / 60
                    val s = ttsState.sleepRemainingSeconds % 60
                    NovelTagPill(text = "定时 %02d:%02d".format(m, s), accent = scheme.primary)
                } else if (ttsState.sleepTimerMinutes == -1) {
                    NovelTagPill(text = "播完本章停", accent = scheme.primary)
                }
            }

            if (ttsState.errorMessage.isNotBlank()) {
                Text(ttsState.errorMessage, color = scheme.error, fontSize = 12.5.sp)
            }

            if (isThisBookActive && ttsState.currentParagraphText.isNotBlank()) {
                Text(
                    text = ttsState.currentParagraphText,
                    fontSize = 13.sp,
                    color = scheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.primary.copy(alpha = 0.08f))
                        .padding(10.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { NovelTtsController.skipPreviousParagraph() }, enabled = isThisBookActive) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一段", modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(16.dp))
                Button(
                    onClick = {
                        if (isThisBookActive) {
                            NovelTtsController.togglePlayPause(context)
                        } else if (chapterContent != null && chapterContent.paragraphs.isNotEmpty()) {
                            NovelTtsController.startSpeaking(
                                context = context,
                                book = book,
                                chapters = chapters,
                                chapterIndex = chapterIndex,
                                chapterTitle = chapterContent.title,
                                paragraphs = chapterContent.paragraphs,
                                startParagraphIndex = 0,
                            )
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                ) {
                    Icon(
                        imageVector = if (isThisBookActive && ttsState.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isThisBookActive && ttsState.playing) "暂停朗读" else "开始朗读")
                }
                Spacer(Modifier.width(16.dp))
                IconButton(onClick = { NovelTtsController.skipNextParagraph() }, enabled = isThisBookActive) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一段", modifier = Modifier.size(28.dp))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("朗读语速", fontSize = 13.sp, modifier = Modifier.width(72.dp))
                Slider(
                    value = ttsState.speechRate,
                    onValueChange = { NovelTtsController.setSpeechRate((it * 20f).roundToInt() / 20f) },
                    valueRange = 0.5f..2.5f,
                    modifier = Modifier.weight(1f),
                )
                Text(String.format(Locale.US, "%.2fx", ttsState.speechRate), fontSize = 12.sp, modifier = Modifier.width(48.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("声音音调", fontSize = 13.sp, modifier = Modifier.width(72.dp))
                Slider(
                    value = ttsState.pitch,
                    onValueChange = { NovelTtsController.setPitch((it * 20f).roundToInt() / 20f) },
                    valueRange = 0.7f..1.4f,
                    modifier = Modifier.weight(1f),
                )
                Text(String.format(Locale.US, "%.2f", ttsState.pitch), fontSize = 12.sp, modifier = Modifier.width(48.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(0 to "不定时", -1 to "播完本章", 15 to "15分钟", 30 to "30分钟", 60 to "60分钟").forEach { (mins, label) ->
                    FilterChip(
                        selected = ttsState.sleepTimerMinutes == mins,
                        onClick = { NovelTtsController.setSleepTimer(mins) },
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderSourceSwitchSheet(
    book: NovelBook,
    currentChapterIndex: Int,
    currentChapterTitle: String,
    onSwitched: (NovelBook, List<NovelChapter>, Int) -> Unit,
    onOpenSourcesPage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var searching by remember { mutableStateOf(true) }
    var matches by remember { mutableStateOf<List<AlternativeSourceMatch>>(emptyList()) }

    LaunchedEffect(book.bookKey, currentChapterIndex) {
        searching = true
        matches = emptyList()
        runCatching {
            NovelSourceCoordinator.findAlternativeSourcesStreaming(
                context = context,
                book = book,
                targetChapterIndex = currentChapterIndex,
                targetChapterTitle = currentChapterTitle,
            ).collect { (list, done) ->
                matches = list
                searching = !done
            }
        }.onFailure {
            searching = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetMaxWidth = 680.dp,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = adaptiveSheetHeight(0.75f, 0.85f))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "流式换源 · 《${book.title}》",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenSourcesPage) {
                    Text("管理/健康检测")
                }
            }

            if (searching && matches.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("并发检索健康书源中，出结果即刻展示…", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                }
            } else if (!searching && matches.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "未在其它已启用书源中找到《${book.title}》。请导入阅读3.0 (Legado) JSON 书源或执行一次书源健康检测。",
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                    )
                    Button(onClick = onOpenSourcesPage) {
                        Text("前往书源管理")
                    }
                }
            } else {
                if (searching) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("继续检索更多源中（已出 ${matches.size} 个可用源）…", fontSize = 11.5.sp, color = scheme.primary)
                    }
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(matches, key = { idx, m -> "${m.book.bookKey}#$idx" }) { _, m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(scheme.onSurface.copy(alpha = 0.04f))
                                .clickable {
                                    val newBook = m.book.copy(
                                        lastReadChapterIndex = m.matchedChapterIndex,
                                        lastReadChapterTitle = m.matchedChapterTitle,
                                    )
                                    NovelStore.replaceBookSource(book.bookKey, newBook)
                                    val chs = NovelStore.loadCachedToc(newBook.bookKey)
                                    Toast.makeText(context, "已无缝切换至：${newBook.sourceName}", Toast.LENGTH_SHORT).show()
                                    onSwitched(newBook, chs, m.matchedChapterIndex)
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(m.book.sourceName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.width(8.dp))
                                    NovelTagPill(text = "${m.latencyMs}ms", accent = Color(0xFF10B981))
                                    Spacer(Modifier.width(6.dp))
                                    Text("共 ${m.totalChapters} 章", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                                }
                                Text(
                                    text = "匹配章节：${m.matchedChapterTitle}",
                                    fontSize = 12.sp,
                                    color = scheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text("切换", color = scheme.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
