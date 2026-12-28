package dev.ocapp.core.memory

import dev.ocapp.core.model.Part
import dev.ocapp.core.model.newId
import dev.ocapp.core.model.nowMillis

/**
 * Every file and photo the user attaches is kept in memory whole, as a [Memory.Kind.File] entry:
 * a document's full text in the body, a photo in the photo store with a reference in the body.
 * The memory pass then files it in a group; the models read it with memory_read whenever it
 * matters, instead of a summary standing in for it.
 */
object MemoryFiles {
    /** Excerpts picked from the chat itself ("Add to context") aren't files. */
    private const val EXCERPT_KIND = "selected from this chat"

    /** Keeps [parts]' files and photos; returns the titles of the entries made or reused. */
    suspend fun keep(repo: MemoryRepository, photos: PhotoStore?, parts: List<Part>, chatTitle: String, now: Long = nowMillis()): List<String> {
        val existing = repo.memories().filter { it.kind == Memory.Kind.File }
        val kept = ArrayList<String>()
        val day = kotlin.time.Instant.fromEpochMilliseconds(now).toString().take(10)
        val from = chatTitle.ifBlank { "a chat" }
        for (p in parts) {
            when {
                p is Part.File && p.kind != EXCERPT_KIND -> {
                    // The same file again: keep the one entry.
                    existing.firstOrNull { it.body == p.text }?.let { kept += it.title; continue }
                    val title = unique(p.name.ifBlank { "file" }, existing.map { it.title } + kept)
                    val m = Memory(kind = Memory.Kind.File, title = title,
                        summary = listOf(p.kind.ifBlank { p.mime }, size(p.size), "attached in \"$from\" on $day" + if (p.truncated) " (cut at the text limit)" else "")
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        body = p.text, createdAt = now, updatedAt = now)
                    repo.upsertMemory(m); kept += title
                }
                p is Part.Image && photos != null -> {
                    val id = newId()
                    if (runCatching { photos.put(id, p.data) }.isFailure) continue
                    val title = unique(p.name.ifBlank { "photo" }, existing.map { it.title } + kept)
                    val m = Memory(kind = Memory.Kind.File, title = title,
                        summary = "photo${if (p.width > 0) " ${p.width}×${p.height}" else ""} · attached in \"$from\" on $day",
                        body = Photos.ref(id, title), createdAt = now, updatedAt = now)
                    repo.upsertMemory(m); kept += title
                }
            }
        }
        return kept
    }

    private fun unique(name: String, taken: List<String>): String {
        if (taken.none { it.equals(name, true) }) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var n = 2
        while (true) {
            val t = name.substring(0, dot) + " ($n)" + name.substring(dot)
            if (taken.none { it.equals(t, true) }) return t
            n++
        }
    }

    private fun size(b: Long) = when { b <= 0 -> ""; b < 1024 -> "$b B"; b < 1 shl 20 -> "${(b + 512) / 1024} KB"; else -> "${b / (1 shl 20)} MB" }
}
