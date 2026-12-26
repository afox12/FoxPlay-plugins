package com.github.tvbox.osc.mobile.ext.livecast.ui

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.livecast.engine.LiveSourceImporter
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformAccount
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSourceKind
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import com.github.tvbox.osc.mobile.ext.livecast.player.LiveCastScaleOptions
import com.github.tvbox.osc.mobile.ext.livecast.player.availableDecoderChoices
import com.github.tvbox.osc.mobile.ext.livecast.provider.LiveSourceCoordinator
import com.github.tvbox.osc.mobile.ext.livecast.store.LiveCastStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptivePage
import com.github.tvbox.osc.mobile.ui.settings.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SourceHealthFilter(val label: String) {
    ALL("全部"),
    ENABLED("已启用"),
    HEALTHY("健康"),
    UNHEALTHY("异常"),
}

/**
 * 聚合直播平台源、账号 Cookie 与播放偏好管理页：
 * - 支持一键导入 JS 平台插件合集 / JSON 直播源 / M3U 直链订阅，以及可视化新建/编辑插件源码与导出备份
 * - 8 路高并发健康检测（实时延迟、边检边屏蔽异常源、一键关闭异常、一键开启健康、一键清理失效）
 * - 通用平台账号 Cookie 登录弹层（支持下拉手势直接关闭，兼具官方网页自动捕获 Cookie 与手动粘贴 Cookie）
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LiveCastSourcesScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    val sources by LiveCastStore.sources.collectAsStateWithLifecycle()
    val accounts by LiveCastStore.accounts.collectAsStateWithLifecycle()
    val playerConfig by LiveCastStore.playerConfig.collectAsStateWithLifecycle()
    val healthProgress by LiveSourceCoordinator.healthProgress.collectAsStateWithLifecycle()

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var healthFilter by rememberSaveable { mutableStateOf(SourceHealthFilter.ALL) }
    var autoDisableBad by rememberSaveable { mutableStateOf(LiveCastStore.autoShieldBadSources) }
    var showNavTabState by remember { mutableStateOf(LiveCastStore.showNavTab) }
    var openAtStartupState by remember { mutableStateOf(LiveCastStore.openAtStartup) }

    var showUrlImportDialog by remember { mutableStateOf(false) }
    var editingSource by remember { mutableStateOf<LivePlatformSource?>(null) }
    var loginTargetSource by remember { mutableStateOf<LivePlatformSource?>(null) }

    suspend fun importRawText(raw: String, originUrl: String = ""): Int = withContext(Dispatchers.IO) {
        val parsed = LiveSourceImporter.parseImportedSources(raw, importUrl = originUrl)
        if (parsed.isEmpty()) error("未识别出可用直播平台源（支持 JSON合集 / JS脚本 / M3U订阅）")
        val count = LiveCastStore.upsertSources(parsed)
        parsed.forEach { LiveSourceCoordinator.invalidateSourceCaches(it.id) }
        count
    }

    val importFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val count = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("读取文件失败")
                        importRawText(LiveCastHttp.decodeBytes(bytes))
                    }
                    Toast.makeText(context, "已导入 $count 个直播平台源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val exportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val json = withContext(Dispatchers.IO) { LiveCastStore.exportSourcesJson() }
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                    Toast.makeText(context, "已导出 ${sources.size} 个直播平台源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导出失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val filteredSources = remember(sources, healthFilter) {
        sources.filter { s ->
            when (healthFilter) {
                SourceHealthFilter.ALL -> true
                SourceHealthFilter.ENABLED -> s.enabled
                SourceHealthFilter.HEALTHY -> s.lastCheckOk == true
                SourceHealthFilter.UNHEALTHY -> s.lastCheckOk == false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .adaptivePage()
            .navigationBarsPadding(),
    ) {
        SettingsTopBar(
            title = "聚合直播与平台源",
            onBack = onBack,
        )

        // Top Segmented Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(CircleShape)
                .background(scheme.onSurface.copy(alpha = 0.06f))
                .padding(3.dp),
        ) {
            listOf("平台源 (${sources.size})", "播放与偏好").forEachIndexed { idx, label ->
                val selected = subTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (selected) scheme.primary else Color.Transparent)
                        .clickable { subTab = idx }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (subTab == 0) {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                // Action Toolbar Card
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.surfaceContainerLow)
                            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CompactActionChip(
                                icon = Icons.Rounded.Link,
                                label = "链接导入",
                                onClick = { showUrlImportDialog = true },
                            )
                            CompactActionChip(
                                icon = Icons.Rounded.ContentPaste,
                                label = "剪贴板",
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                    if (clip.isEmpty()) {
                                        Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                                        return@CompactActionChip
                                    }
                                    scope.launch {
                                        runCatching {
                                            val raw = if (clip.startsWith("http://") || clip.startsWith("https://")) {
                                                withContext(Dispatchers.IO) { LiveCastHttp.get(clip) }
                                            } else {
                                                clip
                                            }
                                            val c = importRawText(raw, originUrl = if (clip.startsWith("http")) clip else "")
                                            Toast.makeText(context, "已导入 $c 个直播源", Toast.LENGTH_SHORT).show()
                                        }.onFailure { err ->
                                            Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                            )
                            CompactActionChip(
                                icon = Icons.Rounded.FileUpload,
                                label = "本地文件",
                                onClick = { importFileLauncher.launch(arrayOf("*/*")) },
                            )
                            CompactActionChip(
                                icon = Icons.Rounded.Add,
                                label = "编写插件",
                                onClick = {
                                    editingSource = LivePlatformSource(
                                        id = "",
                                        name = "",
                                        kind = LiveSourceKind.JS,
                                        scriptOrConfig = JS_TEMPLATE_EXAMPLE,
                                    )
                                },
                            )
                            if (sources.isNotEmpty()) {
                                CompactActionChip(
                                    icon = Icons.Rounded.FileDownload,
                                    label = "导出备份",
                                    onClick = { exportFileLauncher.launch("foxplay_live_platforms.json") },
                                )
                            }
                        }

                        // Health Check Bar
                        if (sources.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable {
                                        autoDisableBad = !autoDisableBad
                                        LiveCastStore.autoShieldBadSources = autoDisableBad
                                    },
                                ) {
                                    Checkbox(
                                        checked = autoDisableBad,
                                        onCheckedChange = {
                                            autoDisableBad = it
                                            LiveCastStore.autoShieldBadSources = it
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("检测异常自动关闭", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                                }

                                CompactActionChip(
                                    icon = if (healthProgress.running) Icons.Rounded.StopCircle else Icons.Rounded.NetworkCheck,
                                    label = if (healthProgress.running) "停止检测" else "并发测速校验",
                                    highlight = true,
                                    onClick = {
                                        if (healthProgress.running) {
                                            LiveSourceCoordinator.stopSourcesHealthCheck()
                                        } else {
                                            LiveSourceCoordinator.startSourcesHealthCheck(context, autoDisableBad)
                                        }
                                    },
                                )
                            }

                            if (healthProgress.running || healthProgress.checkedCount > 0) {
                                if (healthProgress.running) {
                                    LinearProgressIndicator(
                                        progress = {
                                            if (healthProgress.totalCount > 0) {
                                                healthProgress.checkedCount.toFloat() / healthProgress.totalCount
                                            } else {
                                                0f
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "进度 ${healthProgress.checkedCount}/${healthProgress.totalCount} · 健康 ${healthProgress.healthyCount} · 异常 ${healthProgress.failedCount}",
                                        fontSize = 11.5.sp,
                                        color = scheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = "关闭异常",
                                            fontSize = 11.5.sp,
                                            color = scheme.primary,
                                            modifier = Modifier.clickable {
                                                val n = LiveCastStore.disableUnhealthySources()
                                                Toast.makeText(context, "已关闭 $n 个异常源", Toast.LENGTH_SHORT).show()
                                            },
                                        )
                                        Text(
                                            text = "清理失效",
                                            fontSize = 11.5.sp,
                                            color = scheme.error,
                                            modifier = Modifier.clickable {
                                                val n = LiveCastStore.deleteUnhealthySources()
                                                Toast.makeText(context, "已移除 $n 个失效源", Toast.LENGTH_SHORT).show()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Filter Pills
                if (sources.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            SourceHealthFilter.entries.forEach { f ->
                                LiveFilterPill(
                                    label = f.label,
                                    selected = healthFilter == f,
                                    onClick = { healthFilter = f },
                                )
                            }
                        }
                    }
                }

                if (filteredSources.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (sources.isEmpty()) "暂未导入任何直播平台源" else "当前筛选下无匹配源",
                                fontSize = 13.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(filteredSources, key = { it.id }) { src ->
                        val acc = accounts[src.id]
                        PlatformSourceItemCard(
                            source = src,
                            isLoggedIn = acc?.isLoggedIn == true,
                            onToggleEnabled = { enabled -> LiveCastStore.setSourceEnabled(src.id, enabled) },
                            onBoostPriority = { LiveCastStore.bumpSourcePriority(src.id, 10) },
                            onOpenLogin = { loginTargetSource = src },
                            onEdit = { editingSource = src },
                            onDelete = {
                                LiveCastStore.deleteSource(src.id)
                                LiveSourceCoordinator.invalidateSourceCaches(src.id)
                            },
                        )
                    }
                }
            }
        } else {
            // Preferences Tab
            val decoders = remember { availableDecoderChoices() }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PreferenceCardSection(title = "导航入口") {
                    PrefSwitchItem(
                        title = "在底部/侧边导航显示「直播」入口",
                        subtitle = "关闭后仍可从设置页打开（重启界面生效）",
                        checked = showNavTabState,
                        onCheckedChange = {
                            showNavTabState = it
                            LiveCastStore.showNavTab = it
                        },
                    )
                    PrefSwitchItem(
                        title = "启动软件时直接进入聚合直播",
                        subtitle = "需同时开启导航栏入口",
                        checked = openAtStartupState,
                        onCheckedChange = {
                            openAtStartupState = it
                            LiveCastStore.openAtStartup = it
                        },
                    )
                }

                PreferenceCardSection(title = "默认画面与播放内核") {
                    Text("默认画面比例", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        LiveCastScaleOptions.forEach { (mode, label) ->
                            LiveFilterPill(
                                label = label,
                                selected = playerConfig.scaleMode == mode,
                                onClick = { LiveCastStore.updatePlayerConfig { it.copy(scaleMode = mode) } },
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text("默认解码内核", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        decoders.forEach { d ->
                            LiveFilterPill(
                                label = d.label,
                                selected = playerConfig.decoderMode == d.mode,
                                onClick = { LiveCastStore.updatePlayerConfig { it.copy(decoderMode = d.mode) } },
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    PrefSwitchItem(
                        title = "默认开启实时弹幕",
                        subtitle = "样式与自定义字体同步宿主全局弹幕外观配置",
                        checked = playerConfig.danmakuEnabled,
                        onCheckedChange = { v -> LiveCastStore.updatePlayerConfig { it.copy(danmakuEnabled = v) } },
                    )
                    PrefSwitchItem(
                        title = "卡顿或断流自动切换备用 CDN 线路",
                        subtitle = "单条线路超时 ${playerConfig.stallTimeoutSec}s 自动无感重连",
                        checked = playerConfig.autoSwitchLineOnStall,
                        onCheckedChange = { v -> LiveCastStore.updatePlayerConfig { it.copy(autoSwitchLineOnStall = v) } },
                    )
                    PrefSwitchItem(
                        title = "退至后台继续播放直播音频",
                        subtitle = "适合电台或赛事听播",
                        checked = playerConfig.backgroundAudioPlay,
                        onCheckedChange = { v -> LiveCastStore.updatePlayerConfig { it.copy(backgroundAudioPlay = v) } },
                    )
                    PrefSwitchItem(
                        title = "返回键自动转为应用内悬浮小窗",
                        subtitle = "边看直播边浏览其他平台或页面",
                        checked = playerConfig.autoMiniWindowOnBack,
                        onCheckedChange = { v -> LiveCastStore.updatePlayerConfig { it.copy(autoMiniWindowOnBack = v) } },
                    )
                }
            }
        }
    }

    // URL Import Dialog
    if (showUrlImportDialog) {
        var urlText by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) showUrlImportDialog = false },
            title = { Text("链接导入直播源") },
            text = {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it.trim() },
                    label = { Text("JSON / JS / M3U 在线链接") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && urlText.startsWith("http"),
                    onClick = {
                        busy = true
                        scope.launch {
                            runCatching {
                                val raw = withContext(Dispatchers.IO) { LiveCastHttp.get(urlText) }
                                val c = importRawText(raw, originUrl = urlText)
                                Toast.makeText(context, "已导入 $c 个直播平台源", Toast.LENGTH_SHORT).show()
                                showUrlImportDialog = false
                            }.onFailure { err ->
                                Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                            busy = false
                        }
                    },
                ) {
                    Text(if (busy) "导入中…" else "导入")
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showUrlImportDialog = false }) { Text("取消") }
            },
        )
    }

    // Source Script / Config Editor Sheet (swipe-down dismissible!)
    editingSource?.let { draft ->
        ModalBottomSheet(
            onDismissRequest = { editingSource = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            SourceEditorSheetContent(
                initial = draft,
                onDismiss = { editingSource = null },
                onSave = { saved ->
                    LiveCastStore.upsertSources(listOf(saved))
                    LiveSourceCoordinator.invalidateSourceCaches(saved.id)
                    editingSource = null
                    Toast.makeText(context, "已保存平台源：${saved.name}", Toast.LENGTH_SHORT).show()
                },
            )
        }
    }

    // Platform Account / Cookie Login Bottom Sheet (swipe-down dismissible!)
    loginTargetSource?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { loginTargetSource = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            PlatformAccountLoginSheet(
                source = target,
                currentAccount = accounts[target.id] ?: LivePlatformAccount(sourceId = target.id),
                onSaveCookie = { cookie ->
                    LiveCastStore.saveAccount(LivePlatformAccount(sourceId = target.id, cookie = cookie))
                    LiveSourceCoordinator.invalidateSourceCaches(target.id)
                    loginTargetSource = null
                    Toast.makeText(context, "已保存 ${target.name} 登录凭证", Toast.LENGTH_SHORT).show()
                },
                onClearCookie = {
                    LiveCastStore.clearAccount(target.id)
                    LiveSourceCoordinator.invalidateSourceCaches(target.id)
                    loginTargetSource = null
                    Toast.makeText(context, "已退出 ${target.name} 账号", Toast.LENGTH_SHORT).show()
                },
            )
        }
    }
}

@Composable
private fun PlatformSourceItemCard(
    source: LivePlatformSource,
    isLoggedIn: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onBoostPriority: () -> Unit,
    onOpenLogin: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = parsePlatformAccentColor(source.badgeColorHex, source.id)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.3f), RoundedCornerShape(13.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = source.name,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (source.lastCheckOk != null) {
                val ok = source.lastCheckOk
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (ok) Color(0x2210B981) else Color(0x22EF4444))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (ok) "${source.lastLatencyMs}ms" else "异常",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (ok) Color(0xFF10B981) else Color(0xFFEF4444),
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            Switch(
                checked = source.enabled,
                onCheckedChange = onToggleEnabled,
            )
        }

        val subtitle = buildList {
            add(source.kind.label)
            add("v${source.version}")
            if (source.group.isNotBlank()) add(source.group)
            if (source.description.isNotBlank()) add(source.description)
        }.joinToString(" · ")
        Text(
            text = subtitle,
            fontSize = 11.5.sp,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (source.lastCheckOk == false && source.lastError.isNotBlank()) {
            Text(
                text = source.lastError,
                fontSize = 11.sp,
                color = scheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CompactActionChip(
                icon = Icons.Rounded.PersonOutline,
                label = if (isLoggedIn) "已配置账号" else "账号/Cookie",
                highlight = isLoggedIn,
                onClick = onOpenLogin,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onBoostPriority, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "提升排序", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = scheme.error, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun CompactActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (highlight) scheme.primary.copy(alpha = 0.14f) else scheme.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlight) scheme.primary else scheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (highlight) scheme.primary else scheme.onSurface,
        )
    }
}

@Composable
private fun PreferenceCardSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = scheme.primary)
        content()
    }
}

