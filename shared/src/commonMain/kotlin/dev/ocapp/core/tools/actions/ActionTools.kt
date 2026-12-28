package dev.ocapp.core.tools.actions

import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.ToolProgress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.coroutines.coroutineContext

/**
 * Tools that act on the phone through the Termux bridge: run commands, read, write and edit files,
 * find files and search inside them, keep a todo list. All are allowed without asking except the
 * [ActionGuard] denylist; refusals and a missing bridge come back as ordinary error results.
 */
object ActionTools {
    /** In this order, after every other tool, so the cached tool list before them stays identical. */
    fun all(conn: ActionConnection, redactor: Redactor, history: suspend () -> List<Message> = { emptyList() }): List<Tool> = listOf(
        BashTool(conn, redactor), ReadFileTool(conn, redactor), WriteFileTool(conn), EditFileTool(conn),
        GlobTool(conn), GrepTool(conn, redactor), TodoTool(), ShareFileTool(conn),
    )

    const val MAX_OUTPUT = 30_000
    val NAMES = setOf("bash", "read_file", "write_file", "edit_file", "glob", "grep", "todo", "share_file")
}

private fun schema(required: List<String>, props: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties", props)
    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    put("additionalProperties", false)
}

private fun JsonObjectBuilder.prop(name: String, type: String, description: String, extra: JsonObjectBuilder.() -> Unit = {}) =
    putJsonObject(name) { put("type", type); put("description", description); extra() }

/** Runs [block] against the bridge, turning refusals and a missing connection into error results. */
private suspend fun guarded(label: String, block: suspend () -> ToolOutput): ToolOutput = try {
    block()
} catch (e: BridgeException) {
    ToolOutput(e.message ?: e.code, isError = true, summary = "$label (failed)")
}

private fun refuse(reason: String, label: String) = ToolOutput(reason, isError = true, summary = "$label (blocked)")

private fun short(s: String, max: Int = 60) = s.replace('\n', ' ').let { if (it.length > max) it.take(max - 1) + "…" else it }

class BashTool(private val conn: ActionConnection, private val redactor: Redactor) : Tool {
    override val name = "bash"
    override val description =
        "Run a command in Termux on the user's phone (Linux userland: python, git, curl, coreutils; pkg install adds more). " +
            "Pass argv as a list (no shell). For pipes, redirects, globbing or several commands, use [\"bash\",\"-c\",\"…\"]. " +
            "Relative paths start in the working directory. Use a session name to keep cwd and variables between calls. " +
            "Output over 30,000 characters is cut; the full text is saved to a file you can read_file with an offset."
    override val parameters = schema(listOf("argv")) {
        prop("argv", "array", "Program and arguments, e.g. [\"python\",\"calc.py\"] or [\"bash\",\"-c\",\"ls | wc -l\"]") {
            putJsonObject("items") { put("type", "string") }
        }
        prop("cwd", "string", "Directory to run in (default: the working directory)")
        prop("timeout_ms", "integer", "Stop after this long (default 60000, max 600000)") { put("minimum", 1000); put("maximum", 600_000) }
        prop("session", "string", "Name of a persistent shell to run in (keeps cwd and variables)")
        prop("stdin", "string", "Text to feed to the command's standard input")
    }
    override val timeoutMs: Long get() = 610_000

    private fun argv(args: JsonObject) = (args["argv"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    override fun activityLabel(args: JsonObject) = "Running: ${short(display(argv(args)))}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val argv = argv(args)
        val label = "Ran: ${short(display(argv))}"
        ActionGuard.checkCommand(argv)?.let { return refuse(it, label) }
        args.str("cwd")?.let { c -> ActionGuard.checkPath(c)?.let { return refuse(it, label) } }
        val timeout = (args.long("timeout_ms") ?: 60_000L).coerceIn(1_000L, 600_000L)
        val progress = coroutineContext[ToolProgress]
        return guarded(label) {
            var lastLine = ""
            val data = conn.call("exec", buildJsonObject {
                put("argv", JsonArray(argv.map { JsonPrimitive(it) }))
                args.str("cwd")?.let { put("cwd", it) }
                args.str("session")?.let { put("session", it) }
                args.str("stdin")?.let { put("stdin", it) }
                put("timeout_ms", timeout)
                put("max_chars", ActionTools.MAX_OUTPUT)
            }, timeout) { event, frame ->
                if (event == "stdout" || event == "stderr") {
                    val line = frame["data"].asStr().orEmpty().lines().lastOrNull { it.isNotBlank() }
                    if (line != null && line != lastLine) { lastLine = line; progress?.report("Running: ${short(display(argv), 30)} · ${short(line, 50)}") }
                }
            }
            val code = data.long("code")
            val out = redactor.scrub(data.str("stdout").orEmpty())
            val err = redactor.scrub(data.str("stderr").orEmpty())
            val text = buildString {
                append(if (data.bool("timed_out") == true) "Timed out and stopped" else "Exit code ${code ?: "?"}")
                data.str("session")?.let { append(" · session $it") }
                append('\n')
                if (out.isNotEmpty()) append("stdout:\n").append(out.trimEnd()).append('\n')
                if (err.isNotEmpty()) append("stderr:\n").append(err.trimEnd()).append('\n')
                if (out.isEmpty() && err.isEmpty()) append("(no output)\n")
                if (data.bool("truncated") == true) append("[Output cut. Full output: ${data.str("out_file")}. Read it with read_file and an offset.]\n")
            }
            ToolOutput(text.trimEnd(), isError = code != 0L, summary = label)
        }
    }

    companion object {
        /** argv as a person would type it; for bash -c, just the script. */
        fun display(argv: List<String>): String =
            if (argv.size == 3 && argv[0].substringAfterLast('/') in setOf("bash", "sh") && argv[1] == "-c") argv[2]
            else argv.joinToString(" ") { if (it.isEmpty() || it.any { c -> c.isWhitespace() || c in "\"'$&|;<>*?" }) "'" + it.replace("'", "'\\''") + "'" else it }
    }
}

class ReadFileTool(private val conn: ActionConnection, private val redactor: Redactor) : Tool {
    override val name = "read_file"
    override val budgeted: Boolean get() = false
    override val description =
        "Read a text file on the phone (relative paths start in the working directory). Long files come in slices of " +
            "about 30,000 characters; continue with the offset it gives. It reports how much of the file you've seen."
    override val parameters = schema(listOf("path")) {
        prop("path", "string", "File path, e.g. notes.md or ~/storage/downloads/report.csv")
        prop("offset", "integer", "Character offset to start from (default 0)") { put("minimum", 0) }
    }

