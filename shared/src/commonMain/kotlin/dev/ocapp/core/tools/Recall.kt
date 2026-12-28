package dev.ocapp.core.tools

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Reads this chat's own saved history: pages fetched in earlier answers (by URL) or a word
 * search over everything said and read. Old research is trimmed from what the model sees
 * (see HistoryView); this gets the exact saved text back without downloading it again, and
 * works offline. Idea from VCC: the compacted view keeps pointers back to the full log.
 *
 * [history] is the full, untrimmed branch (root → current question), read when the tool runs.
 */
class RecallTool(private val history: suspend () -> List<Message>) : Tool {
    override val name = "recall"
    // Reading the chat's own material is free: a long file can take dozens of slices.
    override val budgeted: Boolean get() = false

    /** Character ranges of each attached file the model has had in front of it during this answer. */
    private val seen = HashMap<String, MutableList<IntRange>>()
    private var seededInline = false
    override val description =
        "Read this chat's saved history instead of the web. Pass file to read the full text of a file the user attached " +
            "(older attachments appear to you only by name), url to get the full saved text of a page read in an earlier " +
            "answer (earlier pages appear trimmed to you), or query to search everything said and read in this chat. " +
            "Long texts come in slices; continue with offset. Free and instant; use it before web_fetch for anything already here."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("file") { put("type", "string"); put("description", "Name of a file attached in this chat, e.g. notes.md") }
            putJsonObject("url") { put("type", "string"); put("description", "URL of a page read earlier in this chat") }
            putJsonObject("query") { put("type", "string"); put("description", "Words to find in earlier questions, answers and pages") }
            putJsonObject("offset") {
                put("type", "integer"); put("minimum", 0)
                put("description", "Character offset when reading a long file or saved page (default 0)")
            }
        }
        putJsonArray("required") {}
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject): String =
        (args.str("file") ?: args.str("url"))?.let { "Recalling: $it" } ?: "Recalling: ${args.str("query").orEmpty()}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val file = args.str("file")?.trim()?.takeIf { it.isNotEmpty() }
        val url = args.str("url")?.trim()?.takeIf { it.isNotEmpty() }
        val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
        val offset = (args["offset"] as? JsonPrimitive)?.intOrNull ?: 0
        val msgs = history()
        return when {
            file != null -> byFile(msgs, file, offset)
            // A file name passed as url (models do this): read the file.
            url != null && findFile(msgs, url) != null -> byFile(msgs, url, offset)
            url != null -> byUrl(msgs, url, offset)
            query != null -> search(msgs, query)
            else -> ToolOutput("Pass url or query.", isError = true, summary = "Recall: nothing asked")
        }
    }

    private fun byUrl(msgs: List<Message>, url: String, offset: Int): ToolOutput {
        val want = normalize(url)
        // Every saved web_fetch of this URL, in reading order (slices by their offset).
        val slices = msgs.filter { it.role == Role.Assistant }.flatMap { m ->
            val results = m.parts.filterIsInstance<Part.ToolResult>().associateBy { it.callId }
            m.parts.filterIsInstance<Part.ToolCall>()
                .filter { it.name == "web_fetch" && normalize(argUrl(it) ?: "") == want }
                .mapNotNull { c -> results[c.id]?.takeIf { !it.isError && !it.output.startsWith("[Trimmed") }?.let { argOffset(c) to it.output } }
        }.distinctBy { it.first }.sortedBy { it.first }
        if (slices.isEmpty()) return ToolOutput(
            "Not in this chat's saved history: $url. Use web_fetch to read it.", summary = "Recall: not saved ($url)",
        )
        val text = slices.joinToString("\n\n") { it.second }
        val end = (offset + SLICE).coerceAtMost(text.length)
        val body = buildString {
            append("Saved copy of $url (read earlier in this chat):\n\n")
            append(text.substring(offset.coerceIn(0, text.length), end))
            if (end < text.length) append("\n\n[More saved text: call recall with url and offset=$end.]")
            val from = offset.coerceIn(0, text.length)
            val seen = end - from
            append("\n\n").append(
                dev.ocapp.core.memory.Coverage(seen, text.length, listOfNotNull(
                    "characters 0–$from".takeIf { from > 0 }, "characters $end–${text.length}".takeIf { end < text.length },
                )).line(if (end < text.length) "Read on with offset=$end." else "")
                    + " (This is only what was saved when the page was read; the page itself may be longer.)"
            )
        }
        return ToolOutput(body, summary = "Recalled: $url")
    }

    private fun attachedFiles(msgs: List<Message>): List<Part.File> =
        msgs.filter { it.role == Role.User }.flatMap { it.parts.filterIsInstance<Part.File>() }

    /** Exact name first, then ignoring case, then a name that contains it. */
    private fun findFile(msgs: List<Message>, name: String): Part.File? {
        val files = attachedFiles(msgs)
        val n = name.trim().substringAfterLast('/')
        return files.lastOrNull { it.name == n } ?: files.lastOrNull { it.name.equals(n, ignoreCase = true) }
            ?: files.lastOrNull { it.name.contains(n, ignoreCase = true) || n.contains(it.name, ignoreCase = true) }
    }

    /** Files attached in the questions still shown in full count as read up to the inline limit. */
    private fun seedInline(msgs: List<Message>) {
        if (seededInline) return
        seededInline = true
        msgs.filter { it.role == Role.User }.takeLast(dev.ocapp.core.agent.HistoryView.KEEP_ATTACHMENT_TURNS)
            .flatMap { it.parts.filterIsInstance<Part.File>() }
            .forEach { f -> mark(f.name, 0, minOf(f.text.length, dev.ocapp.core.llm.OpenAiMessages.INLINE_FILE_CHARS)) }
    }

    private fun mark(name: String, from: Int, to: Int) {
        if (to > from) seen.getOrPut(name) { ArrayList() } += from until to
    }

    /** "Read 45% of notes.md in this answer (0–40,000, 60,000–80,000). Unread: 40,000–60,000, 80,000–384,212." */
    private fun coverage(f: Part.File): String {
        val merged = merge(seen[f.name].orEmpty())
        val readChars = merged.sumOf { it.last - it.first + 1 }
        val pct = if (f.text.isEmpty()) 100 else (readChars * 100L / f.text.length).toInt()
        val unread = ArrayList<IntRange>()
        var at = 0
        for (r in merged) { if (r.first > at) unread += at until r.first; at = maxOf(at, r.last + 1) }
        if (at < f.text.length) unread += at until f.text.length
        fun fmt(rs: List<IntRange>) = rs.joinToString(", ") { "${it.first}–${it.last + 1}" }
        return if (unread.isEmpty()) "[Coverage: you have now read all of ${f.name} (100%).]"
        else "[Coverage: you have read $pct% of ${f.name} in this answer. Unread: ${fmt(unread)}. " +
            "Don't say you read it fully unless this reaches 100%.]"
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (r in ranges.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.last + 1) out[out.lastIndex] = last.first..maxOf(last.last, r.last) else out += r
        }
        return out
    }

    private fun byFile(msgs: List<Message>, name: String, offset: Int): ToolOutput {
        seedInline(msgs)
        val f = findFile(msgs, name) ?: return ToolOutput(
            "No attached file called $name. Files in this chat: " +
                attachedFiles(msgs).joinToString { it.name }.ifEmpty { "none" } + ".",
            isError = true, summary = "Recall: no file $name",
        )
        val text = f.text
        val from = offset.coerceIn(0, text.length)
        val end = (from + SLICE).coerceAtMost(text.length)
        val body = buildString {
            append("Attached file ${f.name}${if (f.kind.isNotBlank()) " (${f.kind})" else ""}: characters $from–$end of ${text.length}.\n\n")
            append(text.substring(from, end))
            if (end < text.length) append("\n\n[More: call recall with file=\"${f.name}\" and offset=$end.]")
            else if (f.truncated) append("\n\n[The app only kept this much of the file when it was attached.]")
            mark(f.name, from, end)
            append("\n").append(coverage(f))
        }
        return ToolOutput(body, summary = "Read file: ${f.name}${if (from > 0) " (from $from)" else ""}")
    }

    private fun search(msgs: List<Message>, query: String): ToolOutput {
        val terms = query.lowercase().split(Regex("\\s+")).filter { it.length > 1 }
        if (terms.isEmpty()) return ToolOutput("Query is too short.", isError = true, summary = "Recall: query too short")
        data class Hit(val where: String, val snippet: String, val score: Int)
        val hits = ArrayList<Hit>()
        var turn = 0
        for (m in msgs) {
            if (m.role == Role.User) turn++
            val calls = m.parts.filterIsInstance<Part.ToolCall>().associateBy { it.id }
            for (p in m.parts) {
                val (where, text) = when (p) {
                    is Part.Text -> (if (m.role == Role.User) "question $turn" else "answer $turn") to p.text
                    is Part.File -> "question $turn · file ${p.name}" to p.text
                    is Part.ToolResult -> if (p.output.startsWith("[Trimmed")) continue
                        else "answer $turn · ${p.summary.ifBlank { p.name }}${calls[p.callId]?.let(::argUrl)?.let { " ($it)" }.orEmpty()}" to p.output
                    else -> continue
                }
                val lower = text.lowercase()
                val score = terms.count { it in lower }
                if (score == 0) continue
                val at = terms.mapNotNull { t -> lower.indexOf(t).takeIf { it >= 0 } }.min()
                val from = (at - 200).coerceAtLeast(0)
                val to = (at + 400).coerceAtMost(text.length)
                hits += Hit(where, (if (from > 0) "…" else "") + text.substring(from, to).replace('\n', ' ') + (if (to < text.length) "…" else ""), score)
            }
        }
        if (hits.isEmpty()) return ToolOutput("Nothing in this chat matches \"$query\".", summary = "Recall: no match for $query")
        val top = hits.sortedByDescending { it.score }.take(MAX_HITS)
        return ToolOutput(
            buildString {
                append("Matches for \"$query\" in this chat (${hits.size} found, best ${top.size} shown):\n")
                top.forEach { append("\n[${it.where}]\n${it.snippet}\n") }
                append("\nFor a page's full saved text, call recall with its url; for an attached file, with file=<name>.")
            },
            summary = "Recalled: $query",
        )
    }

    companion object {
        /** Same slice size as a web_fetch page read, so long saved pages read the same way. */
        const val SLICE = 20_000
        const val MAX_HITS = 8

        fun normalize(url: String): String = url.trim().substringBefore('#')
            .removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/').lowercase()

        private fun argUrl(c: Part.ToolCall): String? =
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(c.arguments).jsonObject["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()

        private fun argOffset(c: Part.ToolCall): Int =
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(c.arguments).jsonObject["offset"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
