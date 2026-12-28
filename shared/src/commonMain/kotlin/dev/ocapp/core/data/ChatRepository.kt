package dev.ocapp.core.data

import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Storage for chats and messages. The in-memory version backs the CLI and tests;
 * the Android app gets a SQLDelight implementation in M2.
 */
interface ChatRepository {
    suspend fun chats(): List<Chat>
    suspend fun chat(id: String): Chat?
    suspend fun upsertChat(chat: Chat)
    suspend fun messages(chatId: String): List<Message>
    suspend fun message(id: String): Message?
    suspend fun upsertMessage(message: Message)
    /** Deleted chats (most recently deleted first), for the Deleted screen. */
    suspend fun deletedChats(): List<Chat> = chats().filter { it.deletedAt != null }.sortedByDescending { it.deletedAt }

    /** Usage of every answer since [since] (epoch ms), deleted chats included: the money was still spent. */
    suspend fun usageSince(since: Long): List<UsageRecord>

    /** Chats whose title or messages contain [query] (see [ChatSearch]). */
    suspend fun search(query: String): List<ChatHit> {
        val chats = chats()
        val messages = chats.associate { it.id to messages(it.id) }
        return ChatSearch.search(chats, { messages[it.id].orEmpty() }, query)
    }
}

/** One answer's model and usage, for the usage report. */
data class UsageRecord(val modelId: String?, val usage: dev.ocapp.core.model.Usage, val createdAt: Long)

/**
 * A message's usage as report rows: the answer's own model first, then every model that did
 * sub-agent or helper work for it, so the report bills each model at its own price.
 */
fun usageRecords(modelId: String?, usage: dev.ocapp.core.model.Usage, createdAt: Long): List<UsageRecord> = buildList {
    add(UsageRecord(modelId, usage.own, createdAt))
    usage.sub.forEach { (model, u) -> add(UsageRecord(model, u.own, createdAt)) }
}

class InMemoryChatRepository : ChatRepository {
    private val lock = Mutex()
    private val chats = LinkedHashMap<String, Chat>()
    private val messages = LinkedHashMap<String, Message>()

    override suspend fun chats() = lock.withLock { chats.values.filter { it.deletedAt == null } }
    override suspend fun chat(id: String) = lock.withLock { chats[id] }
    override suspend fun upsertChat(chat: Chat) = lock.withLock { chats[chat.id] = chat }
    override suspend fun messages(chatId: String) = lock.withLock { messages.values.filter { it.chatId == chatId } }
    override suspend fun message(id: String) = lock.withLock { messages[id] }
    override suspend fun upsertMessage(message: Message) = lock.withLock { messages[message.id] = message }
    override suspend fun usageSince(since: Long) = lock.withLock {
        messages.values.filter { it.createdAt >= since }
            .flatMap { m -> m.usage?.let { usageRecords(m.modelId, it, m.createdAt) }.orEmpty() }
    }
}
