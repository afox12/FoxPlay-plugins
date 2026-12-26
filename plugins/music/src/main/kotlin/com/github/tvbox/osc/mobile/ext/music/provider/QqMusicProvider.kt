package com.github.tvbox.osc.mobile.ext.music.provider

import android.util.Base64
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
 * QQ 音乐官方曲库与账号接入：
 * - 支持内置官方网页登录（QQ / 微信扫码或快捷授权自动提取 qm_keyst 与 uin）与手动 Cookie 导入
 * - 默认免后端本机直连 u.y.qq.com/cgi-bin/musicu.fcg，同时兼容配置自建 QQMusicApi 服务地址
 */
object QqMusicProvider : MusicPlatformProvider {
    override val id: String = "qq"
    override val displayName: String = "QQ 音乐"
    override val officialWebLoginUrl: String = "https://y.qq.com/"
    override val cookieDomains: List<String> = listOf(
        "https://y.qq.com",
        "https://u.y.qq.com",
        "https://c.y.qq.com",
    )
    override val supportsQrLogin: Boolean = false

    private const val MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"

    private val OFFICIAL_TOPLISTS = listOf(
        MusicPlaylist("top_26", id, displayName, "热歌榜", description = "QQ 音乐巅峰榜 · 热歌", creator = "QQ 音乐"),
        MusicPlaylist("top_27", id, displayName, "新歌榜", description = "QQ 音乐巅峰榜 · 新歌", creator = "QQ 音乐"),
        MusicPlaylist("top_62", id, displayName, "飙升榜", description = "QQ 音乐巅峰榜 · 飙升", creator = "QQ 音乐"),
        MusicPlaylist("top_4", id, displayName, "流行指数榜", description = "QQ 音乐巅峰榜 · 流行指数", creator = "QQ 音乐"),
    )

    override fun hasAuthCookie(cookieHeader: String): Boolean {
        val cookies = MusicHttp.parseCookieMap(cookieHeader)
        val hasKey = !cookies["qm_keyst"].isNullOrBlank() || !cookies["qqmusic_key"].isNullOrBlank()
        val hasUin = extractUin(cookies).isNotBlank()
        return hasKey && hasUin
    }

    private fun extractUin(cookies: Map<String, String>): String {
        val raw = cookies["uin"] ?: cookies["wxuin"] ?: cookies["p_uin"] ?: cookies["o_cookie"] ?: return ""
        return raw.trimStart('o', 'O', '0').ifEmpty { raw.filter(Char::isDigit) }
    }

    private fun computeGtk(cookies: Map<String, String>): Int {
        val str = cookies["qm_keyst"] ?: cookies["p_skey"] ?: cookies["skey"] ?: ""
        var hash = 5381
        for (ch in str) {
            hash += (hash shl 5) + ch.code
        }
        return hash and 0x7fffffff
    }

    private fun qqHeaders(cookie: String): Map<String, String> = buildMap {
        put("Referer", "https://y.qq.com/")
        put("Origin", "https://y.qq.com")
        if (cookie.isNotBlank()) put("Cookie", cookie)
    }

    private fun commObject(cookie: String): JSONObject {
        val map = MusicHttp.parseCookieMap(cookie)
        val uin = extractUin(map).toLongOrNull() ?: 0L
        return JSONObject()
            .put("ct", 24)
            .put("cv", 0)
            .put("format", "json")
            .put("uin", uin)
            .put("g_tk", computeGtk(map))
    }

