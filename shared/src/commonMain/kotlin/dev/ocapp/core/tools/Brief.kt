package dev.ocapp.core.tools

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The chat's brief: what the user is building or deciding, their quality bar, constraints, what's
 * been tried or rejected, and which sources they trust. The model keeps it with update_brief; the
 * latest version on the branch goes into the system prompt, so it survives long chats and corrections.
 * Stored as the tool call itself (no separate part), so branches, forks and sync carry it.
 */
class BriefTool : Tool {
    override val name = NAME
    override val budgeted: Boolean get() = false
    override val description =
        "Save the brief for this chat: the user's goal, their quality bar in their own words, constraints, what they've " +
            "already tried, what has been suggested and rejected (never suggest those again), and the sources they want. " +
            "Pass the whole brief each time; it replaces the previous one and stays in your instructions for the rest of the chat."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("brief") { put("type", "string"); put("description", "The full brief, in short Markdown sections") }
        }
        putJsonArray("required") { add(JsonPrimitive("brief")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject) = "Updating the brief"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val brief = (args["brief"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (brief.isEmpty()) return ToolOutput("The brief was empty; pass the whole brief.", isError = true, summary = "Brief: empty")
        return ToolOutput("Brief saved (${brief.length} characters). It stays in your instructions for this chat.", summary = "Updated the brief")
    }

    companion object {
        const val NAME = "update_brief"

        /** The latest brief saved on this branch, if any. */
        fun briefOf(path: List<Message>): String? = path.asReversed().asSequence()
            .filter { it.role == Role.Assistant }
            .flatMap { m ->
                val ok = m.parts.filterIsInstance<Part.ToolResult>().filter { !it.isError }.map { it.callId }.toSet()
                m.parts.filterIsInstance<Part.ToolCall>().filter { it.name == NAME && it.id in ok }.asReversed().asSequence()
            }
            .firstNotNullOfOrNull { briefArg(it) }

        fun briefArg(call: Part.ToolCall): String? = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(call.arguments).jsonObject["brief"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }
}
