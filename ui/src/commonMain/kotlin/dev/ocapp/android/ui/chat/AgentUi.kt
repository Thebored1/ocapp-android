package dev.ocapp.android.ui.chat

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Terminal
import dev.ocapp.android.ui.fixed
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import dev.ocapp.android.ui.theme.MonoLabel
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.core.model.Part
import kotlinx.coroutines.delay

// Agent UI primitives after beautifului.dev: pixel-grid loader with shimmer and elapsed time,
// an expandable thought trace whose steps are verb + mono chip, and a site-icon sources pill.

/** 3×3 pixel grid; cells light up in a travelling wave. */
@Composable
fun PixelLoader(size: Dp = 14.dp, color: Color = Oc.colors.ink) {
    val t = rememberInfiniteTransition(label = "pixels")
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "phase")
    Canvas(Modifier.size(size)) {
        val gap = this.size.width * 0.12f
        val cell = (this.size.width - gap * 2) / 3
        for (row in 0 until 3) for (col in 0 until 3) {
            // Diagonal wave: each cell peaks at its own point in the cycle.
            val d = ((row + col) / 4f - phase + 1f) % 1f
            val a = 0.18f + 0.82f * (1f - (d * 2f).coerceAtMost(1f))
            drawRoundRect(
                color.copy(alpha = a), topLeft = Offset(col * (cell + gap), row * (cell + gap)),
                size = Size(cell, cell), cornerRadius = CornerRadius(cell * 0.25f),
            )
        }
    }
}

/** Text with a light band sweeping across it. */
@Composable
fun ShimmerText(text: String, color: Color = Oc.colors.muted) {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val hi = Oc.colors.ink
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium.copy(
            brush = Brush.linearGradient(
                0f to color, (x - 0.25f).coerceIn(0f, 1f) to color, x.coerceIn(0f, 1f) to hi,
                (x + 0.25f).coerceIn(0f, 1f) to color, 1f to color,
                start = Offset(0f, 0f), end = Offset(300f, 0f),
            ),
        ),
    )
}

/** Seconds since [since], ticking every 100 ms: "3.8s", then "1m 04s". */
@Composable
fun ElapsedTimer(since: Long) {
    var now by remember { mutableLongStateOf(dev.ocapp.core.model.nowMillis()) }
    LaunchedEffect(since) { while (true) { now = dev.ocapp.core.model.nowMillis(); delay(100) } }
    Text(formatElapsed(now - since, precise = true), style = OcType.mono, color = Oc.colors.faint)
}

fun formatElapsed(ms: Long, precise: Boolean = false): String {
    val s = (ms.coerceAtLeast(0)) / 1000.0
    return when {
        s < 60 && precise -> "${s.fixed(1)}s"
        s < 60 -> "${s.toInt()} second${if (s.toInt() == 1) "" else "s"}"
        precise -> "${(s / 60).toInt()}m ${(s.toInt() % 60).toString().padStart(2, '0')}s"
        else -> "${(s / 60).toInt()} min ${s.toInt() % 60} s"
    }
}

/** "▦ Thinking 3.8s": what shows before any text or step arrives. */
@Composable
fun LoadingRow(label: String, since: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ShimmerText(label)
        ElapsedTimer(since)
    }
}

/**
 * The live research trace. While running: what the lead is doing now, how long it has been going,
 * and a card per sub-agent showing its task, its model, what it is reading and — when it
 * finishes — the report it returned. Folded after the answer unless the reader taps it.
 */
