package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPlayerConfig
import com.github.tvbox.osc.mobile.ext.douyin.model.formatCompactCount
import com.github.tvbox.osc.mobile.ext.douyin.model.formatDurationClock
import com.github.tvbox.osc.mobile.ext.douyin.model.formatRelativePublishTime
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortVideoPlayerPool
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortVideoSlotHolder
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import com.github.tvbox.osc.mobile.ui.adaptive.LocalSetAppNavigationHidden
import com.github.tvbox.osc.mobile.ui.adaptive.releaseOrientation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.random.Random

private fun Context.findHostActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 抖音级全屏上下滑刷视频核心组件（主页与二级作品流共用）：
 * - VerticalPager 整屏吸附滑动 + 3 槽位前后双向静音首帧预加载
 * - 封面在首帧真正出画（firstFrameReady）后才隐去，消除上下切页黑闪
 * - 原生兼容图文笔记多图左右轮播 + 原声 BGM 自动循环
 * - 单击暂停/播放、双击任意坐标红心爆发点赞、长按倍速快进（默认 2.0x）、清屏模式、横屏全屏旋转与极细拖拽进度条
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortVideoFeedPager(
    items: List<ShortVideoItem>,
    initialIndex: Int,
    feedActive: Boolean,
    bottomClearance: Dp,
    cleanMode: Boolean,
    onToggleCleanMode: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onOpenComments: (ShortVideoItem) -> Unit,
    onOpenAuthor: (ShortVideoAuthor) -> Unit,
    onOpenMore: (ShortVideoItem, ShortVideoSlotHolder?) -> Unit,
    onClickHashtag: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val setNavHidden = LocalSetAppNavigationHidden.current

    val playerConfig by DouyinStore.playerConfig.collectAsStateWithLifecycle()
    val likes by DouyinStore.likes.collectAsStateWithLifecycle()
    val bookmarks by DouyinStore.bookmarks.collectAsStateWithLifecycle()
    val followedAuthors by DouyinStore.followedAuthors.collectAsStateWithLifecycle()

    var lifecycleResumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, _ ->
            lifecycleResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val playerPool = remember { ShortVideoPlayerPool(context) }
    LaunchedEffect(playerConfig) {
        playerPool.applyConfigToAll(playerConfig)
    }

    var landscapeFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(landscapeFullscreen, cleanMode) {
        setNavHidden(landscapeFullscreen)
        val act = context.findHostActivity() ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (landscapeFullscreen) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            act.releaseOrientation()
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            setNavHidden(false)
            context.findHostActivity()?.let { act ->
                act.releaseOrientation()
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            playerPool.releaseAll()
        }
    }

    BackHandler(enabled = landscapeFullscreen || cleanMode) {
        if (landscapeFullscreen) landscapeFullscreen = false
        else if (cleanMode) onToggleCleanMode()
    }

    val latestItems by rememberUpdatedState(items)
    val latestOnPageChanged by rememberUpdatedState(onPageChanged)
    val safeInitial = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = safeInitial) { latestItems.size }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                val snapshotList = latestItems
                if (settled in snapshotList.indices) {
                    latestOnPageChanged(settled)
                    DouyinStore.recordHistory(snapshotList[settled])
                }
            }
    }

    val effectiveActive = feedActive && lifecycleResumed
    val activePage = pagerState.settledPage.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    LaunchedEffect(items, activePage, effectiveActive, playerConfig) {
        playerPool.syncWindow(
            items = items,
            activeIndex = activePage,
            feedActive = effectiveActive,
            config = playerConfig,
            onActiveCompleted = {
                if (playerConfig.autoPlayNext && activePage + 1 < items.size) {
                    scope.launch {
                        runCatching { pagerState.animateScrollToPage(activePage + 1) }
                    }
                }
            },
        )
    }

    VerticalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        key = { idx -> items.getOrNull(idx)?.uniqueKey ?: "idx_$idx" },
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) { pageIndex ->
        val item = items.getOrNull(pageIndex) ?: return@VerticalPager
        val isPageSettled = pageIndex == activePage
        val slot = if (item.isImagePost) null else playerPool.peekSlot(item.uniqueKey)

        val isLiked = remember(likes, item.uniqueKey) { likes.any { it.uniqueKey == item.uniqueKey } }
        val isBookmarked = remember(bookmarks, item.uniqueKey) { bookmarks.any { it.uniqueKey == item.uniqueKey } }
        val isFollowing = remember(followedAuthors, item.author) {
            DouyinStore.isFollowingAuthor(item.sourceId, item.author.effectiveUid)
        }

        val heartBursts = remember { mutableStateListOf<TapHeartBurst>() }
        var heartSeq by remember { mutableLongStateOf(1L) }
        var longPressBoosting by remember { mutableStateOf(false) }
        var captionExpanded by remember(item.uniqueKey) { mutableStateOf(false) }

        // 拖拽底部进度条状态
        var scrubbing by remember { mutableStateOf(false) }
        var scrubFraction by remember { mutableFloatStateOf(0f) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(item.uniqueKey, slot) {
                    detectTapGestures(
                        onTap = {
                            if (captionExpanded) {
                                captionExpanded = false
                            } else if (item.isImagePost) {
                                playerPool.toggleBgmPause()
                            } else {
                                slot?.toggleUserPause()
                            }
                        },
                        onDoubleTap = { tapOffset ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            heartBursts += TapHeartBurst(
                                id = heartSeq++,
                                position = tapOffset,
                                rotationDeg = (Random.nextFloat() - 0.5f) * 32f,
                            )
                            DouyinStore.toggleLike(item, forceLike = true)
                        },
                        onLongPress = {
                            if (!item.isImagePost && slot != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                longPressBoosting = true
                                slot.setLongPressBoost(true)
                            }
                        },
                        onPress = {
                            tryAwaitRelease()
                            if (longPressBoosting) {
                                longPressBoosting = false
                                slot?.setLongPressBoost(false)
                            }
                        },
                    )
                },
        ) {
            // 1. 视频渲染层 或 图文多图轮播层
            if (item.isImagePost) {
                ImagePostCarousel(
                    item = item,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                if (slot != null) {
                    androidx.compose.runtime.key(slot) {
                        AndroidView(
                            factory = {
                                slot.detachFromParent()
                                slot.container
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                // 未分配槽位或首帧尚未出画前铺高清封面防黑闪
                val showCover = (slot == null || !slot.firstFrameReady) && item.coverUrl.isNotBlank()
                if (showCover) {
                    val isPortraitCover = item.height >= item.width && item.width > 0
                    DouyinNetImage(
                        url = item.coverUrl,
                        headers = item.headers,
                        contentScale = if (isPortraitCover || item.width == 0) ContentScale.Crop else ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // 2. 暂停图标 & 加载/错误提示
            val isPausedOverlay = if (item.isImagePost) {
                isPageSettled && playerPool.bgmPausedByUser
            } else {
                slot?.pausedByUser == true
            }
            AnimatedVisibility(
                visible = isPausedOverlay,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续播放",
                        tint = Color.White.copy(alpha = 0.88f),
                        modifier = Modifier.size(42.dp),
                    )
                }
            }

            if (isPageSettled && slot != null && slot.isBuffering && !slot.firstFrameReady && slot.errorMessage.isEmpty()) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.82f),
                    strokeWidth = 2.4.dp,
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center),
                )
            }

            if (isPageSettled && slot != null && slot.errorMessage.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .clickable { slot.retryFromStart() }
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = slot.errorMessage,
                        color = Color.White,
                        fontSize = 12.5.sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "点击重新加载",
                        color = DouyinCyan,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // 3. 长按倍速胶囊提示
            AnimatedVisibility(
                visible = longPressBoosting,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = DouyinCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "${playerConfig.longPressSpeed}x 快进播放中",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // 4. 横屏全屏模式下的右上角「退出全屏」胶囊
            val isLandscapeStream = (slot != null && slot.videoWidth > 0 && slot.videoHeight > 0 && slot.videoWidth > slot.videoHeight * 1.08f) ||
                item.isLandscapeVideo
            if (isLandscapeStream && landscapeFullscreen && !cleanMode) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 14.dp, end = 18.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                        .clickable { landscapeFullscreen = false }
                        .padding(horizontal = 13.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FullscreenExit,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "退出全屏",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 5. 底部暗角渐变 + 左下角作品信息 + 右侧互动栏（清屏模式下整体隐藏）
            val effectiveBottomPad = if (landscapeFullscreen) 14.dp else bottomClearance
            if (!cleanMode && !landscapeFullscreen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.35f),
                                    Color.Black.copy(alpha = 0.78f),
                                ),
                            ),
                        ),
                )

                // 左下角文案区（拖动进度条时自动让位显示大时间码）
                if (!scrubbing) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(start = 15.dp, end = 78.dp, bottom = effectiveBottomPad + 16.dp),
                    ) {
                        if (isLandscapeStream) {
                            Row(
                                modifier = Modifier
                                    .padding(bottom = 8.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                                    .clickable { landscapeFullscreen = true }
                                    .padding(horizontal = 11.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Fullscreen,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "全屏观看",
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }

                        // 作者昵称 + 发布时间
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { onOpenAuthor(item.author) },
                        ) {
                            Text(
                                text = "@${item.author.name}",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val relTime = remember(item.createTimeSec) { formatRelativePublishTime(item.createTimeSec) }
                            if (relTime.isNotEmpty()) {
                                Text(
                                    text = " · $relTime",
                                    color = Color.White.copy(alpha = 0.68f),
                                    fontSize = 12.sp,
                                )
                            }
                        }

                        if (item.title.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .heightIn(max = if (captionExpanded) 180.dp else 46.dp)
                                    .then(if (captionExpanded) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) { captionExpanded = !captionExpanded },
                            ) {
                                Text(
                                    text = item.title,
                                    color = Color.White.copy(alpha = 0.93f),
                                    fontSize = 14.sp,
                                    lineHeight = 19.sp,
                                    maxLines = if (captionExpanded) 30 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (item.tags.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                item.tags.take(4).forEach { tag ->
                                    Text(
                                        text = "#$tag",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(Color.White.copy(alpha = 0.14f))
                                            .clickable { onClickHashtag(tag) }
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        val musicLabel = remember(item.bgmTitle, item.bgmAuthor, item.author.name) {
                            when {
                                item.bgmTitle.isNotBlank() && item.bgmAuthor.isNotBlank() -> "${item.bgmTitle} - ${item.bgmAuthor}"
                                item.bgmTitle.isNotBlank() -> item.bgmTitle
                                else -> "@${item.author.name} 创作的原声"
                            }
                        }
                        Spacer(Modifier.height(7.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = musicLabel,
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // 右侧经典抖音互动竖栏
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 10.dp, bottom = effectiveBottomPad + 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // 作者头像 + 关注小加号
                    Box(
                        modifier = Modifier.size(54.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.18f))
                                .border(1.5.dp, Color.White, CircleShape)
                                .clickable { onOpenAuthor(item.author) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (item.author.avatar.isNotBlank()) {
                                DouyinNetImage(
                                    url = item.author.avatar,
                                    headers = item.headers,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        if (item.author.effectiveUid.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .size(19.dp)
                                    .clip(CircleShape)
                                    .background(if (isFollowing) Color(0xFF2E2E36) else DouyinRed)
                                    .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        DouyinStore.toggleFollowAuthor(item.author)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isFollowing) Icons.Rounded.Check else Icons.Rounded.Add,
                                    contentDescription = "关注",
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }

                    // 红心点赞
                    val displayedLikes = item.likeCount + (if (isLiked) 1L else 0L)
                    RightRailActionButton(
                        icon = Icons.Rounded.Favorite,
                        label = formatCompactCount(displayedLikes).let { if (it == "0") "赞" else it },
                        tint = if (isLiked) DouyinRed else Color.White,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            DouyinStore.toggleLike(item)
                        },
                    )

                    // 评论
                    RightRailActionButton(
                        icon = Icons.Rounded.ChatBubble,
                        label = formatCompactCount(item.commentCount).let { if (it == "0") "评论" else it },
                        tint = Color.White,
                        onClick = { onOpenComments(item) },
                    )

                    // 收藏
                    val displayedCollects = item.collectCount + (if (isBookmarked) 1L else 0L)
                    RightRailActionButton(
                        icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        label = formatCompactCount(displayedCollects).let { if (it == "0") "收藏" else it },
                        tint = if (isBookmarked) DouyinGold else Color.White,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            DouyinStore.toggleBookmark(item)
                        },
                    )

                    // 更多（清晰度 / 倍速 / 自动连刷 / 无水印保存 / 清屏）
                    RightRailActionButton(
                        icon = Icons.Rounded.MoreHoriz,
                        label = if (slot != null && slot.effectiveSpeed != 1.0f && !longPressBoosting) {
                            "${slot.effectiveSpeed}x"
                        } else {
                            "更多"
                        },
                        tint = Color.White,
                        onClick = { onOpenMore(item, slot) },
                    )
                }
            }

            // 清屏模式下右下角保留一个极淡的恢复按钮
            if (cleanMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = effectiveBottomPad + 16.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                        .clickable { onToggleCleanMode() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = "退出清屏",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // 6. 拖拽进度时居中上方大号时间戳预览
            if (scrubbing && slot != null && slot.durationMs > 0L) {
                val targetMs = (scrubFraction * slot.durationMs).toLong()
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = effectiveBottomPad + 54.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatDurationClock(targetMs),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = " / ${formatDurationClock(slot.durationMs)}",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 15.sp,
                    )
                }
            }

            // 7. 底部极细可拖拽进度条（2dp 静默细线，按住拖动时放大为 6dp 高亮滑条）
            if (playerConfig.showBottomProgress && slot != null && !item.isImagePost && slot.durationMs >= 2_000L) {
                var barWidthPx by remember { mutableFloatStateOf(1f) }
                val progress = if (scrubbing) {
                    scrubFraction
                } else {
                    (slot.positionMs.toFloat() / slot.durationMs.toFloat()).coerceIn(0f, 1f)
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = effectiveBottomPad + 2.dp)
                        .height(22.dp)
                        .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(slot) {
                            detectHorizontalDragGestures(
                                onDragStart = { startOffset ->
                                    scrubbing = true
                                    scrubFraction = (startOffset.x / barWidthPx).coerceIn(0f, 1f)
                                },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    scrubFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                                },
                                onDragEnd = {
                                    val seekMs = (scrubFraction * slot.durationMs).toLong()
                                    slot.seekTo(seekMs)
                                    scrubbing = false
                                },
                                onDragCancel = {
                                    scrubbing = false
                                },
                            )
                        },
                    contentAlignment = Alignment.BottomStart,
                ) {
                    val trackHeight = if (scrubbing) 6.dp else 2.dp
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(trackHeight)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (scrubbing) 0.35f else 0.22f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .height(trackHeight)
                                .clip(CircleShape)
                                .background(if (scrubbing) DouyinRed else Color.White.copy(alpha = 0.86f)),
                        )
                    }
                }
            }

            // 8. 双击红心粒子层
            HeartBurstOverlay(
                bursts = heartBursts,
                onBurstFinished = { finishedId ->
                    heartBursts.removeAll { it.id == finishedId }
                },
            )
        }
    }
}

@Composable
private fun ImagePostCarousel(
    item: ShortVideoItem,
    modifier: Modifier = Modifier,
) {
    val images = item.imageUrls
    if (images.isEmpty()) return
    val pagerState = rememberPagerState(initialPage = 0) { images.size }

    Box(modifier = modifier.background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { idx ->
            DouyinNetImage(
                url = images[idx],
                headers = item.headers,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (images.size > 1) {
            // 顶部分段进度条 + 右上角 1/N 页码
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 52.dp, start = 16.dp, end = 16.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (i in images.indices) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(
                                if (i == pagerState.currentPage) Color.White else Color.White.copy(alpha = 0.32f),
                            ),
                    )
                }
            }
            Text(
                text = "图文 ${pagerState.currentPage + 1}/${images.size}",
                color = Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 62.dp, end = 16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun RightRailActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(31.dp),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
