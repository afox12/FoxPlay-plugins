package com.github.tvbox.osc.mobile.ext.music.provider

import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicPlaylist
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/**
 * Subsonic / Navidrome / Gonic 自建私有云音乐服支持（Subsonic REST API v1.16.1）。
 */
object SubsonicMusicProvider : MusicPlatformProvider {
    override val id: String = "subsonic"
    override val displayName: String = "Navidrome / Subsonic"
    override val officialWebLoginUrl: String? = null
    override val cookieDomains: List<String> = emptyList()
    override val supportsQrLogin: Boolean = false

    override fun hasAuthCookie(cookieHeader: String): Boolean = false

    private fun authQuery(username: String, password: String): String {
        val salt = UUID.randomUUID().toString().replace("-", "").take(12)
        val token = MusicHttp.md5Hex(password + salt)
        return "u=${enc(username)}&t=$token&s=$salt&v=1.16.1&c=Koreplay&f=json"
    }

    private fun endpoint(account: MusicAccount, method: String, extraParams: String = ""): String {
        val base = account.apiBaseUrl.trim().trimEnd('/')
        val query = authQuery(account.username, account.secret)
        return "$base/rest/$method.view?$query" + (if (extraParams.isNotBlank()) "&$extraParams" else "")
    }

    override suspend fun verifyAccount(
        cookie: String,
        apiBaseUrl: String,
        username: String,
        secret: String,
    ): MusicAccount {
        val base = apiBaseUrl.trim().trimEnd('/')
        require(base.startsWith("http://") || base.startsWith("https://")) { "请填写完整的服务器地址（以 http:// 或 https:// 开头）" }
        require(username.isNotBlank() && secret.isNotBlank()) { "请填写用户名和密码" }
        val probe = MusicAccount(
            platformId = id,
            apiBaseUrl = base,
            username = username.trim(),
            secret = secret,
        )
        val raw = MusicHttp.get(endpoint(probe, "ping"))
        val resp = JSONObject(raw).optJSONObject("subsonic-response") ?: error("不是有效的 Subsonic / Navidrome 服务响应")
        if (resp.optString("status") != "ok") {
            val errMsg = resp.optJSONObject("error")?.optString("message") ?: "账号或密码校验失败"
            error(errMsg)
        }
        val serverType = resp.optString("type", "Subsonic")
        return probe.copy(
            nickname = "${username.trim()} @ $serverType",
            userId = username.trim(),
            vipLabel = "私有云无损",
        )
    }

    override suspend fun fetchFeaturedPlaylists(account: MusicAccount): List<MusicPlaylist> {
        if (!account.isLoggedIn) return emptyList()
        return listOf(
            MusicPlaylist(
                playlistId = "_random_",
                sourceId = id,
                sourceName = displayName,
                name = "私有库随机漫游",
                description = "从自建音乐库随机抽取 50 首曲目",
                creator = account.nickname,
            ),
        ) + fetchUserPlaylists(account)
    }

