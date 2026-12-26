package com.github.tvbox.osc.mobile.ext.emby

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.ui.unit.Dp
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbyPlaybackTracker
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbySpiderRegistry
import com.github.tvbox.osc.mobile.ext.emby.model.MediaServerKind
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import com.github.tvbox.osc.mobile.ext.emby.ui.EmbyHomeScreen
import com.github.tvbox.osc.mobile.ext.emby.ui.EmbyServersScreen
import com.github.tvbox.osc.mobile.extension.DeepLinkHandler
import com.github.tvbox.osc.mobile.extension.ExtensionPage
import com.github.tvbox.osc.mobile.extension.ExtensionRegistry
import com.github.tvbox.osc.mobile.extension.LocalExtensionNavigator
import com.github.tvbox.osc.mobile.extension.MobileExtension
import com.github.tvbox.osc.mobile.extension.NavTab
import com.github.tvbox.osc.mobile.extension.PlaySourcePreference
import com.github.tvbox.osc.mobile.extension.SettingsEntry
import com.github.tvbox.osc.mobile.ui.settings.SettingsTint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object EmbyPages {
    const val HOME = "emby.page.home"
    const val SERVERS = "emby.page.servers"
}

/**
 * Emby / Jellyfin 私有媒体库扩展插件（可插拔按需加载）：
 * - 同时支持 Emby 4.x 与 Jellyfin 10.8~10.10+（自动识别子路径、账号密码登录、Jellyfin Quick Connect 6 位码授权、API Key 登录）
 * - 支持多服务器无缝切换、继续观看 / 接下来 / 最新入库聚合仪表盘、流派与观看状态筛选、分季选集与真实音视频/HDR规格展示
 * - 复用宿主 Media3 / IJK 旗舰视频播放内核（原画直连、STRM 302 直链、HLS 实时转码、外挂 ASS/SRT 字幕、弹幕自动匹配、进度双向同步）
 * - 可选挂载至宿主首页站源、全局多源聚合搜索以及 TMDB 优先播放源
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            EmbyStore.init(context)
        }

        // 支持外部一键唤起导入服务器：
        // koreplay://emby/add-server?url=https://...&username=...&password=... (或 &token=...)
        registry.deepLink(
            DeepLinkHandler("emby") { uri ->
                if (uri.path == "/add-server") {
                    val serverUrl = uri.getQueryParameter("url")?.trim().orEmpty()
                    val username = uri.getQueryParameter("username")?.trim().orEmpty()
                    val password = uri.getQueryParameter("password").orEmpty()
                    val token = uri.getQueryParameter("token")?.trim().orEmpty()
                    val nameHint = uri.getQueryParameter("name")?.trim().orEmpty()
                    val kindHint = uri.getQueryParameter("kind")?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { MediaServerKind.fromName(it) }

                    if (serverUrl.isNotEmpty() && (username.isNotEmpty() || token.isNotEmpty())) {
                        val appCtx = com.github.tvbox.osc.base.App.getInstance()
                        EmbyStore.init(appCtx)
                        ioScope.launch {
                            runCatching {
                                val authed = if (token.isNotEmpty()) {
                                    EmbyApiClient.authenticateWithApiKey(
                                        rawUrl = serverUrl,
                                        apiKey = token,
                                        preferredUsernameOrId = username,
                                        preferredKind = kindHint,
                                    )
                                } else {
                                    EmbyApiClient.authenticateByName(
                                        baseUrl = serverUrl,
                                        username = username,
                                        password = password,
                                        preferredKind = kindHint,
                                    )
                                }
                                val finalAccount = if (nameHint.isNotEmpty()) authed.copy(name = nameHint) else authed
                                EmbyStore.upsertServer(finalAccount, makeActive = true)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        appCtx,
                                        "已连接 ${finalAccount.kind.label}：${finalAccount.displayName}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }.onFailure { err ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        appCtx,
                                        "导入媒体服务器失败：${err.message}",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                        return@DeepLinkHandler true
                    }
                }
                false
            },
        )

        registry.page(
            ExtensionPage(EmbyPages.SERVERS) { onBack ->
                EmbyServersScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(EmbyPages.HOME) { _ ->
                val nav = LocalExtensionNavigator.current
                EmbyHomeScreen(
                    bottomPadding = Dp(0f),
                    onOpenServers = { nav.openPage(EmbyPages.SERVERS) },
                    onPlayVod = { sourceKey, vodId, title, posterUrl, playFlag, episodeIndex ->
                        nav.openVodEpisode(
                            sourceKey = sourceKey,
                            vodId = vodId,
                            name = title,
                            pic = posterUrl,
                            playFlag = playFlag,
                            episodeIndex = episodeIndex,
                            autoplay = true,
                        )
                    },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "emby.settings",
                group = "内容源",
                title = "Emby / Jellyfin",
                icon = Icons.Rounded.VideoLibrary,
                iconColor = SettingsTint.Teal,
                order = 16,
                value = {
                    val authed = EmbyStore.servers.value.filter { it.enabled && it.isAuthenticated }
                    val active = EmbyStore.activeServer()
                    when {
                        authed.size > 1 && active != null -> "${active.displayName} 等 ${authed.size} 台"
                        active != null -> "${active.kind.label} · ${active.displayName}"
                        else -> "连接私有媒体库"
                    }
                },
                onClick = { navigator -> navigator.openPage(EmbyPages.SERVERS) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "emby.home",
                label = "媒体库",
                icon = Icons.Outlined.VideoLibrary,
                activeIcon = Icons.Rounded.VideoLibrary,
                order = 32,
                visible = { EmbyStore.showNavTab },
                openAtStartup = { EmbyStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                EmbyHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenServers = { navigator.openPage(EmbyPages.SERVERS) },
                    onPlayVod = { sourceKey, vodId, title, posterUrl, playFlag, episodeIndex ->
                        navigator.openVodEpisode(
                            sourceKey = sourceKey,
                            vodId = vodId,
                            name = title,
                            pic = posterUrl,
                            playFlag = playFlag,
                            episodeIndex = episodeIndex,
                            autoplay = true,
                        )
                    },
                )
            },
        )

        // 将已登录的 Emby / Jellyfin 服务器注册为动态站源，同时服务于扩展内全功能播放器起播与可选的全局搜索/首页切源
        registry.vodSources {
            EmbySpiderRegistry.buildExtensionVodSources()
        }

        // 可选作为 TMDB 详情页无绑定站源时的优先播放源
        registry.playSource {
            if (!EmbyStore.prefs.value.preferGlobalPlaySource) return@playSource null
            val active = EmbyStore.activeServer() ?: return@playSource null
            PlaySourcePreference(
                sourceKey = active.sourceKey,
                sourceName = "[${active.kind.label}] ${active.displayName}",
            )
        }

        // 实时同步宿主播放器观看进度与完播状态回 Emby / Jellyfin 服务端
        registry.playbackListener(EmbyPlaybackTracker)
    }
}
