package dev.ocapp.core

import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.data.InMemoryChatRepository
import dev.ocapp.core.export.MarkdownExport
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.ToolRegistry
import dev.ocapp.core.tree.MessageTree
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ConversationTest {
    private fun setup(vararg replies: FakeLlm.Reply): Pair<Conversation, FakeLlm> {
        val llm = FakeLlm(*replies)
        return Conversation(InMemoryChatRepository(), AgentRunner(llm, ToolRegistry(listOf(EchoTool())))) { "sys" } to llm
    }

    @Test
    fun editsAndRegenerationsRunAtTheLevelPickedNow() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("A3"), FakeLlm.Answer("A4"))
        val chat = conv.newChat("m")
        val first = conv.send(chat.id, "Q", attachments = listOf(dev.ocapp.core.model.Part.RunSettings(reasoningEffort = "high")))
        fun effort() = llm.requests.last().extra?.get("reasoning_effort")?.toString()?.trim('"')
        assertEquals("high", effort())
        // Picked Max, then edited the question: the edit runs at Max and keeps it for the chat.
        val edited = conv.edit(first.parentId!!, "Q again", effort = "max")
        assertEquals("max", effort())
        assertEquals("max", Conversation.reasoningEffortOf(conv.activePath(chat.id)))
        // Regenerate with Auto: no level sent for that run.
        conv.regenerate(edited.id, effort = Conversation.AUTO_EFFORT)
        assertEquals(null, effort())
        // Nothing picked: the chat's own level.
        conv.regenerate(edited.id)
        assertEquals("max", effort())
    }

    @Test
    fun sendBuildsActivePathAndTitle() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "First question\nmore")
        conv.send(chat.id, "Second")
        val path = conv.activePath(chat.id)
        assertEquals(listOf("First question\nmore", "A1", "Second", "A2"), path.map { it.text })
        assertEquals("First question", conv.chat(chat.id).title)
        // Second request includes the first exchange.
        assertEquals(4, llm.requests[1].messages.size)   // system, user, assistant, user
    }

    @Test
    fun editCreatesBranchAndKeepsOriginal() = runTest {
        val (conv, _) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("B2"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        conv.send(chat.id, "Q2")
        val q2 = conv.activePath(chat.id)[2]
        conv.edit(q2.id, "Q2 edited")

        val path = conv.activePath(chat.id)
        assertEquals(listOf("Q1", "A1", "Q2 edited", "B2"), path.map { it.text })
        val tree = conv.tree(chat.id)
        assertEquals(2 to 2, tree.siblingPosition(path[2].id))
        // Switch back to the original branch.
        conv.switchTo(q2.id)
        assertEquals(listOf("Q1", "A1", "Q2", "A2"), conv.activePath(chat.id).map { it.text })
    }

    @Test
    fun recallOnlySeesTheCurrentChat() = runTest {
        val (conv, _) = setup(
            FakeLlm.Answer("A1"),
            FakeLlm.Calls(listOf(call("r", "recall", """{"query":"alpha confidential"}"""))),
            FakeLlm.Answer("B1"),
        )
        val a = conv.newChat("m")
        conv.send(a.id, "alpha confidential")
        val b = conv.newChat("m")
        val msg = conv.send(b.id, "beta ordinary")
        val out = msg.parts.filterIsInstance<Part.ToolResult>().single().output
        assertTrue("Nothing in this chat matches" in out, out)
    }

    @Test
    fun editReplacesAttachmentsAndKeepsSettings() = runTest {
        val (conv, _) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("B1"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q", attachments = listOf(
            Part.File("old.pdf", "application/pdf", "old text"),
            Part.RunSettings(research = "deep"),
        ))
        val q = conv.activePath(chat.id).first { it.role == Role.User }
        val replacement = Part.File("new.pdf", "application/pdf", "new text")
        conv.edit(q.id, "Q edited", attachments = listOf(replacement))

        val edited = conv.activePath(chat.id).first { it.role == Role.User }
        assertEquals(listOf("new.pdf"), edited.parts.filterIsInstance<Part.File>().map { it.name })
        assertEquals("new text", edited.parts.filterIsInstance<Part.File>().single().text)
        assertEquals("deep", edited.parts.filterIsInstance<Part.RunSettings>().single().research)
        assertEquals("Q edited", edited.text)
    }

    @Test
    fun regenerateAddsSiblingReply() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("v1"), FakeLlm.Answer("v2"))
        val chat = conv.newChat("m")
        val first = conv.send(chat.id, "Q")
        conv.regenerate(first.id)
        val path = conv.activePath(chat.id)
        assertEquals("v2", path.last().text)
        assertEquals(2 to 2, conv.tree(chat.id).siblingPosition(path.last().id))
        // The regenerate request must not contain the old reply.
        assertEquals(2, llm.requests[1].messages.size)
    }

    @Test
    fun forkCopiesPathWithNewIds() = runTest {
        val (conv, _) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("F"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        conv.send(chat.id, "Q2")
        val a1 = conv.activePath(chat.id)[1]
        val fork = conv.fork(a1.id)
        assertEquals(chat.id, fork.forkedFromChatId)
        assertEquals(a1.id, fork.forkedFromMessageId)
        val forkPath = conv.activePath(fork.id)
        assertEquals(listOf("Q1", "A1"), forkPath.map { it.text })
        assertNotEquals(a1.id, forkPath[1].id)
        assertEquals(forkPath[0].id, forkPath[1].parentId)
        // Continuing the fork doesn't touch the original.
        conv.send(fork.id, "Fork Q")
        assertEquals(4, conv.activePath(chat.id).size)
        assertEquals(4, conv.activePath(fork.id).size)
    }

    @Test
    fun resumeKeepsFinishedStepsAndRedoesTheBrokenOne() = runTest {
        val (conv, llm) = setup(
            FakeLlm.Calls(listOf(call("1", "echo", """{"q":"x"}"""))),
            FakeLlm.Fail(LlmHttpException(401, "key revoked"), afterText = "Half an ans"),   // not retryable → error
            FakeLlm.Answer("Full answer."),
        )
        val chat = conv.newChat("m")
        val failed = conv.send(chat.id, "Q")
        assertEquals(dev.ocapp.core.model.MessageStatus.Error, failed.status)

        val resumed = conv.resume(failed.id)
        assertEquals(dev.ocapp.core.model.MessageStatus.Complete, resumed.status)
        assertEquals(failed.id, resumed.id)                                   // same message, continued
        assertEquals(1, resumed.parts.count { it is Part.ToolResult })        // finished step kept, not rerun
        assertTrue(resumed.parts.none { it is Part.Error })
        assertEquals("Full answer.", resumed.text)                            // partial text dropped
        // The resumed request carries the earlier tool result.
        assertTrue(llm.requests.last().messages.any { it.toString().contains("echo:x") })
    }

    @Test
    fun treeNewestLeafAndIgnoresDeleted() {
        val r = Message(id = "r", chatId = "c", parentId = null, role = Role.User, parts = listOf(Part.Text("r")), createdAt = 1)
        val a = Message(id = "a", chatId = "c", parentId = "r", role = Role.Assistant, parts = emptyList(), createdAt = 2)
        val b = Message(id = "b", chatId = "c", parentId = "r", role = Role.Assistant, parts = emptyList(), createdAt = 3)
        val bDeletedChild = Message(id = "x", chatId = "c", parentId = "b", role = Role.User, parts = emptyList(), createdAt = 4, deletedAt = 5)
        val tree = MessageTree(listOf(r, a, b, bDeletedChild))
        assertEquals("b", tree.newestLeafUnder("r")!!.id)
        assertEquals(listOf("r", "b"), tree.pathTo("b").map { it.id })
        assertEquals(1 to 2, tree.siblingPosition("a"))
    }

    @Test
    fun markdownExportOfToolRun() = runTest {
        val (conv, _) = setup(
            FakeLlm.Calls(listOf(call("1", "echo", """{"q":"x"}"""))),
            FakeLlm.Answer("The answer is [x](https://example.com)."),
        )
        val chat = conv.newChat("m")
        conv.send(chat.id, "What is x?")
        val md = MarkdownExport.export(conv.chat(chat.id), conv.activePath(chat.id))
        assertTrue(md.startsWith("# What is x?"))
        assertTrue("**You**" in md && "What is x?" in md)
        assertTrue("- Echoed x" in md)                                  // research step
        assertTrue("The answer is [x](https://example.com)." in md)
        assertTrue("`m`" in md)
    }

    @Test
    fun thinkingLevelFromTheFirstMessageGoesWithEveryTurn() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("A1b"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1", attachments = listOf(Part.RunSettings(reasoningEffort = "low")))
        conv.send(chat.id, "Q2")
        assertEquals(listOf("low", "low"), llm.requests.map { it.extra?.get("reasoning_effort")?.toString()?.trim('"') })
        // Editing the first question keeps the chat's level.
        conv.edit(conv.activePath(chat.id).first().id, "Q1 edited")
        assertEquals("low", llm.requests.last().extra?.get("reasoning_effort")?.toString()?.trim('"'))
        // The settings part isn't sent as content.
        assertTrue(llm.requests.first().messages.toString().contains("Q1") && !llm.requests.first().messages.toString().contains("run_settings"))
    }

    @Test
    fun noLevelMeansNoField() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A"))
        conv.send(conv.newChat("m").id, "Q")
        assertEquals(null, llm.requests.single().extra)
    }

    @Test
    fun eachQuestionCarriesItsOwnSendTime() = runTest {
        val llm = FakeLlm(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"))
        var now = "Wed 25 Nov 2026, 14:32 IST (GMT+5:30)"
        val conv = Conversation(InMemoryChatRepository(), AgentRunner(llm, ToolRegistry(emptyList())), sentAt = { now }) { "sys" }
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        now = "Thu 26 Nov 2026, 09:00 IST (GMT+5:30)"
        conv.send(chat.id, "Q2")
        val second = llm.requests.last().messages.toString()
        // The first question keeps its original stamp, so the cached prefix doesn't change.
        assertTrue(second.contains("[Sent Wed 25 Nov 2026, 14:32 IST (GMT+5:30)]\\n\\nQ1"), second)
        assertTrue(second.contains("[Sent Thu 26 Nov 2026, 09:00 IST (GMT+5:30)]\\n\\nQ2"), second)
        assertEquals(llm.requests.first().messages[1], llm.requests.last().messages[1])
    }

    @Test
    fun instructionsFromTheFirstMessageJoinTheSystemPrompt() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1", attachments = listOf(Part.RunSettings(instructions = "Answer in French.")))
        conv.send(chat.id, "Q2")
        llm.requests.forEach { r ->
            val system = r.messages.first().toString()
            assertTrue(system.startsWith("{\"role\":\"system\",\"content\":\"sys") && system.contains("Answer in French."), system)
        }
        assertEquals(null, llm.requests.first().extra)   // no thinking level chosen
    }

    @Test
    fun thinkingLevelCanChangeMidChat() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("A3"), FakeLlm.Answer("A4"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1", attachments = listOf(Part.RunSettings(reasoningEffort = "low")))
        conv.send(chat.id, "Q2", attachments = listOf(Part.RunSettings(reasoningEffort = "high")))
        conv.send(chat.id, "Q3")
        conv.send(chat.id, "Q4", attachments = listOf(Part.RunSettings(reasoningEffort = Conversation.AUTO_EFFORT)))
        assertEquals(listOf("low", "high", "high", null),
            llm.requests.map { it.extra?.get("reasoning_effort")?.toString()?.trim('"') })
    }

    @Test
    fun instructionsCanBeAppliedToAnOlderChat() = runTest {
        val (conv, llm) = setup(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("A3"))
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        conv.send(chat.id, "Q2", attachments = listOf(Part.RunSettings(instructions = "Be brief.")))
        conv.send(chat.id, "Q3")
        val systems = llm.requests.map { it.messages.first().toString() }
        assertTrue(!systems[0].contains("Be brief."))
        assertTrue(systems[1].contains("Be brief.") && systems[2].contains("Be brief."))
    }

    @Test
    fun settingsInstructionsApplyLiveToEveryChatAndGoLast() = runTest {
        val llm = FakeLlm(FakeLlm.Answer("A1"), FakeLlm.Answer("A2"), FakeLlm.Answer("A3"))
        var current: String? = "Be brief."
        val mem = dev.ocapp.core.memory.InMemoryMemoryRepository()
        mem.upsertMemory(dev.ocapp.core.memory.Memory.emptyProfile().copy(body = "## How to answer\n- Long, detailed answers."))
        val conv = Conversation(InMemoryChatRepository(), AgentRunner(llm, ToolRegistry(listOf(EchoTool()))), memory = mem,
            instructions = { current }) { "sys" }
        val chat = conv.newChat("m")
        // Saved in the chat by an older version: ignored, Settings win.
        conv.send(chat.id, "Q1", attachments = listOf(Part.RunSettings(instructions = "Answer in French.")))
        current = "Answer in German."
        conv.send(chat.id, "Q2")
        current = null
        conv.send(chat.id, "Q3")
        val systems = llm.requests.map { it.messages.first().toString() }
        assertTrue(systems[0].contains("Be brief.") && !systems[0].contains("French"), systems[0])
        assertTrue(systems[1].contains("Answer in German.") && !systems[1].contains("Be brief."), systems[1])
        assertTrue(systems[1].indexOf("Answer in German.") > systems[1].indexOf("Long, detailed answers."), systems[1])
        assertTrue(!systems[2].contains("# The user's instructions"), systems[2])
    }

    @Test
    fun theBriefStaysInTheSystemPromptForLaterTurns() = runTest {
        val (conv, llm) = setup(
            FakeLlm.Calls(listOf(call("b1", "update_brief", """{"brief":"Goal: motion system. Rejected: Remotion listicles."}"""))),
            FakeLlm.Answer("A1"),
            FakeLlm.Answer("A2"),
        )
        val chat = conv.newChat("m")
        conv.send(chat.id, "Q1")
        conv.send(chat.id, "Q2")
        val laterSystem = llm.requests.last().messages.first().toString()
        assertTrue(laterSystem.contains("Rejected: Remotion listicles."), laterSystem.takeLast(200))
        assertTrue(!llm.requests.first().messages.first().toString().contains("Remotion"))
    }
}
