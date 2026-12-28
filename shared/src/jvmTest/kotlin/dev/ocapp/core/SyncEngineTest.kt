package dev.ocapp.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ocapp.core.data.SqlChatRepository
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.sync.SyncCodec
import dev.ocapp.core.sync.SyncEngine
import dev.ocapp.core.sync.SyncRemote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** In-memory stand-in for the Supabase tables, including the stale-update trigger and server timestamps. */
class FakeServer : SyncRemote {
    private var clock = 0L
    val chats = LinkedHashMap<String, JsonObject>()
    val messages = LinkedHashMap<String, JsonObject>()
    val memories = LinkedHashMap<String, JsonObject>()
    var keys: Map<String, String>? = null

    private fun stamp() = Instant.ofEpochMilli(1_800_000_000_000 + (++clock)).toString()
    private fun upsert(table: MutableMap<String, JsonObject>, rows: List<JsonObject>) {
        for (r in rows) {
            val id = (r["id"] as JsonPrimitive).content
            val old = table[id]
            val newer = old == null || SyncCodec.millis((r["updated_at"] as JsonPrimitive).content) >=
                SyncCodec.millis((old["updated_at"] as JsonPrimitive).content)
            if (newer) table[id] = JsonObject(r + ("server_updated_at" to JsonPrimitive(stamp())))
        }
    }
    private fun since(table: Map<String, JsonObject>, cursor: String?, limit: Int) = table.values
        .filter { cursor == null || (it["server_updated_at"] as JsonPrimitive).content > cursor }
        .sortedBy { (it["server_updated_at"] as JsonPrimitive).content }.take(limit)

    override suspend fun upsertChats(rows: List<JsonObject>) = upsert(chats, rows)
    override suspend fun upsertMessages(rows: List<JsonObject>) {
        rows.forEach { require((it["chat_id"] as JsonPrimitive).content in chats) { "FK: chat missing" } }
        upsert(messages, rows)
    }
    override suspend fun chatsSince(cursor: String?, limit: Int) = since(chats, cursor, limit)
    override suspend fun messagesSince(cursor: String?, limit: Int) = since(messages, cursor, limit)
    override suspend fun upsertMemories(rows: List<JsonObject>) = upsert(memories, rows)
    override suspend fun memoriesSince(cursor: String?, limit: Int) = since(memories, cursor, limit)
    override suspend fun getKeys() = keys
    override suspend fun putKeys(keys: Map<String, String>) { this.keys = keys }
}

class SyncEngineTest {
    private fun device() = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).let {
        SqlChatRepository.createSchema(it); SqlChatRepository(it, Dispatchers.Unconfined)
    }

    @Test
    fun twoDevicesConvergeIncludingEditsAndDeletes() = runBlocking {
        val server = FakeServer()
        val a = device(); val b = device()
        val syncA = SyncEngine(a, server, pageSize = 2)   // small pages exercise paging
        val syncB = SyncEngine(b, server, pageSize = 2)

        val chat = Chat(title = "Everest", modelId = "m", createdAt = 1000, updatedAt = 1000)
        a.upsertChat(chat)
        val q = Message(chatId = chat.id, parentId = null, role = Role.User, parts = listOf(Part.Text("q")), createdAt = 1001, updatedAt = 1001)
        val ans = Message(chatId = chat.id, parentId = q.id, role = Role.Assistant, parts = listOf(Part.Text("71 °C")), createdAt = 1002, updatedAt = 1002)
        val streaming = Message(chatId = chat.id, parentId = q.id, role = Role.Assistant, parts = emptyList(), status = MessageStatus.Streaming, createdAt = 1003, updatedAt = 1003)
        listOf(q, ans, streaming).forEach { a.upsertMessage(it) }

        val r1 = syncA.sync("user-1")
        assertEquals(1, r1.pushedChats); assertEquals(2, r1.pushedMessages)   // streaming row held back
        assertEquals(0, r1.pulledChats + r1.pulledMessages)                     // own rows coming back aren't "received"
        syncB.sync("user-1")
        assertEquals("Everest", b.chat(chat.id)!!.title)
        assertEquals(listOf("q", "71 °C"), b.messages(chat.id).sortedBy { it.createdAt }.map { it.text })

        // B renames, A syncs and sees it.
        b.upsertChat(b.chat(chat.id)!!.copy(title = "Boiling point", updatedAt = 2000))
        syncB.sync("user-1"); syncA.sync("user-1")
        assertEquals("Boiling point", a.chat(chat.id)!!.title)

        // Conflict: both edit offline; the later edit wins on both devices.
        a.upsertChat(a.chat(chat.id)!!.copy(pinned = true, updatedAt = 3000))
        b.upsertChat(b.chat(chat.id)!!.copy(title = "Older edit", updatedAt = 2500))
        syncB.sync("user-1"); syncA.sync("user-1"); syncB.sync("user-1")
        assertEquals(true, b.chat(chat.id)!!.pinned)
        assertEquals("Boiling point", b.chat(chat.id)!!.title)

        // Soft delete propagates.
        a.upsertChat(a.chat(chat.id)!!.copy(deletedAt = 4000, updatedAt = 4000))
        syncA.sync("user-1"); syncB.sync("user-1")
        assertNotNull(b.chat(chat.id)!!.deletedAt)
        assertEquals(0, b.chats().size)
    }

    @Test
    fun newAccountUploadsEverything() = runBlocking {
        val server1 = FakeServer(); val server2 = FakeServer()
        val a = device()
        a.upsertChat(Chat(title = "x"))
        SyncEngine(a, server1).sync("user-1")
        assertEquals(1, server1.chats.size)
        SyncEngine(a, server2).sync("user-2")   // different user → everything is dirty again
        assertEquals(1, server2.chats.size)
        assertNull(server2.keys)
    }
}
