package dev.ocapp.core

import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.StreamEvent
import dev.ocapp.core.llm.ToolCallData
import dev.ocapp.core.model.Usage
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Scripted model: each request gets the next reply. Records every request. */
class FakeLlm(vararg replies: Reply) : LlmClient {
    private val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<ChatRequest>()

    sealed interface Reply
    data class Answer(val text: String, val reasoning: String = "", val usage: Usage? = Usage(100, 10, 50, requests = 1)) : Reply
    data class Calls(val calls: List<ToolCallData>, val text: String = "", val usage: Usage? = Usage(100, 10, 50, requests = 1)) : Reply
    data class Fail(val error: Exception, val afterText: String = "") : Reply
    data class Hang(val textFirst: String) : Reply

    override fun stream(request: ChatRequest): Flow<StreamEvent> = flow {
        requests += request
        when (val r = queue.removeFirstOrNull() ?: error("FakeLlm: no reply scripted for request ${requests.size}")) {
            is Answer -> {
                if (r.reasoning.isNotEmpty()) emit(StreamEvent.ReasoningDelta(r.reasoning))
                r.text.chunked(5).forEach { emit(StreamEvent.TextDelta(it)) }
                emit(StreamEvent.Completed("stop", emptyList(), r.usage))
            }
            is Calls -> {
                if (r.text.isNotEmpty()) emit(StreamEvent.TextDelta(r.text))
                emit(StreamEvent.Completed("tool_calls", r.calls, r.usage))
            }
            is Fail -> {
                if (r.afterText.isNotEmpty()) emit(StreamEvent.TextDelta(r.afterText))
                throw r.error
            }
            is Hang -> {
                emit(StreamEvent.TextDelta(r.textFirst))
                kotlinx.coroutines.awaitCancellation()
            }
        }
    }
}

fun call(id: String, name: String, args: String) = ToolCallData(id, name, args)

/** Echo tool with one required string arg "q". */
class EchoTool(private val delayMs: Long = 0, private val fail: Boolean = false) : Tool {
    val seen = mutableListOf<String>()
    override val name = "echo"
    override val description = "Echoes q"
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { putJsonObject("q") { put("type", "string") } }
        putJsonArray("required") { add(JsonPrimitive("q")) }
    }
    override fun activityLabel(args: JsonObject) = "Echo ${args["q"]}"
    override suspend fun execute(args: JsonObject): ToolOutput {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        if (fail) throw IllegalStateException("boom")
        val q = (args["q"] as JsonPrimitive).content
        seen += q
        return ToolOutput("echo:$q", summary = "Echoed $q")
    }
}

class FakeNetwork(online: Boolean) : dev.ocapp.core.agent.NetworkGate {
    private val state = kotlinx.coroutines.flow.MutableStateFlow(online)
    override val isOnline get() = state.value
    override suspend fun awaitOnline() { state.first { it } }
    fun goOnline() { state.value = true }
    fun goOffline() { state.value = false }
}
