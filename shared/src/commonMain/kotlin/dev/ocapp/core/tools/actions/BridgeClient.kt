package dev.ocapp.core.tools.actions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A refused or failed bridge call: [code] is the bridge's error code ("denied", "not_found", "timeout", …). */
class BridgeException(val code: String, message: String) : Exception(message)

/** Where the action tools send their work: the Termux bridge on this device (a fake in tests). */
interface ActionConnection {
    val isConnected: Boolean

    /**
     * One request; streamed events (exec output) go to [onEvent] while it runs. Returns the reply's
     * data, or throws [BridgeException]. Cancelling the caller cancels the request on the bridge.
     */
    suspend fun call(
        op: String, args: JsonObject, timeoutMs: Long = 60_000,
        onEvent: (suspend (event: String, frame: JsonObject) -> Unit)? = null,
    ): JsonObject
}

/** Connection states shown in Settings. */
enum class BridgeState { Off, Connecting, Connected, Refused, BadToken, Lost }

/**
 * Wire protocol v1 over any text-frame transport (a WebSocket on Android). The transport hands
 * every received frame to [onFrame] (from any thread) and calls [onOpen]/[onClosed]; requests are
 * matched to replies by id. Auth is the first frame; nothing else is sent until it succeeds.
 */
class BridgeClient(
    scope: CoroutineScope,
    private val send: (String) -> Boolean,
) : ActionConnection {
    private val json = Json { ignoreUnknownKeys = true }
    private val inbox = Channel<String>(Channel.UNLIMITED)
    private val lock = Mutex()
    private val pending = HashMap<Long, Channel<JsonObject>>()
    private var nextId = 1L
    private var authWait: CompletableDeferred<JsonObject>? = null

    private val _state = MutableStateFlow(BridgeState.Off)
    val state: StateFlow<BridgeState> = _state
    override val isConnected: Boolean get() = _state.value == BridgeState.Connected

    init {
        scope.launch { for (text in inbox) route(text) }
    }

    fun onFrame(text: String) { inbox.trySend(text) }

    /** The socket opened: authenticate. Returns true when the bridge accepted the token. */
    suspend fun onOpen(token: String): Boolean {
        _state.value = BridgeState.Connecting
        val wait = CompletableDeferred<JsonObject>()
        lock.withLock { authWait = wait }
        if (!send(frame(0, "auth", buildJsonObject { put("token", token) }))) return false
        val reply = runCatching { withTimeout(10_000) { wait.await() } }.getOrNull()
        val ok = reply?.get("ok")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
        _state.value = if (ok) BridgeState.Connected else if (reply != null) BridgeState.BadToken else BridgeState.Lost
        return ok
    }

    /** The socket closed or failed: every waiting call fails with "not connected". */
    suspend fun onClosed(state: BridgeState = BridgeState.Lost) {
        if (_state.value != BridgeState.BadToken) _state.value = state
        val failed = lock.withLock { pending.values.toList().also { pending.clear() } }
        failed.forEach { it.close(BridgeException("dropped", DROPPED)) }
        lock.withLock { authWait?.cancel(); authWait = null }
    }

    fun setState(s: BridgeState) { _state.value = s }

    private suspend fun route(text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val id = (obj["id"] as? JsonPrimitive)?.longOrNull
        if (id == null || id == 0L) {
            lock.withLock { authWait?.complete(obj); authWait = null }
            return
        }
        lock.withLock { pending[id] }?.trySend(obj)
    }

    override suspend fun call(
        op: String, args: JsonObject, timeoutMs: Long,
        onEvent: (suspend (event: String, frame: JsonObject) -> Unit)?,
    ): JsonObject {
        if (!isConnected) throw BridgeException("not_connected", NOT_CONNECTED)
        val ch = Channel<JsonObject>(Channel.UNLIMITED)
        val id = lock.withLock { (nextId++).also { pending[it] = ch } }
        try {
            if (!send(frame(id, op, args))) throw BridgeException("not_connected", NOT_CONNECTED)
            return withTimeout(timeoutMs + 5_000) {
                while (true) {
                    val f = ch.receive()
                    val event = (f["event"] as? JsonPrimitive)?.contentOrNull
                    if (event != null) { onEvent?.invoke(event, f); continue }
                    val ok = (f["ok"] as? JsonPrimitive)?.booleanOrNull == true
                    if (ok) return@withTimeout (f["data"] as? JsonObject) ?: JsonObject(emptyMap())
                    val err = f["error"] as? JsonObject
                    throw BridgeException(
                        (err?.get("code") as? JsonPrimitive)?.contentOrNull ?: "error",
                        (err?.get("message") as? JsonPrimitive)?.contentOrNull ?: "The bridge refused the request",
                    )
                }
                @Suppress("UNREACHABLE_CODE") JsonObject(emptyMap())
            }
        } catch (e: TimeoutCancellationException) {
            send(frame(0, "cancel", buildJsonObject { put("target", id) }))
            throw BridgeException("timeout", "The command took too long and was stopped")
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable) { send(frame(0, "cancel", buildJsonObject { put("target", id) })) }
            throw e
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(id) } }
        }
    }

    private fun frame(id: Long, op: String, args: JsonObject): String = buildJsonObject {
        put("v", 1); put("id", id); put("op", op); put("args", args)
    }.toString()

    companion object {
        const val NOT_CONNECTED = "The Termux bridge isn't running and couldn't be started just now. Try the tool once more; if it fails again, tell the user to open Termux once (or run ocapp-bridge there)."
        const val DROPPED = "The connection to the Termux bridge dropped while this ran, so the result is unknown. The app restarts the bridge by itself: call the tool again (check first whether the earlier command already did its work)."
    }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
internal fun JsonElement?.asStr(): String? = (this as? JsonPrimitive)?.contentOrNull
