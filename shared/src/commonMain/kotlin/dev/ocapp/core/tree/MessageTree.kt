package dev.ocapp.core.tree

import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.newId
import dev.ocapp.core.model.nowMillis

/**
 * Read-only view over a chat's messages, which form a tree via [Message.parentId].
 * Deleted messages are ignored. Siblings are ordered oldest first.
 */
class MessageTree(messages: Collection<Message>) {
    private val byId: Map<String, Message> = messages.filter { it.deletedAt == null }.associateBy { it.id }
    private val children: Map<String?, List<Message>> =
        byId.values.groupBy { it.parentId }.mapValues { (_, v) -> v.sortedWith(ORDER) }

    operator fun get(id: String): Message? = byId[id]

    fun childrenOf(parentId: String?): List<Message> = children[parentId].orEmpty()

    /** Messages sharing this message's parent, including itself. */
    fun siblingsOf(id: String): List<Message> {
        val m = byId[id] ?: return emptyList()
        return childrenOf(m.parentId)
    }

    /** 1-based position among siblings and sibling count, for the `‹ n/m ›` control. */
    fun siblingPosition(id: String): Pair<Int, Int> {
        val s = siblingsOf(id)
        return (s.indexOfFirst { it.id == id } + 1) to s.size
    }

    /**
     * Root → leaf path ending at [leafId]. Empty if the leaf is unknown. A parent that never arrived
     * (an answer lost before it was saved or synced) doesn't cut the chat off there: the path carries
     * on from the newest earlier message, so the conversation before the gap still shows and still
     * reaches the model.
     */
    fun pathTo(leafId: String?): List<Message> {
        val out = ArrayList<Message>()
        var cur = leafId?.let { byId[it] }
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur.id)) {
            out += cur
            val pid = cur.parentId ?: break
            val at = cur.createdAt
            cur = byId[pid] ?: byId.values.filter { it.createdAt < at && it.id !in seen }.maxWithOrNull(ORDER)
        }
        return out.asReversed()
    }

    /** Newest leaf in the subtree rooted at [id] (the message itself if it has no children). */
    fun newestLeafUnder(id: String): Message? {
        val root = byId[id] ?: return null
        var best: Message? = null
        val stack = ArrayDeque(listOf(root))
        while (stack.isNotEmpty()) {
            val m = stack.removeLast()
            val kids = childrenOf(m.id)
            if (kids.isEmpty()) {
                if (best == null || ORDER.compare(m, best) > 0) best = m
            } else {
                stack.addAll(kids)
            }
        }
        return best
    }

    /** Newest leaf of the whole tree; used when a chat has no active leaf yet. */
    fun newestLeaf(): Message? = (childrenOf(null) + byId.values.filter { it.parentId != null && it.parentId !in byId })
        .mapNotNull { newestLeafUnder(it.id) }.maxWithOrNull(ORDER)

    companion object {
        val ORDER: Comparator<Message> = compareBy<Message>({ it.createdAt }, { it.id })
    }
}

/** Result of forking: a new chat plus copies of the path with fresh IDs. */
data class Fork(val chat: Chat, val messages: List<Message>)

/**
 * Copy the path root → [atMessageId] into a new, independent chat.
 * IDs are regenerated and parent links remapped; content and timestamps are kept.
 */
fun forkChat(source: Chat, tree: MessageTree, atMessageId: String, now: Long = nowMillis()): Fork {
    val path = tree.pathTo(atMessageId)
    require(path.isNotEmpty()) { "Unknown message $atMessageId" }
    val newChat = Chat(
        title = source.title.ifBlank { "Fork" },
        modelId = source.modelId,
        forkedFromChatId = source.id,
        forkedFromMessageId = atMessageId,
        createdAt = now,
        updatedAt = now,
    )
    val idMap = HashMap<String, String>()
    val copies = path.map { m ->
        val nid = newId().also { idMap[m.id] = it }
        m.copy(id = nid, chatId = newChat.id, parentId = m.parentId?.let { idMap[it] }, updatedAt = now)
    }
    return Fork(newChat.copy(activeLeafId = copies.last().id), copies)
}
