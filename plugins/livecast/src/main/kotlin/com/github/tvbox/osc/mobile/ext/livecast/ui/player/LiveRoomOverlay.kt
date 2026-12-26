package com.github.tvbox.osc.mobile.ext.livecast.ui.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SpeakerNotes
import androidx.compose.material.icons.rounded.SpeakerNotesOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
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
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveDanmakuMessage
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayLine
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayerConfig
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveQualityOption
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveResolvedPlayback
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.player.LiveCastScaleOptions
import com.github.tvbox.osc.mobile.ext.livecast.player.LiveRoomPlayerHolder
import com.github.tvbox.osc.mobile.ext.livecast.player.availableDecoderChoices
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSourceCoordinator
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import com.github.tvbox.osc.mobile.ext.livecast.ui.LiveFilterPill
import com.github.tvbox.osc.mobile.ext.livecast.ui.LiveRoomCard
import com.github.tvbox.osc.mobile.ext.livecast.ui.normalizeImageUrl
import com.github.tvbox.osc.mobile.ext.livecast.ui.parsePlatformAccentColor
import com.github.tvbox.osc.mobile.extension.GlobalOverlayContext
import com.github.tvbox.osc.mobile.ui.adaptive.releaseOrientation
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import com.github.tvbox.osc.mobile.ui.player.PipController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.doikki.videoplayer.player.VideoView
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Context.findActivity(): Activity? {
    var cur: Context? = this
    while (cur is ContextWrapper) {
        if (cur is Activity) return cur
        cur = cur.baseContext
    }
    return null
}

private fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return ""
    return when {
        bytesPerSec >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        bytesPerSec >= 1024L -> "${bytesPerSec / 1024L} KB/s"
        else -> "${bytesPerSec} B/s"
    }
}