@Composable
private fun PrefSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = scheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SourceEditorSheetContent(
    initial: LivePlatformSource,
    onDismiss: () -> Unit,
    onSave: (LivePlatformSource) -> Unit,
) {
    var id by remember { mutableStateOf(initial.id) }
    var name by remember { mutableStateOf(initial.name) }
    var group by remember { mutableStateOf(initial.group) }
    var kind by remember { mutableStateOf(initial.kind) }
    var colorHex by remember { mutableStateOf(initial.badgeColorHex) }
    var loginUrl by remember { mutableStateOf(initial.loginUrl) }
    var code by remember { mutableStateOf(initial.scriptOrConfig) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = if (initial.id.isBlank()) "新建直播平台插件" else "编辑平台源：${initial.name}",
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiveSourceKind.entries.forEach { k ->
                LiveFilterPill(
                    label = k.label,
                    selected = kind == k,
                    onClick = { kind = k },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = id,
                onValueChange = { id = it.trim() },
                label = { Text("唯一标识 ID") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("平台名称") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = group,
                onValueChange = { group = it },
                label = { Text("分组") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = colorHex,
                onValueChange = { colorHex = it.trim() },
                label = { Text("主题色 (#FF7A00)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            value = loginUrl,
            onValueChange = { loginUrl = it.trim() },
            label = { Text("官方登录页 URL（可选，用于自动提取 Cookie）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text("JS 脚本 / JSON 配置 / M3U 内容") },
            minLines = 8,
            maxLines = 14,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = name.isNotBlank() && code.isNotBlank(),
                onClick = {
                    val finalId = id.ifBlank { "custom_" + LiveCastHttp.md5Hex(name).take(8) }
                    onSave(
                        initial.copy(
                            id = finalId,
                            name = name.trim(),
                            group = group.trim().ifBlank { "自定义" },
                            kind = kind,
                            badgeColorHex = colorHex,
                            loginUrl = loginUrl,
                            scriptOrConfig = code,
                        ),
                    )
                },
            ) {
                Text("保存")
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlatformAccountLoginSheet(
    source: LivePlatformSource,
    currentAccount: LivePlatformAccount,
    onSaveCookie: (String) -> Unit,
    onClearCookie: () -> Unit,
) {
    var cookieInput by remember { mutableStateOf(currentAccount.cookie) }
    var showWebLogin by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("${source.name} · 账号与原画凭证", fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
        Text(
            text = "配置 Cookie 后可解锁需要登录的最高蓝光/原画码率及实名弹幕通道（凭证仅保存在本机）。",
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
        )

        if (showWebLogin && source.loginUrl.startsWith("http")) {
            var latestWebUrl by remember { mutableStateOf(source.loginUrl) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(0.5.dp, scheme.outlineVariant, RoundedCornerShape(12.dp)),
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) latestWebUrl = url
                                }
                            }
                            loadUrl(source.loginUrl)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                OutlinedButton(onClick = { showWebLogin = false }) {
                    Text("返回手动输入")
                }
                Button(
                    onClick = {
                        val cm = CookieManager.getInstance()
                        val candidates = buildList {
                            add(latestWebUrl)
                            add(source.loginUrl)
                            source.cookieDomains.forEach { d ->
                                add(if (d.startsWith("http")) d else "https://${d.trimStart('.')}/")
                            }
                        }
                        val merged = candidates.mapNotNull { u -> cm.getCookie(u)?.trim() }
                            .filter { it.isNotEmpty() }
                            .joinToString("; ")
                        if (merged.isNotBlank()) {
                            onSaveCookie(merged)
                        }
                    },
                ) {
                    Text("提取当前网页 Cookie 并保存")
                }
            }
        } else {
            OutlinedTextField(
                value = cookieInput,
                onValueChange = { cookieInput = it },
                label = { Text("Cookie 字符串") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (source.loginUrl.startsWith("http")) {
                        OutlinedButton(onClick = { showWebLogin = true }) {
                            Text("网页登录提取", fontSize = 12.5.sp)
                        }
                    }
                    if (currentAccount.isLoggedIn) {
                        TextButton(onClick = onClearCookie) {
                            Text("清除账号", color = scheme.error, fontSize = 12.5.sp)
                        }
                    }
                }
                Button(
                    enabled = cookieInput.isNotBlank(),
                    onClick = { onSaveCookie(cookieInput.trim()) },
                ) {
                    Text("保存凭证")
                }
            }
        }
    }
}

private const val JS_TEMPLATE_EXAMPLE = """module.exports = {
  id: 'example_live',
  name: '示例直播平台',
  group: '自定义',
  version: '1.0.0',
  async getRecommendRooms(page) {
    return { rooms: [], hasMore: false };
  },
  async getCategories() {
    return [];
  },
  async getCategoryRooms(categoryId, parentId, page) {
    return { rooms: [], hasMore: false };
  },
  async searchRooms(keyword, page) {
    return { rooms: [], hasMore: false };
  },
  async resolvePlayback(roomId, qualityId) {
    return {
      qualities: [{ id: 'origin', label: '原画' }],
      activeQualityId: 'origin',
      lines: [{ name: '主线路', url: 'https://example.com/live.flv' }]
    };
  }
};"""
