package com.github.tvbox.osc.mobile.ext.novel.engine

import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 开源阅读（Legado 3.0）全语法规则求值器：
 * 支持：
 * - 组合算子：`||`（回退）、`&&`（拼接）、`%%`（交错合并），以及前缀 `-`（倒序）与 `+`（正序保持）
 * - 变量存取：`@put:{key:"rule"}` 与 `@get:{key}` 跨阶段变量传递
 * - 正则净化尾缀：`rule##regex##replacement` 或 `rule##regex`
 * - 正则捕获组模板：`:pattern` / `@regex:pattern` 配合 `$1`、`$2`（含 `https://x.com/$1/$2.html` 内联模板）
 * - JSONPath 规则：`$.data.list[*]`、`@json:$.title`、`$.chapterListWithVolume.*.*`、`{{$.field}}` 与 `{{jsExpr}}`
 * - Legado DOM 链式选择器：`class.xxx@tag.a.0@text`、`id.list@tag.dd[6:-1]@tag.a`、`!0:1` 索引排除、方括号切片 `[start:end]`
 * - 正文段落换行保护：当 `preserveLineBreaks = true` 且选择器未显式指定属性时，自动保留 HTML `<p>`/`<br>` 段落换行并剔除脚本广告节点
 * - 标准 `@css:`、XPath `//div[@id='...']` 以及 `<js>...</js>` / `@js:...` 脚本规则
 */
object LegadoRuleEvaluator {

    fun interface JsRunner {
        fun eval(code: String, result: Any?, baseUrl: String): String
    }

    private data class RegexReplaceSpec(
        val pattern: String,
        val replacement: String,
        val extractFirstOnly: Boolean,
    )

    private val TEMPLATE_VAR_REGEX = Regex("""\{\{([^{}]+)\}\}""")
    private val SINGLE_BRACE_JSON_VAR_REGEX = Regex("""\{(\$\.[^{}]+)\}""")
    private val GET_VAR_REGEX = Regex("""@get:\{\s*([A-Za-z0-9_.-]+)\s*\}""", RegexOption.IGNORE_CASE)
    private val PUT_DIRECTIVE_REGEX = Regex("""@put:\{(\s*[^}]+\s*)\}""", RegexOption.IGNORE_CASE)
    private val REGEX_GROUP_TOKEN = Regex("""\$(\d+)""")
    private val JS_BLOCK_REGEX = Regex("""<js>([\s\S]*?)</js>""", RegexOption.IGNORE_CASE)

    private val compiledRegexCache = ConcurrentHashMap<String, Regex>()
    private val xpathCssCache = ConcurrentHashMap<String, Pair<String, String>>()

    private fun getCachedRegex(pattern: String, dotAll: Boolean = false): Regex? {
        if (pattern.isEmpty()) return null
        val key = if (dotAll) "S:$pattern" else "M:$pattern"
        compiledRegexCache[key]?.let { return it }
        val built = runCatching {
            val opts = if (dotAll) setOf(RegexOption.DOT_MATCHES_ALL) else setOf(RegexOption.MULTILINE)
            Regex(pattern, opts)
        }.getOrNull() ?: return null
        if (compiledRegexCache.size > 512) compiledRegexCache.clear()
        compiledRegexCache[key] = built
        return built
    }

    fun extractList(
        contextItem: Any,
        rawRule: String?,
        baseUrl: String = "",
        jsRunner: JsRunner? = null,
        vars: MutableMap<String, String>? = null,
    ): List<Any> {
        var rule = rawRule?.trim().orEmpty()
        if (rule.isEmpty()) return emptyList()

        // Strip @Header:{...} prefix if attached to rule
        if (rule.startsWith("@Header:", ignoreCase = true)) {
            val closeBrace = rule.indexOf('}')
            if (closeBrace > 0) rule = rule.substring(closeBrace + 1).trim()
        }

        var reversed = false
        var cleanRule = when {
            rule.startsWith("-") -> {
                reversed = true
                rule.substring(1).trim()
            }
            rule.startsWith("+") -> rule.substring(1).trim()
            else -> rule
        }
        if (vars != null) {
            cleanRule = applyGetVars(cleanRule, vars)
        }

        splitTopLevel(cleanRule, "||")?.let { parts ->
            for (part in parts) {
                val res = extractList(contextItem, part, baseUrl, jsRunner, vars)
                if (res.isNotEmpty()) return if (reversed) res.reversed() else res
            }
            return emptyList()
        }
        splitTopLevel(cleanRule, "&&")?.let { parts ->
            val merged = ArrayList<Any>()
            parts.forEach { merged.addAll(extractList(contextItem, it, baseUrl, jsRunner, vars)) }
            return if (reversed) merged.reversed() else merged
        }
        splitTopLevel(cleanRule, "%%")?.let { parts ->
            val lists = parts.map { extractList(contextItem, it, baseUrl, jsRunner, vars) }
            val maxSize = lists.maxOfOrNull { it.size } ?: 0
            val interleaved = ArrayList<Any>()
            for (i in 0 until maxSize) {
                for (list in lists) {
                    if (i < list.size) interleaved += list[i]
                }
            }
            return if (reversed) interleaved.reversed() else interleaved
        }

        val (coreRule, _) = splitRegexReplace(cleanRule)
        val (preJsRule, jsTail) = splitJsBlocks(coreRule)

        var workingTarget: Any = contextItem
        if (preJsRule.isNotEmpty()) {
            workingTarget = evaluateListCore(workingTarget, preJsRule)
        }
        if (jsTail.isNotEmpty()) {
            val evaluated = runJsTail(jsTail, workingTarget, baseUrl, jsRunner)
            workingTarget = parseJsonOrHtmlContainer(evaluated)
        }

        val finalList = when (workingTarget) {
            is List<*> -> workingTarget.filterNotNull()
            is JSONArray -> (0 until workingTarget.length()).mapNotNull { workingTarget.opt(it) }
            else -> listOf(workingTarget)
        }
        return if (reversed) finalList.reversed() else finalList
    }

