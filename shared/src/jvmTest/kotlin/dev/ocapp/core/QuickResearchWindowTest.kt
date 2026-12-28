package dev.ocapp.core

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.DeepResearchSetup
import dev.ocapp.core.agent.ResearchTool
import dev.ocapp.core.agent.SubAgents
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuickResearchWindowTest {
    @Test
    fun quickSubAgentsStopWhenTheWindowClosesAndLaterResearchIsRefused() = runBlocking {
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("e1", "echo", """{"q":"slow page"}"""))),   // a read that would take 10s
            FakeLlm.Answer("Findings from what I had"),
        )
        val runner = AgentRunner(llm, ToolRegistry(listOf(EchoTool(delayMs = 10_000))), AgentConfig(maxRetries = 0, retryBaseDelayMs = 1))
        val setup = DeepResearchSetup(workerModels = { listOf("free-a") }, quickResearchMs = 300)
        val agents = SubAgents(runner, setup, "chat", DeepResearchSetup.MODE_QUICK)
        val research = ResearchTool(agents, setup, brief = null)
        val began = System.currentTimeMillis()
        val first = research.execute(buildJsonObject { put("task", "find it") })
        assertTrue(System.currentTimeMillis() - began < 5_000, "the slow read was cut off at the window")
        assertTrue("Findings from what I had" in first.text, first.text)
        assertTrue("used up" in first.text, first.text)
        assertTrue("Time's up" in llm.requests.last().messages.toString())
        // The window is closed: no new sub-agent starts.
        val second = research.execute(buildJsonObject { put("task", "more") })
        assertTrue("used up" in second.text, second.text)
        assertEquals(2, llm.requests.size)
    }
}
