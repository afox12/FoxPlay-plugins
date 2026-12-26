package com.github.tvbox.osc.mobile.ext.emby

import com.github.tvbox.osc.mobile.ext.emby.api.EmbyApiClient
import com.github.tvbox.osc.mobile.ext.emby.api.EmbyHttp
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbySpider
import com.github.tvbox.osc.mobile.ext.emby.bridge.EmbySpiderRegistry
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaSource
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyMediaStream
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyServerAccount
import com.github.tvbox.osc.mobile.ext.emby.model.EmbyTranscodeProfile
import com.github.tvbox.osc.mobile.ext.emby.model.MediaServerKind
import com.github.tvbox.osc.mobile.ext.emby.model.msToTicks
import com.github.tvbox.osc.mobile.ext.emby.model.normalizeServerUrl
import com.github.tvbox.osc.mobile.ext.emby.model.ticksToMs
import com.github.tvbox.osc.mobile.ext.emby.store.EmbyStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class EmbyExtensionTest {

    @Test
    fun normalizeServerUrlHandlesWebSuffixAndSubpaths() {
        assertEquals("http://192.168.1.20:8096", normalizeServerUrl("192.168.1.20:8096/"))
        assertEquals("https://emby.example.com/emby", normalizeServerUrl("https://emby.example.com/emby/web/index.html#!/home"))
        assertEquals("https://jf.example.com/jellyfin", normalizeServerUrl("https://jf.example.com/jellyfin/web/"))
    }

    @Test
    fun buildAuthHeadersSupportsBothEmbyAndJellyfinWithoutOverwritingCustomProxyAuth() {
        val standard = EmbyHttp.buildAuthHeaders(deviceId = "dev123", accessToken = "tok_abc")
        assertTrue(standard["X-Emby-Authorization"].orEmpty().contains("Token=\"tok_abc\""))
        assertEquals(standard["X-Emby-Authorization"], standard["Authorization"])
        assertEquals("tok_abc", standard["X-Emby-Token"])

        val behindBasicAuthProxy = EmbyHttp.buildAuthHeaders(
            deviceId = "dev123",
            accessToken = "tok_abc",
            customHeaders = mapOf("Authorization" to "Basic dXNlcjpwYXNz"),
        )
        assertEquals("Basic dXNlcjpwYXNz", behindBasicAuthProxy["Authorization"])
        assertTrue(behindBasicAuthProxy["X-Emby-Authorization"].orEmpty().contains("MediaBrowser"))
        assertEquals("tok_abc", behindBasicAuthProxy["X-Emby-Token"])
    }

    @Test
    fun parseViewsAndRichMediaItemWithHdrAndResumeProgress() {
        val viewsJson = """
            {
              "Items": [
                {"Id": "v_movies", "Name": "电影", "CollectionType": "movies", "ImageTags": {"Primary": "tag1"}},
                {"Id": "v_tv", "Name": "剧集", "CollectionType": "tvshows"},
                {"Id": "v_live", "Name": "直播电视", "CollectionType": "livetv"},
                {"Id": "v_mixed", "Name": "私人珍藏", "CollectionType": ""}
              ]
            }
        """.trimIndent()
        val views = EmbyApiClient.parseUserViewsJson(viewsJson)
        assertEquals(listOf("电影", "剧集", "私人珍藏"), views.map { it.name })
        assertEquals("Movie", views[0].defaultIncludeItemTypes)
        assertEquals("Series", views[1].defaultIncludeItemTypes)

        val itemJson = JSONObject(
            """
            {
              "Id": "item_99",
              "Name": "沙丘2",
              "OriginalTitle": "Dune: Part Two",
              "Type": "Movie",
              "ProductionYear": 2024,
              "CommunityRating": 8.6,
              "OfficialRating": "PG-13",
              "RunTimeTicks": 99600000000,
              "Overview": "保罗与弗雷曼人联手展开复仇。",
              "Genres": ["科幻", "冒险"],
              "ProviderIds": {"Tmdb": "693134", "Imdb": "tt15239678"},
              "UserData": {
                "PlaybackPositionTicks": 18000000000,
                "PlayedPercentage": 18.07,
                "Played": false,
                "IsFavorite": true
              },
              "ImageTags": {"Primary": "p_tag"},
              "BackdropImageTags": ["b_tag"],
              "MediaSources": [
                {
                  "Id": "ms_4k",
                  "Name": "4K Remux",
                  "Container": "mkv",
                  "Size": 26843545600,
                  "Bitrate": 38500000,
                  "MediaStreams": [
                    {
                      "Index": 0,
                      "Type": "Video",
                      "Codec": "hevc",
                      "Width": 3840,
                      "Height": 2160,
                      "VideoRange": "HDR",
                      "VideoRangeType": "DOVIWithHDR10"
                    },
                    {
                      "Index": 1,
                      "Type": "Audio",
                      "Codec": "truehd",
                      "Profile": "Dolby TrueHD + Dolby Atmos",
                      "Channels": 8,
                      "Language": "eng"
                    },
                    {
                      "Index": 2,
                      "Type": "Subtitle",
                      "Codec": "ass",
                      "Language": "chi",
                      "IsExternal": true,
                      "IsTextSubtitleStream": true
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val item = EmbyApiClient.parseMediaItemJson(itemJson, serverId = "srv1")
        assertEquals("沙丘2", item.displayTitle)
        assertEquals("693134", item.tmdbId)
        assertTrue(item.isFavorite)
        assertFalse(item.played)
        assertEquals(1_800_000L, item.resumePositionMs)
        assertEquals(18_000_000_000L, msToTicks(ticksToMs(18_000_000_000L)))

        val badges = item.mediaSources.first().techBadges
        assertTrue(badges.contains("4K"))
        assertTrue(badges.contains("Dolby Vision"))
        assertTrue(badges.contains("HEVC"))
        assertTrue(badges.contains("TrueHD Atmos 7.1"))
        assertTrue(badges.contains("外挂字幕×1"))
    }

    @Test
    fun buildStreamUrlsAndExternalSubtitlesHandleDirectStrmAndTranscode() {
        val server = EmbyServerAccount(
            id = "s1",
            name = "Home Emby",
            kind = MediaServerKind.EMBY,
            baseUrl = "https://nas.example.com/emby",
            playbackBaseUrl = "https://cdn.example.com/emby",
            username = "alice",
            userId = "u1",
            accessToken = "secret_token",
            deviceId = "dev_01",
        )
        val mkvSource = EmbyMediaSource(
            id = "ms1",
            container = "mkv",
            directStreamUrl = "/emby/Videos/101/original.mkv?Static=true&mediaSourceId=ms1",
            streams = listOf(
                EmbyMediaStream(
                    index = 3,
                    type = "Subtitle",
                    codec = "ass",
                    language = "zh-cn",
                    isExternal = true,
                    isTextSubtitleStream = true,
                ),
                EmbyMediaStream(
                    index = 4,
                    type = "Subtitle",
                    codec = "pgssub",
                    language = "eng",
                    isExternal = false,
                ),
            ),
        )

        // 1. DirectStreamUrl 带重复 /emby 前缀时不应拼出 /emby/emby/...
        val (directUrl, directTranscode) = EmbyApiClient.buildStreamUrl(
            server = server,
            playBase = server.effectivePlaybackBaseUrl,
            itemId = "101",
            source = mkvSource,
            resolvedSourceId = "ms1",
            playSessionId = "ps1",
            profile = EmbyTranscodeProfile.DIRECT,
        )
        assertFalse(directTranscode)
        assertTrue(directUrl.startsWith("https://cdn.example.com/emby/Videos/101/original.mkv"))
        assertTrue(directUrl.contains("api_key=secret_token"))

        // 2. HLS 转码 URL
        val (hlsUrl, hlsTranscode) = EmbyApiClient.buildStreamUrl(
            server = server,
            playBase = server.effectivePlaybackBaseUrl,
            itemId = "101",
            source = mkvSource,
            resolvedSourceId = "ms1",
            playSessionId = "ps1",
            profile = EmbyTranscodeProfile.HD_8M,
        )
        assertTrue(hlsTranscode)
        assertTrue(hlsUrl.contains("/Videos/101/master.m3u8"))
        assertTrue(hlsUrl.contains("MaxHeight=720"))

        // 3. STRM 外部网盘直链不拼服务端路径
        val strmSource = EmbyMediaSource(
            id = "ms_strm",
            protocol = "Http",
            path = "https://pan-302.example.org/d/movie.mkv?sign=xyz",
        )
        val (strmUrl, _) = EmbyApiClient.buildStreamUrl(
            server = server,
            playBase = server.effectivePlaybackBaseUrl,
            itemId = "101",
            source = strmSource,
            resolvedSourceId = "ms_strm",
            playSessionId = "ps1",
            profile = EmbyTranscodeProfile.DIRECT,
        )
        assertEquals("https://pan-302.example.org/d/movie.mkv?sign=xyz", strmUrl)

        // 4. 仅提取文本/外挂字幕，跳过 PGS 图形字幕
        val subs = EmbyApiClient.extractExternalSubtitles(
            server = server,
            playBase = server.effectivePlaybackBaseUrl,
            itemId = "101",
            resolvedSourceId = "ms1",
            source = mkvSource,
        )
        assertEquals(1, subs.size)
        assertTrue(subs[0].first.contains("/Videos/101/ms1/Subtitles/3/Stream.ass"))
        assertTrue(subs[0].second.contains("简中"))
    }

    @Test
    fun storePersistenceAndSpiderPlayTokenRoundTrip() {
        val tempDir = Files.createTempDirectory("ext_emby_test").toFile()
        try {
            EmbyStore.initForTest(tempDir)
            val jf = EmbyServerAccount(
                id = "jf01",
                name = "Jellyfin NAS",
                kind = MediaServerKind.JELLYFIN,
                baseUrl = "http://10.0.0.8:8096",
                username = "admin",
                userId = "uid_1",
                accessToken = "tok_1",
                exposeAsGlobalSource = true,
            )
            EmbyStore.upsertServer(jf, makeActive = true)
            assertEquals("jf01", EmbyStore.activeServer()?.id)

            // 重新加载磁盘验证持久化
            EmbyStore.initForTest(tempDir)
            val reloaded = EmbyStore.activeServer()
            assertNotNull(reloaded)
            assertEquals(MediaServerKind.JELLYFIN, reloaded?.kind)
            assertEquals("emby_jf01", reloaded?.sourceKey)

            val dynamicSources = EmbySpiderRegistry.buildExtensionVodSources()
            assertEquals(1, dynamicSources.size)
            assertEquals("emby_jf01", dynamicSources[0].sourceBean.key)
            assertEquals(0, dynamicSources[0].sourceBean.hide)

            val encoded = EmbySpider.encodePlayToken("series_1", "ep_9", "ms_9", EmbyTranscodeProfile.FHD_20M)
            val decoded = EmbySpider.decodePlayToken(encoded)
            assertNotNull(decoded)
            assertEquals("series_1", decoded?.vodId)
            assertEquals("ep_9", decoded?.itemId)
            assertEquals("ms_9", decoded?.mediaSourceId)
            assertEquals(EmbyTranscodeProfile.FHD_20M, decoded?.profile)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun strmFilenameInfersDolbyVisionAndSkipsEmbeddedCoverVideoStream() {
        val dvStrmSource = EmbyMediaSource(
            id = "ms_dv",
            name = "可能的爱.2026.2160p.NF.WEB-DL.DV.HDR.H.265.DDP5.1.Atmos",
            path = "/可能的爱/可能的爱.2026.2160p.NF.WEB-DL.DV.HDR.H.265.DDP5.1.Atmos.(mkv).mkv",
            container = "mkv",
            streams = listOf(
                EmbyMediaStream(index = 4, type = "Video", codec = "mjpeg", width = 1071, height = 1610),
                EmbyMediaStream(index = 0, type = "Video", codec = "hevc", width = 3840, height = 2160, videoRange = "PC"),
                EmbyMediaStream(index = 1, type = "Audio", codec = "eac3", channels = 6, language = "kor"),
            ),
        )
        assertEquals("hevc", dvStrmSource.videoStream?.codec)
        assertEquals("Dolby Vision", dvStrmSource.effectiveHdrBadge)
        assertTrue(dvStrmSource.techBadges.contains("Dolby Vision"))
        assertEquals(
            "原画直连 · V1 4K Dolby Vision HEVC",
            EmbySpiderRegistry.buildPlayFlagName(EmbyTranscodeProfile.DIRECT, versionIndex = 0, totalVersions = 2, source = dvStrmSource),
        )
    }
}
