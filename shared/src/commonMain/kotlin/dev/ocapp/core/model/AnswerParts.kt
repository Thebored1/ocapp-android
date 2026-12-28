package dev.ocapp.core.model

/**
 * An answer's parts in three stretches: research (tool calls and notes), the answer text, and
 * the memory pass that runs after the answer (memory tool calls only), shown with the research.
 */
object AnswerParts {
    /** Tools the memory pass uses: every memory_* tool (read, write, edit, move, split…), and looking into earlier chats. */
    val MEMORY_TOOLS = setOf("chat_search", "chat_read")

    fun isMemoryTool(name: String) = name.startsWith("memory_") || name in MEMORY_TOOLS

    private fun isMemory(p: Part) = (p is Part.ToolCall && isMemoryTool(p.name)) || (p is Part.ToolResult && isMemoryTool(p.name))

    /**
     * Where the memory pass after the answer starts; [parts].size when there is none. A trailing
     * run of memory calls counts only when answer text comes before it (memory reads during
     * research are research).
     */
    fun memoryTail(parts: List<Part>): Int {
        var k = parts.size
        while (k > 0 && isMemory(parts[k - 1])) k--
        if (k == parts.size) return k
        val body = parts.subList(0, k)
        val lastTool = body.indexOfLast { it is Part.ToolCall || it is Part.ToolResult }
        val answered = body.drop(lastTool + 1).any { it is Part.Text && it.text.isNotBlank() }
        return if (answered) k else parts.size
    }

    /** The parts without the memory pass after the answer. */
    fun withoutMemoryTail(parts: List<Part>): List<Part> = parts.subList(0, memoryTail(parts))

    /** The answer text: after the last research step, before the memory pass. */
    fun answer(parts: List<Part>): String {
        val body = withoutMemoryTail(parts)
        val lastTool = body.indexOfLast { it is Part.ToolCall || it is Part.ToolResult }
        return body.drop(lastTool + 1).filterIsInstance<Part.Text>().joinToString("") { it.text }
    }
}
