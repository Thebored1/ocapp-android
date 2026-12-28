package dev.ocapp.core

import dev.ocapp.core.tools.BraveSearchProvider
import dev.ocapp.core.tools.TavilySearchProvider
import dev.ocapp.core.tools.TinyFishSearchProvider
import dev.ocapp.core.tools.WebFetchTool
import dev.ocapp.core.tools.WebSearchTool
import dev.ocapp.core.tools.extractHtml
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebToolsTest {
    private val article = """
        <!doctype html><html><head><title>Page title</title><style>.x{}</style></head><body>
        <nav><a href="/">Home</a> <a href="/about">About</a></nav>
        <article>
          <h1>Mitochondria facts</h1>
          <p>The mitochondrion is the powerhouse of the cell. It produces ATP through oxidative phosphorylation,
          which is described in detail in many textbooks and papers. ${"Filler sentence about cells. ".repeat(30)}</p>
          <h2>Structure</h2>
          <ul><li>Outer membrane</li><li>Inner membrane</li></ul>
          <table><tr><th>Part</th><th>Role</th></tr><tr><td>Matrix</td><td>Krebs cycle</td></tr></table>
          <pre>code  block</pre>
        </article>
        <script>alert(1)</script>
        <footer>Copyright</footer>
        </body></html>
    """.trimIndent()

    private fun pdfBytes(): ByteArray = PDDocument().use { doc ->
        val page = PDPage().also { doc.addPage(it) }
        PDPageContentStream(doc, page).use { cs ->
            cs.beginText()
            cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f)
            cs.newLineAtOffset(72f, 700f)
            cs.showText("Hello from a PDF paper")
            cs.endText()
        }
        doc.documentInformation.title = "Test Paper"
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    @Test
    fun htmlExtractionKeepsStructureDropsChrome() {
        val doc = extractHtml(article.toByteArray(), null, "https://example.com/a")
        assertEquals("html", doc.kind)
        assertTrue("powerhouse of the cell" in doc.text)
        assertTrue("## Structure" in doc.text, doc.text)
        assertTrue("- Outer membrane" in doc.text)
        assertTrue("Matrix | Krebs cycle" in doc.text)
        assertFalse("alert(1)" in doc.text)
        assertFalse("Copyright" in doc.text)
    }

    private fun fetchTool(handler: MockEngine) = WebFetchTool(HttpClient(handler))
    private fun args(url: String, offset: Int? = null, max: Int? = null) = buildJsonObject {
        put("url", url); offset?.let { put("offset", it) }; max?.let { put("max_chars", it) }
    }

    @Test
    fun fetchesHtmlAndPdf() = runBlocking {
        val pdf = pdfBytes()
        val tool = fetchTool(MockEngine { req ->
            when (req.url.encodedPath) {
                "/page" -> respond(article, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"))
                "/paper.pdf" -> respond(pdf, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/pdf"))
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        val html = tool.execute(args("https://example.com/page"))
        assertFalse(html.isError, html.text)
        assertTrue("Title: Mitochondria facts" in html.text || "Title: Page title" in html.text)
        assertEquals("https://example.com/page", html.sources.single().url)

        val p = tool.execute(args("https://example.com/paper.pdf"))
        assertFalse(p.isError, p.text)
        assertTrue("Hello from a PDF paper" in p.text)
        assertTrue("Title: Test Paper" in p.text)
    }

    @Test
    fun pagesLongDocumentsAndCaches() = runBlocking {
        var hits = 0
        val long = "<html><body><article><p>" + "word ".repeat(5000) + "</p></article></body></html>"
        val tool = fetchTool(MockEngine { hits++; respond(long, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html")) })
        val first = tool.execute(args("https://example.com/long", max = 1000))
        assertTrue("offset=1000" in first.text)
        val second = tool.execute(args("https://example.com/long", offset = 1000, max = 1000))
        assertTrue("Showing characters 1000–2000" in second.text)
        assertEquals(1, hits)   // second slice served from cache
    }

    @Test
    fun cachedPagesAndTheirSlicesAreFree() = runBlocking {
        var hits = 0
        val tool = fetchTool(MockEngine { hits++; respond(article, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html")) })
        val url = "https://example.com/page"
        assertFalse(tool.isCached(args(url)), "nothing fetched yet")
        tool.execute(args(url))
        assertTrue(tool.isCached(args(url)), "the page is in the shared cache now")
        assertTrue(tool.isCached(args(url, offset = 20000)), "continuing a cached page is a cache hit")
        assertFalse(tool.isCached(args("https://example.com/other")))
        assertEquals(1, hits)
    }

    @Test
    fun blocksPrivateHostsIncludingViaRedirect() = runBlocking {
        val tool = fetchTool(MockEngine { req ->
            if (req.url.host == "example.com") respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://192.168.1.1/admin"))
            else error("should not reach ${req.url}")
        })
        for (u in listOf("http://localhost:8080", "http://127.0.0.1/", "http://10.0.0.5", "http://[::1]/", "file:///etc/passwd", "https://router.local")) {
            val r = tool.execute(args(u))
            assertTrue(r.isError, "expected block for $u")
        }
        val redirected = tool.execute(args("https://example.com/r"))
        assertTrue(redirected.isError && "private" in redirected.text, redirected.text)
        assertFalse(WebFetchTool.isPrivateHost("example.com"))
        assertFalse(WebFetchTool.isPrivateHost("8.8.8.8"))
    }

    @Test
    fun retriesOneTransientFailure() = runBlocking {
        var hits = 0
        val tool = fetchTool(MockEngine {
            hits++
            if (hits == 1) respond("", HttpStatusCode.ServiceUnavailable)
            else respond(article, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html"))
        })
        val out = tool.execute(args("https://example.com/flaky"))
        assertFalse(out.isError, out.text)
        assertEquals(2, hits)
    }

    @Test
    fun reportsHttpErrorsAndUnsupportedTypes() = runBlocking {
        val tool = fetchTool(MockEngine { req ->
            if (req.url.encodedPath == "/img") respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
            else respond("", HttpStatusCode.Forbidden)
        })
        assertTrue("HTTP 403" in tool.execute(args("https://example.com/x")).text)
        assertTrue("unsupported content type" in tool.execute(args("https://example.com/img")).text)
    }

    @Test
    fun tavilySearchFormatsResults() = runBlocking {
        var body = ""
        val http = HttpClient(MockEngine { req ->
            body = req.body.toByteArray().decodeToString()
            respond(
                """{"results":[{"title":"Kotlin","url":"https://kotlinlang.org","content":"A modern language","published_date":"2025-01-01"}]}""",
                HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val out = WebSearchTool(TavilySearchProvider(http, "key")).execute(buildJsonObject { put("query", "kotlin"); put("recency_days", 7) })
        assertTrue("1. Kotlin" in out.text && "https://kotlinlang.org" in out.text && "published 2025-01-01" in out.text)
        assertEquals("Searched: kotlin", out.summary)
        assertTrue("\"time_range\":\"week\"" in body)
    }

    @Test
    fun tinyFishPaperSearch() = runBlocking {
        var seen: io.ktor.http.Url? = null
        var keyHeader: String? = null
        val http = HttpClient(MockEngine { req ->
            seen = req.url; keyHeader = req.headers["X-API-Key"]
            respond(
                """{"query":"attention","results":[
                  {"position":1,"site_name":"arXiv","title":"Attention Is All You Need","snippet":"The dominant sequence transduction models...",
                   "url":"https://arxiv.org/abs/1706.03762","authors":["A. Vaswani","N. Shazeer","N. Parmar","J. Uszkoreit","L. Jones"],
                   "venue":"NeurIPS","year":2017,"cited_by_count":150000,"pdf_url":"https://arxiv.org/pdf/1706.03762"},
                  {"position":2,"title":"Second","snippet":"s","url":"https://b.example"},
                  {"position":3,"title":"Third","snippet":"s","url":"https://c.example"}
                ],"total_results":3,"page":0}""",
                HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val tool = WebSearchTool(TinyFishSearchProvider(http, "tf-key"))
        assertTrue("kind=\"papers\"" in tool.description)
        val out = tool.execute(buildJsonObject { put("query", "attention"); put("kind", "papers"); put("max_results", 2); put("recency_days", 2) })
        assertEquals("tf-key", keyHeader)
        assertEquals("research_paper", seen!!.parameters["domain_type"])
        assertEquals("2880", seen!!.parameters["recency_minutes"])
        assertTrue("A. Vaswani, N. Shazeer, N. Parmar, et al. · NeurIPS · 2017 · cited by 150000" in out.text, out.text)
        assertTrue("PDF: https://arxiv.org/pdf/1706.03762" in out.text)
        assertFalse("Third" in out.text)   // trimmed to max_results
        assertEquals("Searched papers: attention", out.summary)
    }

    @Test
    fun unsupportedKindFallsBackToWebWithNote() = runBlocking {
        val http = HttpClient(MockEngine {
            respond("""{"web":{"results":[{"title":"T","url":"https://t.example","description":"<b>d</b>"}]}}""",
                HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val out = WebSearchTool(BraveSearchProvider(http, "k")).execute(buildJsonObject { put("query", "q"); put("kind", "papers") })
        assertTrue("not supported by this provider" in out.text)
        assertTrue("   d" in out.text)
    }

    @Test
    fun searchCacheReusesResultsUntilExpiry() = runBlocking {
        var calls = 0
        val http = HttpClient(MockEngine {
            calls++
            respond("""{"results":[{"title":"Kotlin","url":"https://kotlinlang.org","content":"c"}]}""",
                HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        var clock = 0L
        val cache = dev.ocapp.core.tools.SearchCache(ttlMs = 1000, newsTtlMs = 100, now = { clock })
        val tool = WebSearchTool(TavilySearchProvider(http, "key"), cache)
        val first = tool.execute(buildJsonObject { put("query", "Kotlin") })
        val again = tool.execute(buildJsonObject { put("query", "  kotlin ") })          // same query, other spacing/case
        assertEquals(1, calls)
        assertEquals(first.text.substringAfter(":"), again.text.substringAfter(":"))
        tool.execute(buildJsonObject { put("query", "kotlin"); put("max_results", 3) })   // different options → new search
        assertEquals(2, calls)
        clock = 2000
        tool.execute(buildJsonObject { put("query", "kotlin") })                          // expired
        assertEquals(3, calls)
        tool.execute(buildJsonObject { put("query", "kotlin"); put("kind", "news") })
        clock = 2200
        tool.execute(buildJsonObject { put("query", "kotlin"); put("kind", "news") })    // news expires sooner
        assertEquals(5, calls)
    }
}
