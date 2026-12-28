package dev.ocapp.core.llm

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Converts the active path into OpenAI chat-completions messages.
 *
 * An assistant [Message] holds a whole agent run, so it expands into
 * `assistant(tool_calls) → tool → tool → assistant(text)` and so on.
 * Reasoning is only sent back when [sendReasoning] is on (some models want it
 * between tool steps; others reject it). The probe decides the default.
 */
object OpenAiMessages {
    /** How much of an attached file is sent with the question; the rest is read with recall. */
    const val INLINE_FILE_CHARS = 40_000

    /**
     * [photo]: a memory photo's JPEG (base64) by id, when the model can see images; photos a tool
     * result names are then sent right after that step's results, as a user turn with the images.
     */
    fun build(systemPrompt: String?, path: List<Message>, sendReasoning: Boolean = false, photo: ((String) -> String?)? = null): JsonArray = buildJsonArray {
        if (!systemPrompt.isNullOrBlank()) add(msg("system", systemPrompt))
        for (m in path) {
            when (m.role) {
                Role.User -> add(userMessage(m))
                Role.Assistant, Role.Tool -> expandAssistant(m.parts, sendReasoning, photo).forEach { add(it) }
            }
        }
    }

    private fun expandAssistant(parts: List<Part>, sendReasoning: Boolean, photo: ((String) -> String?)? = null): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        val pendingPhotos = ArrayList<String>()
        // After all of a step's tool messages (they must follow its calls directly): the photos they named.
        fun flushPhotos() {
            val images = pendingPhotos.mapNotNull { id -> photo?.invoke(id) }
            pendingPhotos.clear()
            if (images.isEmpty()) return
            out += buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject { put("type", "text"); put("text", "[Photos from memory, as attached to the tool result above.]") })
                    images.forEach { data ->
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,$data") })
                        })
                    }
                })
            }
        }
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = ArrayList<Part.ToolCall>()

        fun flushAssistant() {
            if (text.isEmpty() && calls.isEmpty()) {
                reasoning.clear(); return
            }
            out += buildJsonObject {
                put("role", "assistant")
                if (text.isEmpty()) put("content", JsonNull) else put("content", text.toString())
                if (sendReasoning && reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
                if (calls.isNotEmpty()) put("tool_calls", buildJsonArray {
                    calls.forEach { c ->
                        add(buildJsonObject {
                            put("id", c.id)
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", c.name)
                                put("arguments", c.arguments)
                            })
                        })
                    }
                })
            }
            text.clear(); reasoning.clear(); calls.clear()
        }

        for (p in parts) {
            if (p !is Part.ToolResult && pendingPhotos.isNotEmpty()) flushPhotos()
            when (p) {
                is Part.Text -> {
                    // Text after tool results starts a new assistant turn.
                    if (calls.isNotEmpty()) flushAssistant()
                    text.append(p.text)
                }
                is Part.Reasoning -> reasoning.append(p.text)
                is Part.ToolCall -> calls += p
                is Part.ToolResult -> {
                    flushAssistant()
                    out += buildJsonObject {
                        put("role", "tool")
                        put("tool_call_id", p.callId)
                        put("content", p.output)
                    }
                    if (photo != null) pendingPhotos += p.photos
                }
                is Part.Source, is Part.Error, is Part.Compaction, is Part.Image, is Part.File, is Part.RunSettings, is Part.SentAt -> Unit
            }
        }
        flushPhotos()
        flushAssistant()
        return dropUnansweredCalls(out)
    }

    /**
     * An interrupted run can end with tool calls that never got results; APIs reject
     * that, so strip calls without a matching tool message.
     */
    private fun dropUnansweredCalls(msgs: List<JsonObject>): List<JsonObject> {
        val answered = msgs.filter { it["role"]?.toString() == "\"tool\"" }
            .mapNotNull { it["tool_call_id"]?.toString()?.trim('"') }.toSet()
        return msgs.mapNotNull { m ->
            val calls = m["tool_calls"] as? JsonArray ?: return@mapNotNull m
            val kept = calls.filter { (it as JsonObject)["id"].toString().trim('"') in answered }
            when {
                kept.size == calls.size -> m
                kept.isEmpty() && (m["content"] == null || m["content"] is JsonNull) -> null
                else -> JsonObject(m.toMutableMap().apply {
                    if (kept.isEmpty()) remove("tool_calls") else put("tool_calls", JsonArray(kept))
                })
            }
        }
    }

    /**
     * A user turn. Attached files become labelled text before the question; photos become
     * `image_url` content parts (data URLs), the OpenAI-compatible way to send images.
     */
    private fun userMessage(m: Message): JsonObject {
        val files = m.parts.filterIsInstance<Part.File>()
        val images = m.parts.filterIsInstance<Part.Image>()
        val sentAt = m.parts.filterIsInstance<Part.SentAt>().firstOrNull()?.label
        val text = buildString {
            sentAt?.let { append("[Sent ").append(it).append("]\n\n") }
            files.forEach { f ->
                append("<attached_file name=\"").append(f.name).append("\"")
                if (f.kind.isNotBlank()) append(" kind=\"").append(f.kind).append("\"")
                append(">\n").append(f.text.take(INLINE_FILE_CHARS))
                if (f.text.length > INLINE_FILE_CHARS) append(
                    "\n[… only the first ${INLINE_FILE_CHARS} of ${f.text.length} characters are shown here. " +
                        "Read the rest with recall file=\"${f.name}\" offset=${INLINE_FILE_CHARS} (and onward); " +
                        "to read it fully, read every slice.]"
                )
                if (f.truncated) append("\n[… the file itself was cut when attached: it is longer than the app keeps]")
                append("\n</attached_file>\n\n")
            }
            append(m.text)
        }.ifBlank { if (images.isNotEmpty()) "(see the attached image${if (images.size > 1) "s" else ""})" else "" }
        if (images.isEmpty()) return msg("user", text)
        return buildJsonObject {
            put("role", "user")
            put("content", buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", text) })
                images.forEach { img ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject { put("url", "data:${img.mime};base64,${img.data}") })
                    })
                }
            })
        }
    }

    private fun msg(role: String, content: String) = buildJsonObject {
        put("role", role)
        put("content", content)
    }
}
