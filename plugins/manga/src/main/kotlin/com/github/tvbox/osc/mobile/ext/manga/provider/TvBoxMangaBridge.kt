package com.github.tvbox.osc.mobile.ext.manga.provider

import com.github.tvbox.osc.api.ApiConfig
import com.github.tvbox.osc.bean.SourceBean
import com.github.tvbox.osc.mobile.ext.manga.engine.LegadoMangaSourceEngine
import com.github.tvbox.osc.mobile.ext.manga.engine.MangaRuleEvaluator
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaExploreCategory
import com.github.tvbox.osc.mobile.ext.manga.model.MangaPage
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceKind
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * TVBox / CatVod / FongMi 配置中的 `[画]` / `[漫]` / `漫画` 爬虫源桥接器：
 * - 自动识别宿主当前接口中带 `[画]`、`[漫]`、`[漫画]` 或 `category = "漫画" / "manga" / "comic"` 的站源
 * - 原生解析 CatVod 漫画标准协议 `pics://url1&&url2&&url3` 及自定义 `header` 防盗链请求头
 */
object TvBoxMangaBridge {
    private val MANGA_TAGS = setOf("漫画", "manga", "comic", "comics", "条漫", "看漫", "二次元漫画")
    private const val PREFIX = "tvbox_manga_"

    fun isMangaSourceBean(bean: SourceBean): Boolean {
        if (bean.hide == 1) return false
        val cat = bean.category?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val genre = bean.genre?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val name = bean.name.orEmpty()
        return cat in MANGA_TAGS ||
            genre in MANGA_TAGS ||
            name.contains("[画]") ||
            name.contains("[漫]") ||
            name.contains("[漫画]")
    }

    fun availableTvBoxMangaSources(): List<MangaSourceRecord> = runCatching {
        ApiConfig.get().sourceBeanList.orEmpty()
            .filter(::isMangaSourceBean)
            .map { bean ->
                MangaSourceRecord(
                    id = PREFIX + bean.key,
                    name = bean.name.orEmpty().ifBlank { bean.key },
                    group = "TVBox漫源",
                    baseUrl = bean.api.orEmpty(),
                    kind = MangaSourceKind.TVBOX,
                    enabled = true,
                    searchable = bean.isSearchable,
                    exploreEnabled = true,
                    weight = 60,
                    exploreCategories = listOf(MangaExploreCategory("推荐", "__home__")),
                )
            }
    }.getOrDefault(emptyList())

    private fun resolveBean(sourceId: String): SourceBean? {
        val rawKey = sourceId.removePrefix(PREFIX)
        return runCatching { ApiConfig.get().getSource(rawKey) }.getOrNull()
    }

    fun fetchCategoriesAndHome(
        source: MangaSourceRecord,
        categoryId: String,
        page: Int = 1,
    ): Pair<List<MangaExploreCategory>, List<MangaBook>> {
        val bean = resolveBean(source.id) ?: return emptyList<MangaExploreCategory>() to emptyList()
        val spider = ApiConfig.get().getCSP(bean) ?: return emptyList<MangaExploreCategory>() to emptyList()

        if (categoryId == "__home__" || categoryId.isBlank()) {
            if (page > 1) return emptyList<MangaExploreCategory>() to emptyList()
            val rawHome = spider.homeContent(true).orEmpty()
            if (rawHome.isBlank()) return emptyList<MangaExploreCategory>() to emptyList()
            val json = JSONObject(rawHome)
            val cats = ArrayList<MangaExploreCategory>()
            cats += MangaExploreCategory("推荐", "__home__")
            val clsArr = json.optJSONArray("class")
            if (clsArr != null) {
                for (i in 0 until clsArr.length()) {
                    val c = clsArr.optJSONObject(i) ?: continue
                    val tid = c.optString("type_id").trim()
                    val tname = c.optString("type_name").trim()
                    if (tid.isNotEmpty() && tname.isNotEmpty()) cats += MangaExploreCategory(tname, tid)
                }
            }
            var listArr = json.optJSONArray("list")
            if ((listArr == null || listArr.length() == 0) && cats.size > 1) {
                val firstCat = cats[1].url
                val catRaw = spider.categoryContent(firstCat, page.toString(), false, HashMap()).orEmpty()
                if (catRaw.isNotBlank()) listArr = JSONObject(catRaw).optJSONArray("list")
            }
            return cats to parseVodMangaArray(listArr, source)
        } else {
            val catRaw = spider.categoryContent(categoryId, page.toString(), false, HashMap()).orEmpty()
            val listArr = if (catRaw.isNotBlank()) JSONObject(catRaw).optJSONArray("list") else null
            return emptyList<MangaExploreCategory>() to parseVodMangaArray(listArr, source)
        }
    }

