package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.model.SecondaryFeedQueue
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoComment
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.formatCompactCount
import com.github.tvbox.osc.mobile.ext.douyin.model.formatRelativePublishTime
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortScaleOptions
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortVideoSlotHolder
import com.github.tvbox.osc.mobile.ext.douyin.player.availableShortDecoderOptions
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1. 抖音评论区抽屉（浅色/深色主题自适应 + IP 属地 + 评论配图 + 二级楼中楼展开加载）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DouyinCommentsSheet(
    item: ShortVideoItem,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    var comments by remember(item.uniqueKey) { mutableStateOf<List<ShortVideoComment>>(emptyList()) }
    var cursor by remember(item.uniqueKey) { mutableStateOf("") }
    var hasMore by remember(item.uniqueKey) { mutableStateOf(false) }
    var totalCount by remember(item.uniqueKey) { mutableLongStateOf(item.commentCount) }
    var loading by remember(item.uniqueKey) { mutableStateOf(true) }
    var loadingMore by remember(item.uniqueKey) { mutableStateOf(false) }
    var errorMsg by remember(item.uniqueKey) { mutableStateOf("") }

    val loadedReplies = remember(item.uniqueKey) { mutableStateMapOf<String, List<ShortVideoComment>>() }
    val replyCursors = remember(item.uniqueKey) { mutableStateMapOf<String, String>() }
    val replyHasMore = remember(item.uniqueKey) { mutableStateMapOf<String, Boolean>() }
    val replyLoading = remember(item.uniqueKey) { mutableStateMapOf<String, Boolean>() }

    fun loadPage(nextCursor: String) {
        if (nextCursor.isEmpty()) {
            loading = true
            errorMsg = ""
        } else {
            loadingMore = true
        }
        scope.launch {
            runCatching {
                DouyinFeedCoordinator.fetchComments(context, item, nextCursor)
            }.onSuccess { page ->
                comments = if (nextCursor.isEmpty()) page.comments else (comments + page.comments).distinctBy { it.id }
                cursor = page.cursor
                hasMore = page.hasMore
                if (page.total > 0) totalCount = page.total
                loading = false
                loadingMore = false
            }.onFailure { err ->
                errorMsg = err.message ?: "评论加载失败"
                loading = false
                loadingMore = false
            }
        }
    }

    LaunchedEffect(item.uniqueKey) {
        loadPage("")
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(adaptiveSheetHeight(0.7f, 0.85f)),
        ) {
            SheetDragHandle()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (totalCount > 0) "${formatCompactCount(totalCount)} 条评论" else "评论区",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = scheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.45f))

            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                    }
                }

                comments.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = errorMsg.ifBlank { "暂无评论或当前源需登录账号后查看评论" },
                                color = scheme.onSurfaceVariant,
                                fontSize = 13.sp,
                            )
                            if (errorMsg.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { loadPage("") }) { Text("重新加载") }
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(comments, key = { it.id }) { comment ->
                            val subList = loadedReplies[comment.id] ?: comment.replies
                            CommentRowItem(
                                comment = comment,
                                replies = subList,
                                replyHasMore = replyHasMore[comment.id] ?: (comment.replyCount > subList.size),
                                replyLoading = replyLoading[comment.id] == true,
                                onExpandMoreReplies = {
                                    if (replyLoading[comment.id] != true) {
                                        replyLoading[comment.id] = true
                                        val curReplyCursor = replyCursors[comment.id].orEmpty()
                                        scope.launch {
                                            runCatching {
                                                DouyinFeedCoordinator.fetchCommentReplies(
                                                    context = context,
                                                    item = item,
                                                    commentId = comment.id,
                                                    cursor = curReplyCursor,
                                                )
                                            }.onSuccess { rPage ->
                                                val prev = loadedReplies[comment.id] ?: comment.replies
                                                loadedReplies[comment.id] = (prev + rPage.comments).distinctBy { it.id }
                                                replyCursors[comment.id] = rPage.cursor
                                                replyHasMore[comment.id] = rPage.hasMore
                                            }
                                            replyLoading[comment.id] = false
                                        }
                                    }
                                },
                            )
                        }

                        if (hasMore) {
                            item(key = "load_more_comments") {
                                LaunchedEffect(cursor) {
                                    if (!loadingMore) loadPage(cursor)
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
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
private fun CommentRowItem(
    comment: ShortVideoComment,
    replies: List<ShortVideoComment>,
    replyHasMore: Boolean,
    replyLoading: Boolean,
    onExpandMoreReplies: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (comment.userAvatar.isNotBlank()) {
                DouyinNetImage(url = comment.userAvatar, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Rounded.Person, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = comment.userName,
                    color = scheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (comment.isHot) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "热评",
                        color = DouyinRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(DouyinRed.copy(alpha = 0.12f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }

            if (comment.text.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = comment.text,
                    color = scheme.onSurface,
                    fontSize = 13.8.sp,
                    lineHeight = 19.sp,
                )
            }

            if (comment.imageUrl.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                DouyinNetImage(
                    url = comment.imageUrl,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(110.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.surfaceContainerHighest),
                )
            }

            Spacer(Modifier.height(4.dp))
            val metaParts = buildList {
                formatRelativePublishTime(comment.createTimeSec).takeIf { it.isNotEmpty() }?.let { add(it) }
                comment.ipLabel.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Rounded.FavoriteBorder,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                if (comment.likeCount > 0) {
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = formatCompactCount(comment.likeCount),
                        color = scheme.onSurfaceVariant,
                        fontSize = 11.5.sp,
                    )
                }
            }

            // 楼中楼回复列表
            if (replies.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.onSurface.copy(alpha = 0.04f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    replies.forEach { reply ->
                        Column {
                            Text(
                                text = "${reply.userName}：${reply.text}",
                                color = scheme.onSurface,
                                fontSize = 12.5.sp,
                                lineHeight = 17.5.sp,
                            )
                            val rMeta = listOf(
                                formatRelativePublishTime(reply.createTimeSec),
                                reply.ipLabel,
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            if (rMeta.isNotEmpty()) {
                                Text(
                                    text = rMeta,
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    fontSize = 10.5.sp,
                                )
                            }
                        }
                    }
                }
            }

            if (replyHasMore || (comment.replyCount > replies.size)) {
                Spacer(Modifier.height(5.dp))
                val remain = (comment.replyCount - replies.size).coerceAtLeast(1)
                Text(
                    text = if (replyLoading) "正在展开回复..."
                    else if (replies.isEmpty()) "—— 展开 ${comment.replyCount} 条回复 ▾"
                    else "—— 继续展开更多回复 ($remain) ▾",
                    color = scheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(enabled = !replyLoading) { onExpandMoreReplies() },
                )
            }
        }
    }
}

/**
 * 2. 作者主页抽屉（支持关注博主 + 3 列作品瀑布流 + 点击任意作品进入上下连续滑动播放）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DouyinAuthorProfileSheet(
    initialAuthor: ShortVideoAuthor,
    onDismiss: () -> Unit,
    onPlayAuthorQueue: (SecondaryFeedQueue) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val followedAuthors by DouyinStore.followedAuthors.collectAsStateWithLifecycle()

    var author by remember(initialAuthor.effectiveUid) { mutableStateOf(initialAuthor) }
    var works by remember(initialAuthor.effectiveUid) { mutableStateOf<List<ShortVideoItem>>(emptyList()) }
    var cursor by remember(initialAuthor.effectiveUid) { mutableStateOf("") }
    var hasMore by remember(initialAuthor.effectiveUid) { mutableStateOf(false) }
    var loading by remember(initialAuthor.effectiveUid) { mutableStateOf(true) }
    var loadingMore by remember(initialAuthor.effectiveUid) { mutableStateOf(false) }
    var errorMsg by remember(initialAuthor.effectiveUid) { mutableStateOf("") }

    val isFollowed = remember(followedAuthors, author) {
        DouyinStore.isFollowingAuthor(author.sourceId, author.effectiveUid)
    }

    fun loadWorks(nextCursor: String) {
        if (nextCursor.isEmpty()) {
            loading = true
            errorMsg = ""
        } else {
            loadingMore = true
        }
        scope.launch {
            runCatching {
                DouyinFeedCoordinator.fetchAuthorProfile(context, author, nextCursor)
            }.onSuccess { res ->
                author = res.author
                works = if (nextCursor.isEmpty()) res.page.items else (works + res.page.items).distinctBy { it.uniqueKey }
                cursor = res.page.cursor
                hasMore = res.page.hasMore
                loading = false
                loadingMore = false
            }.onFailure { err ->
                errorMsg = err.message ?: "获取主页作品失败"
                loading = false
                loadingMore = false
            }
        }
    }

    LaunchedEffect(initialAuthor.effectiveUid) {
        if (initialAuthor.effectiveUid.isNotBlank()) {
            loadWorks("")
        } else {
            loading = false
            errorMsg = "当前作品未附带作者主页 ID"
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(adaptiveSheetHeight(0.82f, 0.9f)),
        ) {
            SheetDragHandle()
            // 头部作者名片
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    if (author.avatar.isNotBlank()) {
                        DouyinNetImage(url = author.avatar, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(Icons.Rounded.Person, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = author.name,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val idLine = buildList {
                        if (author.uniqueId.isNotBlank()) add("号：${author.uniqueId}")
                        if (author.ipLocation.isNotBlank()) add(author.ipLocation)
                    }.joinToString(" · ")
                    if (idLine.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(text = idLine, fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (author.followerCount > 0) {
                            Text("粉丝 ${formatCompactCount(author.followerCount)}", fontSize = 12.sp, color = scheme.onSurface)
                        }
                        if (author.totalFavorited > 0) {
                            Text("获赞 ${formatCompactCount(author.totalFavorited)}", fontSize = 12.sp, color = scheme.onSurface)
                        }
                        val workTotal = if (author.awemeCount > 0) author.awemeCount else works.size
                        if (workTotal > 0) {
                            Text("作品 $workTotal", fontSize = 12.sp, color = scheme.onSurface)
                        }
                    }
                }

                if (author.effectiveUid.isNotBlank()) {
                    Button(
                        onClick = { DouyinStore.toggleFollowAuthor(author) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isFollowed) scheme.surfaceContainerHighest else DouyinRed,
                            contentColor = if (isFollowed) scheme.onSurface else Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(text = if (isFollowed) "已关注" else "+ 关注", fontSize = 12.5.sp)
                    }
                }
            }

            if (author.signature.isNotBlank()) {
                Text(
                    text = author.signature,
                    color = scheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(top = 6.dp),
            )

            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                    }
                }

                works.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = errorMsg.ifBlank { "暂未获取到公开作品（部分主页需在源管理登录后浏览）" },
                                color = scheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 24.dp),
                            )
                            if (errorMsg.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { loadWorks("") }) { Text("重试") }
                            }
                        }
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(works, key = { _, it -> it.uniqueKey }) { idx, work ->
                            DouyinVideoGridCard(
                                item = work,
                                showAuthor = false,
                                onClick = {
                                    val targetAuthor = author
                                    onPlayAuthorQueue(
                                        SecondaryFeedQueue(
                                            title = "@${targetAuthor.name} 的作品",
                                            items = works,
                                            initialIndex = idx,
                                            cursor = cursor,
                                            hasMore = hasMore,
                                            loadMoreLoader = { nextCur ->
                                                DouyinFeedCoordinator.fetchAuthorProfile(context, targetAuthor, nextCur).page
                                            },
                                        ),
                                    )
                                },
                            )
                        }

                        if (hasMore) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                LaunchedEffect(cursor) {
                                    if (!loadingMore) loadWorks(cursor)
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 3. 我的喜欢 / 收藏 / 关注博主 / 观看历史面板（支持一键连刷）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DouyinMyLibrarySheet(
    onDismiss: () -> Unit,
    onOpenQueue: (SecondaryFeedQueue) -> Unit,
    onOpenAuthor: (ShortVideoAuthor) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val likes by DouyinStore.likes.collectAsStateWithLifecycle()
    val bookmarks by DouyinStore.bookmarks.collectAsStateWithLifecycle()
    val follows by DouyinStore.followedAuthors.collectAsStateWithLifecycle()
    val history by DouyinStore.history.collectAsStateWithLifecycle()

    var tabIndex by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        "喜欢 (${likes.size})",
        "收藏 (${bookmarks.size})",
        "关注 (${follows.size})",
        "历史 (${history.size})",
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(adaptiveSheetHeight(0.78f, 0.88f)),
        ) {
            SheetDragHandle()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的短视频库",
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (tabIndex == 3 && history.isNotEmpty()) {
                    TextButton(onClick = { DouyinStore.clearHistory() }) {
                        Icon(Icons.Rounded.DeleteSweep, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("清空历史", fontSize = 12.5.sp)
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, null, tint = scheme.onSurfaceVariant)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tabs.forEachIndexed { idx, label ->
                    DouyinFilterPill(
                        label = label,
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                    )
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = scheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(top = 8.dp),
            )

            if (tabIndex == 2) {
                // 关注博主列表
                if (follows.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂未关注任何创作者", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(follows, key = { "${it.sourceId}:${it.effectiveUid}" }) { author ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(scheme.surfaceContainerLow)
                                    .clickable {
                                        onDismiss()
                                        onOpenAuthor(author)
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(scheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (author.avatar.isNotBlank()) {
                                        DouyinNetImage(url = author.avatar, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.Rounded.Person, null, tint = scheme.onSurfaceVariant)
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(author.name, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, color = scheme.onSurface)
                                    if (author.signature.isNotBlank()) {
                                        Text(
                                            author.signature,
                                            fontSize = 12.sp,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { DouyinStore.toggleFollowAuthor(author) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("取消关注", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            } else {
                val list = when (tabIndex) {
                    0 -> likes
                    1 -> bookmarks
                    else -> history
                }
                val queueTitle = when (tabIndex) {
                    0 -> "我喜欢的视频"
                    1 -> "我的收藏"
                    else -> "观看历史"
                }
                if (list.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无$queueTitle", color = scheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 115.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(list, key = { _, it -> it.uniqueKey }) { idx, video ->
                            DouyinVideoGridCard(
                                item = video,
                                onClick = {
                                    onDismiss()
                                    onOpenQueue(
                                        SecondaryFeedQueue(
                                            title = queueTitle,
                                            items = list,
                                            initialIndex = idx,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 4. 更多播放控制与无水印下载抽屉（画质切换、倍速、完播自动连刷、清屏模式、保存无水印视频到相册、解码内核与画面比例）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DouyinMoreOptionsSheet(
    item: ShortVideoItem,
    slot: ShortVideoSlotHolder?,
    cleanMode: Boolean,
    onToggleCleanMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val config by DouyinStore.playerConfig.collectAsStateWithLifecycle()

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    val speedOptions = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)
    val decoderChoices = remember { availableShortDecoderOptions() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetDragHandle()

            Text(
                text = item.title.ifBlank { "@${item.author.name} 的短视频" },
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            // 快捷操作行：无水印下载 / 清屏 / 复制直链 / 系统分享
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!item.isImagePost) {
                    OutlinedButton(
                        enabled = !downloading,
                        onClick = {
                            val candidate = item.allCandidateUrls(slot?.activeQualityId.orEmpty(), config.preferHevc).firstOrNull()
                            if (candidate == null) {
                                Toast.makeText(context, "未找到可下载的视频直链", Toast.LENGTH_SHORT).show()
                                return@OutlinedButton
                            }
                            downloading = true
                            downloadProgress = 0f
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        DouyinHttp.downloadVideoToGallery(
                                            context = context,
                                            videoUrl = candidate.first,
                                            headers = candidate.second,
                                            fileNameHint = "${item.author.name}_${item.videoId}",
                                            onProgress = { p -> downloadProgress = p },
                                        )
                                    }
                                }.onSuccess { savedPath ->
                                    downloading = false
                                    Toast.makeText(context, "已保存无水印视频至相册：$savedPath", Toast.LENGTH_LONG).show()
                                }.onFailure { err ->
                                    downloading = false
                                    Toast.makeText(context, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (downloading) "保存中 ${(downloadProgress * 100).toInt()}%" else "保存无水印", fontSize = 12.5.sp)
                    }
                }

                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onToggleCleanMode()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.VisibilityOff, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (cleanMode) "退出清屏" else "清屏模式", fontSize = 12.5.sp)
                }
            }

            if (downloading) {
                LinearProgressIndicator(
                    progress = { downloadProgress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val target = item.allCandidateUrls(slot?.activeQualityId.orEmpty(), config.preferHevc)
                            .firstOrNull()?.first
                            ?.ifBlank { item.shareUrl }
                            ?: item.shareUrl
                        if (target.isNotBlank()) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("video_url", target))
                            Toast.makeText(context, "已复制无水印播放直链", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("复制直链", fontSize = 12.5.sp)
                }

                OutlinedButton(
                    onClick = {
                        val shareTarget = item.shareUrl.ifBlank { item.playUrl }
                        if (shareTarget.isNotBlank()) {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "${item.title}\n$shareTarget")
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "分享短视频"))
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("分享作品", fontSize = 12.5.sp)
                }
            }

            // 画质码率切换
            if (item.qualities.isNotEmpty() && slot != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("清晰度 / 编码档位", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item.qualities.forEach { q ->
                            val activeId = slot.activeQualityId.ifBlank { item.qualities.first().id }
                            DouyinFilterPill(
                                label = q.label,
                                selected = activeId == q.id,
                                onClick = { slot.switchQuality(q.id) },
                            )
                        }
                    }
                }
            }

            // 播放倍速
            if (slot != null && !item.isImagePost) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("播放倍速（长按画面可临时 ${config.longPressSpeed}x 快进）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        speedOptions.forEach { spd ->
                            DouyinFilterPill(
                                label = "${spd}x",
                                selected = kotlin.math.abs(slot.effectiveSpeed - spd) < 0.03f,
                                onClick = {
                                    slot.setNormalSpeed(spd)
                                    DouyinStore.updatePlayerConfig { it.copy(defaultSpeed = spd) }
                                },
                            )
                        }
                    }
                }
            }

            // 完播自动下滑下一条开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("完播自动连刷下一条", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                    Text("关闭时单条循环播放，开启后播完自动滑到下一个视频", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                }
                Switch(
                    checked = config.autoPlayNext,
                    onCheckedChange = { checked ->
                        DouyinStore.updatePlayerConfig { it.copy(autoPlayNext = checked) }
                    },
                )
            }

            // 画面比例与解码内核
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("画面比例", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShortScaleOptions.forEach { (mode, label) ->
                        DouyinFilterPill(
                            label = label,
                            selected = config.scaleMode == mode,
                            onClick = { DouyinStore.updatePlayerConfig { it.copy(scaleMode = mode) } },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("播放解码内核", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    decoderChoices.forEach { choice ->
                        DouyinFilterPill(
                            label = choice.label,
                            selected = config.decoderMode == choice.mode,
                            onClick = { DouyinStore.updatePlayerConfig { it.copy(decoderMode = choice.mode) } },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun SheetDragHandle() {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(scheme.outlineVariant),
        )
    }
}
