package dev.ocapp.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.data.SqlChatRepository
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.MemoryCurator
import dev.ocapp.core.memory.MemoryTools
import dev.ocapp.core.memory.profile
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.sync.SyncEngine
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryTest {
    private fun device() = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).let {
        SqlChatRepository.createSchema(it); SqlChatRepository(it, Dispatchers.Unconfined)
    }
    private fun args(vararg kv: Pair<String, String>) = buildJsonObject { kv.forEach { (k, v) -> put(k, v) } }

    @Test
    fun toolsCreateEditReadAndForget() = runBlocking {
        val repo = device()
        val (read, write, edit, delete) = MemoryTools.all(repo)
        write.execute(args("title" to "Mercury", "content" to "- Sensor calibration: drift\n- Open: which test rig", "summary" to "Sensor calibration research"))
        write.execute(args("title" to "About you", "content" to "Physics student; wants sources"))
        val e = edit.execute(args("title" to "mercury", "find" to "- Open: which test rig", "replace" to "- Test rig: ReBUILD v2"))
        assertTrue(!e.isError, e.text)
        assertTrue("ReBUILD" in read.execute(args("title" to "MERCURY")).text)
        assertEquals("Physics student; wants sources", repo.profile().body)
        assertTrue(edit.execute(args("title" to "Mercury", "find" to "nope", "replace" to "x")).isError)
        assertTrue(read.execute(args("title" to "Game theory")).isError)
        delete.execute(args("title" to "Mercury"))
        assertEquals(listOf(Memory.PROFILE_ID), repo.memories().map { it.id })
    }

    @Test
    fun fullTopicIsSplitIntoSubEntries() = runBlocking {
        val repo = device()
        val tools = MemoryTools.all(repo)
        val write = tools[1]; val edit = tools[2]; val split = tools.first { it.name == MemoryTools.SPLIT }
        val big = "x".repeat(15_000)
        write.execute(args("title" to "Mercury", "content" to "## Pricing\n$big\n\n## Design\n" + "y".repeat(8_000)))
        val full = edit.execute(args("title" to "Mercury", "find" to "## Design", "replace" to "## Design\n" + "z".repeat(2_000)))
        assertTrue(full.isError && "memory_split" in full.text && "\"Pricing\"" in full.text, full.text)
        val r = split.execute(args("title" to "Mercury", "section" to "Pricing"))
        assertTrue(!r.isError, r.text)
        assertEquals(big, repo.memories().first { it.title == "Mercury / Pricing" }.body)
        assertTrue("Moved to \"Mercury / Pricing\"" in repo.memories().first { it.title == "Mercury" }.body)
        assertTrue(!edit.execute(args("title" to "Mercury", "find" to "## Design", "replace" to "## Design\n" + "z".repeat(2_000))).isError)
        assertTrue("Sub-entries" in tools[0].execute(args("title" to "Mercury")).text)
    }

    @Test
    fun groupsMovesAndAttachedFiles() = runBlocking {
        val repo = device()
        val tools = MemoryTools.all(repo)
        val write = tools[1]; val move = tools.first { it.name == MemoryTools.MOVE }; val read = tools[0]
        write.execute(args("title" to "Mercury", "content" to "## Plan\nship it", "group" to "Mercury"))
        write.execute(args("title" to "Mercury / Search", "content" to "bm25 + dense"))
        assertEquals("Mercury", repo.memories().first { it.title == "Mercury / Search" }.group)   // sub-entries inherit
        assertTrue(write.execute(args("title" to "Mercury / Search / Deep", "content" to "x")).isError)  // one level only
        // Moving a topic takes its sub-entries along.
        assertTrue(!move.execute(args("title" to "Mercury", "group" to "Products", "new_title" to "Mercury app")).isError)
        assertEquals(setOf("Mercury app", "Mercury app / Search"), repo.memories().filter { it.group == "Products" }.map { it.title }.toSet())
        // Attached files are kept whole, once, and can't be rewritten.
        val photos = dev.ocapp.core.memory.InMemoryPhotoStore()
        val doc = Part.File(name = "spec.md", mime = "text/markdown", text = "# Spec\n" + "x".repeat(40_000), size = 40_010)
        dev.ocapp.core.memory.MemoryFiles.keep(repo, photos, listOf(doc, Part.Image("board.jpg", "image/jpeg", "AAAA")), "Planning")
        dev.ocapp.core.memory.MemoryFiles.keep(repo, photos, listOf(doc), "Again")
        val files = repo.memories().filter { it.kind == Memory.Kind.File }
        assertEquals(listOf("board.jpg", "spec.md"), files.map { it.title }.sorted())
        assertEquals(1, photos.photos.size)
        assertTrue(write.execute(args("title" to "spec.md", "content" to "summary")).isError)
        val first = read.execute(args("title" to "spec.md")).text
        assertTrue("offset=30000" in first, first.takeLast(200))
        assertTrue("(the end)" in read.execute(args("title" to "spec.md", "offset" to "30000")).text)
        // The index lists entries by group, files included.
        val index = dev.ocapp.core.memory.MemoryPrompt.contents(repo.memories())
        assertTrue("### Products" in index && "### Not filed yet" in index && "\"spec.md\"" in index, index)
    }

    @Test
    fun coreInvariantsAlwaysInThePromptAndKeptShort() = runBlocking {
        val a = device()
        val write = MemoryTools.all(a)[1]
        write.execute(args("title" to "Game theory", "content" to "Nash", "summary" to "Auctions", "group" to "Study"))
        val ok = write.execute(args("title" to "Core invariants", "content" to "Mercury: the note folder is the truth; the block DB is a rebuildable cache."))
        assertTrue(!ok.isError, ok.text)
        assertTrue(write.execute(args("title" to "Core invariants", "content" to "x".repeat(Memory.MAX_CORE + 1))).isError)
        val section = dev.ocapp.core.memory.MemoryPrompt.section(a.memories(), true)
        assertTrue("## Core invariants" in section && "rebuildable cache" in section, section)
        // Not listed as a group entry: it's already there in full.
        assertTrue("- Core" !in section && "Study: Game theory" in section, section)
    }

    @Test
    fun memoryReachesTheModelAndSyncsBetweenDevices() = runBlocking {
        val a = device(); val b = device()
        MemoryTools.all(a)[1].execute(args("title" to "Game theory", "content" to "Nash equilibria in auctions", "summary" to "Auctions"))
        MemoryTools.all(a)[1].execute(args("title" to "About you", "content" to "Likes tables"))
        val server = FakeServer()
        SyncEngine(a, server).sync("11111111-1111-1111-1111-111111111111")
        // The profile goes up under the user's id, so each account has exactly one.
        assertTrue("11111111-1111-1111-1111-111111111111" in server.memories)
        val r = SyncEngine(b, server).sync("11111111-1111-1111-1111-111111111111")
        assertEquals(2, r.pulledMemories)
        assertEquals("Likes tables", b.profile().body)
        assertEquals(listOf("About you", "Game theory"), b.memories().map { it.title })

        // The chat's model sees the profile and the topic index, and gets the memory tools.
        val llm = FakeLlm(FakeLlm.Answer("Hi"))
        val conv = Conversation(b, AgentRunner(llm, ToolRegistry(emptyList())), memory = b, memoryCurated = true) { "sys" }
        conv.send(conv.newChat("m").id, "hello")
        val req = llm.requests.first()
        val system = req.messages.first().toString()
        // A short index: topic titles by group, no summaries (reading the group shows them).
        assertTrue("Likes tables" in system && "Not filed yet: Game theory" in system && "Auctions" !in system, system)
        assertTrue(req.tools.toString().contains(MemoryTools.READ))
        val group = MemoryTools.Read(b).execute(kotlinx.serialization.json.buildJsonObject { put("title", kotlinx.serialization.json.JsonPrimitive("Not filed yet")) })
        assertTrue(!group.isError && "Game theory — Auctions" in group.text, group.text)
    }

    @Test
    fun theChatsModelUpdatesMemoryInsideTheRunAndTheStepsFollowTheAnswer() = runBlocking {
        val repo = device()
        val llm = FakeLlm(
            FakeLlm.Answer("Sensor calibration stalls at sensor drift."),
            FakeLlm.Calls(listOf(call("m1", MemoryTools.WRITE, """{"title":"Mercury","content":"- Sensor drift is the bottleneck","user_asked":true}"""))),
            FakeLlm.Answer("done"),
        )
        val conv = Conversation(repo, AgentRunner(llm, ToolRegistry(emptyList()), AgentConfig(retryBaseDelayMs = 1)), memory = repo, memoryCurated = true) { "sys" }
        val events = mutableListOf<dev.ocapp.core.agent.AgentEvent>()
        val chat = conv.newChat("glm-5.3")
        val msg = conv.send(chat.id, "What limits battery storage?", onEvent = { events += it })
        assertEquals(listOf("glm-5.3", "glm-5.3", "glm-5.3"), llm.requests.map { it.model })   // the chat's own model writes memory
        assertEquals("Sensor calibration stalls at sensor drift.", dev.ocapp.core.model.AnswerParts.answer(msg.parts))
        assertTrue(msg.parts.last() is Part.ToolResult && (msg.parts.last() as Part.ToolResult).name == MemoryTools.WRITE)
        assertTrue(events.any { it is dev.ocapp.core.agent.AgentEvent.ToolStarted && it.name == MemoryTools.WRITE })
        assertTrue(events.none { it is dev.ocapp.core.agent.AgentEvent.TextDelta && "done" in it.text })
        assertEquals("- Sensor drift is the bottleneck", repo.memories().single { !it.isProfile }.body)
        assertEquals(1, msg.usage?.requests)   // the answer itself; the memory pass is filed apart
        assertEquals(3, msg.usage?.total?.requests)
        // The next turn's history leaves the memory pass out.
        val projected = dev.ocapp.core.agent.HistoryView.project(conv.activePath(chat.id))
        assertTrue(projected.last().parts.none { it is Part.ToolCall })
    }

    @Test
    fun curatorWritesWithTheHelperModel() = runBlocking {
        val repo = device()
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("1", MemoryTools.WRITE, """{"title":"Mercury","content":"- Sensor drift is the bottleneck","summary":"Sensor calibration"}"""))),
            FakeLlm.Answer("done"),
        )
        val q = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(Part.Text("What limits battery storage?")))
        val ans = Message(chatId = "c", parentId = q.id, role = Role.Assistant, parts = listOf(Part.Text("Sensor drift.")), createdAt = q.createdAt + 1)
        val changed = MemoryCurator(AgentRunner(llm, ToolRegistry(emptyList()), AgentConfig(retryBaseDelayMs = 1)), repo)
            .afterAnswer("deepseek-v4.1-flash", "low", "Mercury", listOf(q, ans)).changed
        assertEquals(listOf("Mercury"), changed)
        assertTrue("Sensor drift." in llm.requests.first().messages.toString())
        assertEquals("Sensor calibration", repo.memories().single { !it.isProfile }.summary)
    }
}

