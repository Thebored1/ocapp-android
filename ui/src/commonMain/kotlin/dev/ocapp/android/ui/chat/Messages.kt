package dev.ocapp.android.ui.chat

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.filled.Check
import dev.ocapp.core.tools.dedupedSources
import dev.ocapp.android.ui.fixed
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import kotlinx.coroutines.flow.flowOn
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.first
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.rememberMarkdownState
import dev.ocapp.android.LiveRun
import dev.ocapp.android.ui.theme.AccentBar
import dev.ocapp.android.ui.theme.AccentButton
import dev.ocapp.android.ui.theme.AccentDot
import dev.ocapp.android.ui.theme.LogoMark
import dev.ocapp.android.ui.theme.MonoLabel
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.android.ui.theme.OutlineButton
import dev.ocapp.android.ui.theme.Panel
import dev.ocapp.android.ui.theme.Tag
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import kotlinx.serialization.json.contentOrNull

data class BranchState(val position: Int, val count: Int, val prev: () -> Unit, val next: () -> Unit)

/** How an assistant message (one whole agent run) is shown. */
data class AssistantView(
    val steps: List<Step>,
    val answer: String,
    val sources: List<Part.Source>,
    val errors: List<String>,
    /** Memory entries read before answering (what the answer could draw on). */
    val memoryUsed: List<String> = emptyList(),
) {
    data class Step(
        val label: String,
        val state: State,
        val kind: Kind = Kind.Tool,
        /** The full text behind the step: the lead's note, a sub-agent's report, a critique. */
        val detail: String? = null,
        /** Model that did the work (sub-agent, critic). */
        val actor: String? = null,
        /** Short result tag, e.g. "9 sources" or "12 checks". */
        val meta: String? = null,
        /** Live activity while the step runs. */
        val activity: List<String> = emptyList(),
    ) {
        enum class State { Note, Thought, Brief, Running, Done, Failed }
        enum class Kind { Lead, Thought, Brief, Research, Critique, Verify, Tool }
    }

    companion object {
        /**
         * Everything up to the last tool result is "research" (tool calls + the model's
         * notes between them); text after it is the answer. Research calls keep the task and the
         * report so the trace shows the interaction, not just a one-line step.
         */
        fun of(
            parts: List<Part>,
            activeTools: Map<String, String> = emptyMap(),
            activityLog: Map<String, List<String>> = emptyMap(),
        ): AssistantView {
            // The memory pass after the answer shows with the research, after it.
            val tail = dev.ocapp.core.model.AnswerParts.memoryTail(parts)
            val main = parts.subList(0, tail)
            val lastResult = main.indexOfLast { it is Part.ToolResult }
            val lastCall = main.indexOfLast { it is Part.ToolCall }
            val researchEnd = maxOf(lastResult, lastCall)
            val results = parts.filterIsInstance<Part.ToolResult>().associateBy { it.callId }
            val steps = ArrayList<Step>()
            fun addStep(p: Part) {
                when (p) {
                    is Part.Text -> p.text.trim().takeIf { it.isNotEmpty() }?.let {
                        steps += Step(it, Step.State.Note, Step.Kind.Lead, detail = it)
                    }
                    is Part.Reasoning -> p.text.trim().takeIf { it.isNotEmpty() }?.let {
                        steps += Step(it, Step.State.Thought, Step.Kind.Thought, detail = it)
                    }
                    is Part.ToolCall -> {
                        val r = results[p.id]
                        val brief = if (p.name == dev.ocapp.core.tools.BriefTool.NAME && r != null && !r.isError)
                            dev.ocapp.core.tools.BriefTool.briefArg(p) else null
                        val state = when {
                            r == null -> Step.State.Running
                            // A deliberate "Answer now" stop is not a failure.
                            r.isError && "answer now" !in r.summary.lowercase() -> Step.State.Failed
                            else -> Step.State.Done
                        }
                        steps += when {
                            brief != null -> Step(brief, Step.State.Brief, Step.Kind.Brief, detail = brief)
                            p.name == "research" -> {
                                val log = activityLog[p.id].orEmpty()
                                Step(
                                    taskOf(p.arguments).ifBlank { "Sub-agent" }, state, Step.Kind.Research,
                                    detail = r?.output, actor = r?.actor ?: actorOf(log),
                                    meta = listOfNotNull(r?.summary?.substringAfterLast('·')?.trim()?.takeIf { it.isNotEmpty() }, r?.ms?.let { took(it) }).joinToString(" · ").ifEmpty { null },
                                    activity = if (r == null) log.map(::activityText) else emptyList(),
                                )
                            }
                            p.name == "critique" -> {
                                val log = activityLog[p.id].orEmpty()
                                Step(
                                    "Critique", state, Step.Kind.Critique, detail = r?.output, actor = r?.actor ?: actorOf(log),
                                    meta = listOfNotNull(r?.summary?.substringAfterLast('·')?.trim()?.takeIf { it.isNotEmpty() }, r?.ms?.let { took(it) }).joinToString(" · ").ifEmpty { null },
                                    activity = if (r == null) log.map(::activityText) else emptyList(),
                                )
                            }
                            p.name == "verify_citations" -> Step(
                                r?.summary ?: "Checking citations", state, Step.Kind.Verify, detail = r?.output,
                                meta = r?.ms?.let { took(it) },
                                activity = if (r == null) activityLog[p.id].orEmpty().map(::activityText) else emptyList(),
                            )
                            // Phone tools open onto their output (a code block); others just say what they did.
                            r != null -> Step(r.summary.ifBlank { p.name }, state,
                                detail = r.output.takeIf { p.name in dev.ocapp.core.tools.actions.ActionTools.NAMES && it.isNotBlank() },
                                meta = r.ms?.let { took(it) })
                            else -> Step(activeTools[p.id] ?: "Running ${p.name}…", Step.State.Running)
                        }
                    }
                    else -> Unit
                }
            }
            parts.take(researchEnd + 1).forEach(::addStep)
            // Thinking before the final answer goes last in the trace.
            main.drop(researchEnd + 1).filterIsInstance<Part.Reasoning>().map { it.text.trim() }.filter { it.isNotEmpty() }
                .forEach { steps += Step(it, Step.State.Thought, Step.Kind.Thought, detail = it) }
            parts.drop(tail).forEach(::addStep)
            val answer = main.drop(researchEnd + 1).filterIsInstance<Part.Text>().joinToString("") { it.text }
            return AssistantView(
                steps = steps,
                answer = answer,
                sources = parts.filterIsInstance<Part.Source>().dedupedSources(),
                errors = parts.filterIsInstance<Part.Error>().map { it.message },
                memoryUsed = main.filterIsInstance<Part.ToolResult>()
                    .filter { it.name == dev.ocapp.core.memory.MemoryTools.READ && !it.isError }
                    .map { it.summary.substringAfter(": ") }.filter { it.isNotBlank() }.distinct(),
            )
        }

        private val MEMORY_TAG = Regex("""\(memory:\s*([^)\n]{1,80})\)""")

        /** "(memory: Mercury)" in an answer → a visible tag, so remembered claims stand apart from the model's own view. */
        fun showMemoryTags(answer: String): String = answer.replace(MEMORY_TAG) { "`memory · ${it.groupValues[1].trim()}`" }
            .replace(NOT_IN_MEMORY) { "`not in memory · ${it.groupValues[1].trim()}`" }
            .replace(UNVERIFIED) { "`unverified · ${it.groupValues[1].trim()}`" }

        private val UNVERIFIED = Regex("""\(unverified:\s*([^)\n]{1,120})\)""")

        private val NOT_IN_MEMORY = Regex("""\(not in memory:\s*([^)\n]{1,120})\)""")

        /** The task text from a research call's JSON args; empty when it isn't one. */
        private fun taskOf(raw: String): String = runCatching {
            val o = dev.ocapp.core.OcappJson.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject
            o?.get("task")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }.orEmpty()
        }.getOrDefault("")

        /** "Sub-agent 2 (free-a): Reading: …" → "Reading: …" (the card already names the actor). */
        private fun activityText(line: String): String =
            line.indexOf("): ").takeIf { it >= 0 }?.let { line.substring(it + 3) } ?: line

        /** The model from a live "Sub-agent 2 (free-a): …" line. */
        private fun actorOf(log: List<String>): String? {
            val first = log.firstOrNull() ?: return null
            val open = first.indexOf(" (")
            val close = first.indexOf(')', open + 2)
            return if (open >= 0 && close > open + 1) first.substring(open + 2, close).takeIf { ' ' !in it } else null
        }
    }
}