    fun extractString(
        contextItem: Any,
        rawRule: String?,
        baseUrl: String = "",
        isUrl: Boolean = false,
        preserveLineBreaks: Boolean = false,
        jsRunner: JsRunner? = null,
        vars: MutableMap<String, String>? = null,
    ): String {
        var rule = rawRule?.trim().orEmpty()
        if (rule.isEmpty()) return ""

        // Process and strip `@put:{k: "subRule"}` directives first
        if (rule.contains("@put:{", ignoreCase = true)) {
            rule = PUT_DIRECTIVE_REGEX.replace(rule) { match ->
                val body = "{${match.groupValues[1]}}"
                runCatching {
                    val putObj = JSONObject(body)
                    putObj.keys().forEach { k ->
                        val subRule = putObj.optString(k)
                        val v = extractString(contextItem, subRule, baseUrl, isUrl = false, jsRunner = jsRunner, vars = vars)
                        vars?.put(k, v)
                    }
                }
                ""
            }.trim()
            if (rule.isEmpty()) return ""
        }

        val hadGetVar = vars != null && rule.contains("@get:{", ignoreCase = true)
        if (hadGetVar && vars != null) {
            rule = applyGetVars(rule, vars)
            if (!rule.contains("{{") && !rule.contains("{$.") && !rule.contains("<js>", ignoreCase = true) && !looksLikeSelectorOrScriptRule(rule)) {
                val (literalText, replaceSpec) = splitRegexReplace(rule)
                val out = if (replaceSpec != null) {
                    applyRegexReplace(literalText, replaceSpec).trim()
                } else {
                    literalText.trim()
                }
                return if (isUrl && out.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, out) else out
            }
        }

        // Regex capture group interpolation (e.g. "/book/$1/$2.html" or "$1" when contextItem is regex match JSONObject)
        if (contextItem is JSONObject && contextItem.has("$0") && REGEX_GROUP_TOKEN.containsMatchIn(rule) &&
            !rule.startsWith("$.") && !rule.startsWith("@js:", ignoreCase = true)
        ) {
            val (coreTemplate, replaceSpec) = splitRegexReplace(rule)
            var interpolated = REGEX_GROUP_TOKEN.replace(coreTemplate) { m ->
                contextItem.optString("$${m.groupValues[1]}")
            }
            if (replaceSpec != null) {
                interpolated = applyRegexReplace(interpolated, replaceSpec)
            }
            val t = interpolated.trim()
            return if (isUrl && t.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, t) else t
        }

        // Handle `{{...}}` and `{$.field}` template placeholders
        if (((rule.contains("{{") && rule.contains("}}")) || rule.contains("{$.")) && !rule.startsWith("@js:", ignoreCase = true)) {
            val (coreWithTpl, replaceSpec) = splitRegexReplace(rule)
            var interpolated = TEMPLATE_VAR_REGEX.replace(coreWithTpl) { match ->
                val inner = match.groupValues[1].trim()
                if (looksLikeJsExpression(inner)) {
                    jsRunner?.eval(inner, contextItem.toString(), baseUrl)
                        ?: evalSimpleArithmeticOrString(inner).orEmpty()
                } else {
                    extractString(contextItem, inner, baseUrl, isUrl = false, jsRunner = jsRunner, vars = vars)
                }
            }
            if (interpolated.contains("{$.")) {
                interpolated = SINGLE_BRACE_JSON_VAR_REGEX.replace(interpolated) { match ->
                    extractString(contextItem, match.groupValues[1].trim(), baseUrl, isUrl = false, jsRunner = jsRunner, vars = vars)
                }
            }
            if (replaceSpec != null) {
                interpolated = applyRegexReplace(interpolated, replaceSpec)
            }
            val t = interpolated.trim()
            return if (isUrl && t.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, t) else t
        }

        splitTopLevel(rule, "||")?.let { parts ->
            for (part in parts) {
                val v = extractString(contextItem, part, baseUrl, isUrl, preserveLineBreaks, jsRunner, vars)
                if (v.isNotBlank()) return v
            }
            return ""
        }
        splitTopLevel(rule, "&&")?.let { parts ->
            return parts.map { extractString(contextItem, it, baseUrl, isUrl, preserveLineBreaks, jsRunner, vars) }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
        }

        val (coreRule, replaceSpec) = splitRegexReplace(rule)
        val (preJsRule, jsTail) = splitJsBlocks(coreRule)

        var value = if (preJsRule.isEmpty()) {
            when (contextItem) {
                is Element -> if (preserveLineBreaks) TextPurifier.htmlToLineSeparatedText(contextItem.html()) else contextItem.text()
                else -> contextItem.toString()
            }
        } else {
            evaluateStringCore(
                contextItem = contextItem,
                rule = preJsRule,
                baseUrl = baseUrl,
                isUrl = isUrl && jsTail.isEmpty() && replaceSpec == null,
                preserveLineBreaks = preserveLineBreaks,
            )
        }

        if (jsTail.isNotEmpty()) {
            value = runJsTail(jsTail, value, baseUrl, jsRunner)
        }

        if (replaceSpec != null) {
            value = applyRegexReplace(value, replaceSpec)
        }

        val trimmed = value.trim()
        return if (isUrl && trimmed.isNotEmpty()) {
            NovelHttp.resolveUrl(baseUrl, trimmed)
        } else {
            trimmed
        }
    }

