package com.github.tvbox.osc.mobile.ext.music.provider

import android.util.Log
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicPlaylist
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 网易云音乐官方曲库与账号接入：
 * - 默认免后端直连官方 music.163.com/api 标准接口（携带桌面端环境 Cookie）
 * - 同时支持配置可选的自建 NeteaseCloudMusicApi 服务地址
 */
object NeteaseMusicProvider : MusicPlatformProvider {
    private const val TAG = "KoreplayMusic"

    override val id: String = "netease"
    override val displayName: String = "网易云音乐"
    override val officialWebLoginUrl: String = "https://music.163.com/#/login"
    override val cookieDomains: List<String> = listOf(
        "https://music.163.com",
        "https://interface.music.163.com",
    )
    override val supportsQrLogin: Boolean = true

    private val OFFICIAL_CHARTS = listOf(
        MusicPlaylist(
            playlistId = "3778678",
            sourceId = id,
            sourceName = displayName,
            name = "热歌榜",
            coverUrl = "https://p1.music.126.net/GhhuF6Ep5Tq9IEvLsyCN7w==/18708190348409091.jpg",
            description = "云音乐热歌榜 · 每周更新",
            creator = "网易云音乐",
        ),
        MusicPlaylist(
            playlistId = "3779629",
            sourceId = id,
            sourceName = displayName,
            name = "新歌榜",
            coverUrl = "https://p1.music.126.net/N2HO5xfYEqyQ8q6oxCw8IQ==/18713687906568048.jpg",
            description = "云音乐新歌榜 · 每日更新",
            creator = "网易云音乐",
        ),
        MusicPlaylist(
            playlistId = "19723756",
            sourceId = id,
            sourceName = displayName,
            name = "飙升榜",
            coverUrl = "https://p1.music.126.net/DrRIg6CrgDfVLEph9SNh7w==/18696095720518497.jpg",
            description = "云音乐飙升榜 · 每日更新",
            creator = "网易云音乐",
        ),
        MusicPlaylist(
            playlistId = "2884035",
            sourceId = id,
            sourceName = displayName,
            name = "原创榜",
            coverUrl = "https://p1.music.126.net/sBzD11nforcuh1jdLSgX7g==/18740076185638788.jpg",
            description = "网易原创歌曲榜",
            creator = "网易云音乐",
        ),
    )

    override fun hasAuthCookie(cookieHeader: String): Boolean {
        val cookies = MusicHttp.parseCookieMap(cookieHeader)
        return !cookies["MUSIC_U"].isNullOrBlank()
    }

