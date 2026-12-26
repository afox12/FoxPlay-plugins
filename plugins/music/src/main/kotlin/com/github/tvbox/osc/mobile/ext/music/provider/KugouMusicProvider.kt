package com.github.tvbox.osc.mobile.ext.music.provider

import android.util.Base64
import android.util.Log
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LrcParser
import com.github.tvbox.osc.mobile.ext.music.model.LyricResult
import com.github.tvbox.osc.mobile.ext.music.model.MusicAccount
import com.github.tvbox.osc.mobile.ext.music.model.MusicPlaylist
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 酷狗音乐（含酷狗概念版 `kg` 曲库元数据）官方榜单、搜索与歌词接入：
 * - 搜索与榜单曲目完整保留 `hash` (128k)、`320hash` (320k)、`sqhash` (FLAC)、`album_id`、`album_audio_id`
 * - 可直接驱动 LX Music 协议酷狗音源脚本（`source = 'kg'`）解析高品/无损 VIP 音频流
 */
object KugouMusicProvider : MusicPlatformProvider {
    private const val TAG = "KoreplayMusic"
    private val HTML_TAG_REGEX = Regex("<[^>]+>")

    override val id: String = "kugou"
    override val displayName: String = "酷狗音乐"
    override val officialWebLoginUrl: String = "https://m.kugou.com/"
    override val cookieDomains: List<String> = listOf(
        "https://kugou.com",
        "https://www.kugou.com",
        "https://m.kugou.com",
    )
    override val supportsQrLogin: Boolean = false

    private val OFFICIAL_RANKS = listOf(
        MusicPlaylist(
            playlistId = "rank_8888",
            sourceId = id,
            sourceName = displayName,
            name = "酷狗 TOP500",
            coverUrl = "https://imge.kugou.com/mcommon/400/20241219/20241219164209670219.png",
            description = "酷狗全曲库热门综合排名 · 每日更新",
            creator = "酷狗音乐",
        ),
        MusicPlaylist(
            playlistId = "rank_6666",
            sourceId = id,
            sourceName = displayName,
            name = "酷狗飙升榜",
            coverUrl = "https://imge.kugou.com/mcommon/400/20241219/20241219193628550054.png",
            description = "全曲库播放涨幅飙升 · 每日更新",
            creator = "酷狗音乐",
        ),
        MusicPlaylist(
            playlistId = "rank_74534",
            sourceId = id,
            sourceName = displayName,
            name = "酷狗新歌榜",
            coverUrl = "https://imge.kugou.com/mcommon/400/20241219/20241219200509300768.png",
            description = "近 30 天新发行热歌排行",
            creator = "酷狗音乐",
        ),
        MusicPlaylist(
            playlistId = "rank_31308",
            sourceId = id,
            sourceName = displayName,
            name = "内地榜",
            coverUrl = "https://imge.kugou.com/mcommon/400/20241211/20241211192146592398.png",
            description = "内地热门流行单曲榜",
            creator = "酷狗音乐",
        ),
        MusicPlaylist(
            playlistId = "rank_52144",
            sourceId = id,
            sourceName = displayName,
            name = "抖音热歌榜",
            description = "短视频全网热播单曲",
            creator = "酷狗音乐",
        ),
        MusicPlaylist(
            playlistId = "rank_59703",
            sourceId = id,
            sourceName = displayName,
            name = "蜂鸟流行音乐榜",
            description = "流行趋势精选榜单",
            creator = "酷狗音乐",
        ),
    )

    override fun hasAuthCookie(cookieHeader: String): Boolean {
        val map = MusicHttp.parseCookieMap(cookieHeader)
        val hasToken = !map["t"].isNullOrBlank() || !map["token"].isNullOrBlank()
        val hasUid = !map["userid"].isNullOrBlank() || !map["KugooID"].isNullOrBlank()
        return hasToken && hasUid
    }

    private fun kugouHeaders(cookie: String = ""): Map<String, String> = buildMap {
        put("Referer", "https://m.kugou.com/")
        put("User-Agent", MusicHttp.MOBILE_UA)
        val baseCookie = "kg_mid=2333a1b2c3d4e5f67890123456789012; kg_dfid=1a2b3c4d5e6f"
        put("Cookie", if (cookie.isNotBlank()) "$baseCookie; $cookie" else baseCookie)
    }

