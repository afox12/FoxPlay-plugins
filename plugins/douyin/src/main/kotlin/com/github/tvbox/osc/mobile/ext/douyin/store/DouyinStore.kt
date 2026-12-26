package com.github.tvbox.osc.mobile.ext.douyin.store

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAccount
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoAuthor
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoHealthStatus
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPlayerConfig
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSource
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

/**
 * 短视频模块本地持久化仓库（严格遵循壳源分离）：
 * - 初始状态为 0 内置源纯净空壳，不自动注入任何第三方短视频站点
 * - 独立管理：外部导入视频源、各源登录 Cookie 凭证、红心喜欢、五角星收藏、关注创作者、观看历史与播放器偏好
 */
object DouyinStore {
    private const val DIR_NAME = "douyin_ext"
    private const val FILE_SOURCES = "sources.json"
    private const val FILE_ACCOUNTS = "accounts.json"
    private const val FILE_LIKES = "likes.json"
    private const val FILE_BOOKMARKS = "bookmarks.json"
    private const val FILE_FOLLOWS = "followed_authors.json"
    private const val FILE_HISTORY = "history.json"
    private const val PREFS_NAME = "foxplay_douyin_prefs"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile private var initialized = false
    @Volatile private var storageDir: File? = null
    @Volatile private var appCtx: Context? = null

    private val _sources = MutableStateFlow<List<ShortVideoSource>>(emptyList())
    val sources: StateFlow<List<ShortVideoSource>> = _sources.asStateFlow()

    private val _accounts = MutableStateFlow<Map<String, ShortVideoAccount>>(emptyMap())
    val accounts: StateFlow<Map<String, ShortVideoAccount>> = _accounts.asStateFlow()

    private val _likes = MutableStateFlow<List<ShortVideoItem>>(emptyList())
    val likes: StateFlow<List<ShortVideoItem>> = _likes.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<ShortVideoItem>>(emptyList())
    val bookmarks: StateFlow<List<ShortVideoItem>> = _bookmarks.asStateFlow()

    private val _followedAuthors = MutableStateFlow<List<ShortVideoAuthor>>(emptyList())
    val followedAuthors: StateFlow<List<ShortVideoAuthor>> = _followedAuthors.asStateFlow()

    private val _history = MutableStateFlow<List<ShortVideoItem>>(emptyList())
    val history: StateFlow<List<ShortVideoItem>> = _history.asStateFlow()

    private val _playerConfig = MutableStateFlow(ShortVideoPlayerConfig())
    val playerConfig: StateFlow<ShortVideoPlayerConfig> = _playerConfig.asStateFlow()

    var showNavTab by mutableStateOf(true)
        private set
    var openAtStartup by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val ctx = context.applicationContext
            appCtx = ctx
            val dir = File(ctx.filesDir, DIR_NAME).apply { mkdirs() }
            storageDir = dir

            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            showNavTab = prefs.getBoolean("show_nav_tab", true)
            openAtStartup = prefs.getBoolean("open_at_startup", false)
            _playerConfig.value = runCatching {
                val raw = prefs.getString("player_config", null)
                if (raw.isNullOrBlank()) ShortVideoPlayerConfig() else ShortVideoPlayerConfig.fromJson(JSONObject(raw))
            }.getOrDefault(ShortVideoPlayerConfig())

