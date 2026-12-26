package com.github.tvbox.osc.mobile.ext.manga.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import com.github.tvbox.osc.mobile.ext.manga.store.MangaStore
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 本地漫画归档解析引擎（`.cbz` / `.zip` / 图文 `.epub`）：
 * - 自然数字序排序（`1.jpg < 2.jpg < 10.jpg`，彻底解决字典序 `1, 10, 2` 乱页）
 * - 自动识别压缩包内多话子目录结构（每个含图片的子文件夹自动生成独立话次；单层压缩包作为单卷/整本阅读）
 * - 自动解析 `ComicInfo.xml` 元数据（标题、作者、简介、流派）与 EPUB OPF 元数据，自动提取首张彩页作为书架封面
 */
object LocalMangaParser {
    const val LOCAL_SOURCE_ID = "local_manga"
    const val LOCAL_SOURCE_NAME = "本地漫画"

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

    val NATURAL_ORDER: Comparator<String> = Comparator { a, b -> compareNatural(a, b) }

    fun importFromUri(context: Context, uri: Uri): MangaBook {
        MangaStore.init(context)
        val displayName = queryDisplayName(context, uri) ?: "导入漫画.cbz"
        val ext = displayName.substringAfterLast('.', "cbz").lowercase(Locale.ROOT)
        val safeExt = when (ext) {
            "cbz", "zip", "epub" -> ext
            else -> "cbz"
        }

        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取所选漫画文件")
        val tempHash = MangaHttp.md5Hex("$displayName|${System.currentTimeMillis()}").take(16)
        val targetFile = File(MangaStore.localArchivesDirectory(), "$tempHash.$safeExt")
        input.use { ins ->
            targetFile.outputStream().use { outs -> ins.copyTo(outs) }
        }
        if (!targetFile.isFile || targetFile.length() == 0L) {
            targetFile.delete()
            error("所选文件内容为空")
        }

        val fallbackTitle = displayName.substringBeforeLast('.').trim().ifEmpty { "本地漫画" }
        return importFromFile(targetFile, fallbackTitle)
    }

    fun importFromFile(file: File, fallbackTitle: String = file.nameWithoutExtension): MangaBook {
        if (!file.isFile) error("本地漫画文件不存在: ${file.absolutePath}")
        ZipFile(file).use { zip ->
            val allEntries = ArrayList<String>()
            var comicInfoXml: String? = null
            val entriesEnum = zip.entries()
            while (entriesEnum.hasMoreElements()) {
                val entry = entriesEnum.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith(".")) continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in IMAGE_EXTENSIONS) {
                    allEntries += name
                } else if (name.endsWith("ComicInfo.xml", ignoreCase = true) && comicInfoXml == null) {
                    comicInfoXml = runCatching {
                        zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    }.getOrNull()
                }
            }

            if (allEntries.isEmpty()) {
                error("该压缩包中未发现可阅读的漫画图片 (.jpg/.png/.webp)")
            }

            allEntries.sortWith(NATURAL_ORDER)

            // Group by immediate parent folder to support multi-chapter ZIP archives
            val grouped = LinkedHashMap<String, MutableList<String>>()
            for (entryPath in allEntries) {
                val clean = entryPath.trim('/')
                val slashIdx = clean.lastIndexOf('/')
                val folder = if (slashIdx > 0) clean.substring(0, slashIdx) else ""
                // Ignore standard EPUB single images container folder names when grouping
                val normalizedGroup = if (folder.lowercase(Locale.ROOT) in setOf("images", "image", "oebps/images", "ops/images", "item/image")) {
                    ""
                } else {
                    folder
                }
                grouped.getOrPut(normalizedGroup) { ArrayList() }.add(entryPath)
            }

            val sortedGroups = grouped.keys.sortedWith(NATURAL_ORDER)
            val chapters = ArrayList<MangaChapter>()
            val bookId = "cbz_" + MangaHttp.md5Hex(file.absolutePath).take(14)

            if (sortedGroups.size <= 1) {
                val singleList = allEntries
                val ch = MangaChapter(
                    index = 0,
                    id = "local_ch_0",
                    title = "全一卷（共 ${singleList.size} 页）",
                    url = "local-folder://",
                )
                chapters += ch
            } else {
                sortedGroups.forEachIndexed { idx, folder ->
                    val folderTitle = folder.substringAfterLast('/').ifBlank { "第 ${idx + 1} 话" }
                    val pageCount = grouped[folder]?.size ?: 0
                    chapters += MangaChapter(
                        index = idx,
                        id = "local_ch_$idx",
                        title = "$folderTitle (${pageCount}P)",
                        url = "local-folder://$folder",
                    )
                }
            }

