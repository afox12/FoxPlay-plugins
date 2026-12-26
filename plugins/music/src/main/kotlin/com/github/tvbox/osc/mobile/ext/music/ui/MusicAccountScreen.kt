package com.github.tvbox.osc.mobile.ext.music.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import com.github.tvbox.osc.mobile.ext.music.provider.MusicPlatformProvider
import com.github.tvbox.osc.mobile.ext.music.provider.MusicProviders
import com.github.tvbox.osc.mobile.ext.music.provider.QrLoginSession
import com.github.tvbox.osc.mobile.ext.music.provider.QrPollStatus
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicAccountScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts by MusicStore.accounts.collectAsStateWithLifecycle()

    var webLoginProvider by remember { mutableStateOf<MusicPlatformProvider?>(null) }
    var qrLoginProvider by remember { mutableStateOf<MusicPlatformProvider?>(null) }
    var cookieDialogProvider by remember { mutableStateOf<MusicPlatformProvider?>(null) }
    var showSubsonicDialog by remember { mutableStateOf(false) }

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
                text = "音乐账号与官方登录",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    text = "默认无需任何后端即可直连官方接口同步「我喜欢」、自建歌单、每日推荐与 VIP 高品质音频流；也可为各平台选填自建 API 服务地址。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            items(count = MusicProviders.all.size) { index ->
                val provider = MusicProviders.all[index]
                val account = accounts[provider.id] ?: MusicAccount(platformId = provider.id)
                PlatformAccountCard(
                    provider = provider,
                    account = account,
                    onOpenWebLogin = { webLoginProvider = provider },
                    onOpenQrLogin = { qrLoginProvider = provider },
                    onOpenCookieAndApi = {
                        if (provider.id == "subsonic") showSubsonicDialog = true
                        else cookieDialogProvider = provider
                    },
                    onRefreshVerify = {
                        scope.launch {
                            runCatching {
                                val refreshed = provider.verifyAccount(
                                    cookie = account.cookie,
                                    apiBaseUrl = account.apiBaseUrl,
                                    username = account.username,
                                    secret = account.secret,
                                )
                                MusicStore.saveAccount(refreshed)
                                Toast.makeText(context, "${provider.displayName} 账号状态正常", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, "校验失败：${it.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onLogout = {
                        MusicStore.logoutAccount(provider.id)
                        if (provider.cookieDomains.isNotEmpty()) {
                            runCatching { CookieManager.getInstance().removeAllCookies(null) }
                        }
                        Toast.makeText(context, "已退出 ${provider.displayName}", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    webLoginProvider?.let { provider ->
        val currentAcc = accounts[provider.id] ?: MusicAccount(platformId = provider.id)
        OfficialWebLoginDialog(
            provider = provider,
            apiBaseUrl = currentAcc.apiBaseUrl,
            onDismiss = { webLoginProvider = null },
            onLoggedIn = { verified ->
                MusicStore.saveAccount(verified)
                webLoginProvider = null
                Toast.makeText(context, "已登录 ${provider.displayName}：${verified.nickname}", Toast.LENGTH_SHORT).show()
            },
        )
    }

    qrLoginProvider?.let { provider ->
        val currentAcc = accounts[provider.id] ?: MusicAccount(platformId = provider.id)
        QrLoginDialog(
            provider = provider,
            apiBaseUrl = currentAcc.apiBaseUrl,
            onDismiss = { qrLoginProvider = null },
            onLoggedIn = { verified ->
                MusicStore.saveAccount(verified)
                qrLoginProvider = null
                Toast.makeText(context, "扫码登录成功：${verified.nickname}", Toast.LENGTH_SHORT).show()
            },
        )
    }

    cookieDialogProvider?.let { provider ->
        val currentAcc = accounts[provider.id] ?: MusicAccount(platformId = provider.id)
        CookieAndApiConfigDialog(
            provider = provider,
            initialCookie = currentAcc.cookie,
            initialApiUrl = currentAcc.apiBaseUrl,
            onDismiss = { cookieDialogProvider = null },
            onSaved = { updated ->
                MusicStore.saveAccount(updated)
                cookieDialogProvider = null
                Toast.makeText(
                    context,
                    if (updated.isLoggedIn) "已保存并验证 ${updated.nickname}" else "已保存接口地址设置",
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    if (showSubsonicDialog) {
        val currentAcc = accounts["subsonic"] ?: MusicAccount(platformId = "subsonic")
        SubsonicLoginDialog(
            initial = currentAcc,
            onDismiss = { showSubsonicDialog = false },
            onConnected = { verified ->
                MusicStore.saveAccount(verified)
                showSubsonicDialog = false
                Toast.makeText(context, "已连接 ${verified.nickname}", Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformAccountCard(
    provider: MusicPlatformProvider,
    account: MusicAccount,
    onOpenWebLogin: () -> Unit,
    onOpenQrLogin: () -> Unit,
    onOpenCookieAndApi: () -> Unit,
    onRefreshVerify: () -> Unit,
    onLogout: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainer,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(scheme.primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (account.isLoggedIn && account.avatarUrl.isNotBlank()) {
                        AsyncImage(
                            model = account.avatarUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = if (provider.id == "subsonic") Icons.Rounded.Cloud else Icons.Rounded.Person,
                            contentDescription = null,
                            tint = scheme.primary,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(provider.displayName, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        if (account.isLoggedIn) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        if (account.vipLabel.isNotBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = account.vipLabel,
                                fontSize = 11.sp,
                                color = scheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(scheme.primary.copy(alpha = 0.14f))
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        text = if (account.isLoggedIn) "已登录：${account.nickname}" else "未登录账号",
                        fontSize = 13.sp,
                        color = scheme.onSurfaceVariant,
                    )
                    if (account.apiBaseUrl.isNotBlank()) {
                        Text(
                            text = "网关：${account.apiBaseUrl}",
                            fontSize = 11.sp,
                            color = scheme.primary.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (provider.officialWebLoginUrl != null) {
                    Button(onClick = onOpenWebLogin, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                        Icon(Icons.Rounded.Language, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("官方网页登录", fontSize = 13.sp)
                    }
                }
                if (provider.supportsQrLogin) {
                    FilledTonalButton(onClick = onOpenQrLogin, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                        Icon(Icons.Rounded.QrCode2, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("扫码登录", fontSize = 13.sp)
                    }
                }
                OutlinedButton(onClick = onOpenCookieAndApi, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    Icon(
                        if (provider.id == "subsonic") Icons.Rounded.SettingsEthernet else Icons.Rounded.Cookie,
                        null,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (provider.id == "subsonic") (if (account.isLoggedIn) "修改服务器" else "连接服务器")
                        else "Cookie / 自建API",
                        fontSize = 13.sp,
                    )
                }
                if (account.isLoggedIn) {
                    OutlinedButton(onClick = onRefreshVerify, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("校验", fontSize = 13.sp)
                    }
                    TextButton(onClick = onLogout) {
                        Icon(Icons.Rounded.Logout, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("退出", fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun OfficialWebLoginDialog(
    provider: MusicPlatformProvider,
    apiBaseUrl: String,
    onDismiss: () -> Unit,
    onLoggedIn: (MusicAccount) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var desktopMode by remember { mutableStateOf(true) }
    var verifying by remember { mutableStateOf(false) }
    var statusHint by remember { mutableStateOf("在下方官方页面完成登录（手机号/扫码/QQ/微信）后会自动识别登录态") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun collectDomainCookies(): String {
        val cm = CookieManager.getInstance()
        val combined = LinkedHashMap<String, String>()
        provider.cookieDomains.forEach { domain ->
            val raw = cm.getCookie(domain).orEmpty()
            combined.putAll(MusicHttp.parseCookieMap(raw))
        }
        return combined.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun tryCaptureLogin(manual: Boolean) {
        if (verifying) return
        val cookie = collectDomainCookies()
        if (!provider.hasAuthCookie(cookie)) {
            if (manual) statusHint = "尚未检测到有效登录 Cookie，请先在页面内完成登录"
            return
        }
        verifying = true
        statusHint = "检测到登录凭证，正在同步账号信息…"
        scope.launch {
            runCatching {
                provider.verifyAccount(cookie = cookie, apiBaseUrl = apiBaseUrl)
            }.onSuccess { acc ->
                verifying = false
                onLoggedIn(acc)
            }.onFailure { err ->
                verifying = false
                if (manual) statusHint = "校验未通过：${err.message}"
            }
        }
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1_800L)
            tryCaptureLogin(manual = false)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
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
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "关闭")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("${provider.displayName} 官方网页登录", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(statusHint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    IconButton(onClick = {
                        desktopMode = !desktopMode
                        webViewRef?.let { wv ->
                            wv.settings.userAgentString = if (desktopMode) MusicHttp.DEFAULT_UA else null
                            wv.settings.useWideViewPort = desktopMode
                            wv.settings.loadWithOverviewMode = desktopMode
                            wv.loadUrl(provider.officialWebLoginUrl ?: "about:blank")
                        }
                    }) {
                        Icon(
                            if (desktopMode) Icons.Rounded.PhoneAndroid else Icons.Rounded.DesktopWindows,
                            contentDescription = "切换桌面/手机版网页",
                        )
                    }
                    TextButton(
                        enabled = !verifying,
                        onClick = { tryCaptureLogin(manual = true) },
                    ) {
                        Text(if (verifying) "验证中…" else "提取账号")
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = desktopMode
                            settings.loadWithOverviewMode = desktopMode
                            if (desktopMode) settings.userAgentString = MusicHttp.DEFAULT_UA
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    cm.flush()
                                    tryCaptureLogin(manual = false)
                                }
                            }
                            loadUrl(provider.officialWebLoginUrl ?: "about:blank")
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }
}

@Composable
private fun QrLoginDialog(
    provider: MusicPlatformProvider,
    apiBaseUrl: String,
    onDismiss: () -> Unit,
    onLoggedIn: (MusicAccount) -> Unit,
) {
    var session by remember { mutableStateOf<QrLoginSession?>(null) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var statusText by remember { mutableStateOf("正在获取官方登录二维码…") }
    var reloadTick by remember { mutableStateOf(0) }

    LaunchedEffect(reloadTick) {
        session = null
        qrBitmap = null
        statusText = "正在获取官方登录二维码…"
        val created = runCatching { provider.createQrSession(apiBaseUrl) }.getOrElse {
            statusText = "二维码生成失败：${it.message}"
            return@LaunchedEffect
        }
        if (created == null) {
            statusText = "该平台不支持二维码登录"
            return@LaunchedEffect
        }
        session = created
        qrBitmap = generateQrBitmap(created.qrContent, 520)
        statusText = "请打开 ${provider.displayName} 手机 App 扫一扫"

        while (isActive) {
            delay(2_200L)
            when (val poll = provider.pollQrSession(created, apiBaseUrl)) {
                is QrPollStatus.WaitingScan -> statusText = "请使用 ${provider.displayName} App 扫码"
                is QrPollStatus.WaitingConfirm -> {
                    val who = poll.nickname.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                    statusText = "扫码成功$who，请在手机上点击确认授权"
                }
                is QrPollStatus.Expired -> {
                    statusText = "二维码已过期，请点击刷新重试"
                    break
                }
                is QrPollStatus.Authorized -> {
                    statusText = "授权成功，正在获取账号信息…"
                    runCatching {
                        provider.verifyAccount(cookie = poll.cookie, apiBaseUrl = apiBaseUrl)
                    }.onSuccess { acc ->
                        onLoggedIn(acc)
                        return@LaunchedEffect
                    }.onFailure { err ->
                        statusText = "Cookie 校验失败：${err.message}"
                    }
                    break
                }
                is QrPollStatus.Error -> {
                    statusText = poll.message
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${provider.displayName} 扫码登录") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(androidx.compose.ui.graphics.Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = qrBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "登录二维码",
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(statusText, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { reloadTick++ }) { Text("刷新二维码") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun CookieAndApiConfigDialog(
    provider: MusicPlatformProvider,
    initialCookie: String,
    initialApiUrl: String,
    onDismiss: () -> Unit,
    onSaved: (MusicAccount) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var cookieInput by remember { mutableStateOf(initialCookie) }
    var apiInput by remember { mutableStateOf(initialApiUrl) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("${provider.displayName} 凭证与 API 配置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = apiInput,
                    onValueChange = { apiInput = it; errorMsg = null },
                    label = { Text("可选：自建 API 地址（留空即本机直连官方）") },
                    placeholder = { Text("如 https://ncm-api.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cookieInput,
                    onValueChange = { cookieInput = it; errorMsg = null },
                    label = {
                        Text(
                            if (provider.id == "netease") "官方 Cookie（含 MUSIC_U=...）"
                            else "官方 Cookie（含 uin=...; qm_keyst=...）",
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (errorMsg != null) {
                    Text(errorMsg.orEmpty(), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    val trimmedCookie = cookieInput.trim()
                    val trimmedApi = apiInput.trim().trimEnd('/')
                    if (trimmedCookie.isEmpty()) {
                        onSaved(MusicAccount(platformId = provider.id, apiBaseUrl = trimmedApi))
                        return@Button
                    }
                    busy = true
                    errorMsg = null
                    scope.launch {
                        runCatching {
                            provider.verifyAccount(cookie = trimmedCookie, apiBaseUrl = trimmedApi)
                        }.onSuccess { acc ->
                            busy = false
                            onSaved(acc)
                        }.onFailure { err ->
                            busy = false
                            errorMsg = err.message ?: "Cookie 验证失败"
                        }
                    }
                },
            ) {
                Text(if (busy) "验证中…" else "保存并验证")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun SubsonicLoginDialog(
    initial: MusicAccount,
    onDismiss: () -> Unit,
    onConnected: (MusicAccount) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(initial.apiBaseUrl) }
    var username by remember { mutableStateOf(initial.username) }
    var password by remember { mutableStateOf(initial.secret) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("连接 Navidrome / Subsonic 音乐服") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it; errorMsg = null },
                    label = { Text("服务器地址") },
                    placeholder = { Text("https://music.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; errorMsg = null },
                    label = { Text("账号用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorMsg = null },
                    label = { Text("密码") },
                    visualTransformation = PasswordVisualTransformation(),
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
                enabled = !busy,
                onClick = {
                    busy = true
                    errorMsg = null
                    scope.launch {
                        runCatching {
                            MusicProviders.subsonic.verifyAccount(
                                cookie = "",
                                apiBaseUrl = serverUrl,
                                username = username,
                                secret = password,
                            )
                        }.onSuccess { acc ->
                            busy = false
                            onConnected(acc)
                        }.onFailure { err ->
                            busy = false
                            errorMsg = err.message ?: "连接失败"
                        }
                    }
                },
            ) {
                Text(if (busy) "连接中…" else "测试并保存")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    bmp
}.getOrNull()
