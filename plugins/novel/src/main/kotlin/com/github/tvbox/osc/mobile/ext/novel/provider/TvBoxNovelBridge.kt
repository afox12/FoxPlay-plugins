package com.github.tvbox.osc.mobile.ext.novel.provider

import com.github.tvbox.osc.api.ApiConfig
import com.github.tvbox.osc.bean.SourceBean
import com.github.tvbox.osc.mobile.ext.novel.engine.TextPurifier
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import org.json.JSONObject
import java.util.Locale

/**
 * TVBox / CatVod 配置中的 `[书]` / `小说` 爬虫站源桥接器：
 * 自动识别宿主当前接口配置中带 `[书]`、`[小说]` 或 `category = "小说" / "book" / "novel"` 的站源，
 * 无需重复导入即可直接在小说模块中浏览、检索、看目录与阅读章节。
 */
object TvBoxNovelBridge {
    private val NOVEL_TAGS = setOf("小说", "novel", "book", "ebook", "阅读", "读书")
    private const val PREFIX = "tvbox_book_"

    fun isNovelSourceBean(bean: SourceBean): Boolean {
        if (bean.hide == 1) return false
        val cat = bean.category?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val genre = bean.genre?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val name = bean.name.orEmpty()
        return cat in NOVEL_TAGS || genre in NOVEL_TAGS || name.contains("[书]") || name.contains("[小说]")
    }

    fun availableTvBoxNovelSources(): List<NovelSourceRecord> = runCatching {
        ApiConfig.get().sourceBeanList.orEmpty()
            .filter(::isNovelSourceBean)
            .map { bean ->
                NovelSourceRecord(
                    id = PREFIX + bean.key,
                    name = bean.name.orEmpty().ifBlank { bean.key },
                    group = "TVBox接口",
                    baseUrl = bean.api.orEmpty(),
                    kind = NovelSourceKind.TVBOX,
                    enabled = true,
                    searchable = bean.isSearchable,
                    exploreEnabled = true,
                    weight = 50,
                    exploreCategories = listOf(ExploreCategory("推荐", "__home__")),
                )
            }
    }.getOrDefault(emptyList())

    private fun resolveBean(sourceId: String): SourceBean? {
        val rawKey = sourceId.removePrefix(PREFIX)
        return runCatching { ApiConfig.get().getSource(rawKey) }.getOrNull()
    }

    fun fetchCategoriesAndHome(source: NovelSourceRecord, categoryId: String, page: Int = 1): Pair<List<ExploreCategory>, List<NovelBook>> {
        val bean = resolveBean(source.id) ?: return emptyList<ExploreCategory>() to emptyList()
        val spider = ApiConfig.get().getCSP(bean) ?: return emptyList<ExploreCategory>() to emptyList()

        if (categoryId == "__home__" || categoryId.isBlank()) {
            val rawHome = spider.homeContent(true).orEmpty()
            if (rawHome.isBlank()) return emptyList<ExploreCategory>() to emptyList()
            val json = JSONObject(rawHome)
            val cats = ArrayList<ExploreCategory>()
            cats += ExploreCategory("推荐", "__home__")
            val clsArr = json.optJSONArray("class")
            if (clsArr != null) {
                for (i in 0 until clsArr.length()) {
                    val c = clsArr.optJSONObject(i) ?: continue
                    val tid = c.optString("type_id").trim()
                    val tname = c.optString("type_name").trim()
                    if (tid.isNotEmpty() && tname.isNotEmpty()) cats += ExploreCategory(tname, tid)
                }
            }
            var listArr = json.optJSONArray("list")
            if ((listArr == null || listArr.length() == 0) && cats.size > 1) {
                val firstCat = cats[1].url
                val catRaw = spider.categoryContent(firstCat, page.toString(), false, HashMap()).orEmpty()
                if (catRaw.isNotBlank()) listArr = JSONObject(catRaw).optJSONArray("list")
            }
            return cats to parseVodBookArray(listArr, source)
        } else {
            val catRaw = spider.categoryContent(categoryId, page.toString(), false, HashMap()).orEmpty()
            val listArr = if (catRaw.isNotBlank()) JSONObject(catRaw).optJSONArray("list") else null
            return emptyList<ExploreCategory>() to parseVodBookArray(listArr, source)
        }
    }

    fun search(source: NovelSourceRecord, keyword: String): List<NovelBook> {
        val bean = resolveBean(source.id) ?: return emptyList()
        val spider = ApiConfig.get().getCSP(bean) ?: return emptyList()
        val raw = spider.searchContent(keyword, false).orEmpty()
        if (raw.isBlank()) return emptyList()
        val listArr = JSONObject(raw).optJSONArray("list")
        return parseVodBookArray(listArr, source)
    }

