package dev.ocapp.android.bridge

import dev.ocapp.core.tools.actions.ActionConnection
import dev.ocapp.core.tools.actions.BridgeClient
import dev.ocapp.core.tools.actions.BridgeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * One app-wide connection to the ocapp bridge running in Termux on this phone
 * (ws://127.0.0.1:port). Connects whenever a token is saved, reconnects with backoff after a drop
 * and pings every 30 s. [stop] (Disconnect in Settings) is the kill switch.
 */
class TermuxBridge(
    private val scope: CoroutineScope,
    private val token: () -> String?,
    private val port: () -> Int = { 47821 },
    /** Asks Termux to start the bridge (RUN_COMMAND); false when Termux or the permission is missing. */
    private val launch: () -> Boolean = { false },
) : ActionConnection {
    private val ok = OkHttpClient.Builder()
        .pingInterval(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    @Volatile private var socket: WebSocket? = null
    private val client = BridgeClient(scope) { text -> socket?.send(text) ?: false }
    val state: StateFlow<BridgeState> = client.state
    private var loop: Job? = null
    @Volatile var info: JsonObject? = null
        private set

    override val isConnected: Boolean get() = client.isConnected

    override suspend fun call(
        op: String, args: JsonObject, timeoutMs: Long,
        onEvent: (suspend (event: String, frame: JsonObject) -> Unit)?,
    ): JsonObject {
        if (!client.isConnected && !token().isNullOrBlank() && !userStopped) {
            // Not running: have Termux start it, then connect straight away (no backoff wait).
            val now = System.currentTimeMillis()
            if (now - lastLaunch > 8_000) {
                lastLaunch = now
                // Retry every half second while it starts (it first fetches the latest script).
                if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { launch() }) { fastUntil = now + 30_000; start() }
            } else if (loop?.isActive != true) start()
            var waited = 0
            while (!client.isConnected && waited < 25_000 && client.state.value != BridgeState.BadToken) { delay(250); waited += 250 }
        }
        return client.call(op, args, timeoutMs, onEvent)
    }

    @Volatile private var lastLaunch = 0L
    /** Until then, reconnect every half second instead of backing off (the bridge is starting). */
    @Volatile private var fastUntil = 0L
    /** Disconnect in Settings: don't start the bridge again until Connect. */
    @Volatile private var userStopped = false

    /** (Re)start connecting with the saved token. */
    fun start() {
        userStopped = false
        loop?.cancel()
        android.util.Log.i("ocapp", "bridge: connect loop (re)started")
        if (token().isNullOrBlank()) { client.setState(BridgeState.Off); return }
        loop = scope.launch {
            var backoff = 1_000L
            while (isActive) {
                val t = token() ?: break
                val accepted = connectOnce(t)
                if (client.state.value == BridgeState.BadToken) break   // wrong token: wait for a new one
                if (accepted) backoff = 1_000L
                // Not running (or it just dropped): start it in Termux and reconnect quickly. Always on,
                // so the assistant and the website can reach the phone without waiting for a request.
                val now = System.currentTimeMillis()
                if (!accepted && now - lastLaunch > 8_000) {
                    lastLaunch = now
                    if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { launch() }) fastUntil = now + 30_000
                }
                if (System.currentTimeMillis() < fastUntil) { delay(500); continue }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    /** Connect, starting the bridge in Termux first if it isn't running (Settings → Connect). */
    fun connectOrLaunch() {
        start()
        scope.launch {
            delay(1_500)
            if (!client.isConnected && client.state.value != BridgeState.BadToken && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { launch() }) {
                lastLaunch = System.currentTimeMillis(); fastUntil = lastLaunch + 30_000; start()
            }
        }
    }

    /**
     * Watchdog hook: restarts the connection loop if it died or never started (unless the user
     * disconnected). [fresh]: the network just came back, so skip any backoff wait.
     */
    fun ensureRunning(fresh: Boolean = false) {
        if (userStopped || token().isNullOrBlank() || client.state.value == BridgeState.BadToken) return
        if (loop?.isActive != true || (fresh && !client.isConnected)) start()
    }

    fun stop() {
        userStopped = true
        loop?.cancel(); loop = null
        socket?.close(1000, "disconnect"); socket = null
        client.setState(BridgeState.Off)
    }

    /** Opens one socket and suspends until it closes. True if the bridge accepted the token. */
    private suspend fun connectOnce(t: String): Boolean {
        var accepted = false
        client.setState(BridgeState.Connecting)
        suspendCancellableCoroutine { cont ->
            val req = Request.Builder().url("ws://127.0.0.1:${port()}/").build()
            val ws = ok.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    scope.launch {
                        accepted = client.onOpen(t)
                        if (!accepted) webSocket.close(1000, "auth")
                    }
                }
                override fun onMessage(webSocket: WebSocket, text: String) = client.onFrame(text)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish(if (accepted) BridgeState.Lost else BridgeState.Refused)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = finish(if (accepted) BridgeState.Lost else BridgeState.Refused)
                private fun finish(s: BridgeState) {
                    scope.launch { client.onClosed(s) }
                    if (cont.isActive) cont.resume(Unit)
                }
            })
            socket = ws
            cont.invokeOnCancellation { ws.cancel() }
        }
        socket = null
        return accepted
    }
}
