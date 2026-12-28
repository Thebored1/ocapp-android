package dev.ocapp.core.usage

import dev.ocapp.core.data.UsageRecord
import dev.ocapp.core.llm.ModelInfo
import dev.ocapp.core.model.Usage

/** One model's totals, like a row of OpenCode's "Usage by model". */
data class ModelUsage(
    val modelId: String,
    val requests: Int,
    /** Prompt tokens not served from cache. */
    val input: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
    val output: Long,
    /** List-price USD: OpenCode's own figure where recorded, else estimated from the model's prices. */
    val cost: Double,
    /** True when part of [cost] is an estimate (answers from before costs were recorded). */
    val estimated: Boolean,
)

data class UsageReport(val models: List<ModelUsage>) {
    val requests get() = models.sumOf { it.requests }
    val tokens get() = models.sumOf { it.input + it.cacheRead + it.cacheWrite + it.output }
    val cost get() = models.sumOf { it.cost }
    val estimated get() = models.any { it.estimated }

    companion object {
        /** Totals per model, most expensive first (then most requests). */
        fun of(records: List<UsageRecord>, info: Map<String, ModelInfo> = emptyMap()): UsageReport =
            UsageReport(
                records.groupBy { it.modelId ?: "unknown" }.map { (model, rs) ->
                    var cost = 0.0
                    var estimated = false
                    rs.forEach { r ->
                        val listed = r.usage.listCost
                        if (listed != null) cost += listed
                        else info[model]?.takeIf { !it.isFree }?.estimateCost(r.usage)?.let { cost += it; estimated = true }
                    }
                    val u = rs.fold(Usage()) { acc, r -> acc + r.usage }
                    ModelUsage(
                        modelId = model,
                        requests = u.requests,
                        input = (u.promptTokens - u.cachedTokens).coerceAtLeast(0),
                        cacheRead = u.cachedTokens,
                        cacheWrite = u.cacheWriteTokens,
                        output = u.completionTokens,
                        cost = cost,
                        estimated = estimated,
                    )
                }.sortedWith(compareByDescending<ModelUsage> { it.cost }.thenByDescending { it.requests }),
            )
    }
}
