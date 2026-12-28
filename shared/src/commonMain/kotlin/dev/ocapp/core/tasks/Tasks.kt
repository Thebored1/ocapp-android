package dev.ocapp.core.tasks

import dev.ocapp.core.OcappJson
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.MemoryRepository
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A scheduled task: a prompt the agent runs by itself on a schedule, on the server, with the same
 * memory and tools; each run's answer goes into the task's own chat. Stored as a memory row of
 * kind [Memory.Kind.Task] (title = the task's name, body = this as JSON), so it syncs like memory.
 */
@Serializable
data class TaskSpec(
    val prompt: String,
    /** "once 2026-12-01 19:00", "daily 07:00", "weekly Mon 07:00", "every 6h" or "every 2 days" (local time of [utcOffsetMinutes]). */
    val schedule: String,
    /** The creator's UTC offset, for "daily 07:00" and "once …" (e.g. 330 for India). */
    val utcOffsetMinutes: Int = 0,
    /** "active", "paused" or "done" (a one-off that ran, or cancelled). */
    val status: String = ACTIVE,
    /** "user" or "model". */
    val createdBy: String = "model",
    /** The chat runs are posted in: where the task was asked for (a new chat if that one is gone). */
    val chatId: String? = null,
    /**
     * Where runs are posted: a chat of the task's own, made on the first run. Running inside a long
     * chat loaded its whole history on the server and hit the Edge Function's CPU limit.
     */
    val runChatId: String? = null,
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    /** "ok", "failed: …" or "unfinished" for the last run. */
    val lastResult: String? = null,
    val runs: Int = 0,
) {
    val active get() = status == ACTIVE

    companion object {
        const val ACTIVE = "active"
        const val PAUSED = "paused"
        const val DONE = "done"
    }
}

object Tasks {
    /** Active tasks at once, at most. */
    const val MAX_ACTIVE = 3
    /** Shortest repeat interval. */
    const val MIN_INTERVAL_MS = 60 * 60_000L
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    fun spec(m: Memory): TaskSpec? = if (m.kind != Memory.Kind.Task) null
        else runCatching { OcappJson.decodeFromString(TaskSpec.serializer(), m.body) }.getOrNull()

    fun memory(title: String, spec: TaskSpec, id: String? = null, now: Long = nowMillis()): Memory =
        Memory(id = id ?: dev.ocapp.core.model.newId(), kind = Memory.Kind.Task, title = title, summary = describe(spec),
            body = OcappJson.encodeToString(TaskSpec.serializer(), spec), createdAt = now, updatedAt = now)

    fun withSpec(m: Memory, spec: TaskSpec, now: Long = nowMillis()): Memory =
        m.copy(summary = describe(spec), body = OcappJson.encodeToString(TaskSpec.serializer(), spec), updatedAt = now)

    /**
     * A deleted entry brought back. A task restarts from now: its next run is recomputed (a one-off
     * whose time has passed stays finished), and it comes back paused when [MAX_ACTIVE] are already active.
     */
    suspend fun restore(repo: MemoryRepository, m: Memory, now: Long = nowMillis()) {
        val back = m.copy(deletedAt = null, updatedAt = now)
        val spec = spec(m)
        if (spec == null) { repo.upsertMemory(back); return }
        val next = nextRun(spec, now)
        val full = all(repo).count { it.second.active } >= MAX_ACTIVE
        val status = when {
            spec.status != TaskSpec.ACTIVE -> spec.status
            next == null -> TaskSpec.DONE
            full -> TaskSpec.PAUSED
            else -> TaskSpec.ACTIVE
        }
        repo.upsertMemory(withSpec(back, spec.copy(status = status, nextRunAt = next), now))
    }

    /** Live tasks (not deleted), with their specs. */
    suspend fun all(repo: MemoryRepository): List<Pair<Memory, TaskSpec>> =
        repo.tasks().mapNotNull { m -> spec(m)?.let { m to it } }

    /** "daily at 07:00", "every 6 hours", "once on 2026-12-01 at 19:00". */
    fun describe(spec: TaskSpec): String = when (val s = parse(spec.schedule)) {
        is Schedule.Daily -> "daily at %02d:%02d".fmt(s.hour, s.minute)
        is Schedule.Weekly -> "weekly on ${DAYS[s.day - 1]} at " + "%02d:%02d".fmt(s.hour, s.minute)
        is Schedule.Every -> when {
            s.ms == 7 * DAY -> "weekly"
            s.ms % DAY == 0L -> if (s.ms == DAY) "every day" else "every ${s.ms / DAY} days"
            s.ms % HOUR == 0L -> if (s.ms == HOUR) "every hour" else "every ${s.ms / HOUR} hours"
            else -> "every ${s.ms / MINUTE} minutes"
        }
        is Schedule.Once -> "once on ${spec.schedule.removePrefix("once").trim().replace(' ', 'T').let { it.substringBefore('T') + " at " + it.substringAfter('T') }}"
        null -> spec.schedule
    }

    sealed interface Schedule {
        data class Once(val at: Long) : Schedule
        data class Daily(val hour: Int, val minute: Int) : Schedule
        /** [day]: 1 = Monday … 7 = Sunday. */
        data class Weekly(val day: Int, val hour: Int, val minute: Int) : Schedule
        data class Every(val ms: Long) : Schedule
    }

    private val ONCE = Regex("""once\s+(\d{4})-(\d{2})-(\d{2})[ T](\d{1,2}):(\d{2})""", RegexOption.IGNORE_CASE)
    private val DAILY = Regex("""daily\s+(\d{1,2}):(\d{2})""", RegexOption.IGNORE_CASE)
    private val WEEKLY = Regex("""weekly\s+(mon|tue|wed|thu|fri|sat|sun)[a-z]*\s+(\d{1,2}):(\d{2})""", RegexOption.IGNORE_CASE)
    val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    private val EVERY = Regex("""every\s+(\d+)\s*(h|hours?|m|min|minutes?|d|days?)""", RegexOption.IGNORE_CASE)

    /** The schedule, or null if it isn't one of the three forms. Times are local to the task's offset. */
    fun parse(text: String, utcOffsetMinutes: Int = 0): Schedule? {
        val t = text.trim()
        ONCE.matchEntire(t)?.let { m ->
            val (y, mo, d, h, mi) = m.destructured
            if (h.toInt() > 23 || mi.toInt() > 59) return null
            val days = daysFromCivil(y.toInt(), mo.toInt(), d.toInt())
            return Schedule.Once(days * DAY + h.toInt() * HOUR + mi.toInt() * MINUTE - utcOffsetMinutes * MINUTE)
        }
        DAILY.matchEntire(t)?.let { m ->
            val (h, mi) = m.destructured
            if (h.toInt() > 23 || mi.toInt() > 59) return null
            return Schedule.Daily(h.toInt(), mi.toInt())
        }
        WEEKLY.matchEntire(t)?.let { m ->
            val day = DAYS.indexOfFirst { it.startsWith(m.groupValues[1], ignoreCase = true) } + 1
            val (h, mi) = m.groupValues[2] to m.groupValues[3]
            if (h.toInt() > 23 || mi.toInt() > 59) return null
            return Schedule.Weekly(day, h.toInt(), mi.toInt())
        }
        EVERY.matchEntire(t)?.let { m ->
            val n = m.groupValues[1].toLong()
            val unit = m.groupValues[2].lowercase()
            val ms = when { unit.startsWith("d") -> n * DAY; unit.startsWith("h") -> n * HOUR; else -> n * MINUTE }
            return Schedule.Every(ms)
        }
        return null
    }

    /** When [spec] runs next, strictly after [after]; null when it won't run again. */
    fun nextRun(spec: TaskSpec, after: Long): Long? = when (val s = parse(spec.schedule, spec.utcOffsetMinutes)) {
        is Schedule.Once -> s.at.takeIf { it > after && spec.runs == 0 }
        is Schedule.Every -> after + s.ms
        is Schedule.Daily -> {
            val off = spec.utcOffsetMinutes * MINUTE
            val localDayStart = Math.floorDiv(after + off, DAY) * DAY
            var at = localDayStart + s.hour * HOUR + s.minute * MINUTE - off
            if (at <= after) at += DAY
            at
        }
        is Schedule.Weekly -> {
            val off = spec.utcOffsetMinutes * MINUTE
            val localDay = Math.floorDiv(after + off, DAY)
            // 1970-01-01 was a Thursday (day 4).
            val today = ((localDay + 3) % 7 + 7) % 7 + 1
            val ahead = ((s.day - today) % 7 + 7) % 7
            var at = (localDay + ahead) * DAY + s.hour * HOUR + s.minute * MINUTE - off
            if (at <= after) at += 7 * DAY
            at
        }
        null -> null
    }

    /** Days since 1970-01-01 for a calendar date (Howard Hinnant's algorithm). */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    private fun String.fmt(a: Int, b: Int) = replace("%02d:%02d", "${a.toString().padStart(2, '0')}:${b.toString().padStart(2, '0')}")
}

private object Math {
    fun floorDiv(a: Long, b: Long): Long { val q = a / b; return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q }
}

/**
 * The chat model's tools for scheduled tasks. Runs happen on the server in quick mode; each run's
 * answer lands in the task's own chat and the phone shows "Task done".
 */
object TaskTools {
    const val SCHEDULE = "task_schedule"
    const val LIST = "task_list"
    const val CANCEL = "task_cancel"

    /** [chatId]: the chat the task is created in; its runs are posted there. */
    fun all(repo: MemoryRepository, utcOffsetMinutes: () -> Int, chatId: () -> String? = { null }): List<Tool> =
        listOf(Schedule(repo, utcOffsetMinutes, chatId), ListTasks(repo), Cancel(repo))

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()

    private fun day(ms: Long?, offsetMinutes: Int): String = ms?.let {
        val local = it + offsetMinutes * 60_000L
        dev.ocapp.core.memory.MemoryPrompt.day(local) + " " + ((local / 3_600_000L) % 24).toString().padStart(2, '0') + ":" +
            ((local / 60_000L) % 60).toString().padStart(2, '0')
    } ?: "—"

    class Schedule(private val repo: MemoryRepository, private val offset: () -> Int, private val chatId: () -> String?) : Tool {
        override val name = SCHEDULE
        override val budgeted get() = false
        override val description =
            "Schedule a task you run by yourself later, without the user: e.g. a daily check for new papers, or research to do tonight. " +
                "On each run you get the task as a new message in this chat (with this chat's history) and do it like any request, with memory and " +
                "web search, in quick mode on the server; the user gets a notification. Only when the user asks for something recurring or later. " +
                "At most ${Tasks.MAX_ACTIVE} active tasks, at most hourly."
        override val parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string"); put("description", "Short name, e.g. \"Morning arXiv check\"") }
                putJsonObject("prompt") { put("type", "string"); put("description", "What to do on each run, written as the user's request, self-contained") }
                putJsonObject("when") { put("type", "string"); put("description", "\"daily HH:MM\", \"weekly Mon HH:MM\", \"every N hours\", \"every N days\" or \"once YYYY-MM-DD HH:MM\" (the user's local time)") }
            }
            putJsonArray("required") { add(JsonPrimitive("title")); add(JsonPrimitive("prompt")); add(JsonPrimitive("when")) }
            put("additionalProperties", false)
        }
        override fun activityLabel(args: JsonObject) = "Scheduling: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty().ifBlank { return ToolOutput("Give the task a title.", isError = true, summary = "Task: no title") }
            val prompt = args.str("prompt").orEmpty().ifBlank { return ToolOutput("Say what the task does.", isError = true, summary = "Task: no prompt") }
            val whenText = args.str("when").orEmpty().replace(Regex("""every\s+(\d+)\s+hours?""", RegexOption.IGNORE_CASE), "every $1h")
            val off = offset()
            val schedule = Tasks.parse(whenText, off)
                ?: return ToolOutput("\"$whenText\" isn't a schedule: use \"daily 07:00\", \"weekly Mon 07:00\", \"every 6h\", \"every 2 days\" or \"once 2026-12-01 19:00\".", isError = true, summary = "Task: bad schedule")
            if (schedule is Tasks.Schedule.Every && schedule.ms < Tasks.MIN_INTERVAL_MS)
                return ToolOutput("Tasks run at most once an hour.", isError = true, summary = "Task: too frequent")
            val existing = Tasks.all(repo)
            if (existing.count { it.second.active } >= Tasks.MAX_ACTIVE) return ToolOutput(
                "There are already ${Tasks.MAX_ACTIVE} active tasks (${existing.filter { it.second.active }.joinToString { "\"${it.first.title}\"" }}). " +
                    "Ask the user which to cancel first.", isError = true, summary = "Task: limit reached")
            val now = nowMillis()
            val spec0 = TaskSpec(prompt = prompt, schedule = whenText, utcOffsetMinutes = off)
            val next = Tasks.nextRun(spec0, now)
                ?: return ToolOutput("That time has already passed.", isError = true, summary = "Task: time passed")
            val same = existing.firstOrNull { it.first.title.equals(title, ignoreCase = true) }
            val spec = spec0.copy(nextRunAt = next, chatId = chatId() ?: same?.second?.chatId)
            repo.upsertMemory(if (same != null) Tasks.withSpec(same.first, spec, now) else Tasks.memory(title, spec, now = now))
            return ToolOutput("Scheduled \"$title\": ${Tasks.describe(spec)}; first run ${day(next, off)}. Each run is posted in this chat; it runs on the server even with the phone off, and the user can pause or delete it in Settings → Scheduled tasks.",
                summary = "Scheduled: $title (${Tasks.describe(spec)})")
        }
    }

    class ListTasks(private val repo: MemoryRepository) : Tool {
        override val name = LIST
        override val budgeted get() = false
        override val description = "List the scheduled tasks: schedule, status, next and last run."
        override val parameters = buildJsonObject { put("type", "object"); putJsonObject("properties") {}; put("additionalProperties", false) }
        override fun activityLabel(args: JsonObject) = "Listing scheduled tasks"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val tasks = Tasks.all(repo)
            if (tasks.isEmpty()) return ToolOutput("No scheduled tasks.", summary = "Tasks: none")
            return ToolOutput(tasks.joinToString("\n") { (m, s) ->
                "- \"${m.title}\": ${Tasks.describe(s)}, ${s.status}; next ${day(s.nextRunAt?.takeIf { s.active }, s.utcOffsetMinutes)}, last ${day(s.lastRunAt, s.utcOffsetMinutes)}" +
                    (s.lastResult?.let { " ($it)" } ?: "") + "\n  Does: ${s.prompt.take(200)}"
            }, summary = "Tasks: ${tasks.size}")
        }
    }

    class Cancel(private val repo: MemoryRepository) : Tool {
        override val name = CANCEL
        override val budgeted get() = false
        override val description = "Cancel (delete) a scheduled task by its title, when the user asks."
        override val parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { putJsonObject("title") { put("type", "string") } }
            putJsonArray("required") { add(JsonPrimitive("title")) }
            put("additionalProperties", false)
        }
        override fun activityLabel(args: JsonObject) = "Cancelling task: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val (m, _) = Tasks.all(repo).firstOrNull { it.first.title.equals(title, ignoreCase = true) }
                ?: return ToolOutput("No task called \"$title\".", isError = true, summary = "Task: no \"$title\"")
            val now = nowMillis()
            repo.upsertMemory(m.copy(deletedAt = now, updatedAt = now))
            return ToolOutput("Cancelled \"${m.title}\".", summary = "Cancelled task: ${m.title}")
        }
    }
}
