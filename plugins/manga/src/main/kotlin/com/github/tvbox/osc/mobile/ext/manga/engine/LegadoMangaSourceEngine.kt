package com.github.tvbox.osc.mobile.ext.manga.engine

import android.content.Context
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaExploreCategory
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.util.Locale

data class LegadoMangaRequestSpec(
    val url: String,
    val method: String = "GET",
    val body: String? = null,
    val charset: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 开源阅读（Legado 3.0）漫画/图片源（`bookSourceType == 2` 或漫画分组源）与 JS 图源导入及全链路执行引擎：
 * - 支持单源与千条合集 JSON 导入（自动筛选 `bookSourceType == 2` 图片源，或分组/名称含「漫画/图/二次元/漫」的源；若用户只导入了单个 JSON 源则直接放行）
 * - 支持 `@Header:{Referer:...}`、`@js:`、`<js>...</js>`、`{{page}}` 表达式、POST 请求选项、`@put`/`@get` 变量
 * - 支持多页章节目录并发抓取 (`nextTocUrl`) 与多页章节图片自动连拼 (`nextContentUrl`)
 * - 自动为每张漫画页图片透传图源 `Referer` 与自定义 `header`，解决第三方图床 403 防盗链
 */
object LegadoMangaSourceEngine {
    private const val MAX_TOC_PAGES = 30
    private const val MAX_CONTENT_PAGES = 15
    private val TEMPLATE_EXPR_REGEX = Regex("""\{\{([^{}]+)\}\}""")
    private val MANGA_HINT_REGEX = Regex("""漫|图|画|comic|manga|pic|webtoon|次元|条漫""", RegexOption.IGNORE_CASE)

    fun parseImportedSources(rawText: String, importUrl: String = ""): List<MangaSourceRecord> {
        val trimmed = rawText.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) throw IllegalArgumentException("导入内容为空")

        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            if (trimmed.contains("module.exports") || (trimmed.contains("search") && trimmed.contains("function"))) {
                val name = Regex("""@name\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim()
                    ?: Regex("""name\s*:\s*['"]([^'"]+)['"]""").find(trimmed)?.groupValues?.get(1)?.trim()
                    ?: "自定义 JS 漫画源"
                val group = Regex("""@group\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                val baseUrl = Regex("""@baseUrl\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim()
                    ?: Regex("""baseUrl\s*:\s*['"]([^'"]+)['"]""").find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                val exploreHeader = Regex("""@explore\s+([^\r\n*]+)""").find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                val exploreCats = parseExploreCategories(exploreHeader)
                val id = "js_manga_" + MangaHttp.md5Hex(importUrl.ifEmpty { name + baseUrl }).take(14)
                return listOf(
                    MangaSourceRecord(
                        id = id,
                        name = name,
                        group = group.ifEmpty { "JS图源" },
                        baseUrl = baseUrl,
                        kind = MangaSourceKind.JS,
                        enabled = true,
                        exploreEnabled = exploreCats.isNotEmpty(),
                        exploreCategories = exploreCats,
                        rawContent = trimmed,
                        importUrl = importUrl,
                    ),
                )
            }
            throw IllegalArgumentException("无法识别图源格式：请导入阅读3.0 (Legado) 漫画/图片源 JSON 或 JS 图源")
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
                obj.has("bookSourceUrl") || obj.has("ruleSearch") || obj.has("searchUrl") || obj.has("kind") -> jsonItems += obj
                obj.optJSONArray("sources") != null -> {
                    val arr = obj.getJSONArray("sources")
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { jsonItems += it }
                }
                else -> jsonItems += obj
            }
        }

        val singleImport = jsonItems.size == 1
        val records = ArrayList<MangaSourceRecord>(jsonItems.size)
        for (obj in jsonItems) {
            // Native backup restore format check
            if (obj.has("kind") && obj.has("id") && obj.has("rawContent") && !obj.has("bookSourceUrl")) {
                records += MangaSourceRecord.fromJson(obj)
                continue
            }
            // Standalone JS source object inside a mixed JSON source pack
            val scriptField = obj.optString("script").trim().ifEmpty {
                if (obj.optString("kind").equals("JS", ignoreCase = true)) obj.optString("rawContent").trim() else ""
            }
            if (scriptField.isNotEmpty() && !obj.has("bookSourceUrl")) {
                val parsedJs = parseImportedSources(scriptField, importUrl = importUrl).firstOrNull()
                if (parsedJs != null) {
                    val overrideName = obj.optString("name").trim()
                    val overrideGroup = obj.optString("group").trim()
                    val overrideBase = obj.optString("baseUrl").trim()
                    val overrideExplore = obj.optString("exploreUrl").trim()
                    val cats = if (overrideExplore.isNotEmpty()) parseExploreCategories(overrideExplore) else parsedJs.exploreCategories
                    records += parsedJs.copy(
                        id = obj.optString("id").trim().ifEmpty { parsedJs.id },
                        name = overrideName.ifEmpty { parsedJs.name },
                        group = overrideGroup.ifEmpty { parsedJs.group },
                        baseUrl = overrideBase.ifEmpty { parsedJs.baseUrl },
                        weight = obj.optInt("weight", parsedJs.weight),
                        comment = obj.optString("comment").trim().ifEmpty { parsedJs.comment },
                        exploreEnabled = cats.isNotEmpty(),
                        exploreCategories = cats,
                    )
                    continue
                }
            }

            val sourceType = obj.optInt("bookSourceType", 0)
            val sourceUrl = obj.optString("bookSourceUrl").trim()
                .ifEmpty { obj.optString("baseUrl").trim() }
            val sourceName = obj.optString("bookSourceName").trim()
                .ifEmpty { obj.optString("name").trim() }
            val sourceGroup = obj.optString("bookSourceGroup").trim()
            val contentRuleStr = obj.optJSONObject("ruleContent")?.optString("content").orEmpty()

            if (sourceUrl.isEmpty() && sourceName.isEmpty()) continue

            val isImageOrMangaSource = sourceType == 2 ||
                singleImport ||
                MANGA_HINT_REGEX.containsMatchIn(sourceName) ||
                MANGA_HINT_REGEX.containsMatchIn(sourceGroup) ||
                contentRuleStr.contains("img", ignoreCase = true) ||
                contentRuleStr.contains("@src", ignoreCase = true) ||
                contentRuleStr.contains("data-src", ignoreCase = true)

            if (!isImageOrMangaSource) continue

            val id = "legado_m_" + MangaHttp.md5Hex("$sourceUrl|$sourceName").take(16)
            val exploreRaw = obj.optString("exploreUrl").trim()
            val exploreCats = parseExploreCategories(exploreRaw)
            val searchUrl = obj.optString("searchUrl").trim()

            records += MangaSourceRecord(
                id = id,
                name = sourceName.ifEmpty { sourceUrl },
                group = sourceGroup.ifEmpty { if (sourceType == 2) "阅读图源" else "扩展图源" },
                baseUrl = sourceUrl.substringBefore('#').trim(),
                kind = MangaSourceKind.LEGADO,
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

    fun parseExploreCategories(rawExplore: String): List<MangaExploreCategory> {
        val text = rawExplore.trim()
        if (text.isEmpty() || text.startsWith("@js:", ignoreCase = true) || text.startsWith("<js>", ignoreCase = true)) {
            return emptyList()
        }
        val out = ArrayList<MangaExploreCategory>()
        if (text.startsWith("[")) {
            runCatching {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val url = item.optString("url").trim()
                    if (title.isNotEmpty() && url.isNotEmpty()) {
                        out += MangaExploreCategory(title, url)
                    }
                }
            }
            return out
        }
        for (entry in text.split(Regex("""(?:\r?\n|&&)+"""))) {
            val line = entry.trim()
            if (line.isEmpty()) continue
            val sep = line.indexOf("::")
            if (sep > 0) {
                val title = line.substring(0, sep).trim()
                val url = line.substring(sep + 2).trim()
                if (title.isNotEmpty() && url.isNotEmpty()) {
                    out += MangaExploreCategory(title, url)
                }
            }
        }
        return out
    }

    fun buildImageHeadersForSource(source: MangaSourceRecord, pageRefererUrl: String = ""): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        if (source.headerJson.isNotBlank()) {
            parseHeadersMap(source.headerJson, headers)
        }
        if (headers.keys.none { it.equals("Referer", ignoreCase = true) }) {
            val ref = pageRefererUrl.ifBlank { source.baseUrl }
            if (ref.isNotBlank()) headers["Referer"] = MangaHttp.originOf(ref).ifBlank { ref }
        }
        return headers
    }

    fun search(
        context: Context?,
        source: MangaSourceRecord,
        keyword: String,
        page: Int = 1,
    ): List<MangaBook> {
        val root = JSONObject(source.rawContent)
        val searchUrlTpl = root.optString("searchUrl").trim()
        if (searchUrlTpl.isEmpty()) return emptyList()
        val ruleSearch = root.optJSONObject("ruleSearch") ?: return emptyList()

        val spec = buildRequestSpec(
            rawUrlTemplate = searchUrlTpl,
            baseUrl = source.baseUrl,
            keyword = keyword,
            page = page,
            sourceHeadersJson = source.headerJson,
            context = context,
            sourceId = source.id,
        )
        val resp = executeSpec(spec)
        val books = parseBookListByRule(
            context = context,
            source = source,
            body = resp.bodyText,
            finalUrl = resp.finalUrl,
            ruleObj = ruleSearch,
        )
        if (books.isNotEmpty()) return books

        // Fallback: 302 direct redirect to single manga detail page
        val ruleInfo = root.optJSONObject("ruleBookInfo")
        if (ruleInfo != null && resp.finalUrl != spec.url) {
            val single = parseSingleBookDetailFallback(source, resp.bodyText, resp.finalUrl, ruleInfo)
            if (single != null) return listOf(single)
        }
        return emptyList()
    }

    fun explore(
        context: Context?,
        source: MangaSourceRecord,
        categoryUrl: String,
        page: Int = 1,
    ): List<MangaBook> {
        val root = JSONObject(source.rawContent)
        val ruleExplore = root.optJSONObject("ruleExplore")?.takeIf { it.optString("bookList").isNotBlank() }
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
        val resp = executeSpec(spec)
        return parseBookListByRule(
            context = context,
            source = source,
            body = resp.bodyText,
            finalUrl = resp.finalUrl,
            ruleObj = ruleExplore,
        )
    }

    suspend fun fetchDetailAndChapters(
        context: Context?,
        source: MangaSourceRecord,
        book: MangaBook,
    ): Pair<MangaBook, List<MangaChapter>> = coroutineScope {
        val root = JSONObject(source.rawContent)
        val ruleInfo = root.optJSONObject("ruleBookInfo")
        val ruleToc = root.optJSONObject("ruleToc") ?: error("图源缺少目录规则 (ruleToc)")
        val vars = decodeExtraVars(book.extraJson)

        val detailTarget = book.detailUrl.ifBlank { book.tocUrl }
        if (detailTarget.isBlank()) error("漫画详情地址为空")

        val detailSpec = buildRequestSpec(
            rawUrlTemplate = detailTarget,
            baseUrl = source.baseUrl,
            sourceHeadersJson = source.headerJson,
            context = context,
            sourceId = source.id,
            vars = vars,
        )
        val detailResp = executeSpec(detailSpec)
        val detailDoc = runCatching { Jsoup.parse(detailResp.bodyText, detailResp.finalUrl) }.getOrNull()

        var updatedBook = book
        var resolvedTocUrl = book.tocUrl.ifBlank { detailResp.finalUrl }

        if (ruleInfo != null) {
            val item: Any = detailDoc ?: detailResp.bodyText
            val name = evalFieldWithJs(context, source, item, ruleInfo.optString("name"), detailResp.finalUrl, vars = vars)
            val author = evalFieldWithJs(context, source, item, ruleInfo.optString("author"), detailResp.finalUrl, vars = vars)
            val cover = evalFieldWithJs(context, source, item, ruleInfo.optString("coverUrl"), detailResp.finalUrl, isUrl = true, vars = vars)
            val intro = evalFieldWithJs(context, source, item, ruleInfo.optString("intro"), detailResp.finalUrl, vars = vars)
            val kind = evalFieldWithJs(context, source, item, ruleInfo.optString("kind"), detailResp.finalUrl, vars = vars)
            val lastCh = evalFieldWithJs(context, source, item, ruleInfo.optString("lastChapter"), detailResp.finalUrl, vars = vars)
            val tocRule = ruleInfo.optString("tocUrl").trim()
            if (tocRule.isNotEmpty()) {
                val extractedToc = evalFieldWithJs(context, source, item, tocRule, detailResp.finalUrl, isUrl = true, vars = vars)
                if (extractedToc.isNotBlank()) resolvedTocUrl = extractedToc
            }
            updatedBook = book.copy(
                title = name.ifBlank { book.title },
                author = author.ifBlank { book.author },
                coverUrl = cover.ifBlank { book.coverUrl },
                coverHeaders = buildImageHeadersForSource(source, detailResp.finalUrl),
                intro = intro.ifBlank { book.intro },
                category = kind.ifBlank { book.category },
                latestChapterTitle = lastCh.ifBlank { book.latestChapterTitle },
                tocUrl = resolvedTocUrl,
            )
        }

        // Reuse detail response in memory if TOC URL equals Detail URL
        val firstTocResp = if (resolvedTocUrl == detailTarget || resolvedTocUrl == detailResp.finalUrl) {
            detailResp
        } else {
            val tocSpec = buildRequestSpec(
                rawUrlTemplate = resolvedTocUrl,
                baseUrl = detailResp.finalUrl,
                sourceHeadersJson = source.headerJson,
                context = context,
                sourceId = source.id,
                vars = vars,
            )
            executeSpec(tocSpec)
        }

        val allChapters = ArrayList<MangaChapter>()
        val seenUrls = HashSet<String>()
        val firstPageChapters = parseTocPage(context, source, firstTocResp.bodyText, firstTocResp.finalUrl, ruleToc, vars)
        for (c in firstPageChapters) {
            if (seenUrls.add(c.url)) allChapters += c
        }

        val nextTocRule = ruleToc.optString("nextTocUrl").trim()
        if (nextTocRule.isNotEmpty()) {
            val firstDoc = Jsoup.parse(firstTocResp.bodyText, firstTocResp.finalUrl)
            val candidateNextUrls = MangaRuleEvaluator.evalStringList(firstDoc, nextTocRule, firstTocResp.finalUrl, isUrl = true)
                .filter { it.isNotBlank() && it != firstTocResp.finalUrl }
                .distinct()

            if (candidateNextUrls.size > 1) {
                // Multi-page dropdown TOC (`option@value`): fetch concurrently 6-way!
                val sem = Semaphore(6)
                val pages = candidateNextUrls.take(MAX_TOC_PAGES).map { nextUrl ->
                    async {
                        sem.withPermit {
                            runCatching {
                                val sp = buildRequestSpec(nextUrl, firstTocResp.finalUrl, sourceHeadersJson = source.headerJson, context = context, sourceId = source.id, vars = vars)
                                val rp = executeSpec(sp)
                                parseTocPage(context, source, rp.bodyText, rp.finalUrl, ruleToc, vars)
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
                for (pageList in pages) {
                    for (ch in pageList) {
                        if (seenUrls.add(ch.url)) allChapters += ch
                    }
                }
            } else if (candidateNextUrls.size == 1) {
                var nextUrl: String? = candidateNextUrls.first()
                val visitedPages = HashSet<String>().apply { add(firstTocResp.finalUrl) }
                var hops = 0
                while (!nextUrl.isNullOrBlank() && visitedPages.add(nextUrl) && hops < MAX_TOC_PAGES) {
                    hops++
                    val sp = buildRequestSpec(nextUrl, firstTocResp.finalUrl, sourceHeadersJson = source.headerJson, context = context, sourceId = source.id, vars = vars)
                    val rp = runCatching { executeSpec(sp) }.getOrNull() ?: break
                    val sub = parseTocPage(context, source, rp.bodyText, rp.finalUrl, ruleToc, vars)
                    for (ch in sub) if (seenUrls.add(ch.url)) allChapters += ch
                    val docN = Jsoup.parse(rp.bodyText, rp.finalUrl)
                    nextUrl = MangaRuleEvaluator.evalStringList(docN, nextTocRule, rp.finalUrl, isUrl = true)
                        .firstOrNull { it.isNotBlank() && it !in visitedPages }
                }
            }
        }

        val normalized = normalizeChapterOrder(allChapters)
        updatedBook.copy(
            totalChapters = normalized.size,
            latestChapterTitle = normalized.lastOrNull()?.title ?: updatedBook.latestChapterTitle,
        ) to normalized
    }

    fun fetchChapterPages(
        context: Context?,
        source: MangaSourceRecord,
        book: MangaBook,
        chapter: MangaChapter,
    ): MangaChapterPages {
        val root = JSONObject(source.rawContent)
        val ruleContent = root.optJSONObject("ruleContent") ?: JSONObject()
        val contentRule = ruleContent.optString("content").trim()
        val nextRule = ruleContent.optString("nextContentUrl").trim()
        val vars = decodeExtraVars(book.extraJson)

        val collectedUrls = LinkedHashSet<String>()
        var currentTargetUrl: String? = chapter.url
        val visitedPageUrls = HashSet<String>()
        var lastFinalUrl = source.baseUrl
        var pageHops = 0

        while (!currentTargetUrl.isNullOrBlank() && visitedPageUrls.add(currentTargetUrl) && pageHops < MAX_CONTENT_PAGES) {
            pageHops++
            val spec = buildRequestSpec(
                rawUrlTemplate = currentTargetUrl,
                baseUrl = source.baseUrl,
                sourceHeadersJson = source.headerJson,
                context = context,
                sourceId = source.id,
                vars = vars,
            )
            val resp = executeSpec(spec)
            lastFinalUrl = resp.finalUrl

            val extractedPayload = if (contentRule.isNotEmpty()) {
                val (preRule, jsBlocks) = MangaRuleEvaluator.splitJsBlocks(contentRule)
                var workingVal = if (preRule.isNotEmpty()) {
                    val list = MangaRuleEvaluator.evalStringList(resp.bodyText, preRule, resp.finalUrl, isUrl = false)
                    if (list.isNotEmpty()) list.joinToString("\n") else MangaRuleEvaluator.evalString(resp.bodyText, preRule, resp.finalUrl, vars = vars)
                } else {
                    resp.bodyText
                }
                for (jsCode in jsBlocks) {
                    if (context != null) {
                        workingVal = JsMangaSourceSandbox.evalLegadoSnippetBlocking(
                            context = context,
                            sourceId = source.id,
                            sourceUrl = source.baseUrl,
                            code = jsCode,
                            resultValue = workingVal,
                            baseUrl = resp.finalUrl,
                            bookJson = book.toJson(),
                            chapterJson = chapter.toJson(),
                        )
                    }
                }
                workingVal
            } else {
                resp.bodyText
            }

            val urls = MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(extractedPayload, resp.finalUrl)
            collectedUrls.addAll(urls)

            currentTargetUrl = if (nextRule.isNotEmpty()) {
                val doc = Jsoup.parse(resp.bodyText, resp.finalUrl)
                MangaRuleEvaluator.evalStringList(doc, nextRule, resp.finalUrl, isUrl = true)
                    .firstOrNull { it.isNotBlank() && it !in visitedPageUrls }
            } else {
                null
            }
        }

        if (collectedUrls.isEmpty()) error("未从该章节提取到有效漫画图片")
        val imgHeaders = buildImageHeadersForSource(source, lastFinalUrl)
        val pages = collectedUrls.mapIndexed { idx, imgUrl ->
            MangaPage(
                index = idx,
                imageUrl = imgUrl,
                headers = imgHeaders,
            )
        }
        return MangaChapterPages(
            chapterIndex = chapter.index,
            title = chapter.title,
            pages = pages,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    // ─────────────────────── Internal Helpers ───────────────────────

    private fun parseBookListByRule(
        context: Context?,
        source: MangaSourceRecord,
        body: String,
        finalUrl: String,
        ruleObj: JSONObject,
    ): List<MangaBook> {
        val listRuleRaw = ruleObj.optString("bookList").trim()
        if (listRuleRaw.isEmpty()) return emptyList()
        val (preListRule, listJs) = MangaRuleEvaluator.splitJsBlocks(listRuleRaw)
        var effectiveBody = body
        if (listJs.isNotEmpty() && context != null) {
            for (js in listJs) {
                effectiveBody = JsMangaSourceSandbox.evalLegadoSnippetBlocking(
                    context = context,
                    sourceId = source.id,
                    sourceUrl = source.baseUrl,
                    code = js,
                    resultValue = effectiveBody,
                    baseUrl = finalUrl,
                )
            }
        }

        val items = MangaRuleEvaluator.selectElements(
            body = effectiveBody,
            baseUrl = finalUrl,
            listRule = preListRule.ifEmpty { "$[*]" },
        )
        if (items.isEmpty()) return emptyList()

        val nameRule = ruleObj.optString("name")
        val authorRule = ruleObj.optString("author")
        val kindRule = ruleObj.optString("kind")
        val lastChRule = ruleObj.optString("lastChapter")
        val introRule = ruleObj.optString("intro")
        val coverRule = ruleObj.optString("coverUrl")
        val urlRule = ruleObj.optString("bookUrl")
        val coverHeaders = buildImageHeadersForSource(source, finalUrl)

        val out = ArrayList<MangaBook>(items.size)
        for (item in items) {
            val vars = LinkedHashMap<String, String>()
            val title = evalItemWithPut(context, source, item, nameRule, finalUrl, false, vars)
            if (title.isBlank()) continue
            val detailUrl = evalItemWithPut(context, source, item, urlRule, finalUrl, true, vars)
            val author = evalItemWithPut(context, source, item, authorRule, finalUrl, false, vars)
            val cover = evalItemWithPut(context, source, item, coverRule, finalUrl, true, vars)
            val kind = evalItemWithPut(context, source, item, kindRule, finalUrl, false, vars)
            val lastCh = evalItemWithPut(context, source, item, lastChRule, finalUrl, false, vars)
            val intro = evalItemWithPut(context, source, item, introRule, finalUrl, false, vars)

            val id = MangaHttp.md5Hex(detailUrl.ifBlank { "$title|$author" }).take(16)
            val extraJson = if (vars.isNotEmpty()) JSONObject(vars as Map<*, *>).toString() else ""
            out += MangaBook(
                id = id,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = author,
                coverUrl = cover,
                coverHeaders = coverHeaders,
                intro = intro,
                category = kind.replace("\n", " · "),
                latestChapterTitle = lastCh,
                detailUrl = detailUrl,
                tocUrl = detailUrl,
                extraJson = extraJson,
            )
        }
        return out
    }

    private fun parseSingleBookDetailFallback(
        source: MangaSourceRecord,
        body: String,
        finalUrl: String,
        ruleInfo: JSONObject,
    ): MangaBook? {
        val doc = Jsoup.parse(body, finalUrl)
        val title = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("name"), finalUrl).trim()
        if (title.isEmpty()) return null
        val author = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("author"), finalUrl).trim()
        val cover = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("coverUrl"), finalUrl, isUrl = true).trim()
        val intro = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("intro"), finalUrl).trim()
        val kind = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("kind"), finalUrl).trim()
        val lastCh = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("lastChapter"), finalUrl).trim()
        val tocUrl = MangaRuleEvaluator.evalString(doc, ruleInfo.optString("tocUrl"), finalUrl, isUrl = true).ifBlank { finalUrl }
        return MangaBook(
            id = MangaHttp.md5Hex(finalUrl).take(16),
            sourceId = source.id,
            sourceName = source.name,
            title = title,
            author = author,
            coverUrl = cover,
            coverHeaders = buildImageHeadersForSource(source, finalUrl),
            intro = intro,
            category = kind,
            latestChapterTitle = lastCh,
            detailUrl = finalUrl,
            tocUrl = tocUrl,
        )
    }

    private fun parseTocPage(
        context: Context?,
        source: MangaSourceRecord,
        body: String,
        finalUrl: String,
        ruleToc: JSONObject,
        vars: Map<String, String>,
    ): List<MangaChapter> {
        val listRuleRaw = ruleToc.optString("chapterList").trim()
        if (listRuleRaw.isEmpty()) return emptyList()
        val (preList, listJs) = MangaRuleEvaluator.splitJsBlocks(listRuleRaw)
        var effectiveBody = body
        if (listJs.isNotEmpty() && context != null) {
            for (js in listJs) {
                effectiveBody = JsMangaSourceSandbox.evalLegadoSnippetBlocking(
                    context = context,
                    sourceId = source.id,
                    sourceUrl = source.baseUrl,
                    code = js,
                    resultValue = effectiveBody,
                    baseUrl = finalUrl,
                )
            }
        }
        val items = MangaRuleEvaluator.selectElements(effectiveBody, finalUrl, preList.ifEmpty { "$[*]" })
        val nameRule = ruleToc.optString("chapterName")
        val urlRule = ruleToc.optString("chapterUrl")
        val vipRule = ruleToc.optString("isVip")
        val timeRule = ruleToc.optString("updateTime")

        val out = ArrayList<MangaChapter>(items.size)
        for (item in items) {
            val chName = evalFieldWithJs(context, source, item, nameRule, finalUrl, vars = vars).trim()
            val chUrl = evalFieldWithJs(context, source, item, urlRule, finalUrl, isUrl = true, vars = vars).trim()
            if (chUrl.isEmpty() || chUrl.startsWith("javascript:", true)) continue
            val title = chName.ifEmpty { "第 ${out.size + 1} 话" }
            val vipStr = if (vipRule.isNotBlank()) MangaRuleEvaluator.evalString(item, vipRule, finalUrl) else ""
            val isVip = vipStr.equals("true", true) || vipStr == "1"
            val upTime = if (timeRule.isNotBlank()) MangaRuleEvaluator.evalString(item, timeRule, finalUrl) else ""
            val idx = out.size
            out += MangaChapter(
                index = idx,
                id = MangaHttp.md5Hex("$chUrl#$idx").take(14),
                title = title,
                url = chUrl,
                updateTime = upTime,
                isVip = isVip,
            )
        }
        return out
    }

    /**
     * 智能识别倒序目录（例如最新话「第192话」排第一条，「第1话」排最后一条），自动翻转为正序以便无缝连读
     */
    fun normalizeChapterOrder(raw: List<MangaChapter>): List<MangaChapter> {
        if (raw.size < 3) return raw.mapIndexed { idx, c -> c.copy(index = idx) }
        val firstNum = extractEpisodeNumber(raw.first().title)
        val lastNum = extractEpisodeNumber(raw.last().title)
        val ordered = if (firstNum != null && lastNum != null && firstNum > lastNum + 1) {
            raw.reversed()
        } else {
            raw
        }
        return ordered.mapIndexed { idx, c -> c.copy(index = idx) }
    }

    private fun extractEpisodeNumber(title: String): Int? {
        val m = Regex("""第\s*(\d{1,5})\s*[话話章回集卷]|^(\d{1,5})(?:[.\s话話章回-]|$)""").find(title.trim())
            ?: return null
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
    }

    private fun evalItemWithPut(
        context: Context?,
        source: MangaSourceRecord,
        item: Any,
        rawRule: String,
        baseUrl: String,
        isUrl: Boolean,
        varsOut: MutableMap<String, String>,
    ): String {
        val (cleanRule, puts) = MangaRuleEvaluator.extractPutDirectives(rawRule)
        for ((k, r) in puts) {
            varsOut[k] = MangaRuleEvaluator.evalString(item, r, baseUrl)
        }
        return evalFieldWithJs(context, source, item, cleanRule, baseUrl, isUrl, varsOut)
    }

    private fun evalFieldWithJs(
        context: Context?,
        source: MangaSourceRecord,
        item: Any,
        rawRule: String,
        baseUrl: String,
        isUrl: Boolean = false,
        vars: Map<String, String> = emptyMap(),
    ): String {
        val trimmed = rawRule.trim()
        if (trimmed.isEmpty() && !isUrl) return ""
        val (pre, scripts) = MangaRuleEvaluator.splitJsBlocks(trimmed)
        var value = if (pre.isNotEmpty() || scripts.isEmpty()) {
            MangaRuleEvaluator.evalString(item, pre, baseUrl, isUrl = isUrl && scripts.isEmpty(), vars = vars)
        } else {
            when (item) {
                is org.jsoup.nodes.Element -> item.outerHtml()
                else -> item.toString()
            }
        }
        if (scripts.isNotEmpty() && context != null) {
            for (js in scripts) {
                value = JsMangaSourceSandbox.evalLegadoSnippetBlocking(
                    context = context,
                    sourceId = source.id,
                    sourceUrl = source.baseUrl,
                    code = js,
                    resultValue = value,
                    baseUrl = baseUrl,
                )
            }
            if (isUrl && value.isNotBlank()) {
                value = MangaHttp.resolveUrl(baseUrl, value.trim())
            }
        }
        return value.trim()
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
    ): LegadoMangaRequestSpec {
        var working = rawUrlTemplate.trim()
        if (vars.isNotEmpty() && working.contains("@get:{", ignoreCase = true)) {
            working = Regex("""@get:\{\s*([A-Za-z0-9_.-]+)\s*\}""", RegexOption.IGNORE_CASE)
                .replace(working) { m -> vars[m.groupValues[1]].orEmpty() }
        }

        val inlineHeaders = LinkedHashMap<String, String>()
        if (working.startsWith("@Header:", ignoreCase = true)) {
            val braceStart = working.indexOf('{')
            val braceEnd = findMatchingBrace(working, braceStart)
            if (braceStart > 0 && braceEnd > braceStart) {
                parseHeadersMap(working.substring(braceStart, braceEnd + 1), inlineHeaders)
                working = working.substring(braceEnd + 1).trim()
            }
        }

        if (working.startsWith("@js:", ignoreCase = true) || working.contains("<js>", ignoreCase = true)) {
            val (pre, scripts) = MangaRuleEvaluator.splitJsBlocks(working)
            var current = pre
            for (code in scripts) {
                current = if (context != null) {
                    JsMangaSourceSandbox.evalLegadoSnippetBlocking(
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

        val finalUrl = MangaHttp.resolveUrl(
            baseUrl,
            replaceTemplatePlaceholders(urlPart, keyword, page, encodeCharset, encodeKeyword = true),
        )

        val headers = LinkedHashMap<String, String>()
        if (baseUrl.isNotBlank()) headers["Referer"] = baseUrl
        parseHeadersMap(sourceHeadersJson, headers)
        headers.putAll(inlineHeaders)
        optObj?.opt("headers")?.let { h ->
            parseHeadersMap(h.toString(), headers)
        }

        val method = optObj?.optString("method", "GET")?.uppercase(Locale.ROOT) ?: "GET"
        val rawBody = optObj?.opt("body")?.toString()
        val finalBody = rawBody?.let {
            val isJsonBody = it.trimStart().startsWith("{")
            replaceTemplatePlaceholders(it, keyword, page, encodeCharset, encodeKeyword = !isJsonBody)
        }
        if (method == "POST" && finalBody != null && headers.keys.none { it.equals("Content-Type", true) }) {
            headers["Content-Type"] = if (finalBody.trimStart().startsWith("{")) {
                "application/json; charset=UTF-8"
            } else {
                "application/x-www-form-urlencoded"
            }
        }

        return LegadoMangaRequestSpec(
            url = finalUrl,
            method = method,
            body = finalBody,
            charset = charset,
            headers = headers,
        )
    }

    private fun executeSpec(spec: LegadoMangaRequestSpec) = MangaHttp.request(
        url = spec.url,
        method = spec.method,
        headers = spec.headers,
        body = spec.body?.toByteArray(MangaHttp.resolveCharsetByName(spec.charset) ?: Charsets.UTF_8),
        forceCharset = spec.charset,
    )

    private fun replaceTemplatePlaceholders(
        tpl: String,
        keyword: String,
        page: Int,
        charsetName: String,
        encodeKeyword: Boolean,
    ): String {
        val kw = if (encodeKeyword && keyword.isNotEmpty()) MangaHttp.urlEncode(keyword, charsetName) else keyword
        var s = tpl
            .replace("searchKey", kw)
            .replace("searchPage", page.toString())
        s = TEMPLATE_EXPR_REGEX.replace(s) { m ->
            val expr = m.groupValues[1].trim()
            when {
                expr == "key" || expr.contains("encodeURI(key)") -> kw
                expr == "page" -> page.toString()
                expr.contains("page") -> evalSimplePageMath(expr, page).toString()
                else -> kw
            }
        }
        return s
    }

    private fun evalSimplePageMath(expr: String, page: Int): Int {
        val clean = expr.replace("page", page.toString()).replace(" ", "")
        Regex("""^\(?(\d+)([+\-])(\d+)\)?\*(\d+)$""").find(clean)?.let { m ->
            val a = m.groupValues[1].toInt()
            val op = m.groupValues[2]
            val b = m.groupValues[3].toInt()
            val mul = m.groupValues[4].toInt()
            return (if (op == "+") a + b else a - b) * mul
        }
        Regex("""^(\d+)\*(\d+)$""").find(clean)?.let { m ->
            return m.groupValues[1].toInt() * m.groupValues[2].toInt()
        }
        Regex("""^(\d+)([+\-])(\d+)$""").find(clean)?.let { m ->
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[3].toInt()
            return if (m.groupValues[2] == "+") a + b else a - b
        }
        return clean.toIntOrNull() ?: page
    }

    private fun parseHeadersMap(rawJson: String, target: MutableMap<String, String>) {
        val t = rawJson.trim()
        if (!t.startsWith("{")) return
        runCatching {
            val obj = JSONObject(t)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                target[k] = obj.optString(k)
            }
        }
    }

    private fun decodeExtraVars(extraJson: String): Map<String, String> {
        if (extraJson.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(extraJson)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k)
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun findMatchingBrace(s: String, openIdx: Int): Int {
        if (openIdx < 0 || openIdx >= s.length || s[openIdx] != '{') return -1
        var depth = 0
        var quote = '\u0000'
        for (i in openIdx until s.length) {
            val c = s[i]
            if ((c == '"' || c == '\'') && (i == 0 || s[i - 1] != '\\')) {
                if (quote == '\u0000') quote = c else if (quote == c) quote = '\u0000'
            } else if (quote == '\u0000') {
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
        var quote = '\u0000'
        for (i in raw.length - 1 downTo 1) {
            val c = raw[i]
            if ((c == '"' || c == '\'') && raw[i - 1] != '\\') {
                if (quote == '\u0000') quote = c else if (quote == c) quote = '\u0000'
            } else if (quote == '\u0000') {
                if (c == '}') depth++
                else if (c == '{') {
                    depth--
                    if (depth == 0) {
                        var j = i - 1
                        while (j >= 0 && raw[j].isWhitespace()) j--
                        return if (j > 0 && raw[j] == ',') j else -1
                    }
                }
            }
        }
        return -1
    }
}
