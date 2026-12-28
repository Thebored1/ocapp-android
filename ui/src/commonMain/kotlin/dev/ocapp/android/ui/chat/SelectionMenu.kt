package dev.ocapp.android.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import dev.ocapp.android.ui.theme.Oc
import dev.ocapp.android.ui.theme.OcType

/** Plain text of a clipboard entry (platform clipboards differ). */
expect suspend fun ClipEntry.readText(): String?

/** A drag over chat text was released at [at] (root position); the website shows its bar. */
internal expect fun selectionEnded(at: Offset)
/** A new press on chat text: the website's bar goes away. */
internal expect fun selectionPressed()

/** The website draws Compose's selection menu as ocapp's bar and handles Ctrl+C; the phone does nothing extra. */
@Composable
internal expect fun PlatformSelectionMenu(onAdd: ((String) -> Unit)?, modifier: Modifier, content: @Composable () -> Unit)

/**
 * Adds "Add to context" to the platform's own text menu where it has one (the website's right-click
 * menu); on Android the toolbar above does it, so this changes nothing there.
 */
internal expect fun Modifier.addToContextMenuItem(clipboard: CapturingClipboard): Modifier

/**
 * Selecting text in the chat (answers and your own questions) shows Copy and Add to context.
 * Add to context puts the selection in the input box as an attachment for the next message.
 *
 * How: text selection copies through [LocalClipboard] and asks [LocalTextToolbar] to show its menu.
 * This replaces the toolbar with our own two buttons, and "Add to context" runs the normal copy with
 * the clipboard told to hand the text to us instead of storing it.
 */
@Composable
fun ChatSelection(onAddToContext: ((String) -> Unit)?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (onAddToContext == null) { Box(modifier) { content() }; return }
    val real = LocalClipboard.current
    val clipboard = remember(real) { CapturingClipboard(real) }
    clipboard.onCaptured = onAddToContext
    val toolbar = remember { ChatTextToolbar() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    // Bumped when the bar is dismissed outside; every selectable clears its selection.
    var clearTick by remember { mutableStateOf(0) }
    CompositionLocalProvider(
        LocalClipboard provides clipboard,
        LocalTextToolbar provides toolbar,
        LocalSelectionCapture provides clipboard,
        LocalSelectionClearTick provides clearTick,
    ) {
        // The caller's modifier (size, weight in a column) goes on the outermost layer.
        PlatformSelectionMenu(onAdd = onAddToContext, modifier = modifier) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }.tapOutsideSelection {
            // A plain tap in the chat while text is selected ends the selection. Dragging a
            // selection handle never lands here: the handles live in their own popup windows.
            if (toolbar.menu != null) { toolbar.hide(); clearTick++ }
        }) {
            content()
            toolbar.menu?.let { (rect, copy) ->
                SelectionBar(
                    at = rect.translate(-origin),
                    onCopy = { toolbar.hide(); copy() },
                    onAdd = { toolbar.hide(); clipboard.captureNext = true; copy() },
                    onDismiss = { toolbar.hide(); clearTick++ },
                )
            }
        }
        }
    }
}

internal val LocalSelectionCapture = androidx.compose.runtime.staticCompositionLocalOf<CapturingClipboard?> { null }
internal val LocalSelectionClearTick = androidx.compose.runtime.staticCompositionLocalOf { 0 }

/** Selectable chat text; inside [ChatSelection] it also offers "Add to context". */
@Composable
fun ChatSelectable(content: @Composable () -> Unit) {
    val capture = LocalSelectionCapture.current
    val clearTick = LocalSelectionClearTick.current
    // Compose's controlled selection API is internal, so recreate the selection container when the
    // bar is dismissed; the old selection (and its highlight) goes with it.
    androidx.compose.runtime.key(clearTick) {
        // On the website, a drag that ends here may have selected text: it shows ocapp's bar ([selectionEnded]).
        var root by remember { mutableStateOf(Offset.Zero) }
        androidx.compose.foundation.text.selection.SelectionContainer(
            Modifier.onGloballyPositioned { root = it.positionInRoot() }.pointerInput(Unit) {
                awaitPointerEventScope {
                    var down: Offset? = null
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val p = e.changes.firstOrNull()?.position ?: continue
                        if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press) { down = p; selectionPressed() }
                        if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Release) {
                            // Only a drag (not a click) can have selected something.
                            if (down != null && (p - down!!).getDistance() > 6f) selectionEnded(root + p)
                            down = null
                        }
                    }
                }
            }.then(if (capture != null) Modifier.addToContextMenuItem(capture) else Modifier),
        ) { content() }
    }
}

