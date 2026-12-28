package dev.ocapp.core

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentEvent
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.RunControl
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.llm.StreamInterruptedException
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentRunnerTest {
    private val user = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(Part.Text("hi")))
    private fun draft() = Message(chatId = "c", parentId = user.id, role = Role.Assistant, parts = emptyList(), status = MessageStatus.Streaming)

    private suspend fun run(llm: FakeLlm, tool: EchoTool = EchoTool(), config: AgentConfig = AgentConfig(retryBaseDelayMs = 1),
                            events: MutableList<AgentEvent> = mutableListOf(), persisted: MutableList<Message> = mutableListOf()) =
        AgentRunner(llm, ToolRegistry(listOf(tool)), config)
            .run("m", "sys", listOf(user), draft(), { events += it }, { persisted += it })

    @Test
    fun plainAnswer() = runTest {
        val llm = FakeLlm(FakeLlm.Answer("Hello there", reasoning = "think"))
        val msg = run(llm)
        assertEquals(MessageStatus.Complete, msg.status)
        assertEquals("Hello there", msg.text)
        assertTrue(msg.parts.first() is Part.Reasoning)
        assertEquals(1, msg.usage!!.requests)
        // Request shape: system + user, tools sent, tool_choice auto.
        val req = llm.requests.single()
        assertEquals("system", req.messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("auto", req.toolChoice)
        assertEquals("c", req.sessionId)   // chat id
        assertEquals(1, req.tools!!.size)
    }

    @Test
    fun toolRoundTrip() = runTest {
        val tool = EchoTool()
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "echo", """{"q":"x"}"""), call("b", "echo", """{"q":"y"}""")), text = "Let me check."),
            FakeLlm.Answer("Done."),
        )
        val events = mutableListOf<AgentEvent>()
        val persisted = mutableListOf<Message>()
        val msg = run(llm, tool, events = events, persisted = persisted)

        assertEquals(MessageStatus.Complete, msg.status)
        assertEquals(listOf("x", "y"), tool.seen.sorted())
        val results = msg.parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("a", "b"), results.map { it.callId })   // order kept
        assertEquals("echo:x", results[0].output)
        assertEquals(2, msg.usage!!.requests)
        // Second request carries assistant(tool_calls) + two tool messages.
        val roles = llm.requests[1].messages.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertEquals(listOf("system", "user", "assistant", "tool", "tool"), roles)
        assertEquals(2, llm.requests[1].messages[2].jsonObject["tool_calls"]!!.jsonArray.size)
        assertTrue(events.any { it is AgentEvent.ToolStarted })
        assertTrue(persisted.any { it.status == MessageStatus.Streaming })   // persisted after the tool step
    }

    @Test
    fun cachedCallsDoNotSpendTheBudget() = runTest {
        var executed = 0
        val cached = object : Tool {
            override val name = "cached"
            override val description = "Served from the answer's cache"
            override val parameters: JsonObject = JsonObject(emptyMap())
            override suspend fun isCached(args: JsonObject) = true
            override suspend fun execute(args: JsonObject): ToolOutput {
                executed++
                return ToolOutput("from cache")
            }
        }
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "cached", "{}"))),
            FakeLlm.Calls(listOf(call("b", "cached", "{}"))),
            FakeLlm.Answer("Done."),
        )
        val msg = AgentRunner(llm, ToolRegistry(listOf(cached)), AgentConfig(maxToolCalls = 1, retryBaseDelayMs = 1))
            .run("m", "sys", listOf(user), draft())
        assertEquals(2, executed)   // the second call wasn't refused: cached calls are free
        assertFalse(msg.parts.filterIsInstance<Part.ToolResult>().any { "budget" in it.output })
    }

    @Test
    fun timeBudgetForcesTheAnswer() = runTest {
        var now = 0L
        val tool = object : Tool {
            override val name = "slow"
            override val description = "Advances the clock"
            override val parameters: JsonObject = JsonObject(emptyMap())
            override suspend fun execute(args: JsonObject): ToolOutput {
                now = 100
                return ToolOutput("read")
            }
        }
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "slow", "{}"))),
            FakeLlm.Answer("Answer now"),
        )
        val msg = AgentRunner(llm, ToolRegistry(listOf(tool)), AgentConfig(timeBudgetMs = 50), clock = { now })
            .run("m", "sys", listOf(user), draft())
        assertEquals(MessageStatus.Complete, msg.status)
        assertEquals(2, llm.requests.size)
        assertEquals("none", llm.requests.last().toolChoice)
        assertTrue(llm.requests.last().messages.last().jsonObject["content"]!!.jsonPrimitive.content.contains("Time is up"))
    }

    @Test
    fun answerNowSkipsToolsAndAddsTheNote() = runTest {
        val control = RunControl()
        control.requestAnswerNow()
        val tool = EchoTool()
        val llm = FakeLlm(FakeLlm.Answer("From what I have"))
        val msg = AgentRunner(llm, ToolRegistry(listOf(tool)))
            .run("m", "sys", listOf(user), draft(), control = control)
        assertEquals(MessageStatus.Complete, msg.status)
        assertTrue(tool.seen.isEmpty())
        assertEquals("none", llm.requests.single().toolChoice)
        assertTrue(llm.requests.single().messages.last().jsonObject["content"]!!.jsonPrimitive.content.contains("asked for the answer now"))
    }

    @Test
    fun answerNowCancelsALongTool() = runTest {
        val control = RunControl()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val tool = object : Tool {
            override val name = "hang"
            override val description = "Never returns"
            override val parameters: JsonObject = JsonObject(emptyMap())
            override suspend fun execute(args: JsonObject): ToolOutput {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "hang", "{}"))),
            FakeLlm.Answer("Answered from what I had"),
        )
        var msg: Message? = null
        val job = launch {
            msg = AgentRunner(llm, ToolRegistry(listOf(tool))).run("m", "sys", listOf(user), draft(), control = control)
        }
        started.await()
        control.requestAnswerNow()
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals("Answered from what I had", msg!!.text)
    }

    @Test
    fun badArgsAndUnknownToolGoBackToModel() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "echo", """{"nope":1}"""), call("b", "missing", "{}"), call("c", "echo", "not json"))),
            FakeLlm.Answer("ok"),
        )
        val msg = run(llm)
        val results = msg.parts.filterIsInstance<Part.ToolResult>()
        assertTrue(results.all { it.isError })
        assertTrue("missing required argument 'q'" in results[0].output)
        assertTrue("Unknown tool" in results[1].output)
        assertTrue("not a valid JSON" in results[2].output)
        assertEquals(MessageStatus.Complete, msg.status)
    }

    @Test
    fun toolExceptionBecomesErrorResult() = runTest {
        val msg = run(FakeLlm(FakeLlm.Calls(listOf(call("a", "echo", """{"q":"x"}"""))), FakeLlm.Answer("ok")), EchoTool(fail = true))
        val r = msg.parts.filterIsInstance<Part.ToolResult>().single()
        assertTrue(r.isError && "boom" in r.output)
    }

    @Test
    fun repeatedCallsAreNudgedThenStopped() = runTest {
        val same = FakeLlm.Calls(listOf(call("a", "echo", """{"q":"x"}""")))
        val tool = EchoTool()
        val msg = run(FakeLlm(*Array(6) { same }), tool, AgentConfig(repeatNudgeAt = 3, repeatStopAt = 6))
        assertEquals(2, tool.seen.size)   // 3rd-5th refused, 6th stops
        assertEquals(MessageStatus.Error, msg.status)
        assertTrue(msg.parts.filterIsInstance<Part.ToolResult>()[2].output.contains("already made this exact"))
    }

    @Test
    fun argOrderDoesNotDefeatRepeatGuard() = runTest {
        val tool = EchoTool()
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "echo", """{"q":"x","z":1}"""))),
            FakeLlm.Calls(listOf(call("b", "echo", """{"z":1,"q":"x"}"""))),
            FakeLlm.Answer("ok"),
        )
        run(llm, tool, AgentConfig(repeatNudgeAt = 2))
        assertEquals(1, tool.seen.size)
    }

    @Test
    fun stepLimitForcesFinalAnswerWithoutTools() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "echo", """{"q":"1"}"""))),
            FakeLlm.Calls(listOf(call("b", "echo", """{"q":"2"}"""))),
            FakeLlm.Answer("final"),
        )
        val msg = run(llm, config = AgentConfig(maxSteps = 2))
        assertEquals("none", llm.requests[2].toolChoice)
        val last = llm.requests[2].messages.last().jsonObject
        assertEquals("user", last["role"]!!.jsonPrimitive.content)
        assertEquals(MessageStatus.Complete, msg.status)
        assertTrue(msg.text.endsWith("final"))
    }

    @Test
    fun toolBudgetSkipsExtraCallsAndForcesAnswer() = runTest {
        val tool = EchoTool()
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("a", "echo", """{"q":"1"}"""), call("b", "echo", """{"q":"2"}"""), call("c", "echo", """{"q":"3"}"""))),
            FakeLlm.Answer("answer"),
        )
        val msg = run(llm, tool, AgentConfig(maxToolCalls = 2))
        assertEquals(listOf("1", "2"), tool.seen.sorted())
        val results = msg.parts.filterIsInstance<Part.ToolResult>()
        assertTrue(results[2].isError && "budget" in results[2].output)
        assertTrue("[Tool calls used: 2" in results.last().output)
        assertEquals("none", llm.requests[1].toolChoice)   // budget spent: must answer now
        assertEquals(MessageStatus.Complete, msg.status)
    }

    @Test
    fun softBudgetNudgesOnceThenAllowsMore() = runTest {
        fun q(id: String) = call(id, "echo", """{"q":"$id"}""")
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(q("1"), q("2"))),
            FakeLlm.Calls(listOf(q("3"))),          // reaches the soft budget of 3 → nudge
            FakeLlm.Calls(listOf(q("4"))),          // still allowed (hard limit 12), no second nudge
            FakeLlm.Answer("done"),
        )
        val msg = run(llm, config = AgentConfig(softToolCalls = 3, retryBaseDelayMs = 1))
        val outputs = msg.parts.filterIsInstance<Part.ToolResult>().map { it.output }
        assertEquals(4, outputs.size)
        assertTrue("Aim for 3 to 3" in outputs[1])
        assertTrue("enough for most questions" in outputs[2])
        assertTrue("[Tool calls used: 4 of 12.]" in outputs[3])
        assertEquals(MessageStatus.Complete, msg.status)
    }

    @Test
    fun retriesRateLimitBeforeAnyOutput() = runTest {
        val llm = FakeLlm(FakeLlm.Fail(LlmHttpException(429, "slow down")), FakeLlm.Answer("ok"))
        val events = mutableListOf<AgentEvent>()
        val msg = run(llm, events = events)
        assertEquals("ok", msg.text)
        assertEquals(1, events.count { it is AgentEvent.Retrying })
    }

    @Test
    fun honoursRetryAfterOnRateLimit() = runTest {
        val events = mutableListOf<AgentEvent>()
        run(FakeLlm(FakeLlm.Fail(LlmHttpException(429, "slow down", retryAfterMs = 20_000)), FakeLlm.Answer("ok")), events = events)
        assertEquals(20_000, (events.single { it is AgentEvent.Retrying } as AgentEvent.Retrying).delayMs)
    }

    @Test
    fun noRetryOnClientError() = runTest {
        val a = run(FakeLlm(FakeLlm.Fail(LlmHttpException(400, "bad model"))))
        assertEquals(MessageStatus.Error, a.status)
        assertTrue(a.parts.filterIsInstance<Part.Error>().single().message.contains("400"))
    }

    @Test
    fun dropMidAnswerRetriesTheStepAndDiscardsPartialText() = runTest {
        val events = mutableListOf<AgentEvent>()
        val msg = run(FakeLlm(
            FakeLlm.Fail(StreamInterruptedException("connection reset"), afterText = "The answ"),
            FakeLlm.Answer("The answer is 42."),
        ), events = events)
        assertEquals(MessageStatus.Complete, msg.status)
        assertEquals("The answer is 42.", msg.text)          // no "The answ" leftovers
        assertTrue((events.single { it is AgentEvent.Retrying } as AgentEvent.Retrying).discardedPartial)
    }

    @Test
    fun givesUpAfterMaxRetriesWhileOnline() = runTest {
        val fail = FakeLlm.Fail(StreamInterruptedException("reset"))
        val msg = run(FakeLlm(fail, fail, fail), config = AgentConfig(maxRetries = 2, retryBaseDelayMs = 1))
        assertEquals(MessageStatus.Error, msg.status)
        assertTrue(msg.parts.filterIsInstance<Part.Error>().single().message.contains("reset"))
    }

    @Test
    fun waitsForNetworkWithoutUsingRetries() = runTest {
        val gate = FakeNetwork(online = false)
        val events = mutableListOf<AgentEvent>()
        val job = async {
            AgentRunner(FakeLlm(FakeLlm.Answer("ok")), ToolRegistry(listOf(EchoTool())), AgentConfig(maxRetries = 0), gate)
                .run("m", "sys", listOf(user), draft(), { events += it })
        }
        advanceUntilIdle()
        assertTrue(events.contains(AgentEvent.WaitingForNetwork))
        assertTrue(!job.isCompleted)
        gate.goOnline()
        assertEquals("ok", job.await().text)
    }

    @Test
    fun toolThatFailsWhileOfflineIsRetriedOnReconnect() = runTest {
        val gate = FakeNetwork(online = true)
        val flaky = object : dev.ocapp.core.tools.Tool by EchoTool() {
            var calls = 0
            override suspend fun execute(args: JsonObject): dev.ocapp.core.tools.ToolOutput {
                calls++
                if (calls == 1) { gate.goOffline(); throw RuntimeException("Unable to resolve host") }
                return dev.ocapp.core.tools.ToolOutput("fetched")
            }
        }
        val job = async {
            AgentRunner(FakeLlm(FakeLlm.Calls(listOf(call("a", "echo", """{"q":"x"}"""))), FakeLlm.Answer("done")),
                ToolRegistry(listOf(flaky)), AgentConfig(), gate).run("m", "sys", listOf(user), draft())
        }
        advanceUntilIdle()
        gate.goOnline()
        val msg = job.await()
        assertEquals("fetched", msg.parts.filterIsInstance<Part.ToolResult>().single().output.substringBefore("\n"))
        assertEquals(2, flaky.calls)
    }

    @Test
    fun emptyAnswerIsAnError() = runTest {
        val msg = run(FakeLlm(FakeLlm.Answer("")))
        assertEquals(MessageStatus.Error, msg.status)
    }

    @Test
    fun cancelPersistsInterruptedWithPartialText() = runTest {
        val persisted = mutableListOf<Message>()
        val job = async { run(FakeLlm(FakeLlm.Hang("half an ans")), persisted = persisted) }
        advanceUntilIdle()
        job.cancel()
        advanceUntilIdle()
        val last = persisted.last()
        assertEquals(MessageStatus.Interrupted, last.status)
        assertEquals("half an ans", last.text)
    }

    @Test
    fun interruptedToolCallsAreDroppedFromNextRequest() = runTest {
        // A previous run that stopped after asking for a tool, with no result.
        val broken = Message(chatId = "c", parentId = user.id, role = Role.Assistant, status = MessageStatus.Interrupted,
            parts = listOf(Part.Text("Searching"), Part.ToolCall("z", "echo", """{"q":"x"}""")))
        val follow = Message(chatId = "c", parentId = broken.id, role = Role.User, parts = listOf(Part.Text("again")))
        val llm = FakeLlm(FakeLlm.Answer("ok"))
        AgentRunner(llm, ToolRegistry(listOf(EchoTool()))).run("m", "sys", listOf(user, broken, follow), draft())
        val assistant = llm.requests[0].messages[2].jsonObject
        assertEquals(null, assistant["tool_calls"])
        assertEquals("Searching", assistant["content"]!!.jsonPrimitive.content)
        assertTrue(llm.requests[0].messages.none { (it as JsonObject)["role"]!!.jsonPrimitive.content == "tool" })
    }

    @Test
    fun readingToolsDontSpendTheResearchBudget() = runTest {
        val free = object : dev.ocapp.core.tools.Tool {
            val seen = mutableListOf<String>()
            override val name = "read"
            override val description = "free"
            override val budgeted: Boolean get() = false
            override val parameters: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.buildJsonObject {
                put("type", kotlinx.serialization.json.JsonPrimitive("object"))
            }
            override suspend fun execute(args: kotlinx.serialization.json.JsonObject): dev.ocapp.core.tools.ToolOutput {
                seen += "r"; return dev.ocapp.core.tools.ToolOutput("slice")
            }
        }
        val llm = FakeLlm(
            FakeLlm.Calls(List(5) { call("r$it", "read", """{"i":$it}""") }),            // 5 free reads in one step
            FakeLlm.Calls(List(5) { call("s$it", "read", """{"i":${it + 5}}""") }),      // and 5 more
            FakeLlm.Calls(listOf(call("e1", "echo", """{"q":"1"}"""), call("e2", "echo", """{"q":"2"}"""))),
            FakeLlm.Answer("done"),
        )
        val echo = EchoTool()
        val msg = AgentRunner(llm, ToolRegistry(listOf(echo, free)), AgentConfig(maxSteps = 1, maxToolCalls = 2, retryBaseDelayMs = 1))
            .run("m", "sys", listOf(user), draft(), {}, {})
        assertEquals(10, free.seen.size)                 // free steps didn't use up maxSteps = 1
        assertEquals(listOf("1", "2"), echo.seen.sorted())
        assertEquals(MessageStatus.Complete, msg.status)
        assertEquals("done", msg.text)
    }
}
