package dev.ocapp.core.tools

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.parsing.DOMParser

/** HTML → readable text with the browser's own parser: the article/main part if there is one, else the body. */
actual fun extractHtml(bytes: ByteArray, charset: String?, url: String): ExtractedDoc {
    val doc = DOMParser().parseFromString(bytes.decodeToString(), "text/html".toJsString().unsafeCast())
    val title = doc.title
    val body = doc.body ?: return ExtractedDoc(title, "", "html")
    val candidates = listOfNotNull(doc.querySelector("article"), doc.querySelector("main"), doc.querySelector("[role=main]"))
    val best = candidates.map { it to DomToText.convert(it) }.maxByOrNull { it.second.length }
    val bodyText = if ((best?.second?.length ?: 0) < 500) DomToText.convert(body) else ""
    val text = if ((best?.second?.length ?: 0) >= bodyText.length) best!!.second else bodyText
    return ExtractedDoc(title, text, "html")
}

actual fun extractPdf(bytes: ByteArray): ExtractedDoc =
    throw UnsupportedOperationException("PDFs can't be read on the website yet")

/** Same output shape as the JVM HtmlToText: headings, lists, code and tables stay readable. */
private object DomToText {
    private val skip = setOf("script", "style", "noscript", "svg", "nav", "footer", "form", "button", "iframe", "template", "header")
    private val blocks = setOf("p", "div", "section", "article", "main", "aside", "blockquote", "figure",
        "figcaption", "dl", "dt", "dd", "ul", "ol", "table", "tbody", "thead", "br", "hr")

    fun convert(root: Element): String {
        val sb = StringBuilder()
        walk(root, sb)
        return sb.toString().lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun children(node: Node): List<Node> {
        val list = node.childNodes
        return (0 until list.length).mapNotNull { list.item(it) }
    }

    private fun walk(node: Node, sb: StringBuilder) {
        when (node.nodeType) {
            Node.TEXT_NODE -> {
                val t = (node.textContent ?: "").replace(Regex("\\s+"), " ")
                if (t.isNotBlank() || (t.isNotEmpty() && sb.isNotEmpty() && !sb.last().isWhitespace())) sb.append(t)
            }
            Node.ELEMENT_NODE -> {
                val el = node.unsafeCast<Element>()
                val tag = el.tagName.lowercase()
                if (tag in skip) return
                val text = { (el.textContent ?: "").replace(Regex("\\s+"), " ").trim() }
                when {
                    tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6' -> {
                        newBlock(sb); sb.append("#".repeat(tag[1] - '0')).append(' ').append(text()); newBlock(sb)
                    }
                    tag == "li" -> { newLine(sb); sb.append("- "); children(el).forEach { walk(it, sb) }; newLine(sb) }
                    tag == "pre" -> { newBlock(sb); sb.append("```\n").append((el.textContent ?: "").trimEnd()).append("\n```"); newBlock(sb) }
                    tag == "tr" -> {
                        newLine(sb)
                        sb.append(children(el).filter { it.nodeType == Node.ELEMENT_NODE && it.nodeName.lowercase() in setOf("td", "th") }
                            .joinToString(" | ") { (it.textContent ?: "").replace(Regex("\\s+"), " ").trim() })
                        newLine(sb)
                    }
                    tag == "img" -> el.getAttribute("alt")?.takeIf { it.isNotBlank() }?.let { sb.append("[image: ").append(it).append("]") }
                    tag in blocks -> { newBlock(sb); children(el).forEach { walk(it, sb) }; newBlock(sb) }
                    else -> children(el).forEach { walk(it, sb) }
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
