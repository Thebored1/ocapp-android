package dev.ocapp.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.data.SqlChatRepository
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SqlChatRepositoryTest {
    private fun repo() = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).let {
        SqlChatRepository.createSchema(it); SqlChatRepository(it, Dispatchers.Unconfined)
    }

    @Test
    fun conversationRoundTripsThroughSqlite() = runBlocking {
        val repo = repo()
        val llm = FakeLlm(FakeLlm.Calls(listOf(call("1", "echo", """{"q":"x"}"""))), FakeLlm.Answer("Done"))
        val conv = Conversation(repo, AgentRunner(llm, ToolRegistry(listOf(EchoTool())))) { "sys" }
        val chat = conv.newChat("m")
        conv.send(chat.id, "Hi")

        val path = conv.activePath(chat.id)
        assertEquals(listOf("Hi", "Done"), path.map { it.text })
        val reply = path.last()
        assertEquals(MessageStatus.Complete, reply.status)
        assertTrue(reply.parts.any { it is Part.ToolCall } && reply.parts.any { it is Part.ToolResult })
        assertEquals(2, reply.usage!!.requests)
        assertEquals("Hi", repo.observeChats().first().single().title)
        assertEquals(2, repo.observeMessages(chat.id).first().size)
    }

    @Test
    fun streamingRunsBecomeInterruptedOnStartup() = runBlocking {
        val repo = repo()
        val chat = dev.ocapp.core.model.Chat(modelId = "m").also { repo.upsertChat(it) }
        val m = dev.ocapp.core.model.Message(chatId = chat.id, parentId = null, role = dev.ocapp.core.model.Role.Assistant,
            parts = listOf(Part.Text("half")), status = MessageStatus.Streaming)
        repo.upsertMessage(m)
        repo.markStreamingInterrupted()
        assertEquals(MessageStatus.Interrupted, repo.message(m.id)!!.status)
    }

    @Test
    fun searchFindsTitlesPromptsAndAnswersButNotResearch() = runBlocking {
        val repo = repo()
        val a = dev.ocapp.core.model.Chat(title = "Mercury repair")
        val b = dev.ocapp.core.model.Chat(title = "Recipes")
        val c = dev.ocapp.core.model.Chat(title = "Other")
        listOf(a, b, c).forEach { repo.upsertChat(it) }
        fun msg(chat: String, role: dev.ocapp.core.model.Role, vararg parts: Part) =
            dev.ocapp.core.model.Message(chatId = chat, parentId = null, role = role, parts = parts.toList())
        repo.upsertMessage(msg(b.id, dev.ocapp.core.model.Role.User, Part.Text("how long to bake sourdough?")))
        repo.upsertMessage(msg(b.id, dev.ocapp.core.model.Role.Assistant, Part.Text("About 45 minutes; **sourdough** likes heat.")))
        repo.upsertMessage(msg(c.id, dev.ocapp.core.model.Role.Assistant,
            Part.ToolCall("1", "web_fetch", "{}"), Part.ToolResult("1", "web_fetch", "sourdough page"), Part.Text("Done.")))

        val hits = repo.search("SOURDOUGH")
        assertEquals(listOf(b.id), hits.map { it.chat.id })   // research text in c doesn't count
        assertEquals(2, hits[0].count)
        assertTrue(hits[0].snippets.all { "sourdough" in it.lowercase() && "**" !in it }, hits[0].snippets.toString())
        assertEquals(listOf(a.id), repo.search("mercury").map { it.chat.id })
        assertTrue(repo.search("x").isEmpty())
        assertTrue(repo.search("100%").isEmpty())
    }
}
