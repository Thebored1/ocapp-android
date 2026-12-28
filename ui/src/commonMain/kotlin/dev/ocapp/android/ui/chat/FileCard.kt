package dev.ocapp.android.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.core.tools.actions.SharedFile
import kotlinx.coroutines.launch

/**
 * Opens what the model shared. The app fetches the file over the bridge and hands it to Android
 * (open with / share); the website fetches it over the relay and downloads it.
 */
interface FileHandler {
    /** Label for the main action: "Open" on the phone, "Download" on the web. */
    val primaryLabel: String
    val canShare: Boolean
    suspend fun open(file: SharedFile, onProgress: (Float) -> Unit)
    suspend fun share(file: SharedFile, onProgress: (Float) -> Unit) = open(file, onProgress)
}

val LocalFileHandler = staticCompositionLocalOf<FileHandler?> { null }

/** One shared file under the answer: type, name, size, and Open/Download (+ Share on the phone). */
@Composable
fun FileCard(file: SharedFile) {
    val c = Oc.colors
    val handler = LocalFileHandler.current
    val scope = rememberCoroutineScope()
    var progress by remember(file.path) { mutableStateOf<Float?>(null) }
    var error by remember(file.path) { mutableStateOf<String?>(null) }
    fun run(block: suspend (FileHandler) -> Unit) {
        val h = handler ?: return
        if (progress != null) return
        scope.launch {
            error = null; progress = 0f
            try { block(h) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
                error = e.message ?: "Couldn't get the file"
            } finally { progress = null }
        }
    }
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.surface)
                .clickable(enabled = handler != null) { run { h -> h.open(file) { progress = it } } }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(4.dp)).background(c.accentSoft), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Description, null, Modifier.size(18.dp), tint = c.accentInk)
            }
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.bodyMedium, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val p = progress
                Text(
                    when {
                        p != null -> "Getting it from the phone… ${(p * 100).toInt()}%"
                        else -> listOf(kind(file), size(file.size)).joinToString(" · ")
                    },
                    style = OcType.monoSmall, color = c.faint, maxLines = 1,
                )
            }
            if (handler != null) {
                if (handler.canShare) Box(Modifier.size(32.dp).clip(RoundedCornerShape(4.dp))
                    .clickable { run { h -> h.share(file) { progress = it } } }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Share, "Share", Modifier.size(17.dp), tint = c.muted)
                }
                Box(Modifier.size(32.dp).clip(RoundedCornerShape(4.dp))
                    .clickable { run { h -> h.open(file) { progress = it } } }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.FileDownload, handler.primaryLabel, Modifier.size(18.dp), tint = c.muted)
                }
            }
        }
        error?.let { Text(it, style = OcType.monoSmall, color = c.danger, modifier = Modifier.padding(top = 4.dp)) }
    }
}

private fun kind(f: SharedFile): String = f.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 }?.uppercase()
    ?: f.mime.substringAfter('/').uppercase()

private fun size(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${(b + 512) / 1024} KB"
    else -> "${(b * 10 / (1024 * 1024)) / 10.0} MB"
}
