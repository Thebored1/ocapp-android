package dev.ocapp.android

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.ocapp.android.ui.chat.MathRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.noties.jlatexmath.JLatexMathDrawable

/** Formulas typeset by JLaTeXMath (on the device, no network) and drawn into a bitmap. */
object AndroidMath : MathRenderer {
    override suspend fun render(tex: String, display: Boolean, argb: Int, textSizePx: Float): ImageBitmap? =
        withContext(Dispatchers.Default) {
            runCatching {
                val d = JLatexMathDrawable.builder(tex)
                    .textSize(textSizePx)
                    .color(argb)
                    .align(JLatexMathDrawable.ALIGN_LEFT)
                    .padding((textSizePx * 0.1f).toInt())
                    .build()
                val w = d.intrinsicWidth
                val h = d.intrinsicHeight
                if (w <= 0 || h <= 0) return@runCatching null
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, w, h)
                d.draw(Canvas(bitmap))
                bitmap.asImageBitmap()
            }.getOrNull()
        }
}
