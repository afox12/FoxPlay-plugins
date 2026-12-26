package com.github.tvbox.osc.mobile.ext.music.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.CustomAudioSource
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import com.github.tvbox.osc.mobile.ext.music.source.JsMusicSourceSandbox
import com.github.tvbox.osc.mobile.ext.music.source.JsonMusicSourceEngine
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.github.tvbox.osc.mobile.ext.music.ui.player.LyricStylePreviewCard
import com.github.tvbox.osc.mobile.ext.music.ui.player.LyricStyleWorkbench
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicSourcesScreen(
    onBack: () -> Unit,
    onOpenAccounts: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by MusicStore.prefs.collectAsStateWithLifecycle()
    val sources by MusicStore.customSources.collectAsStateWithLifecycle()
    val accounts by MusicStore.accounts.collectAsStateWithLifecycle()
    val favorites by MusicStore.favorites.collectAsStateWithLifecycle()
    val history by MusicStore.history.collectAsStateWithLifecycle()

    var showUrlImportDialog by remember { mutableStateOf(false) }
    var showImportFavDialog by remember { mutableStateOf(false) }
    var editingScriptContent by remember { mutableStateOf<String?>(null) }
    var editingExistingId by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("无法读取所选文件")
                }
                val parsed = JsonMusicSourceEngine.parseImportedSource(text)
                MusicStore.upsertCustomSource(parsed)
                JsMusicSourceSandbox.invalidateSource(parsed.id)
                Toast.makeText(context, "已导入音源：${parsed.name}", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "音乐设置与自定义音源",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenAccounts) {
                Icon(Icons.Rounded.Person, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                val loggedCount = accounts.values.count { it.isLoggedIn }
                Text(if (loggedCount > 0) "账号($loggedCount)" else "账号登录")
            }
        }

        val settingsListState = rememberLazyListState()
        var workbenchPreviewTarget by remember { mutableIntStateOf(0) }
        val showFloatingPreview by remember {
            derivedStateOf {
                val wbItem = settingsListState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.key == "lyric_workbench" }
                // 当滑到歌词样式卡片中下部、卡片内顶部预览已被滚出视口顶端时，自动在页面顶部悬浮固定预览窗
                wbItem != null && wbItem.offset < -180
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = settingsListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("界面与播放策略", fontWeight = FontWeight.Bold, fontSize = 15.sp)

                        PrefToggleRow(
                            title = "在主导航栏显示「音乐」页签",
                            subtitle = "关闭后仍可从设置页进入音乐功能",
                            checked = prefs.showNavTab,
                            onCheckedChange = { v -> MusicStore.updatePrefs { it.copy(showNavTab = v) } },
                        )
                        PrefToggleRow(
                            title = "跨页面显示全局悬浮迷你播放条",
                            subtitle = "切换到影视首页或设置页时保留悬浮音乐条（播放视频时自动暂停并收起）",
                            checked = prefs.showGlobalMiniPlayer,
                            onCheckedChange = { v -> MusicStore.updatePrefs { it.copy(showGlobalMiniPlayer = v) } },
                        )
                        PrefToggleRow(
                            title = "无版权 / VIP 受限时自动换源兜底",
                            subtitle = "官方源无法播放或仅返回试听片段时，自动按优先级调用已启用的自定义音源和跨平台曲库取流",
                            checked = prefs.autoFallbackSource,
                            onCheckedChange = { v -> MusicStore.updatePrefs { it.copy(autoFallbackSource = v) } },
                        )

                        Column {
                            Text("默认播放音质", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AudioQuality.entries.forEach { q ->
                                    val selected = prefs.preferredQuality == q
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceContainerHighest,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { MusicStore.updatePrefs { it.copy(preferredQuality = q) } },
                                    ) {
                                        Text(
                                            text = q.shortLabel,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimary
                                            else MaterialTheme.colorScheme.onSurface,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "lyric_workbench") {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("歌词与状态栏无极样式工作台", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        LyricStyleWorkbench(
                            prefs = prefs,
                            onPreviewFontTargetChanged = { workbenchPreviewTarget = it },
                        )
                    }
                }
            }

            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("状态栏收藏与红心管理（已收藏 ${favorites.size} 首）", fontWeight = FontWeight.Bold, fontSize = 15.sp)

                        PrefToggleRow(
                            title = "下拉状态栏与锁屏显示「红心收藏」按钮",
                            subtitle = "在系统下拉媒体控制卡片与锁屏界面直接点击红心收藏/取消收藏当前歌曲",
                            checked = prefs.notificationFavoriteEnabled,
                            onCheckedChange = { v ->
                                MusicStore.updatePrefs { it.copy(notificationFavoriteEnabled = v) }
                            },
                        )
                        PrefToggleRow(
                            title = "播放已收藏曲目时自动置顶",
                            subtitle = "再次点播本地红心收藏中的歌曲时自动移至收藏列表首位",
                            checked = prefs.favoriteAutoTopOnPlay,
                            onCheckedChange = { v ->
                                MusicStore.updatePrefs { it.copy(favoriteAutoTopOnPlay = v) }
                            },
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("koreplay_favorites", MusicStore.exportFavoritesJson()))
                                Toast.makeText(context, "已导出 ${favorites.size} 首红心收藏至剪贴板", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("导出收藏备份", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = { showImportFavDialog = true }) {
                                Text("导入收藏备份", fontSize = 12.sp)
                            }
                            if (history.isNotEmpty()) {
                                OutlinedButton(onClick = {
                                    MusicStore.clearHistory()
                                    Toast.makeText(context, "已清空最近播放记录", Toast.LENGTH_SHORT).show()
                                }) {
                                    Text("清空历史(${history.size})", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("导入自定义音源扩展（JS / JSON）", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "兼容 MusicFree 插件格式 (module.exports)、LX Music 自定义音源脚本 (globalThis.lx) 以及声明式 JSON 接口配置。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(onClick = { showUrlImportDialog = true }) {
                                Icon(Icons.Rounded.AddLink, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("链接导入")
                            }
                            FilledTonalButton(onClick = {
                                filePicker.launch(arrayOf("application/javascript", "text/javascript", "application/json", "text/plain", "*/*"))
                            }) {
                                Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("本地文件")
                            }
                            OutlinedButton(onClick = {
                                editingExistingId = null
                                editingScriptContent = JsonMusicSourceEngine.SAMPLE_JS_TEMPLATE
                            }) {
                                Icon(Icons.Rounded.Code, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("新建/粘贴脚本")
                            }
                        }
                    }
                }
            }

            if (sources.isEmpty()) {
                item {
                    Text(
                        text = "当前暂未导入第三方自定义音源（内置网易云音乐与 QQ 音乐官方源已默认启用）。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    )
                }
            } else {
                items(sources, key = { it.id }) { src ->
                    CustomSourceCard(
                        source = src,
                        onToggle = { enabled -> MusicStore.toggleCustomSource(src.id, enabled) },
                        onEdit = {
                            editingExistingId = src.id
                            editingScriptContent = src.content
                        },
                        onDelete = {
                            MusicStore.removeCustomSource(src.id)
                            JsMusicSourceSandbox.invalidateSource(src.id)
                        },
                    )
                }
            }
            }

            if (showFloatingPreview) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    shadowElevation = 6.dp,
                    shape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                ) {
                    LyricStylePreviewCard(
                        prefs = prefs,
                        previewFontTarget = workbenchPreviewTarget,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (showImportFavDialog) {
        var rawJson by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportFavDialog = false },
            title = { Text("导入红心收藏备份 JSON") },
            text = {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    placeholder = { Text("粘贴导出的收藏 JSON 数组") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = rawJson.isNotBlank(),
                    onClick = {
                        runCatching { MusicStore.importFavoritesJson(rawJson) }
                            .onSuccess { count ->
                                showImportFavDialog = false
                                Toast.makeText(context, "成功导入 $count 首新收藏曲目", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure {
                                Toast.makeText(context, "JSON 格式有误：${it.message}", Toast.LENGTH_LONG).show()
                            }
                    },
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showImportFavDialog = false }) { Text("取消") }
            },
        )
    }

    if (showUrlImportDialog) {
        ImportSourceByUrlDialog(
            onDismiss = { showUrlImportDialog = false },
            onImported = { parsed ->
                MusicStore.upsertCustomSource(parsed)
                JsMusicSourceSandbox.invalidateSource(parsed.id)
                showUrlImportDialog = false
                Toast.makeText(context, "已导入音源：${parsed.name}", Toast.LENGTH_SHORT).show()
            },
        )
    }

    editingScriptContent?.let { initialCode ->
        ScriptEditorDialog(
            initialCode = initialCode,
            onDismiss = {
                editingScriptContent = null
                editingExistingId = null
            },
            onSave = { rawCode ->
                runCatching {
                    val parsed = JsonMusicSourceEngine.parseImportedSource(rawCode)
                    val finalSource = if (editingExistingId != null) parsed.copy(id = editingExistingId!!) else parsed
                    MusicStore.upsertCustomSource(finalSource)
                    JsMusicSourceSandbox.invalidateSource(finalSource.id)
                    editingScriptContent = null
                    editingExistingId = null
                    Toast.makeText(context, "已保存音源：${finalSource.name}", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, "语法或格式有误：${it.message}", Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}

@Composable
private fun PrefToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CustomSourceCard(
    source: CustomAudioSource,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = source.name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Switch(checked = source.enabled, onCheckedChange = onToggle)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(scheme.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "${source.kind.name} · v${source.version}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (source.author.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = source.author,
                        fontSize = 11.5.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Edit, "编辑源码", modifier = Modifier.size(17.dp), tint = scheme.onSurfaceVariant)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "删除音源", modifier = Modifier.size(17.dp), tint = scheme.onSurfaceVariant)
                }
            }

            if (source.description.isNotBlank()) {
                Text(
                    text = source.description,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ImportSourceByUrlDialog(
    onDismiss: () -> Unit,
    onImported: (CustomAudioSource) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("从链接导入 JS / JSON 音源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; errorMsg = null },
                    label = { Text("音源脚本直链 (.js / .json)") },
                    placeholder = { Text("https://example.com/source.js") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (errorMsg != null) {
                    Text(errorMsg.orEmpty(), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && url.isNotBlank(),
                onClick = {
                    val target = url.trim()
                    busy = true
                    errorMsg = null
                    scope.launch {
                        runCatching {
                            val content = MusicHttp.get(target)
                            JsonMusicSourceEngine.parseImportedSource(content, importUrl = target)
                        }.onSuccess { src ->
                            busy = false
                            onImported(src)
                        }.onFailure { err ->
                            busy = false
                            errorMsg = err.message ?: "下载或解析失败"
                        }
                    }
                },
            ) {
                Text(if (busy) "下载中…" else "下载并导入")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun ScriptEditorDialog(
    initialCode: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var code by remember { mutableStateOf(initialCode) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("编辑音源脚本", modifier = Modifier.weight(1f))
                TextButton(onClick = { code = JsonMusicSourceEngine.SAMPLE_JS_TEMPLATE }) {
                    Text("JS模板", fontSize = 12.sp)
                }
                TextButton(onClick = { code = JsonMusicSourceEngine.SAMPLE_JSON_TEMPLATE }) {
                    Text("JSON模板", fontSize = 12.sp)
                }
            }
        },
        text = {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 10,
                maxLines = 16,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onSave(code) }) { Text("保存音源") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
