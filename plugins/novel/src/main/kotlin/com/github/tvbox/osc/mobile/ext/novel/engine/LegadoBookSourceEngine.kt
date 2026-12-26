package com.github.tvbox.osc.mobile.ext.novel.engine

import android.content.Context
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Element
import java.util.Locale

data class LegadoRequestSpec(
    val url: String,
    val method: String = "GET",
    val body: String? = null,
    val charset: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 开源阅读（Legado 3.0）书源解析与全链路执行引擎：
 * - 支持 `searchUrl` / `exploreUrl` 中的 `@js:`、`<js>...</js>`、`{{...}}` 动态表达式、`@Header:{...}` 与 POST 表单/JSON 选项
 * - 支持搜索结果直接 302 跳转单本详情页时的自动识别（`ruleBookInfo` 兜底成单本书）
 * - 支持详情页与目录页同 URL 时的单次请求内存复用（免二次抓取，提速 50% 并规避反爬）
 * - 支持 `@put` / `@get` 跨阶段变量传递（通过 `book.extraJson` 贯穿 搜索 -> 详情 -> 目录 -> 正文）
 * - 支持正文选择器保留 `<p>` / `<br>` 段落换行与多页章节自动拼接
 */
object LegadoBookSourceEngine {
    private const val MAX_TOC_PAGES = 45
    private const val MAX_CONTENT_PAGES = 12
    private val TEMPLATE_EXPR_REGEX = Regex("""\{\{([^{}]+)\}\}""")

    fun parseImportedSources(rawText: String, importUrl: String = ""): List<NovelSourceRecord> {
        val trimmed = rawText.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) throw IllegalArgumentException("导入内容为空")

        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            if (trimmed.contains("module.exports") || (trimmed.contains("search") && trimmed.contains("function"))) {
                val name = Regex("""@name\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim()
                    ?: Regex("""name\s*:\s*['"]([^'"]+)['"]""").find(trimmed)?.groupValues?.get(1)?.trim()
                    ?: "自定义 JS 书源"
                val group = Regex("""@group\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                val baseUrl = Regex("""baseUrl\s*:\s*['"]([^'"]+)['"]""").find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                val id = "js_" + NovelHttp.md5Hex(importUrl.ifEmpty { name + trimmed.take(256) }).take(14)
                return listOf(
                    NovelSourceRecord(
                        id = id,
                        name = name,
                        group = group.ifEmpty { "JS书源" },
                        baseUrl = baseUrl,
                        kind = NovelSourceKind.JS,
                        enabled = true,
                        rawContent = trimmed,
                        importUrl = importUrl,
                    ),
                )
            }
            throw IllegalArgumentException("无法识别书源格式：请导入阅读3.0 (Legado) JSON 或 JS 书源")
        }

        val jsonItems = ArrayList<JSONObject>()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { jsonItems += it }
            }
        } else {
            val obj = JSONObject(trimmed)
            when {
                obj.has("bookSourceUrl") || obj.has("ruleSearch") || obj.has("searchUrl") -> jsonItems += obj
                obj.optJSONArray("sources") != null -> {
                    val arr = obj.getJSONArray("sources")
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { jsonItems += it }
                }
                else -> jsonItems += obj
            }
        }

        val records = ArrayList<NovelSourceRecord>(jsonItems.size)
        for (obj in jsonItems) {
            val sourceType = obj.optInt("bookSourceType", 0)
            if (sourceType != 0 && sourceType != 3) continue

            val sourceUrl = obj.optString("bookSourceUrl").trim()
                .ifEmpty { obj.optString("baseUrl").trim() }
            val sourceName = obj.optString("bookSourceName").trim()
                .ifEmpty { obj.optString("name").trim() }
            if (sourceUrl.isEmpty() && sourceName.isEmpty()) continue

            val id = "legado_" + NovelHttp.md5Hex("$sourceUrl|$sourceName").take(16)
            val exploreRaw = obj.optString("exploreUrl").trim()
            val exploreCats = parseExploreCategories(exploreRaw)
            val searchUrl = obj.optString("searchUrl").trim()

            records += NovelSourceRecord(
                id = id,
                name = sourceName.ifEmpty { sourceUrl },
                group = obj.optString("bookSourceGroup").trim(),
                baseUrl = sourceUrl.substringBefore('#').trim(),
                kind = NovelSourceKind.LEGADO,
                enabled = obj.optBoolean("enabled", true),
                searchable = searchUrl.isNotEmpty(),
                exploreEnabled = obj.optBoolean("enabledExplore", true) && exploreCats.isNotEmpty(),
                weight = obj.optInt("weight", obj.optInt("customOrder", 0)),
                rawContent = obj.toString(),
                importUrl = importUrl,
                comment = obj.optString("bookSourceComment").trim(),
                headerJson = obj.optString("header").trim(),
                exploreCategories = exploreCats,
            )
        }
        return records
    }

    fun parseExploreCategories(rawExplore: String): List<ExploreCategory> {
        val text = rawExplore.trim()
        if (text.isEmpty() || text.startsWith("@js:", ignoreCase = true) || text.startsWith("<js>", ignoreCase = true)) {
            return emptyList()
        }
        val out = ArrayList<ExploreCategory>()
        if (text.startsWith("[")) {
            runCatching {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val url = item.optString("url").trim()
                    if (title.isNotEmpty() && url.isNotEmpty()) {
                        out += ExploreCategory(title, url)
                    }
                }
            }
            return out
        }

        val entries = text.split(Regex("""(?:\r?\n|&&)+"""))
        for (entry in entries) {
            val line = entry.trim()
            if (line.isEmpty()) continue
            val sep = line.indexOf("::")
            if (sep > 0) {
                val title = line.substring(0, sep).trim()
                val url = line.substring(sep + 2).trim()
                if (title.isNotEmpty() && url.isNotEmpty()) {
                    out += ExploreCategory(title, url)
                }
            }
        }
        return out
    }

    fun buildRequestSpec(
        rawUrlTemplate: String,
        baseUrl: String,
        keyword: String = "",
        page: Int = 1,
        sourceHeadersJson: String = "",
        context: Context? = null,
        sourceId: String = "",
        vars: Map<String, String> = emptyMap(),
    ): LegadoRequestSpec {
        var working = rawUrlTemplate.trim()

        // 0. Replace `@get:{var}`
        if (vars.isNotEmpty() && working.contains("@get:{", ignoreCase = true)) {
            working = Regex("""@get:\{\s*([A-Za-z0-9_.-]+)\s*\}""", RegexOption.IGNORE_CASE)
                .replace(working) { m -> vars[m.groupValues[1]].orEmpty() }
        }

        // 1. Extract optional `@Header:{...}` prefix
        val inlineHeaders = LinkedHashMap<String, String>()
        if (working.startsWith("@Header:", ignoreCase = true)) {
            val braceStart = working.indexOf('{')
            val braceEnd = findMatchingBrace(working, braceStart)
            if (braceStart > 0 && braceEnd > braceStart) {
                parseHeadersMap(working.substring(braceStart, braceEnd + 1), inlineHeaders)
                working = working.substring(braceEnd + 1).trim()
            }
        }

        // 2. Evaluate `@js:` or `<js>...</js>` inside searchUrl / exploreUrl / chapterUrl
        if (working.startsWith("@js:", ignoreCase = true) || working.contains("<js>", ignoreCase = true)) {
            val (pre, scripts) = LegadoRuleEvaluator.splitJsBlocks(working)
            var current = pre
            for (code in scripts) {
                current = if (context != null) {
                    JsNovelSourceSandbox.evalLegadoSnippetBlocking(
                        context = context,
                        sourceId = sourceId,
                        sourceUrl = baseUrl,
                        code = code,
                        resultValue = current,
                        baseUrl = baseUrl,
                        keyword = keyword,
                        page = page,
                    )
                } else {
                    current
                }
            }
            working = current.trim()
        }

        var urlPart = working
        var optObj: JSONObject? = null
        val optStart = findTrailingJsonOptionIndex(working)
        if (optStart > 0) {
            urlPart = working.substring(0, optStart).trim()
            val optRaw = working.substring(optStart + 1).trim()
            optObj = runCatching { JSONObject(optRaw) }.getOrNull()
        }

        val charset = optObj?.optString("charset")?.trim()?.takeIf { it.isNotEmpty() }
        val encodeCharset = charset ?: "UTF-8"
        val encodedKey = if (keyword.isNotEmpty()) NovelHttp.urlEncode(keyword, encodeCharset) else ""

        fun applyPlaceholders(input: String, encodeKeyword: Boolean): String {
            var s = input
                .replace("{{page}}", page.toString())
                .replace("{{page-1}}", (page - 1).coerceAtLeast(0).toString())
                .replace("{{page+1}}", (page + 1).toString())
                .replace("<,{{page}}>", if (page <= 1) "" else ",$page")
                .replace("<_{{page}}>", if (page <= 1) "" else "_$page")
                .replace("<-{{page}}>", if (page <= 1) "" else "-$page")
                .replace("</{{page}}>", if (page <= 1) "" else "/$page")
            s = Regex("""\{\{\s*key\s*\}\}""").replace(s) { if (encodeKeyword) encodedKey else keyword }

            // Evaluate remaining `{{...}}` inline JS expressions (e.g. `{{(page-1)*20}}`, `{{java.encodeURI(key)}}`)
            if (s.contains("{{") && s.contains("}}")) {
                s = TEMPLATE_EXPR_REGEX.replace(s) { m ->
                    val expr = m.groupValues[1].trim()
                    evalInlineUrlExpr(expr, keyword, encodedKey, page, baseUrl, context, sourceId)
                }
            }

            s = s.replace("searchKey", if (encodeKeyword) encodedKey else keyword)
                .replace("searchPage-1", (page - 1).coerceAtLeast(0).toString())
                .replace("searchPage", page.toString())
            return s
        }

        val resolvedUrl = NovelHttp.resolveUrl(baseUrl, applyPlaceholders(urlPart, encodeKeyword = true))
        val method = optObj?.optString("method", "GET")?.uppercase(Locale.ROOT) ?: "GET"
        val bodyStr = optObj?.opt("body")?.let { rawBody ->
            when (rawBody) {
                is JSONObject, is JSONArray -> applyPlaceholders(rawBody.toString(), encodeKeyword = false)
                else -> {
                    val b = rawBody.toString()
                    val isJsonBody = b.trimStart().startsWith("{")
                    applyPlaceholders(b, encodeKeyword = !isJsonBody)
                }
            }
        }

        val headers = LinkedHashMap<String, String>()
        parseHeadersMap(sourceHeadersJson, headers)
        headers.putAll(inlineHeaders)
        optObj?.opt("headers")?.let { h ->
            when (h) {
                is JSONObject -> h.keys().forEach { k -> headers[k] = h.optString(k) }
                is String -> parseHeadersMap(h, headers)
            }
        }
        if (baseUrl.startsWith("http") && headers.keys.none { it.equals("Referer", ignoreCase = true) }) {
            headers["Referer"] = baseUrl
        }

        return LegadoRequestSpec(
            url = resolvedUrl,
            method = method,
            body = bodyStr,
            charset = charset,
            headers = headers,
        )
    }

    private fun evalInlineUrlExpr(
        expr: String,
        rawKey: String,
        encodedKey: String,
        page: Int,
        baseUrl: String,
        context: Context?,
        sourceId: String,
    ): String {
        if (expr == "key") return encodedKey
        if (expr == "page") return page.toString()
        // Fast arithmetic like `(page - 1) * 10` or `page * 20`
        val replacedPage = expr.replace("page", page.toString())
        val mul = Regex("""^\(?\s*(\d+)\s*-\s*(\d+)\s*\)?\s*\*\s*(\d+)$""").find(replacedPage)
        if (mul != null) {
            return ((mul.groupValues[1].toLong() - mul.groupValues[2].toLong()) * mul.groupValues[3].toLong()).toString()
        }
        val simpleMul = Regex("""^(\d+)\s*\*\s*(\d+)$""").find(replacedPage)
        if (simpleMul != null) {
            return (simpleMul.groupValues[1].toLong() * simpleMul.groupValues[2].toLong()).toString()
        }
        if (context != null) {
            return JsNovelSourceSandbox.evalLegadoSnippetBlocking(
                context = context,
                sourceId = sourceId,
                sourceUrl = baseUrl,
                code = expr,
                resultValue = rawKey,
                baseUrl = baseUrl,
                keyword = rawKey,
                page = page,
            )
        }
        return ""
    }

    internal fun executeSpec(spec: LegadoRequestSpec): Pair<String, String> {
        val resp = if (spec.method == "POST") {
            val charsetObj = NovelHttp.resolveCharsetByName(spec.charset) ?: Charsets.UTF_8
            val bodyBytes = (spec.body ?: "").toByteArray(charsetObj)
            val contentType = if (spec.body?.trimStart()?.startsWith("{") == true) {
                "application/json; charset=${charsetObj.name()}"
            } else {
                "application/x-www-form-urlencoded"
            }
            val mergedHeaders = LinkedHashMap(spec.headers)
            if (mergedHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                mergedHeaders["Content-Type"] = contentType
            }
            NovelHttp.request(
                url = spec.url,
                method = "POST",
                headers = mergedHeaders,
                body = bodyBytes,
                forceCharset = spec.charset,
            )
        } else {
            NovelHttp.request(
                url = spec.url,
                method = "GET",
                headers = spec.headers,
                forceCharset = spec.charset,
            )
        }
        return resp.bodyText to resp.finalUrl
    }

    // ---------------------------------------------------------------- Search / Explore / Detail / TOC / Content

    suspend fun search(
        context: Context?,
        source: NovelSourceRecord,
        keyword: String,
        page: Int = 1,
    ): List<NovelBook> {
        val root = JSONObject(source.rawContent)
        val searchUrl = root.optString("searchUrl").trim()
        if (searchUrl.isEmpty()) return emptyList()
        val ruleSearch = root.optJSONObject("ruleSearch") ?: return emptyList()

        val spec = buildRequestSpec(
            rawUrlTemplate = searchUrl,
            baseUrl = source.baseUrl,
            keyword = keyword,
            page = page,
            sourceHeadersJson = source.headerJson,
            context = context,
            sourceId = source.id,
        )
        val (body, finalUrl) = executeSpec(spec)
        val jsRunner = buildJsRunner(context, source, keyword = keyword, page = page)
        val parsed = parseBookList(body, finalUrl, source, ruleSearch, jsRunner)
        if (parsed.isNotEmpty()) return parsed

        // Fallback: many Biquge/Jieqi sites 302-redirect directly to the single book detail page on exact title match!
        val ruleInfo = root.optJSONObject("ruleBookInfo")
        if (ruleInfo != null && finalUrl != spec.url) {
            parseSingleBookFromDetailBody(body, finalUrl, source, ruleInfo, jsRunner)?.let {
                return listOf(it)
            }
        }
        return emptyList()
    }

    suspend fun explore(
        context: Context?,
        source: NovelSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): List<NovelBook> {
        val root = JSONObject(source.rawContent)
        val ruleExplore = root.optJSONObject("ruleExplore")
            ?.takeIf { it.optString("bookList").isNotBlank() }
            ?: root.optJSONObject("ruleSearch")
            ?: return emptyList()

        val spec = buildRequestSpec(
            rawUrlTemplate = categoryUrl,
            baseUrl = source.baseUrl,
            page = page,
            sourceHeadersJson = source.headerJson,
            context = context,
            sourceId = source.id,
        )
        val (body, finalUrl) = executeSpec(spec)
        val jsRunner = buildJsRunner(context, source, page = page)
        return parseBookList(body, finalUrl, source, ruleExplore, jsRunner)
    }

    private fun parseBookList(
        rawBody: String,
        finalUrl: String,
        source: NovelSourceRecord,
        ruleObj: JSONObject,
        jsRunner: LegadoRuleEvaluator.JsRunner?,
    ): List<NovelBook> {
        val listRule = ruleObj.optString("bookList").trim()
        if (listRule.isEmpty()) return emptyList()

        val items = LegadoRuleEvaluator.extractList(rawBody, listRule, finalUrl, jsRunner)
        val books = ArrayList<NovelBook>(items.size)
        val seenIds = HashSet<String>()

        val nameRule = ruleObj.optString("name")
        val authorRule = ruleObj.optString("author")
        val coverRule = ruleObj.optString("coverUrl")
        val introRule = ruleObj.optString("intro")
        val kindRule = ruleObj.optString("kind")
        val lastChapterRule = ruleObj.optString("lastChapter")
        val wordCountRule = ruleObj.optString("wordCount")
        val bookUrlRule = ruleObj.optString("bookUrl")

        for ((index, item) in items.withIndex()) {
            val vars = LinkedHashMap<String, String>()
            val title = LegadoRuleEvaluator.extractString(item, nameRule, finalUrl, jsRunner = jsRunner, vars = vars)
                .replace(Regex("""^《|》$"""), "")
                .trim()
            if (title.isEmpty()) continue
            val detailUrl = if (bookUrlRule.isNotBlank()) {
                LegadoRuleEvaluator.extractString(item, bookUrlRule, finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
            } else {
                extractDefaultHrefOrUrl(item, finalUrl).ifBlank { finalUrl }
            }
            val author = LegadoRuleEvaluator.extractString(item, authorRule, finalUrl, jsRunner = jsRunner, vars = vars)
                .replace(Regex("""^(?:作者[:：\s]*|著[:：\s]*)"""), "")
                .trim()
            val cover = LegadoRuleEvaluator.extractString(item, coverRule, finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
            val intro = LegadoRuleEvaluator.extractString(item, introRule, finalUrl, preserveLineBreaks = true, jsRunner = jsRunner, vars = vars)
            val kind = LegadoRuleEvaluator.extractString(item, kindRule, finalUrl, jsRunner = jsRunner, vars = vars)
                .replace("\n", " · ")
            val lastCh = LegadoRuleEvaluator.extractString(item, lastChapterRule, finalUrl, jsRunner = jsRunner, vars = vars)
            val words = LegadoRuleEvaluator.extractString(item, wordCountRule, finalUrl, jsRunner = jsRunner, vars = vars)

            // Guarantee distinct bookId even if detailUrl is empty or equals search page finalUrl
            val identitySeed = if (detailUrl.isNotBlank() && detailUrl != finalUrl) {
                detailUrl
            } else {
                "$finalUrl|$title|$author|$index"
            }
            var bookId = NovelHttp.md5Hex(identitySeed).take(16)
            if (!seenIds.add(bookId)) {
                bookId = NovelHttp.md5Hex("$identitySeed#$index").take(16)
                seenIds.add(bookId)
            }

            books += NovelBook(
                id = bookId,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = author,
                coverUrl = cover,
                intro = intro,
                category = kind,
                wordCount = words,
                detailUrl = detailUrl,
                latestChapterTitle = lastCh,
                extraJson = encodeVarsJson(vars),
            )
        }
        return books
    }

    private fun parseSingleBookFromDetailBody(
        body: String,
        finalUrl: String,
        source: NovelSourceRecord,
        ruleInfo: JSONObject,
        jsRunner: LegadoRuleEvaluator.JsRunner?,
    ): NovelBook? {
        val vars = LinkedHashMap<String, String>()
        val initRule = ruleInfo.optString("init").trim()
        val target: Any = if (initRule.isNotEmpty()) {
            LegadoRuleEvaluator.extractList(body, initRule, finalUrl, jsRunner, vars).firstOrNull() ?: body
        } else {
            body
        }
        val title = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("name"), finalUrl, jsRunner = jsRunner, vars = vars)
            .replace(Regex("""^《|》$"""), "")
            .trim()
        if (title.isEmpty()) return null
        val author = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("author"), finalUrl, jsRunner = jsRunner, vars = vars)
            .replace(Regex("""^(?:作者[:：\s]*)"""), "")
            .trim()
        val cover = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("coverUrl"), finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
        val intro = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("intro"), finalUrl, preserveLineBreaks = true, jsRunner = jsRunner, vars = vars)
        val tocUrl = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("tocUrl"), finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
        val lastCh = LegadoRuleEvaluator.extractString(target, ruleInfo.optString("lastChapter"), finalUrl, jsRunner = jsRunner, vars = vars)

        return NovelBook(
            id = NovelHttp.md5Hex(finalUrl).take(16),
            sourceId = source.id,
            sourceName = source.name,
            title = title,
            author = author,
            coverUrl = cover,
            intro = intro,
            detailUrl = finalUrl,
            tocUrl = tocUrl.ifBlank { finalUrl },
            latestChapterTitle = lastCh,
            extraJson = encodeVarsJson(vars),
        )
    }

    data class DetailTocResult(
        val book: NovelBook,
        val chapters: List<NovelChapter>,
        val hasMoreTocPages: Boolean,
    )

    /**
     * 一次连贯执行 详情解析 + 目录解析：
     * - 若详情页与目录页同 URL 则内存复用 HTML，不重复发请求；
     * - 支持 `firstPageOnly = true` 首屏极速模式（仅抓第 1 页目录 ~300ms 立即开读，剩余分页后台并发补全）；
     * - 多页目录 `nextTocUrl` 若返回完整 `<option>` 列表则自动 6 并发拉取，耗时从 10s+ 降至 ~1s。
     */
    suspend fun fetchDetailAndChapters(
        context: Context?,
        source: NovelSourceRecord,
        book: NovelBook,
        firstPageOnly: Boolean = false,
    ): Pair<NovelBook, List<NovelChapter>> {
        val res = fetchDetailAndChaptersProgressive(context, source, book, firstPageOnly = firstPageOnly)
        return res.book to res.chapters
    }

    suspend fun fetchDetailAndChaptersProgressive(
        context: Context?,
        source: NovelSourceRecord,
        book: NovelBook,
        firstPageOnly: Boolean = false,
    ): DetailTocResult {
        val root = JSONObject(source.rawContent)
        val vars = decodeVarsJson(book.extraJson)
        var enrichedBook = book
        var cachedDetailPage: Pair<String, String>? = null // (url -> body)

        val ruleInfo = root.optJSONObject("ruleBookInfo")
        if (book.detailUrl.isNotBlank() && ruleInfo != null && ruleInfo.length() > 0) {
            runCatching {
                val spec = buildRequestSpec(
                    rawUrlTemplate = book.detailUrl,
                    baseUrl = source.baseUrl,
                    sourceHeadersJson = source.headerJson,
                    context = context,
                    sourceId = source.id,
                    vars = vars,
                )
                val (body, finalUrl) = executeSpec(spec)
                cachedDetailPage = finalUrl to body
                val jsRunner = buildJsRunner(context, source, book = book)

                val initRule = ruleInfo.optString("init").trim()
                val infoTarget: Any = if (initRule.isNotEmpty()) {
                    LegadoRuleEvaluator.extractList(body, initRule, finalUrl, jsRunner, vars).firstOrNull() ?: body
                } else {
                    body
                }

                val name = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("name"), finalUrl, jsRunner = jsRunner, vars = vars)
                val author = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("author"), finalUrl, jsRunner = jsRunner, vars = vars)
                    .replace(Regex("""^(?:作者[:：\s]*)"""), "")
                val cover = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("coverUrl"), finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
                val intro = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("intro"), finalUrl, preserveLineBreaks = true, jsRunner = jsRunner, vars = vars)
                val kind = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("kind"), finalUrl, jsRunner = jsRunner, vars = vars)
                val lastCh = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("lastChapter"), finalUrl, jsRunner = jsRunner, vars = vars)
                val words = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("wordCount"), finalUrl, jsRunner = jsRunner, vars = vars)
                val tocUrl = LegadoRuleEvaluator.extractString(infoTarget, ruleInfo.optString("tocUrl"), finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)

                enrichedBook = book.copy(
                    title = name.ifBlank { book.title },
                    author = author.ifBlank { book.author },
                    coverUrl = cover.ifBlank { book.coverUrl },
                    intro = intro.ifBlank { book.intro },
                    category = kind.ifBlank { book.category },
                    wordCount = words.ifBlank { book.wordCount },
                    latestChapterTitle = lastCh.ifBlank { book.latestChapterTitle },
                    detailUrl = finalUrl,
                    tocUrl = tocUrl.ifBlank { book.tocUrl.ifBlank { finalUrl } },
                    extraJson = encodeVarsJson(vars),
                )
            }
        }

        val (chapters, hasMorePages) = fetchChaptersInternal(
            context = context,
            source = source,
            book = enrichedBook,
            vars = vars,
            reusablePage = cachedDetailPage,
            firstPageOnly = firstPageOnly,
        )
        val updatedBook = enrichedBook.copy(
            totalChapters = chapters.size,
            latestChapterTitle = chapters.lastOrNull()?.title ?: enrichedBook.latestChapterTitle,
            extraJson = encodeVarsJson(vars),
        )
        return DetailTocResult(updatedBook, chapters, hasMorePages)
    }

    private suspend fun fetchChaptersInternal(
        context: Context?,
        source: NovelSourceRecord,
        book: NovelBook,
        vars: MutableMap<String, String>,
        reusablePage: Pair<String, String>?,
        firstPageOnly: Boolean,
    ): Pair<List<NovelChapter>, Boolean> {
        val root = JSONObject(source.rawContent)
        val ruleToc = root.optJSONObject("ruleToc") ?: return emptyList<NovelChapter>() to false
        val listRule = ruleToc.optString("chapterList").trim()
        if (listRule.isEmpty()) return emptyList<NovelChapter>() to false
        val preUpdateJs = ruleToc.optString("preUpdateJs").trim()

        val nameRule = ruleToc.optString("chapterName").trim()
        val urlRule = ruleToc.optString("chapterUrl").trim()
        val volumeRule = ruleToc.optString("isVolume").trim()
        val vipRule = ruleToc.optString("isVip").ifEmpty { ruleToc.optString("isPay") }.trim()
        val nextTocRule = ruleToc.optString("nextTocUrl").trim()

        val firstTargetUrl = book.tocUrl.ifBlank { book.detailUrl }
        if (firstTargetUrl.isBlank()) return emptyList<NovelChapter>() to false

        val jsRunner = buildJsRunner(context, source, book = book)
        val orderedByUrl = LinkedHashMap<String, NovelChapter>()
        var syntheticCounter = 0

        fun parseSingleTocPageNodes(rawPageBody: String, pageFinalUrl: String): Pair<List<NovelChapter>, List<String>> {
            val body = if (preUpdateJs.isNotEmpty() && jsRunner != null) {
                jsRunner.eval(preUpdateJs, rawPageBody, pageFinalUrl)
            } else {
                rawPageBody
            }

            var nodes = LegadoRuleEvaluator.extractList(body, listRule, pageFinalUrl, jsRunner, vars)
            // Fallback when `chapterList` points to a single wrapper `<div>` containing dozens of `<a>` links (e.g. `//div[@class="zhangjie"]`)
            if (nodes.size == 1 && nodes[0] is Element) {
                val singleEl = nodes[0] as Element
                if (!singleEl.tagName().equals("a", ignoreCase = true)) {
                    val childAnchors = singleEl.select("a[href]")
                    if (childAnchors.size > 2) {
                        nodes = childAnchors.toList()
                    }
                }
            }

            val pageChapters = ArrayList<NovelChapter>(nodes.size)
            for (node in nodes) {
                val isVolume = when {
                    volumeRule.isNotEmpty() -> {
                        val v = LegadoRuleEvaluator.extractString(node, volumeRule, pageFinalUrl, jsRunner = jsRunner, vars = vars)
                        v.equals("true", ignoreCase = true) || v == "1"
                    }
                    node is JSONObject -> node.optBoolean("volume", false) || node.optBoolean("isVolume", false)
                    else -> false
                }
                if (isVolume) continue

                val chTitle = (if (nameRule.isNotEmpty()) {
                    LegadoRuleEvaluator.extractString(node, nameRule, pageFinalUrl, jsRunner = jsRunner, vars = vars)
                } else {
                    extractDefaultTitle(node)
                }).replace("\n", " ").trim()
                if (chTitle.isEmpty()) continue

                val chUrl = if (urlRule.isNotEmpty()) {
                    LegadoRuleEvaluator.extractString(node, urlRule, pageFinalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
                } else {
                    extractDefaultHrefOrUrl(node, pageFinalUrl)
                }

                val effectiveUrl = chUrl.ifBlank {
                    // Single-chapter dictionary / poetry source where TOC item IS the page itself
                    if (nodes.size == 1) pageFinalUrl else ""
                }
                if (effectiveUrl.isEmpty()) continue

                val isVip = when {
                    vipRule.isNotEmpty() -> {
                        val v = LegadoRuleEvaluator.extractString(node, vipRule, pageFinalUrl, jsRunner = jsRunner, vars = vars)
                        v.equals("true", ignoreCase = true) || v == "1"
                    }
                    node is JSONObject -> node.optBoolean("isVip", false) || node.optBoolean("vip", false)
                    else -> false
                }

                pageChapters += NovelChapter(
                    index = 0,
                    id = "",
                    title = chTitle,
                    url = effectiveUrl,
                    isVip = isVip,
                )
            }

            val nextUrls = if (nextTocRule.isNotEmpty()) {
                LegadoRuleEvaluator.extractUrlList(body, nextTocRule, pageFinalUrl, jsRunner = jsRunner, vars = vars)
            } else {
                emptyList()
            }
            return pageChapters to nextUrls
        }

        fun appendDeduped(list: List<NovelChapter>) {
            for (ch in list) {
                val key = if (ch.url != firstTargetUrl) ch.url else "${ch.url}#${syntheticCounter++}"
                // O(1) LinkedHashMap replacement moves duplicate Biquge "最新章节" preview links to their true canonical position!
                if (orderedByUrl.containsKey(key)) {
                    orderedByUrl.remove(key)
                }
                orderedByUrl[key] = ch
            }
        }

        val seenPageUrls = HashSet<String>()
        seenPageUrls.add(firstTargetUrl)

        val (firstRawBody, firstFinalUrl) = if (reusablePage != null &&
            (reusablePage.first == firstTargetUrl || firstTargetUrl == book.detailUrl)
        ) {
            reusablePage.second to reusablePage.first
        } else {
            val spec = buildRequestSpec(
                rawUrlTemplate = firstTargetUrl,
                baseUrl = source.baseUrl,
                sourceHeadersJson = source.headerJson,
                context = context,
                sourceId = source.id,
                vars = vars,
            )
            executeSpec(spec)
        }
        seenPageUrls.add(firstFinalUrl)

        val (firstChs, rawNextCandidates) = parseSingleTocPageNodes(firstRawBody, firstFinalUrl)
        appendDeduped(firstChs)

        val unseenNextUrls = rawNextCandidates.filter { it.isNotBlank() && it !in seenPageUrls }
        if (firstPageOnly || unseenNextUrls.isEmpty()) {
            val indexed = orderedByUrl.values.mapIndexed { idx, ch ->
                ch.copy(index = idx, id = NovelHttp.md5Hex("${ch.url}#$idx").take(12))
            }
            return indexed to unseenNextUrls.isNotEmpty()
        }

        // Case A: `option@value` / `.showpage a@href` returned MULTIPLE TOC page URLs right on Page 1 -> fetch 6-way concurrently!
        if (unseenNextUrls.size >= 2) {
            val batchTargets = unseenNextUrls.take(MAX_TOC_PAGES - 1)
            seenPageUrls.addAll(batchTargets)
            val sem = Semaphore(6)
            val pageResults = coroutineScope {
                batchTargets.map { pageUrl ->
                    async {
                        sem.withPermit {
                            runCatching {
                                val spec = buildRequestSpec(
                                    rawUrlTemplate = pageUrl,
                                    baseUrl = source.baseUrl,
                                    sourceHeadersJson = source.headerJson,
                                    context = context,
                                    sourceId = source.id,
                                    vars = vars,
                                )
                                val (pBody, pFinal) = executeSpec(spec)
                                parseSingleTocPageNodes(pBody, pFinal).first
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }
            pageResults.forEach { appendDeduped(it) }
        } else {
            // Case B: Sequential `下一页` link chain
            var cursorUrl = unseenNextUrls.firstOrNull().orEmpty()
            var pageCount = 1
            while (cursorUrl.isNotBlank() && pageCount < MAX_TOC_PAGES && seenPageUrls.add(cursorUrl)) {
                pageCount++
                val pageOutcome = runCatching {
                    val spec = buildRequestSpec(
                        rawUrlTemplate = cursorUrl,
                        baseUrl = source.baseUrl,
                        sourceHeadersJson = source.headerJson,
                        context = context,
                        sourceId = source.id,
                        vars = vars,
                    )
                    val (pBody, pFinal) = executeSpec(spec)
                    seenPageUrls.add(pFinal)
                    parseSingleTocPageNodes(pBody, pFinal)
                }.getOrNull() ?: break

                appendDeduped(pageOutcome.first)
                cursorUrl = pageOutcome.second.firstOrNull { it.isNotBlank() && it !in seenPageUrls }.orEmpty()
            }
        }

        val indexed = orderedByUrl.values.mapIndexed { idx, ch ->
            ch.copy(index = idx, id = NovelHttp.md5Hex("${ch.url}#$idx").take(12))
        }
        return indexed to false
    }

    private fun extractDefaultTitle(node: Any): String = when (node) {
        is Element -> node.text().ifBlank { node.attr("title") }
        is JSONObject -> node.optString("name")
            .ifBlank { node.optString("title") }
            .ifBlank { node.optString("chapterName") }
        else -> node.toString()
    }

    private fun extractDefaultHrefOrUrl(node: Any, baseUrl: String): String {
        val raw = when (node) {
            is Element -> node.attr("href").trim().ifBlank {
                node.selectFirst("a[href]")?.attr("href")?.trim().orEmpty()
            }
            is JSONObject -> node.optString("url")
                .ifBlank { node.optString("link") }
                .ifBlank { node.optString("chapterUrl") }
                .ifBlank { node.optString("bookUrl") }
                .trim()
            else -> ""
        }
        return if (raw.isNotEmpty() && !raw.startsWith("javascript:", true) && raw != "#") {
            NovelHttp.resolveUrl(baseUrl, raw)
        } else {
            ""
        }
    }

    suspend fun fetchChapterContent(
        context: Context?,
        source: NovelSourceRecord,
        book: NovelBook,
        chapter: NovelChapter,
        autoPurifyAds: Boolean = true,
        userReplaceRules: List<ReplaceRule> = emptyList(),
    ): NovelChapterContent {
        val root = JSONObject(source.rawContent)
        val ruleContent = root.optJSONObject("ruleContent")
            ?: throw IllegalStateException("书源缺少 ruleContent 正文规则")
        val contentRule = ruleContent.optString("content").trim()
        if (contentRule.isEmpty()) throw IllegalStateException("书源正文规则为空")
        val nextContentRule = ruleContent.optString("nextContentUrl").trim()
        val sourceReplaceRegex = ruleContent.optString("replaceRegex").trim()
        val webJs = ruleContent.optString("webJs").trim()

        val vars = decodeVarsJson(book.extraJson)
        val jsRunner = buildJsRunner(context, source, book = book, chapter = chapter)
        val rawPages = ArrayList<String>()
        val visited = HashSet<String>()
        var currentUrl = chapter.url
        var pageCount = 0

        while (currentUrl.isNotBlank() && pageCount < MAX_CONTENT_PAGES && visited.add(currentUrl)) {
            pageCount++
            val spec = buildRequestSpec(
                rawUrlTemplate = currentUrl,
                baseUrl = source.baseUrl,
                sourceHeadersJson = source.headerJson,
                context = context,
                sourceId = source.id,
                vars = vars,
            )
            val (rawBody, finalUrl) = executeSpec(spec)
            val body = if (webJs.isNotEmpty() && jsRunner != null) {
                jsRunner.eval(webJs, rawBody, finalUrl)
            } else {
                rawBody
            }
            val chunk = LegadoRuleEvaluator.extractString(
                contextItem = body,
                rawRule = contentRule,
                baseUrl = finalUrl,
                preserveLineBreaks = true,
                jsRunner = jsRunner,
                vars = vars,
            )
            if (chunk.isNotBlank()) rawPages += chunk

            currentUrl = if (nextContentRule.isNotBlank()) {
                LegadoRuleEvaluator.extractString(body, nextContentRule, finalUrl, isUrl = true, jsRunner = jsRunner, vars = vars)
                    .lineSequence()
                    .map { it.trim() }
                    .firstOrNull { next ->
                        next.isNotBlank() && next !in visited && isSameChapterSubPage(chapter.url, next)
                    }
                    .orEmpty()
            } else {
                ""
            }
        }

        var combined = rawPages.joinToString("\n")
        if (sourceReplaceRegex.isNotBlank()) {
            for ((pat, rep) in parseSourceReplaceRegex(sourceReplaceRegex)) {
                combined = runCatching { Regex(pat, setOf(RegexOption.MULTILINE)).replace(combined, rep) }
                    .getOrDefault(combined)
            }
        }

        val paragraphs = TextPurifier.normalizeToParagraphs(
            rawContent = combined,
            chapterTitle = chapter.title,
            autoPurifyAds = autoPurifyAds,
            replaceRules = userReplaceRules,
        )
        if (paragraphs.isEmpty()) {
            throw IllegalStateException("未提取到有效章节正文（${source.name}）")
        }
        return NovelChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun isSameChapterSubPage(firstChapterUrl: String, nextUrl: String): Boolean {
        val base1 = firstChapterUrl.substringBefore('?').substringBeforeLast('.')
        val base2 = nextUrl.substringBefore('?').substringBeforeLast('.')
        return base2.startsWith("${base1}_") ||
            base2.startsWith("$base1-") ||
            (base1 == base2 && nextUrl.contains("page=", ignoreCase = true))
    }

    private fun parseSourceReplaceRegex(raw: String): List<Pair<String, String>> {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<Pair<String, String>>()
        for (s in lines) {
            if (s.startsWith("##")) {
                val rest = s.removePrefix("##")
                val sep = rest.indexOf("##")
                if (sep >= 0) {
                    out += rest.substring(0, sep) to rest.substring(sep + 2).removeSuffix("###")
                } else {
                    out += rest to ""
                }
            } else {
                out += s to ""
            }
        }
        return out
    }

    private fun parseHeadersMap(rawJson: String, target: MutableMap<String, String>) {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) return
        runCatching {
            val obj = JSONObject(trimmed)
            obj.keys().forEach { k -> target[k] = obj.optString(k) }
        }
    }

    private fun findMatchingBrace(text: String, openIdx: Int): Int {
        if (openIdx < 0 || openIdx >= text.length || text[openIdx] != '{') return -1
        var depth = 0
        var inStr = false
        for (i in openIdx until text.length) {
            val c = text[i]
            if (c == '"' && (i == 0 || text[i - 1] != '\\')) inStr = !inStr
            if (!inStr) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun findTrailingJsonOptionIndex(raw: String): Int {
        if (!raw.endsWith("}")) return -1
        var depth = 0
        var quoteChar = '\u0000'
        for (i in raw.length - 1 downTo 1) {
            val c = raw[i]
            if ((c == '"' || c == '\'') && raw[i - 1] != '\\') {
                if (quoteChar == '\u0000') quoteChar = c
                else if (quoteChar == c) quoteChar = '\u0000'
            } else if (quoteChar == '\u0000') {
                if (c == '}') depth++
                else if (c == '{') {
                    depth--
                    if (depth == 0) {
                        var commaIdx = i - 1
                        while (commaIdx >= 0 && raw[commaIdx].isWhitespace()) commaIdx--
                        return if (commaIdx > 0 && raw[commaIdx] == ',') commaIdx else -1
                    }
                }
            }
        }
        return -1
    }

    private fun encodeVarsJson(vars: Map<String, String>): String {
        if (vars.isEmpty()) return ""
        val obj = JSONObject()
        vars.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun decodeVarsJson(raw: String): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (!raw.trim().startsWith("{")) return map
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { k -> map[k] = obj.optString(k) }
        }
        return map
    }

    private fun buildJsRunner(
        context: Context?,
        source: NovelSourceRecord,
        keyword: String = "",
        page: Int = 1,
        book: NovelBook? = null,
        chapter: NovelChapter? = null,
    ): LegadoRuleEvaluator.JsRunner? {
        if (context == null) return null
        val bookJson = book?.toJson()
        val chJson = chapter?.toJson()
        return LegadoRuleEvaluator.JsRunner { code, result, baseUrl ->
            JsNovelSourceSandbox.evalLegadoSnippetBlocking(
                context = context,
                sourceId = source.id,
                sourceUrl = source.baseUrl,
                code = code,
                resultValue = result?.toString().orEmpty(),
                baseUrl = baseUrl,
                keyword = keyword,
                page = page,
                bookJson = bookJson,
                chapterJson = chJson,
            )
        }
    }
}
