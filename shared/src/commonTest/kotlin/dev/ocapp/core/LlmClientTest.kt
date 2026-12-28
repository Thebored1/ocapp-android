package dev.ocapp.core

import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.llm.OpenAiCompatibleClient
import dev.ocapp.core.llm.StreamEvent
import dev.ocapp.core.tools.ArgsValidator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LlmClientTest {
    /** HTTP streaming tests run on real time: the client's idle timeout mustn't fire on virtual time. */
    private fun realTime(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) =
        runTest { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { block() } }

    private val sse = """
        : keep-alive

        data: {"choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"Let me"}}]}

        data: {"choices":[{"index":0,"delta":{"content":"Checking."}}]}

        data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"web_search","arguments":""}}]}}]}

        data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":"}}]}}]}

        data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_2","function":{"name":"web_fetch","arguments":"{\"url\":\"https://a.b\"}"}}]}}]}

        data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"kotlin\"}"}}]}}]}

        data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

        data: {"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":40,"prompt_tokens_details":{"cached_tokens":1024},"completion_tokens_details":{"reasoning_tokens":12}}}

        data: [DONE]

    """.trimIndent()

    private val request = ChatRequest("m", JsonArray(emptyList()))

    @Test
    fun parsesStreamAndMergesToolCalls() = realTime {
        var sentBody = ""
        val engine = MockEngine { req ->
            sentBody = req.body.toByteArray().decodeToString()
            assertEquals("Bearer k", req.headers[HttpHeaders.Authorization])
            assertEquals("chat-1", req.headers["x-opencode-session"])
            assertEquals("ocapp/0.1", req.headers[HttpHeaders.UserAgent])
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val client = OpenAiCompatibleClient(HttpClient(engine), "k", listOf("https://x/v1/chat/completions"))
        val events = client.stream(request.copy(sessionId = "chat-1")).toList()

        assertEquals(StreamEvent.ReasoningDelta("Let me"), events[0])
        assertEquals(StreamEvent.TextDelta("Checking."), events[1])
        val done = events.last() as StreamEvent.Completed
        assertEquals("tool_calls", done.finishReason)
        assertEquals(listOf("web_search", "web_fetch"), done.toolCalls.map { it.name })
        assertEquals("""{"query":"kotlin"}""", done.toolCalls[0].arguments)
        assertEquals("call_2", done.toolCalls[1].id)
        assertEquals(1024, done.usage!!.cachedTokens)
        assertEquals(12, done.usage!!.reasoningTokens)
        assertTrue("\"stream\":true" in sentBody && "include_usage" in sentBody)
    }

    @Test
    fun fallsBackToSecondUrlOn404OnlyBeforeFirstSuccess() = realTime {
        val hits = mutableListOf<String>()
        val engine = MockEngine { req ->
            hits += req.url.encodedPath
            if (req.url.encodedPath == "/a") respond("not found", HttpStatusCode.NotFound)
            else respond(sse, HttpStatusCode.OK)
        }
        val client = OpenAiCompatibleClient(HttpClient(engine), "k", listOf("https://x/a", "https://x/b"))
        client.stream(request).toList()
        client.stream(request).toList()
        assertEquals(listOf("/a", "/b", "/b"), hits)
        assertEquals("https://x/b", client.chatUrl)
    }

    @Test
    fun httpErrorsSurfaceWithStatus() = realTime {
        val client = OpenAiCompatibleClient(HttpClient(MockEngine { respond("{\"error\":\"rate\"}", HttpStatusCode.TooManyRequests) }), "k", listOf("https://x/a"))
        val e = assertFailsWith<LlmHttpException> { client.stream(request).toList() }
        assertEquals(429, e.status)
        assertTrue(e.retryable)
    }

    @Test
    fun streamClosedWithoutFinishIsInterrupted() = realTime {
        val cut = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Half\"}}]}\n\n"   // no finish, no [DONE]
        val client = OpenAiCompatibleClient(HttpClient(MockEngine { respond(cut, HttpStatusCode.OK) }), "k", listOf("https://x/a"))
        assertFailsWith<dev.ocapp.core.llm.StreamInterruptedException> { client.stream(request).toList() }
    }

    @Test
    fun listsModels() = realTime {
        val client = OpenAiCompatibleClient(
            HttpClient(MockEngine { respond("""{"data":[{"id":"kimi"},{"id":"glm"}]}""", HttpStatusCode.OK) }),
            "k", listOf("https://x/a"), modelsUrl = "https://x/v1/models",
        )
        assertEquals(listOf("kimi", "glm"), client.listModels())
    }

    @Test
    fun requestBodyOmitsToolChoiceWithoutTools() {
        val body = OpenAiCompatibleClient.buildRequestBody(ChatRequest("m", JsonArray(emptyList()), toolChoice = "auto"))
        assertEquals(null, body["tool_choice"])
        assertEquals("m", body["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun validatorChecksTypesRangesEnums() {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("s") { put("type", "string") }
                putJsonObject("n") { put("type", "integer"); put("minimum", 1); put("maximum", 10) }
                putJsonObject("e") { put("type", "string"); putJsonArray("enum") { add(kotlinx.serialization.json.JsonPrimitive("a")) } }
            }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("s")) }
            put("additionalProperties", false)
        }
        fun v(json: String) = ArgsValidator.validate(schema, OcappJson.parseToJsonElement(json).jsonObject)
        assertEquals(emptyList(), v("""{"s":"x","n":5,"e":"a"}"""))
        assertEquals(1, v("""{"n":5}""").size)
        assertTrue(v("""{"s":1}""").isEmpty())   // a number where text is expected is read as text
        assertTrue(v("""{"s":[1]}""").single().contains("string"))
        assertTrue(v("""{"s":"x","n":11}""").single().contains("<= 10"))
        assertTrue(v("""{"s":"x","n":"5"}""").single().contains("integer"))
        assertTrue(v("""{"s":"x","e":"b"}""").single().contains("one of"))
        assertTrue(v("""{"s":"x","zzz":1}""").single().contains("unknown"))
    }
}
