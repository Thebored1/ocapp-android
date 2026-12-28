package dev.ocapp.core

import dev.ocapp.core.model.AnswerParts
import dev.ocapp.core.model.Part
import kotlin.test.Test
import kotlin.test.assertEquals

class AnswerPartsMemoryToolsTest {
    @Test
    fun newerMemoryToolsStillCountAsTheMemoryPass() {
        // A memory pass that files an entry (memory_move) after the answer must not hide the answer.
        val parts = listOf(
            Part.Text("The answer."),
            Part.ToolCall(id = "1", name = "memory_read", arguments = "{}"),
            Part.ToolResult(callId = "1", name = "memory_read", output = "x"),
            Part.ToolCall(id = "2", name = "memory_move", arguments = "{}"),
            Part.ToolResult(callId = "2", name = "memory_move", output = "filed"),
        )
        assertEquals("The answer.", AnswerParts.answer(parts))
        assertEquals(1, AnswerParts.memoryTail(parts))
    }
}
