package dev.ocapp.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.concurrent.atomics.AtomicLong
import kotlin.time.Clock
import kotlin.uuid.Uuid

fun newId(): String = Uuid.random().toString()
private val lastMillis = AtomicLong(0)

/**
 * Wall-clock millis, but strictly increasing within the process, so messages created
 * in the same millisecond (edit + reply, fast tests) still have a stable order.
 */
fun nowMillis(): Long {
    val wall = Clock.System.now().toEpochMilliseconds()
    while (true) {
        val last = lastMillis.load()
        val next = if (wall > last) wall else last + 1
        if (lastMillis.compareAndSet(last, next)) return next
    }
}

@Serializable
enum class Role {
    @SerialName("user") User,
    @SerialName("assistant") Assistant,
    @SerialName("tool") Tool,
}

@Serializable
enum class MessageStatus {
    @SerialName("complete") Complete,
    @SerialName("streaming") Streaming,
    @SerialName("interrupted") Interrupted,
    @SerialName("error") Error,
}

/**
 * One piece of a message. An assistant message holds a whole agent run in order:
 * reasoning, text, tool calls, their results, more text, ...
 */
@Serializable
sealed interface Part {
    @Serializable @SerialName("text")
    data class Text(val text: String) : Part

    @Serializable @SerialName("reasoning")
    data class Reasoning(val text: String) : Part

    @Serializable @SerialName("tool_call")
    data class ToolCall(val id: String, val name: String, val arguments: String) : Part

    @Serializable @SerialName("tool_result")
    data class ToolResult(
        val callId: String,
        val name: String,
        val output: String,
        val isError: Boolean = false,
        /** Short human label for the activity view, e.g. "Searched: kotlin flows". */
        val summary: String = "",
        /** Model that did the work behind this result (a sub-agent, a critic); null for plain tools. */
        val actor: String? = null,
        /** How long the call took, for the trace ("Read: … · 2.1s"); null on older results. */
        val ms: Long? = null,
        /** Memory photos (ids) shown to the model after this result. */
        val photos: List<String> = emptyList(),
    ) : Part

    @Serializable @SerialName("source")
    data class Source(val url: String, val title: String = "") : Part

    @Serializable @SerialName("error")
    data class Error(val message: String) : Part

    /**
     * Summary of the conversation from the start up to and including this message, written when
     * the chat got too long for the model. Requests on any branch through this message send the
     * summary instead of those messages; the messages themselves stay saved and shown.
     */
    @Serializable @SerialName("compaction")
    data class Compaction(val summary: String) : Part

    /**
     * Settings carried by a user message so every later turn, sync and fork has them. The
     * thinking level can change on any message (the latest wins); instructions come from the
     * first message. Not shown, not sent as content.
     */
    @Serializable @SerialName("run_settings")
    data class RunSettings(
        val reasoningEffort: String? = null,
        /** The user's own instructions (Settings), added to the system prompt for this whole chat. */
        val instructions: String? = null,
        /** "quick", "deep" (about two minutes) or "max" (unlimited): how hard to research from this message on (latest wins). */
        val research: String? = null,
        /** True: nothing from this chat goes into memory (set on the first message). */
        val noMemory: Boolean? = null,
    ) : Part

    /**
     * When a question was sent, in the sender's local time ("Wed 25 Nov 2026, 14:32 GMT+05:30").
     * Stored so the model sees the same text on every turn (the prompt cache stays valid).
     */
    @Serializable @SerialName("sent_at")
    data class SentAt(val label: String) : Part

    /** A photo the user attached: JPEG/PNG/WebP, base64, already downscaled for upload. */
    @Serializable @SerialName("image")
    data class Image(val name: String, val mime: String, val data: String, val width: Int = 0, val height: Int = 0) : Part

    /** A document the user attached, as the text the model reads (PDF, Word, text, code…). */
    @Serializable @SerialName("file")
    data class File(
        val name: String,
        val mime: String,
        val text: String,
        /** Original size in bytes. */
        val size: Long = 0,
        /** The text was cut at [Attachments.MAX_TEXT] characters. */
        val truncated: Boolean = false,
        /** e.g. "pdf, 12 pages". */
        val kind: String = "",
    ) : Part
}

