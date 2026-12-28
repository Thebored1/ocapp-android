package dev.ocapp.core.memory

import dev.ocapp.core.agent.AgentConfig
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.data.ChatRepository
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.ToolRegistry
import dev.ocapp.core.tree.MessageTree
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps memory caught up with chats it hasn't learned from: chats from before memory existed, and
 * chats from before the curator's instructions last changed ([VERSION]). Runs by itself after
 * sync. Each chat is read once for the whole account: a synced [Memory.Kind.Seen] row marks it,
 * so other devices skip it. (New answers are handled inside the run by the chat's own model; see
 * Conversation.)
 */
class MemoryKeeper(
    private val scope: CoroutineScope,
    val repo: MemoryRepository,
    private val chats: ChatRepository,
    private val llm: () -> LlmClient?,
    /** The model that writes memory here: your default chat model. */
    private val model: () -> String?,
    private val effort: (String) -> String?,
    private val enabled: () -> Boolean,
    /** The user's instructions from Settings (any about memory apply to catch-up too). */
    private val instructions: () -> String? = { null },
) {
    /** Progress of a catch-up; null when not running. */
    data class Build(val done: Int, val total: Int, val current: String, val changed: Int)

    private val _build = MutableStateFlow<Build?>(null)
    val build: StateFlow<Build?> = _build.asStateFlow()

    /** Last background failure (shown in Settings); null when fine. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val lock = Mutex()
    private var job: Job? = null

    private fun curator(): Pair<MemoryCurator, String>? {
        val model = model() ?: return null
        val client = llm() ?: return null
        return MemoryCurator(AgentRunner(client, ToolRegistry(emptyList()), AgentConfig()), repo, ChatTools.all(chats), chats, instructions()) to model
    }

    /**
     * Learn from every chat memory hasn't seen yet, oldest first. Safe to call often: it returns
     * at once when nothing is waiting or a catch-up is already running.
     */
    fun catchUp() {
        if (job?.isActive == true || !enabled()) return
        job = scope.launch {
            val waiting = chats.chats().filter { it.deletedAt == null && !isSeen(it.id) }.sortedBy { it.createdAt }
                .mapNotNull { chat ->
                    val path = activePath(chat.id, chat.activeLeafId)
                    when {
                        // Nothing to learn from yet (no finished answer), or the user said not to.
                        path.none { it.role == dev.ocapp.core.model.Role.Assistant && it.status == dev.ocapp.core.model.MessageStatus.Complete } -> null
                        // Not recorded by request, or every answer came after memory ran inside each run: nothing to read.
                        dev.ocapp.core.agent.Conversation.memoryOffIn(path) -> null
                        path.filter { it.role == dev.ocapp.core.model.Role.Assistant }.all { it.createdAt >= IN_RUN_SINCE } -> null
                        else -> chat to path
                    }
                }
            if (waiting.isEmpty()) return@launch
            val (curator, model) = curator() ?: return@launch
            var changed = 0
            try {
                waiting.forEachIndexed { i, (chat, path) ->
                    if (!enabled()) return@launch
                    if (isSeen(chat.id)) return@forEachIndexed   // another device got to it meanwhile (synced)
                    _build.value = Build(i, waiting.size, chat.title.ifBlank { "Untitled" }, changed)
                    lock.withLock {
                        runCatching { curator.fromChat(model, effort(model), chat.title, path) }
                            .onSuccess { changed += it.size; markSeen(chat.id); _error.value = null }
                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; _error.value = "Catching up on ${chat.title}: ${it.message}" }
                    }
                }
            } finally {
                _build.value = null
            }
        }
    }

    fun stop() { job?.cancel() }

    private suspend fun isSeen(chatId: String) =
        repo.memory(chatId)?.let { it.kind == Memory.Kind.Seen && it.title == "v$VERSION" } == true

    private suspend fun markSeen(chatId: String) {
        val now = dev.ocapp.core.model.nowMillis()
        repo.upsertMemory(Memory(id = chatId, kind = Memory.Kind.Seen, title = "v$VERSION", createdAt = now, updatedAt = now))
    }

    private suspend fun activePath(chatId: String, leaf: String?) = MessageTree(chats.messages(chatId)).let { t ->
        t.pathTo(leaf?.takeIf { t[it] != null } ?: t.newestLeaf()?.id)
    }

    companion object {
        /** Bumped when the curator's instructions change enough that old chats are worth reading again. */
        const val VERSION = 3

        /** From here on (bccbefd, 2026-11-27) memory is updated inside every run under VERSION 2's instructions. */
        const val IN_RUN_SINCE = 1_795_802_054_000L
    }
}
