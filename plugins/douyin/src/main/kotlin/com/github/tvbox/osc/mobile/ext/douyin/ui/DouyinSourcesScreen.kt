package com.github.tvbox.osc.mobile.ext.douyin.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.douyin.engine.JsShortVideoSandbox
import com.github.tvbox.osc.mobile.ext.douyin.engine.ShortVideoSourceImporter
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAccount
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoHealthStatus
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import com.github.tvbox.osc.mobile.ext.douyin.store.DouyinStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 短视频源与平台账号管理中心（浅色/深色主题自适应）：
 * - 支持链接导入、本地文件（JSON/JS/M3U）导入、粘贴脚本导入、导出备份
 * - 支持 10 路高并发健康测速与「一键关闭异常源」
 * - 支持内置官方网页登录（可一键切换桌面版扫码 / 手机版网页，自动捕获并同步 Cookie 到沙箱）及手动 Cookie 粘贴
 * - 支持底部导航栏入口显隐、默认进入页、双向预加载、完播自动连刷与长按倍速配置
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DouyinSourcesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    val sources by DouyinStore.sources.collectAsStateWithLifecycle()
    val accounts by DouyinStore.accounts.collectAsStateWithLifecycle()
    val playerConfig by DouyinStore.playerConfig.collectAsStateWithLifecycle()
    val checkingHealth by DouyinFeedCoordinator.checkingHealth.collectAsStateWithLifecycle()

    var showUrlDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var importingUrl by remember { mutableStateOf(false) }

    var showPasteDialog by remember { mutableStateOf(false) }
    var pasteInput by remember { mutableStateOf("") }

    var cookieDialogSource by remember { mutableStateOf<ShortVideoSource?>(null) }
    var webLoginSource by remember { mutableStateOf<ShortVideoSource?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }
                    val parsed = ShortVideoSourceImporter.parseImportedSources(raw)
                    if (parsed.isEmpty()) error("未解析到有效短视频源")
                    val cnt = DouyinStore.upsertSources(parsed)
                    parsed.forEach { DouyinFeedCoordinator.invalidateSourceCaches(it.id) }
                    Toast.makeText(context, "已导入 $cnt 个短视频源", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "文件导入失败：${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val failedEnabledCount = remember(sources) {
        sources.count { it.enabled && it.healthStatus == ShortVideoHealthStatus.FAILED }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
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
                text = "抖音刷视频与源管理",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (sources.isNotEmpty()) {
                IconButton(
                    onClick = {
                        val exported = DouyinStore.exportSourcesJson()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("douyin_sources", exported))
                        Toast.makeText(context, "已导出 ${sources.size} 个视频源 JSON 到剪贴板", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "导出备份")
                }
            }
        }

        if (checkingHealth) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. 导入与并发测速操作栏
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.surfaceContainerLow)
                        .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("短视频源导入与健康检测（壳源分离）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = scheme.onSurface)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = { showUrlDialog = true }) {
                            Icon(Icons.Rounded.AddLink, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("链接导入", fontSize = 12.5.sp)
                        }
                        FilledTonalButton(onClick = { fileLauncher.launch("*/*") }) {
                            Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("本地文件", fontSize = 12.5.sp)
                        }
                        FilledTonalButton(onClick = { showPasteDialog = true }) {
                            Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("粘贴脚本/JSON", fontSize = 12.5.sp)
                        }
                        if (sources.isNotEmpty()) {
                            OutlinedButton(
                                enabled = !checkingHealth,
                                onClick = {
                                    scope.launch {
                                        val (ok, fail) = DouyinFeedCoordinator.runConcurrentHealthCheck(context)
                                        Toast.makeText(context, "并发检测完成：正常 $ok · 异常 $fail", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.NetworkCheck, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (checkingHealth) "并发检测中..." else "并发测速", fontSize = 12.5.sp)
                            }
                        }
                        if (failedEnabledCount > 0) {
                            OutlinedButton(
                                onClick = {
                                    val disabled = DouyinStore.disableFailedSources()
                                    Toast.makeText(context, "已一键关闭 $disabled 个异常源", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Icon(Icons.Rounded.VisibilityOff, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("关闭异常源 ($failedEnabledCount)", fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            }

            // 2. 已导入视频源列表 + 各源官方登录 / Cookie 配置
            if (sources.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.surfaceContainerLow)
                            .padding(vertical = 28.dp, horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "当前暂无视频源（0 内置源）。点击上方按钮导入抖音等短视频源 JSON 或 JS 脚本。",
                            color = scheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                }
            } else {
                items(sources, key = { it.id }) { src ->
                    val account = accounts[src.id] ?: ShortVideoAccount(sourceId = src.id)
                    SourceItemCard(
                        source = src,
                        account = account,
                        onToggleEnabled = { enabled -> DouyinStore.setSourceEnabled(src.id, enabled) },
                        onOpenWebLogin = { webLoginSource = src },
                        onOpenCookieEdit = { cookieDialogSource = src },
                        onDelete = {
                            DouyinFeedCoordinator.invalidateSourceCaches(src.id)
                            DouyinStore.deleteSource(src.id)
                        },
                    )
                }
            }

            // 3. 刷视频体验与导航偏好
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.surfaceContainerLow)
                        .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("导航与刷视频偏好", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = scheme.onSurface)

                    PreferenceSwitchRow(
                        title = "在底部/侧边导航栏显示「抖音」",
                        subtitle = "关闭后仍可从「设置 → 抖音刷视频与视频源」进入",
                        checked = DouyinStore.showNavTab,
                        onCheckedChange = { DouyinStore.updateNavPrefs(showTab = it) },
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))

                    PreferenceSwitchRow(
                        title = "启动软件时直接进入刷视频",
                        subtitle = "开启后冷启动默认选中「抖音」页签",
                        checked = DouyinStore.openAtStartup,
                        onCheckedChange = { DouyinStore.updateNavPrefs(startup = it) },
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))

                    PreferenceSwitchRow(
                        title = "前后双向静音首帧预加载",
                        subtitle = "后台提前缓存下一条与上一条视频首帧，上下滑动 0 黑闪秒开",
                        checked = playerConfig.preloadNeighbors,
                        onCheckedChange = { checked ->
                            DouyinStore.updatePlayerConfig { it.copy(preloadNeighbors = checked) }
                        },
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))

                    PreferenceSwitchRow(
                        title = "完播自动下滑下一条",
                        subtitle = "关闭时单条视频循环播放",
                        checked = playerConfig.autoPlayNext,
                        onCheckedChange = { checked ->
                            DouyinStore.updatePlayerConfig { it.copy(autoPlayNext = checked) }
                        },
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("长按屏幕快进倍速", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(1.5f, 2.0f, 2.5f, 3.0f).forEach { spd ->
                                DouyinFilterPill(
                                    label = "${spd}x",
                                    selected = kotlin.math.abs(playerConfig.longPressSpeed - spd) < 0.03f,
                                    onClick = {
                                        DouyinStore.updatePlayerConfig { it.copy(longPressSpeed = spd) }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 链接导入弹窗
    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { if (!importingUrl) showUrlDialog = false },
            title = { Text("链接导入短视频源") },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("源订阅 URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = !importingUrl && urlInput.trim().startsWith("http"),
                    onClick = {
                        val target = urlInput.trim()
                        importingUrl = true
                        scope.launch {
                            runCatching {
                                val text = withContext(Dispatchers.IO) { DouyinHttp.get(target) }
                                val parsed = ShortVideoSourceImporter.parseImportedSources(text, importUrl = target)
                                if (parsed.isEmpty()) error("未识别到有效短视频源")
                                val count = DouyinStore.upsertSources(parsed)
                                parsed.forEach { DouyinFeedCoordinator.invalidateSourceCaches(it.id) }
                                count
                            }.onSuccess { count ->
                                importingUrl = false
                                showUrlDialog = false
                                Toast.makeText(context, "已导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                importingUrl = false
                                Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) {
                    Text(if (importingUrl) "拉取中..." else "导入")
                }
            },
            dismissButton = {
                TextButton(enabled = !importingUrl, onClick = { showUrlDialog = false }) { Text("取消") }
            },
        )
    }

    // 粘贴导入弹窗
    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("粘贴短视频源 JSON / JS 脚本") },
            text = {
                OutlinedTextField(
                    value = pasteInput,
                    onValueChange = { pasteInput = it },
                    placeholder = { Text("粘贴 JSON 源配置、JS 脚本或 M3U 视频集...") },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = pasteInput.isNotBlank(),
                    onClick = {
                        val parsed = ShortVideoSourceImporter.parseImportedSources(pasteInput)
                        if (parsed.isEmpty()) {
                            Toast.makeText(context, "未能解析为有效短视频源", Toast.LENGTH_SHORT).show()
                        } else {
                            val count = DouyinStore.upsertSources(parsed)
                            parsed.forEach { DouyinFeedCoordinator.invalidateSourceCaches(it.id) }
                            showPasteDialog = false
                            pasteInput = ""
                            Toast.makeText(context, "成功导入 $count 个短视频源", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("解析并导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("取消") }
            },
        )
    }

    // 手动 Cookie 配置弹窗
    cookieDialogSource?.let { src ->
        val existing = accounts[src.id] ?: ShortVideoAccount(sourceId = src.id)
        var cookieText by remember(src.id) { mutableStateOf(existing.cookie) }
        var nickText by remember(src.id) { mutableStateOf(existing.nickname) }

        AlertDialog(
            onDismissRequest = { cookieDialogSource = null },
            title = { Text("${src.name} · 账号 Cookie 凭证") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "配置登录 Cookie 后可解锁个性化推荐流、关注流、高清码率与完整评论区（仅保存在本机）。",
                        fontSize = 12.sp,
                        color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = nickText,
                        onValueChange = { nickText = it },
                        label = { Text("备注昵称（选填）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cookieText,
                        onValueChange = { cookieText = it },
                        label = { Text("Cookie 字符串") },
                        placeholder = { Text("sessionid=...; ttwid=...; odin_tt=...") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = cookieText.trim()
                        if (trimmed.isEmpty()) {
                            DouyinStore.clearAccount(src.id)
                        } else {
                            DouyinStore.saveAccount(
                                ShortVideoAccount(
                                    sourceId = src.id,
                                    cookie = trimmed,
                                    nickname = nickText.trim().ifBlank { "已配置凭证" },
                                ),
                            )
                            if (src.loginUrl.isNotBlank()) {
                                JsShortVideoSandbox.syncSavedCookiesToWebKit(src.id, src.loginUrl)
                            }
                        }
                        DouyinFeedCoordinator.invalidateSourceCaches(src.id)
                        cookieDialogSource = null
                        Toast.makeText(context, "已更新 ${src.name} 账号凭证", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                Row {
                    if (existing.isLoggedIn) {
                        TextButton(
                            onClick = {
                                DouyinStore.clearAccount(src.id)
                                DouyinFeedCoordinator.invalidateSourceCaches(src.id)
                                cookieDialogSource = null
                                Toast.makeText(context, "已清除登录凭证", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Text("退出清空", color = scheme.error)
                        }
                    }
                    TextButton(onClick = { cookieDialogSource = null }) { Text("取消") }
                }
            },
        )
    }

    // 内置官方网页扫码 / H5 登录捕获器
    webLoginSource?.let { src ->
        OfficialWebLoginDialog(
            source = src,
            onCaptured = { capturedCookie ->
                DouyinStore.saveAccount(
                    ShortVideoAccount(
                        sourceId = src.id,
                        cookie = capturedCookie,
                        nickname = "网页已登录",
                    ),
                )
                DouyinFeedCoordinator.invalidateSourceCaches(src.id)
                webLoginSource = null
                Toast.makeText(context, "${src.name} 登录凭证已同步生效", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { webLoginSource = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceItemCard(
    source: ShortVideoSource,
    account: ShortVideoAccount,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenWebLogin: () -> Unit,
    onOpenCookieEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = remember(source.accentColorHex) { parseSourceAccentColor(source.accentColorHex) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(15.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = source.name,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(8.dp))
            // 横向紧凑版本号与类型胶囊（防止窄屏折成竖条）
            Text(
                text = "${source.kind.label} · v${source.version}",
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(scheme.onSurface.copy(alpha = 0.06f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            Switch(
                checked = source.enabled,
                onCheckedChange = onToggleEnabled,
            )
        }

        if (source.description.isNotBlank()) {
            Text(
                text = source.description,
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 健康状态与登录状态标签
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (source.healthStatus != ShortVideoHealthStatus.UNTESTED) {
                val statusColor = if (source.healthStatus == ShortVideoHealthStatus.HEALTHY) {
                    Color(0xFF16A34A)
                } else {
                    scheme.error
                }
                Text(
                    text = "${source.healthStatus.label} ${source.healthLatencyMs}ms · ${source.healthMessage}",
                    color = statusColor,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            if (account.isLoggedIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF16A34A), modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = account.nickname.ifBlank { "已登录" },
                        color = Color(0xFF16A34A),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (source.loginUrl.isNotBlank()) {
                FilledTonalButton(
                    onClick = onOpenWebLogin,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Icon(Icons.Rounded.Language, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (account.isLoggedIn) "重新网页登录" else "网页扫码/登录", fontSize = 12.sp)
                }
            }
            OutlinedButton(
                onClick = onOpenCookieEdit,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(Icons.Rounded.Cookie, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (account.isLoggedIn) "编辑 Cookie" else "填写 Cookie", fontSize = 12.sp)
            }
            TextButton(
                onClick = onDelete,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(Icons.Rounded.DeleteOutline, null, tint = scheme.error, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("移除", fontSize = 12.sp, color = scheme.error)
            }
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface)
            Text(subtitle, fontSize = 11.5.sp, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OfficialWebLoginDialog(
    source: ShortVideoSource,
    onCaptured: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var desktopMode by remember { mutableStateOf(true) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun collectCurrentCookies(): String {
        val cm = CookieManager.getInstance()
        val urls = buildList {
            add(source.loginUrl)
            source.cookieDomains.forEach { d ->
                val host = d.trim().trimStart('.')
                if (host.isNotEmpty()) add("https://$host/")
            }
        }
        val merged = LinkedHashMap<String, String>()
        urls.forEach { u ->
            cm.getCookie(u)?.split(';')?.forEach { seg ->
                val pair = seg.trim()
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    merged[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            color = scheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭")
                    }
                    Text(
                        text = "${source.name} 登录",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            desktopMode = !desktopMode
                            webViewRef?.apply {
                                settings.userAgentString = if (desktopMode) {
                                    DouyinHttp.DEFAULT_UA_DESKTOP
                                } else {
                                    DouyinHttp.DEFAULT_UA_MOBILE
                                }
                                settings.useWideViewPort = desktopMode
                                settings.loadWithOverviewMode = desktopMode
                                loadUrl(source.loginUrl)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (desktopMode) Icons.Rounded.PhoneAndroid else Icons.Rounded.DesktopWindows,
                            contentDescription = "切换桌面扫码/手机网页",
                        )
                    }
                    Button(
                        onClick = {
                            CookieManager.getInstance().flush()
                            val ck = collectCurrentCookies()
                            if (ck.isBlank()) {
                                Toast.makeText(context, "尚未检测到有效 Cookie，请先完成登录", Toast.LENGTH_SHORT).show()
                            } else {
                                onCaptured(ck)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("完成并提取凭证", fontSize = 12.5.sp)
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = desktopMode
                            settings.loadWithOverviewMode = desktopMode
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.userAgentString = if (desktopMode) {
                                DouyinHttp.DEFAULT_UA_DESKTOP
                            } else {
                                DouyinHttp.DEFAULT_UA_MOBILE
                            }
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    CookieManager.getInstance().flush()
                                }
                            }
                            loadUrl(source.loginUrl)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
