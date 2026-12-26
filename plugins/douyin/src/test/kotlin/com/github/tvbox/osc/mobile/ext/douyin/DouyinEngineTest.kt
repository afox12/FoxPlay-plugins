package com.github.tvbox.osc.mobile.ext.douyin

import com.github.tvbox.osc.mobile.ext.douyin.engine.DeclarativeShortVideoEngine
import com.github.tvbox.osc.mobile.ext.douyin.engine.ShortVideoSourceImporter
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoQuality
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoSourceKind
import com.github.tvbox.osc.mobile.ext.douyin.model.formatCompactCount
import com.github.tvbox.osc.mobile.ext.douyin.model.formatDurationClock
import com.github.tvbox.osc.mobile.ext.douyin.network.DouyinHttp
import com.github.tvbox.osc.mobile.ext.douyin.provider.DouyinFeedCoordinator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class DouyinEngineTest {

    @Test
    fun `formats compact counts and video durations cleanly`() {
        assertEquals("0", formatCompactCount(0L))
        assertEquals("9821", formatCompactCount(9_821L))
        assertEquals("12.8万", formatCompactCount(128_400L))
        assertEquals("2.5亿", formatCompactCount(250_000_000L))

        assertEquals("00:15", formatDurationClock(15_400L))
        assertEquals("02:05", formatDurationClock(125_000L))
        assertEquals("1:01:09", formatDurationClock(3_669_000L))
    }

    @Test
    fun `extracts share url or aweme numeric id from pasted share text`() {
        val shareCopy = "7.46 复制打开抖音，看看【旅行风景的作品】绝美日落 #旅行 https://v.douyin.com/iY8aBcDe/ 复制此链接"
        assertEquals("https://v.douyin.com/iY8aBcDe/", DouyinFeedCoordinator.extractUrlOrId(shareCopy))

        val idCopy = "作品ID 7451234567890123456 快来看看"
        assertEquals("7451234567890123456", DouyinFeedCoordinator.extractUrlOrId(idCopy))
    }

    @Test
    fun `parses video item hashtags multi-quality prioritization and image posts`() {
        val json = JSONObject(
            """
            {
              "videoId": "7400001",
              "title": "雪山延时摄影 #摄影 #风光 #旅行",
              "playUrl": "https://cdn-fallback.example.com/720p.mp4",
              "width": 1080,
              "height": 1920,
              "qualities": [
                {
                  "id": "720p_h264",
                  "label": "720P H.264",
                  "url": "https://cdn1.example.com/720p_264.mp4",
                  "codec": "h264",
                  "height": 720,
                  "bitrate": 1200000
                },
                {
                  "id": "1080p_h264",
                  "label": "1080P 高清",
                  "url": "https://cdn1.example.com/1080p_264.mp4",
                  "backupUrls": ["https://cdn2.example.com/1080p_264.mp4"],
                  "codec": "h264",
                  "height": 1080,
                  "bitrate": 2800000
                },
                {
                  "id": "1080p_hevc",
                  "label": "1080P H.265",
                  "url": "https://cdn1.example.com/1080p_265.mp4",
                  "codec": "bytevc1",
                  "height": 1080,
                  "bitrate": 2100000
                }
              ],
              "author": {
                "id": "u_100",
                "secUid": "MS4wLjABAAAA_test",
                "name": "风光摄影师"
              }
            }
            """.trimIndent(),
        )
        val parsed = ShortVideoItem.fromJson(json, "dy", "抖音")
        assertNotNull(parsed)
        parsed!!
        assertEquals(listOf("摄影", "风光", "旅行"), parsed.tags)
        assertFalse(parsed.isImagePost)
        assertFalse(parsed.isLandscapeVideo)

        // 默认优先 H.264 1080P，其次备份 CDN，再回退其他档位
        val defaultUrls = parsed.allCandidateUrls(preferHevc = false)
        assertEquals("https://cdn1.example.com/1080p_264.mp4", defaultUrls.first().first)
        assertEquals("https://cdn2.example.com/1080p_264.mp4", defaultUrls[1].first)

        // 开启 HEVC 偏好后优先选择 bytevc1 1080P
        val hevcUrls = parsed.allCandidateUrls(preferHevc = true)
        assertEquals("https://cdn1.example.com/1080p_265.mp4", hevcUrls.first().first)

        // 图集笔记识别
        val imagePostJson = JSONObject(
            """
            {
              "videoId": "7400002",
              "title": "今日穿搭分享",
              "imageUrls": ["https://img.example.com/1.webp", "https://img.example.com/2.webp"],
              "bgmUrl": "https://audio.example.com/bgm.mp3"
            }
            """.trimIndent(),
        )
        val imagePost = ShortVideoItem.fromJson(imagePostJson, "dy", "抖音")!!
        assertTrue(imagePost.isImagePost)
        assertEquals(2, imagePost.imageUrls.size)
    }

    @Test
    fun `importer supports JS header script bundle JSON and M3U playlist`() {
        val jsSource = """
            // @id douyin_web
            // @name 抖音精选
            // @color #FE2C55
            // @loginUrl https://example.org/login
            // @cookieDomains example.org, sub.example.org
            module.exports = {
              async getFeed(channelId, cursor, kp) { return { items: [], cursor: '', hasMore: false }; }
            };
        """.trimIndent()
        val parsedJs = ShortVideoSourceImporter.parseImportedSources(jsSource)
        assertEquals(1, parsedJs.size)
        assertEquals("douyin_web", parsedJs[0].id)
        assertEquals("抖音精选", parsedJs[0].name)
        assertEquals(ShortVideoSourceKind.JS, parsedJs[0].kind)
        assertEquals(listOf("example.org", "sub.example.org"), parsedJs[0].cookieDomains)

        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-logo="https://img.example.com/c1.jpg" group-title="风光频道",航拍海岸线
            https://vod.example.com/coast.mp4
            城市夜景,https://vod.example.com/night.mp4
        """.trimIndent()
        val parsedPl = ShortVideoSourceImporter.parseImportedSources(m3u)
        assertEquals(1, parsedPl.size)
        assertEquals(ShortVideoSourceKind.PLAYLIST, parsedPl[0].kind)
        val feedPage = DeclarativeShortVideoEngine.getFeed(parsedPl[0], "recommend", "0")
        assertEquals(2, feedPage.items.size)
        assertEquals("航拍海岸线", feedPage.items[0].title)
        assertEquals("风光频道", feedPage.items[0].author.name)
    }

    @Test
    fun `gzip decompression and crypto digests match expected output`() {
        val text = "foxplay-shortvideo-payload-测试"
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        val restored = String(DouyinHttp.gzipDecompress(baos.toByteArray()), Charsets.UTF_8)
        assertEquals(text, restored)
        assertEquals("e10adc3949ba59abbe56e057f20f883e", DouyinHttp.md5Hex("123456"))
    }
}
