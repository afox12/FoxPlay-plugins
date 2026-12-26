package com.github.tvbox.osc.mobile.ext.livecast

import com.github.tvbox.osc.mobile.ext.livecast.engine.JsonLivePlatformEngine
import com.github.tvbox.osc.mobile.ext.livecast.engine.LiveSourceImporter
import com.github.tvbox.osc.mobile.ext.livecast.engine.M3uLiveSourceEngine
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveRoomItem
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveSourceKind
import com.github.tvbox.osc.mobile.ext.livecast.network.LiveCastHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream

class LiveCastEngineTest {

    @Test
    fun `parses online viewer counts in wan and raw formats`() {
        val (wanVal, wanTxt) = LiveRoomItem.parseOnlineCount("48.5万")
        assertEquals(485_000L, wanVal)
        assertEquals("48.5万", wanTxt)

        val (numVal, _) = LiveRoomItem.parseOnlineCount(12345)
        assertEquals(12_345L, numVal)
    }

    @Test
    fun `inflates zlib compressed payload and computes hashes`() {
        val plain = """{"cmd":"DANMU_MSG","info":[[0,1,25,16777215],"666666",[100,"主播好"]]}"""
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos).use { it.write(plain.toByteArray(Charsets.UTF_8)) }
        val inflated = String(LiveCastHttp.zlibInflate(baos.toByteArray()), Charsets.UTF_8)
        assertEquals(plain, inflated)

        assertEquals("e10adc3949ba59abbe56e057f20f883e", LiveCastHttp.md5Hex("123456"))
        assertEquals(64, LiveCastHttp.sha256Hex("foxplay").length)
        assertEquals(64, LiveCastHttp.hmacSha256Hex("secret", "foxplay").length)
    }

    @Test
    fun `importer recognizes standalone JS platform, declarative JSON, and M3U genre formats`() {
        val jsCode = """
            // @id huya
            // @name 虎牙直播
            // @group 游戏综合
            // @color #FF7A00
            module.exports = {
              async getRecommendRooms(page) { return []; }
            };
        """.trimIndent()
        val jsParsed = LiveSourceImporter.parseImportedSources(jsCode)
        assertEquals(1, jsParsed.size)
        assertEquals("huya", jsParsed[0].id)
        assertEquals("虎牙直播", jsParsed[0].name)
        assertEquals(LiveSourceKind.JS, jsParsed[0].kind)
        assertEquals("#FF7A00", jsParsed[0].badgeColorHex)

        val jsonStatic = """
            {
              "id": "demo_json",
              "name": "测试JSON台",
              "rooms": [
                { "roomId": "101", "title": "赛事主舞台", "streamerName": "官方解说", "playUrl": "https://example.com/a.flv#https://example.com/b.m3u8" }
              ]
            }
        """.trimIndent()
        val jsonParsed = LiveSourceImporter.parseImportedSources(jsonStatic)
        assertEquals(1, jsonParsed.size)
        assertEquals(LiveSourceKind.JSON_API, jsonParsed[0].kind)
        val rec = JsonLivePlatformEngine.getRecommendRooms(jsonParsed[0], page = 1)
        assertEquals(1, rec.rooms.size)
        val play = JsonLivePlatformEngine.resolvePlayback(jsonParsed[0], rec.rooms[0], "")
        assertEquals(2, play.lines.size)

        val m3uGenre = """
            赛事直播,#genre#
            LPL主舞台,https://cdn1.example.com/lpl.m3u8
            LPL主舞台,https://cdn2.example.com/lpl.flv
            综合频道,#genre#
            游戏资讯台,https://cdn1.example.com/news.m3u8
        """.trimIndent()
        val m3uParsed = LiveSourceImporter.parseImportedSources(m3uGenre)
        assertEquals(1, m3uParsed.size)
        assertEquals(LiveSourceKind.M3U, m3uParsed[0].kind)
        val m3uRooms = M3uLiveSourceEngine.getRecommendRooms(m3uParsed[0], 1).rooms
        assertEquals(2, m3uRooms.size)
        val mergedPlay = M3uLiveSourceEngine.resolvePlayback(m3uParsed[0], m3uRooms[0])
        assertEquals(2, mergedPlay.lines.size)
        assertTrue(mergedPlay.lines[0].url.contains("cdn1"))
        assertTrue(mergedPlay.lines[1].url.contains("cdn2"))
    }
}