class UnrecordedChatTest {
    @Test
    fun aPrivateChatNeitherReadsNorWritesMemoryAndIsSkippedByTheCurator() = kotlinx.coroutines.runBlocking {
        val repo = dev.ocapp.core.data.SqlChatRepository(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)
            .also { dev.ocapp.core.data.SqlChatRepository.createSchema(it) }, kotlinx.coroutines.Dispatchers.Unconfined)
        val llm = FakeLlm(FakeLlm.Answer("Hi"))
        val conv = dev.ocapp.core.agent.Conversation(repo, dev.ocapp.core.agent.AgentRunner(llm, dev.ocapp.core.tools.ToolRegistry(emptyList())), memory = repo, memoryCurated = true) { "sys" }
        val chat = conv.newChat("m")
        conv.send(chat.id, "secret plans", attachments = listOf(dev.ocapp.core.model.Part.RunSettings(noMemory = true)))
        val req = llm.requests.first()
        // No memory tools, no earlier chats, no memory in the prompt.
        listOf(MemoryTools.READ, MemoryTools.WRITE, dev.ocapp.core.memory.ChatTools.SEARCH, dev.ocapp.core.memory.ChatTools.READ).forEach {
            kotlin.test.assertTrue(!req.tools.toString().contains("\"$it\""), it)
        }
        kotlin.test.assertTrue("# Memory" !in req.messages.first().toString())
        kotlin.test.assertEquals(setOf(chat.id), dev.ocapp.core.agent.Conversation.privateChatIds(repo, repo.chats()))
        // The curator never runs for it (no LLM reply scripted: a call would fail the test).
        val keeper = dev.ocapp.core.memory.MemoryKeeper(this, repo, repo, { FakeLlm() }, { "helper" }, { null }, { true })
        keeper.catchUp()
        kotlinx.coroutines.delay(50)
        kotlin.test.assertEquals(null, keeper.error.value)
        kotlin.test.assertTrue(repo.memories().isEmpty())
    }
}

