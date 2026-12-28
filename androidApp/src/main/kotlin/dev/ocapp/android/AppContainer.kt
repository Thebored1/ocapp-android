package dev.ocapp.android

import android.content.Context
import dev.ocapp.android.data.SecureStore
import dev.ocapp.android.data.Settings
import dev.ocapp.android.data.synced
import dev.ocapp.core.OpenCodeGo
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Compactor
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.agent.Prompts
import dev.ocapp.core.agent.Titles
import dev.ocapp.core.model.nowMillis
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import io.ktor.client.statement.bodyAsText
import io.ktor.client.request.get
import dev.ocapp.core.createHttpClient
import dev.ocapp.core.data.androidChatRepository
import dev.ocapp.core.llm.OpenAiCompatibleClient
import dev.ocapp.core.tools.BraveSearchProvider
import dev.ocapp.core.tools.SearchProvider
import dev.ocapp.core.tools.TavilySearchProvider
import dev.ocapp.core.tools.TinyFishSearchProvider
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolRegistry
import dev.ocapp.core.tools.WebFetchTool
import dev.ocapp.core.tools.WebSearchTool
import dev.ocapp.core.tree.MessageTree
import dev.ocapp.core.tree.forkChat
import dev.ocapp.core.sync.createOcappSupabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

const val AUTH_SCHEME = "dev.ocapp"
const val AUTH_HOST = "auth"
/** Optional relay server that lets a web client reach this phone (RELAY_URL); empty turns the feature off. */
const val RELAY_BASE = BuildConfig.RELAY_URL

