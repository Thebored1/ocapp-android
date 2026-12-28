package dev.ocapp.core.tools

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

/** Requires `PDFBoxResourceLoader.init(context)` once at app start (done in the Android app, M2). */
actual fun extractPdf(bytes: ByteArray): ExtractedDoc =
    PDDocument.load(bytes).use { doc ->
        val title = doc.documentInformation?.title.orEmpty()
        val text = PDFTextStripper().getText(doc)
        ExtractedDoc(title, text.replace("\r\n", "\n").replace(Regex("\n{3,}"), "\n\n").trim(), "pdf (${doc.numberOfPages} pages)")
    }
