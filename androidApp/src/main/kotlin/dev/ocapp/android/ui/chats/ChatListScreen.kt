package dev.ocapp.android.ui.chats

import dev.ocapp.android.ui.theme.Field
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.AppContainer
import dev.ocapp.android.ui.theme.AccentBar
import dev.ocapp.android.ui.theme.AccentDot
import dev.ocapp.android.ui.theme.CrosshairFrame
import dev.ocapp.android.ui.theme.Hairline
import dev.ocapp.android.ui.theme.IconTile
import dev.ocapp.android.ui.theme.LogoMark
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Paper
import dev.ocapp.android.ui.theme.Tag
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import dev.ocapp.core.data.ChatHit
import dev.ocapp.core.data.ChatSearch
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.nowMillis
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Wires [ChatListContent] to the app. */
@Composable
fun ChatListScreen(
    container: AppContainer, openChat: (String) -> Unit, openSettings: () -> Unit, newChat: () -> Unit,
    header: (@Composable () -> Unit)? = null,
    openTasks: () -> Unit = {},
    openDeleted: () -> Unit = {},
    openFound: (String, String) -> Unit = { id, _ -> openChat(id) },
) {
    val chats by container.repo.observeChats().collectAsState(initial = null)
    val hasKey by container.hasGoKey.collectAsState()
    val running by container.runs.runs.collectAsState()
    val scope = rememberCoroutineScope()
    // Private chats get a lock instead of the chat bubble.
    val privateIds by androidx.compose.runtime.produceState(emptySet<String>(), chats) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            dev.ocapp.core.agent.Conversation.privateChatIds(container.repo, chats.orEmpty())
        }
    }

    // Chats scheduled tasks post their runs in: listed under Tasks, apart from your own chats.
    val tasks by container.repo.observeTasks().collectAsState(initial = emptyList())
    val taskChatIds = androidx.compose.runtime.remember(tasks) {
        tasks.mapNotNullTo(HashSet()) { dev.ocapp.core.tasks.Tasks.spec(it)?.runChatId }
    }
    // Folded sections (Pinned / Chats / Tasks), remembered on this phone.
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("chat_list", android.content.Context.MODE_PRIVATE)
    var folded by remember { mutableStateOf(prefs.getStringSet("folded", emptySet()).orEmpty()) }

    fun save(chat: Chat) = scope.launch { container.repo.upsertChat(chat.copy(updatedAt = nowMillis())) }

    ChatListContent(
        header = header,
        chats = chats,
        running = running.keys,
        privateIds = privateIds,
        taskChatIds = taskChatIds,
        folded = folded,
        onToggleSection = { name ->
            folded = if (name in folded) folded - name else folded + name
            prefs.edit().putStringSet("folded", folded).apply()
        },
        hasKey = hasKey,
        onOpen = openChat,
        onNew = newChat,
        onSettings = openSettings,
        onTasks = openTasks,
        onDeleted = openDeleted,
        onPin = { save(it.copy(pinned = !it.pinned)) },
        onRename = { chat, title -> save(chat.copy(title = title)) },
        onDelete = { container.runs.stop(it.id); save(it.copy(deletedAt = nowMillis())) },
        search = { container.repo.search(it) },
        onOpenFound = openFound,
    )
}

