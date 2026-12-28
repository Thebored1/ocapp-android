package dev.ocapp.core.sync

import dev.ocapp.core.OcappJson
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.Usage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.time.Instant

/** Local side of sync (implemented by SqlChatRepository). */
interface SyncStore {
    suspend fun dirtyChats(): List<Chat>
    suspend fun dirtyMessages(): List<Message>
    suspend fun markChatClean(id: String, updatedAt: Long)
    suspend fun markMessageClean(id: String, updatedAt: Long)
    /** Applies a pulled row if it wins last-write-wins. Returns true if it was written. */
    suspend fun applyRemoteChat(chat: Chat): Boolean
    suspend fun applyRemoteMessage(message: Message): Boolean
    suspend fun getState(key: String): String?
    suspend fun setState(key: String, value: String)
    /** New account on this device: forget cursors and upload everything. */
    suspend fun resetForUser(userId: String)

    // Memory (profile + topics). Defaults: a store without memory syncs none.
    suspend fun dirtyMemories(): List<dev.ocapp.core.memory.Memory> = emptyList()
    suspend fun markMemoryClean(id: String, updatedAt: Long) {}
    suspend fun applyRemoteMemory(memory: dev.ocapp.core.memory.Memory): Boolean = false

    companion object {
        const val USER_ID = "user_id"
        const val CHATS_CURSOR = "chats_cursor"
        const val MESSAGES_CURSOR = "messages_cursor"
        const val MEMORIES_CURSOR = "memories_cursor"
    }
}

/** Server side of sync. Rows are JSON objects shaped like the Supabase tables. */
interface SyncRemote {
    suspend fun upsertChats(rows: List<JsonObject>)
    suspend fun upsertMessages(rows: List<JsonObject>)
    /** Rows with server_updated_at > [cursor], oldest first. */
    suspend fun chatsSince(cursor: String?, limit: Int): List<JsonObject>
    suspend fun messagesSince(cursor: String?, limit: Int): List<JsonObject>
    suspend fun upsertMemories(rows: List<JsonObject>) {}
    suspend fun memoriesSince(cursor: String?, limit: Int): List<JsonObject> = emptyList()
    /** The user's API keys (name → value), or null if none were ever saved. */
    suspend fun getKeys(): Map<String, String>?
    suspend fun putKeys(keys: Map<String, String>)
}

data class SyncReport(
    val pushedChats: Int, val pushedMessages: Int, val pulledChats: Int, val pulledMessages: Int,
    val pushedMemories: Int = 0, val pulledMemories: Int = 0,
    /** Why memory didn't sync (e.g. the table isn't on the server yet); chats sync regardless. */
    val memoryError: String? = null,
)

/**
 * Offline-first sync: push dirty rows (chats before messages), then pull everything
 * newer than the saved cursors. The server rejects stale updates; local rows that
 * lost come back on the pull.
 */
class SyncEngine(
    private val store: SyncStore,
    private val remote: SyncRemote,
    private val pageSize: Int = 500,
    /** Messages carry whole agent runs (up to hundreds of kB each): fetched in small pages so one request never times out. */
    private val messagePageSize: Int = 40,
    private val pushBatch: Int = 100,
) {
    private val lock = Mutex()

    suspend fun sync(userId: String): SyncReport = lock.withLock {
        if (store.getState(SyncStore.USER_ID) != userId) store.resetForUser(userId)

        val chats = store.dirtyChats()
        chats.chunked(pushBatch).forEach { batch ->
            remote.upsertChats(batch.map(SyncCodec::chatToJson))
            batch.forEach { store.markChatClean(it.id, it.updatedAt) }
        }
        val messages = store.dirtyMessages()
        messages.chunked(pushBatch).forEach { batch ->
            remote.upsertMessages(batch.map(SyncCodec::messageToJson))
            batch.forEach { store.markMessageClean(it.id, it.updatedAt) }
        }

        val pulledChats = pull(SyncStore.CHATS_CURSOR, remote::chatsSince) { store.applyRemoteChat(SyncCodec.chatFromJson(it)) }
        val pulledMessages = pull(SyncStore.MESSAGES_CURSOR, remote::messagesSince, messagePageSize) { store.applyRemoteMessage(SyncCodec.messageFromJson(it)) }
        // Memory on its own: if its table is missing on the server, chats still sync.
        var pushedMemories = 0
        var pulledMemories = 0
        val memoryError = runCatching {
            val memories = store.dirtyMemories()
            memories.chunked(pushBatch).forEach { batch ->
                remote.upsertMemories(batch.map { SyncCodec.memoryToJson(it, userId) })
                batch.forEach { store.markMemoryClean(it.id, it.updatedAt) }
            }
            pushedMemories = memories.size
            pulledMemories = pull(SyncStore.MEMORIES_CURSOR, remote::memoriesSince) { store.applyRemoteMemory(SyncCodec.memoryFromJson(it)) }
        }.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it else it.message ?: "Memory sync failed" }
        SyncReport(chats.size, messages.size, pulledChats, pulledMessages, pushedMemories, pulledMemories, memoryError)
    }

    private suspend fun pull(
        cursorKey: String,
        fetch: suspend (String?, Int) -> List<JsonObject>,
        size: Int = pageSize,
        apply: suspend (JsonObject) -> Boolean,
    ): Int {
        var cursor = store.getState(cursorKey)
        var applied = 0
        while (true) {
            val rows = fetch(cursor, size)
            for (row in rows) if (apply(row)) applied++
            val last = rows.lastOrNull()?.str("server_updated_at") ?: break
            cursor = last
            store.setState(cursorKey, last)
            if (rows.size < size) break
        }
        return applied
    }
}

