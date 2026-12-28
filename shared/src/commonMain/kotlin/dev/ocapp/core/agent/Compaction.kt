package dev.ocapp.core.agent

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.llm.StreamEvent
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.floor
import kotlin.math.min

/**
 * What the model sees of a long chat. Nothing stored is ever changed or deleted (VCC's idea:
 * compaction is a *view* of the full log); only the request gets smaller.
 *
 * Two layers, cheapest first (the DeepSeek harness order):
 *  1. **Trim old research.** Tool results from earlier answers become one-line stubs (what was
 *     searched/read + "call the tool again if you need it"). The latest answer's research stays
 *     whole for 5 minutes, while it's cached, so a quick "tell me more about source 2" still works.
 *  2. **Summary near the limit.** When the request would pass the model's budget, the oldest
 *     whole turns are summarized once by the helper model; the summary is stored on the last
 *     summarized message ([Part.Compaction]) and reused by every later request on that branch.
 */
object HistoryView {
    /** Marks a stubbed tool result (so stubbing is idempotent). */
    private const val STUB_PREFIX = "[Trimmed from an earlier answer"

    /**
     * [path] runs root → the message being answered (a user message, or for a resumed answer its
     * parent). Returns the messages to send, with the newest stored summary applied and old
     * research trimmed.
     */
    fun project(path: List<Message>, now: Long = dev.ocapp.core.model.nowMillis()): List<Message> =
        trimOldAttachments(trimOldResearch(applySummary(withoutMemoryPasses(path)), now))

    /**
     * Models that stop thinking once a chat has many earlier answers as separate turns. Measured
     * 2026-12-13 on kimi-k3.1-pro at reasoning_effort "max": the app's real request for a long chat
     * got 0 thinking tokens on every run; with the turns before the latest exchange folded into one
     * block it thought every time (~1,900 tokens), and the request was a third smaller.
     * muse-spark-1.3 kept thinking either way, but folded it answered ~40% faster on a third
     * fewer tokens, so Muse models fold too.
     */
    fun foldsHistory(model: String): Boolean = model.startsWith("kimi-") || model.startsWith("muse-")

    /**
     * Everything before the latest finished exchange as one context message (questions and final
     * answers as text; their research is already trimmed to stubs and is left out), followed by
     * that exchange and the new question as real turns. The block only grows at its end, so the
     * provider's prompt cache still matches its start.
     */
    fun fold(path: List<Message>): List<Message> {
        val users = path.indices.filter { path[it].role == Role.User }
        if (users.size < 3) return path
        val keepFrom = users[users.size - 2]
        val older = path.subList(0, keepFrom)
        val block = older.mapNotNull { m ->
            val t = when (m.role) {
                Role.User -> m.text
                Role.Assistant -> dev.ocapp.core.model.AnswerParts.answer(m.parts).ifBlank { m.text }
                else -> ""
            }.trim()
            t.takeIf { it.isNotEmpty() }?.let { (if (m.role == Role.User) "User: " else "Assistant: ") + it }
        }.joinToString("\n\n")
        if (block.isEmpty()) return path
        val chatId = path.first().chatId
        val context = Message(id = "folded-context", chatId = chatId, parentId = null, role = Role.User, createdAt = older.first().createdAt,
            parts = listOf(Part.Text("[Earlier in this conversation, oldest first. Your answers there are yours.]\n\n$block")))
        val ack = Message(id = "folded-ack", chatId = chatId, parentId = context.id, role = Role.Assistant, createdAt = older.last().createdAt,
            parts = listOf(Part.Text("Understood.")))
        return listOf(context, ack) + path.subList(keepFrom, path.size)
    }

    /** The memory pass after each answer is bookkeeping: the model doesn't need it in the history. */
    fun withoutMemoryPasses(path: List<Message>): List<Message> = path.map { m ->
        if (m.role != Role.Assistant) m
        else dev.ocapp.core.model.AnswerParts.memoryTail(m.parts).let { k -> if (k == m.parts.size) m else m.copy(parts = m.parts.subList(0, k)) }
    }

    /**
     * The latest answer's research stays whole only this long after it finished: while the
     * provider still has it cached (cheap to resend, useful for "tell me more about source 2").
     * Later the cache is gone anyway (observed: a few minutes), so trimming it costs nothing.
     */
    const val KEEP_LATEST_RESEARCH_MS = 5 * 60_000L

    /** Replace everything up to the newest [Part.Compaction] on the path by its summary text. */
    fun applySummary(path: List<Message>): List<Message> {
        val at = path.indexOfLast { m -> m.parts.any { it is Part.Compaction } }
        if (at < 0 || at == path.lastIndex) return path
        val summary = path[at].parts.filterIsInstance<Part.Compaction>().last().summary
        val rest = path.drop(at + 1)
        val first = rest.first()
        // The summary rides on the first kept user message (no extra turn, roles stay alternating).
        val merged = if (first.role == Role.User) first.copy(parts = listOf(Part.Text(summaryBlock(summary) + first.text)))
        else null
        return if (merged != null) listOf(merged) + rest.drop(1)
        else listOf(Message(chatId = first.chatId, parentId = null, role = Role.User, parts = listOf(Part.Text(summaryBlock(summary).trimEnd())))) + rest
    }

