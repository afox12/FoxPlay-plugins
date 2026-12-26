package com.github.tvbox.osc.mobile.ext.emby.ui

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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbySpiderRegistry
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaItem
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaSource
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPerson
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyTranscodeProfile
import com.github.tvbox.osc.mobile.ext.emby.model.formatClockMs
import com.github.tvbox.osc.mobile.ext.emby.model.formatDurationTicks
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import com.github.tvbox.osc.mobile.ui.adaptive.horizontalSafePadding
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import com.github.tvbox.osc.mobile.ui.player.ExternalPlayerLauncher
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Emby / Jellyfin 富媒体详情面板：
 * - 自适应全窗口形态：竖屏/窄窗采用比例头图单列流式布局；横屏/平板/宽窗自动切换为「左栏封面+操作+规格 / 右栏独立选集+演职员+推荐」双栏布局
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EmbyItemDetailSheet(
    initialItem: EmbyMediaItem,
    server: EmbyServerAccount,
    onDismiss: () -> Unit,
    onPlayVod: (vodId: String, title: String, posterUrl: String, playFlag: String?, episodeIndex: Int) -> Unit,
    onSelectPerson: (EmbyPerson) -> Unit,
    onItemMutated: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val isSplitPane = layout.split
    val maxSheetHeight = adaptiveSheetHeight(0.88f, 0.93f)

    var currentTarget by remember(initialItem.id) { mutableStateOf(initialItem) }
    var detail by remember(currentTarget.id) { mutableStateOf(currentTarget) }
    var loading by remember(currentTarget.id) { mutableStateOf(true) }

    var seasons by remember(currentTarget.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var allEpisodes by remember(currentTarget.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var selectedSeasonId by remember(currentTarget.id) { mutableStateOf("") }
    var boxSetChildren by remember(currentTarget.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }
    var similarItems by remember(currentTarget.id) { mutableStateOf<List<EmbyMediaItem>>(emptyList()) }

    var selectedProfile by remember(server.id) { mutableStateOf(server.defaultProfile) }
    var selectedVersionIndex by remember(currentTarget.id) { mutableIntStateOf(0) }
    var showProfileMenu by remember { mutableStateOf(false) }
    var showVersionMenu by remember { mutableStateOf(false) }
    var showExternalPlayerMenu by remember { mutableStateOf(false) }
    var launchingExternal by remember { mutableStateOf(false) }
    val installedExternalPlayers = remember(showExternalPlayerMenu) {
        ExternalPlayerLauncher.detectInstalledPlayers(context)
    }

    val orderedSpiderEpisodes = remember(allEpisodes) {
        val regular = allEpisodes.filter { (it.parentIndexNumber ?: 1) > 0 }
        val specials = allEpisodes.filter { (it.parentIndexNumber ?: 1) == 0 }
        regular + specials
    }

    LaunchedEffect(currentTarget.id, server.id) {
        loading = true
        val targetId = if (currentTarget.isEpisode && currentTarget.seriesId.isNotBlank()) {
            currentTarget.seriesId
        } else {
            currentTarget.id
        }
        val fetched = runCatching { EmbyApiClient.getItemDetail(server, targetId) }.getOrDefault(currentTarget)
        detail = fetched
        selectedVersionIndex = 0

        if (fetched.isSeries || fetched.isSeason) {
            val seriesId = if (fetched.isSeason && fetched.seriesId.isNotBlank()) fetched.seriesId else fetched.id
            val loadedSeasons = runCatching { EmbyApiClient.getSeasons(server, seriesId) }.getOrDefault(emptyList())
            seasons = loadedSeasons
            val loadedEps = runCatching {
                EmbyApiClient.getEpisodes(server, seriesId, seasonId = if (fetched.isSeason) fetched.id else null)
            }.getOrDefault(emptyList())
            allEpisodes = loadedEps

            val preferredSeason = when {
                currentTarget.isEpisode && currentTarget.seasonId.isNotBlank() -> currentTarget.seasonId
                fetched.isSeason -> fetched.id
                else -> {
                    val activeEp = loadedEps.firstOrNull { it.resumePositionMs > 0L && !it.played }
                        ?: loadedEps.firstOrNull { !it.played && (it.parentIndexNumber ?: 1) > 0 }
                    activeEp?.seasonId?.takeIf { it.isNotBlank() }
                        ?: loadedSeasons.firstOrNull { (it.indexNumber ?: 1) > 0 }?.id
                        ?: loadedSeasons.firstOrNull()?.id.orEmpty()
                }
            }
            selectedSeasonId = preferredSeason
        } else if (fetched.isBoxSet) {
            boxSetChildren = runCatching {
                EmbyApiClient.getItems(
                    server = server,
                    parentId = fetched.id,
                    includeItemTypes = "Movie,Series,Video",
                    sortBy = "PremiereDate,SortName",
                    sortOrder = "Ascending",
                    limit = 200,
                ).items
            }.getOrDefault(emptyList())
        }

        similarItems = runCatching { EmbyApiClient.getSimilarItems(server, fetched.id, limit = 12) }.getOrDefault(emptyList())
        loading = false
    }

    val visibleEpisodes = remember(allEpisodes, selectedSeasonId) {
        if (selectedSeasonId.isBlank()) {
            allEpisodes
        } else {
            allEpisodes.filter { it.seasonId == selectedSeasonId }.ifEmpty { allEpisodes }
        }
    }

    val resumeTargetEpisode: EmbyMediaItem? = remember(detail.id, orderedSpiderEpisodes, currentTarget.id) {
        if (!detail.isSeries && !detail.isSeason) {
            null
        } else if (currentTarget.isEpisode) {
            orderedSpiderEpisodes.firstOrNull { it.id == currentTarget.id }
                ?: orderedSpiderEpisodes.firstOrNull()
        } else {
            orderedSpiderEpisodes.firstOrNull { it.resumePositionMs > 15_000L && !it.played }
                ?: orderedSpiderEpisodes.firstOrNull { !it.played && (it.parentIndexNumber ?: 1) > 0 }
                ?: orderedSpiderEpisodes.firstOrNull()
        }
    }

    fun launchPlayback(episodeToPlay: EmbyMediaItem? = resumeTargetEpisode) {
        val sources = detail.mediaSources
        val chosenSource = sources.getOrNull(selectedVersionIndex)
        val flagName = EmbySpiderRegistry.buildPlayFlagName(
            profile = selectedProfile,
            versionIndex = selectedVersionIndex,
            totalVersions = if (detail.isSeries || detail.isSeason || detail.isBoxSet) 1 else sources.size,
            source = chosenSource,
        )
        val epIndex = if (episodeToPlay != null) {
            orderedSpiderEpisodes.indexOfFirst { it.id == episodeToPlay.id }.coerceAtLeast(0)
        } else {
            -1
        }
        onPlayVod(
            detail.id,
            detail.displayTitle,
            EmbyApiClient.posterUrl(server, detail, maxWidth = 640),
            flagName,
            epIndex,
        )
    }

    fun launchInExternalPlayer(
        targetPackage: String?,
        episodeToPlay: EmbyMediaItem? = resumeTargetEpisode,
    ) {
        if (launchingExternal) return
        val playTarget = when {
            episodeToPlay != null -> episodeToPlay
            detail.isBoxSet -> boxSetChildren.firstOrNull { !it.isSeries && !it.isBoxSet } ?: return
            else -> detail
        }
        val chosenSource = if (playTarget.id == detail.id) {
            detail.mediaSources.getOrNull(selectedVersionIndex)
        } else {
            playTarget.mediaSources.firstOrNull()
        }
        launchingExternal = true
        scope.launch {
            try {
                val resolved = EmbyApiClient.resolvePlaybackStream(
                    server = server,
                    itemId = playTarget.id,
                    mediaSourceId = chosenSource?.id?.takeIf { it.isNotBlank() },
                    profile = selectedProfile,
                )
                val fullTitle = if (playTarget.isEpisode && detail.displayTitle.isNotBlank()) {
                    "${detail.displayTitle} · ${playTarget.episodeCode} ${playTarget.name}".trim()
                } else {
                    playTarget.displayTitle
                }
                ExternalPlayerLauncher.launch(
                    context = context,
                    url = resolved.playUrl,
                    title = fullTitle,
                    headers = resolved.headers,
                    subtitles = resolved.subtitles,
                    positionMs = resolved.startPositionMs.takeIf { it > 15_000L } ?: playTarget.resumePositionMs,
                    targetPackage = targetPackage,
                )
            } catch (t: Throwable) {
                Toast.makeText(context, "解析外部播放直链失败：${t.message ?: "网络异常"}", Toast.LENGTH_SHORT).show()
            } finally {
                launchingExternal = false
            }
        }
    }

    val primaryPlayLabel = when {
        resumeTargetEpisode != null -> {
            val code = resumeTargetEpisode.episodeCode.ifBlank { resumeTargetEpisode.name }
            if (resumeTargetEpisode.resumePositionMs > 15_000L && !resumeTargetEpisode.played) {
                "续播 $code (${formatClockMs(resumeTargetEpisode.resumePositionMs)})"
            } else {
                "播放 $code"
            }
        }
        detail.isBoxSet -> "播放合集"
        detail.resumePositionMs > 15_000L && !detail.played ->
            "继续播放 (${formatClockMs(detail.resumePositionMs)})"
        else -> "立即播放"
    }

    val activeMediaSource: EmbyMediaSource? = detail.mediaSources.getOrNull(selectedVersionIndex)
        ?: resumeTargetEpisode?.mediaSources?.firstOrNull()

    fun toggleFavorite() {
        val nextFav = !detail.isFavorite
        detail = detail.copy(isFavorite = nextFav)
        scope.launch {
            val ok = runCatching { EmbyApiClient.setFavorite(server, detail.id, nextFav) }.getOrDefault(false)
            if (ok) onItemMutated() else {
                detail = detail.copy(isFavorite = !nextFav)
                Toast.makeText(context, "同步收藏状态失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun togglePlayed() {
        val nextPlayed = !detail.played
        detail = detail.copy(
            played = nextPlayed,
            playbackPositionTicks = if (nextPlayed) 0L else detail.playbackPositionTicks,
        )
        scope.launch {
            val ok = runCatching { EmbyApiClient.setPlayed(server, detail.id, nextPlayed) }.getOrDefault(false)
            if (ok) onItemMutated() else {
                detail = detail.copy(played = !nextPlayed)
                Toast.makeText(context, "同步观看状态失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Composable
    fun ActionControlsBlock(modifier: Modifier = Modifier) {
        Column(modifier = modifier) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.primary)
                        .clickable { launchPlayback(resumeTargetEpisode) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = scheme.onPrimary,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = primaryPlayLabel,
                        color = scheme.onPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box {
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(scheme.surfaceContainerHigh)
                            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable { showProfileMenu = true }
                            .padding(horizontal = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Tune, null, tint = scheme.onSurface, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = selectedProfile.shortLabel,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                        Icon(Icons.Rounded.KeyboardArrowDown, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                    }
                    DropdownMenu(expanded = showProfileMenu, onDismissRequest = { showProfileMenu = false }) {
                        EmbyTranscodeProfile.entries.forEach { prof ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = prof.label,
                                        fontWeight = if (prof == selectedProfile) FontWeight.Bold else FontWeight.Normal,
                                        color = if (prof == selectedProfile) scheme.primary else scheme.onSurface,
                                    )
                                },
                                onClick = {
                                    selectedProfile = prof
                                    showProfileMenu = false
                                },
                            )
                        }
                    }
                }

                Box {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(scheme.surfaceContainerHigh)
                            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable(enabled = !launchingExternal) { showExternalPlayerMenu = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (launchingExternal) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "外部播放器 (MPV)",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = showExternalPlayerMenu,
                        onDismissRequest = { showExternalPlayerMenu = false },
                    ) {
                        installedExternalPlayers.forEach { app ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "用 ${app.label} 播放",
                                        fontSize = 13.sp,
                                        fontWeight = if (app.isMpv) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (app.isMpv) scheme.primary else scheme.onSurface,
                                    )
                                },
                                onClick = {
                                    showExternalPlayerMenu = false
                                    launchInExternalPlayer(app.packageName)
                                },
                            )
                        }
                        if (installedExternalPlayers.none { it.isMpv }) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "下载安装 MPV 播放器 (mpv-android)",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.primary,
                                    )
                                },
                                onClick = {
                                    showExternalPlayerMenu = false
                                    ExternalPlayerLauncher.openMpvDownloadPage(context)
                                },
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp)
                        DropdownMenuItem(
                            text = {
                                Text("调用系统其他外部播放器…", fontSize = 13.sp, color = scheme.onSurface)
                            },
                            onClick = {
                                showExternalPlayerMenu = false
                                launchInExternalPlayer(null)
                            },
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (detail.isFavorite) Color(0xFFFF5C7C).copy(alpha = 0.15f) else scheme.surfaceContainerHigh)
                        .border(
                            0.5.dp,
                            if (detail.isFavorite) Color(0xFFFF5C7C).copy(alpha = 0.45f) else scheme.outlineVariant.copy(alpha = 0.5f),
                            RoundedCornerShape(12.dp),
                        )
                        .clickable { toggleFavorite() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (detail.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "收藏",
                        tint = if (detail.isFavorite) Color(0xFFFF5C7C) else scheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (detail.played) EmbyEmerald.copy(alpha = 0.15f) else scheme.surfaceContainerHigh)
                        .border(
                            0.5.dp,
                            if (detail.played) EmbyEmerald.copy(alpha = 0.45f) else scheme.outlineVariant.copy(alpha = 0.5f),
                            RoundedCornerShape(12.dp),
                        )
                        .clickable { togglePlayed() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已看",
                        tint = if (detail.played) EmbyEmerald else scheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            if (!detail.isSeries && !detail.isSeason && detail.mediaSources.size > 1) {
                Spacer(Modifier.height(8.dp))
                Box {
                    val currentSource = detail.mediaSources.getOrNull(selectedVersionIndex)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(scheme.surfaceContainerLow)
                            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .clickable { showVersionMenu = true }
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("版本", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = currentSource?.versionTitle ?: "版本 ${selectedVersionIndex + 1}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Rounded.KeyboardArrowDown, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = showVersionMenu, onDismissRequest = { showVersionMenu = false }) {
                        detail.mediaSources.forEachIndexed { idx, ms ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = listOf(ms.versionTitle, ms.sizeText).filter { it.isNotBlank() }.joinToString(" · "),
                                        fontWeight = if (idx == selectedVersionIndex) FontWeight.Bold else FontWeight.Normal,
                                        color = if (idx == selectedVersionIndex) scheme.primary else scheme.onSurface,
                                    )
                                },
                                onClick = {
                                    selectedVersionIndex = idx
                                    showVersionMenu = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun TechSpecsBlock(modifier: Modifier = Modifier) {
        val ms = activeMediaSource ?: return
        if (ms.techBadges.isEmpty()) return
        Column(modifier = modifier) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ms.techBadges.forEach { TechSpecPill(it) }
                if (ms.bitrateText.isNotBlank()) TechSpecPill(ms.bitrateText)
            }
            val audioLabels = ms.audioStreams.take(3).map {
                it.displayTitle.ifBlank { listOf(it.language, it.codecBadge).filter(String::isNotBlank).joinToString(" ") }
            }.filter { it.isNotBlank() }
            val subLabels = ms.subtitleStreams.take(4).map { it.readableSubtitleLabel }
            if (audioLabels.isNotEmpty() || subLabels.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.surfaceContainerLow)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (audioLabels.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.SurroundSound, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = audioLabels.joinToString("  |  "),
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (subLabels.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Subtitles, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = subLabels.joinToString("  |  "),
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    fun LazyListScope.appendDetailBodyItems(includeOverview: Boolean) {
        if (includeOverview && (detail.overview.isNotBlank() || detail.tagline.isNotBlank())) {
            item(key = "overview") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (detail.tagline.isNotBlank()) {
                        Text("“${detail.tagline}”", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
                        Spacer(Modifier.height(4.dp))
                    }
                    if (detail.overview.isNotBlank()) {
                        Text(detail.overview, fontSize = 13.sp, lineHeight = 19.sp, color = scheme.onSurface.copy(alpha = 0.86f))
                    }
                }
            }
        }

        if (loading) {
            item(key = "loading") {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.4.dp)
                }
            }
        }

        if ((detail.isSeries || detail.isSeason) && visibleEpisodes.isNotEmpty()) {
            item(key = "seasons_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("选集", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                        Spacer(Modifier.width(8.dp))
                        Text("共 ${visibleEpisodes.size} 集", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                    }
                    if (seasons.size > 1) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(seasons, key = { it.id }) { season ->
                                val selected = season.id == selectedSeasonId
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (selected) scheme.primary else scheme.surfaceContainerHigh)
                                        .clickable { selectedSeasonId = season.id }
                                        .padding(horizontal = 13.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = season.name.ifBlank { "第 ${season.indexNumber ?: 1} 季" },
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            items(visibleEpisodes, key = { it.id }) { ep ->
                EpisodeRowCard(
                    episode = ep,
                    server = server,
                    isHighlighted = resumeTargetEpisode?.id == ep.id,
                    onClick = { launchPlayback(ep) },
                )
            }
        }

        if (detail.isBoxSet && boxSetChildren.isNotEmpty()) {
            item(key = "boxset_children") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "合集收录 (${boxSetChildren.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(boxSetChildren, key = { it.id }) { child ->
                            EmbyPosterCard(
                                item = child,
                                server = server,
                                modifier = Modifier.width(108.dp),
                                onClick = { currentTarget = child },
                            )
                        }
                    }
                }
            }
        }

        if (detail.people.isNotEmpty()) {
            item(key = "people") {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Text(
                        text = "演职员",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(detail.people, key = { "${it.id}_${it.role}" }) { person ->
                            Column(
                                modifier = Modifier
                                    .width(66.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onDismiss()
                                        onSelectPerson(person)
                                    }
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                val avatarUrl = EmbyApiClient.personImageUrl(server, person)
                                Box(
                                    modifier = Modifier.size(52.dp).clip(CircleShape).background(scheme.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (avatarUrl.isNotBlank()) {
                                        EmbyArtwork(url = avatarUrl, server = server, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.Rounded.Person, null, tint = scheme.onSurfaceVariant.copy(alpha = 0.5f))
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(person.name, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (person.role.isNotBlank()) {
                                    Text(person.role, fontSize = 10.sp, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (similarItems.isNotEmpty()) {
            item(key = "similar") {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Text(
                        text = "更多相似影片",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(similarItems, key = { it.id }) { sim ->
                            EmbyPosterCard(
                                item = sim,
                                server = server,
                                modifier = Modifier.width(104.dp),
                                onClick = { currentTarget = sim },
                            )
                        }
                    }
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetMaxWidth = 960.dp,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        val backdrop = EmbyApiClient.backdropOrThumbUrl(server, detail, maxWidth = 1080)
        val poster = EmbyApiClient.posterUrl(server, detail, maxWidth = 420)
        val metaLine = buildList {
            if (detail.productionYear > 0) add("${detail.productionYear}")
            if (detail.communityRating > 0.0) add(String.format(Locale.US, "★ %.1f", detail.communityRating))
            val dur = formatDurationTicks(detail.runTimeTicks)
            if (dur.isNotBlank()) add(dur)
            if (detail.officialRating.isNotBlank()) add(detail.officialRating)
            if (detail.isSeries && detail.childCount > 0) add("${detail.childCount} 季")
        }.joinToString(" · ")

        if (isSplitPane) {
            // ====================== 横屏 / 平板 / 宽窗左右双栏自适应 ======================
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(maxSheetHeight)
                    .horizontalSafePadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ServerKindBadge(server.kind)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = detail.displayTitle,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.4f))

                Row(modifier = Modifier.fillMaxSize()) {
                    // 左栏：16:9 剧照 + 标题评分 + 主操作按钮 + 技术规格
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                        ) {
                            EmbyArtwork(
                                url = backdrop.ifBlank { poster },
                                server = server,
                                isSeriesHint = detail.isSeries,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (metaLine.isNotBlank()) {
                            Text(metaLine, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = scheme.onSurfaceVariant)
                        }
                        if (detail.genres.isNotEmpty()) {
                            Text(detail.genres.take(4).joinToString(" / "), fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                        }
                        ActionControlsBlock()
                        TechSpecsBlock()
                    }

                    VerticalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.4f))

                    // 右栏：剧情简介 + 分季选集 + 演职员 + 相似推荐
                    LazyColumn(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
                    ) {
                        appendDetailBodyItems(includeOverview = true)
                    }
                }
            }
        } else {
            // ====================== 竖屏 / 悬浮小窗比例头图流式布局 ======================
            val heroHeight = (layout.heightDp * 0.25f).dp.coerceIn(124.dp, 206.dp)
            val cardTopOffset = (heroHeight - 76.dp).coerceAtLeast(48.dp)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .horizontalSafePadding()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "hero") {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Box(modifier = Modifier.fillMaxWidth().height(heroHeight)) {
                            EmbyArtwork(
                                url = backdrop.ifBlank { poster },
                                server = server,
                                isSeriesHint = detail.isSeries,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0.0f to Color.Black.copy(alpha = 0.28f),
                                            0.55f to scheme.surface.copy(alpha = 0.58f),
                                            1.0f to scheme.surface,
                                        ),
                                    ),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 10.dp)
                                    .width(38.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color.White.copy(alpha = 0.7f)),
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(8.dp)
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.42f)),
                            ) {
                                Icon(Icons.Rounded.Close, "关闭", tint = Color.White, modifier = Modifier.size(17.dp))
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = cardTopOffset),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            EmbyArtwork(
                                url = poster,
                                server = server,
                                isSeriesHint = detail.isSeries,
                                modifier = Modifier
                                    .width(if (layout.shortHeight) 74.dp else 90.dp)
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(0.8.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ServerKindBadge(server.kind)
                                    Text(server.displayName, fontSize = 11.sp, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = detail.displayTitle,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = scheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (metaLine.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(metaLine, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = scheme.onSurfaceVariant)
                                }
                                if (detail.genres.isNotEmpty()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = detail.genres.take(4).joinToString(" / "),
                                        fontSize = 11.sp,
                                        color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "actions") {
                    ActionControlsBlock(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp))
                }

                if (activeMediaSource != null && activeMediaSource.techBadges.isNotEmpty()) {
                    item(key = "tech_specs") {
                        TechSpecsBlock(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))
                    }
                }

                appendDetailBodyItems(includeOverview = true)
            }
        }
    }
}

@Composable
private fun EpisodeRowCard(
    episode: EmbyMediaItem,
    server: EmbyServerAccount,
    isHighlighted: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val stillUrl = remember(server.id, episode.id, episode.primaryImageTag) {
        EmbyApiClient.backdropOrThumbUrl(server, episode, maxWidth = 420)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isHighlighted) scheme.primary.copy(alpha = 0.10f) else scheme.surfaceContainerLow)
            .border(
                width = 0.6.dp,
                color = if (isHighlighted) scheme.primary.copy(alpha = 0.45f) else scheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(112.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp)),
        ) {
            EmbyArtwork(url = stillUrl, server = server, isSeriesHint = true, modifier = Modifier.fillMaxSize())
            if (episode.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(EmbyEmerald.copy(alpha = 0.9f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(11.dp))
                }
            }
            val progress = episode.progressFraction
            if (progress > 0.01f && !episode.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.45f)),
                ) {
                    Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(progress).background(scheme.primary))
                }
            }
        }

        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            val titleText = buildString {
                if (episode.indexNumber != null) append("${episode.indexNumber}. ")
                append(episode.name.ifBlank { episode.episodeCode.ifBlank { "单集" } })
            }
            Text(
                text = titleText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isHighlighted) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildList {
                val dur = formatDurationTicks(episode.runTimeTicks)
                if (dur.isNotBlank()) add(dur)
                if (episode.resumePositionMs > 15_000L && !episode.played) {
                    add("观看至 ${formatClockMs(episode.resumePositionMs)}")
                }
                if (episode.communityRating > 0.0) {
                    add(String.format(Locale.US, "★ %.1f", episode.communityRating))
                }
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, fontSize = 11.sp, color = scheme.onSurfaceVariant, maxLines = 1)
            }
            if (episode.overview.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = episode.overview,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