class CatchUpTest {
    @Test
    fun oldChatsAreReadOnceAndChatsCanBeLookedUp() = kotlinx.coroutines.runBlocking {
        val repo = dev.ocapp.core.data.SqlChatRepository(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)
            .also { dev.ocapp.core.data.SqlChatRepository.createSchema(it) }, kotlinx.coroutines.Dispatchers.Unconfined)
        val old = dev.ocapp.core.memory.MemoryKeeper.IN_RUN_SINCE - 86_400_000
        fun chat(title: String, at: Long, q: String, a: String) = kotlinx.coroutines.runBlocking {
            val c = dev.ocapp.core.model.Chat(title = title, modelId = "m", createdAt = at, updatedAt = at)
            repo.upsertChat(c)
            val qm = dev.ocapp.core.model.Message(chatId = c.id, parentId = null, role = dev.ocapp.core.model.Role.User, parts = listOf(dev.ocapp.core.model.Part.Text(q)), createdAt = at)
            val am = dev.ocapp.core.model.Message(chatId = c.id, parentId = qm.id, role = dev.ocapp.core.model.Role.Assistant, parts = listOf(dev.ocapp.core.model.Part.Text(a)), createdAt = at + 1)
            repo.upsertMessage(qm); repo.upsertMessage(am); repo.upsertChat(c.copy(activeLeafId = am.id))
            c
        }
        val mercury = chat("Mercury pricing", old, "How should Mercury charge?", "Per seat, with a free reader tier.")
        chat("New chat", dev.ocapp.core.memory.MemoryKeeper.IN_RUN_SINCE + 1000, "hi", "hello")   // handled in-run already

