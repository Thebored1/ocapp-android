package dev.ocapp.android.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.FileProvider
import dev.ocapp.core.model.Chat
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import java.io.File

/** Share / save / print the current branch of a chat. */
object Exporter {

    fun fileName(chat: Chat, ext: String): String {
        val base = chat.title.ifBlank { "chat" }.replace(Regex("[^\\p{L}\\p{N} _-]+"), "").trim().take(60).ifBlank { "chat" }
        return "$base.$ext"
    }

    /** Markdown file → share sheet (any app: Drive, email, notes…). */
    fun shareMarkdown(context: Context, chat: Chat, markdown: String) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName(chat, "md")).apply { writeText(markdown) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, chat.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share chat"))
    }

    /** Writes to a document the user picked with the system file picker. */
    fun writeTo(context: Context, uri: Uri, text: String) {
        runCatching {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
        }.onSuccess { Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, "Couldn't save: ${it.message}", Toast.LENGTH_LONG).show() }
    }

    /**
     * Markdown → styled HTML → Android print framework. The system dialog offers
     * "Save as PDF" (links stay clickable) as well as real printers.
     */
    fun printPdf(context: Context, chat: Chat, markdown: String) {
        val extensions = listOf(TablesExtension.create())
        // The Markdown export folds research steps in <details>; HTML is escaped here, so make it a heading.
        val printable = markdown
            .replace(Regex("<details><summary>(.*?)</summary>"), "**$1**")
            .replace("</details>", "")
        val doc = Parser.builder().extensions(extensions).build().parse(printable)
        val body = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).build().render(doc)
        val html = """
            <!doctype html><html><head><meta charset="utf-8"><style>
              body { font-family: sans-serif; font-size: 11pt; line-height: 1.45; color: #111; margin: 0 8px; }
              h1 { font-size: 18pt; } h2, h3 { margin-top: 1.2em; }
              a { color: #1a56c4; } code, pre { font-family: monospace; background: #f3f3f3; }
              pre { padding: 8px; white-space: pre-wrap; } table { border-collapse: collapse; }
              td, th { border: 1px solid #ccc; padding: 4px 6px; } hr { border: 0; border-top: 1px solid #ddd; margin: 16px 0; }
              details { margin: 4px 0; color: #555; } summary { font-weight: bold; }
            </style></head><body>$body</body></html>
        """.trimIndent()

        val webView = WebView(context)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
                val name = fileName(chat, "pdf").removeSuffix(".pdf")
                // Letter in the US/Canada, A4 elsewhere.
                val country = java.util.Locale.getDefault().country
                val size = if (country in setOf("US", "CA", "MX", "PH")) PrintAttributes.MediaSize.NA_LETTER else PrintAttributes.MediaSize.ISO_A4
                pm.print(name, view.createPrintDocumentAdapter(name), PrintAttributes.Builder().setMediaSize(size).build())
                keepAlive = null
            }
        }
        keepAlive = webView   // the WebView must outlive this call until printing starts
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    private var keepAlive: WebView? = null
}