    override fun activityLabel(args: JsonObject) = "Reading: ${args.str("path")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val path = args.str("path").orEmpty()
        val label = "Read: ${short(path)}"
        ActionGuard.checkPath(path)?.let { return refuse(it, label) }
        return guarded(label) {
            val data = conn.call("read", buildJsonObject {
                put("path", path); put("offset", args.long("offset") ?: 0L); put("max_chars", ActionTools.MAX_OUTPUT)
            })
            val total = data.long("total") ?: 0L
            val start = data.long("offset") ?: 0L
            val end = data.long("end") ?: total
            val coverage = when {
                total == 0L -> "The file is empty."
                start == 0L && end >= total -> "Coverage: the whole file (${fmt(total)} characters)."
                end >= total -> "Coverage: characters ${fmt(start)}–${fmt(end)} of ${fmt(total)} (the end)."
                else -> "Coverage: characters ${fmt(start)}–${fmt(end)} of ${fmt(total)}. Continue with offset=$end."
            }
            ToolOutput("${data.str("path") ?: path}\n$coverage\n\n${redactor.scrub(data.str("text").orEmpty())}", summary = label)
        }
    }
}

class WriteFileTool(private val conn: ActionConnection) : Tool {
    override val name = "write_file"
    override val description =
        "Write a text file on the phone: create a new file, overwrite one, or append. Parent folders are created. " +
            "Use it for scripts you then run with bash, and for results the user asked to save."
    override val parameters = schema(listOf("path", "content")) {
        prop("path", "string", "File path (relative paths go in the working directory)")
        prop("content", "string", "The full text to write")
        prop("mode", "string", "create (fails if it exists), overwrite (default) or append") {
            putJsonArray("enum") { listOf("create", "overwrite", "append").forEach { add(JsonPrimitive(it)) } }
        }
    }

    override fun activityLabel(args: JsonObject) = "Writing: ${args.str("path")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val path = args.str("path").orEmpty()
        val label = "Wrote: ${short(path)}"
        ActionGuard.checkPath(path)?.let { return refuse(it, label) }
        val content = args.str("content").orEmpty()
        return guarded(label) {
            val data = conn.call("write", buildJsonObject {
                put("path", path); put("content", content); put("mode", args.str("mode") ?: "overwrite")
            })
            ToolOutput("Wrote ${fmt(content.length.toLong())} characters to ${data.str("path") ?: path}.", summary = label)
        }
    }
}

class EditFileTool(private val conn: ActionConnection) : Tool {
    override val name = "edit_file"
    override val description =
        "Replace exact text in a file on the phone. old_string must match exactly once unless you give occurrences; " +
            "include enough surrounding lines to make it unique. Read the file first."
    override val parameters = schema(listOf("path", "old_string", "new_string")) {
        prop("path", "string", "File path")
        prop("old_string", "string", "Exact text to replace")
        prop("new_string", "string", "Replacement text")
        prop("occurrences", "integer", "How many matches to expect and replace (default 1)") { put("minimum", 1) }
    }

    override fun activityLabel(args: JsonObject) = "Editing: ${args.str("path")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val path = args.str("path").orEmpty()
        val label = "Edited: ${short(path)}"
        ActionGuard.checkPath(path)?.let { return refuse(it, label) }
        if (args.str("old_string").isNullOrEmpty()) return ToolOutput("old_string is empty", isError = true, summary = "$label (failed)")
        return guarded(label) {
            val data = conn.call("edit", buildJsonObject {
                put("path", path); put("old", args.str("old_string")); put("new", args.str("new_string").orEmpty())
                put("occurrences", args.long("occurrences") ?: 1L)
            })
            ToolOutput("Edited ${data.str("path") ?: path} (${data.long("replaced") ?: 1} replacement(s)).", summary = label)
        }
    }
}