@Composable
fun ChatListContent(
    chats: List<Chat>?,
    running: Set<String>,
    hasKey: Boolean,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onSettings: () -> Unit,
    onPin: (Chat) -> Unit,
    onRename: (Chat, String) -> Unit,
    onDelete: (Chat) -> Unit,
    now: Long = System.currentTimeMillis(),
    /** Drawn above the list, edge to edge under the status bar (the drawer's artwork). */
    header: (@Composable () -> Unit)? = null,
    /** Search across chats' messages; null = titles only. */
    search: (suspend (String) -> List<ChatHit>)? = null,
    /** A search result was tapped: the chat and the searched text. */
    onOpenFound: (String, String) -> Unit = { id, _ -> onOpen(id) },
    /** Start with the search open on this text (previews). */
    initialQuery: String? = null,
    /** Private chats (memory isn't read or saved): shown with a lock. */
    privateIds: Set<String> = emptySet(),
    /** Chats scheduled tasks post in: listed under Tasks. */
    taskChatIds: Set<String> = emptySet(),
    /** Sections folded away (by name) and how to fold or unfold one. */
    folded: Set<String> = emptySet(),
    onToggleSection: (String) -> Unit = {},
    /** Bottom of the menu: the scheduled-tasks screen and deleted things (null hides them, e.g. previews). */
    onTasks: (() -> Unit)? = null,
    onDeleted: (() -> Unit)? = null,
) {
    var query by remember { mutableStateOf(initialQuery) }
    var renaming by remember { mutableStateOf<Chat?>(null) }
    var deleting by remember { mutableStateOf<Chat?>(null) }
    // Parents whose forks are folded away; everything starts unfolded.
    val collapsed = remember { mutableStateListOf<String>() }
    val c = Oc.colors

    Paper(textured = false) {
        Column(Modifier.fillMaxSize().then(if (header == null) Modifier.statusBarsPadding() else Modifier)) {
            header?.invoke()
            // Header: wordmark + tools.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 20.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LogoMark(20.dp)
                Spacer(Modifier.width(10.dp))
                Text("ocapp", style = MaterialTheme.typography.titleLarge, color = c.ink)
                Spacer(Modifier.width(8.dp))
                chats?.let { MonoLabel("${it.size} chats", color = c.faint, style = OcType.labelSmall) }
                Spacer(Modifier.weight(1f))
                IconTile(if (query == null) Icons.Default.Search else Icons.Default.Close,
                    if (query == null) "Search" else "Close search", { query = if (query == null) "" else null }, tint = c.muted)
                IconTile(Icons.Outlined.Settings, "Settings", onSettings, tint = c.muted)
            }

            // Primary action: the orange button (or the search field while searching).
            val q = query
            if (q == null) NewChatBar(onNew) else SearchBar(q) { query = it }

            val needle = q?.trim().orEmpty()
            // Typing pauses briefly before searching every chat; titles still filter at once.
            val hits by produceState<List<ChatHit>?>(null, needle, chats) {
                if (needle.length < ChatSearch.MIN) { value = null; return@produceState }
                if (search != null) { if (value != null) kotlinx.coroutines.delay(200); value = search(needle) }
                else value = ChatSearch.search(chats.orEmpty(), { emptyList() }, needle)
            }
            val list = chats?.filter { ch -> q.isNullOrBlank() || ch.title.contains(q.trim(), ignoreCase = true) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (!hasKey) item { KeyBanner(onSettings) }
                when {
                    list == null -> Unit
                    list.isEmpty() -> item {
                        if (q.isNullOrBlank()) EmptyChats(now) else
                            Text("Nothing matches \"${q.trim()}\".", color = c.muted, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(24.dp))
                    }
                    // Searching every chat: title matches first, then chats whose messages match, with passages.
                    hits != null -> {
                        val found = hits.orEmpty()
                        if (found.isEmpty()) item {
                            Text("Nothing matches \"$needle\".", color = c.muted, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(24.dp))
                        }
                        else item(key = "found") {
                            val inText = found.sumOf { it.count }
                            Text(
                                "${found.size} chat${if (found.size == 1) "" else "s"}" +
                                    if (inText > 0) " · $inText match${if (inText == 1) "" else "es"} in messages" else "",
                                style = MaterialTheme.typography.bodySmall, color = c.faint,
                                modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp),
                            )
                        }
                        items(found, key = { "f-" + it.chat.id }) { hit ->
                            val chat = hit.chat
                            ChatRow(
                                chat, running = chat.id in running, now = now, isPrivate = chat.id in privateIds, isFork = chat.forkedFromChatId != null,
                                onOpen = { if (hit.count > 0) onOpenFound(chat.id, needle) else onOpen(chat.id) },
                                onPin = { onPin(chat) }, onRename = { renaming = chat }, onDelete = { deleting = chat },
                                snippets = hit.snippets, highlight = needle,
                                matchCount = hit.count,
                            )
                        }
                    }
                    // While searching, show matches flat so a matching fork isn't hidden under its parent.
                    !q.isNullOrBlank() -> items(list.sortedByDescending { it.updatedAt }, key = { it.id }) { chat ->
                        ChatRow(
                            chat, running = chat.id in running, now = now, isPrivate = chat.id in privateIds, isFork = chat.forkedFromChatId != null,
                            onOpen = { onOpen(chat.id) }, onPin = { onPin(chat) },
                            onRename = { renaming = chat }, onDelete = { deleting = chat },
                                                    )
                    }
                    else -> {
                        val tree = ForkTree(list)
                        groups(tree.roots, taskChatIds, tree::latest).forEachIndexed { i, (header, group) ->
                            val open = header !in folded
                            item(key = "h-$header") { SectionHeader(header, first = i == 0, open = open) { onToggleSection(header) } }
                            if (open) group.forEach { root ->
                                val forks = tree.descendants(root.id)
                                val open = root.id !in collapsed
                                item(key = root.id) {
                                    ChatRow(
                                        root, running = root.id in running, now = now, isPrivate = root.id in privateIds,
                                        forkCount = forks.size, expanded = open,
                                        onToggle = { if (open) collapsed += root.id else collapsed -= root.id },
                                        isFork = root.forkedFromChatId != null,
                                        onOpen = { onOpen(root.id) }, onPin = { onPin(root) },
                                        onRename = { renaming = root }, onDelete = { deleting = root },
                                                                            )
                                }
                                if (open) items(forks, key = { it.first.id }) { (fork, depth) ->
                                    ChatRow(
                                        fork, running = fork.id in running, now = now, isPrivate = fork.id in privateIds, depth = depth, isFork = true,
                                        onOpen = { onOpen(fork.id) }, onPin = { onPin(fork) },
                                        onRename = { renaming = fork }, onDelete = { deleting = fork },
                                                                            )
                                }
                            }
                        }
                    }
                }
            }
            // Bottom of the menu: scheduled tasks and deleted things.
            if (onTasks != null || onDeleted != null) {
                Hairline()
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp)) {
                    onTasks?.let { MenuRow(Icons.Outlined.Schedule, "Scheduled tasks", it) }
                    onDeleted?.let { MenuRow(Icons.Outlined.DeleteOutline, "Deleted", it) }
                }
            }
        }
    }

    renaming?.let { chat ->
        var title by remember(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename chat") },
            text = { Field(title, { title = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { onRename(chat, title.trim()); renaming = null }) { Text("SAVE") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("CANCEL") } },
        )
    }
    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete chat?") },
            text = { Text("\"${chat.title.ifBlank { "New chat" }}\" will be deleted on all your synced devices.") },
            confirmButton = { TextButton(onClick = { onDelete(chat); deleting = null }) { Text("DELETE", color = c.danger) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("CANCEL") } },
        )
    }
}

