package dev.ocapp.android.ui.chat

import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.LiveRun
import dev.ocapp.core.export.MarkdownExport
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.nowMillis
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
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.TravelExplore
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

/** The chat screen as plain state + callbacks (also rendered by screenshot tests). */
@Composable
fun ChatContent(
    title: String,
    modelId: String?,
    forked: Boolean,
    path: List<Message>,
    position: (String) -> Pair<Int, Int>,
    live: LiveRun?,
    online: Boolean,
    input: String,
    snackbar: SnackbarHostState,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    modelMenu: ModelMenuState,
    onModelMenu: (Boolean) -> Unit,
    onModelSelected: (String) -> Unit,
    onManageModels: () -> Unit,
    onOpenOriginal: () -> Unit,
    onShare: () -> Unit,
    onSaveMarkdown: () -> Unit,
    onPdf: () -> Unit,
    onEdit: (Message) -> Unit,
    onCopy: (Message) -> Unit,
    onFork: (Message) -> Unit,
    onRegenerate: (Message) -> Unit,
    onContinue: (Message) -> Unit,
    onSwitch: (Message, Int) -> Unit,
    now: Long = dev.ocapp.core.model.nowMillis(),
    loading: Boolean = false,
    attachments: List<PendingAttachment> = emptyList(),
    /** Research mode for the next messages: "deep" (about two minutes), "max" (unlimited); null = quick. */
    researchMode: String? = null,
    onResearchMode: ((String?) -> Unit)? = null,
    /** While research is running: stop it and write the answer from what is already here. */
    onAnswerNow: (() -> Unit)? = null,
    /** Messages waiting for the current answer (id to text), oldest first. */
    queued: List<Pair<String, String>> = emptyList(),
    /** The queue waits because the answer was stopped. */
    queuePaused: Boolean = false,
    onRemoveQueued: (String) -> Unit = {},
    onResumeQueue: () -> Unit = {},
    /** Thinking levels the model accepts (empty hides the chip). */
    effortOptions: List<String> = emptyList(),
    effort: String? = null,
    defaultEffort: String? = null,
    onEffort: (String?) -> Unit = {},
    onAttachPhotos: () -> Unit = {},
    onAttachFiles: () -> Unit = {},
    onRemoveAttachment: (String) -> Unit = {},
    photoWarning: String? = null,
    /** Shown on the home screen of a new chat (newest first); empty = suggestions instead. */
    recentChats: List<dev.ocapp.core.model.Chat> = emptyList(),
    onOpenChat: (String) -> Unit = {},
    /** Website: the whole painting at the full width (never cropped). App: the whole painting within the space left. */
    cropArt: Boolean = false,
    /** Website: the conversation and the message box keep to a readable column, centred. */
    maxContentWidth: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified,
    /** Menu item to bring your Settings instructions into this chat (null = hidden). */
    /** Selected chat text → the input box as an attachment; null = only Copy. */
    onAddToContext: ((String) -> Unit)? = null,
    /** New chat only: "Don't record memory from this chat" (null hides it, e.g. memory is off). */
    noMemory: Boolean = false,
    onNoMemory: ((Boolean) -> Unit)? = null,
    /** Opened from a search across chats: find-in-chat starts with this text, at its newest match. */
    initialSearch: String? = null,
    /** Website: top-right menu item that starts an incognito chat (memory isn't read or saved); null hides it. */
    onIncognito: (() -> Unit)? = null,
    /** This chat is incognito: shown under the title. */
    incognito: Boolean = false,
) {
    val running = live != null
    val c = Oc.colors

    Paper {
    // Find in chat (top-right menu): matches across questions and answers, stepped with up/down.
    var searching by remember(initialSearch) { mutableStateOf(initialSearch != null) }
    var query by remember(initialSearch) { mutableStateOf(initialSearch.orEmpty()) }
    var currentMatch by remember { mutableStateOf(0) }
    val matches = remember(query, path) { findInChat(path, query) }
    // From a search across chats, start at the newest match (the one the sidebar showed first).
    var startAtNewest by remember(initialSearch) { mutableStateOf(initialSearch != null) }
    LaunchedEffect(matches) {
        if (startAtNewest && matches.isNotEmpty()) { currentMatch = matches.lastIndex; startAtNewest = false }
    }
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                ChatTopBar(title, forked, path, onBack, onShare, onSaveMarkdown, onPdf, onOpenOriginal, loading,
                    onSearch = { searching = true }, onIncognito = onIncognito, incognito = incognito)
            },
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
                if (!online) OfflineStrip(running)

                val listState = rememberLazyListState()
                if (searching) SearchBar(
                    query = query,
                    onQuery = { query = it; currentMatch = 0 },
                    count = matches.size, current = currentMatch,
                    onPrev = { if (matches.isNotEmpty()) currentMatch = (currentMatch - 1 + matches.size) % matches.size },
                    onNext = { if (matches.isNotEmpty()) currentMatch = (currentMatch + 1) % matches.size },
                    onClose = { searching = false; query = "" },
                    autoFocus = initialSearch == null,
                )
                // Bring the current match into view: the message, then roughly where in it the match sits.
                LaunchedEffect(matches, currentMatch, searching) {
                    val m = matches.getOrNull(currentMatch) ?: return@LaunchedEffect
                    if (!searching) return@LaunchedEffect
                    listState.scrollToItem(m.message)
                    androidx.compose.runtime.withFrameNanos { }
                    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == m.message } ?: return@LaunchedEffect
                    val viewport = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
                    val into = (item.size * m.fraction).toInt() - viewport / 3
                    if (into > 0) listState.scrollToItem(m.message, into)
                }
                val scrollScope = rememberCoroutineScope()
                // Follow the stream only while you're at the bottom. Scrolling up stops it; scrolling
                // back to the bottom (or sending) resumes it.
                var follow by remember { mutableStateOf(true) }
                val dragged by listState.interactionSource.collectIsDraggedAsState()
                val currentPath by rememberUpdatedState(path)
                val currentLive by rememberUpdatedState(live)
                val currentFollow by rememberUpdatedState(follow)
                val currentDragged by rememberUpdatedState(dragged)
                // The last message grows when Markdown is parsed, not only when text arrives; follow that too.
                // Only the last message's own height: the last *visible* item changes on every scroll,
                // which used to make this loop fight your finger even with nothing generating.
                val lastItemHeight by androidx.compose.runtime.derivedStateOf {
                    val info = listState.layoutInfo
                    info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == info.totalItemsCount - 1 }?.size ?: -1
                }
                val currentRunningForFollow by rememberUpdatedState(running)
                // Parse the chat's answers off the main thread as it opens, so scrolling doesn't parse them.
                LaunchedEffect(path.size, path.lastOrNull()?.id) {
                    val messages = path
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        MarkdownCache.prewarm(messages.filter { it.role == Role.Assistant && it.status != MessageStatus.Streaming }
                            .map { AssistantView.showMemoryTags(AssistantView.of(it.parts).answer) })
                    }
                }
                // At bottom = the last message is fully visible. canScrollForward also counts the list's
                // bottom padding, so it would never say "bottom" and follow would never resume.
                fun atBottom(): Boolean {
                    val info = listState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull() ?: return true
                    return last.index == info.totalItemsCount - 1 && last.offset + last.size <= info.viewportEndOffset + 1
                }
                LaunchedEffect(listState) {
                    snapshotFlow { currentDragged to atBottom() }.collect { (drag, bottom) ->
                        if (drag && !bottom) follow = false
                        if (bottom && !drag) follow = true
                    }
                }
                LaunchedEffect(path.size) { follow = true }
                LaunchedEffect(searching) { if (searching) follow = false }

                suspend fun scrollToBottom(messages: List<Message>) {
                    if (messages.isEmpty()) return
                    // Wait one frame: the new text has been laid out, so the measured height is current.
                    androidx.compose.runtime.withFrameNanos { }
                    // The list clamps this offset to its real end while it measures, so the end lands at
                    // the bottom even if the last message grew in that same layout (a step computed from
                    // the previous frame's size left a strip of the answer below the edge).
                    listState.scrollToItem(messages.lastIndex, scrollOffset = Int.MAX_VALUE)
                }

                LaunchedEffect(listState) {
                    // One long-lived loop instead of restarting a scroll effect for every token. It only moves
                    // the list while an answer is being written, or when the chat opens or gains a message;
                    // otherwise scrolling is entirely yours.
                    var lastSize = -1
                    snapshotFlow {
                        currentPath.size to (currentPath.lastOrNull()?.updatedAt ?: 0L) to
                            ((currentLive?.text?.length ?: 0) + (currentLive?.reasoning?.length ?: 0) + lastItemHeight)
                    }.collect {
                        val grew = currentPath.size != lastSize
                        lastSize = currentPath.size
                        if (!currentFollow || currentDragged) return@collect
                        if (!grew && !currentRunningForFollow) return@collect
                        if (!grew && listState.isScrollInProgress) return@collect
                        scrollToBottom(currentPath)
                    }
                }
                // The usage line and actions only appear when the run ends; make sure they are in view.
                val currentRunning by rememberUpdatedState(running)
                LaunchedEffect(running) {
                    if (!currentRunning && currentFollow) scrollToBottom(currentPath)
                }
                // The research mode each turn ran in (from the settings on its question; latest wins).
                val modes = remember(path) {
                    var cur: String? = null
                    path.map { m ->
                        if (m.role == Role.User) m.parts.filterIsInstance<Part.RunSettings>().firstNotNullOfOrNull { it.research }?.let { cur = it.takeIf { r -> r != "quick" } }
                        cur
                    }
                }
                if (loading) Spacer(Modifier.weight(1f))
                else if (path.isEmpty()) EmptyChat(Modifier.weight(1f), now, recentChats.take(4), onOpenChat, cropArt) { onInput(it) }
                else ChatSelection(onAddToContext, Modifier.weight(1f).fillMaxWidth()) { androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                // The list stays full width (scrolls anywhere); a wide window pads it into a centred column.
                val side = if (maxContentWidth == androidx.compose.ui.unit.Dp.Unspecified) 18.dp
                    else maxOf(18.dp, (maxWidth - maxContentWidth) / 2)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = side, end = side, top = 16.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    itemsIndexed(path, key = { _, m -> m.id }) { index, m ->
                        val (pos, count) = position(m.id)
                        val branch = BranchState(pos, count, prev = { onSwitch(m, -1) }, next = { onSwitch(m, +1) })
                        val isLast = m.id == path.last().id
                        when (m.role) {
                            Role.User -> UserMessage(m, branch, enabled = !running,
                                onEdit = { onEdit(m) }, onCopy = { onCopy(m) }, onFork = { onFork(m) })
                            else -> AssistantMessage(
                                m, branch, run = if (isLast) live else null, enabled = !running,
                                onCopy = { onCopy(m) }, onRegenerate = { onRegenerate(m) },
                                onContinue = { onContinue(m) }, onFork = { onFork(m) }, mode = modes.getOrNull(index),
                            )
                        }
                    }
                }
                // Back-to-latest button while you're reading further up.
                if (!follow) Box(
                    Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 8.dp)
                        .clip(MaterialTheme.shapes.small).background(c.sunken)
                        .clickable {
                            follow = true
                            scrollScope.launch { scrollToBottom(path) }
                        },
                ) {
                    Icon(Icons.Default.ArrowDownward, "Jump to latest", Modifier.padding(8.dp).size(18.dp), tint = c.ink)
                }
                } }
                if (path.isEmpty() && !cropArt) onNoMemory?.let { set ->
                    Box(Modifier.padding(start = 26.dp, end = 16.dp, bottom = 8.dp)) { PrivateToggle(noMemory, set, c.muted) }
                }
                // "Answer now" belongs to the run in progress: shown while it researches (a deep or max turn,
                // or sub-agents at work), whatever the mode chip now says for the next message.
                val researching = live != null && !live.afterAnswer && !live.answeringNow &&
                    (modes.lastOrNull() != null || live.activeTools.isNotEmpty())
                Composer(input, onInput, running, onSend, onStop, attachments, onRemoveAttachment, photoWarning,
                    onAnswerNow = onAnswerNow?.takeIf { researching },
                    queued = queued, queuePaused = queuePaused, onRemoveQueued = onRemoveQueued, onResumeQueue = onResumeQueue,
                    // Centred under the messages, a little wider than them (plus the box's own 22 dp side margins).
                    modifier = if (maxContentWidth == androidx.compose.ui.unit.Dp.Unspecified) Modifier
                        else Modifier.align(Alignment.CenterHorizontally).widthIn(max = maxContentWidth + 88.dp), leading = {
                    AttachButton(onAttachPhotos, onAttachFiles)
                }, trailing = {
                    val showEffort = effortOptions.isNotEmpty()
                    ModelChip(modelId, modelMenu, onModelMenu, onModelSelected, onManageModels, maxLabel = if (showEffort) 110.dp else 170.dp)
                    if (showEffort) {
                        Spacer(Modifier.width(6.dp))
                        EffortChip(effort, effortOptions, defaultEffort, onEffort)
                    }
                    onResearchMode?.let { pick ->
                        Spacer(Modifier.width(6.dp))
                        ResearchChip(researchMode, pick)
                    }
                    Spacer(Modifier.width(6.dp))
                })
            }
        }
    }
}

