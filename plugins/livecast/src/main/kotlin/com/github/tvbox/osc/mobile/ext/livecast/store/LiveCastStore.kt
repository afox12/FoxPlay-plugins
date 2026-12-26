package com.github.tvbox.osc.mobile.ext.livecast.store

import android.content.Context
import android.content.SharedPreferences
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformAccount
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlatformSource
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayerConfig
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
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

data class LiveSourceHealthResult(
    val sourceId: String,
    val ok: Boolean,
    val latencyMs: Long,
    val error: String = "",
)

/**
 * 聚合直播模块持久化中心（严格遵循壳源分离）：
 * - 初始状态为 0 内置第三方直播源的纯净空壳，所有平台源（虎牙、斗鱼、B站、抖音、CC、YY、Twitch、M3U 等）均作为可插拔源包按需导入、更新、启停与卸载
 * - 持久化管理：已导入平台源列表、各平台账号 Cookie、关注主播列表（支持置顶与实时开播状态更新）、观看历史、直播间播放器与弹幕偏好配置
 */
object LiveCastStore {
    private const val PREFS_NAME = "foxplay_ext_livecast_prefs"
    private const val KEY_SHOW_NAV_TAB = "show_nav_tab"
    private const val KEY_OPEN_AT_STARTUP = "open_at_startup"
    private const val KEY_AUTO_SHIELD_BAD = "auto_shield_bad_sources"
    private const val KEY_PLAYER_CONFIG = "player_config_json"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileLock = Any()

    @Volatile private var initialized = false
    private lateinit var prefs: SharedPreferences
    private lateinit var rootDir: File

    private val _sources = MutableStateFlow<List<LivePlatformSource>>(emptyList())
    val sources: StateFlow<List<LivePlatformSource>> = _sources.asStateFlow()

    private val _accounts = MutableStateFlow<Map<String, LivePlatformAccount>>(emptyMap())
    val accounts: StateFlow<Map<String, LivePlatformAccount>> = _accounts.asStateFlow()

    private val _follows = MutableStateFlow<List<LiveRoomItem>>(emptyList())
    val follows: StateFlow<List<LiveRoomItem>> = _follows.asStateFlow()

    private val _history = MutableStateFlow<List<LiveRoomItem>>(emptyList())
    val history: StateFlow<List<LiveRoomItem>> = _history.asStateFlow()

    private val _playerConfig = MutableStateFlow(LivePlayerConfig())
    val playerConfig: StateFlow<LivePlayerConfig> = _playerConfig.asStateFlow()

    private val _activeRoom = MutableStateFlow<LiveRoomItem?>(null)
    val activeRoom: StateFlow<LiveRoomItem?> = _activeRoom.asStateFlow()

    private val _minimized = MutableStateFlow(false)
    val minimized: StateFlow<Boolean> = _minimized.asStateFlow()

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

