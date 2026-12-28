package dev.ocapp.core.llm

import dev.ocapp.core.model.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One model request. [messages] and [tools] are already in OpenAI chat-completions shape. */
data class ChatRequest(
    val model: String,
    val messages: JsonArray,
    val tools: JsonArray? = null,
    /** "auto", "none" or null (omit). */
    val toolChoice: String? = null,
    val maxTokens: Int? = null,
    val extra: JsonObject? = null,
    /** Stable per conversation; OpenCode Go uses it for routing and prompt caching. */
    val sessionId: String? = null,
)

data class ToolCallData(val id: String, val name: String, val arguments: String)

sealed interface StreamEvent {
    data class TextDelta(val text: String) : StreamEvent
    data class ReasoningDelta(val text: String) : StreamEvent

    /** Always the last event of a successful stream. */
    data class Completed(
        val finishReason: String?,
        val toolCalls: List<ToolCallData>,
        val usage: Usage?,
    ) : StreamEvent
}

interface LlmClient {
    /** Streams one response. Throws [LlmHttpException] or an I/O exception on failure. */
    fun stream(request: ChatRequest): Flow<StreamEvent>
}

/** The stream stopped mid-answer (connection dropped, went silent, or closed early). Worth retrying. */
class StreamInterruptedException(message: String) : Exception(message)

class LlmHttpException(
    val status: Int,
    val body: String,
    /** Server's Retry-After hint (rate limits / overload), if it sent one. */
    val retryAfterMs: Long? = null,
) : Exception("HTTP $status: ${body.take(500)}") {
    /** Worth retrying: rate limits and server errors. */
    val retryable: Boolean get() = status == 408 || status == 429 || status >= 500
}
