package com.github.tvbox.osc.mobile.ext.novel.provider

import android.util.Base64
import com.github.tvbox.osc.mobile.ext.novel.engine.LocalBookParser
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.Locale

/**
 * OPDS 1.2 私有书库客户端（兼容 Calibre-Web、Kavita、Komga、Audiobookshelf/Booklore 等自建电子书服务器）：
 * - 支持 HTTP Basic 鉴权与自定义请求头
 * - 解析 OPDS Atom XML 导航流、OpenSearch 搜索模板与图书 Acquisition 下载链接（EPUB / TXT）
 * - 点击阅读时自动下载电子书至本地缓存并复用 LocalBookParser 渲染完整目录与正文
 */
object OpdsNovelProvider {

    private fun authHeaders(source: NovelSourceRecord): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (source.username.isNotBlank() || source.password.isNotBlank()) {
            val token = Base64.encodeToString(
                "${source.username}:${source.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
            map["Authorization"] = "Basic $token"
        }
        return map
    }

    fun probeCatalogCategories(source: NovelSourceRecord): List<ExploreCategory> {
        val xml = NovelHttp.get(source.baseUrl, headers = authHeaders(source))
        val doc = Jsoup.parse(xml, source.baseUrl, Parser.xmlParser())
        val categories = ArrayList<ExploreCategory>()
        categories += ExploreCategory("根目录", source.baseUrl)
        for (entry in doc.select("entry")) {
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
            val navLink = entry.select("link").firstOrNull { link ->
                val type = link.attr("type").lowercase(Locale.ROOT)
                val rel = link.attr("rel").lowercase(Locale.ROOT)
                type.contains("atom+xml") || rel.contains("subsection")
            }?.attr("href")?.trim().orEmpty()
            if (title.isNotEmpty() && navLink.isNotEmpty()) {
                categories += ExploreCategory(title, NovelHttp.resolveUrl(source.baseUrl, navLink))
            }
        }
        return categories.distinctBy { it.url }
    }

    fun explore(source: NovelSourceRecord, feedUrl: String): List<NovelBook> {
        val target = feedUrl.ifBlank { source.baseUrl }
        val xml = NovelHttp.get(target, headers = authHeaders(source))
        return parseOpdsFeedEntries(xml, target, source)
    }

    fun search(source: NovelSourceRecord, keyword: String): List<NovelBook> {
        val headers = authHeaders(source)
        val rootXml = NovelHttp.get(source.baseUrl, headers = headers)
        val doc = Jsoup.parse(rootXml, source.baseUrl, Parser.xmlParser())
        val searchLink = doc.select("link[rel=search]").firstOrNull()
        val encoded = NovelHttp.urlEncode(keyword)

        val searchUrl = if (searchLink != null) {
            val href = NovelHttp.resolveUrl(source.baseUrl, searchLink.attr("href"))
            val type = searchLink.attr("type")
            if (href.contains("{searchTerms}")) {
                href.replace("{searchTerms}", encoded)
            } else if (type.contains("opensearchdescription")) {
                val osdXml = NovelHttp.get(href, headers = headers)
                val osdDoc = Jsoup.parse(osdXml, href, Parser.xmlParser())
                val template = osdDoc.select("Url[template]").firstOrNull {
                    it.attr("type").contains("atom") || it.attr("template").contains("{searchTerms}")
                }?.attr("template").orEmpty()
                if (template.isNotEmpty()) {
                    NovelHttp.resolveUrl(href, template.replace("{searchTerms}", encoded))
                } else {
                    "${source.baseUrl.trimEnd('/')}/search?query=$encoded"
                }
            } else {
                val sep = if (href.contains("?")) "&" else "?"
                "${href}${sep}query=$encoded"
            }
        } else {
            "${source.baseUrl.trimEnd('/')}/search?query=$encoded"
        }

        val feedXml = NovelHttp.get(searchUrl, headers = headers)
        return parseOpdsFeedEntries(feedXml, searchUrl, source)
    }

