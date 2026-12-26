package com.github.tvbox.osc.mobile.ext.music.model

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream

/**
 * 歌词解析器：
 * - 支持标准 LRC 双语时间戳对齐
 * - 支持酷狗 KRC (`krc1` XOR + zlib 解压 + `<offset,dur,0>字` + `[language:...]` 内嵌双语译文)
 * - 支持网易云 YRC (`[start,dur](wordStart,wordDur,0)字`) 逐字时间轴
 */
object LrcParser {
    private val TIME_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_TAG_REGEX = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val LINE_HEADER_REGEX = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val KRC_WORD_REGEX = Regex("""<(\d+),(\d+),\d+>([^<]*)""")
    private val YRC_WORD_REGEX = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")
    private val KRC_LANG_REGEX = Regex("""^\[language:([A-Za-z0-9+/=]+)]$""")

    private val KRC_XOR_KEY = intArrayOf(
        64, 71, 97, 119, 94, 50, 116, 71,
        81, 54, 49, 45, 206, 210, 110, 105,
    )

    fun parse(
        rawLrc: String,
        translatedLrc: String? = null,
        wordByWordRaw: String? = null,
    ): List<LyricLine> {
        val wordLines = wordByWordRaw?.takeIf { it.isNotBlank() }?.let(::parseWordByWordTrack).orEmpty()
        val primary = if (wordLines.isNotEmpty()) {
            wordLines
        } else {
            val lrcLines = parseSingleTrack(rawLrc)
            if (lrcLines.isNotEmpty()) {
                lrcLines
            } else {
                val plainLines = rawLrc.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("[") }
                plainLines.mapIndexed { idx, line -> LyricLine(timeMs = idx * 3_000L, text = line) }
            }
        }

        val translations = translatedLrc?.takeIf { it.isNotBlank() }?.let(::parseSingleTrack).orEmpty()
        if (translations.isEmpty()) return fillMissingLineDurations(primary)