/** Local models ↔ Supabase row JSON. Timestamps are ISO-8601 on the wire, epoch millis locally. */
object SyncCodec {
    private val PARTS = ListSerializer(Part.serializer())

    fun chatToJson(c: Chat): JsonObject = buildJsonObject {
        put("id", c.id)
        put("title", c.title)
        put("model_id", c.modelId)
        put("pinned", c.pinned)
        put("active_leaf_id", c.activeLeafId)
        put("forked_from_chat_id", c.forkedFromChatId)
        put("forked_from_message_id", c.forkedFromMessageId)
        put("created_at", iso(c.createdAt))
        put("updated_at", iso(c.updatedAt))
        put("deleted_at", c.deletedAt?.let(::iso))
    }

    fun messageToJson(m: Message): JsonObject = buildJsonObject {
        put("id", m.id)
        put("chat_id", m.chatId)
        put("parent_id", m.parentId)
        put("role", m.role.name.lowercase())
        put("parts", OcappJson.encodeToJsonElement(PARTS, m.parts))
        put("model_id", m.modelId)
        put("usage", m.usage?.let { OcappJson.encodeToJsonElement(it) } ?: JsonNull)
        put("status", m.status.name.lowercase())
        put("created_at", iso(m.createdAt))
        put("updated_at", iso(m.updatedAt))
        put("deleted_at", m.deletedAt?.let(::iso))
    }

    fun chatFromJson(o: JsonObject) = Chat(
        id = o.str("id")!!,
        title = o.str("title").orEmpty(),
        modelId = o.str("model_id"),
        pinned = (o["pinned"] as? JsonPrimitive)?.booleanOrNull ?: false,
        activeLeafId = o.str("active_leaf_id"),
        forkedFromChatId = o.str("forked_from_chat_id"),
        forkedFromMessageId = o.str("forked_from_message_id"),
        createdAt = millis(o.str("created_at")!!),
        updatedAt = millis(o.str("updated_at")!!),
        deletedAt = o.str("deleted_at")?.let(::millis),
    )

    fun messageFromJson(o: JsonObject) = Message(
        id = o.str("id")!!,
        chatId = o.str("chat_id")!!,
        parentId = o.str("parent_id"),
        role = Role.entries.first { it.name.lowercase() == o.str("role") },
        parts = runCatching { OcappJson.decodeFromJsonElement(PARTS, o["parts"]!!) }
            .getOrElse { listOf(Part.Error("Unreadable synced message")) },
        modelId = o.str("model_id"),
        usage = o["usage"]?.takeIf { it !is JsonNull }?.let { runCatching { OcappJson.decodeFromJsonElement<Usage>(it) }.getOrNull() },
        status = MessageStatus.entries.firstOrNull { it.name.lowercase() == o.str("status") } ?: MessageStatus.Complete,
        createdAt = millis(o.str("created_at")!!),
        updatedAt = millis(o.str("updated_at")!!),
        deletedAt = o.str("deleted_at")?.let(::millis),
    )

    /** The profile goes up under the user's own id (one per account); topics under their own. */
    fun memoryToJson(m: dev.ocapp.core.memory.Memory, userId: String): JsonObject = buildJsonObject {
        put("id", if (m.isProfile) userId else m.id)
        put("kind", m.kind.wire)
        put("title", m.title)
        put("summary", m.summary)
        put("body", m.body)
        put("grp", m.group)
        put("created_at", iso(m.createdAt))
        put("updated_at", iso(m.updatedAt))
        put("deleted_at", m.deletedAt?.let(::iso))
    }

