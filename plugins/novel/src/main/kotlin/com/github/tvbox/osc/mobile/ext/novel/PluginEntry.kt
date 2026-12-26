package com.github.tvbox.osc.mobile.ext.novel

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.ui.unit.Dp
import com.github.tvbox.osc.mobile.ext.novel.engine.JsNovelSourceSandbox
import com.github.tvbox.osc.mobile.ext.novel.engine.LegadoBookSourceEngine
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ext.novel.tts.NovelTtsController
import com.github.tvbox.osc.mobile.ext.novel.ui.NovelHomeScreen
import com.github.tvbox.osc.mobile.ext.novel.ui.NovelSourcesScreen
import com.github.tvbox.osc.mobile.ext.novel.ui.reader.NovelGlobalOverlay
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

object NovelPages {
    const val HOME = "novel.page.home"
    const val SOURCES = "novel.page.sources"
}

/**
 * 小说扩展插件（可插拔按需加载）：
 * - 兼容开源阅读（Legado 3.0）JSON 书源（支持单源与合集批量导入）、自定义 JS 书源沙箱、OPDS 1.2 私有书库及 TVBox `[书]` 站源桥接
 * - 支持本地 `.txt`（全编码自动识别 + 智能分章）与 `.epub`（封面/目录/正文完整解析）导入
 * - 内置热门书城实时榜单/检索与传世经典离线文库，支持多源并发搜索与跨源章节自动对齐换源
 * - 提供覆盖/左右滑动/上下滚动/极速翻页、六维无极排版与 HSV 全彩谱纸张工作台，以及对接系统媒体通知栏的后台 TTS 听书
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            NovelStore.init(context)
            NovelTtsController.init(context)
        }

        // 支持外部一键唤起导入书源：foxplay://novel/import-source?url=https://...
        registry.deepLink(
            DeepLinkHandler("novel") { uri ->
                if (uri.path == "/import-source" || uri.path == "/bookSource") {
                    val targetUrl = (uri.getQueryParameter("url") ?: uri.getQueryParameter("src"))?.trim().orEmpty()
                    if (targetUrl.startsWith("http")) {
                        val appCtx = com.github.tvbox.osc.base.App.getInstance()
                        NovelStore.init(appCtx)
                        ioScope.launch {
                            runCatching {
                                val text = NovelHttp.get(targetUrl)
                                val parsed = LegadoBookSourceEngine.parseImportedSources(text, importUrl = targetUrl)
                                if (parsed.isEmpty()) error("未解析到可用小说书源")
                                val count = NovelStore.upsertSources(parsed)
                                parsed.filter { it.kind == NovelSourceKind.JS }.forEach {
                                    JsNovelSourceSandbox.invalidateSource(it.id)
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "已导入 $count 个小说书源", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "导入小说书源失败：${err.message}", Toast.LENGTH_LONG).show()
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
            ExtensionPage(NovelPages.SOURCES) { onBack ->
                NovelSourcesScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(NovelPages.HOME) { _ ->
                val nav = LocalExtensionNavigator.current
                NovelHomeScreen(
                    bottomPadding = Dp(0f),
                    onOpenSources = { nav.openPage(NovelPages.SOURCES) },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "novel.settings",
                group = "内容源",
                title = "小说与书源",
                icon = Icons.Rounded.MenuBook,
                iconColor = SettingsTint.Amber,
                order = 17,
                value = {
                    val shelfCount = NovelStore.bookshelf.value.size
                    val customCount = NovelStore.sources.value.count { it.enabled }
                    when {
                        shelfCount > 0 && customCount > 0 -> "$shelfCount 本藏书 · $customCount 个书源"
                        customCount > 0 -> "已启用 $customCount 个扩展书源"
                        shelfCount > 0 -> "书架 $shelfCount 本藏书"
                        else -> "阅读3.0书源 / TXT·EPUB"
                    }
                },
                onClick = { navigator -> navigator.openPage(NovelPages.SOURCES) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "novel.home",
                label = "小说",
                icon = Icons.Outlined.AutoStories,
                activeIcon = Icons.Rounded.AutoStories,
                order = 37,
                visible = { NovelStore.showNavTab },
                openAtStartup = { NovelStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                NovelHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenSources = { navigator.openPage(NovelPages.SOURCES) },
                )
            },
        )

        registry.globalOverlay(
            GlobalOverlay(id = "novel.reader_and_tts", order = 20) { overlayCtx ->
                val navigator = LocalExtensionNavigator.current
                NovelGlobalOverlay(
                    overlayCtx = overlayCtx,
                    onOpenSourcesPage = { navigator.openPage(NovelPages.SOURCES) },
                )
            },
        )
    }
}
