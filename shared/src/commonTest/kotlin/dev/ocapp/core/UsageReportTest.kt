package dev.ocapp.core

import dev.ocapp.core.data.UsageRecord
import dev.ocapp.core.data.usageRecords
import kotlinx.serialization.encodeToString
import dev.ocapp.core.llm.ModelInfo
import dev.ocapp.core.llm.SseChunkParser
import dev.ocapp.core.model.Usage
import dev.ocapp.core.usage.UsageReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsageReportTest {
    @Test
    fun parsesOpenCodeCostFields() {
        val u = SseChunkParser.parseUsage(Json.parseToJsonElement(
            """{"prompt_tokens":32,"completion_tokens":16,"prompt_tokens_details":{"cached_tokens":10},
               "cost":0,"opencode":{"billing_source":"go","list_cost":0.0000144,"allowance":0.00000864,
               "tokens":{"input":22,"output":16,"cache_read":10,"cache_write_5m":3,"cache_write_1h":2}}}""",
        ).jsonObject)
        assertEquals(0.0000144, u.listCost)
        assertEquals(0.0, u.charged)
        assertEquals(0.00000864, u.allowance)
        assertEquals(5, u.cacheWriteTokens)
        assertEquals(null, SseChunkParser.parseUsage(Json.parseToJsonElement("""{"prompt_tokens":1}""").jsonObject).listCost)
    }

    @Test
    fun totalsPerModelPreferReportedCost() {
        val flash = ModelInfo("flash", inputPrice = 1.0, outputPrice = 2.0)
        val records = listOf(
            UsageRecord("flash", Usage(promptTokens = 1000, cachedTokens = 400, completionTokens = 100, requests = 2, listCost = 0.5), 1),
            UsageRecord("flash", Usage(promptTokens = 1_000_000, completionTokens = 0, requests = 1), 2), // old answer: estimated $1
            UsageRecord("free", Usage(promptTokens = 50, requests = 1), 3),
        )
        val r = UsageReport.of(records, mapOf("flash" to flash, "free" to ModelInfo("free", inputPrice = 0.0, outputPrice = 0.0)))
        assertEquals(listOf("flash", "free"), r.models.map { it.modelId })
        val f = r.models[0]
        assertEquals(3, f.requests)
        assertEquals(600 + 1_000_000L, f.input)
        assertEquals(400, f.cacheRead)
        assertEquals(1.5, f.cost, 1e-9)
        assertTrue(f.estimated)
        assertFalse(r.models[1].estimated)
        assertEquals(4, r.requests)
    }

    @Test
    fun subAgentUsageIsReportedOnItsOwnModel() {
        val lead = Usage(promptTokens = 1_000, completionTokens = 100, requests = 1)
            .plusSub("worker", Usage(promptTokens = 500, completionTokens = 50, requests = 1))
        val rows = usageRecords("lead-model", lead, 1)
        assertEquals(listOf("lead-model", "worker"), rows.map { it.modelId })
        val info = mapOf(
            "lead-model" to ModelInfo("lead-model", inputPrice = 1.0, outputPrice = 2.0),
            "worker" to ModelInfo("worker", inputPrice = 0.0, outputPrice = 0.0),
        )
        val report = UsageReport.of(rows, info)
        assertEquals(2, report.requests)
        assertEquals(1_500L, report.models.sumOf { it.input + it.cacheRead })
        assertEquals(0.0012, report.cost, 1e-9)   // 1k in + 100 out at $1/$2 per M
    }

    @Test
    fun usageWithSubAgentsSurvivesStorage() {
        val u = Usage(promptTokens = 10, requests = 1)
            .plusSub("worker", Usage(promptTokens = 5, requests = 1))
        assertEquals(u, OcappJson.decodeFromString<Usage>(OcappJson.encodeToString(u)))
        // Answers stored before sub-agents were tracked still load.
        assertEquals(Usage(promptTokens = 7), OcappJson.decodeFromString<Usage>("""{"promptTokens":7}"""))
    }
}
