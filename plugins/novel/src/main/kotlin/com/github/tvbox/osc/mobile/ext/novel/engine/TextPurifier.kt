package com.github.tvbox.osc.mobile.ext.novel.engine

import com.github.tvbox.osc.mobile.ext.novel.model.ReplaceRule
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.Locale

/**
 * 章节正文净化、HTML 段落提取与跨源章节号归一化工具
 */
object TextPurifier {
    private val BLOCK_TAGS = setOf("p", "div", "br", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "section", "article")
    private val LEADING_SPACES_REGEX = Regex("""^[\s\u3000\u00A0]+""")
    private val MULTI_BLANK_REGEX = Regex("""\n{2,}""")
    private val CHAPTER_NUM_REGEX = Regex("""第\s*([零〇一二两三四五六七八九十百千万0-9]+)\s*[章节回卷集部篇话]""")
    private val LEADING_DIGITS_REGEX = Regex("""^\s*0*([0-9]{1,5})(?:[\.、:：\s_-]|$)""")

    private val BUILTIN_AD_PATTERNS = listOf(
        Regex("""(?im)^.*(?:请记住本书首发域名|最新网址[:：]|本站最新网址|天才一秒记住本站地址|笔趣阁.*最快更新|手机用户请浏览.*阅读|章节错误,点此报送|加入书签，方便阅读|本章未完，点击下一页继续阅读|一秒记住【.*?】).*$"""),
        Regex("""(?i)https?://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]{8,}"""),
    )

    /**
     * 将 HTML 片段或原始文本规整为干净的纯文本段落数组（去除首行空白，交由阅读器按用户开关统一控制首行缩进）
     */
    fun normalizeToParagraphs(
        rawContent: String,
        chapterTitle: String = "",
        autoPurifyAds: Boolean = true,
        replaceRules: List<ReplaceRule> = emptyList(),
    ): List<String> {
        if (rawContent.isBlank()) return emptyList()

        val text = if (looksLikeHtml(rawContent)) {
            htmlToLineSeparatedText(rawContent)
        } else {
            rawContent.replace("\r\n", "\n").replace('\r', '\n')
        }

        var cleaned = text
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")

        if (autoPurifyAds) {
            for (adRegex in BUILTIN_AD_PATTERNS) {
                cleaned = adRegex.replace(cleaned, "")
            }
        }

        for (rule in replaceRules) {
            if (!rule.enabled || rule.pattern.isEmpty()) continue
            cleaned = runCatching {
                if (rule.isRegex) {
                    Regex(rule.pattern).replace(cleaned, rule.replacement)
                } else {
                    cleaned.replace(rule.pattern, rule.replacement)
                }
            }.getOrDefault(cleaned)
        }

        cleaned = MULTI_BLANK_REGEX.replace(cleaned, "\n")
        val normalizedTitle = normalizeTitleForCompare(chapterTitle)

        val result = ArrayList<String>()
        val lines = cleaned.split('\n')
        for (index in lines.indices) {
            val trimmed = lines[index]
                .replace(LEADING_SPACES_REGEX, "")
                .trimEnd()
            if (trimmed.isEmpty()) continue
            // 避免正文第一行与顶部章节标题重复渲染两次
            if (result.isEmpty() && normalizedTitle.isNotEmpty() &&
                normalizeTitleForCompare(trimmed) == normalizedTitle
            ) {
                continue
            }
            result += trimmed
        }
        return result
    }

    private fun looksLikeHtml(raw: String): Boolean =
        raw.contains("<p", ignoreCase = true) ||
            raw.contains("<br", ignoreCase = true) ||
            raw.contains("<div", ignoreCase = true) ||
            raw.contains("</", ignoreCase = true)

    fun htmlToLineSeparatedText(html: String): String {
        val doc = Jsoup.parseBodyFragment(html)
        doc.select("script, style, noscript, iframe, svg, button").remove()
        val sb = StringBuilder(html.length)
        appendNodeText(doc.body(), sb)
        return sb.toString()
    }

    private fun appendNodeText(node: Node, sb: StringBuilder) {
        for (child in node.childNodes()) {
            when (child) {
                is TextNode -> {
                    val t = child.wholeText.replace('\r', ' ').replace('\n', ' ')
                    sb.append(t)
                }
                is Element -> {
                    val tag = child.tagName().lowercase(Locale.ROOT)
                    if (tag == "br") {
                        sb.append('\n')
                    } else {
                        val isBlock = tag in BLOCK_TAGS
                        if (isBlock && sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        appendNodeText(child, sb)
                        if (isBlock && sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                    }
                }
            }
        }
    }

    fun normalizeTitleForCompare(title: String): String =
        title.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("""[\s\u3000【】\[\]()（）:：·,，.。!！?？\-_]+"""), "")

    /**
     * 提取章节序号（支持阿拉伯数字与中文数字「第十二章」「第一百零八回」），用于跨书源自动对齐当前阅读进度
     */
    fun extractChapterNumber(title: String): Int? {
        CHAPTER_NUM_REGEX.find(title)?.groupValues?.getOrNull(1)?.let { token ->
            token.toIntOrNull()?.let { return it }
            parseChineseNumber(token)?.let { return it }
        }
        LEADING_DIGITS_REGEX.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return null
    }

    /**
     * 提取去掉「第X章」前缀后的核心章节名
     */
    fun extractChapterCoreTitle(title: String): String {
        val stripped = title.trim()
            .replaceFirst(CHAPTER_NUM_REGEX, "")
            .replaceFirst(LEADING_DIGITS_REGEX, "")
        return normalizeTitleForCompare(stripped)
    }

    fun parseChineseNumber(chinese: String): Int? {
        if (chinese.isBlank()) return null
        val digitMap = mapOf(
            '零' to 0, '〇' to 0,
            '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        val unitMap = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10000)

        // 纯数字写法如 "一二八"
        if (chinese.all { it in digitMap }) {
            var num = 0
            for (ch in chinese) {
                num = num * 10 + (digitMap[ch] ?: 0)
            }
            return num
        }

        var result = 0
        var section = 0
        var current = 0
        for (ch in chinese) {
            when {
                ch in digitMap -> current = digitMap[ch] ?: 0
                ch in unitMap -> {
                    val unit = unitMap[ch] ?: 1
                    if (unit == 10000) {
                        section = (section + current) * unit
                        result += section
                        section = 0
                    } else {
                        val factor = if (current == 0 && unit == 10) 1 else current
                        section += factor * unit
                    }
                    current = 0
                }
                else -> return null
            }
        }
        return result + section + current
    }
}