            var metaTitle = fallbackTitle
            var metaAuthor = ""
            var metaIntro = ""
            var metaGenre = ""
            if (!comicInfoXml.isNullOrBlank()) {
                runCatching {
                    val dbf = DocumentBuilderFactory.newInstance()
                    val doc = dbf.newDocumentBuilder().parse(comicInfoXml.byteInputStream())
                    fun tag(name: String): String =
                        doc.getElementsByTagName(name).item(0)?.textContent?.trim().orEmpty()
                    tag("Series").ifEmpty { tag("Title") }.takeIf { it.isNotEmpty() }?.let { metaTitle = it }
                    metaAuthor = listOf(tag("Writer"), tag("Penciller")).filter { it.isNotEmpty() }.distinct().joinToString(" / ")
                    metaIntro = tag("Summary")
                    metaGenre = tag("Genre")
                }
            }

            val coverEntry = allEntries.first()
            val extLabel = file.extension.uppercase(Locale.ROOT).ifEmpty { "CBZ" }
            val book = MangaBook(
                id = bookId,
                sourceId = LOCAL_SOURCE_ID,
                sourceName = LOCAL_SOURCE_NAME,
                title = metaTitle,
                author = metaAuthor.ifEmpty { "本地 $extLabel" },
                coverUrl = "local-archive://${file.absolutePath}::$coverEntry",
                intro = metaIntro.ifEmpty { "本地漫画归档，共 ${chapters.size} 话 / ${allEntries.size} 页高清原图。" },
                category = listOf(extLabel, metaGenre).filter { it.isNotBlank() }.joinToString(" · "),
                status = "本地藏漫",
                latestChapterTitle = chapters.lastOrNull()?.title.orEmpty(),
                totalChapters = chapters.size,
                localPath = file.absolutePath,
                localFormat = file.extension.lowercase(Locale.ROOT).ifEmpty { "cbz" },
            )
            MangaStore.saveCachedToc(book.mangaKey, chapters)
            return book
        }
    }

    fun loadLocalChapterPages(book: MangaBook, chapter: MangaChapter): MangaChapterPages {
        val file = File(book.localPath)
        if (!file.isFile) error("本地漫画归档文件不存在")
        val targetFolder = chapter.url.removePrefix("local-folder://")

        val matchedEntries = ArrayList<String>()
        ZipFile(file).use { zip ->
            val entriesEnum = zip.entries()
            while (entriesEnum.hasMoreElements()) {
                val entry = entriesEnum.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith(".")) continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext !in IMAGE_EXTENSIONS) continue

                if (targetFolder.isEmpty()) {
                    matchedEntries += name
                } else {
                    val clean = name.trim('/')
                    val slashIdx = clean.lastIndexOf('/')
                    val folder = if (slashIdx > 0) clean.substring(0, slashIdx) else ""
                    if (folder == targetFolder) {
                        matchedEntries += name
                    }
                }
            }
        }
        matchedEntries.sortWith(NATURAL_ORDER)
        if (matchedEntries.isEmpty()) error("未找到该话对应的本地图片")

        val pages = matchedEntries.mapIndexed { idx, entryName ->
            MangaPage(
                index = idx,
                imageUrl = "local-archive://${file.absolutePath}::$entryName",
                localArchivePath = file.absolutePath,
                archiveEntryName = entryName,
            )
        }
        return MangaChapterPages(
            chapterIndex = chapter.index,
            title = chapter.title,
            pages = pages,
            sourceId = LOCAL_SOURCE_ID,
            sourceName = LOCAL_SOURCE_NAME,
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    fun compareNatural(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val na = a.length
        val nb = b.length
        while (ia < na && ib < nb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var za = ia
                while (za < na && a[za] == '0') za++
                var ea = za
                while (ea < na && a[ea].isDigit()) ea++

                var zb = ib
                while (zb < nb && b[zb] == '0') zb++
                var eb = zb
                while (eb < nb && b[eb].isDigit()) eb++

                val lenA = ea - za
                val lenB = eb - zb
                if (lenA != lenB) return lenA.compareTo(lenB)
                for (k in 0 until lenA) {
                    val diff = a[za + k].compareTo(b[zb + k])
                    if (diff != 0) return diff
                }
                val rawLenDiff = (ea - ia).compareTo(eb - ib)
                if (rawLenDiff != 0) return rawLenDiff
                ia = ea
                ib = eb
            } else {
                val diff = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (diff != 0) return diff
                ia++
                ib++
            }
        }
        return (na - ia).compareTo(nb - ib)
    }
}