    override suspend fun verifyAccount(
        cookie: String,
        apiBaseUrl: String,
        username: String,
        secret: String,
    ): MusicAccount {
        val cookies = MusicHttp.parseCookieMap(cookie)
        val uin = extractUin(cookies)
        require(uin.isNotBlank() && hasAuthCookie(cookie)) {
            "未检测到有效的 QQ 音乐登录态（需包含 uin/wxuin 与 qm_keyst）"
        }
        val base = apiBaseUrl.trim().trimEnd('/')
        val gtk = computeGtk(cookies)
        val profileJson = runCatching {
            MusicHttp.get(
                "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&userid=$uin&reqfrom=1&format=json&inCharset=utf8&outCharset=utf-8&g_tk=$gtk",
                qqHeaders(cookie),
            )
        }.getOrDefault("")
        var nickname = "QQ音乐用户 ($uin)"
        var avatar = ""
        if (profileJson.isNotBlank()) {
            runCatching {
                val creator = JSONObject(profileJson).optJSONObject("data")?.optJSONObject("creator")
                if (creator != null) {
                    creator.optString("nick").takeIf { it.isNotBlank() }?.let { nickname = it }
                    creator.optString("headpic").takeIf { it.isNotBlank() }?.let {
                        avatar = it.replace("http://", "https://")
                    }
                }
            }
        }
        val isWx = !cookies["wxuin"].isNullOrBlank() || cookies["qm_keyst"]?.startsWith("W_X") == true
        return MusicAccount(
            platformId = id,
            nickname = nickname,
            avatarUrl = avatar,
            userId = uin,
            vipLabel = if (isWx) "微信登录" else "QQ登录",
            cookie = cookie.trim(),
            apiBaseUrl = base,
        )
    }

    override suspend fun fetchFeaturedPlaylists(account: MusicAccount): List<MusicPlaylist> = OFFICIAL_TOPLISTS

    override suspend fun fetchUserPlaylists(account: MusicAccount): List<MusicPlaylist> {
        if (!account.isLoggedIn || account.userId.isBlank()) return emptyList()
        val cookies = MusicHttp.parseCookieMap(account.cookie)
        val gtk = computeGtk(cookies)
        val raw = MusicHttp.get(
            "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&userid=${enc(account.userId)}&reqfrom=1&format=json&inCharset=utf8&outCharset=utf-8&g_tk=$gtk",
            qqHeaders(account.cookie),
        )
        val data = JSONObject(raw).optJSONObject("data") ?: return emptyList()
        val result = ArrayList<MusicPlaylist>()
        data.optJSONArray("mymusic")?.let { myMusic ->
            for (i in 0 until myMusic.length()) {
                val m = myMusic.optJSONObject(i) ?: continue
                val dissid = m.optString("id")
                if (dissid.isBlank() || dissid == "0") continue
                result += MusicPlaylist(
                    playlistId = dissid,
                    sourceId = id,
                    sourceName = displayName,
                    name = m.optString("title").ifBlank { "我喜欢" },
                    coverUrl = m.optString("laypic").replace("http://", "https://"),
                    description = m.optString("subtitle"),
                    trackCount = m.optInt("num0", 0),
                    creator = account.nickname,
                )
            }
        }
        data.optJSONObject("mydiss")?.optJSONArray("list")?.let { dissList ->
            for (i in 0 until dissList.length()) {
                val d = dissList.optJSONObject(i) ?: continue
                val dissid = d.optString("dissid")
                if (dissid.isBlank()) continue
                result += MusicPlaylist(
                    playlistId = dissid,
                    sourceId = id,
                    sourceName = displayName,
                    name = d.optString("title"),
                    coverUrl = d.optString("picurl").replace("http://", "https://"),
                    description = d.optString("subtitle"),
                    creator = account.nickname,
                )
            }
        }
        return result.distinctBy { it.playlistId }
    }

    override suspend fun fetchDailyRecommend(account: MusicAccount): List<MusicTrack> {
        return fetchPlaylistTracks("top_26", account).take(30)
    }

    override suspend fun fetchPlaylistTracks(playlistId: String, account: MusicAccount): List<MusicTrack> {
        if (playlistId.startsWith("top_")) {
            val topId = playlistId.removePrefix("top_").toIntOrNull() ?: 26
            val req = JSONObject()
                .put("comm", commObject(account.cookie))
                .put(
                    "toplist",
                    JSONObject()
                        .put("module", "musicToplist.ToplistInfoServer")
                        .put("method", "GetDetail")
                        .put("param", JSONObject().put("topid", topId).put("num", 100).put("offset", 0)),
                )
            val resp = MusicHttp.postJson(MUSICU_URL, req.toString(), qqHeaders(account.cookie))
            val songs = JSONObject(resp.body)
                .optJSONObject("toplist")
                ?.optJSONObject("data")
                ?.optJSONArray("songInfoList")
                ?: JSONArray()
            return parseSongList(songs)
        }
        val raw = MusicHttp.get(
            "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid=${enc(playlistId)}&format=json&inCharset=utf8&outCharset=utf-8",
            qqHeaders(account.cookie),
        )
        val songlist = JSONObject(raw)
            .optJSONArray("cdlist")
            ?.optJSONObject(0)
            ?.optJSONArray("songlist")
            ?: JSONArray()
        return parseSongList(songlist)
    }

