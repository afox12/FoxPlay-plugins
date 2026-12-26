package com.github.tvbox.osc.mobile.ext.manga

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.ui.unit.Dp
import com.github.tvbox.osc.mobile.ext.manga.engine.JsMangaSourceSandbox
import com.github.tvbox.osc.mobile.ext.manga.engine.LegadoMangaSourceEngine
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import com.github.tvbox.osc.mobile.ext.manga.ui.MangaHomeScreen
import com.github.tvbox.osc.mobile.ext.manga.ui.MangaSourcesScreen
import com.github.tvbox.osc.mobile.ext.manga.ui.reader.MangaGlobalOverlay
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

object MangaPages {
    const val HOME = "manga.page.home"
    const val SOURCES = "manga.page.sources"
}

/**
 * 漫画扩展插件（可插拔按需加载）：
 * - 内置免配置漫库（包子漫库 18 分类无限滚动 + 咚漫官方全彩条漫榜）
 * - 兼容开源阅读（Legado 3.0）漫画/图片源 JSON（`bookSourceType == 2` 或漫画分组源）、自定义 JS 图源沙箱、Komga / Kavita / OPDS 私有漫库及 TVBox `[画]`/`[漫]` 爬虫源桥接
 * - 支持本地 `.cbz` / `.zip` / 图文 `.epub` 漫画归档一键导入（自然数字序防乱页 + 多话子目录识别）
 * - 提供条漫上下无缝跨章连读（提前预取 3 话 + 超长条漫 GPU 自动无损分片）、日漫右翻左 / 左右翻页双模高清阅读器与双指捏合缩放
 */
class PluginEntry : MobileExtension {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun register(registry: ExtensionRegistry) {
        registry.onAppStart { context ->
            MangaStore.init(context)
        }

        // 支持外部一键唤起导入图源：foxplay://manga/import-source?url=https://...
        registry.deepLink(
            DeepLinkHandler("manga") { uri ->
                if (uri.path == "/import-source" || uri.path == "/mangaSource") {
                    val targetUrl = (uri.getQueryParameter("url") ?: uri.getQueryParameter("src"))?.trim().orEmpty()
                    if (targetUrl.startsWith("http")) {
                        val appCtx = com.github.tvbox.osc.base.App.getInstance()
                        MangaStore.init(appCtx)
                        ioScope.launch {
                            runCatching {
                                val text = MangaHttp.get(targetUrl)
                                val parsed = LegadoMangaSourceEngine.parseImportedSources(text, importUrl = targetUrl)
                                if (parsed.isEmpty()) error("未解析到可用漫画图源")
                                val count = MangaStore.upsertSources(parsed)
                                parsed.filter { it.kind == MangaSourceKind.JS }.forEach {
                                    JsMangaSourceSandbox.invalidateSource(it.id)
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "已导入 $count 个漫画图源", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appCtx, "导入漫画图源失败：${err.message}", Toast.LENGTH_LONG).show()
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
            ExtensionPage(MangaPages.SOURCES) { onBack ->
                MangaSourcesScreen(onBack = onBack)
            },
        )

        registry.page(
            ExtensionPage(MangaPages.HOME) { _ ->
                val nav = LocalExtensionNavigator.current
                MangaHomeScreen(
                    bottomPadding = Dp(0f),
                    onOpenSources = { nav.openPage(MangaPages.SOURCES) },
                )
            },
        )

        registry.settingsEntry(
            SettingsEntry(
                id = "manga.settings",
                group = "内容源",
                title = "漫画与图源",
                icon = Icons.Rounded.CollectionsBookmark,
                iconColor = SettingsTint.Purple,
                order = 18,
                value = {
                    val shelfCount = MangaStore.bookshelf.value.size
                    val customCount = MangaStore.sources.value.count { it.enabled }
                    when {
                        shelfCount > 0 && customCount > 0 -> "$shelfCount 部收藏 · $customCount 个图源"
                        customCount > 0 -> "已启用 $customCount 个扩展图源"
                        shelfCount > 0 -> "漫架 $shelfCount 部收藏"
                        else -> "条漫连读 / 阅读图源 / Komga"
                    }
                },
                onClick = { navigator -> navigator.openPage(MangaPages.SOURCES) },
            ),
        )

        registry.navTab(
            NavTab(
                id = "manga.home",
                label = "漫画",
                icon = Icons.Outlined.CollectionsBookmark,
                activeIcon = Icons.Rounded.CollectionsBookmark,
                order = 38,
                visible = { MangaStore.showNavTab },
                openAtStartup = { MangaStore.openAtStartup },
            ) { bottomPadding ->
                val navigator = LocalExtensionNavigator.current
                MangaHomeScreen(
                    bottomPadding = bottomPadding,
                    onOpenSources = { navigator.openPage(MangaPages.SOURCES) },
                )
            },
        )

        registry.globalOverlay(
            GlobalOverlay(id = "manga.reader", order = 22) { overlayCtx ->
                val navigator = LocalExtensionNavigator.current
                MangaGlobalOverlay(
                    overlayCtx = overlayCtx,
                    onOpenSourcesPage = { navigator.openPage(MangaPages.SOURCES) },
                )
            },
        )
    }
}
