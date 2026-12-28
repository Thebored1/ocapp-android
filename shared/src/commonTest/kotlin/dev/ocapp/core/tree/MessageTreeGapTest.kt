package dev.ocapp.core.tree

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals

class MessageTreeGapTest {
    private fun m(id: String, parent: String?, at: Long, role: Role = Role.User) =
        Message(id = id, chatId = "c", parentId = parent, role = role, parts = emptyList(), createdAt = at, updatedAt = at)

    @Test
    fun missingParentDoesNotCutTheChatOff() {
        // "a2" (the answer to q2) never arrived; q3 points at it.
        val msgs = listOf(m("q1", null, 1), m("a1", "q1", 2, Role.Assistant), m("q2", "a1", 3), m("q3", "a2", 5), m("a3", "q3", 6, Role.Assistant))
        val tree = MessageTree(msgs)
        assertEquals(listOf("q1", "a1", "q2", "q3", "a3"), tree.pathTo("a3").map { it.id })
        assertEquals("a3", tree.newestLeaf()?.id)
    }

    @Test
    fun intactChatIsUnchanged() {
        val msgs = listOf(m("q1", null, 1), m("a1", "q1", 2, Role.Assistant), m("a1b", "q1", 3, Role.Assistant))
        assertEquals(listOf("q1", "a1"), MessageTree(msgs).pathTo("a1").map { it.id })
    }
}