@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserMessage(m: Message, branch: BranchState, enabled: Boolean, onEdit: () -> Unit, onCopy: () -> Unit, onFork: () -> Unit) {
    val c = Oc.colors
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 56.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MessageAttachments(m.parts)
        if (m.text.isNotBlank()) Box {
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(c.sunken)
                    // Tap for Edit / Copy / Fork; long-press selects text (Copy, Add to context).
                    .combinedClickable(onClick = { menu = true })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                ChatSelectable {
                    Text(m.text, color = c.ink, style = MaterialTheme.typography.bodyLarge)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Edit (new branch)") }, enabled = enabled, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy() })
                DropdownMenuItem(text = { Text("Fork from here") }, onClick = { menu = false; onFork() })
            }
        }
        BranchSwitcher(branch, enabled)
    }
}

@Composable
fun AssistantMessage(
    m: Message,
    branch: BranchState,
    run: LiveRun?,
    enabled: Boolean,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onFork: () -> Unit,
    /** The research mode this turn ran in ("deep", "max"; null = quick). */
    mode: String? = null,
) {
    val c = Oc.colors
    // Once the answer is complete it shows as finished; memory being updated after it is a status line.
    val updatingMemory = run?.afterAnswer == true
    val live = run?.takeUnless { updatingMemory }
    // Don't re-scan every part (and parse every research task) for each streamed token.
    val view = remember(m.parts, live?.activeTools, live?.activityLog) {
        // A finished message's view is kept across scrolling (the remember above ends when it scrolls away).
        if (live == null) ViewCache.get(m) else AssistantView.of(m.parts, live.activeTools, live.activityLog)
    }
    val streaming = live != null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Mark + name + model on one line, centred on each other.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                if (streaming) PulseMark() else LogoMark(14.dp)
            }
            Spacer(Modifier.width(10.dp))
            MonoLabel("ocapp", color = c.muted)
            m.modelId?.let { Spacer(Modifier.width(8.dp)); MonoLabel(it, color = c.faint, style = OcType.labelSmall) }
        }
        // Body lines up with the label text, not the mark.
        Column(Modifier.fillMaxWidth().padding(start = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val liveThought = live?.reasoning?.trim().orEmpty()
            val traceSteps = if (liveThought.isNotEmpty()) view.steps + AssistantView.Step(liveThought, AssistantView.Step.State.Thought) else view.steps
            val writing = streaming && !live?.text.isNullOrBlank() && live?.activeTools.isNullOrEmpty() &&
                traceSteps.any { it.kind == AssistantView.Step.Kind.Research || it.kind == AssistantView.Step.Kind.Critique ||
                    it.kind == AssistantView.Step.Kind.Verify }
            if (traceSteps.isNotEmpty() || (streaming && live!!.activeTools.isNotEmpty()))
                ThoughtTrace(traceSteps, streaming, startedAt = m.createdAt, endedAt = m.updatedAt,
                    thinkingNow = liveThought.isNotEmpty() && live?.text.isNullOrEmpty(), writing = writing)

            val answer = view.answer + (live?.text.orEmpty())
            when {
                // Parsed synchronously: no blank flash while streaming (and screenshots see the text).
                answer.isNotBlank() -> if (streaming) StreamingMarkdown(AssistantView.showMemoryTags(answer))
                    else ChatSelectable { CachedMarkdown(AssistantView.showMemoryTags(answer)) }
                streaming && live!!.activeTools.isEmpty() && live.retry == null && traceSteps.isEmpty() ->
                    LoadingRow(if (live.thinking) "Thinking" else "Working", since = m.createdAt)
            }
            live?.retry?.let { StatusLine(it) }
            if (live?.answeringNow == true) Text(
                "Answering now with what it has…", style = OcType.monoSmall, color = Oc.colors.muted,
            )
            dev.ocapp.core.tools.actions.SharedFile.from(m.parts).forEach { FileCard(it) }

            val unfinished = !streaming && (m.status == MessageStatus.Error || m.status == MessageStatus.Interrupted)
            if (unfinished) UnfinishedCard(m.status, view, enabled, onContinue, onRegenerate)


            if (m.parts.any { it is Part.Compaction }) Row(
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Tag("summarized")
                Text("The model now gets a summary of the chat up to here, to fit its limit. Your messages are all still here.",
                    style = MaterialTheme.typography.bodySmall, color = c.faint)
            }

            if (!streaming && view.memoryUsed.isNotEmpty()) Text(
                "Memory used: " + view.memoryUsed.joinToString(" · "),
                style = OcType.monoSmall, color = c.faint,
            )
            if (updatingMemory) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PulseMark()
                Text(run?.activeTools?.values?.lastOrNull() ?: "Updating memory…", style = OcType.monoSmall, color = c.faint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            var sourcesOpen by remember(m.id) { mutableStateOf(false) }
            if (!streaming) Row(verticalAlignment = Alignment.CenterVertically) {
                // Copy shows a check for two seconds (shadcn's message actions).
                var copied by remember { mutableStateOf(false) }
                if (copied) LaunchedEffect(Unit) { kotlinx.coroutines.delay(2_000); copied = false }
                SmallAction(if (copied) Icons.Default.Check else Icons.Default.ContentCopy, if (copied) "Copied" else "Copy", { onCopy(); copied = true })
                SmallAction(Icons.Default.Refresh, "Regenerate", onRegenerate, enabled)
                SmallAction(Icons.AutoMirrored.Filled.CallSplit, "Fork from here", onFork)
                BranchSwitcher(branch, enabled)
                if (view.sources.isNotEmpty()) { Spacer(Modifier.width(4.dp)); SourcesPill(view.sources, sourcesOpen) { sourcesOpen = !sourcesOpen } }
                Spacer(Modifier.width(6.dp))
                // Which research mode this answer ran in, and how many sub-agents it used.
                val agents = m.parts.count { it is Part.ToolCall && it.name == "research" }
                Tag(listOfNotNull(mode ?: "quick", agents.takeIf { it > 0 }?.let { "$it sub-agent${if (it == 1) "" else "s"}" }).joinToString(" · "))
                Spacer(Modifier.weight(1f))
            }
            val uri = LocalUriHandler.current
            if (sourcesOpen && view.sources.isNotEmpty()) SourcesList(view.sources) { runCatching { uri.openUri(it) } }
            if (!streaming) m.usage?.let { u -> UsageLabel(u, LocalModelInfo.current, m.modelId) }
        }
    }
}

