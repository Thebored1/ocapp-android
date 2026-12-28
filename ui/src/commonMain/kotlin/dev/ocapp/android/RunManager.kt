package dev.ocapp.android

import dev.ocapp.core.agent.AgentEvent
import dev.ocapp.core.agent.RunControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the UI shows for a run in progress, on top of what's already saved. */
data class LiveRun(
    /** Text streamed in the current step (saved to the message when the step ends). */
    val text: String = "",
    val thinking: Boolean = false,
    /** Reasoning streamed in the current step (saved to the message when the step ends). */
    val reasoning: String = "",
    /** Tools running right now: call id → label ("Reading: …"). */
    val activeTools: Map<String, String> = emptyMap(),
    /** Recent live activity per tool call, newest last (a sub-agent's reads, its model, its finish). */
    val activityLog: Map<String, List<String>> = emptyMap(),
    /** The user tapped Answer now; the current research is being wound up. */
    val answeringNow: Boolean = false,
    val retry: String? = null,
    /** The answer is complete; memory is being updated after it (the answer shows as finished). */
    val afterAnswer: Boolean = false,
)

/** A message sent while an answer was running: it goes out when the chat is free. */
data class QueuedMessage(
    val id: String,
    val text: String,
    val block: suspend (RunControl, suspend (AgentEvent) -> Unit) -> Unit,
)

/**
 * Runs agent turns in an app-wide scope, so leaving the chat screen doesn't stop them.
 * (They still stop if Android kills the process; background runs are v2.)
 */
