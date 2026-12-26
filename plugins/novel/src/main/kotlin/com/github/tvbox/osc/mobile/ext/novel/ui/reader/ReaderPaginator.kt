package com.github.tvbox.osc.mobile.ext.novel.ui.reader

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import kotlin.math.floor

data class PaginatedLine(
    val text: String,
    val paragraphIndex: Int,
    val isTitle: Boolean = false,
    val isParagraphEnd: Boolean = false,
)

data class ReaderPageSlice(
    val pageIndex: Int,
    val totalPages: Int,
    val chapterIndex: Int,
    val chapterTitle: String,
    val lines: List<PaginatedLine>,
    val startParagraphIndex: Int,
    val startCharOffset: Int,
)

/**
 * 阅读器精确分页引擎：
 * - 运行在 Compose 界面时使用真实 `TextMeasurer` 逐段排版切片，确保任何字号、字重、字距与自定义 `.ttf/.otf` 字体下
 *   页面底部绝不出现「半行文字被截断」或溢出底栏状态条的问题；
 * - 同时提供无需 Android 上下文的纯算法宽度估算分页 `paginatePure`，便于单元测试与首帧瞬时计算。
 */
object ReaderPaginator {

    fun paginateWithMeasurer(
        measurer: TextMeasurer,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<String>,
        bodyStyle: TextStyle,
        titleStyle: TextStyle,
        availableWidthPx: Int,
        availableHeightPx: Int,
        lineHeightPx: Float,
        titleBottomGapPx: Float,
        paragraphSpacingPx: Float,
        firstLineIndent: Boolean,
    ): List<ReaderPageSlice> {
        if (availableWidthPx <= 40 || availableHeightPx <= 60) return emptyList()
        val safeParagraphs = if (paragraphs.isEmpty()) listOf("（本章无内容）") else paragraphs
        val constraints = Constraints(maxWidth = availableWidthPx)

        val pages = ArrayList<MutableList<PaginatedLine>>()
        val pageStartPara = ArrayList<Int>()
        val pageStartChar = ArrayList<Int>()

        var currentLines = ArrayList<PaginatedLine>()
        var usedHeight = 0f
        var currentStartPara = 0
        var currentStartChar = 0
        var runningCharOffset = 0

        fun flushPage(nextPara: Int, nextChar: Int) {
            if (currentLines.isNotEmpty()) {
                pages += currentLines
                pageStartPara += currentStartPara
                pageStartChar += currentStartChar
                currentLines = ArrayList()
                usedHeight = 0f
                currentStartPara = nextPara
                currentStartChar = nextChar
            }
        }

        // Measure Chapter Title on Page 1
        if (chapterTitle.isNotBlank()) {
            val titleLayout = measurer.measure(
                text = chapterTitle,
                style = titleStyle,
                constraints = constraints,
            )
            for (l in 0 until titleLayout.lineCount) {
                val s = titleLayout.getLineStart(l)
                val e = titleLayout.getLineEnd(l, visibleEnd = true)
                val lineStr = chapterTitle.substring(s, e)
                val lh = (titleLayout.getLineBottom(l) - titleLayout.getLineTop(l)).coerceAtLeast(lineHeightPx)
                val extra = if (l == titleLayout.lineCount - 1) titleBottomGapPx else 0f
                if (usedHeight + lh > availableHeightPx && currentLines.isNotEmpty()) {
                    flushPage(0, 0)
                }
                currentLines += PaginatedLine(
                    text = lineStr,
                    paragraphIndex = -1,
                    isTitle = true,
                    isParagraphEnd = l == titleLayout.lineCount - 1,
                )
                usedHeight += lh + extra
            }
        }

        val indentPrefix = if (firstLineIndent) "\u3000\u3000" else ""

        for (pIdx in safeParagraphs.indices) {
            val rawPara = safeParagraphs[pIdx]
            if (rawPara.isEmpty()) continue
            val formatted = indentPrefix + rawPara
            val layout = measurer.measure(
                text = formatted,
                style = bodyStyle,
                constraints = constraints,
            )
            val lineCount = layout.lineCount.coerceAtLeast(1)
            for (l in 0 until lineCount) {
                val s = layout.getLineStart(l)
                val e = layout.getLineEnd(l, visibleEnd = false)
                val lineText = formatted.substring(s, e).trimEnd('\n', '\r')
                val isLastLineOfPara = (l == lineCount - 1)
                val lh = (layout.getLineBottom(l) - layout.getLineTop(l)).coerceAtLeast(lineHeightPx * 0.92f)

                if (usedHeight + lh > availableHeightPx && currentLines.isNotEmpty()) {
                    flushPage(pIdx, runningCharOffset + (s - indentPrefix.length).coerceAtLeast(0))
                }
                if (currentLines.isEmpty()) {
                    currentStartPara = pIdx
                    currentStartChar = runningCharOffset + (s - indentPrefix.length).coerceAtLeast(0)
                }

                currentLines += PaginatedLine(
                    text = lineText,
                    paragraphIndex = pIdx,
                    isTitle = false,
                    isParagraphEnd = isLastLineOfPara,
                )
                usedHeight += lh + if (isLastLineOfPara) paragraphSpacingPx else 0f
            }
            runningCharOffset += rawPara.length + 1
        }

        flushPage(safeParagraphs.lastIndex, runningCharOffset)

        val total = pages.size.coerceAtLeast(1)
        return pages.mapIndexed { idx, lines ->
            ReaderPageSlice(
                pageIndex = idx,
                totalPages = total,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                lines = lines,
                startParagraphIndex = pageStartPara.getOrElse(idx) { 0 },
                startCharOffset = pageStartChar.getOrElse(idx) { 0 },
            )
        }
    }

