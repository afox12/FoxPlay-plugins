package com.github.tvbox.osc.mobile.ext.music.ui.player

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LrcParser
import com.github.tvbox.osc.mobile.ext.music.model.LyricLine
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.PlayRepeatMode
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlaybackState
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlayerController
import com.github.tvbox.osc.mobile.ext.music.source.MusicSourceCoordinator
import com.github.tvbox.osc.mobile.ext.music.store.MusicPreferencesState
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.github.tvbox.osc.mobile.extension.GlobalOverlayContext

@Composable
fun MusicGlobalOverlay(ctx: GlobalOverlayContext) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MusicPlayerController.init(context) }
    LaunchedEffect(ctx.hostMediaActive) {
        MusicPlayerController.onHostMediaActiveChanged(ctx.hostMediaActive)
    }

    val playback by MusicPlayerController.state.collectAsStateWithLifecycle()
    val prefs by MusicStore.prefs.collectAsStateWithLifecycle()
    val favorites by MusicStore.favorites.collectAsStateWithLifecycle()
    var showQueueSheet by remember { mutableStateOf(false) }
    var showSourceSheet by remember { mutableStateOf(false) }
    var showLyricSettingsSheet by remember { mutableStateOf(false) }
    var showMiniLyricQuickBar by remember { mutableStateOf(false) }

    LaunchedEffect(playback.lyricSettingsSheetRequested) {
        if (playback.lyricSettingsSheetRequested) {
            showLyricSettingsSheet = true
            MusicPlayerController.consumeLyricSettingsRequest()
        }
    }

    val track = playback.currentTrack
    val shouldShowMiniBar = track != null &&
        !playback.miniBarDismissed &&
        !ctx.hostMediaActive &&
        !playback.fullPlayerVisible &&
        (prefs.showGlobalMiniPlayer || ctx.activeTabId == "music.home")

    LaunchedEffect(shouldShowMiniBar) {
        if (!shouldShowMiniBar) showMiniLyricQuickBar = false
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = shouldShowMiniBar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = ctx.sideStartClearance + 12.dp,
                    end = ctx.sideEndClearance + 12.dp,
                    bottom = ctx.bottomClearance,
                )
                .widthIn(max = 560.dp),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            if (track != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.End,
                ) {
                    // 底部迷你条上方的「歌词显隐 / 锁定 / 状态栏词」快捷胶囊浮层
                    AnimatedVisibility(
                        visible = showMiniLyricQuickBar,
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                    ) {
                        MiniBarLyricControlCapsule(
                            prefs = prefs,
                            onOpenStyleSheet = {
                                showMiniLyricQuickBar = false
                                showLyricSettingsSheet = true
                            },
                            onDismiss = { showMiniLyricQuickBar = false },
                        )
                    }
                    MiniPlayerBar(
                        track = track,
                        playback = playback,
                        prefs = prefs,
                        lyricMenuExpanded = showMiniLyricQuickBar,
                        isFavorite = favorites.any { it.uniqueKey == track.uniqueKey },
                        onOpenFull = {
                            showMiniLyricQuickBar = false
                            MusicPlayerController.setFullPlayerVisible(true)
                        },
                        onToggleFavorite = { MusicStore.toggleFavorite(track) },
                        onTogglePlay = { MusicPlayerController.togglePlay() },
                        onNext = { MusicPlayerController.skipNext() },
                        onTapLyricControl = {
                            // 若桌面词与状态栏词均未开：单击直接开启桌面词并展开锁定/显隐快捷条；否则切换显隐锁定快捷条
                            if (!prefs.desktopLyricEnabled && !prefs.statusBarLyricEnabled && !showMiniLyricQuickBar) {
                                if (!DesktopLyricOverlayManager.canDrawOverlays(context)) {
                                    DesktopLyricOverlayManager.requestOverlayPermission(context)
                                } else {
                                    MusicStore.updatePrefs { it.copy(desktopLyricEnabled = true, desktopLyricLocked = false) }
                                    showMiniLyricQuickBar = true
                                }
                            } else {
                                showMiniLyricQuickBar = !showMiniLyricQuickBar
                            }
                        },
                        onCloseMiniBar = {
                            showMiniLyricQuickBar = false
                            MusicPlayerController.dismissMiniBar()
                        },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = playback.fullPlayerVisible && track != null && !ctx.hostMediaActive,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            if (track != null) {
                FullMusicPlayerScreen(
                    track = track,
                    playback = playback,
                    prefs = prefs,
                    repeatMode = prefs.repeatMode,
                    preferredQuality = prefs.preferredQuality,
                    isFavorite = favorites.any { it.uniqueKey == track.uniqueKey },
                    onCollapse = { MusicPlayerController.setFullPlayerVisible(false) },
                    onToggleFavorite = { MusicStore.toggleFavorite(track) },
                    onOpenSourceSheet = { showSourceSheet = true },
                    onOpenQueueSheet = { showQueueSheet = true },
                    onOpenLyricSettings = { showLyricSettingsSheet = true },
                )
            }
        }
    }

    if (showQueueSheet) {
        MusicQueueSheet(
            playback = playback,
            onDismiss = { showQueueSheet = false },
        )
    }

    if (showSourceSheet && track != null) {
        MusicSwitchSourceSheet(
            track = track,
            playback = playback,
            currentQuality = prefs.preferredQuality,
            onDismiss = { showSourceSheet = false },
        )
    }

    if (showLyricSettingsSheet) {
        MusicLyricAndFavoriteSheet(
            prefs = prefs,
            onDismiss = { showLyricSettingsSheet = false },
        )
    }
}