/** True inside the thoughts (research trace): Markdown there is grey, so it never looks like the answer. */
val LocalThoughtText = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The main text colour for Markdown here: ink for answers, muted in the thoughts. */
@Composable
private fun mdInk() = if (LocalThoughtText.current) Oc.colors.muted else Oc.colors.ink

@Composable
internal fun mdInkColor() = mdInk()

@Composable
internal fun mdColors() = Oc.colors.let { c ->
    markdownColor(text = mdInk(), codeBackground = c.sunken, inlineCodeBackground = c.sunken, dividerColor = androidx.compose.ui.graphics.Color.Transparent, tableBackground = c.surface)
}

@Composable
internal fun mdTypography() = MaterialTheme.typography.let { t ->
    val c = Oc.colors
    val ink = mdInk()
    val body = t.bodyLarge.copy(color = ink)
    // Headings clearly above the text (bigger and semibold), so an answer doesn't read as one block.
    val heading = androidx.compose.ui.text.font.FontWeight.SemiBold
    markdownTypography(
        h1 = t.headlineSmall.copy(color = ink, fontWeight = heading),
        h2 = t.titleLarge.copy(fontSize = t.titleLarge.fontSize * 1.08f, color = ink, fontWeight = heading),
        h3 = t.titleLarge.copy(color = ink, fontWeight = heading),
        h4 = t.titleSmall.copy(color = ink), h5 = t.titleSmall.copy(color = ink), h6 = t.titleSmall.copy(color = ink),
        text = body, paragraph = body, ordered = body, bullet = body, list = body,
        code = OcType.mono.copy(color = ink), inlineCode = OcType.mono.copy(color = c.accentInk),
        quote = body.copy(color = c.muted, fontStyle = FontStyle.Italic),
        table = t.bodyMedium.copy(color = ink),
        textLink = TextLinkStyles(style = SpanStyle(color = c.accentInk, textDecoration = TextDecoration.Underline)),
    )
}

