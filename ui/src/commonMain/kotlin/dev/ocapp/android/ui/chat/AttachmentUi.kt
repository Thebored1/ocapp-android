package dev.ocapp.android.ui.chat

import dev.ocapp.android.ui.fixed
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType
import dev.ocapp.core.model.Part

/** A photo or file waiting in the input box: still reading ([part] null), ready, or failed ([error]). */
data class PendingAttachment(val id: String, val name: String, val part: Part? = null, val error: String? = null)

/** A sent question's photos and files, ready to remove or add to in the edit dialog. */
fun editAttachmentsOf(parts: List<Part>): List<PendingAttachment> = parts.mapNotNull { p ->
    when (p) {
        is Part.Image -> PendingAttachment(dev.ocapp.core.model.newId(), p.name.ifBlank { "photo" }, p)
        is Part.File -> PendingAttachment(dev.ocapp.core.model.newId(), p.name, p)
        else -> null
    }
}

/**
 * Decoded off the main thread (decoding a photo while it scrolls into view stalled the scroll) and
 * kept in a small cache, so a photo scrolled back into view shows at once. Its box has a fixed
 * size, so nothing moves when the picture arrives.
 */
@Composable
fun rememberThumbnail(data: String, maxSide: Int = 480): ImageBitmap? {
    val key = remember(data, maxSide) { "$maxSide:${data.length}:${data.hashCode()}" }
    // Previews and screenshot tests render one frame: decode right away there.
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return remember(key) {
        ThumbCache.get(key) ?: runCatching { decodeThumbnail(kotlin.io.encoding.Base64.Default.decode(data), maxSide) }.getOrNull()
    }
    return androidx.compose.runtime.produceState(ThumbCache.get(key), key) {
        if (value == null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { decodeThumbnail(kotlin.io.encoding.Base64.Default.decode(data), maxSide) }.getOrNull()
        }?.also { ThumbCache.put(key, it) }
    }.value
}

private object ThumbCache {
    private const val MAX = 48
    private val map = LinkedHashMap<String, ImageBitmap>()
    fun get(key: String): ImageBitmap? = dev.ocapp.android.locked(map) { map.remove(key)?.also { map[key] = it } }
    fun put(key: String, img: ImageBitmap) = dev.ocapp.android.locked(map) {
        map.remove(key); map[key] = img
        while (map.size > MAX) map.remove(map.keys.first())
    }
}

/** JPEG/PNG bytes → bitmap no larger than about [maxSide] (platform decoders). */
expect fun decodeThumbnail(bytes: ByteArray, maxSide: Int): ImageBitmap?

