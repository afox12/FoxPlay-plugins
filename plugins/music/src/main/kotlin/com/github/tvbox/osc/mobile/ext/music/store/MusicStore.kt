package com.github.tvbox.osc.mobile.ext.music.store

import android.content.Context
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.CustomAudioSource
import com.github.tvbox.osc.mobile.ext.music.model.CustomSourceKind
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.PlayRepeatMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MusicPreferencesState(
    val showNavTab: Boolean = true,
    val openAtStartup: Boolean = false,
    val showGlobalMiniPlayer: Boolean = true,
    val autoFallbackSource: Boolean = true,
    val preferredQuality: AudioQuality = AudioQuality.HIGH,
    val repeatMode: PlayRepeatMode = PlayRepeatMode.LOOP_ALL,
    val wordByWordLyric: Boolean = true,
    val desktopLyricEnabled: Boolean = false,
    val desktopLyricLocked: Boolean = false,
    val desktopLyricY: Int = -1,
    val statusBarLyricEnabled: Boolean = false,
    val statusBarTopOverlay: Boolean = true,
    val statusBarLyricOffsetX: Float = 0f,
    val statusBarLyricOffsetY: Float = 0f,
    val statusBarLyricWidthFraction: Float = 0.46f,
    val notificationFavoriteEnabled: Boolean = true,
    val favoriteAutoTopOnPlay: Boolean = false,
    // 歌词六维无极样式配置（透明度 / 字号 / 颜色 / 字体 / 粗细 / 描边）
    val lyricAlpha: Float = 0.96f,
    val inAppLyricFontSp: Float = 18.5f,
    val desktopLyricFontSp: Float = 18.0f,
    val statusBarLyricFontSp: Float = 12.0f,
    val lyricPlayedColor: Int = 0xFF38BDF8.toInt(),
    val lyricUnplayedColor: Int = 0xFFE2E8F0.toInt(),
    val lyricStrokeColor: Int = 0xCC000000.toInt(),
    val lyricFontFamily: String = "sans", // sans | serif | rounded | mono | cursive | custom
    val customFontPath: String = "",
    val lyricFontWeight: Int = 600, // 100..900
    val lyricStrokeWidthDp: Float = 0.0f, // 默认 0 无粗黑描边，支持 0.0..3.0 无极调节
)

object MusicStore {
    private val lock = Any()
    @Volatile private var rootDir: File? = null

    private val _prefs = MutableStateFlow(MusicPreferencesState())
    val prefs: StateFlow<MusicPreferencesState> = _prefs.asStateFlow()

    private val _accounts = MutableStateFlow<Map<String, MusicAccount>>(emptyMap())
    val accounts: StateFlow<Map<String, MusicAccount>> = _accounts.asStateFlow()

    private val _customSources = MutableStateFlow<List<CustomAudioSource>>(emptyList())
    val customSources: StateFlow<List<CustomAudioSource>> = _customSources.asStateFlow()

    private val _favorites = MutableStateFlow<List<MusicTrack>>(emptyList())
    val favorites: StateFlow<List<MusicTrack>> = _favorites.asStateFlow()

    private val _history = MutableStateFlow<List<MusicTrack>>(emptyList())
    val history: StateFlow<List<MusicTrack>> = _history.asStateFlow()

    fun init(context: Context) {
        if (rootDir != null) return
        synchronized(lock) {
            if (rootDir != null) return
            val dir = File(context.applicationContext.filesDir, "ext_music").apply { mkdirs() }
            rootDir = dir
            loadAll(dir)
        }
    }

    val showNavTab: Boolean get() = _prefs.value.showNavTab
    val openAtStartup: Boolean get() = _prefs.value.openAtStartup

    fun updatePrefs(transform: (MusicPreferencesState) -> MusicPreferencesState) {
        synchronized(lock) {
            _prefs.update(transform)
            savePrefs()
        }
    }

    fun account(platformId: String): MusicAccount =
        _accounts.value[platformId] ?: MusicAccount(platformId = platformId)

    fun saveAccount(account: MusicAccount) {
        synchronized(lock) {
            val next = LinkedHashMap(_accounts.value)
            next[account.platformId] = account.copy(updatedAt = System.currentTimeMillis())
            _accounts.value = next
            saveAccounts()
        }
    }