/** Markdown's default animates every block's size; off, for speed. */
/**
 * Tables: cells wrap onto as many lines as they need instead of ending in "…", and columns are
 * narrow enough (120 dp) that three fit a phone; wider tables scroll sideways.
 */
internal fun mdComponents() = com.mikepenz.markdown.compose.components.markdownComponents(
    table = { model ->
        com.mikepenz.markdown.compose.elements.MarkdownTable(
            model.content, model.node, model.typography.table,
            headerBlock = { content, header, width, style ->
                com.mikepenz.markdown.compose.elements.MarkdownTableHeader(content, header, width, style,
                    verticalAlignment = Alignment.Top, maxLines = Int.MAX_VALUE)
            },
            rowBlock = { content, row, width, style ->
                com.mikepenz.markdown.compose.elements.MarkdownTableRow(content, row, width, style,
                    verticalAlignment = Alignment.Top, maxLines = Int.MAX_VALUE)
            },
        )
    },
)

@Composable
internal fun mdDimens() = com.mikepenz.markdown.model.markdownDimens(tableCellWidth = 120.dp, dividerThickness = 0.dp)

/** Space between blocks (the library's default is 2 dp), so paragraphs and headings stand apart. */
@Composable
internal fun mdPadding() = com.mikepenz.markdown.model.markdownPadding(block = 9.dp, list = 4.dp, listItemTop = 3.dp, listItemBottom = 3.dp)

