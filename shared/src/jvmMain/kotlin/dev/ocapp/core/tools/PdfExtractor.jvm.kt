package dev.ocapp.core.tools

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

actual fun extractPdf(bytes: ByteArray): ExtractedDoc =
    Loader.loadPDF(bytes).use { doc ->
        val title = doc.documentInformation?.title.orEmpty()
        val text = PDFTextStripper().getText(doc)
        ExtractedDoc(title, text.replace("\r\n", "\n").replace(Regex("\n{3,}"), "\n\n").trim(), "pdf (${doc.numberOfPages} pages)")
    }
