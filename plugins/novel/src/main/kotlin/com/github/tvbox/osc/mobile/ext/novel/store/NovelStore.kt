package com.github.tvbox.osc.mobile.ext.novel.store

import android.content.Context
import com.github.tvbox.osc.mobile.ext.novel.model.CustomReaderFont
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBookmark
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReaderStyleConfig
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

data class SourceHealthResult(
    val ok: Boolean,
    val latencyMs: Long,
    val message: String,
)

/**
 * 小说模块持久化仓库与离线章节缓存管理：
 * - 支持千级大规模阅读 3.0 书源合集的后台流式写盘与批量健康状态更新（不阻塞主线程、不触发重复大文件序列化）
 * - 支持一键关闭/屏蔽异常书源、一键启用健康书源、搜索/阅读失败自动屏蔽死源等治理能力
 */
object NovelStore {
    private const val PREF_NAME = "foxplay_ext_novel"
    private const val KEY_SHOW_NAV_TAB = "show_nav_tab"
    private const val KEY_OPEN_AT_STARTUP = "open_at_startup"
    private const val KEY_SHELF_GRID_MODE = "shelf_grid_mode"
    private const val KEY_READER_STYLE = "reader_style"
    private const val KEY_CUSTOM_FONTS = "custom_fonts"
    private const val KEY_FANQIE_CONTENT_API = "fanqie_content_api"
    private const val KEY_AUTO_SHIELD_BAD_SOURCES = "auto_shield_bad_sources"

    @Volatile private var initialized = false
    private lateinit var storeDir: File
    private lateinit var cacheDir: File
    private lateinit var localBooksDir: File
    private lateinit var fontsDir: File
    private var appContext: Context? = null

    private val _bookshelf = MutableStateFlow<List<NovelBook>>(emptyList())
    val bookshelf: StateFlow<List<NovelBook>> = _bookshelf.asStateFlow()

    private val _history = MutableStateFlow<List<NovelBook>>(emptyList())
    val history: StateFlow<List<NovelBook>> = _history.asStateFlow()

    private val _sources = MutableStateFlow<List<NovelSourceRecord>>(emptyList())
    val sources: StateFlow<List<NovelSourceRecord>> = _sources.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<NovelBookmark>>(emptyList())
    val bookmarks: StateFlow<List<NovelBookmark>> = _bookmarks.asStateFlow()

    private val _replaceRules = MutableStateFlow<List<ReplaceRule>>(emptyList())
    val replaceRules: StateFlow<List<ReplaceRule>> = _replaceRules.asStateFlow()

    private val _readerStyle = MutableStateFlow(ReaderStyleConfig())
    val readerStyle: StateFlow<ReaderStyleConfig> = _readerStyle.asStateFlow()

    private val _customFonts = MutableStateFlow<List<CustomReaderFont>>(emptyList())
    val customFonts: StateFlow<List<CustomReaderFont>> = _customFonts.asStateFlow()

    private val _shelfGridMode = MutableStateFlow(true)
    val shelfGridMode: StateFlow<Boolean> = _shelfGridMode.asStateFlow()

    @Volatile var showNavTab: Boolean = true
        private set

    @Volatile var openAtStartup: Boolean = false
        private set

    @Volatile var fanqieContentApiTemplate: String = ""
        private set

    @Volatile var autoShieldBadSources: Boolean = false
        private set

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val ctx = context.applicationContext
        appContext = ctx
        storeDir = File(ctx.filesDir, "novel_store").apply { mkdirs() }
        cacheDir = File(ctx.filesDir, "novel_cache").apply { mkdirs() }
        localBooksDir = File(ctx.filesDir, "novel_local").apply { mkdirs() }
        fontsDir = File(ctx.filesDir, "novel_fonts").apply { mkdirs() }

        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        showNavTab = prefs.getBoolean(KEY_SHOW_NAV_TAB, true)
        openAtStartup = prefs.getBoolean(KEY_OPEN_AT_STARTUP, false)
        _shelfGridMode.value = prefs.getBoolean(KEY_SHELF_GRID_MODE, true)
        fanqieContentApiTemplate = prefs.getString(KEY_FANQIE_CONTENT_API, "").orEmpty()
        autoShieldBadSources = prefs.getBoolean(KEY_AUTO_SHIELD_BAD_SOURCES, false)