@Composable
fun ThoughtTrace(
    steps: List<AssistantView.Step>, streaming: Boolean, startedAt: Long, endedAt: Long,
    thinkingNow: Boolean = false, writing: Boolean = false,
) {
    var userOpen by remember { mutableStateOf<Boolean?>(null) }
    val open = userOpen ?: streaming
    val c = Oc.colors
    val running = steps.lastOrNull { it.state == AssistantView.Step.State.Running }
    val agents = steps.count { it.kind == AssistantView.Step.Kind.Research }
    val tools = steps.count {
        it.state != AssistantView.Step.State.Note && it.state != AssistantView.Step.State.Thought && it.state != AssistantView.Step.State.Brief
    }
    val activity = running?.activity?.lastOrNull() ?: running?.takeIf { it.kind == AssistantView.Step.Kind.Tool }?.label
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.clip(RoundedCornerShape(6.dp)).clickable { userOpen = !open }.padding(vertical = 4.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (streaming) {
                ShimmerText(when {
                    thinkingNow -> "Thinking"
                    writing -> "Writing"
                    running != null -> if (agents > 0) "Researching" else verbOf(running.label)
                    tools == 0 -> "Thinking"
                    else -> "Researching"
                })
                if (agents > 0) {
                    Spacer(Modifier.width(6.dp))
                    Text("$agents sub-agent${if (agents == 1) "" else "s"}", style = OcType.monoSmall, color = c.faint)
                }
                Spacer(Modifier.width(10.dp))
                ElapsedTimer(startedAt)
            } else {
                Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = c.muted)
                Spacer(Modifier.width(8.dp))
                // Older answers have no real duration (created and saved at once): say just "Researched".
                val took = endedAt - startedAt
                val verb = if (tools == 0) "Thought" else "Researched"
                Text(if (took >= 1000) "$verb for ${formatElapsed(took)}" else verb,
                    style = MaterialTheme.typography.bodyMedium, color = c.muted)
                when {
                    agents > 0 -> Text("  ·  $agents sub-agent${if (agents == 1) "" else "s"}", style = MaterialTheme.typography.bodyMedium, color = c.faint)
                    tools > 0 -> Text("  ·  $tools step${if (tools == 1) "" else "s"}", style = MaterialTheme.typography.bodyMedium, color = c.faint)
                }
            }
            Spacer(Modifier.width(6.dp))
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                if (open) "Hide steps" else "Show steps", Modifier.size(18.dp), tint = c.faint)
        }
        if (open && streaming && activity != null) {
            Text(
                activity, style = OcType.monoSmall, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 26.dp, top = 2.dp, bottom = 2.dp),
            )
        }
        if (open) Column(Modifier.padding(start = 4.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            steps.forEach { StepCard(it) }
        }
    }
}

@Composable
private fun StepCard(s: AssistantView.Step) {
    when (s.kind) {
        AssistantView.Step.Kind.Thought -> ThoughtBlock(s.detail ?: s.label)
        AssistantView.Step.Kind.Brief -> BriefBlock(s.detail ?: s.label)
        AssistantView.Step.Kind.Lead -> LeadBlock(s.detail ?: s.label)
        AssistantView.Step.Kind.Research -> WorkBlock(s, "Sub-agent", s.actor, task = s.label)
        AssistantView.Step.Kind.Critique -> WorkBlock(s, "Critic", s.actor, task = "Reviewing the draft as another team's work")
        AssistantView.Step.Kind.Verify -> WorkBlock(s, "Citation check", null, task = s.label)
        AssistantView.Step.Kind.Tool -> ToolRow(s)
    }
}

/** The lead's own words between research rounds: shown in full, in its voice. */
@Composable
private fun LeadBlock(text: String) {
    val c = Oc.colors
    Column(Modifier.fillMaxWidth().padding(start = 26.dp, top = 2.dp, bottom = 2.dp)) {
        MonoLabel("Lead agent", color = c.faint, style = OcType.labelSmall)
        Spacer(Modifier.height(3.dp))
        ThoughtMarkdown(text)
    }
}

/**
 * One delegated job: who is on it, the task the lead gave it, what it is doing now, and the report
 * it handed back. The report is folded until tapped so the trace stays scannable.
 */
@Composable
private fun WorkBlock(s: AssistantView.Step, heading: String, model: String?, task: String) {
    val c = Oc.colors
    var reportOpen by remember(s.detail) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.surface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AgentMark(s.state)
            MonoLabel(if (model != null) "$heading · $model" else heading,
                color = if (s.state == AssistantView.Step.State.Failed) c.danger else c.accentInk,
                modifier = Modifier.weight(1f))
            when {
                s.state == AssistantView.Step.State.Running -> MonoLabel("live", color = c.faint, style = OcType.labelSmall)
                s.meta != null -> MonoLabel(s.meta, color = c.muted, style = OcType.labelSmall)
            }
        }
        Text(task, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (s.state == AssistantView.Step.State.Running) {
            s.activity.takeLast(2).forEach {
                Text(it, style = OcType.monoSmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            val body = s.detail?.let(::reportBody)
            if (!body.isNullOrBlank()) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).clickable { reportOpen = !reportOpen }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (reportOpen) "Hide report" else "Report",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = c.muted)
                    Spacer(Modifier.weight(1f))
                    Icon(if (reportOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        null, Modifier.size(16.dp), tint = c.faint)
                }
                if (reportOpen) ThoughtMarkdown(body)
            }
        }
    }
}

