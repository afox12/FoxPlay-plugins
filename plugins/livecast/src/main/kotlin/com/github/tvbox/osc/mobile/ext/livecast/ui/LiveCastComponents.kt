package com.github.tvbox.osc.mobile.ext.livecast.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.abs

private val LIVE_COVER_PALETTES = listOf(
    Color(0xFF0F766E) to Color(0xFF042F2E),
    Color(0xFF1D4ED8) to Color(0xFF172554),
    Color(0xFF7C3AED) to Color(0xFF2E1065),
    Color(0xFFEA580C) to Color(0xFF431407),
    Color(0xFFDB2777) to Color(0xFF500724),
    Color(0xFF0284C7) to Color(0xFF082F49),
)

private val headerImageCache: MutableMap<String, ImageBitmap> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 96
        },
    )

fun parsePlatformAccentColor(hex: String, seed: String): Color {
    val clean = hex.trim().removePrefix("#")
    if (clean.length == 6) {
        clean.toLongOrNull(16)?.let { return Color(0xFF000000L or it) }
    }
    val idx = abs(seed.hashCode()) % LIVE_COVER_PALETTES.size
    return LIVE_COVER_PALETTES[idx].first
}

/**
 * 极简顶部胶囊搜索框（汲取前序模块 UI 规范：紧凑不占高、提示词精简、一键清空）
 */
@Composable
fun CompactLiveSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    placeholder: String = "搜主播 / 房间 / 游戏",
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = 0.07f))
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 13.sp,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = scheme.onSurface,
                    fontSize = 13.sp,
                ),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(22.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Clear,
                    contentDescription = "清空",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * 16:9 直播间封面卡片（支持防盗链 Header 加载、开播呼吸指示、平台角标、实时在线热度、主播头像与长按快捷关注）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveRoomCard(
    room: LiveRoomItem,
    badgeColorHex: String = "",
    isFollowed: Boolean = false,
    showPlatformBadge: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = remember(badgeColorHex, room.sourceId) {
        parsePlatformAccentColor(badgeColorHex, room.sourceId)
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceContainerLow.copy(alpha = 0.78f))
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        // 16:9 Cover Box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
        ) {
            LiveCoverImage(
                url = room.coverUrl.ifBlank { room.streamerAvatar },
                headers = room.coverHeaders,
                seed = room.title,
                modifier = Modifier.fillMaxSize(),
            )

            // Bottom dark gradient for legible overlay stats
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
            )

            // Top-left: Platform pill + Pin indicator
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showPlatformBadge && room.sourceName.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accent.copy(alpha = 0.88f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = room.sourceName,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
                if (room.pinned) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "置顶",
                            tint = Color(0xFFFBBF24),
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
            }

            // Top-right: Live status badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (room.isLive) Color(0xCC10B981) else Color(0xAA475569),
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(10.dp),
                    )
                    Text(
                        text = if (room.isLive) "直播中" else "未开播",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Bottom-left: Category tag
            if (room.categoryName.isNotBlank()) {
                Text(
                    text = room.categoryName,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 7.dp, vertical = 5.dp)
                        .fillMaxWidth(0.58f),
                )
            }

            // Bottom-right: Online viewer heat
            val heat = room.displayOnline
            if (heat.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalFireDepartment,
                        contentDescription = null,
                        tint = Color(0xFFFB923C),
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = heat,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // Info Footer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
            Text(
                text = room.title,
                color = scheme.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (room.streamerAvatar.isNotBlank()) {
                    AsyncImage(
                        model = normalizeImageUrl(room.streamerAvatar),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(scheme.surfaceVariant),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
                Spacer(Modifier.width(5.dp))
                Text(
                    text = room.streamerName.ifBlank { "房间 ${room.roomId}" },
                    color = scheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isFollowed) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = "已关注",
                        tint = Color(0xFFF43F5E),
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun LiveCoverImage(
    url: String,
    headers: Map<String, String> = emptyMap(),
    seed: String = "",
    modifier: Modifier = Modifier,
) {
    val cleanUrl = remember(url) { normalizeImageUrl(url) }
    val paletteIdx = remember(seed) { abs(seed.hashCode()) % LIVE_COVER_PALETTES.size }
    val (c1, c2) = LIVE_COVER_PALETTES[paletteIdx]

    Box(
        modifier = modifier.background(Brush.linearGradient(listOf(c1, c2))),
        contentAlignment = Alignment.Center,
    ) {
        if (cleanUrl.isBlank()) {
            Icon(
                imageVector = Icons.Rounded.Sensors,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.35f),
                modifier = Modifier.size(28.dp),
            )
        } else if (headers.isEmpty()) {
            AsyncImage(
                model = cleanUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            var bmp by remember(cleanUrl) { mutableStateOf(headerImageCache[cleanUrl]) }
            LaunchedEffect(cleanUrl, headers) {
                if (bmp != null) return@LaunchedEffect
                val decoded = withContext(Dispatchers.IO) {
                    runCatching {
                        val resp = LiveCastHttp.request(cleanUrl, headers = headers, timeoutMs = 8_000)
                        if (resp.bodyBytes.isNotEmpty()) {
                            BitmapFactory.decodeByteArray(resp.bodyBytes, 0, resp.bodyBytes.size)?.asImageBitmap()
                        } else {
                            null
                        }
                    }.getOrNull()
                }
                if (decoded != null) {
                    headerImageCache[cleanUrl] = decoded
                    bmp = decoded
                }
            }
            val current = bmp
            if (current != null) {
                Image(
                    bitmap = current,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
fun LiveFilterPill(
    label: String,
    selected: Boolean,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(
                if (selected) accentColor.copy(alpha = 0.16f)
                else scheme.onSurface.copy(alpha = 0.05f),
            )
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) accentColor.copy(alpha = 0.7f) else scheme.outlineVariant.copy(alpha = 0.3f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accentColor else scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

fun normalizeImageUrl(raw: String): String {
    val t = raw.trim()
    return when {
        t.isEmpty() -> ""
        t.startsWith("//") -> "https:$t"
        t.startsWith("http://") || t.startsWith("https://") -> t
        else -> t
    }
}
