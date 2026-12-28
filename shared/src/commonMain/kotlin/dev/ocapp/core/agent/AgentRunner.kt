package dev.ocapp.core.agent

import dev.ocapp.core.OcappJson
import dev.ocapp.core.llm.ChatRequest
import dev.ocapp.core.llm.LlmClient
import dev.ocapp.core.llm.LlmHttpException
import dev.ocapp.core.llm.OpenAiMessages
import dev.ocapp.core.llm.StreamEvent
import dev.ocapp.core.llm.ToolCallData
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Usage
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tools.ArgsValidator
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import dev.ocapp.core.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class AgentConfig(
    /** Model requests per answer (backstop; the tool budget usually ends research first). */
    val maxSteps: Int = 12,
    /** Tool calls per answer. When used up, the model must answer with what it has. */
    val maxToolCalls: Int = 12,
    /** Same tool + same args this many times: refuse and tell the model to change course. */
    val repeatNudgeAt: Int = 3,
    /** ...and this many times: stop the run. */
    val repeatStopAt: Int = 6,
    /**
     * Soft budget: the model is told to aim for about this many tool calls, and once it gets here
     * it's asked to answer unless something essential is unverified. [maxToolCalls] stays the hard
     * limit, so broad questions can still go deeper. 0 = off.
     */
    val softToolCalls: Int = 6,
    /** Calls to tools outside the budget (recall: reading the chat's own files and pages) per answer. */
    val maxFreeCalls: Int = 80,
    /** Model requests that only used such tools; they don't use up [maxSteps]. */
    val maxFreeSteps: Int = 30,
    /** Retries per request while online (waiting for a connection doesn't use these up). */
    val maxRetries: Int = 5,
    val retryBaseDelayMs: Long = 1_000,
    val retryMaxDelayMs: Long = 30_000,
    val toolTimeoutMs: Long = 60_000,
    /** Wall-clock budget for the whole run; when it runs out the model must answer with what it has. Null = no limit. */
    val timeBudgetMs: Long? = null,
    val sendReasoning: Boolean = false,
    val maxTokens: Int? = null,
)

/** Live progress for the UI. Persisted state is the [Message] passed to `persist`. */
sealed interface AgentEvent {
    data class TextDelta(val text: String) : AgentEvent
    data class ReasoningDelta(val text: String) : AgentEvent
    data class ToolStarted(val callId: String, val name: String, val label: String) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val summary: String, val isError: Boolean) : AgentEvent
    data class StepCompleted(val step: Int, val usage: Usage?) : AgentEvent
    /** A request failed and will be retried. If [discardedPartial], text streamed in this step is dropped (it restarts). */
    data class Retrying(val attempt: Int, val delayMs: Long, val reason: String, val discardedPartial: Boolean = false) : AgentEvent
    /** Offline: paused until the connection is back. */
    data object WaitingForNetwork : AgentEvent
    /** The answer is complete; what follows (the memory pass) happens after it and isn't part of it. */
    data object AnswerFinished : AgentEvent
}

/**
 * The agent loop: request → stream → run tool calls → repeat, until the model answers
 * without tools, a guard trips, or the caller cancels (Stop).
 *
 * All steps of one run go into a single assistant [Message] whose parts record the
 * whole run in order. It is persisted after every step, and on cancel/failure with
 * the matching status.
 */