    fun logoutAccount(platformId: String) {
        synchronized(lock) {
            val current = _accounts.value[platformId] ?: return
            val next = LinkedHashMap(_accounts.value)
            // Keep optional self-hosted API base URL when logging out Netease/QQ
            if (platformId == "subsonic") {
                next.remove(platformId)
            } else {
                next[platformId] = MusicAccount(platformId = platformId, apiBaseUrl = current.apiBaseUrl)
            }
            _accounts.value = next
            saveAccounts()
        }
    }

    fun upsertCustomSource(source: CustomAudioSource) {
        synchronized(lock) {
            val current = _customSources.value.toMutableList()
            val idx = current.indexOfFirst { it.id == source.id }
            if (idx >= 0) current[idx] = source else current.add(source)
            _customSources.value = current.sortedBy { it.priority }
            saveCustomSources()
        }
    }

    fun toggleCustomSource(id: String, enabled: Boolean) {
        synchronized(lock) {
            _customSources.value = _customSources.value.map {
                if (it.id == id) it.copy(enabled = enabled) else it
            }
            saveCustomSources()
        }
    }

    fun removeCustomSource(id: String) {
        synchronized(lock) {
            _customSources.value = _customSources.value.filterNot { it.id == id }
            saveCustomSources()
        }
    }

    fun isFavorite(track: MusicTrack): Boolean =
        _favorites.value.any { it.uniqueKey == track.uniqueKey }

    fun toggleFavorite(track: MusicTrack): Boolean {
        synchronized(lock) {
            val current = _favorites.value.toMutableList()
            val idx = current.indexOfFirst { it.uniqueKey == track.uniqueKey }
            val added = if (idx >= 0) {
                current.removeAt(idx)
                false
            } else {
                current.add(0, track)
                true
            }
            _favorites.value = current
            saveTrackList("favorites.json", current)
            return added
        }
    }

    fun clearFavorites() {
        synchronized(lock) {
            _favorites.value = emptyList()
            saveTrackList("favorites.json", emptyList())
        }
    }

    fun bumpFavoriteToTopIfPresent(track: MusicTrack) {
        if (!_prefs.value.favoriteAutoTopOnPlay) return
        synchronized(lock) {
            val current = _favorites.value
            val idx = current.indexOfFirst { it.uniqueKey == track.uniqueKey }
            if (idx > 0) {
                val mutable = current.toMutableList()
                val item = mutable.removeAt(idx)
                mutable.add(0, item)
                _favorites.value = mutable
                saveTrackList("favorites.json", mutable)
            }
        }
    }

    fun exportFavoritesJson(): String = encodeTracks(_favorites.value).toString(2)

    fun importFavoritesJson(rawJson: String): Int {
        val parsed = decodeTracks(JSONArray(rawJson.trim()))
        if (parsed.isEmpty()) return 0
        synchronized(lock) {
            val existingKeys = _favorites.value.mapTo(HashSet()) { it.uniqueKey }
            val added = parsed.filter { it.uniqueKey !in existingKeys }
            if (added.isNotEmpty()) {
                val merged = added + _favorites.value
                _favorites.value = merged
                saveTrackList("favorites.json", merged)
            }
            return added.size
        }
    }

    fun recordHistory(track: MusicTrack) {
        synchronized(lock) {
            val current = _history.value.filterNot { it.uniqueKey == track.uniqueKey }.toMutableList()
            current.add(0, track)
            val trimmed = current.take(200)
            _history.value = trimmed
            saveTrackList("history.json", trimmed)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            _history.value = emptyList()
            saveTrackList("history.json", emptyList())
        }
    }

    data class QueueSnapshot(
        val tracks: List<MusicTrack>,
        val currentIndex: Int,
        val miniBarDismissed: Boolean = false,
    )

    fun saveQueueSnapshot(
        queue: List<MusicTrack>,
        currentIndex: Int,
        miniBarDismissed: Boolean = false,
    ) {
        val dir = rootDir ?: return
        runCatching {
            val root = JSONObject()
                .put("currentIndex", currentIndex)
                .put("miniBarDismissed", miniBarDismissed)
                .put("tracks", encodeTracks(queue.take(500)))
            writeAtomic(File(dir, "queue.json"), root.toString())
        }
    }