@Composable
private fun ChatTopBar(
    title: String, forked: Boolean, path: List<Message>,
    onBack: () -> Unit, onShare: () -> Unit, onSaveMarkdown: () -> Unit, onPdf: () -> Unit, onOpenOriginal: () -> Unit,
    loading: Boolean = false,
    /** Opens find-in-chat. */
    onSearch: () -> Unit = {},
    onIncognito: (() -> Unit)? = null,
    incognito: Boolean = false,
) {
    val c = Oc.colors
    var menu by remember { mutableStateOf(false) }
    val has = path.isNotEmpty()
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Default.Menu, "Chats and settings", onBack, size = 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(if (loading) "" else title.ifBlank { "New chat" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, color = c.ink)
                val turns = path.count { it.role == Role.User }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (incognito) Icon(Icons.Outlined.Lock, null, Modifier.size(11.dp), tint = c.faint)
                    if (forked) Icon(Icons.AutoMirrored.Filled.CallSplit, null, Modifier.size(11.dp), tint = c.faint)
                    MonoLabel(
                        listOfNotNull(if (incognito) "incognito" else null, if (forked) "fork" else null, if (loading) null else if (turns == 0) "draft" else "$turns ${if (turns == 1) "question" else "questions"}")
                            .joinToString(" · "),
                        color = c.faint, style = OcType.labelSmall,
                    )
                }
            }
            if (has) IconTile(Icons.Outlined.IosShare, "Share as Markdown", onShare, size = 44.dp, tint = c.muted)
            Box {
                IconTile(Icons.Default.MoreVert, "More", { menu = true }, size = 44.dp, tint = c.muted)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Search in chat") }, enabled = has, onClick = { menu = false; onSearch() },
                        leadingIcon = { Icon(Icons.Default.Search, null) })
                    DropdownMenuItem(text = { Text("Share as Markdown") }, enabled = has, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text("Save Markdown to…") }, enabled = has, onClick = { menu = false; onSaveMarkdown() })
                    DropdownMenuItem(text = { Text("Export PDF") }, enabled = has, onClick = { menu = false; onPdf() })
                    onIncognito?.let { start ->
                        DropdownMenuItem(text = { Text("New incognito chat") }, onClick = { menu = false; start() },
                            leadingIcon = { Icon(Icons.Outlined.Lock, null) })
                    }
                    if (forked) {
                        Spacer(Modifier.height(4.dp))
                        DropdownMenuItem(
                            text = { Text("Open original chat") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.CallSplit, null) },
                            onClick = { menu = false; onOpenOriginal() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineStrip(running: Boolean) {
    val c = Oc.colors
    Column {
        Row(
            Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Tag("offline", accent = true)
            Text(
                if (running) "The answer continues when you're back online." else "You can still send; it goes out when you're back.",
                style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 2,
            )
        }
        Hairline()
    }
}

/** The model's official name from OpenCode Go's list ("DeepSeek V4.1 Flash 1017"); else a tidied id. */
@Composable
fun modelDisplayName(id: String): String =
    LocalModelInfo.current[id]?.name?.takeIf { it.isNotBlank() && it != id } ?: modelLabel(id)

/** "deepseek-v4.1-flash" → "Deepseek V4.1 Flash": dashes to spaces, each word capitalised (display only). */
fun modelLabel(id: String): String =
    id.split('-', '_').filter { it.isNotBlank() }.joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }

/** What the in-chat model menu shows: the models picked in Settings (or all). */
data class ModelMenuState(
    val models: List<String>,
    val open: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

@Composable
private fun ModelChip(
    modelId: String?,
    menu: ModelMenuState,
    onMenu: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onManage: () -> Unit,
    maxLabel: androidx.compose.ui.unit.Dp = 200.dp,
) {
    val c = Oc.colors
    Box {
        Row(
            // Same height and pill shape as the round "+" next to it.
            Modifier.height(34.dp).clip(MaterialTheme.shapes.small)
                .background(if (modelId == null) c.accentSoft else c.sunken)
                .clickable { onMenu(true) }
                .padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(modelId?.let { modelDisplayName(it) } ?: "Choose a model", style = OcType.mono, color = if (modelId == null) c.accentInk else c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = maxLabel))
            Icon(Icons.Default.UnfoldMore, "Change model", Modifier.padding(start = 4.dp).size(14.dp), tint = c.muted)
        }
        DropdownMenu(expanded = menu.open, onDismissRequest = { onMenu(false) }, modifier = Modifier.heightIn(max = 420.dp), properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
            MonoLabel("Model", color = c.faint, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            // The chat's own model stays listed even if it was hidden in Settings.
            val items = if (modelId != null && modelId !in menu.models) listOf(modelId) + menu.models else menu.models
            when {
                items.isEmpty() && menu.loading -> DropdownMenuItem(text = { Text("Loading models…") }, onClick = {}, enabled = false)
                items.isEmpty() -> DropdownMenuItem(
                    text = { Text(menu.error?.let { "Couldn't load models" } ?: "No models yet", color = c.danger) },
                    onClick = {}, enabled = false,
                )
            }
            items.forEach { m ->
                DropdownMenuItem(
                    text = { Text(modelDisplayName(m), style = OcType.mono, color = c.ink, fontWeight = if (m == modelId) FontWeight.SemiBold else FontWeight.Normal) },
                    leadingIcon = { if (m == modelId) AccentDot(8.dp) else Box(Modifier.size(8.dp)) },
                    onClick = { onMenu(false); if (m != modelId) onSelect(m) },
                )
            }
            // Only worth saying once the chat has a cached prompt to lose.
            if (modelId != null && items.size > 1) Text(
                "Switching mid-chat is fine; the new model just starts without the cached prompt.",
                style = MaterialTheme.typography.bodySmall, color = c.muted,
                modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            )
            Spacer(Modifier.height(4.dp))
            DropdownMenuItem(
                text = { Text("Manage models") },
                leadingIcon = { Icon(Icons.Default.Tune, null, tint = c.muted) },
                onClick = { onMenu(false); onManage() },
            )
        }
    }
}

private val SUGGESTIONS = listOf(
    "Find 3 recent papers on retrieval-augmented generation, with PDF links",
    "What changed in AI this week? Cite sources",
    "Explain how mRNA vaccines work, using primary sources",
    "Compare the latest Pixel and Galaxy phones on battery life",
)

/** Poster-style start screen: a big lowercase question, a timestamp, and a few starters. */
@Composable
private fun EmptyChat(
    modifier: Modifier, now: Long, recent: List<dev.ocapp.core.model.Chat>, onOpenChat: (String) -> Unit, cropArt: Boolean,
    onSuggestion: (String) -> Unit,
) {
    val c = Oc.colors
    // Website: the greeting and recent chats sit on the painting (whole, at the full width; it fades
    // into the page if they need more room). App: the whole painting, as large as fits the width and
    // the height left over, with the greeting below it.
    val onArt = cropArt
    val ink = if (onArt) Color.White else c.ink
    val muted = if (onArt) Color.White.copy(alpha = 0.78f) else c.muted
    val faint = if (onArt) Color.White.copy(alpha = 0.6f) else c.faint
    val art = Art.concert
    val painter = org.jetbrains.compose.resources.painterResource(art.res)
    val aspect = painter.intrinsicSize.let { if (it.width > 0f && it.height > 0f) it.width / it.height else 2853f / 1700f }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
        val viewport = maxHeight
        androidx.compose.ui.layout.Layout(
            content = {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(if (onArt) c.paper else Color.Transparent)) {
                    if (onArt) {
                        // Natural size at the top; dark on the left where the text is, fading into the page below.
                        Box(Modifier.fillMaxWidth().aspectRatio(aspect)) {
                            androidx.compose.foundation.Image(
                                painter, art.title, contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                                alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize(),
                            )
                            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(
                                0f to Color.Black.copy(alpha = 0.78f), 0.55f to Color.Black.copy(alpha = 0.45f), 1f to Color.Black.copy(alpha = 0.15f),
                            )))
                            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                                0.6f to Color.Transparent, 1f to c.paper,
                            )))
                        }
                        Column(Modifier.align(Alignment.TopEnd).padding(16.dp), horizontalAlignment = Alignment.End) {
                            Text(art.title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${art.artist} · ${art.year}", style = OcType.monoSmall, color = Color.White.copy(alpha = 0.75f))
                            Text(Art.CREDIT, style = OcType.labelSmall, color = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(top = 2.dp))
                        }
                    } else {
                        androidx.compose.foundation.Image(
                            painter, art.title, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            alignment = Alignment.Center, modifier = Modifier.fillMaxSize(),
                        )
                        Box(Modifier.fillMaxSize().background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f)),
                        ))
                        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                            Text(art.title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${art.artist} · ${art.year}", style = OcType.monoSmall, color = Color.White.copy(alpha = 0.75f))
                            Text(Art.CREDIT, style = OcType.labelSmall, color = Color.White.copy(alpha = 0.5f), modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                }
                Column {
                Spacer(Modifier.height(if (onArt) 0.dp else 22.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AccentDot(8.dp)
                    MonoLabel(dev.ocapp.android.ui.formatStamp(now), color = faint)
                }
                Text(
                    "What do you\nwant to know?", style = MaterialTheme.typography.displaySmall, color = ink,
                    modifier = Modifier.padding(top = 14.dp),
                )
                Text(
                    "I search the web, read the sources and cite them.",
                    style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
                )
                if (recent.isNotEmpty()) {
                    MonoLabel("Recent", color = faint, modifier = Modifier.padding(bottom = 6.dp))
                    // Hairline-ruled rows, like a table: title, then the age in mono.
                    // On the website's painting: no lines between the rows.
                    val rule = if (onArt) Color.Transparent else c.hairline
                    Column {
                        Hairline(color = rule)
                        recent.forEach { chat ->
                            Row(Modifier.fillMaxWidth().clickable { onOpenChat(chat.id) }.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(chat.title.ifBlank { "Untitled chat" }, style = MaterialTheme.typography.bodyMedium, color = ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(ageOf(chat.updatedAt, now), style = OcType.monoSmall, color = faint)
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(14.dp), tint = faint)
                            }
                            Hairline(color = rule)
                        }
                    }
                } else {
                    MonoLabel("Try", color = faint, modifier = Modifier.padding(bottom = 8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SUGGESTIONS.forEach { s ->
                            Panel(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
                                color = if (onArt) Color.Black.copy(alpha = 0.4f) else c.surface,
                                onClick = { onSuggestion(s) }) {
                                Row(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Outlined.Lightbulb, null, Modifier.size(16.dp), tint = c.accent)
                                    Text(s, style = MaterialTheme.typography.bodyMedium, color = ink)
                                }
                            }
                        }
                    }
                }
                    Spacer(Modifier.height(20.dp))
                }
            },
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = SIDE_MARGIN),
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val top = SIDE_MARGIN.roundToPx()
            if (onArt) {
                // The text inside the painting, with a margin; the painting's box grows if the text needs more room
                // (ART_TEXT_TOP keeps it clear of the caption).
                val inset = ART_INSET.roundToPx()
                val textTop = ART_TEXT_TOP.roundToPx()
                val below = measurables[1].measure(androidx.compose.ui.unit.Constraints(maxWidth = (width - 2 * inset).coerceAtLeast(0)))
                // Text at the bottom of the painting (it ends with its own 20 dp gap).
                val boxHeight = maxOf((width / aspect).toInt(), textTop + below.height + ART_TEXT_BOTTOM.roundToPx())
                val box = measurables[0].measure(androidx.compose.ui.unit.Constraints.fixed(width, boxHeight))
                layout(width, top + boxHeight) {
                    box.place(0, top)
                    below.place(inset, top + boxHeight - below.height - ART_TEXT_BOTTOM.roundToPx())
                }
            } else {
                val below = measurables[1].measure(androidx.compose.ui.unit.Constraints(maxWidth = width))
                val room = maxOf(MIN_ART_HEIGHT.roundToPx(), viewport.roundToPx() - top - below.height)
                val artHeight = minOf((width / aspect).toInt(), room)
                val artWidth = (artHeight * aspect).toInt().coerceAtMost(width)
                val artBox = measurables[0].measure(androidx.compose.ui.unit.Constraints.fixed(artWidth, artHeight))
                layout(width, top + artHeight + below.height) {
                    artBox.place(0, top)
                    below.place(0, top + artHeight)
                }
            }
        }
    }
}