internal val NoMarkdownAnimations = object : com.mikepenz.markdown.model.MarkdownAnimations {
    override val animateTextSize: (Modifier) -> Modifier = { it }
}

/**
 * Markdown for text that is still arriving. Finished paragraphs are rendered once and then left
 * alone; only the paragraph being written is re-parsed (off the main thread), and its last parsed
 * version stays on screen until the next is ready. Keeps scrolling smooth while text streams in.
 */
@Composable
private fun StreamingMarkdown(text: String) {
    val blocks = remember(text) { splitBlocks(text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.dropLast(1).forEachIndexed { i, block -> androidx.compose.runtime.key(i) { FinishedBlock(block) } }
        blocks.lastOrNull()?.let { LiveBlock(it) }
    }
}

/** Rendered Markdown with the chat's styles (answers, attachment previews). */
@Composable
fun ChatMarkdown(text: String, modifier: Modifier = Modifier) = CachedMarkdown(text, modifier)

/** Markdown inside the thoughts: grey, so it reads as working notes, not the answer. */
@Composable
fun ThoughtMarkdown(text: String, modifier: Modifier = Modifier) =
    androidx.compose.runtime.CompositionLocalProvider(LocalThoughtText provides true) { CachedMarkdown(text, modifier) }

@Composable
private fun FinishedBlock(block: String) = CachedMarkdown(block)

/**
 * Parsed Markdown kept while you scroll: an answer that leaves the screen and comes back isn't
 * parsed again on the main thread (that stall was the scroll jank). Least recently used goes first.
 */
object MarkdownCache {
    private const val MAX = 120
    private val map = LinkedHashMap<String, com.mikepenz.markdown.model.State.Success>()

    fun get(text: String): com.mikepenz.markdown.model.State.Success? =
        dev.ocapp.android.locked(map) { map.remove(text)?.also { map[text] = it } }

    fun put(text: String, parsed: com.mikepenz.markdown.model.State.Success) = dev.ocapp.android.locked(map) {
        map.remove(text)
        map[text] = parsed
        while (map.size > MAX) map.remove(map.keys.first())
    }

    /** Parses these off the main thread ahead of time (the answers of a chat being opened). */
    suspend fun prewarm(texts: List<String>) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        texts.map { dev.ocapp.core.text.TexText.readable(it) }.filter { it.isNotBlank() && get(it) == null }.forEach { t ->
            val s = com.mikepenz.markdown.model.parseMarkdownFlow(t)
                .first { it is com.mikepenz.markdown.model.State.Success || it is com.mikepenz.markdown.model.State.Error }
            if (s is com.mikepenz.markdown.model.State.Success) put(t, s)
        }
    }
}