/**
 * 全局直播间播放层与可拖拽应用内悬浮小窗：
 * - 当宿主自身进入点播详情/IPTV频道/短剧播放 (`overlayCtx.hostMediaActive == true`) 时自动关闭直播播放，杜绝双音轨冲突
 * - 竖屏模式：上方 16:9（或竖屏流自适应）高清画面 + 逐帧实时弹幕，下方跟随应用浅色/深色主题的「实时弹幕流 / 主播与线路 / 同台热播」互动区
 * - 全屏模式：支持横屏全屏与竖屏全屏，左滑调亮度、右滑调音量、双击暂停/播放、防误触锁屏、系统画中画 (PiP)、快速切清晰度/切线路/切关注直播间
 * - 应用内悬浮小窗：支持任意拖拽吸附，边逛其他平台或其它页面边看直播
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveCastGlobalOverlay(
    overlayCtx: GlobalOverlayContext,
) {
    val activeRoom by LiveCastStore.activeRoom.collectAsStateWithLifecycle()
    val minimized by LiveCastStore.minimized.collectAsStateWithLifecycle()
    val playerConfig by LiveCastStore.playerConfig.collectAsStateWithLifecycle()
    val follows by LiveCastStore.follows.collectAsStateWithLifecycle()
    val sources by LiveCastStore.sources.collectAsStateWithLifecycle()

    // 若宿主开启了视频播放（点播/频道/短剧），立即停止并关闭直播模块播放，杜绝后台串音
    LaunchedEffect(overlayCtx.hostMediaActive) {
        if (overlayCtx.hostMediaActive && activeRoom != null) {
            LiveCastStore.closeRoom()
        }
    }

    val room = activeRoom ?: return
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val inSystemPip = PipController.inPip

    val playerHolder = remember(context) { LiveRoomPlayerHolder(context.applicationContext) }
    LaunchedEffect(playerConfig) {
        playerHolder.applyPlayerConfig(playerConfig)
    }

    var resolving by remember(room.roomKey) { mutableStateOf(true) }
    var resolveError by remember(room.roomKey) { mutableStateOf("") }
    var resolvedPlayback by remember(room.roomKey) { mutableStateOf<LiveResolvedPlayback?>(null) }
    var currentRoomInfo by remember(room.roomKey) { mutableStateOf(room) }
    var qualities by remember(room.roomKey) { mutableStateOf<List<LiveQualityOption>>(emptyList()) }
    var activeQualityId by remember(room.roomKey) { mutableStateOf("") }
    var lines by remember(room.roomKey) { mutableStateOf<List<LivePlayLine>>(emptyList()) }
    var activeLineIndex by remember(room.roomKey) { mutableIntStateOf(0) }

    val chatMessages = remember(room.roomKey) { mutableStateListOf<LiveDanmakuMessage>() }
    var relatedRooms by remember(room.roomKey) { mutableStateOf<List<LiveRoomItem>>(emptyList()) }

    var isFullscreen by remember(room.roomKey) { mutableStateOf(false) }
    var forcePortraitFullscreen by remember(room.roomKey) { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var controlsLocked by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var portraitSubTab by remember { mutableIntStateOf(0) } // 0=互动弹幕, 1=线路与简介, 2=同台推荐

    fun appendChatMessage(msg: LiveDanmakuMessage) {
        chatMessages.add(msg)
        if (chatMessages.size > 180) {
            chatMessages.removeRange(0, chatMessages.size - 150)
        }
    }

    fun loadAndStartStream(requestedQualityId: String, resetDanmaku: Boolean) {
        resolving = true
        resolveError = ""
        scope.launch {
            runCatching {
                val res = LiveSourceCoordinator.resolvePlayback(
                    context = context,
                    room = currentRoomInfo,
                    preferredQualityId = requestedQualityId,
                )
                resolvedPlayback = res
                currentRoomInfo = res.room
                qualities = res.qualities
                activeQualityId = res.activeQualityId
                lines = res.lines
                activeLineIndex = 0

                if (!res.room.isLive && res.lines.isEmpty()) {
                    error("主播当前未开播")
                }
                val firstLine = res.lines.firstOrNull() ?: error("未解析到可用直播流地址")
                playerHolder.playStream(firstLine.url, firstLine.headers)

                if (resetDanmaku) {
                    chatMessages.clear()
                    appendChatMessage(
                        LiveDanmakuMessage(
                            id = -1L,
                            text = "已进入「${res.room.streamerName.ifBlank { res.room.title }}」直播间，实时弹幕连接中…",
                            isSystem = true,
                        ),
                    )
                    LiveSourceCoordinator.startRoomDanmaku(context, res) { dm ->
                        playerHolder.pushDanmaku(dm)
                        appendChatMessage(dm)
                    }
                }
            }.onFailure { err ->
                resolveError = err.message ?: "直播流解析失败"
            }
            resolving = false
        }
    }

    // Load room playback + same-platform recommended rooms
    LaunchedEffect(room.roomKey) {
        loadAndStartStream(requestedQualityId = "", resetDanmaku = true)
        val src = LiveCastStore.sourceOf(room.sourceId)
        if (src != null) {
            runCatching {
                LiveSourceCoordinator.fetchRecommendRooms(context, src, page = 1).rooms
                    .filterNot { it.roomKey == room.roomKey }
                    .take(12)
            }.getOrNull()?.let { relatedRooms = it }
        }
    }

    // Stall / stream break auto line failover
    DisposableEffect(playerHolder, lines, activeLineIndex) {
        playerHolder.onStallOrError = { _ ->
            if (lines.size > 1 && activeLineIndex + 1 < lines.size) {
                val nextIdx = activeLineIndex + 1
                activeLineIndex = nextIdx
                val nextLine = lines[nextIdx]
                Toast.makeText(context, "线路缓冲超时，已自动切换至 ${nextLine.name}", Toast.LENGTH_SHORT).show()
                playerHolder.playStream(nextLine.url, nextLine.headers)
            } else if (lines.isNotEmpty()) {
                loadAndStartStream(requestedQualityId = activeQualityId, resetDanmaku = false)
            }
        }
        onDispose {
            playerHolder.onStallOrError = null
        }
    }

    // Auto-hide player HUD controls
    LaunchedEffect(showControls, isFullscreen, playerHolder.isPlaying) {
        if (showControls && playerHolder.isPlaying) {
            delay(4_200L)
            showControls = false
        }
    }

    // Orientation & immersive bars management for fullscreen
    fun enterFullscreen(portraitStream: Boolean = playerHolder.videoAspect in 0.1f..0.85f) {
        isFullscreen = true
        forcePortraitFullscreen = portraitStream
        activity?.let { act ->
            act.requestedOrientation = if (portraitStream) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            WindowCompat.getInsetsController(act.window, act.window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    fun exitFullscreen() {
        isFullscreen = false
        forcePortraitFullscreen = false
        controlsLocked = false
        activity?.let { act ->
            act.releaseOrientation()
            WindowCompat.getInsetsController(act.window, act.window.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Register PiP Target while active
    DisposableEffect(room.roomKey, minimized) {
        val liveFollows = follows.filter { it.isLive }
        val target = PipController.Target(
            aspect = { playerHolder.videoAspect.coerceIn(0.5f, 2.35f) },
            playing = { playerHolder.isPlaying },
            hasPrev = { liveFollows.size > 1 },
            hasNext = { liveFollows.size > 1 },
            onToggle = { playerHolder.togglePlayPause() },
            onPrev = {
                if (liveFollows.size > 1) {
                    val idx = liveFollows.indexOfFirst { it.roomKey == currentRoomInfo.roomKey }
                    val prev = liveFollows[(if (idx <= 0) liveFollows.size - 1 else idx - 1)]
                    LiveCastStore.openRoom(prev)
                }
            },
            onNext = {
                if (liveFollows.size > 1) {
                    val idx = liveFollows.indexOfFirst { it.roomKey == currentRoomInfo.roomKey }
                    val next = liveFollows[(idx + 1) % liveFollows.size]
                    LiveCastStore.openRoom(next)
                }
            },
            sourceView = { playerHolder.container },
        )
        PipController.register(target)
        onDispose {
            PipController.unregister(target)
        }
    }

    // Lifecycle background pause / foreground resume + final cleanup
    DisposableEffect(lifecycleOwner, playerConfig.backgroundAudioPlay) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    val inPipNow = activity?.isInPictureInPictureMode == true || PipController.inPip
                    if (!inPipNow && !playerConfig.backgroundAudioPlay) {
                        playerHolder.pause()
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (resolvedPlayback != null && resolveError.isEmpty()) {
                        playerHolder.resume()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Release player and danmaku socket when overlay completely unmounts
    DisposableEffect(Unit) {
        onDispose {
            val r = currentRoomInfo
            scope.launch {
                LiveSourceCoordinator.stopRoomDanmaku(context, r.sourceId, r.roomId)
            }
            activity?.let { act ->
                act.releaseOrientation()
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            playerHolder.release()
        }
    }

    // System Picture-in-Picture mode: show pure video canvas only
    if (inSystemPip) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            LiveVideoSurface(playerHolder = playerHolder, modifier = Modifier.fillMaxSize())
        }
        return
    }

    // In-App Draggable Floating Mini Window
    if (minimized) {
        FloatingMiniLiveWindow(
            room = currentRoomInfo,
            playerHolder = playerHolder,
            overlayCtx = overlayCtx,
            onExpand = { LiveCastStore.expandMinimizedRoom() },
            onClose = { LiveCastStore.closeRoom() },
        )
        return
    }

    BackHandler {
        when {
            controlsLocked -> {
                Toast.makeText(context, "屏幕已锁定，请先点击左侧锁图标解锁", Toast.LENGTH_SHORT).show()
                showControls = true
            }
            isFullscreen -> exitFullscreen()
            playerConfig.autoMiniWindowOnBack && playerHolder.isPlaying -> LiveCastStore.minimizeRoom()
            else -> LiveCastStore.closeRoom()
        }
    }

    val isFollowed = follows.any { it.roomKey == currentRoomInfo.roomKey }
    val platformSource = sources.firstOrNull { it.id == currentRoomInfo.sourceId }
    val accent = parsePlatformAccentColor(platformSource?.badgeColorHex.orEmpty(), currentRoomInfo.sourceId)

    if (isFullscreen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            LiveInteractiveVideoBox(
                playerHolder = playerHolder,
                room = currentRoomInfo,
                resolving = resolving,
                resolveError = resolveError,
                isFullscreen = true,
                showControls = showControls,
                controlsLocked = controlsLocked,
                danmakuEnabled = playerConfig.danmakuEnabled,
                qualities = qualities,
                activeQualityId = activeQualityId,
                lines = lines,
                activeLineIndex = activeLineIndex,
                onToggleControls = { showControls = !showControls },
                onToggleLock = { controlsLocked = !controlsLocked },
                onBack = { exitFullscreen() },
                onMinimize = {
                    exitFullscreen()
                    LiveCastStore.minimizeRoom()
                },
                onEnterPip = { PipController.enter(context) },
                onToggleFullscreen = { exitFullscreen() },
                onRotateOrientation = {
                    forcePortraitFullscreen = !forcePortraitFullscreen
                    activity?.requestedOrientation = if (forcePortraitFullscreen) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                },
                onToggleDanmaku = {
                    LiveCastStore.updatePlayerConfig { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                },
                onSelectQuality = { qId ->
                    if (qId != activeQualityId) {
                        loadAndStartStream(requestedQualityId = qId, resetDanmaku = false)
                    }
                },
                onSelectLine = { idx ->
                    if (idx in lines.indices && idx != activeLineIndex) {
                        activeLineIndex = idx
                        val line = lines[idx]
                        playerHolder.playStream(line.url, line.headers)
                    }
                },
                onOpenSettings = { showSettingsSheet = true },
                onRetry = { loadAndStartStream(activeQualityId, resetDanmaku = false) },
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else if (layout.split) {
        // Tablet / wide landscape split layout: Video on Left (64%), Chat & Info on Right (36%)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(0.64f)
                    .fillMaxHeight(),
            ) {
                LiveInteractiveVideoBox(
                    playerHolder = playerHolder,
                    room = currentRoomInfo,
                    resolving = resolving,
                    resolveError = resolveError,
                    isFullscreen = false,
                    showControls = showControls,
                    controlsLocked = false,
                    danmakuEnabled = playerConfig.danmakuEnabled,
                    qualities = qualities,
                    activeQualityId = activeQualityId,
                    lines = lines,
                    activeLineIndex = activeLineIndex,
                    onToggleControls = { showControls = !showControls },
                    onToggleLock = {},
                    onBack = { LiveCastStore.closeRoom() },
                    onMinimize = { LiveCastStore.minimizeRoom() },
                    onEnterPip = { PipController.enter(context) },
                    onToggleFullscreen = { enterFullscreen() },
                    onRotateOrientation = { enterFullscreen(portraitStream = false) },
                    onToggleDanmaku = {
                        LiveCastStore.updatePlayerConfig { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                    },
                    onSelectQuality = { qId ->
                        if (qId != activeQualityId) loadAndStartStream(qId, resetDanmaku = false)
                    },
                    onSelectLine = { idx ->
                        if (idx in lines.indices && idx != activeLineIndex) {
                            activeLineIndex = idx
                            playerHolder.playStream(lines[idx].url, lines[idx].headers)
                        }
                    },
                    onOpenSettings = { showSettingsSheet = true },
                    onRetry = { loadAndStartStream(activeQualityId, resetDanmaku = false) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                StreamerHeaderStrip(
                    room = currentRoomInfo,
                    accent = accent,
                    isFollowed = isFollowed,
                    onToggleFollow = {
                        val now = LiveCastStore.toggleFollow(currentRoomInfo)
                        Toast.makeText(context, if (now) "已关注 ${currentRoomInfo.streamerName}" else "已取消关注", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            Column(
                modifier = Modifier
                    .weight(0.36f)
                    .fillMaxHeight()
                    .background(scheme.surface),
            ) {
                LiveRoomSideOrBottomTabs(
                    subTab = portraitSubTab,
                    onSelectTab = { portraitSubTab = it },
                    chatMessages = chatMessages,
                    room = currentRoomInfo,
                    qualities = qualities,
                    activeQualityId = activeQualityId,
                    lines = lines,
                    activeLineIndex = activeLineIndex,
                    relatedRooms = relatedRooms,
                    onSelectQuality = { qId ->
                        if (qId != activeQualityId) loadAndStartStream(qId, resetDanmaku = false)
                    },
                    onSelectLine = { idx ->
                        if (idx in lines.indices) {
                            activeLineIndex = idx
                            playerHolder.playStream(lines[idx].url, lines[idx].headers)
                        }
                    },
                    onOpenRelatedRoom = { nextRoom -> LiveCastStore.openRoom(nextRoom) },
                    onCopyStreamUrl = { url ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("live_url", url))
                        Toast.makeText(context, "已复制直播流直链", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    } else {
        // Portrait phone layout: Top 16:9 (or taller for vertical stream) Video + Theme-consistent Interactive Tabs below
        val isVerticalStream = playerHolder.videoAspect in 0.1f..0.85f
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.background),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .statusBarsPadding(),
            ) {
                LiveInteractiveVideoBox(
                    playerHolder = playerHolder,
                    room = currentRoomInfo,
                    resolving = resolving,
                    resolveError = resolveError,
                    isFullscreen = false,
                    showControls = showControls,
                    controlsLocked = false,
                    danmakuEnabled = playerConfig.danmakuEnabled,
                    qualities = qualities,
                    activeQualityId = activeQualityId,
                    lines = lines,
                    activeLineIndex = activeLineIndex,
                    onToggleControls = { showControls = !showControls },
                    onToggleLock = {},
                    onBack = { LiveCastStore.closeRoom() },
                    onMinimize = { LiveCastStore.minimizeRoom() },
                    onEnterPip = { PipController.enter(context) },
                    onToggleFullscreen = { enterFullscreen(portraitStream = isVerticalStream) },
                    onRotateOrientation = { enterFullscreen(portraitStream = false) },
                    onToggleDanmaku = {
                        LiveCastStore.updatePlayerConfig { it.copy(danmakuEnabled = !it.danmakuEnabled) }
                    },
                    onSelectQuality = { qId ->
                        if (qId != activeQualityId) loadAndStartStream(qId, resetDanmaku = false)
                    },
                    onSelectLine = { idx ->
                        if (idx in lines.indices && idx != activeLineIndex) {
                            activeLineIndex = idx
                            playerHolder.playStream(lines[idx].url, lines[idx].headers)
                        }
                    },
                    onOpenSettings = { showSettingsSheet = true },
                    onRetry = { loadAndStartStream(activeQualityId, resetDanmaku = false) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(if (isVerticalStream) (4f / 4.3f) else (16f / 9f)),
                )
            }

            StreamerHeaderStrip(
                room = currentRoomInfo,
                accent = accent,
                isFollowed = isFollowed,
                onToggleFollow = {
                    val now = LiveCastStore.toggleFollow(currentRoomInfo)
                    Toast.makeText(context, if (now) "已关注 ${currentRoomInfo.streamerName}" else "已取消关注", Toast.LENGTH_SHORT).show()
                },
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding(),
            ) {
                LiveRoomSideOrBottomTabs(
                    subTab = portraitSubTab,
                    onSelectTab = { portraitSubTab = it },
                    chatMessages = chatMessages,
                    room = currentRoomInfo,
                    qualities = qualities,
                    activeQualityId = activeQualityId,
                    lines = lines,
                    activeLineIndex = activeLineIndex,
                    relatedRooms = relatedRooms,
                    onSelectQuality = { qId ->
                        if (qId != activeQualityId) loadAndStartStream(qId, resetDanmaku = false)
                    },
                    onSelectLine = { idx ->
                        if (idx in lines.indices) {
                            activeLineIndex = idx
                            playerHolder.playStream(lines[idx].url, lines[idx].headers)
                        }
                    },
                    onOpenRelatedRoom = { nextRoom -> LiveCastStore.openRoom(nextRoom) },
                    onCopyStreamUrl = { url ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("live_url", url))
                        Toast.makeText(context, "已复制直播流直链", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            LivePlayerQuickSettingsSheet(
                config = playerConfig,
                onUpdateConfig = { transform -> LiveCastStore.updatePlayerConfig(transform) },
                onClearDanmaku = { playerHolder.clearDanmakuScreen() },
            )
        }
    }
}

@Composable
private fun LiveVideoSurface(
    playerHolder: LiveRoomPlayerHolder,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            android.widget.FrameLayout(ctx).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
            }
        },
        update = { wrapper ->
            val target = playerHolder.container
            if (target.parent !== wrapper) {
                (target.parent as? ViewGroup)?.removeView(target)
                wrapper.addView(
                    target,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun LiveInteractiveVideoBox(
    playerHolder: LiveRoomPlayerHolder,
    room: LiveRoomItem,
    resolving: Boolean,
    resolveError: String,
    isFullscreen: Boolean,
    showControls: Boolean,
    controlsLocked: Boolean,
    danmakuEnabled: Boolean,
    qualities: List<LiveQualityOption>,
    activeQualityId: String,
    lines: List<LivePlayLine>,
    activeLineIndex: Int,
    onToggleControls: () -> Unit,
    onToggleLock: () -> Unit,
    onBack: () -> Unit,
    onMinimize: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onRotateOrientation: () -> Unit,
    onToggleDanmaku: () -> Unit,
    onSelectQuality: (String) -> Unit,
    onSelectLine: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    var gestureHudText by remember { mutableStateOf("") }
    var gestureHudIsBrightness by remember { mutableStateOf(true) }
    var showQualityPopup by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier
            .background(Color.Black)
            .pointerInput(isFullscreen, controlsLocked) {
                detectTapGestures(
                    onTap = {
                        showQualityPopup = false
                        onToggleControls()
                    },
                    onDoubleTap = {
                        if (!controlsLocked) {
                            playerHolder.togglePlayPause()
                        }
                    },
                )
            }
            .pointerInput(isFullscreen, controlsLocked) {
                if (!isFullscreen || controlsLocked) return@pointerInput
                var startX = 0f
                var accumDy = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        startX = offset.x
                        accumDy = 0f
                    },
                    onDragEnd = { gestureHudText = "" },
                    onDragCancel = { gestureHudText = "" },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        accumDy -= dragAmount.y
                        val heightPx = size.height.coerceAtLeast(1)
                        val leftSide = startX < size.width * 0.5f
                        if (leftSide) {
                            val win = activity?.window
                            if (win != null) {
                                val lp = win.attributes
                                val cur = if (lp.screenBrightness < 0f) 0.5f else lp.screenBrightness
                                val next = (cur + (-dragAmount.y / heightPx) * 1.15f).coerceIn(0.03f, 1.0f)
                                lp.screenBrightness = next
                                win.attributes = lp
                                gestureHudIsBrightness = true
                                gestureHudText = "亮度 ${(next * 100).roundToInt()}%"
                            }
                        } else if (audioManager != null) {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            if (abs(accumDy) >= heightPx / (maxVol * 1.4f)) {
                                val step = if (accumDy > 0) 1 else -1
                                accumDy = 0f
                                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val next = (cur + step).coerceIn(0, maxVol)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                gestureHudIsBrightness = false
                                gestureHudText = "音量 ${(next * 100f / maxVol).roundToInt()}%"
                            }
                        }
                    },
                )
            },
    ) {
        LiveVideoSurface(
            playerHolder = playerHolder,
            modifier = Modifier.fillMaxSize(),
        )

        // Buffering / Resolving Indicator
        val isBuffering = resolving ||
            playerHolder.playState == VideoView.STATE_PREPARING ||
            playerHolder.playState == VideoView.STATE_BUFFERING
        if (isBuffering && resolveError.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(32.dp),
                )
                val speedTxt = formatSpeed(playerHolder.tcpSpeedBytes)
                if (speedTxt.isNotEmpty() || resolving) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (resolving) "正在解析直播源…" else speedTxt,
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 11.sp,
                    )
                }
            }
        }

        // Error State
        if (resolveError.isNotEmpty() || playerHolder.playState == VideoView.STATE_ERROR) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.76f))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = resolveError.ifBlank { "当前直播流连接异常" },
                    color = Color.White,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text("重新连接", fontSize = 12.sp)
                    }
                    if (lines.size > 1) {
                        Button(
                            onClick = { onSelectLine((activeLineIndex + 1) % lines.size) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Text("切换备用线路", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Brightness / Volume Gesture HUD
        if (gestureHudText.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (gestureHudIsBrightness) Icons.Rounded.Brightness6 else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(gestureHudText, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Lock button in fullscreen
        if (isFullscreen && showControls) {
            IconButton(
                onClick = onToggleLock,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 16.dp)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f)),
            ) {
                Icon(
                    imageVector = if (controlsLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = "屏幕锁",
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        // Top & Bottom HUD Controls
        AnimatedVisibility(
            visible = showControls && !controlsLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        )
                        .padding(horizontal = if (isFullscreen) 14.dp else 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = room.title,
                            color = Color.White,
                            fontSize = if (isFullscreen) 14.sp else 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val metaParts = buildList {
                            add(room.sourceName)
                            if (playerHolder.videoResolution.isNotBlank()) add(playerHolder.videoResolution)
                            val spd = formatSpeed(playerHolder.tcpSpeedBytes)
                            if (spd.isNotBlank()) add(spd)
                        }
                        Text(
                            text = metaParts.joinToString(" · "),
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }

                    // In-app Mini Floating Window
                    IconButton(onClick = onMinimize, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "应用内悬浮窗",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (isFullscreen && PipController.isSupported(context)) {
                        Text(
                            text = "画中画",
                            color = Color.White,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable(onClick = onEnterPip)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "画面与弹幕设置",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Bottom Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.76f)),
                            ),
                        )
                        .padding(horizontal = if (isFullscreen) 14.dp else 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { playerHolder.togglePlayPause() },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = if (playerHolder.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "播放/暂停",
                            tint = Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    IconButton(
                        onClick = { playerHolder.reloadCurrentStream() },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新直播流",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onToggleDanmaku,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = if (danmakuEnabled) Icons.Rounded.SpeakerNotes else Icons.Rounded.SpeakerNotesOff,
                            contentDescription = "弹幕开关",
                            tint = if (danmakuEnabled) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = { playerHolder.toggleMute() },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = if (playerHolder.isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "静音",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    // Quality quick selector pill
                    val currentQLabel = qualities.firstOrNull { it.id == activeQualityId }?.label
                        ?: qualities.firstOrNull()?.label
                        ?: ""
                    if (currentQLabel.isNotBlank() && (qualities.size > 1 || lines.size > 1)) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.18f))
                                .clickable { showQualityPopup = !showQualityPopup }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = currentQLabel,
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }

                    if (isFullscreen) {
                        IconButton(onClick = onRotateOrientation, modifier = Modifier.size(34.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.ScreenRotation,
                                contentDescription = "横竖屏旋转",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                            contentDescription = "全屏",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                // Inline Quality & Line Switcher Overlay Card
                if (showQualityPopup) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 14.dp, bottom = 46.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.88f))
                            .border(0.5.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (qualities.isNotEmpty()) {
                            Text("画质选择", color = Color.White.copy(alpha = 0.65f), fontSize = 10.5.sp)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                qualities.forEach { q ->
                                    val sel = q.id == activeQualityId
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) Color(0xFF0EA5E9) else Color.White.copy(alpha = 0.14f))
                                            .clickable {
                                                showQualityPopup = false
                                                onSelectQuality(q.id)
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(q.label, color = Color.White, fontSize = 11.5.sp)
                                    }
                                }
                            }
                        }
                        if (lines.size > 1) {
                            Text("CDN 线路", color = Color.White.copy(alpha = 0.65f), fontSize = 10.5.sp)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                lines.forEachIndexed { idx, line ->
                                    val sel = idx == activeLineIndex
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) Color(0xFF10B981) else Color.White.copy(alpha = 0.14f))
                                            .clickable {
                                                showQualityPopup = false
                                                onSelectLine(idx)
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(line.name, color = Color.White, fontSize = 11.5.sp)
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

@Composable
private fun StreamerHeaderStrip(
    room: LiveRoomItem,
    accent: Color,
    isFollowed: Boolean,
    onToggleFollow: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerLow)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = normalizeImageUrl(room.streamerAvatar.ifBlank { room.coverUrl }),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.18f)),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = room.streamerName.ifBlank { room.title },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(accent.copy(alpha = 0.15f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = room.sourceName,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
            }
            val subInfo = buildList {
                if (room.categoryName.isNotBlank()) add(room.categoryName)
                if (room.displayOnline.isNotBlank()) add("热度 ${room.displayOnline}")
                add("房号 ${room.roomId}")
            }.joinToString(" · ")
            Text(
                text = subInfo,
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (isFollowed) scheme.surfaceVariant else accent)
                .clickable(onClick = onToggleFollow)
                .padding(horizontal = 13.dp, vertical = 6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (isFollowed) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = null,
                    tint = if (isFollowed) Color(0xFFF43F5E) else Color.White,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (isFollowed) "已关注" else "关注",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isFollowed) scheme.onSurface else Color.White,
                )
            }
        }
    }
}

@Composable
private fun LiveRoomSideOrBottomTabs(
    subTab: Int,
    onSelectTab: (Int) -> Unit,
    chatMessages: List<LiveDanmakuMessage>,
    room: LiveRoomItem,
    qualities: List<LiveQualityOption>,
    activeQualityId: String,
    lines: List<LivePlayLine>,
    activeLineIndex: Int,
    relatedRooms: List<LiveRoomItem>,
    onSelectQuality: (String) -> Unit,
    onSelectLine: (Int) -> Unit,
    onOpenRelatedRoom: (LiveRoomItem) -> Unit,
    onCopyStreamUrl: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize()) {
        // Clean segmented pill row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "实时弹幕 (${chatMessages.count { !it.isSystem }})",
                "画质与线路",
                "同台热播",
            ).forEachIndexed { idx, label ->
                LiveFilterPill(
                    label = label,
                    selected = subTab == idx,
                    onClick = { onSelectTab(idx) },
                )
            }
        }

        when (subTab) {
            0 -> {
                val listState = rememberLazyListState()
                LaunchedEffect(chatMessages.size) {
                    if (chatMessages.isNotEmpty()) {
                        listState.animateScrollToItem(chatMessages.size - 1)
                    }
                }
                if (chatMessages.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("等待实时弹幕推流…", fontSize = 12.5.sp, color = scheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(chatMessages, key = { it.id }) { dm ->
                            if (dm.isSystem) {
                                Text(
                                    text = dm.text,
                                    fontSize = 11.5.sp,
                                    color = scheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(scheme.primary.copy(alpha = 0.09f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            } else {
                                Text(
                                    text = buildAnnotatedString {
                                        if (dm.badge.isNotBlank()) {
                                            withStyle(SpanStyle(color = scheme.tertiary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)) {
                                                append("[${dm.badge}] ")
                                            }
                                        }
                                        if (dm.user.isNotBlank()) {
                                            withStyle(SpanStyle(color = scheme.onSurfaceVariant, fontWeight = FontWeight.Medium)) {
                                                append("${dm.user}：")
                                            }
                                        }
                                        withStyle(SpanStyle(color = scheme.onSurface)) {
                                            append(dm.text)
                                        }
                                    },
                                    fontSize = 12.8.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (qualities.isNotEmpty()) {
                        Text("清晰度切换", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            qualities.forEach { q ->
                                LiveFilterPill(
                                    label = q.label,
                                    selected = q.id == activeQualityId,
                                    onClick = { onSelectQuality(q.id) },
                                )
                            }
                        }
                    }

                    if (lines.isNotEmpty()) {
                        Text("CDN 播放线路", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            lines.forEachIndexed { idx, line ->
                                val selected = idx == activeLineIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (selected) scheme.primary.copy(alpha = 0.12f)
                                            else scheme.surfaceContainerLow,
                                        )
                                        .border(
                                            width = if (selected) 1.dp else 0.5.dp,
                                            color = if (selected) scheme.primary.copy(alpha = 0.6f) else scheme.outlineVariant.copy(alpha = 0.3f),
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .clickable { onSelectLine(idx) }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.HighQuality,
                                        contentDescription = null,
                                        tint = if (selected) scheme.primary else scheme.onSurfaceVariant,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = line.name,
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) scheme.primary else scheme.onSurface,
                                        )
                                        val proto = when {
                                            line.formatHint.isNotBlank() -> line.formatHint.uppercase()
                                            line.url.contains(".flv", true) -> "HTTP-FLV 低延迟流"
                                            line.url.contains(".m3u8", true) -> "HLS (M3U8) 流"
                                            else -> "实时流"
                                        }
                                        Text(proto, fontSize = 11.sp, color = scheme.onSurfaceVariant)
                                    }
                                    IconButton(
                                        onClick = { onCopyStreamUrl(line.url) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "复制直链",
                                            tint = scheme.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (room.announcement.isNotBlank()) {
                        Text("直播间公告", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                        Text(
                            text = room.announcement,
                            fontSize = 12.sp,
                            color = scheme.onSurfaceVariant,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }

            2 -> {
                if (relatedRooms.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无同平台其它推荐房间", fontSize = 12.5.sp, color = scheme.onSurfaceVariant)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(relatedRooms, key = { it.roomKey }) { item ->
                            LiveRoomCard(
                                room = item,
                                showPlatformBadge = false,
                                onClick = { onOpenRelatedRoom(item) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingMiniLiveWindow(
    room: LiveRoomItem,
    playerHolder: LiveRoomPlayerHolder,
    overlayCtx: GlobalOverlayContext,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val winWidth = 204.dp
        val winHeight = 115.dp
        val maxX = with(density) { (maxWidth - winWidth - 12.dp).toPx().coerceAtLeast(0f) }
        val maxY = with(density) { (maxHeight - winHeight - overlayCtx.bottomClearance - 20.dp).toPx().coerceAtLeast(0f) }

        LaunchedEffect(maxX, maxY) {
            if (offsetX == 0f && offsetY == 0f) {
                offsetX = maxX
                offsetY = (maxY * 0.82f).coerceIn(0f, maxY)
            } else {
                offsetX = offsetX.coerceIn(0f, maxX)
                offsetY = offsetY.coerceIn(0f, maxY)
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 8.dp,
            shadowElevation = 10.dp,
            color = Color.Black,
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .size(winWidth, winHeight)
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .pointerInput(maxX, maxY) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        offsetX = (offsetX + dragAmount.x).coerceIn(0f, maxX)
                        offsetY = (offsetY + dragAmount.y).coerceIn(0f, maxY)
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onExpand,
                ),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                LiveVideoSurface(playerHolder = playerHolder, modifier = Modifier.fillMaxSize())

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(11.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = room.streamerName.ifBlank { room.title },
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = "展开",
                        tint = Color.White,
                        modifier = Modifier
                            .size(17.dp)
                            .clickable(onClick = onExpand)
                            .padding(2.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier
                            .size(17.dp)
                            .clickable(onClick = onClose)
                            .padding(2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LivePlayerQuickSettingsSheet(
    config: LivePlayerConfig,
    onUpdateConfig: ((LivePlayerConfig) -> LivePlayerConfig) -> Unit,
    onClearDanmaku: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val decoders = remember { availableDecoderChoices() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("画面、解码与弹幕设置", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)

        // Screen Aspect Ratio
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.AspectRatio, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(17.dp))
                Text("画面比例（默认保持比例贴边适应）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveCastScaleOptions.forEach { (mode, label) ->
                    LiveFilterPill(
                        label = label,
                        selected = config.scaleMode == mode,
                        onClick = { onUpdateConfig { it.copy(scaleMode = mode) } },
                    )
                }
            }
        }

        // Video Decoder Kernel
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("播放解码内核", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                decoders.forEach { d ->
                    LiveFilterPill(
                        label = d.label,
                        selected = config.decoderMode == d.mode,
                        onClick = { onUpdateConfig { it.copy(decoderMode = d.mode) } },
                    )
                }
            }
        }

        // Danmaku Area
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("实时弹幕显示区域", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "清空屏幕弹幕",
                    fontSize = 12.sp,
                    color = scheme.primary,
                    modifier = Modifier.clickable(onClick = onClearDanmaku),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.25f to "1/4 屏", 0.5f to "半屏", 0.75f to "3/4 屏", 1.0f to "满屏").forEach { (frac, label) ->
                    LiveFilterPill(
                        label = label,
                        selected = abs(config.danmakuAreaFraction - frac) < 0.05f,
                        onClick = { onUpdateConfig { it.copy(danmakuAreaFraction = frac) } },
                    )
                }
            }
        }

        // Danmaku Opacity / Scale / Speed Sliders
        SettingSliderRow(
            title = "弹幕不透明度",
            valueText = "${(config.danmakuAlpha * 100).roundToInt()}%",
            value = config.danmakuAlpha,
            range = 0.2f..1.0f,
            onChange = { v -> onUpdateConfig { it.copy(danmakuAlpha = v) } },
        )
        SettingSliderRow(
            title = "弹幕字号缩放",
            valueText = String.format(java.util.Locale.US, "%.1fx", config.danmakuScale),
            value = config.danmakuScale,
            range = 0.6f..1.8f,
            onChange = { v -> onUpdateConfig { it.copy(danmakuScale = v) } },
        )
        SettingSliderRow(
            title = "弹幕飞行速度",
            valueText = String.format(java.util.Locale.US, "%.1fx", config.danmakuSpeed),
            value = config.danmakuSpeed,
            range = 0.5f..2.0f,
            onChange = { v -> onUpdateConfig { it.copy(danmakuSpeed = v) } },
        )

        // Toggles
        SettingSwitchRow(
            title = "卡顿/断流自动切换备用线路",
            subtitle = "缓冲超时 ${config.stallTimeoutSec}s 自动切换下一个 CDN 节点",
            checked = config.autoSwitchLineOnStall,
            onCheckedChange = { v -> onUpdateConfig { it.copy(autoSwitchLineOnStall = v) } },
        )
        SettingSwitchRow(
            title = "退至后台继续播放直播音频",
            subtitle = "锁屏或切换应用时不暂停声音（听播模式）",
            checked = config.backgroundAudioPlay,
            onCheckedChange = { v -> onUpdateConfig { it.copy(backgroundAudioPlay = v) } },
        )
        SettingSwitchRow(
            title = "返回时自动缩小为应用内悬浮窗",
            subtitle = "播放中按返回键进入小窗，方便边看边逛",
            checked = config.autoMiniWindowOnBack,
            onCheckedChange = { v -> onUpdateConfig { it.copy(autoMiniWindowOnBack = v) } },
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, fontSize = 12.5.sp, color = scheme.onSurface)
            Text(valueText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(28.dp),
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = scheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