    fun fetchDetailAndChapters(source: NovelSourceRecord, book: NovelBook): Pair<NovelBook, List<NovelChapter>> {
        val bean = resolveBean(source.id) ?: error("TVBox 书源不存在")
        val spider = ApiConfig.get().getCSP(bean) ?: error("TVBox 书源运行环境未就绪")
        val raw = spider.detailContent(listOf(book.id)).orEmpty()
        val vod = JSONObject(raw).optJSONArray("list")?.optJSONObject(0) ?: error("获取书籍详情失败")

        val updatedBook = book.copy(
            title = vod.optString("vod_name").ifBlank { book.title },
            author = vod.optString("vod_actor").ifBlank { vod.optString("vod_director") }.ifBlank { book.author },
            coverUrl = vod.optString("vod_pic").ifBlank { book.coverUrl },
            intro = vod.optString("vod_content").ifBlank { book.intro },
            category = vod.optString("type_name").ifBlank { book.category },
            status = vod.optString("vod_remarks").ifBlank { book.status },
        )

        val playFrom = vod.optString("vod_play_from").split("$$$")
        val playUrls = vod.optString("vod_play_url").split("$$$")
        val chapters = ArrayList<NovelChapter>()

        val firstGroup = playUrls.firstOrNull().orEmpty()
        val flag = playFrom.firstOrNull().orEmpty()
        for (entry in firstGroup.split('#')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val dollarIdx = trimmed.indexOf('$')
            val chTitle = if (dollarIdx > 0) trimmed.substring(0, dollarIdx).trim() else "第 ${chapters.size + 1} 章"
            val chId = if (dollarIdx >= 0) trimmed.substring(dollarIdx + 1).trim() else trimmed
            val idx = chapters.size
            chapters += NovelChapter(
                index = idx,
                id = chId,
                title = chTitle,
                url = "$flag$$$chId",
                volumeName = flag,
            )
        }
        return updatedBook.copy(
            totalChapters = chapters.size,
            latestChapterTitle = chapters.lastOrNull()?.title ?: updatedBook.latestChapterTitle,
        ) to chapters
    }

    fun fetchChapterContent(
        source: NovelSourceRecord,
        chapter: NovelChapter,
        autoPurifyAds: Boolean,
        replaceRules: List<ReplaceRule>,
    ): NovelChapterContent {
        val bean = resolveBean(source.id) ?: error("TVBox 书源不存在")
        val spider = ApiConfig.get().getCSP(bean) ?: error("TVBox 书源运行环境未就绪")
        val sep = chapter.url.indexOf("$$$")
        val flag = if (sep >= 0) chapter.url.substring(0, sep) else chapter.volumeName
        val playId = if (sep >= 0) chapter.url.substring(sep + 3) else chapter.id

        val raw = spider.playerContent(flag, playId, ArrayList()).orEmpty()
        val json = runCatching { JSONObject(raw) }.getOrNull()
        val contentCandidate = when {
            json == null -> raw
            json.optString("content").isNotBlank() -> json.optString("content")
            json.optString("data").isNotBlank() -> {
                val d = json.optString("data")
                if (d.trimStart().startsWith("{")) {
                    val inner = runCatching { JSONObject(d) }.getOrNull()
                    val t = inner?.optString("title").orEmpty()
                    val c = inner?.optString("content").orEmpty()
                    c.ifBlank { d }
                } else d
            }
            json.optString("url").startsWith("http") -> NovelHttp.get(json.optString("url"))
            else -> json.optString("url")
        }

        val paragraphs = TextPurifier.normalizeToParagraphs(
            rawContent = contentCandidate,
            chapterTitle = chapter.title,
            autoPurifyAds = autoPurifyAds,
            replaceRules = replaceRules,
        )
        if (paragraphs.isEmpty()) error("TVBox 书源未返回有效章节正文")
        return NovelChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun parseVodBookArray(arr: org.json.JSONArray?, source: NovelSourceRecord): List<NovelBook> {
        if (arr == null) return emptyList()
        val out = ArrayList<NovelBook>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("vod_id").trim()
            val title = obj.optString("vod_name").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            out += NovelBook(
                id = id,
                sourceId = source.id,
                sourceName = source.name,
                title = title,
                author = obj.optString("vod_actor").ifBlank { obj.optString("vod_director") },
                coverUrl = obj.optString("vod_pic"),
                intro = obj.optString("vod_content"),
                category = obj.optString("type_name"),
                status = obj.optString("vod_remarks"),
            )
        }
        return out
    }
}
