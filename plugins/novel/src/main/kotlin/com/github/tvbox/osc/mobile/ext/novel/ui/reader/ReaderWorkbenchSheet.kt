package com.github.tvbox.osc.mobile.ext.novel.ui.reader

import android.graphics.Typeface
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.tvbox.osc.mobile.ext.novel.model.BuiltinFontChoice
import com.github.tvbox.osc.mobile.ext.novel.model.CustomReaderFont
import com.github.tvbox.osc.mobile.ext.novel.model.PageTurnMode
import com.github.tvbox.osc.mobile.ext.novel.model.ReaderStyleConfig
import com.github.tvbox.osc.mobile.ext.novel.model.ReaderThemePreset
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import com.github.tvbox.osc.mobile.ui.adaptive.adaptiveSheetHeight
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun resolveReaderColors(style: ReaderStyleConfig): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (style.preset) {
        ReaderThemePreset.SYSTEM -> {
            val sysDark = scheme.surface.luminance() < 0.35f
            if (sysDark) {
                Color(0xFF17191D) to Color(0xFFD2D6DE)
            } else {
                Color(0xFFFAF8F3) to Color(0xFF22252A)
            }
        }
        ReaderThemePreset.CUSTOM -> {
            Color(style.customBgArgb.toInt()) to Color(style.customTextArgb.toInt())
        }
        else -> {
            Color(style.preset.bgArgb.toInt()) to Color(style.preset.textArgb.toInt())
        }
    }
}

