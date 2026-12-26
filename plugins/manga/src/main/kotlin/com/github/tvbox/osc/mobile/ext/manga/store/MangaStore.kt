package com.github.tvbox.osc.mobile.ext.manga.store

import android.content.Context
import android.content.SharedPreferences
import com.github.tvbox.osc.mobile.ext.manga.model.MangaBook
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapter
import com.github.tvbox.osc.mobile.ext.manga.model.MangaChapterPages
import com.github.tvbox.osc.mobile.ext.manga.model.MangaReaderConfig
import com.github.tvbox.osc.mobile.ext.manga.model.MangaSourceRecord
import com.github.tvbox.osc.mobile.ext.manga.network.MangaHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MangaHealthResult(
    val sourceId: String,
    val ok: Boolean,
    val latencyMs: Long,
    val error: String = "",
)

/**
 * 漫画模块持久化存储中心：
 * - 书架、阅读历史、阅读器配置、导航开关
 * - 千级图源合集全后台异步落盘（绝不阻塞主线程）
 * - 目录缓存、章节页列表缓存、磁盘图片缓存与本地 CBZ/ZIP/EPUB 归档目录
 */
object MangaStore {
    private const val PREFS_NAME = "foxplay_ext_manga_prefs"
    private const val KEY_SHOW_NAV_TAB = "show_nav_tab"
    private const val KEY_OPEN_AT_STARTUP = "open_at_startup"
    private const val KEY_SHELF_GRID_MODE = "shelf_grid_mode"
    private const val KEY_READER_CONFIG = "reader_config_json"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileLock = Any()

    @Volatile private var initialized = false
    private lateinit var prefs: SharedPreferences
    private lateinit var rootDir: File
    private lateinit var tocCacheDir: File
    private lateinit var pageListCacheDir: File
    private lateinit var imgCacheDir: File
    private lateinit var localArchivesDir: File

    private val _bookshelf = MutableStateFlow<List<MangaBook>>(emptyList())
    val bookshelf: StateFlow<List<MangaBook>> = _bookshelf.asStateFlow()

    private val _history = MutableStateFlow<List<MangaBook>>(emptyList())
    val history: StateFlow<List<MangaBook>> = _history.asStateFlow()

    private val _sources = MutableStateFlow<List<MangaSourceRecord>>(emptyList())
    val sources: StateFlow<List<MangaSourceRecord>> = _sources.asStateFlow()

    private val _readerConfig = MutableStateFlow(MangaReaderConfig())
    val readerConfig: StateFlow<MangaReaderConfig> = _readerConfig.asStateFlow()

    private val _shelfGridMode = MutableStateFlow(true)
    val shelfGridMode: StateFlow<Boolean> = _shelfGridMode.asStateFlow()

    private val _activeReaderBook = MutableStateFlow<MangaBook?>(null)
    val activeReaderBook: StateFlow<MangaBook?> = _activeReaderBook.asStateFlow()