    private fun buildCookieHeader(userCookie: String): String {
        val map = LinkedHashMap<String, String>()
        map["os"] = "pc"
        map["appver"] = "2.9.7"
        map.putAll(MusicHttp.parseCookieMap(userCookie))
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun neteaseHeaders(cookie: String = ""): Map<String, String> = mapOf(
        "Referer" to "https://music.163.com/",
        "Origin" to "https://music.163.com",
        "Cookie" to buildCookieHeader(cookie),
    )

    private fun normalizeBase(apiBaseUrl: String): String = apiBaseUrl.trim().trimEnd('/')

    override suspend fun verifyAccount(
        cookie: String,
        apiBaseUrl: String,
        username: String,
        secret: String,
    ): MusicAccount {
        require(cookie.isNotBlank()) { "请先完成网页登录、扫码或粘贴包含 MUSIC_U 的 Cookie" }
        val base = normalizeBase(apiBaseUrl)
        val body = if (base.isNotEmpty()) {
            MusicHttp.get(
                url = "$base/login/status?timestamp=${System.currentTimeMillis()}",
                headers = neteaseHeaders(cookie),
            )
        } else {
            MusicHttp.get(
                url = "https://music.163.com/api/nuser/account/get",
                headers = neteaseHeaders(cookie),
            )
        }
        val root = JSONObject(body)
        val dataNode = root.optJSONObject("data") ?: root
        val profile = dataNode.optJSONObject("profile")
            ?: error("未能获取到网易云账号资料，请确认 MUSIC_U Cookie 是否有效")
        val accountNode = dataNode.optJSONObject("account")
        val userId = profile.optLong("userId", accountNode?.optLong("id", 0L) ?: 0L).toString()
        require(userId != "0") { "登录凭证已失效，请重新登录" }
        val vipType = profile.optInt("vipType", accountNode?.optInt("vipType", 0) ?: 0)
        return MusicAccount(
            platformId = id,
            nickname = profile.optString("nickname", "网易云用户"),
            avatarUrl = profile.optString("avatarUrl").replace("http://", "https://"),
            userId = userId,
            vipLabel = if (vipType > 0) "黑胶 VIP" else "",
            cookie = cookie.trim(),
            apiBaseUrl = base,
        )
    }

    override suspend fun createQrSession(apiBaseUrl: String): QrLoginSession {
        val base = normalizeBase(apiBaseUrl)
        val unikey = if (base.isNotEmpty()) {
            val raw = MusicHttp.get("$base/login/qr/key?timestamp=${System.currentTimeMillis()}")
            JSONObject(raw).optJSONObject("data")?.optString("unikey").orEmpty()
        } else {
            val raw = MusicHttp.get(
                "https://music.163.com/api/login/qrcode/unikey?type=1&timestamp=${System.currentTimeMillis()}",
                neteaseHeaders(),
            )
            JSONObject(raw).optString("unikey")
        }
        require(unikey.isNotBlank()) { "获取网易云登录二维码失败" }
        return QrLoginSession(
            platformId = id,
            key = unikey,
            qrContent = "https://music.163.com/login?codekey=$unikey",
        )
    }

    override suspend fun pollQrSession(session: QrLoginSession, apiBaseUrl: String): QrPollStatus {
        val base = normalizeBase(apiBaseUrl)
        return runCatching {
            val resp = if (base.isNotEmpty()) {
                MusicHttp.getResponse(
                    "$base/login/qr/check?key=${enc(session.key)}&timestamp=${System.currentTimeMillis()}",
                )
            } else {
                MusicHttp.postForm(
                    url = "https://music.163.com/api/login/qrcode/client/login",
                    form = mapOf("type" to "1", "key" to session.key),
                    headers = neteaseHeaders(),
                )
            }
            val obj = JSONObject(resp.body)
            when (obj.optInt("code", -1)) {
                801 -> QrPollStatus.WaitingScan
                802 -> QrPollStatus.WaitingConfirm(obj.optString("nickname"))
                800 -> QrPollStatus.Expired
                803 -> {
                    val bodyCookie = obj.optString("cookie")
                    val merged = MusicHttp.mergeSetCookies(bodyCookie, resp.setCookies)
                    if (merged.isNotBlank()) QrPollStatus.Authorized(merged)
                    else QrPollStatus.Error("扫码成功但未返回 Cookie，建议改用内置官方网页登录")
                }
                else -> QrPollStatus.Error(obj.optString("message", "二维码状态检查异常"))
            }
        }.getOrElse { QrPollStatus.Error(it.message ?: "网络请求异常") }
    }

    override suspend fun fetchFeaturedPlaylists(account: MusicAccount): List<MusicPlaylist> {
        val base = normalizeBase(account.apiBaseUrl)
        return runCatching {
            val raw = if (base.isNotEmpty()) {
                MusicHttp.get("$base/personalized?limit=12", neteaseHeaders(account.cookie))
            } else {
                MusicHttp.get(
                    "https://music.163.com/api/personalized/playlist?limit=12",
                    neteaseHeaders(account.cookie),
                )
            }
            val arr = JSONObject(raw).optJSONArray("result") ?: JSONArray()
            val dynamic = ArrayList<MusicPlaylist>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val pid = item.optLong("id").toString()
                if (pid == "0") continue
                dynamic += MusicPlaylist(
                    playlistId = pid,
                    sourceId = id,
                    sourceName = displayName,
                    name = item.optString("name"),
                    coverUrl = item.optString("picUrl").replace("http://", "https://"),
                    description = item.optString("copywriter"),
                    trackCount = item.optInt("trackCount"),
                )
            }
            (OFFICIAL_CHARTS + dynamic).distinctBy { it.playlistId }
        }.onFailure {
            Log.w(TAG, "Netease fetchFeaturedPlaylists failed", it)
        }.getOrDefault(OFFICIAL_CHARTS)
    }