/** Markdown from [MarkdownCache] when it's there; otherwise parsed now (as before) and cached. */
@Composable
private fun CachedMarkdown(raw: String, modifier: Modifier = Modifier) =
    // Display formulas typeset between the text; inline maths as Unicode (the renderer has no maths
    // and would show it as blank space).
    MathMarkdown(raw, modifier) { part, mod -> PlainMarkdown(part, mod) }

@Composable
private fun PlainMarkdown(raw: String, modifier: Modifier = Modifier) {
    val text = remember(raw) { dev.ocapp.core.text.TexText.readable(raw) }
    val cached = remember(text) { MarkdownCache.get(text) }
    if (cached != null) {
        Markdown(cached, colors = mdColors(), typography = mdTypography(), animations = NoMarkdownAnimations,
            components = mdComponents(), dimens = mdDimens(), padding = mdPadding(), modifier = modifier.fillMaxWidth())
        return
    }
    val state = rememberMarkdownState(text, immediate = true)
    val parsed = state.state.collectAsState().value
    if (parsed is com.mikepenz.markdown.model.State.Success) {
        androidx.compose.runtime.SideEffect { MarkdownCache.put(text, parsed) }
        Markdown(parsed, colors = mdColors(), typography = mdTypography(), animations = NoMarkdownAnimations,
            components = mdComponents(), dimens = mdDimens(), padding = mdPadding(), modifier = modifier.fillMaxWidth())
    } else Markdown(markdownState = state, colors = mdColors(), typography = mdTypography(), animations = NoMarkdownAnimations,
        components = mdComponents(), dimens = mdDimens(), padding = mdPadding(), modifier = modifier.fillMaxWidth())
}

@Composable
private fun LiveBlock(text: String) {
    var parsed by remember { mutableStateOf<com.mikepenz.markdown.model.State?>(null) }
    val latest by androidx.compose.runtime.rememberUpdatedState(text)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // Parse at a bounded rate and finish each parse instead of cancelling it on every token:
        // the old parsed block stays on screen while the newest text is being parsed.
        var lastParsed = ""
        while (true) {
            kotlinx.coroutines.delay(120)
            // The part still being written: its maths as Unicode until it's finished and typeset.
            val current = dev.ocapp.core.text.TexText.readable(latest)
            if (current == lastParsed) continue
            lastParsed = current
            com.mikepenz.markdown.model.parseMarkdownFlow(current)
                .flowOn(kotlinx.coroutines.Dispatchers.Default)
                .collect { if (it is com.mikepenz.markdown.model.State.Success) parsed = it }
        }
    }
    parsed?.let {
        Markdown(it, colors = mdColors(), typography = mdTypography(), animations = NoMarkdownAnimations, components = mdComponents(), dimens = mdDimens(), padding = mdPadding(), modifier = Modifier.fillMaxWidth())
    } ?: Text(text, style = MaterialTheme.typography.bodyLarge, color = Oc.colors.ink)
}

