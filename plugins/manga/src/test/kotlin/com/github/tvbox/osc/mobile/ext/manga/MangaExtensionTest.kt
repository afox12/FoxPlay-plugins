package com.github.tvbox.osc.mobile.ext.manga

import com.github.tvbox.osc.mobile.ext.manga.engine.LegadoMangaSourceEngine
import com.github.tvbox.osc.mobile.ext.manga.engine.LocalMangaParser
import com.github.tvbox.osc.mobile.ext.manga.engine.MangaRuleEvaluator
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaCanvasBg
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReadMode
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReaderConfig
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MangaExtensionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mangaHttp_detectsUtf8AndGbkAndPreservesLegadoOptions() {
        val sample = "第一话 异人之下·罗天大醮"
        val utf8Bytes = sample.toByteArray(Charsets.UTF_8)
        val gbkCharset = Charset.forName("GB18030")
        val gbkBytes = sample.toByteArray(gbkCharset)

        assertEquals("UTF-8", MangaHttp.detectCharset(utf8Bytes).name())
        assertEquals(sample, MangaHttp.decodeBytes(utf8Bytes))

        val detectedGbk = MangaHttp.detectCharset(gbkBytes)
        assertTrue(detectedGbk.name().contains("GB", ignoreCase = true))
        assertEquals(sample, MangaHttp.decodeBytes(gbkBytes, detectedGbk))

        val resolved = MangaHttp.resolveUrl(
            "https://www.example-manga.com/comic/123/",
            """/chapter/1.html,{"headers":{"Referer":"https://www.example-manga.com"}}""",
        )
        assertEquals(
            """https://www.example-manga.com/chapter/1.html,{"headers":{"Referer":"https://www.example-manga.com"}}""",
            resolved,
        )
    }

    @Test
    fun mangaRuleEvaluator_extractsAmpImgLazyImgAndJsonImagesFilteringJunk() {
        val html = """
            <html><body>
              <div class="reader">
                <amp-img src="https://cdn.example.com/ch1/001.webp" width="800" height="1200">
                  <amp-img placeholder src="https://cdn.example.com/default_cover.png"></amp-img>
                </amp-img>
                <img data-original="https://cdn.example.com/ch1/002.jpg" src="/loading.gif" />
                <img data-url="https://cdn.example.com/ch1/003.png" />
                <img src="https://cdn.example.com/logo.png" />
              </div>
            </body></html>
        """.trimIndent()

        val extracted = MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(html, "https://www.example.com")
        assertEquals(
            listOf(
                "https://cdn.example.com/ch1/001.webp",
                "https://cdn.example.com/ch1/002.jpg",
                "https://cdn.example.com/ch1/003.png",
            ),
            extracted,
        )

        val jsonPayload = """
            {"code":0,"data":{"images":[{"url":"https://img.test.com/1.webp"},{"url":"https://img.test.com/2.webp"}]}}
        """.trimIndent()
        val jsonImgs = MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(jsonPayload, "https://img.test.com")
        assertEquals(2, jsonImgs.size)
        assertEquals("https://img.test.com/2.webp", jsonImgs[1])
    }

    @Test
    fun legadoMangaSourceEngine_filtersType2MangaSourcesAndBuildsRequestSpec() {
        val rawArray = """
            [
              {
                "bookSourceName": "纯文本小说源",
                "bookSourceUrl": "https://novel.example.com",
                "bookSourceGroup": "玄幻小说",
                "bookSourceType": 0,
                "ruleContent": {"content": "#content@textNodes"}
              },
              {
                "bookSourceName": "测试拷贝漫画源",
                "bookSourceUrl": "https://manga.example.com",
                "bookSourceGroup": "精品图源",
                "bookSourceType": 2,
                "enabled": true,
                "header": "{\"User-Agent\":\"MangaTest/1.0\"}",
                "exploreUrl": "热门::/list?page={{page}}&&日本::/jp?offset={{(page-1)*30}}",
                "searchUrl": "@Header:{\"X-Token\":\"tok99\"}/api/search?q={{key}}&page={{page}}"
              }
            ]
        """.trimIndent()

        val parsed = LegadoMangaSourceEngine.parseImportedSources(rawArray)
        assertEquals(1, parsed.size)
        val src = parsed.first()
        assertEquals(MangaSourceKind.LEGADO, src.kind)
        assertEquals("测试拷贝漫画源", src.name)
        assertEquals(2, src.exploreCategories.size)

        val spec = LegadoMangaSourceEngine.buildRequestSpec(
            rawUrlTemplate = """@Header:{"X-Token":"tok99"}/api/search?q={{key}}&offset={{(page-1)*30}}""",
            baseUrl = src.baseUrl,
            keyword = "一人之下",
            page = 3,
            sourceHeadersJson = src.headerJson,
        )
        assertEquals("tok99", spec.headers["X-Token"])
        assertEquals("MangaTest/1.0", spec.headers["User-Agent"])
        assertEquals("https://manga.example.com", spec.headers["Referer"])
        assertTrue(spec.url.contains("offset=60"))
        assertFalse(spec.url.contains("{{key}}"))
    }

    @Test
    fun normalizeChapterOrder_autoReversesDescendingChapterList() {
        val descending = listOf(
            MangaChapter(0, "c3", "第192话 终局之战", "/192"),
            MangaChapter(1, "c2", "第191话 破晓", "/191"),
            MangaChapter(2, "c1", "第1话 启程", "/1"),
        )
        val normalized = LegadoMangaSourceEngine.normalizeChapterOrder(descending)
        assertEquals("第1话 启程", normalized.first().title)
        assertEquals(0, normalized.first().index)
        assertEquals("第192话 终局之战", normalized.last().title)
        assertEquals(2, normalized.last().index)
    }

    @Test
    fun naturalSortAndLocalCbzParser_sortsPagesNaturallyAndExtractsComicInfo() {
        val messyNames = listOf("ch1/10.jpg", "ch1/2.jpg", "ch1/1.jpg", "ch1/20.jpg", "ch1/03.jpg")
        val sorted = messyNames.sortedWith(LocalMangaParser.NATURAL_ORDER)
        assertEquals(
            listOf("ch1/1.jpg", "ch1/2.jpg", "ch1/03.jpg", "ch1/10.jpg", "ch1/20.jpg"),
            sorted,
        )

        // Build multi-chapter CBZ archive with ComicInfo.xml
        val cbzFile = tempFolder.newFile("test_comic.cbz")
        ZipOutputStream(cbzFile.outputStream()).use { zos ->
            fun putEntry(name: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
            val xml = """
                <?xml version="1.0" encoding="utf-8"?>
                <ComicInfo>
                  <Series>镖人测试版</Series>
                  <Writer>许先哲</Writer>
                  <Summary>大漠镖客刀马的硬派武侠漫画</Summary>
                  <Genre>武侠,历史</Genre>
                </ComicInfo>
            """.trimIndent()
            putEntry("ComicInfo.xml", xml.toByteArray(Charsets.UTF_8))
            val fakeJpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
            putEntry("第1话 大漠风沙/10.jpg", fakeJpg)
            putEntry("第1话 大漠风沙/2.jpg", fakeJpg)
            putEntry("第1话 大漠风沙/1.jpg", fakeJpg)
            putEntry("第2话 长安来客/1.jpg", fakeJpg)
            putEntry("第2话 长安来客/2.jpg", fakeJpg)
        }

        // Verify natural chapter & page extraction directly
        val fakeBook = MangaBook(
            id = "cbz_test",
            sourceId = LocalMangaParser.LOCAL_SOURCE_ID,
            sourceName = LocalMangaParser.LOCAL_SOURCE_NAME,
            title = "镖人测试版",
            localPath = cbzFile.absolutePath,
            localFormat = "cbz",
        )
        val ch1Pages = LocalMangaParser.loadLocalChapterPages(
            book = fakeBook,
            chapter = MangaChapter(0, "local_ch_0", "第1话", "local-folder://第1话 大漠风沙"),
        )
        assertEquals(3, ch1Pages.pages.size)
        assertEquals("第1话 大漠风沙/1.jpg", ch1Pages.pages[0].archiveEntryName)
        assertEquals("第1话 大漠风沙/2.jpg", ch1Pages.pages[1].archiveEntryName)
        assertEquals("第1话 大漠风沙/10.jpg", ch1Pages.pages[2].archiveEntryName)
    }

    @Test
    fun readerConfigAndBookModel_roundTripJsonCleanly() {
        val cfg = MangaReaderConfig(
            readMode = MangaReadMode.PAGED_RTL,
            canvasBg = MangaCanvasBg.WARM_SEPIA,
            stripGapDp = 4,
            preloadChaptersAhead = 4,
            warmEyeCare = 0.25f,
        )
        val restoredCfg = MangaReaderConfig.fromJson(cfg.toJson())
        assertEquals(MangaReadMode.PAGED_RTL, restoredCfg.readMode)
        assertEquals(MangaCanvasBg.WARM_SEPIA, restoredCfg.canvasBg)
        assertEquals(4, restoredCfg.stripGapDp)
        assertEquals(4, restoredCfg.preloadChaptersAhead)
        assertEquals(0.25f, restoredCfg.warmEyeCare, 0.001f)

        val book = MangaBook(
            id = "demo_comic_01",
            sourceId = "ext_source_demo",
            sourceName = "外部测试图源",
            title = "测试漫画",
            coverUrl = "https://cdn.example.com/cover/demo_comic_01.jpg",
            coverHeaders = mapOf("Referer" to "https://manga.example.com/"),
            lastReadChapterIndex = 12,
            lastReadPageIndex = 7,
        )
        val restoredBook = MangaBook.fromJson(book.toJson())
        assertEquals("ext_source_demo::demo_comic_01", restoredBook.mangaKey)
        assertEquals("https://manga.example.com/", restoredBook.coverHeaders["Referer"])
        assertEquals(12, restoredBook.lastReadChapterIndex)
        assertEquals(7, restoredBook.lastReadPageIndex)

        val mixedExternalPack = """
            [
              {
                "name": "外部JS示例源",
                "group": "外部测试",
                "baseUrl": "https://js.example.com",
                "kind": "JS",
                "exploreUrl": "热门::hot&&更新::new",
                "script": "module.exports = { search: async (k) => [], chapters: async (b) => [], pages: async (c) => [] };"
              },
              {
                "bookSourceName": "外部阅读图源",
                "bookSourceUrl": "https://legado.example.com",
                "bookSourceType": 2,
                "searchUrl": "/search?q={{key}}",
                "exploreUrl": "榜单::/rank?p={{page}}",
                "ruleSearch": { "bookList": ".item", "name": "h3@text", "bookUrl": "a@href" },
                "ruleToc": { "chapterList": ".ch a", "chapterName": "@text", "chapterUrl": "@href" },
                "ruleContent": { "content": "img@src" }
              }
            ]
        """.trimIndent()
        val imported = LegadoMangaSourceEngine.parseImportedSources(mixedExternalPack)
        assertEquals(2, imported.size)
        assertEquals(MangaSourceKind.JS, imported[0].kind)
        assertEquals(2, imported[0].exploreCategories.size)
        assertEquals(MangaSourceKind.LEGADO, imported[1].kind)
        assertEquals(1, imported[1].exploreCategories.size)
    }
}
