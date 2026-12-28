package dev.ocapp.core

import dev.ocapp.core.tools.ExtractedDoc
import dev.ocapp.core.tools.SiteGuard
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.WebFetchTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SiteGuardTest {
    private class BlockedFetch : Tool {
        var calls = 0
        override val name = "web_fetch"
        override val description = "fetch"
        override val parameters = buildJsonObject {}
        override suspend fun isCached(args: JsonObject) = true
        override suspend fun execute(args: JsonObject): ToolOutput {
            calls++
            return ToolOutput("blocked", isError = true, blockedHost = "example.com")
        }
    }

    private val args = buildJsonObject { put("url", "https://example.com/paper") }

    @Test
    fun stopsRetryingAHostAfterTwoBlocks() = runTest {
        val inner = BlockedFetch()
        val guard = SiteGuard(inner, maxBlocks = 2)
        repeat(2) { assertTrue(guard.execute(args).isError) }
        val third = guard.execute(args)
        assertEquals(2, inner.calls, "the third call must not reach the network")
        assertTrue("Skipped" in third.summary, third.summary)
        assertEquals("example.com", third.blockedHost)
    }

    @Test
    fun guardKeepsTheCachedPageHook() = runTest {
        assertTrue(SiteGuard(BlockedFetch()).isCached(args))   // otherwise a wrapped web_fetch loses its free re-reads
    }

    @Test
    fun botChecksAreDetectedButLongArticlesAreNot() {
        assertNotNull(WebFetchTool.blockedReason(
            ExtractedDoc("Just a moment...", "Enable JavaScript and cookies to continue", "html")))
        assertNull(WebFetchTool.blockedReason(
            ExtractedDoc("How CAPTCHAs work", "A long article. ".repeat(1_000), "html")))
    }
}
