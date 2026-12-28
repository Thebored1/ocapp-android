package dev.ocapp.android

import kotlinx.coroutines.sync.withLock
import dev.ocapp.core.sync.KeySync
import dev.ocapp.android.data.SecureStore
import dev.ocapp.core.sync.Account
import dev.ocapp.core.sync.SupabaseRemote
import dev.ocapp.core.sync.SyncEngine
import dev.ocapp.core.sync.SyncReport
import io.github.jan.supabase.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

data class SyncState(
    val running: Boolean = false,
    val lastSyncAt: Long? = null,
    val lastReport: SyncReport? = null,
    val error: String? = null,
)

/** API keys on the account: [error] is the last failure, [syncedAt] the last success. */
data class KeysState(val syncedAt: Long? = null, val error: String? = null)

/**
 * Runs sync (debounced) and keeps the API keys in step with the account.
 * Triggers: app start/resume, every minute while open, after each answer, after local edits.
 */
class SyncManager(
    private val scope: CoroutineScope,
    private val client: SupabaseClient,
    private val store: dev.ocapp.core.data.SqlChatRepository,
    private val secure: SecureStore,
    private val onKeysRestored: () -> Unit,
) {
    val account = Account(client)
    private val remote = SupabaseRemote(client)
    private val engine = SyncEngine(store, remote)

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private val _keys = MutableStateFlow(KeysState())
    val keys: StateFlow<KeysState> = _keys.asStateFlow()

    private var pending: Job? = null
    private var failures = 0

    /** Set by the app so sync can skip attempts while offline (it's re-requested on reconnect). */
    var isOnline: () -> Boolean = { true }
    @Volatile var foreground = false
    /** After each successful sync (memory catches up on chats that just arrived). */
    var onSynced: () -> Unit = {}

    init {
        scope.launch {
            account.ready.first { it }
            request(0)
            syncKeys()
            // Signing in any way (form, or an email link opened in the app) → sync chats and keys.
            launch {
                account.email.distinctUntilChanged().collect { if (it != null) { request(0); syncKeys() } }
            }
            // Local edits (rename, pin, delete, branch switch, fork...) mark rows dirty → sync soon after.
            launch { store.observeDirtyCount().collect { if (it > 0) request() } }
            while (true) {
                delay(60_000)
                if (foreground) { request(0); syncKeys() }   // both skip when signed out
            }
        }
    }

    /** One sync right now, for background work; false when signed out, offline or it failed. */
    suspend fun syncNow(): Boolean {
        val user = account.userId() ?: return false
        if (!isOnline()) return false
        return runCatching { engine.sync(user) }.onSuccess { onSynced() }.isSuccess
    }

    /** Debounced: bursts of edits become one sync. */
    fun request(delayMs: Long = 1_500) {
        pending?.cancel()
        pending = scope.launch {
            delay(delayMs)
            val user = account.userId() ?: return@launch
            if (!isOnline()) return@launch
            _state.update { it.copy(running = true) }
            runCatching { engine.sync(user) }
                .onSuccess { r ->
                    failures = 0
                    _state.value = SyncState(lastSyncAt = System.currentTimeMillis(), lastReport = r)
                    onSynced()
                }
                .onFailure { e ->
                    _state.update { it.copy(running = false, error = e.message?.take(300) ?: e::class.simpleName) }
                    // Flaky connection: try again with backoff (15s, 30s, 1m … 5m) instead of waiting for the next trigger.
                    failures++
                    val retryIn = minOf(15_000L shl minOf(failures - 1, 5), 300_000L)
                    scope.launch { delay(retryIn); if (pending?.isActive != true) request(0) }
                }
        }
    }

    /**
     * Handles dev.ocapp://auth links from Supabase emails. Supabase has already confirmed the
     * email before redirecting; here we also try to sign in. That only works on the device that
     * started the sign-up (PKCE), so failures just tell the user to sign in with their password.
     * (Not using the library's handleDeeplinks: it crashes the app on a stale or foreign link.)
     */
    /** The signed-in session's access token (for the Worker), or null when signed out. */
    fun accessToken(): String? = client.auth.currentSessionOrNull()?.accessToken

    fun signedInEmail(): String? = client.auth.currentSessionOrNull()?.user?.email

    /**
     * Approves a desktop QR login (see [DesktopLink]) through the "link-desktop" Supabase function,
     * which gives the desktop its own session. Returns null on success, else the reason
     * ("expired", "signed_out", …). Call off the main thread.
     */
    @OptIn(kotlin.time.ExperimentalTime::class)
    suspend fun linkDesktop(id: String, secret: String): String? {
        var session = client.auth.currentSessionOrNull() ?: return "signed_out"
        if (session.expiresAt.epochSeconds - 60 < System.currentTimeMillis() / 1000) {
            runCatching { client.auth.refreshCurrentSession() }
            session = client.auth.currentSessionOrNull() ?: return "signed_out"
        }
        val body = kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive(id))
            put("secret", kotlinx.serialization.json.JsonPrimitive(secret))
        }.toString()
        val request = okhttp3.Request.Builder()
            .url(client.supabaseUrl.let { if (it.startsWith("http")) it else "https://$it" }.trimEnd('/') + "/functions/v1/link-desktop")
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("apikey", client.supabaseKey)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val text = okhttp3.OkHttpClient().newCall(request).execute().use { it.body.string() }
        val reply = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject }.getOrNull()
            ?: return "server"
        if ((reply["ok"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true") return null
        return (reply["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "server"
    }

    fun handleAuthLink(intent: android.content.Intent, notify: (String) -> Unit) {
        val uri = intent.data ?: return
        if (uri.scheme != AUTH_SCHEME || uri.host != AUTH_HOST) return
        val fragment = uri.fragment.orEmpty()
        val error = uri.getQueryParameter("error_description")
            ?: Regex("error_description=([^&]+)").find(fragment)?.groupValues?.get(1)?.let { android.net.Uri.decode(it) }
        scope.launch {
            val signedIn = when {
                error != null -> false
                // PKCE (our flow type): exchange the one-time code for a session.
                uri.getQueryParameter("code") != null ->
                    runCatching { client.auth.exchangeCodeForSession(uri.getQueryParameter("code")!!) }.isSuccess
                else -> false
            }
            notify(
                when {
                    signedIn -> "Email confirmed. You're signed in."
                    error != null -> "That link didn't work: ${error.replace('+', ' ')}"
                    else -> "Email confirmed. Sign in with your email and password."
                }
            )
        }
    }

    suspend fun signIn(email: String, password: String) {
        account.signIn(email, password)
        request(0); syncKeys()
    }

    suspend fun signUp(email: String, password: String): Boolean =
        account.signUp(email, password).also { if (it) { request(0); syncKeys() } }

    suspend fun signOut() {
        account.signOut()
        _keys.value = KeysState()
        _state.value = SyncState()
    }

    // ---- API keys ----

    /**
     * Fill keys this device is missing from the account, then save this device's keys to the
     * account. Runs on start and sign-in; [keysChanged] runs it after an edit in Settings.
     */
    suspend fun syncKeys() = keysLock.withLock {
        if (account.userId() == null) return@withLock
        runCatching {
            val local = SYNCED_KEYS.mapNotNull { n -> secure.get(n)?.let { n to it } }.toMap()
            val plan = KeySync.sync(local, localKeysVersion(), remote.getKeys(), SYNCED_KEYS, System.currentTimeMillis())
            plan.local?.let { next -> SYNCED_KEYS.forEach { n -> secure.put(n, next[n]) } }
            plan.upload?.let { remote.putKeys(it) }
            secure.put(KEYS_VERSION, plan.updatedAt.toString())
            if (plan.local != null) onKeysRestored()
        }.onSuccess { _keys.value = KeysState(syncedAt = System.currentTimeMillis()) }
            .onFailure { _keys.value = _keys.value.copy(error = it.message ?: "Couldn't sync keys") }
    }

    private val keysLock = kotlinx.coroutines.sync.Mutex()
    private fun localKeysVersion() = secure.get(KEYS_VERSION)?.toLongOrNull() ?: 0L

    /**
     * Call after any key, the instructions or a setting changes on this phone: it becomes the
     * newest version and is copied to the account (removals included), then to your other devices.
     */
    fun keysChanged() {
        secure.put(KEYS_VERSION, System.currentTimeMillis().toString())
        if (account.userId() == null) return
        scope.launch { syncKeys() }
    }

    companion object {
        val SYNCED_KEYS = listOf(SecureStore.OPENCODE_GO) + listOf("tinyfish", "tavily", "brave").map(SecureStore::searchKey) +
            SecureStore.INSTRUCTIONS + KeySync.SETTINGS
        /** This phone's version of the synced set (not synced itself). */
        private const val KEYS_VERSION = "keys_version"
    }
}
