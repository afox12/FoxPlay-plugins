package com.github.tvbox.osc.mobile.ext.manga.model

import org.json.JSONArray
import org.json.JSONObject

enum class MangaSourceKind(val label: String) {
    LEGADO("阅读3.0图源"),
    JS("JS图源"),
    KOMGA_OPDS("Komga/OPDS"),
    TVBOX("TVBox漫源"),
    LOCAL("本地导入"),
}

data class MangaExploreCategory(
    val title: String,
    val url: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("url", url)

    companion object {
        fun fromJson(obj: JSONObject): MangaExploreCategory = MangaExploreCategory(
            title = obj.optString("title"),
            url = obj.optString("url"),
        )
    }
}

data class MangaSourceRecord(
    val id: String,
    val name: String,
    val group: String = "",
    val baseUrl: String = "",
    val kind: MangaSourceKind = MangaSourceKind.LEGADO,
    val enabled: Boolean = true,
    val searchable: Boolean = true,
    val exploreEnabled: Boolean = true,
    val weight: Int = 0,
    val rawContent: String = "",
    val importUrl: String = "",
    val comment: String = "",
    val headerJson: String = "",
    val username: String = "",
    val password: String = "",
    val apiKey: String = "",
    val exploreCategories: List<MangaExploreCategory> = emptyList(),
    val lastCheckOk: Boolean? = null,
    val lastLatencyMs: Long = 0L,
    val lastError: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("group", group)
        put("baseUrl", baseUrl)
        put("kind", kind.name)
        put("enabled", enabled)
        put("searchable", searchable)
        put("exploreEnabled", exploreEnabled)
        put("weight", weight)
        put("rawContent", rawContent)
        put("importUrl", importUrl)
        put("comment", comment)
        put("headerJson", headerJson)
        put("username", username)
        put("password", password)
        put("apiKey", apiKey)
        if (lastCheckOk != null) put("lastCheckOk", lastCheckOk)
        put("lastLatencyMs", lastLatencyMs)
        put("lastError", lastError)
        val catArr = JSONArray()
        exploreCategories.forEach { catArr.put(it.toJson()) }
        put("exploreCategories", catArr)
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaSourceRecord {
            val cats = ArrayList<MangaExploreCategory>()
            val arr = obj.optJSONArray("exploreCategories")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { cats += MangaExploreCategory.fromJson(it) }
                }
            }
            val kindRaw = obj.optString("kind", MangaSourceKind.LEGADO.name)
            val parsedKind = runCatching { MangaSourceKind.valueOf(kindRaw) }.getOrDefault(MangaSourceKind.LEGADO)
            return MangaSourceRecord(
                id = obj.optString("id"),
                name = obj.optString("name"),
                group = obj.optString("group"),
                baseUrl = obj.optString("baseUrl"),
                kind = parsedKind,
                enabled = obj.optBoolean("enabled", true),
                searchable = obj.optBoolean("searchable", true),
                exploreEnabled = obj.optBoolean("exploreEnabled", true),
                weight = obj.optInt("weight", 0),
                rawContent = obj.optString("rawContent"),
                importUrl = obj.optString("importUrl"),
                comment = obj.optString("comment"),
                headerJson = obj.optString("headerJson"),
                username = obj.optString("username"),
                password = obj.optString("password"),
                apiKey = obj.optString("apiKey"),
                exploreCategories = cats,
                lastCheckOk = if (obj.has("lastCheckOk")) obj.optBoolean("lastCheckOk") else null,
                lastLatencyMs = obj.optLong("lastLatencyMs", 0L),
                lastError = obj.optString("lastError"),
            )
        }
    }
}

