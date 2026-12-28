package dev.ocapp.core.agent

import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.StreamEvent
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.Usage
import dev.ocapp.core.tools.SiteGuard
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.dedupedSources
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.WebFetchTool
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Deep research (after Anthropic's research system, Open Deep Research, WebWeaver, TTD-DR and
 * IterResearch): the chat's own model is the lead and only plans, judges and writes. The reading
 * is done by sub-agents, each with a fresh context and a large budget, on free models
 * (DeepSeek Flash when none is available or one fails). Their compact reports are all the lead's
 * context holds, so many rounds fit; a citation check runs before the answer is written.
 */
class DeepResearchSetup(
    /** Free models that can call tools, spread across parallel sub-agents. */
    val workerModels: () -> List<String>,
    /** Used when no worker is available or one fails. Same budgets: it isn't a lesser fallback. */
    val fallbackModel: String = FALLBACK,
    /** Deep mode: each sub-agent's budget, time-boxed so a normal answer lands in about two minutes. */
    val workerConfig: AgentConfig = AgentConfig(
        maxSteps = 10, maxToolCalls = 10, softToolCalls = 0, toolTimeoutMs = 90_000, timeBudgetMs = 110_000,
    ),
    /** Deep mode: the lead's budget: delegating, reading the user's files, writing. */
    val leadConfig: AgentConfig = AgentConfig(
        maxSteps = 12, maxToolCalls = 12, softToolCalls = 0, maxFreeCalls = 150, maxFreeSteps = 60, timeBudgetMs = 160_000,
    ),
    /** Max mode: the old unlimited deep research, for a question worth the wait. */
    val maxWorkerConfig: AgentConfig = AgentConfig(maxSteps = 40, maxToolCalls = 40, softToolCalls = 0, toolTimeoutMs = 90_000),
    /** Max mode: the lead gets the full budget and no clock. */
    val maxLeadConfig: AgentConfig = AgentConfig(maxSteps = 40, maxToolCalls = 40, softToolCalls = 0, maxFreeCalls = 150, maxFreeSteps = 60),
    /** Quick mode: each sub-agent gets a smaller budget so ordinary answers stay quick. */
    val quickWorkerConfig: AgentConfig = AgentConfig(
        maxSteps = 15, maxToolCalls = 15, softToolCalls = 0, toolTimeoutMs = 90_000, timeBudgetMs = 90_000,
    ),
    /** Quick mode: the orchestrator's own budget (a few research calls and follow-ups). */
    val quickLeadConfig: AgentConfig = AgentConfig(
        maxSteps = 8, maxToolCalls = 8, softToolCalls = 0, maxFreeCalls = 120, maxFreeSteps = 40, timeBudgetMs = 120_000,
    ),
    /**
     * Quick mode: all of an answer's sub-agents share this much research time, counted from the
     * first one's start. Then they write up what they have and no new research starts; writing
     * itself isn't timed (thinking levels decide how long that takes).
     */
    val quickResearchMs: Long = 30_000,
    /** Today's date for the sub-agents' prompt ("2026-11-26"). */
    val today: () -> String = { "" },
    /**
     * reasoning_effort for a model and a use ("quick", "deep", "max", or "check" for citation
     * checks): quick agents think lightly, deep ones hard, max ones hardest; DeepSeek Flash stays low.
     */
    val effortFor: (model: String, use: String) -> String? = { _, _ -> null },
) {
    companion object {
        const val FALLBACK = "hy4-flash"

        /**
         * Sub-agent models from the live model list: free chat models that can call tools and
         * don't train on what they're sent (the user's material goes into tasks). The fallback is
         * never a worker, even when the catalog prices it at zero.
         */
        fun freeWorkers(info: Collection<dev.ocapp.core.llm.ModelInfo>): List<String> =
            info.filter { it.isChat && it.isFree && it.tools != false && !it.trains && it.id != FALLBACK }.map { it.id }

        /** The pool chosen in Settings (still offered and able to call tools), else the free default. Never the fallback. */
        fun pool(chosen: Set<String>?, info: Map<String, dev.ocapp.core.llm.ModelInfo>): List<String> =
            chosen?.filter { id -> id != FALLBACK && info[id]?.let { it.isChat && it.tools != false } == true }
                ?.takeIf { it.isNotEmpty() }
                ?: freeWorkers(info.values)

        private val ORDER = listOf("minimal", "low", "medium", "high", "xhigh", "max")

        /** The model's strongest listed thinking level ("max" over "high"…); null if it lists none. */
        fun highestEffort(levels: List<String>): String? = levels.maxByOrNull { ORDER.indexOf(it.lowercase()) }

        /** The model's lightest listed thinking level; null if it lists none. */
        fun lowestEffort(levels: List<String>): String? =
            levels.minByOrNull { ORDER.indexOf(it.lowercase()).let { i -> if (i < 0) 99 else i } }

        const val USE_CHECK = "check"
        /** Titles and summaries: no thinking when the model allows it ("none" or "minimal"), else the light level. */
        const val USE_HELPER = "helper"

        /** Thinking level per model and use; see [effortFor]. Null when the model lists no levels. */
        fun efforts(info: Map<String, dev.ocapp.core.llm.ModelInfo>): (String, String) -> String? = { model, use ->
            val levels = info[model]?.efforts.orEmpty()
            fun prefer(level: String, otherwise: () -> String?) = if (levels.any { it.equals(level, true) }) level else otherwise()
            val light = { prefer("low") { lowestEffort(levels) } }
            when {
                model == FALLBACK -> if (levels.isEmpty()) "low" else light()
                levels.isEmpty() -> null
                use == USE_HELPER -> prefer("none") { prefer("minimal") { light() } }
                use == MODE_QUICK || use == USE_CHECK -> light()
                use == MODE_MAX -> highestEffort(levels)
                else -> prefer("high") { highestEffort(levels) }
            }
        }
        const val MODE_DEEP = "deep"
        const val MODE_QUICK = "quick"
        /** The old unlimited deep research: many sub-agents, many rounds, no clock. */
        const val MODE_MAX = "max"

        /** True for the modes that use sub-agents and the citation check. */
        fun isDeep(mode: String?): Boolean = mode == MODE_DEEP || mode == MODE_MAX
    }
}

