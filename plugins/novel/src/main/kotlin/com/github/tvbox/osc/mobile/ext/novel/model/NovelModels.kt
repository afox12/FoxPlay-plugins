package com.github.tvbox.osc.mobile.ext.novel.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class NovelSourceKind(val label: String) {
    BUILTIN("内置"),
    LEGADO("阅读3.0"),
    JS("JS脚本"),
    JSON("JSON源"),
    OPDS("OPDS私有库"),
    TVBOX("TVBox书源"),
    LOCAL("本地导入");

    companion object {
        fun fromName(raw: String?): NovelSourceKind =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LEGADO
    }
}

enum class PageTurnMode(val label: String) {
    COVER("覆盖翻页"),
    SLIDE("左右滑动"),
    SCROLL("上下滚动"),
    INSTANT("极速无动画");

    companion object {
        fun fromName(raw: String?): PageTurnMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: COVER
    }
}

enum class ReaderThemePreset(
    val label: String,
    val bgArgb: Long,
    val textArgb: Long,
    val isDark: Boolean,
) {
    SYSTEM("跟随主题", 0x00000000L, 0x00000000L, false),
    PARCHMENT("羊皮宣纸", 0xFFF5EFE2L, 0xFF2C2418L, false),
    MINT("豆沙护眼", 0xFFDCECD8L, 0xFF1E2D1EL, false),
    PAPER_WHITE("素雅宣白", 0xFFFAF9F5L, 0xFF1F2329L, false),
    MIST_BLUE("天青微光", 0xFFE6EEF4L, 0xFF1D2935L, false),
    INK_DARK("水墨雾灰", 0xFF1C1E23L, 0xFFC8CCD4L, true),
    OLED_BLACK("OLED纯黑", 0xFF000000L, 0xFFAFAFB6L, true),
    CUSTOM("无极自定义", 0xFFF3EDE0L, 0xFF26211AL, false);

    companion object {
        fun fromName(raw: String?): ReaderThemePreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

enum class BuiltinFontChoice(val id: String, val label: String) {
    SANS("sans", "默认无衬线"),
    SERIF("serif", "书宋衬线"),
    ROUNDED("rounded", "现代圆体"),
    MONO("mono", "等宽排印"),
    CURSIVE("cursive", "手写雅体"),
    CUSTOM("custom", "本地字体");

    companion object {
        fun fromId(raw: String?): BuiltinFontChoice =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: SERIF
    }
}

data class ExploreCategory(
    val title: String,
    val url: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("url", url)

    companion object {
        fun fromJson(obj: JSONObject): ExploreCategory = ExploreCategory(
            title = obj.optString("title").trim(),
            url = obj.optString("url").trim(),
        )
    }
}

data class NovelSourceRecord(
    val id: String,
    val name: String,
    val group: String = "",
    val baseUrl: String = "",
    val kind: NovelSourceKind = NovelSourceKind.LEGADO,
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
    val lastCheckOk: Boolean? = null,
    val lastLatencyMs: Long = 0L,
    val lastCheckMessage: String = "",
    val exploreCategories: List<ExploreCategory> = emptyList(),
    val updatedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("group", group)
        .put("baseUrl", baseUrl)
        .put("kind", kind.name)
        .put("enabled", enabled)
        .put("searchable", searchable)
        .put("exploreEnabled", exploreEnabled)
        .put("weight", weight)
        .put("rawContent", rawContent)
        .put("importUrl", importUrl)
        .put("comment", comment)
        .put("headerJson", headerJson)
        .put("username", username)
        .put("password", password)
        .put("lastCheckOk", lastCheckOk)
        .put("lastLatencyMs", lastLatencyMs)
        .put("lastCheckMessage", lastCheckMessage)
        .put("updatedAt", updatedAt)
        .put("exploreCategories", JSONArray().apply {
            exploreCategories.forEach { put(it.toJson()) }
        })

    companion object {
        fun fromJson(obj: JSONObject): NovelSourceRecord {
            val cats = ArrayList<ExploreCategory>()
            val arr = obj.optJSONArray("exploreCategories")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { cats += ExploreCategory.fromJson(it) }
                }
            }
            val checkVal = if (obj.isNull("lastCheckOk")) null else obj.optBoolean("lastCheckOk")
            return NovelSourceRecord(
                id = obj.optString("id").trim(),
                name = obj.optString("name").trim().ifEmpty { "未命名书源" },
                group = obj.optString("group").trim(),
                baseUrl = obj.optString("baseUrl").trim(),
                kind = NovelSourceKind.fromName(obj.optString("kind")),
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
                lastCheckOk = checkVal,
                lastLatencyMs = obj.optLong("lastLatencyMs", 0L),
                lastCheckMessage = obj.optString("lastCheckMessage"),
                exploreCategories = cats,
                updatedAt = obj.optLong("updatedAt", 0L),
            )
        }
    }
}