    override suspend fun verifyAccount(
        cookie: String,
        apiBaseUrl: String,
        username: String,
        secret: String,
    ): MusicAccount {
        val map = MusicHttp.parseCookieMap(cookie)
        val uid = map["userid"] ?: map["KugooID"] ?: ""
        val token = map["t"] ?: map["token"] ?: ""
        require(uid.isNotBlank() && token.isNotBlank()) {
            "未检测到有效的酷狗登录 Cookie（需包含 userid/KugooID 与 token/t）"
        }
        val nick = map["KuGoo"]?.let { raw ->
            runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault("")
                .substringAfter("NickName=", "")
                .substringBefore('&')
        }.orEmpty().ifBlank { "酷狗用户 ($uid)" }
        return MusicAccount(
            platformId = id,
            nickname = nick,
            userId = uid,
            vipLabel = "酷狗账号",
            cookie = cookie.trim(),
            apiBaseUrl = apiBaseUrl.trim().trimEnd('/'),
        )
    }

    override suspend fun fetchFeaturedPlaylists(account: MusicAccount): List<MusicPlaylist> {
        return runCatching {
            val raw = MusicHttp.get(
                "http://mobilecdnbj.kugou.com/api/v3/rank/list?version=9108&plat=0&showtype=2&parentid=0&apiver=6&area_code=1&withsong=0",
                kugouHeaders(account.cookie),
            )
            val arr = JSONObject(raw).optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
            val list = ArrayList<MusicPlaylist>(arr.length())
            for (i in 0 until minOf(arr.length(), 18)) {
                val item = arr.optJSONObject(i) ?: continue
                val rankId = item.optInt("rankid", 0)
                if (rankId <= 0) continue
                val cover = normalizeCover(item.optString("imgurl").ifBlank { item.optString("banner7url") })
                val intro = item.optString("intro")
                    .lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
                list += MusicPlaylist(
                    playlistId = "rank_$rankId",
                    sourceId = id,
                    sourceName = displayName,
                    name = item.optString("rankname").ifBlank { "榜单 $rankId" },
                    coverUrl = cover,
                    description = intro.ifBlank { "酷狗官方榜单" },
                    creator = displayName,
                )
            }
            list.ifEmpty { OFFICIAL_RANKS }
        }.onFailure {
            Log.w(TAG, "Kugou fetchFeaturedPlaylists failed", it)
        }.getOrDefault(OFFICIAL_RANKS)
    }

    override suspend fun fetchUserPlaylists(account: MusicAccount): List<MusicPlaylist> = emptyList()

    override suspend fun fetchDailyRecommend(account: MusicAccount): List<MusicTrack> {
        return fetchPlaylistTracks("rank_8888", account).take(30)
    }

    override suspend fun fetchPlaylistTracks(playlistId: String, account: MusicAccount): List<MusicTrack> {
        return runCatching {
            if (playlistId.startsWith("rank_")) {
                val rankId = playlistId.removePrefix("rank_")
                val raw = MusicHttp.get(
                    "http://mobilecdnbj.kugou.com/api/v3/rank/song?version=9108&ranktype=2&plat=0&pagesize=100&area_code=1&page=1&rankid=${enc(rankId)}&with_res_tag=0",
                    kugouHeaders(account.cookie),
                )
                val info = JSONObject(raw).optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
                parseSongArray(info)
            } else {
                val specialId = playlistId.removePrefix("special_")
                val raw = MusicHttp.get(
                    "http://mobilecdnbj.kugou.com/api/v3/special/song?plat=0&specialid=${enc(specialId)}&page=1&pagesize=100&version=9108&with_res_tag=0",
                    kugouHeaders(account.cookie),
                )
                val info = JSONObject(raw).optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
                parseSongArray(info)
            }
        }.onFailure {
            Log.w(TAG, "Kugou fetchPlaylistTracks($playlistId) failed", it)
        }.getOrDefault(emptyList())
    }

    override suspend fun searchTracks(keyword: String, page: Int, account: MusicAccount): List<MusicTrack> {
        val p = page.coerceAtLeast(1)
        val raw = MusicHttp.get(
            "http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${enc(keyword)}&page=$p&pagesize=30&showtype=1",
            kugouHeaders(account.cookie),
        )
        val info = JSONObject(raw).optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
        return parseSongArray(info)
    }

