package dev.ocapp.core.tools

import io.ktor.http.Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Wraps web_fetch for one sub-agent: after a site has blocked automated reading a couple of
 * times, further fetches to it fail immediately instead of spending the research budget on
 * challenge pages and proxy workarounds.
 */
class SiteGuard(
    private val inner: Tool,
    private val maxBlocks: Int = 2,
) : Tool {
    private val blocks = HashMap<String, Int>()
    private val lock = Mutex()

    override val name get() = inner.name
    override val description get() = inner.description
    override val parameters get() = inner.parameters
    override val budgeted get() = inner.budgeted
    override val timeoutMs get() = inner.timeoutMs

    override suspend fun isCached(args: JsonObject) = inner.isCached(args)

    override fun activityLabel(args: JsonObject) = inner.activityLabel(args)

    override suspend fun execute(args: JsonObject): ToolOutput {
        val host = hostOf(args)
        if (host != null) {
            val n = lock.withLock { blocks[host] ?: 0 }
            if (n >= maxBlocks) return ToolOutput(
                "Skipped $host: it has already blocked automated reading $n times. Don't retry it and don't try " +
                    "proxies, mirrors or caches; use another source and say this one was unavailable.",
                isError = true, summary = "Skipped blocked site: $host", blockedHost = host,
            )
        }
        val out = inner.execute(args)
        out.blockedHost?.let { blocked -> lock.withLock { blocks[blocked] = (blocks[blocked] ?: 0) + 1 } }
        return out
    }

    private fun hostOf(args: JsonObject): String? {
        val raw = (args["url"] as? JsonPrimitive)?.contentOrNull ?: return null
        return runCatching { Url(raw).host.lowercase() }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
