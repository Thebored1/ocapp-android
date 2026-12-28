package dev.ocapp.android.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val defaultModel: String? = null,
    val searchProvider: String = "tinyfish",
    /** Models to offer in the chat menu; null = every model OpenCode Go lists. */
    val shownModels: Set<String>? = null,
    /** "system", "light" or "dark". */
    val theme: String = "system",
    /** Model for chores like chat titles; null = off (titles stay the first line of the question). */
    val helperModel: String? = DEFAULT_HELPER,
    /** The pool sub-agents are picked from; null = free models that call tools and don't train on data. */
    val workerModels: Set<String>? = null,
    /** Memory across chats (profile + topics). */
    val memory: Boolean = true,
)

const val DEFAULT_HELPER = "hy4-flash"

/** Helpers we used to default to and no longer use; a saved one is moved to [DEFAULT_HELPER]. */
private val RETIRED_HELPERS = setOf("muse-spark-1.3-contributor")

/** Non-secret preferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load().let { s ->
        // Once: the default chat model moves from DeepSeek V4.1 Flash to hy4-flash (it syncs from here).
        if (!prefs.getBoolean("default_hy4", false)) {
            prefs.edit().putBoolean("default_hy4", true).apply()
            if (s.defaultModel == "deepseek-v4.1-flash") s.copy(defaultModel = "hy4-flash").also { write(it); pendingSync = true } else s
        } else s
    })
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    private var pendingSync = false

    private fun load() = AppSettings(
        defaultModel = prefs.getString("default_model", null),
        searchProvider = prefs.getString("search_provider", null) ?: "tinyfish",
        shownModels = prefs.getStringSet("shown_models", null)?.toSet(),
        workerModels = prefs.getStringSet("worker_models", null)?.toSet(),
        theme = prefs.getString("theme", null) ?: "system",
        memory = prefs.getBoolean("memory", true),
        helperModel = prefs.getString("helper_model", null).let {
            when (it) {
                null, in RETIRED_HELPERS -> DEFAULT_HELPER
                "off" -> null
                else -> it
            }
        },
    )

    /** Called after a change made on this phone (so it can be synced). */
    var onChanged: (AppSettings) -> Unit = {}
        set(value) { field = value; if (pendingSync) { pendingSync = false; write(_state.value); value(_state.value) } }

    fun update(f: (AppSettings) -> AppSettings) {
        val s = f(_state.value)
        if (s == _state.value) return
        write(s)
        onChanged(s)
    }

    /** A newer version from another device. */
    fun applySynced(s: dev.ocapp.core.sync.SyncedSettings) = write(
        AppSettings(s.defaultModel, s.searchProvider, s.shownModels, s.theme, s.helperModel, s.workerModels, s.memory)
    )

    private fun write(s: AppSettings) {
        prefs.edit()
            .putString("default_model", s.defaultModel)
            .putString("search_provider", s.searchProvider)
            .putString("theme", s.theme)
            .putBoolean("memory", s.memory)
            .putString("helper_model", s.helperModel ?: "off")
            .apply { if (s.shownModels == null) remove("shown_models") else putStringSet("shown_models", s.shownModels) }
            .apply { if (s.workerModels == null) remove("worker_models") else putStringSet("worker_models", s.workerModels) }
            .apply()
        _state.value = s
    }

    companion object {
        val THEMES = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
        val SEARCH_PROVIDERS = listOf("tinyfish" to "TinyFish", "tavily" to "Tavily", "brave" to "Brave")
    }
}

fun AppSettings.synced() = dev.ocapp.core.sync.SyncedSettings(defaultModel, searchProvider, shownModels, theme, helperModel, workerModels, memory)