    fun summaryBlock(summary: String) =
        "[Summary of the earlier part of this conversation. The full messages are still saved in the app.]\n\n" +
            summary.trim() + "\n\n---\n\n"

    /** Stub tool results in every assistant message except the newest one, if that one is recent. */
    fun trimOldResearch(path: List<Message>, now: Long = dev.ocapp.core.model.nowMillis()): List<Message> {
        val latest = path.indexOfLast { it.role == Role.Assistant }
        val latestAnswer = latest.takeIf { it >= 0 && now - path[it].updatedAt < KEEP_LATEST_RESEARCH_MS } ?: -1
        return path.mapIndexed { i, m ->
            if (m.role != Role.Assistant || i == latestAnswer || m.parts.none { it is Part.ToolResult }) m
            else {
                val calls = m.parts.filterIsInstance<Part.ToolCall>().associateBy { it.id }
                m.copy(parts = m.parts.map { p ->
                    if (p is Part.ToolResult && !p.output.startsWith(STUB_PREFIX)) p.copy(output = stub(p, calls[p.callId])) else p
                })
            }
        }
    }

    private fun stub(r: Part.ToolResult, call: Part.ToolCall?): String {
        val what = r.summary.ifBlank { r.name }
        val args = call?.arguments?.take(300).orEmpty()
        val how = if (r.name == "web_fetch") "Use recall with this url for the saved copy (free), or web_fetch to read it fresh."
        else "Call ${r.name} again if you need it, or recall with a query to search this chat."
        return "$STUB_PREFIX: $what. Arguments: $args. $how]"
    }

    /** An image costs roughly 1,000–1,500 tokens on most vision models; counted as this many characters. */
    private const val IMAGE_CHARS = 4_500

    /** Attachments stay whole in the newest this-many questions; older ones become a one-line note. */
    const val KEEP_ATTACHMENT_TURNS = 2

    /**
     * Photos and files from older questions are replaced by a note (they'd otherwise be resent,
     * and paid for, on every turn). recall can still search an old file's text.
     */
    fun trimOldAttachments(path: List<Message>): List<Message> {
        val userTurns = path.withIndex().filter { it.value.role == Role.User }.map { it.index }
        val keepFrom = userTurns.takeLast(KEEP_ATTACHMENT_TURNS).firstOrNull() ?: return path
        return path.mapIndexed { i, m ->
            if (i >= keepFrom || m.role != Role.User || m.parts.none { it is Part.Image || it is Part.File }) m
            else m.copy(parts = m.parts.map { p ->
                when (p) {
                    is Part.Image -> Part.Text("[Photo attached earlier: ${p.name}. Ask the user to attach it again to look at it.]\n")
                    is Part.File -> Part.Text("[File attached earlier: ${p.name}, ${p.text.length} characters. To read it, call recall with file=\"${p.name}\" (and offset for more).]\n")
                    else -> p
                }
            })
        }
    }

    /** Rough token count for budget checks: ~3.5 characters per token, plus a little per message. */
    fun estimateTokens(systemPrompt: String, messages: List<Message>): Int {
        var chars = systemPrompt.length
        for (m in messages) for (p in m.parts) chars += when (p) {
            is Part.Text -> p.text.length
            is Part.ToolCall -> p.arguments.length + p.name.length + 20
            is Part.ToolResult -> p.output.length + 20
            is Part.File -> p.text.length + 60
            is Part.Image -> IMAGE_CHARS
            else -> 0
        }
        return (chars / 3.5).toInt() + messages.size * 8
    }
}

/** When to summarize, in tokens (DeepSeek harness defaults, sized for our short answers). */
data class CompactionPolicy(
    /** Start summarizing at this fraction of the context window… */
    val thresholdRatio: Double = 0.8,
    /** …or earlier, leaving this much room for the reply and the research steps of the turn. */
    val headroomTokens: Int = 65_536,
    /** Reply budget reserved out of the window (our answers are short). */
    val outputReserve: Int = 16_384,
    /** Newest part of the conversation kept word for word, as a fraction of the window. */
    val retainRatio: Double = 0.16,
    /** Used when the model list doesn't say how big a model's window is. */
    val fallbackWindow: Int = 128_000,
) {
    fun threshold(window: Int): Int {
        val headroom = min(headroomTokens, window / 4)
        return floor(min(window * thresholdRatio, (window - outputReserve - headroom).toDouble())).toInt().coerceAtLeast(window / 4)
    }

    fun retain(window: Int): Int = ((window - outputReserve) * retainRatio).toInt()
}

/**
 * Writes summaries when a branch gets too long for its model. [summarize] gets the messages to
 * condense (already trimmed) and returns the summary text, or null if it couldn't.
 */
