package dev.ocapp.android.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset

/** On the phone the selection toolbar opens by itself. */
internal actual fun selectionEnded(at: Offset) {}
internal actual fun selectionPressed() {}

@Composable
internal actual fun PlatformSelectionMenu(onAdd: ((String) -> Unit)?, modifier: androidx.compose.ui.Modifier, content: @Composable () -> Unit) =
    androidx.compose.foundation.layout.Box(modifier) { content() }
