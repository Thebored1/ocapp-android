package dev.ocapp.core.agent

import dev.ocapp.core.data.ChatRepository
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tree.MessageTree
import dev.ocapp.core.tree.forkChat

/**
 * Chat operations on top of the message tree: send, edit (new branch), regenerate
 * (new branch), switch branch, fork. Nothing is overwritten in place.
 */
class Conversation(
    private val repo: ChatRepository,
    private val runner: AgentRunner,
    /** Summarizes long chats near the model's limit; null = trimming only. */
    private val compactor: Compactor? = null,
    /** Deep research (sub-agents on worker models); null = not available. */
    private val deep: DeepResearchSetup? = null,
    /** The current local time as shown to the model on each question; null = no time stamps. */
    private val sentAt: () -> String? = { null },
    /** Memory across chats (profile + topics); null = off. */
    private val memory: dev.ocapp.core.memory.MemoryRepository? = null,
    /**
     * True: after each answer the chat's own model updates memory in a short pass that belongs to
     * the same run (its steps show in the thoughts). The model then writes during the answer only on request.
     */
    private val memoryCurated: Boolean = false,
    /** Model that checks each memory tag against its entry (the helper model); null = the chat's own model. */
    private val tagCheckModel: () -> String? = { null },
    /** Model for the memory pass after each answer (the helper model); null = the chat's own model. */
    private val memoryModel: () -> String? = { null },
    /**
     * The user's instructions from Settings, read on every turn so edits apply to all chats from
     * their next message. Null: use the instructions saved in the chat (CLI, evals).
     */
    private val instructions: (() -> String?)? = null,
    /** The user's UTC offset in minutes, for scheduled tasks' local times; null = no task tools. */
    private val utcOffsetMinutes: (() -> Int)? = null,
    /** Where memory photos are kept; null = memory is text only. */
    private val photos: dev.ocapp.core.memory.PhotoStore? = null,
    /** Whether a model can see images (memory photos are attached for those). */
    private val seesImages: (String) -> Boolean = { false },
    /** Tools that act on the phone (Termux bridge); empty when it isn't paired. Added last, after every other tool. */
    private val actions: () -> List<dev.ocapp.core.tools.Tool> = { emptyList() },
    /** Builds the system prompt (the research prompt by default). */
    private val systemPrompt: () -> String,
) {
    suspend fun newChat(modelId: String?): Chat = Chat(modelId = modelId).also { repo.upsertChat(it) }

    suspend fun chat(chatId: String): Chat = requireNotNull(repo.chat(chatId)) { "Unknown chat $chatId" }

    suspend fun tree(chatId: String) = MessageTree(repo.messages(chatId))

    /** The conversation currently shown: root → active leaf. */
    suspend fun activePath(chatId: String): List<Message> {
        val chat = chat(chatId)
        val tree = tree(chatId)
        val leaf = chat.activeLeafId?.takeIf { tree[it] != null } ?: tree.newestLeaf()?.id
        return tree.pathTo(leaf)
    }

    suspend fun setModel(chatId: String, modelId: String) = touch(chat(chatId).copy(modelId = modelId))

    suspend fun rename(chatId: String, title: String) = touch(chat(chatId).copy(title = title))

    /** Append a user message to the active branch and run the agent. */
    suspend fun send(
        chatId: String, text: String,
        /** Photos and files sent with the question ([Part.Image] / [Part.File]). */
        attachments: List<Part> = emptyList(),
        onEvent: suspend (AgentEvent) -> Unit = {},
        /** Lets the UI ask for the answer now while this run is researching. */
        control: RunControl? = null,
    ): Message {
        val parent = activePath(chatId).lastOrNull()
        return askFrom(chatId, parent?.id, text, onEvent, attachments, control)
    }

    /**
     * Edit an earlier user message: the edit becomes a new sibling branch; the original is kept.
     * [attachments] replaces the original photos and files (null keeps them). [effort] is the thinking
     * level picked in the composer now (a level, or [AUTO_EFFORT]); null keeps the original's.
     */
    suspend fun edit(
        messageId: String, newText: String,
        onEvent: suspend (AgentEvent) -> Unit = {},
        control: RunControl? = null,
        attachments: List<Part>? = null,
        effort: String? = null,
    ): Message {
        val original = findMessage(messageId)
        require(original.role == Role.User) { "Only user messages can be edited" }
        val kept = original.parts.filterIsInstance<Part.RunSettings>()
        val settings = if (effort == null) kept else {
            // The level the edit should run at: saved on it only when it differs from the chat's before it.
            val before = reasoningEffortOf(original.parentId?.let { tree(original.chatId).pathTo(it) }.orEmpty())
            val e = effort.takeIf { (it.takeIf { x -> x != AUTO_EFFORT }) != before }
            val base = kept.firstOrNull() ?: Part.RunSettings()
            listOf(base.copy(reasoningEffort = e)).filter { it != Part.RunSettings() }
        }
        val media = attachments ?: original.parts.filter { it is Part.Image || it is Part.File }
        return askFrom(original.chatId, original.parentId, newText, onEvent, media + settings, control)
    }

    /** New reply to the same user message, as a sibling branch of [assistantMessageId]. */
    suspend fun regenerate(
        assistantMessageId: String,
        onEvent: suspend (AgentEvent) -> Unit = {},
        control: RunControl? = null,
        /** The thinking level picked in the composer now (a level, or [AUTO_EFFORT]); null = the chat's. */
        effort: String? = null,
    ): Message {
        val old = findMessage(assistantMessageId)
        require(old.role == Role.Assistant) { "Only assistant messages can be regenerated" }
        val userMsg = requireNotNull(old.parentId) { "Reply has no parent" }
        return reply(old.chatId, userMsg, onEvent, control, effort)
    }

    /**
     * Continue an answer that failed or was stopped, keeping the research steps that finished.
     * The step that was cut off (partial text, unanswered tool calls, the error) is redone.
     */
    suspend fun resume(
        assistantMessageId: String,
        onEvent: suspend (AgentEvent) -> Unit = {},
        control: RunControl? = null,
    ): Message {
        val m = findMessage(assistantMessageId)
        require(m.role == Role.Assistant) { "Only answers can be continued" }
        require(m.status == MessageStatus.Error || m.status == MessageStatus.Interrupted) { "This answer already finished" }
        val chat = chat(m.chatId)
        val model = requireNotNull(chat.modelId) { "Pick a model for this chat first" }
        val lastDone = m.parts.indexOfLast { it is Part.ToolResult || it is Part.Source }
        val draft = m.copy(parts = m.parts.take(lastDone + 1), status = MessageStatus.Streaming, updatedAt = nowMillis())
        repo.upsertMessage(draft)
        touch(chat.copy(activeLeafId = draft.id))
        val history = tree(m.chatId).pathTo(m.parentId)
        return withMemoryPass(runPrepared(model, history, draft, onEvent, control = control), model, onEvent)
    }

    /** Show the branch containing [messageId] (its newest leaf). */
    suspend fun switchTo(messageId: String): Chat {
        val m = findMessage(messageId)
        val leaf = tree(m.chatId).newestLeafUnder(m.id) ?: m
        return touch(chat(m.chatId).copy(activeLeafId = leaf.id))
    }

    /** Copy root → [messageId] into a new chat. */
    suspend fun fork(messageId: String): Chat {
        val m = findMessage(messageId)
        val fork = forkChat(chat(m.chatId), tree(m.chatId), messageId)
        repo.upsertChat(fork.chat)
        fork.messages.forEach { repo.upsertMessage(it) }
        return fork.chat
    }

    suspend fun delete(chatId: String) = touch(chat(chatId).copy(deletedAt = nowMillis()))

    private suspend fun askFrom(
        chatId: String, parentId: String?, text: String, onEvent: suspend (AgentEvent) -> Unit,
        attachments: List<Part> = emptyList(), control: RunControl? = null,
    ): Message {
        val chat = chat(chatId)
        val stamp = sentAt()?.let { listOf(Part.SentAt(it)) }.orEmpty()
        val user = Message(chatId = chatId, parentId = parentId, role = Role.User,
            parts = attachments.filterNot { it is Part.SentAt } + stamp + Part.Text(text))
        repo.upsertMessage(user)
        // Attached files go into memory whole (not in private chats or with memory off).
        memory?.takeIf { attachments.any { it is Part.File || it is Part.Image } }?.let { mem ->
            if (!memoryOffIn(tree(chatId).pathTo(user.id)))
                runCatching { dev.ocapp.core.memory.MemoryFiles.keep(mem, photos, attachments, chat.title.ifBlank { titleFrom(text) }) }
        }
        val firstName = attachments.firstNotNullOfOrNull { (it as? Part.File)?.name ?: (it as? Part.Image)?.name }
        touch(chat.copy(activeLeafId = user.id, title = chat.title.ifBlank { titleFrom(text.ifBlank { firstName.orEmpty() }) }))
        return reply(chatId, user.id, onEvent, control)
    }

    private suspend fun reply(
        chatId: String, userMessageId: String,
        onEvent: suspend (AgentEvent) -> Unit, control: RunControl? = null, effort: String? = null,
    ): Message {
        val chat = chat(chatId)
        val model = requireNotNull(chat.modelId) { "Pick a model for this chat first" }
        val history = tree(chatId).pathTo(userMessageId)
        val draft = Message(chatId = chatId, parentId = userMessageId, role = Role.Assistant, parts = emptyList(),
            modelId = model, status = MessageStatus.Streaming)
        repo.upsertMessage(draft)
        touch(chat.copy(activeLeafId = draft.id))
        return withMemoryPass(runPrepared(model, history, draft, onEvent, control = control, effortOverride = effort), model, onEvent)
    }

    /**
     * The memory pass after a finished answer, by the chat's own model (thinking lightly). Its
     * memory steps are added after the answer, so they show in the thoughts; a failed pass leaves
     * the answer as it was.
     */
    /** Every "(memory: X)" tag in the answer names a real entry, or says it isn't in memory (see MemoryTags). */
    private suspend fun withCheckedTags(result: Message, model: String, onEvent: suspend (AgentEvent) -> Unit): Message {
        val mem = memory ?: return result
        if (result.status != MessageStatus.Complete) return result
        if (result.parts.none { it is Part.Text && dev.ocapp.core.memory.MemoryTags.TAG.containsMatchIn(it.text) }) return result
        val entries = mem.memories()
        val titles = entries.map { it.title }
        // 1. Every tag names a real entry, or says it isn't in memory.
        var parts = result.parts.map { p -> if (p is Part.Text) Part.Text(dev.ocapp.core.memory.MemoryTags.fix(p.text, titles)) else p }
        // 2. Every tagged claim is one its entry states, or its tag says "unverified".
        if (parts.any { it is Part.Text && dev.ocapp.core.memory.MemoryTags.TAG.containsMatchIn(it.text) }) {
            val callId = "memory-tag-check-" + result.id
            onEvent(AgentEvent.ToolStarted(callId, "memory_tag_check", "Checking what the answer says memory holds"))
            val checker = dev.ocapp.core.memory.MemoryTagCheck(runner.llm, tagCheckModel() ?: model)
            parts = parts.map { p ->
                if (p is Part.Text && dev.ocapp.core.memory.MemoryTags.TAG.containsMatchIn(p.text)) Part.Text(checker.check(p.text, entries, result.chatId)) else p
            }
            val flagged = parts.sumOf { p -> if (p is Part.Text) p.text.split("(unverified:").size - 1 else 0 }
            onEvent(AgentEvent.ToolFinished(callId, "memory_tag_check",
                if (flagged == 0) "Memory tags checked" else "Memory tags checked: $flagged not stated by memory", false))
        }
        if (parts == result.parts) return result
        return result.copy(parts = parts, updatedAt = nowMillis()).also { repo.upsertMessage(it) }
    }

    private suspend fun withMemoryPass(unchecked: Message, model: String, onEvent: suspend (AgentEvent) -> Unit): Message {
        // The answer is written: the UI shows it as finished while memory is updated after it.
        if (unchecked.status == MessageStatus.Complete && memory != null) onEvent(AgentEvent.AnswerFinished)
        val result = withCheckedTags(unchecked, model, onEvent)
        val mem = memory ?: return result
        if (!memoryCurated || result.status != MessageStatus.Complete) return result
        val path = tree(result.chatId).pathTo(result.id)
        if (memoryOffIn(path)) return result
        // Bookkeeping runs on the helper model, so the chat's model only writes answers.
        val memModel = memoryModel()?.takeIf { it.isNotBlank() } ?: model
        val effort = deep?.effortFor?.invoke(memModel, DeepResearchSetup.USE_CHECK)
        val pass = try {
            dev.ocapp.core.memory.MemoryCurator(runner, mem, dev.ocapp.core.memory.ChatTools.all(repo), repo,
                if (instructions != null) instructions.invoke() else instructionsOf(path), photos) { latestPhotos(path) }.afterAnswer(memModel, effort, chat(result.chatId).title, path, onEvent)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return result
        }
        if (pass.parts.isEmpty() && pass.usage == null) return result
        val latest = repo.message(result.id) ?: result
        // The pass is filed under the model that ran it, apart from the answer's own model.
        val usage = pass.usage?.let { (latest.usage ?: dev.ocapp.core.model.Usage()).plusSub(memModel, it) } ?: latest.usage
        return latest.copy(parts = latest.parts + pass.parts, usage = usage, updatedAt = nowMillis()).also { repo.upsertMessage(it) }
    }

    /**
     * Run with the history the model should see (summary + trimmed old research, see [HistoryView]).
     * If the provider still says the request is too long, summarize harder once and continue.
     */
    private suspend fun runPrepared(
        model: String, rawHistory: List<Message>, draft: Message, onEvent: suspend (AgentEvent) -> Unit,
        overflowRetry: Boolean = true, control: RunControl? = null,
        /** A thinking level for this run only (a level, or [AUTO_EFFORT] for none); null = the chat's. */
        effortOverride: String? = null,
    ): Message {
        val brief = dev.ocapp.core.tools.BriefTool.briefOf(rawHistory)
        val mode = researchModeOf(rawHistory)
        val deepMode = deep != null && DeepResearchSetup.isDeep(mode)
        // A private chat: memory is neither read nor written, and earlier chats aren't searched.
        val mem = memory?.takeUnless { memoryOffIn(rawHistory) }
        val memorySection = mem?.let { "\n\n" + dev.ocapp.core.memory.MemoryPrompt.section(it.memories(), memoryCurated) }.orEmpty()
        val userInstructions = if (instructions != null) instructions.invoke()?.takeIf { it.isNotBlank() } else instructionsOf(rawHistory)
        val actionTools = actions()
        val base = systemPrompt() + (if (actionTools.isNotEmpty()) "\n\n" + Prompts.DEVICE else "") + memorySection
        val prefs = mem?.let { dev.ocapp.core.memory.MemoryPrompt.answerPreferences(it.memories()) }
        // The user's own instructions go last: they win over the built-in rules and over memory's "How to answer".
        val system = withInstructions(withBrief(if (deepMode) "$base\n\n${Prompts.deepLead(mode)}" else base, brief) + prefs?.let { "\n\n$it" }.orEmpty(), userInstructions)
        val history = compactor?.compactIfNeeded(model, system, rawHistory)?.let { summarized ->
            repo.upsertMessage(summarized)
            rawHistory.map { if (it.id == summarized.id) summarized else it }
        } ?: rawHistory
        // recall reads the full saved branch, including research trimmed from the model's view.
        val recall = dev.ocapp.core.tools.RecallTool { history }
        val effort = if (effortOverride != null) effortOverride.takeIf { it != AUTO_EFFORT } else reasoningEffortOf(history)
        // With sub-agents available the chat's model only orchestrates: no web tools of its own; research
        // goes to sub-agents on the sub-agent pool (larger budgets and a citation check in deep mode).
        val leadRunner = if (deep != null) runner.derive(runner.baseTools.filter { it.name != "web_search" && it.name != "web_fetch" },
            when {
                mode == DeepResearchSetup.MODE_MAX -> deep.maxLeadConfig
                deepMode -> deep.leadConfig
                else -> deep.quickLeadConfig
            }) else runner
        val result = leadRunner.run(model, system, HistoryView.project(history).let { if (HistoryView.foldsHistory(model)) HistoryView.fold(it) else it }, draft, onEvent, persist = { repo.upsertMessage(it) },
            extraTools = (listOf(recall, dev.ocapp.core.tools.BriefTool()) + mem?.let { (if (memoryCurated) dev.ocapp.core.memory.MemoryTools.forAnswer(it, photos, { latestPhotos(rawHistory) }, attachPhotos = seesImages(model))
                else dev.ocapp.core.memory.MemoryTools.all(it, photos, { latestPhotos(rawHistory) }, attachPhotos = seesImages(model))) + dev.ocapp.core.memory.ChatTools.all(repo) { draft.chatId } +
                utcOffsetMinutes?.let { off -> dev.ocapp.core.tasks.TaskTools.all(it, off) { draft.chatId } }.orEmpty() }.orEmpty() + if (deep != null) deepTools(deep, brief, draft.chatId, mode,
                listOfNotNull(dev.ocapp.core.memory.MemoryPrompt.howToAnswer(mem?.memories().orEmpty()), userInstructions).joinToString("\n\n").ifBlank { null })
                else emptyList()) + actionTools,
            requestExtra = effort?.let { kotlinx.serialization.json.buildJsonObject { put("reasoning_effort", kotlinx.serialization.json.JsonPrimitive(it)) } },
            control = control,
            photo = photos?.takeIf { mem != null && seesImages(model) }?.let { store -> { id: String -> store.cached(id) } })
        val overflow = result.status == MessageStatus.Error &&
            result.parts.filterIsInstance<Part.Error>().any { Compactor.isContextOverflow(it.message) }
        if (!overflow || !overflowRetry || compactor == null) return result
        val forced = compactor.compactIfNeeded(model, system, history, force = true) ?: return result
        repo.upsertMessage(forced)
        val shorter = history.map { if (it.id == forced.id) forced else it }
        val lastDone = result.parts.indexOfLast { it is Part.ToolResult || it is Part.Source }
        val retryDraft = result.copy(parts = result.parts.take(lastDone + 1), status = MessageStatus.Streaming, updatedAt = nowMillis())
        repo.upsertMessage(retryDraft)
        return runPrepared(model, shorter, retryDraft, onEvent, overflowRetry = false, control = control, effortOverride = effortOverride)
    }

    private fun deepTools(setup: DeepResearchSetup, brief: String?, chatId: String, mode: String?, answerStyle: String? = null): List<dev.ocapp.core.tools.Tool> {
        val fetch = runner.baseTools.filterIsInstance<dev.ocapp.core.tools.WebFetchTool>().firstOrNull()
        val agents = SubAgents(runner, setup, chatId, mode ?: DeepResearchSetup.MODE_QUICK)
        return listOfNotNull(
            ResearchTool(agents, setup, brief, answerStyle),
            CritiqueTool(agents, setup, brief),
            fetch?.takeIf { DeepResearchSetup.isDeep(mode) }?.let { VerifyCitationsTool(it, runner.llm, setup, chatId) },
        )
    }

    private suspend fun findMessage(id: String): Message = requireNotNull(repo.message(id)) { "Unknown message $id" }

    private suspend fun touch(chat: Chat): Chat = chat.copy(updatedAt = nowMillis()).also { repo.upsertChat(it) }

    companion object {
        /**
         * The user's own instructions in force on this branch: set on the first message, or applied
         * to an older chat later ("Use my instructions here"); the latest wins.
         */
        fun instructionsOf(path: List<Message>): String? =
            path.lastOrNull { m -> m.parts.any { it is Part.RunSettings && !it.instructions.isNullOrBlank() } }
                ?.parts?.filterIsInstance<Part.RunSettings>()?.firstNotNullOfOrNull { it.instructions?.takeIf(String::isNotBlank) }

        /** The built-in prompt, then the user's instructions (which win where they conflict on style). */
        fun withInstructions(system: String, instructions: String?): String =
            if (instructions.isNullOrBlank()) system
            else "$system\n\n# The user's instructions\nFollow these in every answer. They override everything above about style, length and format (including memory's notes on how to answer), " +
                "but never make up facts or sources to satisfy them.\n\n${instructions.trim()}"

        /** The chat's brief (kept by the model with update_brief) after everything else in the system prompt. */
        fun withBrief(system: String, brief: String?): String =
            if (brief.isNullOrBlank()) system
            else "$system\n\n# Brief for this chat (kept by you with update_brief; follow it, update it when it changes)\n\n$brief"

        /** True when the user asked for nothing from this chat to go into memory. */
        /** Photos in the user's latest message, for memory_add_photo. */
        fun latestPhotos(path: List<Message>): List<Part.Image> =
            path.lastOrNull { it.role == Role.User }?.parts?.filterIsInstance<Part.Image>().orEmpty()

        fun memoryOffIn(path: List<Message>): Boolean =
            path.any { m -> m.parts.any { it is Part.RunSettings && it.noMemory == true } }

        /** Private chats ("memory isn't read or saved") among [chats], for the lock in chat lists. */
        suspend fun privateChatIds(repo: ChatRepository, chats: List<Chat>): Set<String> =
            chats.filterTo(HashSet()) { memoryOffIn(repo.messages(it.id)) }.mapTo(HashSet()) { it.id }

        /** "quick", "deep" or "max": the research mode chosen latest on this branch (null = quick). */
        fun researchModeOf(path: List<Message>): String? =
            path.lastOrNull { m -> m.parts.any { it is Part.RunSettings && it.research != null } }
                ?.parts?.filterIsInstance<Part.RunSettings>()?.firstNotNullOfOrNull { it.research }

        /** Marks "back to the model's default" when the level is changed mid-chat. */
        const val AUTO_EFFORT = "auto"

        /**
         * The thinking level in force at the end of [path]: the latest one chosen on this branch
         * (set on the first message, or changed on a later one); null = the model's default.
         */
        fun reasoningEffortOf(path: List<Message>): String? =
            path.lastOrNull { m -> m.parts.any { it is Part.RunSettings && it.reasoningEffort != null } }
                ?.parts?.filterIsInstance<Part.RunSettings>()?.firstNotNullOfOrNull { it.reasoningEffort }
                ?.takeIf { it != AUTO_EFFORT }

        fun titleFrom(text: String): String {
            val line = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            return if (line.length <= 60) line else line.take(57).trimEnd() + "…"
        }
    }
}