class AgentRunner(
    private val client: LlmClient,
    private val tools: ToolRegistry,
    private val config: AgentConfig = AgentConfig(),
    private val network: NetworkGate? = null,
    /** Wall clock for time budgets; injectable so tests don't sleep. */
    private val clock: () -> Long = { nowMillis() },
) {
    /** The same client and network, with other tools and budgets (sub-agents). */
    fun derive(tools: List<dev.ocapp.core.tools.Tool>, config: AgentConfig) =
        AgentRunner(client, ToolRegistry(tools), config, network, clock)

    /** The fixed tools (web search and fetch), for sub-agents. */
    val baseTools: List<dev.ocapp.core.tools.Tool> get() = tools.tools

    val llm: LlmClient get() = client

    suspend fun run(
        model: String,
        systemPrompt: String,
        history: List<Message>,
        draft: Message,
        onEvent: suspend (AgentEvent) -> Unit = {},
        persist: suspend (Message) -> Unit = {},
        /** Tools for this run only (e.g. recall over this chat's history), after the fixed ones. */
        extraTools: List<dev.ocapp.core.tools.Tool> = emptyList(),
        /** Extra request fields for every step, e.g. {"reasoning_effort": "low"}. */
        requestExtra: kotlinx.serialization.json.JsonObject? = null,
        /** Budgets for this run only (deep research uses larger ones). */
        configOverride: AgentConfig? = null,
        /** UI steering for this run ("Answer now"). */
        control: RunControl? = null,
        /** Memory photos by id, for a model that sees images (null: never sent). */
        photo: ((String) -> String?)? = null,
    ): Message {
        if (configOverride != null && configOverride != config) return AgentRunner(client, tools, configOverride, network, clock)
            .run(model, systemPrompt, history, draft, onEvent, persist, extraTools, requestExtra, control = control, photo = photo)
        val startedAt = clock()
        val registry = if (extraTools.isEmpty()) tools else ToolRegistry(tools.tools + extraTools)
        val parts = draft.parts.toMutableList()
        var usage = draft.usage ?: Usage()
        val repeats = HashMap<String, Int>()
        fun budgeted(name: String) = registry[name]?.budgeted ?: true
        // Repeating work the answer already paid for (a page another sub-agent fetched) is
        // free, so duplication doesn't eat a agent's budget.
        suspend fun freeCall(c: ToolCallData): Boolean {
            val tool = registry[c.name] ?: return false
            if (!tool.budgeted) return true
            val args = parseArgs(c.arguments) ?: return false
            return tool.isCached(args)
        }
        var toolCallsUsed = parts.count { it is Part.ToolCall && budgeted(it.name) }
        var freeCallsUsed = parts.count { it is Part.ToolCall && !budgeted(it.name) }
        var stepsUsed = 0
        var freeSteps = 0
        val live = StringBuilder()          // text of the step in progress, kept if we're cancelled
        val liveReasoning = StringBuilder()

        fun snapshot(status: MessageStatus, extra: List<Part> = emptyList()) = draft.copy(
            parts = parts + extra, usage = usage, status = status, modelId = model, updatedAt = nowMillis(),
        )

        try {
            var step = 0
            while (true) {
                step++
                val answerNow = control?.answerNow?.value == true
                val timeUp = config.timeBudgetMs?.let { clock() - startedAt >= it } == true
                val lastChance = answerNow || timeUp ||
                    stepsUsed >= config.maxSteps || toolCallsUsed >= config.maxToolCalls || freeSteps >= config.maxFreeSteps
                var messages = OpenAiMessages.build(systemPrompt, history + snapshot(MessageStatus.Streaming), config.sendReasoning, photo)
                when {
                    answerNow -> messages = JsonArray(messages + userNote(control?.note ?: Prompts.ANSWER_NOW))
                    timeUp -> messages = JsonArray(messages + userNote(Prompts.TIME_LIMIT_NOTE))
                    lastChance -> messages = JsonArray(messages + userNote(Prompts.STEP_LIMIT_NOTE))
                }

                live.clear(); liveReasoning.clear()
                val completed = streamWithRetry(
                    ChatRequest(
                        model = model,
                        messages = messages,
                        tools = registry.definitions,
                        toolChoice = if (lastChance) "none" else "auto",
                        maxTokens = config.maxTokens,
                        extra = requestExtra,
                        // One session per chat: branches share the cached prefix up to where they split.
                        sessionId = draft.chatId,
                    ),
                    onEvent, live, liveReasoning,
                )
                completed.usage?.let { usage += it }
                if (liveReasoning.isNotEmpty()) parts += Part.Reasoning(liveReasoning.toString())
                if (live.isNotEmpty()) parts += Part.Text(live.toString())
                live.clear(); liveReasoning.clear()

                val calls = if (lastChance) emptyList() else completed.toolCalls
                if (calls.isEmpty()) {
                    if (parts.none { it is Part.Text }) {
                        parts += Part.Error("The model returned an empty answer (finish reason: ${completed.finishReason ?: "none"}).")
                        return snapshot(MessageStatus.Error).also { persist(it); onEvent(AgentEvent.StepCompleted(step, completed.usage)) }
                    }
                    return snapshot(MessageStatus.Complete).also { persist(it); onEvent(AgentEvent.StepCompleted(step, completed.usage)) }
                }

                calls.forEach { parts += Part.ToolCall(it.id, it.name, it.arguments) }
                // Save the step's text and pending calls before the (possibly slow) tools run, so the UI
                // can show them instead of a gap.
                persist(snapshot(MessageStatus.Streaming))
                // Emitted after saving, so a UI can drop its live copy of the step's text without a gap.
                onEvent(AgentEvent.StepCompleted(step, completed.usage))
                // Research tools spend the budget; reading the chat's own material has a separate, larger cap.
                var budgetLeft = (config.maxToolCalls - toolCallsUsed).coerceAtLeast(0)
                var freeLeft = (config.maxFreeCalls - freeCallsUsed).coerceAtLeast(0)
                val allowed = ArrayList<ToolCallData>()
                val refused = ArrayList<ToolCallData>()
                var budgetedThisStep = 0
                for (c in calls) {
                    if (!freeCall(c)) {
                        budgetedThisStep++
                        if (budgetLeft > 0) { budgetLeft--; allowed += c } else refused += c
                    } else {
                        if (freeLeft > 0) { freeLeft--; allowed += c } else refused += c
                    }
                }
                toolCallsUsed += budgetedThisStep
                freeCallsUsed += calls.size - budgetedThisStep
                if (budgetedThisStep > 0) stepsUsed++ else freeSteps++
                val ran = runTools(registry, allowed, repeats, control, onEvent).associateBy { it.result.callId }
                val results = calls.map { c ->
                    ran[c.id] ?: ToolRun(
                        Part.ToolResult(c.id, c.name, "Not run: the tool budget for this answer is used up.", isError = true,
                            summary = "Skipped ${c.name} (budget used up)"),
                        emptyList(), emptyMap(),
                    )
                }
                // Tell the model where it stands so it plans instead of wandering (appended text: cache-safe).
                val used = minOf(toolCallsUsed, config.maxToolCalls)
                val before = used - minOf(budgetedThisStep, used)
                val soft = config.softToolCalls.takeIf { it in 1 until config.maxToolCalls } ?: 0
                // Said once, on the step that reaches the soft budget.
                val budgetNote = when {
                    soft > 0 && before < soft && used >= soft ->
                        "\n\n[Tool calls used: $used (hard limit ${config.maxToolCalls}). That's enough for most questions: " +
                            "answer now with what you have, unless the user asked for depth or something essential is still unverified.]"
                    soft > 0 && used < soft -> "\n\n[Tool calls used: $used. Aim for 3 to $soft; hard limit ${config.maxToolCalls}.]"
                    else -> "\n\n[Tool calls used: $used of ${config.maxToolCalls}.]"
                }
                // A time budget makes the lead weigh another round against the clock, not just the call count.
                val timeNote = config.timeBudgetMs?.let { budget ->
                    val left = budget - (clock() - startedAt)
                    if (left > 0) "\n\n[About ${formatDuration(left)} left.]" else ""
                }.orEmpty()
                results.forEachIndexed { i, tr ->
                    parts += if (i == results.lastIndex && budgetedThisStep > 0) tr.result.copy(output = tr.result.output + budgetNote + timeNote) else tr.result
                    parts += tr.sources
                    tr.usage.forEach { (model, u) -> usage = usage.plusSub(model, u) }
                }
                persist(snapshot(MessageStatus.Streaming))

                // A sub-agent answered the user directly: its answer is the answer.
                results.firstNotNullOfOrNull { it.finalAnswer }?.let { answer ->
                    parts += Part.Text(answer)
                    return snapshot(MessageStatus.Complete).also { persist(it); onEvent(AgentEvent.StepCompleted(step, null)) }
                }

                val stop = calls.firstOrNull { (repeats[repeatKey(it)] ?: 0) >= config.repeatStopAt }
                if (stop != null) {
                    parts += Part.Error("Stopped: the model kept repeating the same ${stop.name} call.")
                    return snapshot(MessageStatus.Error).also { persist(it) }
                }
            }
            error("unreachable")
        } catch (e: CancellationException) {
            val partial = buildList {
                if (liveReasoning.isNotEmpty()) add(Part.Reasoning(liveReasoning.toString()))
                if (live.isNotEmpty()) add(Part.Text(live.toString()))
            }
            withContext(NonCancellable) { persist(snapshot(MessageStatus.Interrupted, partial)) }
            throw e
        } catch (e: Exception) {
            val partial = buildList {
                if (live.isNotEmpty()) add(Part.Text(live.toString()))
                add(Part.Error(e.message ?: e::class.simpleName ?: "error"))
            }
            return snapshot(MessageStatus.Error, partial).also { persist(it) }
        }
    }

    private suspend fun streamWithRetry(
        request: ChatRequest,
        onEvent: suspend (AgentEvent) -> Unit,
        live: StringBuilder,
        liveReasoning: StringBuilder,
    ): StreamEvent.Completed {
        var attempt = 0
        while (true) {
            waitForNetwork(onEvent)
            var emitted = false
            try {
                var completed: StreamEvent.Completed? = null
                client.stream(request).collect { ev ->
                    when (ev) {
                        is StreamEvent.TextDelta -> { emitted = true; live.append(ev.text); onEvent(AgentEvent.TextDelta(ev.text)) }
                        is StreamEvent.ReasoningDelta -> { emitted = true; liveReasoning.append(ev.text); onEvent(AgentEvent.ReasoningDelta(ev.text)) }
                        is StreamEvent.Completed -> completed = ev
                    }
                }
                return completed ?: throw IllegalStateException("stream ended without completing")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val retryable = when (e) {
                    is LlmHttpException -> e.retryable
                    is IllegalStateException -> false
                    else -> true   // network errors, dropped or stalled streams
                }
                if (!retryable) throw e
                val offline = network?.isOnline == false
                if (!offline) {
                    if (attempt >= config.maxRetries) throw e
                    attempt++
                }
                // A step that failed part-way restarts from scratch: earlier steps are already saved.
                if (emitted) { live.clear(); liveReasoning.clear() }
                val backoff = minOf(config.retryBaseDelayMs shl (attempt - 1), config.retryMaxDelayMs)
                // Respect the server's Retry-After (rate limits), capped at 2 minutes.
                val hinted = (e as? LlmHttpException)?.retryAfterMs?.coerceAtMost(120_000)
                val wait = if (offline) 0 else maxOf(backoff, hinted ?: 0)
                onEvent(AgentEvent.Retrying(attempt, wait, e.message ?: e::class.simpleName.orEmpty(), discardedPartial = emitted))
                delay(wait)
            }
        }
    }

    private suspend fun waitForNetwork(onEvent: suspend (AgentEvent) -> Unit) {
        val gate = network ?: return
        if (gate.isOnline) return
        onEvent(AgentEvent.WaitingForNetwork)
        gate.awaitOnline()
    }

    /** One tool call's result, its sources, and any model usage it spent on its own. */
    private data class ToolRun(
        val result: Part.ToolResult,
        val sources: List<Part.Source>,
        val usage: Map<String, Usage>,
        /** The tool answered the user directly: this is the answer and the run ends. */
        val finalAnswer: String? = null,
    )

    /** Runs a step's tool calls concurrently; results keep the calls' order. */
    private suspend fun runTools(
        registry: ToolRegistry,
        calls: List<ToolCallData>,
        repeats: MutableMap<String, Int>,
        control: RunControl?,
        onEvent: suspend (AgentEvent) -> Unit,
    ): List<ToolRun> = coroutineScope {
        calls.map { call ->
            val n = (repeats[repeatKey(call)] ?: 0) + 1
            repeats[repeatKey(call)] = n
            async { runOne(registry, call, n, control, onEvent) }
        }.awaitAll()
    }

    private suspend fun runOne(
        registry: ToolRegistry,
        call: ToolCallData,
        repeatCount: Int,
        control: RunControl?,
        onEvent: suspend (AgentEvent) -> Unit,
    ): ToolRun {
        val tool = registry[call.name]
        var startedAt: Long? = null
        val out: ToolOutput = run {
            if (tool == null) {
                return@run ToolOutput("Unknown tool '${call.name}'. Available: ${registry.tools.joinToString { it.name }}.", isError = true, summary = "Unknown tool ${call.name}")
            }
            val args = parseArgs(call.arguments)
                ?: return@run ToolOutput("Arguments are not a valid JSON object: ${call.arguments.take(300)}", isError = true, summary = "${call.name}: bad arguments")
            val problems = ArgsValidator.validate(tool.parameters, args)
            if (problems.isNotEmpty()) {
                return@run ToolOutput("Invalid arguments: ${problems.joinToString("; ")}.", isError = true, summary = "${call.name}: bad arguments")
            }
            if (repeatCount >= config.repeatNudgeAt) {
                return@run ToolOutput(
                    "You have already made this exact ${call.name} call $repeatCount times. Use the earlier result, " +
                        "or try a different query or URL.",
                    isError = true, summary = "Skipped repeated ${call.name}",
                )
            }
            startedAt = clock()
            onEvent(AgentEvent.ToolStarted(call.id, call.name, tool.activityLabel(args)))
            try {
                try {
                    withTimeout(tool.timeoutMs ?: config.toolTimeoutMs) { kotlinx.coroutines.withContext(dev.ocapp.core.tools.ToolProgress({ label -> onEvent(AgentEvent.ToolStarted(call.id, call.name, label)) }, onEvent)) { executeTool(tool, args, control) } }
                } catch (e: Exception) {
                    // Failed because we went offline? Wait for the connection and try once more.
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (network?.isOnline != false) throw e
                    waitForNetwork(onEvent)
                    withTimeout(tool.timeoutMs ?: config.toolTimeoutMs) { kotlinx.coroutines.withContext(dev.ocapp.core.tools.ToolProgress({ label -> onEvent(AgentEvent.ToolStarted(call.id, call.name, label)) }, onEvent)) { executeTool(tool, args, control) } }
                }
            } catch (e: TimeoutCancellationException) {
                ToolOutput("${call.name} timed out after ${(tool?.timeoutMs ?: config.toolTimeoutMs) / 1000}s.", isError = true, summary = "${call.name} timed out")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable, not Exception: on the website and the server a JavaScript error arrives as a
                // JsException, which isn't an Exception; it should fail this tool, not the whole answer.
                ToolOutput("${call.name} failed: ${e.message ?: e::class.simpleName}", isError = true, summary = "${call.name} failed")
            }
        }
        onEvent(AgentEvent.ToolFinished(call.id, call.name, out.summary, out.isError))
        val ms = startedAt?.let { clock() - it }
        if (out.final && !out.isError && out.text.isNotBlank()) return ToolRun(
            Part.ToolResult(call.id, call.name, "Answered the user directly (the answer follows).", false, out.summary, out.actor, ms),
            out.sources, out.usage, finalAnswer = out.text,
        )
        return ToolRun(Part.ToolResult(call.id, call.name, out.text, out.isError, out.summary, out.actor, ms, photos = out.photos), out.sources, out.usage)
    }

    /**
     * Runs a tool, but lets "Answer now" cut a long call (a sub-agent reading) short: the tool is
     * cancelled and the model gets a result telling it to answer with what it already has.
     */
    private suspend fun executeTool(tool: Tool, args: JsonObject, control: RunControl?): ToolOutput {
        if (control == null) return tool.execute(args)
        if (control.answerNow.value) return stoppedTool(tool)
        return coroutineScope {
            val work = async { tool.execute(args) }
            val stop = async { control.answerNow.first { it } }
            try {
                select {
                    work.onAwait { it }
                    stop.onAwait { work.cancel(); stoppedTool(tool) }
                }
            } finally {
                stop.cancel()
            }
        }
    }

    private fun stoppedTool(tool: Tool) = ToolOutput(
        "Stopped: the user asked for the answer now. Use the results you already have.",
        isError = true, summary = "Stopped ${tool.name} (answer now)",
    )

    private fun parseArgs(raw: String): JsonObject? =
        if (raw.isBlank()) JsonObject(emptyMap())
        else runCatching { OcappJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    private fun repeatKey(c: ToolCallData): String {
        val canonical = parseArgs(c.arguments)?.let { canonicalize(it) } ?: c.arguments.trim()
        return "${c.name}:$canonical"
    }

    private fun canonicalize(o: JsonObject): String =
        JsonObject(o.entries.sortedBy { it.key }.associate { it.key to it.value }).toString()

    private fun userNote(text: String): JsonArray = buildJsonArray {
        add(buildJsonObject { put("role", "user"); put("content", text) })
    }

    private fun formatDuration(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0) / 1000).toInt()
        return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
    }

}
