package dev.ocapp.tasks

import dev.ocapp.core.OcappJson
import dev.ocapp.core.data.ChatRepository
import dev.ocapp.core.data.UsageRecord
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.MemoryRepository
import dev.ocapp.core.memory.ordered
import dev.ocapp.core.memory.tasksOnly
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.sync.SyncCodec
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonObject

/** Supabase's REST API with the service key: every user's rows, so each call filters by user. */
class Rest(private val http: HttpClient, val url: String, val serviceKey: String) {
    private fun io.ktor.client.request.HttpRequestBuilder.auth() {
        header("apikey", serviceKey)
        header("Authorization", "Bearer $serviceKey")
    }

    private suspend fun ok(r: HttpResponse): String {
        val body = r.bodyAsText()
        if (!r.status.isSuccess()) error("Supabase ${r.status.value}: ${body.take(300)}")
        return body
    }

    suspend fun get(table: String, query: String): List<JsonObject> {
        val text = ok(http.get("$url/rest/v1/$table?$query") { auth() })
        return (OcappJson.parseToJsonElement(text) as JsonArray).map { it.jsonObject }
    }

    suspend fun upsert(table: String, rows: List<JsonObject>) {
        if (rows.isEmpty()) return
        ok(http.post("$url/rest/v1/$table") {
            auth()
            header("Prefer", "resolution=merge-duplicates,return=minimal")
            contentType(ContentType.Application.Json)
            setBody(OcappJson.encodeToString(JsonArray.serializer(), JsonArray(rows)))
        })
    }

    /** PATCH rows matching [filter]; returns the changed rows (empty = nothing matched). */
    suspend fun patch(table: String, filter: String, values: JsonObject): List<JsonObject> {
        val text = ok(http.patch("$url/rest/v1/$table?$filter") {
            auth()
            header("Prefer", "return=representation")
            contentType(ContentType.Application.Json)
            setBody(OcappJson.encodeToString(JsonObject.serializer(), values))
        })
        return (OcappJson.parseToJsonElement(text) as JsonArray).map { it.jsonObject }
    }

    fun eq(v: String) = "eq." + v.encodeURLParameter()
}

/**
 * One user's chats, messages and memory, read from Supabase on demand and written straight back
 * (rows carry the user's id, as the service key has no session). The apps pick the changes up on
 * their next sync.
 */
class ServerStore(private val rest: Rest, private val userId: String) : ChatRepository, MemoryRepository {
    private var chatCache: MutableMap<String, Chat>? = null
    private val messageCache = HashMap<String, MutableMap<String, Message>>()
    private var memoryCache: MutableMap<String, Memory>? = null

    private fun JsonObject.withUser() = JsonObject(this + ("user_id" to JsonPrimitive(userId)))

    private suspend fun loadChats(): MutableMap<String, Chat> = chatCache ?: rest.get("chats", "user_id=${rest.eq(userId)}&select=*")
        .map(SyncCodec::chatFromJson).associateByTo(LinkedHashMap()) { it.id }.also { chatCache = it }

    override suspend fun chats(): List<Chat> = loadChats().values.toList()
    override suspend fun chat(id: String): Chat? = loadChats()[id]
    override suspend fun upsertChat(chat: Chat) {
        loadChats()[chat.id] = chat
        rest.upsert("chats", listOf(SyncCodec.chatToJson(chat).withUser()))
    }

    private suspend fun loadMessages(chatId: String): MutableMap<String, Message> = messageCache[chatId]
        ?: rest.get("messages", "chat_id=${rest.eq(chatId)}&user_id=${rest.eq(userId)}&select=*&order=created_at.asc")
            .map(SyncCodec::messageFromJson).associateByTo(LinkedHashMap()) { it.id }.also { messageCache[chatId] = it }

    override suspend fun messages(chatId: String): List<Message> = loadMessages(chatId).values.toList()
    override suspend fun message(id: String): Message? = messageCache.values.firstNotNullOfOrNull { it[id] }
        ?: rest.get("messages", "id=${rest.eq(id)}&user_id=${rest.eq(userId)}&select=*").firstOrNull()?.let(SyncCodec::messageFromJson)
    override suspend fun upsertMessage(message: Message) {
        loadMessages(message.chatId)[message.id] = message
        // The table has no "streaming": a step in progress goes up as unfinished, so a run cut off by
        // the time limit still shows what it had.
        val row = SyncCodec.messageToJson(message).let {
            if (message.status == dev.ocapp.core.model.MessageStatus.Streaming) JsonObject(it + ("status" to JsonPrimitive("interrupted"))) else it
        }
        rest.upsert("messages", listOf(row.withUser()))
    }
    override suspend fun usageSince(since: Long): List<UsageRecord> = emptyList()

    private suspend fun loadMemories(): MutableMap<String, Memory> = memoryCache ?: rest.get("memories", "user_id=${rest.eq(userId)}&select=*")
        .map(SyncCodec::memoryFromJson).associateByTo(LinkedHashMap()) { it.id }.also { memoryCache = it }

    override suspend fun memories(): List<Memory> = loadMemories().values.ordered()
    override fun observeMemories(): Flow<List<Memory>> = flowOf(emptyList())
    override suspend fun memory(id: String): Memory? = loadMemories()[id]
    override suspend fun upsertMemory(memory: Memory) {
        loadMemories()[memory.id] = memory
        rest.upsert("memories", listOf(SyncCodec.memoryToJson(memory, userId).withUser()))
    }
    override suspend fun tasks(): List<Memory> = loadMemories().values.tasksOnly()
}