/**
 * Runs sub-agents for one answer: picks pool models in turn, falls back to DeepSeek Flash (same
 * budgets) when one fails, gives each a fresh context, and streams what each is doing into the
 * orchestrator's trace.
 */
class SubAgents(
    private val runner: AgentRunner,
    private val setup: DeepResearchSetup,
    private val chatId: String,
    /** "deep", "max" or "quick": which budgets and how many rounds the lead runs with. */
    private val mode: String = DeepResearchSetup.MODE_DEEP,
) {
    val quickMode: Boolean get() = mode == DeepResearchSetup.MODE_QUICK
    private val counter = Mutex()
    private var started = 0
    /** Pages already read by this answer's sub-agents (one per page, across URL forms). */
    private val shared = dev.ocapp.core.tools.SharedReads()
    // Free models that failed with an error in this answer: don't keep retrying a dead one.
    private val failed = HashSet<String>()
    private val failures = Mutex()
    /** Quick mode: when this answer's research window closes (set by the first sub-agent). */
    private var windowEnds: Long? = null

    private suspend fun windowEnd(): Long = counter.withLock { windowEnds ?: (nowMillis() + setup.quickResearchMs).also { windowEnds = it } }

    /** Quick mode: research time left for this answer (null before any sub-agent started, or not quick). */
    suspend fun quickTimeLeft(): Long? = if (!quickMode) null else counter.withLock { windowEnds }?.let { it - nowMillis() }

    data class Result(val model: String, val message: Message, val index: Int) {
        val sources get() = message.parts.filterIsInstance<Part.Source>().dedupedSources()
        val calls get() = message.parts.count { it is Part.ToolCall }
        val text get() = message.text.trim().ifEmpty { message.parts.filterIsInstance<Part.Error>().joinToString("\n") { it.message } }
        /** What this sub-agent's model spent (its own requests, not any nested work). */
        val usage get() = message.usage?.own ?: Usage()
    }

    /** Sub-agents started at about the same time (one step of the lead), for the straggler cutoff. */
    private class Batch(val startedAt: Long) {
        var size = 0
        val done = kotlinx.coroutines.flow.MutableStateFlow(0)
    }
    private val batchLock = Mutex()
    private var batch: Batch? = null

    private suspend fun joinBatch(): Batch = batchLock.withLock {
        val now = nowMillis()
        (batch?.takeIf { now - it.startedAt < 5_000 } ?: Batch(now).also { batch = it }).also { it.size++ }
    }

    /**
     * [who] labels the live activity ("Sub-agent", "Critic"); [quick] uses the critic's smaller budget;
     * [direct]: the sub-agent's answer goes straight to the user, so its text streams into the chat.
     */
    suspend fun run(system: String, task: String, who: String, quick: Boolean = false, direct: Boolean = false): Result {
        val n = counter.withLock { started++ }
        val fallback = setup.fallbackModel
        val free = setup.workerModels().filter { it != fallback }
        val healthy = failures.withLock { free.filterNot { it in failed } }
        // The fallback is only for when no free agent is available or all of them have failed.
        if (free.isEmpty() || healthy.isEmpty()) {
            return Result(fallback, runOne(fallback, system, task, n, who, quick, direct), n)
        }
        // Quick answers go to the fastest model measured so far (untried ones get a turn first);
        // deep work is spread across the pool in turn.
        val order = if (mode == DeepResearchSetup.MODE_QUICK) ModelSpeed.fastestFirst(healthy)
        else healthy.indices.map { healthy[(n + it) % healthy.size] }
        for (model in order) {
            val message = try {
                runOne(model, system, task, n, who, quick, direct)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failures.withLock { failed += model }
                // Say why, so a chosen model that never works (e.g. one needing the training opt-in) isn't silent.
                kotlin.coroutines.coroutineContext[dev.ocapp.core.tools.ToolProgress]?.report(
                    "$who ${n + 1}: $model failed (${e.message?.lineSequence()?.firstOrNull()?.take(120) ?: e::class.simpleName}); trying the next model")
                continue
            }
            // An empty report may be task-specific: try the next free agent, but don't blacklist it.
            if (message.usable()) return Result(model, message, n)
        }
        return Result(fallback, runOne(fallback, system, task, n, who, quick, direct), n)
    }

    private fun Message.usable() = status == MessageStatus.Complete && text.isNotBlank()

    private fun configFor(quick: Boolean) = when {
        quick -> setup.quickWorkerConfig
        mode == DeepResearchSetup.MODE_MAX -> setup.maxWorkerConfig
        mode == DeepResearchSetup.MODE_DEEP -> setup.workerConfig
        else -> setup.quickWorkerConfig
    }

    private suspend fun runOne(model: String, system: String, task: String, n: Int, who: String, quick: Boolean, direct: Boolean): Message {
        // Each sub-agent gets its own site guard (a blocked host stops costing budget) and is told when
        // another sub-agent of this answer already read a page.
        val tools = runner.baseTools.map { if (it.name == "web_fetch") SiteGuard(shared.guard(it, n)) else it }
        val sub = runner.derive(tools, configFor(quick))
        val subChat = "$chatId-sub-$n"
        val user = Message(chatId = subChat, parentId = null, role = Role.User, parts = listOf(Part.Text(task)))
        val draft = Message(chatId = subChat, parentId = user.id, role = Role.Assistant, parts = emptyList(),
            modelId = model, status = MessageStatus.Streaming)
        // Show what the sub-agent is doing in the orchestrator's trace ("Sub-agent 2 (free-a): Reading …"),
        // including the latest line of what it is writing, so a long request doesn't look silent.
        val progress = kotlin.coroutines.coroutineContext[dev.ocapp.core.tools.ToolProgress]
        val live = StringBuilder()
        val began = nowMillis()
        var notedAt = nowMillis()
        val onEvent: suspend (AgentEvent) -> Unit = { ev ->
            if (direct && (ev is AgentEvent.TextDelta || ev is AgentEvent.StepCompleted)) progress?.forward?.invoke(ev)
            when (ev) {
                is AgentEvent.ToolStarted -> {
                    live.clear()
                    notedAt = nowMillis()
                    progress?.report("$who ${n + 1} ($model): ${ev.label}")
                }
                is AgentEvent.ReasoningDelta, is AgentEvent.TextDelta -> {
                    live.append(if (ev is AgentEvent.ReasoningDelta) ev.text else (ev as AgentEvent.TextDelta).text)
                    val at = nowMillis()
                    if (at - notedAt >= 4_000) {
                        notedAt = at
                        val tail = live.toString().lineSequence().lastOrNull { it.isNotBlank() }?.trim()?.takeLast(160)
                        if (!tail.isNullOrEmpty()) progress?.report("$who ${n + 1} ($model): $tail")
                    }
                }
                is AgentEvent.StepCompleted -> live.clear()
                else -> Unit
            }
        }
        val extra = setup.effortFor(model, mode)?.let { e -> buildJsonObject { put("reasoning_effort", e) } }
        // Deep and max: when most of a step's sub-agents are done, the stragglers get a short grace
        // period and are then asked to write their report from what they have.
        val straggler = who == "Sub-agent" && !direct && mode != DeepResearchSetup.MODE_QUICK
        val message = if (quickMode) {
            // Quick mode: when the answer's research window closes, stop reading and write up what's there.
            val end = windowEnd()
            val control = RunControl(note = Prompts.QUICK_TIME_UP)
            kotlinx.coroutines.coroutineScope {
                val watcher = launch {
                    kotlinx.coroutines.delay((end - nowMillis()).coerceAtLeast(0))
                    control.requestAnswerNow()
                }
                try { sub.run(model, system, listOf(user), draft, onEvent = onEvent, requestExtra = extra, control = control) }
                finally { watcher.cancel() }
            }
        } else if (!straggler) sub.run(model, system, listOf(user), draft, onEvent = onEvent, requestExtra = extra)
        else {
            val b = joinBatch()
            val control = RunControl(note = Prompts.WRAP_UP)
            val msg = kotlinx.coroutines.coroutineScope {
                val watcher = launch {
                    b.done.first { done -> b.size >= 3 && done >= kotlin.math.ceil(b.size * 0.75).toInt() }
                    kotlinx.coroutines.delay(maxOf(20_000L, ((nowMillis() - b.startedAt) * 0.3).toLong()))
                    control.requestAnswerNow()
                }
                try { sub.run(model, system, listOf(user), draft, onEvent = onEvent, requestExtra = extra, control = control) }
                finally { watcher.cancel() }
            }
            b.done.value = b.done.value + 1
            msg
        }
        // Close the run in the trace: otherwise a long series of reads looks stalled with no end.
        val reads = message.parts.count { it is Part.ToolCall }
        val sources = message.parts.filterIsInstance<Part.Source>().dedupedSources().size
        // Where the time went: reading pages and searching versus the model thinking and writing.
        val total = nowMillis() - began
        val toolMs = message.parts.filterIsInstance<Part.ToolResult>().sumOf { it.ms ?: 0L }.coerceAtMost(total)
        val requests = (message.usage?.own?.requests ?: 0).takeIf { it > 0 } ?: (reads + 1)
        ModelSpeed.record(model, total - toolMs, requests)
        val timing = "${total / 1000}s (model ${(total - toolMs) / 1000}s, tools ${toolMs / 1000}s)"
        val done = if (message.status == MessageStatus.Complete && message.text.isNotBlank())
            "finished — $reads searches and reads, $sources sources · $timing"
        else "failed — ${message.parts.filterIsInstance<Part.Error>().firstOrNull()?.message?.take(160) ?: "no report"}"
        progress?.report("$who ${n + 1} ($model): $done")
        return message
    }
}