private val SIDE_MARGIN = 22.dp
private val MIN_ART_HEIGHT = 200.dp
private val ART_INSET = 28.dp
private val ART_TEXT_TOP = 32.dp
private val ART_TEXT_BOTTOM = 8.dp

/**
 * Research depth: tap to toggle deep on/off, long-press for Quick / Deep / Max. Deep aims at about
 * two minutes with 2–4 sub-agents; Max is the old unlimited run with 4–8 and up to three rounds.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ResearchChip(mode: String?, onPick: (String?) -> Unit) {
    val c = Oc.colors
    val deep = dev.ocapp.core.agent.DeepResearchSetup
    var menu by remember { mutableStateOf(false) }
    val on = mode != null
    val max = mode == deep.MODE_MAX
    fun pick(next: String?) { menu = false; onPick(next) }
    Box {
        Row(
            Modifier.height(34.dp).clip(MaterialTheme.shapes.small).background(if (on) c.accentSoft else c.sunken)
                .combinedClickable(
                    onClick = { onPick(if (on) null else deep.MODE_DEEP) },
                    onLongClick = { menu = true },
                ).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.TravelExplore, null, Modifier.size(15.dp), tint = if (on) c.accent else c.muted)
            Spacer(Modifier.width(5.dp))
            Text(if (max) "Max" else "Deep", style = OcType.mono, color = if (on) c.accentInk else c.ink, maxLines = 1)
        }
        // Not focusable: opening it doesn't take focus from the text box, so the keyboard stays up.
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
            MonoLabel("Research", color = c.faint, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            ResearchOption("Quick", "Fastest: one small sub-agent round", mode == null) { pick(null) }
            ResearchOption("Deep", "About two minutes, 2–4 sub-agents", mode == deep.MODE_DEEP) { pick(deep.MODE_DEEP) }
            ResearchOption("Max", "Unlimited rounds and sources; takes as long as it needs", max) { pick(deep.MODE_MAX) }
            Text(
                "Long-press the chip for Quick, Deep or Max. Applies from your next message.",
                style = MaterialTheme.typography.bodySmall, color = c.muted,
                modifier = Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ResearchOption(label: String, description: String, selected: Boolean, onPick: () -> Unit) {
    val c = Oc.colors
    DropdownMenuItem(
        text = {
            Column {
                Text(label, style = OcType.mono, color = c.ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                Text(description, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        },
        leadingIcon = { if (selected) AccentDot(8.dp) else Box(Modifier.size(8.dp)) },
        onClick = onPick,
    )
}

/** Thinking level for a new chat: "Auto" (the model's default) or one of the levels it lists. */
@Composable
private fun EffortChip(effort: String?, options: List<String>, defaultEffort: String?, onPick: (String?) -> Unit) {
    val c = Oc.colors
    var open by remember { mutableStateOf(false) }
    fun label(e: String) = e.replaceFirstChar { it.uppercaseChar() }
    Box {
        Row(
            Modifier.height(34.dp).clip(MaterialTheme.shapes.small)
                .background(if (effort != null) c.accentSoft else c.sunken)
                .clickable { open = true }.padding(start = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Psychology, null, Modifier.size(15.dp), tint = if (effort != null) c.accent else c.muted)
            Spacer(Modifier.width(5.dp))
            Text(effort?.let(::label) ?: "Auto", style = OcType.mono, color = c.ink, maxLines = 1)
            Icon(Icons.Default.UnfoldMore, "Thinking level", Modifier.padding(start = 4.dp).size(14.dp), tint = c.muted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
            MonoLabel("Thinking", color = c.faint, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            (listOf<String?>(null) + options).forEach { e ->
                DropdownMenuItem(
                    text = {
                        Text(
                            e?.let(::label) ?: ("Auto" + (defaultEffort?.let { " (${label(it)})" } ?: "")),
                            style = OcType.mono, color = c.ink, fontWeight = if (e == effort) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                    leadingIcon = { if (e == effort) AccentDot(8.dp) else Box(Modifier.size(8.dp)) },
                    onClick = { open = false; onPick(e) },
                )
            }
            Text(
                "Applies from your next message. Changing it mid-chat means that message re-reads the chat without the cache.",
                style = MaterialTheme.typography.bodySmall, color = c.muted,
                modifier = Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** "+" in the input box: attach photos or files. */
@Composable
private fun AttachButton(onPhotos: () -> Unit, onFiles: () -> Unit) {
    val c = Oc.colors
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(34.dp).clip(MaterialTheme.shapes.small).background(c.sunken).clickable { open = true },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.Add, "Attach", Modifier.size(18.dp), tint = c.ink) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, properties = androidx.compose.ui.window.PopupProperties(focusable = false)) {
            DropdownMenuItem(text = { Text("Photos") }, leadingIcon = { Icon(Icons.Outlined.Image, null) },
                onClick = { open = false; onPhotos() })
            DropdownMenuItem(text = { Text("Files (PDF, Word, text)") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, null) },
                onClick = { open = false; onFiles() })
        }
    }
}

/** Input panel: text on top, controls (model, send) along the bottom edge. */
@Composable
private fun Composer(
    text: String, onText: (String) -> Unit, running: Boolean, onSend: () -> Unit, onStop: () -> Unit,
    attachments: List<PendingAttachment>, onRemove: (String) -> Unit, warning: String?,
    onAnswerNow: (() -> Unit)? = null,
    queued: List<Pair<String, String>> = emptyList(),
    queuePaused: Boolean = false,
    onRemoveQueued: (String) -> Unit = {},
    onResumeQueue: () -> Unit = {},
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    /** Model, effort and research menus: at the end of the toolbar, next to Send. */
    trailing: @Composable () -> Unit = {},
) {
    val c = Oc.colors
    // A filled box with a soft shadow (no border), so it stands out on the page in both themes.
    Panel(
        modifier.fillMaxWidth().navigationBarsPadding().padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 2.dp)
            .shadow(if (c.isDark) 0.dp else 8.dp, RoundedCornerShape(6.dp), ambientColor = Color.Black.copy(alpha = 0.10f), spotColor = Color.Black.copy(alpha = 0.10f)),
        shape = RoundedCornerShape(6.dp), color = if (c.isDark) c.surface else Color.White,
    ) {
        onAnswerNow?.let { answerNow ->
            Row(
                Modifier.fillMaxWidth().clickable(onClick = answerNow).background(c.accentSoft)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Stop, null, Modifier.size(14.dp), tint = c.accent)
                Text("Answer now with what it has", style = MaterialTheme.typography.bodySmall, color = c.accentInk)
                Spacer(Modifier.weight(1f))
                MonoLabel("stop researching", color = c.accentInk, style = OcType.labelSmall)
            }
        }
        if (queued.isNotEmpty()) QueuedList(queued, queuePaused, onRemoveQueued, onResumeQueue)
        AttachmentTray(attachments, onRemove)
        warning?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = c.danger, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp))
        }
        Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            if (text.isEmpty()) Text(if (attachments.isEmpty()) "Ask anything" else "Ask about these…",
                style = MaterialTheme.typography.bodyLarge, color = c.faint)
            BasicTextField(
                text, onText, maxLines = 6,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Attach and the menus together on the left; only Send on the right.
            leading()
            Spacer(Modifier.width(6.dp))
            trailing()
            Spacer(Modifier.weight(1f))
            val reading = attachments.any { it.part == null && it.error == null }
            val canSend = (text.isNotBlank() || attachments.any { it.part != null }) && !reading
            // While an answer runs: Stop, and next to it Send, which queues the message for after it.
            if (running && canSend) {
                Box(
                    Modifier.size(34.dp).clip(MaterialTheme.shapes.small).background(c.sunken).clickable(onClick = onStop),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Stop, "Stop", Modifier.size(18.dp), tint = c.ink) }
                Spacer(Modifier.width(6.dp))
            }
            Box(
                Modifier.size(34.dp).clip(MaterialTheme.shapes.small)
                    .background(when { canSend -> c.accent; running -> c.ink; else -> c.sunken })
                    .clickable(enabled = running || canSend, onClick = if (canSend) onSend else onStop),
                contentAlignment = Alignment.Center,
            ) {
                if (running && !canSend) Icon(Icons.Default.Stop, "Stop", Modifier.size(18.dp), tint = c.paper)
                else Icon(Icons.Default.ArrowUpward, if (running) "Queue" else "Send", Modifier.size(18.dp), tint = if (canSend) c.onAccent else c.faint)
            }
        }
    }
}

