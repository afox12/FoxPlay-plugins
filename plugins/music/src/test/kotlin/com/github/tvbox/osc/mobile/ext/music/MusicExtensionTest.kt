package com.github.tvbox.osc.mobile.ext.music

import com.github.tvbox.osc.mobile.ext.music.model.CustomSourceKind
import com.github.tvbox.osc.mobile.ext.music.model.LrcParser
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.provider.KugouMusicProvider
import com.github.tvbox.osc.mobile.ext.music.provider.MusicHttp
import com.github.tvbox.osc.mobile.ext.music.provider.MusicProviders
import com.github.tvbox.osc.mobile.ext.music.provider.NeteaseMusicProvider
import com.github.tvbox.osc.mobile.ext.music.provider.QqMusicProvider
import com.github.tvbox.osc.mobile.ext.music.source.JsMusicSourceSandbox
import com.github.tvbox.osc.mobile.ext.music.source.JsonMusicSourceEngine
import com.github.tvbox.osc.mobile.ext.music.source.MusicSourceCoordinator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicExtensionTest {

    @Test
    fun bilingualLrcParserAlignsTranslationsAndMultiTimestamps() {
        val raw = """
            [ti:晴天]
            [offset:100]
            [00:10.50][01:10.50]故事的小黄花
            [00:15.200]从出生那年就飘着
        """.trimIndent()
        val trans = """
            [00:10.50]Little yellow flower of the story
            [00:15.30]Drifting since the year of birth
        """.trimIndent()

        val lines = LrcParser.parse(raw, trans)
        assertEquals(3, lines.size)
        assertEquals(10_400L, lines[0].timeMs)
        assertEquals("故事的小黄花", lines[0].text)
        assertEquals("Little yellow flower of the story", lines[0].translation)
        assertEquals(15_100L, lines[1].timeMs)
        assertEquals("Drifting since the year of birth", lines[1].translation)
        assertEquals(70_400L, lines[2].timeMs)

        assertEquals(-1, LrcParser.activeLineIndex(lines, 2_000L))
        assertEquals(0, LrcParser.activeLineIndex(lines, 10_450L))
        assertEquals(1, LrcParser.activeLineIndex(lines, 20_000L))
        assertEquals(2, LrcParser.activeLineIndex(lines, 75_000L))
    }

    @Test
    fun parseImportedJsAndJsonAudioSourcesExtractsMetadata() {
        val lxScript = """
            /**
             * @name 洛雪聚合无损源
             * @version 2.1.0
             * @author Community
             * @description 支持多平台无损换源
             */
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, ({ source, action, info }) => {});
            send(EVENT_NAMES.inited, { sources: {} });
        """.trimIndent()
        val parsedJs = JsonMusicSourceEngine.parseImportedSource(lxScript, "https://example.com/lx.js")
        assertEquals(CustomSourceKind.JS, parsedJs.kind)
        assertEquals("洛雪聚合无损源", parsedJs.name)
        assertEquals("2.1.0", parsedJs.version)
        assertEquals("Community", parsedJs.author)
        assertTrue("netease" in parsedJs.supportedPlatforms && "qq" in parsedJs.supportedPlatforms)

        val parsedJson = JsonMusicSourceEngine.parseImportedSource(JsonMusicSourceEngine.SAMPLE_JSON_TEMPLATE)
        assertEquals(CustomSourceKind.JSON, parsedJson.kind)
        assertEquals("custom_demo_json", parsedJson.id)
        assertEquals("示例 JSON 音源", parsedJson.name)

        val sampleNode = JSONObject("""{"data":{"url":"https://cdn.example.com/1.flac"}}""")
        assertEquals("https://cdn.example.com/1.flac", JsonMusicSourceEngine.extractString(sampleNode, "data.url"))
        assertEquals("wy", JsonMusicSourceEngine.toShortPlatformCode("netease"))
        assertEquals("tx", JsonMusicSourceEngine.toShortPlatformCode("qq"))
    }

    @Test
    fun officialCookieValidationRecognizesNeteaseAndQqLogins() {
        assertFalse(NeteaseMusicProvider.hasAuthCookie("NMTID=abc; __csrf=123"))
        assertTrue(NeteaseMusicProvider.hasAuthCookie("os=pc; MUSIC_U=8899aabbcc; __csrf=123"))

        assertFalse(QqMusicProvider.hasAuthCookie("pgv_pvid=12345"))
        assertTrue(QqMusicProvider.hasAuthCookie("uin=o12345678; qm_keyst=Q_H_L_abcdef"))
        assertTrue(QqMusicProvider.hasAuthCookie("wxuin=1152921504; qm_keyst=W_X_abcdef"))

        val merged = MusicHttp.mergeSetCookies(
            "os=pc",
            listOf("MUSIC_U=token123; Path=/; Max-Age=1296000; HttpOnly", "__csrf=csrf456; Path=/"),
        )
        assertTrue(NeteaseMusicProvider.hasAuthCookie(merged))
    }

    @Test
    fun crossSourceTrackMatcherPicksClosestTitleArtistAndDuration() {
        val target = MusicTrack(
            songId = "100",
            sourceId = "netease",
            sourceName = "网易云音乐",
            title = "夜曲",
            artist = "周杰伦",
            durationMs = 226_000L,
        )
        val candidates = listOf(
            MusicTrack("1", "qq", "QQ 音乐", "夜曲 (Live)", "其他歌手", durationMs = 290_000L),
            MusicTrack("2", "qq", "QQ 音乐", "夜曲", "周杰伦", durationMs = 226_500L, vip = false),
            MusicTrack("3", "qq", "QQ 音乐", "七里香", "周杰伦", durationMs = 299_000L),
        )
        val best = MusicSourceCoordinator.pickBestMatch(target, candidates)
        assertNotNull(best)
        assertEquals("2", best?.songId)
    }

    @Test
    fun lxDualPlatformScriptDetectsWyAndKgAndBuildsKugouQualityHashes() {
        val dualLxScript = """
            /**
             * @name 自建双平台音源 (网易云+酷狗概念版)
             * @version 2.4.0
             */
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, ({ source, action, info }) => {});
            send(EVENT_NAMES.inited, {
              sources: {
                wy: { name: '网易云音乐', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] },
                kg: { name: '酷狗概念版', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] }
              }
            });
        """.trimIndent()
        val parsed = JsonMusicSourceEngine.parseImportedSource(dualLxScript)
        assertTrue(parsed.isLxStreamScript)
        assertFalse(parsed.isSearchCapable)
        assertTrue(parsed.supportsPlatform("netease"))
        assertTrue(parsed.supportsPlatform("kugou"))
        assertFalse(parsed.supportsPlatform("qq"))

        // 即使旧存档中 supportedPlatforms 含 "*"，LX 脚本也应严格按 sources 声明匹配平台
        val legacyStored = parsed.copy(supportedPlatforms = listOf("netease", "qq", "*"))
        assertTrue(legacyStored.supportsPlatform("netease"))
        assertTrue(legacyStored.supportsPlatform("kugou"))
        assertFalse(legacyStored.supportsPlatform("qq"))

        assertNotNull(MusicProviders.of("kugou"))
        assertEquals(KugouMusicProvider, MusicProviders.of("kugou"))

        val kgTrack = MusicTrack(
            songId = "HASH128",
            sourceId = "kugou",
            sourceName = "酷狗音乐",
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
            extra = mapOf(
                "hash" to "HASH128",
                "hash320" to "HASH320",
                "hashFlac" to "HASHFLAC",
                "albumId" to "958909",
                "albumAudioId" to "32029513",
            ),
        )
        val musicInfo = JsMusicSourceSandbox.buildMusicItemJson(kgTrack, "kg")
        assertEquals("HASH128", musicInfo.getString("hash"))
        assertEquals("958909", musicInfo.getString("albumId"))
        assertEquals("32029513", musicInfo.getString("albumAudioId"))
        assertEquals("HASH320", musicInfo.getJSONObject("_types").getJSONObject("320k").getString("hash"))
        assertEquals("HASHFLAC", musicInfo.getJSONObject("_types").getJSONObject("flac").getString("hash"))
    }

    @Test
    fun wordByWordKrcAndYrcParserComputesSmoothCharacterProgress() {
        val sampleKrc = """
            [1000,1200]<0,400,0>故<400,400,0>事<800,400,0>里
            [2500,1000]<0,500,0>晴<500,500,0>天
        """.trimIndent()
        val parsedKrc = LrcParser.parse(rawLrc = "", translatedLrc = "[00:01.00]In the story", wordByWordRaw = sampleKrc)
        assertEquals(2, parsedKrc.size)
        assertEquals("故事里", parsedKrc[0].text)
        assertEquals("In the story", parsedKrc[0].translation)
        assertEquals(3, parsedKrc[0].words.size)
        assertEquals(1400L, parsedKrc[0].words[1].startMs)

        // 在 1200ms 时：第 1 个字 "故" (1000..1400ms) 恰好唱完 50% -> 0.5f
        assertEquals(0.5f, LrcParser.computeHighlightChars(parsedKrc[0], 1200L), 0.02f)
        // 在 1600ms 时："故" 唱完 + "事" (1400..1800ms) 唱完 50% -> 1.5f
        assertEquals(1.5f, LrcParser.computeHighlightChars(parsedKrc[0], 1600L), 0.02f)
        // 在 2300ms 时：整句 3 个字全部唱完 -> 3.0f
        assertEquals(3.0f, LrcParser.computeHighlightChars(parsedKrc[0], 2300L), 0.02f)

        val sampleYrc = "[5000,900](5000,300,0)风(5300,600,0)吹过"
        val parsedYrc = LrcParser.parse(rawLrc = "", wordByWordRaw = sampleYrc)
        assertEquals(1, parsedYrc.size)
        assertEquals("风吹过", parsedYrc[0].text)
        assertEquals(2, parsedYrc[0].words.size)
        // 5600ms 时："风"(1字) + "吹过"(2字) 的一半 = 2.0f
        assertEquals(2.0f, LrcParser.computeHighlightChars(parsedYrc[0], 5600L), 0.02f)
    }
}