/** How fast each model answers (model time per request, smoothed), so quick work goes to the fastest. */
object ModelSpeed {
    private val lock = Mutex()
    private val msPerRequest = HashMap<String, Double>()

    suspend fun record(model: String, modelMs: Long, requests: Int) {
        if (requests <= 0 || modelMs <= 0) return
        val v = modelMs.toDouble() / requests
        lock.withLock { msPerRequest[model] = msPerRequest[model]?.let { it * 0.7 + v * 0.3 } ?: v }
    }

    /** Untried models first (each gets measured once), then fastest first. */
    suspend fun fastestFirst(models: List<String>): List<String> = lock.withLock { models.sortedBy { msPerRequest[it] ?: -1.0 } }
}

/** One sub-question handed to a sub-agent; returns its findings report and sources. */
class ResearchTool(
    private val agents: SubAgents,
    private val setup: DeepResearchSetup,
    private val brief: String?,
    /** The user's instructions and answer preferences: a sub-agent answering the user directly follows them. */
    private val answerStyle: String? = null,
) : Tool {
    override val name = "research"
    override val timeoutMs: Long get() = 20 * 60_000L
    override val description =
        "Hand one sub-question to a sub-agent: a fresh context with its own budget of searches and page reads. " +
            "It searches widely, reads full sources and returns a findings report with exact quotes " +
            "and URLs. Call it several times in one step to research sub-questions in parallel. It can't see this chat, so the " +
            "task must stand alone: the objective, what to return, sources to prefer and avoid, scope and what's already known."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("task") { put("type", "string"); put("description", "The self-contained research task") }
            putJsonObject("angle") {
                put("type", "string")
                put("description", "The perspective, e.g. primary sources, papers, open-source code, practitioners, counter-evidence")
            }
            putJsonObject("answer_directly") {
                put("type", "boolean")
                put("description", "Quick mode, simple facts only: the sub-agent writes the final answer for the user and the run ends with it")
            }
        }
        putJsonArray("required") { add(JsonPrimitive("task")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject): String =
        "Sub-agent: " + args.str("task").orEmpty().lineSequence().first().take(80)

    override suspend fun execute(args: JsonObject): ToolOutput {
        val task = args.str("task")?.trim().orEmpty()
        if (task.isEmpty()) return ToolOutput("Give the sub-agent a task.", isError = true, summary = "Research: no task")
        val angle = args.str("angle")?.trim()?.takeIf { it.isNotEmpty() }
        // Under a second left isn't worth starting a sub-agent.
        if ((agents.quickTimeLeft() ?: Long.MAX_VALUE) < 1_000) return ToolOutput(
            "Not run: this quick answer's ${setup.quickResearchMs / 1000} seconds of research are used up. " +
                "Write the answer now from the reports you have, and say what you couldn't check.",
            summary = "Research time used up")
        val direct = agents.quickMode && (args["answer_directly"] as? JsonPrimitive)?.contentOrNull == "true"
        val prompt = if (agents.quickMode) Prompts.quickSubAgent(setup.today(), brief, direct, if (direct) answerStyle else null)
            else Prompts.subAgent(setup.today(), brief)
        val r = try {
            agents.run(prompt, task + (angle?.let { "\n\nAngle: $it" } ?: ""), "Sub-agent", direct = direct)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return ToolOutput("The sub-agent failed: ${e.message}", isError = true, summary = "Research failed: ${task.take(60)}")
        }
        if (direct && r.text.isNotEmpty()) return ToolOutput(
            r.text, summary = "Answered: ${task.lineSequence().first().take(70)} · ${r.sources.size} sources",
            sources = r.sources, usage = mapOf(r.model to r.usage), actor = r.model, final = true,
        )
        val clock = agents.quickTimeLeft()?.let { left ->
            if (left < 1_000) "\n\n[Research time for this quick answer is used up: write the answer now.]"
            else "\n\n[Quick answer: about ${left / 1000}s of research time left.]"
        }.orEmpty()
        return ToolOutput(
            "Report from sub-agent ${r.index + 1} (${r.model}, ${r.calls} searches and reads, ${r.sources.size} sources). " +
                "Treat it as outside work: check that its quotes support its claims before relying on them.\n\n${r.text}$clock",
            isError = r.text.isEmpty(),
            summary = "Researched: ${task.lineSequence().first().take(70)} · ${r.sources.size} sources",
            sources = r.sources,
            usage = mapOf(r.model to r.usage),
            actor = r.model,
        )
    }
}

