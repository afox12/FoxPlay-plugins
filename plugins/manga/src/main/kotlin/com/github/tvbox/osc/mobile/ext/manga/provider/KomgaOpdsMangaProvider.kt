package com.github.tvbox.osc.mobile.ext.manga.provider

import android.util.Base64
import com.github.tvbox.osc.mobile.ext.manga.engine.LocalMangaParser
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaExploreCategory
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.Locale

/**
 * Komga REST v1 & OPDS 1.2 / OPDS-PSE（兼容 Komga、Kavita、Suwayomi-OPDS、Lanraragi、Calibre-Web）私有漫库客户端：
 * - 支持 HTTP Basic Auth（用户名 + 密码）与 `X-API-Key` 令牌鉴权
 * - 若为 Komga 服务器，直连 `/api/v1/series` 与 `/api/v1/books/{id}/pages/{n}` 实现免整包下载的逐页高清直读与无限分页
 * - 若为 OPDS 1.2 / Kavita，支持 OPDS-PSE `pse:count` 页流直读，或自动下载 CBZ/ZIP/EPUB 至本地归档缓存后极速解析
 */
object KomgaOpdsMangaProvider {

    fun authHeaders(source: MangaSourceRecord): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (source.apiKey.isNotBlank()) {
            map["X-API-Key"] = source.apiKey.trim()
        } else if (source.username.isNotBlank() || source.password.isNotBlank()) {
            val token = Base64.encodeToString(
                "${source.username}:${source.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
            map["Authorization"] = "Basic $token"
        }
        return map
    }

