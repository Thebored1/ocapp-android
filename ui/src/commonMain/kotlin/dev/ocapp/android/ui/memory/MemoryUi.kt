package dev.ocapp.android.ui.memory

import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.chat.ChatMarkdown
import dev.ocapp.android.ui.theme.AccentButton
import dev.ocapp.android.ui.theme.ChoiceChip
import dev.ocapp.android.ui.theme.Field
import dev.ocapp.android.ui.theme.Hairline
import dev.ocapp.android.ui.theme.IconTile
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Paper
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.MemoryKeeper
import dev.ocapp.core.model.nowMillis

/**
 * Memory in Settings: on/off, "About you" and the topics (tap to read or edit), a new topic,
 * and building memory from earlier chats.
 */
@Composable
fun MemorySection(
    enabled: Boolean,
    memories: List<Memory>,
    build: MemoryKeeper.Build?,
    error: String?,
    /** False when no helper model is set: memory then only changes when you ask in a chat. */
    curated: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    now: Long = nowMillis(),
) {
    val c = Oc.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoLabel("Memory", color = c.ink, modifier = Modifier.weight(1f))
            Switch(
                enabled, onToggle,
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.paper, uncheckedTrackColor = c.sunken),
            )
        }
        Text(
            when {
                !enabled -> "Off: chats don't read or add to memory. What's saved stays here."
                else -> "Models remember you and your subjects across chats. After each answer the chat's model updates it (you'll see it in the thoughts); you can edit anything here."
            },
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
        val profile = memories.firstOrNull { it.isProfile } ?: Memory.emptyProfile(0)
        MemoryRow(profile, now) { onOpen(Memory.PROFILE_ID) }
        val topics = memories.filter { !it.isProfile && (it.kind == Memory.Kind.Topic || it.kind == Memory.Kind.File) }
        if (topics.isEmpty()) Text("No topics yet.", style = MaterialTheme.typography.bodySmall, color = c.faint,
            modifier = Modifier.padding(horizontal = 10.dp))
        // By group (the model files each topic and attached file in one), each foldable; unfiled last.
        val groups = topics.groupBy { it.group.trim() }.toList()
            .sortedWith(compareBy<Pair<String, List<Memory>>> { it.first.isEmpty() }.thenByDescending { g -> g.second.maxOf { it.updatedAt } })
        var folded by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(setOf<String>()) }
        groups.forEach { (group, items) ->
            val name = group.ifEmpty { "Not filed yet" }
            val open = name !in folded
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { folded = if (open) folded + name else folded - name }
                .padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                MonoLabel(name, color = c.faint, modifier = Modifier.weight(1f))
                androidx.compose.material3.Icon(if (open) androidx.compose.material.icons.Icons.Default.KeyboardArrowDown else androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    null, Modifier.size(16.dp), tint = c.faint)
            }
            if (open) items.sortedWith(compareBy<Memory> { it.kind == Memory.Kind.File }.thenBy { it.title.lowercase() })
                .forEach { m -> MemoryRow(m, now) { onOpen(m.id) } }
        }
        OutlineButton("New topic", onNew)
        build?.let {
            Text(
                "Catching up on earlier chats: ${it.done + 1} of ${it.total} (${it.current}) · ${it.changed} update${if (it.changed == 1) "" else "s"} so far",
                style = OcType.monoSmall, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.danger, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun MemoryRow(m: Memory, now: Long, onClick: () -> Unit) {
    val c = Oc.colors
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(c.sunken).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.title.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyMedium, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = when {
                m.isProfile && m.body.isBlank() -> "Nothing yet"
                m.kind == Memory.Kind.File -> "File · " + m.summary
                m.summary.isNotBlank() -> m.summary
                else -> m.body.lineSequence().firstOrNull { it.isNotBlank() }?.trim('-', '*', '#', ' ').orEmpty()
            }
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (m.updatedAt > 0 && m.body.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(age(m.updatedAt, now), style = OcType.monoSmall, color = c.faint)
        }
    }
}

/**
 * Reading and editing one entry. Opens on the rendered text; Edit shows the fields. The
 * profile's title is fixed.
 */
@Composable
fun MemoryScreen(
    memory: Memory,
    isNew: Boolean,
    onSave: (Memory) -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    /** A memory photo's JPEG (base64) by id; null = photos show as their captions only. */
    loadPhoto: (suspend (String) -> String?)? = null,
    /** Pick a photo, store it, then call back with its reference to add to the text; null hides "Add photo". */
    onAddPhoto: ((onAdded: (String) -> Unit) -> Unit)? = null,
) {
    val c = Oc.colors
    var editing by remember(memory.id) { mutableStateOf(isNew || memory.body.isBlank()) }
    var title by remember(memory.id) { mutableStateOf(memory.title) }
    var summary by remember(memory.id) { mutableStateOf(memory.summary) }
    var body by remember(memory.id) { mutableStateOf(memory.body) }
    var confirmDelete by remember { mutableStateOf(false) }
    val changed = title.trim() != memory.title || summary.trim() != memory.summary || body != memory.body
    fun save() {
        val now = nowMillis()
        onSave(memory.copy(title = if (memory.isProfile) memory.title else title.trim(), summary = summary.trim(), body = body.trimEnd(),
            updatedAt = now, deletedAt = null))
        editing = false
    }

    Paper {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack, size = 44.dp)
                Text(if (isNew) "New topic" else memory.title, style = MaterialTheme.typography.titleMedium, color = c.ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 4.dp))
                Row(Modifier.padding(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!isNew) {
                        ChoiceChip("Read", selected = !editing, onClick = { editing = false })
                        ChoiceChip("Edit", selected = editing, onClick = { editing = true })
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (editing) {
                    if (!memory.isProfile) Field(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Field(summary, { summary = it }, label = { Text("One-line summary") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Field(body, { body = it }, label = { Text("Content (Markdown)") }, minLines = 12, modifier = Modifier.fillMaxWidth())
                    Text("Bullets, paragraphs, tables, headings: any Markdown. The models keep to whatever shape you give it. " +
                        "A photo is a line like ![caption](photo:…); delete the line to remove it.",
                        style = MaterialTheme.typography.bodySmall, color = c.faint)
                    onAddPhoto?.let { add ->
                        OutlineButton("Add photo", onClick = { add { ref -> body = (body.trimEnd() + "\n\n" + ref).trim() } })
                    }
                } else {
                    if (memory.summary.isNotBlank()) Text(memory.summary, style = MaterialTheme.typography.bodySmall, color = c.muted)
                    if (body.isBlank()) Text("Nothing saved yet.", style = MaterialTheme.typography.bodyMedium, color = c.faint)
                    else MemoryBody(body, loadPhoto)
                    if (!isNew) Text("Updated ${dev.ocapp.core.memory.MemoryPrompt.day(memory.updatedAt)} · ${body.length} characters",
                        style = OcType.monoSmall, color = c.faint)
                }
            }
            Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!isNew) OutlineButton(if (memory.isProfile) "Clear" else "Delete", { confirmDelete = true })
                Spacer(Modifier.weight(1f))
                if (editing) AccentButton("Save", { save() }, enabled = changed && (memory.isProfile || title.isNotBlank()))
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(if (memory.isProfile) "Clear what's known about you?" else "Delete \"${memory.title}\"?") },
        text = { Text("This removes it on all your synced devices. Models stop using it right away.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(if (memory.isProfile) "CLEAR" else "DELETE", color = Oc.colors.danger) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("CANCEL") } },
    )
}

private fun age(t: Long, now: Long): String {
    val m = (now - t) / 60_000
    return when {
        m < 1 -> "now"
        m < 60 -> "${m}m"
        m < 24 * 60 -> "${m / 60}h"
        m < 30 * 24 * 60 -> "${m / (24 * 60)}d"
        else -> dev.ocapp.core.memory.MemoryPrompt.day(t)
    }
}


/** An entry's text with its photos shown where they're referenced. */
@Composable
private fun MemoryBody(body: String, loadPhoto: (suspend (String) -> String?)?) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        var last = 0
        dev.ocapp.core.memory.Photos.REF.findAll(body).forEach { m ->
            body.substring(last, m.range.first).takeIf { it.isNotBlank() }?.let { ChatMarkdown(it) }
            MemoryPhoto(m.groupValues[2], m.groupValues[1], loadPhoto)
            last = m.range.last + 1
        }
        body.substring(last).takeIf { it.isNotBlank() }?.let { ChatMarkdown(it) }
    }
}

@Composable
private fun MemoryPhoto(id: String, caption: String, loadPhoto: (suspend (String) -> String?)?) {
    val c = Oc.colors
    val data by androidx.compose.runtime.produceState<String?>(null, id) { value = loadPhoto?.invoke(id) }
    val image = data?.let { dev.ocapp.android.ui.chat.rememberThumbnail(it, 1400) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (image != null) androidx.compose.foundation.Image(
            image, caption,
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small),
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
        ) else androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(c.sunken).padding(16.dp),
        ) { Text(if (loadPhoto == null) "Photo" else "Loading photo…", style = OcType.monoSmall, color = c.faint) }
        if (caption.isNotBlank()) Text(caption, style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
}