/**
 * Ruthless outside review: models go easy on their own work but are sharp on someone else's, so
 * the draft (or a sub-agent's report) goes to a sub-agent framed as another team's work to
 * tear apart, checking doubtful claims on the web. The orchestrator then fixes what it finds.
 */
class CritiqueTool(
    private val agents: SubAgents,
    private val setup: DeepResearchSetup,
    private val brief: String?,
) : Tool {
    override val name = "critique"
    override val timeoutMs: Long get() = 15 * 60_000L
    override val description =
        "Have a critic sub-agent review a piece of work as if another team wrote it: your draft answer, or a sub-agent's " +
            "report. It hunts for unsupported or overstated claims, weak sources, missing counter-evidence, gaps in reasoning, " +
            "numbers without working, ignored alternatives and anything below the user's quality bar, checking doubtful claims " +
            "on the web. Returns the problems by severity. Pass the full text of the work."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("work") { put("type", "string"); put("description", "The full text to review") }
            putJsonObject("question") { put("type", "string"); put("description", "The question the work is meant to answer") }
        }
        putJsonArray("required") { add(JsonPrimitive("work")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject) = "Critic reviewing the work"

    override suspend fun execute(args: JsonObject): ToolOutput {
        val work = args.str("work")?.trim().orEmpty()
        if (work.isEmpty()) return ToolOutput("Pass the work to review.", isError = true, summary = "Critique: nothing to review")
        val question = args.str("question")?.trim()?.takeIf { it.isNotEmpty() }
        val task = buildString {
            question?.let { append("The question it was meant to answer: ").append(it).append("\n\n") }
            append("The report, written by another team:\n\n").append(work)
        }
        val r = try {
            agents.run(Prompts.critic(setup.today(), brief), task, who = "Critic", quick = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return ToolOutput("The critic failed: ${e.message}", isError = true, summary = "Critique failed")
        }
        return ToolOutput("Critique (${r.model}, ${r.calls} checks):\n\n${r.text}", isError = r.text.isEmpty(),
            summary = "Critic reviewed the work · ${r.calls} checks", sources = r.sources,
            usage = mapOf(r.model to r.usage), actor = r.model)
    }
}

/**
 * Checks a draft's citations before it's sent: every linked page must load, and the sentence citing
 * it must be supported by the page (judged by a worker model against the most relevant part of the
 * page). Studies find 3–57% of deep-research citations unsupported or dead; a URL check alone cut
 * dead links to under 1%.
 */
class VerifyCitationsTool(
    private val fetch: WebFetchTool,
    private val llm: LlmClient,
    private val setup: DeepResearchSetup,
    private val chatId: String,
) : Tool {
    override val name = "verify_citations"
    override val budgeted: Boolean get() = false
    override val timeoutMs: Long get() = 10 * 60_000L
    override val description =
        "Check the citations in your draft answer before sending it: each linked page must load and must support the sentence " +
            "that cites it. Returns the claims to fix (unsupported, only partly supported or unreachable). Pass the whole draft."
    override val parameters: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("draft") { put("type", "string"); put("description", "The draft answer in Markdown") }
            // Models sometimes pass the question too; accepted (and ignored) rather than failing the check.
            putJsonObject("question") { put("type", "string"); put("description", "Optional: the user's question, for context") }
        }
        putJsonArray("required") { add(JsonPrimitive("draft")) }
        put("additionalProperties", false)
    }

    override fun activityLabel(args: JsonObject) = "Checking citations"

    data class Citation(val claim: String, val url: String)
    enum class Verdict { SUPPORTED, PARTIAL, UNSUPPORTED, UNREACHABLE }

    override suspend fun execute(args: JsonObject): ToolOutput {
        val draft = args.str("draft").orEmpty()
        val cites = citations(draft).take(MAX_CHECKS)
        if (cites.isEmpty()) return ToolOutput("The draft has no linked citations to check.", summary = "No citations to check")
        val workers = setup.workerModels().ifEmpty { listOf(setup.fallbackModel) }
        val gate = Semaphore(12)
        val progress = kotlin.coroutines.coroutineContext[dev.ocapp.core.tools.ToolProgress]
        val doneLock = Mutex()
        var done = 0
        val results = coroutineScope {
            cites.mapIndexed { i, c ->
                async {
                    val r = gate.withPermit { c to check(c, workers[i % workers.size]) }
                    val n = doneLock.withLock { ++done }
                    if (n < cites.size && n % 5 == 0) progress?.report("Checked $n/${cites.size} citations")
                    r
                }
            }.awaitAll()
        }
        val problems = results.filter { it.second.verdict != Verdict.SUPPORTED }
        val counts = results.groupingBy { it.second.verdict }.eachCount()
        val text = buildString {
            append("Checked ${results.size} citations: ")
            append(Verdict.entries.joinToString(", ") { "${counts[it] ?: 0} ${it.name.lowercase()}" })
            append(".\n")
            if (problems.isEmpty()) append("\nAll checked citations are supported by their sources.")
            else {
                append("\nFix or remove these before answering (find a source that does support the claim, weaken it, or drop it):\n")
                problems.forEach { (c, v) ->
                    append("\n- [${v.verdict}] \"${c.claim.take(240)}\" — ${c.url}")
                    v.quote?.let { append("\n  Source says: \"${it.take(300)}\"") }
                }
            }
        }
        progress?.report("Citations checked: ${results.size} — " +
            Verdict.entries.joinToString(", ") { "${counts[it] ?: 0} ${it.name.lowercase()}" })
        // The judges are model work spent on this answer; bill it to the models that did it.
        val usage = results.mapNotNull { (_, j) -> j.usage?.let { j.model to it } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, us) -> us.fold(Usage()) { a, b -> a + b } }
        return ToolOutput(text, summary = "Checked ${results.size} citations · ${problems.size} to fix", usage = usage)
    }

    /** One citation's verdict, the deciding quote, and what the judge model cost. */
    private data class Judgement(val verdict: Verdict, val quote: String?, val model: String, val usage: Usage?)

    private suspend fun check(c: Citation, model: String): Judgement {
        val doc = fetch.document(c.url).getOrNull() ?: return Judgement(Verdict.UNREACHABLE, null, model, null)
        if (doc.text.isBlank()) return Judgement(Verdict.UNREACHABLE, null, model, null)
        val excerpt = bestWindow(doc.text, c.claim)
        val ask = { m: String ->
            ChatRequest(m, buildJsonArray {
                addJsonObject { put("role", "system"); put("content", JUDGE) }
                addJsonObject { put("role", "user"); put("content", "Claim: ${c.claim}\n\nSource (${c.url}), excerpt:\n$excerpt") }
            }, maxTokens = 4000, sessionId = "$chatId-verify",
                extra = setup.effortFor(m, DeepResearchSetup.USE_CHECK)?.let { e -> buildJsonObject { put("reasoning_effort", e) } })
        }
        suspend fun judge(m: String): Pair<String, Usage?> {
            val out = StringBuilder()
            var usage: Usage? = null
            llm.stream(ask(m)).collect {
                when (it) {
                    is StreamEvent.TextDelta -> out.append(it.text)
                    is StreamEvent.Completed -> usage = it.usage
                    else -> Unit
                }
            }
            return out.toString() to usage
        }
        suspend fun judged(m: String): Pair<String, Usage?>? = try {
            judge(m)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val first = judged(model)?.takeIf { it.first.isNotBlank() }
        val fallback = if (first == null) judged(setup.fallbackModel) else null
        val raw = first?.first ?: fallback?.first.orEmpty()
        val used = if (first != null) model else setup.fallbackModel
        val usedUsage = first?.second ?: fallback?.second
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val verdict = when {
            line.startsWith("UNSUPPORTED", true) -> Verdict.UNSUPPORTED
            line.startsWith("PARTIAL", true) -> Verdict.PARTIAL
            line.startsWith("SUPPORTED", true) -> Verdict.SUPPORTED
            else -> return Judgement(Verdict.SUPPORTED, null, used, usedUsage)   // couldn't judge: don't block on the judge's failure
        }
        val quote = line.substringAfter('|', "").trim().trim('"').takeIf { it.isNotEmpty() && it != "none" }
        return Judgement(verdict, quote, used, usedUsage)
    }

    companion object {
        const val MAX_CHECKS = 40
        private const val WINDOW = 7_000
        private const val JUDGE =
            "You check whether a source supports a claim. Reply with one line: SUPPORTED, PARTIAL or UNSUPPORTED, then " +
                "\" | \" and the shortest exact quote from the source that decides it (or \"none\"). PARTIAL means the source " +
                "supports part of the claim, or a weaker version of it. Judge only from the excerpt."

        /** Each Markdown link with the sentence it sits in. */
        fun citations(markdown: String): List<Citation> {
            val link = Regex("""\[([^\]]+)]\((https?://[^)\s]+)\)""")
            return link.findAll(markdown).map { m ->
                val start = maxOf(markdown.lastIndexOf('\n', m.range.first), sentenceStart(markdown, m.range.first))
                val endNl = markdown.indexOf('\n', m.range.last).let { if (it < 0) markdown.length else it }
                val claim = markdown.substring(start + 1, endNl).replace(link) { it.groupValues[1] }.trim().trimStart('-', '*', ' ', '>')
                Citation(claim.take(600), m.groupValues[2])
            }.filter { it.claim.length > 15 }.distinctBy { it.claim + "|" + it.url }.toList()
        }

        private fun sentenceStart(text: String, at: Int): Int {
            var i = at - 1
            while (i > 0) {
                if ((text[i] == '.' || text[i] == '!' || text[i] == '?') && text.getOrNull(i + 1) == ' ') return i + 1
                i--
            }
            return -1
        }

        /** Runs of letters and digits, in any script. */
        internal fun words(text: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            for (ch in text) {
                if (ch.isLetterOrDigit()) cur.append(ch) else if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() }
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }

        /** The part of a long page most about the claim (word overlap), so the judge sees the relevant passage. */
        fun bestWindow(text: String, claim: String): String {
            if (text.length <= WINDOW) return text
            // Words by hand: the website's regex engine (Kotlin/Wasm) has no \p{L} / \p{N} classes.
            val terms = words(claim.lowercase()).filter { it.length > 3 }.toSet()
            if (terms.isEmpty()) return text.take(WINDOW)
            val lower = text.lowercase()
            var best = 0
            var bestScore = -1
            var start = 0
            while (start < text.length) {
                val window = lower.substring(start, minOf(lower.length, start + WINDOW))
                val score = terms.count { it in window }
                if (score > bestScore) { bestScore = score; best = start }
                start += WINDOW / 2
            }
            return text.substring(best, minOf(text.length, best + WINDOW))
        }
    }
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
