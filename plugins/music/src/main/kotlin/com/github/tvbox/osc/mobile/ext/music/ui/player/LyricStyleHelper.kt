package com.github.tvbox.osc.mobile.ext.music.ui.player

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.tvbox.osc.mobile.ext.music.model.LyricLine
import com.github.tvbox.osc.mobile.ext.music.store.MusicPreferencesState
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 歌词字体解析与六维无极样式调节工作台（透明度 / 字号 / HSV 无极调色 / 字体含自定义 TTF/OTF / 字重粗细 / 描边粗细）。
 */
object LyricStyleHelper {

    val QUICK_SWATCHES = intArrayOf(
        0xFF38BDF8.toInt(), // 冰川青
        0xFF6366F1.toInt(), // 包豪斯钴蓝
        0xFFFBBF24.toInt(), // 暖琥珀
        0xFFFB7185.toInt(), // 珊瑚粉
        0xFF34D399.toInt(), // 翡翠绿
        0xFFFFFFFF.toInt(), // 纯净白
        0xFFCBD5E1.toInt(), // 雾银灰
        0xFF0F172A.toInt(), // 墨黑（浅底状态栏用）
    )

    val FONT_OPTIONS = listOf(
        "sans" to "默认无衬线",
        "serif" to "雅宋衬线",
        "rounded" to "现代圆体",
        "mono" to "等宽几何",
        "cursive" to "手写艺术",
    )

    @Volatile private var cachedCustomPath: String = ""
    @Volatile private var cachedCustomTypeface: Typeface? = null

    fun resolveBaseAndroidTypeface(prefs: MusicPreferencesState): Typeface {
        if (prefs.lyricFontFamily == "custom" && prefs.customFontPath.isNotBlank()) {
            if (cachedCustomPath == prefs.customFontPath && cachedCustomTypeface != null) {
                return cachedCustomTypeface!!
            }
            val file = File(prefs.customFontPath)
            if (file.isFile) {
                runCatching { Typeface.createFromFile(file) }.getOrNull()?.let { tf ->
                    cachedCustomPath = prefs.customFontPath
                    cachedCustomTypeface = tf
                    return tf
                }
            }
        }
        return when (prefs.lyricFontFamily) {
            "serif" -> Typeface.SERIF
            "mono" -> Typeface.MONOSPACE
            "rounded" -> runCatching { Typeface.create("sans-serif-rounded", Typeface.NORMAL) }
                .getOrDefault(Typeface.SANS_SERIF)
            "cursive" -> runCatching { Typeface.create("cursive", Typeface.NORMAL) }
                .getOrDefault(Typeface.SERIF)
            else -> Typeface.SANS_SERIF
        }
    }

    /**
     * 统一返回无二值 FakeBold 突变的原生基础 Typeface；
     * 100..900 的粗细变化完全由 [computeSteplessWeightExpandPx] 亚像素级连续矢量轮廓膨胀驱动，
     * 从而在任意系统手写体、内置静态字体与外部 TTF/OTF 上均实现 100..900 全程丝滑无极粗细调节。
     */
    fun resolveWeightedAndroidTypeface(prefs: MusicPreferencesState): Typeface =
        resolveBaseAndroidTypeface(prefs)

    fun resolveComposeFontFamily(prefs: MusicPreferencesState): FontFamily =
        FontFamily(resolveBaseAndroidTypeface(prefs))

    /**
     * 计算 100..900 无极字重对应的矢量轮廓连续膨胀半径（单位 px）。
     * `weight = 100` 为最细原笔 (`0px`)，`weight = 900` 为最粗重黑 (`0.048 * fontSizePx`)，全程线性连续无阈值跳变。
     */
    fun computeSteplessWeightExpandPx(fontSizePx: Float, weight: Int): Float {
        val t = ((weight.coerceIn(100, 900) - 100f) / 800f).coerceIn(0f, 1f)
        return fontSizePx * 0.048f * t
    }

    /** 字重变粗时同步微增字距（单位 em），防止重黑字重下相邻汉字笔画粘连 */
    fun computeSteplessLetterSpacingEm(weight: Int): Float {
        val t = ((weight.coerceIn(100, 900) - 100f) / 800f).coerceIn(0f, 1f)
        return 0.032f * t
    }

