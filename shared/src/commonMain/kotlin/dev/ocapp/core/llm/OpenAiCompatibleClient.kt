package dev.ocapp.core.llm

import dev.ocapp.core.OcappJson
import dev.ocapp.core.model.Usage
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * OpenAI chat-completions client with SSE streaming. Works for every OpenCode Go
 * text model (OpenCode translates to each model's native format).
 */
class OpenAiCompatibleClient(
    private val http: HttpClient,
    private val apiKey: String,
    /** Chat-completions URLs to try in order; the first that isn't a 404 is kept. */
    chatUrls: List<String>,
    private val modelsUrl: String? = null,
    private val usageUrl: String? = null,
    /** OpenCode Go asks clients to identify themselves, not as a generic HTTP library. */
    private val userAgent: String = USER_AGENT,
    /** No bytes at all (not even keep-alives) for this long = the connection is dead. */
    private val idleTimeoutMs: Long = 90_000,
) : LlmClient {

    private val candidates = chatUrls.toMutableList().also { require(it.isNotEmpty()) }

    /** Set after the first successful request; from then on a 404 is a real error (e.g. unknown model). */
    private var confirmed = false

    /** The endpoint currently in use. */
    val chatUrl: String get() = candidates.first()

    override fun stream(request: ChatRequest): Flow<StreamEvent> = flow {
        // Some providers accept only tool_choice "auto". "none" (the last step: answer now) then goes
        // out with no tools at all, which means the same; the model is remembered for next time.
        fun bodyFor(r: ChatRequest) =
            if (r.toolChoice == "none" && r.model in autoOnly) buildRequestBody(r.copy(tools = null, toolChoice = null)) else buildRequestBody(r)
        var body = bodyFor(request)
        while (true) {
            try {
                streamFrom(chatUrl, body, request.sessionId) { emit(it) }
                return@flow
            } catch (e: LlmHttpException) {
                when {
                    e.status == 404 && !confirmed && candidates.size > 1 -> candidates.removeAt(0)
                    e.status == 400 && "tool_choice" in e.body && request.toolChoice == "none" && request.model !in autoOnly -> {
                        autoOnly += request.model
                        body = bodyFor(request)
                    }
                    else -> throw e
                }
            }
        }
    }

    private suspend fun streamFrom(url: String, body: JsonObject, sessionId: String?, emit: suspend (StreamEvent) -> Unit) {
        http.preparePost(url) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            header(HttpHeaders.UserAgent, userAgent)
            sessionId?.let { header(SESSION_HEADER, it) }
            header(HttpHeaders.Accept, "text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }.execute { response ->
            if (!response.status.isSuccess()) {
                val retryAfter = response.headers["Retry-After"]?.trim()?.toLongOrNull()?.times(1000)
                throw LlmHttpException(response.status.value, response.bodyAsText(), retryAfter)
            }
            confirmed = true
            val parser = SseChunkParser()
            val channel = response.bodyAsChannel()
            var done = false
            while (true) {
                val line = try {
                    withTimeout(idleTimeoutMs) { channel.readUTF8Line() }
                } catch (e: TimeoutCancellationException) {
                    throw StreamInterruptedException("No data from the server for ${idleTimeoutMs / 1000}s")
                } ?: break
                done = parser.feedLine(line) { emit(it) }
                if (done) break
            }
            val result = parser.finish()
            // A connection that closes without [DONE] or a finish reason was cut off, not finished.
            if (!done && result.finishReason == null) throw StreamInterruptedException("Connection closed before the answer finished")
            emit(result)
        }
    }

    /** GET /v1/models → model details (price, free, type…). */
    suspend fun listModelInfo(): List<ModelInfo> {
        val url = requireNotNull(modelsUrl) { "modelsUrl not set" }
        val resp = http.get(url) { header(HttpHeaders.Authorization, "Bearer $apiKey"); header(HttpHeaders.UserAgent, userAgent) }
        if (!resp.status.isSuccess()) throw LlmHttpException(resp.status.value, resp.bodyAsText())
        val root = OcappJson.parseToJsonElement(resp.bodyAsText()).jsonObject
        return (root["data"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(ModelInfo::parse) }
    }

    /** GET /v1/models → model ids. */
    suspend fun listModels(): List<String> {
        val url = requireNotNull(modelsUrl) { "modelsUrl not set" }
        val resp = http.get(url) { header(HttpHeaders.Authorization, "Bearer $apiKey"); header(HttpHeaders.UserAgent, userAgent) }
        if (!resp.status.isSuccess()) throw LlmHttpException(resp.status.value, resp.bodyAsText())
        val root = OcappJson.parseToJsonElement(resp.bodyAsText()).jsonObject
        return (root["data"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
        }
    }

    /** GET /v1/usage → raw JSON (shape not yet confirmed by the probe). */
    suspend fun usage(): JsonElement {
        val url = requireNotNull(usageUrl) { "usageUrl not set" }
        val resp = http.get(url) { header(HttpHeaders.Authorization, "Bearer $apiKey"); header(HttpHeaders.UserAgent, userAgent) }
        if (!resp.status.isSuccess()) throw LlmHttpException(resp.status.value, resp.bodyAsText())
        return OcappJson.parseToJsonElement(resp.bodyAsText())
    }

    companion object {
        /** Models whose provider rejected tool_choice "none" (only "auto" works there). */
        val autoOnly = mutableSetOf<String>()
        const val USER_AGENT = "ocapp/0.1"
        const val SESSION_HEADER = "x-opencode-session"

        fun buildRequestBody(r: ChatRequest): JsonObject = buildJsonObject {
            put("model", r.model)
            put("messages", r.messages)
            put("stream", true)
            put("stream_options", buildJsonObject { put("include_usage", true) })
            if (r.tools != null && r.tools.isNotEmpty()) {
                put("tools", r.tools)
                r.toolChoice?.let { put("tool_choice", it) }
            }
            r.maxTokens?.let { put("max_tokens", it) }
            r.extra?.forEach { (k, v) -> put(k, v) }
        }
    }
}

/**
 * Turns `data:` lines of an OpenAI-style SSE stream into [StreamEvent]s.
 * Tool-call fragments are merged by index; the merged calls come out in [finish].
 */
class SseChunkParser {
    private val toolCalls = LinkedHashMap<Int, MutableToolCall>()
    private var finishReason: String? = null
    private var usage: Usage? = null

    private class MutableToolCall(var id: String? = null, var name: String? = null, val args: StringBuilder = StringBuilder())

    /** Returns true when the stream signalled `[DONE]`. */
    suspend fun feedLine(line: String, emit: suspend (StreamEvent) -> Unit): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return false   // blank lines, comments, event: lines
        val payload = trimmed.removePrefix("data:").trim()
        if (payload == "[DONE]") return true
        if (payload.isEmpty()) return false
        val chunk = runCatching { OcappJson.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return false

        chunk["error"]?.takeIf { it !is JsonNull }?.let { throw LlmHttpException(200, it.toString()) }
        chunk["usage"]?.takeIf { it is JsonObject }?.let { usage = parseUsage(it.jsonObject) }

        for (choice in (chunk["choices"] as? kotlinx.serialization.json.JsonArray).orEmpty()) {
            val c = choice as? JsonObject ?: continue
            c["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { finishReason = it }
            val delta = c["delta"] as? JsonObject ?: continue
            delta.str("content")?.takeIf { it.isNotEmpty() }?.let { emit(StreamEvent.TextDelta(it)) }
            (delta.str("reasoning_content") ?: delta.str("reasoning"))
                ?.takeIf { it.isNotEmpty() }?.let { emit(StreamEvent.ReasoningDelta(it)) }
            for ((pos, tc) in (delta["tool_calls"] as? kotlinx.serialization.json.JsonArray).orEmpty().withIndex()) {
                val o = tc as? JsonObject ?: continue
                val index = o["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: pos
                val slot = toolCalls.getOrPut(index) { MutableToolCall() }
                o.str("id")?.takeIf { it.isNotEmpty() }?.let { slot.id = it }
                (o["function"] as? JsonObject)?.let { fn ->
                    fn.str("name")?.takeIf { it.isNotEmpty() }?.let { slot.name = it }
                    fn.str("arguments")?.let { slot.args.append(it) }
                }
            }
        }
        return false
    }

    fun finish(): StreamEvent.Completed = StreamEvent.Completed(
        finishReason = finishReason,
        toolCalls = toolCalls.entries.sortedBy { it.key }.mapNotNull { (i, t) ->
            val name = t.name ?: return@mapNotNull null
            ToolCallData(id = t.id ?: "call_$i", name = name, arguments = t.args.toString().ifBlank { "{}" })
        },
        usage = usage,
    )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        fun parseUsage(u: JsonObject): Usage {
            fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L
            fun JsonObject.double(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
            val opencode = u["opencode"] as? JsonObject
            val promptDetails = u["prompt_tokens_details"] as? JsonObject
            val completionDetails = u["completion_tokens_details"] as? JsonObject
            val cached = promptDetails?.long("cached_tokens")
                ?: 0L
            return Usage(
                promptTokens = u.long("prompt_tokens"),
                completionTokens = u.long("completion_tokens"),
                // Some providers report Anthropic-style or DeepSeek-style cache fields instead.
                cachedTokens = maxOf(cached, u.long("cache_read_input_tokens"), u.long("prompt_cache_hit_tokens")),
                reasoningTokens = completionDetails?.long("reasoning_tokens") ?: 0L,
                requests = 1,
                // OpenCode adds what the request cost: {"cost": 0, "opencode": {"list_cost", "allowance", "tokens": {...}}}.
                cacheWriteTokens = (opencode?.get("tokens") as? JsonObject)
                    ?.let { it.long("cache_write_5m") + it.long("cache_write_1h") } ?: 0L,
                listCost = opencode?.double("list_cost"),
                charged = u.double("cost"),
                allowance = opencode?.double("allowance"),
            )
        }
    }
}