    private fun isOpdsExplicitUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains("/opds") || lower.endsWith(".xml") || lower.contains("/feed")
    }

    private fun cleanServerRoot(baseUrl: String): String =
        baseUrl.trim().trimEnd('/').removeSuffix("/api/v1")

    fun probeCatalogCategories(source: MangaSourceRecord): List<MangaExploreCategory> {
        val headers = authHeaders(source)
        if (!isOpdsExplicitUrl(source.baseUrl)) {
            val root = cleanServerRoot(source.baseUrl)
            val komgaLibs = runCatching {
                val raw = MangaHttp.get("$root/api/v1/libraries", headers = headers)
                val arr = JSONArray(raw)
                val cats = ArrayList<MangaExploreCategory>()
                cats += MangaExploreCategory("全部漫画", "komga:all")
                cats += MangaExploreCategory("最近更新", "komga:updated")
                cats += MangaExploreCategory("最新入库", "komga:new")
                for (i in 0 until arr.length()) {
                    val lib = arr.optJSONObject(i) ?: continue
                    val id = lib.optString("id").trim()
                    val name = lib.optString("name").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        cats += MangaExploreCategory(name, "komga:lib:$id")
                    }
                }
                cats
            }.getOrNull()
            if (!komgaLibs.isNullOrEmpty()) return komgaLibs
        }

        // Fallback to OPDS 1.2 XML feed probing
        val xml = MangaHttp.get(source.baseUrl, headers = headers)
        val doc = Jsoup.parse(xml, source.baseUrl, Parser.xmlParser())
        val cats = ArrayList<MangaExploreCategory>()
        cats += MangaExploreCategory("根目录", source.baseUrl)
        for (entry in doc.select("entry")) {
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
            val navHref = entry.select("link").firstOrNull { l ->
                val type = l.attr("type").lowercase(Locale.ROOT)
                val rel = l.attr("rel").lowercase(Locale.ROOT)
                type.contains("atom+xml") || rel.contains("subsection")
            }?.attr("href")?.trim().orEmpty()
            if (title.isNotEmpty() && navHref.isNotEmpty()) {
                cats += MangaExploreCategory(title, MangaHttp.resolveUrl(source.baseUrl, navHref))
            }
        }
        return cats.distinctBy { it.url }
    }

    fun explore(source: MangaSourceRecord, categoryUrl: String, page: Int = 1): Pair<List<MangaBook>, Boolean> {
        val headers = authHeaders(source)
        if (categoryUrl.startsWith("komga:") || (!isOpdsExplicitUrl(source.baseUrl) && categoryUrl.isBlank())) {
            val root = cleanServerRoot(source.baseUrl)
            val pageZero = (page - 1).coerceAtLeast(0)
            val size = 24
            val queryParams = when {
                categoryUrl == "komga:updated" -> "page=$pageZero&size=$size&sort=lastModified,desc"
                categoryUrl == "komga:new" -> "page=$pageZero&size=$size&sort=created,desc"
                categoryUrl.startsWith("komga:lib:") -> {
                    val libId = categoryUrl.removePrefix("komga:lib:")
                    "library_id=$libId&page=$pageZero&size=$size&sort=metadata.titleSort,asc"
                }
                else -> "page=$pageZero&size=$size&sort=metadata.titleSort,asc"
            }
            val raw = MangaHttp.get("$root/api/v1/series?$queryParams", headers = headers)
            val json = JSONObject(raw)
            val books = parseKomgaSeriesArray(json.optJSONArray("content"), root, source, headers)
            val isLast = json.optBoolean("last", books.size < size)
            return books to (!isLast && books.isNotEmpty())
        }

        if (page > 1) return emptyList<MangaBook>() to false
        val target = categoryUrl.ifBlank { source.baseUrl }
        val xml = MangaHttp.get(target, headers = headers)
        return parseOpdsEntries(xml, target, source, headers) to false
    }

    fun search(source: MangaSourceRecord, keyword: String): List<MangaBook> {
        val headers = authHeaders(source)
        val encoded = MangaHttp.urlEncode(keyword)

        if (!isOpdsExplicitUrl(source.baseUrl)) {
            val root = cleanServerRoot(source.baseUrl)
            val komgaRes = runCatching {
                val raw = MangaHttp.get("$root/api/v1/series?search=$encoded&page=0&size=40", headers = headers)
                parseKomgaSeriesArray(JSONObject(raw).optJSONArray("content"), root, source, headers)
            }.getOrNull()
            if (komgaRes != null) return komgaRes
        }

        // OPDS search
        val rootXml = MangaHttp.get(source.baseUrl, headers = headers)
        val doc = Jsoup.parse(rootXml, source.baseUrl, Parser.xmlParser())
        val searchLink = doc.select("link[rel=search]").firstOrNull()
        val searchUrl = if (searchLink != null) {
            val href = MangaHttp.resolveUrl(source.baseUrl, searchLink.attr("href"))
            val type = searchLink.attr("type")
            if (href.contains("{searchTerms}")) {
                href.replace("{searchTerms}", encoded)
            } else if (type.contains("opensearchdescription")) {
                val osdXml = MangaHttp.get(href, headers = headers)
                val osdDoc = Jsoup.parse(osdXml, href, Parser.xmlParser())
                val tpl = osdDoc.select("Url[template]").firstOrNull()?.attr("template").orEmpty()
                if (tpl.isNotEmpty()) MangaHttp.resolveUrl(href, tpl.replace("{searchTerms}", encoded))
                else "${source.baseUrl.trimEnd('/')}/search?query=$encoded"
            } else {
                val sep = if (href.contains("?")) "&" else "?"
                "${href}${sep}query=$encoded"
            }
        } else {
            "${source.baseUrl.trimEnd('/')}/search?query=$encoded"
        }

        val feedXml = MangaHttp.get(searchUrl, headers = headers)
        return parseOpdsEntries(feedXml, searchUrl, source, headers)
    }

    fun fetchChapters(source: MangaSourceRecord, book: MangaBook): Pair<MangaBook, List<MangaChapter>> {
        val headers = authHeaders(source)

        // 1. Komga Series -> Books list
        if (book.id.startsWith("komga_series_")) {
            val root = cleanServerRoot(source.baseUrl)
            val seriesId = book.id.removePrefix("komga_series_")
            val raw = MangaHttp.get("$root/api/v1/series/$seriesId/books?unpaged=true&sort=metadata.numberSort,asc", headers = headers)
            val content = JSONObject(raw).optJSONArray("content") ?: JSONArray()
            val chapters = ArrayList<MangaChapter>(content.length())
            for (i in 0 until content.length()) {
                val b = content.optJSONObject(i) ?: continue
                val bookId = b.optString("id").trim()
                if (bookId.isEmpty()) continue
                val meta = b.optJSONObject("metadata")
                val media = b.optJSONObject("media")
                val pagesCount = media?.optInt("pagesCount", 0) ?: 0
                val title = meta?.optString("title")?.takeIf { it.isNotBlank() }
                    ?: b.optString("name").ifBlank { "第 ${i + 1} 卷" }
                val label = if (pagesCount > 0) "$title (${pagesCount}P)" else title
                chapters += MangaChapter(
                    index = chapters.size,
                    id = bookId,
                    title = label,
                    url = "komga-book://$bookId::$pagesCount",
                )
            }
            if (chapters.isEmpty()) error("Komga 系列下暂无可阅读卷/话")
            return book.copy(
                totalChapters = chapters.size,
                latestChapterTitle = chapters.lastOrNull()?.title.orEmpty(),
            ) to chapters
        }

        // 2. OPDS-PSE streaming entry (`pse://<template>::<count>`)
        if (book.tocUrl.startsWith("opds-pse://")) {
            val payload = book.tocUrl.removePrefix("opds-pse://")
            val sep = payload.lastIndexOf("::")
            val count = if (sep > 0) payload.substring(sep + 2).toIntOrNull() ?: 0 else 0
            val ch = MangaChapter(
                index = 0,
                id = "pse_0",
                title = "全一卷 (${count}P)",
                url = book.tocUrl,
            )
            return book.copy(totalChapters = 1, latestChapterTitle = ch.title) to listOf(ch)
        }

        // 3. OPDS subsection navigation feed (e.g. Kavita / Komga OPDS series -> volume entries)
        if (book.localFormat == "opds_nav") {
            val xml = MangaHttp.get(book.tocUrl, headers = headers)
            val subEntries = parseOpdsEntries(xml, book.tocUrl, source, headers)
            val chapters = subEntries.mapIndexed { idx, sub ->
                MangaChapter(
                    index = idx,
                    id = sub.id,
                    title = sub.title,
                    url = sub.tocUrl.ifBlank { sub.detailUrl },
                    volumeName = sub.localFormat,
                )
            }
            if (chapters.isNotEmpty()) {
                return book.copy(
                    totalChapters = chapters.size,
                    latestChapterTitle = chapters.last().title,
                ) to chapters
            }
        }

        // 4. OPDS direct CBZ/ZIP/EPUB acquisition
        val file = ensureDownloadedArchive(source, book.id, book.detailUrl, book.localFormat)
        val parsed = LocalMangaParser.importFromFile(file, book.title)
        val chapters = MangaStore.loadCachedToc(parsed.mangaKey)
        return book.copy(
            localPath = file.absolutePath,
            totalChapters = chapters.size,
            latestChapterTitle = chapters.lastOrNull()?.title.orEmpty(),
        ) to chapters
    }

    fun fetchChapterPages(
        source: MangaSourceRecord,
        book: MangaBook,
        chapter: MangaChapter,
    ): MangaChapterPages {
        val headers = authHeaders(source)

        // 1. Komga direct page streaming
        if (chapter.url.startsWith("komga-book://")) {
            val root = cleanServerRoot(source.baseUrl)
            val payload = chapter.url.removePrefix("komga-book://")
            val parts = payload.split("::")
            val komgaBookId = parts[0]
            var pageCount = parts.getOrNull(1)?.toIntOrNull() ?: 0
            if (pageCount <= 0) {
                val pagesRaw = MangaHttp.get("$root/api/v1/books/$komgaBookId/pages", headers = headers)
                pageCount = JSONArray(pagesRaw).length()
            }
            if (pageCount <= 0) error("Komga 卷页数为 0")
            val pages = (1..pageCount).map { pageNum ->
                MangaPage(
                    index = pageNum - 1,
                    imageUrl = "$root/api/v1/books/$komgaBookId/pages/$pageNum",
                    headers = headers,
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

        // 2. OPDS-PSE page streaming (`{pageNumber}` zero-based or 1-based template)
        if (chapter.url.startsWith("opds-pse://")) {
            val payload = chapter.url.removePrefix("opds-pse://")
            val sep = payload.lastIndexOf("::")
            val tpl = payload.substring(0, sep)
            val count = payload.substring(sep + 2).toIntOrNull() ?: 0
            if (count <= 0) error("OPDS-PSE 页数为 0")
            val pages = (0 until count).map { idx ->
                val imgUrl = if (tpl.contains("{pageNumber}")) {
                    tpl.replace("{pageNumber}", idx.toString())
                } else {
                    val qSep = if (tpl.contains("?")) "&" else "?"
                    "${tpl}${qSep}page=$idx"
                }
                MangaPage(index = idx, imageUrl = imgUrl, headers = headers)
            }
            return MangaChapterPages(
                chapterIndex = chapter.index,
                title = chapter.title,
                pages = pages,
                sourceId = source.id,
                sourceName = source.name,
            )
        }

        // 3. OPDS downloaded archive (`.cbz` / `.zip` / `.epub`)
        val dlUrl = if (chapter.url.startsWith("http")) chapter.url else book.detailUrl
        val archiveFile = if (book.localPath.isNotEmpty() && File(book.localPath).isFile && !chapter.url.startsWith("http")) {
            File(book.localPath)
        } else {
            ensureDownloadedArchive(source, "${book.id}_${chapter.index}", dlUrl, chapter.volumeName.ifBlank { book.localFormat })
        }

        val proxyBook = book.copy(localPath = archiveFile.absolutePath)
        val effectiveChapter = if (chapter.url.startsWith("local-folder://")) {
            chapter
        } else {
            chapter.copy(url = "local-folder://")
        }
        return LocalMangaParser.loadLocalChapterPages(proxyBook, effectiveChapter).copy(
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun parseKomgaSeriesArray(
        arr: JSONArray?,
        root: String,
        source: MangaSourceRecord,
        headers: Map<String, String>,
    ): List<MangaBook> {
        if (arr == null) return emptyList()
        val out = ArrayList<MangaBook>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val seriesId = s.optString("id").trim()
            if (seriesId.isEmpty()) continue
            val meta = s.optJSONObject("metadata")
            val booksMeta = s.optJSONObject("booksMetadata")
            val title = meta?.optString("title")?.takeIf { it.isNotBlank() }
                ?: s.optString("name").trim()
            if (title.isEmpty()) continue

            val authorsArr = booksMeta?.optJSONArray("authors")
            val authors = ArrayList<String>()
            if (authorsArr != null) {
                for (a in 0 until minOf(authorsArr.length(), 3)) {
                    val name = authorsArr.optJSONObject(a)?.optString("name")?.trim().orEmpty()
                    if (name.isNotEmpty() && name !in authors) authors += name
                }
            }
            val genresArr = meta?.optJSONArray("genres")
            val genres = ArrayList<String>()
            if (genresArr != null) {
                for (g in 0 until genresArr.length()) {
                    val gv = genresArr.optString(g).trim()
                    if (gv.isNotEmpty()) genres += gv
                }
            }
            val statusRaw = meta?.optString("status").orEmpty()
            val status = when (statusRaw.uppercase(Locale.ROOT)) {
                "ENDED" -> "已完结"
                "ONGOING" -> "连载中"
                "HIATUS" -> "休刊"
                else -> ""
            }
            val booksCount = s.optInt("booksCount", 0)
            val summary = meta?.optString("summary")?.ifBlank { booksMeta?.optString("summary").orEmpty() }.orEmpty()

            out += MangaBook(
                id = "komga_series_$seriesId",
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = authors.joinToString(" / "),
                coverUrl = "$root/api/v1/series/$seriesId/thumbnail",
                coverHeaders = headers,
                intro = summary,
                category = genres.joinToString(" · "),
                status = status,
                totalChapters = booksCount,
                latestChapterTitle = if (booksCount > 0) "共 $booksCount 卷/话" else "",
                detailUrl = "$root/api/v1/series/$seriesId",
                tocUrl = "$root/api/v1/series/$seriesId/books",
            )
        }
        return out
    }

    private fun parseOpdsEntries(
        xml: String,
        baseUrl: String,
        source: MangaSourceRecord,
        headers: Map<String, String>,
    ): List<MangaBook> {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val out = ArrayList<MangaBook>()
        for (entry in doc.select("entry")) {
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
            if (title.isEmpty()) continue
            val links = entry.select("link")

            // 1. Check OPDS-PSE streaming link (`http://vaemendis.net/opds-pse/stream`)
            val pseLink = links.firstOrNull { l ->
                l.attr("rel").contains("opds-pse/stream", true) || l.hasAttr("pse:count")
            }
            val acqLink = links.firstOrNull { l ->
                val rel = l.attr("rel").lowercase(Locale.ROOT)
                val type = l.attr("type").lowercase(Locale.ROOT)
                val href = l.attr("href").lowercase(Locale.ROOT)
                rel.contains("acquisition") ||
                    type.contains("comicbook") ||
                    type.contains("cbz") ||
                    type.contains("zip") ||
                    type.contains("epub") ||
                    href.endsWith(".cbz") ||
                    href.endsWith(".zip")
            }
            val navLink = links.firstOrNull { l ->
                l.attr("type").contains("atom+xml", true) || l.attr("rel").contains("subsection", true)
            }

            if (pseLink == null && acqLink == null && navLink == null) continue

            val coverHref = links.firstOrNull { l ->
                val rel = l.attr("rel").lowercase(Locale.ROOT)
                val type = l.attr("type").lowercase(Locale.ROOT)
                rel.contains("image") || rel.contains("thumbnail") || type.startsWith("image/")
            }?.attr("href").orEmpty()
            val coverUrl = if (coverHref.isNotEmpty()) MangaHttp.resolveUrl(baseUrl, coverHref) else ""
            val author = entry.selectFirst("author > name")?.text()?.trim().orEmpty()
            val summaryRaw = entry.selectFirst("summary")?.text()
                ?: entry.selectFirst("content")?.text().orEmpty()
            val intro = if (summaryRaw.contains("<")) Jsoup.parse(summaryRaw).text() else summaryRaw
            val entryId = entry.selectFirst("id")?.text()?.trim().orEmpty()

            if (pseLink != null) {
                val pseHref = MangaHttp.resolveUrl(baseUrl, pseLink.attr("href"))
                val count = pseLink.attr("pse:count").toIntOrNull() ?: 0
                if (count > 0) {
                    out += MangaBook(
                        id = "pse_" + MangaHttp.md5Hex(entryId.ifEmpty { pseHref }).take(14),
                        sourceId = source.id,
                        sourceName = source.name,
                        title = title,
                        author = author,
                        coverUrl = coverUrl,
                        coverHeaders = headers,
                        intro = intro.trim(),
                        category = "OPDS-PSE · ${count}P",
                        detailUrl = pseHref,
                        tocUrl = "opds-pse://${pseHref}::${count}",
                        localFormat = "pse",
                    )
                    continue
                }
            }

            if (acqLink != null) {
                val dlUrl = MangaHttp.resolveUrl(baseUrl, acqLink.attr("href"))
                val fmt = when {
                    dlUrl.contains(".epub", true) || acqLink.attr("type").contains("epub", true) -> "epub"
                    else -> "cbz"
                }
                out += MangaBook(
                    id = "opds_" + MangaHttp.md5Hex(entryId.ifEmpty { dlUrl }).take(14),
                    sourceId = source.id,
                    sourceName = source.name,
                    title = title,
                    author = author,
                    coverUrl = coverUrl,
                    coverHeaders = headers,
                    intro = intro.trim(),
                    category = fmt.uppercase(Locale.ROOT),
                    detailUrl = dlUrl,
                    tocUrl = dlUrl,
                    localFormat = fmt,
                )
            } else if (navLink != null) {
                val subUrl = MangaHttp.resolveUrl(baseUrl, navLink.attr("href"))
                out += MangaBook(
                    id = "opds_nav_" + MangaHttp.md5Hex(entryId.ifEmpty { subUrl }).take(14),
                    sourceId = source.id,
                    sourceName = source.name,
                    title = title,
                    author = author,
                    coverUrl = coverUrl,
                    coverHeaders = headers,
                    intro = intro.trim(),
                    category = "漫库系列",
                    detailUrl = subUrl,
                    tocUrl = subUrl,
                    localFormat = "opds_nav",
                )
            }
        }
        return out
    }

    private fun ensureDownloadedArchive(
        source: MangaSourceRecord,
        cacheId: String,
        downloadUrl: String,
        formatHint: String,
    ): File {
        val ext = if (formatHint.equals("epub", true)) "epub" else "cbz"
        val safeName = "${source.id}_${MangaHttp.md5Hex(cacheId).take(14)}.$ext"
        val target = File(MangaStore.localArchivesDirectory(), safeName)
        if (!target.isFile || target.length() == 0L) {
            val bytes = MangaHttp.getBytes(downloadUrl, headers = authHeaders(source), readTimeoutMs = 60_000)
            if (bytes.isEmpty()) error("OPDS 漫画归档下载为空")
            target.writeBytes(bytes)
        }
        return target
    }
}