/** Manual dependency container, created once by [OcappApp]. */
class AppContainer(context: Context) {
    /** Background work never takes the app down: unexpected errors are logged, not thrown. */
    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("ocapp", "background error", e) }
    )
    val http = createHttpClient()
    val repo = androidChatRepository(context)
    val secure = SecureStore(context).also { it.put("vault_key", null) }   // leftover from the passphrase backup
    val settings = Settings(context)
    /** True while the app is on screen (set by MainActivity). */
    @Volatile var foreground = false

    /** Chat to open, e.g. from an "Answer ready" notification; the navigation consumes it. */
    val openChatRequest = MutableStateFlow<String?>(null)

    val runs = RunManager(
        appScope,
        onRunFinished = { chatId ->
            sync?.request()
            // Tell the user when an answer finishes while they're in another app.
            if (!foreground) appScope.launch {
                val chat = repo.chat(chatId) ?: return@launch
                val last = repo.messages(chatId).filter { it.role == dev.ocapp.core.model.Role.Assistant }.maxByOrNull { it.updatedAt }
                Notifications.finished(appContext, chatId, chat.title, ok = last?.status == dev.ocapp.core.model.MessageStatus.Complete)
            }
        },
        onRunStarted = { RunService.start(appContext) },
        onBackgroundDone = { sync?.request() },
    )
    private val appContext = context.applicationContext
    val network = NetworkMonitor(context)

    /** One fetch tool for the app so its page cache is shared across turns. */
    private val webFetch = WebFetchTool(http)
    /** Shared across chats and turns; see [dev.ocapp.core.tools.SearchCache]. */
    private val searchCache = dev.ocapp.core.tools.SearchCache()

    private val _hasGoKey = MutableStateFlow(secure.get(SecureStore.OPENCODE_GO) != null)
    val hasGoKey: StateFlow<Boolean> = _hasGoKey.asStateFlow()

    fun setGoKey(value: String?) {
        secure.put(SecureStore.OPENCODE_GO, value)
        _hasGoKey.value = secure.get(SecureStore.OPENCODE_GO) != null
        sync?.keysChanged()
        if (value == null) models.clear() else models.refresh(maxAgeMs = 0)
    }

    /** Your own instructions (Settings), used in every chat; synced with your keys. */
    private val _instructions = MutableStateFlow(secure.get(SecureStore.INSTRUCTIONS).orEmpty())
    val instructions: StateFlow<String> = _instructions

    fun setInstructions(value: String) {
        secure.put(SecureStore.INSTRUCTIONS, value.trim().ifBlank { null })
        _instructions.value = value.trim()
        sync?.keysChanged()
    }

    /** The Termux bridge on this phone; connects whenever a pairing token is saved. */
    val bridge = dev.ocapp.android.bridge.TermuxBridge(appScope, token = { secure.get(SecureStore.TERMUX_TOKEN) },
        launch = { dev.ocapp.android.bridge.TermuxLauncher.startBridge(appContext) }).also { b ->
        b.start()
        // Each time the bridge connects, hand it the website relay settings.
        appScope.launch { b.state.collect { if (it == dev.ocapp.core.tools.actions.BridgeState.Connected) configureRelay() } }
    }
    /** Opens and shares files the model hands over with share_file. */
    val fileHandler = dev.ocapp.android.bridge.AndroidFileHandler(appContext, bridge)
    /**
     * The website can use this phone: the bridge keeps an outgoing connection to the site's Worker
     * relay (signed with this account's key). Device-only setting, on by default.
     */
    private val localPrefs = context.getSharedPreferences("local", Context.MODE_PRIVATE)
    private val _webAccess = MutableStateFlow(localPrefs.getBoolean("web_access", true))
    val webAccess: StateFlow<Boolean> = _webAccess
    /** Last relay hand-over result, shown in Settings ("on", or why not). */
    val relayStatus = MutableStateFlow<String?>(null)

    fun setWebAccess(on: Boolean) {
        localPrefs.edit().putBoolean("web_access", on).apply()
        _webAccess.value = on
        appScope.launch { configureRelay() }
    }

    /** Gives the running bridge the relay address and key (or takes them away). */
    /** The network changed: reopen the bridge's website connection now (the old one may be dead). */
    fun refreshRelay() { appScope.launch { configureRelay() } }

    private suspend fun configureRelay() {
        if (RELAY_BASE.isEmpty() || !bridge.isConnected) return
        val args = if (_webAccess.value) {
            val token = sync?.accessToken() ?: run { relayStatus.value = "Sign in to let the website use this phone"; return }
            val key = runCatching {
                val r = http.get("$RELAY_BASE/relay/key") { headers.append("x-ocapp-token", token) }
                kotlinx.serialization.json.Json.parseToJsonElement(r.bodyAsText()).jsonObject["key"]?.jsonPrimitive?.content
            }.getOrNull() ?: run { relayStatus.value = "Couldn't get the website key; will retry on the next connection"; return }
            kotlinx.serialization.json.buildJsonObject {
                put("url", kotlinx.serialization.json.JsonPrimitive("${RELAY_BASE.replaceFirst("https://", "wss://")}/relay/phone"))
                put("key", kotlinx.serialization.json.JsonPrimitive(key))
            }
        } else kotlinx.serialization.json.buildJsonObject {}
        runCatching { bridge.call("set_relay", args, 10_000) }
            .onSuccess { relayStatus.value = if (_webAccess.value) "on" else "off" }
            .onFailure { relayStatus.value = "The bridge needs updating for website access (${it.message})" }
    }

    private val _bridgePaired = MutableStateFlow(secure.get(SecureStore.TERMUX_TOKEN) != null)
    val bridgePaired: StateFlow<Boolean> = _bridgePaired

    fun setBridgeToken(value: String?) {
        secure.put(SecureStore.TERMUX_TOKEN, value)
        _bridgePaired.value = secure.get(SecureStore.TERMUX_TOKEN) != null
        if (_bridgePaired.value) { bridge.start(); dev.ocapp.android.bridge.BridgeService.start(appContext) }
        else { bridge.stop(); dev.ocapp.android.bridge.BridgeService.stop(appContext) }
    }

    /** Hides every key the app holds from command output before the model or the database sees it. */
    private val redactor = dev.ocapp.core.tools.actions.Redactor {
        (listOf(SecureStore.OPENCODE_GO, SecureStore.TERMUX_TOKEN) + Settings.SEARCH_PROVIDERS.map { SecureStore.searchKey(it.first) })
            .mapNotNull { secure.get(it) }
    }

    fun setSearchKey(provider: String, value: String?) {
        secure.put(SecureStore.searchKey(provider), value)
        sync?.keysChanged()
    }

    init {
        // Settings follow you to other devices: stored with the keys, synced last-write-wins.
        settings.onChanged = { s ->
            secure.put(dev.ocapp.core.sync.KeySync.SETTINGS, s.synced().encode())
            sync?.keysChanged()
        }
        if (secure.get(dev.ocapp.core.sync.KeySync.SETTINGS) == null)
            secure.put(dev.ocapp.core.sync.KeySync.SETTINGS, settings.state.value.synced().encode())
    }

    /** Null when the build has no Supabase settings (SUPABASE_URL / SUPABASE_ANON_KEY). */
    val sync: SyncManager? = BuildConfig.SUPABASE_URL.takeIf { it.isNotBlank() && BuildConfig.SUPABASE_ANON_KEY.isNotBlank() }?.let { url ->
        SyncManager(appScope, createOcappSupabase(url, BuildConfig.SUPABASE_ANON_KEY) {
            // Email confirmation / reset links redirect to dev.ocapp://auth, which opens this app.
            scheme = AUTH_SCHEME
            host = AUTH_HOST
        }, repo, secure,
            onKeysRestored = {
                dev.ocapp.core.sync.SyncedSettings.decode(secure.get(dev.ocapp.core.sync.KeySync.SETTINGS))?.let(settings::applySynced)
                _hasGoKey.value = secure.get(SecureStore.OPENCODE_GO) != null
                _instructions.value = secure.get(SecureStore.INSTRUCTIONS).orEmpty()
                models.refresh(maxAgeMs = 0)
            })
    }

    /** Memory photos in Supabase Storage (your folder only); null without an account backend. */
    val photos: dev.ocapp.core.memory.PhotoStore? = sync?.let { s ->
        dev.ocapp.core.memory.SupabasePhotoStore(http, BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY,
            token = { s.account.accessToken() }, userId = { s.account.userId() })
    }

    fun llm(): OpenAiCompatibleClient? = secure.get(SecureStore.OPENCODE_GO)?.let { key ->
        OpenAiCompatibleClient(http, key, OpenCodeGo.CHAT_URLS, OpenCodeGo.MODELS_URL, OpenCodeGo.USAGE_URL)
    }

    /** All OpenCode Go models, kept fresh; see [ModelCatalog]. */
    val models = dev.ocapp.android.data.ModelCatalog(context, appScope) { llm() }

    fun searchProvider(): SearchProvider? {
        val name = settings.state.value.searchProvider
        val key = secure.get(SecureStore.searchKey(name)) ?: return null
        return when (name) {
            "tavily" -> TavilySearchProvider(http, key)
            "brave" -> BraveSearchProvider(http, key)
            else -> TinyFishSearchProvider(http, key)
        }
    }

    /** Copy the path up to [messageId] into a new chat. Works without a key. */
    suspend fun fork(messageId: String): String {
        val m = requireNotNull(repo.message(messageId))
        val chat = requireNotNull(repo.chat(m.chatId))
        val fork = forkChat(chat, MessageTree(repo.messages(m.chatId)), messageId)
        repo.upsertChat(fork.chat)
        fork.messages.forEach { repo.upsertMessage(it) }
        return fork.chat.id
    }

    /** Last helper-model failure (e.g. Muse needs the training opt-in), shown in Settings; null when fine. */
    val helperError = MutableStateFlow<String?>(null)

    /**
     * After the first answer in a chat, ask the helper model for a short title. Only replaces the
     * automatic first-line title, never one the user typed. Failures keep the first-line title.
     */
    fun autoTitle(chatId: String) = appScope.launch {
        val helper = settings.state.value.helperModel ?: return@launch
        val llm = llm() ?: return@launch
        val chat = repo.chat(chatId) ?: return@launch
        val path = MessageTree(repo.messages(chatId)).let { it.pathTo(chat.activeLeafId?.takeIf { id -> it[id] != null } ?: it.newestLeaf()?.id) }
        if (path.size != 2) return@launch
        val (question, answer) = path
        if (answer.status != dev.ocapp.core.model.MessageStatus.Complete) return@launch
        if (chat.title != Conversation.titleFrom(question.text)) return@launch
        runCatching { Titles.generate(llm, helper, chatId, question.text, answer.text, effort = helperEffort(helper)) }
            .onSuccess { title ->
                helperError.value = null
                val now = repo.chat(chatId) ?: return@onSuccess
                // Still the automatic title? (The user may have renamed it meanwhile.)
                if (title != null && now.title == chat.title) repo.upsertChat(now.copy(title = title, updatedAt = nowMillis()))
            }
            .onFailure { helperError.value = it.message ?: "Helper model failed" }
    }

    /** Memory catching up on chats it hasn't learned from, after each sync (new answers are handled inside the run). */
    val memory = dev.ocapp.core.memory.MemoryKeeper(
        appScope, repo, repo, llm = { llm() }, model = { settings.state.value.defaultModel ?: settings.state.value.helperModel },
        effort = { memoryEffort(it) }, enabled = { settings.state.value.memory },
        instructions = { _instructions.value.ifBlank { null } },
    ).also { keeper ->
        sync?.onSynced = {
            keeper.catchUp()
            // Scheduled tasks run on the server: say when one finished, and keep checking while any are active.
            appScope.launch { TaskNotifier.check(appContext, repo) }
        }
        if (sync == null) keeper.catchUp()
    }

    /** Helper jobs (titles, summaries) think as little as the model allows. */
    private fun helperEffort(model: String): String =
        dev.ocapp.core.agent.DeepResearchSetup.efforts(models.state.value.info)(model, dev.ocapp.core.agent.DeepResearchSetup.USE_HELPER) ?: "minimal"

    /** Memory catch-up keeps its light thinking level. */
    private fun memoryEffort(model: String): String =
        dev.ocapp.core.agent.DeepResearchSetup.efforts(models.state.value.info)(model, dev.ocapp.core.agent.DeepResearchSetup.USE_CHECK) ?: "minimal"

    /** Built per action from the current keys, so changes in Settings apply right away. */
    fun conversation(): Conversation {
        val llm = requireNotNull(llm()) { "Add your OpenCode Go key in Settings first." }
        val tools = buildList<Tool> {
            searchProvider()?.let { add(WebSearchTool(it, searchCache, prefetch = webFetch::prefetch)) }
            add(webFetch)
        }
        // Summaries near the context limit are written by the helper model (or the chat's own model if it's off).
        val compactor = Compactor(
            summarize = { msgs ->
                val model = settings.state.value.helperModel ?: msgs.lastOrNull { it.modelId != null }?.modelId ?: return@Compactor null
                Compactor.summarizeWith(llm, model, msgs.first().chatId, msgs, effort = helperEffort(model))
            },
            contextWindow = { model -> models.state.value.info[model]?.contextWindow },
        )
        val deep = dev.ocapp.core.agent.DeepResearchSetup(
            workerModels = { dev.ocapp.core.agent.DeepResearchSetup.pool(settings.state.value.workerModels, models.state.value.info) },
            today = { LocalDate.now().toString() },
            effortFor = dev.ocapp.core.agent.DeepResearchSetup.efforts(models.state.value.info),
        )
        return Conversation(repo, AgentRunner(llm, ToolRegistry(tools), network = network), compactor, deep = deep,
            sentAt = { dev.ocapp.core.time.sentAtNow() },
            memory = repo.takeIf { settings.state.value.memory }, memoryCurated = true,
            tagCheckModel = { settings.state.value.helperModel }, memoryModel = { settings.state.value.helperModel },
            instructions = { _instructions.value.ifBlank { null } },
            utcOffsetMinutes = { java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000 },
            photos = photos, seesImages = { m -> models.state.value.info[m]?.seesImages == true },
            // Paired = the phone tools are offered (even while the script is down, so the tool list and cache stay stable).
            actions = { if (_bridgePaired.value) dev.ocapp.core.tools.actions.ActionTools.all(bridge, redactor) else emptyList() }) { Prompts.orchestrator() }
    }
}
