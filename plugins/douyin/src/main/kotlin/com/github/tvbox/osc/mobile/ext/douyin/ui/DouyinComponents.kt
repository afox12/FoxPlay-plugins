package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.formatCompactCount
import com.github.tvbox.osc.mobile.ext.douyin.model.formatDurationClock
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.roundToInt

val DouyinRed = Color(0xFFFE2C55)
val DouyinCyan = Color(0xFF25F4EE)
val DouyinGold = Color(0xFFFFB800)

private val headerBitmapCache: MutableMap<String, ImageBitmap> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 96
        },
    )

fun parseSourceAccentColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    if (clean.length == 6) {
        clean.toLongOrNull(16)?.let { return Color(0xFF000000L or it) }
    }
    return DouyinRed
}

fun normalizeMediaUrl(raw: String): String {
    val t = raw.trim()
    return when {
        t.startsWith("//") -> "https:$t"
        else -> t
    }
}

/**
 * 兼容防盗链请求头（Referer / User-Agent）的网络图片组件：
 * 无特殊防盗链头时直走 Coil AsyncImage 磁盘/内存二级缓存；带防盗链头或 Coil 失败时自动回退 DouyinHttp 解码。
 */
@Composable
fun DouyinNetImage(
    url: String,
    headers: Map<String, String> = emptyMap(),
    contentScale: ContentScale = ContentScale.Crop,
    modifier: Modifier = Modifier,
) {
    val normalized = remember(url) { normalizeMediaUrl(url) }
    if (normalized.isEmpty()) return

    var useFallback by remember(normalized) { mutableStateOf(headers.any { it.key.equals("Referer", true) }) }
    if (!useFallback) {
        AsyncImage(
            model = normalized,
            contentDescription = null,
            contentScale = contentScale,
            modifier = modifier,
            onError = { useFallback = true },
        )
    } else {
        var bmp by remember(normalized) { mutableStateOf(headerBitmapCache[normalized]) }
        LaunchedEffect(normalized) {
            if (bmp == null) {
                bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        val resp = DouyinHttp.request(
                            url = normalized,
                            headers = headers,
                            timeoutMs = 10_000,
                            maxBytes = 6 * 1024 * 1024,
                        )
                        if (resp.statusCode in 200..299 && resp.bodyBytes.isNotEmpty()) {
                            BitmapFactory.decodeByteArray(resp.bodyBytes, 0, resp.bodyBytes.size)
                                ?.asImageBitmap()
                                ?.also { headerBitmapCache[normalized] = it }
                        } else {
                            null
                        }
                    }.getOrNull()
                }
            }
        }
        bmp?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = contentScale,
                modifier = modifier,
            )
        }
    }
}

/**
 * 36dp 紧凑胶囊搜索框（对齐音乐/小说/漫画/直播顶栏搜索视觉规范）
 */
@Composable
fun CompactDouyinSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    placeholder: String = "搜视频 / 博主 / 粘贴口令",
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = 0.07f))
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.4f), CircleShape)
            .padding(horizontal = 12.dp),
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
                textStyle = TextStyle(color = scheme.onSurface, fontSize = 13.sp),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.Clear,
                contentDescription = "清空",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onClear() },
            )
        }
    }
}

/**
 * 9:16 竖屏短视频卡片（用于搜索结果墙、作者主页作品墙、喜欢/收藏/历史网格）
 */
@Composable
fun DouyinVideoGridCard(
    item: ShortVideoItem,
    showAuthor: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(9f / 12.5f)
                .background(Color(0xFF141418)),
        ) {
            if (item.coverUrl.isNotBlank()) {
                DouyinNetImage(
                    url = item.coverUrl,
                    headers = item.headers,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.35f),
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center),
                )
            }

            // 底部渐变阴影
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
            )

            // 左上角图集或来源小胶囊
            if (item.isImagePost) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Collections,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "图文 ${item.imageUrls.size}",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 左下角点赞数，右下角时长
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = formatCompactCount(item.likeCount),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (item.durationMs >= 1_000L) {
                    Text(
                        text = formatDurationClock(item.durationMs),
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
            Text(
                text = item.title.ifBlank { "@${item.author.name} 的作品" },
                color = scheme.onSurface,
                fontSize = 12.5.sp,
                lineHeight = 16.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showAuthor) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "@${item.author.name}",
                        color = scheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.sourceName.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = item.sourceName,
                            color = scheme.primary,
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

data class TapHeartBurst(
    val id: Long,
    val position: Offset,
    val rotationDeg: Float,
)

/**
 * 双击屏幕任意位置触发的抖音红心爆发上浮动效
 */
@Composable
fun HeartBurstOverlay(
    bursts: List<TapHeartBurst>,
    onBurstFinished: (Long) -> Unit,
) {
    val density = LocalDensity.current
    val halfSizePx = with(density) { 46.dp.toPx() }

    bursts.forEach { burst ->
        val scale = remember(burst.id) { Animatable(0.35f) }
        val alpha = remember(burst.id) { Animatable(1f) }
        val liftY = remember(burst.id) { Animatable(0f) }

        LaunchedEffect(burst.id) {
            launch {
                scale.animateTo(1.25f, tween(180, easing = FastOutSlowInEasing))
                scale.animateTo(1.0f, tween(110))
                scale.animateTo(1.42f, tween(340))
            }
            launch {
                liftY.animateTo(-95f, tween(630, easing = FastOutSlowInEasing))
            }
            launch {
                kotlinx.coroutines.delay(270L)
                alpha.animateTo(0f, tween(360))
                onBurstFinished(burst.id)
            }
        }

        Icon(
            imageVector = Icons.Rounded.Favorite,
            contentDescription = null,
            tint = DouyinRed,
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (burst.position.x - halfSizePx).roundToInt(),
                        y = (burst.position.y - halfSizePx + liftY.value).roundToInt(),
                    )
                }
                .size(92.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    this.alpha = alpha.value
                    rotationZ = burst.rotationDeg
                },
        )
    }
}

@Composable
fun DouyinFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) scheme.primaryContainer else scheme.onSurface.copy(alpha = 0.06f))
            .border(
                width = 0.6.dp,
                color = if (selected) scheme.primary.copy(alpha = 0.5f) else scheme.outlineVariant.copy(alpha = 0.35f),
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
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        )
    }
}
