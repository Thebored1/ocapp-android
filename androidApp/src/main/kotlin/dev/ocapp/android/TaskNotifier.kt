package dev.ocapp.android

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.ocapp.core.memory.MemoryRepository
import dev.ocapp.core.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Scheduled tasks run on the server; the phone learns of a finished run when it syncs. After each
 * sync this posts "Task done" for runs it hasn't announced yet, and keeps a background check
 * (every 15 minutes, when online) going while any task is active.
 */
object TaskNotifier {
    private const val PREFS = "tasks"
    private const val WORK = "task-check"

    suspend fun check(context: Context, repo: MemoryRepository) {
        val tasks = Tasks.all(repo)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val first = !prefs.contains("seeded")
        val edit = prefs.edit().putBoolean("seeded", true)
        tasks.forEach { (m, spec) ->
            val last = spec.lastRunAt ?: return@forEach
            val result = spec.lastResult ?: return@forEach
            if (result == "running") return@forEach
            if (prefs.getLong(m.id, 0L) >= last) return@forEach
            edit.putLong(m.id, last)
            // The first check only learns what's there: no burst of old notifications.
            if (!first) (spec.runChatId ?: spec.chatId)?.let { Notifications.taskDone(context, it, m.title, result) }
        }
        edit.apply()
        schedule(context, tasks.any { it.second.active })
    }

    /** The background check runs only while there's an active task. */
    fun schedule(context: Context, on: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!on) { wm.cancelUniqueWork(WORK); return }
        val request = PeriodicWorkRequestBuilder<TaskCheckWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** Syncs (which runs [TaskNotifier.check] afterwards). */
class TaskCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as OcappApp).container
        container.sync?.syncNow()
        TaskNotifier.check(applicationContext, container.repo)
        return Result.success()
    }
}