    /**
     * 提取规则匹配到的全部 URL 列表（用于多页目录 `nextTocUrl` 如 `option@value`、`.showpage a@href` 一次性返回全部章节分页链接）
     */
    fun extractUrlList(
        contextItem: Any,
        rawRule: String?,
        baseUrl: String = "",
        jsRunner: JsRunner? = null,
        vars: MutableMap<String, String>? = null,
    ): List<String> {
        var rule = rawRule?.trim().orEmpty()
        if (rule.isEmpty()) return emptyList()
        if (vars != null && rule.contains("@get:{", ignoreCase = true)) {
            rule = applyGetVars(rule, vars)
        }

        splitTopLevel(rule, "||")?.let { parts ->
            for (part in parts) {
                val res = extractUrlList(contextItem, part, baseUrl, jsRunner, vars)
                if (res.isNotEmpty()) return res
            }
            return emptyList()
        }
        splitTopLevel(rule, "&&")?.let { parts ->
            return parts.flatMap { extractUrlList(contextItem, it, baseUrl, jsRunner, vars) }.distinct()
        }

        val (coreRule, replaceSpec) = splitRegexReplace(rule)
        val (preJsRule, jsTail) = splitJsBlocks(coreRule)

        if (jsTail.isNotEmpty()) {
            val single = extractString(contextItem, rule, baseUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
            if (single.isBlank()) return emptyList()
            val arr = toJsonContainer(single) as? JSONArray
            if (arr != null) {
                return (0 until arr.length())
                    .mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
                    .map { NovelHttp.resolveUrl(baseUrl, it) }
                    .distinct()
            }
            return single.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("javascript:", true) && it != "#" }
                .map { NovelHttp.resolveUrl(baseUrl, it) }
                .distinct()
                .toList()
        }

        val element = toJsoupElement(contextItem)
        val rawUrls: List<String> = if (element != null && !isJsonRule(contextItem, preJsRule)) {
            val trimmed = preJsRule.trim().removePrefix("+").trim()
            val (targets, attr) = when {
                trimmed.startsWith("//") || trimmed.startsWith("./") || trimmed.startsWith("@xpath:", ignoreCase = true) -> {
                    val xp = trimmed.removePrefix("@xpath:").removePrefix("@XPath:").trim()
                    val (css, a) = convertSimpleXPathToCss(xp)
                    val els = if (css.isEmpty()) listOf(element) else runCatching { element.select(css).toList() }.getOrDefault(emptyList())
                    els to a.ifEmpty { "href" }
                }
                trimmed.startsWith("@css:", ignoreCase = true) -> {
                    val body = trimmed.substring(5).trim()
                    val lastAt = body.lastIndexOf('@')
                    val (css, a) = if (lastAt > 0 && isKnownTerminalAttr(body.substring(lastAt + 1))) {
                        body.substring(0, lastAt).trim() to body.substring(lastAt + 1).trim()
                    } else body to "href"
                    val els = if (css.isEmpty()) listOf(element) else runCatching { element.select(css).toList() }.getOrDefault(emptyList())
                    els to a
                }
                else -> {
                    val steps = splitTopLevel(trimmed, "@") ?: listOf(trimmed)
                    val lastStep = steps.last().trim()
                    val hasTerm = isKnownTerminalAttr(lastStep) ||
                        (steps.size >= 2 && !looksLikeSelectorStep(lastStep)) ||
                        (steps.size == 1 && trimmed.startsWith("@"))
                    val chain = if (hasTerm) steps.dropLast(1).joinToString("@") else trimmed
                    val a = if (hasTerm) lastStep.removePrefix("@") else "href"
                    val els = if (chain.isBlank()) listOf(element) else selectElementsByLegadoChain(listOf(element), chain)
                    els to a
                }
            }
            targets.mapNotNull { el ->
                el.attr(attr).trim().takeIf { it.isNotEmpty() && !it.startsWith("javascript:", true) && it != "#" }
            }
        } else {
            val s = evaluateStringCore(contextItem, preJsRule, baseUrl, isUrl = false, preserveLineBreaks = false)
            s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }

        return rawUrls.mapNotNull { rawU ->
            val replaced = if (replaceSpec != null) applyRegexReplace(rawU, replaceSpec).trim() else rawU.trim()
            if (replaced.isEmpty() || replaced.startsWith("javascript:", true) || replaced == "#") null
            else NovelHttp.resolveUrl(baseUrl, replaced)
        }.distinct()
    }

    private fun applyGetVars(input: String, vars: Map<String, String>): String =
        GET_VAR_REGEX.replace(input) { m -> vars[m.groupValues[1]].orEmpty() }

