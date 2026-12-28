package dev.ocapp.android.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.ocapp.android.AppContainer
import dev.ocapp.android.ui.memory.MemoryScreen
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.profile
import dev.ocapp.core.model.nowMillis
import kotlinx.coroutines.launch

/** One memory entry ("new" = a new topic), read and edited with [MemoryScreen]. */
@Composable
fun MemoryRoute(container: AppContainer, id: String, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val isNew = id == "new"
    var memory by remember(id) { mutableStateOf<Memory?>(if (isNew) Memory(title = "") else null) }
    LaunchedEffect(id) {
        if (!isNew) memory = if (id == Memory.PROFILE_ID) container.repo.profile() else container.repo.memory(id)
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    // "Add photo": pick one, shrink it like chat photos, store it in your private folder, add its reference.
    var addedPhoto by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        val done = addedPhoto ?: return@rememberLauncherForActivityResult
        val store = container.photos ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val img = dev.ocapp.android.data.AttachmentReader(context).read(uri) as dev.ocapp.core.model.Part.Image
                val id = dev.ocapp.core.model.newId()
                store.put(id, img.data)
                done(dev.ocapp.core.memory.Photos.ref(id, img.name.substringBeforeLast('.')))
            }.onFailure { e -> android.widget.Toast.makeText(context, e.message ?: "Couldn't add the photo", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val m = memory ?: return
    MemoryScreen(
        m, isNew,
        onSave = { saved -> scope.launch { container.repo.upsertMemory(saved); memory = saved; if (isNew) back() } },
        onDelete = {
            scope.launch {
                val now = nowMillis()
                container.repo.upsertMemory(if (m.isProfile) m.copy(body = "", updatedAt = now) else m.copy(deletedAt = now, updatedAt = now))
                back()
            }
        },
        onBack = back,
        loadPhoto = container.photos?.let { store -> { id: String -> store.get(id) } },
        onAddPhoto = container.photos?.let { { onAdded: (String) -> Unit ->
            addedPhoto = onAdded
            pick.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
        } },
    )
}
