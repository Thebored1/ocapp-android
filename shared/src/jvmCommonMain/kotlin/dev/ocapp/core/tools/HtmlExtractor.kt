package dev.ocapp.core.tools

import net.dankito.readability4j.extended.Readability4JExtended
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

actual fun extractHtml(bytes: ByteArray, charset: String?, url: String): ExtractedDoc {
    // jsoup detects the charset from <meta> when the header doesn't say.
    val doc = Jsoup.parse(bytes.inputStream(), charset, url)
    val pageTitle = doc.title()
    val article = runCatching { Readability4JExtended(url, doc.outerHtml()).parse() }.getOrNull()
    val articleText = article?.articleContent?.let { HtmlToText.convert(it) }.orEmpty()
    // Readability sometimes keeps too little (link lists, search pages); fall back to the whole body.
    val bodyText = if (articleText.length < 500) HtmlToText.convert(doc.body() ?: doc) else ""
    val text = if (articleText.length >= bodyText.length) articleText else bodyText
    return ExtractedDoc(article?.title?.takeIf { it.isNotBlank() } ?: pageTitle, text, "html")
}

/** Element tree → plain text that keeps headings, lists, paragraphs, code and tables readable. */
internal object HtmlToText {
    private val skip = setOf("script", "style", "noscript", "svg", "nav", "footer", "form", "button", "iframe", "template")
    private val blocks = setOf("p", "div", "section", "article", "header", "main", "aside", "blockquote", "figure",
        "figcaption", "dl", "dt", "dd", "ul", "ol", "table", "tbody", "thead", "br", "hr")

    fun convert(root: Element): String {
        val sb = StringBuilder()
        walk(root, sb)
        return sb.toString()
            .lines().joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun walk(node: Node, sb: StringBuilder) {
        when (node) {
            is TextNode -> {
                val t = node.text().replace(Regex("\\s+"), " ")
                if (t.isNotBlank() || (t.isNotEmpty() && sb.isNotEmpty() && !sb.last().isWhitespace())) sb.append(t)
            }
            is Element -> {
                val tag = node.normalName()
                if (tag in skip) return
                when {
                    tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6' -> {
                        newBlock(sb); sb.append("#".repeat(tag[1] - '0')).append(' ').append(node.text()); newBlock(sb)
                    }
                    tag == "li" -> {
                        newLine(sb); sb.append("- "); node.childNodes().forEach { walk(it, sb) }; newLine(sb)
                    }
                    tag == "pre" -> {
                        newBlock(sb); sb.append("```\n").append(node.wholeText().trimEnd()).append("\n```"); newBlock(sb)
                    }
                    tag == "tr" -> {
                        newLine(sb)
                        sb.append(node.children().filter { it.normalName() in setOf("td", "th") }.joinToString(" | ") { it.text() })
                        newLine(sb)
                    }
                    tag == "img" -> node.attr("alt").takeIf { it.isNotBlank() }?.let { sb.append("[image: ").append(it).append("]") }
                    tag in blocks -> {
                        newBlock(sb); node.childNodes().forEach { walk(it, sb) }; newBlock(sb)
                    }
                    else -> node.childNodes().forEach { walk(it, sb) }
                }
            }
        }
    }

    private fun newLine(sb: StringBuilder) { if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n') }
    private fun newBlock(sb: StringBuilder) {
        if (sb.isEmpty()) return
        newLine(sb)
        if (sb.length < 2 || sb[sb.length - 2] != '\n') sb.append('\n')
    }
}