class RunManager(
    private val scope: CoroutineScope,
    /** Called with the chat id when a run ends (finished, failed or stopped). */
    private val onRunFinished: (String) -> Unit = {},
    /** Called when a run begins (starts the background service). */
    private val onRunStarted: (String) -> Unit = {},
    /** Called when a memory update that ran after an answer (in the background) is done. */
    private val onBackgroundDone: (String) -> Unit = {},
) {
    private val _runs = MutableStateFlow<Map<String, LiveRun>>(emptyMap())
    val runs: StateFlow<Map<String, LiveRun>> = _runs.asStateFlow()

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val errors: SharedFlow<String> = _errors

    private val jobs = HashMap<String, Job>()
    private val controls = HashMap<String, RunControl>()

    fun isRunning(chatId: String) = jobs[chatId]?.isActive == true

    private val _background = MutableStateFlow(0)
    /** Memory updates still running after their answers (keeps the background service alive). */
    val background: StateFlow<Int> = _background.asStateFlow()

    private val _queue = MutableStateFlow<Map<String, List<QueuedMessage>>>(emptyMap())
    /** Per chat, messages waiting for the current answer to finish, oldest first. */
    val queue: StateFlow<Map<String, List<QueuedMessage>>> = _queue.asStateFlow()
    private val _paused = MutableStateFlow<Set<String>>(emptySet())
    /** Chats whose queue waits because the user pressed Stop (sent again with [resumeQueue]). */
    val paused: StateFlow<Set<String>> = _paused.asStateFlow()

    /** Send now if the chat is free, otherwise after the answers ahead of it. */
    fun enqueue(chatId: String, text: String, block: suspend (RunControl, suspend (AgentEvent) -> Unit) -> Unit) {
        _queue.update { it + (chatId to it[chatId].orEmpty() + QueuedMessage(dev.ocapp.core.model.newId(), text, block)) }
        if (!isRunning(chatId) && chatId !in _paused.value) startNext(chatId)
    }

    fun removeQueued(chatId: String, id: String) = _queue.update { all ->
        val left = all[chatId].orEmpty().filter { it.id != id }
        if (left.isEmpty()) { _paused.update { it - chatId }; all - chatId } else all + (chatId to left)
    }

    /** After a Stop: send what's waiting. */
    fun resumeQueue(chatId: String) {
        _paused.update { it - chatId }
        if (!isRunning(chatId)) startNext(chatId)
    }

    private fun startNext(chatId: String) {
        val next = _queue.value[chatId]?.firstOrNull() ?: return
        _queue.update { all -> all[chatId].orEmpty().drop(1).let { if (it.isEmpty()) all - chatId else all + (chatId to it) } }
        start(chatId, next.block)
    }

    fun start(chatId: String, block: suspend (RunControl, suspend (AgentEvent) -> Unit) -> Unit) {
        if (isRunning(chatId)) return
        val control = RunControl()
        controls[chatId] = control
        _runs.update { it + (chatId to LiveRun()) }
        onRunStarted(chatId)
        var me: Job? = null
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // Events count only while this is the chat's run: after the answer it carries on in
                // the background (memory) and must not touch the next run's live view.
                block(control) { ev -> if (jobs[chatId] === me) handle(chatId, ev) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _errors.tryEmit(e.message ?: e::class.simpleName ?: "Error")
            } finally {
                if (jobs[chatId] === me) finish(chatId) else { _background.update { it - 1 }; onBackgroundDone(chatId) }
            }
        }
        me = job
        jobs[chatId] = job
        job.start()
    }

    /** The chat is free again: clear its live state, then send the next queued message (unless stopped). */
    private fun finish(chatId: String) {
        flushJobs.remove(chatId)?.cancel()
        locked(pendingText) { pendingText.remove(chatId); pendingReasoning.remove(chatId) }
        controls.remove(chatId)
        _runs.update { it - chatId }
        jobs.remove(chatId)
        onRunFinished(chatId)
        if (chatId !in _paused.value) startNext(chatId)
    }

    private companion object { const val FRAME_MS = 100L }

    fun stop(chatId: String) {
        if (_queue.value[chatId].orEmpty().isNotEmpty()) _paused.update { it + chatId }
        jobs[chatId]?.cancel()
    }

    /** Ask the running answer to stop researching and write from what it has. */
    fun answerNow(chatId: String) {
        controls[chatId]?.requestAnswerNow()
        _runs.update { all -> all[chatId]?.let { all + (chatId to it.copy(answeringNow = true)) } ?: all }
    }

    // Streamed text is batched and published at most every FRAME_MS, so the chat screen
    // re-renders 10 times a second instead of once per token.
    private val pendingText = HashMap<String, StringBuilder>()
    private val pendingReasoning = HashMap<String, StringBuilder>()
    private val flushJobs = HashMap<String, Job>()

    private fun handle(chatId: String, ev: AgentEvent) {
        if (ev is AgentEvent.TextDelta || ev is AgentEvent.ReasoningDelta) {
            locked(pendingText) {
                if (ev is AgentEvent.TextDelta) pendingText.getOrPut(chatId) { StringBuilder() }.append(ev.text)
                else pendingReasoning.getOrPut(chatId) { StringBuilder() }.append((ev as AgentEvent.ReasoningDelta).text)
            }
            if (flushJobs[chatId]?.isActive != true) flushJobs[chatId] = scope.launch {
                kotlinx.coroutines.delay(FRAME_MS)
                flush(chatId)
            }
            return
        }
        flush(chatId)   // keep order: text first, then the event
        apply(chatId, ev)
        // The answer is written: memory is updated after it in the background, so the chat is free
        // for the next message right away.
        if (ev is AgentEvent.AnswerFinished) { _background.update { it + 1 }; finish(chatId) }
    }

    private fun flush(chatId: String) {
        val (reasoning, text) = locked(pendingText) {
            pendingReasoning.remove(chatId)?.toString() to pendingText.remove(chatId)?.toString()
        }
        if (!reasoning.isNullOrEmpty()) apply(chatId, AgentEvent.ReasoningDelta(reasoning))
        if (!text.isNullOrEmpty()) apply(chatId, AgentEvent.TextDelta(text))
    }

    private fun apply(chatId: String, ev: AgentEvent) = _runs.update { all ->
        // A late update for a run that already ended must not bring it back.
        val cur = all[chatId] ?: return@update all
        // After the answer only the memory steps' labels matter; nothing is streamed into the answer.
        if (cur.afterAnswer && (ev is AgentEvent.TextDelta || ev is AgentEvent.ReasoningDelta)) return@update all
        val next = when (ev) {
            AgentEvent.AnswerFinished -> cur.copy(
                afterAnswer = true, text = "", reasoning = "", thinking = false, activeTools = emptyMap(),
                activityLog = emptyMap(), answeringNow = false, retry = null,
            )
            is AgentEvent.TextDelta -> cur.copy(text = cur.text + ev.text, retry = null)
            is AgentEvent.ReasoningDelta -> cur.copy(thinking = true, reasoning = cur.reasoning + ev.text, retry = null)
            is AgentEvent.ToolStarted -> cur.copy(
                activeTools = cur.activeTools + (ev.callId to ev.label),
                activityLog = cur.activityLog + (ev.callId to (cur.activityLog[ev.callId].orEmpty() + ev.label).takeLast(6)),
                retry = null,
            )
            is AgentEvent.ToolFinished -> cur.copy(activeTools = cur.activeTools - ev.callId)
            is AgentEvent.StepCompleted -> cur.copy(
                text = "", reasoning = "", thinking = false, activityLog = emptyMap(), retry = null,
            )
            is AgentEvent.Retrying -> cur.copy(
                text = if (ev.discardedPartial) "" else cur.text,
                reasoning = if (ev.discardedPartial) "" else cur.reasoning,
                thinking = false,
                retry = if (ev.delayMs >= 1000) "Connection problem, retrying in ${ev.delayMs / 1000}s (attempt ${ev.attempt})…"
                        else "Connection problem, retrying…",
            )
            AgentEvent.WaitingForNetwork -> cur.copy(retry = "Waiting for connection… (keeps going when you're back online)")
        }
        all + (chatId to next)
    }
}