    override suspend fun fetchUserPlaylists(account: MusicAccount): List<MusicPlaylist> {
        if (account.userId.isBlank()) return emptyList()
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/user/playlist?uid=${enc(account.userId)}&limit=100",
                neteaseHeaders(account.cookie),
            )
        } else {
            MusicHttp.get(
                "https://music.163.com/api/user/playlist?uid=${enc(account.userId)}&limit=100&offset=0&includeVideo=true",
                neteaseHeaders(account.cookie),
            )
        }
        val arr = JSONObject(raw).optJSONArray("playlist") ?: return emptyList()
        val list = ArrayList<MusicPlaylist>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val pid = item.optLong("id").toString()
            val rawName = item.optString("name")
            val creator = item.optJSONObject("creator")?.optString("nickname").orEmpty()
            val normalizedName = if (i == 0 && rawName.endsWith("喜欢的音乐")) "我喜欢的音乐" else rawName
            list += MusicPlaylist(
                playlistId = pid,
                sourceId = id,
                sourceName = displayName,
                name = normalizedName,
                coverUrl = item.optString("coverImgUrl").replace("http://", "https://"),
                description = item.optString("description").orEmpty(),
                trackCount = item.optInt("trackCount"),
                creator = creator,
            )
        }
        return list
    }

    override suspend fun fetchDailyRecommend(account: MusicAccount): List<MusicTrack> {
        if (!account.isLoggedIn) return emptyList()
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/recommend/songs?timestamp=${System.currentTimeMillis()}",
                neteaseHeaders(account.cookie),
            )
        } else {
            MusicHttp.get(
                "https://music.163.com/api/v3/discovery/recommend/songs",
                neteaseHeaders(account.cookie),
            )
        }
        val root = JSONObject(raw)
        val data = root.optJSONObject("data") ?: root
        val songs = data.optJSONArray("dailySongs") ?: root.optJSONArray("recommend") ?: return emptyList()
        return parseTrackArray(songs)
    }

    override suspend fun fetchPlaylistTracks(playlistId: String, account: MusicAccount): List<MusicTrack> {
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/playlist/detail?id=${enc(playlistId)}",
                neteaseHeaders(account.cookie),
            )
        } else {
            MusicHttp.postForm(
                url = "https://music.163.com/api/v6/playlist/detail",
                form = mapOf("id" to playlistId, "n" to "1000", "s" to "0"),
                headers = neteaseHeaders(account.cookie),
            ).body
        }
        val playlist = JSONObject(raw).optJSONObject("playlist") ?: return emptyList()
        val trackIdsArr = playlist.optJSONArray("trackIds")
        val tracksArr = playlist.optJSONArray("tracks")
        if (trackIdsArr != null && (tracksArr == null || trackIdsArr.length() > tracksArr.length())) {
            val allIds = ArrayList<Long>(trackIdsArr.length())
            for (i in 0 until minOf(trackIdsArr.length(), 500)) {
                val idVal = trackIdsArr.optJSONObject(i)?.optLong("id") ?: 0L
                if (idVal > 0L) allIds += idVal
            }
            if (allIds.isNotEmpty()) {
                val collected = ArrayList<MusicTrack>(allIds.size)
                for (chunk in allIds.chunked(200)) {
                    collected += runCatching { fetchSongsByIds(chunk, account) }.getOrDefault(emptyList())
                }
                if (collected.isNotEmpty()) return collected
            }
        }
        return parseTrackArray(tracksArr ?: JSONArray())
    }

    private suspend fun fetchSongsByIds(ids: List<Long>, account: MusicAccount): List<MusicTrack> {
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/song/detail?ids=${ids.joinToString(",")}",
                neteaseHeaders(account.cookie),
            )
        } else {
            val cArr = JSONArray()
            ids.forEach { cArr.put(JSONObject().put("id", it)) }
            MusicHttp.postForm(
                url = "https://music.163.com/api/v3/song/detail",
                form = mapOf("c" to cArr.toString()),
                headers = neteaseHeaders(account.cookie),
            ).body
        }
        return parseTrackArray(JSONObject(raw).optJSONArray("songs") ?: JSONArray())
    }

    override suspend fun searchTracks(keyword: String, page: Int, account: MusicAccount): List<MusicTrack> {
        val limit = 30
        val offset = ((page - 1).coerceAtLeast(0)) * limit
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/cloudsearch?keywords=${enc(keyword)}&type=1&limit=$limit&offset=$offset",
                neteaseHeaders(account.cookie),
            )
        } else {
            MusicHttp.postForm(
                url = "https://music.163.com/api/cloudsearch/pc",
                form = mapOf(
                    "s" to keyword,
                    "type" to "1",
                    "limit" to limit.toString(),
                    "offset" to offset.toString(),
                    "total" to "true",
                ),
                headers = neteaseHeaders(account.cookie),
            ).body
        }
        val songs = JSONObject(raw).optJSONObject("result")?.optJSONArray("songs") ?: JSONArray()
        return parseTrackArray(songs)
    }

    override suspend fun resolveStream(
        track: MusicTrack,
        quality: AudioQuality,
        account: MusicAccount,
    ): ResolvedAudioStream? {
        val base = normalizeBase(account.apiBaseUrl)
        val level = when (quality) {
            AudioQuality.STANDARD -> "standard"
            AudioQuality.HIGH -> "exhigh"
            AudioQuality.LOSSLESS -> "lossless"
            AudioQuality.HIRES -> "hires"
        }
        val raw = if (base.isNotEmpty()) {
            MusicHttp.get(
                "$base/song/url/v1?id=${enc(track.songId)}&level=$level",
                neteaseHeaders(account.cookie),
            )
        } else {
            MusicHttp.postForm(
                url = "https://music.163.com/api/song/enhance/player/url/v1",
                form = mapOf(
                    "ids" to "[${track.songId}]",
                    "level" to level,
                    "encodeType" to "flac",
                ),
                headers = neteaseHeaders(account.cookie),
            ).body
        }
        val item = JSONObject(raw).optJSONArray("data")?.optJSONObject(0) ?: return null
        val url = item.optString("url").replace("http://", "https://")
        if (url.isBlank()) return null
        // 若返回的是 30 秒试听片段（freeTrialInfo 非空），视为官方未解锁完整版，交由自定义音源兜底换源
        val trial = item.optJSONObject("freeTrialInfo")
        if (trial != null && trial.length() > 0) return null
        return ResolvedAudioStream(
            url = url,
            headers = mapOf(
                "User-Agent" to MusicHttp.DEFAULT_UA,
                "Referer" to "https://music.163.com/",
            ),
            quality = quality,
            resolvedBySourceId = id,
            resolvedBySourceName = displayName,
        )
    }

    override suspend fun fetchLyric(track: MusicTrack, account: MusicAccount): LyricResult {
        val base = normalizeBase(account.apiBaseUrl)
        val raw = if (base.isNotEmpty()) {
            runCatching {
                MusicHttp.get("$base/lyric/new?id=${enc(track.songId)}", neteaseHeaders(account.cookie))
            }.getOrElse {
                MusicHttp.get("$base/lyric?id=${enc(track.songId)}", neteaseHeaders(account.cookie))
            }
        } else {
            MusicHttp.get(
                "https://music.163.com/api/song/lyric?_nmclfl=1&id=${enc(track.songId)}&lv=-1&kv=-1&tv=-1&yv=-1",
                neteaseHeaders(account.cookie),
            )
        }
        val obj = JSONObject(raw)
        val yrc = obj.optJSONObject("yrc")?.optString("lyric").orEmpty()
        val ytlrc = obj.optJSONObject("ytlrc")?.optString("lyric").orEmpty()
        val tlyric = obj.optJSONObject("tlyric")?.optString("lyric").orEmpty()
        return LyricResult(
            rawLrc = obj.optJSONObject("lrc")?.optString("lyric").orEmpty(),
            translatedLrc = ytlrc.ifBlank { tlyric },
            wordByWordRaw = yrc,
        )
    }

    private fun parseTrackArray(arr: JSONArray): List<MusicTrack> {
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val songId = s.optLong("id").toString()
            if (songId == "0") continue
            val arArr = s.optJSONArray("ar") ?: s.optJSONArray("artists") ?: JSONArray()
            val artists = ArrayList<String>(arArr.length())
            for (j in 0 until arArr.length()) {
                arArr.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }?.let(artists::add)
            }
            val alObj = s.optJSONObject("al") ?: s.optJSONObject("album")
            val fee = s.optInt("fee", 0)
            list += MusicTrack(
                songId = songId,
                sourceId = id,
                sourceName = displayName,
                title = s.optString("name"),
                artist = artists.joinToString(" / ").ifBlank { "未知歌手" },
                album = alObj?.optString("name").orEmpty(),
                coverUrl = alObj?.optString("picUrl").orEmpty().replace("http://", "https://"),
                durationMs = s.optLong("dt", s.optLong("duration", 0L)),
                vip = fee == 1 || fee == 4,
            )
        }
        return list
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
