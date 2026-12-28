package dev.ocapp.core

import dev.ocapp.core.agent.HistoryView
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryFoldTest {
    private fun msg(role: Role, text: String) = Message(chatId = "c", parentId = null, role = role, parts = listOf(Part.Text(text)))

    @Test
    fun olderTurnsFoldIntoOneBlockAndTheLatestExchangeStays() {
        val path = listOf(
            msg(Role.User, "Q1"), msg(Role.Assistant, "A1"),
            msg(Role.User, "Q2"), msg(Role.Assistant, "A2"),
            msg(Role.User, "Q3"), msg(Role.Assistant, "A3"),
            msg(Role.User, "Q4"),
        )
        val folded = HistoryView.fold(path)
        assertEquals(listOf(Role.User, Role.Assistant, Role.User, Role.Assistant, Role.User), folded.map { it.role })
        val block = folded.first().text
        assertTrue("User: Q1" in block && "Assistant: A2" in block && "Q3" !in block, block)
        assertEquals(listOf("Q3", "A3", "Q4"), folded.drop(2).map { it.text })
        // Short chats are left as they are.
        assertEquals(path.take(3), HistoryView.fold(path.take(3)))
        assertTrue(HistoryView.foldsHistory("kimi-k3.1-pro") && HistoryView.foldsHistory("muse-spark-1.3-contributor") && !HistoryView.foldsHistory("deepseek-v4.1-flash"))
    }
}
