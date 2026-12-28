package dev.ocapp.core

import dev.ocapp.core.agent.Titles
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConversationTitlesTest {
    @Test
    fun cleansModelOutput() {
        assertEquals("Iceland population 2026", Titles.clean("\"Iceland population 2026.\""))
        assertEquals("Boiling point on Everest", Titles.clean("Title: Boiling point on Everest\nextra"))
        assertEquals("RAG evaluation papers", Titles.clean("  **RAG evaluation papers**  "))
        assertNull(Titles.clean(""))
        assertNull(Titles.clean("This is far too long to be a sensible title for a chat about anything at all really"))
    }

    @Test
    fun asksHelperModelWithSession() = runTest {
        val llm = FakeLlm(FakeLlm.Answer("Iceland's population"))
        val title = Titles.generate(llm, "helper-model", "chat-1", "What is Iceland's population?", "397,710 …")
        assertEquals("Iceland's population", title)
        assertEquals("helper-model", llm.requests.single().model)
        assertEquals("chat-1", llm.requests.single().sessionId)
    }

    @Test
    fun retriesWithoutReasoningEffortWhenRejected() = runTest {
        val llm = FakeLlm(
            FakeLlm.Fail(dev.ocapp.core.llm.LlmHttpException(400, "reasoning_effort 'minimal' is not supported")),
            FakeLlm.Answer("Boiling point on Everest"),
        )
        assertEquals("Boiling point on Everest", Titles.generate(llm, "m", "s", "q", "a"))
        assertEquals("minimal", llm.requests[0].extra?.get("reasoning_effort")?.toString()?.trim('"'))
        assertNull(llm.requests[1].extra)
    }
}