    override suspend fun resolveStream(
        track: MusicTrack,
        quality: AudioQuality,
        account: MusicAccount,
    ): ResolvedAudioStream? {
        val hash = pickQualityHash(track, quality)
        val albumId = track.extra["albumId"].orEmpty()
        val albumAudioId = track.extra["albumAudioId"].orEmpty()
        val base = account.apiBaseUrl.trim().trimEnd('/')

        if (base.isNotEmpty()) {
            val customUrl = runCatching {
                val raw = MusicHttp.get(
                    "$base/song/url?hash=${enc(hash)}&album_id=${enc(albumId)}&album_audio_id=${enc(albumAudioId)}",
                    kugouHeaders(account.cookie),
                )
                val obj = JSONObject(raw)
                obj.optJSONArray("url")?.optString(0).orEmpty()
                    .ifBlank { obj.optJSONObject("data")?.optString("url").orEmpty() }
                    .ifBlank { obj.optString("url") }
            }.getOrDefault("")
            if (customUrl.startsWith("http")) {
                return ResolvedAudioStream(
                    url = customUrl,
                    headers = mapOf("User-Agent" to MusicHttp.MOBILE_UA),
                    quality = quality,
                    resolvedBySourceId = id,
                    resolvedBySourceName = displayName,
                )
            }
        }

        // 官方免登录/Cookie 直连（仅免费曲目返回完整音频，试听截断曲目返回 null 交由自定义洛雪源解析完整 VIP 流）
        return runCatching {
            val raw = MusicHttp.get(
                "https://wwwapi.kugou.com/yy/index.php?r=play/getdata&hash=${enc(hash)}&album_id=${enc(albumId)}&album_audio_id=${enc(albumAudioId)}&mid=2333a1b2c3d4e5f67890123456789012",
                kugouHeaders(account.cookie),
            )
            val data = JSONObject(raw).optJSONObject("data") ?: return@runCatching null
            val playUrl = data.optString("play_url").ifBlank { data.optString("play_backup_url") }
            if (!playUrl.startsWith("http")) return@runCatching null
            val returnedDurationMs = data.optLong("timelength", 0L)
            if (track.durationMs > 90_000L && returnedDurationMs in 1..65_000L) {
                // 60 秒试听片段，放弃并交给自定义洛雪音源或跨平台换源
                return@runCatching null
            }
            ResolvedAudioStream(
                url = playUrl,
                headers = mapOf("User-Agent" to MusicHttp.MOBILE_UA),
                quality = quality,
                resolvedBySourceId = id,
                resolvedBySourceName = displayName,
            )
        }.getOrNull()
    }

    override suspend fun fetchLyric(track: MusicTrack, account: MusicAccount): LyricResult {
        return runCatching {
            val hash = track.extra["hash"]?.takeIf { it.isNotBlank() } ?: track.songId
            val krc = fetchWordByWordKrc(
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                hash = hash,
                cookie = account.cookie,
            )
            if (krc.isNotBlank()) {
                return@runCatching LyricResult(rawLrc = krc, wordByWordRaw = krc)
            }
            val searchRaw = MusicHttp.get(
                "http://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${enc(track.title)}&duration=${track.durationMs.coerceAtLeast(0L)}&hash=${enc(hash)}",
                kugouHeaders(account.cookie),
            )
            val cand = JSONObject(searchRaw).optJSONArray("candidates")?.optJSONObject(0)
                ?: return@runCatching LyricResult()
            val cid = cand.optString("id")
            val accessKey = cand.optString("accesskey")
            if (cid.isBlank() || accessKey.isBlank()) return@runCatching LyricResult()

            val dlRaw = MusicHttp.get(
                "http://lyrics.kugou.com/download?ver=1&client=pc&id=${enc(cid)}&accesskey=${enc(accessKey)}&fmt=lrc&charset=utf8",
                kugouHeaders(account.cookie),
            )
            val contentB64 = JSONObject(dlRaw).optString("content")
            if (contentB64.isBlank()) return@runCatching LyricResult()
            val decoded = String(Base64.decode(contentB64, Base64.DEFAULT), Charsets.UTF_8)
            LyricResult(rawLrc = decoded)
        }.onFailure {
            Log.w(TAG, "Kugou fetchLyric failed for ${track.songId}", it)
        }.getOrDefault(LyricResult())
    }