    fun search(source: MangaSourceRecord, keyword: String): List<MangaBook> {
        val bean = resolveBean(source.id) ?: return emptyList()
        val spider = ApiConfig.get().getCSP(bean) ?: return emptyList()
        val raw = spider.searchContent(keyword, false).orEmpty()
        if (raw.isBlank()) return emptyList()
        val listArr = JSONObject(raw).optJSONArray("list")
        return parseVodMangaArray(listArr, source)
    }

    fun fetchDetailAndChapters(source: MangaSourceRecord, book: MangaBook): Pair<MangaBook, List<MangaChapter>> {
        val bean = resolveBean(source.id) ?: error("TVBox 漫源不存在")
        val spider = ApiConfig.get().getCSP(bean) ?: error("TVBox 漫源运行环境未就绪")
        val raw = spider.detailContent(listOf(book.id)).orEmpty()
        val vod = JSONObject(raw).optJSONArray("list")?.optJSONObject(0) ?: error("获取漫画详情失败")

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
        val rawChapters = ArrayList<MangaChapter>()

        val firstGroup = playUrls.firstOrNull().orEmpty()
        val flag = playFrom.firstOrNull().orEmpty()
        for (entry in firstGroup.split('#')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val dollarIdx = trimmed.indexOf('$')
            val chTitle = if (dollarIdx > 0) trimmed.substring(0, dollarIdx).trim() else "第 ${rawChapters.size + 1} 话"
            val chId = if (dollarIdx >= 0) trimmed.substring(dollarIdx + 1).trim() else trimmed
            val idx = rawChapters.size
            rawChapters += MangaChapter(
                index = idx,
                id = chId,
                title = chTitle,
                url = "$flag$$$chId",
                volumeName = flag,
            )
        }
        val chapters = LegadoMangaSourceEngine.normalizeChapterOrder(rawChapters)
        return updatedBook.copy(
            totalChapters = chapters.size,
            latestChapterTitle = chapters.lastOrNull()?.title ?: updatedBook.latestChapterTitle,
        ) to chapters
    }

    fun fetchChapterPages(source: MangaSourceRecord, chapter: MangaChapter): MangaChapterPages {
        val bean = resolveBean(source.id) ?: error("TVBox 漫源不存在")
        val spider = ApiConfig.get().getCSP(bean) ?: error("TVBox 漫源运行环境未就绪")
        val sep = chapter.url.indexOf("$$$")
        val flag = if (sep >= 0) chapter.url.substring(0, sep) else chapter.volumeName
        val playId = if (sep >= 0) chapter.url.substring(sep + 3) else chapter.id

        val raw = spider.playerContent(flag, playId, ArrayList()).orEmpty()
        val json = runCatching { JSONObject(raw) }.getOrNull()

        val headers = LinkedHashMap<String, String>()
        json?.opt("header")?.let { h ->
            val hObj = when (h) {
                is JSONObject -> h
                is String -> runCatching { JSONObject(h) }.getOrNull()
                else -> null
            }
            if (hObj != null) {
                val keys = hObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headers[k] = hObj.optString(k)
                }
            }
        }

        val urlField = json?.optString("url")?.trim().orEmpty()
        val contentField = json?.optString("content")?.trim().orEmpty()

        val imageUrls: List<String> = when {
            urlField.startsWith("pics://", ignoreCase = true) -> {
                urlField.substring(7)
                    .split("&&")
                    .map { it.trim() }
                    .filter { it.startsWith("http", ignoreCase = true) }
            }
            contentField.startsWith("pics://", ignoreCase = true) -> {
                contentField.substring(7)
                    .split("&&")
                    .map { it.trim() }
                    .filter { it.startsWith("http", ignoreCase = true) }
            }
            urlField.startsWith("[") || contentField.startsWith("[") -> {
                MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(urlField.ifEmpty { contentField }, source.baseUrl)
            }
            urlField.startsWith("http", ignoreCase = true) &&
                !urlField.substringBefore("?").endsWith(".jpg", true) &&
                !urlField.substringBefore("?").endsWith(".webp", true) &&
                !urlField.substringBefore("?").endsWith(".png", true) -> {
                val html = MangaHttp.get(urlField, headers = headers)
                MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(html, urlField)
            }
            else -> {
                MangaRuleEvaluator.extractImageUrlsFromHtmlOrText(
                    contentField.ifEmpty { urlField.ifEmpty { raw } },
                    source.baseUrl,
                )
            }
        }

        if (imageUrls.isEmpty()) error("TVBox 漫源未返回有效漫画页图片")
        val pages = imageUrls.mapIndexed { idx, img ->
            MangaPage(index = idx, imageUrl = img, headers = headers)
        }
        return MangaChapterPages(
            chapterIndex = chapter.index,
            title = chapter.title,
            pages = pages,
            sourceId = source.id,
            sourceName = source.name,
        )
    }

    private fun parseVodMangaArray(arr: JSONArray?, source: MangaSourceRecord): List<MangaBook> {
        if (arr == null) return emptyList()
        val out = ArrayList<MangaBook>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("vod_id").trim()
            val title = obj.optString("vod_name").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            out += MangaBook(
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
