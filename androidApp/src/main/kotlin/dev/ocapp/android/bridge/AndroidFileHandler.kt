package dev.ocapp.android.bridge

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.ocapp.android.ui.chat.FileHandler
import dev.ocapp.core.tools.actions.ActionConnection
import dev.ocapp.core.tools.actions.SharedFile
import dev.ocapp.core.tools.actions.fetchBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Copies a shared file from Termux into the app's cache, then opens or shares it through Android. */
class AndroidFileHandler(private val context: Context, private val conn: ActionConnection) : FileHandler {
    override val primaryLabel = "Open"
    override val canShare = true

    private suspend fun local(file: SharedFile, onProgress: (Float) -> Unit): android.net.Uri {
        val bytes = conn.fetchBytes(file.path, onProgress)
        val out = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "exports/shared").apply { mkdirs() }
            File(dir, file.name.replace('/', '_')).apply { writeBytes(bytes) }
        }
        return FileProvider.getUriForFile(context, context.packageName + ".exports", out)
    }

    override suspend fun open(file: SharedFile, onProgress: (Float) -> Unit) {
        val uri = local(file, onProgress)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(view, "Open ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override suspend fun share(file: SharedFile, onProgress: (Float) -> Unit) {
        val uri = local(file, onProgress)
        val send = Intent(Intent.ACTION_SEND).setType(file.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
