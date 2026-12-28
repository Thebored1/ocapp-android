package dev.ocapp.android.data

import android.content.Context
import dev.ocapp.core.OcappJson
import dev.ocapp.core.llm.ModelInfo
import dev.ocapp.core.llm.OpenAiCompatibleClient
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ModelCatalogState(
    /** Every chat model OpenCode Go currently offers, in the order it lists them. */
    val models: List<String> = emptyList(),
    /** Price, free, trains-on-data… per model id (missing for lists cached before this existed). */
    val info: Map<String, ModelInfo> = emptyMap(),
    /** Models that appeared in the latest refresh but weren't there before. */
    val newModels: Set<String> = emptySet(),
    val updatedAt: Long? = null,
    val refreshing: Boolean = false,
    val error: String? = null,
)

/**
 * The live model list, cached on the phone so it shows offline. Refreshed on app start,
 * when the app comes to the front, when the network returns, when the key changes and
 * whenever Settings or the chat model menu opens.
 */
class ModelCatalog(
    context: Context,
    private val scope: CoroutineScope,
    private val client: () -> OpenAiCompatibleClient?,
) {
    private val prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        ModelCatalogState(
            models = loadInfo()?.filter { it.isChat }?.map { it.id }
                ?: prefs.getString("ids", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty(),
            info = loadInfo()?.associateBy { it.id }.orEmpty(),
            newModels = prefs.getStringSet("new_ids", emptySet()).orEmpty().toSet(),
            updatedAt = prefs.getLong("updated_at", 0L).takeIf { it > 0 },
        )
    )
    val state: StateFlow<ModelCatalogState> = _state.asStateFlow()

    /** Fetch unless the list is younger than [maxAgeMs]; 0 always fetches. */
    fun refresh(maxAgeMs: Long = STALE_MS) {
        val s = _state.value
        if (s.refreshing) return
        val age = s.updatedAt?.let { System.currentTimeMillis() - it }
        if (maxAgeMs > 0 && age != null && age < maxAgeMs && s.error == null) return
        val llm = client() ?: run { _state.update { it.copy(error = null) }; return }
        _state.update { it.copy(refreshing = true) }
        scope.launch {
            runCatching { llm.listModelInfo() }
                .onSuccess { fresh -> save(fresh.distinctBy { it.id }) }
                .onFailure { e -> _state.update { it.copy(refreshing = false, error = e.message ?: "Couldn't load models") } }
        }
    }

    /** Key removed or replaced: the old list may not apply. */
    fun clear() {
        prefs.edit().clear().apply()
        _state.value = ModelCatalogState()
    }

    private fun save(all: List<ModelInfo>) {
        val fresh = all.filter { it.isChat }.map { it.id }
        val old = _state.value.models
        // First fetch marks nothing as new; later ones flag what OpenCode Go added.
        val added = if (old.isEmpty()) emptySet() else fresh.toSet() - old.toSet()
        val newModels = (_state.value.newModels intersect fresh.toSet()) + added
        val now = System.currentTimeMillis()
        prefs.edit()
            .putString("ids", fresh.joinToString("\n"))
            .putString("info", OcappJson.encodeToString(ListSerializer(ModelInfo.serializer()), all))
            .putStringSet("new_ids", newModels)
            .putLong("updated_at", now)
            .apply()
        _state.value = ModelCatalogState(fresh, all.associateBy { it.id }, newModels, now, refreshing = false, error = null)
    }

    private fun loadInfo(): List<ModelInfo>? = prefs.getString("info", null)?.let {
        runCatching { OcappJson.decodeFromString(ListSerializer(ModelInfo.serializer()), it) }.getOrNull()
    }

    /** The user has seen the list in Settings; stop flagging models as new. */
    fun markSeen() {
        if (_state.value.newModels.isEmpty()) return
        prefs.edit().putStringSet("new_ids", emptySet()).apply()
        _state.update { it.copy(newModels = emptySet()) }
    }

    companion object {
        const val STALE_MS = 10 * 60 * 1000L
    }
}

/**
 * Models offered in the chat menu: the ones ticked in Settings that OpenCode Go still lists.
 * Nothing ticked yet means all of them. The default model is always included.
 */
fun chatModels(catalog: List<String>, settings: AppSettings): List<String> {
    val shown = settings.shownModels
    val base = if (shown == null) catalog else catalog.filter { it in shown }
    val withDefault = settings.defaultModel?.takeIf { it !in base }?.let { listOf(it) + base } ?: base
    return withDefault
}
