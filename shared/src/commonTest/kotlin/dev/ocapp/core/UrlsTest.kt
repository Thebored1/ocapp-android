package dev.ocapp.core

import dev.ocapp.core.model.Part
import dev.ocapp.core.tools.SharedReads
import dev.ocapp.core.tools.Urls
import dev.ocapp.core.tools.dedupedSources
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UrlsTest {
    @Test
    fun samePageUnderDifferentAddressesIsOneSource() {
        assertEquals("arxiv.org/abs/2509.13313", Urls.canonical("https://arxiv.org/html/2509.13313v3"))
        assertEquals("arxiv.org/abs/2509.13313", Urls.canonical("https://arxiv.org/pdf/2509.13313"))
        assertEquals("arxiv.org/abs/2509.13313", Urls.canonical("http://www.arxiv.org/abs/2509.13313v1#S3"))
        assertEquals("example.org/a?id=2", Urls.canonical("https://www.Example.org/a/?utm_source=x&id=2#top"))
        assertTrue(Urls.same("https://github.com/x/y/", "http://github.com/x/y"))
        assertFalse(Urls.same("https://github.com/x/y", "https://github.com/x/z"))
    }

    @Test
    fun dedupeKeepsTheTitledCopy() {
        val s = listOf(
            Part.Source("https://arxiv.org/pdf/2510.24699", ""),
            Part.Source("https://arxiv.org/abs/2510.24699", "AgentFold"),
            Part.Source("https://openreview.net/forum?id=1", "Reviews"),
        ).dedupedSources()
        assertEquals(listOf("AgentFold", "Reviews"), s.map { it.title })
    }

    @Test
    fun subAgentsAreToldWhenAPageWasAlreadyRead() = runTest {
        val fetch = EchoFetch()
        val shared = SharedReads()
        val a = shared.guard(fetch, 0)
        val b = shared.guard(fetch, 1)
        val first = a.execute(buildJsonObject { put("url", "https://arxiv.org/abs/2509.13313") })
        val second = b.execute(buildJsonObject { put("url", "https://arxiv.org/html/2509.13313v2") })
        val again = a.execute(buildJsonObject { put("url", "https://arxiv.org/pdf/2509.13313") })
        assertFalse("already read" in first.text)
        assertTrue("sub-agent 1 already read this page" in second.text, second.text)
        assertFalse("already read" in again.text)   // its own earlier read isn't a duplicate
    }

    private class EchoFetch : dev.ocapp.core.tools.Tool {
        override val name = "web_fetch"
        override val description = "fetch"
        override val parameters = buildJsonObject { put("type", "object") }
        override suspend fun execute(args: kotlinx.serialization.json.JsonObject) = dev.ocapp.core.tools.ToolOutput("page")
    }
}
