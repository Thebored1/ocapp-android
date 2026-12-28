package dev.ocapp.android.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.ocapp.core.text.TexText

/**
 * Draws one TeX formula as an image (MathJax in the browser, JLaTeXMath on Android). Returns null
 * when it can't (bad TeX, not loaded); the formula is then shown as Unicode text instead.
 */
fun interface MathRenderer {
    suspend fun render(tex: String, display: Boolean, argb: Int, textSizePx: Float): ImageBitmap?
}

/** Each app provides its renderer; none = formulas as Unicode text. */
val LocalMathRenderer = staticCompositionLocalOf<MathRenderer?> { null }

/** Drawn formulas, kept while scrolling (by TeX, colour and size). Least recently used goes first. */
private object MathCache {
    private const val MAX = 200
    private val map = LinkedHashMap<String, ImageBitmap>()
    fun get(key: String): ImageBitmap? = dev.ocapp.android.locked(map) { map.remove(key)?.also { map[key] = it } }
    fun put(key: String, image: ImageBitmap) = dev.ocapp.android.locked(map) {
        map[key] = image
        while (map.size > MAX) map.remove(map.keys.first())
    }
}

/** One display formula: typeset, scrolling sideways if wider than the column; Unicode until it's drawn. */
@Composable
fun MathBlock(tex: String) {
    val renderer = LocalMathRenderer.current
    val color = mdInkColor().toArgb()
    val density = LocalDensity.current
    val sizePx = with(density) { (MaterialTheme.typography.bodyLarge.fontSize * 1.1f).toPx() }
    val key = "$tex|$color|$sizePx"
    var image by remember(key) { mutableStateOf(MathCache.get(key)) }
    var failed by remember(key) { mutableStateOf(false) }
    if (renderer != null && image == null && !failed) LaunchedEffect(key) {
        val drawn = runCatching { renderer.render(tex, true, color, sizePx) }.getOrNull()
        if (drawn != null) { MathCache.put(key, drawn); image = drawn } else failed = true
    }
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
        val img = image
        if (img != null) with(density) {
            Image(img, tex, Modifier.size(img.width.toDp(), img.height.toDp()))
        } else Text(TexText.toUnicode(tex), style = MaterialTheme.typography.bodyLarge, color = mdInkColor())
    }
}

/**
 * An answer's Markdown with its display formulas typeset between the text parts. Inline maths
 * ($…$) is shown as Unicode text inside the Markdown.
 */
@Composable
internal fun MathMarkdown(raw: String, modifier: Modifier = Modifier, text: @Composable (String, Modifier) -> Unit) {
    val segments = remember(raw) { TexText.segments(raw) }
    val only = segments.singleOrNull()
    if (only is TexText.Segment.Text) { text(only.markdown, modifier); return }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        segments.forEach { s ->
            when (s) {
                is TexText.Segment.Text -> text(s.markdown, Modifier)
                is TexText.Segment.Math -> MathBlock(s.tex)
            }
        }
    }
}
