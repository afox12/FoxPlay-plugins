package com.github.tvbox.osc.mobile.ext.novel.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import kotlin.math.abs

private val COVER_PALETTES = listOf(
    Color(0xFF4F5D75) to Color(0xFF2D3545),
    Color(0xFF6B5B53) to Color(0xFF3F342F),
    Color(0xFF4A6B62) to Color(0xFF283E38),
    Color(0xFF7A5968) to Color(0xFF47313B),
    Color(0xFF6C644B) to Color(0xFF413C2B),
    Color(0xFF3E607A) to Color(0xFF233848),
)

/**
 * 拟真纸书封面组件：有网络/本地封面时高清展示，缺失或加载失败时自动渲染典雅书脊装帧封面
 */
@Composable
fun NovelBookCover(
    title: String,
    author: String,
    coverUrl: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val paletteIndex = remember(title) { abs(title.hashCode()) % COVER_PALETTES.size }
    val (topColor, bottomColor) = COVER_PALETTES[paletteIndex]
    var imageLoaded by remember(coverUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), shape),
    ) {
        if (!imageLoaded) {
            // Editorial Spine & Typography Fallback
            Canvas(Modifier.fillMaxSize()) {
                val spineX = size.width * 0.11f
                drawLine(
                    color = Color.Black.copy(alpha = 0.22f),
                    start = Offset(spineX, 0f),
                    end = Offset(spineX, size.height),
                    strokeWidth = 2f,
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.16f),
                    start = Offset(spineX + 2.5f, 0f),
                    end = Offset(spineX + 2.5f, size.height),
                    strokeWidth = 1.2f,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 14.dp, end = 9.dp, top = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title.ifBlank { "无名书卷" },
                    color = Color(0xFFF7F3EB),
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (author.isNotBlank()) {
                    Text(
                        text = author,
                        color = Color(0xFFF7F3EB).copy(alpha = 0.72f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (coverUrl.isNotBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = { imageLoaded = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * 顶栏嵌入式紧凑胶囊搜索框（36dp 高，简洁提示词，零臃肿感）
 */
@Composable
fun CompactNovelSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    placeholder: String = "搜索小说/作者",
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
 * 书架网格卡片（支持置顶角标、追更红点角标、阅读进度副标题、长按呼出详情管理菜单）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfGridBookCard(
    book: NovelBook,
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
            NovelBookCover(
                title = book.title,
                author = book.author,
                coverUrl = book.coverUrl,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 9.dp,
            )
            if (book.pinned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PushPin,
                        contentDescription = "已置顶",
                        tint = Color(0xFFFFD54F),
                        modifier = Modifier.size(12.dp),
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
            }
            // Source tag on bottom-start
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.52f))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = book.sourceName,
                    color = Color.White.copy(alpha = 0.92f),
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
        val progressLabel = when {
            book.lastReadAt > 0L && book.totalChapters > 0 ->
                "读至 ${book.lastReadChapterIndex + 1}/${book.totalChapters} 章"
            book.lastReadChapterTitle.isNotBlank() -> book.lastReadChapterTitle
            book.totalChapters > 0 -> "共 ${book.totalChapters} 章 · 未读"
            else -> book.author.ifBlank { "点击阅读" }
        }
        Text(
            text = progressLabel,
            color = scheme.onSurfaceVariant,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 紧凑横向书籍条目（用于书架列表视图、发现榜单直出列表与多源聚合搜索结果）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NovelListBookRow(
    book: NovelBook,
    rankNumber: Int? = null,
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
        if (rankNumber != null) {
            val rankColor = when (rankNumber) {
                1 -> Color(0xFFE53935)
                2 -> Color(0xFFFB8C00)
                3 -> Color(0xFFFDD835)
                else -> scheme.onSurfaceVariant.copy(alpha = 0.65f)
            }
            Text(
                text = "%02d".format(rankNumber),
                color = rankColor,
                fontSize = 13.sp,
                fontWeight = if (rankNumber <= 3) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.width(26.dp),
            )
        }

        NovelBookCover(
            title = book.title,
            author = book.author,
            coverUrl = book.coverUrl,
            modifier = Modifier
                .width(54.dp)
                .height(74.dp),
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
                        text = "${book.score}分",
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
                if (book.category.isNotBlank()) add(book.category)
                if (book.status.isNotBlank()) add(book.status)
                if (book.wordCount.isNotBlank()) add(book.wordCount)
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
                book.inBookshelf && book.lastReadChapterTitle.isNotBlank() ->
                    "读至：${book.lastReadChapterTitle}"
                book.intro.isNotBlank() ->
                    book.intro.replace('\n', ' ').trim()
                book.latestChapterTitle.isNotBlank() ->
                    "最新：${book.latestChapterTitle}"
                else -> "来源：${book.sourceName}"
            }
            Text(
                text = subLine,
                color = scheme.onSurfaceVariant.copy(alpha = 0.82f),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NovelTagPill(text = book.sourceName, accent = scheme.primary)
                if (book.inBookshelf) {
                    NovelTagPill(text = "已在书架", accent = Color(0xFF10B981))
                }
            }
        }

        if (showMoreButton && onMoreClick != null) {
            IconButton(onClick = onMoreClick, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun NovelTagPill(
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