    override suspend fun searchTracks(keyword: String, page: Int, account: MusicAccount): List<MusicTrack> {
        val map = MusicHttp.parseCookieMap(account.cookie)
        val uin = extractUin(map).toLongOrNull() ?: 0L
        val searchComm = JSONObject()
            .put("ct", "26")
            .put("cv", "2010101")
            .put("v", "2010101")
            .put("format", "json")
            .put("uin", uin)
            .put("g_tk", computeGtk(map))
        val req = JSONObject()
            .put("comm", searchComm)
            .put(
                "req",
                JSONObject()
                    .put("module", "music.search.SearchCgiService")
                    .put("method", "DoSearchForQQMusicMobile")
                    .put(
                        "param",
                        JSONObject()
                            .put("searchid", (10000000000000000L + (System.currentTimeMillis() % 8999999999999999L)).toString())
                            .put("remoteplace", "txt.mqq.all")
                            .put("query", keyword)
                            .put("page_num", page.coerceAtLeast(1))
                            .put("num_per_page", 30)
                            .put("search_type", 0)
                            .put("highlight", 0)
                            .put("nqc_flag", 0)
                            .put("page_id", page.coerceAtLeast(1))
                            .put("grp", 1),
                    ),
            )
        val headers = qqHeaders(account.cookie) + ("User-Agent" to MusicHttp.MOBILE_UA)
        val resp = MusicHttp.postJson(MUSICU_URL, req.toString(), headers)
        val body = JSONObject(resp.body)
            .optJSONObject("req")
            ?.optJSONObject("data")
            ?.optJSONObject("body")
        val list = body?.optJSONArray("item_song")
            ?: body?.optJSONObject("song")?.optJSONArray("list")
            ?: JSONArray()
        return parseSongList(list)
    }

    override suspend fun resolveStream(
        track: MusicTrack,
        quality: AudioQuality,
        account: MusicAccount,
    ): ResolvedAudioStream? {
        val songMid = track.songId
        val mediaMid = track.extra["mediaMid"]?.takeIf { it.isNotBlank() } ?: songMid
        val base = account.apiBaseUrl.trim().trimEnd('/')
        if (base.isNotEmpty()) {
            val typeParam = when (quality) {
                AudioQuality.STANDARD -> "128"
                AudioQuality.HIGH -> "320"
                AudioQuality.LOSSLESS, AudioQuality.HIRES -> "flac"
            }
            val customUrl = runCatching {
                val raw = MusicHttp.get("$base/song/url?id=${enc(songMid)}&type=$typeParam", qqHeaders(account.cookie))
                val obj = JSONObject(raw)
                obj.optString("data").ifBlank { obj.optJSONObject("data")?.optString(songMid).orEmpty() }
            }.getOrDefault("")
            if (customUrl.startsWith("http")) {
                return ResolvedAudioStream(
                    url = customUrl.replace("http://", "https://"),
                    headers = qqHeaders(account.cookie),
                    quality = quality,
                    resolvedBySourceId = id,
                    resolvedBySourceName = displayName,
                )
            }
        }

        val candidates = when (quality) {
            AudioQuality.HIRES, AudioQuality.LOSSLESS -> listOf(
                Triple("F000", "flac", AudioQuality.LOSSLESS),
                Triple("M800", "mp3", AudioQuality.HIGH),
                Triple("M500", "mp3", AudioQuality.STANDARD),
                Triple("C400", "m4a", AudioQuality.STANDARD),
            )
            AudioQuality.HIGH -> listOf(
                Triple("M800", "mp3", AudioQuality.HIGH),
                Triple("M500", "mp3", AudioQuality.STANDARD),
                Triple("C400", "m4a", AudioQuality.STANDARD),
            )
            AudioQuality.STANDARD -> listOf(
                Triple("M500", "mp3", AudioQuality.STANDARD),
                Triple("C400", "m4a", AudioQuality.STANDARD),
            )
        }
        val uin = extractUin(MusicHttp.parseCookieMap(account.cookie)).ifBlank { "0" }
        for ((prefix, ext, actualQuality) in candidates) {
            val filename = "$prefix$mediaMid.$ext"
            val req = JSONObject()
                .put("comm", commObject(account.cookie))
                .put(
                    "req_0",
                    JSONObject()
                        .put("module", "vkey.GetVkeyServer")
                        .put("method", "CgiGetVkey")
                        .put(
                            "param",
                            JSONObject()
                                .put("guid", "7332953645")
                                .put("songmid", JSONArray().put(songMid))
                                .put("filename", JSONArray().put(filename))
                                .put("songtype", JSONArray().put(0))
                                .put("uin", uin)
                                .put("loginflag", if (account.isLoggedIn) 1 else 0)
                                .put("platform", "20"),
                        ),
                )
            val purl = runCatching {
                val resp = MusicHttp.postJson(MUSICU_URL, req.toString(), qqHeaders(account.cookie))
                val data = JSONObject(resp.body).optJSONObject("req_0")?.optJSONObject("data")
                val sip = data?.optJSONArray("sip")?.optString(0).orEmpty()
                    .ifBlank { "https://ws.stream.qqmusic.qq.com/" }
                val path = data?.optJSONArray("midurlinfo")?.optJSONObject(0)?.optString("purl").orEmpty()
                if (path.isNotBlank()) (sip.trimEnd('/') + "/" + path.trimStart('/')).replace("http://", "https://")
                else ""
            }.getOrDefault("")
            if (purl.isNotBlank()) {
                return ResolvedAudioStream(
                    url = purl,
                    headers = mapOf("Referer" to "https://y.qq.com/", "User-Agent" to MusicHttp.DEFAULT_UA),
                    quality = actualQuality,
                    resolvedBySourceId = id,
                    resolvedBySourceName = displayName,
                )
            }
        }
        return null
    }