/** Messages waiting to go out after the current answer; each can be taken back. */
@Composable
private fun QueuedList(items: List<Pair<String, String>>, paused: Boolean, onRemove: (String) -> Unit, onResume: () -> Unit) {
    val c = Oc.colors
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoLabel(if (paused) "Queued · paused after Stop" else "Queued · sent after this answer",
                color = c.faint, style = OcType.labelSmall, modifier = Modifier.weight(1f))
            if (paused) Text("Send now", style = MaterialTheme.typography.bodySmall, color = c.accentInk,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onResume).padding(horizontal = 8.dp, vertical = 4.dp))
        }
        items.forEach { (id, text) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text.ifBlank { "(attachments)" }, style = MaterialTheme.typography.bodyMedium, color = c.muted,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box(Modifier.size(32.dp).clip(CircleShape).clickable { onRemove(id) }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, "Remove from queue", Modifier.size(16.dp), tint = c.faint)
                }
            }
        }
    }
}

/** "now", "5m", "3h", "2d", "4w": how long ago. */
private fun ageOf(t: Long, now: Long): String {
    val m = (now - t) / 60_000
    return when {
        m < 1 -> "now"
        m < 60 -> "${m}m"
        m < 24 * 60 -> "${m / 60}h"
        m < 7 * 24 * 60 -> "${m / (24 * 60)}d"
        else -> "${m / (7 * 24 * 60)}w"
    }
}

