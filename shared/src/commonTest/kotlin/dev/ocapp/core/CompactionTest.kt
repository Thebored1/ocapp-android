package dev.ocapp.core

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.CompactionPolicy
import dev.ocapp.core.agent.Compactor
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.agent.HistoryView
import dev.ocapp.core.data.InMemoryChatRepository
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompactionTest {
    private fun user(text: String, parent: String?) = Message(chatId = "c", parentId = parent, role = Role.User, parts = listOf(Part.Text(text)))
    private fun answer(parent: String, text: String, page: String = "PAGE ".repeat(200)) = Message(
        chatId = "c", parentId = parent, role = Role.Assistant, status = MessageStatus.Complete, modelId = "m",
        parts = listOf(
            Part.ToolCall("t-$parent", "web_fetch", """{"url":"https://x.example/$parent"}"""),
            Part.ToolResult("t-$parent", "web_fetch", page, summary = "Read: Page $parent"),
            Part.Text(text),
        ),
    )

    private fun chain(turns: Int): List<Message> {
        val out = ArrayList<Message>()
        var parent: String? = null
        repeat(turns) { i ->
            val u = user("question $i", parent); out += u
            val a = answer(u.id, "answer $i"); out += a
            parent = a.id
        }
        return out
    }

    @Test
    fun trimsResearchOfOlderAnswersOnly() {
        val path = chain(3) + user("next", null)
        val view = HistoryView.project(path, now = path.last().updatedAt + 60_000)   // follow-up a minute later
        val results = view.filter { it.role == Role.Assistant }.map { m -> m.parts.filterIsInstance<Part.ToolResult>().single().output }
        assertTrue(results[0].startsWith("[Trimmed from an earlier answer: Read: Page"), results[0])
        assertTrue("https://x.example/" in results[0])          // the stub says what to fetch again
        assertTrue(results[1].startsWith("[Trimmed"))
        assertEquals("PAGE ".repeat(200), results[2])            // latest answer stays whole
        assertEquals(path.size, view.size)
        assertEquals(path.map { it.text }, view.map { it.text }) // answers and questions untouched
    }

    @Test
    fun storedSummaryReplacesTheStartOfTheBranch() {
        val path = chain(3).toMutableList()
        path[3] = path[3].copy(parts = path[3].parts + Part.Compaction("They asked about 0 and 1."))
        val view = HistoryView.applySummary(path + user("next", null))
        assertEquals(3, view.size)   // u2 (carrying the summary), a2, next
        assertTrue(view[0].text.startsWith("[Summary of the earlier part"))
        assertTrue("They asked about 0 and 1." in view[0].text && view[0].text.endsWith("question 2"))
    }

    @Test
    fun summarizesOldestTurnsOnlyPastTheThreshold() = runTest {
        var seen: List<Message>? = null
        val compactor = Compactor(
            summarize = { seen = it; "Summary of early turns." },
            contextWindow = { 4_000 },
            policy = CompactionPolicy(outputReserve = 500, headroomTokens = 500, retainRatio = 0.5),
        )
        val small = chain(1) + user("next", null)
        assertNull(compactor.compactIfNeeded("m", "sys", small))

        val long = chain(6).map { m -> if (m.role == Role.Assistant) m.copy(parts = m.parts.map { p ->
            if (p is Part.Text) Part.Text("long answer ".repeat(150)) else p }) else m } + user("next", null)
        val target = assertNotNull(compactor.compactIfNeeded("m", "sys", long))
        assertEquals(Role.Assistant, target.role)
        assertEquals("Summary of early turns.", target.parts.filterIsInstance<Part.Compaction>().single().summary)
        val at = long.indexOfFirst { it.id == target.id }
        assertTrue(at in 1 until long.size - 2)                   // keeps the newest turns and the question
        assertEquals(at + 1, seen!!.size)                         // summarized exactly the span up to it
    }

    @Test
    fun overflowErrorSummarizesAndRetriesOnce() = runTest {
        val repo = InMemoryChatRepository()
        val llm = FakeLlm(
            FakeLlm.Answer("A1"), FakeLlm.Answer("A2"),
            FakeLlm.Fail(LlmHttpException(400, "This model's maximum context length is 1000 tokens")),
            FakeLlm.Answer("A3 after summary"),
        )
        var summaries = 0
        val compactor = Compactor(summarize = { summaries++; "S: earlier stuff" }, contextWindow = { 1_000_000 })
        val conv = Conversation(repo, AgentRunner(llm, ToolRegistry(listOf(EchoTool())), AgentConfig(retryBaseDelayMs = 1)), compactor) { "sys" }
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1"); conv.send(chat.id, "Q2")
        val m = conv.send(chat.id, "Q3")
        assertEquals(MessageStatus.Complete, m.status)
        assertEquals("A3 after summary", m.text)
        assertEquals(1, summaries)
        // The retried request starts with the summary instead of the first exchange.
        val first = llm.requests.last().messages[1].toString()
        assertTrue("S: earlier stuff" in first, first)
        // Nothing was deleted: all messages are still on the branch.
        assertEquals(listOf("Q1", "A1", "Q2", "A2", "Q3", "A3 after summary"), conv.activePath(chat.id).map { it.text })
    }

    @Test
    fun latestResearchIsTrimmedTooOnceItsCacheIsColdAnyway() {
        val path = chain(2) + user("next", null)
        val later = path.last().updatedAt + 10 * 60_000
        val results = HistoryView.project(path, now = later).filter { it.role == Role.Assistant }
            .map { it.parts.filterIsInstance<Part.ToolResult>().single().output }
        assertTrue(results.all { it.startsWith("[Trimmed") }, results.toString())
    }
}
