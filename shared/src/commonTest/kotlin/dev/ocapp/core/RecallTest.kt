package dev.ocapp.core

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.data.InMemoryChatRepository
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.RecallTool
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecallTest {
    private val q = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(Part.Text("How tall is Everest?")))
    private val a = Message(
        chatId = "c", parentId = q.id, role = Role.Assistant, status = MessageStatus.Complete,
        parts = listOf(
            Part.ToolCall("1", "web_fetch", """{"url":"https://www.example.org/everest/"}"""),
            Part.ToolResult("1", "web_fetch", "FIRST SLICE about the 2020 survey", summary = "Read: Everest"),
            Part.ToolCall("2", "web_fetch", """{"url":"https://example.org/everest","offset":20000}"""),
            Part.ToolResult("2", "web_fetch", "SECOND SLICE about snow height", summary = "Read: Everest"),
            Part.ToolCall("3", "web_fetch", """{"url":"https://example.org/other"}"""),
            Part.ToolResult("3", "web_fetch", "[Trimmed from an earlier answer: Read: Other]", summary = "Read: Other"),
            Part.Text("It is 8,848.86 m."),
        ),
    )
    private val tool = RecallTool { listOf(q, a) }
    private fun args(vararg kv: Pair<String, Any>) = buildJsonObject {
        kv.forEach { (k, v) -> if (v is Int) put(k, v) else put(k, v.toString()) }
    }

    @Test
    fun returnsSavedPageBySpellingVariantsInReadingOrder() = runTest {
        val out = tool.execute(args("url" to "http://example.org/everest"))
        assertFalse(out.isError)
        val text = out.text
        assertTrue(text.indexOf("FIRST SLICE") in 0 until text.indexOf("SECOND SLICE"), text)
        assertEquals("Recalled: http://example.org/everest", out.summary)
    }

    @Test
    fun pagesThroughLongSavedText() = runTest {
        val long = "x".repeat(RecallTool.SLICE + 50)
        val big = a.copy(parts = listOf(Part.ToolCall("9", "web_fetch", """{"url":"https://big.example"}"""), Part.ToolResult("9", "web_fetch", long)))
        val first = RecallTool { listOf(q, big) }.execute(args("url" to "https://big.example"))
        assertTrue("offset=${RecallTool.SLICE}" in first.text)
        val second = RecallTool { listOf(q, big) }.execute(args("url" to "https://big.example", "offset" to RecallTool.SLICE))
        assertTrue("x".repeat(50) + "\n\nCoverage:" in second.text, second.text)
        assertTrue("Coverage: " in first.text && "% — you saw" in first.text, first.text)   // partial reads say so
    }

    @Test
    fun trimmedOrMissingPagesSayToFetch() = runTest {
        assertTrue("Use web_fetch" in tool.execute(args("url" to "https://example.org/other")).text)
        assertTrue("Use web_fetch" in tool.execute(args("url" to "https://nowhere.example")).text)
    }

    @Test
    fun searchFindsQuestionsAnswersAndPages() = runTest {
        val out = tool.execute(args("query" to "snow height"))
        assertTrue("[answer 1 · Read: Everest (https://example.org/everest)]" in out.text, out.text)
        assertTrue("SECOND SLICE about snow height" in out.text)
        assertTrue("Nothing in this chat" in tool.execute(args("query" to "zebra")).text)
    }

    /** web_fetch stand-in that returns a fixed page. */
    private class FakeFetch : Tool {
        override val name = "web_fetch"
        override val description = "fetch"
        override val parameters: JsonObject = buildJsonObject { put("type", "object") }
        override suspend fun execute(args: JsonObject) = ToolOutput("PAGE TEXT about granite", summary = "Read: Page")
    }

    @Test
    fun everyRunOffersRecallOverTheFullBranch() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("f1", "web_fetch", """{"url":"https://p.example"}"""))), FakeLlm.Answer("A1"),
            FakeLlm.Calls(listOf(call("r1", "recall", """{"url":"https://p.example"}"""))), FakeLlm.Answer("A2"),
        )
        val conv = Conversation(InMemoryChatRepository(), AgentRunner(llm, ToolRegistry(listOf(FakeFetch())), AgentConfig(retryBaseDelayMs = 1))) { "sys" }
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        val second = conv.send(chat.id, "Q2")
        assertTrue(llm.requests.all { r -> r.tools.toString().contains("\"recall\"") })
        val recalled = second.parts.filterIsInstance<Part.ToolResult>().single()
        assertTrue("PAGE TEXT about granite" in recalled.output, recalled.output)
    }

    @Test
    fun readsAnAttachedFileInSlicesByName() = runTest {
        val long = "A".repeat(RecallTool.SLICE) + "TAIL"
        val fq = Message(chatId = "c", parentId = null, role = Role.User,
            parts = listOf(Part.File("mercury-conversation.md", "text/markdown", long, kind = "markdown"), Part.Text("read this")))
        val t = RecallTool { listOf(fq) }
        val first = t.execute(args("file" to "mercury-conversation.md"))
        assertFalse(first.isError)
        assertTrue(first.text.contains("offset=${RecallTool.SLICE}") && !first.text.contains("TAIL"))
        val second = t.execute(args("file" to "MERCURY-conversation.md", "offset" to RecallTool.SLICE))
        assertTrue(second.text.contains("TAIL"))
        // A file name passed as url still reads the file.
        assertFalse(t.execute(args("url" to "mercury-conversation.md")).isError)
        assertTrue(t.execute(args("file" to "nope.md")).text.contains("mercury-conversation.md"))
    }

    @Test
    fun reportsHowMuchOfAFileWasRead() = runTest {
        val long = "x".repeat(100_000)
        val fq = Message(chatId = "c", parentId = null, role = Role.User,
            parts = listOf(Part.File("big.md", "text/markdown", long), Part.Text("read it")))
        val t = RecallTool { listOf(fq) }
        // The first 40,000 characters were inline with the question.
        val a = t.execute(args("file" to "big.md", "offset" to 40_000))
        assertTrue(a.text.contains("you have read 60% of big.md") && a.text.contains("Unread: 60000–100000"), a.text.takeLast(300))
        t.execute(args("file" to "big.md", "offset" to 60_000))
        val b = t.execute(args("file" to "big.md", "offset" to 80_000))
        assertTrue(b.text.contains("read all of big.md (100%)"), b.text.takeLast(300))
        assertFalse(t.budgeted)
    }
}
