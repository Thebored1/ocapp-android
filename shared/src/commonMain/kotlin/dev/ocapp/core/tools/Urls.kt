package dev.ocapp.core.tools

import dev.ocapp.core.model.Part
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One address per page, so the same source read under different URLs counts once. */
object Urls {
    private val TRACKING = setOf("utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "ref", "fbclid", "gclid", "mc_cid", "mc_eid")
    private val ARXIV = Regex("""^arxiv\.org/(?:abs|pdf|html)/([0-9]{4}\.[0-9]{4,5}|[a-z\-]+(?:\.[A-Z]{2})?/[0-9]{7})(?:v[0-9]+)?(?:\.pdf)?/?$""")

    /**
     * "https://www.Example.org/a/?utm_source=x#top" → "example.org/a"; arXiv's abs, html and pdf
     * pages of a paper (any version) → "arxiv.org/abs/<id>".
     */
    fun canonical(url: String): String {
        var u = url.trim().substringBefore('#')
        u = u.removePrefix("https://").removePrefix("http://")
        val hostEnd = u.indexOfAny(charArrayOf('/', '?')).let { if (it < 0) u.length else it }
        val host = u.substring(0, hostEnd).lowercase().removePrefix("www.").removePrefix("m.")
        var rest = u.substring(hostEnd)
        val query = rest.substringAfter('?', "")
        rest = rest.substringBefore('?').trimEnd('/')
        val keptQuery = query.split('&').filter { p -> p.isNotBlank() && p.substringBefore('=').lowercase() !in TRACKING }
            .sorted().joinToString("&")
        val base = host + rest
        ARXIV.find(base)?.let { return "arxiv.org/abs/${it.groupValues[1]}" }
        return if (keptQuery.isEmpty()) base else "$base?$keptQuery"
    }

    fun same(a: String, b: String) = canonical(a) == canonical(b)
}

/** Sources with each page once (by [Urls.canonical]), keeping the one with a title. */
fun List<Part.Source>.dedupedSources(): List<Part.Source> =
    groupBy { Urls.canonical(it.url) }.values.map { same -> same.firstOrNull { it.title.isNotBlank() } ?: same.first() }

/**
 * Pages read by the sub-agents of one answer. A sub-agent opening a page another one already read
 * still gets it (from the shared cache, free), with a note so it doesn't spend its budget on
 * ground that's covered.
 */
class SharedReads {
    private val readBy = HashMap<String, Int>()
    private val lock = Mutex()

    /** web_fetch for sub-agent [agent], noting pages another sub-agent already read. */
    fun guard(inner: Tool, agent: Int): Tool = object : Tool by inner {
        override suspend fun execute(args: JsonObject): ToolOutput {
            val url = (args["url"] as? JsonPrimitive)?.contentOrNull ?: return inner.execute(args)
            val key = Urls.canonical(url)
            val other = lock.withLock { readBy[key]?.takeIf { it != agent } }
            val out = inner.execute(args)
            if (!out.isError) lock.withLock { readBy.getOrPut(key) { agent } }
            if (other == null || out.isError) return out
            return out.copy(text = out.text + "\n\n[Note: sub-agent ${other + 1} already read this page for its own task. " +
                "Use what you need, but don't spend more reads on it unless it's central to yours.]")
        }
    }
}