data class MangaBook(
    val id: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val author: String = "",
    val coverUrl: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
    val intro: String = "",
    val category: String = "",
    val region: String = "",
    val status: String = "",
    val score: String = "",
    val detailUrl: String = "",
    val tocUrl: String = "",
    val latestChapterTitle: String = "",
    val totalChapters: Int = 0,
    val inBookshelf: Boolean = false,
    val pinned: Boolean = false,
    val unreadUpdates: Int = 0,
    val lastReadChapterIndex: Int = 0,
    val lastReadChapterTitle: String = "",
    val lastReadPageIndex: Int = 0,
    val lastReadAt: Long = 0L,
    val addedAt: Long = 0L,
    val localPath: String = "",
    val localFormat: String = "",
    val extraJson: String = "",
) {
    val mangaKey: String get() = "${sourceId}::${id}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("sourceId", sourceId)
        put("sourceName", sourceName)
        put("title", title)
        put("author", author)
        put("coverUrl", coverUrl)
        if (coverHeaders.isNotEmpty()) {
            val hObj = JSONObject()
            coverHeaders.forEach { (k, v) -> hObj.put(k, v) }
            put("coverHeaders", hObj)
        }
        put("intro", intro)
        put("category", category)
        put("region", region)
        put("status", status)
        put("score", score)
        put("detailUrl", detailUrl)
        put("tocUrl", tocUrl)
        put("latestChapterTitle", latestChapterTitle)
        put("totalChapters", totalChapters)
        put("inBookshelf", inBookshelf)
        put("pinned", pinned)
        put("unreadUpdates", unreadUpdates)
        put("lastReadChapterIndex", lastReadChapterIndex)
        put("lastReadChapterTitle", lastReadChapterTitle)
        put("lastReadPageIndex", lastReadPageIndex)
        put("lastReadAt", lastReadAt)
        put("addedAt", addedAt)
        put("localPath", localPath)
        put("localFormat", localFormat)
        put("extraJson", extraJson)
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaBook {
            val headersMap = LinkedHashMap<String, String>()
            obj.optJSONObject("coverHeaders")?.let { hObj ->
                val keys = hObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headersMap[k] = hObj.optString(k)
                }
            }
            return MangaBook(
                id = obj.optString("id"),
                sourceId = obj.optString("sourceId"),
                sourceName = obj.optString("sourceName"),
                title = obj.optString("title"),
                author = obj.optString("author"),
                coverUrl = obj.optString("coverUrl"),
                coverHeaders = headersMap,
                intro = obj.optString("intro"),
                category = obj.optString("category"),
                region = obj.optString("region"),
                status = obj.optString("status"),
                score = obj.optString("score"),
                detailUrl = obj.optString("detailUrl"),
                tocUrl = obj.optString("tocUrl"),
                latestChapterTitle = obj.optString("latestChapterTitle"),
                totalChapters = obj.optInt("totalChapters", 0),
                inBookshelf = obj.optBoolean("inBookshelf", false),
                pinned = obj.optBoolean("pinned", false),
                unreadUpdates = obj.optInt("unreadUpdates", 0),
                lastReadChapterIndex = obj.optInt("lastReadChapterIndex", 0),
                lastReadChapterTitle = obj.optString("lastReadChapterTitle"),
                lastReadPageIndex = obj.optInt("lastReadPageIndex", 0),
                lastReadAt = obj.optLong("lastReadAt", 0L),
                addedAt = obj.optLong("addedAt", 0L),
                localPath = obj.optString("localPath"),
                localFormat = obj.optString("localFormat"),
                extraJson = obj.optString("extraJson"),
            )
        }
    }
}

data class MangaChapter(
    val index: Int,
    val id: String,
    val title: String,
    val url: String,
    val volumeName: String = "",
    val updateTime: String = "",
    val isVip: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("id", id)
        put("title", title)
        put("url", url)
        put("volumeName", volumeName)
        put("updateTime", updateTime)
        put("isVip", isVip)
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaChapter = MangaChapter(
            index = obj.optInt("index", 0),
            id = obj.optString("id"),
            title = obj.optString("title"),
            url = obj.optString("url"),
            volumeName = obj.optString("volumeName"),
            updateTime = obj.optString("updateTime"),
            isVip = obj.optBoolean("isVip", false),
        )
    }
}

data class MangaPage(
    val index: Int,
    val imageUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val localArchivePath: String = "",
    val archiveEntryName: String = "",
    val widthHint: Int = 0,
    val heightHint: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("imageUrl", imageUrl)
        if (headers.isNotEmpty()) {
            val h = JSONObject()
            headers.forEach { (k, v) -> h.put(k, v) }
            put("headers", h)
        }
        put("localArchivePath", localArchivePath)
        put("archiveEntryName", archiveEntryName)
        put("widthHint", widthHint)
        put("heightHint", heightHint)
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaPage {
            val hMap = LinkedHashMap<String, String>()
            obj.optJSONObject("headers")?.let { hObj ->
                val keys = hObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    hMap[k] = hObj.optString(k)
                }
            }
            return MangaPage(
                index = obj.optInt("index", 0),
                imageUrl = obj.optString("imageUrl"),
                headers = hMap,
                localArchivePath = obj.optString("localArchivePath"),
                archiveEntryName = obj.optString("archiveEntryName"),
                widthHint = obj.optInt("widthHint", 0),
                heightHint = obj.optInt("heightHint", 0),
            )
        }
    }
}

data class MangaChapterPages(
    val chapterIndex: Int,
    val title: String,
    val pages: List<MangaPage>,
    val sourceId: String = "",
    val sourceName: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("chapterIndex", chapterIndex)
        put("title", title)
        put("sourceId", sourceId)
        put("sourceName", sourceName)
        val arr = JSONArray()
        pages.forEach { arr.put(it.toJson()) }
        put("pages", arr)
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaChapterPages {
            val list = ArrayList<MangaPage>()
            val arr = obj.optJSONArray("pages")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { list += MangaPage.fromJson(it) }
                }
            }
            return MangaChapterPages(
                chapterIndex = obj.optInt("chapterIndex", 0),
                title = obj.optString("title"),
                pages = list,
                sourceId = obj.optString("sourceId"),
                sourceName = obj.optString("sourceName"),
            )
        }
    }
}

