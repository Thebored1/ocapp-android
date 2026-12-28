package dev.ocapp.core.tools

import dev.ocapp.core.model.Part
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Lets a long-running tool update its activity label while it works (a sub-agent showing what
 * it's reading). Found in the coroutine context of Tool.execute; absent outside the agent loop.
 */
class ToolProgress(
    val report: suspend (String) -> Unit,
    /** Passes a sub-agent's live answer text to the chat (a direct answer streams as it's written). */
    val forward: suspend (dev.ocapp.core.agent.AgentEvent) -> Unit = {},
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolProgress>
}

/** What a tool hands back: text for the model, plus labels/sources for the UI. */
data class ToolOutput(
    val text: String,
    val isError: Boolean = false,
    /** Short label for the activity view, e.g. "Searched: kotlin flows". */
    val summary: String = "",
    val sources: List<Part.Source> = emptyList(),
    /** Model work the tool spent on its own (sub-agents, citation judges), per model. */
    val usage: Map<String, dev.ocapp.core.model.Usage> = emptyMap(),
    /** Set when the site refused automated reading, so the runner can stop retrying it. */
    val blockedHost: String? = null,
    /** Model that did the work (a sub-agent, a critic), for showing who produced a report. */
    val actor: String? = null,
    /** The text is the final answer for the user (a sub-agent answered directly): the run ends with it. */
    val final: Boolean = false,
    /** Memory photos (ids) to show the model after this result; only for models that see images. */
    val photos: List<String> = emptyList(),
)

interface Tool {
    val name: String
    val description: String
    /** JSON Schema (object) for the arguments. */
    val parameters: JsonObject

    /**
     * Counts toward the answer's research budget. Reading the chat's own material (recall) doesn't:
     * reading a long attached file fully can take dozens of slices.
     */
    val budgeted: Boolean get() = true

    /** How long one call may take; null = the runner's default (a minute). Sub-sub-agents need longer. */
    val timeoutMs: Long? get() = null

    /**
     * True when this call is served from material the answer already fetched (web_fetch's shared
     * cache), so it doesn't spend the research budget: re-reading a page another sub-agent
     * already read is free.
     */
    suspend fun isCached(args: JsonObject): Boolean = false

    /** Label shown while the tool runs, from the (already validated) args. */
    fun activityLabel(args: JsonObject): String = name

    suspend fun execute(args: JsonObject): ToolOutput
}

/** Ordered tool set. Order is fixed so the tools array is identical on every request (prompt cache). */
class ToolRegistry(tools: List<Tool>) {
    val tools: List<Tool> = tools.toList()
    private val byName = this.tools.associateBy { it.name }

    operator fun get(name: String): Tool? = byName[name]

    val definitions: JsonArray = buildJsonArray {
        this@ToolRegistry.tools.forEach { t ->
            add(buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("parameters", t.parameters)
                })
            })
        }
    }
}

/**
 * Minimal JSON Schema check covering what our tools use: required, type
 * (string/integer/number/boolean/array/object), enum, minimum/maximum.
 * Returns a list of problems, empty when valid.
 */
object ArgsValidator {
    fun validate(schema: JsonObject, args: JsonObject): List<String> {
        val problems = ArrayList<String>()
        val props = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val required = (schema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        for (r in required) if (args[r] == null || args[r] is kotlinx.serialization.json.JsonNull) problems += "missing required argument '$r'"
        for ((k, v) in args) {
            val spec = props[k] as? JsonObject
            if (spec == null) {
                if (schema["additionalProperties"]?.jsonPrimitive?.booleanOrNull == false) problems += "unknown argument '$k'"
                continue
            }
            if (v is kotlinx.serialization.json.JsonNull) continue
            checkValue(k, spec, v)?.let { problems += it }
        }
        return problems
    }

    private fun checkValue(k: String, spec: JsonObject, v: JsonElement): String? {
        val type = spec["type"]?.jsonPrimitive?.contentOrNull
        val p = v as? JsonPrimitive
        when (type) {
            // A number or true/false where text is expected is read as its text (models send offset: 13700).
            "string" -> if (p == null) return "'$k' must be a string"
            "integer" -> if (p == null || p.isString || p.longOrNull == null) return "'$k' must be an integer"
            "number" -> if (p == null || p.isString || p.doubleOrNull == null) return "'$k' must be a number"
            "boolean" -> if (p == null || p.isString || p.booleanOrNull == null) return "'$k' must be true or false"
            "array" -> if (v !is JsonArray) return "'$k' must be an array"
            "object" -> if (v !is JsonObject) return "'$k' must be an object"
        }
        (spec["enum"] as? kotlinx.serialization.json.JsonArray)?.let { allowed ->
            if (allowed.none { it == v }) return "'$k' must be one of ${allowed.joinToString()}"
        }
        if (p != null && !p.isString) {
            val num = p.doubleOrNull
            spec["minimum"]?.jsonPrimitive?.doubleOrNull?.let { if (num != null && num < it) return "'$k' must be >= ${it.fmt()}" }
            spec["maximum"]?.jsonPrimitive?.doubleOrNull?.let { if (num != null && num > it) return "'$k' must be <= ${it.fmt()}" }
        }
        return null
    }

    private fun Double.fmt() = if (this % 1.0 == 0.0) toLong().toString() else toString()
}

// Small helpers for tools reading their (validated) args.
internal fun JsonObject.string(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.longOrNull?.toInt()

/**
 * Runs [block], retrying once after [delayMs] if it fails in a way that looks temporary
 * (network error, timeout, rate limit, server error). Permanent errors (bad request, 404,
 * blocked address) fail straight away.
 */
internal suspend fun <T> retryTransient(delayMs: Long = 1_500, block: suspend () -> T): T = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    if (!isTransient(e)) throw e
    kotlinx.coroutines.delay(delayMs)
    block()
}

internal fun isTransient(e: Exception): Boolean = when (e) {
    is dev.ocapp.core.llm.LlmHttpException -> e.retryable
    is BlockedException -> false
    is FetchException -> e.message.orEmpty().let { m -> m.startsWith("HTTP 5") || m == "HTTP 429" || m == "HTTP 408" }
    is kotlinx.serialization.SerializationException -> false
    is IllegalArgumentException -> false
    else -> true   // I/O errors: reset, refused, DNS, timeouts
}