@Composable
private fun Thumb(img: Part.Image, size: Dp, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = Oc.colors
    val bmp = rememberThumbnail(img.data)
    Box(modifier.size(size).clip(RoundedCornerShape(6.dp)).background(c.sunken)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        bmp?.let { Image(it, img.name, Modifier.size(size), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun FileChip(name: String, detail: String, modifier: Modifier = Modifier, error: Boolean = false, onClick: (() -> Unit)? = null) {
    val c = Oc.colors
    Row(
        modifier.clip(RoundedCornerShape(6.dp)).background(if (error) c.danger.copy(alpha = 0.15f) else c.sunken)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(6.dp)).background(if (error) c.accentSoft else c.sunken), contentAlignment = Alignment.Center) {
            Icon(if (error) Icons.Outlined.ErrorOutline else Icons.AutoMirrored.Outlined.InsertDriveFile, null, Modifier.size(16.dp),
                tint = if (error) c.danger else c.muted)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.widthIn(max = 170.dp)) {
            Text(name, style = MaterialTheme.typography.bodySmall, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = OcType.monoSmall, color = if (error) c.danger else c.faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun fileDetail(f: Part.File): String {
    val size = when {
        f.size >= 1_000_000 -> "${(f.size / 1e6).fixed(1)} MB"
        f.size >= 1_000 -> "${f.size / 1000} KB"
        f.size > 0 -> "${f.size} B"
        else -> ""
    }
    return listOf(f.kind, size, if (f.truncated) "cut to fit" else "").filter { it.isNotBlank() }.joinToString(" · ")
}

/** Row of pending attachments above the text in the input box, each removable. */
@Composable
fun AttachmentTray(items: List<PendingAttachment>, onRemove: (String) -> Unit) {
    if (items.isEmpty()) return
    val c = Oc.colors
    var preview by remember { mutableStateOf<Part?>(null) }
    preview?.let { AttachmentPreview(it) { preview = null } }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { a ->
            Box {
                Box(Modifier.padding(top = 7.dp, end = 7.dp)) { when (val p = a.part) {
                    is Part.Image -> Thumb(p, 58.dp) { preview = p }
                    is Part.File -> FileChip(p.name, fileDetail(p)) { preview = p }
                    else -> if (a.error != null) FileChip(a.name, a.error, error = true)
                    else Row(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(c.sunken)
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PixelLoader(12.dp, c.muted)
                        Spacer(Modifier.width(8.dp))
                        Text(a.name, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
                    }
                } }
                Box(
                    Modifier.align(Alignment.TopEnd).size(20.dp).clip(CircleShape).background(c.ink.copy(alpha = 0.75f))
                        .clickable { onRemove(a.id) },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Close, "Remove ${a.name}", Modifier.size(12.dp), tint = c.paper) }
            }
        }
    }
}

/** Photos and files shown above the text in a sent question. */
@Composable
fun MessageAttachments(parts: List<Part>) {
    val images = parts.filterIsInstance<Part.Image>()
    val files = parts.filterIsInstance<Part.File>()
    if (images.isEmpty() && files.isEmpty()) return
    var preview by remember { mutableStateOf<Part?>(null) }
    preview?.let { AttachmentPreview(it) { preview = null } }
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        images.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { img -> Thumb(img, if (images.size == 1) 200.dp else 96.dp) { preview = img } }
            }
        }
        files.forEach { f -> FileChip(f.name, fileDetail(f)) { preview = f } }
    }
}

/**
 * Full-screen look at an attachment: photos fit to the screen, Markdown rendered, code and
 * plain text in mono, PDFs and Word documents as the text the model receives. Text can be selected.
 */
@Composable
fun AttachmentPreview(part: Part, onDismiss: () -> Unit) {
    val c = Oc.colors
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(Modifier.fillMaxSize().background(c.paper)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val (title, detail) = when (part) {
                        is Part.Image -> part.name to "photo"
                        is Part.File -> part.name to fileDetail(part).ifBlank { part.mime }
                        else -> "" to ""
                    }
                    Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (detail.isNotBlank()) Text(detail, style = OcType.monoSmall, color = c.faint, maxLines = 1)
                }
                dev.ocapp.android.ui.theme.IconTile(Icons.Default.Close, "Close", onDismiss, size = 44.dp)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (part) {
                    is Part.Image -> {
                        val bmp = rememberThumbnail(part.data, maxSide = 2400)
                        bmp?.let { Image(it, part.name, Modifier.fillMaxSize().padding(12.dp), contentScale = ContentScale.Fit) }
                    }
                    is Part.File -> {
                        // Drawn lazily, a block at a time: a 400 KB file would freeze the screen if laid out at once.
                        val n = part.name.lowercase()
                        val md = n.endsWith(".md") || n.endsWith(".markdown") || part.mime.contains("markdown")
                        val prose = part.kind.startsWith("pdf") || part.kind.startsWith("docx") || part.kind.contains("selected") ||
                            n.endsWith(".pdf") || n.endsWith(".docx")
                        val blocks = remember(part.text, md) { if (md) splitBlocks(part.text) else textChunks(part.text) }
                        ChatSelectable {
                            androidx.compose.foundation.lazy.LazyColumn(
                                Modifier.fillMaxSize(),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 24.dp),
                            ) {
                                items(blocks.size) { i ->
                                    when {
                                        md -> ChatMarkdown(blocks[i])
                                        prose -> Text(blocks[i], style = MaterialTheme.typography.bodyLarge, color = c.ink)
                                        else -> Text(blocks[i], style = OcType.mono, color = c.ink)
                                    }
                                }
                                if (part.truncated) item {
                                    Text("[Cut here: the app keeps up to this much of a file.]",
                                        style = MaterialTheme.typography.bodySmall, color = c.faint, modifier = Modifier.padding(top = 12.dp))
                                }
                            }
                        }
                    }
                    else -> {}
                }
            }
        }
    }
}

/** Text selected in the chat, sent with the next message like an attached file. */
fun excerptAttachment(text: String): PendingAttachment {
    val oneLine = text.trim().replace(Regex("\\s+"), " ")
    val name = "Excerpt: " + (if (oneLine.length > 32) oneLine.take(32).trimEnd() + "…" else oneLine)
    return PendingAttachment(
        id = dev.ocapp.core.model.newId(), name = name,
        part = Part.File(name = name, mime = "text/plain", text = text.trim(), size = text.length.toLong(), kind = "selected from this chat"),
    )
}

/** Plain text in ~2,000-character pieces cut at line ends, for lazy display. */
private fun textChunks(text: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        var end = (start + 2_000).coerceAtMost(text.length)
        if (end < text.length) text.lastIndexOf('\n', end).takeIf { it > start }?.let { end = it + 1 }
        out += text.substring(start, end).trimEnd('\n')
        start = end
    }
    return out
}


/** Shown over the chat while files are dragged onto it. */
@Composable
fun DropOverlay() {
    val c = dev.ocapp.android.ui.theme.Oc.colors
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.fillMaxSize().background(c.paper.copy(alpha = 0.88f)),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            androidx.compose.material3.Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, null,
                androidx.compose.ui.Modifier.size(28.dp), tint = c.accent)
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
            androidx.compose.material3.Text("Drop to attach", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = c.ink)
            androidx.compose.material3.Text("Photos, PDFs, Word and text files", style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}
