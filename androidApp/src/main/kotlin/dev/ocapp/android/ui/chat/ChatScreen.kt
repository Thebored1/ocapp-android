package dev.ocapp.android.ui.chat

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent

import dev.ocapp.android.ui.theme.Field
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.AppContainer
import dev.ocapp.android.LiveRun
import dev.ocapp.android.export.Exporter
import dev.ocapp.core.export.MarkdownExport
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.nowMillis
import dev.ocapp.android.data.chatModels
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.ui.graphics.SolidColor
import dev.ocapp.android.ui.theme.AccentDot
import dev.ocapp.android.ui.theme.CrosshairFrame
import androidx.compose.foundation.layout.width
import dev.ocapp.android.ui.theme.Hairline
import dev.ocapp.android.ui.theme.IconTile
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.Panel
import dev.ocapp.android.ui.theme.Paper
import dev.ocapp.android.ui.theme.Tag
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import dev.ocapp.core.model.Part
import androidx.compose.material.icons.filled.Menu
import dev.ocapp.android.ui.theme.Art
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.material.icons.outlined.Psychology
import dev.ocapp.core.tree.MessageTree
import kotlinx.coroutines.launch

/** Wires [ChatContent] to the app: data, runs, export, dialogs. */
@Composable
fun ChatScreen(
    container: AppContainer,
    chatId: String,
    back: () -> Unit,
    openChat: (String) -> Unit,
    openSettings: () -> Unit,
    draft: Chat? = null,
    /** Opened from a search across chats: find-in-chat starts with this text. */
    initialSearch: String? = null,
) {
    val stored by container.repo.observeChat(chatId).collectAsState(initial = null)
    // An unsaved new chat: shown from memory, written on first send.
    var draftChat by remember { mutableStateOf(draft) }
    val chat = stored ?: draftChat
    // null until the database answers: an existing chat must not flash the new-chat screen.
    val loadedMessages by container.repo.observeMessages(chatId).collectAsState(initial = null)
    val messages = loadedMessages.orEmpty()
    val loading = loadedMessages == null && draft == null
    val runs by container.runs.runs.collectAsState()
    val queuedHere = container.runs.queue.collectAsState().value[chatId].orEmpty()
    val pausedChats by container.runs.paused.collectAsState()
    val allChats by container.repo.observeChats().collectAsState(initial = emptyList())
    val online by container.network.online.collectAsState()
    val catalog by container.models.state.collectAsState()
    val settings by container.settings.state.collectAsState()
    val live = runs[chatId]
    val running = live != null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    val tree = remember(messages) { MessageTree(messages) }
    val path = remember(tree, chat?.activeLeafId) {
        val leaf = chat?.activeLeafId?.takeIf { tree[it] != null } ?: tree.newestLeaf()?.id
        tree.pathTo(leaf)
    }

    var input by remember { mutableStateOf("") }
    // Thinking level for a chat that hasn't started; fixed once the first message is sent.
    // The chat's thinking level; changing it applies from the next message.
    val chatEffort = dev.ocapp.core.agent.Conversation.reasoningEffortOf(path)
    var effort by remember(chatId, chatEffort) { mutableStateOf(chatEffort) }
    // Research: quick (no chip), deep (about two minutes) or max (unlimited); on from this message until changed.
    val chatResearch = dev.ocapp.core.agent.Conversation.researchModeOf(path)
    var research by remember(chatId, chatResearch) { mutableStateOf(chatResearch ?: "quick") }
    // New chat: keep this chat out of memory.
    var noMemory by remember(chatId) { mutableStateOf(false) }
    val memoryOn = container.settings.state.collectAsState().value.memory
    val modelInfo = chat?.modelId?.let { catalog.info[it] }
    val effortOptions = modelInfo?.efforts.orEmpty()
    if (effort != null && effort !in effortOptions) effort = null   // model changed to one without it
    // Photos and files waiting to go with the next question.
    val pending = remember { androidx.compose.runtime.mutableStateListOf<PendingAttachment>() }
    // Photos and files of the question being edited: removable, and more can be added.
    val editAttachments = remember { androidx.compose.runtime.mutableStateListOf<PendingAttachment>() }
    val reader = remember { dev.ocapp.android.data.AttachmentReader(context) }
    fun addUris(target: MutableList<PendingAttachment>, uris: List<android.net.Uri>) = uris.forEach { uri ->
        val id = dev.ocapp.core.model.newId()
        target += PendingAttachment(id, uri.lastPathSegment?.substringAfterLast('/') ?: "file")
        scope.launch {
            val result = runCatching { reader.read(uri) }
            val i = target.indexOfFirst { it.id == id }
            if (i >= 0) target[i] = result.fold(
                { part -> target[i].copy(name = (part as? Part.File)?.name ?: (part as? Part.Image)?.name ?: target[i].name, part = part) },
                { e -> target[i].copy(error = e.message ?: "Couldn't read it") },
            )
        }
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(6)) { addUris(pending, it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addUris(pending, it) }
    val editPickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(6)) { addUris(editAttachments, it) }
    val editPickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addUris(editAttachments, it) }
    var pickModel by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Message?>(null) }

    LaunchedEffect(Unit) { container.runs.errors.collect { snackbar.showSnackbar(it) } }
    // Opening the chat clears its "Answer ready" notification.
    // ...and so does coming back to the app with this chat already open.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(chatId, lifecycle) {
        val nm = androidx.core.app.NotificationManagerCompat.from(context)
        nm.cancel(chatId.hashCode())
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) nm.cancel(chatId.hashCode())
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun run(block: suspend (dev.ocapp.core.agent.RunControl, suspend (dev.ocapp.core.agent.AgentEvent) -> Unit) -> Unit) {
        if (!container.hasGoKey.value) { openSettings(); return }
        container.runs.start(chatId) { control, ev ->
            block(control, ev)
            container.autoTitle(chatId)
        }
    }

    /** Runs now, or after the answer in progress (the message waits in the queue). */
    fun queueOrRun(text: String, block: suspend (dev.ocapp.core.agent.RunControl, suspend (dev.ocapp.core.agent.AgentEvent) -> Unit) -> Unit) {
        if (!container.runs.isRunning(chatId) && container.runs.queue.value[chatId].isNullOrEmpty()) run(block)
        else container.runs.enqueue(chatId, text) { control, ev -> block(control, ev); container.autoTitle(chatId) }
    }

    fun send() {
        val text = input.trim()
        val ready = pending.mapNotNull { it.part }
        if ((text.isEmpty() && ready.isEmpty()) || pending.any { it.part == null && it.error == null }) return
        if (chat?.modelId == null) { pickModel = true; container.models.refresh(); return }
        input = ""
        pending.clear()
        keyboard?.hide()
        // Let go of the text box too: otherwise the keyboard comes back on its own later (a menu
        // closing, the app resuming) without the box being tapped.
        focus.clearFocus()
        val unsaved = if (stored == null) draftChat else null
        queueOrRun(text) { control, ev ->
            unsaved?.let { val t = nowMillis(); container.repo.upsertChat(it.copy(createdAt = t, updatedAt = t)) }
            // Only what changes on this message: thinking level, research mode.
            val e = if (path.isEmpty()) effort else if (effort != chatEffort) effort ?: dev.ocapp.core.agent.Conversation.AUTO_EFFORT else null
            val mode = if (research != (chatResearch ?: "quick")) research else null
            val off = if (path.isEmpty() && noMemory) true else null
            val settings = if (e != null || mode != null || off != null)
                listOf(Part.RunSettings(reasoningEffort = e, research = mode, noMemory = off)) else emptyList()
            container.conversation().send(chatId, text, attachments = settings + ready, onEvent = ev, control = control)
        }
    }

    val saveMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val c = chat ?: return@rememberLauncherForActivityResult
        if (uri != null) Exporter.writeTo(context, uri, MarkdownExport.export(c, path))
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalModelInfo provides catalog.info) {
    val seesImages = chat?.modelId?.let { catalog.info[it]?.seesImages }
    // Photos, files and text dragged in from another app (split screen) attach to the next message.
    var dragging by remember { mutableStateOf(false) }
    val activity = context as? android.app.Activity
    val dropTarget = remember(chatId) {
        object : androidx.compose.ui.draganddrop.DragAndDropTarget {
            override fun onEntered(event: androidx.compose.ui.draganddrop.DragAndDropEvent) { dragging = true }
            override fun onExited(event: androidx.compose.ui.draganddrop.DragAndDropEvent) { dragging = false }
            override fun onEnded(event: androidx.compose.ui.draganddrop.DragAndDropEvent) { dragging = false }
            override fun onDrop(event: androidx.compose.ui.draganddrop.DragAndDropEvent): Boolean {
                dragging = false
                val drag = event.toAndroidDragEvent()
                activity?.requestDragAndDropPermissions(drag)   // lets us read the other app's files
                val clip = drag.clipData ?: return false
                val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                if (uris.isNotEmpty()) { addUris(pending, uris); return true }
                val text = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.joinToString("\n").trim()
                if (text.isEmpty()) return false
                val name = "Dropped text: " + text.replace(Regex("\\s+"), " ").let { if (it.length > 32) it.take(32).trimEnd() + "…" else it }
                pending += PendingAttachment(dev.ocapp.core.model.newId(), name,
                    Part.File(name = name, mime = "text/plain", text = text, size = text.length.toLong(), kind = "dropped text"))
                return true
            }
        }
    }
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize().dragAndDropTarget(shouldStartDragAndDrop = { it.mimeTypes().isNotEmpty() }, target = dropTarget),
    ) {
    ChatContent(
        onAddToContext = { text -> pending += excerptAttachment(text) },
        initialSearch = initialSearch,
        noMemory = noMemory, onNoMemory = if (memoryOn) ({ noMemory = it }) else null,
        recentChats = allChats.filter { it.id != chatId }.sortedByDescending { it.updatedAt },
        onOpenChat = openChat,
        researchMode = research.takeIf { it != "quick" },
        onResearchMode = { research = it ?: "quick" },
        onAnswerNow = { container.runs.answerNow(chatId) },
        queued = queuedHere.map { it.id to it.text },
        queuePaused = chatId in pausedChats,
        onRemoveQueued = { container.runs.removeQueued(chatId, it) },
        onResumeQueue = { container.runs.resumeQueue(chatId) },
        effortOptions = effortOptions,
        effort = effort,
        defaultEffort = modelInfo?.defaultEffort,
        onEffort = { effort = it },
        attachments = pending,
        onAttachPhotos = { pickPhotos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onAttachFiles = { pickFiles.launch(arrayOf("*/*")) },
        onRemoveAttachment = { id -> pending.removeAll { it.id == id } },
        photoWarning = if (seesImages == false && pending.any { it.part is Part.Image })
            "${chat?.modelId} can't see photos. Pick a model that can, or remove them." else null,
        loading = loading,
        title = chat?.title.orEmpty(),
        modelId = chat?.modelId,
        forked = chat?.forkedFromChatId != null,
        path = path,
        position = { tree.siblingPosition(it) },
        live = live,
        online = online,
        input = input,
        snackbar = snackbar,
        onInput = { input = it },
        onSend = ::send,
        onStop = { container.runs.stop(chatId) },
        onBack = back,
        modelMenu = ModelMenuState(
            models = chatModels(catalog.models, settings),
            open = pickModel, loading = catalog.refreshing, error = catalog.error,
        ),
        onModelMenu = { open -> pickModel = open; if (open) container.models.refresh() },
        onModelSelected = { model ->
            scope.launch {
                if (stored == null) draftChat = draftChat?.copy(modelId = model)
                else chat?.let { container.repo.upsertChat(it.copy(modelId = model, updatedAt = nowMillis())) }
                if (container.settings.state.value.defaultModel == null) container.settings.update { it.copy(defaultModel = model) }
            }
        },
        onManageModels = openSettings,
        onOpenOriginal = { chat?.forkedFromChatId?.let(openChat) },
        onShare = { chat?.let { Exporter.shareMarkdown(context, it, MarkdownExport.export(it, path)) } },
        onSaveMarkdown = { chat?.let { saveMarkdown.launch(Exporter.fileName(it, "md")) } },
        onPdf = { chat?.let { Exporter.printPdf(context, it, MarkdownExport.export(it, path)) } },
        onEdit = { m ->
            editAttachments.clear()
            editAttachments += editAttachmentsOf(m.parts)
            editing = m
        },
        onCopy = { m -> copy(context, if (m.role == Role.User) m.text else AssistantView.of(m.parts).answer) },
        onFork = { m -> scope.launch { openChat(container.fork(m.id)) } },
        onRegenerate = { m -> run { control, ev -> container.conversation().regenerate(m.id, control = control, onEvent = ev, effort = effort ?: dev.ocapp.core.agent.Conversation.AUTO_EFFORT) } },
        onContinue = { m -> run { control, ev -> container.conversation().resume(m.id, control = control, onEvent = ev) } },
        onSwitch = { m, delta -> switchSibling(container, scope, tree, m, delta) },
    )
    if (dragging) dev.ocapp.android.ui.chat.DropOverlay()
    }
    }

    editing?.let { m ->
        var text by remember(m.id) { mutableStateOf(m.text) }
        val reading = editAttachments.any { it.part == null && it.error == null }
        val canSend = (text.isNotBlank() || editAttachments.any { it.part != null }) && !reading
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit message") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Sends as a new branch. The original stays available.", style = MaterialTheme.typography.bodySmall)
                    AttachmentTray(editAttachments) { id -> editAttachments.removeAll { it.id == id } }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            editPickPhotos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Text("Add photos") }
                        TextButton(onClick = { editPickFiles.launch(arrayOf("*/*")) }) { Text("Add files") }
                    }
                    if (reading) Text(
                        "Reading attachments…", style = MaterialTheme.typography.bodySmall,
                        color = Oc.colors.muted, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                    Field(text, { text = it }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            },
            confirmButton = {
                TextButton(enabled = canSend, onClick = {
                    editing = null
                    val parts = editAttachments.mapNotNull { it.part }
                    run { control, ev ->
                        container.conversation().edit(m.id, text.trim(), control = control, onEvent = ev, attachments = parts, effort = effort ?: dev.ocapp.core.agent.Conversation.AUTO_EFFORT)
                    }
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

private fun switchSibling(container: AppContainer, scope: kotlinx.coroutines.CoroutineScope, tree: MessageTree, m: Message, delta: Int) {
    val sibs = tree.siblingsOf(m.id)
    val target = sibs.getOrNull(sibs.indexOfFirst { it.id == m.id } + delta) ?: return
    scope.launch {
        val leaf = tree.newestLeafUnder(target.id) ?: target
        container.repo.chat(m.chatId)?.let {
            container.repo.upsertChat(it.copy(activeLeafId = leaf.id, updatedAt = dev.ocapp.core.model.nowMillis()))
        }
    }
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("message", text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}


