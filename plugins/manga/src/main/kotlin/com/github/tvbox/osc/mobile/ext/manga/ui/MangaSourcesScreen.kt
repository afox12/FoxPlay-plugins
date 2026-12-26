package com.github.tvbox.osc.mobile.ext.manga.ui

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
import androidx.compose.foundation.shape.CircleShape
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
import com.github.tvbox.osc.mobile.ext.manga.engine.JsMangaSourceSandbox
import com.github.tvbox.osc.mobile.ext.manga.engine.LegadoMangaSourceEngine
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReadMode
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import com.github.tvbox.osc.mobile.ext.manga.provider.KomgaOpdsMangaProvider
import com.github.tvbox.osc.mobile.ext.manga.provider.MangaSourceCoordinator
import com.github.tvbox.osc.mobile.ext.manga.provider.TvBoxMangaBridge
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptivePage
import com.github.tvbox.osc.mobile.ui.settings.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MangaSourceHealthFilter(val label: String) {
    ALL("全部"),
    ENABLED("已启用"),
    HEALTHY("健康"),
    UNHEALTHY("异常"),
    DISABLED("已屏蔽"),
}

/**
 * 漫画与图源管理中心：
 * - 支持阅读 3.0 (Legado) 漫画/图片源 JSON 合集全后台导入、自定义 JS 图源沙箱编辑、Komga / Kavita / OPDS 私有漫库连接、TVBox 漫源自动识别
 * - 10 路高并发「搜索 + 目录」双阶健康检测（实时进度条、检测异常自动关闭屏蔽、一键关闭异常、一键开启健康源、一键清理失效源）
 * - 导航栏开关、启动直达、默认阅读模式与图片磁盘缓存清理
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MangaSourcesScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(Unit) { MangaStore.init(context) }

    val sources by MangaStore.sources.collectAsStateWithLifecycle()
    val readerConfig by MangaStore.readerConfig.collectAsStateWithLifecycle()
    val healthProgress by MangaSourceCoordinator.healthProgress.collectAsStateWithLifecycle()
    val tvboxMangaSources = remember { TvBoxMangaBridge.availableTvBoxMangaSources() }

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var selectedGroup by rememberSaveable { mutableStateOf("全部") }
    var healthFilter by rememberSaveable { mutableStateOf(MangaSourceHealthFilter.ALL) }
    var autoDisableDuringCheck by rememberSaveable { mutableStateOf(true) }

    var showUrlImportDialog by remember { mutableStateOf(false) }
    var showKomgaDialog by remember { mutableStateOf<MangaSourceRecord?>(null) }
    var showScriptEditorDialog by remember { mutableStateOf<MangaSourceRecord?>(null) }

    var importingBusy by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf(MangaStore.totalCacheBytes()) }
    var showNavTabState by remember { mutableStateOf(MangaStore.showNavTab) }
    var openAtStartupState by remember { mutableStateOf(MangaStore.openAtStartup) }

    suspend fun importRawSourceTextAsync(raw: String, originUrl: String = ""): Int = withContext(Dispatchers.IO) {
        val parsed = LegadoMangaSourceEngine.parseImportedSources(raw, importUrl = originUrl)
        if (parsed.isEmpty()) error("未解析到可用的漫画/图片源（支持阅读3.0 type=2图源或JS图源）")
        val count = MangaStore.upsertSources(parsed)
        parsed.filter { it.kind == MangaSourceKind.JS }.forEach { JsMangaSourceSandbox.invalidateSource(it.id) }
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
                        val text = MangaHttp.decodeBytes(bytes)
                        importRawSourceTextAsync(text)
                    }
                    Toast.makeText(context, "成功导入 $count 个漫画图源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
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
                    val json = withContext(Dispatchers.IO) { MangaStore.exportSourcesJson() }
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                    Toast.makeText(context, "已导出 ${sources.size} 个漫画图源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "导出失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        SettingsTopBar(
            title = "漫画与图源",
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
            listOf("图源管理 (${sources.size})", "偏好与存储").forEachIndexed { idx, label ->
                val selected = subTab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (selected) scheme.primary else Color.Transparent)
                        .clickable {
                            subTab = idx
                            if (idx == 1) cacheBytes = MangaStore.totalCacheBytes()
                        }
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
            val groups = remember(sources) {
                listOf("全部") + sources.map { it.group.ifBlank { "未分组" } }.distinct()
            }
            val filteredSources = remember(sources, filterQuery, selectedGroup, healthFilter) {
                sources.filter { src ->
                    val qOk = filterQuery.isBlank() ||
                        src.name.contains(filterQuery.trim(), true) ||
                        src.baseUrl.contains(filterQuery.trim(), true) ||
                        src.group.contains(filterQuery.trim(), true)
                    val gOk = selectedGroup == "全部" || (src.group.ifBlank { "未分组" } == selectedGroup)
                    val hOk = when (healthFilter) {
                        MangaSourceHealthFilter.ALL -> true
                        MangaSourceHealthFilter.ENABLED -> src.enabled
                        MangaSourceHealthFilter.HEALTHY -> src.lastCheckOk == true
                        MangaSourceHealthFilter.UNHEALTHY -> src.lastCheckOk == false
                        MangaSourceHealthFilter.DISABLED -> !src.enabled
                    }
                    qOk && gOk && hOk
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .adaptivePage(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 1. Quick Import Actions Card
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.onSurface.copy(alpha = 0.04f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("导入与接入图源", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                            if (importingBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ActionChipButton(
                                icon = Icons.Rounded.Link,
                                label = "链接导入",
                                onClick = { showUrlImportDialog = true },
                            )
                            ActionChipButton(
                                icon = Icons.Rounded.FileUpload,
                                label = "本地JSON/JS",
                                onClick = { jsonFilePicker.launch(arrayOf("application/json", "text/*", "*/*")) },
                            )
                            ActionChipButton(
                                icon = Icons.Rounded.ContentPaste,
                                label = "剪贴板导入",
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                    if (clipText.isEmpty()) {
                                        Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                                    } else {
                                        importingBusy = true
                                        scope.launch {
                                            runCatching {
                                                val normalized = normalizeImportUrl(clipText)
                                                val raw = if (normalized.startsWith("http://", true) || normalized.startsWith("https://", true)) {
                                                    withContext(Dispatchers.IO) { MangaHttp.get(normalized) }
                                                } else {
                                                    clipText
                                                }
                                                importRawSourceTextAsync(raw, originUrl = if (normalized.startsWith("http")) normalized else "")
                                            }.onSuccess { cnt ->
                                                Toast.makeText(context, "已从剪贴板导入 $cnt 个漫画图源", Toast.LENGTH_SHORT).show()
                                            }.onFailure { err ->
                                                Toast.makeText(context, "剪贴板导入失败：${err.message}", Toast.LENGTH_LONG).show()
                                            }
                                            importingBusy = false
                                        }
                                    }
                                },
                            )
                            ActionChipButton(
                                icon = Icons.Rounded.Dns,
                                label = "连接 Komga/OPDS",
                                onClick = {
                                    showKomgaDialog = MangaSourceRecord(
                                        id = "",
                                        name = "",
                                        group = "私有漫库",
                                        kind = MangaSourceKind.KOMGA_OPDS,
                                    )
                                },
                            )
                            ActionChipButton(
                                icon = Icons.Rounded.Add,
                                label = "编写 JS 图源",
                                onClick = {
                                    showScriptEditorDialog = MangaSourceRecord(
                                        id = "",
                                        name = "自定义 JS 漫画源",
                                        group = "JS图源",
                                        kind = MangaSourceKind.JS,
                                        rawContent = SAMPLE_JS_MANGA_TEMPLATE,
                                    )
                                },
                            )
                            if (sources.isNotEmpty()) {
                                ActionChipButton(
                                    icon = Icons.Rounded.FileDownload,
                                    label = "导出备份",
                                    onClick = { exportBackupLauncher.launch("foxplay_manga_sources.json") },
                                )
                            }
                        }
                    }
                }

                // 2. 10-Thread Concurrent Health Check Dashboard
                if (sources.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(scheme.onSurface.copy(alpha = 0.04f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("10 并发双阶健康校验", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable { autoDisableDuringCheck = !autoDisableDuringCheck },
                                ) {
                                    Checkbox(
                                        checked = autoDisableDuringCheck,
                                        onCheckedChange = { autoDisableDuringCheck = it },
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("异常自动关闭屏蔽", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                                }
                            }

                            if (healthProgress.running || healthProgress.checkedCount > 0) {
                                val ratio = if (healthProgress.totalCount > 0) {
                                    healthProgress.checkedCount.toFloat() / healthProgress.totalCount.toFloat()
                                } else 0f
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(CircleShape),
                                )
                                Text(
                                    text = if (healthProgress.running) {
                                        "校验中 ${healthProgress.checkedCount}/${healthProgress.totalCount} · 健康 ${healthProgress.healthyCount} · 异常 ${healthProgress.failedCount} · 当前：${healthProgress.currentSourceName}"
                                    } else {
                                        "校验完成：共 ${healthProgress.totalCount} 源 · 健康 ${healthProgress.healthyCount} · 异常 ${healthProgress.failedCount}"
                                    },
                                    fontSize = 11.5.sp,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (healthProgress.running) {
                                    ActionChipButton(
                                        icon = Icons.Rounded.StopCircle,
                                        label = "停止检测",
                                        accent = scheme.error,
                                        onClick = { MangaSourceCoordinator.stopSourcesHealthCheck() },
                                    )
                                } else {
                                    ActionChipButton(
                                        icon = Icons.Rounded.NetworkCheck,
                                        label = "并发检测全部 (${sources.size})",
                                        accent = scheme.primary,
                                        onClick = {
                                            MangaSourceCoordinator.startSourcesHealthCheck(
                                                context = context,
                                                targets = sources,
                                                autoDisableFailed = autoDisableDuringCheck,
                                            )
                                        },
                                    )
                                }

                                val unhealthyEnabled = sources.count { it.lastCheckOk == false && it.enabled }
                                if (unhealthyEnabled > 0) {
                                    ActionChipButton(
                                        icon = Icons.Rounded.Block,
                                        label = "一键关闭异常 ($unhealthyEnabled)",
                                        accent = Color(0xFFF59E0B),
                                        onClick = {
                                            val n = MangaStore.disableAllUnhealthySources()
                                            Toast.makeText(context, "已关闭屏蔽 $n 个异常图源", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }

                                val healthyDisabled = sources.count { it.lastCheckOk == true && !it.enabled }
                                if (healthyDisabled > 0) {
                                    ActionChipButton(
                                        icon = Icons.Rounded.CheckCircleOutline,
                                        label = "启用健康源 ($healthyDisabled)",
                                        accent = Color(0xFF10B981),
                                        onClick = {
                                            val n = MangaStore.enableAllHealthySources()
                                            Toast.makeText(context, "已开启 $n 个健康图源", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }

                                val totalUnhealthy = sources.count { it.lastCheckOk == false }
                                if (totalUnhealthy > 0 && !healthProgress.running) {
                                    ActionChipButton(
                                        icon = Icons.Rounded.CleaningServices,
                                        label = "清理失效源 ($totalUnhealthy)",
                                        accent = scheme.error,
                                        onClick = {
                                            val n = MangaStore.deleteUnhealthySources()
                                            Toast.makeText(context, "已删除 $n 个失效图源", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. TVBox Auto-Bridged External Interface Sources Summary (only shown when host interface provides comic spiders)
                if (tvboxMangaSources.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(scheme.onSurface.copy(alpha = 0.035f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "宿主接口已挂载漫源 (${tvboxMangaSources.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurfaceVariant,
                            )
                            tvboxMangaSources.forEach { src ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(src.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                                        Text(
                                            text = "${src.kind.label} · ${src.exploreCategories.size} 个分类",
                                            fontSize = 11.sp,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                    MangaTagPill(text = "宿主桥接", accent = Color(0xFF10B981))
                                }
                            }
                        }
                    }
                }

                if (sources.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(scheme.onSurface.copy(alpha = 0.035f))
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "当前未导入外部图源（壳源分离）",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = "应用不内置任何第三方漫画站点；请通过上方「链接导入」「本地JSON/JS」「剪贴板导入」或「连接 Komga/OPDS」自行加载外部图源。",
                                fontSize = 12.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // 4. Filter Bar for User Imported Sources
                if (sources.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactMangaSearchBar(
                                query = filterQuery,
                                onQueryChange = { filterQuery = it },
                                onSearch = {},
                                placeholder = "筛选图源名称 / 域名 / 分组",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MangaSourceHealthFilter.entries.forEach { hf ->
                                    FilterChip(
                                        selected = healthFilter == hf,
                                        onClick = { healthFilter = hf },
                                        label = { Text(hf.label, fontSize = 11.5.sp) },
                                    )
                                }
                            }
                            if (groups.size > 2) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    groups.forEach { g ->
                                        FilterChip(
                                            selected = selectedGroup == g,
                                            onClick = { selectedGroup = g },
                                            label = { Text(g, fontSize = 11.5.sp) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    itemsIndexed(filteredSources, key = { _, s -> "msrc_${s.id}" }) { _, src ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(scheme.onSurface.copy(alpha = 0.035f))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = src.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    MangaTagPill(text = src.kind.label, accent = scheme.primary)
                                    when (src.lastCheckOk) {
                                        true -> MangaTagPill(text = "${src.lastLatencyMs}ms", accent = Color(0xFF10B981))
                                        false -> MangaTagPill(text = "异常", accent = scheme.error)
                                        null -> {}
                                    }
                                }
                                Text(
                                    text = buildList {
                                        if (src.group.isNotBlank()) add(src.group)
                                        if (src.baseUrl.isNotBlank()) add(src.baseUrl)
                                    }.joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (src.lastCheckOk == false && src.lastError.isNotBlank()) {
                                    Text(
                                        text = src.lastError,
                                        fontSize = 11.sp,
                                        color = scheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    if (src.kind == MangaSourceKind.KOMGA_OPDS) {
                                        showKomgaDialog = src
                                    } else {
                                        showScriptEditorDialog = src
                                    }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "编辑", tint = scheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                            }

                            IconButton(
                                onClick = { MangaStore.deleteSource(src.id) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = scheme.error, modifier = Modifier.size(17.dp))
                            }

                            Switch(
                                checked = src.enabled,
                                onCheckedChange = { MangaStore.setSourceEnabled(src.id, it) },
                            )
                        }
                    }
                }
            }
        } else {
            // ═════════ Sub-tab 1: Navigation, Reader Defaults & Storage ═════════
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .adaptivePage()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.onSurface.copy(alpha = 0.04f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("导航与入口", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("在底部/侧边导航显示「漫画」", fontSize = 13.5.sp, color = scheme.onSurface)
                            Text("关闭后仍可从设置页「漫画与图源」进入", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = showNavTabState,
                            onCheckedChange = {
                                showNavTabState = it
                                MangaStore.showNavTab = it
                            },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("启动软件时直达漫画页", fontSize = 13.5.sp, color = scheme.onSurface)
                            Text("适合以追漫为主的使用场景", fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = openAtStartupState,
                            onCheckedChange = {
                                openAtStartupState = it
                                MangaStore.openAtStartup = it
                            },
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.onSurface.copy(alpha = 0.04f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("默认阅读模式", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MangaReadMode.entries.forEach { mode ->
                            FilterChip(
                                selected = readerConfig.readMode == mode,
                                onClick = { MangaStore.updateReaderConfig { it.copy(readMode = mode) } },
                                label = { Text("${mode.label} (${mode.subtitle})", fontSize = 12.sp) },
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.onSurface.copy(alpha = 0.04f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("离线图片与目录缓存", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    val mb = String.format("%.2f MB", cacheBytes / (1024.0 * 1024.0))
                    Text("当前占用磁盘缓存：$mb（不含漫架中导入的本地 CBZ/ZIP 原件）", fontSize = 12.5.sp, color = scheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = {
                            MangaStore.clearAllCaches()
                            cacheBytes = MangaStore.totalCacheBytes()
                            Toast.makeText(context, "已清空漫画图片与目录缓存", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("清空图片与目录缓存")
                    }
                }
            }
        }
    }

    // ─────────────────────── URL Import Dialog ───────────────────────
    if (showUrlImportDialog) {
        var urlInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrlImportDialog = false },
            title = { Text("网络链接导入漫画图源") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("支持阅读 3.0 (Legado) 漫画/图片源 JSON 链接、`legado://` 一键导入链接或 JS 图源地址：", fontSize = 12.5.sp)
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = { Text("https://.../manga_sources.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = urlInput.isNotBlank() && !importingBusy,
                    onClick = {
                        val target = normalizeImportUrl(urlInput)
                        showUrlImportDialog = false
                        importingBusy = true
                        scope.launch {
                            runCatching {
                                val raw = withContext(Dispatchers.IO) { MangaHttp.get(target) }
                                importRawSourceTextAsync(raw, originUrl = target)
                            }.onSuccess { cnt ->
                                Toast.makeText(context, "成功导入 $cnt 个漫画图源", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "链接导入失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                            importingBusy = false
                        }
                    },
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlImportDialog = false }) { Text("取消") }
            },
        )
    }

    // ─────────────────────── Komga / Kavita / OPDS Dialog ───────────────────────
    showKomgaDialog?.let { editing ->
        var name by remember(editing.id) { mutableStateOf(editing.name.ifBlank { "我的 Komga 漫库" }) }
        var baseUrl by remember(editing.id) { mutableStateOf(editing.baseUrl) }
        var username by remember(editing.id) { mutableStateOf(editing.username) }
        var password by remember(editing.id) { mutableStateOf(editing.password) }
        var apiKey by remember(editing.id) { mutableStateOf(editing.apiKey) }
        var testing by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showKomgaDialog = null },
            title = { Text("连接 Komga / Kavita / OPDS 漫库") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "支持 Komga 原生服务根地址（如 http://192.168.1.10:25600）或 Kavita/OPDS 订阅流地址：",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("漫库名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("服务器地址 / OPDS URL") },
                        placeholder = { Text("http://192.168.1.10:25600") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key（可选，优先于账号密码）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("用户名（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("密码（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = baseUrl.isNotBlank() && !testing,
                    onClick = {
                        testing = true
                        val id = editing.id.ifBlank { "komga_" + MangaHttp.md5Hex(baseUrl.trim()).take(12) }
                        val draft = editing.copy(
                            id = id,
                            name = name.trim().ifBlank { "私有漫库" },
                            baseUrl = baseUrl.trim(),
                            kind = MangaSourceKind.KOMGA_OPDS,
                            username = username.trim(),
                            password = password,
                            apiKey = apiKey.trim(),
                            enabled = true,
                        )
                        scope.launch {
                            val cats = runCatching {
                                withContext(Dispatchers.IO) { KomgaOpdsMangaProvider.probeCatalogCategories(draft) }
                            }.getOrElse { err ->
                                Toast.makeText(context, "连接校验提醒：${err.message}（已先行保存配置）", Toast.LENGTH_LONG).show()
                                emptyList()
                            }
                            MangaStore.upsertSingleSource(draft.copy(exploreCategories = cats))
                            testing = false
                            showKomgaDialog = null
                            if (cats.isNotEmpty()) {
                                Toast.makeText(context, "连接成功，已同步 ${cats.size} 个书库分类", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) { Text(if (testing) "连接中..." else "保存并连接") }
            },
            dismissButton = {
                TextButton(onClick = { showKomgaDialog = null }) { Text("取消") }
            },
        )
    }

    // ─────────────────────── JS / JSON Source Editor Dialog ───────────────────────
    showScriptEditorDialog?.let { editing ->
        var name by remember(editing.id) { mutableStateOf(editing.name) }
        var code by remember(editing.id) { mutableStateOf(editing.rawContent) }
        AlertDialog(
            onDismissRequest = { showScriptEditorDialog = null },
            title = { Text(if (editing.id.isBlank()) "新建图源脚本" else "编辑图源：${editing.name}") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("图源名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("JS 脚本或阅读 3.0 JSON") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = code.isNotBlank(),
                    onClick = {
                        scope.launch {
                            runCatching {
                                val parsed = withContext(Dispatchers.IO) {
                                    LegadoMangaSourceEngine.parseImportedSources(code)
                                }
                                val first = parsed.first().let {
                                    if (editing.id.isNotBlank()) it.copy(id = editing.id, name = name.ifBlank { it.name })
                                    else it.copy(name = name.ifBlank { it.name })
                                }
                                MangaStore.upsertSingleSource(first)
                                if (first.kind == MangaSourceKind.JS) {
                                    JsMangaSourceSandbox.invalidateSource(first.id)
                                }
                                showScriptEditorDialog = null
                                Toast.makeText(context, "已保存图源：${first.name}", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "解析失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showScriptEditorDialog = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ActionChipButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(accent.copy(alpha = 0.11f))
            .border(0.6.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = accent)
    }
}

private val SAMPLE_JS_MANGA_TEMPLATE = """
// @name 示例JS漫画源
// @group JS图源
module.exports = {
  name: "示例JS漫画源",
  baseUrl: "https://example.com",
  async search(keyword, page) {
    return [];
  },
  async chapters(book) {
    return [];
  },
  async pages(chapter, book) {
    return [];
  }
};
""".trimIndent()
