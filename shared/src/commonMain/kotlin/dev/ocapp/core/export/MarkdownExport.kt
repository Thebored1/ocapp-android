package dev.ocapp.core.export

import dev.ocapp.core.tools.dedupedSources
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlin.time.Instant

data class ExportOptions(
    /** Include "Searched: …" / "Read: …" lines before each answer. */
    val includeResearchSteps: Boolean = true,
    val includeReasoning: Boolean = false,
)

/** Exports the current branch of a chat as Markdown. Also the input for PDF export (M2). */
object MarkdownExport {

    fun export(chat: Chat, path: List<Message>, options: ExportOptions = ExportOptions()): String = buildString {
        appendLine("# ${chat.title.ifBlank { "Chat" }}")
        appendLine()
        val models = path.mapNotNull { it.modelId }.distinct()
        if (models.isNotEmpty()) appendLine("- Model${if (models.size > 1) "s" else ""}: ${models.joinToString { "`$it`" }}")
        appendLine("- Date: ${date(chat.createdAt)}")
        chat.forkedFromChatId?.let { appendLine("- Forked from another chat") }
        appendLine()

        for (m in path) {
            appendLine("---")
            appendLine()
            when (m.role) {
                Role.User -> {
                    appendLine("**You**")
                    appendLine()
                    val attached = m.parts.mapNotNull { (it as? dev.ocapp.core.model.Part.File)?.name ?: (it as? dev.ocapp.core.model.Part.Image)?.name }
                    if (attached.isNotEmpty()) { appendLine("_Attached: ${attached.joinToString(", ")}_"); appendLine() }
                    appendLine(m.text.trim())
                }
                Role.Assistant, Role.Tool -> appendAssistant(m, options)
            }
            appendLine()
        }
    }.trimEnd() + "\n"

    private fun StringBuilder.appendAssistant(m: Message, options: ExportOptions) {
        appendLine("**Assistant**${m.modelId?.let { " · `$it`" }.orEmpty()}")
        appendLine()
        if (options.includeReasoning) {
            val reasoning = m.parts.filterIsInstance<Part.Reasoning>().joinToString("\n") { it.text.trim() }
            if (reasoning.isNotBlank()) {
                reasoning.lines().forEach { appendLine("> $it") }
                appendLine()
            }
        }
        if (options.includeResearchSteps) {
            val steps = m.parts.filterIsInstance<Part.ToolResult>().map { it.summary.ifBlank { it.name } }
            if (steps.isNotEmpty()) {
                appendLine("<details><summary>Research steps (${steps.size})</summary>")
                appendLine()
                steps.forEach { appendLine("- ${escape(it)}") }
                appendLine()
                appendLine("</details>")
                appendLine()
            }
        }
        // The answer is the text after the last tool result (earlier text is "thinking aloud" between steps).
        val answer = dev.ocapp.core.model.AnswerParts.answer(m.parts).trim()
        appendLine(answer.ifEmpty { m.text.trim() })
        m.parts.filterIsInstance<Part.Error>().forEach { appendLine(); appendLine("_Error: ${it.message}_") }

        val sources = m.parts.filterIsInstance<Part.Source>().dedupedSources()
        if (sources.isNotEmpty() && !answer.contains("Sources", ignoreCase = true)) {
            appendLine()
            appendLine("**Sources read**")
            appendLine()
            sources.forEach { appendLine("- [${escape(it.title.ifBlank { it.url })}](${it.url})") }
        }
    }

    private fun escape(s: String) = s.replace("[", "\\[").replace("]", "\\]")

    private fun date(millis: Long): String = Instant.fromEpochMilliseconds(millis).toString().substringBefore('T')
}
