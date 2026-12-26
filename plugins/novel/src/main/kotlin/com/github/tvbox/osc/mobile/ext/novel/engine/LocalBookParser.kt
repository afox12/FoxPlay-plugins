package com.github.tvbox.osc.mobile.ext.novel.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import org.jsoup.Jsoup
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 本地电子书导入与解析引擎：
 * - 支持 `.txt`（自动探测 UTF-8 / UTF-16 / GB18030 / GBK / Big5 编码 + 多层级中英文智能分章 + 无章节散文定长分段兜底）
 * - 支持 `.epub`（纯标准库 ZipFile + XML DOM 解析 META-INF/container.xml -> OPF 书名/作者/简介/封面/spine -> NCX/EPUB3 Nav 目录 -> XHTML 干净段落提取）
 */
object LocalBookParser {
    const val LOCAL_SOURCE_ID = "local_books"
    const val LOCAL_SOURCE_NAME = "本地导入"

    private val CHAPTER_HEADING_REGEX = Regex(
        """^\s*(?:正文\s*)?(?:第\s*[零〇一二两三四五六七八九十百千万0-9]{1,9}\s*[章节回卷集部篇话](?:\s*$|[\s:：、._\-【（(][^\r\n]{0,36})|(?:序章|楔子|引子|前言|序言|番外|后记|尾声|终章)(?:\s*$|[\s:：、._\-][^\r\n]{0,36})|[Cc]hapter\s+\d+(?:\s*$|[\s:：._\-][^\r\n]{0,36})|[0-9]{1,4}[、.\s][^\d\s][^\r\n]{1,34})\s*$""",
    )
    private const val FALLBACK_CHUNK_CHARS = 4200

    fun importFromUri(context: Context, uri: Uri): NovelBook {
        NovelStore.init(context)
        val displayName = queryDisplayName(context, uri) ?: "导入书籍.txt"
        val ext = displayName.substringAfterLast('.', "txt").lowercase(Locale.ROOT)
        val safeExt = if (ext == "epub") "epub" else "txt"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("无法读取所选文件")
        if (bytes.isEmpty()) error("所选文件内容为空")

        val hash = NovelHttp.md5Hex(displayName + "|" + bytes.size + "|" + bytes.take(512).toByteArray().contentHashCode()).take(16)
        val targetFile = File(NovelStore.localBooksDirectory(), "$hash.$safeExt")
        targetFile.writeBytes(bytes)

        val fallbackTitle = displayName.substringBeforeLast('.').trim().ifEmpty { "本地书籍" }
        return importFromFile(targetFile, fallbackTitle)
    }

    fun importFromFile(file: File, fallbackTitle: String = file.nameWithoutExtension): NovelBook {
        if (!file.isFile) error("文件不存在: ${file.absolutePath}")
        val isEpub = file.extension.equals("epub", ignoreCase = true) || isZipArchive(file)
        return if (isEpub) {
            parseEpubBook(file, fallbackTitle)
        } else {
            parseTxtBook(file, fallbackTitle)
        }
    }

    // ---------------------------------------------------------------- TXT Parsing

    fun parseTxtBook(file: File, fallbackTitle: String = file.nameWithoutExtension): NovelBook {
        val rawBytes = file.readBytes()
        val charset = NovelHttp.detectCharset(rawBytes)
        val fullText = NovelHttp.decodeBytes(rawBytes, charset)
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val chapters = splitTxtChapters(fullText).first
        val bookId = "txt_" + NovelHttp.md5Hex(file.absolutePath).take(14)

        val authorMatch = Regex("""(?m)^\s*作者[:：\s]+([^\r\n]{1,24})\s*$""").find(fullText.take(1500))
        val author = authorMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val intro = fullText.take(600)
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("作者") && it != fallbackTitle }
            .take(4)
            .joinToString("\n")