    fun applyAlpha(argb: Int, alphaMultiplier: Float): Int {
        val baseA = (argb ushr 24) and 0xff
        val effectiveBase = if (baseA == 0) 255 else baseA
        val finalA = (effectiveBase * alphaMultiplier.coerceIn(0.05f, 1f)).toInt().coerceIn(0, 255)
        return (finalA shl 24) or (argb and 0x00FFFFFF)
    }
}

/**
 * 独立可置顶悬浮的实时动态歌词预览卡：
 * 支持固定在弹窗或设置页顶部，下滑调节底部字重/描边/色彩滑块时始终保持在视野内。
 */
@Composable
fun LyricStylePreviewCard(
    prefs: MusicPreferencesState,
    previewFontTarget: Int = 0, // 0 = 播放页字号, 1 = 桌面词字号, 2 = 状态栏字号
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val appIsLight = scheme.background.luminance() > 0.5f
    var previewLightBg by remember(appIsLight) { mutableStateOf(appIsLight) }

    val fontFamily = remember(prefs.lyricFontFamily, prefs.customFontPath) {
        LyricStyleHelper.resolveComposeFontFamily(prefs)
    }
    val playedCol = Color(LyricStyleHelper.applyAlpha(prefs.lyricPlayedColor, prefs.lyricAlpha))
    val rawUnplayed = Color(prefs.lyricUnplayedColor)
    val unplayedCol = if (previewLightBg && prefs.lyricStrokeWidthDp < 0.08f && rawUnplayed.luminance() > 0.78f) {
        scheme.onSurface.copy(alpha = (0.46f * prefs.lyricAlpha).coerceIn(0.15f, 0.85f))
    } else {
        Color(LyricStyleHelper.applyAlpha(prefs.lyricUnplayedColor, prefs.lyricAlpha * 0.72f))
    }
    val strokeCol = Color(LyricStyleHelper.applyAlpha(prefs.lyricStrokeColor, prefs.lyricAlpha))

    val activeSp = when (previewFontTarget) {
        1 -> prefs.desktopLyricFontSp
        2 -> prefs.statusBarLyricFontSp
        else -> prefs.inAppLyricFontSp
    }.coerceIn(9f, 32f)
    val targetLabel = when (previewFontTarget) {
        1 -> "桌面词 %.1fsp".format(activeSp)
        2 -> "状态栏 %.1fsp".format(activeSp)
        else -> "播放页 %.1fsp".format(activeSp)
    }

    val previewLine = remember {
        LyricLine(
            timeMs = 0L,
            durationMs = 1_500L,
            text = "故事的小黄花 从出生那年就飘着",
        )
    }

    val bgBrush = if (previewLightBg) {
        Brush.horizontalGradient(
            listOf(Color(0xFFF4F6FB), Color(0xFFEAEFF8), Color(0xFFF6F8FC)),
        )
    } else {
        Brush.horizontalGradient(
            listOf(Color(0xFF141824), Color(0xFF1E293B), Color(0xFF0F172A)),
        )
    }
    val badgeFg = if (previewLightBg) Color(0xFF475569) else Color(0xFFCBD5E1)
    val badgeBg = if (previewLightBg) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.10f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .border(0.6.dp, scheme.outlineVariant.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
            .padding(top = 6.dp, bottom = 12.dp, start = 10.dp, end = 10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "实时预览 · $targetLabel · 字重 ${prefs.lyricFontWeight}",
                    fontSize = 10.5.sp,
                    color = badgeFg,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(badgeBg)
                        .clickable { previewLightBg = !previewLightBg }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (previewLightBg) "浅底 ⇄ 深底" else "深底 ⇄ 浅底",
                        fontSize = 10.sp,
                        color = badgeFg,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            KaraokeLyricLineText(
                line = previewLine,
                positionMs = 640L,
                fontSize = activeSp.sp,
                activeColor = playedCol,
                unplayedColor = unplayedCol,
                strokeColor = strokeCol,
                strokeWidthDp = prefs.lyricStrokeWidthDp,
                fontFamily = fontFamily,
                fontWeightValue = prefs.lyricFontWeight,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LyricStyleWorkbench(
    prefs: MusicPreferencesState,
    modifier: Modifier = Modifier,
    showInlinePreview: Boolean = true,
    onPreviewFontTargetChanged: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    // 0 = 已唱高亮色, 1 = 未唱底色, 2 = 描边颜色
    var colorTarget by remember { mutableIntStateOf(0) }
    // 0 = 播放页字号, 1 = 桌面词字号, 2 = 状态栏字号
    var localPreviewTarget by remember { mutableIntStateOf(0) }
    fun notifyTarget(t: Int) {
        localPreviewTarget = t
        onPreviewFontTargetChanged(t)
    }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val dest = withContext(Dispatchers.IO) {
                    val dir = File(context.applicationContext.filesDir, "ext_music").apply { mkdirs() }
                    val outFile = File(dir, "custom_lyric_font_${System.currentTimeMillis() % 10000}.ttf")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取字体文件")
                    // 校验字体文件有效
                    Typeface.createFromFile(outFile)
                    outFile
                }
                MusicStore.updatePrefs {
                    it.copy(lyricFontFamily = "custom", customFontPath = dest.absolutePath)
                }
                Toast.makeText(context, "已加载自定义歌词字体", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, "字体文件无效：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showInlinePreview) {
            LyricStylePreviewCard(
                prefs = prefs,
                previewFontTarget = localPreviewTarget,
            )
        }

        // 1. 逐字 / 桌面词 / 状态栏词 核心开关
        WorkbenchSwitchRow(
            title = "逐字卡拉OK推进",
            subtitle = "酷狗 KRC / 网易云 YRC 亚字符级丝滑扫词",
            checked = prefs.wordByWordLyric,
            onCheckedChange = { v -> MusicStore.updatePrefs { it.copy(wordByWordLyric = v) } },
        )

        WorkbenchSwitchRow(
            title = "桌面悬浮歌词",
            subtitle = "支持上下拖动；下拉通知栏可直接一键锁定或解锁桌面词",
            checked = prefs.desktopLyricEnabled,
            onCheckedChange = { enable ->
                if (enable && !DesktopLyricOverlayManager.canDrawOverlays(context)) {
                    DesktopLyricOverlayManager.requestOverlayPermission(context)
                } else {
                    MusicStore.updatePrefs { it.copy(desktopLyricEnabled = enable) }
                }
            },
        )

        if (prefs.desktopLyricEnabled) {
            WorkbenchSwitchRow(
                title = "锁定桌面歌词（点击穿透）",
                subtitle = "锁定后不拦截触控；下拉系统状态栏通知点「解锁词」即可随时解锁",
                checked = prefs.desktopLyricLocked,
                onCheckedChange = { locked -> MusicStore.updatePrefs { it.copy(desktopLyricLocked = locked) } },
            )
        }

        WorkbenchSwitchRow(
            title = "顶部状态栏歌词",
            subtitle = "直接嵌入屏幕最顶部系统状态栏空白区（免 Root 适配华为鸿蒙/原生系统，同时同步蓝牙车机）",
            checked = prefs.statusBarLyricEnabled,
            onCheckedChange = { enable ->
                if (enable && !DesktopLyricOverlayManager.canDrawOverlays(context)) {
                    DesktopLyricOverlayManager.requestOverlayPermission(context)
                }
                MusicStore.updatePrefs {
                    it.copy(statusBarLyricEnabled = enable, statusBarTopOverlay = true)
                }
            },
        )

        if (prefs.statusBarLyricEnabled) {
            SteplessSliderRow(
                label = "状态栏歌词字号",
                valueText = "%.1f sp".format(prefs.statusBarLyricFontSp),
                value = prefs.statusBarLyricFontSp,
                range = 9f..17f,
                onValueChange = { v ->
                    notifyTarget(2)
                    MusicStore.updatePrefs { it.copy(statusBarLyricFontSp = v) }
                },
            )
            SteplessSliderRow(
                label = "状态栏横向偏移",
                valueText = "%+.0f dp".format(prefs.statusBarLyricOffsetX),
                value = prefs.statusBarLyricOffsetX,
                range = -140f..140f,
                onValueChange = { v -> MusicStore.updatePrefs { it.copy(statusBarLyricOffsetX = v) } },
            )
            SteplessSliderRow(
                label = "状态栏纵向微调",
                valueText = "%+.0f dp".format(prefs.statusBarLyricOffsetY),
                value = prefs.statusBarLyricOffsetY,
                range = -14f..24f,
                onValueChange = { v -> MusicStore.updatePrefs { it.copy(statusBarLyricOffsetY = v) } },
            )
            SteplessSliderRow(
                label = "状态栏歌词宽度占比",
                valueText = "${(prefs.statusBarLyricWidthFraction * 100).toInt()}%",
                value = prefs.statusBarLyricWidthFraction,
                range = 0.24f..0.78f,
                onValueChange = { v -> MusicStore.updatePrefs { it.copy(statusBarLyricWidthFraction = v) } },
            )
        }

        // 2. 六维无极调节滑块：透明度 / 字号 / 粗细 / 描边
        SteplessSliderRow(
            label = "歌词透明度",
            valueText = "${(prefs.lyricAlpha * 100).toInt()}%",
            value = prefs.lyricAlpha,
            range = 0.15f..1.0f,
            onValueChange = { v -> MusicStore.updatePrefs { it.copy(lyricAlpha = v) } },
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("歌词字号（播放页与桌面词可独立或一键同步）", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                if (kotlin.math.abs(prefs.inAppLyricFontSp - prefs.desktopLyricFontSp) > 0.2f) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(scheme.primaryContainer)
                            .clickable {
                                val targetSp = if (localPreviewTarget == 1) prefs.desktopLyricFontSp else prefs.inAppLyricFontSp
                                MusicStore.updatePrefs {
                                    it.copy(inAppLyricFontSp = targetSp, desktopLyricFontSp = targetSp)
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text("同步字号", fontSize = 11.sp, color = scheme.onPrimaryContainer, fontWeight = FontWeight.Medium)
                    }
                }
            }
            SteplessSliderRow(
                label = "播放页歌词大小",
                valueText = "%.1f sp".format(prefs.inAppLyricFontSp),
                value = prefs.inAppLyricFontSp,
                range = 13f..32f,
                onValueChange = { v ->
                    notifyTarget(0)
                    MusicStore.updatePrefs { it.copy(inAppLyricFontSp = v) }
                },
            )

            SteplessSliderRow(
                label = "桌面悬浮词大小",
                valueText = "%.1f sp".format(prefs.desktopLyricFontSp),
                value = prefs.desktopLyricFontSp,
                range = 13f..32f,
                onValueChange = { v ->
                    notifyTarget(1)
                    MusicStore.updatePrefs { it.copy(desktopLyricFontSp = v) }
                },
            )
        }

        SteplessSliderRow(
            label = "字体粗细 (Weight)",
            valueText = "${prefs.lyricFontWeight}",
            value = prefs.lyricFontWeight.toFloat(),
            range = 100f..900f,
            onValueChange = { v -> MusicStore.updatePrefs { it.copy(lyricFontWeight = v.toInt()) } },
        )

        SteplessSliderRow(
            label = "文字描边粗细",
            valueText = if (prefs.lyricStrokeWidthDp < 0.05f) "无描边 (0.0)" else "%.2f dp".format(prefs.lyricStrokeWidthDp),
            value = prefs.lyricStrokeWidthDp,
            range = 0f..2.6f,
            onValueChange = { v -> MusicStore.updatePrefs { it.copy(lyricStrokeWidthDp = v) } },
        )

        // 3. 字体家族选择 + 本地 .ttf/.otf 字体导入
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("歌词字体", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LyricStyleHelper.FONT_OPTIONS.forEach { (key, label) ->
                    val selected = prefs.lyricFontFamily == key
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) scheme.primary else scheme.surfaceVariant.copy(alpha = 0.65f))
                            .clickable { MusicStore.updatePrefs { it.copy(lyricFontFamily = key) } }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            color = if (selected) scheme.onPrimary else scheme.onSurface,
                        )
                    }
                }
                val isCustom = prefs.lyricFontFamily == "custom" && prefs.customFontPath.isNotBlank()
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isCustom) scheme.primary else scheme.surfaceVariant.copy(alpha = 0.65f))
                        .clickable { fontPicker.launch(arrayOf("font/*", "application/x-font-ttf", "application/octet-stream", "*/*")) }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (isCustom) "自定义字体 ✓" else "+ 本地字体 (.ttf/.otf)",
                        fontSize = 12.sp,
                        color = if (isCustom) scheme.onPrimary else scheme.primary,
                    )
                }
            }
        }

        // 4. HSV 全光谱无极调色板（支持分别无极调节：已唱高亮色 / 未唱底色 / 描边色）
        val activeColorInt = when (colorTarget) {
            1 -> prefs.lyricUnplayedColor
            2 -> prefs.lyricStrokeColor
            else -> prefs.lyricPlayedColor
        }
        val hsv = remember(activeColorInt) {
            FloatArray(3).also { AndroidColor.colorToHSV(activeColorInt, it) }
        }

        fun updateTargetColor(newArgb: Int) {
            MusicStore.updatePrefs {
                when (colorTarget) {
                    1 -> it.copy(lyricUnplayedColor = newArgb)
                    2 -> it.copy(lyricStrokeColor = newArgb)
                    else -> it.copy(lyricPlayedColor = newArgb)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "无极色彩 (#%06X)".format(activeColorInt and 0xFFFFFF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "已唱色", 1 to "未唱色", 2 to "描边色").forEach { (idx, label) ->
                        val sel = colorTarget == idx
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (sel) scheme.primaryContainer else scheme.surfaceVariant.copy(alpha = 0.55f))
                                .clickable { colorTarget = idx }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.5.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (sel) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 快捷精选色点
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LyricStyleHelper.QUICK_SWATCHES.forEach { swatch ->
                    val selected = (swatch and 0xFFFFFF) == (activeColorInt and 0xFFFFFF)
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(swatch))
                            .border(
                                width = if (selected) 2.dp else 0.8.dp,
                                color = if (selected) scheme.primary else scheme.outlineVariant,
                                shape = CircleShape,
                            )
                            .clickable { updateTargetColor(swatch) },
                    )
                }
            }

            // 色相 Hue (0..360) 彩虹渐变无极条
            GradientSpectrumSlider(
                label = "色相",
                value = hsv[0],
                range = 0f..360f,
                gradient = Brush.horizontalGradient(
                    listOf(
                        Color(0xFFFF0000),
                        Color(0xFFFFFF00),
                        Color(0xFF00FF00),
                        Color(0xFF00FFFF),
                        Color(0xFF0000FF),
                        Color(0xFFFF00FF),
                        Color(0xFFFF0000),
                    ),
                ),
                onValueChange = { h ->
                    updateTargetColor(AndroidColor.HSVToColor(255, floatArrayOf(h, hsv[1], hsv[2])))
                },
            )

            // 饱和度 Saturation (0..1)
            val pureHueColor = Color(AndroidColor.HSVToColor(255, floatArrayOf(hsv[0], 1f, hsv[2].coerceAtLeast(0.25f))))
            GradientSpectrumSlider(
                label = "饱和",
                value = hsv[1],
                range = 0f..1f,
                gradient = Brush.horizontalGradient(listOf(Color.White, pureHueColor)),
                onValueChange = { s ->
                    updateTargetColor(AndroidColor.HSVToColor(255, floatArrayOf(hsv[0], s, hsv[2])))
                },
            )

            // 明度 Value (0..1)
            val brightColor = Color(AndroidColor.HSVToColor(255, floatArrayOf(hsv[0], hsv[1], 1f)))
            GradientSpectrumSlider(
                label = "明度",
                value = hsv[2],
                range = 0f..1f,
                gradient = Brush.horizontalGradient(listOf(Color.Black, brightColor)),
                onValueChange = { v ->
                    updateTargetColor(AndroidColor.HSVToColor(255, floatArrayOf(hsv[0], hsv[1], v)))
                },
            )
        }
    }
}

@Composable
private fun SteplessSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(valueText, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        )
    }
}

@Composable
private fun GradientSpectrumSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    gradient: Brush,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(34.dp),
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .height(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(gradient),
            )
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = onValueChange,
                valueRange = range,
                colors = SliderDefaults.colors(
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
            )
        }
    }
}

@Composable
internal fun WorkbenchSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Start,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