/** The report text without the tool's meta paragraph ("Report from sub-agent…"). */
private fun reportBody(output: String): String =
    if (output.startsWith("Report from") || output.startsWith("Critique ("))
        output.substringAfter("\n\n", output).trim().ifBlank { output.trim() }
    else output.trim()

/**
 * A sub-agent's status: a still dot while it works (the pulsing logo in the trace header is enough),
 * a check when done, a close mark when it failed.
 */
@Composable
private fun AgentMark(state: AssistantView.Step.State) {
    val c = Oc.colors
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        when (state) {
            AssistantView.Step.State.Running -> Box(Modifier.size(5.dp).background(c.accent, CircleShape))
            AssistantView.Step.State.Failed -> Icon(Icons.Default.Close, "Failed", Modifier.size(14.dp), tint = c.danger)
            else -> Icon(Icons.Default.Check, "Done", Modifier.size(14.dp), tint = c.muted)
        }
    }
}

@Composable
private fun StateMark(state: AssistantView.Step.State) {
    val c = Oc.colors
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        when (state) {
            AssistantView.Step.State.Running -> Unit   // the row's own "Running" says it; no loader
            AssistantView.Step.State.Failed -> Icon(Icons.Default.Close, "Failed", Modifier.size(14.dp), tint = c.danger)
            else -> Icon(Icons.Default.Check, "Done", Modifier.size(14.dp), tint = c.muted)
        }
    }
}

/**
 * One tool call as a trace line (after shadcn's Tool/Trace): an icon for the kind of work, "Ran" +
 * what it ran, the time it took. Phone tools open onto their output in a code block.
 */
@Composable
private fun ToolRow(s: AssistantView.Step) {
    val c = Oc.colors
    var open by remember(s.label) { mutableStateOf(false) }
    val failed = s.state == AssistantView.Step.State.Failed
    val running = s.state == AssistantView.Step.State.Running
    val canOpen = s.detail != null && !running
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                .then(if (canOpen) Modifier.clickable { open = !open } else Modifier)
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                Icon(toolIcon(verbOf(s.label)), null, Modifier.size(15.dp), tint = if (failed) c.danger else c.faint)
            }
            Spacer(Modifier.width(10.dp))
            val verb = verbOf(s.label)
            if (running) ShimmerText(verb) else Text(verb, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = if (failed) c.danger else c.muted, maxLines = 1)
            argOf(s.label)?.let { arg ->
                Spacer(Modifier.width(6.dp))
                Text(arg, style = OcType.monoSmall, color = if (failed) c.danger else c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
            }
            s.meta?.let { Spacer(Modifier.width(8.dp)); Text(it, style = OcType.monoSmall, color = c.faint, maxLines = 1) }
            if (canOpen) {
                Spacer(Modifier.width(4.dp))
                Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, if (open) "Hide output" else "Show output",
                    Modifier.size(16.dp), tint = c.faint)
            }
        }
        if (open && s.detail != null) CodeOutput(s.detail, Modifier.padding(start = 26.dp, top = 4.dp, bottom = 4.dp))
    }
}

/** A tool's output: a small code block, scrolling inside past about ten lines, with a copy button. */
@Composable
private fun CodeOutput(raw: String, modifier: Modifier = Modifier) {
    val c = Oc.colors
    // The runner's notes to the model (budget, time left) aren't part of the output.
    val text = raw.lines().filterNot { it.startsWith("[Tool calls used") || it.startsWith("[About ") && it.endsWith("left.]") }
        .joinToString("\n").trimEnd()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.sunken)) {
        Text(
            text.trimEnd(), style = OcType.monoSmall, color = c.ink,
            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 40.dp, top = 10.dp, bottom = 10.dp),
        )
        Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(RoundedCornerShape(4.dp))
            .clickable { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }, contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.ContentCopy, "Copy output", Modifier.size(14.dp), tint = c.faint)
        }
    }
}

