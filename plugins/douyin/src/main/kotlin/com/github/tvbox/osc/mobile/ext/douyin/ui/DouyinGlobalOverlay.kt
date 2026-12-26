package com.github.tvbox.osc.mobile.ext.douyin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.player.ShortVideoSlotHolder
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.extension.GlobalOverlayContext
import com.github.tvbox.osc.mobile.ui.theme.SystemBarIconClaim
import kotlinx.coroutines.launch

/**
 * 全局二级沉浸刷视频悬浮层：
 * - 从「搜索结果网格 / 热搜话题 / 作者主页作品墙 / 喜欢 / 收藏 / 观看历史 / 外部口令 DeepLink」点击任意视频后唤起
 * - 支持从当前点选的视频同时向上（看前序作品）与向下（看后续作品 + 自动翻页加载更多）无限丝滑连刷
 * - 当宿主进入影视详情/短剧/直播播放（overlayCtx.hostMediaActive）时自动静音避让
 */
@Composable
fun DouyinGlobalOverlay(
    overlayCtx: GlobalOverlayContext,
    onSearchHashtag: (String) -> Unit,
) {
    val queue by DouyinFeedCoordinator.secondaryQueue.collectAsStateWithLifecycle()
    val activeQueue = queue ?: return

    SystemBarIconClaim(lightIcons = true)

    val scope = rememberCoroutineScope()
    var items by remember(activeQueue) { mutableStateOf(activeQueue.items) }
    var cursor by remember(activeQueue) { mutableStateOf(activeQueue.cursor) }
    var hasMore by remember(activeQueue) { mutableStateOf(activeQueue.hasMore) }
    var loadingMore by remember(activeQueue) { mutableStateOf(false) }
    var currentIdx by remember(activeQueue) {
        mutableIntStateOf(activeQueue.initialIndex.coerceIn(0, (activeQueue.items.size - 1).coerceAtLeast(0)))
    }
    var cleanMode by remember { mutableStateOf(false) }

    var commentTarget by remember { mutableStateOf<ShortVideoItem?>(null) }
    var authorTarget by remember { mutableStateOf<ShortVideoAuthor?>(null) }
    var moreTarget by remember { mutableStateOf<Pair<ShortVideoItem, ShortVideoSlotHolder?>?>(null) }

    BackHandler {
        DouyinFeedCoordinator.closeSecondaryQueue()
    }

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val feedActive = !overlayCtx.hostMediaActive && authorTarget == null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        ShortVideoFeedPager(
            items = items,
            initialIndex = activeQueue.initialIndex,
            feedActive = feedActive,
            bottomClearance = navBottom + 10.dp,
            cleanMode = cleanMode,
            onToggleCleanMode = { cleanMode = !cleanMode },
            onPageChanged = { pageIdx ->
                currentIdx = pageIdx
                val loader = activeQueue.loadMoreLoader
                if (loader != null && hasMore && !loadingMore && pageIdx >= items.size - 4) {
                    loadingMore = true
                    scope.launch {
                        runCatching { loader(cursor) }
                            .onSuccess { nextPage ->
                                val seen = items.mapTo(HashSet()) { it.uniqueKey }
                                val fresh = nextPage.items.filter { seen.add(it.uniqueKey) }
                                items = items + fresh
                                cursor = nextPage.cursor
                                hasMore = nextPage.hasMore && fresh.isNotEmpty()
                            }
                        loadingMore = false
                    }
                }
            },
            onOpenComments = { commentTarget = it },
            onOpenAuthor = { authorTarget = it },
            onOpenMore = { item, slot -> moreTarget = item to slot },
            onClickHashtag = { tag ->
                DouyinFeedCoordinator.closeSecondaryQueue()
                onSearchHashtag(tag)
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!cleanMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent),
                        ),
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable { DouyinFeedCoordinator.closeSecondaryQueue() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = activeQueue.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (items.size > 1) {
                    Text(
                        text = "${currentIdx + 1}/${items.size}${if (hasMore) "+" else ""}",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }

    commentTarget?.let { target ->
        DouyinCommentsSheet(
            item = target,
            onDismiss = { commentTarget = null },
        )
    }

    authorTarget?.let { author ->
        DouyinAuthorProfileSheet(
            initialAuthor = author,
            onDismiss = { authorTarget = null },
            onPlayAuthorQueue = { nextQueue ->
                authorTarget = null
                DouyinFeedCoordinator.openSecondaryQueue(nextQueue)
            },
        )
    }

    moreTarget?.let { (item, slot) ->
        DouyinMoreOptionsSheet(
            item = item,
            slot = slot,
            cleanMode = cleanMode,
            onToggleCleanMode = { cleanMode = !cleanMode },
            onDismiss = { moreTarget = null },
        )
    }
}