fun resolveReaderFontFamily(style: ReaderStyleConfig): FontFamily {
    if (style.fontChoice == BuiltinFontChoice.CUSTOM && style.activeCustomFontPath.isNotBlank()) {
        val file = File(style.activeCustomFontPath)
        if (file.isFile) {
            runCatching {
                val tf = Typeface.createFromFile(file)
                return FontFamily(tf)
            }
        }
    }
    return when (style.fontChoice) {
        BuiltinFontChoice.SANS -> FontFamily.SansSerif
        BuiltinFontChoice.SERIF -> FontFamily.Serif
        BuiltinFontChoice.ROUNDED -> FontFamily(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        BuiltinFontChoice.MONO -> FontFamily.Monospace
        BuiltinFontChoice.CURSIVE -> FontFamily.Cursive
        BuiltinFontChoice.CUSTOM -> FontFamily.Serif
    }
}

/**
 * 阅读器六维无极排版与纸张调色工作台：
 * 1. 纸张主题预设 + HSV 360° 全彩谱 1670 万色无极背景/文字调色
 * 2. 翻页动画（覆盖翻页 / 左右滑动 / 上下滚动 / 极速无动画）+ 音量键翻页 + 屏幕常亮
 * 3. 字号 (13~34sp, 0.5sp精度) & 字重粗细 (200~800 无极滑块)
 * 4. 字体（内置 5 种字体 + 本地 .ttf/.otf 导入）
 * 5. 行距、段距、字距、左右/上下页边距 无极滑块 + 首行缩进开关
 * 6. 独立阅读亮度 + 护眼去蓝光暖光滤镜 (0%~55% 无极滑块)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderWorkbenchSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val style by NovelStore.readerStyle.collectAsStateWithLifecycle()
    val customFonts by NovelStore.customFonts.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // 0 = 背景色, 1 = 文字色
    var colorTargetTab by remember { mutableIntStateOf(0) }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: "自定义字体.ttf"
                val ext = name.substringAfterLast('.', "ttf").lowercase(Locale.ROOT)
                if (ext !in setOf("ttf", "otf", "ttc")) error("请选择 .ttf 或 .otf 字体文件")
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("读取字体失败")
                val dest = File(NovelStore.fontsDirectory(), "${NovelHttp.md5Hex(name + bytes.size).take(12)}.$ext")
                dest.writeBytes(bytes)
                // Verify Typeface parses cleanly
                Typeface.createFromFile(dest)
                val label = name.substringBeforeLast('.').take(18)
                NovelStore.addCustomFont(CustomReaderFont(label, dest.absolutePath))
                NovelStore.updateReaderStyle {
                    it.copy(
                        fontChoice = BuiltinFontChoice.CUSTOM,
                        activeCustomFontPath = dest.absolutePath,
                    )
                }
                Toast.makeText(context, "已启用字体：$label", Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, "导入字体失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val (previewBg, previewFg) = resolveReaderColors(style)
    val previewFont = remember(style.fontChoice, style.activeCustomFontPath) { resolveReaderFontFamily(style) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 780.dp,
        containerColor = scheme.surface,
        contentColor = scheme.onSurface,
        dragHandle = null,
    ) {
        val maxH = adaptiveSheetHeight(portraitFraction = 0.80f, landscapeFraction = 0.88f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxH)
                .navigationBarsPadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "无极排版与纸张工作台",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { NovelStore.updateReaderStyle { ReaderStyleConfig() } },
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("恢复默认", fontSize = 12.5.sp)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.07f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Live Typography & Paper Preview Card
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(previewBg)
                        .border(0.8.dp, scheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(style.paragraphSpacingDp.coerceAtMost(16f).dp),
                    ) {
                        val indent = if (style.firstLineIndent) "\u3000\u3000" else ""
                        Text(
                            text = "${indent}纸墨温润，字字生辉。拖动下方滑块可实时预览字号、字重、行距与纸张色彩。",
                            color = previewFg,
                            fontSize = style.fontSizeSp.coerceIn(13f, 24f).sp,
                            fontWeight = FontWeight(style.fontWeight),
                            fontFamily = previewFont,
                            letterSpacing = style.letterSpacingSp.sp,
                            lineHeight = (style.fontSizeSp.coerceIn(13f, 24f) * style.lineHeightMultiplier).sp,
                        )
                    }
                    if (style.warmFilterAlpha > 0.01f) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(Color(0xFFFFA726).copy(alpha = style.warmFilterAlpha * 0.45f)),
                        )
                    }
                }

                // 1. Paper Presets & HSV Full-Spectrum Custom Color
                SectionLabel("纸张主题与全彩谱调色")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderThemePreset.entries.forEach { preset ->
                        val selected = style.preset == preset
                        val swatchBg = when (preset) {
                            ReaderThemePreset.SYSTEM -> scheme.surfaceContainerHigh
                            ReaderThemePreset.CUSTOM -> Color(style.customBgArgb.toInt())
                            else -> Color(preset.bgArgb.toInt())
                        }
                        val swatchFg = when (preset) {
                            ReaderThemePreset.SYSTEM -> scheme.onSurface
                            ReaderThemePreset.CUSTOM -> Color(style.customTextArgb.toInt())
                            else -> Color(preset.textArgb.toInt())
                        }
                        Row(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(swatchBg)
                                .border(
                                    width = if (selected) 2.dp else 0.8.dp,
                                    color = if (selected) scheme.primary else scheme.onSurface.copy(alpha = 0.16f),
                                    shape = CircleShape,
                                )
                                .clickable {
                                    NovelStore.updateReaderStyle { s ->
                                        if (preset == ReaderThemePreset.CUSTOM && s.preset != ReaderThemePreset.CUSTOM) {
                                            s.copy(
                                                preset = preset,
                                                customBgArgb = previewBg.toArgb().toLong() and 0xFFFFFFFFL,
                                                customTextArgb = previewFg.toArgb().toLong() and 0xFFFFFFFFL,
                                            )
                                        } else {
                                            s.copy(preset = preset)
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = swatchFg,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(preset.label, color = swatchFg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                if (style.preset == ReaderThemePreset.CUSTOM) {
                    HsvColorSlidersCard(
                        targetTab = colorTargetTab,
                        onTargetTabChange = { colorTargetTab = it },
                        currentArgb = if (colorTargetTab == 0) style.customBgArgb else style.customTextArgb,
                        onColorChanged = { newArgb ->
                            NovelStore.updateReaderStyle { s ->
                                if (colorTargetTab == 0) s.copy(customBgArgb = newArgb)
                                else s.copy(customTextArgb = newArgb)
                            }
                        },
                    )
                }

                // 2. Page Turn Mode
                SectionLabel("翻页方式")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PageTurnMode.entries.forEach { mode ->
                        FilterChip(
                            selected = style.pageTurnMode == mode,
                            onClick = { NovelStore.updateReaderStyle { it.copy(pageTurnMode = mode) } },
                            label = { Text(mode.label, fontSize = 12.5.sp) },
                        )
                    }
                }

                // 3. Font Family + Local .ttf/.otf Import
                SectionLabel("字体与本地字库")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BuiltinFontChoice.entries.filter { it != BuiltinFontChoice.CUSTOM }.forEach { choice ->
                        FilterChip(
                            selected = style.fontChoice == choice,
                            onClick = { NovelStore.updateReaderStyle { it.copy(fontChoice = choice) } },
                            label = { Text(choice.label, fontSize = 12.5.sp) },
                        )
                    }
                    customFonts.forEach { cf ->
                        val selected = style.fontChoice == BuiltinFontChoice.CUSTOM && style.activeCustomFontPath == cf.path
                        FilterChip(
                            selected = selected,
                            onClick = {
                                NovelStore.updateReaderStyle {
                                    it.copy(fontChoice = BuiltinFontChoice.CUSTOM, activeCustomFontPath = cf.path)
                                }
                            },
                            label = { Text(cf.name, fontSize = 12.5.sp) },
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = { fontPicker.launch(arrayOf("*/*")) },
                        leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        label = { Text("本地字体 (.ttf/.otf)", fontSize = 12.5.sp) },
                    )
                }

                // 4. Six-Dimension Continuous Typography Sliders
                SectionLabel("字号、字重与间距无极调节")
                LabeledSliderRow(
                    label = "字号大小",
                    valueText = String.format(Locale.US, "%.1f sp", style.fontSizeSp),
                    value = style.fontSizeSp,
                    valueRange = 13f..34f,
                    onValueChange = { v ->
                        val snapped = (v * 2f).roundToInt() / 2f
                        NovelStore.updateReaderStyle { it.copy(fontSizeSp = snapped) }
                    },
                )
                LabeledSliderRow(
                    label = "字重粗细",
                    valueText = "${style.fontWeight}",
                    value = style.fontWeight.toFloat(),
                    valueRange = 200f..800f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(fontWeight = v.roundToInt()) }
                    },
                )
                LabeledSliderRow(
                    label = "行高倍数",
                    valueText = String.format(Locale.US, "%.2fx", style.lineHeightMultiplier),
                    value = style.lineHeightMultiplier,
                    valueRange = 1.20f..2.40f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(lineHeightMultiplier = (v * 100f).roundToInt() / 100f) }
                    },
                )
                LabeledSliderRow(
                    label = "段落间距",
                    valueText = "${style.paragraphSpacingDp.roundToInt()} dp",
                    value = style.paragraphSpacingDp,
                    valueRange = 0f..28f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(paragraphSpacingDp = v) }
                    },
                )
                LabeledSliderRow(
                    label = "字符间距",
                    valueText = String.format(Locale.US, "%.1f sp", style.letterSpacingSp),
                    value = style.letterSpacingSp,
                    valueRange = -0.5f..3.5f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(letterSpacingSp = (v * 10f).roundToInt() / 10f) }
                    },
                )
                LabeledSliderRow(
                    label = "左右页边距",
                    valueText = "${style.horizontalPaddingDp.roundToInt()} dp",
                    value = style.horizontalPaddingDp,
                    valueRange = 12f..42f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(horizontalPaddingDp = v) }
                    },
                )

                // 5. Brightness & Eye-care Warm Filter
                SectionLabel("护眼光线与阅读交互")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "阅读亮度",
                        fontSize = 13.sp,
                        color = scheme.onSurface,
                        modifier = Modifier.width(82.dp),
                    )
                    Slider(
                        value = if (style.customBrightness < 0f) 0.5f else style.customBrightness,
                        onValueChange = { v ->
                            NovelStore.updateReaderStyle { it.copy(customBrightness = v.coerceIn(0.03f, 1f)) }
                        },
                        valueRange = 0.03f..1f,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = style.customBrightness < 0f,
                        onClick = {
                            NovelStore.updateReaderStyle {
                                it.copy(customBrightness = if (it.customBrightness < 0f) 0.55f else -1f)
                            }
                        },
                        label = { Text("随系统", fontSize = 11.5.sp) },
                    )
                }

                LabeledSliderRow(
                    label = "护眼暖光",
                    valueText = "${(style.warmFilterAlpha * 100).roundToInt()}%",
                    value = style.warmFilterAlpha,
                    valueRange = 0f..0.55f,
                    onValueChange = { v ->
                        NovelStore.updateReaderStyle { it.copy(warmFilterAlpha = v) }
                    },
                )

                // Toggle Switches
                CompactSwitchRow(
                    title = "段首自动缩进两字符",
                    checked = style.firstLineIndent,
                    onCheckedChange = { v -> NovelStore.updateReaderStyle { it.copy(firstLineIndent = v) } },
                )
                CompactSwitchRow(
                    title = "音量键翻页（上键上一页 / 下键下一页）",
                    checked = style.volumeKeyPageTurn,
                    onCheckedChange = { v -> NovelStore.updateReaderStyle { it.copy(volumeKeyPageTurn = v) } },
                )
                CompactSwitchRow(
                    title = "阅读时保持屏幕常亮",
                    checked = style.keepScreenOn,
                    onCheckedChange = { v -> NovelStore.updateReaderStyle { it.copy(keepScreenOn = v) } },
                )
                CompactSwitchRow(
                    title = "显示底部页码、进度与时间状态条",
                    checked = style.showStatusFooter,
                    onCheckedChange = { v -> NovelStore.updateReaderStyle { it.copy(showStatusFooter = v) } },
                )
                CompactSwitchRow(
                    title = "自动净化正文网址与催更广告行",
                    checked = style.autoPurifyAds,
                    onCheckedChange = { v -> NovelStore.updateReaderStyle { it.copy(autoPurifyAds = v) } },
                )
            }
        }
    }
}