data class NovelBook(
    val id: String,
    val sourceId: String,
    val sourceName: String,
    val title: String,
    val author: String = "",
    val coverUrl: String = "",
    val intro: String = "",
    val category: String = "",
    val status: String = "",
    val wordCount: String = "",
    val score: String = "",
    val detailUrl: String = "",
    val tocUrl: String = "",
    val latestChapterTitle: String = "",
    val totalChapters: Int = 0,
    val lastReadChapterIndex: Int = 0,
    val lastReadChapterTitle: String = "",
    val lastReadPageIndex: Int = 0,
    val lastReadCharOffset: Int = 0,
    val lastReadAt: Long = 0L,
    val addedToShelfAt: Long = 0L,
    val inBookshelf: Boolean = false,
    val pinned: Boolean = false,
    val unreadUpdates: Int = 0,
    val localPath: String = "",
    val localFormat: String = "",
    val extraJson: String = "",
) {
    val bookKey: String
        get() = "$sourceId::$id"

    val identitySignature: String
        get() = "${title.trim().lowercase(Locale.ROOT)}|${author.trim().lowercase(Locale.ROOT)}"

    val readProgressPercent: Int
        get() = if (totalChapters <= 0) 0 else (((lastReadChapterIndex + 1) * 100) / totalChapters).coerceIn(0, 100)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("sourceId", sourceId)
        .put("sourceName", sourceName)
        .put("title", title)
        .put("author", author)
        .put("coverUrl", coverUrl)
        .put("intro", intro)
        .put("category", category)
        .put("status", status)
        .put("wordCount", wordCount)
        .put("score", score)
        .put("detailUrl", detailUrl)
        .put("tocUrl", tocUrl)
        .put("latestChapterTitle", latestChapterTitle)
        .put("totalChapters", totalChapters)
        .put("lastReadChapterIndex", lastReadChapterIndex)
        .put("lastReadChapterTitle", lastReadChapterTitle)
        .put("lastReadPageIndex", lastReadPageIndex)
        .put("lastReadCharOffset", lastReadCharOffset)
        .put("lastReadAt", lastReadAt)
        .put("addedToShelfAt", addedToShelfAt)
        .put("inBookshelf", inBookshelf)
        .put("pinned", pinned)
        .put("unreadUpdates", unreadUpdates)
        .put("localPath", localPath)
        .put("localFormat", localFormat)
        .put("extraJson", extraJson)

    companion object {
        fun fromJson(obj: JSONObject): NovelBook = NovelBook(
            id = obj.optString("id"),
            sourceId = obj.optString("sourceId"),
            sourceName = obj.optString("sourceName"),
            title = obj.optString("title"),
            author = obj.optString("author"),
            coverUrl = obj.optString("coverUrl"),
            intro = obj.optString("intro"),
            category = obj.optString("category"),
            status = obj.optString("status"),
            wordCount = obj.optString("wordCount"),
            score = obj.optString("score"),
            detailUrl = obj.optString("detailUrl"),
            tocUrl = obj.optString("tocUrl"),
            latestChapterTitle = obj.optString("latestChapterTitle"),
            totalChapters = obj.optInt("totalChapters", 0),
            lastReadChapterIndex = obj.optInt("lastReadChapterIndex", 0),
            lastReadChapterTitle = obj.optString("lastReadChapterTitle"),
            lastReadPageIndex = obj.optInt("lastReadPageIndex", 0),
            lastReadCharOffset = obj.optInt("lastReadCharOffset", 0),
            lastReadAt = obj.optLong("lastReadAt", 0L),
            addedToShelfAt = obj.optLong("addedToShelfAt", 0L),
            inBookshelf = obj.optBoolean("inBookshelf", false),
            pinned = obj.optBoolean("pinned", false),
            unreadUpdates = obj.optInt("unreadUpdates", 0),
            localPath = obj.optString("localPath"),
            localFormat = obj.optString("localFormat"),
            extraJson = obj.optString("extraJson"),
        )
    }
}

