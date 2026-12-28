package dev.ocapp.core.memory

import dev.ocapp.core.model.newId
import dev.ocapp.core.model.nowMillis
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * Something the models remember across chats: the user's profile ("About you") or a topic
 * (Mercury, Game theory, ...). The body is free-form Markdown; whoever writes it (a model or the
 * user) decides its shape: bullets, paragraphs, tables.
 */
@Serializable
data class Memory(
    val id: String = newId(),
    val kind: Kind = Kind.Topic,
    val title: String,
    /** One line saying what the entry holds; the models see it in their index of topics. */
    val summary: String = "",
    val body: String = "",
    /**
     * The group it's filed in: a broad area of the user's life or work ("Mercury", "University",
     * "Money"), named by the model. Empty: not filed yet. The profile has none.
     */
    val group: String = "",
    val createdAt: Long = nowMillis(),
    val updatedAt: Long = createdAt,
    val deletedAt: Long? = null,
) {
    /**
     * [Seen]: not memory, a synced note that memory has learned from the chat with this id
     * (title = the curator version), so no device reads that chat again.
     */
    /** [Task]: a scheduled task (see dev.ocapp.core.tasks), not memory either. */
    /** [File]: a file the user attached, kept whole (text in the body, or a photo reference). */
    enum class Kind { Profile, Topic, Seen, Task, File;
        val wire get() = name.lowercase()
        companion object { fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: Topic }
    }

    val isProfile get() = kind == Kind.Profile
    /** The short "Core invariants" topic: shown in full in every chat's prompt, never only in the index. */
    val isCore get() = kind == Kind.Topic && title.equals(CORE_TITLE, ignoreCase = true)

    companion object {
        /** Local id of the one profile (on the server it's the user's own id). */
        const val PROFILE_ID = "profile"
        const val PROFILE_TITLE = "About you"
        /** Hard rules that must hold in every answer (architecture, data ownership), always in the prompt. */
        const val CORE_TITLE = "Core invariants"
        /** Kept small on purpose (~250 tokens): one line per rule, detail stays in the project's topic. */
        const val MAX_CORE = 1_200

        fun emptyProfile(now: Long = nowMillis()) = Memory(id = PROFILE_ID, kind = Kind.Profile, title = PROFILE_TITLE, summary = "Who you are and how you like answers", body = "", createdAt = now, updatedAt = now)
    }
}

/** Where memories live (SQLite on the phone, in memory + sync on the site and in tests). */
interface MemoryRepository {
    /** Live entries (not deleted): the profile first, then topics by latest change. */
    suspend fun memories(): List<Memory>
    fun observeMemories(): Flow<List<Memory>>
    suspend fun memory(id: String): Memory?
    suspend fun upsertMemory(memory: Memory)
    /** Scheduled tasks (kind [Memory.Kind.Task], not deleted), newest first; not part of [memories]. */
    suspend fun tasks(): List<Memory> = emptyList()
    fun observeTasks(): Flow<List<Memory>> = kotlinx.coroutines.flow.flowOf(emptyList())
    /** Deleted topics and tasks (most recently deleted first), for the Deleted screen. */
    suspend fun deletedMemories(): List<Memory> = emptyList()
}

/** Deleted topics and tasks, newest deletion first (the profile is cleared, never deleted). */
fun Collection<Memory>.deletedOnly(): List<Memory> = filter { it.deletedAt != null && (it.kind == Memory.Kind.Topic || it.kind == Memory.Kind.Task || it.kind == Memory.Kind.File) }
    .sortedByDescending { it.deletedAt }

/** The profile, or an empty one if nothing was saved yet. */
suspend fun MemoryRepository.profile(): Memory = memory(Memory.PROFILE_ID)?.takeIf { it.deletedAt == null } ?: Memory.emptyProfile()

/** Live entries in display order. */
fun Collection<Memory>.ordered(): List<Memory> = filter { it.deletedAt == null && it.kind != Memory.Kind.Seen && it.kind != Memory.Kind.Task }
    .sortedWith(compareByDescending<Memory> { it.isProfile }.thenByDescending { it.updatedAt })

class InMemoryMemoryRepository : MemoryRepository {
    private val lock = Mutex()
    private val items = MutableStateFlow<Map<String, Memory>>(emptyMap())
    override suspend fun memories() = items.value.values.ordered()
    override fun observeMemories(): Flow<List<Memory>> = items.map { it.values.ordered() }
    override suspend fun memory(id: String) = items.value[id]
    override suspend fun upsertMemory(memory: Memory) = lock.withLock { items.value = items.value + (memory.id to memory) }
    override suspend fun tasks() = items.value.values.tasksOnly()
    override suspend fun deletedMemories() = items.value.values.deletedOnly()
    override fun observeTasks(): Flow<List<Memory>> = items.map { it.values.tasksOnly() }
}

/** Live task rows, newest first. */
fun Collection<Memory>.tasksOnly(): List<Memory> = filter { it.deletedAt == null && it.kind == Memory.Kind.Task }.sortedByDescending { it.updatedAt }