    var autoShieldBadSources: Boolean
        get() = if (::prefs.isInitialized) prefs.getBoolean(KEY_AUTO_SHIELD_BAD, false) else false
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_AUTO_SHIELD_BAD, value).apply()
        }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            rootDir = File(appCtx.filesDir, "livecast_ext").apply { mkdirs() }

            prefs.getString(KEY_PLAYER_CONFIG, null)?.let { raw ->
                runCatching { LivePlayerConfig.fromJson(JSONObject(raw)) }.getOrNull()?.let {
                    _playerConfig.value = it
                }
            }

            _sources.value = sortSources(readSourcesFile(File(rootDir, "sources.json")))
            _accounts.value = readAccountsFile(File(rootDir, "accounts.json"))
            _follows.value = sortFollows(readRoomsFile(File(rootDir, "follows.json")))
            _history.value = readRoomsFile(File(rootDir, "history.json"))
                .sortedByDescending { it.lastWatchedAt }

            initialized = true
        }
    }

    // ---------------------- 直播间激活与小窗状态 ----------------------

    fun openRoom(room: LiveRoomItem) {
        _minimized.value = false
        val followed = _follows.value.firstOrNull { it.roomKey == room.roomKey }
        val merged = if (followed != null) {
            room.copy(
                pinned = followed.pinned,
                followedAt = followed.followedAt,
                coverUrl = room.coverUrl.ifBlank { followed.coverUrl },
                streamerAvatar = room.streamerAvatar.ifBlank { followed.streamerAvatar },
            )
        } else {
            room
        }
        _activeRoom.value = merged
        recordHistory(merged)
    }

    fun minimizeRoom() {
        if (_activeRoom.value != null) {
            _minimized.value = true
        }
    }

    fun expandMinimizedRoom() {
        if (_activeRoom.value != null) {
            _minimized.value = false
        }
    }

    fun closeRoom() {
        _minimized.value = false
        _activeRoom.value = null
    }

    fun updatePlayerConfig(transform: (LivePlayerConfig) -> LivePlayerConfig) {
        val next = transform(_playerConfig.value)
        _playerConfig.value = next
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_PLAYER_CONFIG, next.toJson().toString()).apply()
        }
    }

    // ---------------------- 平台源管理 ----------------------

    fun enabledSources(): List<LivePlatformSource> = _sources.value.filter { it.enabled }

    fun sourceOf(sourceId: String): LivePlatformSource? =
        _sources.value.firstOrNull { it.id == sourceId }

    fun upsertSources(incoming: List<LivePlatformSource>): Int {
        if (incoming.isEmpty()) return 0
        val map = LinkedHashMap<String, LivePlatformSource>()
        _sources.value.forEach { map[it.id] = it }
        var count = 0
        for (item in incoming) {
            val existing = map[item.id]
            map[item.id] = if (existing != null) {
                item.copy(
                    enabled = existing.enabled,
                    priority = if (item.priority != 0) item.priority else existing.priority,
                    lastCheckOk = existing.lastCheckOk,
                    lastLatencyMs = existing.lastLatencyMs,
                    lastError = existing.lastError,
                )
            } else {
                item
            }
            count++
        }
        val next = sortSources(map.values.toList())
        _sources.value = next
        saveSourcesAsync(next)
        return count
    }

    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        val next = _sources.value.map { if (it.id == sourceId) it.copy(enabled = enabled) else it }
        _sources.value = next
        saveSourcesAsync(next)
    }

    fun bumpSourcePriority(sourceId: String, delta: Int) {
        val next = sortSources(
            _sources.value.map {
                if (it.id == sourceId) it.copy(priority = (it.priority + delta).coerceIn(-99, 999)) else it
            },
        )
        _sources.value = next
        saveSourcesAsync(next)
    }

    fun deleteSource(sourceId: String) {
        val next = _sources.value.filterNot { it.id == sourceId }
        _sources.value = next
        saveSourcesAsync(next)
    }

    fun applyHealthResults(results: List<LiveSourceHealthResult>, autoDisableFailed: Boolean) {
        if (results.isEmpty()) return
        val byId = results.associateBy { it.sourceId }
        val next = _sources.value.map { src ->
            val r = byId[src.id] ?: return@map src
            src.copy(
                lastCheckOk = r.ok,
                lastLatencyMs = r.latencyMs,
                lastError = if (r.ok) "" else r.error,
                enabled = if (!r.ok && autoDisableFailed) false else src.enabled,
            )
        }
        _sources.value = next
        saveSourcesAsync(next)
    }

    fun disableUnhealthySources(): Int {
        var disabled = 0
        val next = _sources.value.map { src ->
            if (src.lastCheckOk == false && src.enabled) {
                disabled++
                src.copy(enabled = false)
            } else {
                src
            }
        }
        if (disabled > 0) {
            _sources.value = next
            saveSourcesAsync(next)
        }
        return disabled
    }

    fun enableHealthySources(): Int {
        var enabled = 0
        val next = _sources.value.map { src ->
            if (src.lastCheckOk == true && !src.enabled) {
                enabled++
                src.copy(enabled = true)
            } else {
                src
            }
        }
        if (enabled > 0) {
            _sources.value = next
            saveSourcesAsync(next)
        }
        return enabled
    }

    fun deleteUnhealthySources(): Int {
        val before = _sources.value.size
        val next = _sources.value.filterNot { it.lastCheckOk == false }
        val removed = before - next.size
        if (removed > 0) {
            _sources.value = next
            saveSourcesAsync(next)
        }
        return removed
    }

    fun clearAllSources() {
        _sources.value = emptyList()
        saveSourcesAsync(emptyList())
    }

    fun exportSourcesJson(): String {
        val arr = JSONArray()
        _sources.value.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("type", "foxplay_livecast_sources")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("sources", arr)
            .toString(2)
    }

    // ---------------------- 平台账号 Cookie 管理 ----------------------

    fun accountOf(sourceId: String): LivePlatformAccount =
        _accounts.value[sourceId] ?: LivePlatformAccount(sourceId = sourceId)

    fun saveAccount(account: LivePlatformAccount) {
        val map = LinkedHashMap(_accounts.value)
        if (account.cookie.isBlank() && account.extraHeaders.isEmpty()) {
            map.remove(account.sourceId)
        } else {
            map[account.sourceId] = account.copy(updatedAt = System.currentTimeMillis())
        }
        _accounts.value = map
        saveAccountsAsync(map)
    }

    fun clearAccount(sourceId: String) {
        val map = LinkedHashMap(_accounts.value)
        if (map.remove(sourceId) != null) {
            _accounts.value = map
            saveAccountsAsync(map)
        }
    }

    // ---------------------- 关注列表与观看历史 ----------------------

    fun isFollowed(roomKey: String): Boolean = _follows.value.any { it.roomKey == roomKey }

    fun toggleFollow(room: LiveRoomItem): Boolean {
        val existing = _follows.value.firstOrNull { it.roomKey == room.roomKey }
        return if (existing != null) {
            val next = _follows.value.filterNot { it.roomKey == room.roomKey }
            _follows.value = next
            saveRoomsAsync("follows.json", next)
            false
        } else {
            val added = room.copy(followedAt = System.currentTimeMillis())
            val next = sortFollows(listOf(added) + _follows.value)
            _follows.value = next
            saveRoomsAsync("follows.json", next)
            true
        }
    }

    fun togglePinFollow(roomKey: String) {
        val next = sortFollows(
            _follows.value.map {
                if (it.roomKey == roomKey) it.copy(pinned = !it.pinned) else it
            },
        )
        _follows.value = next
        saveRoomsAsync("follows.json", next)
    }

    fun updateFollowLiveStatuses(refreshedByKey: Map<String, LiveRoomItem>) {
        if (refreshedByKey.isEmpty()) return
        val next = sortFollows(
            _follows.value.map { item ->
                val fresh = refreshedByKey[item.roomKey] ?: return@map item
                item.copy(
                    title = fresh.title.ifBlank { item.title },
                    streamerName = fresh.streamerName.ifBlank { item.streamerName },
                    streamerAvatar = fresh.streamerAvatar.ifBlank { item.streamerAvatar },
                    coverUrl = fresh.coverUrl.ifBlank { item.coverUrl },
                    categoryName = fresh.categoryName.ifBlank { item.categoryName },
                    onlineCount = fresh.onlineCount,
                    onlineCountText = fresh.onlineCountText,
                    isLive = fresh.isLive,
                )
            },
        )
        _follows.value = next
        saveRoomsAsync("follows.json", next)
    }

    private fun recordHistory(room: LiveRoomItem) {
        val entry = room.copy(lastWatchedAt = System.currentTimeMillis())
        val next = (listOf(entry) + _history.value.filterNot { it.roomKey == room.roomKey })
            .take(150)
        _history.value = next
        saveRoomsAsync("history.json", next)
    }

    fun clearHistory() {
        _history.value = emptyList()
        saveRoomsAsync("history.json", emptyList())
    }

    // ---------------------- 内部序列化与排序 ----------------------

    private fun sortSources(list: List<LivePlatformSource>): List<LivePlatformSource> =
        list.sortedWith(compareByDescending<LivePlatformSource> { it.priority }.thenBy { it.name })

    private fun sortFollows(list: List<LiveRoomItem>): List<LiveRoomItem> =
        list.sortedWith(
            compareByDescending<LiveRoomItem> { it.pinned }
                .thenByDescending { it.isLive }
                .thenByDescending { it.followedAt },
        )

    private fun readSourcesFile(file: File): List<LivePlatformSource> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { LivePlatformSource.fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }

    private fun readAccountsFile(file: File): Map<String, LivePlatformAccount> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val map = LinkedHashMap<String, LivePlatformAccount>()
            for (i in 0 until arr.length()) {
                val acc = arr.optJSONObject(i)?.let { LivePlatformAccount.fromJson(it) } ?: continue
                map[acc.sourceId] = acc
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun readRoomsFile(file: File): List<LiveRoomItem> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let { LiveRoomItem.fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveSourcesAsync(list: List<LivePlatformSource>) {
        if (!::rootDir.isInitialized) return
        ioScope.launch {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            writeAtomic(File(rootDir, "sources.json"), arr.toString())
        }
    }

    private fun saveAccountsAsync(map: Map<String, LivePlatformAccount>) {
        if (!::rootDir.isInitialized) return
        ioScope.launch {
            val arr = JSONArray()
            map.values.forEach { arr.put(it.toJson()) }
            writeAtomic(File(rootDir, "accounts.json"), arr.toString())
        }
    }

    private fun saveRoomsAsync(fileName: String, list: List<LiveRoomItem>) {
        if (!::rootDir.isInitialized) return
        ioScope.launch {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            writeAtomic(File(rootDir, fileName), arr.toString())
        }
    }

    private fun writeAtomic(target: File, content: String) {
        synchronized(fileLock) {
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
}