/** Split at blank lines outside code fences; the last element is the part still being written. */
fun splitBlocks(text: String): List<String> {
    val blocks = ArrayList<String>()
    val cur = StringBuilder()
    var fence = false
    for (line in text.split('\n')) {
        if (line.trimStart().startsWith("```")) fence = !fence
        if (!fence && line.isBlank()) {
            if (cur.isNotBlank()) { blocks += cur.toString(); cur.clear() }
        } else {
            if (cur.isNotEmpty()) cur.append('\n')
            cur.append(line)
        }
    }
    blocks += cur.toString()
    return blocks
}

/** Model prices for the usage line, provided by the chat screen from the model catalog. */
val LocalModelInfo = androidx.compose.runtime.staticCompositionLocalOf<Map<String, dev.ocapp.core.llm.ModelInfo>> { emptyMap() }

/**
 * "65k tokens · 68% cached · $0.0045": what the answer's own model sent and wrote, the share of
 * the prompt the provider had cached (cheap), and its list-price cost ("free" on free models).
 * Sub-agents, helpers and the memory pass aren't counted here.
 */
@Composable
private fun UsageLabel(u: dev.ocapp.core.model.Usage, info: Map<String, dev.ocapp.core.llm.ModelInfo>, modelId: String?) {
    val own = u.own
    val cost = priceOf(own, info[modelId])
    Text(
        buildString {
            append("${formatTokens(own.promptTokens + own.completionTokens)} tokens · ")
            append("${(own.cacheRatio * 100).fixed(0)}% cached")
            cost?.let { append(" · ${formatCost(it)}") }
        },
        style = OcType.monoSmall, color = Oc.colors.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** List-price cost of [u] on [info], preferring the provider's reported cost; null when unknown. */
private fun priceOf(u: dev.ocapp.core.model.Usage, info: dev.ocapp.core.llm.ModelInfo?): Double? =
    u.listCost ?: info?.let { if (it.isFree) 0.0 else it.estimateCost(u) }

private fun formatCost(usd: Double): String = when {
    usd == 0.0 -> "free"
    usd < 0.0001 -> "<$0.0001"
    usd < 0.01 -> "$" + usd.fixed(4)
    else -> "$" + usd.fixed(3)
}

private fun formatTokens(n: Long) = when {
    n >= 1_000_000 -> "${(n / 1_000_000.0).fixed(1)}M"
    n >= 1_000 -> "${(n / 1000.0).fixed(1)}k"
    else -> n.toString()
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) =
    Box(
        Modifier.size(34.dp).clip(MaterialTheme.shapes.small).clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(16.dp), tint = Oc.colors.muted) }

/** Three dots pulsing in turn: "the model is working". */
@Composable
fun ThinkingDots() {
    val t = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(520, delayMillis = i * 170), RepeatMode.Reverse), label = "dot$i")
            Box(Modifier.size(5.dp).alpha(a).background(Oc.colors.accent, CircleShape))
        }
    }
}

@Composable
private fun PulseMark() {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "a")
    LogoMark(14.dp, Modifier.alpha(a))
}

@Composable
private fun StatusLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.CloudOff, null, Modifier.size(14.dp), tint = Oc.colors.muted)
        Text(text, style = OcType.mono, color = Oc.colors.muted)
    }
}

