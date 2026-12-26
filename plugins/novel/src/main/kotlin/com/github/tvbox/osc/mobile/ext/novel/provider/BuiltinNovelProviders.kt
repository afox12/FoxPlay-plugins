package com.github.tvbox.osc.mobile.ext.novel.provider

import com.github.tvbox.osc.mobile.ext.novel.engine.TextPurifier
import com.github.tvbox.osc.mobile.ext.novel.model.ExploreCategory
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapterContent
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceKind
import com.github.tvbox.osc.mobile.ext.novel.model.NovelSourceRecord
import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import com.github.tvbox.osc.mobile.ext.novel.network.NovelHttp
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 内置免配置书城（榜单 + 全部分类无限下拉）与传世公版文库提供方
 */
object BuiltinNovelProviders {
    const val SOURCE_FANQIE_ID = "builtin_fanqie"
    const val SOURCE_FANQIE_NAME = "热门书城"

    const val SOURCE_CLASSICS_ID = "builtin_classics"
    const val SOURCE_CLASSICS_NAME = "传世经典"

    private const val PAGE_STEP = 25

    val fanqieRecord = NovelSourceRecord(
        id = SOURCE_FANQIE_ID,
        name = SOURCE_FANQIE_NAME,
        group = "内置书城",
        baseUrl = "https://novel.snssdk.com",
        kind = NovelSourceKind.BUILTIN,
        enabled = true,
        searchable = true,
        exploreEnabled = true,
        weight = 100,
        exploreCategories = listOf(
            ExploreCategory("男频·阅读榜", "rank:1:1"),
            ExploreCategory("男频·新书榜", "rank:1:2"),
            ExploreCategory("男频·完本榜", "rank:1:3"),
            ExploreCategory("男频·口碑榜", "rank:1:4"),
            ExploreCategory("传统玄幻", "cat:258"),
            ExploreCategory("东方仙侠", "cat:259"),
            ExploreCategory("都市日常", "cat:261"),
            ExploreCategory("都市种田", "cat:263"),
            ExploreCategory("科幻末世", "cat:8"),
            ExploreCategory("历史古代", "cat:12"),
            ExploreCategory("西方奇幻", "cat:6"),
            ExploreCategory("游戏体育", "cat:15"),
            ExploreCategory("女频·阅读榜", "rank:2:1"),
            ExploreCategory("女频·新书榜", "rank:2:2"),
            ExploreCategory("女频·完本榜", "rank:2:3"),
            ExploreCategory("玄幻言情", "cat:5"),
            ExploreCategory("职场婚恋", "cat:2"),
            ExploreCategory("快穿奇缘", "cat:3"),
            ExploreCategory("悬疑推理", "cat:10"),
        ),
    )

    val classicsRecord = NovelSourceRecord(
        id = SOURCE_CLASSICS_ID,
        name = SOURCE_CLASSICS_NAME,
        group = "公版文库",
        baseUrl = "foxplay://classics",
        kind = NovelSourceKind.BUILTIN,
        enabled = true,
        searchable = true,
        exploreEnabled = true,
        weight = 90,
        exploreCategories = listOf(
            ExploreCategory("全部经典", "all"),
            ExploreCategory("兵法哲学", "philosophy"),
            ExploreCategory("古典名著", "classic"),
            ExploreCategory("近代文学", "modern"),
        ),
    )

    fun builtinSources(): List<NovelSourceRecord> = listOf(fanqieRecord, classicsRecord)

