package com.github.tvbox.osc.mobile.ext.manga.ui.reader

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.tvbox.osc.mobile.ext.manga.model.MangaCanvasBg
import com.github.tvbox.osc.mobile.ext.manga.model.MangaImageFit
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReadMode
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReaderConfig
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import kotlin.math.roundToInt

/**
 * 漫画阅读器工作台（阅读模式、缩放适配、条漫间距、画布底色、无极亮度/护眼暖光/夜间压暗、预加载话数、音量键翻页）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MangaWorkbenchSheet(
    config: MangaReaderConfig,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "阅读与画面工作台",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
            )

            // 1. Reading Mode
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("翻页与连读模式", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MangaReadMode.entries.forEach { mode ->
                        val sel = config.readMode == mode
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (sel) scheme.primary.copy(alpha = 0.16f) else scheme.onSurface.copy(alpha = 0.05f))
                                .border(
                                    width = if (sel) 1.dp else 0.5.dp,
                                    color = if (sel) scheme.primary else scheme.onSurface.copy(alpha = 0.10f),
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable { MangaStore.updateReaderConfig { it.copy(readMode = mode) } }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (sel) scheme.primary else scheme.onSurface,
                            )
                            Text(
                                text = mode.subtitle,
                                fontSize = 10.5.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 2. Image Fit & Canvas Background
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("画面缩放与底色", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MangaImageFit.entries.forEach { fit ->
                        FilterChip(
                            selected = config.imageFit == fit,
                            onClick = { MangaStore.updateReaderConfig { it.copy(imageFit = fit) } },
                            label = { Text(fit.label, fontSize = 12.sp) },
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MangaCanvasBg.entries.forEach { bg ->
                        val sel = config.canvasBg == bg
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(bg.bgArgb))
                                .border(
                                    width = if (sel) 2.dp else 0.8.dp,
                                    color = if (sel) scheme.primary else scheme.onSurface.copy(alpha = 0.22f),
                                    shape = CircleShape,
                                )
                                .clickable { MangaStore.updateReaderConfig { it.copy(canvasBg = bg) } }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = bg.label,
                                fontSize = 12.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                color = Color(bg.fgArgb),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

            // 3. Layout & Preload Sliders
            if (config.readMode == MangaReadMode.WEBTOON_VERTICAL) {
                WorkbenchSliderRow(
                    label = "条漫页间距",
                    valueText = if (config.stripGapDp == 0) "0dp (无缝连拼)" else "${config.stripGapDp}dp",
                    value = config.stripGapDp.toFloat(),
                    range = 0f..16f,
                    onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(stripGapDp = v.roundToInt()) } },
                )
            }

            WorkbenchSliderRow(
                label = "左右留白裁边",
                valueText = "${config.horizontalPaddingDp}dp",
                value = config.horizontalPaddingDp.toFloat(),
                range = 0f..32f,
                onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(horizontalPaddingDp = v.roundToInt()) } },
            )

            WorkbenchSliderRow(
                label = "自动预加载后续话数",
                valueText = "提前 ${config.preloadChaptersAhead} 话",
                value = config.preloadChaptersAhead.toFloat(),
                range = 1f..5f,
                onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(preloadChaptersAhead = v.roundToInt()) } },
            )

            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

            // 4. Brightness, Eye-Care Warmth & Night Dim
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (config.customBrightness < 0f) "独立亮度：跟随系统"
                    else "独立亮度：${(config.customBrightness * 100).roundToInt()}%",
                    fontSize = 12.5.sp,
                    color = scheme.onSurface,
                )
                if (config.customBrightness >= 0f) {
                    TextButton(
                        onClick = { MangaStore.updateReaderConfig { it.copy(customBrightness = -1f) } },
                    ) { Text("恢复系统亮度", fontSize = 12.sp) }
                }
            }
            Slider(
                value = if (config.customBrightness < 0f) 0.55f else config.customBrightness,
                onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(customBrightness = v.coerceIn(0.03f, 1f)) } },
                valueRange = 0.03f..1f,
            )

            WorkbenchSliderRow(
                label = "护眼暖光滤镜",
                valueText = "${(config.warmEyeCare * 100).roundToInt()}%",
                value = config.warmEyeCare,
                range = 0f..0.6f,
                onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(warmEyeCare = v) } },
            )

            WorkbenchSliderRow(
                label = "深夜压暗遮罩",
                valueText = "${(config.nightDim * 100).roundToInt()}%",
                value = config.nightDim,
                range = 0f..0.55f,
                onValueChange = { v -> MangaStore.updateReaderConfig { it.copy(nightDim = v) } },
            )

            HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

            // 5. Interaction Switches
            WorkbenchSwitchRow(
                title = "音量键翻页 / 滚屏",
                subtitle = "音量下前进一屏/下一页，音量上后退",
                checked = config.volumeKeyTurn,
                onCheckedChange = { v -> MangaStore.updateReaderConfig { it.copy(volumeKeyTurn = v) } },
            )
            WorkbenchSwitchRow(
                title = "点击屏幕边缘翻页",
                subtitle = "点中间呼出菜单，点上下/左右边缘快速翻页",
                checked = config.tapZoneTurn,
                onCheckedChange = { v -> MangaStore.updateReaderConfig { it.copy(tapZoneTurn = v) } },
            )
            WorkbenchSwitchRow(
                title = "阅读时保持屏幕常亮",
                subtitle = "防止长条漫沉浸阅读时自动息屏",
                checked = config.keepScreenOn,
                onCheckedChange = { v -> MangaStore.updateReaderConfig { it.copy(keepScreenOn = v) } },
            )
            WorkbenchSwitchRow(
                title = "显示右下角迷你进度胶囊",
                subtitle = "沉浸隐藏工具栏时展示当前话数、页码与时间",
                checked = config.showFloatingStatus,
                onCheckedChange = { v -> MangaStore.updateReaderConfig { it.copy(showFloatingStatus = v) } },
            )

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun WorkbenchSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, fontSize = 12.5.sp, color = scheme.onSurface)
            Text(valueText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = scheme.primary)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
        )
    }
}

@Composable
private fun WorkbenchSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, color = scheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
