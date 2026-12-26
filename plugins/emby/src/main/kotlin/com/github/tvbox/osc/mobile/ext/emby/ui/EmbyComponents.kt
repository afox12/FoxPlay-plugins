package com.github.tvbox.osc.mobile.ext.emby.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaItem
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.MediaServerKind
import com.github.tvbox.osc.mobile.ext.emby.model.formatDurationTicks
import com.github.tvbox.osc.mobile.ui.adaptive.readableWidth
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import java.util.Locale

internal val EmbyEmerald = Color(0xFF43B047)
internal val JellyfinAccent = Color(0xFF7C5CFA)

internal fun MediaServerKind.brandColor(): Color = when (this) {
    MediaServerKind.EMBY -> EmbyEmerald
    MediaServerKind.JELLYFIN -> JellyfinAccent
}

/** 带服务器认证头与优雅占位底色的封面组件 */
@Composable
internal fun EmbyArtwork(
    url: String,
    server: EmbyServerAccount?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    isSeriesHint: Boolean = false,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val request = remember(url, server?.id, server?.accessToken, server?.customHeaders, context) {
        if (url.isBlank()) {
            null
        } else {
            val headersBuilder = NetworkHeaders.Builder()
            if (server != null) {
                if (server.accessToken.isNotBlank()) {
                    headersBuilder.set("X-Emby-Token", server.accessToken)
                }
                server.customHeaders.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) headersBuilder.set(k, v)
                }
            }
            ImageRequest.Builder(context)
                .data(url)
                .httpHeaders(headersBuilder.build())
                .crossfade(180)
                .build()
        }
    }

    Box(
        modifier = modifier.background(scheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isSeriesHint) Icons.Rounded.Tv else Icons.Rounded.Movie,
            contentDescription = null,
            tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
            modifier = Modifier.size(26.dp),
        )
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 服务器品牌小胶囊（EMBY 绿 / JELLYFIN 紫蓝） */
@Composable
internal fun ServerKindBadge(
    kind: MediaServerKind,
    modifier: Modifier = Modifier,
) {
    val color = kind.brandColor()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.16f))
            .border(0.6.dp, color.copy(alpha = 0.42f), RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = kind.badgeText,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
        )
    }
}

/** 竖版 2:3 影视海报卡片（自适应浅色/深色主题） */
@Composable
internal fun EmbyPosterCard(
    item: EmbyMediaItem,
    server: EmbyServerAccount,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val posterUrl = remember(server.id, item.id, item.primaryImageTag) {
        EmbyApiClient.posterUrl(server, item, maxWidth = 420)
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
        ) {
            EmbyArtwork(
                url = posterUrl,
                server = server,
                isSeriesHint = item.isSeries,
                modifier = Modifier.fillMaxSize(),
            )

            val remark = item.badgeRemark
            if (remark.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = remark,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }

            if (item.isFavorite) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Color(0xFFFF5C7C),
                        modifier = Modifier.size(12.dp),
                    )
                }
            } else if (item.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(EmbyEmerald.copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }

            val progress = item.progressFraction
            if (progress > 0.01f && !item.played) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color.Black.copy(alpha = 0.45f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .background(scheme.primary),
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = item.displayTitle,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = buildString {
            if (item.productionYear > 0) append(item.productionYear)
            if (item.communityRating > 0.0) {
                if (isNotEmpty()) append(" · ")
                append(String.format(Locale.US, "★ %.1f", item.communityRating))
            } else if (item.genres.isNotEmpty() && isEmpty()) {
                append(item.genres.first())
            }
        }
        if (sub.isNotBlank()) {
            Text(
                text = sub,
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 16:9 横版「继续观看 / 接下来」卡片（自适应窗口宽度） */
@Composable
internal fun EmbyLandscapeResumeCard(
    item: EmbyMediaItem,
    server: EmbyServerAccount,
    cardWidth: Dp = 226.dp,
    onClick: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val thumbUrl = remember(server.id, item.id, item.backdropImageTag, item.primaryImageTag) {
        EmbyApiClient.backdropOrThumbUrl(server, item, maxWidth = 640)
    }
    val remainingTicks = (item.runTimeTicks - item.playbackPositionTicks).coerceAtLeast(0L)
    val remainingText = if (item.playbackPositionTicks > 0L && remainingTicks > 0L) {
        val left = formatDurationTicks(remainingTicks)
        if (left.isNotBlank()) "剩余 $left" else ""
    } else {
        formatDurationTicks(item.runTimeTicks)
    }

    Column(
        modifier = Modifier
            .width(cardWidth)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
        ) {
            EmbyArtwork(
                url = thumbUrl,
                server = server,
                isSeriesHint = item.isEpisode || item.isSeries,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.45f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
            )

            if (item.episodeCode.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = item.episodeCode,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (remainingText.isNotBlank()) {
                Text(
                    text = remainingText,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, bottom = 9.dp),
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 8.dp, bottom = 8.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(scheme.primary)
                    .clickable(onClick = onQuickPlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "立即播放",
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }

            val progress = item.progressFraction
            if (progress > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .background(scheme.primary),
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = item.displayTitle,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = item.displaySubtitle
        if (sub.isNotBlank()) {
            Text(
                text = sub,
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 媒体技术规格胶囊标签（4K / Dolby Vision / HEVC / TrueHD Atmos 等） */
@Composable
internal fun TechSpecPill(text: String) {
    val scheme = MaterialTheme.colorScheme
    val isHighlight = text.contains("Dolby", ignoreCase = true) ||
        text.contains("HDR", ignoreCase = true) ||
        text == "4K"
    val bg = if (isHighlight) scheme.primary.copy(alpha = 0.14f) else scheme.surfaceContainerHighest.copy(alpha = 0.7f)
    val fg = if (isHighlight) scheme.primary else scheme.onSurfaceVariant

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(
                width = 0.5.dp,
                color = if (isHighlight) scheme.primary.copy(alpha = 0.35f) else scheme.outlineVariant.copy(alpha = 0.4f),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (isHighlight) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

/** 未添加服务器时的引导面板（自适应横屏矮窗口、悬浮小窗与大屏限宽） */
@Composable
internal fun EmbyEmptyOnboarding(
    bottomPadding: Dp = 16.dp,
    onAddServer: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val compact = layout.shortHeight

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = if (compact) 10.dp else 24.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .readableWidth(520.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.surfaceContainerLow)
                .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                .padding(if (compact) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ServerKindBadge(MediaServerKind.EMBY)
                ServerKindBadge(MediaServerKind.JELLYFIN)
                if (compact) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (!compact) {
                Spacer(Modifier.height(14.dp))
                Icon(
                    imageVector = Icons.Rounded.Dns,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(40.dp),
                )
            }
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
            Text(
                text = "连接你的私有媒体库",
                fontSize = if (compact) 15.5.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "支持 Emby 与 Jellyfin 多服务器一键切换、Quick Connect 验证码登录、原画直连与转码播放、外挂字幕与跨端进度同步。",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(if (compact) 12.dp else 18.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.primary)
                    .clickable(onClick = onAddServer)
                    .padding(horizontal = 24.dp, vertical = if (compact) 9.dp else 11.dp),
            ) {
                Text(
                    text = "添加 Emby / Jellyfin 服务器",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onPrimary,
                )
            }
        }
    }
}