/** The bar for the website's menu: drawn just above [at] (window coordinates). */
@Composable
internal fun SelectionBarAt(at: Rect, onCopy: (() -> Unit)?, onAdd: (() -> Unit)?, onDismiss: () -> Unit) =
    SelectionBar(at, onCopy = { onCopy?.invoke() }, onAdd = { onAdd?.invoke() }, onDismiss = onDismiss, showAdd = onAdd != null)

/** Copy / Add to context, just above the selection. */
@Composable
private fun SelectionBar(at: Rect, onCopy: () -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit, showAdd: Boolean = true) {
    val c = Oc.colors
    val lift = with(LocalDensity.current) { 52.dp.roundToPx() }
    Popup(
        offset = IntOffset(at.left.toInt().coerceAtLeast(0), (at.top.toInt() - lift).coerceAtLeast(0)),
        onDismissRequest = onDismiss,
        // Not focusable and not closed by outside touches: those include grabbing a selection
        // handle, which used to close the bar and drop the selection. Taps elsewhere are caught
        // by [tapOutsideSelection]; Back still closes it.
        properties = PopupProperties(focusable = false, dismissOnClickOutside = false, dismissOnBackPress = true),
    ) {
        Row(Modifier.clip(MaterialTheme.shapes.small).background(c.sunken), verticalAlignment = Alignment.CenterVertically) {
            Text("Copy", style = OcType.label, color = c.ink,
                modifier = Modifier.clickable(onClick = onCopy).padding(horizontal = 14.dp, vertical = 12.dp))
            if (showAdd) Text("Add to context", style = OcType.label, color = c.accentInk,
                modifier = Modifier.clickable(onClick = onAdd).padding(horizontal = 14.dp, vertical = 12.dp))
        }
    }
}

/**
 * Calls [onTap] for a quick tap (no drag, no long press) anywhere in this area, without taking
 * the touch from what's underneath (links, buttons and the text itself still get it).
 */
private fun Modifier.tapOutsideSelection(onTap: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val up = waitForUpOrCancellation(pass = PointerEventPass.Initial) ?: return@awaitEachGesture
        val quick = up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
        val still = (up.position - down.position).getDistance() < viewConfiguration.touchSlop
        if (quick && still) onTap()
    }
}

private class ChatTextToolbar : TextToolbar {
    /** Where the selection is (root coordinates) and how to copy it; null = hidden. */
    var menu by mutableStateOf<Pair<Rect, () -> Unit>?>(null)

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) { menu = onCopyRequested?.let { rect to it } }

    override fun hide() { menu = null }
    override val status: TextToolbarStatus get() = if (menu != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden
}

/** Passes copies through to the real clipboard, except one that's been claimed for "Add to context". */
internal class CapturingClipboard(private val real: Clipboard) : Clipboard {
    /** Set just before a copy that should go to "Add to context"; expires so a later copy is never swallowed. */
    var captureNext: Boolean
        get() = dev.ocapp.core.model.nowMillis() < captureUntil
        set(v) { captureUntil = if (v) dev.ocapp.core.model.nowMillis() + 1_500 else 0 }
    private var captureUntil = 0L
    var onCaptured: (String) -> Unit = {}

    override suspend fun getClipEntry(): ClipEntry? = real.getClipEntry()
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (captureNext) {
            captureNext = false
            clipEntry?.readText()?.takeIf { it.isNotBlank() }?.let(onCaptured)
            return
        }
        real.setClipEntry(clipEntry)
    }
    override val nativeClipboard get() = real.nativeClipboard
}