@Composable
private fun UnfinishedCard(status: MessageStatus, view: AssistantView, enabled: Boolean, onContinue: () -> Unit, onRestart: () -> Unit) {
    // Calm, not alarming: an interrupted answer is usually just a bad connection.
    val c = Oc.colors
    AccentBar {
        MonoLabel(if (status == MessageStatus.Interrupted) "Stopped" else "Didn't finish", color = c.accentInk)
        Column(Modifier.padding(top = 6.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            view.errors.forEach { Text(friendlyError(it), style = MaterialTheme.typography.bodyMedium, color = c.ink) }
            if (view.steps.any { it.state == AssistantView.Step.State.Done }) Text(
                "Continue keeps the research already done.", style = MaterialTheme.typography.bodySmall, color = c.muted,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Continue", onContinue, enabled = enabled)
            OutlineButton("Start over", onRestart, enabled = enabled)
        }
    }
}

/** Pages the agent opened, as a swipeable row of cards (site tag + title). */
@Composable
private fun SourcesRow(sources: List<Part.Source>) {
    val uri = LocalUriHandler.current
    val c = Oc.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MonoLabel("Sources · ${sources.size}", color = c.muted)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(sources, key = { _, s -> s.url }) { i, s ->
                val host = dev.ocapp.android.ui.hostOf(s.url) ?: s.url
                Panel(
                    Modifier.width(220.dp).height(IntrinsicSize.Min), shape = MaterialTheme.shapes.small,
                    onClick = { runCatching { uri.openUri(s.url) } },
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${i + 1}", style = OcType.monoSmall, color = c.accent)
                            Tag(host)
                        }
                        Text(s.title.ifBlank { s.url }, style = MaterialTheme.typography.bodySmall, color = c.ink,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun BranchSwitcher(b: BranchState, enabled: Boolean) {
    if (b.count < 2) return
    val c = Oc.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(30.dp).clip(MaterialTheme.shapes.small).clickable(enabled = enabled && b.position > 1, onClick = b.prev),
            contentAlignment = Alignment.Center) { Icon(Icons.Default.ChevronLeft, "Previous version", Modifier.size(18.dp), tint = c.muted) }
        Text("${b.position}/${b.count}", style = OcType.monoSmall, color = c.muted)
        Box(Modifier.size(30.dp).clip(MaterialTheme.shapes.small).clickable(enabled = enabled && b.position < b.count, onClick = b.next),
            contentAlignment = Alignment.Center) { Icon(Icons.Default.ChevronRight, "Next version", Modifier.size(18.dp), tint = c.muted) }
    }
}


/** Raw exception text → something a person can act on. */
fun friendlyError(raw: String): String {
    val r = raw.lowercase()
    return when {
        "unable to resolve host" in r || "failed to connect" in r || "network is unreachable" in r ||
            "connection closed" in r || "connection reset" in r || "no data from the server" in r || "timeout" in r ->
            "Connection problem: $raw"
        "trains on request data" in r ->
            "This model trains on what you send it, so OpenCode Go blocks it until you allow that in the OpenCode console " +
                "(Settings → Privacy). Or pick another model."
        "http 401" in r || "http 403" in r -> "OpenCode Go rejected the key. Check it in Settings. ($raw)"
        "http 429" in r -> "Rate limited by OpenCode Go. Wait a bit, then Continue. ($raw)"
        "http 5" in r -> "OpenCode Go had a server error. ($raw)"
        else -> raw
    }
}

/** "0.4s", "12s", "2m 05s": how long a step took, shown in the trace. */
internal fun took(ms: Long): String = when {
    ms < 10_000 -> "${(ms / 100) / 10.0}s"
    ms < 60_000 -> "${ms / 1000}s"
    else -> "${ms / 60_000}m ${((ms / 1000) % 60).toString().padStart(2, '0')}s"
}

/** Built views of finished answers, so scrolling back to one doesn't rebuild its trace. */
private object ViewCache {
    private const val MAX = 120
    private val map = LinkedHashMap<String, AssistantView>()
    fun get(m: Message): AssistantView {
        val key = "${m.id}:${m.updatedAt}:${m.parts.size}"
        dev.ocapp.android.locked(map) { map.remove(key)?.also { map[key] = it } }?.let { return it }
        val view = AssistantView.of(m.parts)
        dev.ocapp.android.locked(map) {
            map[key] = view
            while (map.size > MAX) map.remove(map.keys.first())
        }
        return view
    }
}