    fun memoryFromJson(o: JsonObject): dev.ocapp.core.memory.Memory {
        val kind = dev.ocapp.core.memory.Memory.Kind.of(o.str("kind"))
        return dev.ocapp.core.memory.Memory(
            id = if (kind == dev.ocapp.core.memory.Memory.Kind.Profile) dev.ocapp.core.memory.Memory.PROFILE_ID else o.str("id")!!,
            kind = kind,
            title = o.str("title").orEmpty(),
            summary = o.str("summary").orEmpty(),
            body = o.str("body").orEmpty(),
            group = o.str("grp").orEmpty(),
            createdAt = millis(o.str("created_at")!!),
            updatedAt = millis(o.str("updated_at")!!),
            deletedAt = o.str("deleted_at")?.let(::millis),
        )
    }

    fun iso(millis: Long): String = Instant.fromEpochMilliseconds(millis).toString()

    /** Postgres returns e.g. 2026-11-25T10:00:00.123456+00:00. */
    fun millis(iso: String): Long = Instant.parse(iso).toEpochMilliseconds()

    // bytea on the wire is Postgres hex text: \x0a1b...
    fun toHex(bytes: ByteArray): String = "\\x" + bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    fun fromHex(text: String): ByteArray {
        val h = text.removePrefix("\\x")
        return ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull


/**
 * Keys between this device and the account. A key missing here is filled from the account
 * (new device); everything this device has is then the account's copy (last change wins).
 */
/**
 * Preferences that follow you between devices (stored next to the keys on the account as
 * [KeySync.SETTINGS]). Theme included: "sync everything".
 */
@kotlinx.serialization.Serializable
data class SyncedSettings(
    val defaultModel: String? = null,
    val searchProvider: String = "tinyfish",
    val shownModels: Set<String>? = null,
    /** "system", "light" or "dark". */
    val theme: String = "system",
    /** Model for chat titles and summaries; null = off. */
    val helperModel: String? = "hy4-flash",
    /** Models sub-agents may use; null = the free ones that call tools and don't train on data. */
    val workerModels: Set<String>? = null,
    /** Memory across chats (profile + topics). */
    val memory: Boolean = true,
) {
    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {
        // Nulls written out, so "helper off" survives the trip (a missing field means the default).
        private val JSON = kotlinx.serialization.json.Json { encodeDefaults = true; explicitNulls = true; ignoreUnknownKeys = true }
        fun decode(text: String?): SyncedSettings? = text?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

object KeySync {
    /** Account entry holding when the set was last changed (epoch ms), for last-write-wins. */
    const val UPDATED_AT = "_updated_at"
    /** Account entry holding [SyncedSettings] as JSON. */
    const val SETTINGS = "settings"

    /**
     * What to do after comparing this device's set with the account's.
     * [local]: the device's new set (null = keep it as is). [upload]: what to write to the account
     * (null = nothing). [updatedAt]: the version this device now has.
     */
    data class Plan(val local: Map<String, String>?, val upload: Map<String, String>?, val updatedAt: Long)

    /**
     * Last write wins over the whole set: whichever side changed last is copied to the other,
     * including removals. Sets from before versioning (no [UPDATED_AT] on either side) merge the
     * old way once: missing keys are filled from the account, this device's values win.
     */
    fun sync(local: Map<String, String>, localUpdatedAt: Long, remote: Map<String, String>?, names: Collection<String>, now: Long): Plan {
        val remoteValues = remote.orEmpty().filter { (k, v) -> k in names && v.isNotBlank() }
        val localValues = local.filter { (k, v) -> k in names && v.isNotBlank() }
        val remoteUpdatedAt = remote?.get(UPDATED_AT)?.toLongOrNull() ?: 0L
        return when {
            remoteUpdatedAt > localUpdatedAt ->
                Plan(local = remoteValues.takeIf { it != localValues }, upload = null, updatedAt = remoteUpdatedAt)
            localUpdatedAt > remoteUpdatedAt ->
                Plan(local = null, upload = localValues + (UPDATED_AT to localUpdatedAt.toString()), updatedAt = localUpdatedAt)
            remoteUpdatedAt == 0L -> {
                val old = merge(localValues, remote, names)
                val merged = localValues + old.restore
                Plan(local = merged.takeIf { old.restore.isNotEmpty() }, upload = merged + (UPDATED_AT to now.toString()), updatedAt = now)
            }
            else -> Plan(local = null, upload = null, updatedAt = localUpdatedAt)
        }
    }

    data class Result(
        /** Keys to save on this device (they were only on the account). */
        val restore: Map<String, String>,
        /** What the account should hold afterwards; null if it's already up to date. */
        val upload: Map<String, String>?,
    )

    fun merge(local: Map<String, String>, remote: Map<String, String>?, names: Collection<String>): Result {
        val restore = names.mapNotNull { n -> remote?.get(n)?.takeIf { local[n] == null && it.isNotBlank() }?.let { n to it } }.toMap()
        val merged = names.mapNotNull { n -> (local[n] ?: restore[n])?.let { n to it } }.toMap()
        return Result(restore, merged.takeIf { it != remote.orEmpty().filterKeys { k -> k in names } })
    }
}
