package dev.ocapp.core.memory

import dev.ocapp.core.OcappJson
import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.StreamEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Checks what each "(memory: X)" tag claims against entry X, like the citation check does for web
 * sources: one cheap model call per answer. A claim the entry doesn't state (an inference, a
 * detail from another entry, something added) gets its tag changed to "(unverified: X)", so the
 * answer never presents it as remembered.
 */
class MemoryTagCheck(private val llm: LlmClient, private val model: String, private val effort: String? = "low") {

    /** One tagged claim: the sentence it sits in (tags removed) and the entry it cites. */
    data class Claim(val segment: String, val claim: String, val entry: String)

    /** The tagged claims in [text], sentence by sentence (a bullet or line counts as one). */
    fun claims(text: String): List<Claim> = SEGMENT.findAll(text).map { it.value }.flatMap { seg ->
        val tags = MemoryTags.TAG.findAll(seg).map { it.groupValues[1].trim() }.distinct().toList()
        val claim = seg.replace(MemoryTags.TAG, "").replace(Regex("\\s+"), " ").trim().trimEnd('.', ' ')
        if (claim.length < 3) emptyList() else tags.map { Claim(seg, claim, it) }
    }.toList()

    /** [text] with unsupported claims' tags marked "(unverified: X)". Unchanged if the check fails. */
    suspend fun check(text: String, entries: List<Memory>, sessionId: String): String {
        val claims = claims(text)
        if (claims.isEmpty()) return text
        val byTitle = entries.associateBy { it.title.lowercase() }
        // A tag whose entry is gone (or "not in memory") has nothing to check against.
        val checkable = claims.filter { byTitle[it.entry.lowercase()] != null }
        if (checkable.isEmpty()) return text
        val verdicts = runCatching { ask(checkable, entries, sessionId) }.getOrNull()
            ?: runCatching { ask(checkable, entries, sessionId) }.getOrNull()
            ?: return text
        var out = text
        checkable.forEachIndexed { i, c ->
            val v = verdicts[i + 1] ?: return@forEachIndexed
            val tag = Regex("""\(memory:\s*${Regex.escape(c.entry)}\)""", RegexOption.IGNORE_CASE)
            val replacement = when {
                v.stated && (v.entry == null || v.entry.equals(c.entry, ignoreCase = true)) -> return@forEachIndexed
                // Stated, but in another entry: point the tag there.
                v.stated -> entries.firstOrNull { it.title.equals(v.entry, ignoreCase = true) }?.let { "(memory: ${it.title})" } ?: return@forEachIndexed
                else -> "(unverified: ${c.entry})"
            }
            val fixed = c.segment.replace(tag, replacement)
            out = out.replaceFirst(c.segment, fixed)
        }
        return out
    }

    /** [stated]: memory holds the claim's facts; [entry]: which entry states them (when stated). */
    data class Verdict(val stated: Boolean, val entry: String?)

    private suspend fun ask(claims: List<Claim>, entries: List<Memory>, sessionId: String): Map<Int, Verdict> {
        val prompt = buildString {
            append("An assistant tagged sentences of its answer as coming from its memory of the user. For each numbered sentence, decide whether memory holds the facts it asserts. ")
            append("Judge the facts, not the wording: a paraphrase, a summary, or a sentence that adds only framing or connecting words around remembered facts counts as stated. ")
            append("It is NOT stated if it asserts a fact no entry contains (a date, a number, a reason, an event, a count, something about what was or wasn't discussed). ")
            append("Name the entry that states it; it may differ from the one the sentence cites.\n\n")
            entries.forEach { append("===== ENTRY \"${it.title}\" =====\n${it.body.ifBlank { "(empty)" }}\n===== END =====\n\n") }
            append("Sentences:\n")
            claims.forEachIndexed { i, c -> append("${i + 1}. [cites \"${c.entry}\"] ${c.claim}\n") }
            append("\nReply with JSON only: {\"results\": [{\"i\": 1, \"stated\": true or false, \"entry\": \"exact entry title, or null\"}, ...]} covering every sentence.")
        }
        val messages = buildJsonArray { addJsonObject { put("role", "user"); put("content", prompt) } }
        val text = StringBuilder()
        llm.stream(ChatRequest(model, messages, maxTokens = 3_000,
            extra = effort?.let { buildJsonObject { put("reasoning_effort", it) } }, sessionId = sessionId))
            .collect { if (it is StreamEvent.TextDelta) text.append(it.text) }
        val raw = text.toString().substringAfter('{', "").substringBeforeLast('}', "")
        val results = (OcappJson.parseToJsonElement("{$raw}") as JsonObject)["results"] as JsonArray
        val map = results.mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            val i = (o["i"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val stated = (o["stated"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
            val entry = (o["entry"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it != "null" }
            i to Verdict(stated, entry)
        }.toMap()
        require(map.size >= claims.size) { "incomplete check" }
        return map
    }

    companion object {
        /** A sentence, or a whole line (bullets, table rows). */
        private val SEGMENT = Regex("""[^\n.!?]*(?:\([^)\n]*\)[^\n.!?]*)*[.!?]?""")
    }
}
