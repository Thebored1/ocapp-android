package dev.ocapp.android.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.formatStamp
import dev.ocapp.android.ui.theme.Hairline
import dev.ocapp.android.ui.theme.IconTile
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Panel
import dev.ocapp.android.ui.theme.Paper
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tasks.TaskSpec
import dev.ocapp.core.tasks.Tasks

/**
 * Scheduled tasks (side menu): what the model runs by itself on the server, how often, when it
 * runs next and how the last run went. Pause, resume, delete; Results opens the chat it reports to.
 */
@Composable
fun TasksScreen(
    tasks: List<Memory>,
    onUpdate: (Memory) -> Unit,
    onOpenChat: (String) -> Unit,
    onBack: () -> Unit,
    now: Long = nowMillis(),
) {
    val c = Oc.colors
    val rows = tasks.mapNotNull { m -> Tasks.spec(m)?.let { m to it } }.sortedWith(
        compareBy<Pair<Memory, TaskSpec>> { (_, s) -> when (s.status) { TaskSpec.ACTIVE -> 0; TaskSpec.PAUSED -> 1; else -> 2 } }
            .thenBy { (_, s) -> s.nextRunAt ?: Long.MAX_VALUE },
    )
    Paper {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader("Scheduled tasks", onBack)
            LazyColumn(
                Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        if (rows.isEmpty()) "Nothing scheduled. Ask in a chat, e.g. \"every morning at 7, check for new papers on battery storage\" " +
                            "or \"every Monday at 9, summarise last week's news on X\"."
                        else "The model runs these by itself on the server (phone off is fine), in the chat where you asked for them, " +
                            "and you get a notification when one is done.",
                        style = MaterialTheme.typography.bodySmall, color = c.muted,
                    )
                }
                items(rows, key = { it.first.id }) { (m, spec) -> TaskCard(m, spec, now, onUpdate, onOpenChat) }
            }
        }
    }
}

@Composable
private fun TaskCard(m: Memory, spec: TaskSpec, now: Long, onUpdate: (Memory) -> Unit, onOpenChat: (String) -> Unit) {
    val c = Oc.colors
    Panel(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.title, style = MaterialTheme.typography.titleSmall, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                MonoLabel(when (spec.status) { TaskSpec.ACTIVE -> "active"; TaskSpec.PAUSED -> "paused"; else -> "finished" },
                    color = if (spec.active) c.accentInk else c.faint, style = OcType.labelSmall)
            }
            Detail("Repeats", Tasks.describe(spec).replaceFirstChar { it.uppercaseChar() })
            val next = spec.nextRunAt
            Detail("Next run", when {
                spec.active && next != null -> "${formatStamp(next)}  (${whenText(next, now)})"
                spec.status == TaskSpec.PAUSED -> "Paused"
                else -> "Won't run again"
            })
            spec.lastRunAt?.let { last ->
                Detail("Last run", "${formatStamp(last)}  (${whenText(last, now)})" + when (val r = spec.lastResult) {
                    null, "ok" -> ""
                    "running" -> " · running now"
                    else -> " · $r"
                })
            }
            Text(spec.prompt, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when (spec.status) {
                    TaskSpec.ACTIVE -> OutlineButton("Pause", onClick = { onUpdate(Tasks.withSpec(m, spec.copy(status = TaskSpec.PAUSED))) })
                    TaskSpec.PAUSED -> OutlineButton("Resume", onClick = {
                        onUpdate(Tasks.withSpec(m, spec.copy(status = TaskSpec.ACTIVE, nextRunAt = Tasks.nextRun(spec, nowMillis()))))
                    })
                }
                (spec.runChatId ?: spec.chatId)?.let { id -> OutlineButton("Results", onClick = { onOpenChat(id) }) }
                OutlineButton("Delete", onClick = { val t = nowMillis(); onUpdate(m.copy(deletedAt = t, updatedAt = t)) })
            }
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    val c = Oc.colors
    Row(verticalAlignment = Alignment.Top) {
        MonoLabel(label, color = c.faint, style = OcType.labelSmall, modifier = Modifier.padding(top = 2.dp).fillMaxWidth(0.28f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = c.ink)
    }
}

/** Back button and title, as on the memory screen. */
@Composable
internal fun ScreenHeader(title: String, onBack: () -> Unit) {
    val c = Oc.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack, size = 44.dp)
        Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink, modifier = Modifier.padding(start = 4.dp))
    }
}

/** "in 3h", "in 12m", "5h ago", "2d ago". */
internal fun whenText(t: Long, now: Long): String {
    val d = t - now
    val m = kotlin.math.abs(d) / 60_000
    val s = when { m < 1 -> "now"; m < 60 -> "${m}m"; m < 48 * 60 -> "${m / 60}h"; else -> "${m / (24 * 60)}d" }
    return if (s == "now") s else if (d > 0) "in $s" else "$s ago"
}
