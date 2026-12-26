package com.github.tvbox.osc.mobile.ext.emby.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyAuthMode
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPreferencesState
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerProbeResult
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyTranscodeProfile
import com.github.tvbox.osc.mobile.ext.emby.model.MediaServerKind
import com.github.tvbox.osc.mobile.ext.emby.model.QuickConnectSession
import com.github.tvbox.osc.mobile.ext.emby.model.normalizeServerUrl
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import com.github.tvbox.osc.mobile.ui.adaptive.ReadableWidth
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import com.github.tvbox.osc.mobile.ui.adaptive.horizontalSafePadding
import com.github.tvbox.osc.mobile.ui.adaptive.readableWidth
import com.github.tvbox.osc.mobile.ui.adaptive.windowLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Emby / Jellyfin 多服务器管理与偏好设置页面：
 * - 自适应竖屏、横屏、平板、折叠屏、分屏与悬浮小窗（宽屏自动左右双栏，窄屏居中限宽，自动避让挖孔与系统栏）
 */
@Composable
fun EmbyServersScreen(
    onBack: () -> Unit,
    onOpenHome: (() -> Unit)? = null,
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val splitColumns = layout.split && layout.widthDp >= 640

    LaunchedEffect(Unit) { EmbyStore.init(context) }

    val servers by EmbyStore.servers.collectAsStateWithLifecycle()
    val prefs by EmbyStore.prefs.collectAsStateWithLifecycle()

    val pingStatus = remember { mutableStateMapOf<String, String>() }
    var editingServer by remember { mutableStateOf<EmbyServerAccount?>(null) }
    var showEditorSheet by remember { mutableStateOf(false) }

    val activeId = EmbyStore.activeServer()?.id

    Column(
        modifier = Modifier
            .fillMaxSize()
            .horizontalSafePadding()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶栏（跟随正文最大宽度居中对齐）
        Row(
            modifier = Modifier
                .readableWidth(if (splitColumns) 1200.dp else ReadableWidth)
                .padding(horizontal = 8.dp, vertical = if (layout.shortHeight) 3.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = scheme.onSurface)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Emby / Jellyfin 媒体库",
                    fontSize = if (layout.shortHeight) 16.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!layout.shortHeight) {
                    Text(
                        text = "多服务器连接、Quick Connect 与播放同步设置",
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(scheme.primary)
                    .clickable {
                        editingServer = null
                        showEditorSheet = true
                    }
                    .padding(horizontal = 13.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "添加服务器",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onPrimary,
                )
            }
            Spacer(Modifier.width(8.dp))
        }

        if (splitColumns) {
            // 横屏 / 宽屏双栏布局：左栏服务器列表，右栏全局偏好（各自独立滚动）
            Row(
                modifier = Modifier
                    .weight(1f)
                    .readableWidth(1200.dp)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                LazyColumn(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "section_servers") {
                        Text(
                            text = "已配置的媒体服务器 (${servers.size})",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (servers.isEmpty()) {
                        item(key = "empty_servers") { EmptyServersPlaceholder() }
                    } else {
                        items(servers, key = { it.id }) { srv ->
                            ServerAccountCard(
                                server = srv,
                                isActiveServer = srv.id == activeId,
                                pingLabel = pingStatus[srv.id],
                                onSelectActive = {
                                    EmbyStore.setActiveServer(srv.id)
                                    Toast.makeText(context, "已切换至：${srv.displayName}", Toast.LENGTH_SHORT).show()
                                    onOpenHome?.invoke()
                                },
                                onPing = {
                                    pingStatus[srv.id] = "测速中…"
                                    scope.launch {
                                        runCatching { EmbyApiClient.pingServer(srv) }
                                            .onSuccess { ms -> pingStatus[srv.id] = "${ms} ms · 在线" }
                                            .onFailure { err -> pingStatus[srv.id] = "不可达：${err.message?.take(22)}" }
                                    }
                                },
                                onEdit = {
                                    editingServer = srv
                                    showEditorSheet = true
                                },
                                onDelete = {
                                    EmbyStore.removeServer(srv.id)
                                    Toast.makeText(context, "已移除 ${srv.displayName}", Toast.LENGTH_SHORT).show()
                                },
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(0.46f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "交互与全局联动偏好",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                    )
                    EmbyPreferencesCard(prefs)
                }
            }
        } else {
            // 竖屏 / 窄窗单列居中限宽布局
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .readableWidth(ReadableWidth),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "section_servers") {
                    Text(
                        text = "已配置的媒体服务器 (${servers.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (servers.isEmpty()) {
                    item(key = "empty_servers") { EmptyServersPlaceholder() }
                } else {
                    items(servers, key = { it.id }) { srv ->
                        ServerAccountCard(
                            server = srv,
                            isActiveServer = srv.id == activeId,
                            pingLabel = pingStatus[srv.id],
                            onSelectActive = {
                                EmbyStore.setActiveServer(srv.id)
                                Toast.makeText(context, "已切换至：${srv.displayName}", Toast.LENGTH_SHORT).show()
                                onOpenHome?.invoke()
                            },
                            onPing = {
                                pingStatus[srv.id] = "测速中…"
                                scope.launch {
                                    runCatching { EmbyApiClient.pingServer(srv) }
                                        .onSuccess { ms -> pingStatus[srv.id] = "${ms} ms · 在线" }
                                        .onFailure { err -> pingStatus[srv.id] = "不可达：${err.message?.take(22)}" }
                                }
                            },
                            onEdit = {
                                editingServer = srv
                                showEditorSheet = true
                            },
                            onDelete = {
                                EmbyStore.removeServer(srv.id)
                                Toast.makeText(context, "已移除 ${srv.displayName}", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }
                }
                item(key = "section_prefs") {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "交互与全局联动偏好",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                    )
                }
                item(key = "prefs_card") {
                    EmbyPreferencesCard(prefs)
                }
            }
        }
    }

    if (showEditorSheet) {
        ServerEditorSheet(
            existing = editingServer,
            onDismiss = { showEditorSheet = false },
            onSaved = { saved ->
                EmbyStore.upsertServer(saved, makeActive = true)
                showEditorSheet = false
                Toast.makeText(context, "已连接 ${saved.displayName} (${saved.username})", Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@Composable
private fun EmptyServersPlaceholder() {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.Dns,
            contentDescription = null,
            tint = scheme.primary,
            modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "暂未添加 Emby 或 Jellyfin 服务器",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "点击右上角「添加服务器」连接家庭 NAS、远程媒体中心或 Emby 共享服。",
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EmbyPreferencesCard(prefs: EmbyPreferencesState) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surfaceContainerLow)
            .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
    ) {
        SettingSwitchRow(
            title = "显示导航栏「媒体库」入口",
            subtitle = "开启后在应用底栏/侧边导航常驻 Emby/Jellyfin 专属媒体中心页签",
            checked = prefs.showNavTab,
            onCheckedChange = { checked -> EmbyStore.updatePrefs { it.copy(showNavTab = checked) } },
        )
        HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))
        SettingSwitchRow(
            title = "启动软件时默认进入媒体库",
            subtitle = "打开 Koreplay 直接展示当前激活的 Emby / Jellyfin 媒体中心",
            checked = prefs.openAtStartup,
            onCheckedChange = { checked -> EmbyStore.updatePrefs { it.copy(openAtStartup = checked) } },
        )
        HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))
        SettingSwitchRow(
            title = "点击海报直接进入全屏播放器",
            subtitle = "关闭时点击海报先展示媒体库富详情抽屉（查看规格、分季与收藏）；开启则秒进播放器",
            checked = prefs.directPlayOnTap,
            onCheckedChange = { checked -> EmbyStore.updatePrefs { it.copy(directPlayOnTap = checked) } },
        )
        HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))
        SettingSwitchRow(
            title = "实时回传观看进度至服务端",
            subtitle = "播放期间自动同步进度与已看状态到 Emby / Jellyfin，跨设备无缝续播",
            checked = prefs.syncWatchProgress,
            onCheckedChange = { checked -> EmbyStore.updatePrefs { it.copy(syncWatchProgress = checked) } },
        )
        HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant.copy(alpha = 0.35f))
        SettingSwitchRow(
            title = "作为 TMDB 详情页优先播放源",
            subtitle = "在 TMDB 页面点击播放且未绑定站源时，优先检索当前激活的 Emby / Jellyfin 媒体库",
            checked = prefs.preferGlobalPlaySource,
            onCheckedChange = { checked -> EmbyStore.updatePrefs { it.copy(preferGlobalPlaySource = checked) } },
        )
    }
}

@Composable
private fun ServerAccountCard(
    server: EmbyServerAccount,
    isActiveServer: Boolean,
    pingLabel: String?,
    onSelectActive: () -> Unit,
    onPing: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val brandColor = server.kind.brandColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isActiveServer) brandColor.copy(alpha = 0.08f) else scheme.surfaceContainerLow,
            )
            .border(
                width = if (isActiveServer) 1.2.dp else 0.6.dp,
                color = if (isActiveServer) brandColor.copy(alpha = 0.55f) else scheme.outlineVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onSelectActive)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ServerKindBadge(server.kind)
            Spacer(Modifier.width(8.dp))
            Text(
                text = server.displayName,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isActiveServer) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(brandColor.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = brandColor,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "当前使用",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = brandColor,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = server.baseUrl,
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(4.dp))
        val detailInfo = buildList {
            if (server.username.isNotBlank()) add("账号：${server.username}")
            if (server.serverVersion.isNotBlank()) add("v${server.serverVersion}")
            add(server.defaultProfile.shortLabel)
            if (server.exposeAsGlobalSource) add("全局站源已开启")
        }.joinToString(" · ")
        Text(
            text = detailInfo,
            fontSize = 11.sp,
            color = scheme.onSurfaceVariant.copy(alpha = 0.85f),
        )

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(scheme.surfaceContainerHigh)
                    .clickable(onClick = onPing)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = pingLabel ?: "连通测速",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
            }

            Spacer(Modifier.weight(1f))

            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "编辑",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除",
                    tint = Color(0xFFEF4444),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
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
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerEditorSheet(
    existing: EmbyServerAccount?,
    onDismiss: () -> Unit,
    onSaved: (EmbyServerAccount) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val layout = windowLayout()
    val maxSheetHeight = adaptiveSheetHeight(0.90f, 0.94f)

    var selectedKindHint by remember { mutableStateOf<MediaServerKind?>(existing?.kind) }
    var baseUrlInput by remember { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var serverNameInput by remember { mutableStateOf(existing?.name.orEmpty()) }
    var authMode by remember { mutableStateOf(existing?.authMode ?: EmbyAuthMode.PASSWORD) }

    var usernameInput by remember { mutableStateOf(existing?.username.orEmpty()) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    var apiKeyInput by remember {
        mutableStateOf(if (existing?.authMode == EmbyAuthMode.API_KEY) existing.accessToken else "")
    }
    var apiKeyUserHint by remember {
        mutableStateOf(if (existing?.authMode == EmbyAuthMode.API_KEY) existing.username else "")
    }

    var showAdvanced by remember {
        mutableStateOf(
            existing?.playbackBaseUrl?.isNotBlank() == true ||
                existing?.customHeaders?.isNotEmpty() == true,
        )
    }
    var playbackBaseUrlInput by remember { mutableStateOf(existing?.playbackBaseUrl.orEmpty()) }
    var defaultProfile by remember { mutableStateOf(existing?.defaultProfile ?: EmbyTranscodeProfile.DIRECT) }
    var exposeAsGlobalSource by remember { mutableStateOf(existing?.exposeAsGlobalSource ?: true) }
    var customHeadersText by remember {
        mutableStateOf(
            existing?.customHeaders?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty(),
        )
    }

    var probeResult by remember { mutableStateOf<EmbyServerProbeResult?>(null) }
    var probing by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }

    var qcSession by remember { mutableStateOf<QuickConnectSession?>(null) }
    var qcPollingJob by remember { mutableStateOf<Job?>(null) }
    val tempDeviceId = remember { existing?.deviceId ?: UUID.randomUUID().toString().replace("-", "") }

    DisposableEffect(Unit) {
        onDispose { qcPollingJob?.cancel() }
    }

    fun parseCustomHeaders(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        customHeadersText.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    fun finalizeAccount(authed: EmbyServerAccount): EmbyServerAccount =
        authed.copy(
            name = serverNameInput.trim().ifBlank { authed.name },
            playbackBaseUrl = playbackBaseUrlInput.trim().let { if (it.isBlank()) "" else normalizeServerUrl(it) },
            defaultProfile = defaultProfile,
            exposeAsGlobalSource = exposeAsGlobalSource,
            customHeaders = parseCustomHeaders(),
        )

    ModalBottomSheet(
        onDismissRequest = {
            qcPollingJob?.cancel()
            onDismiss()
        },
        containerColor = scheme.surface,
        sheetMaxWidth = 720.dp,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .horizontalSafePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(38.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(scheme.outlineVariant),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (existing == null) "连接 Emby / Jellyfin" else "编辑：${existing.displayName}",
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val options: List<Pair<String, MediaServerKind?>> = listOf(
                        "自动" to null,
                        "Emby" to MediaServerKind.EMBY,
                        "Jellyfin" to MediaServerKind.JELLYFIN,
                    )
                    options.forEach { (label, kindVal) ->
                        val selected = selectedKindHint == kindVal
                        val accent = kindVal?.brandColor() ?: scheme.primary
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) accent.copy(alpha = 0.16f) else scheme.surfaceContainerHigh)
                                .border(0.8.dp, if (selected) accent else Color.Transparent, RoundedCornerShape(999.dp))
                                .clickable { selectedKindHint = kindVal }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) accent else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = baseUrlInput,
                    onValueChange = { baseUrlInput = it; errorMessage = "" },
                    label = { Text("服务器地址 (含端口或反代路径)") },
                    placeholder = { Text("http://192.168.1.10:8096") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .height(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.surfaceContainerHigh)
                        .border(0.6.dp, scheme.outlineVariant, RoundedCornerShape(12.dp))
                        .clickable(enabled = !probing && baseUrlInput.isNotBlank()) {
                            probing = true
                            errorMessage = ""
                            scope.launch {
                                runCatching { EmbyApiClient.probeServer(baseUrlInput, parseCustomHeaders()) }
                                    .onSuccess { res ->
                                        probeResult = res
                                        baseUrlInput = res.canonicalBaseUrl
                                        if (serverNameInput.isBlank()) serverNameInput = res.serverName
                                        if (selectedKindHint == null) selectedKindHint = res.kind
                                    }
                                    .onFailure { err -> errorMessage = err.message ?: "探测失败" }
                                probing = false
                            }
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (probing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("探测", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = scheme.primary)
                    }
                }
            }

            probeResult?.let { info ->
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ServerKindBadge(info.kind)
                    Text(
                        text = "${info.serverName} · v${info.version} · ${info.latencyMs}ms" +
                            if (info.quickConnectEnabled) " · 支持 Quick Connect" else "",
                        fontSize = 11.sp,
                        color = EmbyEmerald,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = serverNameInput,
                onValueChange = { serverNameInput = it },
                label = { Text("显示名称 (选填，留空自动读取服务器名)") },
                placeholder = { Text("家庭 NAS / 影视库") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))

            // 登录方式切换
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceContainerHigh)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                EmbyAuthMode.entries.forEach { mode ->
                    val selected = authMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) scheme.surface else Color.Transparent)
                            .clickable {
                                authMode = mode
                                errorMessage = ""
                                if (mode != EmbyAuthMode.QUICK_CONNECT) qcPollingJob?.cancel()
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mode.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            when (authMode) {
                EmbyAuthMode.PASSWORD -> {
                    if (layout.split) {
                        // 横屏宽窗时用户名与密码并排两列，避免被软键盘顶出视野
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = usernameInput,
                                onValueChange = { usernameInput = it; errorMessage = "" },
                                label = { Text("用户名") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = passwordInput,
                                onValueChange = { passwordInput = it; errorMessage = "" },
                                label = { Text("密码 (免密可空)") },
                                singleLine = true,
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = null,
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = usernameInput,
                            onValueChange = { usernameInput = it; errorMessage = "" },
                            label = { Text("用户名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it; errorMessage = "" },
                            label = {
                                Text(if (existing != null) "密码 (若不修改账号且为免密账户可留空)" else "密码 (免密账户可留空)")
                            },
                            singleLine = true,
                            visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                    Icon(
                                        imageVector = if (passwordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                EmbyAuthMode.QUICK_CONNECT -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(scheme.surfaceContainerLow)
                            .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "Jellyfin 快速连接 (Quick Connect)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "在已登录的 Jellyfin 客户端「设置 → 快速连接」中输入下方 6 位授权码即可自动完成登录。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = scheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))

                        val session = qcSession
                        if (session != null) {
                            val formattedCode = session.code.chunked(3).joinToString(" ")
                            Text(
                                text = formattedCode,
                                fontSize = 28.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 3.sp,
                                color = JellyfinAccent,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在等待服务端确认授权…",
                                    fontSize = 12.sp,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(JellyfinAccent)
                                .clickable(enabled = baseUrlInput.isNotBlank()) {
                                    qcPollingJob?.cancel()
                                    errorMessage = ""
                                    qcPollingJob = scope.launch {
                                        val initRes = runCatching {
                                            EmbyApiClient.initiateQuickConnect(
                                                rawUrl = baseUrlInput,
                                                deviceId = tempDeviceId,
                                                customHeaders = parseCustomHeaders(),
                                            )
                                        }
                                        val (resolvedBase, started) = initRes.getOrElse { err ->
                                            errorMessage = err.message ?: "发起 Quick Connect 失败"
                                            return@launch
                                        }
                                        baseUrlInput = resolvedBase
                                        qcSession = started

                                        while (isActive) {
                                            delay(2400L)
                                            val polled = runCatching {
                                                EmbyApiClient.pollQuickConnect(
                                                    baseUrl = resolvedBase,
                                                    secret = started.secret,
                                                    deviceId = tempDeviceId,
                                                    customHeaders = parseCustomHeaders(),
                                                )
                                            }.getOrNull() ?: continue
                                            if (polled.authenticated) {
                                                submitting = true
                                                runCatching {
                                                    EmbyApiClient.authenticateWithQuickConnect(
                                                        baseUrl = resolvedBase,
                                                        secret = started.secret,
                                                        existingAccount = existing,
                                                        customHeaders = parseCustomHeaders(),
                                                    )
                                                }.onSuccess { authed ->
                                                    submitting = false
                                                    onSaved(finalizeAccount(authed))
                                                }.onFailure { err ->
                                                    submitting = false
                                                    errorMessage = err.message ?: "Quick Connect 登录失败"
                                                }
                                                break
                                            }
                                        }
                                    }
                                }
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = if (qcSession == null) "获取 6 位连接码" else "重新获取连接码",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                    }
                }

                EmbyAuthMode.API_KEY -> {
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it; errorMessage = "" },
                        label = { Text("API Key 或 AccessToken") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = apiKeyUserHint,
                        onValueChange = { apiKeyUserHint = it },
                        label = { Text("关联用户名或 UserId (选填，留空自动选择)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "高级线路与全局站源选项",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (showAdvanced) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = scheme.primary,
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = playbackBaseUrlInput,
                        onValueChange = { playbackBaseUrlInput = it },
                        label = { Text("独立播放线路地址 (选填，如直连 CDN 域名)") },
                        placeholder = { Text("留空则默认使用主服务器地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Column {
                        Text("默认起播模式", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            EmbyTranscodeProfile.entries.forEach { prof ->
                                val selected = defaultProfile == prof
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) scheme.primary else scheme.surfaceContainerHigh)
                                        .clickable { defaultProfile = prof }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = prof.shortLabel,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = customHeadersText,
                        onValueChange = { customHeadersText = it },
                        label = { Text("自定义请求头 (选填，每行 Key: Value)") },
                        placeholder = { Text("CF-Access-Client-Id: xxx") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { exposeAsGlobalSource = !exposeAsGlobalSource },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "同步至首页站源与全局聚合搜索",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = "在软件全局搜索影片时同时检索此媒体库，并支持在首页切源浏览",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = exposeAsGlobalSource, onCheckedChange = { exposeAsGlobalSource = it })
                    }
                }
            }

            if (errorMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(text = errorMessage, fontSize = 12.sp, color = Color(0xFFEF4444))
            }

            Spacer(Modifier.height(14.dp))

            if (authMode != EmbyAuthMode.QUICK_CONNECT || existing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(scheme.surfaceContainerHigh)
                            .clickable {
                                qcPollingJob?.cancel()
                                onDismiss()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("取消", fontSize = 14.sp, color = scheme.onSurfaceVariant)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1.6f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(scheme.primary)
                            .clickable(enabled = !submitting) {
                                if (baseUrlInput.isBlank()) {
                                    errorMessage = "请输入服务器地址"
                                    return@clickable
                                }
                                submitting = true
                                errorMessage = ""
                                scope.launch {
                                    val headers = parseCustomHeaders()
                                    val result = runCatching {
                                        when {
                                            existing != null && existing.isAuthenticated &&
                                                normalizeServerUrl(baseUrlInput) == existing.baseUrl &&
                                                usernameInput.trim() == existing.username &&
                                                passwordInput.isEmpty() &&
                                                (authMode != EmbyAuthMode.API_KEY || apiKeyInput.trim() == existing.accessToken) -> {
                                                existing.copy(kind = selectedKindHint ?: existing.kind)
                                            }
                                            authMode == EmbyAuthMode.API_KEY -> {
                                                EmbyApiClient.authenticateWithApiKey(
                                                    rawUrl = baseUrlInput,
                                                    apiKey = apiKeyInput,
                                                    preferredUsernameOrId = apiKeyUserHint,
                                                    preferredKind = selectedKindHint,
                                                    existingAccount = existing,
                                                    customHeaders = headers,
                                                )
                                            }
                                            else -> {
                                                EmbyApiClient.authenticateByName(
                                                    baseUrl = baseUrlInput,
                                                    username = usernameInput,
                                                    password = passwordInput,
                                                    preferredKind = selectedKindHint,
                                                    existingAccount = existing,
                                                    customHeaders = headers,
                                                )
                                            }
                                        }
                                    }
                                    submitting = false
                                    result.onSuccess { authed -> onSaved(finalizeAccount(authed)) }
                                        .onFailure { err -> errorMessage = err.message ?: "连接失败" }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (submitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = scheme.onPrimary,
                            )
                        } else {
                            Text(
                                text = if (existing == null) "连接并登录" else "保存修改",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
