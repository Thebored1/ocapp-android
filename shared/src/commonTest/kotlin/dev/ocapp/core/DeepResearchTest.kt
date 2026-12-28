package dev.ocapp.core

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.agent.DeepResearchSetup
import dev.ocapp.core.agent.SubAgents
import dev.ocapp.core.agent.VerifyCitationsTool
import dev.ocapp.core.data.InMemoryChatRepository
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Usage
import dev.ocapp.core.tools.ToolProgress
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeepResearchTest {
    private fun setup(llm: FakeLlm, workers: List<String> = listOf("free-a")) = Conversation(
        InMemoryChatRepository(), AgentRunner(llm, ToolRegistry(listOf(EchoTool())), AgentConfig(retryBaseDelayMs = 1)),
        deep = DeepResearchSetup(
            workerModels = { workers },
            workerConfig = AgentConfig(maxRetries = 0, retryBaseDelayMs = 1),
            leadConfig = AgentConfig(maxToolCalls = 40, maxSteps = 40, softToolCalls = 0, retryBaseDelayMs = 1),
        ),
    ) { "sys" }

    private fun toolNames(r: dev.ocapp.core.llm.ChatRequest) = r.tools.toString()

    @Test
    fun deepModeGivesTheLeadSubAgentsAndAChecker() = runTest {
        val llm = FakeLlm(FakeLlm.Answer("quick"), FakeLlm.Answer("deep"))
        val conv = setup(llm)
        val chat = conv.newChat("lead")
        conv.send(chat.id, "Q1")
        conv.send(chat.id, "Q2", attachments = listOf(Part.RunSettings(research = "deep")))
        // Quick mode orchestrates too, but without the deep plan.
        assertTrue("\"research\"" in toolNames(llm.requests[0]))
        assertFalse(llm.requests[0].messages.first().toString().contains("Deep research mode"))
        assertTrue("\"research\"" in toolNames(llm.requests[1]))
        // The lead doesn't search the web itself in deep mode; sub-agents do.
        assertTrue("\"echo\"" in toolNames(llm.requests[1]))
        assertTrue(llm.requests[1].messages.first().toString().contains("Deep research mode"))
    }

    @Test
    fun subAgentRunsOnAWorkerAndFallsBackToFlash() = runTest {
        val llm = FakeLlm(
            // lead: two sub-agents in parallel
            FakeLlm.Calls(listOf(call("r1", "research", """{"task":"find papers"}"""))),
            // worker free-a fails outright (no retries for workers here)
            FakeLlm.Fail(LlmHttpException(429, "rate limited")),
            // fallback flash answers
            FakeLlm.Answer("Findings: X [quote] https://example.org"),
            // lead writes
            FakeLlm.Answer("Final answer"),
        )
        val conv = setup(llm)
        val chat = conv.newChat("lead")
        val msg = conv.send(chat.id, "Q", attachments = listOf(Part.RunSettings(research = "deep")))
        assertEquals("Final answer", msg.text)
        assertEquals(listOf("lead", "free-a", DeepResearchSetup.FALLBACK, "lead"), llm.requests.map { it.model })
        val report = msg.parts.filterIsInstance<Part.ToolResult>().single { it.name == "research" }
        assertTrue(report.output.contains("Findings: X") && report.output.contains(DeepResearchSetup.FALLBACK), report.output)
        // The sub-agent got its own context: a fresh system prompt and only its task.
        val sub = llm.requests[2]
        assertTrue(sub.messages.first().toString().contains("You are a sub-agent"))
        assertEquals(2, sub.messages.size)
    }

    @Test
    fun anotherFreeAgentIsTriedBeforeTheFallback() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("r1", "research", """{"task":"find papers"}"""))),
            FakeLlm.Fail(LlmHttpException(429, "rate limited")),   // free-a
            FakeLlm.Answer("Findings: B"),                          // free-b works
            FakeLlm.Answer("Final answer"),
        )
        val conv = setup(llm, workers = listOf("free-a", "free-b"))
        val chat = conv.newChat("lead")
        val msg = conv.send(chat.id, "Q", attachments = listOf(Part.RunSettings(research = "deep")))
        assertEquals("Final answer", msg.text)
        assertEquals(listOf("lead", "free-a", "free-b", "lead"), llm.requests.map { it.model })
    }

    @Test
    fun fallbackIsOnlyUsedWhenAllFreeAgentsFail() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("r1", "research", """{"task":"find papers"}"""))),
            FakeLlm.Fail(LlmHttpException(429, "rate limited")),   // free-a
            FakeLlm.Fail(LlmHttpException(503, "unavailable")),    // free-b
            FakeLlm.Answer("Findings: F"),                          // fallback
            FakeLlm.Answer("Final answer"),
        )
        val conv = setup(llm, workers = listOf("free-a", "free-b"))
        val chat = conv.newChat("lead")
        conv.send(chat.id, "Q", attachments = listOf(Part.RunSettings(research = "deep")))
        assertEquals(listOf("lead", "free-a", "free-b", DeepResearchSetup.FALLBACK, "lead"), llm.requests.map { it.model })
    }

    @Test
    fun fallbackIsNeverInTheWorkerPool() {
        val info = listOf(
            dev.ocapp.core.llm.ModelInfo("free-a", inputPrice = 0.0, outputPrice = 0.0, tools = true),
            dev.ocapp.core.llm.ModelInfo(DeepResearchSetup.FALLBACK, inputPrice = 0.0, outputPrice = 0.0, tools = true),
        )
        val byId = info.associateBy { it.id }
        assertEquals(listOf("free-a"), DeepResearchSetup.freeWorkers(info))
        assertEquals(listOf("free-a"), DeepResearchSetup.pool(setOf(DeepResearchSetup.FALLBACK, "free-a"), byId))
        // A stale setting that only names the fallback still means the free default.
        assertEquals(listOf("free-a"), DeepResearchSetup.pool(setOf(DeepResearchSetup.FALLBACK), byId))
    }

    @Test
    fun citationsAreTheSentencesAroundLinks() {
        val md = """
            Statistics Iceland counts 397,710 people [Statistics Iceland](https://statice.is/pop). That is up 1.3%.
            - ReSum summarises history periodically ([paper](https://arxiv.org/abs/2509.13313)).
        """.trimIndent()
        val c = VerifyCitationsTool.citations(md)
        assertEquals(listOf("https://statice.is/pop", "https://arxiv.org/abs/2509.13313"), c.map { it.url })
        assertTrue(c[0].claim.startsWith("Statistics Iceland counts 397,710 people"), c[0].claim)
        assertTrue(c[1].claim.startsWith("ReSum summarises history"), c[1].claim)
    }

    @Test
    fun workersAreFreeToolCapableAndPrivate() {
        val info = listOf(
            dev.ocapp.core.llm.ModelInfo("beam-free", inputPrice = 0.0, outputPrice = 0.0, tools = true),
            dev.ocapp.core.llm.ModelInfo("iceman-free", inputPrice = 0.0, outputPrice = 0.0, tools = true, trains = true),
            dev.ocapp.core.llm.ModelInfo("no-tools-free", inputPrice = 0.0, outputPrice = 0.0, tools = false),
            dev.ocapp.core.llm.ModelInfo("flash", inputPrice = 0.15, outputPrice = 0.6, tools = true),
        )
        assertEquals(listOf("beam-free"), DeepResearchSetup.freeWorkers(info))
    }

    @Test
    fun subAgentUsageRollsUpIntoTheAnswer() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("r1", "research", """{"task":"find papers"}""")),
                usage = Usage(promptTokens = 100, completionTokens = 10, cachedTokens = 50, requests = 1)),
            FakeLlm.Answer("Findings: X", usage = Usage(promptTokens = 200, completionTokens = 20, cachedTokens = 100, requests = 1)),
            FakeLlm.Answer("Final answer", usage = Usage(promptTokens = 300, completionTokens = 30, cachedTokens = 150, requests = 1)),
        )
        val conv = setup(llm)
        val chat = conv.newChat("lead")
        val msg = conv.send(chat.id, "Q", attachments = listOf(Part.RunSettings(research = "deep")))
        val u = msg.usage!!
        // The answer's own model: two lead steps.
        assertEquals(2, u.requests)
        assertEquals(400, u.promptTokens)
        // The sub-agent's work is kept, under the model that did it.
        assertEquals(1, u.sub.getValue("free-a").requests)
        assertEquals(200, u.sub.getValue("free-a").promptTokens)
        // Totals include both, so the usage line and the report show the real cost.
        assertEquals(3, u.total.requests)
        assertEquals(600, u.total.promptTokens)
    }

    @Test
    fun subAgentsReportWhenTheyFinish() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("r1", "echo", """{"q":"x"}"""))),
            FakeLlm.Answer("Findings: X"),
        )
        val runner = AgentRunner(llm, ToolRegistry(listOf(EchoTool())), AgentConfig(maxRetries = 0, retryBaseDelayMs = 1))
        val agents = SubAgents(runner, DeepResearchSetup(
            workerModels = { listOf("free-a") },
            workerConfig = AgentConfig(maxRetries = 0, retryBaseDelayMs = 1),
        ), "chat")
        val labels = mutableListOf<String>()
        withContext(ToolProgress({ labels += it })) {
            agents.run("sys", "find papers", who = "Sub-agent")
        }
        assertTrue(labels.any { it.startsWith("Sub-agent 1 (free-a): finished") }, labels.toString())
        assertTrue(labels.any { "1 searches and reads" in it }, labels.toString())
    }

    @Test
    fun deepIsTimeBoxedAndMaxIsNot() {
        val setup = DeepResearchSetup(workerModels = { emptyList() })
        assertTrue(DeepResearchSetup.isDeep(DeepResearchSetup.MODE_DEEP))
        assertTrue(DeepResearchSetup.isDeep(DeepResearchSetup.MODE_MAX))
        assertFalse(DeepResearchSetup.isDeep(DeepResearchSetup.MODE_QUICK))
        assertFalse(DeepResearchSetup.isDeep(null))
        assertTrue(setup.leadConfig.timeBudgetMs != null)
        assertEquals(null, setup.maxLeadConfig.timeBudgetMs)
        assertTrue(setup.workerConfig.maxToolCalls < setup.maxWorkerConfig.maxToolCalls)
    }

    @Test
    fun freeWorkersThinkHardestAndTheFallbackLightly() {
        val info = listOf(
            dev.ocapp.core.llm.ModelInfo("beam-free", inputPrice = 0.0, outputPrice = 0.0, efforts = listOf("low", "high", "max")),
            dev.ocapp.core.llm.ModelInfo("hy4-free", inputPrice = 0.0, outputPrice = 0.0, efforts = listOf("minimal", "medium", "high")),
            dev.ocapp.core.llm.ModelInfo(DeepResearchSetup.FALLBACK, inputPrice = 0.15, outputPrice = 0.6, efforts = listOf("low", "high", "max")),
        ).associateBy { it.id }
        val effort = DeepResearchSetup.efforts(info)
        // Quick agents think lightly, deep ones hard, max ones hardest; checks light; Flash always low.
        assertEquals("low", effort("beam-free", DeepResearchSetup.MODE_QUICK))
        assertEquals("high", effort("beam-free", DeepResearchSetup.MODE_DEEP))
        assertEquals("max", effort("beam-free", DeepResearchSetup.MODE_MAX))
        assertEquals("minimal", effort("hy4-free", DeepResearchSetup.MODE_QUICK))
        assertEquals("high", effort("hy4-free", DeepResearchSetup.MODE_MAX))
        assertEquals("low", effort("beam-free", DeepResearchSetup.USE_CHECK))
        assertEquals("low", effort(DeepResearchSetup.FALLBACK, DeepResearchSetup.MODE_MAX))
        assertEquals(null, effort("some-paid-model", DeepResearchSetup.MODE_DEEP))
    }

    @Test
    fun aDirectAnswerGoesStraightToTheUser() = runTest {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("r1", "research", """{"task":"Population of Iceland?","answer_directly":true}"""))),
            FakeLlm.Answer("Iceland has 397,710 people ([Statistics Iceland](https://statice.is))."),
        )
        val conv = setup(llm)
        val chat = conv.newChat("lead")
        val msg = conv.send(chat.id, "How many people live in Iceland?")
        assertEquals("Iceland has 397,710 people ([Statistics Iceland](https://statice.is)).", msg.text)
        assertEquals(listOf("lead", "free-a"), llm.requests.map { it.model })   // the lead didn't write again
        assertTrue(llm.requests[1].messages.first().toString().contains("goes straight to the user"))
    }
}