    /**
     * 支持榜单 (`rank:<side>:<type>`) 与无限滚动书库分类 (`cat:<categoryId>`)，返回 `(books, hasMore)`
     */
    fun fetchFanqieDiscover(categoryCode: String, page: Int = 1): Pair<List<NovelBook>, Boolean> {
        val safePage = page.coerceAtLeast(1)
        val offset = (safePage - 1) * PAGE_STEP

        val isCategory = categoryCode.startsWith("cat:")
        val url = if (isCategory) {
            val catId = categoryCode.removePrefix("cat:").trim().toIntOrNull() ?: 258
            "https://novel.snssdk.com/api/novel/channel/homepage/new_category/book_list/v1/" +
                "?aid=1967&app_name=novelapp&channel=0&device_platform=android&version_code=589" +
                "&parent_enterfrom=novel_channel_category.tab.&offset=$offset&limit=$PAGE_STEP&category_id=$catId"
        } else {
            val clean = categoryCode.removePrefix("rank:")
            val parts = clean.split(':')
            val sideType = parts.getOrNull(0)?.toIntOrNull() ?: 1
            val rankType = parts.getOrNull(1)?.toIntOrNull() ?: 1
            "https://novel.snssdk.com/api/novel/channel/homepage/rank/rank_list/v2/" +
                "?aid=1967&app_name=novelapp&channel=0&device_platform=android&os_version=12&version_code=589" +
                "&side_type=$sideType&type=$rankType&offset=$offset&limit=$PAGE_STEP"
        }

        val raw = NovelHttp.get(url)
        val dataObj = JSONObject(raw).optJSONObject("data") ?: return emptyList<NovelBook>() to false
        val arr: JSONArray = (if (isCategory) dataObj.optJSONArray("data") else dataObj.optJSONArray("result"))
            ?: dataObj.optJSONArray("result")
            ?: dataObj.optJSONArray("data")
            ?: return emptyList<NovelBook>() to false

        val hasMoreFlag = if (dataObj.has("has_more")) {
            dataObj.optBoolean("has_more", arr.length() >= PAGE_STEP)
        } else {
            arr.length() >= 10
        }

        val seenIds = HashSet<String>()
        val out = ArrayList<NovelBook>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val bookId = item.optString("book_id").trim()
            val title = item.optString("book_name").ifEmpty { item.optString("title") }.trim()
            if (bookId.isEmpty() || title.isEmpty() || !seenIds.add(bookId)) continue
            val statusLabel = when (item.optString("creation_status")) {
                "0" -> "已完结"
                "1" -> "连载中"
                else -> ""
            }
            val wordCountRaw = item.optLong("word_number", 0L)
            val wordLabel = if (wordCountRaw >= 10_000L) String.format("%.1f万字", wordCountRaw / 10_000.0) else ""
            out += NovelBook(
                id = bookId,
                sourceId = SOURCE_FANQIE_ID,
                sourceName = SOURCE_FANQIE_NAME,
                title = title,
                author = item.optString("author").trim(),
                coverUrl = item.optString("thumb_url").ifEmpty { item.optString("audio_thumb_uri") }.trim(),
                intro = item.optString("abstract").trim(),
                category = item.optString("category").trim(),
                status = statusLabel,
                wordCount = wordLabel,
                score = item.optString("score").takeIf { it.isNotBlank() && it != "0" && it != "0.0" }.orEmpty(),
                detailUrl = "https://fanqienovel.com/page/$bookId",
                tocUrl = "https://fanqienovel.com/api/reader/directory/detail?bookId=$bookId",
            )
        }
        return out to (hasMoreFlag && out.isNotEmpty())
    }

    fun searchFanqie(keyword: String, page: Int = 1): List<NovelBook> {
        val offset = ((page - 1).coerceAtLeast(0)) * 10
        val encoded = NovelHttp.urlEncode(keyword)
        val url = "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/" +
            "?device_platform=android&parent_enterfrom=novel_channel_search.tab.&offset=$offset&aid=1967&q=$encoded"
        val raw = NovelHttp.get(url)
        val root = JSONObject(raw)
        val arr = root.optJSONObject("data")?.optJSONArray("ret_data") ?: return emptyList()
        val seenIds = HashSet<String>()
        val out = ArrayList<NovelBook>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val bookId = item.optString("book_id").trim()
            val title = item.optString("title").ifEmpty { item.optString("book_name") }
                .replace(Regex("""</?em>""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (bookId.isEmpty() || title.isEmpty() || !seenIds.add(bookId)) continue
            val statusLabel = when (item.optString("creation_status")) {
                "0" -> "已完结"
                "1" -> "连载中"
                else -> ""
            }
            out += NovelBook(
                id = bookId,
                sourceId = SOURCE_FANQIE_ID,
                sourceName = SOURCE_FANQIE_NAME,
                title = title,
                author = item.optString("author").trim(),
                coverUrl = item.optString("thumb_url").ifEmpty { item.optString("audio_thumb_uri") }.trim(),
                intro = item.optString("abstract").trim(),
                category = item.optString("category").trim(),
                status = statusLabel,
                score = item.optString("score").takeIf { it.isNotBlank() && it != "0" }.orEmpty(),
                detailUrl = "https://fanqienovel.com/page/$bookId",
                tocUrl = "https://fanqienovel.com/api/reader/directory/detail?bookId=$bookId",
            )
        }
        return out
    }

    fun fetchFanqieChapters(book: NovelBook): List<NovelChapter> {
        val url = "https://fanqienovel.com/api/reader/directory/detail?bookId=${book.id}"
        val raw = NovelHttp.get(url)
        val data = JSONObject(raw).optJSONObject("data") ?: return emptyList()
        val volumes = data.optJSONArray("chapterListWithVolume") ?: return emptyList()
        val chapters = ArrayList<NovelChapter>()
        for (v in 0 until volumes.length()) {
            val volArr = volumes.optJSONArray(v) ?: continue
            for (c in 0 until volArr.length()) {
                val obj = volArr.optJSONObject(c) ?: continue
                val itemId = obj.optString("itemId").ifEmpty { obj.optString("item_id") }.trim()
                val title = obj.optString("title").trim()
                if (itemId.isEmpty() || title.isEmpty()) continue
                val idx = chapters.size
                chapters += NovelChapter(
                    index = idx,
                    id = itemId,
                    title = title,
                    url = "fanqie://item/$itemId?bookId=${book.id}",
                    volumeName = obj.optString("volume_name").trim(),
                    isVip = obj.optInt("needPay", 0) == 1 || obj.optBoolean("isChapterLock", false),
                )
            }
        }
        return chapters
    }

    fun tryFetchFanqieGatewayContent(
        book: NovelBook,
        chapter: NovelChapter,
        autoPurifyAds: Boolean,
        replaceRules: List<ReplaceRule>,
    ): NovelChapterContent? {
        val template = NovelStore.fanqieContentApiTemplate.trim()
        if (template.isEmpty()) return null

        val requestUrl = if (template.contains("{{itemId}}") || template.contains("{item_id}")) {
            template
                .replace("{{itemId}}", chapter.id)
                .replace("{item_id}", chapter.id)
                .replace("{{bookId}}", book.id)
                .replace("{book_id}", book.id)
        } else {
            val sep = if (template.contains("?")) "&" else "?"
            "${template}${sep}item_id=${chapter.id}&book_id=${book.id}"
        }

        val resp = NovelHttp.get(requestUrl)
        val trimmed = resp.trim()
        val contentRaw = if (trimmed.startsWith("{")) {
            val json = JSONObject(trimmed)
            json.optJSONObject("data")?.optString("content")
                ?.takeIf { it.isNotBlank() }
                ?: json.optJSONObject("data")?.optJSONObject("data")?.optString("content")
                ?.takeIf { it.isNotBlank() }
                ?: json.optString("content")
        } else {
            trimmed
        }

        val paragraphs = TextPurifier.normalizeToParagraphs(
            rawContent = contentRaw,
            chapterTitle = chapter.title,
            autoPurifyAds = autoPurifyAds,
            replaceRules = replaceRules,
        )
        if (paragraphs.isEmpty()) return null
        return NovelChapterContent(
            chapterIndex = chapter.index,
            title = chapter.title,
            paragraphs = paragraphs,
            sourceId = SOURCE_FANQIE_ID,
            sourceName = "$SOURCE_FANQIE_NAME · 网关",
        )
    }

    // ---------------------------------------------------------------- Built-in Classics Library

    private data class ClassicEntry(
        val id: String,
        val title: String,
        val author: String,
        val categoryTag: String,
        val categoryLabel: String,
        val intro: String,
        val chapters: List<Pair<String, String>>,
    )

    private val CLASSICS: List<ClassicEntry> by lazy {
        listOf(
            ClassicEntry(
                id = "sunzi_art_of_war",
                title = "孙子兵法（十三篇全译珍藏）",
                author = "〔春秋〕孙武",
                categoryTag = "philosophy",
                categoryLabel = "兵法哲学",
                intro = "中国现存最早的兵书，也是世界上最早的军事著作，被誉为「兵学圣典」。全书共十三篇，涵盖计、作战、谋攻、形、势、虚实、军争、九变、行军、地形、九地、火攻、用间。",
                chapters = listOf(
                    "始计第一" to """
                        孙子曰：兵者，国之大事，死生之地，存亡之道，不可不察也。
                        故经之以五事，校之以计，而索其情：一曰道，二曰天，三曰地，四曰将，五曰法。道者，令民与上同意也，故可以与之死，可以与之生，而不畏危。天者，阴阳、寒暑、时制也。地者，远近、险易、广狭、死生也。将者，智、信、仁、勇、严也。法者，曲制、官道、主用也。凡此五者，将莫不闻，知之者胜，不知者不胜。
                        故校之以计，而索其情，曰：主孰有道？将孰有能？天地孰得？法令孰行？兵众孰强？士卒孰练？赏罚孰明？吾以此知胜负矣。
                        将听吾计，用之必胜，留之；将不听吾计，用之必败，去之。计利以听，乃为之势，以佐其外。势者，因利而制权也。
                        兵者，诡道也。故能而示之不能，用而示之不用，近而示之远，远而示之近；利而诱之，乱而取之，实而备之，强而避之，怒而挠之，卑而骄之，佚而劳之，亲而离之。攻其无备，出其不意。此兵家之胜，不可先传也。
                        夫未战而庙算胜者，得算多也；未战而庙算不胜者，得算少也。多算胜，少算不胜，而况于无算乎！吾以此观之，胜负见矣。
                    """.trimIndent(),
                    "作战第二" to """
                        孙子曰：凡用兵之法，驰车千驷，革车千乘，带甲十万，千里馈粮，则内外之费，宾客之用，胶漆之材，车甲之奉，日费千金，然后十万之师举矣。
                        其用战也胜，久则钝兵挫锐，攻城则力屈，久暴师则国用不足。夫钝兵挫锐，屈力殚货，则诸侯乘其弊而起，虽有智者，不能善其后矣。故兵闻拙速，未睹巧之久也。夫兵久而国利者，未之有也。故不尽知用兵之害者，则不能尽知用兵之利也。
                        善用兵者，役不再籍，粮不三载；取用于国，因粮于敌，故军食可足也。
                        国之贫于师者远输，远输则百姓贫。近于师者贵卖，贵卖则百姓财竭，财竭则急于丘役。力屈、财殚，中原内虚于家。百姓之费，十去其七；公家之费，破车罢马，甲胄矢弩，戟楯蔽橹，丘牛大车，十去其六。
                        故智将务食于敌。食敌一钟，当吾二十钟；萁秆一石，当吾二十石。故兵贵胜，不贵久。故知兵之将，生民之司命，国家安危之主也。
                    """.trimIndent(),
                    "谋攻第三" to """
                        孙子曰：凡用兵之法，全国为上，破国次之；全军为上，破军次之；全旅为上，破旅次之；全卒为上，破卒次之；全伍为上，破伍次之。是故百战百胜，非善之善者也；不战而屈人之兵，善之善者也。
                        故上兵伐谋，其次伐交，其次伐兵，其下攻城。攻城之法为不得已。修橹轒辒，具器械，三月而后成，距闉，又三月而后已。将不胜其忿，而蚁附之，杀士三分之一，而城不拔者，此攻之灾也。
                        故善用兵者，屈人之兵而非战也，拔人之城而非攻也，毁人之国而非久也，必以全争于天下，故兵不顿，而利可全，此谋攻之法也。
                        故用兵之法，十则围之，五则攻之，倍则分之，敌则能战之，少则能逃之，不若则能避之。故小敌之坚，大敌之擒也。
                        故知胜有五：知可以战与不可以战者胜；识众寡之用者胜；上下同欲者胜；以虞待不虞者胜；将能而君不御者胜。此五者，知胜之道也。
                        故曰：知彼知己，百战不殆；不知彼而知己，一胜一负；不知彼，不知己，每战必殆。
                    """.trimIndent(),
                    "军形第四" to """
                        孙子曰：昔之善战者，先为不可胜，以待敌之可胜。不可胜在己，可胜在敌。故善战者，能为不可胜，不能使敌之必可胜。故曰：胜可知，而不可为。
                        不可胜者，守也；可胜者，攻也。守则不足，攻则有余。善守者，藏于九地之下；善攻者，动于九天之上，故能自保而全胜也。
                        见胜不过众人之所知，非善之善者也；战胜而天下曰善，非善之善者也。故举秋毫不为多力，见日月不为明目，闻雷霆不为聪耳。古之所谓善战者，胜于易胜者也。故善战者之胜也，无智名，无勇功，故其战胜不忒。不忒者，其所措必胜，胜已败者也。故善战者，立于不败之地，而不失敌之败也。是故胜兵先胜而后求战，败兵先战而后求胜。善用兵者，修道而保法，故能为胜败之政。
                    """.trimIndent(),
                    "兵势第五" to """
                        孙子曰：凡治众如治寡，分数是也；斗众如斗寡，形名是也；三军之众，可使必受敌而无败者，奇正是也；兵之所加，如以碫投卵者，虚实是也。
                        凡战者，以正合，以奇胜。故善出奇者，无穷如天地，不竭如江河。终而复始，日月是也。死而复生，四时是也。声不过五，五声之变，不可胜听也。色不过五，五色之变，不可胜观也。味不过五，五味之变，不可胜尝也。战势不过奇正，奇正之变，不可胜穷也。奇正相生，如循环之无端，孰能穷之？
                        激水之疾，至于漂石者，势也；鸷鸟之疾，至于毁折者，节也。是故善战者，其势险，其节短。势如弩，节如发机。
                    """.trimIndent(),
                    "虚实第六" to """
                        孙子曰：凡先处战地而待敌者佚，后处战地而趋战者劳。故善战者，致人而不致于人。能使敌自至者，利之也；能使敌不得至者，害之也。故敌佚能劳之，饱能饥之，安能动之。出其所不趋，趋其所不意。行千里而不劳者，行于无人之地也。
                        夫兵形象水，水之形，避高而趋下；兵之形，避实而击虚。水因地而制流，兵因敌而制胜。故兵无常势，水无常形；能因敌变化而取胜者，谓之神。故五行无常胜，四时无常位，日有短长，月有死生。
                    """.trimIndent(),
                ),
            ),
            ClassicEntry(
                id = "daodejing",
                title = "道德经（老子五千言精选）",
                author = "〔春秋〕李耳",
                categoryTag = "philosophy",
                categoryLabel = "兵法哲学",
                intro = "道家哲学思想的重要源泉，以「道」与「德」为核心，论述修身、治国、用兵、养生之道，文辞简练深邃。",
                chapters = listOf(
                    "第一章 · 众妙之门" to """
                        道可道，非常道；名可名，非常名。
                        无名天地之始，有名万物之母。
                        故常无欲，以观其妙；常有欲，以观其徼。
                        此两者，同出而异名，同谓之玄。玄之又玄，众妙之门。
                    """.trimIndent(),
                    "第八章 · 上善若水" to """
                        上善若水。水善利万物而不争，处众人之所恶，故几于道。
                        居善地，心善渊，与善仁，言善信，政善治，事善能，动善时。
                        夫唯不争，故无尤。
                    """.trimIndent(),
                    "第三十三章 · 自知者明" to """
                        知人者智，自知者明。
                        胜人者有力，自胜者强。
                        知足者富，强行者有志。
                        不失其所者久，死而不亡者寿。
                    """.trimIndent(),
                    "第六十四章 · 千里之行" to """
                        其安易持，其未兆易谋；其脆易泮，其微易散。为之于未有，治之于未乱。
                        合抱之木，生于毫末；九层之台，起于累土；千里之行，始于足下。
                        民之从事，常于几成而败之。慎终如始，则无败事。
                    """.trimIndent(),
                ),
            ),
            ClassicEntry(
                id = "xiyouji_selected",
                title = "西游记（经典回目选读）",
                author = "〔明〕吴承恩",
                categoryTag = "classic",
                categoryLabel = "古典名著",
                intro = "中国古典神魔小说巅峰之作，讲述孙悟空出世、大闹天宫及护送唐僧西天取经的奇幻史诗。",
                chapters = listOf(
                    "第一回 · 灵根育孕源流出 心性修持大道生" to """
                        诗曰：混沌未分天地乱，茫茫渺渺无人见。自从盘古破鸿蒙，开辟从兹清浊辨。覆载群生仰至仁，发明万物皆成善。欲知造化会元功，须看西游释厄传。
                        盖闻天地之数，有十二万九千六百岁为一元。将一元分为十二会，乃子、丑、寅、卯、辰、巳、午、未、申、酉、戌、亥之十二支也。每会该一万八百岁。
                        感盘古开辟，三皇治世，五帝定伦，世界之间，遂分为四大部洲：曰东胜神洲，曰西牛贺洲，曰南赡部洲，曰北俱芦洲。这部书单表东胜神洲。海外有一国土，名曰傲来国。国近大海，海中有一座名山，唤为花果山。此山乃十洲之祖脉，三岛之来龙，自开清浊而立，鸿蒙判后而成。
                        那座山正当顶上，有一块仙石。其石有三丈六尺五寸高，有二丈四尺围圆。三丈六尺五寸高，按周天三百六十五度；二丈四尺围圆，按政历二十四气。上有九窍八孔，按九宫八卦。四面更无树木遮阴，左右倒有芝兰相衬。盖自开辟以来，每受天真地秀，日精月华，感之既久，遂有灵通之意。内育仙胞，一日迸裂，产一石卵，似圆球样大。因见风，化作一个石猴。五官俱备，四肢皆全。便就学爬学走，拜了四方。目运两道金光，射冲斗府。
                        那猴在山中，却会行走跳跃，食草木，饮涧泉，采山花，觅树果；与狼虫为伴，虎豹为群，獐鹿为友，猕猿为亲；夜宿石崖之下，朝游峰洞之中。真是“山中无甲子，寒尽不知年”。
                        一朝天气炎热，与群猴避暑，都在松阴之下顽耍。一群猴子耍了一会，却去那山涧中洗澡。见那股涧水奔流，真个似滚瓜涌溅。众猴都道：“这股水不知是那里的水。我们今日赶闲无事，顺涧边往上溜头寻看源流，耍子去耶！”直至源流之处，乃是一股瀑布飞泉。众猴拍手称扬道：“好水！好水！原来此处远通山脚之下，直接大海之波。”又道：“那一个有本事的，钻进去寻个源头出来，不伤身体者，我等即拜他为王。”
                        连呼了三声，忽见丛杂中跳出一个石猴，应声高叫道：“我进去！我进去！”你看他瞑目蹲身，将身一纵，径跳入瀑布泉中，忽睁睛抬头观看，那里边却无水无波，明明朗朗的一架桥梁。仔细再看，原来是座铁板桥。桥那边是一座天造地设的家当，看罢多时，跳过桥中间，左右观看，只见正当中有一石碣。碣上有一行楷书大字，镌着“花果山福地，水帘洞洞天”。
                    """.trimIndent(),
                    "第二回 · 悟彻菩提真妙理 断魔归本合元神" to """
                        话表美猴王得了姓名，怡然踊跃，对菩提前作礼启谢。那祖师即命大众引悟空出二门外，教他洒扫应对，进退周旋之节。众仙奉行而出。悟空到门外，又拜了大众师兄，就于廊庑之间，安排寝处。次早，与众师兄学言语礼貌，讲经论道，习字焚香，每日如此。闲时即扫地锄园，养花修树，寻柴燃火，挑水运浆。凡所用之物，无一不备。在洞中不觉倏六七年。
                        一日，祖师登坛高坐，唤集诸仙，开讲大道。真个是：天花乱坠，地涌金莲。妙演三乘教，精微万法全。慢摇麈尾喷珠玉，响振雷霆动九天。说一会道，讲一会禅，三家配合本如然。开明一字皈诚理，指引无生了性玄。
                        孙悟空在旁闻讲，喜得他抓耳挠腮，眉花眼笑。忍不住手之舞之，足之蹈之。祖师看见，喝令问故，悟空道：“弟子诚心听讲，听到老师父妙音处，喜不自胜，故不觉作此踊跃之状，望师父恕罪！”祖师道：“你既识妙音，我且问你，你到洞中多少时了？”悟空道：“弟子本来懵懂，不知多少时节。只记得灶下无火，常去山后打柴，见一山好桃树，我在那里吃了七次饱桃矣。”
                        祖师盘中暗授三更之约。是夜悟空果至祖师榻前跪候，遂习得七十二般地煞变化与筋斗云，一筋斗十万八千里，自此神通初成。
                    """.trimIndent(),
                ),
            ),
            ClassicEntry(
                id = "sanguo_selected",
                title = "三国演义（经典名篇选读）",
                author = "〔明〕罗贯中",
                categoryTag = "classic",
                categoryLabel = "古典名著",
                intro = "描写东汉末年至西晋初年之间近百年的历史风云，群雄逐鹿，智谋交锋。",
                chapters = listOf(
                    "第一回 · 宴桃园豪杰三结义 斩黄巾英雄首立功" to """
                        词曰：滚滚长江东逝水，浪花淘尽英雄。是非成败转头空。青山依旧在，几度夕阳红。白发渔樵江渚上，惯看秋月春风。一壶浊酒喜相逢。古今多少事，都付笑谈中。
                        话说天下大势，分久必合，合久必分。周末七国分争，并入于秦。及秦灭之后，楚、汉分争，又并入于汉。汉朝自高祖斩白蛇而起义，一统天下，后来光武中兴，传至献帝，遂分为三国。
                        时巨鹿郡有兄弟三人，一名张角，一名张宝，一名张梁。幽州太守刘焉出榜招募义兵。榜文行到涿县，引出涿县中一个英雄。那人不甚好读书；性宽和，寡言语，喜怒不形于色；素有大志，专好结交天下豪杰；生得身长七尺五寸，两耳垂肩，双手过膝，目能自顾其耳，面如冠玉，唇若涂脂；中山靖王刘胜之后，汉景帝阁下玄孙，姓刘，名备，字玄德。
                        当日刘备看榜长叹，身后张飞、关羽接踵而至，三人志同道合。次日，于桃园中，备下乌牛白马祭礼等项，三人焚香再拜而说誓曰：“念刘备、关羽、张飞，虽然异姓，既结为兄弟，则同心协力，救困扶危；上报国家，下安黎庶。不求同年同月同日生，只愿同年同月同日死。皇天后土，实鉴此心，背义忘恩，天人共戮！”誓毕，拜玄德为兄，关羽次之，张飞为弟。
                    """.trimIndent(),
                    "第三十七回 · 司马徽再荐名士 刘玄德三顾草庐" to """
                        却说玄德访孔明两次不遇，欲再往访之。关公曰：“兄长两次亲往拜谒，其礼太过矣。想诸葛亮有虚名而无实学，故避而不敢见。兄何惑于斯人之甚也！”玄德曰：“不然。昔齐桓公欲见东郭野人，五反而方得一面。况吾欲见大贤耶？”张飞曰：“哥哥差矣。量此村夫，何足为大贤；今番不须哥哥去；他如不来，我只用一条麻绳缚将来！”玄德叱曰：“汝岂不闻周文王谒姜子牙之事乎？文王且如此敬贤，汝何太无礼！今番汝休去，我自与云长去。”飞曰：“既两位哥哥都去，小弟如何落后！”玄德曰：“汝若同往，不可失礼。”飞应诺。
                        于是三人乘马引从者往隆中。离草庐半里之外，玄德便下马步行。至门前扣门，童子出曰：“先生昼寝未醒。”玄德吩咐关、张二人只在门首等着，自己徐步而入，见先生仰卧于草堂几席之上。玄德拱立阶下。半晌，先生未醒。关、张在外立久，不见动静，入见玄德犹然侍立。张飞大怒，谓云长曰：“这先生如何傲慢！见我哥哥侍立阶下，他竟高卧，推睡不起！等我去屋后放一把火，看他起不起！”云长再三劝住。
                        又立了一个时辰，孔明才醒，口吟诗曰：“大梦谁先觉？平生我自知。草堂春睡足，窗外日迟迟。”遂于草堂之上，展图纵论天下三分之策。
                    """.trimIndent(),
                ),
            ),
            ClassicEntry(
                id = "luxun_nahan",
                title = "呐喊（鲁迅短篇小说集选）",
                author = "鲁迅",
                categoryTag = "modern",
                categoryLabel = "近代文学",
                intro = "中国现代白话文学奠基经典，收录《故乡》《社戏》《孔乙己》等隽永名篇。",
                chapters = listOf(
                    "故乡（节选）" to """
                        我冒了严寒，回到相隔二千余里，别了二十余年的故乡去。
                        时候既然是深冬；渐近故乡时，天气又阴晦了，冷风吹进船舱中，呜呜的响，从篷隙向外一望，苍黄的天底下，远近横着几个萧索的荒村，没有一些活气。我的心禁不住悲凉起来了。
                        阿！这不是我二十年来时时记得的故乡？
                        我所记得的故乡全不如此。我的故乡好得多了。但要我记起他的美丽，说出他的佳处来，却又没有影像，没有言辞了。仿佛也就如此。于是我自己解释说：故乡本也如此，——虽然没有进步，也未必有如我所感的悲凉，这只是我自己心情的改变罢了，因为我这次回乡，本没有什么好心绪。
                        这时候，我的脑里忽然闪出一幅神异的图画来：深蓝的天空中挂着一轮金黄的圆月，下面是海边的沙地，都种着一望无际的碧绿的西瓜，其间有一个十一二岁的少年，项戴银圈，手捏一柄钢叉，向一匹猹尽力的刺去，那猹却将身一扭，反从他的胯下逃走了。
                        我想：希望是本无所谓有，无所谓无的。这正如地上的路；其实地上本没有路，走的人多了，也便成了路。
                    """.trimIndent(),
                    "社戏（节选）" to """
                        两岸的豆麦和河底的水草所发散出来的清香，夹杂在水气中扑面的吹来；月色便朦胧在这水气里。淡黑的起伏的连山，仿佛是踊跃的铁的兽脊似的，都远远地向船尾跑去了，但我却还以为船慢。他们换了四回手，渐望见依稀的赵庄，而且似乎听到歌吹了，还有几点火，料想便是戏台，但或者也许是渔火。
                        那声音大概是横笛，宛转，悠扬，使我的心也沉静，然而又自失起来，觉得要和他弥散在含着豆麦蕴藻之香的夜气里。
                        真的，一直到现在，我实在再没有吃到那夜似的好豆，——也不再看到那夜似的好戏了。
                    """.trimIndent(),
                ),
            ),
        )
    }

    fun exploreClassics(categoryTag: String): List<NovelBook> =
        CLASSICS.filter { categoryTag == "all" || it.categoryTag == categoryTag }
            .map { it.toNovelBook() }

    fun searchClassics(keyword: String): List<NovelBook> {
        val q = keyword.trim()
        if (q.isEmpty()) return emptyList()
        return CLASSICS.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.author.contains(q, ignoreCase = true) ||
                it.intro.contains(q, ignoreCase = true)
        }.map { it.toNovelBook() }
    }

    fun fetchClassicChapters(bookId: String): List<NovelChapter> {
        val entry = CLASSICS.firstOrNull { it.id == bookId } ?: return emptyList()
        return entry.chapters.mapIndexed { idx, (chTitle, _) ->
            NovelChapter(
                index = idx,
                id = "${entry.id}_$idx",
                title = chTitle,
                url = "classic://${entry.id}/$idx",
            )
        }
    }

    fun fetchClassicChapterContent(bookId: String, chapterIndex: Int): NovelChapterContent {
        val entry = CLASSICS.firstOrNull { it.id == bookId } ?: error("未找到经典书目: $bookId")
        val (title, body) = entry.chapters.getOrNull(chapterIndex) ?: error("章节越界: $chapterIndex")
        val paragraphs = TextPurifier.normalizeToParagraphs(body, chapterTitle = title, autoPurifyAds = false)
        return NovelChapterContent(
            chapterIndex = chapterIndex,
            title = title,
            paragraphs = paragraphs,
            sourceId = SOURCE_CLASSICS_ID,
            sourceName = SOURCE_CLASSICS_NAME,
        )
    }

    private fun ClassicEntry.toNovelBook(): NovelBook = NovelBook(
        id = id,
        sourceId = SOURCE_CLASSICS_ID,
        sourceName = SOURCE_CLASSICS_NAME,
        title = title,
        author = author,
        intro = intro,
        category = categoryLabel,
        status = "公版精校",
        wordCount = "${chapters.size} 篇",
        score = "9.8",
        latestChapterTitle = chapters.lastOrNull()?.first.orEmpty(),
        totalChapters = chapters.size,
    )
}
