package dev.ocapp.core.data

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import app.cash.sqldelight.db.SqlDriver
import dev.ocapp.core.OcappJson
import dev.ocapp.core.db.OcappDatabase
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.Usage
import dev.ocapp.core.sync.SyncStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import dev.ocapp.core.db.Chat as ChatRow
import dev.ocapp.core.db.Message as MessageRow
import dev.ocapp.core.db.Memory as MemoryRow
import dev.ocapp.core.memory.Memory

/** SQLite-backed store (SQLDelight). Android uses AndroidSqliteDriver; tests use JDBC. */
class SqlChatRepository(
    driver: SqlDriver,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ObservableChatRepository, SyncStore, dev.ocapp.core.memory.MemoryRepository {
    private val q = OcappDatabase(driver).ocappQueries

    override suspend fun chats(): List<Chat> = withContext(io) { q.chats().executeAsList().map { it.toModel() } }
    override suspend fun chat(id: String): Chat? = withContext(io) { q.chatById(id).executeAsOneOrNull()?.toModel() }
    override suspend fun messages(chatId: String): List<Message> =
        withContext(io) { q.messagesForChat(chatId).executeAsList().map { it.toModel() } }
    override suspend fun message(id: String): Message? = withContext(io) { q.messageById(id).executeAsOneOrNull()?.toModel() }
    /** Only chats whose title matches or whose stored messages contain the text are decoded. */
    override suspend fun search(query: String): List<ChatHit> = withContext(io) {
        val needle = query.trim()
        if (needle.length < ChatSearch.MIN) return@withContext emptyList()
        val chats = q.chats().executeAsList().map { it.toModel() }
        // Text is stored JSON-encoded, so a query with characters JSON escapes can't be prefiltered.
        val candidates = if (needle.any { it == '"' || it == '\\' || it < ' ' }) chats.map { it.id }.toSet()
        else q.chatsWithText("%" + needle.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
            .executeAsList().toSet()
        val messages = chats.filter { it.id in candidates }
            .associate { c -> c.id to q.messagesForChat(c.id).executeAsList().map { it.toModel() } }
        ChatSearch.search(chats, { messages[it.id].orEmpty() }, needle)
    }

    override suspend fun usageSince(since: Long): List<dev.ocapp.core.data.UsageRecord> = withContext(io) {
        q.usageSince(since).executeAsList().flatMap { r ->
            val u = r.usage?.let { runCatching { OcappJson.decodeFromString<Usage>(it) }.getOrNull() }
                ?: return@flatMap emptyList()
            usageRecords(r.model_id, u, r.created_at)
        }
    }

    override suspend fun upsertChat(chat: Chat): Unit = withContext(io) {
        q.upsertChat(
            chat.id, chat.title, chat.modelId, if (chat.pinned) 1 else 0, chat.activeLeafId,
            chat.forkedFromChatId, chat.forkedFromMessageId, chat.createdAt, chat.updatedAt, chat.deletedAt,
        )
        Unit
    }

    override suspend fun upsertMessage(message: Message): Unit = withContext(io) {
        q.upsertMessage(
            message.id, message.chatId, message.parentId, message.role.wire, OcappJson.encodeToString(PARTS, message.parts),
            message.modelId, message.usage?.let { OcappJson.encodeToString(it) }, message.status.wire,
            message.createdAt, message.updatedAt, message.deletedAt,
        )
        Unit
    }

    override fun observeChats(): Flow<List<Chat>> =
        q.chats().asFlow().mapToList(io).map { rows -> rows.map { it.toModel() } }

    override fun observeChat(id: String): Flow<Chat?> =
        q.chatById(id).asFlow().mapToOneOrNull(io).map { it?.toModel() }

    override fun observeMessages(chatId: String): Flow<List<Message>> =
        q.messagesForChat(chatId).asFlow().mapToList(io).map { rows -> rows.map { it.toModel() } }

    /** Number of rows waiting to be pushed; sync watches this to run after local edits. */
    fun observeDirtyCount(): Flow<Long> = q.dirtyCount().asFlow().mapToOneOrNull(io).map { it ?: 0L }

    override suspend fun markStreamingInterrupted() = withContext(io) { q.markStreamingInterrupted(); Unit }

    // ---- SyncStore ----

    override suspend fun dirtyChats(): List<Chat> = withContext(io) { q.dirtyChats().executeAsList().map { it.toModel() } }
    override suspend fun dirtyMessages(): List<Message> = withContext(io) { q.dirtyMessages().executeAsList().map { it.toModel() } }
    override suspend fun markChatClean(id: String, updatedAt: Long): Unit = withContext(io) { q.markChatClean(id, updatedAt); Unit }
    override suspend fun markMessageClean(id: String, updatedAt: Long): Unit = withContext(io) { q.markMessageClean(id, updatedAt); Unit }

    override suspend fun applyRemoteChat(chat: Chat): Boolean = withContext(io) {
        q.transactionWithResult {
            val local = q.isChatDirty(chat.id).executeAsOneOrNull()
            if (!remoteWins(local?.dirty, local?.updated_at, chat.updatedAt)) return@transactionWithResult false
            q.upsertChatFromRemote(
                chat.id, chat.title, chat.modelId, if (chat.pinned) 1 else 0, chat.activeLeafId,
                chat.forkedFromChatId, chat.forkedFromMessageId, chat.createdAt, chat.updatedAt, chat.deletedAt,
            )
            true
        }
    }

    override suspend fun applyRemoteMessage(message: Message): Boolean = withContext(io) {
        q.transactionWithResult {
            val local = q.isMessageDirty(message.id).executeAsOneOrNull()
            if (!remoteWins(local?.dirty, local?.updated_at, message.updatedAt)) return@transactionWithResult false
            q.upsertMessageFromRemote(
                message.id, message.chatId, message.parentId, message.role.wire, OcappJson.encodeToString(PARTS, message.parts),
                message.modelId, message.usage?.let { OcappJson.encodeToString(it) }, message.status.wire,
                message.createdAt, message.updatedAt, message.deletedAt,
            )
            true
        }
    }

    // ---- memory ----
    override suspend fun memories(): List<Memory> = withContext(io) { q.memories().executeAsList().map { it.toModel() } }
    override fun observeMemories(): Flow<List<Memory>> = q.memories().asFlow().mapToList(io).map { rows -> rows.map { it.toModel() } }
    override suspend fun memory(id: String): Memory? = withContext(io) { q.memoryById(id).executeAsOneOrNull()?.toModel() }
    override suspend fun deletedChats(): List<Chat> = withContext(io) { q.deletedChats().executeAsList().map { it.toModel() } }
    override suspend fun deletedMemories(): List<Memory> = withContext(io) { q.deletedMemories().executeAsList().map { it.toModel() } }
    override suspend fun tasks(): List<Memory> = withContext(io) { q.tasks().executeAsList().map { it.toModel() } }
    override fun observeTasks(): Flow<List<Memory>> = q.tasks().asFlow().mapToList(io).map { rows -> rows.map { it.toModel() } }
    override suspend fun upsertMemory(memory: Memory): Unit = withContext(io) {
        q.upsertMemory(memory.id, memory.kind.wire, memory.title, memory.summary, memory.body, memory.createdAt, memory.updatedAt, memory.deletedAt, memory.group)
        Unit
    }
    override suspend fun dirtyMemories(): List<Memory> = withContext(io) { q.dirtyMemories().executeAsList().map { it.toModel() } }
    override suspend fun markMemoryClean(id: String, updatedAt: Long): Unit = withContext(io) { q.markMemoryClean(id, updatedAt); Unit }
    override suspend fun applyRemoteMemory(memory: Memory): Boolean = withContext(io) {
        q.transactionWithResult {
            val local = q.isMemoryDirty(memory.id).executeAsOneOrNull()
            if (!remoteWins(local?.dirty, local?.updated_at, memory.updatedAt)) return@transactionWithResult false
            q.upsertMemoryFromRemote(memory.id, memory.kind.wire, memory.title, memory.summary, memory.body,
                memory.createdAt, memory.updatedAt, memory.deletedAt, memory.group)
            true
        }
    }

    private fun MemoryRow.toModel() = Memory(
        id = id, kind = Memory.Kind.of(kind),
        title = title, summary = summary, body = body, group = grp, createdAt = created_at, updatedAt = updated_at, deletedAt = deleted_at,
    )

    override suspend fun getState(key: String): String? = withContext(io) { q.getState(key).executeAsOneOrNull() }
    override suspend fun setState(key: String, value: String): Unit = withContext(io) { q.setState(key, value); Unit }

    override suspend fun resetForUser(userId: String): Unit = withContext(io) {
        q.transaction {
            q.clearState()
            q.markAllChatsDirty()
            q.markAllMessagesDirty()
            q.markAllMemoriesDirty()
            q.setState(SyncStore.USER_ID, userId)
        }
    }

    /** Last write wins; a local edit that's newer and not yet pushed is kept. */
    private fun remoteWins(localDirty: Long?, localUpdated: Long?, remoteUpdated: Long): Boolean = when {
        localUpdated == null -> true
        localDirty == 1L && localUpdated > remoteUpdated -> false
        // Same version we already have (usually our own push coming back): nothing to write.
        localDirty == 0L && remoteUpdated == localUpdated -> false
        else -> remoteUpdated >= localUpdated
    }

    private fun ChatRow.toModel() = Chat(
        id = id, title = title, modelId = model_id, pinned = pinned != 0L, activeLeafId = active_leaf_id,
        forkedFromChatId = forked_from_chat_id, forkedFromMessageId = forked_from_message_id,
        createdAt = created_at, updatedAt = updated_at, deletedAt = deleted_at,
    )

    private fun MessageRow.toModel() = Message(
        id = id, chatId = chat_id, parentId = parent_id,
        role = Role.entries.first { it.wire == role },
        parts = runCatching { OcappJson.decodeFromString(PARTS, parts) }.getOrElse { listOf(Part.Error("Unreadable message: ${it.message}")) },
        modelId = model_id,
        usage = usage?.let { runCatching { OcappJson.decodeFromString<Usage>(it) }.getOrNull() },
        status = MessageStatus.entries.firstOrNull { it.wire == status } ?: MessageStatus.Error,
        createdAt = created_at, updatedAt = updated_at, deletedAt = deleted_at,
    )

    companion object {
        private val PARTS = ListSerializer(Part.serializer())
        val Role.wire get() = name.lowercase()
        val MessageStatus.wire get() = name.lowercase()

        /** Creates the schema on a fresh driver (Android's driver does this itself). */
        fun createSchema(driver: SqlDriver) = OcappDatabase.Schema.create(driver)
    }
}