data class NovelChapter(
    val index: Int,
    val id: String,
    val title: String,
    val url: String,
    val volumeName: String = "",
    val isVip: Boolean = false,
    val wordCount: Int = 0,
    val startByteOffset: Long = -1L,
    val endByteOffset: Long = -1L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("index", index)
        .put("id", id)
        .put("title", title)
        .put("url", url)
        .put("volumeName", volumeName)
        .put("isVip", isVip)
        .put("wordCount", wordCount)
        .put("startByteOffset", startByteOffset)
        .put("endByteOffset", endByteOffset)

    companion object {
        fun fromJson(obj: JSONObject, fallbackIndex: Int = 0): NovelChapter = NovelChapter(
            index = obj.optInt("index", fallbackIndex),
            id = obj.optString("id"),
            title = obj.optString("title"),
            url = obj.optString("url"),
            volumeName = obj.optString("volumeName"),
            isVip = obj.optBoolean("isVip", false),
            wordCount = obj.optInt("wordCount", 0),
            startByteOffset = obj.optLong("startByteOffset", -1L),
            endByteOffset = obj.optLong("endByteOffset", -1L),
        )
    }
}

data class NovelChapterContent(
    val chapterIndex: Int,
    val title: String,
    val paragraphs: List<String>,
    val sourceId: String,
    val sourceName: String,
    val isPreviewOrLocked: Boolean = false,
) {
    val plainText: String
        get() = paragraphs.joinToString("\n")
}

data class NovelBookmark(
    val id: String,
    val bookKey: String,
    val bookTitle: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val charOffset: Int,
    val snippet: String,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("bookKey", bookKey)
        .put("bookTitle", bookTitle)
        .put("chapterIndex", chapterIndex)
        .put("chapterTitle", chapterTitle)
        .put("charOffset", charOffset)
        .put("snippet", snippet)
        .put("note", note)
        .put("createdAt", createdAt)

    companion object {
        fun fromJson(obj: JSONObject): NovelBookmark = NovelBookmark(
            id = obj.optString("id"),
            bookKey = obj.optString("bookKey"),
            bookTitle = obj.optString("bookTitle"),
            chapterIndex = obj.optInt("chapterIndex", 0),
            chapterTitle = obj.optString("chapterTitle"),
            charOffset = obj.optInt("charOffset", 0),
            snippet = obj.optString("snippet"),
            note = obj.optString("note"),
            createdAt = obj.optLong("createdAt", 0L),
        )
    }
}

data class ReplaceRule(
    val id: String,
    val name: String,
    val pattern: String,
    val replacement: String = "",
    val isRegex: Boolean = true,
    val scope: String = "",
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("pattern", pattern)
        .put("replacement", replacement)
        .put("isRegex", isRegex)
        .put("scope", scope)
        .put("enabled", enabled)

    companion object {
        fun fromJson(obj: JSONObject): ReplaceRule = ReplaceRule(
            id = obj.optString("id"),
            name = obj.optString("name"),
            pattern = obj.optString("pattern"),
            replacement = obj.optString("replacement"),
            isRegex = obj.optBoolean("isRegex", true),
            scope = obj.optString("scope"),
            enabled = obj.optBoolean("enabled", true),
        )
    }
}

data class CustomReaderFont(
    val name: String,
    val path: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("path", path)

    companion object {
        fun fromJson(obj: JSONObject): CustomReaderFont = CustomReaderFont(
            name = obj.optString("name"),
            path = obj.optString("path"),
        )
    }
}