        // The search and read tools find the old chat.
        val (search, read) = dev.ocapp.core.memory.ChatTools.all(repo)
        val found = search.execute(kotlinx.serialization.json.buildJsonObject { put("query", "free reader") })
        kotlin.test.assertTrue("Mercury pricing" in found.text, found.text)
        val page = read.execute(kotlinx.serialization.json.buildJsonObject { put("title", "mercury pricing") })
        kotlin.test.assertTrue("Per seat" in page.text, page.text)

        // Catch-up reads only the old chat, once.
        val llm = FakeLlm(
            FakeLlm.Calls(listOf(call("1", MemoryTools.WRITE, """{"title":"Mercury","content":"- Pricing: per seat, free reader tier","user_asked":true}"""))),
            FakeLlm.Answer("done"),
        )
        val keeper = dev.ocapp.core.memory.MemoryKeeper(this, repo, repo, { llm }, { "m" }, { null }, { true })
        keeper.catchUp(); kotlinx.coroutines.delay(100)
        kotlin.test.assertEquals(2, llm.requests.size)   // one pass: write, then "done"
        kotlin.test.assertTrue("Chat: Mercury pricing" in llm.requests.first().messages.toString())
        kotlin.test.assertTrue(llm.requests.none { "Chat: New chat" in it.messages.toString() })
        // The "read" mark is a synced memory row, hidden from memory itself.
        kotlin.test.assertEquals(dev.ocapp.core.memory.Memory.Kind.Seen, repo.memory(mercury.id)?.kind)
        kotlin.test.assertTrue(repo.dirtyMemories().any { it.id == mercury.id })
        // Another device that synced the mark skips the chat.
        val server = FakeServer()
        dev.ocapp.core.sync.SyncEngine(repo, server).sync("11111111-1111-1111-1111-111111111111")
        val other = dev.ocapp.core.data.SqlChatRepository(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)
            .also { dev.ocapp.core.data.SqlChatRepository.createSchema(it) }, kotlinx.coroutines.Dispatchers.Unconfined)
        dev.ocapp.core.sync.SyncEngine(other, server).sync("11111111-1111-1111-1111-111111111111")
        val otherLlm = FakeLlm()
        dev.ocapp.core.memory.MemoryKeeper(this, other, other, { otherLlm }, { "m" }, { null }, { true }).catchUp(); kotlinx.coroutines.delay(100)
        kotlin.test.assertTrue(otherLlm.requests.isEmpty())
        kotlin.test.assertEquals(listOf("Mercury"), other.memories().filter { !it.isProfile }.map { it.title })
        kotlin.test.assertEquals("- Pricing: per seat, free reader tier", repo.memories().single { !it.isProfile }.body)
        keeper.catchUp(); kotlinx.coroutines.delay(100)
        kotlin.test.assertEquals(2, llm.requests.size)   // nothing new: no more calls
    }
}

