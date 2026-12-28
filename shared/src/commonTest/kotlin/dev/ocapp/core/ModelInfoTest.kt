package dev.ocapp.core

import dev.ocapp.core.llm.ModelInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelInfoTest {
    private fun parse(s: String) = ModelInfo.parse(Json.parseToJsonElement(s).jsonObject)!!

    @Test
    fun readsPricesFreeAndTraining() {
        val flash = parse("""{"id":"deepseek-v4.1-flash","name":"DeepSeek V4.1 Flash","type":"chat",
            "cost":{"text":{"input":{"price":0.15,"cache":{"read":0.003}},"output":{"price":0.6}},"multipliers":[{"when":{},"factor":2}]},
            "go":{"training":false}}""")
        assertEquals(0.15, flash.inputPrice); assertEquals(0.003, flash.cacheReadPrice); assertEquals(2.0, flash.peakMultiplier)
        assertFalse(flash.isFree); assertFalse(flash.trains); assertTrue(flash.isChat)

        val free = parse("""{"id":"beam-free","type":"chat","cost":{"text":{"input":{"price":0,"cache":{"read":0}},"output":{"price":0}}},"go":{"training":false}}""")
        assertTrue(free.isFree)

        val muse = parse("""{"id":"muse","cost":{"text":{"input":{"price":0.1},"output":{"price":0.2}}},"go":{"training":true}}""")
        assertTrue(muse.trains)

        val emb = parse("""{"id":"text-embedding-3-small","type":"embedding","cost":{"text":{"input":{"price":0.02}}}}""")
        assertFalse(emb.isChat)
        assertFalse(parse("""{"id":"x"}""").isFree)   // unknown price isn't "free"
    }

    @Test
    fun estimatesCostWithCacheDiscount() {
        val m = ModelInfo("f", inputPrice = 0.15, outputPrice = 0.6, cacheReadPrice = 0.003)
        val cost = m.estimateCost(dev.ocapp.core.model.Usage(promptTokens = 10_000, completionTokens = 1_000, cachedTokens = 6_000))!!
        // 4k fresh * 0.15 + 6k cached * 0.003 + 1k out * 0.6, per million
        assertEquals((4_000 * 0.15 + 6_000 * 0.003 + 1_000 * 0.6) / 1e6, cost, 1e-12)
        assertEquals(null, ModelInfo("x").estimateCost(dev.ocapp.core.model.Usage(1, 1, 0)))
    }

    @Test
    fun readsThinkingLevels() {
        val kimi = parse("""{"id":"kimi","capabilities":{"reasoning":{"supported":true,"default":{"type":"effort","value":"max"},"effort":["low","high","max"]}}}""")
        assertEquals(listOf("low", "high", "max"), kimi.efforts)
        assertEquals("max", kimi.defaultEffort)
        assertEquals(emptyList(), parse("""{"id":"x","capabilities":{"reasoning":{"supported":true}}}""").efforts)
    }
}