            _sources.value = readJsonList(File(dir, FILE_SOURCES)) { ShortVideoSource.fromJson(it) }
                .sortedWith(compareBy<ShortVideoSource> { it.order }.thenBy { it.name })
            _accounts.value = readJsonList(File(dir, FILE_ACCOUNTS)) { ShortVideoAccount.fromJson(it) }
                .associateBy { it.sourceId }
            _likes.value = readJsonList(File(dir, FILE_LIKES)) {
                ShortVideoItem.fromJson(it, it.optString("sourceId"), it.optString("sourceName"))
            }
            _bookmarks.value = readJsonList(File(dir, FILE_BOOKMARKS)) {
                ShortVideoItem.fromJson(it, it.optString("sourceId"), it.optString("sourceName"))
            }
            _followedAuthors.value = readJsonList(File(dir, FILE_FOLLOWS)) {
                ShortVideoAuthor.fromJson(it).takeIf { a -> a.effectiveUid.isNotBlank() }
            }
            _history.value = readJsonList(File(dir, FILE_HISTORY)) {
                ShortVideoItem.fromJson(it, it.optString("sourceId"), it.optString("sourceName"))
            }
            initialized = true
        }
    }

    fun updateNavPrefs(showTab: Boolean = showNavTab, startup: Boolean = openAtStartup) {
        showNavTab = showTab
        openAtStartup = startup
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()?.apply {
            putBoolean("show_nav_tab", showTab)
            putBoolean("open_at_startup", startup)
            apply()
        }
    }

    fun updatePlayerConfig(transform: (ShortVideoPlayerConfig) -> ShortVideoPlayerConfig) {
        val updated = transform(_playerConfig.value)
        _playerConfig.value = updated
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()?.apply {
            putString("player_config", updated.toJson().toString())
            apply()
        }
    }

    fun sourceOf(sourceId: String): ShortVideoSource? =
        _sources.value.firstOrNull { it.id == sourceId }

    fun upsertSources(incoming: List<ShortVideoSource>): Int {
        if (incoming.isEmpty()) return 0
        synchronized(lock) {
            val map = LinkedHashMap<String, ShortVideoSource>()
            _sources.value.forEach { map[it.id] = it }
            var nextOrder = (_sources.value.maxOfOrNull { it.order } ?: -1) + 1
            for (src in incoming) {
                val existing = map[src.id]
                map[src.id] = if (existing != null) {
                    src.copy(
                        enabled = existing.enabled,
                        order = existing.order,
                        loginUrl = src.loginUrl.ifBlank { existing.loginUrl },
                        cookieDomains = src.cookieDomains.ifEmpty { existing.cookieDomains },
                    )
                } else {
                    src.copy(order = if (src.order > 0) src.order else nextOrder++)
                }
            }
            val list = map.values.sortedWith(compareBy<ShortVideoSource> { it.order }.thenBy { it.name })
            _sources.value = list
            persistSourcesAsync(list)
        }
        return incoming.size
    }

    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        synchronized(lock) {
            val list = _sources.value.map { if (it.id == sourceId) it.copy(enabled = enabled) else it }
            _sources.value = list
            persistSourcesAsync(list)
        }
    }

    fun deleteSource(sourceId: String) {
        synchronized(lock) {
            val list = _sources.value.filterNot { it.id == sourceId }
            _sources.value = list
            persistSourcesAsync(list)
        }
    }

    fun clearAllSources() {
        synchronized(lock) {
            _sources.value = emptyList()
            persistSourcesAsync(emptyList())
        }
    }

    fun updateSourceHealth(
        sourceId: String,
        status: ShortVideoHealthStatus,
        latencyMs: Long,
        message: String,
    ) {
        synchronized(lock) {
            val list = _sources.value.map {
                if (it.id == sourceId) {
                    it.copy(
                        healthStatus = status,
                        healthLatencyMs = latencyMs,
                        healthMessage = message,
                    )
                } else {
                    it
                }
            }
            _sources.value = list
            persistSourcesAsync(list)
        }
    }

    fun disableFailedSources(): Int {
        synchronized(lock) {
            var disabledCount = 0
            val list = _sources.value.map {
                if (it.enabled && it.healthStatus == ShortVideoHealthStatus.FAILED) {
                    disabledCount++
                    it.copy(enabled = false)
                } else {
                    it
                }
            }
            if (disabledCount > 0) {
                _sources.value = list
                persistSourcesAsync(list)
            }
            return disabledCount
        }
    }

    fun exportSourcesJson(): String {
        val arr = JSONArray()
        _sources.value.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("type", "foxplay_short_video_sources")
            .put("version", 1)
            .put("sources", arr)
            .toString(2)
    }

    // ---- Account & Cookie ----

    fun accountOf(sourceId: String): ShortVideoAccount =
        _accounts.value[sourceId] ?: ShortVideoAccount(sourceId = sourceId, updatedAt = 0L)

    fun saveAccount(account: ShortVideoAccount) {
        synchronized(lock) {
            val stamped = account.copy(updatedAt = System.currentTimeMillis())
            val map = LinkedHashMap(_accounts.value)
            map[account.sourceId] = stamped
            _accounts.value = map
            persistAccountsAsync(map.values.toList())
        }
    }

    fun clearAccount(sourceId: String) {
        synchronized(lock) {
            val map = LinkedHashMap(_accounts.value)
            map.remove(sourceId)
            _accounts.value = map
            persistAccountsAsync(map.values.toList())
        }
    }

    // ---- Likes / Bookmarks / Follows / History ----

    fun isLiked(uniqueKey: String): Boolean =
        _likes.value.any { it.uniqueKey == uniqueKey }

    fun toggleLike(item: ShortVideoItem, forceLike: Boolean = false): Boolean {
        synchronized(lock) {
            val cur = _likes.value.toMutableList()
            val idx = cur.indexOfFirst { it.uniqueKey == item.uniqueKey }
            val nowLiked: Boolean
            if (idx >= 0) {
                if (forceLike) {
                    return true
                }
                cur.removeAt(idx)
                nowLiked = false
            } else {
                cur.add(0, item.copy(watchedAtMs = System.currentTimeMillis()))
                nowLiked = true
            }
            val trimmed = cur.take(500)
            _likes.value = trimmed
            persistVideosAsync(FILE_LIKES, trimmed)
            return nowLiked
        }
    }

    fun isBookmarked(uniqueKey: String): Boolean =
        _bookmarks.value.any { it.uniqueKey == uniqueKey }

    fun toggleBookmark(item: ShortVideoItem): Boolean {
        synchronized(lock) {
            val cur = _bookmarks.value.toMutableList()
            val idx = cur.indexOfFirst { it.uniqueKey == item.uniqueKey }
            val nowSaved = if (idx >= 0) {
                cur.removeAt(idx)
                false
            } else {
                cur.add(0, item.copy(watchedAtMs = System.currentTimeMillis()))
                true
            }
            val trimmed = cur.take(500)
            _bookmarks.value = trimmed
            persistVideosAsync(FILE_BOOKMARKS, trimmed)
            return nowSaved
        }
    }

    fun isFollowingAuthor(sourceId: String, authorUid: String): Boolean {
        if (authorUid.isBlank()) return false
        return _followedAuthors.value.any {
            it.sourceId == sourceId && (it.effectiveUid == authorUid || it.id == authorUid || it.secUid == authorUid)
        }
    }

    fun toggleFollowAuthor(author: ShortVideoAuthor): Boolean {
        val uid = author.effectiveUid
        if (uid.isBlank()) return false
        synchronized(lock) {
            val cur = _followedAuthors.value.toMutableList()
            val idx = cur.indexOfFirst {
                it.sourceId == author.sourceId && (it.effectiveUid == uid || it.id == uid || it.secUid == uid)
            }
            val nowFollowed = if (idx >= 0) {
                cur.removeAt(idx)
                false
            } else {
                cur.add(0, author)
                true
            }
            _followedAuthors.value = cur
            ioScope.launch {
                val dir = storageDir ?: return@launch
                val arr = JSONArray()
                cur.forEach { arr.put(it.toJson()) }
                writeTextAtomic(File(dir, FILE_FOLLOWS), arr.toString())
            }
            return nowFollowed
        }
    }

    fun recordHistory(item: ShortVideoItem, resumeMs: Long = 0L) {
        synchronized(lock) {
            val cur = _history.value.toMutableList()
            cur.removeAll { it.uniqueKey == item.uniqueKey }
            cur.add(
                0,
                item.copy(
                    watchedAtMs = System.currentTimeMillis(),
                    resumePositionMs = resumeMs.coerceAtLeast(0L),
                ),
            )
            val trimmed = cur.take(300)
            _history.value = trimmed
            persistVideosAsync(FILE_HISTORY, trimmed)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            _history.value = emptyList()
            persistVideosAsync(FILE_HISTORY, emptyList())
        }
    }

    private fun persistSourcesAsync(list: List<ShortVideoSource>) {
        ioScope.launch {
            val dir = storageDir ?: return@launch
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            writeTextAtomic(File(dir, FILE_SOURCES), arr.toString())
        }
    }

    private fun persistAccountsAsync(list: List<ShortVideoAccount>) {
        ioScope.launch {
            val dir = storageDir ?: return@launch
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            writeTextAtomic(File(dir, FILE_ACCOUNTS), arr.toString())
        }
    }

    private fun persistVideosAsync(fileName: String, list: List<ShortVideoItem>) {
        ioScope.launch {
            val dir = storageDir ?: return@launch
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            writeTextAtomic(File(dir, fileName), arr.toString())
        }
    }

    private fun <T : Any> readJsonList(file: File, mapper: (JSONObject) -> T?): List<T> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val text = file.readText(Charsets.UTF_8).trim()
            if (text.isEmpty()) return emptyList()
            val arr = if (text.startsWith("[")) JSONArray(text) else JSONObject(text).optJSONArray("items") ?: JSONArray()
            val out = ArrayList<T>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                mapper(obj)?.let { out += it }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeTextAtomic(target: File, content: String) {
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
