package dev.ocapp.android.ui.chat

import androidx.compose.ui.platform.ClipEntry

actual suspend fun ClipEntry.readText(): String? =
    clipData.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