        val book = NovelBook(
            id = bookId,
            sourceId = LOCAL_SOURCE_ID,
            sourceName = LOCAL_SOURCE_NAME,
            title = fallbackTitle.replace(Regex("""^《|》$"""), ""),
            author = author.ifEmpty { "本地 TXT" },
            intro = intro,
            category = "TXT · ${charset.name()}",
            status = "本地全本",
            wordCount = formatWordCount(fullText.length),
            latestChapterTitle = chapters.lastOrNull()?.title.orEmpty(),
            totalChapters = chapters.size,
            localPath = file.absolutePath,
            localFormat = "txt",
        )
        NovelStore.saveCachedToc(book.bookKey, chapters)
        return book
    }

    /**
     * 将 TXT 全文按章节标题切分为目录 + 各章字符区间；若无明显章节标题则按自然段定长切分
     */
    fun splitTxtChapters(rawText: String): Pair<List<NovelChapter>, List<String>> {
        val text = rawText.replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')

        data class Marker(val title: String, val lineIndex: Int)
        val markers = ArrayList<Marker>()

        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.length in 2..46 && CHAPTER_HEADING_REGEX.matches(line)) {
                markers += Marker(line, i)
            }
        }

        val chapterBodies = ArrayList<String>()
        val chapters = ArrayList<NovelChapter>()

        if (markers.size >= 2) {
            // Optional prologue before first chapter heading
            if (markers.first().lineIndex > 0) {
                val preface = lines.subList(0, markers.first().lineIndex).joinToString("\n").trim()
                if (preface.length >= 80) {
                    val idx = chapters.size
                    chapters += NovelChapter(index = idx, id = "ch_$idx", title = "序言 / 简介", url = "local://txt/$idx")
                    chapterBodies += preface
                }
            }
            for (mIdx in markers.indices) {
                val startLine = markers[mIdx].lineIndex + 1
                val endLine = if (mIdx + 1 < markers.size) markers[mIdx + 1].lineIndex else lines.size
                val body = if (startLine < endLine) lines.subList(startLine, endLine).joinToString("\n").trim() else ""
                val idx = chapters.size
                chapters += NovelChapter(
                    index = idx,
                    id = "ch_$idx",
                    title = markers[mIdx].title,
                    url = "local://txt/$idx",
                    wordCount = body.length,
                )
                chapterBodies += body
            }
        } else {
            // Unchaptered text: split cleanly along paragraph boundaries every ~4200 chars
            val sb = StringBuilder()
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                sb.append(trimmed).append('\n')
                if (sb.length >= FALLBACK_CHUNK_CHARS) {
                    val idx = chapters.size
                    val previewTitle = sb.lineSequence().firstOrNull()?.take(16)?.trim().orEmpty()
                    chapters += NovelChapter(
                        index = idx,
                        id = "ch_$idx",
                        title = "第 ${idx + 1} 节" + if (previewTitle.isNotEmpty()) " · $previewTitle" else "",
                        url = "local://txt/$idx",
                        wordCount = sb.length,
                    )
                    chapterBodies += sb.toString()
                    sb.setLength(0)
                }
            }
            if (sb.isNotEmpty() || chapters.isEmpty()) {
                val idx = chapters.size
                chapters += NovelChapter(
                    index = idx,
                    id = "ch_$idx",
                    title = if (chapters.isEmpty()) "全文阅读" else "第 ${idx + 1} 节",
                    url = "local://txt/$idx",
                    wordCount = sb.length,
                )
                chapterBodies += sb.toString()
            }
        }
        return chapters to chapterBodies
    }

    // ---------------------------------------------------------------- EPUB Parsing

    fun parseEpubBook(file: File, fallbackTitle: String = file.nameWithoutExtension): NovelBook {
        ZipFile(file).use { zip ->
            val opfPath = resolveEpubOpfPath(zip)
                ?: error("无效的 EPUB 文件：缺少 META-INF/container.xml 或 .opf 清单")
            val opfEntry = zip.getEntry(opfPath) ?: error("EPUB 缺少 OPF 文件: $opfPath")
            val opfBaseDir = opfPath.substringBeforeLast('/', "")

            val dbf = safeXmlFactory()
            val opfDoc = zip.getInputStream(opfEntry).use { dbf.newDocumentBuilder().parse(it) }

            val title = firstTagText(opfDoc, "dc:title", "title").ifBlank { fallbackTitle }
            val author = firstTagText(opfDoc, "dc:creator", "creator").ifBlank { "EPUB 电子书" }
            val descriptionRaw = firstTagText(opfDoc, "dc:description", "description")
            val intro = if (descriptionRaw.contains("<")) Jsoup.parse(descriptionRaw).text() else descriptionRaw

            // Manifest: id -> (href, media-type, properties)
            data class ManifestItem(val id: String, val href: String, val mediaType: String, val properties: String)
            val manifest = LinkedHashMap<String, ManifestItem>()
            val itemNodes = opfDoc.getElementsByTagName("*")
            var metaCoverId = ""
            for (i in 0 until itemNodes.length) {
                val el = itemNodes.item(i) as? org.w3c.dom.Element ?: continue
                val localName = el.tagName.substringAfter(':')
                if (localName == "item") {
                    val id = el.getAttribute("id")
                    val href = decodePercentPath(el.getAttribute("href"))
                    val mt = el.getAttribute("media-type")
                    val props = el.getAttribute("properties")
                    if (id.isNotEmpty() && href.isNotEmpty()) {
                        manifest[id] = ManifestItem(id, resolveZipPath(opfBaseDir, href), mt, props)
                    }
                } else if (localName == "meta" && el.getAttribute("name").equals("cover", ignoreCase = true)) {
                    metaCoverId = el.getAttribute("content")
                }
            }

            // Extract cover image if present
            val coverItem = manifest.values.firstOrNull { it.properties.contains("cover-image") }
                ?: manifest[metaCoverId]?.takeIf { it.mediaType.startsWith("image/") }
                ?: manifest.values.firstOrNull {
                    it.mediaType.startsWith("image/") && it.href.contains("cover", ignoreCase = true)
                }
            var coverUri = ""
            if (coverItem != null) {
                runCatching {
                    val coverEntry = zip.getEntry(coverItem.href)
                    if (coverEntry != null && file.parentFile != null) {
                        val ext = coverItem.href.substringAfterLast('.', "jpg").take(4)
                        val outCover = File(file.parentFile, "${file.nameWithoutExtension}_cover.$ext")
                        zip.getInputStream(coverEntry).use { input ->
                            outCover.outputStream().use { output -> input.copyTo(output) }
                        }
                        coverUri = outCover.toURI().toString()
                    }
                }
            }

            // Parse TOC map (zipEntryPath -> human chapter title) from NCX or EPUB3 nav
            val tocTitleByHref = LinkedHashMap<String, String>()
            val navItem = manifest.values.firstOrNull { it.properties.split(' ').contains("nav") }
            val ncxItem = manifest.values.firstOrNull {
                it.mediaType.contains("dtbncx") || it.href.endsWith(".ncx", ignoreCase = true)
            }
            if (navItem != null) {
                zip.getEntry(navItem.href)?.let { entry ->
                    val navDir = navItem.href.substringBeforeLast('/', "")
                    val navHtml = zip.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
                    val navDoc = Jsoup.parse(navHtml)
                    for (a in navDoc.select("nav a[href], ol a[href]")) {
                        val rawHref = decodePercentPath(a.attr("href")).substringBefore('#')
                        val label = a.text().trim()
                        if (rawHref.isNotEmpty() && label.isNotEmpty()) {
                            tocTitleByHref.putIfAbsent(resolveZipPath(navDir, rawHref), label)
                        }
                    }
                }
            }
            if (tocTitleByHref.isEmpty() && ncxItem != null) {
                zip.getEntry(ncxItem.href)?.let { entry ->
                    val ncxDir = ncxItem.href.substringBeforeLast('/', "")
                    val ncxXml = zip.getInputStream(entry).use { String(it.readBytes(), Charsets.UTF_8) }
                    val ncxDoc = Jsoup.parse(ncxXml, "", org.jsoup.parser.Parser.xmlParser())
                    for (np in ncxDoc.select("navPoint")) {
                        val label = np.selectFirst("navLabel > text")?.text()?.trim().orEmpty()
                        val src = decodePercentPath(np.selectFirst("content")?.attr("src").orEmpty()).substringBefore('#')
                        if (src.isNotEmpty() && label.isNotEmpty()) {
                            tocTitleByHref.putIfAbsent(resolveZipPath(ncxDir, src), label)
                        }
                    }
                }
            }

            // Build ordered chapters from Spine
            val chapters = ArrayList<NovelChapter>()
            for (i in 0 until itemNodes.length) {
                val el = itemNodes.item(i) as? org.w3c.dom.Element ?: continue
                if (el.tagName.substringAfter(':') != "itemref") continue
                if (el.getAttribute("linear").equals("no", ignoreCase = true)) continue
                val idref = el.getAttribute("idref")
                val item = manifest[idref] ?: continue
                if (!item.mediaType.contains("html") && !item.href.endsWith(".xhtml", true) && !item.href.endsWith(".html", true)) {
                    continue
                }
                val entry = zip.getEntry(item.href) ?: continue
                val chapterTitle = tocTitleByHref[item.href] ?: runCatching {
                    val snippet = zip.getInputStream(entry).use { NovelHttp.decodeBytes(it.readBytes()) }
                    val doc = Jsoup.parse(snippet)
                    doc.selectFirst("h1, h2, h3, title")?.text()?.trim().orEmpty()
                }.getOrDefault("").ifEmpty { "第 ${chapters.size + 1} 章" }

                val idx = chapters.size
                chapters += NovelChapter(
                    index = idx,
                    id = "epub_$idx",
                    title = chapterTitle,
                    url = "epub://${item.href}",
                )
            }

            if (chapters.isEmpty()) error("EPUB 中未找到可阅读的 XHTML 章节")

            val bookId = "epub_" + NovelHttp.md5Hex(file.absolutePath).take(14)
            val book = NovelBook(
                id = bookId,
                sourceId = LOCAL_SOURCE_ID,
                sourceName = LOCAL_SOURCE_NAME,
                title = title,
                author = author,
                coverUrl = coverUri,
                intro = intro,
                category = "EPUB 电子书",
                status = "本地全本",
                wordCount = "${chapters.size} 节",
                latestChapterTitle = chapters.last().title,
                totalChapters = chapters.size,
                localPath = file.absolutePath,
                localFormat = "epub",
            )
            NovelStore.saveCachedToc(book.bookKey, chapters)
            return book
        }
    }

    // ---------------------------------------------------------------- Local TOC & Chapter Reading

    fun loadLocalChapters(book: NovelBook): List<NovelChapter> {
        NovelStore.loadCachedToc(book.bookKey).takeIf { it.isNotEmpty() }?.let { return it }
        val file = File(book.localPath)
        if (!file.isFile) error("本地书籍文件不存在，请重新导入")
        val reparsed = importFromFile(file, book.title)
        return NovelStore.loadCachedToc(reparsed.bookKey)
    }

    fun loadLocalChapterContent(
        book: NovelBook,
        chapter: NovelChapter,
        autoPurifyAds: Boolean = false,
        replaceRules: List<ReplaceRule> = emptyList(),
    ): NovelChapterContent {
        val file = File(book.localPath)
        if (!file.isFile) error("本地书籍文件已被移除: ${book.localPath}")

        val rawContent = if (book.localFormat.equals("epub", ignoreCase = true) || chapter.url.startsWith("epub://")) {
            val entryPath = chapter.url.removePrefix("epub://")
            ZipFile(file).use { zip ->
                val entry = zip.getEntry(entryPath)
                    ?: zip.entries().asSequence().firstOrNull { it.name.endsWith(entryPath) }
                    ?: error("EPUB 章节条目不存在: $entryPath")
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                NovelHttp.decodeBytes(bytes)
            }
        } else {
            val bytes = file.readBytes()
            val decoded = NovelHttp.decodeBytes(bytes)
            val (_, bodies) = splitTxtChapters(decoded)
            bodies.getOrElse(chapter.index) { "" }
        }

        val paragraphs = TextPurifier.normalizeToParagraphs(
            rawContent = rawContent,
            chapterTitle = chapter.title,
            autoPurifyAds = autoPurifyAds,
            replaceRules = replaceRules,
        ).ifEmpty { listOf("（本章无正文内容）") }

        return NovelChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
            sourceId = LOCAL_SOURCE_ID,
            sourceName = LOCAL_SOURCE_NAME,
        )
    }

    // ---------------------------------------------------------------- Helpers

    private fun resolveEpubOpfPath(zip: ZipFile): String? {
        val containerEntry = zip.getEntry("META-INF/container.xml")
        if (containerEntry != null) {
            val xml = zip.getInputStream(containerEntry).use { String(it.readBytes(), Charsets.UTF_8) }
            val m = Regex("""full-path\s*=\s*["']([^"']+\.opf)["']""", RegexOption.IGNORE_CASE).find(xml)
            if (m != null) return decodePercentPath(m.groupValues[1])
        }
        return zip.entries().asSequence().firstOrNull { it.name.endsWith(".opf", ignoreCase = true) }?.name
    }

    private fun resolveZipPath(baseDir: String, relativeHref: String): String {
        val href = relativeHref.trim().removePrefix("/")
        val combined = if (baseDir.isEmpty()) href else "$baseDir/$href"
        val segments = ArrayList<String>()
        for (seg in combined.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments += seg
            }
        }
        return segments.joinToString("/")
    }

    private fun decodePercentPath(path: String): String =
        runCatching { java.net.URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)

    private fun isZipArchive(file: File): Boolean {
        if (file.length() < 4) return false
        return runCatching {
            file.inputStream().use { s ->
                s.read() == 0x50 && s.read() == 0x4B
            }
        }.getOrDefault(false)
    }

    private fun safeXmlFactory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }

    private fun firstTagText(doc: org.w3c.dom.Document, vararg tagNames: String): String {
        val all = doc.getElementsByTagName("*")
        for (wanted in tagNames) {
            for (i in 0 until all.length) {
                val el = all.item(i) as? org.w3c.dom.Element ?: continue
                if (el.tagName.equals(wanted, ignoreCase = true) ||
                    el.tagName.substringAfter(':').equals(wanted, ignoreCase = true)
                ) {
                    val t = el.textContent?.trim().orEmpty()
                    if (t.isNotEmpty()) return t
                }
            }
        }
        return ""
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun formatWordCount(chars: Int): String = when {
        chars >= 10_000 -> String.format(Locale.US, "%.1f 万字", chars / 10_000.0)
        else -> "$chars 字"
    }
}