    override suspend fun fetchUserPlaylists(account: MusicAccount): List<MusicPlaylist> {
        if (!account.isLoggedIn) return emptyList()
        val raw = MusicHttp.get(endpoint(account, "getPlaylists"))
        val arr = JSONObject(raw)
            .optJSONObject("subsonic-response")
            ?.optJSONObject("playlists")
            ?.optJSONArray("playlist")
            ?: return emptyList()
        val list = ArrayList<MusicPlaylist>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val pid = p.optString("id")
            val coverId = p.optString("coverArt")
            list += MusicPlaylist(
                playlistId = pid,
                sourceId = id,
                sourceName = displayName,
                name = p.optString("name"),
                coverUrl = if (coverId.isNotBlank()) endpoint(account, "getCoverArt", "id=${enc(coverId)}&size=400") else "",
                description = p.optString("comment"),
                trackCount = p.optInt("songCount"),
                creator = p.optString("owner", account.username),
            )
        }
        return list
    }

    override suspend fun fetchDailyRecommend(account: MusicAccount): List<MusicTrack> {
        if (!account.isLoggedIn) return emptyList()
        val raw = MusicHttp.get(endpoint(account, "getRandomSongs", "size=40"))
        val arr = JSONObject(raw)
            .optJSONObject("subsonic-response")
            ?.optJSONObject("randomSongs")
            ?.optJSONArray("song")
            ?: return emptyList()
        return parseSongs(arr, account)
    }

    override suspend fun fetchPlaylistTracks(playlistId: String, account: MusicAccount): List<MusicTrack> {
        if (!account.isLoggedIn) return emptyList()
        if (playlistId == "_random_") return fetchDailyRecommend(account)
        val raw = MusicHttp.get(endpoint(account, "getPlaylist", "id=${enc(playlistId)}"))
        val arr = JSONObject(raw)
            .optJSONObject("subsonic-response")
            ?.optJSONObject("playlist")
            ?.optJSONArray("entry")
            ?: return emptyList()
        return parseSongs(arr, account)
    }

    override suspend fun searchTracks(keyword: String, page: Int, account: MusicAccount): List<MusicTrack> {
        if (!account.isLoggedIn) return emptyList()
        val count = 30
        val offset = ((page - 1).coerceAtLeast(0)) * count
        val raw = MusicHttp.get(
            endpoint(account, "search3", "query=${enc(keyword)}&songCount=$count&songOffset=$offset&albumCount=0&artistCount=0"),
        )
        val arr = JSONObject(raw)
            .optJSONObject("subsonic-response")
            ?.optJSONObject("searchResult3")
            ?.optJSONArray("song")
            ?: return emptyList()
        return parseSongs(arr, account)
    }

    override suspend fun resolveStream(
        track: MusicTrack,
        quality: AudioQuality,
        account: MusicAccount,
    ): ResolvedAudioStream? {
        if (!account.isLoggedIn) return null
        val extra = when (quality) {
            AudioQuality.STANDARD -> "id=${enc(track.songId)}&maxBitRate=128"
            AudioQuality.HIGH -> "id=${enc(track.songId)}&maxBitRate=320"
            AudioQuality.LOSSLESS, AudioQuality.HIRES -> "id=${enc(track.songId)}&format=raw"
        }
        return ResolvedAudioStream(
            url = endpoint(account, "stream", extra),
            quality = quality,
            resolvedBySourceId = id,
            resolvedBySourceName = displayName,
        )
    }

    override suspend fun fetchLyric(track: MusicTrack, account: MusicAccount): LyricResult {
        if (!account.isLoggedIn) return LyricResult()
        val structured = runCatching {
            val raw = MusicHttp.get(endpoint(account, "getLyricsBySongId", "id=${enc(track.songId)}"))
            val list = JSONObject(raw)
                .optJSONObject("subsonic-response")
                ?.optJSONObject("lyricsList")
                ?.optJSONArray("structuredLyrics")
            val first = list?.optJSONObject(0)?.optJSONArray("line")
            if (first != null && first.length() > 0) {
                buildString {
                    for (i in 0 until first.length()) {
                        val lineObj = first.optJSONObject(i) ?: continue
                        val startMs = lineObj.optLong("start", -1L)
                        val text = lineObj.optString("value")
                        if (startMs >= 0) {
                            val min = startMs / 60_000L
                            val sec = (startMs % 60_000L) / 1_000L
                            val ms = startMs % 1_000L
                            appendLine("[%02d:%02d.%03d]%s".format(min, sec, ms, text))
                        } else {
                            appendLine(text)
                        }
                    }
                }
            } else ""
        }.getOrDefault("")
        if (structured.isNotBlank()) return LyricResult(rawLrc = structured)

        val fallback = runCatching {
            val raw = MusicHttp.get(
                endpoint(account, "getLyrics", "artist=${enc(track.artist)}&title=${enc(track.title)}"),
            )
            JSONObject(raw)
                .optJSONObject("subsonic-response")
                ?.optJSONObject("lyrics")
                ?.optString("value")
                .orEmpty()
        }.getOrDefault("")
        return LyricResult(rawLrc = fallback)
    }

    private fun parseSongs(arr: JSONArray, account: MusicAccount): List<MusicTrack> {
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val songId = s.optString("id")
            if (songId.isBlank()) continue
            val coverId = s.optString("coverArt")
            list += MusicTrack(
                songId = songId,
                sourceId = id,
                sourceName = displayName,
                title = s.optString("title", "未知歌曲"),
                artist = s.optString("artist", "未知歌手"),
                album = s.optString("album"),
                coverUrl = if (coverId.isNotBlank()) endpoint(account, "getCoverArt", "id=${enc(coverId)}&size=400") else "",
                durationMs = s.optLong("duration", 0L) * 1_000L,
            )
        }
        return list
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