@Composable
private fun NewChatBar(onNew: () -> Unit) {
    dev.ocapp.android.ui.theme.AccentButton("New chat", onNew,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 44.dp), icon = Icons.Default.Add)
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit) {
    val c = Oc.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 44.dp)
            .clip(dev.ocapp.android.ui.theme.InputCorner).background(c.sunken)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = c.muted)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search all chats", style = MaterialTheme.typography.bodyMedium, color = c.faint)
            BasicTextField(
                query, onQuery, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Pinned, then your chats, then the chats scheduled tasks post in; newest first in each (same as the website). */
private fun groups(chats: List<Chat>, taskChatIds: Set<String>, time: (Chat) -> Long = { it.updatedAt }): List<Pair<String, List<Chat>>> {
    fun bucket(c: Chat) = when {
        c.pinned -> "Pinned"
        c.id in taskChatIds -> "Tasks"
        else -> "Chats"
    }
    val order = listOf("Pinned", "Chats", "Tasks")
    return chats.sortedByDescending(time).groupBy(::bucket).toList().sortedBy { order.indexOf(it.first) }
}

/**
 * Forks hang under the chat they came from (forks of forks nest further). A fork whose
 * original was deleted stands on its own.
 */
private class ForkTree(chats: List<Chat>) {
    private val ids = chats.mapTo(HashSet()) { it.id }
    private val children: Map<String, List<Chat>> = chats
        .filter { it.forkedFromChatId != null && it.forkedFromChatId in ids && it.forkedFromChatId != it.id }
        .groupBy { it.forkedFromChatId!! }
    val roots: List<Chat> = chats.filter { it.forkedFromChatId == null || it.forkedFromChatId !in ids || it.forkedFromChatId == it.id }
    private val latestCache = HashMap<String, Long>()

    /** Newest activity anywhere in this chat's family, so a busy fork lifts its parent. */
    fun latest(c: Chat): Long = latestCache.getOrPut(c.id) {
        maxOf(c.updatedAt, children[c.id].orEmpty().maxOfOrNull { latest(it) } ?: 0L)
    }

    /** Forks below [id], depth-first, newest first at each level, with their depth (1 = direct fork). */
    fun descendants(id: String): List<Pair<Chat, Int>> = buildList {
        fun walk(parent: String, depth: Int, seen: Set<String>) {
            children[parent].orEmpty().sortedByDescending { latest(it) }.forEach {
                if (it.id in seen) return@forEach
                add(it to depth)
                walk(it.id, depth + 1, seen + it.id)
            }
        }
        walk(id, 1, setOf(id))
    }
}

@Composable
private fun SectionHeader(text: String, first: Boolean, open: Boolean, onToggle: () -> Unit) = Column(Modifier.clickable(onClick = onToggle)) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = if (first) 6.dp else 18.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        MonoLabel(text, color = Oc.colors.faint, modifier = Modifier.weight(1f))
        Icon(if (open) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            if (open) "Fold $text" else "Show $text", Modifier.size(16.dp), tint = Oc.colors.faint)
    }
    Hairline()
}

@Composable
private fun KeyBanner(onSettings: () -> Unit) {
    val c = Oc.colors
    AccentBar(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Key, null, Modifier.size(14.dp), tint = c.accent)
            MonoLabel("Setup", color = c.accentInk)
        }
        Text("Add your OpenCode Go key to start chatting. It's stored encrypted on this phone.",
            style = MaterialTheme.typography.bodyMedium, color = c.ink, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        OutlineButton("Add key", onSettings)
    }
}