data class MangaAlternativeMatch(
    val source: MangaSourceRecord,
    val book: MangaBook,
    val chapters: List<MangaChapter>,
    val matchedChapterIndex: Int,
    val latencyMs: Long,
)

enum class MangaReadMode(val label: String, val subtitle: String) {
    WEBTOON_VERTICAL("条漫连读", "上下无缝跨章滚动"),
    PAGED_LTR("左右翻页", "国漫/欧美左向右"),
    PAGED_RTL("日漫右翻", "传统日漫右向左"),
    PAGED_INSTANT("极速翻页", "点击无动画瞬切"),
}

enum class MangaImageFit(val label: String) {
    FIT_WIDTH("宽度撑满"),
    FIT_CONTAIN("整页适应"),
    FIT_HEIGHT("高度撑满"),
}

enum class MangaCanvasBg(val label: String, val bgArgb: Long, val fgArgb: Long) {
    PURE_BLACK("纯黑沉浸", 0xFF000000L, 0xFFE8ECF2L),
    CHARCOAL("暗夜炭灰", 0xFF14161AL, 0xFFE5E9F0L),
    PAPER_WHITE("纯净白纸", 0xFFF7F7F8L, 0xFF1E2229L),
    WARM_SEPIA("暖杏护眼", 0xFFF3EAD8L, 0xFF2B241BL),
}

data class MangaReaderConfig(
    val readMode: MangaReadMode = MangaReadMode.WEBTOON_VERTICAL,
    val imageFit: MangaImageFit = MangaImageFit.FIT_WIDTH,
    val canvasBg: MangaCanvasBg = MangaCanvasBg.PURE_BLACK,
    val stripGapDp: Int = 0,
    val horizontalPaddingDp: Int = 0,
    val volumeKeyTurn: Boolean = true,
    val tapZoneTurn: Boolean = true,
    val keepScreenOn: Boolean = true,
    val showFloatingStatus: Boolean = true,
    val preloadChaptersAhead: Int = 3,
    val customBrightness: Float = -1f, // -1f follows system brightness
    val warmEyeCare: Float = 0f,       // 0f..0.6f
    val nightDim: Float = 0f,          // 0f..0.55f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("readMode", readMode.name)
        put("imageFit", imageFit.name)
        put("canvasBg", canvasBg.name)
        put("stripGapDp", stripGapDp)
        put("horizontalPaddingDp", horizontalPaddingDp)
        put("volumeKeyTurn", volumeKeyTurn)
        put("tapZoneTurn", tapZoneTurn)
        put("keepScreenOn", keepScreenOn)
        put("showFloatingStatus", showFloatingStatus)
        put("preloadChaptersAhead", preloadChaptersAhead)
        put("customBrightness", customBrightness.toDouble())
        put("warmEyeCare", warmEyeCare.toDouble())
        put("nightDim", nightDim.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): MangaReaderConfig {
            val mode = runCatching { MangaReadMode.valueOf(obj.optString("readMode")) }
                .getOrDefault(MangaReadMode.WEBTOON_VERTICAL)
            val fit = runCatching { MangaImageFit.valueOf(obj.optString("imageFit")) }
                .getOrDefault(MangaImageFit.FIT_WIDTH)
            val bg = runCatching { MangaCanvasBg.valueOf(obj.optString("canvasBg")) }
                .getOrDefault(MangaCanvasBg.PURE_BLACK)
            return MangaReaderConfig(
                readMode = mode,
                imageFit = fit,
                canvasBg = bg,
                stripGapDp = obj.optInt("stripGapDp", 0).coerceIn(0, 20),
                horizontalPaddingDp = obj.optInt("horizontalPaddingDp", 0).coerceIn(0, 36),
                volumeKeyTurn = obj.optBoolean("volumeKeyTurn", true),
                tapZoneTurn = obj.optBoolean("tapZoneTurn", true),
                keepScreenOn = obj.optBoolean("keepScreenOn", true),
                showFloatingStatus = obj.optBoolean("showFloatingStatus", true),
                preloadChaptersAhead = obj.optInt("preloadChaptersAhead", 3).coerceIn(1, 6),
                customBrightness = obj.optDouble("customBrightness", -1.0).toFloat(),
                warmEyeCare = obj.optDouble("warmEyeCare", 0.0).toFloat().coerceIn(0f, 0.6f),
                nightDim = obj.optDouble("nightDim", 0.0).toFloat().coerceIn(0f, 0.55f),
            )
        }
    }
}
