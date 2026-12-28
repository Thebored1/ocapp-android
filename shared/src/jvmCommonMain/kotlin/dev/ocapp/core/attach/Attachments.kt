package dev.ocapp.core.attach

import dev.ocapp.core.model.Part
import dev.ocapp.core.tools.extractPdf
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** Turns an attached document into the text the model reads. Photos are handled by the app (it downscales them). */
object Attachments {
    /**
     * Longest text kept for one file (~500k tokens): effectively the whole document. Only the start
     * is sent inline (see OpenAiMessages.INLINE_FILE_CHARS); the rest is read with recall.
     */
    const val MAX_TEXT = AttachmentText.MAX_TEXT

    fun isImage(mime: String) = mime.startsWith("image/")

    /** The document's text as a [Part.File], or null if it isn't a kind the app can read. */
    fun readDocument(name: String, mime: String, bytes: ByteArray): Part.File? {
        val (text, kind) = when {
            AttachmentText.isPdf(name, mime) -> extractPdf(bytes).let { it.text to it.kind.ifBlank { "pdf" } }
            AttachmentText.isDocx(name, mime) -> docxText(bytes) to "word document"
            AttachmentText.isText(name, mime) -> bytes.decodeToString() to (name.substringAfterLast('.', "").lowercase().ifBlank { "text" })
            else -> return null
        }
        return AttachmentText.file(name, mime, text, bytes.size.toLong(), kind)
    }

    /** Word's text lives in word/document.xml: paragraphs are <w:p>, runs of text are <w:t>. */
    private fun docxText(bytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "word/document.xml") {
                    return AttachmentText.docxXmlToText(zip.readBytes().decodeToString())
                }
            }
        }
        return ""
    }
}