class GlobTool(private val conn: ActionConnection) : Tool {
    override val name = "glob"
    override val budgeted: Boolean get() = false
    override val description = "Find files on the phone by name pattern, e.g. **/*.py or notes/*.md. Newest first."
    override val parameters = schema(listOf("pattern")) {
        prop("pattern", "string", "Glob pattern; ** matches any folders")
        prop("path", "string", "Folder to search in (default: the working directory)")
        prop("max_results", "integer", "Default 200") { put("minimum", 1); put("maximum", 2000) }
    }

    override fun activityLabel(args: JsonObject) = "Finding: ${args.str("pattern")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val label = "Found: ${short(args.str("pattern").orEmpty())}"
        args.str("path")?.let { p -> ActionGuard.checkPath(p)?.let { return refuse(it, label) } }
        return guarded(label) {
            val data = conn.call("glob", buildJsonObject {
                put("pattern", args.str("pattern")); args.str("path")?.let { put("path", it) }
                put("max", args.long("max_results") ?: 200L)
            })
            val paths = (data["paths"] as? JsonArray)?.mapNotNull { it.asStr() }.orEmpty()
            val more = data.long("more") ?: 0
            val text = if (paths.isEmpty()) "No files match." else paths.joinToString("\n") + if (more > 0) "\n… and $more more" else ""
            ToolOutput(text, summary = "$label (${paths.size + more})")
        }
    }
}

class GrepTool(private val conn: ActionConnection, private val redactor: Redactor) : Tool {
    override val name = "grep"
    override val budgeted: Boolean get() = false
    override val description =
        "Search inside text files on the phone. Literal text by default; set regex for a regular expression. " +
            "Returns path:line: text. Skips binary files, .git and node_modules."
    override val parameters = schema(listOf("pattern")) {
        prop("pattern", "string", "Text or regular expression to find")
        prop("regex", "boolean", "Treat pattern as a regular expression (default false)")
        prop("ignore_case", "boolean", "Case-insensitive (default false)")
        prop("path", "string", "File or folder to search (default: the working directory)")
        prop("glob", "string", "Only files matching this name pattern, e.g. *.kt")
        prop("max_results", "integer", "Default 200") { put("minimum", 1); put("maximum", 2000) }
        prop("offset", "integer", "Skip this many matches (paging)") { put("minimum", 0) }
    }

    override fun activityLabel(args: JsonObject) = "Searching files: ${args.str("pattern")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val label = "Searched files: ${short(args.str("pattern").orEmpty())}"
        args.str("path")?.let { p -> ActionGuard.checkPath(p)?.let { return refuse(it, label) } }
        return guarded(label) {
            val data = conn.call("grep", buildJsonObject {
                put("pattern", args.str("pattern")); put("regex", args.bool("regex") ?: false)
                put("ignore_case", args.bool("ignore_case") ?: false)
                args.str("path")?.let { put("path", it) }; args.str("glob")?.let { put("glob", it) }
                put("max", args.long("max_results") ?: 200L); put("offset", args.long("offset") ?: 0L)
            })
            val lines = (data["matches"] as? JsonArray)?.mapNotNull { it.asStr() }.orEmpty()
            val more = data.long("more") ?: 0
            val text = if (lines.isEmpty()) "No matches." else redactor.scrub(lines.joinToString("\n")) +
                if (more > 0) "\n… $more more matches; continue with offset=${(args.long("offset") ?: 0) + lines.size}" else ""
            ToolOutput(text, summary = "$label (${lines.size + more})")
        }
    }
}

/** The model's own checklist for a longer job; kept in the tool call, like the brief. */
class TodoTool : Tool {
    override val name = NAME
    override val budgeted: Boolean get() = false
    override val description =
        "Keep a checklist for a job with several steps. Pass the whole list each time; it replaces the previous one. " +
            "Mark one item in_progress at a time and completed as soon as it's done."
    override val parameters = schema(listOf("items")) {
        prop("items", "array", "The full list") {
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("text") { put("type", "string") }
                    putJsonObject("status") {
                        put("type", "string")
                        putJsonArray("enum") { listOf("pending", "in_progress", "completed").forEach { add(JsonPrimitive(it)) } }
                    }
                }
                putJsonArray("required") { add(JsonPrimitive("text")); add(JsonPrimitive("status")) }
            }
        }
    }

    override fun activityLabel(args: JsonObject) = "Updating the todo list"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val items = (args["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        if (items.isEmpty()) return ToolOutput("The list was empty.", isError = true, summary = "Todo: empty")
        val done = items.count { it.str("status") == "completed" }
        return ToolOutput("Todo list saved: $done of ${items.size} done.", summary = "Todo: $done/${items.size} done")
    }

    companion object {
        const val NAME = "todo"
    }
}

private fun fmt(n: Long): String = n.toString().reversed().chunked(3).joinToString(",").reversed()