class Compactor(
    private val summarize: suspend (List<Message>) -> String?,
    private val contextWindow: (model: String) -> Int?,
    val policy: CompactionPolicy = CompactionPolicy(),
) {
    /**
     * If sending [path] to [model] would pass the threshold (or [force], after the provider said
     * the request was too long), summarize the oldest whole turns and return the message that
     * should carry the new [Part.Compaction]; null when nothing needs or can be summarized.
     */
    suspend fun compactIfNeeded(model: String, systemPrompt: String, path: List<Message>, force: Boolean = false): Message? {
        val window = contextWindow(model) ?: policy.fallbackWindow
        val view = HistoryView.project(path)
        val size = HistoryView.estimateTokens(systemPrompt, view)
        if (!force && size < policy.threshold(window)) return null

        // Only whole turns can be summarized: the span must end on a finished assistant message.
        // Keep the newest turns (at least the latest exchange) word for word.
        val budget = if (force) policy.retain(window) / 2 else policy.retain(window)
        var keepFrom = path.size
        var kept = 0
        for (i in path.indices.reversed()) {
            kept += HistoryView.estimateTokens("", listOf(path[i]))
            if (kept > budget && i < path.size - 1) break
            keepFrom = i
        }
        // The provider already refused the request: keep only the exchange being answered.
        if (force) keepFrom = maxOf(keepFrom, path.indexOfLast { it.role == Role.User }.coerceAtLeast(0))
        // Move the cut back to a turn boundary: summarized span ends with a complete assistant message.
        var end = keepFrom - 1
        while (end >= 0 && !(path[end].role == Role.Assistant && path[end].status == MessageStatus.Complete)) end--
        // Never summarize the exchange being answered right now.
        val lastUser = path.indexOfLast { it.role == Role.User }
        if (end >= lastUser) end = path.subList(0, lastUser).indexOfLast { it.role == Role.Assistant && it.status == MessageStatus.Complete }
        if (end < 1) return null
        // Nothing new to summarize if the newest stored summary already covers this span.
        val covered = path.indexOfLast { m -> m.parts.any { it is Part.Compaction } }
        if (covered >= end) return null

        // An older summary in the span is folded in (the transcript shows it), so summaries chain.
        val span = HistoryView.applySummary(path.subList(0, end + 1))
        val summary = summarize(span)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val target = path[end]
        return target.copy(parts = target.parts.filterNot { it is Part.Compaction } + Part.Compaction(summary))
    }

    companion object {
        /** Instructions for the helper model (Anthropic's summary shape, research flavoured). */
        const val PROMPT =
            "You compress a research chat so it can continue in less space. Write a summary of the conversation below: " +
                "the user's questions and goals, the answers given with their key facts, numbers and dates, the sources relied on " +
                "(as Markdown links), any preferences or decisions the user stated, and anything still open. " +
                "Be complete but brief. Do not call tools; reply with the summary only."

        /** Plain transcript for the summarizer (VCC's "UI view": who said what, and what was looked up). */
        fun transcript(messages: List<Message>): String = buildString {
            for (m in messages) {
                appendLine(if (m.role == Role.User) "[user]" else "[assistant]")
                for (p in m.parts) when (p) {
                    is Part.Text -> appendLine(p.text.trim())
                    is Part.ToolResult -> appendLine("* ${p.summary.ifBlank { p.name }}")
                    is Part.Compaction -> appendLine("(earlier summary)\n${p.summary.trim()}")
                    is Part.Image -> appendLine("[photo: ${p.name}]")
                    is Part.File -> appendLine("[file: ${p.name}] ${p.text.take(1500)}")
                    else -> Unit
                }
                appendLine()
            }
        }

        /** Ask [model] (the helper) for a summary of [messages]; null if it returns nothing usable. */
        suspend fun summarizeWith(llm: LlmClient, model: String, sessionId: String, messages: List<Message>, effort: String = "minimal"): String? {
            val request = { extra: kotlinx.serialization.json.JsonObject? ->
                ChatRequest(
                    model,
                    buildJsonArray {
                        addJsonObject { put("role", "system"); put("content", PROMPT) }
                        addJsonObject { put("role", "user"); put("content", transcript(messages)) }
                    },
                    maxTokens = 4096, extra = extra, sessionId = sessionId,
                )
            }
            suspend fun ask(r: ChatRequest): String? {
                val text = StringBuilder()
                llm.stream(r).collect { if (it is StreamEvent.TextDelta) text.append(it.text) }
                return text.toString().trim().takeIf { it.length > 20 }
            }
            return try {
                ask(request(buildJsonObject { put("reasoning_effort", effort) }))
            } catch (e: LlmHttpException) {
                if (e.status != 400 || "reasoning" !in e.body.lowercase()) throw e
                ask(request(null))
            }
        }

        /** Provider errors that mean "the request was too long for this model". */
        fun isContextOverflow(error: String): Boolean {
            val e = error.lowercase()
            return listOf("context length", "context_length", "maximum context", "context window", "too many tokens",
                "prompt is too long", "input is too long", "reduce the length").any { it in e }
        }
    }
}
