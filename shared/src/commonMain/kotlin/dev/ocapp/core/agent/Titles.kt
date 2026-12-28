package dev.ocapp.core.agent

import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.llm.StreamEvent
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * Short chat titles from a cheap "helper" model, so the main model's quota goes to research.
 * Returns null when the model gives nothing usable; callers keep the first-line title then.
 */
object Titles {
    private const val PROMPT =
        "You name chats. Reply with a title of 2 to 6 words for the conversation below: " +
            "specific, no quotes, no trailing punctuation, sentence case. Reply with the title only."

    suspend fun generate(llm: LlmClient, model: String, sessionId: String, question: String, answer: String, effort: String = "minimal"): String? {
        val messages = buildJsonArray {
            addJsonObject { put("role", "system"); put("content", PROMPT) }
            addJsonObject {
                put("role", "user")
                put("content", "Question: ${question.take(800)}\n\nAnswer (start): ${answer.take(600)}")
            }
        }
        // Reasoning models think before answering; "minimal" keeps a title to a couple of seconds
        // (Muse otherwise spent all 400 tokens thinking). Models that reject the setting get a plain retry.
        val minimal = buildJsonObject { put("reasoning_effort", effort) }
        return try {
            ask(llm, ChatRequest(model, messages, maxTokens = 800, extra = minimal, sessionId = sessionId))
        } catch (e: LlmHttpException) {
            if (e.status != 400 || "reasoning" !in e.body.lowercase()) throw e
            ask(llm, ChatRequest(model, messages, maxTokens = 1500, sessionId = sessionId))
        }
    }

    private suspend fun ask(llm: LlmClient, request: ChatRequest): String? {
        val text = StringBuilder()
        llm.stream(request).collect { ev -> if (ev is StreamEvent.TextDelta) text.append(ev.text) }
        return clean(text.toString())
    }

    /** First non-empty line, without quotes, "Title:" prefixes or a trailing full stop; null if it isn't a plausible title. */
    fun clean(raw: String): String? {
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val t = line
            .removePrefix("Title:").removePrefix("title:").trim()
            .trim('"', '\'', '“', '”', '‘', '’', '*', '#', ' ')
            .trimEnd('.', '!', ':', ';', ',')
            .trim()
        return t.takeIf { it.length in 2..70 && it.split(' ').size <= 10 }
    }
}