        prefs.getString(KEY_READER_STYLE, null)?.let { raw ->
            runCatching { ReaderStyleConfig.fromJson(JSONObject(raw)) }.getOrNull()?.let {
                _readerStyle.value = it
            }
        }
        prefs.getString(KEY_CUSTOM_FONTS, null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { CustomReaderFont.fromJson(it) }
                        ?.takeIf { File(it.path).isFile }
                }
            }.getOrNull()?.let { _customFonts.value = it }
        }

        _bookshelf.value = readJsonList(File(storeDir, "bookshelf.json")) { NovelBook.fromJson(it) }
            .distinctBy { it.bookKey }
            .sortedWith(compareByDescending<NovelBook> { it.pinned }.thenByDescending { maxOf(it.lastReadAt, it.addedToShelfAt) })
        _history.value = readJsonList(File(storeDir, "history.json")) { NovelBook.fromJson(it) }
            .distinctBy { it.bookKey }
            .sortedByDescending { it.lastReadAt }
        _sources.value = readJsonList(File(storeDir, "sources.json")) { NovelSourceRecord.fromJson(it) }
            .distinctBy { it.id }
        _bookmarks.value = readJsonList(File(storeDir, "bookmarks.json")) { NovelBookmark.fromJson(it) }
            .sortedByDescending { it.createdAt }
        val loadedRules = readJsonList(File(storeDir, "replace_rules.json")) { ReplaceRule.fromJson(it) }
        _replaceRules.value = loadedRules.ifEmpty { defaultReplaceRules() }

        initialized = true
    }

    fun localBooksDirectory(): File = localBooksDir
    fun fontsDirectory(): File = fontsDir

    fun setNavPreferences(showTab: Boolean = showNavTab, startup: Boolean = openAtStartup) {
        showNavTab = showTab
        openAtStartup = startup
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_SHOW_NAV_TAB, showTab)
            ?.putBoolean(KEY_OPEN_AT_STARTUP, startup)
            ?.apply()
    }

    fun setAutoShieldBadSources(enabled: Boolean) {
        autoShieldBadSources = enabled
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_AUTO_SHIELD_BAD_SOURCES, enabled)
            ?.apply()
    }

    fun setShelfGridMode(grid: Boolean) {
        _shelfGridMode.value = grid
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putBoolean(KEY_SHELF_GRID_MODE, grid)
            ?.apply()
    }

    fun setFanqieContentApi(templateUrl: String) {
        fanqieContentApiTemplate = templateUrl.trim()
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_FANQIE_CONTENT_API, fanqieContentApiTemplate)
            ?.apply()
    }

    fun updateReaderStyle(transform: (ReaderStyleConfig) -> ReaderStyleConfig) {
        val updated = transform(_readerStyle.value)
        _readerStyle.value = updated
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_READER_STYLE, updated.toJson().toString())
            ?.apply()
    }

    fun addCustomFont(font: CustomReaderFont) {
        val current = _customFonts.value.filterNot { it.path == font.path } + font
        _customFonts.value = current
        val arr = JSONArray().apply { current.forEach { put(it.toJson()) } }
        appContext?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_CUSTOM_FONTS, arr.toString())
            ?.apply()
    }

    // ---------------------------------------------------------------- Bookshelf & History

    fun findBook(bookKey: String): NovelBook? =
        _bookshelf.value.firstOrNull { it.bookKey == bookKey }
            ?: _history.value.firstOrNull { it.bookKey == bookKey }

    @Synchronized
    fun upsertBookshelf(book: NovelBook) {
        val now = System.currentTimeMillis()
        val existing = _bookshelf.value.firstOrNull { it.bookKey == book.bookKey }
        val merged = book.copy(
            inBookshelf = true,
            addedToShelfAt = existing?.addedToShelfAt?.takeIf { it > 0L } ?: book.addedToShelfAt.takeIf { it > 0L } ?: now,
            pinned = existing?.pinned ?: book.pinned,
            lastReadChapterIndex = if (book.lastReadAt > 0L) book.lastReadChapterIndex else (existing?.lastReadChapterIndex ?: book.lastReadChapterIndex),
            lastReadChapterTitle = book.lastReadChapterTitle.ifEmpty { existing?.lastReadChapterTitle.orEmpty() },
            lastReadPageIndex = if (book.lastReadAt > 0L) book.lastReadPageIndex else (existing?.lastReadPageIndex ?: book.lastReadPageIndex),
            lastReadCharOffset = if (book.lastReadAt > 0L) book.lastReadCharOffset else (existing?.lastReadCharOffset ?: book.lastReadCharOffset),
            lastReadAt = maxOf(book.lastReadAt, existing?.lastReadAt ?: 0L),
        )
        val next = (_bookshelf.value.filterNot { it.bookKey == merged.bookKey } + merged)
            .sortedWith(compareByDescending<NovelBook> { it.pinned }.thenByDescending { maxOf(it.lastReadAt, it.addedToShelfAt) })
        _bookshelf.value = next
        saveBookshelf(next)
    }

    @Synchronized
    fun replaceBookSource(oldBookKey: String, newBook: NovelBook) {
        val oldInShelf = _bookshelf.value.firstOrNull { it.bookKey == oldBookKey }
        if (oldInShelf != null) {
            val migrated = newBook.copy(
                inBookshelf = true,
                pinned = oldInShelf.pinned,
                addedToShelfAt = oldInShelf.addedToShelfAt,
                lastReadAt = System.currentTimeMillis(),
            )
            val next = (_bookshelf.value.filterNot { it.bookKey == oldBookKey || it.bookKey == migrated.bookKey } + migrated)
                .sortedWith(compareByDescending<NovelBook> { it.pinned }.thenByDescending { maxOf(it.lastReadAt, it.addedToShelfAt) })
            _bookshelf.value = next
            saveBookshelf(next)
        }
        recordReadingProgress(newBook)
    }

    @Synchronized
    fun removeFromBookshelf(bookKey: String) {
        val next = _bookshelf.value.filterNot { it.bookKey == bookKey }
        _bookshelf.value = next
        saveBookshelf(next)
    }

    @Synchronized
    fun togglePinBook(bookKey: String) {
        val next = _bookshelf.value.map {
            if (it.bookKey == bookKey) it.copy(pinned = !it.pinned) else it
        }.sortedWith(compareByDescending<NovelBook> { it.pinned }.thenByDescending { maxOf(it.lastReadAt, it.addedToShelfAt) })
        _bookshelf.value = next
        saveBookshelf(next)
    }

    @Synchronized
    fun recordReadingProgress(book: NovelBook) {
        val now = System.currentTimeMillis()
        val updated = book.copy(lastReadAt = now, unreadUpdates = 0)
        if (_bookshelf.value.any { it.bookKey == updated.bookKey }) {
            val nextShelf = _bookshelf.value.map {
                if (it.bookKey == updated.bookKey) {
                    updated.copy(
                        inBookshelf = true,
                        pinned = it.pinned,
                        addedToShelfAt = it.addedToShelfAt,
                    )
                } else it
            }.sortedWith(compareByDescending<NovelBook> { it.pinned }.thenByDescending { maxOf(it.lastReadAt, it.addedToShelfAt) })
            _bookshelf.value = nextShelf
            saveBookshelf(nextShelf)
        }
        val nextHistory = (listOf(updated) + _history.value.filterNot { it.bookKey == updated.bookKey })
            .take(120)
        _history.value = nextHistory
        writeJsonListStreaming(File(storeDir, "history.json"), nextHistory) { it.toJson().toString() }
    }

    // ---------------------------------------------------------------- Book Sources & Batch Health Governance

    @Synchronized
    fun upsertSources(incoming: List<NovelSourceRecord>): Int {
        if (incoming.isEmpty()) return 0
        val map = LinkedHashMap<String, NovelSourceRecord>()
        _sources.value.forEach { map[it.id] = it }
        var count = 0
        val now = System.currentTimeMillis()
        for (src in incoming) {
            if (src.id.isBlank()) continue
            val prev = map[src.id]
            map[src.id] = src.copy(
                enabled = prev?.enabled ?: src.enabled,
                weight = if (src.weight != 0) src.weight else (prev?.weight ?: 0),
                lastCheckOk = src.lastCheckOk ?: prev?.lastCheckOk,
                lastLatencyMs = if (src.lastLatencyMs > 0L) src.lastLatencyMs else (prev?.lastLatencyMs ?: 0L),
                lastCheckMessage = src.lastCheckMessage.ifEmpty { prev?.lastCheckMessage.orEmpty() },
                updatedAt = now,
            )
            count++
        }
        val list = map.values.toList()
        _sources.value = list
        saveSources(list)
        return count
    }

    @Synchronized
    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        val next = _sources.value.map { if (it.id == sourceId) it.copy(enabled = enabled) else it }
        _sources.value = next
        saveSources(next)
    }

    @Synchronized
    fun setSourcesEnabledBatch(sourceIds: Set<String>, enabled: Boolean): Int {
        if (sourceIds.isEmpty()) return 0
        var changed = 0
        val next = _sources.value.map { src ->
            if (src.id in sourceIds && src.enabled != enabled) {
                changed++
                src.copy(enabled = enabled)
            } else {
                src
            }
        }
        if (changed > 0) {
            _sources.value = next
            saveSources(next)
        }
        return changed
    }

    /**
     * 一键关闭 / 屏蔽所有健康检测异常的书源（保留记录不误删，搜索与换源自动跳过）
     */
    @Synchronized
    fun disableUnhealthySources(onlyInIds: Set<String>? = null): Int {
        var disabledCount = 0
        val next = _sources.value.map { src ->
            val inScope = onlyInIds == null || src.id in onlyInIds
            if (inScope && src.lastCheckOk == false && src.enabled) {
                disabledCount++
                src.copy(enabled = false)
            } else {
                src
            }
        }
        if (disabledCount > 0) {
            _sources.value = next
            saveSources(next)
        }
        return disabledCount
    }

    /**
     * 一键启用所有健康检测通过的书源
     */
    @Synchronized
    fun enableHealthySources(onlyInIds: Set<String>? = null): Int {
        var enabledCount = 0
        val next = _sources.value.map { src ->
            val inScope = onlyInIds == null || src.id in onlyInIds
            if (inScope && src.lastCheckOk == true && !src.enabled) {
                enabledCount++
                src.copy(enabled = true)
            } else {
                src
            }
        }
        if (enabledCount > 0) {
            _sources.value = next
            saveSources(next)
        }
        return enabledCount
    }

    @Synchronized
    fun updateSourceCheckResult(
        sourceId: String,
        ok: Boolean,
        latencyMs: Long,
        message: String,
        autoDisableIfFailed: Boolean = false,
        persistNow: Boolean = true,
    ) {
        val next = _sources.value.map {
            if (it.id == sourceId) {
                it.copy(
                    lastCheckOk = ok,
                    lastLatencyMs = latencyMs,
                    lastCheckMessage = message,
                    enabled = if (!ok && autoDisableIfFailed) false else it.enabled,
                )
            } else it
        }
        _sources.value = next
        if (persistNow) saveSources(next)
    }

    @Synchronized
    fun batchUpdateSourceCheckResults(
        updates: Map<String, SourceHealthResult>,
        autoDisableFailed: Boolean = false,
        persistToDisk: Boolean = true,
    ) {
        if (updates.isEmpty()) {
            if (persistToDisk) saveSources(_sources.value)
            return
        }
        val next = _sources.value.map { src ->
            val res = updates[src.id]
            if (res != null) {
                src.copy(
                    lastCheckOk = res.ok,
                    lastLatencyMs = res.latencyMs,
                    lastCheckMessage = res.message,
                    enabled = if (!res.ok && autoDisableFailed) false else src.enabled,
                )
            } else {
                src
            }
        }
        _sources.value = next
        if (persistToDisk) saveSources(next)
    }

    @Synchronized
    fun flushSourcesToDisk() {
        saveSources(_sources.value)
    }

    @Synchronized
    fun deleteSource(sourceId: String) {
        val next = _sources.value.filterNot { it.id == sourceId }
        _sources.value = next
        saveSources(next)
    }

    @Synchronized
    fun deleteInvalidSources(onlyInIds: Set<String>? = null): Int {
        val before = _sources.value.size
        val next = _sources.value.filterNot { src ->
            (onlyInIds == null || src.id in onlyInIds) && src.lastCheckOk == false
        }
        _sources.value = next
        saveSources(next)
        return before - next.size
    }

    @Synchronized
    fun clearAllSources() {
        _sources.value = emptyList()
        saveSources(emptyList())
    }

    // ---------------------------------------------------------------- Bookmarks & Replace Rules

    @Synchronized
    fun addBookmark(bookmark: NovelBookmark) {
        val next = (listOf(bookmark) + _bookmarks.value.filterNot { it.id == bookmark.id })
        _bookmarks.value = next
        writeJsonListStreaming(File(storeDir, "bookmarks.json"), next) { it.toJson().toString() }
    }

    @Synchronized
    fun removeBookmark(id: String) {
        val next = _bookmarks.value.filterNot { it.id == id }
        _bookmarks.value = next
        writeJsonListStreaming(File(storeDir, "bookmarks.json"), next) { it.toJson().toString() }
    }

    @Synchronized
    fun upsertReplaceRule(rule: ReplaceRule) {
        val next = _replaceRules.value.filterNot { it.id == rule.id } + rule
        _replaceRules.value = next
        writeJsonListStreaming(File(storeDir, "replace_rules.json"), next) { it.toJson().toString() }
    }

    @Synchronized
    fun toggleReplaceRule(id: String, enabled: Boolean) {
        val next = _replaceRules.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        _replaceRules.value = next
        writeJsonListStreaming(File(storeDir, "replace_rules.json"), next) { it.toJson().toString() }
    }

    @Synchronized
    fun deleteReplaceRule(id: String) {
        val next = _replaceRules.value.filterNot { it.id == id }
        _replaceRules.value = next
        writeJsonListStreaming(File(storeDir, "replace_rules.json"), next) { it.toJson().toString() }
    }

    // ---------------------------------------------------------------- TOC & Chapter Content Cache

    private fun bookCacheFolder(bookKey: String): File =
        File(cacheDir, NovelHttp.md5Hex(bookKey)).apply { mkdirs() }

    fun saveCachedToc(bookKey: String, chapters: List<NovelChapter>) {
        if (!::cacheDir.isInitialized || chapters.isEmpty()) return
        runCatching {
            val file = File(bookCacheFolder(bookKey), "toc.json")
            writeJsonListStreaming(file, chapters) { it.toJson().toString() }
        }
    }

    fun loadCachedToc(bookKey: String): List<NovelChapter> {
        if (!::cacheDir.isInitialized) return emptyList()
        val file = File(bookCacheFolder(bookKey), "toc.json")
        if (!file.isFile) return emptyList()
        return readJsonList(file) { NovelChapter.fromJson(it) }
    }

    fun saveCachedChapterText(bookKey: String, chapterIndex: Int, text: String) {
        if (!::cacheDir.isInitialized || text.isBlank()) return
        runCatching {
            File(bookCacheFolder(bookKey), "ch_$chapterIndex.txt").writeText(text, Charsets.UTF_8)
        }
    }

    fun loadCachedChapterText(bookKey: String, chapterIndex: Int): String? {
        if (!::cacheDir.isInitialized) return null
        val file = File(bookCacheFolder(bookKey), "ch_$chapterIndex.txt")
        return if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() } else null
    }

    fun isChapterCached(bookKey: String, chapterIndex: Int): Boolean {
        if (!::cacheDir.isInitialized) return false
        return File(bookCacheFolder(bookKey), "ch_$chapterIndex.txt").isFile
    }

    fun cachedChapterIndices(bookKey: String): Set<Int> {
        if (!::cacheDir.isInitialized) return emptySet()
        val dir = File(cacheDir, NovelHttp.md5Hex(bookKey))
        if (!dir.isDirectory) return emptySet()
        return dir.list()?.mapNotNull { name ->
            if (name.startsWith("ch_") && name.endsWith(".txt")) {
                name.removePrefix("ch_").removeSuffix(".txt").toIntOrNull()
            } else null
        }?.toSet().orEmpty()
    }

    fun totalCacheBytes(): Long {
        if (!::cacheDir.isInitialized) return 0L
        return cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clearAllChapterCaches() {
        if (!::cacheDir.isInitialized) return
        cacheDir.deleteRecursively()
        cacheDir.mkdirs()
    }

    // ---------------------------------------------------------------- Backup Export / Import

    fun exportBackupJson(): String {
        val root = JSONObject()
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("readerStyle", _readerStyle.value.toJson())
            .put("fanqieContentApi", fanqieContentApiTemplate)
            .put("bookshelf", JSONArray().apply { _bookshelf.value.forEach { put(it.toJson()) } })
            .put("sources", JSONArray().apply { _sources.value.forEach { put(it.toJson()) } })
            .put("bookmarks", JSONArray().apply { _bookmarks.value.forEach { put(it.toJson()) } })
            .put("replaceRules", JSONArray().apply { _replaceRules.value.forEach { put(it.toJson()) } })
        return root.toString(2)
    }

    @Synchronized
    fun importBackupJson(rawJson: String): String {
        val root = JSONObject(rawJson)
        root.optJSONObject("readerStyle")?.let { styleObj ->
            updateReaderStyle { ReaderStyleConfig.fromJson(styleObj) }
        }
        val fqApi = root.optString("fanqieContentApi")
        if (fqApi.isNotBlank()) setFanqieContentApi(fqApi)

        var shelfAdded = 0
        root.optJSONArray("bookshelf")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let {
                    val book = NovelBook.fromJson(it)
                    if (book.localPath.isEmpty() || File(book.localPath).isFile) {
                        upsertBookshelf(book)
                        shelfAdded++
                    }
                }
            }
        }
        var srcAdded = 0
        root.optJSONArray("sources")?.let { arr ->
            val list = (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { NovelSourceRecord.fromJson(it) }
            }
            srcAdded = upsertSources(list)
        }
        root.optJSONArray("bookmarks")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { addBookmark(NovelBookmark.fromJson(it)) }
            }
        }
        root.optJSONArray("replaceRules")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { upsertReplaceRule(ReplaceRule.fromJson(it)) }
            }
        }
        return "已恢复 $shelfAdded 本藏书、$srcAdded 个书源"
    }

    // ---------------------------------------------------------------- Streaming Disk I/O Helpers

    private fun saveBookshelf(list: List<NovelBook>) {
        if (!::storeDir.isInitialized) return
        writeJsonListStreaming(File(storeDir, "bookshelf.json"), list) { it.toJson().toString() }
    }

    private fun saveSources(list: List<NovelSourceRecord>) {
        if (!::storeDir.isInitialized) return
        writeJsonListStreaming(File(storeDir, "sources.json"), list) { it.toJson().toString() }
    }

    private fun <T> readJsonList(file: File, mapper: (JSONObject) -> T): List<T> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<T>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    runCatching { mapper(obj) }.getOrNull()?.let { out += it }
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    /**
     * 流式逐项写出 JSON 数组，避免上千个 Legado 书源合并成单个超大 String 引发 OOM 内存峰值
     */
    private fun <T> writeJsonListStreaming(file: File, items: List<T>, itemToJsonString: (T) -> String) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            BufferedWriter(OutputStreamWriter(FileOutputStream(tmp), Charsets.UTF_8), 32 * 1024).use { writer ->
                writer.write("[")
                for (i in items.indices) {
                    if (i > 0) writer.write(",")
                    writer.write(itemToJsonString(items[i]))
                }
                writer.write("]")
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun defaultReplaceRules(): List<ReplaceRule> = listOf(
        ReplaceRule(
            id = "builtin_ad_1",
            name = "清理常见催更与网址广告行",
            pattern = """(?m)^.*(请记住本书首发域名|最新网址[:：]|本章未完，点击下一页继续阅读|手机用户请浏览阅读|天才一秒记住本站地址|笔趣阁.*最快更新).*$""",
            replacement = "",
            isRegex = true,
            enabled = true,
        ),
        ReplaceRule(
            id = "builtin_ad_2",
            name = "清理多余连续空行",
            pattern = """\n{3,}""",
            replacement = "\n\n",
            isRegex = true,
            enabled = true,
        ),
    )
}
