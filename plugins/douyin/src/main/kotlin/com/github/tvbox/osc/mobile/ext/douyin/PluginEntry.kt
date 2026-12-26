package com.github.tvbox.osc.mobile.ext.douyin

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import com.github.tvbox.osc.mobile.ext.douyin.engine.ShortVideoSourceImporter
import com.github.tvbox.osc.mobile.ext.douyin.model.SecondaryFeedQueue
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import com.github.tvbox.osc.mobile.ext.douyin.ui.DouyinGlobalOverlay
import com.github.tvbox.osc.mobile.ext.douyin.ui.DouyinHomeScreen
import com.github.tvbox.osc.mobile.ext.douyin.ui.DouyinSearchScreen
import com.github.tvbox.osc.mobile.ext.douyin.ui.DouyinSourcesScreen
import com.github.tvbox.osc.mobile.extension.DeepLinkHandler
import com.github.tvbox.osc.mobile.extension.ExtensionPage
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.GlobalOverlay
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.NavTab
import com.github.tvbox.osc.mobile.extension.SettingsEntry
import com.github.tvbox.osc.mobile.ui.settings.SettingsTint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object DouyinPages {
    const val HOME = "douyin.page.home"
    const val SEARCH = "douyin.page.search"
    const val SOURCES = "douyin.page.sources"
}

/**
 * 抖音刷视频扩展插件（可插拔按需加载，严格遵循壳源分离）：
 * - 纯净空壳引擎，APK 内置 0 第三方短视频站点域名
 * - 兼容外部导入 JS 短视频平台源（如抖音等）、声明式 JSON 短视频接口与 M3U/TXT 直链视频集
 * - 3 槽位前后双向静音首帧预加载 VerticalPager 刷视频引擎，支持图文笔记轮播 + 原声 BGM、双击红心粒子、长按倍速快进、清屏模式与横屏旋转
 * - 支持实时热搜榜、8 路并发流式搜索、分享口令直达、评论区与二级楼中楼展开、作者主页作品墙、无水印保存相册与内置网页扫码/Cookie 登录
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pendingSearchQuery by mutableStateOf("")

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            DouyinStore.init(context)
        }

        // 支持外部一键唤起导入短视频源或解析分享口令直达播放：
        // koreplay://douyin/import-source?url=https://...
        // koreplay://douyin/open-video?url=https://...
        registry.deepLink(
            DeepLinkHandler("douyin") { uri ->
                when (uri.path) {
                    "/import-source", "/videoSource" -> {
                        val targetUrl = (uri.getQueryParameter("url") ?: uri.getQueryParameter("src"))?.trim().orEmpty()
                        if (targetUrl.startsWith("http")) {
                            val appCtx = com.github.tvbox.osc.base.App.getInstance()
                            DouyinStore.init(appCtx)
                            ioScope.launch {
                                runCatching {
                                    val text = DouyinHttp.get(targetUrl)
                                    val parsed = ShortVideoSourceImporter.parseImportedSources(text, importUrl = targetUrl)
                                    if (parsed.isEmpty()) error("未解析到可用短视频源")
                                    val count = DouyinStore.upsertSources(parsed)
                                    parsed.forEach { DouyinFeedCoordinator.invalidateSourceCaches(it.id) }
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(appCtx, "已导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                                    }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(appCtx, "导入短视频源失败：${err.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            return@DeepLinkHandler true
                        }
                    }

                    "/open-video" -> {
                        val rawTarget = (uri.getQueryParameter("url") ?: uri.getQueryParameter("id"))?.trim().orEmpty()
                        val sourceHint = uri.getQueryParameter("source")?.trim().orEmpty()
                        if (rawTarget.isNotEmpty()) {
                            val appCtx = com.github.tvbox.osc.base.App.getInstance()
                            DouyinStore.init(appCtx)
                            ioScope.launch {
                                val resolved = DouyinFeedCoordinator.resolveSharedVideo(appCtx, rawTarget, sourceHint)
                                withContext(Dispatchers.Main) {
                                    if (resolved != null) {
                                        DouyinFeedCoordinator.openSecondaryQueue(
                                            SecondaryFeedQueue(
                                                title = "@${resolved.author.name}",
                                                items = listOf(resolved),
                                                initialIndex = 0,
                                            ),
                                        )
                                    } else {
                                        Toast.makeText(appCtx, "未能解析该短视频链接，请先导入对应视频源", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            return@DeepLinkHandler true
                        }
                    }
                }
                false
            },
        )

        registry.page(
            ExtensionPage(DouyinPages.SOURCES, wallpaper = false) { onBack ->
                DouyinSourcesScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(DouyinPages.SEARCH, wallpaper = false) { onBack ->
                val query = pendingSearchQuery
                DouyinSearchScreen(
                    initialQuery = query,
                    onBack = {
                        pendingSearchQuery = ""
                        onBack()
                    },
                )
            },
        )

        registry.page(
            ExtensionPage(DouyinPages.HOME, wallpaper = false) { _ ->
                val nav = LocalExtensionNavigator.current
                DouyinHomeScreen(
                    bottomPadding = Dp(0f),
                    onOpenSearch = { q ->
                        pendingSearchQuery = q
                        nav.openPage(DouyinPages.SEARCH)
                    },
                    onOpenSources = { nav.openPage(DouyinPages.SOURCES) },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "douyin.settings",
                group = "内容源",
                title = "抖音刷视频与视频源",
                icon = Icons.Rounded.SmartDisplay,
                iconColor = SettingsTint.Red,
                order = 19,
                value = {
                    val enabledCount = DouyinStore.sources.value.count { it.enabled }
                    val loggedCount = DouyinStore.accounts.value.values.count { it.isLoggedIn }
                    val likedCount = DouyinStore.likes.value.size
                    when {
                        enabledCount > 0 && loggedCount > 0 -> "$enabledCount 个视频源 · 已登录 $loggedCount"
                        enabledCount > 0 && likedCount > 0 -> "$enabledCount 个视频源 · $likedCount 赞"
                        enabledCount > 0 -> "已启用 $enabledCount 个短视频源"
                        else -> "上下滑刷视频 / 壳源分离"
                    }
                },
                onClick = { navigator -> navigator.openPage(DouyinPages.SOURCES) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "douyin.home",
                label = "抖音",
                icon = Icons.Outlined.SmartDisplay,
                activeIcon = Icons.Rounded.SmartDisplay,
                order = 34,
                visible = { DouyinStore.showNavTab },
                openAtStartup = { DouyinStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                DouyinHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenSearch = { q ->
                        pendingSearchQuery = q
                        navigator.openPage(DouyinPages.SEARCH)
                    },
                    onOpenSources = { navigator.openPage(DouyinPages.SOURCES) },
                )
            },
        )

        registry.globalOverlay(
            GlobalOverlay(id = "douyin.overlay", order = 26) { overlayCtx ->
                val navigator = LocalExtensionNavigator.current
                DouyinGlobalOverlay(
                    overlayCtx = overlayCtx,
                    onSearchHashtag = { tag ->
                        pendingSearchQuery = tag
                        navigator.openPage(DouyinPages.SEARCH)
                    },
                )
            },
        )
    }
}