class CoverageTest {
    @Test
    fun partialReadsSayWhatWasLeftOut() = kotlinx.coroutines.runBlocking {
        val repo = dev.ocapp.core.data.InMemoryChatRepository()
        val mem = dev.ocapp.core.memory.InMemoryMemoryRepository()
        val llm = FakeLlm(FakeLlm.Answer("done"))
        val q = dev.ocapp.core.model.Message(chatId = "c", parentId = null, role = dev.ocapp.core.model.Role.User, parts = listOf(dev.ocapp.core.model.Part.Text("Compare platforms")))
        val a = dev.ocapp.core.model.Message(chatId = "c", parentId = q.id, role = dev.ocapp.core.model.Role.Assistant,
            parts = listOf(dev.ocapp.core.model.Part.Text("x".repeat(12_000) + " Agreed: Android first.")), createdAt = q.createdAt + 1)
        dev.ocapp.core.memory.MemoryCurator(dev.ocapp.core.agent.AgentRunner(llm, dev.ocapp.core.tools.ToolRegistry(emptyList())), mem,
            dev.ocapp.core.memory.ChatTools.all(repo)).afterAnswer("m", null, "Platforms", listOf(q, a))
        val sent = llm.requests.first().messages.toString()
        kotlin.test.assertTrue(Regex("""Coverage: \d+% — you saw""").containsMatchIn(sent), sent.takeLast(600))
        kotlin.test.assertTrue("the rest of answer 1 after its first 8,000 characters" in sent, sent.takeLast(600))
        kotlin.test.assertTrue("Agreed: Android first" !in sent)   // not shown, and the model is told so
        val empty = dev.ocapp.core.memory.Coverage(0, 0, emptyList()).line("")
        kotlin.test.assertTrue(empty.startsWith("Coverage: 0%"))
    }
}

