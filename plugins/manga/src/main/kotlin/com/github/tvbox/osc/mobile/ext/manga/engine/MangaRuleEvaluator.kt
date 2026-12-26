package com.github.tvbox.osc.mobile.ext.manga.engine

import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 漫画规则求值器（兼容阅读 3.0 Legado CSS / Jsoup / XPath / JSONPath / Regex `##...##...###` / `||` / `&&` + 智能漫画图流提取）：
 * - 内置正则与 XPath 转译缓存，2000+ 话长篇漫画目录毫秒级解析
 * - 针对漫画站点强化 `<amp-img>`、`data-src`、`data-original`、`data-url`、`data-lazy-src`、`srcset` 图床链接提取与广告小图标剔除
 */
object MangaRuleEvaluator {
    private val REGEX_CACHE = ConcurrentHashMap<String, Regex>()
    private val XPATH_CACHE = ConcurrentHashMap<String, String>()

    private val IMG_TAG_SRC_REGEX = Regex(
        """<(?:amp-)?img\b[^>]*?\b(?:data-original|data-src|data-url|data-lazy-src|data-echo|v-lazy|src)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val RAW_IMG_URL_REGEX = Regex(
        """https?://[^\s"'<>\\]+\.(?:jpg|jpeg|png|webp|avif|gif)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val JUNK_IMG_KEYWORDS = listOf(
        "default_cover",
        "placeholder",
        "loading.",
        "avatar",
        "favicon",
        "logo.",
        "/logo_",
        "blank.gif",
        "1x1.",
        "pixel.gif",
        "hm.baidu.com",
        "cnzz.com",
    )

    private fun cachedRegex(pattern: String): Regex? =
        REGEX_CACHE[pattern] ?: runCatching {
            Regex(pattern, setOf(RegexOption.DOT_MATCHES_ALL))
        }.getOrNull()?.also {
            if (REGEX_CACHE.size > 512) REGEX_CACHE.clear()
            REGEX_CACHE[pattern] = it
        }

    fun splitJsBlocks(rule: String): Pair<String, List<String>> {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return "" to emptyList()
        if (trimmed.startsWith("@js:", ignoreCase = true)) {
            return "" to listOf(trimmed.substring(4).trim())
        }
        val scripts = ArrayList<String>()
        var remaining = trimmed
        val tagRegex = Regex("""<js>([\s\S]*?)</js>""", RegexOption.IGNORE_CASE)
        val firstMatch = tagRegex.find(remaining)
        val preRule = if (firstMatch != null) {
            for (m in tagRegex.findAll(remaining)) {
                scripts += m.groupValues[1].trim()
            }
            remaining.substring(0, firstMatch.range.first).trim()
        } else {
            val atJsIdx = remaining.indexOf("@js:", ignoreCase = true)
            if (atJsIdx >= 0) {
                scripts += remaining.substring(atJsIdx + 4).trim()
                remaining.substring(0, atJsIdx).trim()
            } else {
                remaining
            }
        }
        return preRule to scripts
    }