@Composable
private fun HsvColorSlidersCard(
    targetTab: Int,
    onTargetTabChange: (Int) -> Unit,
    currentArgb: Long,
    onColorChanged: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hsv = remember(currentArgb) {
        val arr = FloatArray(3)
        android.graphics.Color.colorToHSV(currentArgb.toInt(), arr)
        arr
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.onSurface.copy(alpha = 0.04f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = targetTab == 0,
                onClick = { onTargetTabChange(0) },
                label = { Text("调节纸张底色", fontSize = 12.sp) },
            )
            FilterChip(
                selected = targetTab == 1,
                onClick = { onTargetTabChange(1) },
                label = { Text("调节文字墨色", fontSize = 12.sp) },
            )
        }

        // Hue rainbow gradient bar + slider
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                    ),
                ),
        )
        LabeledSliderRow(
            label = "色相 (H)",
            valueText = "${hsv[0].roundToInt()}°",
            value = hsv[0],
            valueRange = 0f..360f,
            onValueChange = { h ->
                val c = android.graphics.Color.HSVToColor(floatArrayOf(h, hsv[1], hsv[2]))
                onColorChanged(c.toLong() and 0xFFFFFFFFL)
            },
        )
        LabeledSliderRow(
            label = "饱和 (S)",
            valueText = "${(hsv[1] * 100).roundToInt()}%",
            value = hsv[1],
            valueRange = 0f..1f,
            onValueChange = { s ->
                val c = android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], s, hsv[2]))
                onColorChanged(c.toLong() and 0xFFFFFFFFL)
            },
        )
        LabeledSliderRow(
            label = "明度 (V)",
            valueText = "${(hsv[2] * 100).roundToInt()}%",
            value = hsv[2],
            valueRange = 0f..1f,
            onValueChange = { v ->
                val c = android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], v))
                onColorChanged(c.toLong() and 0xFFFFFFFFL)
            },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun LabeledSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = scheme.onSurface,
            modifier = Modifier.width(82.dp),
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = scheme.primary,
                activeTrackColor = scheme.primary,
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = valueText,
            fontSize = 12.sp,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.width(62.dp),
        )
    }
}

@Composable
private fun CompactSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
