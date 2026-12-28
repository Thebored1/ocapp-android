package dev.ocapp.android.ui.memory

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Paper
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tasks.Tasks

/**
 * Deleted (side menu): chats, memory topics and scheduled tasks you deleted. Open one to look at
 * it, or Restore it; restoring syncs to your other devices like any change.
 */
@Composable
fun DeletedScreen(
    chats: List<Chat>,
    memories: List<Memory>,
    onOpenChat: (String) -> Unit,
    onOpenMemory: (String) -> Unit,
    onRestoreChat: (Chat) -> Unit,
    onRestoreMemory: (Memory) -> Unit,
    onBack: () -> Unit,
    now: Long = nowMillis(),
) {
    val c = Oc.colors
    val topics = memories.filter { it.kind == Memory.Kind.Topic }
    val tasks = memories.filter { it.kind == Memory.Kind.Task }
    Paper {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader("Deleted", onBack)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (chats.isEmpty() && memories.isEmpty()) item {
                    Text("Nothing deleted.", style = MaterialTheme.typography.bodyMedium, color = c.muted)
                }
                if (chats.isNotEmpty()) {
                    item { Section("Chats") }
                    items(chats, key = { "c-" + it.id }) { chat ->
                        DeletedRow(chat.title.ifBlank { "Untitled chat" }, "deleted ${whenText(chat.deletedAt ?: now, now)}",
                            onOpen = { onOpenChat(chat.id) }, onRestore = { onRestoreChat(chat) })
                    }
                }
                if (topics.isNotEmpty()) {
                    item { Section("Memory") }
                    items(topics, key = { "m-" + it.id }) { m ->
                        DeletedRow(m.title, listOf(m.summary, "deleted ${whenText(m.deletedAt ?: now, now)}").filter { it.isNotBlank() }.joinToString(" · "),
                            onOpen = { onOpenMemory(m.id) }, onRestore = { onRestoreMemory(m) })
                    }
                }
                if (tasks.isNotEmpty()) {
                    item { Section("Scheduled tasks") }
                    items(tasks, key = { "t-" + it.id }) { m ->
                        val what = Tasks.spec(m)?.let { Tasks.describe(it) }
                        DeletedRow(m.title, listOfNotNull(what, "deleted ${whenText(m.deletedAt ?: now, now)}").joinToString(" · "),
                            onOpen = null, onRestore = { onRestoreMemory(m) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) =
    MonoLabel(title, color = Oc.colors.faint, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))

@Composable
private fun DeletedRow(title: String, detail: String, onOpen: (() -> Unit)?, onRestore: () -> Unit) {
    val c = Oc.colors
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = OcType.monoSmall, color = c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlineButton("Restore", onClick = onRestore)
    }
}
