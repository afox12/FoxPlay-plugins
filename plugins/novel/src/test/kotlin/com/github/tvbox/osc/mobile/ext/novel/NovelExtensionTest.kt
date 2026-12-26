package com.github.tvbox.osc.mobile.ext.novel

import com.github.tvbox.osc.mobile.ext.novel.engine.LegadoBookSourceEngine
import com.github.tvbox.osc.mobile.ext.novel.engine.LegadoRuleEvaluator
import com.github.tvbox.osc.mobile.ext.novel.engine.LocalBookParser
import com.github.tvbox.osc.mobile.ext.novel.engine.TextPurifier
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.ReaderStyleConfig
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.provider.BuiltinNovelProviders
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.ui.reader.ReaderPaginator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NovelExtensionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun detectCharset_handlesUtf8AndGbkCorrectly() {
        val sample = "第一章 灵根育孕源流出，心性修持大道生。花果山福地，水帘洞洞天！"
        val utf8Bytes = sample.toByteArray(Charsets.UTF_8)
        val gbkCharset = Charset.forName("GB18030")
        val gbkBytes = sample.toByteArray(gbkCharset)

        assertEquals("UTF-8", NovelHttp.detectCharset(utf8Bytes).name())
        assertEquals(sample, NovelHttp.decodeBytes(utf8Bytes))

        val detectedGbk = NovelHttp.detectCharset(gbkBytes)
        assertTrue(detectedGbk.name().contains("GB", ignoreCase = true))
        assertEquals(sample, NovelHttp.decodeBytes(gbkBytes, detectedGbk))
    }

    @Test
    fun legadoRuleEvaluator_parsesDomChainFallbackAndRegexPurify() {
        val html = """
            <html><body>
              <div class="result-list">
                <div class="item">
                  <h3><a href="/book/101.html">《剑来》</a></h3>
                  <span class="author">作者：烽火戏诸侯</span>
                  <img data-original="https://img.example.com/101.jpg" src="/lazy.png" />
                </div>
                <div class="item">
                  <h3><a href="/book/102.html">诡秘之主</a></h3>
                  <span class="author">作者：爱潜水的乌贼</span>
                  <img src="/cover/102.jpg" />
                </div>
              </div>
              <div id="content">
                <p>第一段正文内容。</p>
                <p>请记住本书首发域名：www.xxx.com</p>
                <p>第二段正文内容。</p>
              </div>
            </body></html>
        """.trimIndent()

        val items = LegadoRuleEvaluator.extractList(html, "class.result-list@class.item", "https://www.example.com")
        assertEquals(2, items.size)

        val title1 = LegadoRuleEvaluator.extractString(items[0], "tag.h3@tag.a@text##^《|》$", "https://www.example.com")
        val url1 = LegadoRuleEvaluator.extractString(items[0], "tag.a@href", "https://www.example.com", isUrl = true)
        val cover1 = LegadoRuleEvaluator.extractString(items[0], "img@data-original||img@src", "https://www.example.com", isUrl = true)
        val cover2 = LegadoRuleEvaluator.extractString(items[1], "img@data-original||img@src", "https://www.example.com", isUrl = true)

        assertEquals("剑来", title1)
        assertEquals("https://www.example.com/book/101.html", url1)
        assertEquals("https://img.example.com/101.jpg", cover1)
        assertEquals("https://www.example.com/cover/102.jpg", cover2)

        val rawContent = LegadoRuleEvaluator.extractString(html, "id.content@html", "https://www.example.com")
        val paragraphs = TextPurifier.normalizeToParagraphs(rawContent, chapterTitle = "第一章", autoPurifyAds = true)
        assertEquals(listOf("第一段正文内容。", "第二段正文内容。"), paragraphs)
    }

    @Test
    fun legadoRuleEvaluator_parsesJsonPathAndDeepArrays() {
        val json = """
            {
              "code": 0,
              "data": {
                "chapterListWithVolume": [
                  [
                    {"itemId": "9001", "title": "第1章 初入江湖"},
                    {"itemId": "9002", "title": "第2章 夜雨孤灯"}
                  ],
                  [
                    {"itemId": "9003", "title": "第3章 风起青萍"}
                  ]
                ]
              }
            }
        """.trimIndent()

        val chapters = LegadoRuleEvaluator.extractList(json, "$.data.chapterListWithVolume.*.*")
        assertEquals(3, chapters.size)
        assertEquals("第2章 夜雨孤灯", LegadoRuleEvaluator.extractString(chapters[1], "$.title"))
        val builtUrl = LegadoRuleEvaluator.extractString(
            chapters[2],
            "$.itemId<js>'https://gateway.example.com/chapter?id=' + result</js>",
        )
        assertEquals("https://gateway.example.com/chapter?id=9003", builtUrl)
    }

    @Test
    fun legadoBookSourceEngine_parsesBatchSourcesExploreAndPostOptions() {
        val rawLegadoArray = """
            [
              {
                "bookSourceName": "测试笔趣源",
                "bookSourceUrl": "https://www.testbiqu.com",
                "bookSourceGroup": "精选,玄幻",
                "bookSourceType": 0,
                "enabled": true,
                "exploreUrl": "玄幻奇幻::/sort/1_{{page}}.html\n武侠仙侠::/sort/2_{{page}}.html",
                "searchUrl": "/search.php,{\"method\":\"POST\",\"body\":\"searchkey={{key}}&page={{page}}\",\"charset\":\"gbk\"}",
                "ruleSearch": {"bookList": ".item", "name": "a@text"},
                "ruleToc": {"chapterList": "#list dd a", "chapterName": "@text", "chapterUrl": "@href"},
                "ruleContent": {"content": "#content@textNodes"}
              },
              {
                "bookSourceName": "纯音频跳过源",
                "bookSourceUrl": "https://audio.example.com",
                "bookSourceType": 1
              }
            ]
        """.trimIndent()

        val parsed = LegadoBookSourceEngine.parseImportedSources(rawLegadoArray)
        assertEquals(1, parsed.size)
        val src = parsed.first()
        assertEquals(NovelSourceKind.LEGADO, src.kind)
        assertEquals("测试笔趣源", src.name)
        assertEquals(2, src.exploreCategories.size)
        assertEquals("玄幻奇幻", src.exploreCategories[0].title)

        val reqSpec = LegadoBookSourceEngine.buildRequestSpec(
            rawUrlTemplate = "/search.php,{\"method\":\"POST\",\"body\":\"searchkey={{key}}&page={{page}}\",\"charset\":\"gbk\"}",
            baseUrl = src.baseUrl,
            keyword = "仙逆",
            page = 2,
        )
        assertEquals("POST", reqSpec.method)
        assertEquals("https://www.testbiqu.com/search.php", reqSpec.url)
        assertEquals("gbk", reqSpec.charset)
        assertTrue(reqSpec.body.orEmpty().contains("page=2"))
        assertFalse(reqSpec.body.orEmpty().contains("{{key}}"))
    }

    @Test
    fun chapterNumberAndCrossSourceAlignment_matchesChineseAndArabicNumerals() {
        assertEquals(12, TextPurifier.extractChapterNumber("第十二章 潜龙在渊"))
        assertEquals(108, TextPurifier.extractChapterNumber("第一百零八回 聚义梁山"))
        assertEquals(35, TextPurifier.extractChapterNumber("第035章 风雪夜归人"))

        val targetChapters = listOf(
            NovelChapter(0, "c0", "楔子", "/0"),
            NovelChapter(1, "c1", "第1章 少年出山", "/1"),
            NovelChapter(2, "c2", "第11章 剑气近", "/11"),
            NovelChapter(3, "c3", "第12章 潜龙在渊", "/12"),
            NovelChapter(4, "c4", "第13章 破境", "/13"),
        )
        val aligned = NovelSourceCoordinator.alignChapterIndex(
            chapters = targetChapters,
            targetIndex = 3,
            targetTitle = "第十二章：潜龙在渊",
        )
        assertEquals(3, aligned)
    }

    @Test
    fun localTxtAndEpubParser_splitsChaptersAndExtractsEpubSpine() {
        // 1. TXT Splitting
        val txtContent = """
            作者：测试作者
            一部精彩绝伦的测试长篇小说简介。
            
            第一章 初见青山
            青山隐隐水迢迢，秋尽江南草未凋。
            二十四桥明月夜，玉人何处教吹箫。
            
            第二章 夜渡寒江
            月落乌啼霜满天，江枫渔火对愁眠。
            姑苏城外寒山寺，夜半钟声到客船。
        """.trimIndent()
        val (txtChapters, txtBodies) = LocalBookParser.splitTxtChapters(txtContent)
        assertEquals(2, txtChapters.size)
        assertEquals("第一章 初见青山", txtChapters[0].title)
        assertTrue(txtBodies[1].contains("姑苏城外寒山寺"))

        // 2. Minimal Valid EPUB Archive
        val epubFile = tempFolder.newFile("sample.epub")
        writeSampleEpub(epubFile)
        val book = LocalBookParser.parseEpubBook(epubFile, "备用书名")
        assertEquals("浮生六记测试本", book.title)
        assertEquals("沈复", book.author)
        assertEquals(2, book.totalChapters)

        val ch1Content = LocalBookParser.loadLocalChapterContent(
            book = book,
            chapter = NovelChapter(0, "epub_0", "卷一 闺房记乐", "epub://OEBPS/ch1.xhtml"),
        )
        assertTrue(ch1Content.paragraphs.any { it.contains("余生乾隆癸未冬十一月二十二日") })
    }

    @Test
    fun readerPaginatorAndBuiltins_produceValidNonEmptyPages() {
        val styleJson = ReaderStyleConfig(fontSizeSp = 21.5f, fontWeight = 500).toJson()
        val restored = ReaderStyleConfig.fromJson(styleJson)
        assertEquals(21.5f, restored.fontSizeSp, 0.01f)
        assertEquals(500, restored.fontWeight)

        val classicBooks = BuiltinNovelProviders.exploreClassics("all")
        assertTrue(classicBooks.size >= 4)
        val sunzi = BuiltinNovelProviders.fetchClassicChapterContent("sunzi_art_of_war", 0)
        assertNotNull(sunzi)
        assertTrue(sunzi.paragraphs.isNotEmpty())

        val pages = ReaderPaginator.paginatePure(
            chapterIndex = 0,
            chapterTitle = sunzi.title,
            paragraphs = sunzi.paragraphs,
            availableWidthPx = 540f,
            availableHeightPx = 320f,
            fontSizePx = 36f,
        )
        assertTrue(pages.size >= 2)
        assertTrue(pages.first().lines.first().isTitle)
        assertEquals(pages.size, pages.last().totalPages)
    }

    @Test
    fun legadoV2Enhancements_supportBracketSlicePutGetPreserveLineBreaksAndUrlExpr() {
        val html = """
            <html><body>
              <div class="info" data-bid="8899">
                <a class="read" href="/12/12456.html">开始阅读</a>
              </div>
              <div id="list">
                <dl>
                  <dd><a href="/new2.html">最新2</a></dd>
                  <dd><a href="/new1.html">最新1</a></dd>
                  <dd><a href="/c1.html">第一章 风起</a></dd>
                  <dd><a href="/c2.html">第二章 云涌</a></dd>
                  <dd><a href="/c3.html">第三章 龙吟</a></dd>
                </dl>
              </div>
              <div id="content">
                <script>window.ads = 1;</script>
                <p>第一段水墨江南。</p>
                第二段青石板路。<br/>第三段灯火阑珊。
              </div>
            </body></html>
        """.trimIndent()

        // 1. Bracket slicing [2:-1] skips the first 2 "latest preview" dd nodes
        val slicedChapters = LegadoRuleEvaluator.extractList(html, "id.list@tag.dd[2:-1]@tag.a", "https://www.example.com")
        assertEquals(3, slicedChapters.size)
        assertEquals("第一章 风起", LegadoRuleEvaluator.extractString(slicedChapters[0], "text"))
        assertEquals("第三章 龙吟", LegadoRuleEvaluator.extractString(slicedChapters[2], "text"))

        // 2. @put and @get cross-stage variable transfer
        val vars = LinkedHashMap<String, String>()
        val extractedTitle = LegadoRuleEvaluator.extractString(
            html,
            """class.read@text@put:{"bid":"class.info@data-bid"}""",
            "https://www.example.com",
            vars = vars,
        )
        assertEquals("开始阅读", extractedTitle)
        assertEquals("8899", vars["bid"])
        val resolvedFromVar = LegadoRuleEvaluator.extractString(
            html,
            "https://api.example.com/toc/@get:{bid}.json",
            "https://www.example.com",
            isUrl = true,
            vars = vars,
        )
        assertEquals("https://api.example.com/toc/8899.json", resolvedFromVar)

        // 3. Bare `id.content` with preserveLineBreaks = true preserves paragraphs and strips <script>
        val rawBody = LegadoRuleEvaluator.extractString(
            html,
            "id.content",
            "https://www.example.com",
            preserveLineBreaks = true,
        )
        val paragraphs = TextPurifier.normalizeToParagraphs(rawBody, chapterTitle = "第一章 风起")
        assertEquals(listOf("第一段水墨江南。", "第二段青石板路。", "第三段灯火阑珊。"), paragraphs)

        // 4. Inline arithmetic {{(page-1)*20}}, @Header:{...}, and @get:{bid} in buildRequestSpec
        val spec = LegadoBookSourceEngine.buildRequestSpec(
            rawUrlTemplate = """@Header:{"X-Token":"abc123"}/api/search?kw={{key}}&offset={{(page-1)*20}}&bid=@get:{bid}""",
            baseUrl = "https://www.example.com",
            keyword = "凡人",
            page = 3,
            vars = vars,
        )
        assertEquals("abc123", spec.headers["X-Token"])
        assertTrue(spec.url.contains("offset=40"))
        assertTrue(spec.url.contains("bid=8899"))
    }

    @Test
    fun legadoV3ZeroChapterFixes_tripleHashSelfAnchorXPathAndOptionUrlList() {
        val html = """
            <html><body>
              <div class="row"><a href="/bookbook/8234.html">凡人修仙传</a></div>
              <div class="block_txt2"><a href="http://www.wrltxt.com/book-8899.html">进入</a></div>
              <div id="all-chapter">
                <a href="/ch/1.html" title="第一章 山边小村">第一章</a>
                <a href="/ch/2.html" title="第二章 青牛镇">第二章</a>
              </div>
              <div id="list">
                <dl>
                  <dt>最新章节预览</dt>
                  <dd><a href="/59/999.html">第999章</a></dd>
                  <dt>正文目录</dt>
                  <dd><a href="/59/1.html">第1章 七玄门</a></dd>
                  <dd><a href="/59/2.html">第2章 墨大夫</a></dd>
                </dl>
              </div>
              <select id="pages">
                <option value="/toc_1.html">1-20章</option>
                <option value="/toc_2.html">21-40章</option>
                <option value="/toc_3.html">41-60章</option>
              </select>
            </body></html>
        """.trimIndent()

        // 1. Legado `###` extract-only regex (discards trailing `.html` and non-matching prefix!)
        val cover = LegadoRuleEvaluator.extractString(
            html,
            """class.row@a.0@href##.+\D((\d+)\d{3})\D##/files/article/image/$2/$1/$1s.jpg###""",
            "http://www.95dushu.info",
            isUrl = true,
        )
        assertEquals("http://www.95dushu.info/files/article/image/8/8234/8234s.jpg", cover)

        val tocRedirect = LegadoRuleEvaluator.extractString(
            html,
            """class.block_txt2@tag.a.0@href##-(\d+).html##http://www.wrltxt.com/read/$1/###""",
            "http://www.wrltxt.com",
            isUrl = true,
        )
        assertEquals("http://www.wrltxt.com/read/8899/", tocRedirect)

        // 2. Self-matching `<a>` elements when `chapterList` already selects `a` and `chapterUrl` uses `a@href` or `tag.a@href`
        val anchors = LegadoRuleEvaluator.extractList(html, "#all-chapter a", "https://www.example.com")
        assertEquals(2, anchors.size)
        assertEquals("https://www.example.com/ch/1.html", LegadoRuleEvaluator.extractString(anchors[0], "a@href", "https://www.example.com", isUrl = true))
        assertEquals("https://www.example.com/ch/2.html", LegadoRuleEvaluator.extractString(anchors[1], "tag.a@href", "https://www.example.com", isUrl = true))

        // 3. XPath `//*[@id='list']//dd` and `following-sibling::dd`
        val xpAllDd = LegadoRuleEvaluator.extractList(html, "//*[@id='list']//dd", "https://www.bqg9.xyz")
        assertEquals(3, xpAllDd.size)
        assertEquals("第1章 七玄门", LegadoRuleEvaluator.extractString(xpAllDd[1], ".//a", "https://www.bqg9.xyz"))
        assertEquals("https://www.bqg9.xyz/59/1.html", LegadoRuleEvaluator.extractString(xpAllDd[1], ".//a/@href", "https://www.bqg9.xyz", isUrl = true))

        val xpFollowing = LegadoRuleEvaluator.extractList(html, "//div[@id='list']/dl/dt[2]/following-sibling::dd", "https://www.bqg9.xyz")
        assertEquals(2, xpFollowing.size)

        // 4. `extractUrlList` returns ALL `<option value="...">` page URLs for parallel multi-page TOC fetching
        val optionUrls = LegadoRuleEvaluator.extractUrlList(html, "option@value||text.下一页@href", "https://www.example.com")
        assertEquals(
            listOf(
                "https://www.example.com/toc_1.html",
                "https://www.example.com/toc_2.html",
                "https://www.example.com/toc_3.html",
            ),
            optionUrls,
        )

        // 5. `NovelHttp.resolveUrl` preserves trailing Legado JSON option `,{'webView': true}` and single-brace `{$.field}`
        val urlWithOpt = LegadoRuleEvaluator.extractString(
            anchors[0],
            "href##$##,{'webView': true}",
            "https://www.example.com",
            isUrl = true,
        )
        assertEquals("https://www.example.com/ch/1.html,{'webView': true}", urlWithOpt)

        val singleBrace = LegadoRuleEvaluator.extractString(
            """{"bookId":"100","chapterId":"205"}""",
            "https://book.example.com/seg/{$.bookId}_{$.chapterId}.txt",
            isUrl = true,
        )
        assertEquals("https://book.example.com/seg/100_205.txt", singleBrace)
    }

    private fun writeSampleEpub(dest: File) {
        ZipOutputStream(dest.outputStream()).use { zos ->
            fun put(path: String, content: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put(
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )
            put(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>浮生六记测试本</dc:title>
                    <dc:creator>沈复</dc:creator>
                    <dc:description>清代自传体散文经典</dc:description>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            put(
                "OEBPS/toc.ncx",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="n1"><navLabel><text>卷一 闺房记乐</text></navLabel><content src="ch1.xhtml"/></navPoint>
                    <navPoint id="n2"><navLabel><text>卷二 闲情记趣</text></navLabel><content src="ch2.xhtml"/></navPoint>
                  </navMap>
                </ncx>
                """.trimIndent(),
            )
            put(
                "OEBPS/ch1.xhtml",
                """
                <html xmlns="http://www.w3.org/1999/xhtml"><body>
                  <h1>卷一 闺房记乐</h1>
                  <p>余生乾隆癸未冬十一月二十二日，正值太平盛世，且在衣冠之家。</p>
                </body></html>
                """.trimIndent(),
            )
            put(
                "OEBPS/ch2.xhtml",
                """
                <html xmlns="http://www.w3.org/1999/xhtml"><body>
                  <h1>卷二 闲情记趣</h1>
                  <p>余忆童稚时，能张目对日，明察秋毫。</p>
                </body></html>
                """.trimIndent(),
            )
        }
    }
}
