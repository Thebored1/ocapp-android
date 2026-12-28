package dev.ocapp.core.data

import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role

/** One chat that matches a search: its title and/or the first matching passages of its messages. */
data class ChatHit(
    val chat: Chat,
    val titleMatch: Boolean,
    /** Short passages around the matches, newest message first. */
    val snippets: List<String>,
    /** How many times the text occurs in the chat's messages. */
    val count: Int,
)

/** Search across every chat's title and the text of its prompts and answers. */
object ChatSearch {
    const val MIN = 2

    /** What a message shows the reader: a prompt's text, or an answer's final text (after its research). */
    fun visibleText(m: Message): String {
        if (m.deletedAt != null) return ""
        if (m.role == Role.User) return m.text
        if (m.role != Role.Assistant) return ""
        return dev.ocapp.core.model.AnswerParts.answer(m.parts)
    }

    /** Chats matching [query], title matches first, then most recently updated, each with up to two passages. */
    fun search(chats: List<Chat>, messagesOf: (Chat) -> List<Message>, query: String, limit: Int = 60): List<ChatHit> {
        val q = query.trim()
        if (q.length < MIN) return emptyList()
        val hits = chats.filter { it.deletedAt == null }.mapNotNull { chat ->
            val titleMatch = chat.title.contains(q, ignoreCase = true)
            var count = 0
            val snippets = ArrayList<String>()
            messagesOf(chat).sortedByDescending { it.createdAt }.forEach { m ->
                val text = visibleText(m)
                var at = text.indexOf(q, ignoreCase = true)
                while (at >= 0) {
                    if (snippets.size < 2) snippets += snippet(text, at, q.length)
                    count++
                    at = text.indexOf(q, at + q.length, ignoreCase = true)
                }
            }
            if (!titleMatch && count == 0) null else ChatHit(chat, titleMatch, snippets, count)
        }
        return hits.sortedWith(compareByDescending<ChatHit> { it.titleMatch }.thenByDescending { it.chat.updatedAt }).take(limit)
    }

    /** About 40 characters either side of the match, on one line, cut at word boundaries. */
    fun snippet(text: String, at: Int, len: Int, around: Int = 40): String {
        var start = (at - around).coerceAtLeast(0)
        var end = (at + len + around).coerceAtMost(text.length)
        if (start > 0) text.indexOf(' ', start).takeIf { it in start until at }?.let { start = it + 1 }
        if (end < text.length) text.lastIndexOf(' ', end).takeIf { it > at + len }?.let { end = it }
        val body = text.substring(start, end).replace(MD, "").replace(Regex("\\s+"), " ").trim()
        return (if (start > 0) "…" else "") + body + (if (end < text.length) "…" else "")
    }

    private val MD = Regex("[*_`#>|]+")
}