@Composable
private fun MiniBarLyricControlCapsule(
    prefs: MusicPreferencesState,
    onOpenStyleSheet: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerHigh.copy(alpha = 0.97f),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        modifier = Modifier
            .padding(bottom = 6.dp)
            .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 1. 桌面悬浮歌词 显隐
            val desktopOn = prefs.desktopLyricEnabled
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (desktopOn) scheme.primary else scheme.surfaceVariant.copy(alpha = 0.7f))
                    .clickable {
                        if (!desktopOn && !DesktopLyricOverlayManager.canDrawOverlays(context)) {
                            DesktopLyricOverlayManager.requestOverlayPermission(context)
                        } else {
                            MusicStore.updatePrefs { it.copy(desktopLyricEnabled = !desktopOn) }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (desktopOn) "桌面词·显" else "桌面词·隐",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (desktopOn) scheme.onPrimary else scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            // 2. 桌面歌词 锁定 / 解锁
            val locked = prefs.desktopLyricEnabled && prefs.desktopLyricLocked
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (locked) scheme.primaryContainer
                        else scheme.surfaceVariant.copy(alpha = 0.7f),
                    )
                    .clickable {
                        if (!prefs.desktopLyricEnabled) {
                            if (!DesktopLyricOverlayManager.canDrawOverlays(context)) {
                                DesktopLyricOverlayManager.requestOverlayPermission(context)
                            } else {
                                MusicStore.updatePrefs { it.copy(desktopLyricEnabled = true, desktopLyricLocked = true) }
                            }
                        } else {
                            MusicStore.updatePrefs { it.copy(desktopLyricLocked = !it.desktopLyricLocked) }
                        }
                    }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = null,
                    tint = if (locked) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (locked) "已锁定" else "锁定",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (locked) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            // 3. 顶部状态栏歌词 显隐
            val sbOn = prefs.statusBarLyricEnabled
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (sbOn) scheme.primary else scheme.surfaceVariant.copy(alpha = 0.7f))
                    .clickable {
                        if (!sbOn && !DesktopLyricOverlayManager.canDrawOverlays(context)) {
                            DesktopLyricOverlayManager.requestOverlayPermission(context)
                        }
                        MusicStore.updatePrefs { it.copy(statusBarLyricEnabled = !sbOn, statusBarTopOverlay = true) }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (sbOn) "状态栏·显" else "状态栏·隐",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (sbOn) scheme.onPrimary else scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            // 4. 六维无极样式调节入口
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.7f))
                    .clickable(onClick = onOpenStyleSheet)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "样式",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = "收起",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
            )
        }
    }
}

