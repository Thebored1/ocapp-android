package dev.ocapp.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while answers are being worked on, so switching apps or locking the phone
 * doesn't stop them. Shows "Researching… <chat>" and stops itself when no run is left.
 */
class RunService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        ServiceCompat.startForeground(
            this, Notifications.RUNNING_ID, Notifications.running(this, "Researching…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        // Keep the CPU awake with the screen off; capped in case something goes wrong.
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ocapp:run").apply { acquire(30 * 60_000L) }
        val container = (application as OcappApp).container
        scope.launch {
            kotlinx.coroutines.flow.combine(container.runs.runs, container.runs.background) { r, b -> r to b }.collect { (runs, background) ->
                // Memory may still be updating after the last answer: keep going until it's done.
                if (runs.isEmpty() && background == 0) { stopSelf(); return@collect }
                if (runs.isEmpty()) return@collect
                val titles = runs.keys.mapNotNull { container.repo.chat(it)?.title?.ifBlank { null } }
                val text = when {
                    titles.isEmpty() -> "Working on your answer"
                    runs.size == 1 -> titles.first()
                    else -> "${titles.first()} and ${runs.size - 1} more"
                }
                NotificationManagerCompat.from(this@RunService).notifySafe(Notifications.RUNNING_ID, Notifications.running(this@RunService, text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        scope.cancel()
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, RunService::class.java))
        }
    }
}

/** Notification channels and builders for runs. */
object Notifications {
    const val RUNNING_ID = 41
    private const val CH_RUNNING = "runs"
    private const val CH_DONE = "answers"
    const val EXTRA_CHAT = "open_chat"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RUNNING, "Answers in progress", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while ocapp works on an answer in the background"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Finished answers", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When an answer finishes while you're in another app"
        })
    }

    fun openChat(context: Context, chatId: String): PendingIntent = open(context, chatId, chatId.hashCode())

    private fun open(context: Context, chatId: String?, request: Int): PendingIntent =
        PendingIntent.getActivity(
            context, request,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                chatId?.let { putExtra(EXTRA_CHAT, it) }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun running(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CH_RUNNING)
            // A spinner while working; the finished notification has the normal app icon.
            .setSmallIcon(R.drawable.ic_running)
            .setContentTitle("Researching…")
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open(context, null, 0))
            .build()

    /** "Answer ready" (or "didn't finish") for a run that ended while the app was in the background. */
    fun finished(context: Context, chatId: String, title: String, ok: Boolean) {
        ensureChannels(context)
        val n = NotificationCompat.Builder(context, CH_DONE)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(if (ok) "Answer ready" else "Answer didn't finish")
            .setContentText(title.ifBlank { "Your chat" })
            .setAutoCancel(true)
            .setContentIntent(open(context, chatId, chatId.hashCode()))
            .build()
        NotificationManagerCompat.from(context).notifySafe(chatId.hashCode(), n)
    }
}

/** "Task done": a scheduled task finished a run on the server; tapping opens its chat. */
fun Notifications.taskDone(context: Context, chatId: String, title: String, result: String) {
    ensureChannels(context)
    val n = NotificationCompat.Builder(context, "answers")
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle(if (result == "ok") "Task done: $title" else "Task didn't finish: $title")
        .setContentText(if (result == "ok") "Tap to read the result" else result.removePrefix("failed: "))
        .setAutoCancel(true)
        .setContentIntent(openChat(context, chatId))
        .build()
    NotificationManagerCompat.from(context).notifySafe(chatId.hashCode(), n)
}

/** Posting needs the notification permission on Android 13+; without it, quietly skip. */
@android.annotation.SuppressLint("MissingPermission")
internal fun NotificationManagerCompat.notifySafe(id: Int, n: Notification) {
    if (areNotificationsEnabled()) runCatching { notify(id, n) }
}
