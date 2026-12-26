package com.github.tvbox.osc.mobile.ext.emby.store

import android.content.Context
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyPreferencesState
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Emby / Jellyfin 多服务器配置与偏好持久化仓库（存储在 filesDir/ext_emby/）
 */
object EmbyStore {
    private val lock = Any()
    @Volatile private var rootDir: File? = null

    private val _prefs = MutableStateFlow(EmbyPreferencesState())
    val prefs: StateFlow<EmbyPreferencesState> = _prefs.asStateFlow()

    private val _servers = MutableStateFlow<List<EmbyServerAccount>>(emptyList())
    val servers: StateFlow<List<EmbyServerAccount>> = _servers.asStateFlow()

    fun init(context: Context) {
        if (rootDir != null) return
        synchronized(lock) {
            if (rootDir != null) return
            val dir = File(context.applicationContext.filesDir, "ext_emby").apply { mkdirs() }
            rootDir = dir
            loadAll(dir)
        }
    }

    internal fun initForTest(dir: File) {
        synchronized(lock) {
            dir.mkdirs()
            rootDir = dir
            loadAll(dir)
        }
    }

    private fun ensureInitialized() {
        if (rootDir != null) return
        val app = runCatching { com.github.tvbox.osc.base.App.getInstance() }.getOrNull() ?: return
        init(app)
    }

    val showNavTab: Boolean
        get() {
            ensureInitialized()
            return _prefs.value.showNavTab
        }

    val openAtStartup: Boolean
        get() {
            ensureInitialized()
            return _prefs.value.openAtStartup
        }

    fun activeServer(): EmbyServerAccount? {
        ensureInitialized()
        val list = _servers.value.filter { it.enabled && it.isAuthenticated }
        if (list.isEmpty()) return null
        val targetId = _prefs.value.activeServerId
        return list.firstOrNull { it.id == targetId } ?: list.first()
    }

    fun serverById(id: String): EmbyServerAccount? {
        ensureInitialized()
        return _servers.value.firstOrNull { it.id == id }
    }

    fun serverBySourceKey(sourceKey: String): EmbyServerAccount? {
        if (!sourceKey.startsWith("emby_")) return null
        return serverById(sourceKey.removePrefix("emby_"))
    }

    fun allAuthenticatedServers(): List<EmbyServerAccount> {
        ensureInitialized()
        return _servers.value.filter { it.enabled && it.isAuthenticated }
    }

    fun updatePrefs(transform: (EmbyPreferencesState) -> EmbyPreferencesState) {
        ensureInitialized()
        synchronized(lock) {
            _prefs.update(transform)
            savePrefsLocked()
        }
    }

    fun setActiveServer(serverId: String) {
        updatePrefs { it.copy(activeServerId = serverId) }
    }

    fun upsertServer(server: EmbyServerAccount, makeActive: Boolean = true) {
        ensureInitialized()
        synchronized(lock) {
            val updated = server.copy(updatedAt = System.currentTimeMillis())
            val list = _servers.value.toMutableList()
            val index = list.indexOfFirst { it.id == updated.id }
            if (index >= 0) {
                list[index] = updated
            } else {
                list.add(updated)
            }
            _servers.value = list
            saveServersLocked()
            if (makeActive || _prefs.value.activeServerId.isBlank()) {
                _prefs.update { it.copy(activeServerId = updated.id) }
                savePrefsLocked()
            }
        }
    }

    fun removeServer(serverId: String) {
        ensureInitialized()
        synchronized(lock) {
            val next = _servers.value.filterNot { it.id == serverId }
            _servers.value = next
            saveServersLocked()
            if (_prefs.value.activeServerId == serverId) {
                val fallbackId = next.firstOrNull { it.enabled }?.id.orEmpty()
                _prefs.update { it.copy(activeServerId = fallbackId) }
                savePrefsLocked()
            }
        }
    }

    private fun loadAll(dir: File) {
        val prefsFile = File(dir, "prefs.json")
        if (prefsFile.isFile) {
            runCatching {
                _prefs.value = EmbyPreferencesState.fromJson(JSONObject(prefsFile.readText(Charsets.UTF_8)))
            }
        } else {
            _prefs.value = EmbyPreferencesState()
        }

        val serversFile = File(dir, "servers.json")
        if (serversFile.isFile) {
            runCatching {
                val arr = JSONArray(serversFile.readText(Charsets.UTF_8))
                val loaded = ArrayList<EmbyServerAccount>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    loaded.add(EmbyServerAccount.fromJson(obj))
                }
                _servers.value = loaded
            }
        } else {
            _servers.value = emptyList()
        }
    }

    private fun savePrefsLocked() {
        val dir = rootDir ?: return
        runCatching {
            val tmp = File(dir, "prefs.json.tmp")
            tmp.writeText(_prefs.value.toJson().toString(2), Charsets.UTF_8)
            val dest = File(dir, "prefs.json")
            if (!tmp.renameTo(dest)) {
                dest.writeText(_prefs.value.toJson().toString(2), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun saveServersLocked() {
        val dir = rootDir ?: return
        runCatching {
            val arr = JSONArray()
            _servers.value.forEach { arr.put(it.toJson()) }
            val text = arr.toString(2)
            val tmp = File(dir, "servers.json.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            val dest = File(dir, "servers.json")
            if (!tmp.renameTo(dest)) {
                dest.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
