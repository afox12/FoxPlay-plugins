package com.github.tvbox.osc.mobile.ext.music

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlayerController
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import com.github.tvbox.osc.mobile.ext.music.source.JsMusicSourceSandbox
import com.github.tvbox.osc.mobile.ext.music.source.JsonMusicSourceEngine
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.github.tvbox.osc.mobile.ext.music.ui.MusicAccountScreen
import com.github.tvbox.osc.mobile.ext.music.ui.MusicHomeScreen
import com.github.tvbox.osc.mobile.ext.music.ui.MusicSourcesScreen
import com.github.tvbox.osc.mobile.ext.music.ui.player.MusicGlobalOverlay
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

object MusicPages {
    const val HOME = "music.page.home"
    const val ACCOUNTS = "music.page.accounts"
    const val SOURCES = "music.page.sources"
}

/**
 * 音乐扩展插件（可插拔按需加载）：
 * - 支持网易云音乐、QQ 音乐官方账号登录（内置官方网页自动捕获 Cookie、扫码登录、Cookie 导入及可选自建 API 网关）
 * - 支持 Navidrome / Subsonic 私有云音乐库
 * - 支持导入第三方 JS / JSON 自定义音源脚本（兼容 MusicFree 与 LX Music 协议），无版权/VIP自动换源兜底
 * - 提供全局悬浮迷你播放条、双语滚动歌词全屏播放器与系统通知栏/锁屏后台播放控制
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            MusicPlayerController.init(context)
        }

        // 支持外部一键唤起导入音源：koreplay://music/import-source?url=https://...
        registry.deepLink(
            DeepLinkHandler("music") { uri ->
                if (uri.path == "/import-source") {
                    val targetUrl = uri.getQueryParameter("url")?.trim().orEmpty()
                    if (targetUrl.startsWith("http")) {
                        val appCtx = com.github.tvbox.osc.base.App.getInstance()
                        ioScope.launch {
                            runCatching {
                                val text = MusicHttp.get(targetUrl)
                                val parsed = JsonMusicSourceEngine.parseImportedSource(text, importUrl = targetUrl)
                                MusicStore.upsertCustomSource(parsed)
                                JsMusicSourceSandbox.invalidateSource(parsed.id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "已导入音乐源：${parsed.name}", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "导入音乐源失败：${err.message}", Toast.LENGTH_LONG).show()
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
            ExtensionPage(MusicPages.ACCOUNTS) { onBack ->
                MusicAccountScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(MusicPages.SOURCES) { onBack ->
                val nav = LocalExtensionNavigator.current
                MusicSourcesScreen(
                    onBack = onBack,
                    onOpenAccounts = { nav.openPage(MusicPages.ACCOUNTS) },
                )
            },
        )

        registry.page(
            ExtensionPage(MusicPages.HOME) { _ ->
                val nav = LocalExtensionNavigator.current
                MusicHomeScreen(
                    bottomPadding = androidx.compose.ui.unit.Dp(0f),
                    onOpenAccounts = { nav.openPage(MusicPages.ACCOUNTS) },
                    onOpenSources = { nav.openPage(MusicPages.SOURCES) },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "music.settings",
                group = "内容源",
                title = "音乐与音源",
                icon = Icons.Rounded.LibraryMusic,
                iconColor = SettingsTint.Pink,
                order = 15,
                value = {
                    val logged = MusicStore.accounts.value.values.count { it.isLoggedIn }
                    val customCount = MusicStore.customSources.value.count { it.enabled }
                    when {
                        logged > 0 && customCount > 0 -> "$logged 个账号 · $customCount 个扩展源"
                        logged > 0 -> "已登录 $logged 个账号"
                        customCount > 0 -> "$customCount 个扩展音源"
                        else -> "官方登录 / JS音源"
                    }
                },
                onClick = { navigator -> navigator.openPage(MusicPages.SOURCES) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "music.home",
                label = "音乐",
                icon = Icons.Outlined.MusicNote,
                activeIcon = Icons.Rounded.MusicNote,
                order = 35,
                visible = { MusicStore.showNavTab },
                openAtStartup = { MusicStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                MusicHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenAccounts = { navigator.openPage(MusicPages.ACCOUNTS) },
                    onOpenSources = { navigator.openPage(MusicPages.SOURCES) },
                )
            },
        )

        registry.globalOverlay(
            GlobalOverlay(id = "music.miniplayer", order = 10) { ctx ->
                MusicGlobalOverlay(ctx)
            },
        )
    }
}