    fun extractPutDirectives(rule: String): Pair<String, Map<String, String>> {
        if (!rule.contains("@put:", ignoreCase = true)) return rule to emptyMap()
        val puts = LinkedHashMap<String, String>()
        val putRegex = Regex("""@put:\s*(\{[^{}]+\})""", RegexOption.IGNORE_CASE)
        val cleaned = putRegex.replace(rule) { match ->
            runCatching {
                val obj = JSONObject(match.groupValues[1])
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    puts[k] = obj.optString(k)
                }
            }
            ""
        }.trim()
        return cleaned to puts
    }

    fun selectElements(
        body: String,
        baseUrl: String,
        listRule: String,
        cachedDoc: Document? = null,
    ): List<Any> {
        var cleanRule = listRule.trim()
        if (cleanRule.isEmpty()) return emptyList()

        var reverse = false
        if (cleanRule.startsWith("-")) {
            reverse = true
            cleanRule = cleanRule.substring(1).trim()
        } else if (cleanRule.startsWith("+")) {
            cleanRule = cleanRule.substring(1).trim()
        }

        if (cleanRule.contains("||")) {
            for (branch in cleanRule.split("||")) {
                val res = selectElements(body, baseUrl, branch, cachedDoc)
                if (res.isNotEmpty()) return if (reverse) res.reversed() else res
            }
            return emptyList()
        }

        val trimmedBody = body.trimStart()
        val isJsonRule = cleanRule.startsWith("$") || cleanRule.startsWith("@json:", ignoreCase = true)
        val isJsonBody = trimmedBody.startsWith("{") || trimmedBody.startsWith("[")

        val list: List<Any> = if (isJsonRule || (isJsonBody && !cleanRule.startsWith("<") && !cleanRule.contains("@tag.") && !cleanRule.startsWith("//"))) {
            val path = cleanRule.removePrefix("@json:").removePrefix("@JSON:").trim()
            selectJsonItems(trimmedBody, path)
        } else {
            val doc = cachedDoc ?: Jsoup.parse(body, baseUrl)
            selectDomElements(doc, cleanRule)
        }
        return if (reverse) list.reversed() else list
    }

    fun evalString(
        item: Any,
        rule: String,
        baseUrl: String = "",
        isUrl: Boolean = false,
        vars: Map<String, String> = emptyMap(),
    ): String {
        var working = rule.trim()
        if (working.isEmpty()) {
            if (isUrl && item is Element) {
                val direct = item.attr("href").ifBlank { item.attr("data-src") }.ifBlank { item.attr("src") }
                if (direct.isNotBlank()) return MangaHttp.resolveUrl(baseUrl, direct)
            }
            return ""
        }

        if (vars.isNotEmpty() && working.contains("@get:{", ignoreCase = true)) {
            working = Regex("""@get:\{\s*([A-Za-z0-9_.-]+)\s*\}""", RegexOption.IGNORE_CASE)
                .replace(working) { m -> vars[m.groupValues[1]].orEmpty() }
        }

        // Inline `{$.field}` template interpolation for JSON items
        if (working.contains("{$.")) {
            working = Regex("""\{\$(\.[A-Za-z0-9_.\[\]*]+)\}""").replace(working) { m ->
                evalJsonString(item, "$" + m.groupValues[1])
            }
        }

        // Regex post-processor `rule##pattern##replacement###` or `rule##pattern##replacement`
        var regexPattern: String? = null
        var regexReplacement = ""
        var regexFirstOnly = false
        if (working.contains("##")) {
            val parts = working.split("##")
            working = parts[0].trim()
            regexPattern = parts.getOrNull(1)
            val rawRep = parts.getOrNull(2).orEmpty()
            if (parts.size >= 4 && parts[3].isEmpty()) {
                regexFirstOnly = true
                regexReplacement = rawRep
            } else if (rawRep.endsWith("#") && parts.size == 3 && working.endsWith("#")) {
                regexReplacement = rawRep
            } else {
                regexReplacement = rawRep
            }
            if (rule.endsWith("###")) {
                regexFirstOnly = true
            }
        }

        if (working.contains("||")) {
            for (alt in working.split("||")) {
                val v = evalSingleCore(item, alt.trim(), baseUrl, isUrl)
                if (v.isNotBlank()) {
                    return applyRegexTransform(v, regexPattern, regexReplacement, regexFirstOnly, baseUrl, isUrl)
                }
            }
            return ""
        }

        if (working.contains("&&")) {
            val joined = working.split("&&")
                .map { evalSingleCore(item, it.trim(), baseUrl, isUrl) }
                .filter { it.isNotBlank() }
                .joinToString("\n")
            return applyRegexTransform(joined, regexPattern, regexReplacement, regexFirstOnly, baseUrl, isUrl)
        }

        val rawVal = if (working.isEmpty()) {
            when (item) {
                is String -> item
                is Element -> if (isUrl) item.attr("href").ifBlank { item.outerHtml() } else item.text()
                else -> item.toString()
            }
        } else {
            evalSingleCore(item, working, baseUrl, isUrl)
        }
        return applyRegexTransform(rawVal, regexPattern, regexReplacement, regexFirstOnly, baseUrl, isUrl)
    }

    fun evalStringList(
        item: Any,
        rule: String,
        baseUrl: String = "",
        isUrl: Boolean = false,
    ): List<String> {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return emptyList()

        if (trimmed.contains("||")) {
            for (branch in trimmed.split("||")) {
                val got = evalStringList(item, branch.trim(), baseUrl, isUrl)
                if (got.isNotEmpty()) return got
            }
            return emptyList()
        }

        var coreRule = trimmed
        var regexPattern: String? = null
        var regexRep = ""
        val firstOnly = trimmed.endsWith("###")
        if (coreRule.contains("##")) {
            val parts = coreRule.split("##")
            coreRule = parts[0].trim()
            regexPattern = parts.getOrNull(1)
            regexRep = parts.getOrNull(2).orEmpty()
        }

        val rawList: List<String> = when {
            coreRule.startsWith("$") || coreRule.startsWith("@json:", ignoreCase = true) -> {
                val jsonItems = selectJsonItems(item, coreRule.removePrefix("@json:").removePrefix("@JSON:").trim())
                jsonItems.map { it.toString().trim() }.filter { it.isNotEmpty() }
            }
            item is Element -> {
                evalDomStringList(item, coreRule)
            }
            item is String -> {
                val t = item.trimStart()
                if (t.startsWith("{") || t.startsWith("[")) {
                    selectJsonItems(t, coreRule).map { it.toString().trim() }.filter { it.isNotEmpty() }
                } else {
                    evalDomStringList(Jsoup.parse(item, baseUrl), coreRule)
                }
            }
            else -> emptyList()
        }

        return rawList.mapNotNull { v ->
            val transformed = applyRegexTransform(v, regexPattern, regexRep, firstOnly, baseUrl, isUrl).trim()
            transformed.takeIf { it.isNotEmpty() }
        }
    }

    /**
     * 从章节响应（HTML 片段、完整网页、JSON 数组、换行 URL 文本）智能提取高清漫画图片列表
     */
    fun extractImageUrlsFromHtmlOrText(raw: String, baseUrl: String): List<String> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()

        val found = LinkedHashSet<String>()

        // 1. JSON array or JSON object containing image list
        if (text.startsWith("[") || text.startsWith("{")) {
            runCatching {
                if (text.startsWith("[")) {
                    collectImageStringsFromJson(JSONArray(text), baseUrl, found)
                } else {
                    collectImageStringsFromJson(JSONObject(text), baseUrl, found)
                }
            }
            if (found.isNotEmpty()) return found.toList()
        }

        // 2. HTML <amp-img> / <img> tags prioritizing lazy-load attributes over placeholder `src`
        if (text.contains("<img", ignoreCase = true) || text.contains("<amp-img", ignoreCase = true)) {
            val doc = runCatching { Jsoup.parse(text, baseUrl) }.getOrNull()
            if (doc != null) {
                for (el in doc.select("amp-img, img")) {
                    // Skip placeholder amp-img children
                    if (el.hasAttr("placeholder") || el.hasAttr("fallback")) continue
                    val candidate = listOf(
                        el.attr("data-original"),
                        el.attr("data-src"),
                        el.attr("data-url"),
                        el.attr("data-lazy-src"),
                        el.attr("data-echo"),
                        el.attr("src"),
                    ).firstOrNull { u ->
                        val clean = u.trim()
                        clean.isNotEmpty() && !clean.startsWith("data:image", ignoreCase = true) && !isJunkImageUrl(clean)
                    }?.trim().orEmpty()

                    if (candidate.isNotEmpty()) {
                        val abs = MangaHttp.resolveUrl(baseUrl, candidate)
                        if (abs.startsWith("http", ignoreCase = true) && !isJunkImageUrl(abs)) {
                            found += abs
                        }
                    }
                }
            }
            if (found.isEmpty()) {
                for (m in IMG_TAG_SRC_REGEX.findAll(text)) {
                    val u = m.groupValues[1].trim()
                    if (u.isNotEmpty() && !u.startsWith("data:", true) && !isJunkImageUrl(u)) {
                        val abs = MangaHttp.resolveUrl(baseUrl, u)
                        if (abs.startsWith("http", true)) found += abs
                    }
                }
            }
            if (found.isNotEmpty()) return found.toList()
        }

        // 3. Newline / `&&` separated direct URLs or embedded raw image URLs
        for (line in text.split(Regex("""[\r\n]+|&&"""))) {
            val clean = line.trim().removeSurrounding("\"").removeSurrounding("'")
            if (clean.startsWith("http://", true) || clean.startsWith("https://", true) || clean.startsWith("//")) {
                val abs = MangaHttp.resolveUrl(baseUrl, clean)
                if (!isJunkImageUrl(abs)) found += abs
            }
        }
        if (found.isNotEmpty()) return found.toList()

        for (m in RAW_IMG_URL_REGEX.findAll(text)) {
            val u = m.value.trim()
            if (!isJunkImageUrl(u)) found += u
        }
        return found.toList()
    }

    fun isJunkImageUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.endsWith(".svg") || lower.endsWith(".ico")) return true
        return JUNK_IMG_KEYWORDS.any { lower.contains(it) }
    }

    private fun collectImageStringsFromJson(node: Any?, baseUrl: String, out: MutableSet<String>) {
        when (node) {
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectImageStringsFromJson(node.opt(i), baseUrl, out)
                }
            }
            is JSONObject -> {
                val priorityKeys = listOf("url", "img", "image", "src", "pic", "imageUrl", "origUrl")
                var hitDirect = false
                for (k in priorityKeys) {
                    val v = node.optString(k).trim()
                    if (v.startsWith("http", true) || v.startsWith("//") || v.endsWith(".jpg", true) || v.endsWith(".webp", true) || v.endsWith(".png", true)) {
                        val abs = MangaHttp.resolveUrl(baseUrl, v)
                        if (abs.startsWith("http", true) && !isJunkImageUrl(abs)) {
                            out += abs
                            hitDirect = true
                        }
                    }
                }
                if (!hitDirect) {
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val child = node.opt(k)
                        if (child is JSONArray || child is JSONObject) {
                            collectImageStringsFromJson(child, baseUrl, out)
                        }
                    }
                }
            }
            is String -> {
                val s = node.trim()
                if ((s.startsWith("http", true) || s.startsWith("//")) && !isJunkImageUrl(s)) {
                    out += MangaHttp.resolveUrl(baseUrl, s)
                }
            }
        }
    }

    private fun applyRegexTransform(
        input: String,
        pattern: String?,
        replacement: String,
        firstOnly: Boolean,
        baseUrl: String,
        isUrl: Boolean,
    ): String {
        var res = input.trim()
        if (!pattern.isNullOrEmpty()) {
            val rx = cachedRegex(pattern)
            if (rx != null) {
                res = if (firstOnly) {
                    val m = rx.find(res)
                    if (m != null) {
                        var tpl = replacement
                        for (g in m.groupValues.indices) {
                            tpl = tpl.replace("$$g", m.groupValues[g])
                        }
                        tpl
                    } else {
                        ""
                    }
                } else {
                    rx.replace(res, replacement)
                }
            }
        }
        res = res.trim()
        if (isUrl && res.isNotEmpty() && baseUrl.isNotEmpty()) {
            res = MangaHttp.resolveUrl(baseUrl, res)
        }
        return res
    }

    private fun evalSingleCore(item: Any, rule: String, baseUrl: String, isUrl: Boolean): String {
        if (rule.startsWith("$") || rule.startsWith("@json:", ignoreCase = true)) {
            val v = evalJsonString(item, rule.removePrefix("@json:").removePrefix("@JSON:").trim())
            return if (isUrl && v.isNotEmpty()) MangaHttp.resolveUrl(baseUrl, v) else v
        }
        val element: Element = when (item) {
            is Element -> item
            is String -> {
                val t = item.trimStart()
                if (t.startsWith("{") || t.startsWith("[")) {
                    val v = evalJsonString(t, rule)
                    return if (isUrl && v.isNotEmpty()) MangaHttp.resolveUrl(baseUrl, v) else v
                }
                Jsoup.parse(item, baseUrl)
            }
            is JSONObject -> {
                val v = evalJsonString(item, if (rule.startsWith("$")) rule else "$.$rule")
                return if (isUrl && v.isNotEmpty()) MangaHttp.resolveUrl(baseUrl, v) else v
            }
            else -> return ""
        }
        val out = evalDomStringList(element, rule).joinToString("\n").trim()
        return if (isUrl && out.isNotEmpty()) MangaHttp.resolveUrl(baseUrl, out.lineSequence().first().trim()) else out
    }

    // ─────────────────────── DOM / Legado Jsoup / XPath ───────────────────────

    private fun selectDomElements(root: Element, rawRule: String): List<Element> {
        val rule = rawRule.trim()
        if (rule.isEmpty()) return emptyList()
        if (rule.startsWith("//") || rule.startsWith("@xpath:", ignoreCase = true)) {
            val css = xpathToCss(rule.removePrefix("@xpath:").removePrefix("@XPath:").trim())
            return runCatching { root.select(css) }.getOrDefault(emptyList())
        }
        if (rule.startsWith("@css:", ignoreCase = true)) {
            val sel = rule.substring(5).trim()
            return runCatching { root.select(sel) }.getOrDefault(emptyList())
        }

        val steps = rule.split("@").map { it.trim() }.filter { it.isNotEmpty() }
        var current: List<Element> = listOf(root)
        for (step in steps) {
            current = stepSelectElements(current, step)
            if (current.isEmpty()) break
        }
        return current
    }

    private fun evalDomStringList(root: Element, rawRule: String): List<String> {
        val rule = rawRule.trim()
        if (rule.startsWith("//") || rule.startsWith("@xpath:", ignoreCase = true)) {
            val xp = rule.removePrefix("@xpath:").removePrefix("@XPath:").trim()
            val attrMatch = Regex("""/@([A-Za-z0-9_-]+)$""").find(xp)
            val attr = attrMatch?.groupValues?.get(1)
            val elemXp = if (attrMatch != null) xp.substring(0, attrMatch.range.first) else xp.removeSuffix("/text()")
            val elems = selectDomElements(root, elemXp.ifEmpty { "//*" })
            return elems.mapNotNull { el ->
                val v = if (attr != null) el.attr(attr) else el.text()
                v.trim().takeIf { it.isNotEmpty() }
            }
        }
        if (rule.startsWith("@css:", ignoreCase = true)) {
            val body = rule.substring(5).trim()
            val atIdx = body.lastIndexOf('@')
            val sel = if (atIdx > 0) body.substring(0, atIdx).trim() else body
            val terminal = if (atIdx > 0) body.substring(atIdx + 1).trim() else "text"
            val elems = runCatching { root.select(sel) }.getOrDefault(emptyList())
            return elems.mapNotNull { extractTerminal(it, terminal).takeIf { s -> s.isNotEmpty() } }
        }

        val steps = rule.split("@").map { it.trim() }.filter { it.isNotEmpty() }
        if (steps.isEmpty()) return emptyList()

        val last = steps.last()
        val isTerminalAttr = last in setOf("text", "textNodes", "ownText", "html", "all", "href", "src", "data-src", "data-original", "data-url", "title", "alt", "content", "value")
        val selectorSteps = if (isTerminalAttr) steps.dropLast(1) else steps
        val terminal = if (isTerminalAttr) last else "text"

        var current: List<Element> = listOf(root)
        for (step in selectorSteps) {
            current = stepSelectElements(current, step)
            if (current.isEmpty()) return emptyList()
        }
        return current.mapNotNull { extractTerminal(it, terminal).takeIf { s -> s.isNotEmpty() } }
    }

    private fun extractTerminal(el: Element, terminal: String): String = when (terminal) {
        "text" -> el.text().trim()
        "ownText" -> el.ownText().trim()
        "textNodes" -> el.textNodes().map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        "html", "all" -> el.outerHtml()
        "src" -> el.attr("data-original").ifBlank { el.attr("data-src") }.ifBlank { el.attr("src") }.trim()
        else -> {
            if ((terminal == "href" || terminal == "a") && !el.tagName().equals("a", true)) {
                el.attr(terminal).ifBlank { el.selectFirst("a")?.attr("href").orEmpty() }.trim()
            } else {
                el.attr(terminal).trim()
            }
        }
    }

    private fun stepSelectElements(parents: List<Element>, rawStep: String): List<Element> {
        var step = rawStep.trim()
        if (step.isEmpty()) return parents

        // Optional `[start:end]` or `.0` / `.-1` index slice
        var sliceSpec: String? = null
        val bracketMatch = Regex("""^(.*)\[([0-9:\-,!]+)]$""").find(step)
        if (bracketMatch != null && !step.startsWith("[")) {
            val prefix = bracketMatch.groupValues[1].trim()
            val inside = bracketMatch.groupValues[2].trim()
            if (inside.contains(":") || inside.all { it.isDigit() || it == '-' || it == ',' || it == '!' }) {
                step = prefix
                sliceSpec = inside
            }
        }

        var indexTail: Int? = null
        val dotIndexMatch = Regex("""^(.*)\.(-?\d+)$""").find(step)
        if (dotIndexMatch != null && !step.startsWith(".")) {
            val pre = dotIndexMatch.groupValues[1]
            if (!pre.equals("class", true) && !pre.equals("tag", true) && !pre.equals("id", true)) {
                step = pre
                indexTail = dotIndexMatch.groupValues[2].toIntOrNull()
            }
        }

        val collected = ArrayList<Element>()
        for (p in parents) {
            val matched: List<Element> = when {
                step == "children" -> p.children()
                step.startsWith("class.") -> {
                    val cls = step.removePrefix("class.").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val css = cls.joinToString("") { ".$it" }
                    runCatching { p.select(css) }.getOrDefault(emptyList())
                }
                step.startsWith("id.") -> {
                    val id = step.removePrefix("id.").trim()
                    runCatching { p.select("#$id") }.getOrDefault(emptyList())
                }
                step.startsWith("tag.") -> {
                    val tag = step.removePrefix("tag.").trim()
                    if (p.tagName().equals(tag, true) && parents.size > 1) {
                        val sub = p.select(tag)
                        if (sub.isNotEmpty()) sub else listOf(p)
                    } else {
                        runCatching { p.select(tag) }.getOrDefault(emptyList())
                    }
                }
                step.startsWith("text.") -> {
                    val kw = step.removePrefix("text.").trim()
                    p.getElementsContainingOwnText(kw)
                }
                else -> {
                    if (p.tagName().equals(step, true) && parents.size > 1) {
                        listOf(p)
                    } else {
                        runCatching { p.select(step) }.getOrDefault(emptyList())
                    }
                }
            }
            for (el in matched) {
                if (!collected.contains(el)) collected += el
            }
        }

        var result: List<Element> = collected
        if (indexTail != null && result.isNotEmpty()) {
            val idx = if (indexTail < 0) result.size + indexTail else indexTail
            result = if (idx in result.indices) listOf(result[idx]) else emptyList()
        }
        if (sliceSpec != null && result.isNotEmpty()) {
            result = applySlice(result, sliceSpec)
        }
        return result
    }

    private fun <T> applySlice(list: List<T>, spec: String): List<T> {
        if (spec.startsWith("!")) {
            val excluded = spec.removePrefix("!").split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .map { if (it < 0) list.size + it else it }
                .toSet()
            return list.filterIndexed { idx, _ -> idx !in excluded }
        }
        if (spec.contains(":")) {
            val parts = spec.split(":")
            val startRaw = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
            val endRaw = parts.getOrNull(1)?.trim()?.toIntOrNull()
            val start = (if (startRaw < 0) list.size + startRaw else startRaw).coerceIn(0, list.size)
            val end = when {
                endRaw == null -> list.size
                endRaw < 0 -> (list.size + endRaw + 1).coerceIn(0, list.size)
                else -> endRaw.coerceIn(0, list.size)
            }
            return if (start < end) list.subList(start, end) else emptyList()
        }
        val indices = spec.split(",").mapNotNull { it.trim().toIntOrNull() }
        return indices.mapNotNull { raw ->
            val idx = if (raw < 0) list.size + raw else raw
            list.getOrNull(idx)
        }
    }

    private fun xpathToCss(xpath: String): String =
        XPATH_CACHE[xpath] ?: run {
            var s = xpath.trim()
                .removeSuffix("/text()")
                .replace(Regex("""/@[A-Za-z0-9_-]+$"""), "")
            s = s.replace(Regex("""\[\s*@id\s*=\s*['"]([^'"]+)['"]\s*]"""), "#$1")
            s = s.replace(Regex("""\[\s*contains\(\s*@class\s*,\s*['"]([^'"]+)['"]\s*\)\s*]"""), ".$1")
            s = s.replace(Regex("""\[\s*@class\s*=\s*['"]([^'"]+)['"]\s*]""") ) { m ->
                "." + m.groupValues[1].trim().split(Regex("\\s+")).joinToString(".")
            }
            s = s.replace(Regex("""\[(\d+)]"""), ":nth-of-type($1)")
            s = s.replace("//*", "*")
            s = s.replace("//", " ")
            s = s.replace("/", " > ")
            s = s.trim().removePrefix(">").trim()
            val out = s.ifEmpty { "*" }
            if (XPATH_CACHE.size > 256) XPATH_CACHE.clear()
            XPATH_CACHE[xpath] = out
            out
        }

    // ─────────────────────── Lightweight JSONPath ───────────────────────

    private fun selectJsonItems(source: Any, rawPath: String): List<Any> {
        val root: Any = when (source) {
            is JSONObject, is JSONArray -> source
            is String -> {
                val t = source.trim()
                runCatching {
                    if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
                }.getOrNull() ?: return emptyList()
            }
            else -> return emptyList()
        }
        val clean = rawPath.trim().removePrefix("$").removePrefix(".")
        if (clean.isEmpty()) {
            return if (root is JSONArray) {
                (0 until root.length()).mapNotNull { root.opt(it) }
            } else {
                listOf(root)
            }
        }
        val tokens = clean.split('.').filter { it.isNotEmpty() }
        var current: List<Any> = listOf(root)
        for (tok in tokens) {
            val next = ArrayList<Any>()
            val arrMatch = Regex("""^([^\[]*)\[(\*|\d+)]$""").find(tok)
            if (arrMatch != null) {
                val key = arrMatch.groupValues[1]
                val idxSpec = arrMatch.groupValues[2]
                for (node in current) {
                    val target = if (key.isEmpty()) node else (node as? JSONObject)?.opt(key)
                    if (target is JSONArray) {
                        if (idxSpec == "*") {
                            for (i in 0 until target.length()) target.opt(i)?.let { next += it }
                        } else {
                            val idx = idxSpec.toIntOrNull() ?: -1
                            if (idx in 0 until target.length()) target.opt(idx)?.let { next += it }
                        }
                    }
                }
            } else {
                for (node in current) {
                    when (node) {
                        is JSONObject -> {
                            val v = node.opt(tok)
                            if (v is JSONArray) {
                                for (i in 0 until v.length()) v.opt(i)?.let { next += it }
                            } else if (v != null && v != JSONObject.NULL) {
                                next += v
                            }
                        }
                        is JSONArray -> {
                            for (i in 0 until node.length()) {
                                (node.opt(i) as? JSONObject)?.opt(tok)?.let { v ->
                                    if (v != JSONObject.NULL) next += v
                                }
                            }
                        }
                    }
                }
            }
            current = next
            if (current.isEmpty()) break
        }
        return current
    }

    private fun evalJsonString(source: Any, rawPath: String): String {
        val items = selectJsonItems(source, rawPath)
        return items.joinToString("\n") { it.toString() }.trim()
    }
}
