package dev.ocapp.core.tools.actions

import dev.ocapp.core.model.Part
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** A file the model handed to the user: shown as a card under the answer that opens or downloads it. */
data class SharedFile(val path: String, val name: String, val mime: String, val size: Long) {
    companion object {
        /**
         * The files shared in an answer, from its successful share_file calls. The result's first
         * line is "path\tmime\tsize\tname", so cards survive sync without a new part type.
         */
        fun from(parts: List<Part>): List<SharedFile> {
            val results = parts.filterIsInstance<Part.ToolResult>().associateBy { it.callId }
            return parts.filterIsInstance<Part.ToolCall>().filter { it.name == ShareFileTool.NAME }.mapNotNull { c ->
                val r = results[c.id]?.takeIf { !it.isError } ?: return@mapNotNull null
                val f = r.output.lineSequence().firstOrNull()?.split('\t') ?: return@mapNotNull null
                if (f.size < 4) null else SharedFile(f[0], f[3], f[1], f[2].toLongOrNull() ?: 0)
            }.distinctBy { it.path }
        }
    }
}

const val MAX_SHARE_BYTES = 50L shl 20

/** Reads a whole file off the phone in slices (they fit in one relay message), reporting 0..1 progress. */
@OptIn(ExperimentalEncodingApi::class)
suspend fun ActionConnection.fetchBytes(path: String, onProgress: (Float) -> Unit = {}): ByteArray {
    val out = ArrayList<ByteArray>()
    var offset = 0L
    var size: Long
    do {
        val d = try { call("read_bytes", buildJsonObject { put("path", path); put("offset", offset); put("length", 512 shl 10) }, 60_000) }
        catch (e: BridgeException) {
            if (e.code == "unknown_op") throw BridgeException(e.code, "The phone's bridge is out of date; it updates itself when it next starts. Force-stop Termux, wait a few seconds and try again.")
            throw e
        }
        size = d.long("size") ?: 0
        if (size > MAX_SHARE_BYTES) throw BridgeException("too_big", "File is over 50 MB")
        val chunk = Base64.decode(d.str("data").orEmpty())
        out += chunk
        offset += chunk.size
        onProgress(if (size == 0L) 1f else offset.toFloat() / size)
    } while (chunk.isNotEmpty() && offset < size)
    val all = ByteArray(offset.toInt())
    var at = 0
    out.forEach { it.copyInto(all, at); at += it.size }
    return all
}

class ShareFileTool(private val conn: ActionConnection) : Tool {
    override val name = NAME
    override val budgeted: Boolean get() = false
    override val description =
        "Hand a file on the phone to the user: it appears as a card under your answer that they can open, share or download " +
            "(on the website too). Use it for every file they asked you to make (PDF, Word, spreadsheet, image, zip…) once it's finished. " +
            "Max 50 MB."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("path") { put("type", "string"); put("description", "The file, e.g. ~/storage/downloads/report.pdf") }
            putJsonObject("name") { put("type", "string"); put("description", "Name to show and save it as (default: the file's name)") }
        }
        putJsonArray("required") { add(JsonPrimitive("path")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject) = "Sharing: ${args.str("path")}"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val path = args.str("path").orEmpty()
        val label = "Shared: ${path.substringAfterLast('/')}"
        ActionGuard.checkPath(path)?.let { return ToolOutput(it, isError = true, summary = "$label (blocked)") }
        return try {
            val d = conn.call("stat", buildJsonObject { put("path", path) })
            if (d["dir"]?.let { (it as? JsonPrimitive)?.content } == "true")
                return ToolOutput("$path is a folder. Zip it first (zip -r out.zip folder) and share the zip.", isError = true, summary = "$label (failed)")
            val size = d.long("size") ?: 0
            if (size > MAX_SHARE_BYTES) return ToolOutput("The file is ${size shr 20} MB; the limit is 50 MB.", isError = true, summary = "$label (failed)")
            val full = d.str("real") ?: d.str("path") ?: path
            val name = args.str("name")?.takeIf { it.isNotBlank() }?.replace('/', '_')?.replace('\t', ' ') ?: full.substringAfterLast('/')
            val mime = d.str("mime")?.takeIf { it != "application/octet-stream" } ?: mimeOf(name)
            ToolOutput("$full\t$mime\t$size\t$name\nThe user now sees a card for $name they can open or download. Don't paste its contents or path in the answer.",
                summary = "Shared: $name")
        } catch (e: BridgeException) {
            ToolOutput(e.message ?: e.code, isError = true, summary = "$label (failed)")
        }
    }

    companion object { const val NAME = "share_file" }
}

private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "pdf" -> "application/pdf"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "csv" -> "text/csv"; "txt", "log" -> "text/plain"; "md" -> "text/markdown"; "html", "htm" -> "text/html"
    "json" -> "application/json"; "zip" -> "application/zip"
    "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; "gif" -> "image/gif"; "svg" -> "image/svg+xml"
    "mp3" -> "audio/mpeg"; "mp4" -> "video/mp4"
    else -> "application/octet-stream"
}