/** One place a search term appears: which message, and how far into it (0..1). */
data class ChatMatch(val message: Int, val fraction: Float)

/** Every occurrence of [query] (ignoring case) in the questions and answers, in reading order. */
fun findInChat(path: List<Message>, query: String): List<ChatMatch> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    val out = ArrayList<ChatMatch>()
    path.forEachIndexed { i, m ->
        val text = if (m.role == Role.User) m.text else AssistantView.of(m.parts).answer
        if (text.isEmpty()) return@forEachIndexed
        var at = text.indexOf(q, ignoreCase = true)
        while (at >= 0) {
            out += ChatMatch(i, at.toFloat() / text.length)
            at = text.indexOf(q, at + q.length, ignoreCase = true)
        }
    }
    return out
}

/** Find-in-chat bar under the top bar: the query, "3 of 12", previous / next, close. */
@Composable
private fun SearchBar(
    query: String, onQuery: (String) -> Unit, count: Int, current: Int,
    onPrev: () -> Unit, onNext: () -> Unit, onClose: () -> Unit,
    autoFocus: Boolean = true,
) {
    val c = Oc.colors
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if (autoFocus) runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        dev.ocapp.android.ui.theme.Field(
            query, onQuery, Modifier.weight(1f).focusRequester(focus),
            label = { Text("Search in chat") }, singleLine = true,
        )
        Text(
            when { query.trim().length < 2 -> ""; count == 0 -> "none"; else -> "${current + 1} of $count" },
            style = OcType.monoSmall, color = c.muted, modifier = Modifier.padding(horizontal = 8.dp),
        )
        IconTile(Icons.Default.KeyboardArrowUp, "Previous match", onPrev, size = 40.dp, tint = if (count > 0) c.ink else c.faint)
        IconTile(Icons.Default.KeyboardArrowDown, "Next match", onNext, size = 40.dp, tint = if (count > 0) c.ink else c.faint)
        IconTile(Icons.Default.Close, "Close search", onClose, size = 40.dp, tint = c.muted)
    }
}


/** "Private chat" checkbox on a new chat. */
@Composable
private fun PrivateToggle(noMemory: Boolean, set: (Boolean) -> Unit, textColor: Color) {
    val c = Oc.colors
    Row(
        // No tap highlight: the box itself shows the change.
        Modifier.clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { set(!noMemory) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Checkbox(
            noMemory, null,
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = c.accent, uncheckedColor = textColor, checkmarkColor = c.paper),
        )
        Spacer(Modifier.width(10.dp))
        Text("Private chat: memory isn't read or saved", style = MaterialTheme.typography.bodySmall, color = textColor)
    }
}