    private fun looksLikeSelectorOrScriptRule(rule: String): Boolean {
        val t = rule.trim().removePrefix("-").removePrefix("+").trim()
        if (t.isEmpty()) return false
        if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) return false
        return t.startsWith("@js:", ignoreCase = true) ||
            t.startsWith("<js>", ignoreCase = true) ||
            t.startsWith("$.") ||
            t.startsWith("$[") ||
            t.startsWith("@json:", ignoreCase = true) ||
            t.startsWith("@css:", ignoreCase = true) ||
            t.startsWith("@xpath:", ignoreCase = true) ||
            t.startsWith("@regex:", ignoreCase = true) ||
            t.startsWith(":") ||
            t.startsWith("class.") ||
            t.startsWith("id.") ||
            t.startsWith("tag.") ||
            t.startsWith("children") ||
            t.startsWith("text") ||
            t.startsWith("//") ||
            t.startsWith("./") ||
            t.startsWith("#") ||
            t.startsWith(".") ||
            t.contains("||") ||
            t.contains("&&")
    }

    private fun looksLikeJsExpression(expr: String): Boolean {
        if (expr.startsWith("$.") || expr.startsWith("$[") || expr.startsWith("@css:") ||
            expr.startsWith("class.") || expr.startsWith("id.") || expr.startsWith("tag.") ||
            expr.startsWith("//")
        ) return false
        return expr.contains("java.") || expr.contains("source.") || expr.contains("book.") ||
            expr.contains("page") || expr.contains("key") || expr.contains("Date.") ||
            expr.contains("Math.") || expr.contains("+") || expr.contains("*") || expr.contains("-")
    }

    private fun evalSimpleArithmeticOrString(expr: String): String? {
        val clean = expr.trim()
        // e.g. `1 * 20` or `(2 - 1) * 10`
        val mulMatch = Regex("""^\(?\s*(\d+)\s*-\s*(\d+)\s*\)?\s*\*\s*(\d+)$""").find(clean)
        if (mulMatch != null) {
            val a = mulMatch.groupValues[1].toLong()
            val b = mulMatch.groupValues[2].toLong()
            val c = mulMatch.groupValues[3].toLong()
            return ((a - b) * c).toString()
        }
        val addMatch = Regex("""^(\d+)\s*([+\-*])\s*(\d+)$""").find(clean)
        if (addMatch != null) {
            val a = addMatch.groupValues[1].toLong()
            val op = addMatch.groupValues[2]
            val b = addMatch.groupValues[3].toLong()
            return when (op) {
                "+" -> (a + b).toString()
                "-" -> (a - b).toString()
                "*" -> (a * b).toString()
                else -> null
            }
        }
        return null
    }

    // ---------------------------------------------------------------- Core Evaluators

    private fun evaluateListCore(contextItem: Any, rule: String): List<Any> {
        val trimmed = rule.trim().removePrefix("+").trim()
        if (trimmed.isEmpty()) return listOf(contextItem)

        if (isJsonRule(contextItem, trimmed)) {
            val path = trimmed.removePrefix("@json:").removePrefix("@JSON:").trim()
            val jsonRoot = toJsonContainer(contextItem) ?: return emptyList()
            return evalJsonPathList(jsonRoot, path)
        }

        if (trimmed.startsWith("@regex:", ignoreCase = true) || trimmed.startsWith(":")) {
            val pattern = if (trimmed.startsWith(":")) trimmed.substring(1) else trimmed.substring(7)
            val text = when (contextItem) {
                is Element -> contextItem.outerHtml()
                else -> contextItem.toString()
            }
            val rx = getCachedRegex(pattern, dotAll = true) ?: return emptyList()
            return runCatching {
                rx.findAll(text).map { match ->
                    val obj = JSONObject()
                    match.groupValues.forEachIndexed { idx, v -> obj.put("$$idx", v) }
                    obj
                }.toList()
            }.getOrDefault(emptyList())
        }

        val element = toJsoupElement(contextItem) ?: return emptyList()

        if (trimmed.startsWith("//") || trimmed.startsWith("./") || trimmed.startsWith("@xpath:", ignoreCase = true)) {
            val xp = trimmed.removePrefix("@xpath:").removePrefix("@XPath:").trim()
            val css = convertSimpleXPathToCss(xp).first
            return if (css.isEmpty()) emptyList() else runCatching { element.select(css).toList() }.getOrDefault(emptyList())
        }

        if (trimmed.startsWith("@css:", ignoreCase = true)) {
            val css = trimmed.substring(5).trim()
            return runCatching { element.select(css).toList() }.getOrDefault(emptyList())
        }

        return selectElementsByLegadoChain(listOf(element), trimmed)
    }

    private fun evaluateStringCore(
        contextItem: Any,
        rule: String,
        baseUrl: String,
        isUrl: Boolean,
        preserveLineBreaks: Boolean,
    ): String {
        val trimmed = rule.trim().removePrefix("+").trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            (isUrl && trimmed.startsWith("/") && !trimmed.startsWith("//"))
        ) {
            return if (isUrl) NovelHttp.resolveUrl(baseUrl, trimmed) else trimmed
        }
        if (trimmed.matches(Regex("""^\$\d+$""")) && contextItem is JSONObject) {
            return contextItem.optString(trimmed)
        }

        if (isJsonRule(contextItem, trimmed)) {
            val path = trimmed.removePrefix("@json:").removePrefix("@JSON:").trim()
            val jsonRoot = toJsonContainer(contextItem) ?: return ""
            val list = evalJsonPathList(jsonRoot, path)
            val str = list.mapNotNull { item ->
                when (item) {
                    null, JSONObject.NULL -> null
                    else -> item.toString()
                }
            }.joinToString("\n")
            return if (isUrl && str.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, str.lineSequence().first().trim()) else str
        }

        if (trimmed.startsWith("@regex:", ignoreCase = true) || trimmed.startsWith(":")) {
            val pattern = if (trimmed.startsWith(":")) trimmed.substring(1) else trimmed.substring(7)
            val text = when (contextItem) {
                is Element -> contextItem.outerHtml()
                else -> contextItem.toString()
            }
            val found = runCatching {
                val m = getCachedRegex(pattern, dotAll = true)?.find(text)
                m?.groupValues?.getOrNull(1) ?: m?.value
            }.getOrNull().orEmpty()
            return if (isUrl && found.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, found) else found
        }

        val element = toJsoupElement(contextItem) ?: return contextItem.toString()
        val defaultTextAttr = if (preserveLineBreaks) "textNodes" else "text"

        if (trimmed.startsWith("//") || trimmed.startsWith("./") || trimmed.startsWith("@xpath:", ignoreCase = true)) {
            val xp = trimmed.removePrefix("@xpath:").removePrefix("@XPath:").trim()
            val (css, attr) = convertSimpleXPathToCss(xp)
            val targets = if (css.isEmpty()) listOf(element) else runCatching { element.select(css) }.getOrDefault(emptyList())
            val extracted = extractAttrFromElements(targets, attr.ifEmpty { defaultTextAttr })
            return if (isUrl && extracted.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, extracted) else extracted
        }

        if (trimmed.startsWith("@css:", ignoreCase = true)) {
            val body = trimmed.substring(5).trim()
            val lastAt = body.lastIndexOf('@')
            val (css, attr) = if (lastAt > 0 && isKnownTerminalAttr(body.substring(lastAt + 1))) {
                body.substring(0, lastAt).trim() to body.substring(lastAt + 1).trim()
            } else {
                body to if (isUrl) "href" else defaultTextAttr
            }
            val targets = if (css.isEmpty()) listOf(element) else runCatching { element.select(css) }.getOrDefault(emptyList())
            val extracted = extractAttrFromElements(targets, attr)
            return if (isUrl && extracted.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, extracted) else extracted
        }

        val steps = splitTopLevel(trimmed, "@") ?: listOf(trimmed)
        val lastStep = steps.last().trim()
        val hasTerminalAttr = isKnownTerminalAttr(lastStep) ||
            (steps.size >= 2 && !looksLikeSelectorStep(lastStep)) ||
            (steps.size == 1 && trimmed.startsWith("@"))

        val selectorChain: String
        val attrName: String
        if (steps.size == 1 && trimmed.startsWith("@")) {
            selectorChain = ""
            attrName = trimmed.removePrefix("@").trim()
        } else if (hasTerminalAttr) {
            selectorChain = steps.dropLast(1).joinToString("@")
            attrName = lastStep.removePrefix("@")
        } else {
            selectorChain = trimmed
            attrName = if (isUrl) "href" else defaultTextAttr
        }

        val targets = if (selectorChain.isBlank()) {
            listOf(element)
        } else {
            selectElementsByLegadoChain(listOf(element), selectorChain)
        }
        val extracted = extractAttrFromElements(targets, attrName, preserveLineBreaks = preserveLineBreaks)
        return if (isUrl && extracted.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, extracted) else extracted
    }

    // ---------------------------------------------------------------- Legado DOM Chain & Slice `[start:end]`

    private fun selectElementsByLegadoChain(roots: List<Element>, chain: String): List<Element> {
        val steps = (splitTopLevel(chain, "@") ?: listOf(chain)).map { it.trim() }.filter { it.isNotEmpty() }
        var current = roots
        for (step in steps) {
            if (current.isEmpty()) return emptyList()
            val next = ArrayList<Element>()
            for (el in current) {
                next.addAll(selectSingleStep(el, step))
            }
            current = next
        }
        return current
    }

    private fun selectSingleStep(root: Element, rawStep: String): List<Element> {
        var step = rawStep.trim()
        if (step.isEmpty()) return listOf(root)

        // Extract Legado bracket slice `[0:10]`, `[6:-1]`, `[!0:1]`, `[0]` (only when not a CSS attribute selector like `meta[property=...]`)
        var bracketSlice: String? = null
        val bracketMatch = Regex("""^(.*)\[([!0-9:,\-\s]+)\]$""").find(step)
        if (bracketMatch != null && bracketMatch.groupValues[1].isNotBlank()) {
            step = bracketMatch.groupValues[1].trim()
            bracketSlice = bracketMatch.groupValues[2].trim()
        }

        var excludeSpec: String? = null
        val bangIdx = step.indexOf('!')
        if (bangIdx > 0) {
            excludeSpec = step.substring(bangIdx + 1)
            step = step.substring(0, bangIdx)
        }

        var indexPick: Int? = null
        val tailIndexMatch = Regex("""^(.*)\.(-?\d+)$""").find(step)
        if (tailIndexMatch != null && !step.startsWith(".")) {
            step = tailIndexMatch.groupValues[1]
            indexPick = tailIndexMatch.groupValues[2].toIntOrNull()
        } else if (tailIndexMatch != null && step.startsWith(".") && step.count { it == '.' } >= 2) {
            step = tailIndexMatch.groupValues[1]
            indexPick = tailIndexMatch.groupValues[2].toIntOrNull()
        }

        val matched: List<Element> = when {
            step == "children" -> root.children().toList()
            step.startsWith("class.") -> {
                val cls = step.removePrefix("class.").trim()
                val classes = cls.split(Regex("""\s+""")).filter { it.isNotEmpty() }
                val css = classes.joinToString("") { ".$it" }
                runCatching { root.select(css).filter { it !== root } }
                    .getOrElse { root.getElementsByClass(cls).filter { it !== root } }
            }
            step.startsWith("id.") -> {
                val id = step.removePrefix("id.").trim()
                root.getElementById(id)?.let { listOf(it) }
                    ?: runCatching { root.select("[id=\"$id\"]").toList() }.getOrDefault(emptyList())
            }
            step.startsWith("tag.") -> {
                val tag = step.removePrefix("tag.").trim()
                if (tag == "*") {
                    root.children().toList()
                } else {
                    val descendants = root.getElementsByTag(tag).filter { it !== root }
                    if (descendants.isNotEmpty()) descendants
                    else if (root.tagName().equals(tag, ignoreCase = true)) listOf(root)
                    else emptyList()
                }
            }
            step.startsWith("text.") -> {
                val needle = step.removePrefix("text.").trim()
                val descendants = root.getElementsContainingText(needle).filter { it !== root }
                if (descendants.isNotEmpty()) descendants
                else if (root.text().contains(needle)) listOf(root)
                else emptyList()
            }
            else -> {
                runCatching {
                    val selected = root.select(step)
                    val descendants = selected.filter { it !== root }
                    if (descendants.isNotEmpty()) descendants else selected.toList()
                }.getOrDefault(emptyList())
            }
        }

        if (matched.isEmpty()) return emptyList()

        return when {
            bracketSlice != null -> applyBracketSlice(matched, bracketSlice)
            excludeSpec != null -> {
                val excludedIndices = parseIndexSet(excludeSpec, matched.size)
                matched.filterIndexed { idx, _ -> idx !in excludedIndices }
            }
            indexPick != null -> {
                val resolved = if (indexPick < 0) matched.size + indexPick else indexPick
                if (resolved in matched.indices) listOf(matched[resolved]) else emptyList()
            }
            else -> matched
        }
    }

    private fun applyBracketSlice(list: List<Element>, spec: String): List<Element> {
        val size = list.size
        if (size == 0) return emptyList()
        if (spec.startsWith("!")) {
            val excluded = parseIndexSet(spec.substring(1), size)
            return list.filterIndexed { idx, _ -> idx !in excluded }
        }
        if (spec.contains(":") && !spec.contains(",")) {
            val parts = spec.split(':')
            val rawStart = parts.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val rawEnd = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
            val start = (if (rawStart < 0) size + rawStart else rawStart).coerceIn(0, size - 1)
            val endInclusive = if (rawEnd == null) {
                size - 1
            } else {
                (if (rawEnd < 0) size + rawEnd else rawEnd).coerceIn(0, size - 1)
            }
            return if (start <= endInclusive) list.subList(start, endInclusive + 1) else emptyList()
        }
        val picked = ArrayList<Element>()
        for (token in spec.split(',')) {
            val idx = token.trim().toIntOrNull() ?: continue
            val resolved = if (idx < 0) size + idx else idx
            if (resolved in 0 until size) picked += list[resolved]
        }
        return picked
    }

    private fun parseIndexSet(spec: String, size: Int): Set<Int> {
        val out = HashSet<Int>()
        for (token in spec.split(':', ',')) {
            val idx = token.trim().toIntOrNull() ?: continue
            val resolved = if (idx < 0) size + idx else idx
            if (resolved in 0 until size) out += resolved
        }
        return out
    }

    private fun extractAttrFromElements(
        elements: List<Element>,
        attr: String,
        preserveLineBreaks: Boolean = false,
    ): String {
        if (elements.isEmpty()) return ""
        return when (attr.lowercase(Locale.ROOT)) {
            "text" -> {
                if (preserveLineBreaks) {
                    elements.joinToString("\n") { TextPurifier.htmlToLineSeparatedText(it.html()) }
                } else {
                    elements.map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                }
            }
            "owntext" -> elements.map { it.ownText().trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            "textnodes" -> elements.flatMap { el ->
                TextPurifier.htmlToLineSeparatedText(el.html())
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }.joinToString("\n")
            "html", "all" -> elements.joinToString("\n") { it.html() }
            "outerhtml" -> elements.joinToString("\n") { it.outerHtml() }
            else -> {
                elements.firstNotNullOfOrNull { el ->
                    el.attr(attr).trim().takeIf { it.isNotEmpty() }
                }.orEmpty()
            }
        }
    }

    private fun isKnownTerminalAttr(token: String): Boolean {
        val clean = token.trim().removePrefix("@").lowercase(Locale.ROOT)
        return clean in setOf(
            "text", "owntext", "textnodes", "html", "outerhtml", "all",
            "href", "src", "data-src", "data-original", "data-lazy-src", "data-echo",
            "content", "title", "alt", "value",
        )
    }

    private fun looksLikeSelectorStep(token: String): Boolean {
        val t = token.trim()
        return t.startsWith("class.") || t.startsWith("id.") || t.startsWith("tag.") ||
            t.startsWith("text.") || t == "children" ||
            t.contains(".") || t.contains("#") || t.contains("[") || t.contains(">") || t.contains(" ") ||
            t.lowercase(Locale.ROOT) in setOf("a", "div", "span", "p", "li", "ul", "ol", "dd", "dt", "dl", "img", "h1", "h2", "h3", "h4", "td", "tr", "meta", "em", "i", "b", "strong")
    }

    // ---------------------------------------------------------------- Lightweight JSONPath

    private fun isJsonRule(contextItem: Any, rule: String): Boolean {
        if (rule.startsWith("$.") || rule.startsWith("$[") || rule == "$" ||
            rule.startsWith("@json:", ignoreCase = true)
        ) return true
        if (contextItem is JSONObject && !contextItem.has("$0")) {
            return !rule.startsWith("<") && !rule.startsWith("//") && !rule.startsWith("@css:")
        }
        if (contextItem is JSONArray) {
            return !rule.startsWith("<") && !rule.startsWith("//") && !rule.startsWith("@css:")
        }
        if (contextItem is String) {
            val s = contextItem.trimStart()
            if (s.startsWith("{") || s.startsWith("[")) {
                // In Legado, JSON responses often use bare field names like `data.list` or `book_name` without `$.`!
                if (!rule.contains("@") && !rule.startsWith("class.") && !rule.startsWith("id.") && !rule.startsWith("tag.") && !rule.startsWith("//")) {
                    if (toJsonContainer(s) != null) return true
                }
            }
        }
        return false
    }

    fun toJsonContainer(item: Any): Any? = when (item) {
        is JSONObject, is JSONArray -> item
        is String -> {
            val s = item.trim()
            when {
                s.startsWith("{") -> runCatching { JSONObject(s) }.getOrNull()
                s.startsWith("[") -> runCatching { JSONArray(s) }.getOrNull()
                else -> null
            }
        }
        else -> null
    }

    private fun toJsoupElement(item: Any): Element? = when (item) {
        is Element -> item
        is String -> runCatching { Jsoup.parse(item) }.getOrNull()
        else -> null
    }

    fun evalJsonPathList(root: Any, rawPath: String): List<Any> {
        var path = rawPath.trim()
        if (path.isEmpty() || path == "$") {
            return when (root) {
                is JSONArray -> (0 until root.length()).mapNotNull { root.opt(it) }
                else -> listOf(root)
            }
        }
        if (path.startsWith("$")) path = path.substring(1)
        if (path.startsWith(".")) path = path.substring(1)

        val tokens = tokenizeJsonPath(path)
        var current = listOf(root)

        for (tIndex in tokens.indices) {
            val token = tokens[tIndex]
            val isLast = tIndex == tokens.lastIndex
            if (current.isEmpty()) return emptyList()
            val next = ArrayList<Any>()
            when {
                token == "*" || token == "[*]" -> {
                    for (node in current) {
                        when (node) {
                            is JSONArray -> for (i in 0 until node.length()) node.opt(i)?.let { next += it }
                            is JSONObject -> node.keys().forEach { k -> node.opt(k)?.let { next += it } }
                        }
                    }
                }
                token.startsWith("..") -> {
                    val key = token.removePrefix("..")
                    for (node in current) collectDeepJsonKey(node, key, next)
                }
                token.matches(Regex("""^\[-?\d+\]$""")) -> {
                    val rawIdx = token.removeSurrounding("[", "]").toInt()
                    for (node in current) {
                        if (node is JSONArray) {
                            val idx = if (rawIdx < 0) node.length() + rawIdx else rawIdx
                            if (idx in 0 until node.length()) node.opt(idx)?.let { next += it }
                        }
                    }
                }
                else -> {
                    val bracketIdx = token.indexOf('[')
                    if (bracketIdx > 0 && token.endsWith("]")) {
                        val field = token.substring(0, bracketIdx)
                        val sub = token.substring(bracketIdx + 1, token.length - 1)
                        for (node in current) {
                            val arr = (node as? JSONObject)?.opt(field) ?: continue
                            if (sub == "*" && arr is JSONArray) {
                                for (i in 0 until arr.length()) arr.opt(i)?.let { next += it }
                            } else if (arr is JSONArray) {
                                val rawIdx = sub.toIntOrNull()
                                if (rawIdx != null) {
                                    val idx = if (rawIdx < 0) arr.length() + rawIdx else rawIdx
                                    if (idx in 0 until arr.length()) arr.opt(idx)?.let { next += it }
                                }
                            }
                        }
                    } else {
                        for (node in current) {
                            when (node) {
                                is JSONObject -> if (node.has(token) && !node.isNull(token)) {
                                    node.opt(token)?.let { v ->
                                        if (v is JSONArray && isLast) {
                                            for (i in 0 until v.length()) v.opt(i)?.let { next += it }
                                        } else {
                                            next += v
                                        }
                                    }
                                }
                                is JSONArray -> {
                                    val idx = token.toIntOrNull()
                                    if (idx != null && idx in 0 until node.length()) {
                                        node.opt(idx)?.let { next += it }
                                    } else {
                                        for (i in 0 until node.length()) {
                                            val child = node.optJSONObject(i)
                                            if (child != null && child.has(token) && !child.isNull(token)) {
                                                child.opt(token)?.let { next += it }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            current = next
        }
        return current
    }

    private fun tokenizeJsonPath(path: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val sb = StringBuilder()
        while (i < path.length) {
            if (i + 1 < path.length && path[i] == '.' && path[i + 1] == '.') {
                if (sb.isNotEmpty()) {
                    out += sb.toString()
                    sb.setLength(0)
                }
                i += 2
                val keySb = StringBuilder("..")
                while (i < path.length && path[i] != '.' && path[i] != '[') {
                    keySb.append(path[i])
                    i++
                }
                out += keySb.toString()
            } else if (path[i] == '.') {
                if (sb.isNotEmpty()) {
                    out += sb.toString()
                    sb.setLength(0)
                }
                i++
            } else if (path[i] == '[' && sb.isEmpty()) {
                val close = path.indexOf(']', i)
                if (close > i) {
                    out += path.substring(i, close + 1)
                    i = close + 1
                } else {
                    sb.append(path[i])
                    i++
                }
            } else {
                sb.append(path[i])
                i++
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    private fun collectDeepJsonKey(node: Any, key: String, out: MutableList<Any>) {
        when (node) {
            is JSONObject -> {
                if (node.has(key) && !node.isNull(key)) {
                    val v = node.opt(key)
                    if (v is JSONArray) {
                        for (i in 0 until v.length()) v.opt(i)?.let { out += it }
                    } else if (v != null) {
                        out += v
                    }
                }
                node.keys().forEach { k ->
                    node.opt(k)?.let { child ->
                        if (child is JSONObject || child is JSONArray) collectDeepJsonKey(child, key, out)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    node.opt(i)?.let { child ->
                        if (child is JSONObject || child is JSONArray) collectDeepJsonKey(child, key, out)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- XPath-lite, Regex & JS Helpers

    private fun convertSimpleXPathToCss(xpath: String): Pair<String, String> {
        xpathCssCache[xpath]?.let { return it }
        var xp = xpath.trim().removePrefix(".")
        var attr = ""
        when {
            xp.endsWith("/text()") -> {
                attr = "text"
                xp = xp.removeSuffix("/text()")
            }
            xp.endsWith("//text()") -> {
                attr = "textNodes"
                xp = xp.removeSuffix("//text()")
            }
            Regex("""/@([A-Za-z0-9_-]+)$""").containsMatchIn(xp) -> {
                val m = Regex("""/@([A-Za-z0-9_-]+)$""").find(xp)!!
                attr = m.groupValues[1]
                xp = xp.substring(0, m.range.first)
            }
        }
        var css = xp
            .replace(Regex("""^//+"""), "")
            .replace("/following-sibling::", " ~ ")
            .replace("following-sibling::", " ~ ")
            .replace("//", " ")
            .replace("/", " > ")
            .replace(Regex("""\[@id=['"]([^'"]+)['"]\]"""), "#$1")
            .replace(Regex("""\[@class=['"]([^'"]+)['"]\]""")) { m ->
                "." + m.groupValues[1].trim().split(Regex("""\s+""")).joinToString(".")
            }
            .replace(Regex("""\[contains\(@class,\s*['"]([^'"]+)['"]\)\]"""), ".$1")
            .replace(Regex("""\[contains\(@([A-Za-z0-9_-]+),\s*['"]([^'"]+)['"]\)\]"""), "[$1*=\"$2\"]")
            .replace(Regex("""\[starts-with\(@([A-Za-z0-9_-]+),\s*['"]([^'"]+)['"]\)\]"""), "[$1^=\"$2\"]")
            .replace(Regex("""\[@([A-Za-z0-9_-]+)=['"]([^'"]+)['"]\]"""), "[$1=\"$2\"]")
            .replace(Regex("""\[position\(\)\s*>\s*(\d+)\]""")) { m ->
                val n = (m.groupValues[1].toIntOrNull() ?: 1)
                ":gt(${(n - 1).coerceAtLeast(0)})"
            }
            .replace("[last()]", ":last-of-type")
            .replace(Regex("""\[(\d+)\]"""), ":nth-of-type($1)")
            .replace("*#", "#")
            .replace("*.", ".")
            .trim()
        css = css.removePrefix(">").trim()
        val pair = css to attr
        if (xpathCssCache.size > 512) xpathCssCache.clear()
        xpathCssCache[xpath] = pair
        return pair
    }

    private fun splitRegexReplace(rule: String): Pair<String, RegexReplaceSpec?> {
        val idx = findOutsideJs(rule, "##")
        if (idx < 0) return rule to null
        val core = rule.substring(0, idx).trim()
        val rest = rule.substring(idx + 2)
        val secondIdx = rest.indexOf("##")
        val spec = if (secondIdx >= 0) {
            val rawRep = rest.substring(secondIdx + 2)
            val extractFirstOnly = rawRep.endsWith("###")
            val cleanRep = when {
                extractFirstOnly -> rawRep.removeSuffix("###")
                rawRep.endsWith("##") -> rawRep.removeSuffix("##")
                else -> rawRep
            }
            RegexReplaceSpec(
                pattern = rest.substring(0, secondIdx),
                replacement = cleanRep,
                extractFirstOnly = extractFirstOnly,
            )
        } else {
            RegexReplaceSpec(
                pattern = rest,
                replacement = "",
                extractFirstOnly = false,
            )
        }
        return core to spec
    }

    private fun applyRegexReplace(input: String, spec: RegexReplaceSpec): String {
        if (spec.pattern.isEmpty() || input.isEmpty()) return input
        val rx = getCachedRegex(spec.pattern, dotAll = spec.extractFirstOnly) ?: return input
        return runCatching {
            if (spec.extractFirstOnly) {
                val match = rx.find(input) ?: return@runCatching ""
                REGEX_GROUP_TOKEN.replace(spec.replacement) { m ->
                    val gIdx = m.groupValues[1].toIntOrNull() ?: -1
                    if (gIdx in match.groupValues.indices) match.groupValues[gIdx] else ""
                }
            } else {
                rx.replace(input, spec.replacement)
            }
        }.getOrDefault(input)
    }

    fun splitJsBlocks(rule: String): Pair<String, List<String>> {
        val trimmed = rule.trim()
        if (trimmed.startsWith("@js:", ignoreCase = true)) {
            return "" to listOf(trimmed.substring(4).trim())
        }
        val atJsIdx = findOutsideJs(trimmed, "@js:")
        if (atJsIdx >= 0) {
            return trimmed.substring(0, atJsIdx).trim() to listOf(trimmed.substring(atJsIdx + 4).trim())
        }
        val matches = JS_BLOCK_REGEX.findAll(trimmed).toList()
        if (matches.isEmpty()) return trimmed to emptyList()
        val pre = trimmed.substring(0, matches.first().range.first).trim()
        return pre to matches.map { it.groupValues[1].trim() }
    }

    private fun runJsTail(
        scripts: List<String>,
        initialResult: Any,
        baseUrl: String,
        jsRunner: JsRunner?,
    ): String {
        var currentStr = when (initialResult) {
            is JSONArray, is JSONObject -> initialResult.toString()
            is List<*> -> {
                val arr = JSONArray()
                initialResult.forEach { item ->
                    when (item) {
                        is Element -> arr.put(item.outerHtml())
                        else -> arr.put(item)
                    }
                }
                arr.toString()
            }
            is Element -> initialResult.outerHtml()
            else -> initialResult.toString()
        }
        for (code in scripts) {
            currentStr = if (jsRunner != null) {
                jsRunner.eval(code, currentStr, baseUrl)
            } else {
                evalSimpleStringJsFallback(code, currentStr) ?: currentStr
            }
        }
        return currentStr
    }

    private fun evalSimpleStringJsFallback(code: String, result: String): String? {
        val singleLine = code.trim().removeSuffix(";")
        val prefixConcat = Regex("""^['"]([^'"]+)['"]\s*\+\s*result$""").find(singleLine)
        if (prefixConcat != null) return prefixConcat.groupValues[1] + result
        return null
    }

    private fun parseJsonOrHtmlContainer(raw: String): Any {
        val s = raw.trim()
        if (s.startsWith("{")) runCatching { return JSONObject(s) }
        if (s.startsWith("[")) runCatching { return JSONArray(s) }
        return raw
    }

    private fun findOutsideJs(text: String, needle: String): Int {
        var inJsTag = false
        var i = 0
        while (i <= text.length - needle.length) {
            if (!inJsTag && text.regionMatches(i, "<js>", 0, 4, ignoreCase = true)) {
                inJsTag = true
                i += 4
                continue
            }
            if (inJsTag && text.regionMatches(i, "</js>", 0, 5, ignoreCase = true)) {
                inJsTag = false
                i += 5
                continue
            }
            if (!inJsTag && text.regionMatches(i, needle, 0, needle.length, ignoreCase = true)) {
                return i
            }
            i++
        }
        return -1
    }

    private fun splitTopLevel(rule: String, delimiter: String): List<String>? {
        if (!rule.contains(delimiter)) return null
        val parts = ArrayList<String>()
        var depthBracket = 0
        var depthParen = 0
        var depthBrace = 0
        var inSingle = false
        var inDouble = false
        var inJs = false
        var lastStart = 0
        var i = 0

        while (i < rule.length) {
            val c = rule[i]
            if (!inDouble && c == '\'' && (i == 0 || rule[i - 1] != '\\')) inSingle = !inSingle
            else if (!inSingle && c == '"' && (i == 0 || rule[i - 1] != '\\')) inDouble = !inDouble
            else if (!inSingle && !inDouble) {
                if (!inJs && rule.regionMatches(i, "<js>", 0, 4, ignoreCase = true)) {
                    inJs = true
                    i += 4
                    continue
                }
                if (inJs && rule.regionMatches(i, "</js>", 0, 5, ignoreCase = true)) {
                    inJs = false
                    i += 5
                    continue
                }
                if (!inJs) {
                    when (c) {
                        '[' -> depthBracket++
                        ']' -> if (depthBracket > 0) depthBracket--
                        '(' -> depthParen++
                        ')' -> if (depthParen > 0) depthParen--
                        '{' -> depthBrace++
                        '}' -> if (depthBrace > 0) depthBrace--
                    }
                    if (depthBracket == 0 && depthParen == 0 && depthBrace == 0 &&
                        rule.regionMatches(i, delimiter, 0, delimiter.length)
                    ) {
                        val skipLeadingDirective = delimiter == "@" && (
                            i == lastStart ||
                                (i > 0 && rule[i - 1] == '/') ||
                                rule.regionMatches(i, "@css:", 0, 5, ignoreCase = true) ||
                                rule.regionMatches(i, "@json:", 0, 6, ignoreCase = true) ||
                                rule.regionMatches(i, "@js:", 0, 4, ignoreCase = true) ||
                                rule.regionMatches(i, "@xpath:", 0, 7, ignoreCase = true) ||
                                rule.regionMatches(i, "@regex:", 0, 7, ignoreCase = true) ||
                                rule.regionMatches(i, "@put:", 0, 5, ignoreCase = true) ||
                                rule.regionMatches(i, "@get:", 0, 5, ignoreCase = true) ||
                                rule.regionMatches(i, "@Header:", 0, 8, ignoreCase = true)
                            )
                        if (!skipLeadingDirective) {
                            parts += rule.substring(lastStart, i)
                            i += delimiter.length
                            lastStart = i
                            continue
                        }
                    }
                }
            }
            i++
        }
        if (parts.isEmpty()) return null
        parts += rule.substring(lastStart)
        return parts
    }
}