@Composable
private fun MiniPlayerBar(
    track: MusicTrack,
    playback: MusicPlaybackState,
    prefs: MusicPreferencesState,
    lyricMenuExpanded: Boolean,
    isFavorite: Boolean,
    onOpenFull: () -> Unit,
    onToggleFavorite: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onTapLyricControl: () -> Unit,
    onCloseMiniBar: () -> Unit,
) {
    val livePosMs = rememberSmoothPositionMs(playback)
    val progress = if (playback.durationMs > 0L) {
        (livePosMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val scheme = MaterialTheme.colorScheme

    // 黑胶旋转角度：播放时平滑匀速旋转，暂停时停在当前角度不回跳，切歌时归零
    var rotationDeg by remember(track.uniqueKey) { mutableFloatStateOf(0f) }
    LaunchedEffect(track.uniqueKey, playback.playing) {
        if (!playback.playing) return@LaunchedEffect
        var lastNanos = withFrameNanos { it }
        while (true) {
            val nowNanos = withFrameNanos { it }
            val dtSec = ((nowNanos - lastNanos).coerceAtLeast(0L)) / 1_000_000_000f
            lastNanos = nowNanos
            rotationDeg = (rotationDeg + dtSec * 24f) % 360f
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .border(0.8.dp, scheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(24.dp))
            .clickable(onClick = onOpenFull),
        shape = RoundedCornerShape(24.dp),
        color = scheme.surfaceContainerHigh.copy(alpha = 0.96f),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧圆盘：外圈环形播放进度 + 内圈旋转封面
            Box(
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                val trackRingColor = scheme.outlineVariant.copy(alpha = 0.42f)
                val activeRingColor = scheme.primary
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 2.4.dp.toPx()
                    val diameter = size.minDimension - strokePx
                    val topLeftOffset = androidx.compose.ui.geometry.Offset(strokePx / 2f, strokePx / 2f)
                    val arcSize = androidx.compose.ui.geometry.Size(diameter, diameter)
                    drawArc(
                        color = trackRingColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeftOffset,
                        size = arcSize,
                        style = Stroke(width = strokePx),
                    )
                    if (progress > 0.002f) {
                        drawArc(
                            color = activeRingColor,
                            startAngle = -90f,
                            sweepAngle = 360f * progress,
                            useCenter = false,
                            topLeft = topLeftOffset,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                }
                TrackArtwork(
                    coverUrl = track.coverUrl,
                    modifier = Modifier
                        .size(39.dp)
                        .graphicsLayer { rotationZ = rotationDeg }
                        .clip(CircleShape),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = playback.errorMessage
                    ?: playback.activeLyricText
                    ?: track.subtitleText.ifBlank { track.sourceName }
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = if (playback.errorMessage != null) scheme.error else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(31.dp)) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (isFavorite) Color(0xFFEF4444) else scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(34.dp)) {
                if (playback.buffering) {
                    CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playback.playing) "暂停" else "播放",
                        modifier = Modifier.size(23.dp),
                    )
                }
            }
            IconButton(onClick = onNext, modifier = Modifier.size(31.dp)) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", modifier = Modifier.size(20.dp))
            }
            // 底栏「词」显隐与锁定控制键（开启时高亮，锁定时带小锁角标）
            val anyLyricActive = prefs.desktopLyricEnabled || prefs.statusBarLyricEnabled
            val isLocked = prefs.desktopLyricEnabled && prefs.desktopLyricLocked
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        when {
                            lyricMenuExpanded || anyLyricActive -> scheme.primary.copy(alpha = 0.15f)
                            else -> Color.Transparent
                        },
                    )
                    .clickable(onClick = onTapLyricControl)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "词",
                        fontSize = 12.5.sp,
                        fontWeight = if (anyLyricActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (anyLyricActive || lyricMenuExpanded) scheme.primary else scheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (isLocked) {
                        Spacer(Modifier.width(1.dp))
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = "已锁定",
                            tint = scheme.primary,
                            modifier = Modifier.size(10.dp),
                        )
                    }
                }
            }
            IconButton(onClick = onCloseMiniBar, modifier = Modifier.size(29.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "关闭底栏播放条",
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun FullMusicPlayerScreen(
    track: MusicTrack,
    playback: MusicPlaybackState,
    prefs: MusicPreferencesState,
    repeatMode: PlayRepeatMode,
    preferredQuality: AudioQuality,
    isFavorite: Boolean,
    onCollapse: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenSourceSheet: () -> Unit,
    onOpenQueueSheet: () -> Unit,
    onOpenLyricSettings: () -> Unit,
) {
    val context = LocalContext.current
    BackHandler(onBack = onCollapse)
    var showLyricsView by remember { mutableStateOf(false) }
    var draggingProgress by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val livePosMs = rememberSmoothPositionMs(playback)

    val scheme = MaterialTheme.colorScheme
    val isLight = scheme.background.luminance() > 0.5f

    val fgPrimary = scheme.onBackground
    val fgSecondary = scheme.onSurfaceVariant
    val fgMuted = scheme.outline

    // 与桌面/状态栏悬浮歌词完全统一的样式参数（不篡改用户已唱色；仅在浅色背景且用户未开描边、未唱色接近纯白时微调未唱底色防隐形）
    val rawUnplayed = Color(prefs.lyricUnplayedColor)
    val accentColor = Color(LyricStyleHelper.applyAlpha(prefs.lyricPlayedColor, prefs.lyricAlpha))
    val unplayedColor = if (isLight && prefs.lyricStrokeWidthDp < 0.08f && rawUnplayed.luminance() > 0.78f) {
        fgPrimary.copy(alpha = (0.45f * prefs.lyricAlpha).coerceIn(0.14f, 0.85f))
    } else {
        Color(LyricStyleHelper.applyAlpha(prefs.lyricUnplayedColor, prefs.lyricAlpha * 0.72f))
    }
    val strokeColor = Color(LyricStyleHelper.applyAlpha(prefs.lyricStrokeColor, prefs.lyricAlpha))
    val lyricFontFamily = remember(prefs.lyricFontFamily, prefs.customFontPath) {
        LyricStyleHelper.resolveComposeFontFamily(prefs)
    }
    val lyricWeightValue = prefs.lyricFontWeight.coerceIn(100, 900)

    val capsuleBg = if (isLight) {
        scheme.surfaceContainerHighest.copy(alpha = 0.86f)
    } else {
        Color.White.copy(alpha = 0.12f)
    }
    val capsuleBorder = if (isLight) {
        scheme.outlineVariant.copy(alpha = 0.65f)
    } else {
        Color.White.copy(alpha = 0.08f)
    }
    val capsuleActiveBg = if (isLight) {
        scheme.primaryContainer
    } else {
        Color(0xFF38BDF8).copy(alpha = 0.28f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background),
    ) {
        if (track.coverUrl.isNotBlank()) {
            AsyncImage(
                model = track.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(if (isLight) 56.dp else 48.dp),
                alpha = if (isLight) 0.22f else 0.34f,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        if (isLight) {
                            listOf(
                                scheme.surface.copy(alpha = 0.72f),
                                scheme.background.copy(alpha = 0.84f),
                                scheme.background.copy(alpha = 0.96f),
                            )
                        } else {
                            listOf(
                                scheme.background.copy(alpha = 0.72f),
                                scheme.background.copy(alpha = 0.82f),
                                scheme.background.copy(alpha = 0.95f),
                            )
                        },
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            // 顶栏：收起、歌曲信息、歌词视图切换
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Rounded.KeyboardArrowDown, "收起", tint = fgPrimary, modifier = Modifier.size(28.dp))
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = track.title,
                        color = fgPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.subtitleText.ifBlank { track.sourceName },
                        color = fgSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { showLyricsView = !showLyricsView }) {
                    Icon(
                        imageVector = if (showLyricsView) Icons.Rounded.Album else Icons.Rounded.Lyrics,
                        contentDescription = "切换歌词视图",
                        tint = if (showLyricsView) scheme.primary else fgSecondary,
                    )
                }
            }

            // 中部：封面视图 vs 逐字卡拉OK滚动双语歌词视图
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (showLyricsView) {
                    LyricsScrollPanel(
                        playback = playback,
                        livePosMs = livePosMs,
                        prefs = prefs,
                        accentColor = accentColor,
                        unplayedColor = unplayedColor,
                        inactiveLineColor = unplayedColor.copy(
                            alpha = (unplayedColor.alpha * (if (isLight) 0.78f else 0.68f)).coerceAtLeast(0.22f),
                        ),
                        translationActiveColor = fgPrimary.copy(alpha = 0.78f * prefs.lyricAlpha),
                        translationInactiveColor = fgSecondary.copy(alpha = 0.52f * prefs.lyricAlpha),
                        hintColor = fgSecondary,
                        strokeColor = strokeColor,
                        fontFamily = lyricFontFamily,
                        fontWeightValue = lyricWeightValue,
                        onTapEmptyArea = { showLyricsView = false },
                        onSeekToLine = { timeMs -> MusicPlayerController.seekTo(timeMs) },
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val coverShape = RoundedCornerShape(24.dp)
                        TrackArtwork(
                            coverUrl = track.coverUrl,
                            modifier = Modifier
                                .widthIn(max = 296.dp)
                                .fillMaxWidth(0.76f)
                                .aspectRatio(1f)
                                .shadow(
                                    elevation = if (isLight) 12.dp else 18.dp,
                                    shape = coverShape,
                                    ambientColor = scheme.primary.copy(alpha = 0.14f),
                                    spotColor = Color.Black.copy(alpha = if (isLight) 0.14f else 0.45f),
                                )
                                .clip(coverShape)
                                .border(
                                    width = 0.8.dp,
                                    color = if (isLight) scheme.outlineVariant.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.14f),
                                    shape = coverShape,
                                )
                                .clickable { showLyricsView = true },
                        )
                        Spacer(Modifier.height(20.dp))
                        val liveIdx = LrcParser.activeLineIndex(playback.lyrics, livePosMs)
                        val currentLine = playback.lyrics.getOrNull(liveIdx)
                        val displayLine = currentLine ?: playback.lyrics.firstOrNull()
                        if (playback.errorMessage != null) {
                            Text(
                                text = playback.errorMessage,
                                color = scheme.error,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        } else if (displayLine != null) {
                            val coverSweepOverride = when {
                                !prefs.wordByWordLyric -> 1f
                                currentLine == null -> 1f
                                else -> null
                            }
                            Box(
                                modifier = Modifier
                                    .clickable { showLyricsView = true }
                                    .padding(horizontal = 16.dp),
                            ) {
                                KaraokeLyricLineText(
                                    line = displayLine,
                                    positionMs = livePosMs,
                                    fontSize = prefs.inAppLyricFontSp.coerceIn(13f, 32f).sp,
                                    activeColor = accentColor,
                                    unplayedColor = unplayedColor,
                                    strokeColor = strokeColor,
                                    strokeWidthDp = prefs.lyricStrokeWidthDp,
                                    fontFamily = lyricFontFamily,
                                    fontWeightValue = lyricWeightValue,
                                    overrideSweepFraction = coverSweepOverride,
                                    maxLines = 2,
                                )
                            }
                        } else {
                            val fallbackHint = when {
                                playback.lyricLoading -> "正在获取歌词…"
                                else -> "轻触封面查看歌词"
                            }
                            Text(
                                text = fallbackHint,
                                color = fgSecondary,
                                fontSize = 15.sp,
                                fontFamily = lyricFontFamily,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clickable { showLyricsView = true }
                                    .padding(horizontal = 16.dp),
                            )
                        }
                        if (!displayLine?.translation.isNullOrBlank() && playback.errorMessage == null) {
                            Text(
                                text = displayLine?.translation.orEmpty(),
                                color = fgSecondary.copy(alpha = 0.82f * prefs.lyricAlpha),
                                fontSize = 13.sp,
                                fontFamily = lyricFontFamily,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp),
                            )
                        }
                    }
                }
            }

            // 生效音源/音质 + 桌面词 + 歌词设置胶囊栏（位于封面下方、进度条上方，单手易触达）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeSourceLabel = playback.activeStream?.resolvedBySourceName ?: track.sourceName
                val qualityLabel = (playback.activeStream?.quality ?: preferredQuality).shortLabel
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .widthIn(max = 152.dp)
                        .clip(RoundedCornerShape(50))
                        .background(capsuleBg)
                        .border(0.6.dp, capsuleBorder, RoundedCornerShape(50))
                        .clickable(onClick = onOpenSourceSheet)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.SwapHoriz,
                        null,
                        tint = scheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "$activeSourceLabel · $qualityLabel",
                        color = fgPrimary.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (prefs.desktopLyricEnabled) capsuleActiveBg else capsuleBg)
                        .border(
                            0.6.dp,
                            if (prefs.desktopLyricEnabled) scheme.primary.copy(alpha = 0.35f) else capsuleBorder,
                            RoundedCornerShape(50),
                        )
                        .clickable {
                            if (!prefs.desktopLyricEnabled && !DesktopLyricOverlayManager.canDrawOverlays(context)) {
                                DesktopLyricOverlayManager.requestOverlayPermission(context)
                            } else if (prefs.desktopLyricEnabled && prefs.desktopLyricLocked) {
                                MusicStore.updatePrefs { it.copy(desktopLyricLocked = false) }
                                Toast.makeText(context, "已解锁桌面歌词", Toast.LENGTH_SHORT).show()
                            } else {
                                val next = !prefs.desktopLyricEnabled
                                MusicStore.updatePrefs { it.copy(desktopLyricEnabled = next) }
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val activePillContent = if (isLight) scheme.onPrimaryContainer else Color.White
                    Icon(
                        Icons.Rounded.Subtitles,
                        null,
                        tint = if (prefs.desktopLyricEnabled) scheme.primary else fgSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = when {
                            prefs.desktopLyricEnabled && prefs.desktopLyricLocked -> "解锁词"
                            else -> "桌面词"
                        },
                        color = if (prefs.desktopLyricEnabled) activePillContent else fgPrimary.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        fontWeight = if (prefs.desktopLyricEnabled) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(capsuleBg)
                        .border(0.6.dp, capsuleBorder, RoundedCornerShape(50))
                        .clickable(onClick = onOpenLyricSettings)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Tune, null, tint = fgSecondary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "设置",
                        color = fgPrimary.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // 进度条
            val duration = playback.durationMs.coerceAtLeast(1L)
            val liveFraction = if (playback.durationMs > 0L) {
                (playback.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else 0f
            val sliderValue = if (draggingProgress) dragFraction else liveFraction

            Slider(
                value = sliderValue,
                onValueChange = { value ->
                    draggingProgress = true
                    dragFraction = value
                },
                onValueChangeFinished = {
                    val targetMs = (dragFraction * duration).toLong()
                    draggingProgress = false
                    MusicPlayerController.seekTo(targetMs)
                },
                colors = SliderDefaults.colors(
                    thumbColor = if (isLight) scheme.primary else Color.White,
                    activeTrackColor = if (isLight) scheme.primary else Color.White,
                    inactiveTrackColor = if (isLight) scheme.outlineVariant else Color.White.copy(alpha = 0.24f),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val displayedPos = if (draggingProgress) (dragFraction * duration).toLong() else playback.positionMs
                Text(formatTimeMs(displayedPos), color = fgSecondary, fontSize = 12.sp)
                Text(formatTimeMs(playback.durationMs), color = fgSecondary, fontSize = 12.sp)
            }

            Spacer(Modifier.height(10.dp))

            // 底部播放控制栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    MusicStore.updatePrefs { it.copy(repeatMode = repeatMode.next()) }
                }) {
                    val icon = when (repeatMode) {
                        PlayRepeatMode.LOOP_ONE -> Icons.Rounded.RepeatOne
                        PlayRepeatMode.SHUFFLE -> Icons.Rounded.Shuffle
                        PlayRepeatMode.LOOP_ALL, PlayRepeatMode.SEQUENCE -> Icons.Rounded.Repeat
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = repeatMode.label,
                        tint = when {
                            repeatMode == PlayRepeatMode.SEQUENCE -> fgMuted
                            isLight -> scheme.primary
                            else -> Color.White
                        },
                    )
                }

                IconButton(onClick = { MusicPlayerController.skipPrevious() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, "上一首", tint = fgPrimary, modifier = Modifier.size(34.dp))
                }

                val playBtnBg = if (isLight) scheme.primary else Color.White
                val playBtnFg = if (isLight) scheme.onPrimary else Color(0xFF0E1117)
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .shadow(
                            elevation = if (isLight) 8.dp else 4.dp,
                            shape = CircleShape,
                            spotColor = if (isLight) scheme.primary.copy(alpha = 0.35f) else Color.Black,
                        )
                        .clip(CircleShape)
                        .background(playBtnBg)
                        .clickable { MusicPlayerController.togglePlay() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (playback.buffering) {
                        CircularProgressIndicator(
                            color = playBtnFg,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playback.playing) "暂停" else "播放",
                            tint = playBtnFg,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                IconButton(onClick = { MusicPlayerController.skipNext() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, "下一首", tint = fgPrimary, modifier = Modifier.size(34.dp))
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onToggleFavorite) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "红心收藏",
                            tint = if (isFavorite) Color(0xFFEF4444) else fgPrimary,
                        )
                    }
                    IconButton(onClick = onOpenQueueSheet) {
                        Icon(Icons.Rounded.QueueMusic, "播放队列", tint = fgPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberSmoothPositionMs(playback: MusicPlaybackState): Long {
    var livePosMs by remember { mutableLongStateOf(playback.positionMs) }
    LaunchedEffect(playback.positionMs, playback.playing) {
        val startPos = playback.positionMs
        livePosMs = startPos
        if (!playback.playing) return@LaunchedEffect
        val anchorFrameMs = withFrameMillis { it }
        while (true) {
            val nowMs = withFrameMillis { it }
            livePosMs = startPos + (nowMs - anchorFrameMs).coerceAtLeast(0L)
        }
    }
    return livePosMs
}

/**
 * 60/120Hz 逐字卡拉OK像素级高亮推进歌词组件：
 * - 单一 [TextLayoutResult] 统一绘制描边、无极字重膨胀与填充，彻底杜绝描边/填充错位重影；
 * - 禁用系统 >=600 二值化 FakeBold 跳变，采用 [LyricStyleHelper.computeSteplessWeightExpandPx] 亚像素级连续矢量膨胀，100..900 全程丝滑无极粗细；
 * - 采用离屏 `saveLayer` 不透明合成 + `BlendMode.Clear` 掏空字形内部重叠笔画，手写体/半透明下零内部黑线、零二次叠印。
 */
@Composable
internal fun KaraokeLyricLineText(
    line: LyricLine,
    positionMs: Long,
    fontSize: TextUnit,
    activeColor: Color,
    unplayedColor: Color,
    strokeColor: Color = Color.Transparent,
    strokeWidthDp: Float = 0f,
    fontFamily: FontFamily = FontFamily.SansSerif,
    fontWeightValue: Int = 600,
    overrideSweepFraction: Float? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    val clampedWeight = fontWeightValue.coerceIn(100, 900)
    val extraLetterSpacing = LyricStyleHelper.computeSteplessLetterSpacingEm(clampedWeight).em
    val baseStyle = LocalTextStyle.current.copy(
        fontSize = fontSize,
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        letterSpacing = extraLetterSpacing,
        textAlign = TextAlign.Center,
    )
    var layoutResult by remember(line.text, baseStyle, maxLines) {
        mutableStateOf<TextLayoutResult?>(null)
    }
    val totalLen = line.text.length
    val charProgress = when {
        totalLen == 0 -> 0f
        overrideSweepFraction != null -> overrideSweepFraction.coerceIn(0f, 1f) * totalLen.toFloat()
        else -> LrcParser.computeHighlightChars(line, positionMs)
    }
    val density = LocalDensity.current
    val userStrokePx = with(density) { strokeWidthDp.dp.toPx() }
    val fontSizePx = with(density) { fontSize.toPx() }
    val weightExpandPx = LyricStyleHelper.computeSteplessWeightExpandPx(fontSizePx, clampedWeight)
    val layerPaint = remember { Paint() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(
            text = line.text,
            color = Color.Transparent,
            style = baseStyle,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layoutResult = it },
            modifier = Modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    val layout = layoutResult ?: return@drawWithContent
                    val renderedLen = layout.layoutInput.text.length
                    if (renderedLen == 0) return@drawWithContent
                    val pad = (weightExpandPx + userStrokePx) * 2f + 4f
                    val fullBounds = Rect(-pad, -pad, size.width + pad, size.height + pad)

                    drawIntoCanvas { canvas ->
                        // 1. 纯净外轮廓描边（包裹无极膨胀后的字形外沿，并掏空内部笔画交叠区）
                        if (userStrokePx > 0.10f && strokeColor.alpha > 0.01f) {
                            layerPaint.alpha = strokeColor.alpha
                            canvas.saveLayer(fullBounds, layerPaint)
                            val opaqueStroke = strokeColor.copy(alpha = 1f)
                            drawText(
                                textLayoutResult = layout,
                                color = opaqueStroke,
                                drawStyle = Stroke(
                                    width = (weightExpandPx + userStrokePx) * 2f,
                                    join = StrokeJoin.Round,
                                    cap = StrokeCap.Round,
                                ),
                            )
                            drawText(
                                textLayoutResult = layout,
                                color = Color.Black,
                                drawStyle = Fill,
                                blendMode = BlendMode.Clear,
                            )
                            if (weightExpandPx > 0.04f) {
                                drawText(
                                    textLayoutResult = layout,
                                    color = Color.Black,
                                    drawStyle = Stroke(
                                        width = weightExpandPx * 2f,
                                        join = StrokeJoin.Round,
                                        cap = StrokeCap.Round,
                                    ),
                                    blendMode = BlendMode.Clear,
                                )
                            }
                            canvas.restore()
                        }

                        fun drawWeightedRegion(color: Color, left: Float, top: Float, right: Float, bottom: Float) {
                            if (color.alpha <= 0.005f || right <= left || bottom <= top) return
                            clipRect(left = left, top = top, right = right, bottom = bottom) {
                                layerPaint.alpha = color.alpha
                                canvas.saveLayer(Rect(left, top, right, bottom), layerPaint)
                                val opaque = color.copy(alpha = 1f)
                                drawText(
                                    textLayoutResult = layout,
                                    color = opaque,
                                    drawStyle = Fill,
                                )
                                if (weightExpandPx > 0.04f) {
                                    drawText(
                                        textLayoutResult = layout,
                                        color = opaque,
                                        drawStyle = Stroke(
                                            width = weightExpandPx * 2f,
                                            join = StrokeJoin.Round,
                                            cap = StrokeCap.Round,
                                        ),
                                    )
                                }
                                canvas.restore()
                            }
                        }

                        val clampedProgress = charProgress.coerceIn(0f, renderedLen.toFloat())
                        if (clampedProgress <= 0f) {
                            drawWeightedRegion(unplayedColor, -pad, -pad, size.width + pad, size.height + pad)
                            return@drawIntoCanvas
                        }
                        if (clampedProgress >= renderedLen.toFloat()) {
                            drawWeightedRegion(activeColor, -pad, -pad, size.width + pad, size.height + pad)
                            return@drawIntoCanvas
                        }

                        val wholeIdx = clampedProgress.toInt().coerceIn(0, renderedLen - 1)
                        val frac = (clampedProgress - wholeIdx).coerceIn(0f, 1f)
                        val activeRow = layout.getLineForOffset(wholeIdx)
                        val box = layout.getBoundingBox(wholeIdx)
                        val sweepX = (box.left + (box.right - box.left) * frac).coerceIn(0f, size.width)

                        for (row in 0 until layout.lineCount) {
                            val top = if (row == 0) -pad else layout.getLineTop(row)
                            val bottom = if (row == layout.lineCount - 1) size.height + pad else layout.getLineBottom(row)
                            when {
                                row < activeRow -> {
                                    drawWeightedRegion(activeColor, -pad, top, size.width + pad, bottom)
                                }
                                row == activeRow -> {
                                    if (sweepX > 0f) {
                                        drawWeightedRegion(activeColor, -pad, top, sweepX, bottom)
                                    }
                                    if (sweepX < size.width) {
                                        drawWeightedRegion(unplayedColor, sweepX, top, size.width + pad, bottom)
                                    }
                                }
                                else -> {
                                    drawWeightedRegion(unplayedColor, -pad, top, size.width + pad, bottom)
                                }
                            }
                        }
                    }
                },
        )
    }
}

@Composable
private fun LyricsScrollPanel(
    playback: MusicPlaybackState,
    livePosMs: Long,
    prefs: MusicPreferencesState,
    accentColor: Color,
    unplayedColor: Color,
    inactiveLineColor: Color,
    translationActiveColor: Color,
    translationInactiveColor: Color,
    hintColor: Color,
    strokeColor: Color,
    fontFamily: FontFamily,
    fontWeightValue: Int,
    onTapEmptyArea: () -> Unit,
    onSeekToLine: (Long) -> Unit,
) {
    if (playback.lyrics.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onTapEmptyArea),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (playback.lyricLoading) "正在获取歌词…" else "暂无歌词（轻触返回封面）",
                color = hintColor,
                fontSize = 15.sp,
            )
        }
        return
    }
    val rawActiveIdx = LrcParser.activeLineIndex(playback.lyrics, livePosMs)
    val activeIdx = if (rawActiveIdx < 0) 0 else rawActiveIdx
    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0 && !listState.isScrollInProgress) {
            runCatching { listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0)) }
        }
    }
    val activeFontSize = prefs.inAppLyricFontSp.coerceIn(13f, 32f).sp
    val inactiveFontSize = (prefs.inAppLyricFontSp * 0.78f).coerceAtLeast(12.5f).sp
    val inactiveWeightValue = (fontWeightValue - 140).coerceIn(100, 900)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 72.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        itemsIndexed(playback.lyrics) { index, line ->
            val active = index == activeIdx
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSeekToLine(line.timeMs) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (active) {
                    val activeSweepOverride = when {
                        !prefs.wordByWordLyric -> 1f
                        rawActiveIdx < 0 -> 1f
                        else -> null
                    }
                    KaraokeLyricLineText(
                        line = line,
                        positionMs = livePosMs,
                        fontSize = activeFontSize,
                        activeColor = accentColor,
                        unplayedColor = unplayedColor,
                        strokeColor = strokeColor,
                        strokeWidthDp = prefs.lyricStrokeWidthDp,
                        fontFamily = fontFamily,
                        fontWeightValue = fontWeightValue,
                        overrideSweepFraction = activeSweepOverride,
                    )
                } else {
                    KaraokeLyricLineText(
                        line = line,
                        positionMs = 0L,
                        fontSize = inactiveFontSize,
                        activeColor = inactiveLineColor,
                        unplayedColor = inactiveLineColor,
                        strokeColor = strokeColor.copy(alpha = strokeColor.alpha * 0.55f),
                        strokeWidthDp = prefs.lyricStrokeWidthDp * 0.65f,
                        fontFamily = fontFamily,
                        fontWeightValue = inactiveWeightValue,
                        overrideSweepFraction = 0f,
                    )
                }
                if (line.translation.isNotBlank()) {
                    Text(
                        text = line.translation,
                        color = if (active) translationActiveColor else translationInactiveColor,
                        fontSize = if (active) (prefs.inAppLyricFontSp * 0.72f).coerceAtLeast(12f).sp else 12.sp,
                        fontFamily = fontFamily,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicLyricAndFavoriteSheet(
    prefs: MusicPreferencesState,
    onDismiss: () -> Unit,
) {
    var previewTarget by remember { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(horizontal = 18.dp, vertical = 4.dp),
        ) {
            // 顶部常驻置顶区：下滑调节底部字重、描边、字体或 HSV 调色盘时，预览卡始终固定在顶端可见
            Text(
                text = "歌词无极样式与状态栏设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            LyricStylePreviewCard(
                prefs = prefs,
                previewFontTarget = previewTarget,
            )
            Spacer(Modifier.height(10.dp))

            // 下方独立滚动区
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LyricStyleWorkbench(
                    prefs = prefs,
                    showInlinePreview = false,
                    onPreviewFontTargetChanged = { previewTarget = it },
                )

                WorkbenchSwitchRow(
                    title = "通知栏与锁屏显示「红心收藏」按钮",
                    subtitle = "在下拉媒体卡片与锁屏页面直接点亮/取消红心收藏",
                    checked = prefs.notificationFavoriteEnabled,
                    onCheckedChange = { v -> MusicStore.updatePrefs { it.copy(notificationFavoriteEnabled = v) } },
                )

                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicQueueSheet(
    playback: MusicPlaybackState,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "当前播放队列 (${playback.queue.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    MusicPlayerController.stopAndClose()
                    MusicStore.saveQueueSnapshot(emptyList(), -1)
                    onDismiss()
                }) {
                    Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空")
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(playback.queue, key = { idx, t -> "${t.uniqueKey}#$idx" }) { index, item ->
                    val current = index == playback.currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { MusicPlayerController.playAt(index) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (current) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${item.artist} · ${item.sourceName}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { MusicPlayerController.removeFromQueue(index) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Rounded.Close, "移除", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicSwitchSourceSheet(
    track: MusicTrack,
    playback: MusicPlaybackState,
    currentQuality: AudioQuality,
    onDismiss: () -> Unit,
) {
    val sources = remember { MusicSourceCoordinator.availableSwitchSources() }
    val activeSourceId = playback.activeStream?.resolvedBySourceId ?: track.sourceId

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            Text("音质偏好", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AudioQuality.entries.forEach { q ->
                    val selected = q == currentQuality
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                MusicPlayerController.switchQuality(q)
                                onDismiss()
                            },
                    ) {
                        Text(
                            text = q.shortLabel,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Text("切换播放音源（《${track.title}》）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(sources) { _, opt ->
                    val selected = opt.id == activeSourceId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                MusicPlayerController.switchSource(opt.id)
                                onDismiss()
                            }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = opt.name,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = opt.badge,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selected) {
                            Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TrackArtwork(coverUrl: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier.background(scheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = scheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(22.dp),
        )
        if (coverUrl.isNotBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

internal fun formatTimeMs(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1_000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}
