package dev.ocapp.core.memory

import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.data.ChatRepository
import dev.ocapp.core.data.ChatSearch
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tree.MessageTree
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Looking through the user's earlier chats: when memory is missing something, the models check
 * the chats themselves. Chats marked "Don't record memory" are left out.
 */
object ChatTools {
    const val SEARCH = "chat_search"
    const val READ = "chat_read"
    val NAMES = setOf(SEARCH, READ)

    fun all(chats: ChatRepository, exclude: () -> String? = { null }): List<Tool> = listOf(Search(chats, exclude), Read(chats, exclude))

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()

    private suspend fun path(chats: ChatRepository, chat: Chat): List<Message> = MessageTree(chats.messages(chat.id)).let { t ->
        t.pathTo(chat.activeLeafId?.takeIf { t[it] != null } ?: t.newestLeaf()?.id)
    }

    /** Chats the models may look into: not deleted, not marked "Don't record memory", not [exclude]. */
    private suspend fun visible(chats: ChatRepository, exclude: String?): List<Pair<Chat, List<Message>>> =
        chats.chats().filter { it.deletedAt == null && it.id != exclude }
            .map { it to path(chats, it) }
            .filter { (_, p) -> !Conversation.memoryOffIn(p) }

    class Search(private val chats: ChatRepository, private val exclude: () -> String?) : Tool {
        override val name = SEARCH
        override val budgeted get() = false
        override val description =
            "Search the user's earlier chats (titles, questions and answers) for words or a name. Use it when memory " +
                "doesn't cover something the user refers to, or to check what was said before. Then read a chat with $READ."
        override val parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { putJsonObject("query") { put("type", "string"); put("description", "Words to find, e.g. \"calibration\" or \"Mercury pricing\"") } }
            putJsonArray("required") { add(JsonPrimitive("query")) }
            put("additionalProperties", false)
        }
        override fun activityLabel(args: JsonObject) = "Searching past chats: ${args.str("query").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val q = args.str("query").orEmpty()
            val all = visible(chats, exclude())
            val byId = all.associate { (c, p) -> c.id to p }
            val every = ChatSearch.search(all.map { it.first }, { byId[it.id].orEmpty() }, q, limit = Int.MAX_VALUE)
            val hits = every.take(8)
            if (hits.isEmpty()) return ToolOutput(
                "No earlier chat mentions \"$q\" (searched ${all.size} chats). Coverage: 0% — nothing found, so nothing about it is known from past chats; don't claim otherwise.",
                summary = "Past chats: nothing for \"$q\"")
            val text = hits.joinToString("\n\n") { h ->
                "- \"${h.chat.title.ifBlank { "Untitled" }}\" (${MemoryPrompt.day(h.chat.updatedAt)}, ${h.count} match${if (h.count == 1) "" else "es"})" +
                    h.snippets.joinToString("") { "\n  > $it" }
            }
            val more = if (every.size > hits.size) " Showing the ${hits.size} best of ${every.size} matching chats; search more precisely to see others." else ""
            return ToolOutput("$text\n\nThese are passages, not whole chats.$more Read one with $READ and its title before relying on it.",
                summary = "Searched past chats: $q (${every.size})")
        }
    }

    class Read(private val chats: ChatRepository, private val exclude: () -> String?) : Tool {
        override val name = READ
        override val budgeted get() = false
        override val description =
            "Read an earlier chat: its questions and final answers (research steps left out), oldest first. " +
                "Long chats come in pages; pass offset to continue."
        override val parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string"); put("description", "The chat's title, as $SEARCH showed it") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("description", "Character offset for long chats (default 0)") }
            }
            putJsonArray("required") { add(JsonPrimitive("title")) }
            put("additionalProperties", false)
        }
        override fun activityLabel(args: JsonObject) = "Reading past chat: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty().trim('"')
            val offset = (args["offset"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
            val all = visible(chats, exclude())
            val found = all.firstOrNull { it.first.title.equals(title, ignoreCase = true) }
                ?: all.firstOrNull { it.first.title.contains(title, ignoreCase = true) }
                ?: return ToolOutput("No chat called \"$title\". Find it with $SEARCH first.", isError = true, summary = "Past chats: no \"$title\"")
            val (chat, path) = found
            val full = transcript(path)
            val from = offset.coerceAtMost(full.length)
            val page = full.substring(from, (from + PAGE).coerceAtMost(full.length))
            val end = from + page.length
            val coverage = when {
                full.isEmpty() -> Coverage(0, 0, emptyList())
                from == 0 && end == full.length -> Coverage(full.length, full.length, emptyList())
                else -> Coverage(page.length, full.length, listOfNotNull(
                    "characters 0–$from".takeIf { from > 0 },
                    "characters $end–${full.length}".takeIf { end < full.length },
                ))
            }
            return ToolOutput(
                "# ${chat.title} (${MemoryPrompt.day(chat.createdAt)} – ${MemoryPrompt.day(chat.updatedAt)}): characters $from–$end of ${full.length}\n\n$page\n\n" +
                    coverage.line(if (end < full.length) "Read on with offset $end." else "Earlier parts: offset 0."),
                summary = "Read past chat: ${chat.title} (${coverage.percent}%)",
            )
        }
    }

    private const val PAGE = 16_000

    /** Questions and final answers, oldest first. */
    fun transcript(path: List<Message>): String = path.mapNotNull { m ->
        when {
            m.role == Role.User -> "## Question\n" + m.text.trim()
            m.role == Role.Assistant && m.status == MessageStatus.Complete -> "## Answer\n" + ChatSearch.visibleText(m).trim()
            else -> null
        }
    }.joinToString("\n\n")
}