    private fun parseOpdsFeedEntries(xml: String, baseUrl: String, source: NovelSourceRecord): List<NovelBook> {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val books = ArrayList<NovelBook>()
        for (entry in doc.select("entry")) {
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
            if (title.isEmpty()) continue

            val links = entry.select("link")
            val acquisitionLink = links.firstOrNull { l ->
                val rel = l.attr("rel").lowercase(Locale.ROOT)
                val type = l.attr("type").lowercase(Locale.ROOT)
                (rel.contains("acquisition") || type.contains("epub") || type.contains("text/plain")) &&
                    (type.contains("epub") || type.contains("text/plain") || l.attr("href").endsWith(".epub", true) || l.attr("href").endsWith(".txt", true))
            } ?: continue

            val downloadUrl = NovelHttp.resolveUrl(baseUrl, acquisitionLink.attr("href"))
            val format = if (acquisitionLink.attr("type").contains("epub", true) || downloadUrl.contains("epub", true)) "epub" else "txt"
            val coverHref = links.firstOrNull { l ->
                val rel = l.attr("rel").lowercase(Locale.ROOT)
                val type = l.attr("type").lowercase(Locale.ROOT)
                rel.contains("image") || rel.contains("thumbnail") || type.startsWith("image/")
            }?.attr("href").orEmpty()
            val coverUrl = if (coverHref.isNotEmpty()) NovelHttp.resolveUrl(baseUrl, coverHref) else ""
            val author = entry.selectFirst("author > name")?.text()?.trim().orEmpty()
            val summaryRaw = entry.selectFirst("summary")?.text()
                ?: entry.selectFirst("content")?.text().orEmpty()
            val intro = if (summaryRaw.contains("<")) Jsoup.parse(summaryRaw).text() else summaryRaw
            val category = entry.select("category").mapNotNull {
                it.attr("label").ifEmpty { it.attr("term") }.takeIf { s -> s.isNotBlank() }
            }.joinToString(" · ")

            val entryId = entry.selectFirst("id")?.text()?.trim().orEmpty()
            val bookId = "opds_" + NovelHttp.md5Hex(entryId.ifEmpty { downloadUrl }).take(14)

            books += NovelBook(
                id = bookId,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = author,
                coverUrl = coverUrl,
                intro = intro.trim(),
                category = "${format.uppercase(Locale.ROOT)}${if (category.isNotEmpty()) " · $category" else ""}",
                status = "OPDS 藏书",
                detailUrl = downloadUrl,
                tocUrl = downloadUrl,
                localFormat = format,
            )
        }
        return books
    }

    private fun ensureDownloadedBookFile(source: NovelSourceRecord, book: NovelBook): File {
        if (book.localPath.isNotEmpty()) {
            val f = File(book.localPath)
            if (f.isFile && f.length() > 0L) return f
        }
        val ext = if (book.localFormat.equals("txt", true)) "txt" else "epub"
        val target = File(NovelStore.localBooksDirectory(), "${book.sourceId}_${book.id}.$ext")
        if (!target.isFile || target.length() == 0L) {
            val bytes = NovelHttp.getBytes(book.detailUrl, headers = authHeaders(source), readTimeoutMs = 45_000)
            if (bytes.isEmpty()) error("OPDS 电子书下载内容为空")
            target.writeBytes(bytes)
        }
        return target
    }

    fun fetchChapters(source: NovelSourceRecord, book: NovelBook): List<NovelChapter> {
        NovelStore.loadCachedToc(book.bookKey).takeIf { it.isNotEmpty() }?.let { return it }
        val file = ensureDownloadedBookFile(source, book)
        val parsed = LocalBookParser.importFromFile(file, book.title)
        val chapters = NovelStore.loadCachedToc(parsed.bookKey)
        NovelStore.saveCachedToc(book.bookKey, chapters)
        return chapters
    }

    fun fetchChapterContent(
        source: NovelSourceRecord,
        book: NovelBook,
        chapter: NovelChapter,
        autoPurifyAds: Boolean,
        replaceRules: List<ReplaceRule>,
    ): NovelChapterContent {
        val file = ensureDownloadedBookFile(source, book)
        val localProxy = book.copy(
            localPath = file.absolutePath,
            localFormat = if (file.extension.equals("txt", true)) "txt" else "epub",
        )
        return LocalBookParser.loadLocalChapterContent(
            book = localProxy,
            chapter = chapter,
            autoPurifyAds = autoPurifyAds,
            replaceRules = replaceRules,
        ).copy(
            sourceId = source.id,
            sourceName = source.name,
        )
    }
}
