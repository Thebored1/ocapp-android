package dev.ocapp.core.tools

import dev.ocapp.core.OcappJson
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.model.Part
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What to search: the open web, news, or academic papers. */
enum class SearchKind(val arg: String) {
    Web("web"), News("news"), Papers("papers");

    companion object {
        fun from(arg: String?) = entries.firstOrNull { it.arg == arg } ?: Web
    }
}

data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    val publishedDate: String? = null,
    val site: String? = null,
    // Paper results (when the provider has them)
    val authors: String? = null,
    val venue: String? = null,
    val year: String? = null,
    val citedBy: Long? = null,
    val pdfUrl: String? = null,
)

/** Swappable search backend (TinyFish, Tavily, Brave). */
interface SearchProvider {
    val name: String
    /** Kinds this provider handles natively; others fall back to a web search. */
    val kinds: Set<SearchKind>
    suspend fun search(query: String, maxResults: Int, recencyDays: Int?, kind: SearchKind): List<SearchResult>
}

class WebSearchTool(
    private val provider: SearchProvider,
    private val cache: SearchCache? = null,
    /** Starts reading the top results in the background (the agent usually opens them next). */
    private val prefetch: ((List<String>) -> Unit)? = null,
) : Tool {
    val providerName: String get() = provider.name
    override val name = "web_search"
    override val description = buildString {
        append("Search the web. Returns titles, URLs, snippets and dates. Snippets are short and can be ")
        append("out of context: open the most relevant results with web_fetch before relying on them.")
        if (SearchKind.Papers in provider.kinds) {
            append(" Use kind=\"papers\" for academic papers (adds authors, venue, year, citations and a PDF link)")
        }
        if (SearchKind.News in provider.kinds) append(" and kind=\"news\" for recent news")
        if (SearchKind.Papers in provider.kinds || SearchKind.News in provider.kinds) append(".")
    }
    override val parameters = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") { put("type", "string"); put("description", "Search query") }
            putJsonObject("kind") {
                put("type", "string")
                putJsonArray("enum") { SearchKind.entries.forEach { add(JsonPrimitive(it.arg)) } }
                put("description", "web (default), news or papers")
            }
            putJsonObject("max_results") {
                put("type", "integer"); put("minimum", 1); put("maximum", 10)
                put("description", "Number of results (default 5)")
            }
            putJsonObject("recency_days") {
                put("type", "integer"); put("minimum", 1)
                put("description", "Only results from the last N days (optional)")
            }
        }
        putJsonArray("required") { add(JsonPrimitive("query")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject): String {
        val kind = SearchKind.from(args.string("kind"))
        val what = if (kind == SearchKind.Web) "Searching" else "Searching ${kind.arg}"
        return "$what: ${args.string("query")}"
    }

    override suspend fun execute(args: JsonObject): ToolOutput {
        val query = args.string("query").orEmpty().trim()
        if (query.isEmpty()) return ToolOutput("query is empty", isError = true, summary = "Search failed")
        val kind = SearchKind.from(args.string("kind"))
        val label = if (kind == SearchKind.Web) "Searched" else "Searched ${kind.arg}"
        val max = (args.int("max_results") ?: 5).coerceIn(1, 10)
        val recency = args.int("recency_days")
        val key = cache?.key(provider.name, query, max, recency, kind)
        val results = key?.let { cache?.get(it, kind) }
            ?: retryTransient { provider.search(query, max, recency, kind) }.also { r -> key?.let { cache?.put(it, r) } }
        if (results.isEmpty()) return ToolOutput("No results for \"$query\".", summary = "$label: $query (no results)")
        prefetch?.invoke(results.take(2).map { it.url })
        val text = buildString {
            append("Results for \"$query\"")
            if (kind != SearchKind.Web) append(" (${kind.arg}${if (kind !in provider.kinds) ": not supported by this provider, web results shown" else ""})")
            appendLine(":")
            results.forEachIndexed { i, r ->
                appendLine()
                appendLine("${i + 1}. ${r.title}")
                appendLine("   ${r.url}")
                listOfNotNull(r.authors, r.venue, r.year, r.citedBy?.let { "cited by $it" }).takeIf { it.isNotEmpty() }
                    ?.let { appendLine("   ${it.joinToString(" · ")}") }
                r.pdfUrl?.let { appendLine("   PDF: $it") }
                (r.publishedDate ?: r.site)?.let { appendLine("   ${listOfNotNull(r.site, r.publishedDate?.let { d -> "published $d" }).joinToString(", ")}") }
                if (r.snippet.isNotBlank()) appendLine("   ${r.snippet.replace('\n', ' ').take(500)}")
            }
        }
        return ToolOutput(text.trimEnd(), summary = "$label: $query")
    }
}

/**
 * TinyFish TinySearch: https://docs.tinyfish.ai/tinysearch (free tier; real browser-rendered
 * results; dedicated research-paper mode with PDF links).
 */
