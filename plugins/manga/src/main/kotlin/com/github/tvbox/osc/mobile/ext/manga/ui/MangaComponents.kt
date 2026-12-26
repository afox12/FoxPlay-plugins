package com.github.tvbox.osc.mobile.ext.manga.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.network.MangaImageLoader
import kotlin.math.abs

private val MANGA_COVER_PALETTES = listOf(
    Color(0xFF4338CA) to Color(0xFF1E1B4B),
    Color(0xFF7C3AED) to Color(0xFF3B0764),
    Color(0xFF0F766E) to Color(0xFF134E4A),
    Color(0xFFBE185D) to Color(0xFF500724),
    Color(0xFF1D4ED8) to Color(0xFF172554),
    Color(0xFFB45309) to Color(0xFF451A03),
)

/**
 * 防盗链高清漫画封面组件：
 * - 通过 MangaImageLoader 自动携带 Referer / Basic Auth / X-API-Key 或读取本地 CBZ 压缩包内封面
 * - 未加载完成或无封面时展示漫画分格风几何装帧占位封面
 */
@Composable
fun MangaCoverImage(
    title: String,
    author: String = "",
    coverUrl: String,
    coverHeaders: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 9.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val paletteIdx = remember(title) { abs(title.hashCode()) % MANGA_COVER_PALETTES.size }
    val (topColor, bottomColor) = MANGA_COVER_PALETTES[paletteIdx]

    val cacheKey = remember(coverUrl) {
        if (coverUrl.isNotBlank()) MangaImageLoader.cacheKeyForCover(coverUrl) else ""
    }
    var bitmap by remember(coverUrl) {
        mutableStateOf<ImageBitmap?>(
            if (cacheKey.isNotEmpty()) MangaImageLoader.getCachedDecoded(cacheKey)?.tiles?.firstOrNull() else null,
        )
    }

    LaunchedEffect(coverUrl) {
        if (coverUrl.isNotBlank() && bitmap == null) {
            bitmap = runCatching { MangaImageLoader.loadCover(coverUrl, coverHeaders) }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), shape),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val diagY = size.height * 0.62f
                drawLine(
                    color = Color.White.copy(alpha = 0.13f),
                    start = Offset(0f, diagY),
                    end = Offset(size.width, diagY - size.height * 0.12f),
                    strokeWidth = 2.2f,
                )
                drawLine(
                    color = Color.Black.copy(alpha = 0.22f),
                    start = Offset(size.width * 0.10f, 0f),
                    end = Offset(size.width * 0.10f, size.height),
                    strokeWidth = 2f,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 11.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title.ifBlank { "漫画" },
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (author.isNotBlank()) {
                    Text(
                        text = author,
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun CompactMangaSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    placeholder: String = "搜漫画/作者",
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = 0.07f))
            .border(0.6.dp, scheme.onSurface.copy(alpha = 0.10f), CircleShape)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = "搜索",
            tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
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
        if (query.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.Clear,
                contentDescription = "清空",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

/**
 * 漫画海报网格卡片（同时适配「漫架」与「发现海报墙」）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MangaPosterGridCard(
    book: MangaBook,
    isShelfMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f),
        ) {
            MangaCoverImage(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                coverHeaders = book.coverHeaders,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 9.dp,
            )

            if (book.pinned && isShelfMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.60f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = "已置顶",
                        tint = Color(0xFFFFD54F),
                        modifier = Modifier.size(12.dp),
                    )
                }
            } else if (!isShelfMode && book.inBookshelf) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFF10B981).copy(alpha = 0.88f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "已收藏",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (book.unreadUpdates > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE53935))
                        .padding(horizontal = 6.dp, vertical = 1.5.dp),
                ) {
                    Text(
                        text = "+${book.unreadUpdates}",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else if (book.region.isNotBlank() && !isShelfMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = book.region,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 9.5.sp,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.56f))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = book.sourceName,
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = book.title,
            color = scheme.onSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = if (isShelfMode) {
            when {
                book.lastReadAt > 0L && book.totalChapters > 0 ->
                    "读至 ${book.lastReadChapterIndex + 1}/${book.totalChapters} 话"
                book.lastReadChapterTitle.isNotBlank() -> book.lastReadChapterTitle
                book.totalChapters > 0 -> "共 ${book.totalChapters} 话 · 未读"
                else -> book.author.ifBlank { "点击阅读" }
            }
        } else {
            when {
                book.latestChapterTitle.isNotBlank() -> book.latestChapterTitle
                book.category.isNotBlank() -> book.category
                else -> book.author.ifBlank { book.sourceName }
            }
        }
        Text(
            text = subtitle,
            color = scheme.onSurfaceVariant,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 紧凑横向漫画条目（用于流式并发搜索结果、历史记录与漫架列表视图）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MangaListRow(
    book: MangaBook,
    showMoreButton: Boolean = false,
    onClick: () -> Unit,
    onMoreClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.onSurface.copy(alpha = 0.035f))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { onMoreClick?.invoke() },
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCoverImage(
            title = book.title,
            author = book.author,
            coverUrl = book.coverUrl,
            coverHeaders = book.coverHeaders,
            modifier = Modifier
                .width(56.dp)
                .height(76.dp),
            cornerRadius = 7.dp,
        )

        Spacer(Modifier.width(11.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = book.title,
                    color = scheme.onSurface,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (book.score.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = book.score,
                        color = Color(0xFFF59E0B),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (book.unreadUpdates > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFFE53935))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "+${book.unreadUpdates}",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            val metaParts = buildList {
                if (book.author.isNotBlank()) add(book.author)
                if (book.region.isNotBlank()) add(book.region)
                if (book.category.isNotBlank()) add(book.category)
                if (book.status.isNotBlank()) add(book.status)
            }.joinToString(" · ")
            if (metaParts.isNotEmpty()) {
                Text(
                    text = metaParts,
                    color = scheme.onSurfaceVariant,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val subLine = when {
                book.lastReadAt > 0L && book.lastReadChapterTitle.isNotBlank() ->
                    "读至：${book.lastReadChapterTitle} (第 ${book.lastReadPageIndex + 1} 页)"
                book.latestChapterTitle.isNotBlank() ->
                    "最新：${book.latestChapterTitle}"
                book.intro.isNotBlank() ->
                    book.intro.replace('\n', ' ').trim()
                else -> "图源：${book.sourceName}"
            }
            Text(
                text = subLine,
                color = scheme.onSurfaceVariant.copy(alpha = 0.84f),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MangaTagPill(text = book.sourceName, accent = scheme.primary)
                if (book.inBookshelf) {
                    MangaTagPill(text = "已在漫架", accent = Color(0xFF10B981))
                }
            }
        }

        if (showMoreButton && onMoreClick != null) {
            IconButton(onClick = onMoreClick, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun MangaTagPill(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(accent.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 1.5.dp),
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
