package dev.ocapp.core.llm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What OpenCode Go's `/v1/models` says about one model. Prices are USD per million tokens. */
@Serializable
data class ModelInfo(
    val id: String,
    val name: String = id,
    /** "chat", "embedding", "decision"… only chat models can run the research agent. */
    val type: String = "chat",
    val inputPrice: Double? = null,
    val outputPrice: Double? = null,
    val cacheReadPrice: Double? = null,
    /** Costs more at busy times (OpenCode lists a multiplier, e.g. 2× on weekday mornings UTC). */
    val peakMultiplier: Double? = null,
    /** The provider trains on what you send (needs an opt-in in the OpenCode console). */
    val trains: Boolean = false,
    /** Context window in tokens, when listed. */
    val contextWindow: Int? = null,
    /** Accepts photos (an image type in its listed input modalities); null if not listed. */
    val seesImages: Boolean? = null,
    /** Can call tools (capabilities.tools.supported); null if not listed. */
    val tools: Boolean? = null,
    /** Thinking levels it accepts as `reasoning_effort` (e.g. low, high, max); empty if none listed. */
    val efforts: List<String> = emptyList(),
    /** Level it uses when none is sent, when the list says. */
    val defaultEffort: String? = null,
) {
    val isChat: Boolean get() = type == "chat"
    /** No charge at all: input and output both priced at 0. */
    val isFree: Boolean get() = inputPrice == 0.0 && (outputPrice ?: 0.0) == 0.0

    /**
     * List-price cost in USD for [usage]: uncached input at the input price, cached input at the
     * cache-read price, output at the output price. Off-peak rate; null if the prices aren't known.
     */
    fun estimateCost(usage: dev.ocapp.core.model.Usage): Double? {
        val inP = inputPrice ?: return null
        val outP = outputPrice ?: return null
        val cached = usage.cachedTokens.coerceIn(0, usage.promptTokens)
        val fresh = usage.promptTokens - cached
        return (fresh * inP + cached * (cacheReadPrice ?: inP) + usage.completionTokens * outP) / 1_000_000.0
    }

    companion object {
        fun parse(o: JsonObject): ModelInfo? {
            val id = o.str("id") ?: return null
            val text = (o["cost"] as? JsonObject)?.get("text") as? JsonObject
            val input = text?.get("input") as? JsonObject
            val multipliers = ((o["cost"] as? JsonObject)?.get("multipliers") as? JsonArray).orEmpty()
            return ModelInfo(
                id = id,
                name = o.str("name") ?: id,
                type = o.str("type") ?: "chat",
                inputPrice = input?.num("price"),
                outputPrice = (text?.get("output") as? JsonObject)?.num("price"),
                cacheReadPrice = (input?.get("cache") as? JsonObject)?.num("read"),
                peakMultiplier = multipliers.mapNotNull { (it as? JsonObject)?.num("factor") }.maxOrNull(),
                trains = ((o["go"] as? JsonObject)?.get("training") as? JsonPrimitive)?.booleanOrNull ?: false,
                contextWindow = (o["limit"] as? JsonObject)?.num("context")?.toInt(),
                efforts = (((o["capabilities"] as? JsonObject)?.get("reasoning") as? JsonObject)?.get("effort") as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                defaultEffort = ((((o["capabilities"] as? JsonObject)?.get("reasoning") as? JsonObject)?.get("default") as? JsonObject)
                    ?.takeIf { it.str("type") == "effort" })?.str("value"),
                tools = (((o["capabilities"] as? JsonObject)?.get("tools") as? JsonObject)?.get("supported") as? JsonPrimitive)?.booleanOrNull,
                seesImages = ((o["modalities"] as? JsonObject)?.get("input") as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.any { it.startsWith("image") },
            )
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    }
}