@Composable
private fun EmptyChats(now: Long) {
    val c = Oc.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CrosshairFrame(Modifier.fillMaxWidth(0.62f).aspectRatio(0.62f)) {
            Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                Text("no chats yet.", style = MaterialTheme.typography.bodyMedium, color = c.ink)
                Text("ask something and\ni'll go find out.", style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(stamp(now), style = OcType.mono, color = c.faint)
    }
}

/** [text] with each occurrence of [needle] (any case) in the accent colour. */
private fun marked(text: String, needle: String, color: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    append(text)
    if (needle.isEmpty()) return@buildAnnotatedString
    var at = text.indexOf(needle, ignoreCase = true)
    while (at >= 0) {
        addStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium), at, at + needle.length)
        at = text.indexOf(needle, at + needle.length, ignoreCase = true)
    }
}

internal fun stamp(t: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))

/** Short, mono-friendly age: "now", "5m", "3h", "2d", "12 Nov". */
internal fun shortAge(t: Long, now: Long): String {
    val d = now - t
    val min = 60_000L
    return when {
        d < min -> "now"
        d < 60 * min -> "${d / min}m"
        d < 24 * 60 * min -> "${d / (60 * min)}h"
        d < 7 * 24 * 60 * min -> "${d / (24 * 60 * min)}d"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(t))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: Chat, running: Boolean, now: Long,
    onOpen: () -> Unit, onPin: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    depth: Int = 0, isFork: Boolean = false, isPrivate: Boolean = false,
    forkCount: Int = 0, expanded: Boolean = true, onToggle: () -> Unit = {},
    /** Search results: passages from the chat's messages, with [highlight] marked. */
    snippets: List<String> = emptyList(), highlight: String = "", matchCount: Int = 0,
) {
    val c = Oc.colors
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Tree guides for forks: a hairline per level.
            repeat(depth) {
                Box(Modifier.padding(start = 8.dp, end = 12.dp).width(1.dp).fillMaxHeight().background(c.hairlineStrong))
            }
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                when {
                    running -> PulsingDot()
                    isPrivate -> Icon(Icons.Outlined.Lock, "Private chat", Modifier.size(16.dp), tint = c.muted)
                    isFork -> Icon(Icons.AutoMirrored.Filled.CallSplit, "Fork", Modifier.size(16.dp), tint = c.muted)
                    else -> Box(Modifier.size(5.dp).background(c.hairlineStrong))
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = if (snippets.isEmpty()) 13.dp else 10.dp)) {
                Text(
                    if (highlight.isEmpty()) AnnotatedString(chat.title.ifBlank { "New chat" })
                    else marked(chat.title.ifBlank { "New chat" }, highlight, c.accent),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = if (depth > 0) MaterialTheme.typography.bodyMedium.fontSize else MaterialTheme.typography.bodyMedium.fontSize * 1.07f,
                    ),
                    color = c.ink, fontWeight = if (running) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                snippets.forEach { passage ->
                    Text(
                        marked(passage, highlight, c.accent),
                        style = MaterialTheme.typography.bodySmall, color = c.muted,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                if (matchCount > snippets.size) Text(
                    "$matchCount matches", style = OcType.monoSmall, color = c.faint, modifier = Modifier.padding(top = 3.dp),
                )
            }
            if (running) { Spacer(Modifier.width(8.dp)); Tag("working", accent = true) }
            if (chat.pinned) { Spacer(Modifier.width(8.dp)); Icon(Icons.Default.PushPin, "Pinned", Modifier.size(13.dp), tint = c.accent) }
            Spacer(Modifier.width(10.dp))
            Text(shortAge(chat.updatedAt, now), style = OcType.monoSmall, color = c.faint)
            if (forkCount > 0) {
                Row(
                    Modifier.padding(start = 6.dp).clip(MaterialTheme.shapes.extraSmall).clickable(onClick = onToggle)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("$forkCount", style = OcType.monoSmall, color = c.muted)
                    Icon(
                        if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        if (expanded) "Hide forks" else "Show forks", Modifier.size(18.dp), tint = c.muted,
                    )
                }
            } else Spacer(Modifier.width(4.dp))
        }
        Hairline(Modifier.align(Alignment.BottomStart).padding(start = 20.dp))
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (chat.pinned) "Unpin" else "Pin") }, onClick = { menu = false; onPin() })
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text("Delete", color = c.danger) }, onClick = { menu = false; onDelete() })
        }
    }
}

@Composable
private fun PulsingDot() {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    AccentDot(8.dp, Modifier.alpha(a))
}




/** A row at the bottom of the menu. */
@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = Oc.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = c.muted)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = c.ink)
    }
}
