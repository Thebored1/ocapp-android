package dev.ocapp.core.tools

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.takeFrom
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Text pulled out of a fetched document. */
data class ExtractedDoc(val title: String, val text: String, val kind: String)

/** HTML → readable text (Readability on JVM/Android). */
expect fun extractHtml(bytes: ByteArray, charset: String?, url: String): ExtractedDoc

/** PDF → text (PDFBox on JVM, PdfBox-Android on Android). */
expect fun extractPdf(bytes: ByteArray): ExtractedDoc

class WebFetchTool(
    http: HttpClient,
    private val maxBytes: Long = 10L * 1024 * 1024,
    private val timeoutMillis: Long = 20_000,
    private val cacheSize: Int = 200,
) : Tool {
    // Redirects are followed by hand so every hop goes through the private-address check.
    private val http = http.config { followRedirects = false }
    private val cache = LinkedHashMap<String, Pair<String, ExtractedDoc>>()   // requested url → (final url, doc)
    private val cacheLock = Mutex()   // tool calls can run in parallel
    /** Fetches under way (a prefetch, or another sub-agent's read): later reads of the same URL wait for it. */
    private val inflight = HashMap<String, kotlinx.coroutines.Deferred<Pair<String, ExtractedDoc>>>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    override val name = "web_fetch"
    override val description =
        "Open a web page or PDF and return its readable text. Long documents are returned in slices: " +
            "use offset to continue reading. Re-reading a URL already fetched in this session is free."
    override val parameters = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("url") { put("type", "string"); put("description", "http(s) URL") }
            putJsonObject("offset") {
                put("type", "integer"); put("minimum", 0)
                put("description", "Character offset to start from (default 0)")
            }
            putJsonObject("max_chars") {
                put("type", "integer"); put("minimum", 1000); put("maximum", 50000)
                put("description", "Characters to return (default 20000)")
            }
        }
        putJsonArray("required") { add(JsonPrimitive("url")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject): String {
        val offset = args.int("offset") ?: 0
        return "Reading${if (offset > 0) " (from character $offset)" else ""}: ${args.string("url")}"
    }

    /** A page fetched earlier in this answer (by any sub-agent) costs no research budget to re-read. */
    override suspend fun isCached(args: JsonObject): Boolean {
        val url = args.string("url").orEmpty().trim()
        if (url.isEmpty()) return false
        return cacheLock.withLock { cache.containsKey(url) || inflight.containsKey(url) }
    }

    /**
     * The page from the cache, from a fetch already under way, or fetched now; one network fetch per
     * URL however many sub-agents ask at once.
     */
    private suspend fun load(url: String): Pair<String, ExtractedDoc> {
        val job = cacheLock.withLock {
            cache[url]?.let { return it }
            inflight[url] ?: scope.async {
                try { retryTransient { fetchPreferringHtml(url) }.also { remember(url, it) } }
                finally { cacheLock.withLock { inflight.remove(url) } }
            }.also { inflight[url] = it }
        }
        return job.await()
    }

    /** Starts reading pages in the background (top search results) so the read that follows is instant. */
    fun prefetch(urls: List<String>) {
        urls.forEach { u -> if (runCatching { parseAndCheck(u) }.isSuccess) scope.launch { runCatching { load(u) } } }
    }

    /**
     * arXiv PDFs are read from the paper's HTML version when there is one: the same text, much faster
     * to fetch and extract than a PDF (especially on a phone). Falls back to the PDF.
     */
    private suspend fun fetchPreferringHtml(url: String): Pair<String, ExtractedDoc> {
        val arxivPdf = Regex("""^https?://(?:www\.)?arxiv\.org/pdf/([^?#]+?)(?:\.pdf)?/?$""").find(url)
        if (arxivPdf != null) runCatching { return fetch("https://arxiv.org/html/${arxivPdf.groupValues[1]}") }
        return fetch(url)
    }

    override suspend fun execute(args: JsonObject): ToolOutput {
        val url = args.string("url").orEmpty().trim()
        val offset = (args.int("offset") ?: 0).coerceAtLeast(0)
        val maxChars = (args.int("max_chars") ?: 20_000).coerceIn(1000, 50_000)

        val (finalUrl, doc) = run {
            try {
                load(url)
            } catch (e: BlockedException) {
                return ToolOutput(
                    "Could not read $url: ${e.host} blocked automated access (${e.message}). " +
                        "Don't retry this site, and don't use proxies, mirrors or caches to get around the block: " +
                        "find another source and say this one was unavailable.",
                    isError = true, summary = "Blocked: ${e.host}", blockedHost = e.host,
                )
            } catch (e: FetchException) {
                return ToolOutput("Could not fetch $url: ${e.message}", isError = true, summary = "Failed to read: $url")
            } catch (e: TimeoutCancellationException) {
                return ToolOutput("Could not fetch $url: timed out after ${timeoutMillis / 1000}s", isError = true, summary = "Timed out: $url")
            }
        }
        return render(finalUrl, doc, offset, maxChars)
    }

/** A page's whole extracted text (from the cache when it was read this session), for checking citations. */
    suspend fun document(url: String): Result<ExtractedDoc> = runCatching {
        load(url).second
    }

        private suspend fun remember(url: String, value: Pair<String, ExtractedDoc>) = cacheLock.withLock {
        cache.remove(url)
        cache[url] = value
        while (cache.size > cacheSize) cache.remove(cache.keys.first())
    }

    private fun render(url: String, doc: ExtractedDoc, offset: Int, maxChars: Int): ToolOutput {
        val total = doc.text.length
        if (total == 0) return ToolOutput("No readable text found at $url (${doc.kind}).", isError = true, summary = "Read (empty): $url")
        if (offset >= total) return ToolOutput("offset $offset is past the end ($total characters).", isError = true, summary = "Read: $url")
        val end = minOf(total, offset + maxChars)
        val text = buildString {
            if (doc.title.isNotBlank()) appendLine("Title: ${doc.title}")
            appendLine("URL: $url")
            appendLine("Type: ${doc.kind}")
            appendLine("Showing characters $offset–$end of $total.")
            appendLine("---")
            appendLine(doc.text.substring(offset, end))
            if (end < total) {
                appendLine("---")
                append("[Truncated. Call web_fetch with offset=$end to read more.]")
            }
        }
        return ToolOutput(
            text.trimEnd(),
            summary = "Read${if (offset > 0) " (from character $offset)" else ""}: ${doc.title.ifBlank { url }}",
            sources = listOf(sourceOf(url, doc.title)),
        )
    }

    private suspend fun fetch(startUrl: String): Pair<String, ExtractedDoc> = withTimeout(timeoutMillis) {
        var current = parseAndCheck(startUrl)
        repeat(MAX_REDIRECTS + 1) {
            val result = http.prepareGet(current) {
                header(HttpHeaders.UserAgent, USER_AGENT)
                header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/pdf;q=0.9,text/plain;q=0.8,*/*;q=0.5")
            }.execute { resp ->
                val code = resp.status.value
                if (code in 300..399) {
                    val loc = resp.headers[HttpHeaders.Location] ?: throw FetchException("redirect without Location")
                    return@execute Redirect(URLBuilder(current).takeFrom(loc).buildString())
                }
                if (code == 401 || code == 403) throw BlockedException(current.host, "HTTP $code")
                if (code !in 200..299) throw FetchException("HTTP $code")
                val bytes = resp.bodyAsChannel().readRemaining(maxBytes + 1).readByteArray()
                if (bytes.size > maxBytes) throw FetchException("larger than ${maxBytes / (1024 * 1024)} MB")
                val ct = resp.contentType()
                val mime = ct?.let { "${it.contentType}/${it.contentSubtype}" }.orEmpty().lowercase()
                val doc = extract(bytes, mime, ct?.parameter("charset"), current.toString())
                blockedReason(doc)?.let { throw BlockedException(current.host, it) }
                Done(doc)
            }
            when (result) {
                is Done -> return@withTimeout current.toString() to result.doc
                is Redirect -> current = parseAndCheck(result.location)
            }
        }
        throw FetchException("too many redirects")
    }

    private fun extract(bytes: ByteArray, mime: String, charset: String?, url: String): ExtractedDoc {
        val isPdf = mime == "application/pdf" || bytes.startsWith("%PDF-")
        return try {
            when {
                isPdf -> extractPdf(bytes)
                mime.contains("html") || mime.isEmpty() && bytes.looksLikeHtml() -> extractHtml(bytes, charset, url)
                mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") ->
                    ExtractedDoc("", bytes.decodeToString(), "text")
                else -> throw FetchException("unsupported content type '$mime'")
            }
        } catch (e: FetchException) {
            throw e
        } catch (e: Exception) {
            throw FetchException("could not extract text (${e::class.simpleName}: ${e.message})")
        }
    }

    private sealed interface Step
    private class Redirect(val location: String) : Step
    private class Done(val doc: ExtractedDoc) : Step

    companion object {
        const val MAX_REDIRECTS = 5
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/130.0 Mobile Safari/537.36 ocapp/0.1"

        /** Titles bot checks use; a page titled one of these is a wall, whatever its length. */
        private val TITLE_MARKERS = listOf(
            "just a moment", "attention required", "access denied", "verify you are human",
            "checking your browser", "security check", "are you a robot",
        )

        /** Phrases bot checks use in the body; only trusted on short pages (long articles may discuss them). */
        private val TEXT_MARKERS = TITLE_MARKERS + listOf(
            "enable javascript and cookies", "unusual traffic", "ddos protection", "cf-chl",
            "complete the captcha", "complete the security check", "please verify you are a human",
        )

        /** Why [doc] is a bot check or login wall rather than the page asked for, or null. */
        fun blockedReason(doc: ExtractedDoc): String? {
            val title = doc.title.lowercase()
            val head = doc.text.take(1_500).lowercase()
            val marker = TITLE_MARKERS.firstOrNull { it in title }
                ?: TEXT_MARKERS.firstOrNull { doc.text.length <= 4_000 && it in head }
                ?: return null
            return "a bot check or login wall ('$marker')"
        }

        fun parseAndCheck(raw: String): Url {
            val url = try {
                Url(raw)
            } catch (e: Exception) {
                throw FetchException("invalid URL")
            }
            if (url.protocol.name !in setOf("http", "https")) throw FetchException("only http and https URLs are allowed")
            if (isPrivateHost(url.host)) throw FetchException("local and private network addresses are blocked")
            return url
        }

        /**
         * Blocks obvious local/private targets so a malicious page can't make the agent
         * poke at the phone or home network. (Hostnames that resolve to private IPs are
         * not caught here; good enough for v1.)
         */
        fun isPrivateHost(rawHost: String): Boolean {
            val host = rawHost.lowercase().trim('[', ']').trimEnd('.')
            if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")
            ) return true
            if (':' in host) {   // IPv6 literal
                return host == "::1" || host == "::" || host.startsWith("fc") || host.startsWith("fd") ||
                    host.startsWith("fe80") || host.startsWith("::ffff:")
            }
            val octets = host.split('.').map { it.toIntOrNull() ?: return false }
            if (octets.size != 4) return false
            val (a, b) = octets
            return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || (a == 100 && b in 64..127)
        }
    }
}

class FetchException(message: String) : Exception(message)

/**
 * A site that refuses automated reading (bot check, login wall, 403). Retrying or proxying it
 * burns the research budget, so it's reported as blocked instead of as content.
 */
class BlockedException(val host: String, detail: String) : Exception(detail)

private fun ByteArray.startsWith(prefix: String): Boolean =
    size >= prefix.length && prefix.indices.all { this[it] == prefix[it].code.toByte() }

private fun ByteArray.looksLikeHtml(): Boolean {
    val head = copyOfRange(0, minOf(size, 512)).decodeToString().trimStart().lowercase()
    return head.startsWith("<!doctype html") || head.startsWith("<html") || "<head" in head
}