    fun loadQueueSnapshot(): QueueSnapshot {
        val dir = rootDir ?: return QueueSnapshot(emptyList(), -1, false)
        val file = File(dir, "queue.json")
        if (!file.isFile) return QueueSnapshot(emptyList(), -1, false)
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val tracks = decodeTracks(obj.optJSONArray("tracks") ?: JSONArray())
            val idx = obj.optInt("currentIndex", 0).coerceIn(-1, tracks.lastIndex)
            val dismissed = obj.optBoolean("miniBarDismissed", false)
            QueueSnapshot(tracks, idx, dismissed)
        }.getOrDefault(QueueSnapshot(emptyList(), -1, false))
    }

    private fun loadAll(dir: File) {
        runCatching {
            val prefsFile = File(dir, "prefs.json")
            if (prefsFile.isFile) {
                val obj = JSONObject(prefsFile.readText(Charsets.UTF_8))
                _prefs.value = MusicPreferencesState(
                    showNavTab = obj.optBoolean("showNavTab", true),
                    openAtStartup = obj.optBoolean("openAtStartup", false),
                    showGlobalMiniPlayer = obj.optBoolean("showGlobalMiniPlayer", true),
                    autoFallbackSource = obj.optBoolean("autoFallbackSource", true),
                    preferredQuality = AudioQuality.fromCode(obj.optString("preferredQuality", "320k")),
                    repeatMode = runCatching { PlayRepeatMode.valueOf(obj.optString("repeatMode")) }
                        .getOrDefault(PlayRepeatMode.LOOP_ALL),
                    wordByWordLyric = obj.optBoolean("wordByWordLyric", true),
                    desktopLyricEnabled = obj.optBoolean("desktopLyricEnabled", false),
                    desktopLyricLocked = obj.optBoolean("desktopLyricLocked", false),
                    desktopLyricY = obj.optInt("desktopLyricY", -1),
                    statusBarLyricEnabled = obj.optBoolean("statusBarLyricEnabled", false),
                    statusBarTopOverlay = obj.optBoolean("statusBarTopOverlay", true),
                    statusBarLyricOffsetX = obj.optDouble("statusBarLyricOffsetX", 0.0).toFloat().coerceIn(-160f, 160f),
                    statusBarLyricOffsetY = obj.optDouble("statusBarLyricOffsetY", 0.0).toFloat().coerceIn(-20f, 36f),
                    statusBarLyricWidthFraction = obj.optDouble("statusBarLyricWidthFraction", 0.46).toFloat().coerceIn(0.22f, 0.85f),
                    notificationFavoriteEnabled = obj.optBoolean("notificationFavoriteEnabled", true),
                    favoriteAutoTopOnPlay = obj.optBoolean("favoriteAutoTopOnPlay", false),
                    lyricAlpha = obj.optDouble("lyricAlpha", 0.96).toFloat().coerceIn(0.15f, 1.0f),
                    inAppLyricFontSp = obj.optDouble("inAppLyricFontSp", 18.5).toFloat().coerceIn(12f, 34f),
                    desktopLyricFontSp = obj.optDouble("desktopLyricFontSp", 18.0).toFloat().coerceIn(12f, 34f),
                    statusBarLyricFontSp = obj.optDouble("statusBarLyricFontSp", 12.0).toFloat().coerceIn(9f, 18f),
                    lyricPlayedColor = obj.optInt("lyricPlayedColor", 0xFF38BDF8.toInt()),
                    lyricUnplayedColor = obj.optInt("lyricUnplayedColor", 0xFFE2E8F0.toInt()),
                    lyricStrokeColor = obj.optInt("lyricStrokeColor", 0xCC000000.toInt()),
                    lyricFontFamily = obj.optString("lyricFontFamily", "sans").ifBlank { "sans" },
                    customFontPath = obj.optString("customFontPath", ""),
                    lyricFontWeight = obj.optInt("lyricFontWeight", 600).coerceIn(100, 900),
                    lyricStrokeWidthDp = obj.optDouble("lyricStrokeWidthDp", 0.0).toFloat().coerceIn(0f, 3.0f),
                )
            }
        }
        runCatching {
            val accFile = File(dir, "accounts.json")
            if (accFile.isFile) {
                val arr = JSONArray(accFile.readText(Charsets.UTF_8))
                val map = LinkedHashMap<String, MusicAccount>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val acc = MusicAccount(
                        platformId = o.getString("platformId"),
                        nickname = o.optString("nickname"),
                        avatarUrl = o.optString("avatarUrl"),
                        userId = o.optString("userId"),
                        vipLabel = o.optString("vipLabel"),
                        cookie = o.optString("cookie"),
                        apiBaseUrl = o.optString("apiBaseUrl"),
                        username = o.optString("username"),
                        secret = o.optString("secret"),
                        updatedAt = o.optLong("updatedAt", 0L),
                    )
                    map[acc.platformId] = acc
                }
                _accounts.value = map
            }
        }
        runCatching {
            val srcFile = File(dir, "custom_sources.json")
            if (srcFile.isFile) {
                val arr = JSONArray(srcFile.readText(Charsets.UTF_8))
                val list = ArrayList<CustomAudioSource>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val platforms = ArrayList<String>()
                    val pArr = o.optJSONArray("supportedPlatforms")
                    if (pArr != null) {
                        for (j in 0 until pArr.length()) platforms += pArr.getString(j)
                    }
                    list += CustomAudioSource(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        version = o.optString("version", "1.0.0"),
                        author = o.optString("author"),
                        description = o.optString("description"),
                        kind = runCatching { CustomSourceKind.valueOf(o.optString("kind", "JS")) }
                            .getOrDefault(CustomSourceKind.JS),
                        enabled = o.optBoolean("enabled", true),
                        priority = o.optInt("priority", i),
                        supportedPlatforms = platforms.ifEmpty { listOf("*") },
                        content = o.getString("content"),
                        importUrl = o.optString("importUrl"),
                    )
                }
                _customSources.value = list.sortedBy { it.priority }
            }
        }
        runCatching {
            val favFile = File(dir, "favorites.json")
            if (favFile.isFile) _favorites.value = decodeTracks(JSONArray(favFile.readText(Charsets.UTF_8)))
        }
        runCatching {
            val histFile = File(dir, "history.json")
            if (histFile.isFile) _history.value = decodeTracks(JSONArray(histFile.readText(Charsets.UTF_8)))
        }
    }

    private fun savePrefs() {
        val dir = rootDir ?: return
        val p = _prefs.value
        val obj = JSONObject()
            .put("showNavTab", p.showNavTab)
            .put("openAtStartup", p.openAtStartup)
            .put("showGlobalMiniPlayer", p.showGlobalMiniPlayer)
            .put("autoFallbackSource", p.autoFallbackSource)
            .put("preferredQuality", p.preferredQuality.code)
            .put("repeatMode", p.repeatMode.name)
            .put("wordByWordLyric", p.wordByWordLyric)
            .put("desktopLyricEnabled", p.desktopLyricEnabled)
            .put("desktopLyricLocked", p.desktopLyricLocked)
            .put("desktopLyricY", p.desktopLyricY)
            .put("statusBarLyricEnabled", p.statusBarLyricEnabled)
            .put("statusBarTopOverlay", p.statusBarTopOverlay)
            .put("statusBarLyricOffsetX", p.statusBarLyricOffsetX.toDouble())
            .put("statusBarLyricOffsetY", p.statusBarLyricOffsetY.toDouble())
            .put("statusBarLyricWidthFraction", p.statusBarLyricWidthFraction.toDouble())
            .put("notificationFavoriteEnabled", p.notificationFavoriteEnabled)
            .put("favoriteAutoTopOnPlay", p.favoriteAutoTopOnPlay)
            .put("lyricAlpha", p.lyricAlpha.toDouble())
            .put("inAppLyricFontSp", p.inAppLyricFontSp.toDouble())
            .put("desktopLyricFontSp", p.desktopLyricFontSp.toDouble())
            .put("statusBarLyricFontSp", p.statusBarLyricFontSp.toDouble())
            .put("lyricPlayedColor", p.lyricPlayedColor)
            .put("lyricUnplayedColor", p.lyricUnplayedColor)
            .put("lyricStrokeColor", p.lyricStrokeColor)
            .put("lyricFontFamily", p.lyricFontFamily)
            .put("customFontPath", p.customFontPath)
            .put("lyricFontWeight", p.lyricFontWeight)
            .put("lyricStrokeWidthDp", p.lyricStrokeWidthDp.toDouble())
        writeAtomic(File(dir, "prefs.json"), obj.toString())
    }

    private fun saveAccounts() {
        val dir = rootDir ?: return
        val arr = JSONArray()
        _accounts.value.values.forEach { acc ->
            arr.put(
                JSONObject()
                    .put("platformId", acc.platformId)
                    .put("nickname", acc.nickname)
                    .put("avatarUrl", acc.avatarUrl)
                    .put("userId", acc.userId)
                    .put("vipLabel", acc.vipLabel)
                    .put("cookie", acc.cookie)
                    .put("apiBaseUrl", acc.apiBaseUrl)
                    .put("username", acc.username)
                    .put("secret", acc.secret)
                    .put("updatedAt", acc.updatedAt),
            )
        }
        writeAtomic(File(dir, "accounts.json"), arr.toString())
    }

    private fun saveCustomSources() {
        val dir = rootDir ?: return
        val arr = JSONArray()
        _customSources.value.forEach { src ->
            arr.put(
                JSONObject()
                    .put("id", src.id)
                    .put("name", src.name)
                    .put("version", src.version)
                    .put("author", src.author)
                    .put("description", src.description)
                    .put("kind", src.kind.name)
                    .put("enabled", src.enabled)
                    .put("priority", src.priority)
                    .put("supportedPlatforms", JSONArray(src.supportedPlatforms))
                    .put("content", src.content)
                    .put("importUrl", src.importUrl),
            )
        }
        writeAtomic(File(dir, "custom_sources.json"), arr.toString())
    }

    private fun saveTrackList(filename: String, tracks: List<MusicTrack>) {
        val dir = rootDir ?: return
        writeAtomic(File(dir, filename), encodeTracks(tracks).toString())
    }

    private fun encodeTracks(tracks: List<MusicTrack>): JSONArray {
        val arr = JSONArray()
        tracks.forEach { t ->
            val headersObj = JSONObject()
            t.headers.forEach { (k, v) -> headersObj.put(k, v) }
            val extraObj = JSONObject()
            t.extra.forEach { (k, v) -> extraObj.put(k, v) }
            arr.put(
                JSONObject()
                    .put("songId", t.songId)
                    .put("sourceId", t.sourceId)
                    .put("sourceName", t.sourceName)
                    .put("title", t.title)
                    .put("artist", t.artist)
                    .put("album", t.album)
                    .put("coverUrl", t.coverUrl)
                    .put("durationMs", t.durationMs)
                    .put("directUrl", t.directUrl)
                    .put("headers", headersObj)
                    .put("vip", t.vip)
                    .put("extra", extraObj),
            )
        }
        return arr
    }

    private fun decodeTracks(arr: JSONArray): List<MusicTrack> {
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val headers = LinkedHashMap<String, String>()
            o.optJSONObject("headers")?.let { h ->
                h.keys().forEach { k -> headers[k] = h.optString(k) }
            }
            val extra = LinkedHashMap<String, String>()
            o.optJSONObject("extra")?.let { e ->
                e.keys().forEach { k -> extra[k] = e.optString(k) }
            }
            list += MusicTrack(
                songId = o.optString("songId"),
                sourceId = o.optString("sourceId"),
                sourceName = o.optString("sourceName"),
                title = o.optString("title"),
                artist = o.optString("artist"),
                album = o.optString("album"),
                coverUrl = o.optString("coverUrl"),
                durationMs = o.optLong("durationMs", 0L),
                directUrl = o.optString("directUrl"),
                headers = headers,
                vip = o.optBoolean("vip", false),
                extra = extra,
            )
        }
        return list
    }

    private fun writeAtomic(target: File, text: String) {
        runCatching {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