    var showNavTab: Boolean
        get() = if (::prefs.isInitialized) prefs.getBoolean(KEY_SHOW_NAV_TAB, true) else true
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_SHOW_NAV_TAB, value).apply()
        }

    var openAtStartup: Boolean
        get() = if (::prefs.isInitialized) prefs.getBoolean(KEY_OPEN_AT_STARTUP, false) else false
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_OPEN_AT_STARTUP, value).apply()
        }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            rootDir = File(appCtx.filesDir, "manga_ext").apply { mkdirs() }
            tocCacheDir = File(rootDir, "toc_cache").apply { mkdirs() }
            pageListCacheDir = File(rootDir, "pages_cache").apply { mkdirs() }
            imgCacheDir = File(rootDir, "img_cache").apply { mkdirs() }
            localArchivesDir = File(rootDir, "local_archives").apply { mkdirs() }

            _shelfGridMode.value = prefs.getBoolean(KEY_SHELF_GRID_MODE, true)
            prefs.getString(KEY_READER_CONFIG, null)?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()?.let { obj ->
                    _readerConfig.value = MangaReaderConfig.fromJson(obj)
                }
            }
            _bookshelf.value = sortShelf(readBookListFile(File(rootDir, "bookshelf.json")))
            _history.value = readBookListFile(File(rootDir, "history.json")).sortedByDescending { it.lastReadAt }

            // Load external user-imported sources (shell-source separation: zero built-in hardcoded sources)
            val sourcesFile = File(rootDir, "sources.json")
            if (sourcesFile.isFile && sourcesFile.length() > 256 * 1024) {
                ioScope.launch {
                    _sources.value = readSourceListFile(sourcesFile)
                }
            } else {
                _sources.value = readSourceListFile(sourcesFile)
            }
            initialized = true
        }
    }

    fun openReader(book: MangaBook) {
        val shelfExisting = findInBookshelf(book.mangaKey)
        val merged = if (shelfExisting != null) {
            shelfExisting.copy(
                coverUrl = book.coverUrl.ifBlank { shelfExisting.coverUrl },
                coverHeaders = book.coverHeaders.ifEmpty { shelfExisting.coverHeaders },
                detailUrl = book.detailUrl.ifBlank { shelfExisting.detailUrl },
                tocUrl = book.tocUrl.ifBlank { shelfExisting.tocUrl },
                unreadUpdates = 0,
            )
        } else {
            book
        }
        if (shelfExisting != null && shelfExisting.unreadUpdates > 0) {
            upsertBookshelf(merged)
        }
        _activeReaderBook.value = merged
    }

    fun closeReader() {
        _activeReaderBook.value = null
    }

    fun imageCacheDirectory(): File = imgCacheDir
    fun localArchivesDirectory(): File = localArchivesDir

    fun setShelfGridMode(grid: Boolean) {
        _shelfGridMode.value = grid
        if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_SHELF_GRID_MODE, grid).apply()
    }

    fun updateReaderConfig(transform: (MangaReaderConfig) -> MangaReaderConfig) {
        val updated = transform(_readerConfig.value)
        _readerConfig.value = updated
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_READER_CONFIG, updated.toJson().toString()).apply()
        }
    }

    // ─────────────────────── Bookshelf & History ───────────────────────

    fun findInBookshelf(mangaKey: String): MangaBook? =
        _bookshelf.value.firstOrNull { it.mangaKey == mangaKey }

    fun upsertBookshelf(book: MangaBook) {
        val now = System.currentTimeMillis()
        val current = _bookshelf.value.toMutableList()
        val idx = current.indexOfFirst { it.mangaKey == book.mangaKey }
        val normalized = if (idx >= 0) {
            val old = current[idx]
            book.copy(
                inBookshelf = true,
                pinned = book.pinned || old.pinned,
                addedAt = if (old.addedAt > 0L) old.addedAt else now,
                lastReadAt = maxOf(book.lastReadAt, old.lastReadAt),
                lastReadChapterIndex = if (book.lastReadAt >= old.lastReadAt) book.lastReadChapterIndex else old.lastReadChapterIndex,
                lastReadChapterTitle = if (book.lastReadAt >= old.lastReadAt && book.lastReadChapterTitle.isNotBlank()) book.lastReadChapterTitle else old.lastReadChapterTitle,
                lastReadPageIndex = if (book.lastReadAt >= old.lastReadAt) book.lastReadPageIndex else old.lastReadPageIndex,
            )
        } else {
            book.copy(
                inBookshelf = true,
                addedAt = if (book.addedAt > 0L) book.addedAt else now,
            )
        }
        if (idx >= 0) current[idx] = normalized else current.add(0, normalized)
        val sorted = sortShelf(current)
        _bookshelf.value = sorted
        persistBooksAsync("bookshelf.json", sorted)
    }

    fun removeFromBookshelf(mangaKey: String) {
        val filtered = _bookshelf.value.filterNot { it.mangaKey == mangaKey }
        _bookshelf.value = filtered
        persistBooksAsync("bookshelf.json", filtered)
    }

    fun togglePinned(mangaKey: String) {
        val updated = _bookshelf.value.map {
            if (it.mangaKey == mangaKey) it.copy(pinned = !it.pinned) else it
        }
        val sorted = sortShelf(updated)
        _bookshelf.value = sorted
        persistBooksAsync("bookshelf.json", sorted)
    }

    fun replaceBookshelfSource(oldMangaKey: String, newBook: MangaBook) {
        val current = _bookshelf.value.toMutableList()
        val idx = current.indexOfFirst { it.mangaKey == oldMangaKey }
        if (idx >= 0) {
            val old = current[idx]
            current[idx] = newBook.copy(
                inBookshelf = true,
                pinned = old.pinned,
                addedAt = old.addedAt,
                lastReadAt = System.currentTimeMillis(),
            )
            val sorted = sortShelf(current)
            _bookshelf.value = sorted
            persistBooksAsync("bookshelf.json", sorted)
        }
    }

    fun saveReadingProgress(
        book: MangaBook,
        chapterIndex: Int,
        chapterTitle: String,
        pageIndex: Int,
        totalChapters: Int,
    ) {
        val now = System.currentTimeMillis()
        val shelfItem = findInBookshelf(book.mangaKey)
        if (shelfItem != null) {
            val updatedShelfItem = shelfItem.copy(
                lastReadChapterIndex = chapterIndex,
                lastReadChapterTitle = chapterTitle,
                lastReadPageIndex = pageIndex,
                totalChapters = if (totalChapters > 0) totalChapters else shelfItem.totalChapters,
                unreadUpdates = 0,
                lastReadAt = now,
            )
            val list = _bookshelf.value.map { if (it.mangaKey == book.mangaKey) updatedShelfItem else it }
            val sorted = sortShelf(list)
            _bookshelf.value = sorted
            persistBooksAsync("bookshelf.json", sorted)
        }

        val histEntry = (shelfItem ?: book).copy(
            inBookshelf = shelfItem != null,
            lastReadChapterIndex = chapterIndex,
            lastReadChapterTitle = chapterTitle,
            lastReadPageIndex = pageIndex,
            totalChapters = if (totalChapters > 0) totalChapters else book.totalChapters,
            lastReadAt = now,
        )
        val histList = _history.value.filterNot { it.mangaKey == book.mangaKey }.toMutableList()
        histList.add(0, histEntry)
        val trimmed = histList.take(120)
        _history.value = trimmed
        persistBooksAsync("history.json", trimmed)
    }

    fun clearHistory() {
        _history.value = emptyList()
        persistBooksAsync("history.json", emptyList())
    }

    private fun sortShelf(list: List<MangaBook>): List<MangaBook> =
        list.sortedWith(
            compareByDescending<MangaBook> { it.pinned }
                .thenByDescending { maxOf(it.lastReadAt, it.addedAt) },
        )

    // ─────────────────────── Sources Management ───────────────────────

    fun upsertSources(imported: List<MangaSourceRecord>): Int {
        if (imported.isEmpty()) return 0
        val map = LinkedHashMap<String, MangaSourceRecord>()
        _sources.value.forEach { map[it.id] = it }
        imported.forEach { inc ->
            val old = map[inc.id]
            map[inc.id] = if (old != null) {
                inc.copy(
                    enabled = old.enabled,
                    lastCheckOk = old.lastCheckOk,
                    lastLatencyMs = old.lastLatencyMs,
                    lastError = old.lastError,
                )
            } else {
                inc
            }
        }
        val merged = map.values.toList()
        _sources.value = merged
        persistSourcesAsync(merged)
        return imported.size
    }

    fun upsertSingleSource(source: MangaSourceRecord) {
        val current = _sources.value.toMutableList()
        val idx = current.indexOfFirst { it.id == source.id }
        if (idx >= 0) current[idx] = source else current.add(0, source)
        _sources.value = current
        persistSourcesAsync(current)
    }

    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        val updated = _sources.value.map { if (it.id == sourceId) it.copy(enabled = enabled) else it }
        _sources.value = updated
        persistSourcesAsync(updated)
    }

    fun applyHealthBatch(results: List<MangaHealthResult>, autoDisableFailed: Boolean) {
        if (results.isEmpty()) return
        val byId = results.associateBy { it.sourceId }
        val updated = _sources.value.map { src ->
            val r = byId[src.id] ?: return@map src
            src.copy(
                lastCheckOk = r.ok,
                lastLatencyMs = r.latencyMs,
                lastError = r.error,
                enabled = if (!r.ok && autoDisableFailed) false else src.enabled,
            )
        }
        _sources.value = updated
        persistSourcesAsync(updated)
    }

    fun disableAllUnhealthySources(): Int {
        var count = 0
        val updated = _sources.value.map {
            if (it.lastCheckOk == false && it.enabled) {
                count++
                it.copy(enabled = false)
            } else {
                it
            }
        }
        if (count > 0) {
            _sources.value = updated
            persistSourcesAsync(updated)
        }
        return count
    }

    fun enableAllHealthySources(): Int {
        var count = 0
        val updated = _sources.value.map {
            if (it.lastCheckOk == true && !it.enabled) {
                count++
                it.copy(enabled = true)
            } else {
                it
            }
        }
        if (count > 0) {
            _sources.value = updated
            persistSourcesAsync(updated)
        }
        return count
    }

    fun deleteUnhealthySources(): Int {
        val before = _sources.value.size
        val remaining = _sources.value.filterNot { it.lastCheckOk == false }
        val removed = before - remaining.size
        if (removed > 0) {
            _sources.value = remaining
            persistSourcesAsync(remaining)
        }
        return removed
    }

    fun deleteSource(sourceId: String) {
        val remaining = _sources.value.filterNot { it.id == sourceId }
        _sources.value = remaining
        persistSourcesAsync(remaining)
    }

    fun exportSourcesJson(): String {
        val arr = JSONArray()
        _sources.value.forEach { arr.put(it.toJson()) }
        return arr.toString(2)
    }

    // ─────────────────────── TOC & Chapter Page-List Disk Cache ───────────────────────

    fun saveCachedToc(mangaKey: String, chapters: List<MangaChapter>) {
        if (!::tocCacheDir.isInitialized || chapters.isEmpty()) return
        val file = File(tocCacheDir, MangaHttp.md5Hex(mangaKey) + ".json")
        ioScope.launch {
            runCatching {
                val arr = JSONArray()
                chapters.forEach { arr.put(it.toJson()) }
                synchronized(fileLock) { file.writeText(arr.toString(), Charsets.UTF_8) }
            }
        }
    }

    fun loadCachedToc(mangaKey: String): List<MangaChapter> {
        if (!::tocCacheDir.isInitialized) return emptyList()
        val file = File(tocCacheDir, MangaHttp.md5Hex(mangaKey) + ".json")
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = synchronized(fileLock) { file.readText(Charsets.UTF_8) }
            val arr = JSONArray(raw)
            val out = ArrayList<MangaChapter>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out += MangaChapter.fromJson(it) }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun saveCachedChapterPages(mangaKey: String, chapterIndex: Int, chapterPages: MangaChapterPages) {
        if (!::pageListCacheDir.isInitialized || chapterPages.pages.isEmpty()) return
        val dir = File(pageListCacheDir, MangaHttp.md5Hex(mangaKey)).apply { mkdirs() }
        val file = File(dir, "ch_${chapterIndex}.json")
        ioScope.launch {
            runCatching {
                synchronized(fileLock) { file.writeText(chapterPages.toJson().toString(), Charsets.UTF_8) }
            }
        }
    }

    fun loadCachedChapterPages(mangaKey: String, chapterIndex: Int): MangaChapterPages? {
        if (!::pageListCacheDir.isInitialized) return null
        val file = File(File(pageListCacheDir, MangaHttp.md5Hex(mangaKey)), "ch_${chapterIndex}.json")
        if (!file.isFile) return null
        return runCatching {
            val raw = synchronized(fileLock) { file.readText(Charsets.UTF_8) }
            MangaChapterPages.fromJson(JSONObject(raw)).takeIf { it.pages.isNotEmpty() }
        }.getOrNull()
    }

    fun totalCacheBytes(): Long {
        if (!::rootDir.isInitialized) return 0L
        var sum = 0L
        listOf(tocCacheDir, pageListCacheDir, imgCacheDir).forEach { dir ->
            dir.walkTopDown().forEach { f -> if (f.isFile) sum += f.length() }
        }
        return sum
    }

    fun clearAllCaches() {
        if (!::rootDir.isInitialized) return
        listOf(tocCacheDir, pageListCacheDir, imgCacheDir).forEach { dir ->
            runCatching {
                dir.deleteRecursively()
                dir.mkdirs()
            }
        }
    }

    // ─────────────────────── Private File IO ───────────────────────

    private fun persistBooksAsync(fileName: String, list: List<MangaBook>) {
        if (!::rootDir.isInitialized) return
        val snapshot = list.toList()
        ioScope.launch {
            runCatching {
                val arr = JSONArray()
                snapshot.forEach { arr.put(it.toJson()) }
                val target = File(rootDir, fileName)
                val tmp = File(rootDir, "$fileName.tmp")
                synchronized(fileLock) {
                    tmp.writeText(arr.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(arr.toString(), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }
    }

    private fun persistSourcesAsync(list: List<MangaSourceRecord>) {
        if (!::rootDir.isInitialized) return
        val snapshot = list.toList()
        ioScope.launch {
            runCatching {
                val arr = JSONArray()
                snapshot.forEach { arr.put(it.toJson()) }
                val target = File(rootDir, "sources.json")
                val tmp = File(rootDir, "sources.json.tmp")
                synchronized(fileLock) {
                    tmp.writeText(arr.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(arr.toString(), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }
    }

    private fun readBookListFile(file: File): List<MangaBook> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = synchronized(fileLock) { file.readText(Charsets.UTF_8) }
            val arr = JSONArray(raw)
            val out = ArrayList<MangaBook>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out += MangaBook.fromJson(it) }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun readSourceListFile(file: File): List<MangaSourceRecord> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = synchronized(fileLock) { file.readText(Charsets.UTF_8) }
            val arr = JSONArray(raw)
            val out = ArrayList<MangaSourceRecord>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out += MangaSourceRecord.fromJson(it) }
            }
            out
        }.getOrDefault(emptyList())
    }
}