    /**
     * 纯算法字符宽度分页器（兼容 JVM 单元测试与无 Measurer 预计算）：
     * 中日韩全角字符计 1.0 字宽，ASCII 半角字符计 0.54 字宽
     */
    fun paginatePure(
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<String>,
        availableWidthPx: Float,
        availableHeightPx: Float,
        fontSizePx: Float,
        letterSpacingPx: Float = 0f,
        lineHeightPx: Float = fontSizePx * 1.65f,
        paragraphSpacingPx: Float = fontSizePx * 0.5f,
        firstLineIndent: Boolean = true,
    ): List<ReaderPageSlice> {
        if (availableWidthPx <= 20f || availableHeightPx <= 20f || fontSizePx <= 4f) return emptyList()
        val cellWidth = (fontSizePx + letterSpacingPx).coerceAtLeast(6f)
        val maxColsPerLine = floor((availableWidthPx / cellWidth).toDouble()).toFloat().coerceAtLeast(4f)
        val indentPrefix = if (firstLineIndent) "\u3000\u3000" else ""
        val safeParagraphs = if (paragraphs.isEmpty()) listOf("（本章无内容）") else paragraphs

        val pages = ArrayList<MutableList<PaginatedLine>>()
        val startParas = ArrayList<Int>()
        val startChars = ArrayList<Int>()

        var current = ArrayList<PaginatedLine>()
        var usedH = 0f
        var pagePara = 0
        var pageChar = 0
        var charCursor = 0

        fun flush(nextP: Int, nextC: Int) {
            if (current.isNotEmpty()) {
                pages += current
                startParas += pagePara
                startChars += pageChar
                current = ArrayList()
                usedH = 0f
                pagePara = nextP
                pageChar = nextC
            }
        }

        if (chapterTitle.isNotBlank()) {
            val titleLines = wrapLineByVisualWidth(chapterTitle, (maxColsPerLine * 0.82f).coerceAtLeast(4f))
            val titleLh = lineHeightPx * 1.2f
            titleLines.forEachIndexed { idx, line ->
                if (usedH + titleLh > availableHeightPx && current.isNotEmpty()) flush(0, 0)
                current += PaginatedLine(line, -1, isTitle = true, isParagraphEnd = idx == titleLines.lastIndex)
                usedH += titleLh + if (idx == titleLines.lastIndex) paragraphSpacingPx * 1.2f else 0f
            }
        }

        for (pIdx in safeParagraphs.indices) {
            val raw = safeParagraphs[pIdx]
            if (raw.isEmpty()) continue
            val wrapped = wrapLineByVisualWidth(indentPrefix + raw, maxColsPerLine)
            for (lIdx in wrapped.indices) {
                val isEnd = lIdx == wrapped.lastIndex
                if (usedH + lineHeightPx > availableHeightPx && current.isNotEmpty()) {
                    flush(pIdx, charCursor)
                }
                if (current.isEmpty()) {
                    pagePara = pIdx
                    pageChar = charCursor
                }
                current += PaginatedLine(
                    text = wrapped[lIdx],
                    paragraphIndex = pIdx,
                    isTitle = false,
                    isParagraphEnd = isEnd,
                )
                usedH += lineHeightPx + if (isEnd) paragraphSpacingPx else 0f
            }
            charCursor += raw.length + 1
        }
        flush(safeParagraphs.lastIndex, charCursor)

        val total = pages.size.coerceAtLeast(1)
        return pages.mapIndexed { idx, lines ->
            ReaderPageSlice(
                pageIndex = idx,
                totalPages = total,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                lines = lines,
                startParagraphIndex = startParas.getOrElse(idx) { 0 },
                startCharOffset = startChars.getOrElse(idx) { 0 },
            )
        }
    }

    private fun wrapLineByVisualWidth(text: String, maxCols: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val lines = ArrayList<String>()
        val sb = StringBuilder()
        var width = 0f
        for (ch in text) {
            val w = if (ch.code <= 0x00FF) 0.54f else 1.0f
            if (width + w > maxCols && sb.isNotEmpty()) {
                lines += sb.toString()
                sb.setLength(0)
                width = 0f
            }
            sb.append(ch)
            width += w
        }
        if (sb.isNotEmpty()) lines += sb.toString()
        return lines
    }
}