    /**
     * 按歌曲名/歌手/时长或 Hash 检索酷狗 KRC 逐字歌词（同样可供网易云/QQ 曲目自动补齐逐字时间轴）。
     */
    suspend fun fetchWordByWordKrc(
        title: String,
        artist: String,
        durationMs: Long,
        hash: String = "",
        cookie: String = "",
    ): String = runCatching {
        val keyword = if (artist.isNotBlank() && artist != "未知歌手") "$artist - $title" else title
        val searchRaw = MusicHttp.get(
            "http://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${enc(keyword)}&duration=${durationMs.coerceAtLeast(0L)}&hash=${enc(hash)}",
            kugouHeaders(cookie),
        )
        val candidates = JSONObject(searchRaw).optJSONArray("candidates") ?: return@runCatching ""
        val normTarget = title.lowercase().replace(Regex("[\\s()（）\\[\\]【】·.,，。\\-_/]+"), "")
        var chosen: JSONObject? = null
        for (i in 0 until candidates.length()) {
            val c = candidates.optJSONObject(i) ?: continue
            if (hash.isNotBlank()) {
                chosen = c
                break
            }
            val cSong = c.optString("song").lowercase().replace(Regex("[\\s()（）\\[\\]【】·.,，。\\-_/]+"), "")
            if (normTarget.isEmpty() || cSong == normTarget || cSong.contains(normTarget) || normTarget.contains(cSong)) {
                chosen = c
                break
            }
        }
        val cand = chosen ?: return@runCatching ""
        val cid = cand.optString("id")
        val accessKey = cand.optString("accesskey")
        if (cid.isBlank() || accessKey.isBlank()) return@runCatching ""

        val dlRaw = MusicHttp.get(
            "http://lyrics.kugou.com/download?ver=1&client=pc&id=${enc(cid)}&accesskey=${enc(accessKey)}&fmt=krc&charset=utf8",
            kugouHeaders(cookie),
        )
        val contentB64 = JSONObject(dlRaw).optString("content")
        LrcParser.decodeKrcBase64(contentB64)
    }.getOrDefault("")

    private fun pickQualityHash(track: MusicTrack, quality: AudioQuality): String {
        val base = track.extra["hash"]?.takeIf { it.isNotBlank() } ?: track.songId
        val h320 = track.extra["hash320"].orEmpty()
        val hFlac = track.extra["hashFlac"].orEmpty()
        return when (quality) {
            AudioQuality.HIRES, AudioQuality.LOSSLESS -> hFlac.ifBlank { h320 }.ifBlank { base }
            AudioQuality.HIGH -> h320.ifBlank { base }
            AudioQuality.STANDARD -> base
        }
    }

    private fun parseSongArray(arr: JSONArray): List<MusicTrack> {
        val list = ArrayList<MusicTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val hash = s.optString("hash").trim()
            if (hash.isBlank()) continue
            val hash320 = s.optString("320hash").trim()
            val hashFlac = s.optString("sqhash").trim()

            var title = cleanText(s.optString("songname"))
            var artist = cleanText(s.optString("singername"))
            if (title.isBlank()) {
                val filename = cleanText(s.optString("filename"))
                val sep = filename.indexOf(" - ")
                if (sep > 0) {
                    if (artist.isBlank()) artist = filename.substring(0, sep).trim()
                    title = filename.substring(sep + 3).trim()
                } else {
                    title = filename
                }
            }
            if (title.isBlank()) continue

            val albumName = cleanText(s.optString("album_name")).ifBlank { cleanText(s.optString("remark")) }
            val albumId = s.optString("album_id").trim().takeIf { it != "0" }.orEmpty()
            val albumAudioId = s.optLong("album_audio_id", 0L).takeIf { it > 0L }?.toString()
                ?: s.optString("album_audio_id").trim().takeIf { it != "0" }.orEmpty()

            val transParam = s.optJSONObject("trans_param")
            val cover = normalizeCover(
                transParam?.optString("union_cover").orEmpty()
                    .ifBlank { s.optString("imgurl") },
            )
            val payType = s.optInt("pay_type", 0)
            val privilege = s.optInt("privilege", 0)

            val extra = LinkedHashMap<String, String>()
            extra["hash"] = hash
            if (hash320.isNotBlank()) extra["hash320"] = hash320
            if (hashFlac.isNotBlank()) extra["hashFlac"] = hashFlac
            if (albumId.isNotBlank()) extra["albumId"] = albumId
            if (albumAudioId.isNotBlank()) extra["albumAudioId"] = albumAudioId

            list += MusicTrack(
                songId = hash,
                sourceId = id,
                sourceName = displayName,
                title = title,
                artist = artist.ifBlank { "未知歌手" },
                album = albumName,
                coverUrl = cover,
                durationMs = s.optLong("duration", 0L) * 1_000L,
                vip = payType > 0 || privilege >= 8,
                extra = extra,
            )
        }
        return list
    }

    private fun normalizeCover(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.replace("{size}", "400").replace("http://", "https://")
    }

    private fun cleanText(raw: String): String =
        raw.replace(HTML_TAG_REGEX, "").trim()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