@Serializable
data class Usage(
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val cachedTokens: Long = 0,
    val reasoningTokens: Long = 0,
    /** Model requests made for this message (one per agent step). */
    val requests: Int = 0,
    /** Prompt tokens written to the provider's cache (when it reports them). */
    val cacheWriteTokens: Long = 0,
    /** List-price cost in USD as OpenCode reported it; null on answers from before it was recorded. */
    val listCost: Double? = null,
    /** USD actually charged to the balance (0 for Go usage within its limits). */
    val charged: Double? = null,
    /** How much this counted toward the Go plan's limits, in dollars of the monthly limit. */
    val allowance: Double? = null,
    /**
     * Work done for this answer by sub-agents and helper calls, per model. The fields above are
     * only what the answer's own model spent; [total] adds these in.
     */
    val sub: Map<String, Usage> = emptyMap(),
) {
    operator fun plus(o: Usage) = Usage(
        promptTokens = promptTokens + o.promptTokens,
        completionTokens = completionTokens + o.completionTokens,
        cachedTokens = cachedTokens + o.cachedTokens,
        reasoningTokens = reasoningTokens + o.reasoningTokens,
        requests = requests + o.requests,
        cacheWriteTokens = cacheWriteTokens + o.cacheWriteTokens,
        listCost = addCost(listCost, o.listCost),
        charged = addCost(charged, o.charged),
        allowance = addCost(allowance, o.allowance),
        sub = mergeSub(sub, o.sub),
    )

    /** This usage without the sub-agent breakdown: just the answer's own model. */
    val own: Usage get() = if (sub.isEmpty()) this else copy(sub = emptyMap())

    /** This usage plus everything sub-agents and helpers spent, with no breakdown left. */
    val total: Usage get() = sub.values.fold(own) { acc, u -> acc + u.own }

    /** Adds work [model] did for this answer (a sub-agent, a citation judge) under its own name. */
    fun plusSub(model: String, u: Usage): Usage {
        val add = u.own
        if (add.isZero) return this
        return copy(sub = sub + (model to ((sub[model] ?: Usage()) + add)))
    }

    val isZero: Boolean get() = promptTokens == 0L && completionTokens == 0L && cachedTokens == 0L &&
        reasoningTokens == 0L && requests == 0 && cacheWriteTokens == 0L &&
        listCost == null && charged == null && allowance == null

    /** Share of prompt tokens served from cache, 0..1. */
    val cacheRatio: Double get() = if (promptTokens == 0L) 0.0 else cachedTokens.toDouble() / promptTokens
}

/** Sums per-model usage; the same model twice adds rather than replaces. */
private fun mergeSub(a: Map<String, Usage>, b: Map<String, Usage>): Map<String, Usage> {
    if (b.isEmpty()) return a
    val out = LinkedHashMap(a)
    b.forEach { (model, u) -> out[model] = (out[model] ?: Usage()) + u.own }
    return out
}

private fun addCost(a: Double?, b: Double?) = if (a == null && b == null) null else (a ?: 0.0) + (b ?: 0.0)

@Serializable
data class Message(
    val id: String = newId(),
    val chatId: String,
    val parentId: String?,
    val role: Role,
    val parts: List<Part>,
    val modelId: String? = null,
    val usage: Usage? = null,
    val status: MessageStatus = MessageStatus.Complete,
    val createdAt: Long = nowMillis(),
    val updatedAt: Long = createdAt,
    val deletedAt: Long? = null,
) {
    val text: String get() = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
}

@Serializable
data class Chat(
    val id: String = newId(),
    val title: String = "",
    val modelId: String? = null,
    val pinned: Boolean = false,
    val activeLeafId: String? = null,
    val forkedFromChatId: String? = null,
    val forkedFromMessageId: String? = null,
    val createdAt: Long = nowMillis(),
    val updatedAt: Long = createdAt,
    val deletedAt: Long? = null,
)