data class ReaderStyleConfig(
    val preset: ReaderThemePreset = ReaderThemePreset.PARCHMENT,
    val customBgArgb: Long = 0xFFF3EDE0L,
    val customTextArgb: Long = 0xFF26211AL,
    val fontSizeSp: Float = 18.5f,
    val fontWeight: Int = 420,
    val fontChoice: BuiltinFontChoice = BuiltinFontChoice.SERIF,
    val activeCustomFontPath: String = "",
    val lineHeightMultiplier: Float = 1.68f,
    val paragraphSpacingDp: Float = 10f,
    val letterSpacingSp: Float = 0.4f,
    val horizontalPaddingDp: Float = 20f,
    val verticalPaddingDp: Float = 16f,
    val firstLineIndent: Boolean = true,
    val pageTurnMode: PageTurnMode = PageTurnMode.SCROLL,
    val volumeKeyPageTurn: Boolean = true,
    val keepScreenOn: Boolean = true,
    val customBrightness: Float = -1f, // < 0 means follow system brightness
    val warmFilterAlpha: Float = 0f,   // 0..0.55 eye-care amber overlay
    val showStatusFooter: Boolean = true,
    val autoPurifyAds: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("preset", preset.name)
        .put("customBgArgb", customBgArgb)
        .put("customTextArgb", customTextArgb)
        .put("fontSizeSp", fontSizeSp.toDouble())
        .put("fontWeight", fontWeight)
        .put("fontChoice", fontChoice.id)
        .put("activeCustomFontPath", activeCustomFontPath)
        .put("lineHeightMultiplier", lineHeightMultiplier.toDouble())
        .put("paragraphSpacingDp", paragraphSpacingDp.toDouble())
        .put("letterSpacingSp", letterSpacingSp.toDouble())
        .put("horizontalPaddingDp", horizontalPaddingDp.toDouble())
        .put("verticalPaddingDp", verticalPaddingDp.toDouble())
        .put("firstLineIndent", firstLineIndent)
        .put("pageTurnMode", pageTurnMode.name)
        .put("volumeKeyPageTurn", volumeKeyPageTurn)
        .put("keepScreenOn", keepScreenOn)
        .put("customBrightness", customBrightness.toDouble())
        .put("warmFilterAlpha", warmFilterAlpha.toDouble())
        .put("showStatusFooter", showStatusFooter)
        .put("autoPurifyAds", autoPurifyAds)

    companion object {
        fun fromJson(obj: JSONObject): ReaderStyleConfig = ReaderStyleConfig(
            preset = ReaderThemePreset.fromName(obj.optString("preset", ReaderThemePreset.PARCHMENT.name)),
            customBgArgb = obj.optLong("customBgArgb", 0xFFF3EDE0L),
            customTextArgb = obj.optLong("customTextArgb", 0xFF26211AL),
            fontSizeSp = obj.optDouble("fontSizeSp", 18.5).toFloat().coerceIn(13f, 36f),
            fontWeight = obj.optInt("fontWeight", 420).coerceIn(200, 900),
            fontChoice = BuiltinFontChoice.fromId(obj.optString("fontChoice", BuiltinFontChoice.SERIF.id)),
            activeCustomFontPath = obj.optString("activeCustomFontPath"),
            lineHeightMultiplier = obj.optDouble("lineHeightMultiplier", 1.68).toFloat().coerceIn(1.2f, 2.5f),
            paragraphSpacingDp = obj.optDouble("paragraphSpacingDp", 10.0).toFloat().coerceIn(0f, 32f),
            letterSpacingSp = obj.optDouble("letterSpacingSp", 0.4).toFloat().coerceIn(-0.5f, 4f),
            horizontalPaddingDp = obj.optDouble("horizontalPaddingDp", 20.0).toFloat().coerceIn(10f, 48f),
            verticalPaddingDp = obj.optDouble("verticalPaddingDp", 16.0).toFloat().coerceIn(8f, 44f),
            firstLineIndent = obj.optBoolean("firstLineIndent", true),
            pageTurnMode = PageTurnMode.fromName(obj.optString("pageTurnMode", PageTurnMode.SCROLL.name)),
            volumeKeyPageTurn = obj.optBoolean("volumeKeyPageTurn", true),
            keepScreenOn = obj.optBoolean("keepScreenOn", true),
            customBrightness = obj.optDouble("customBrightness", -1.0).toFloat().coerceIn(-1f, 1f),
            warmFilterAlpha = obj.optDouble("warmFilterAlpha", 0.0).toFloat().coerceIn(0f, 0.55f),
            showStatusFooter = obj.optBoolean("showStatusFooter", true),
            autoPurifyAds = obj.optBoolean("autoPurifyAds", true),
        )
    }
}

data class AlternativeSourceMatch(
    val book: NovelBook,
    val matchedChapterIndex: Int,
    val matchedChapterTitle: String,
    val totalChapters: Int,
    val latencyMs: Long,
)
