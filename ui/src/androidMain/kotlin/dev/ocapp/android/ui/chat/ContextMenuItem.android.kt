package dev.ocapp.android.ui.chat

import androidx.compose.ui.Modifier

/**
 * Android uses the app's own selection bar (Copy / Add to context), so nothing is added to the
 * platform menu. (The newer Compose text menu stays open when you tap outside it.)
 */
internal actual fun Modifier.addToContextMenuItem(clipboard: CapturingClipboard): Modifier = this