class AnswerPartsTest {
    @Test
    fun aMemoryPassThatSearchesOldChatsDoesNotHideTheAnswer() {
        val parts = listOf<Part>(
            Part.ToolCall("1", "memory_read", "{}"), Part.ToolResult("1", "memory_read", "x"),
            Part.Text("Mercury insulates axons."),
            Part.ToolCall("2", "chat_search", "{}"), Part.ToolResult("2", "chat_search", "x"),
            Part.ToolCall("3", "memory_write", "{}"), Part.ToolResult("3", "memory_write", "x"),
        )
        kotlin.test.assertEquals("Mercury insulates axons.", dev.ocapp.core.model.AnswerParts.answer(parts))
        kotlin.test.assertEquals(3, dev.ocapp.core.model.AnswerParts.memoryTail(parts))
    }
}

class NewTopicEvidenceTest {
    @Test
    fun oneOffQuestionsDontBecomeTopicsButRecurringSubjectsDo() = kotlinx.coroutines.runBlocking {
        val chats = dev.ocapp.core.data.InMemoryChatRepository()
        val mem = dev.ocapp.core.memory.InMemoryMemoryRepository()
        suspend fun chat(title: String, questions: Int) {
            val c = dev.ocapp.core.model.Chat(title = title, modelId = "m"); chats.upsertChat(c)
            var parent: String? = null
            repeat(questions) { i ->
                val q = dev.ocapp.core.model.Message(chatId = c.id, parentId = parent, role = dev.ocapp.core.model.Role.User, parts = listOf(Part.Text("q$i")))
                chats.upsertMessage(q); parent = q.id
            }
            chats.upsertChat(c.copy(activeLeafId = parent))
        }
        chat("Nerves", 1); chat("Auctions 1", 1); chat("Auctions 2", 1); chat("Long plan", 3)
        val write = MemoryTools.forCurator(mem, chats)[1]
        fun args(title: String, vararg seen: String, asked: Boolean = false) = kotlinx.serialization.json.buildJsonObject {
            put("title", title); put("content", "- x")
            if (asked) put("user_asked", true)
            put("seen_in", kotlinx.serialization.json.buildJsonArray { seen.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        }
        assertTrue(write.execute(args("Mercury biology", "Nerves")).isError)            // one question, one chat
        assertTrue(write.execute(args("Made up", "No such chat", "Nope")).isError)       // chats must exist
        assertTrue(!write.execute(args("Auctions", "Auctions 1", "Auctions 2")).isError) // two chats
        assertTrue(!write.execute(args("Plan", "Long plan")).isError)                    // three questions in one chat
        assertTrue(!write.execute(args("Asked", asked = true)).isError)
        assertTrue(!write.execute(args("Auctions")).isError)                             // existing topic: no evidence needed
        assertEquals(setOf("Auctions", "Plan", "Asked"), mem.memories().map { it.title }.toSet())
    }

    @Test
    fun howToAnswerGoesLastInTheSystemPrompt() {
        val profile = Memory.emptyProfile().copy(body = "## How to answer\n- Keep answers to 3-5 lines.\n\n## Facts\n- x")
        val prefs = dev.ocapp.core.memory.MemoryPrompt.answerPreferences(listOf(profile))!!
        assertTrue("Keep answers to 3-5 lines." in prefs && "## Facts" !in prefs, prefs)
    }
}

class HonestyGuardsTest {
    @Test
    fun tagsNameRealEntriesOrSayTheyArentInMemory() {
        val titles = listOf("About you", "Mercury", "Game theory self-study")
        val fix = { s: String -> dev.ocapp.core.memory.MemoryTags.fix(s, titles) }
        assertEquals("IST (memory: About you)", fix("IST (memory: your profile)"))
        assertEquals("x (memory: About you)", fix("x (memory: Facts)"))
        assertEquals("y (memory: Mercury)", fix("y (memory: Mercury for the core definition)"))
        assertEquals("z (memory: Mercury) (memory: About you)", fix("z (memory: Mercury, About you)"))
        assertEquals("w (not in memory: Pricing notes)", fix("w (memory: Pricing notes)"))
        assertEquals("v (memory: Game theory self-study)", fix("v (memory: game theory self-study)"))
    }

    @Test
    fun theProfileChangesOnlyOnTheUsersOwnWords() = kotlinx.coroutines.runBlocking {
        val chats = dev.ocapp.core.data.InMemoryChatRepository()
        val c = dev.ocapp.core.model.Chat(title = "t"); chats.upsertChat(c)
        listOf("How does mercury make nerve signals faster?", "I moved to Pune in October, not in Berlin anymore.").forEach {
            chats.upsertMessage(dev.ocapp.core.model.Message(chatId = c.id, parentId = null, role = dev.ocapp.core.model.Role.User, parts = listOf(Part.Text(it))))
        }
        val mem = dev.ocapp.core.memory.InMemoryMemoryRepository()
        val write = MemoryTools.forCurator(mem, chats)[1]
        fun args(quote: String?) = kotlinx.serialization.json.buildJsonObject {
            put("title", "About you"); put("content", "## Facts\n- x"); quote?.let { put("quote", it) }
        }
        assertTrue(write.execute(args(null)).isError)
        assertTrue(write.execute(args("How does mercury make nerve signals faster?")).isError)   // not about the user
        assertTrue(write.execute(args("I moved to Tokyo in October")).isError)                  // not what they said
        assertTrue(!write.execute(args("I moved to Pune in October")).isError)
    }
}

class MemoryTagCheckTest {
    @Test
    fun claimsTheEntryDoesntStateAreMarkedUnverified() = kotlinx.coroutines.runBlocking {
        val entries = listOf(Memory(title = "Mercury", body = "- Pricing: readers free, authors \$8/month."), Memory.emptyProfile().copy(body = "- Lives in Pune"))
        val text = "Readers are free and authors pay \$8 a month (memory: Mercury). The tiers were set in November (memory: Mercury).\n- You're in Pune (memory: Mercury)"
        val llm = FakeLlm(FakeLlm.Answer("""{"results":[{"i":1,"stated":true,"entry":"Mercury"},{"i":2,"stated":false,"entry":null},{"i":3,"stated":true,"entry":"About you"}]}"""))
        val out = dev.ocapp.core.memory.MemoryTagCheck(llm, "flash").check(text, entries, "chat")
        assertEquals(
            "Readers are free and authors pay \$8 a month (memory: Mercury). The tiers were set in November (unverified: Mercury).\n- You're in Pune (memory: About you)",
            out,
        )
        // A failed check leaves the answer as it was.
        val broken = dev.ocapp.core.memory.MemoryTagCheck(FakeLlm(FakeLlm.Answer("not json"), FakeLlm.Answer("still not")), "flash").check(text, entries, "chat")
        assertEquals(text, broken)
    }
}

class MemoryFollowsInstructionsTest {
    @Test
    fun theMemoryPassGetsTheUsersInstructionsAndTheAnswerIsMarkedFinishedFirst() = kotlinx.coroutines.runBlocking {
        val llm = FakeLlm(FakeLlm.Answer("A1"), FakeLlm.Answer("Nothing to save."))
        val mem = dev.ocapp.core.memory.InMemoryMemoryRepository()
        val conv = dev.ocapp.core.agent.Conversation(dev.ocapp.core.data.InMemoryChatRepository(),
            dev.ocapp.core.agent.AgentRunner(llm, dev.ocapp.core.tools.ToolRegistry(emptyList())), memory = mem, memoryCurated = true,
            instructions = { "Never save anything about my health." }) { "sys" }
        val chat = conv.newChat("m")
        val events = mutableListOf<dev.ocapp.core.agent.AgentEvent>()
        conv.send(chat.id, "Q1", onEvent = { events += it })
        kotlin.test.assertEquals(2, llm.requests.size)
        kotlin.test.assertTrue("Never save anything about my health." in llm.requests[1].messages.first().toString())
        kotlin.test.assertTrue(dev.ocapp.core.agent.AgentEvent.AnswerFinished in events)
    }
}