/** The kind of work behind a step's verb ("Ran", "Read", "Searched", …). */
private fun toolIcon(verb: String): androidx.compose.ui.graphics.vector.ImageVector = verb.lowercase().let { v ->
    when {
        v.startsWith("ran") || v.startsWith("running") -> Icons.Outlined.Terminal
        v.startsWith("read") || v.startsWith("recall") -> Icons.Outlined.Description
        v.startsWith("wrote") || v.startsWith("edited") || v.startsWith("writing") || v.startsWith("editing") -> Icons.Outlined.Edit
        v.startsWith("found") || v.contains("files") -> Icons.Outlined.FolderOpen
        v.startsWith("search") || v.startsWith("searched") -> Icons.Outlined.Language
        v.contains("memory") -> Icons.Outlined.Psychology
        v.startsWith("todo") -> Icons.Outlined.Checklist
        v.startsWith("shar") -> Icons.Outlined.Share
        else -> Icons.Outlined.CheckCircle
    }
}

/** "Searched papers: rag eval" → "Searched papers"; "Read: Title" → "Read". */
private fun verbOf(label: String) = label.substringBefore(": ").removeSuffix("…")
private fun argOf(label: String) = label.substringAfter(": ", "").takeIf { it.isNotBlank() }

// ---------- Sources ----------

fun hostOf(url: String): String? = dev.ocapp.android.ui.hostOf(url)

/** A site's initial on a tile coloured from its name (same site, same colour). */
@Composable
fun SiteIcon(host: String, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    val c = Oc.colors
    val name = host.substringBefore('.').ifBlank { host }
    val hue = ((name.hashCode() % 360) + 360) % 360f
    Box(
        modifier.size(size).clip(RoundedCornerShape(6.dp))
            .background(Color.hsl(hue, if (c.isDark) 0.35f else 0.55f, if (c.isDark) 0.24f else 0.88f))
            .border(1.5.dp, c.paper, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(name.first().uppercase(), color = Color.hsl(hue, 0.65f, if (c.isDark) 0.78f else 0.32f),
            style = OcType.mono.copy(fontSize = (size.value * 0.5f).sp, lineHeight = (size.value * 0.6f).sp, fontWeight = FontWeight.SemiBold))
    }
}

/** Overlapping site icons + "N sources"; tapping toggles the full list. */
@Composable
fun SourcesPill(sources: List<Part.Source>, open: Boolean, onToggle: () -> Unit) {
    val c = Oc.colors
    val hosts = sources.mapNotNull { hostOf(it.url) }.distinct()
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(if (open) c.sunken else Color.Transparent)
            .clickable(onClick = onToggle).padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shown = hosts.take(3)
        Box {
            shown.forEachIndexed { i, h -> SiteIcon(h, 18.dp, Modifier.offset(x = 11.dp * i)) }
        }
        Spacer(Modifier.width(11.dp * (shown.size - 1).coerceAtLeast(0) + 6.dp))
        Text("${sources.size} source${if (sources.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
}

/** The opened list: icon, title, domain, one per row. */
@Composable
fun SourcesList(sources: List<Part.Source>, onOpen: (String) -> Unit) {
    val c = Oc.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.surface)
            .padding(vertical = 4.dp),
    ) {
        sources.forEach { s ->
            val host = hostOf(s.url) ?: s.url
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(s.url) }.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SiteIcon(host, 22.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title.ifBlank { host }, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(host, style = OcType.monoSmall, color = c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}


/** A burst of the model's thinking: muted text, folded to a few lines until tapped. */
@Composable
private fun ThoughtBlock(text: String) {
    val c = Oc.colors
    var open by remember(text.length > 0) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { open = !open }.padding(vertical = 2.dp)) {
        Box(Modifier.size(16.dp).padding(top = 2.dp), contentAlignment = Alignment.TopCenter) {
            Icon(Icons.Outlined.Psychology, "Thought", Modifier.size(14.dp), tint = c.faint)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            // Folded: the latest lines, so a live thought reads like a ticker.
            if (open || text.length <= 260) text else "…" + text.takeLast(260).substringAfter(' '),
            style = MaterialTheme.typography.bodySmall.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
            color = c.muted, maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The chat's brief as the model saved it: what it will hold itself to. Folded until tapped. */
@Composable
private fun BriefBlock(text: String) {
    val c = Oc.colors
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.sunken).clickable { open = !open }
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Description, null, Modifier.size(14.dp), tint = c.accent)
            Spacer(Modifier.width(8.dp))
            MonoLabel("Brief updated", color = c.muted, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = c.faint)
        }
        if (open) Box(Modifier.padding(top = 6.dp)) { ThoughtMarkdown(text) }
        else Text(text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.trimStart('#', ' ').orEmpty(),
            style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp))
    }
}
