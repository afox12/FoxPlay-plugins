package com.github.tvbox.osc.mobile.ext.novel.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.novel.engine.JsNovelSourceSandbox
import com.github.tvbox.osc.mobile.ext.novel.engine.LegadoBookSourceEngine
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.provider.OpdsNovelProvider
import com.github.tvbox.osc.mobile.ext.novel.provider.TvBoxNovelBridge
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptivePage
import com.github.tvbox.osc.mobile.ui.settings.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class SourceHealthFilter(val label: String) {
    ALL("全部"),
    ENABLED("已启用"),
    HEALTHY("健康"),
    UNHEALTHY("异常"),
    DISABLED("已关闭/屏蔽"),
}

/**
 * 小说与书源管理中心：
 * - 全后台 IO 解析与写入千级阅读 3.0 (Legado) JSON 合集（绝不阻塞主线程）
 * - 10 路高并发「搜索 + 目录」双链路健康检测仪表盘（实时进度条、边检边屏蔽开关、一键关闭屏蔽异常源、一键开启健康源、一键删除失效源）
 * - 状态筛选胶囊（全部 / 已启用 / 健康 / 异常 / 已屏蔽）与分组筛选
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NovelSourcesScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) { NovelStore.init(context) }

    val sources by NovelStore.sources.collectAsStateWithLifecycle()
    val replaceRules by NovelStore.replaceRules.collectAsStateWithLifecycle()
    val healthProgress by NovelSourceCoordinator.healthProgress.collectAsStateWithLifecycle()
    val tvboxNovelSources = remember { TvBoxNovelBridge.availableTvBoxNovelSources() }

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var selectedGroup by rememberSaveable { mutableStateOf("全部") }
    var healthFilter by rememberSaveable { mutableStateOf(SourceHealthFilter.ALL) }
    var autoDisableDuringCheck by rememberSaveable { mutableStateOf(true) }

    var showUrlImportDialog by remember { mutableStateOf(false) }
    var showOpdsDialog by remember { mutableStateOf<NovelSourceRecord?>(null) }
    var showScriptEditorDialog by remember { mutableStateOf<NovelSourceRecord?>(null) }
    var showAddRuleDialog by remember { mutableStateOf(false) }

    var importingBusy by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf(NovelStore.totalCacheBytes()) }

    suspend fun importRawSourceTextAsync(raw: String, originUrl: String = ""): Int = withContext(Dispatchers.IO) {
        val parsed = LegadoBookSourceEngine.parseImportedSources(raw, importUrl = originUrl)
        if (parsed.isEmpty()) error("未解析到可用的文本类小说书源")
        val count = NovelStore.upsertSources(parsed)
        parsed.filter { it.kind == NovelSourceKind.JS }.forEach { JsNovelSourceSandbox.invalidateSource(it.id) }
        count
    }

    fun normalizeImportUrl(input: String): String {
        val s = input.trim()
        if (s.startsWith("legado://", true) || s.startsWith("yuedu://", true)) {
            val uri = Uri.parse(s)
            val src = uri.getQueryParameter("src")?.trim().orEmpty()
            if (src.startsWith("http")) return src
        }
        return s
    }

    val jsonFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importingBusy = true
            scope.launch {
                runCatching {
                    val count = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("无法读取文件")
                        val text = NovelHttp.decodeBytes(bytes)
                        importRawSourceTextAsync(text)
                    }
                    Toast.makeText(context, "成功导入 $count 个小说书源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "本地导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
                importingBusy = false
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val json = NovelStore.exportBackupJson()
                        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                            it.write(json)
                        } ?: error("无法写入目标文件")
                    }
                    Toast.makeText(context, "小说备份已导出", Toast.LENGTH_SHORT).show()
                }.onFailure { e ->
                    Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val summary = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("读取失败")
                        NovelStore.importBackupJson(NovelHttp.decodeBytes(bytes))
                    }
                    Toast.makeText(context, summary, Toast.LENGTH_SHORT).show()
                }.onFailure { e ->
                    Toast.makeText(context, "恢复备份失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val allGroups = remember(sources) {
        val groups = LinkedHashSet<String>()
        groups += "全部"
        sources.forEach { src ->
            src.group.split(',', '，', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { groups += it }
        }
        groups.toList()
    }

    val unhealthyEnabledCount = remember(sources) { sources.count { it.lastCheckOk == false && it.enabled } }
    val totalUnhealthyCount = remember(sources) { sources.count { it.lastCheckOk == false } }
    val totalHealthyCount = remember(sources) { sources.count { it.lastCheckOk == true } }

    val filteredSources = remember(sources, filterQuery, selectedGroup, healthFilter) {
        sources.filter { src ->
            val matchHealth = when (healthFilter) {
                SourceHealthFilter.ALL -> true
                SourceHealthFilter.ENABLED -> src.enabled
                SourceHealthFilter.HEALTHY -> src.lastCheckOk == true
                SourceHealthFilter.UNHEALTHY -> src.lastCheckOk == false
                SourceHealthFilter.DISABLED -> !src.enabled
            }
            val matchGroup = selectedGroup == "全部" ||
                src.group.split(',', '，', ';').any { it.trim().equals(selectedGroup, ignoreCase = true) }
            val matchQuery = filterQuery.isBlank() ||
                src.name.contains(filterQuery.trim(), true) ||
                src.baseUrl.contains(filterQuery.trim(), true) ||
                src.group.contains(filterQuery.trim(), true) ||
                src.lastCheckMessage.contains(filterQuery.trim(), true)
            matchHealth && matchGroup && matchQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .adaptivePage()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        SettingsTopBar(
            title = "小说与书源",
            onBack = onBack,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                0 to "书源管理 (${sources.size})",
                1 to "净化与设置",
                2 to "备份与缓存",
            ).forEach { (idx, title) ->
                FilterChip(
                    selected = subTab == idx,
                    onClick = {
                        subTab = idx
                        if (idx == 2) cacheBytes = NovelStore.totalCacheBytes()
                    },
                    label = { Text(title, fontSize = 12.5.sp) },
                )
            }
        }

        when (subTab) {
            // ──────────────────── Tab 0: Book Sources & Concurrent Health Center ────────────────────
            0 -> {
                Column(Modifier.fillMaxSize()) {
                    // Row 1: Import Toolbar
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ActionPillButton(
                            icon = Icons.Rounded.Link,
                            label = "网络链接导入",
                            primary = true,
                            onClick = { showUrlImportDialog = true },
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.FileUpload,
                            label = "本地文件",
                            onClick = { jsonFilePicker.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.ContentPaste,
                            label = "剪贴板导入",
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (clip.isEmpty()) {
                                    Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                                } else {
                                    importingBusy = true
                                    scope.launch {
                                        runCatching {
                                            val count = if (clip.startsWith("http") || clip.startsWith("legado://", true) || clip.startsWith("yuedu://", true)) {
                                                val targetUrl = normalizeImportUrl(clip)
                                                val text = withContext(Dispatchers.IO) { NovelHttp.get(targetUrl) }
                                                importRawSourceTextAsync(text, originUrl = targetUrl)
                                            } else {
                                                importRawSourceTextAsync(clip)
                                            }
                                            Toast.makeText(context, "成功导入 $count 个小说书源", Toast.LENGTH_SHORT).show()
                                        }.onFailure { err ->
                                            Toast.makeText(context, "剪贴板导入失败：${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                        importingBusy = false
                                    }
                                }
                            },
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.Dns,
                            label = "+ OPDS书库",
                            onClick = {
                                showOpdsDialog = NovelSourceRecord(
                                    id = "",
                                    name = "",
                                    group = "私有书库",
                                    kind = NovelSourceKind.OPDS,
                                )
                            },
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.Add,
                            label = "+ 新建书源",
                            onClick = {
                                showScriptEditorDialog = NovelSourceRecord(
                                    id = "",
                                    name = "自定义 JS 书源",
                                    group = "JS书源",
                                    kind = NovelSourceKind.JS,
                                    rawContent = SAMPLE_JS_BOOK_SOURCE,
                                )
                            },
                        )
                    }

                    if (importingBusy) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在后台解析并导入书源合集…", fontSize = 12.sp, color = scheme.primary)
                        }
                    }

                    // Row 2: Concurrent Health Check & One-Click Shield/Disable Panel
                    if (sources.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(scheme.onSurface.copy(alpha = 0.045f))
                                .border(0.6.dp, scheme.onSurface.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (healthProgress.running) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.StopCircle,
                                        label = "停止检测 (${healthProgress.checkedCount}/${healthProgress.totalCount})",
                                        primary = true,
                                        onClick = { NovelSourceCoordinator.stopHealthCheck() },
                                    )
                                } else {
                                    val checkScopeList = if (filteredSources.isNotEmpty() && (selectedGroup != "全部" || filterQuery.isNotBlank())) {
                                        filteredSources
                                    } else {
                                        sources
                                    }
                                    ActionPillButton(
                                        icon = Icons.Rounded.NetworkCheck,
                                        label = "并发健康检测 (${checkScopeList.size})",
                                        primary = true,
                                        onClick = {
                                            NovelSourceCoordinator.startSourcesHealthCheck(
                                                context = context,
                                                targets = checkScopeList,
                                                concurrency = 10,
                                                deepVerifyToc = true,
                                                autoDisableBad = autoDisableDuringCheck,
                                            )
                                        },
                                    )
                                }

                                // One-click disable/shield unhealthy sources!
                                if (unhealthyEnabledCount > 0) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.Block,
                                        label = "一键关闭异常 ($unhealthyEnabledCount)",
                                        onClick = {
                                            val count = NovelStore.disableUnhealthySources()
                                            Toast.makeText(context, "已关闭屏蔽 $count 个异常书源", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }

                                if (totalUnhealthyCount > 0) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.CleaningServices,
                                        label = "删除异常 ($totalUnhealthyCount)",
                                        onClick = {
                                            val removed = NovelStore.deleteInvalidSources()
                                            Toast.makeText(context, "已删除 $removed 个异常书源", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { autoDisableDuringCheck = !autoDisableDuringCheck },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = autoDisableDuringCheck,
                                        onCheckedChange = { autoDisableDuringCheck = it },
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "检测异常自动关闭屏蔽",
                                        fontSize = 11.5.sp,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = "启用 ${sources.count { it.enabled }} · 健康 $totalHealthyCount · 异常 $totalUnhealthyCount",
                                    fontSize = 11.5.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                            }

                            if (healthProgress.running || healthProgress.checkedCount > 0) {
                                val progressFraction = if (healthProgress.totalCount <= 0) 0f
                                else (healthProgress.checkedCount.toFloat() / healthProgress.totalCount.toFloat()).coerceIn(0f, 1f)
                                if (healthProgress.running) {
                                    LinearProgressIndicator(
                                        progress = { progressFraction },
                                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                    )
                                }
                                Text(
                                    text = if (healthProgress.running) {
                                        "10线程并发检测中 ${healthProgress.checkedCount}/${healthProgress.totalCount}（健康 ${healthProgress.healthyCount} / 异常 ${healthProgress.failedCount}）· ${healthProgress.currentSourceName}"
                                    } else {
                                        "最近检测完成：共测 ${healthProgress.checkedCount} 个，健康 ${healthProgress.healthyCount} 个，异常 ${healthProgress.failedCount} 个"
                                    },
                                    fontSize = 11.5.sp,
                                    color = scheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // Search & Health Status Filter Chips
                        CompactNovelSearchBar(
                            query = filterQuery,
                            onQueryChange = { filterQuery = it },
                            onSearch = {},
                            placeholder = "搜书源名称 / 域名 / 分组 / 错误原因",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 3.dp),
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SourceHealthFilter.entries.forEach { hf ->
                                FilterChip(
                                    selected = healthFilter == hf,
                                    onClick = { healthFilter = hf },
                                    label = { Text(hf.label, fontSize = 11.5.sp) },
                                )
                            }
                            if (totalHealthyCount > 0 && sources.any { it.lastCheckOk == true && !it.enabled }) {
                                TextButton(
                                    onClick = {
                                        val c = NovelStore.enableHealthySources()
                                        Toast.makeText(context, "已重新开启 $c 个健康书源", Toast.LENGTH_SHORT).show()
                                    },
                                ) {
                                    Icon(Icons.Rounded.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("开启健康源", fontSize = 11.5.sp)
                                }
                            }
                        }

                        if (allGroups.size > 2) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                allGroups.forEach { g ->
                                    FilterChip(
                                        selected = selectedGroup == g,
                                        onClick = { selectedGroup = g },
                                        label = { Text(g, fontSize = 11.sp) },
                                    )
                                }
                            }
                        }
                    }

                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "__builtin_info__") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(scheme.onSurface.copy(alpha = 0.035f))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val tvboxNote = if (tvboxNovelSources.isEmpty()) {
                                    "TVBox 接口若含 `[书]` 站源将自动挂载。"
                                } else {
                                    "已自动挂载 ${tvboxNovelSources.size} 个 TVBox 书源。"
                                }
                                Text(
                                    text = "内置「热门书城」(19 个榜单与无限滚动分类) 与「传世经典」。导入阅读3.0书源后，建议点一次「并发健康检测」自动屏蔽失效源，搜索与阅读速度会大幅提升。$tvboxNote",
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.5.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (filteredSources.isEmpty()) {
                            item(key = "__empty_sources__") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 36.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (sources.isEmpty()) {
                                            "尚未导入外部书源。点击上方「网络链接导入」或「本地文件」导入阅读 3.0 (Legado) JSON 书源。"
                                        } else {
                                            "当前筛选条件下没有匹配的书源"
                                        },
                                        fontSize = 13.sp,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = filteredSources,
                                key = { idx, src -> "${src.id}#$idx" },
                            ) { _, src ->
                                BookSourceCard(
                                    source = src,
                                    onToggle = { enabled -> NovelStore.setSourceEnabled(src.id, enabled) },
                                    onTest = {
                                        scope.launch {
                                            val (ok, msg) = NovelSourceCoordinator.checkSourceAvailability(context, src)
                                            if (!ok && autoDisableDuringCheck) {
                                                NovelStore.setSourceEnabled(src.id, false)
                                            }
                                            Toast.makeText(context, "${src.name}：$msg", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onEdit = {
                                        if (src.kind == NovelSourceKind.OPDS) {
                                            showOpdsDialog = src
                                        } else {
                                            showScriptEditorDialog = src
                                        }
                                    },
                                    onDelete = { NovelStore.deleteSource(src.id) },
                                )
                            }
                        }
                    }
                }
            }

            // ──────────────────── Tab 1: Purification Rules & Preferences ────────────────────
            1 -> {
                var showNav by remember { mutableStateOf(NovelStore.showNavTab) }
                var startupNav by remember { mutableStateOf(NovelStore.openAtStartup) }
                var autoShield by remember { mutableStateOf(NovelStore.autoShieldBadSources) }
                var fqApiInput by remember { mutableStateOf(NovelStore.fanqieContentApiTemplate) }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SettingsSectionCard(title = "导航栏与书源智能治理") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("在主导航栏显示「小说」页签", fontSize = 14.sp)
                                Text("关闭后仍可从「设置 → 内容源 → 小说与书源」进入", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = showNav,
                                onCheckedChange = {
                                    showNav = it
                                    NovelStore.setNavPreferences(showTab = it, startup = startupNav)
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("启动软件时直接进入「小说」页", fontSize = 14.sp)
                            }
                            Switch(
                                checked = startupNav,
                                onCheckedChange = {
                                    startupNav = it
                                    NovelStore.setNavPreferences(showTab = showNav, startup = it)
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("搜索报错时自动关闭屏蔽故障书源", fontSize = 14.sp)
                                Text("日常检索遇到域名死链或规则报错时自动关闭该源，保持搜索飞快", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = autoShield,
                                onCheckedChange = {
                                    autoShield = it
                                    NovelStore.setAutoShieldBadSources(it)
                                },
                            )
                        }
                    }

                    SettingsSectionCard(title = "可选书城正文解析网关（自建 API）") {
                        Text(
                            text = "导入健康的阅读3.0书源后，「热门书城」会自动竞速跨源匹配正文；若你有自建正文网关（支持 {{itemId}} 与 {{bookId}}），也可填入：",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = scheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = fqApiInput,
                            onValueChange = { fqApiInput = it },
                            placeholder = { Text("https://example.com/api/content?item_id={{itemId}}&book_id={{bookId}}", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    NovelStore.setFanqieContentApi(fqApiInput)
                                    Toast.makeText(context, "正文网关配置已保存", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Text("保存网关")
                            }
                            if (fqApiInput.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        fqApiInput = ""
                                        NovelStore.setFanqieContentApi("")
                                    },
                                ) {
                                    Text("清空")
                                }
                            }
                        }
                    }

                    SettingsSectionCard(title = "正文净化与正则替换规则") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "阅读时自动应用以下文本净化规则（共 ${replaceRules.size} 条）",
                                fontSize = 12.5.sp,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { showAddRuleDialog = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("新增规则")
                            }
                        }

                        replaceRules.forEach { rule ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(scheme.onSurface.copy(alpha = 0.035f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(rule.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = "${if (rule.isRegex) "[正则] " else ""}${rule.pattern}",
                                        fontSize = 11.sp,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { NovelStore.toggleReplaceRule(rule.id, it) },
                                )
                                IconButton(
                                    onClick = { NovelStore.deleteReplaceRule(rule.id) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = scheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            // ──────────────────── Tab 2: Backup & Cache Management ────────────────────
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SettingsSectionCard(title = "离线章节缓存") {
                        val sizeMb = String.format(Locale.US, "%.2f MB", cacheBytes / (1024.0 * 1024.0))
                        Text(
                            text = "当前离线章节与目录缓存占用：$sizeMb（清除缓存不会删除书架藏书、阅读进度与本地导入的 TXT/EPUB）",
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = scheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = {
                                NovelStore.clearAllChapterCaches()
                                cacheBytes = NovelStore.totalCacheBytes()
                                Toast.makeText(context, "已清空离线章节缓存", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("清空章节缓存")
                        }
                    }

                    SettingsSectionCard(title = "书架、书源与排版配置备份") {
                        Text(
                            text = "将书架藏书、阅读进度、全部书源、书签、净化规则与无极排版样式一键导出为单个 JSON 文件，可在重装或跨设备间完整恢复。",
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = scheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { exportBackupLauncher.launch("foxplay-novel-backup.json") },
                            ) {
                                Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("导出备份")
                            }
                            OutlinedButton(
                                onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                            ) {
                                Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("恢复备份")
                            }
                        }
                    }

                    if (sources.isNotEmpty()) {
                        SettingsSectionCard(title = "书源重置") {
                            OutlinedButton(
                                onClick = {
                                    NovelSourceCoordinator.stopHealthCheck()
                                    NovelStore.clearAllSources()
                                    Toast.makeText(context, "已清空所有外部书源", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = scheme.error, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("清空全部已导入书源 (${sources.size})", color = scheme.error)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUrlImportDialog) {
        var urlInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrlImportDialog = false },
            title = { Text("网络链接导入书源") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "粘贴开源阅读 (Legado 3.0) 书源 JSON 直链、`legado://import/bookSource?src=...` 链接或 JS 书源链接：",
                        fontSize = 12.5.sp,
                        color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("https://.../bookSource.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val resolved = normalizeImportUrl(urlInput)
                        if (!resolved.startsWith("http")) {
                            Toast.makeText(context, "请输入有效的 http/https 书源地址", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        showUrlImportDialog = false
                        importingBusy = true
                        scope.launch {
                            runCatching {
                                val text = withContext(Dispatchers.IO) { NovelHttp.get(resolved) }
                                val count = importRawSourceTextAsync(text, originUrl = resolved)
                                Toast.makeText(context, "成功导入 $count 个小说书源", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                            importingBusy = false
                        }
                    },
                ) {
                    Text("下载并导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUrlImportDialog = false }) { Text("取消") }
            },
        )
    }

    showOpdsDialog?.let { editing ->
        var name by remember(editing.id) { mutableStateOf(editing.name.ifBlank { "私有 OPDS 书库" }) }
        var url by remember(editing.id) { mutableStateOf(editing.baseUrl) }
        var user by remember(editing.id) { mutableStateOf(editing.username) }
        var pass by remember(editing.id) { mutableStateOf(editing.password) }
        var probing by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showOpdsDialog = null },
            title = { Text("连接 OPDS 1.2 私有书库") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("支持 Calibre-Web (`/opds`)、Kavita、Komga 等电子书服务：", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("书库名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("OPDS Feed 地址") }, placeholder = { Text("https://nas.example.com/opds") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("用户名 (可选)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("密码 / API Token (可选)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(
                    enabled = !probing,
                    onClick = {
                        val cleanUrl = url.trim()
                        if (!cleanUrl.startsWith("http")) {
                            Toast.makeText(context, "请填写完整的 http/https OPDS 地址", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        probing = true
                        scope.launch {
                            val id = editing.id.ifBlank { "opds_" + NovelHttp.md5Hex(cleanUrl).take(12) }
                            val draft = editing.copy(
                                id = id,
                                name = name.trim().ifEmpty { "OPDS 书库" },
                                baseUrl = cleanUrl,
                                kind = NovelSourceKind.OPDS,
                                username = user.trim(),
                                password = pass,
                                enabled = true,
                            )
                            withContext(Dispatchers.IO) {
                                val cats = runCatching { OpdsNovelProvider.probeCatalogCategories(draft) }.getOrDefault(emptyList())
                                NovelStore.upsertSources(listOf(draft.copy(exploreCategories = cats)))
                            }
                            probing = false
                            showOpdsDialog = null
                            Toast.makeText(context, "已保存 OPDS 书库：${draft.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text(if (probing) "连接探测中…" else "保存并连接")
                }
            },
            dismissButton = {
                TextButton(onClick = { showOpdsDialog = null }) { Text("取消") }
            },
        )
    }

    showScriptEditorDialog?.let { editing ->
        var codeText by remember(editing.id) { mutableStateOf(editing.rawContent) }
        AlertDialog(
            onDismissRequest = { showScriptEditorDialog = null },
            title = { Text(if (editing.id.isBlank()) "新建 / 粘贴书源" else "编辑书源 · ${editing.name}") },
            text = {
                OutlinedTextField(
                    value = codeText,
                    onValueChange = { codeText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val c = importRawSourceTextAsync(codeText)
                                Toast.makeText(context, "已保存 $c 个书源", Toast.LENGTH_SHORT).show()
                                showScriptEditorDialog = null
                            }.onFailure { err ->
                                Toast.makeText(context, "解析失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) {
                    Text("保存书源")
                }
            },
            dismissButton = {
                TextButton(onClick = { showScriptEditorDialog = null }) { Text("取消") }
            },
        )
    }

    if (showAddRuleDialog) {
        var rName by remember { mutableStateOf("") }
        var rPattern by remember { mutableStateOf("") }
        var rReplace by remember { mutableStateOf("") }
        var rRegex by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showAddRuleDialog = false },
            title = { Text("新增正文净化规则") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = rName, onValueChange = { rName = it }, label = { Text("规则名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = rPattern, onValueChange = { rPattern = it }, label = { Text("匹配文本或正则表达式") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = rReplace, onValueChange = { rReplace = it }, label = { Text("替换为（留空即删除）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("使用正则表达式匹配", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(checked = rRegex, onCheckedChange = { rRegex = it })
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (rPattern.isBlank()) return@Button
                        val id = "rule_" + System.currentTimeMillis()
                        NovelStore.upsertReplaceRule(
                            ReplaceRule(
                                id = id,
                                name = rName.ifBlank { rPattern.take(18) },
                                pattern = rPattern,
                                replacement = rReplace,
                                isRegex = rRegex,
                                enabled = true,
                            ),
                        )
                        showAddRuleDialog = false
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddRuleDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun BookSourceCard(
    source: NovelSourceRecord,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.onSurface.copy(alpha = if (source.enabled) 0.038f else 0.018f))
            .border(0.6.dp, scheme.onSurface.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = source.name,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (source.enabled) scheme.onSurface else scheme.onSurfaceVariant,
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
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NovelTagPill(text = source.kind.label, accent = scheme.primary)
                if (!source.enabled) {
                    NovelTagPill(text = "已屏蔽", accent = scheme.onSurfaceVariant)
                }
                if (source.group.isNotBlank()) {
                    NovelTagPill(text = source.group.take(14), accent = Color(0xFF0EA5E9))
                }
                if (source.exploreEnabled && source.exploreCategories.isNotEmpty()) {
                    NovelTagPill(text = "含发现(${source.exploreCategories.size})", accent = Color(0xFF8B5CF6))
                }
                source.lastCheckOk?.let { ok ->
                    val badgeText = if (source.lastCheckMessage.isNotBlank()) {
                        source.lastCheckMessage.take(22)
                    } else if (ok) {
                        "健康 ${source.lastLatencyMs}ms"
                    } else {
                        "异常"
                    }
                    NovelTagPill(
                        text = badgeText,
                        accent = if (ok) Color(0xFF10B981) else scheme.error,
                    )
                }
                if (source.baseUrl.isNotBlank()) {
                    Text(
                        text = source.baseUrl.removePrefix("https://").removePrefix("http://").take(24),
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            IconButton(onClick = onTest, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.NetworkCheck, contentDescription = "测速", tint = scheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = scheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = scheme.error, modifier = Modifier.size(17.dp))
            }
        }
    }
}

@Composable
private fun ActionPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (primary) scheme.primary else scheme.onSurface.copy(alpha = 0.065f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (primary) scheme.onPrimary else scheme.onSurface,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (primary) scheme.onPrimary else scheme.onSurface,
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.onSurface.copy(alpha = 0.038f))
            .border(0.6.dp, scheme.onSurface.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
        content()
    }
}

private val SAMPLE_JS_BOOK_SOURCE = """
/**
 * @name 示例 JS 书源模板
 * @group JS书源
 */
module.exports = {
  name: "示例 JS 书源",
  async search(keyword, page) {
    return [];
  },
  async getChapters(book) {
    return [{ id: "1", title: "第一章 示例", url: book.detailUrl }];
  },
  async getChapterContent(book, chapter) {
    return "这里是章节正文内容。";
  }
};
""".trimIndent()
