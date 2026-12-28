package dev.ocapp.core.attach

import dev.ocapp.core.model.Part

/** Attachment text handling shared by the phone and the website. */
object AttachmentText {
    /** Longest text kept for one file (~500k tokens); the rest is read with recall. */
    const val MAX_TEXT = 2_000_000

    /** Largest file accepted. */
    const val MAX_BYTES = 25_000_000L

    /** Longest side of an attached photo, in pixels (downscaled to JPEG). */
    const val MAX_SIDE = 1600

    val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "yaml", "yml", "toml", "ini", "cfg",
        "log", "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cs", "rs", "go", "rb",
        "php", "swift", "sh", "bash", "zsh", "sql", "css", "scss", "gradle", "properties", "tex", "srt", "vtt", "rtf",
    )

    fun isText(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return mime.startsWith("text/") || ext in TEXT_EXTENSIONS ||
            mime in setOf("application/json", "application/xml", "application/javascript", "application/x-sh")
    }

    fun isPdf(name: String, mime: String) = mime == "application/pdf" || name.lowercase().endsWith(".pdf")

    fun isDocx(name: String, mime: String) = name.lowercase().endsWith(".docx") ||
        mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    /** Word's text lives in word/document.xml: paragraphs are <w:p>, runs of text are <w:t>. */
    fun docxXmlToText(xml: String): String =
        xml.replace(Regex("</w:p>"), "\n").replace(Regex("<w:tab/>"), "\t").replace(Regex("<w:br/>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    /** The file part the model reads. */
    fun file(name: String, mime: String, text: String, size: Long, kind: String): Part.File {
        val clean = text.removePrefix("\uFEFF").replace("\r\n", "\n").trim()
        return Part.File(name = name, mime = mime, text = clean.take(MAX_TEXT), size = size, truncated = clean.length > MAX_TEXT, kind = kind)
    }
}
