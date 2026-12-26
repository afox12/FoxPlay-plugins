package com.github.tvbox.osc.mobile.ext.livecast

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.ui.unit.Dp
import com.github.tvbox.osc.mobile.ext.livecast.engine.LiveSourceImporter
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSourceCoordinator
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import com.github.tvbox.osc.mobile.ext.livecast.ui.LiveCastHomeScreen
import com.github.tvbox.osc.mobile.ext.livecast.ui.LiveCastSourcesScreen
import com.github.tvbox.osc.mobile.ext.livecast.ui.player.LiveCastGlobalOverlay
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

object LiveCastPages {
    const val HOME = "livecast.page.home"
    const val SOURCES = "livecast.page.sources"
}

/**
 * 聚合直播扩展插件（可插拔按需加载，严格遵循壳源分离）：
 * - 纯净空壳引擎，零硬编码第三方直播平台接口
 * - 统一兼容 JS 直播平台插件（如虎牙、斗鱼、哔哩哔哩、抖音、网易CC、YY、Twitch 等任意平台扩展）、JSON 声明式直播接口与 M3U/TXT 直链订阅
 * - 支持多平台并发流式检索、二级分区浏览、关注主播并发开播状态监控、平台账号 Cookie 原画凭证管理
 * - 复用宿主 Media3 / IJK / MPV 多播放内核与 FrameDanmakuView 逐帧实时弹幕引擎，支持多清晰度多 CDN 秒切、断流自愈、系统画中画与应用内可拖拽悬浮小窗
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            LiveCastStore.init(context)
        }

        // 支持外部一键唤起导入平台源或直达直播间：
        // foxplay://livecast/import-source?url=https://...
        // foxplay://livecast/open-room?platform=huya&room=12345
        registry.deepLink(
            DeepLinkHandler("livecast") { uri ->
                when (uri.path) {
                    "/import-source", "/liveSource" -> {
                        val targetUrl = (uri.getQueryParameter("url") ?: uri.getQueryParameter("src"))?.trim().orEmpty()
                        if (targetUrl.startsWith("http")) {
                            val appCtx = com.github.tvbox.osc.base.App.getInstance()
                            LiveCastStore.init(appCtx)
                            ioScope.launch {
                                runCatching {
                                    val text = LiveCastHttp.get(targetUrl)
                                    val parsed = LiveSourceImporter.parseImportedSources(text, importUrl = targetUrl)
                                    if (parsed.isEmpty()) error("未解析到可用直播平台源")
                                    val count = LiveCastStore.upsertSources(parsed)
                                    parsed.forEach { LiveSourceCoordinator.invalidateSourceCaches(it.id) }
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(appCtx, "已导入 $count 个直播平台源", Toast.LENGTH_SHORT).show()
                                    }
                                }.onFailure { err ->
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(appCtx, "导入直播源失败：${err.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            return@DeepLinkHandler true
                        }
                    }

                    "/open-room" -> {
                        val platformId = uri.getQueryParameter("platform")?.trim().orEmpty()
                        val roomId = uri.getQueryParameter("room")?.trim().orEmpty()
                        if (platformId.isNotEmpty() && roomId.isNotEmpty()) {
                            val appCtx = com.github.tvbox.osc.base.App.getInstance()
                            LiveCastStore.init(appCtx)
                            val src = LiveCastStore.sourceOf(platformId)
                            LiveCastStore.openRoom(
                                LiveRoomItem(
                                    sourceId = platformId,
                                    sourceName = src?.name ?: platformId,
                                    roomId = roomId,
                                    title = uri.getQueryParameter("title")?.ifBlank { null } ?: "直播间 $roomId",
                                ),
                            )
                            return@DeepLinkHandler true
                        }
                    }
                }
                false
            },
        )

        registry.page(
            ExtensionPage(LiveCastPages.SOURCES) { onBack ->
                LiveCastSourcesScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(LiveCastPages.HOME) { _ ->
                val nav = LocalExtensionNavigator.current
                LiveCastHomeScreen(
                    bottomPadding = Dp(0f),
                    onOpenSources = { nav.openPage(LiveCastPages.SOURCES) },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "livecast.settings",
                group = "内容源",
                title = "聚合直播与平台源",
                icon = Icons.Rounded.Sensors,
                iconColor = SettingsTint.Cyan,
                order = 16,
                value = {
                    val followCount = LiveCastStore.follows.value.size
                    val sourceCount = LiveCastStore.sources.value.count { it.enabled }
                    when {
                        followCount > 0 && sourceCount > 0 -> "$followCount 位关注 · $sourceCount 个平台"
                        sourceCount > 0 -> "已启用 $sourceCount 个直播平台"
                        followCount > 0 -> "已关注 $followCount 位主播"
                        else -> "多平台直播 / 实时弹幕"
                    }
                },
                onClick = { navigator -> navigator.openPage(LiveCastPages.SOURCES) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "livecast.home",
                label = "直播",
                icon = Icons.Outlined.Sensors,
                activeIcon = Icons.Rounded.Sensors,
                order = 32,
                visible = { LiveCastStore.showNavTab },
                openAtStartup = { LiveCastStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                LiveCastHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenSources = { navigator.openPage(LiveCastPages.SOURCES) },
                )
            },
        )

        registry.globalOverlay(
            GlobalOverlay(id = "livecast.player", order = 24) { overlayCtx ->
                LiveCastGlobalOverlay(overlayCtx = overlayCtx)
            },
        )
    }
}
