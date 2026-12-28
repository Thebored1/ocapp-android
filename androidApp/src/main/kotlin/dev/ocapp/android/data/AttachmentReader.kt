package dev.ocapp.android.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import dev.ocapp.core.attach.Attachments
import dev.ocapp.core.model.Part
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Reads a picked photo or file into a [Part.Image] / [Part.File] for the next question. */
class AttachmentReader(private val context: Context) {
    class Unsupported(message: String) : Exception(message)

    suspend fun read(uri: Uri): Part = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val mime = resolver.getType(uri) ?: guessMime(name)
        if (size > MAX_BYTES) throw Unsupported("$name is too big (over ${MAX_BYTES / 1_000_000} MB).")
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw Unsupported("Couldn't open $name.")
        if (Attachments.isImage(mime)) photo(name, bytes)
        else Attachments.readDocument(name, mime, bytes) ?: throw Unsupported("Can't read $name: only photos, PDFs, Word and text files.")
    }

    /** Upright, at most [MAX_SIDE] px on the long side, JPEG: small enough to send every turn it's needed. */
    private fun photo(name: String, bytes: ByteArray): Part.Image {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Unsupported("Couldn't read the photo $name.")
        val rotation = runCatching {
            when (ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation != 0f || scale < 1f) {
            val m = Matrix().apply { postScale(scale, scale); postRotate(rotation) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        val jpegName = name.substringBeforeLast('.', name) + ".jpg"
        return Part.Image(jpegName, "image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), bmp.width, bmp.height)
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "heic" -> "image/heic"
        "pdf" -> "application/pdf"; else -> "application/octet-stream"
    }

    companion object {
        const val MAX_SIDE = 1600
        const val MAX_BYTES = 25_000_000L
    }
}
