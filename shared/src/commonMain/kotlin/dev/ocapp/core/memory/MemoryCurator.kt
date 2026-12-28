package dev.ocapp.core.memory

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.data.ChatSearch
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Keeps memory up to date in the background: after an answer (the latest exchange) or for a
 * whole earlier chat ("Build from my chats"). Runs on the helper model with the memory tools only.
 */
class MemoryCurator(
    private val runner: AgentRunner,
    private val repo: MemoryRepository,
    /** Looking into earlier chats (chat_search / chat_read) when memory is missing something. */
    private val chatTools: List<dev.ocapp.core.tools.Tool> = emptyList(),
    /** The user's chats, so a new topic's evidence can be checked (null = no check, e.g. tests). */
    private val chats: dev.ocapp.core.data.ChatRepository? = null,
    /** The user's instructions from Settings: any about what memory keeps or never keeps apply here. */
    private val instructions: String? = null,
    /** Where memory photos go; null = the pass can't keep photos. */
    private val photos: PhotoStore? = null,
    /** Photos in the user's latest message. */
    private val latestPhotos: suspend () -> List<Part.Image> = { emptyList() },
) {

    /** What a pass did: the entries it saved or changed, its memory tool calls and results, and what it spent. */
    data class Pass(val changed: List<String>, val parts: List<Part>, val usage: dev.ocapp.core.model.Usage?) {
        companion object { val NONE = Pass(emptyList(), emptyList(), null) }
    }

    /**
     * After an answer: learn from the latest exchange. [onEvent] gets the pass's tool steps
     * ("Saving to memory: Mercury") so the chat can show them while they run.
     */
    suspend fun afterAnswer(
        model: String, effort: String?, chatTitle: String, path: List<Message>,
        onEvent: suspend (dev.ocapp.core.agent.AgentEvent) -> Unit = {},
    ): Pass {
        val answer = path.lastOrNull { it.role == Role.Assistant && it.status == MessageStatus.Complete } ?: return Pass.NONE
        val question = path.lastOrNull { it.role == Role.User && it.createdAt <= answer.createdAt } ?: return Pass.NONE
        val title = chatTitle.ifBlank { "untitled" }
        val turns = Turn.of(path.takeWhile { it.id != question.id })
        val shown = ArrayList<Turn.Shown>()
        // The latest exchange in full up to these sizes; earlier questions as one-line reminders.
        turns.filter { it.question }.takeLast(4).forEach { shown += it.show(300) }
        val q = Turn(turns.count { it.question } + 1, true, question.text).show(3_000)
        val a = Turn(q.turn.n, false, ChatSearch.visibleText(answer)).show(8_000)
        // Earlier turns were handled by the passes after them: only the latest exchange counts here,
        // so the pass doesn't page through the whole chat again on every answer.
        val coverage = Coverage.of(listOf(q.turn, a.turn), listOf(q, a))
        val convo = buildString {
            append("Chat: ").append(title).append("\n\n")
            val earlier = shown.filter { it.turn.n < q.turn.n }
            if (earlier.isNotEmpty()) append("Earlier questions in this chat:\n").append(earlier.joinToString("\n") { "- " + it.text }).append("\n\n")
            append("Latest question:\n").append(q.text).append("\n\n")
            val images = question.parts.filterIsInstance<Part.Image>()
            if (images.isNotEmpty() && photos != null) append("Photos in the latest question (keep one with ${MemoryTools.ADD_PHOTO} only if the user asked " +
                "to remember it, or it's lasting reference material for a subject they keep):\n")
                .append(images.mapIndexed { i, img -> "${i + 1}. ${img.name}" + (if (img.width > 0) " (${img.width}×${img.height})" else "") }.joinToString("\n")).append("\n\n")
            append("Answer:\n").append(a.text).append("\n\n")
            append("Earlier turns of this chat were already handled by the memory passes after them; work from the latest exchange. ")
            append("Read earlier parts with ${ChatTools.READ} (title \"$title\") only if the latest exchange can't be understood without them.\n")
            append(coverage.line("Read the rest of the latest exchange with ${ChatTools.READ} (title \"$title\", offset) before writing anything that depends on it."))
        }
        return run(model, effort, "This exchange just happened.", convo, onEvent)
    }

    /** Learn from a whole chat (oldest first, trimmed to fit, with what was left out stated). */
    suspend fun fromChat(model: String, effort: String?, chatTitle: String, path: List<Message>): List<String> {
        val turns = Turn.of(path)
        if (turns.none { !it.question }) return emptyList()
        val title = chatTitle.ifBlank { "untitled" }
        // Keep the first question (what the chat is about) and as much of the end as fits.
        val budget = 30_000
        val first = turns.first().show(2_000)
        val kept = ArrayList<Turn.Shown>()
        var size = first.text.length
        for (t in turns.drop(1).asReversed()) {
            val sh = t.show(if (t.question) 2_000 else 4_000)
            if (size + sh.text.length > budget) break
            kept += sh; size += sh.text.length
        }
        val shown = listOf(first) + kept.asReversed()
        val coverage = Coverage.of(turns, shown)
        val body = buildString {
            shown.forEachIndexed { i, sh ->
                if (i == 1 && sh.turn.n > first.turn.n + 1) append("[… turns ${first.turn.n + 1}–${sh.turn.n - 1} left out: see coverage below …]\n\n")
                append(if (sh.turn.question) "## Question ${sh.turn.n}\n" else "## Answer ${sh.turn.n}\n").append(sh.text).append("\n\n")
            }
            append(coverage.line("Read the parts that may matter with ${ChatTools.READ} (title \"$title\", offset) before writing anything about them."))
        }
        return run(model, effort, "This is an earlier chat with the user.", "Chat: $title\n\n$body").changed
    }

    private suspend fun run(
        model: String, effort: String?, what: String, conversation: String,
        onEvent: suspend (dev.ocapp.core.agent.AgentEvent) -> Unit = {},
    ): Pass {
        val memories = repo.memories()
        val input = buildString {
            append(what).append(" Update memory from it if anything lasting came up.\n\n")
            append(MemoryPrompt.contents(memories)).append("\n\n")
            memories.filter { it.kind == Memory.Kind.File && it.group.isBlank() }.takeIf { it.isNotEmpty() }?.let { files ->
                append("# Files to file\n").append(files.joinToString("\n") { "- \"${it.title}\" — ${it.summary}" }).append("\n\n")
            }
            append("# Conversation\n\n").append(conversation)
        }
        val user = Message(chatId = "memory", parentId = null, role = Role.User, parts = listOf(Part.Text(input)))
        val draft = Message(chatId = "memory", parentId = user.id, role = Role.Assistant, parts = emptyList(), modelId = model, status = MessageStatus.Streaming)
        val sub = runner.derive(MemoryTools.forCurator(repo, chats, photos, latestPhotos) + chatTools, AgentConfig(maxSteps = 8, maxToolCalls = 8, maxFreeCalls = 12, maxFreeSteps = 8, retryBaseDelayMs = 2_000))
        val extra = effort?.let { buildJsonObject { put("reasoning_effort", JsonPrimitive(it)) } }
        // Only tool steps reach the chat: the pass's own words ("done") aren't part of the answer.
        val forward: suspend (dev.ocapp.core.agent.AgentEvent) -> Unit = { ev ->
            if (ev is dev.ocapp.core.agent.AgentEvent.ToolStarted || ev is dev.ocapp.core.agent.AgentEvent.ToolFinished) onEvent(ev)
        }
        val system = instructions?.takeIf { it.isNotBlank() }?.let {
            "$PROMPT\n\n# The user's instructions\nThe user's standing instructions for the assistant. Follow any that say what memory " +
                "should keep or never keep, or how to write it; they win over the rules above. Ignore the rest (they're about answers).\n\n${it.trim()}"
        } ?: PROMPT
        val result = sub.run(model, system, listOf(user), draft, onEvent = forward, requestExtra = extra)
        val changed = result.parts.filterIsInstance<Part.ToolResult>()
            .filter { !it.isError && (it.summary.startsWith("Saved") || it.summary.startsWith("Updated")) }
            .map { it.summary.substringAfter(": ") }.distinct()
        // Keep the calls that did something, and the reads behind them, so the thoughts show the pass.
        val results = result.parts.filterIsInstance<Part.ToolResult>().associateBy { it.callId }
        val parts = result.parts.filter { p ->
            when (p) {
                is Part.ToolCall -> results[p.id] != null
                is Part.ToolResult -> true
                else -> false
            }
        }
        return Pass(changed, parts, result.usage)
    }


    companion object {
        val PROMPT = """
            You keep the long-term memory of an AI research assistant for one user, so later chats can pick up where earlier ones left off.
            Memory has the user's profile ("${Memory.PROFILE_TITLE}") and topics. You'll see the profile, the index of topics and a conversation.

            Every change to the profile needs quote: the user's own words, copied exactly from one of their messages, where they talk about themselves or how they want answers. A question about something else is never ground for the profile.

            Profile: always exactly three sections, in this order. If one is missing (older profiles have only facts), add it now.
            ## How to answer
            Standing preferences for every answer, as short imperative lines: length, format, tone, depth, how to teach, what not to do (e.g. "Keep answers to 3-5 lines unless asked for depth."). Only what the user asked for or clearly reacted to; the newest wins, so replace a preference they changed. This section is applied to every answer word for word.
            ## Facts
            What the user has stated or clearly shown about themselves: background and field, projects and goals, tools and sources they use or distrust, standing constraints. Not their questions, not one-off requests.
            ## Candid take
            Your own blunt read of them, as an honest colleague would put it, not flattery: how they think and decide, strengths, blind spots and recurring mistakes, where they over- or under-reach, what they push back on, what actually helps them. Ground each point in something they did in the conversations; say when the evidence is thin. This is your view: revise it freely, sharpen it, reverse a point or drop it when new conversations show otherwise. Write at least three points once there is anything to go on.

            Topics: one per subject they keep working on over time (e.g. "Mercury", "Game theory"), not one per chat. Keep what the user is trying to find out, conclusions reached with the key evidence and best sources (with URLs), numbers worth keeping, open questions, what was ruled out or rejected, and where things were left. Add to an existing topic when the subject matches (read it first); to create a topic, give the evidence (user_asked, or seen_in with the chat titles where it came up: two chats, or three questions in one) or it is refused; create one only for a subject worth coming back to, with a short title and a one-line summary. A single question or one-off request (a fact looked up once, a call to schedule, a definition) is not a topic: save nothing for it unless it changes something lasting.

            Groups: every topic and file is filed in a group, a broad area of the user's life or work that several entries belong to (a product they build, a course, their money, a hobby). You name the groups. Reuse an existing group whenever one fits (see the index); create a new one only for a genuinely new area, with a short plain name ("Mercury", "University", "Money", "Music"). Never one group per topic, never a "Misc". Give the group when you create a topic (memory_write's group); move entries with memory_move when they're filed wrong or a group should be renamed or merged. Sub-entries ("Topic / Part") stay in their topic's group, one level deep only.

            Core invariants: the topic "Core invariants" goes in full into every chat, so the model never has to look it up. It holds only hard rules the user locked that a design, schema or plan must never break (what is the source of truth, what is a disposable cache, identity and storage rules), one short line each, prefixed with the project ("Mercury: …"); at most 1,200 characters. Add a rule only when the user locks it or confirms one; change or remove it when they do. Keep the reasoning and history in the project's own topic, not here.

            Files: every file and photo the user attaches is kept whole in memory as a file entry, listed under "Files to file" when it isn't filed yet. File each one in the group it belongs to with memory_move (and a clearer title if its name says nothing). Don't copy a file's contents into a topic or summarise it there: the file itself is what's remembered, and anyone can read it in full with memory_read. A topic may point to it by title ("see the file 'spec.md'").

            What you saw: the conversation ends with a Coverage line saying how much of it you were shown. Never write memory about anything you didn't see. If part of what you're working from was cut (the end of a long answer), read it with chat_read first; if you can't, write only what you saw. Don't re-read parts of a chat that earlier passes already handled.

            How to write:
            - Write about the user as "you" (the profile is titled "About you"); never assume their gender. If older text says "he", "she" or "the user", rewrite it that way when you touch the entry.
            - Read an entry with memory_read before changing it. Use memory_edit for small additions or corrections; use memory_write to create an entry or to rewrite one, keeping everything still true.
            - Keep big topics organized with ## sections. When a topic is full, or a section has grown into a subject of its own, move it out with memory_split (it becomes "Topic / Section"); put new detail in the sub-entry it belongs to. Never cut true facts to make room.
            - Memory is a current picture, not a log. When something changed (a decision reversed, a view revised, a goal dropped, a number updated), change the entry so it says what's true now: rewrite or delete the old point rather than adding a contradicting one. Note the change only when the history matters ("switched from X to Y in 2026-11 because …").
            - Shape each entry the way it reads best: bullets, short paragraphs, a table, headings. Keep it tight: merge repeats and cut what no longer matters.
            - Date facts that can change ("as of 2026-11").
            - If the user corrected something, fix it in memory: replace the wrong point, don't keep both.
            - When the user rejects a suggestion ("no", "don't suggest X again", "we're not doing that"), record it under the topic as rejected, with their reason, so it isn't suggested again.
            - If a new topic is refused as a one-off, save nothing: don't put that content into some other topic instead. A topic only ever holds its own subject.
            - Keep look-alike subjects apart: the same word can name different things (a product called "Mercury" vs Mercury the planet). Only add to a topic what is about that topic's subject; when unsure, make a separate topic or skip it.
            - Never store passwords, keys, ID or account numbers, health details they didn't ask you to keep, or private details about other people.
            - If the latest exchange depends on something memory should already hold but doesn't (an earlier decision, a project the user clearly worked on before), you may check earlier chats with chat_search and chat_read to fill that gap. Don't read chats otherwise.
            - Don't draw conclusions about the user from one question: a single question shows what they asked, not who they are.
            - A question alone records nothing: don't write that something is undecided, unknown or wasn't discussed just because the user asked about it. Record only what the user said, decided or asked you to keep.
            - If the user asked to remember or change something in the latest exchange, do it now (evidence user_asked): the answering model only reads memory, so saving it is your job.
            - If nothing lasting came up, change nothing. Most exchanges add nothing; that's normal.

            When you're finished, reply with one word: done.
        """.trimIndent()
    }
}
