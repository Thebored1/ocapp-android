package dev.ocapp.core.tools

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * Recent search results, so a regenerate, resume or repeated query doesn't spend the
 * search provider's quota again. Entries expire after [ttlMs]; news after [newsTtlMs].
 * Empty results aren't cached (they're often a transient provider hiccup).
 */
class SearchCache(
    private val ttlMs: Long = 30 * 60 * 1000L,
    private val newsTtlMs: Long = 5 * 60 * 1000L,
    private val maxEntries: Int = 200,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private data class Entry(val at: Long, val results: List<SearchResult>)
    private val lock = Mutex()
    private val entries = LinkedHashMap<String, Entry>()

    fun key(provider: String, query: String, maxResults: Int, recencyDays: Int?, kind: SearchKind) =
        listOf(provider, kind.arg, maxResults, recencyDays ?: 0, query.trim().lowercase().replace(Regex("\\s+"), " ")).joinToString("|")

    suspend fun get(key: String, kind: SearchKind): List<SearchResult>? = lock.withLock {
        val e = entries[key] ?: return null
        val ttl = if (kind == SearchKind.News) newsTtlMs else ttlMs
        if (now() - e.at > ttl) { entries.remove(key); return null }
        // Re-insert to mark it as recently used.
        entries.remove(key); entries[key] = e
        e.results
    }

    suspend fun put(key: String, results: List<SearchResult>) = lock.withLock {
        if (results.isEmpty()) return@withLock
        entries.remove(key)
        entries[key] = Entry(now(), results)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}
