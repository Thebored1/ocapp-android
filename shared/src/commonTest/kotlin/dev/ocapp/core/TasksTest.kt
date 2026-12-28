package dev.ocapp.core

import dev.ocapp.core.memory.InMemoryMemoryRepository
import dev.ocapp.core.tasks.TaskSpec
import dev.ocapp.core.tasks.TaskTools
import dev.ocapp.core.tasks.Tasks
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TasksTest {
    private val ist = 330
    // 2026-12-01 00:00 UTC
    private val dec1 = 1_796_083_200_000L

    @Test
    fun schedulesRunAtTheRightLocalTime() {
        // "once 2026-12-01 19:00" in India = 13:30 UTC.
        assertEquals(dec1 + 13 * 3_600_000L + 30 * 60_000L, (Tasks.parse("once 2026-12-01 19:00", ist) as Tasks.Schedule.Once).at)
        val daily = TaskSpec("p", "daily 07:00", ist)
        // At 00:00 UTC (05:30 IST) the next 07:00 IST is 01:30 UTC the same day; right after it, the next day.
        val first = Tasks.nextRun(daily, dec1)!!
        assertEquals(dec1 + 90 * 60_000L, first)
        assertEquals(first + 86_400_000L, Tasks.nextRun(daily, first))
        assertEquals(dec1 + 6 * 3_600_000L, Tasks.nextRun(TaskSpec("p", "every 6h"), dec1))
        // A one-off doesn't run twice.
        val once = TaskSpec("p", "once 2026-12-01 19:00", ist, runs = 1)
        assertEquals(null, Tasks.nextRun(once, dec1))
        assertEquals(null, Tasks.parse("tomorrow-ish"))
        // 2026-12-01 is a Tuesday. "weekly Mon 07:00" IST: next Monday 2026-12-07, 01:30 UTC.
        val weekly = TaskSpec("p", "weekly Mon 07:00", ist)
        assertEquals(dec1 + 6 * 86_400_000L + 90 * 60_000L, Tasks.nextRun(weekly, dec1))
        assertEquals("weekly on Monday at 07:00", Tasks.describe(weekly))
        assertEquals("every 2 days", Tasks.describe(TaskSpec("p", "every 2 days")))
        assertEquals("every hour", Tasks.describe(TaskSpec("p", "every 1h")))
    }

    @Test
    fun theToolKeepsToTheLimits() = runTest {
        val repo = InMemoryMemoryRepository()
        val (schedule, list, cancel) = TaskTools.all(repo, { ist }) { "chat-1" }
        fun args(title: String, whenText: String) = buildJsonObject { put("title", title); put("prompt", "Check arXiv for mercury papers"); put("when", whenText) }
        assertTrue(schedule.execute(args("Too often", "every 30m")).isError)
        assertTrue(schedule.execute(args("Bad", "sometime")).isError)
        repeat(3) { assertTrue(!schedule.execute(args("Task $it", "daily 07:00")).isError) }
        assertTrue(schedule.execute(args("Fourth", "daily 08:00")).isError)        // at most three active
        assertEquals(3, Tasks.all(repo).size)
        assertTrue(Tasks.all(repo).all { it.second.chatId == "chat-1" })   // runs go to the chat it was asked in
        assertTrue(repo.memories().isEmpty())                                       // tasks aren't memory entries
        assertTrue("Task 1" in list.execute(buildJsonObject {}).text)
        assertTrue(!cancel.execute(buildJsonObject { put("title", "task 1") }).isError)
        assertEquals(2, Tasks.all(repo).size)
        // Restored: back on the list with a fresh next run; shows up among deleted until then.
        val gone = repo.deletedMemories().single()
        Tasks.restore(repo, gone, now = dec1)
        val back = Tasks.all(repo).first { it.first.id == gone.id }.second
        assertEquals(dec1 + 90 * 60_000L, back.nextRunAt)
        assertTrue(back.active && repo.deletedMemories().isEmpty())
    }
}