class TinyFishSearchProvider(
    private val http: HttpClient,
    private val apiKey: String,
    private val endpoint: String = "https://api.search.tinyfish.ai",
) : SearchProvider {
    override val name = "tinyfish"
    override val kinds = setOf(SearchKind.Web, SearchKind.News, SearchKind.Papers)

    override suspend fun search(query: String, maxResults: Int, recencyDays: Int?, kind: SearchKind): List<SearchResult> {
        val resp = http.get(endpoint) {
            header("X-API-Key", apiKey)
            header(HttpHeaders.Accept, "application/json")
            parameter("query", query)
            parameter("domain_type", when (kind) {
                SearchKind.Web -> "web"
                SearchKind.News -> "news"
                SearchKind.Papers -> "research_paper"
            })
            recencyDays?.let { parameter("recency_minutes", (it.toLong() * 24 * 60).coerceAtMost(5_256_000)) }
        }
        val root = resp.jsonOrThrow()
        return (root["results"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            SearchResult(
                title = o.string("title").orEmpty(),
                url = o.string("url") ?: return@mapNotNull null,
                snippet = o.string("snippet").orEmpty(),
                publishedDate = o.string("date"),
                site = o.string("publisher") ?: o.string("site_name"),
                authors = o.flexString("authors"),
                venue = o.string("venue"),
                year = o.flexString("year"),
                citedBy = (o["cited_by_count"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
                pdfUrl = o.string("pdf_url"),
            )
        }.take(maxResults)
    }

    /** A field that may be a string, a number or an array of strings. */
    private fun JsonObject.flexString(k: String): String? = when (val v = this[k]) {
        is JsonPrimitive -> v.contentOrNull?.takeIf { it.isNotBlank() }
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull ?: (it as? JsonObject)?.string("name") }
            .let { names -> if (names.size > 4) names.take(3) + "et al." else names }
            .joinToString(", ").takeIf { it.isNotBlank() }
        else -> null
    }
}

/** Tavily search API: https://docs.tavily.com (backup provider). */
class TavilySearchProvider(
    private val http: HttpClient,
    private val apiKey: String,
    private val endpoint: String = "https://api.tavily.com/search",
) : SearchProvider {
    override val name = "tavily"
    override val kinds = setOf(SearchKind.Web, SearchKind.News)

    override suspend fun search(query: String, maxResults: Int, recencyDays: Int?, kind: SearchKind): List<SearchResult> {
        val body = buildJsonObject {
            put("query", query)
            put("max_results", maxResults)
            put("search_depth", "basic")
            if (kind == SearchKind.News) put("topic", "news")
            recencyDays?.let { put("time_range", timeRange(it)) }
        }
        val resp = http.post(endpoint) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        val root = resp.jsonOrThrow()
        return (root["results"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            SearchResult(
                title = o.string("title").orEmpty(),
                url = o.string("url") ?: return@mapNotNull null,
                snippet = o.string("content").orEmpty(),
                publishedDate = o.string("published_date"),
            )
        }
    }

    private fun timeRange(days: Int) = when {
        days <= 1 -> "day"
        days <= 7 -> "week"
        days <= 31 -> "month"
        else -> "year"
    }
}

/** Brave Search API: https://api-dashboard.search.brave.com (backup provider). */
class BraveSearchProvider(
    private val http: HttpClient,
    private val apiKey: String,
    private val endpoint: String = "https://api.search.brave.com/res/v1/web/search",
) : SearchProvider {
    override val name = "brave"
    override val kinds = setOf(SearchKind.Web)

    override suspend fun search(query: String, maxResults: Int, recencyDays: Int?, kind: SearchKind): List<SearchResult> {
        val resp = http.get(endpoint) {
            header("X-Subscription-Token", apiKey)
            header(HttpHeaders.Accept, "application/json")
            parameter("q", query)
            parameter("count", maxResults)
            recencyDays?.let {
                parameter("freshness", when { it <= 1 -> "pd"; it <= 7 -> "pw"; it <= 31 -> "pm"; else -> "py" })
            }
        }
        val root = resp.jsonOrThrow()
        val web = root["web"] as? JsonObject ?: return emptyList()
        return (web["results"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            SearchResult(
                title = o.string("title").orEmpty(),
                url = o.string("url") ?: return@mapNotNull null,
                snippet = o.string("description").orEmpty().replace(Regex("<[^>]+>"), ""),
                publishedDate = o.string("page_age") ?: o.string("age"),
            )
        }
    }
}

private suspend fun HttpResponse.jsonOrThrow(): JsonObject {
    val text = bodyAsText()
    if (!status.isSuccess()) throw LlmHttpException(status.value, text)
    return OcappJson.parseToJsonElement(text).jsonObject
}

internal fun sourceOf(url: String, title: String?) = Part.Source(url, title.orEmpty())