    override suspend fun fetchLyric(track: MusicTrack, account: MusicAccount): LyricResult {
        val raw = MusicHttp.get(
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${enc(track.songId)}&format=json&nobase64=0&g_tk=5381",
            qqHeaders(account.cookie),
        )
        val obj = JSONObject(raw)
        val lyricB64 = obj.optString("lyric")
        val transB64 = obj.optString("trans")
        return LyricResult(
            rawLrc = decodeBase64Text(lyricB64),
            translatedLrc = decodeBase64Text(transB64),
        )
    }

    private fun decodeBase64Text(encoded: String): String {
        if (encoded.isBlank()) return ""
        return runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun parseSongList(arr: JSONArray): List<MusicTrack> {
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val mid = s.optString("mid").ifBlank { s.optString("songmid") }
            if (mid.isBlank()) continue
            val singersArr = s.optJSONArray("singer") ?: JSONArray()
            val singers = ArrayList<String>(singersArr.length())
            for (j in 0 until singersArr.length()) {
                singersArr.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }?.let(singers::add)
            }
            val albumObj = s.optJSONObject("album")
            val albumName = albumObj?.optString("name")?.ifBlank { albumObj.optString("title") }
                ?: s.optString("albumname")
            val albumMid = albumObj?.optString("mid")?.takeIf { it.isNotBlank() }
                ?: albumObj?.optString("pmid")?.substringBefore('_')?.takeIf { it.isNotBlank() }
                ?: s.optString("albummid")
            val cover = if (albumMid.isNotBlank()) {
                "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"
            } else ""
            val mediaMid = s.optJSONObject("file")?.optString("media_mid")
                ?.ifBlank { s.optString("strMediaMid") }
                .orEmpty()
                .ifBlank { mid }
            val payPlay = s.optJSONObject("pay")?.optInt("pay_play", s.optJSONObject("pay")?.optInt("payplay", 0) ?: 0) ?: 0
            list += MusicTrack(
                songId = mid,
                sourceId = id,
                sourceName = displayName,
                title = s.optString("name").ifBlank { s.optString("title").ifBlank { s.optString("songname") } },
                artist = singers.joinToString(" / ").ifBlank { "未知歌手" },
                album = albumName,
                coverUrl = cover,
                durationMs = s.optLong("interval", 0L) * 1_000L,
                vip = payPlay > 0,
                extra = mapOf("mediaMid" to mediaMid, "albumMid" to albumMid),
            )
        }
        return list
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