        val transByTime = LinkedHashMap<Long, String>()
        for (item in translations) {
            if (item.text.isNotBlank() && item.text != "//") {
                transByTime[item.timeMs] = item.text
            }
        }
        val merged = primary.map { line ->
            if (line.translation.isNotBlank()) return@map line
            val exact = transByTime[line.timeMs]
            val matched = exact ?: transByTime.entries
                .minByOrNull { kotlin.math.abs(it.key - line.timeMs) }
                ?.takeIf { kotlin.math.abs(it.key - line.timeMs) <= 650L }
                ?.value
                .orEmpty()
            if (matched.isNotBlank() && matched != line.text) line.copy(translation = matched) else line
        }
        return fillMissingLineDurations(merged)
    }

    /**
     * 解密酷狗 `fmt=krc` 接口返回的 Base64 密文（前 4 字节 `krc1`，后续按 16 字节密钥异或后 zlib 解压）。
     */
    fun decodeKrcBase64(base64Content: String): String {
        if (base64Content.isBlank()) return ""
        return runCatching {
            val raw = decodeBase64Bytes(base64Content)
            if (raw.size <= 6) return ""
            if (raw[0] != 'k'.code.toByte() || raw[1] != 'r'.code.toByte() || raw[2] != 'c'.code.toByte()) {
                return String(raw, Charsets.UTF_8)
            }
            val xored = ByteArray(raw.size - 4)
            for (i in 4 until raw.size) {
                val b = raw[i].toInt() and 0xff
                xored[i - 4] = (b xor KRC_XOR_KEY[(i - 4) and 15]).toByte()
            }
            InflaterInputStream(ByteArrayInputStream(xored)).use { inflater ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = inflater.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
        }.getOrDefault("")
    }

    private fun parseWordByWordTrack(raw: String): List<LyricLine> {
        var offsetMs = 0L
        var krcTranslations: List<String> = emptyList()
        val parsedLines = ArrayList<LyricLine>()

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            OFFSET_TAG_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let {
                offsetMs = it
                continue
            }
            KRC_LANG_REGEX.matchEntire(line)?.let { m ->
                krcTranslations = extractKrcTranslations(m.groupValues[1])
                continue
            }
            val headerMatch = LINE_HEADER_REGEX.matchEntire(line) ?: continue
            val lineStart = (headerMatch.groupValues[1].toLongOrNull() ?: continue) - offsetMs
            val lineDur = headerMatch.groupValues[2].toLongOrNull() ?: 0L
            val body = headerMatch.groupValues[3]

            val words = ArrayList<LyricWord>()
            val textBuilder = StringBuilder()

            val krcMatches = KRC_WORD_REGEX.findAll(body).toList()
            if (krcMatches.isNotEmpty()) {
                for (wm in krcMatches) {
                    val relStart = wm.groupValues[1].toLongOrNull() ?: 0L
                    val wDur = wm.groupValues[2].toLongOrNull() ?: 0L
                    val token = wm.groupValues[3]
                    if (token.isEmpty()) continue
                    textBuilder.append(token)
                    words += LyricWord(
                        startMs = (lineStart + relStart).coerceAtLeast(0L),
                        durationMs = wDur.coerceAtLeast(1L),
                        text = token,
                    )
                }
            } else {
                val yrcMatches = YRC_WORD_REGEX.findAll(body).toList()
                for (wm in yrcMatches) {
                    val absStart = (wm.groupValues[1].toLongOrNull() ?: 0L) - offsetMs
                    val wDur = wm.groupValues[2].toLongOrNull() ?: 0L
                    val token = wm.groupValues[3]
                    if (token.isEmpty()) continue
                    textBuilder.append(token)
                    words += LyricWord(
                        startMs = absStart.coerceAtLeast(0L),
                        durationMs = wDur.coerceAtLeast(1L),
                        text = token,
                    )
                }
            }

            val fullText = textBuilder.toString().trimEnd()
            if (fullText.isNotEmpty()) {
                parsedLines += LyricLine(
                    timeMs = lineStart.coerceAtLeast(0L),
                    durationMs = lineDur.coerceAtLeast(0L),
                    text = fullText,
                    words = words,
                )
            }
        }

        if (parsedLines.isEmpty()) return emptyList()

        val withTrans = if (krcTranslations.size == parsedLines.size) {
            parsedLines.mapIndexed { idx, item ->
                val tr = krcTranslations[idx].trim()
                if (tr.isNotBlank() && tr != "//" && tr != item.text) item.copy(translation = tr) else item
            }
        } else {
            parsedLines
        }
        return withTrans.sortedBy { it.timeMs }
    }

    private fun extractKrcTranslations(langBase64: String): List<String> = runCatching<List<String>> {
        val jsonStr = String(decodeBase64Bytes(langBase64), Charsets.UTF_8)
        val contentArr = JSONObject(jsonStr).optJSONArray("content") ?: return@runCatching emptyList()
        for (i in 0 until contentArr.length()) {
            val block = contentArr.optJSONObject(i) ?: continue
            // type == 1 代表译文（type == 0 为音译罗马音）
            if (block.optInt("type", -1) == 1) {
                val lyricContent = block.optJSONArray("lyricContent") ?: continue
                val result = ArrayList<String>(lyricContent.length())
                for (j in 0 until lyricContent.length()) {
                    val rowArr = lyricContent.optJSONArray(j)
                    val joined = buildString {
                        if (rowArr != null) {
                            for (k in 0 until rowArr.length()) append(rowArr.optString(k))
                        }
                    }
                    result += joined
                }
                return@runCatching result
            }
        }
        emptyList()
    }.getOrDefault(emptyList())

    private fun parseSingleTrack(lrc: String): List<LyricLine> {
        if (lrc.isBlank()) return emptyList()
        var offsetMs = 0L
        val entries = ArrayList<LyricLine>()
        for (rawLine in lrc.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            OFFSET_TAG_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let {
                offsetMs = it
            }
            val matches = TIME_TAG_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val lastMatch = matches.last()
            val text = line.substring(lastMatch.range.last + 1).trim()
            for (match in matches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fractionRaw = match.groupValues[3]
                val millis = when (fractionRaw.length) {
                    0 -> 0L
                    1 -> (fractionRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fractionRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fractionRaw.take(3).toLongOrNull() ?: 0L
                }
                val timestamp = (minutes * 60_000L + seconds * 1_000L + millis - offsetMs).coerceAtLeast(0L)
                entries += LyricLine(timeMs = timestamp, text = text)
            }
        }
        return entries
            .filter { it.text.isNotEmpty() }
            .sortedBy { it.timeMs }
    }

    private fun fillMissingLineDurations(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines
        return lines.mapIndexed { idx, line ->
            if (line.durationMs > 0L) return@mapIndexed line
            val nextStart = lines.getOrNull(idx + 1)?.timeMs
            val estimated = if (nextStart != null && nextStart > line.timeMs) {
                (nextStart - line.timeMs).coerceAtMost(8_000L)
            } else {
                3_500L
            }
            line.copy(durationMs = estimated)
        }
    }

    /**
     * 计算当前行在 [positionMs] 时刻已唱完的精确字符进度（范围 `0f..line.text.length`）。
     * 若含 KRC/YRC 逐字时间轴则按字/词时间线性插值；若仅有整行时间戳则按整行时长平滑插值。
     */
    fun computeHighlightChars(line: LyricLine, positionMs: Long): Float {
        val totalChars = line.text.length
        if (totalChars == 0) return 0f
        if (line.words.isNotEmpty()) {
            var cursor = 0
            for (w in line.words) {
                val len = w.text.length
                if (positionMs <= w.startMs) {
                    return cursor.toFloat().coerceIn(0f, totalChars.toFloat())
                }
                val dur = w.durationMs.coerceAtLeast(1L)
                if (positionMs < w.startMs + dur) {
                    val frac = ((positionMs - w.startMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                    return (cursor + len * frac).coerceIn(0f, totalChars.toFloat())
                }
                cursor += len
            }
            return totalChars.toFloat()
        }
        if (positionMs <= line.timeMs) return 0f
        val dur = line.durationMs.coerceAtLeast(1L)
        val frac = ((positionMs - line.timeMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        return (totalChars * frac).coerceIn(0f, totalChars.toFloat())
    }

    fun activeLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs + 80L) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private fun decodeBase64Bytes(input: String): ByteArray {
        val out = ByteArrayOutputStream((input.length * 3) / 4)
        var buffer = 0
        var bitsCollected = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch.code - 'A'.code
                in 'a'..'z' -> ch.code - 'a'.code + 26
                in '0'..'9' -> ch.code - '0'.code + 52
                '+', '-' -> 62
                '/', '_' -> 63
                '=' -> break
                else -> continue
            }
            buffer = (buffer shl 6) or v
            bitsCollected += 6
            if (bitsCollected >= 8) {
                bitsCollected -= 8
                out.write((buffer shr bitsCollected) and 0xff)
            }
        }
        return out.toByteArray()
    }
}
