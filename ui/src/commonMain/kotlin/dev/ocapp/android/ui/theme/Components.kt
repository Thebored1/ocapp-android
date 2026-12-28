package dev.ocapp.android.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

// ---------- Surfaces ----------

/** The paper background every screen sits on. */
@Composable
fun Paper(modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") textured: Boolean = false, content: @Composable BoxScope.() -> Unit) =
    // Text without an explicit colour inherits ink (otherwise it would fall back to black).
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Oc.colors.ink) {
        Box(modifier.fillMaxSize().background(Oc.colors.paper), content = content)
    }

/** One option in a small set (provider, theme): hairline box, orange with cream text when chosen. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Oc.colors
    Box(
        modifier
            .heightIn(min = 34.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) c.accent else c.sunken)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = OcType.button, color = if (selected) c.onAccent else c.ink, maxLines = 1)
    }
}

/** A card: told apart by its fill, no border and no shadow. (Lines are for lists and dividers only.) */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    color: Color = Oc.colors.surface,
    border: Color = Color.Transparent,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    modifier
        .clip(shape)
        .background(color)
        .then(if (border != Color.Transparent) Modifier.border(BorderStroke(1.dp, border), shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(padding),
    content = content,
)

/** A 1 px divider. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = Oc.colors.hairline) =
    Box(modifier.fillMaxWidth().height(1.dp).background(color))

/** Orange bar down the left of a block: "this needs your attention". */
@Composable
fun AccentBar(modifier: Modifier = Modifier, color: Color = Oc.colors.accent, content: @Composable ColumnScope.() -> Unit) =
    Row(modifier.height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(color))
        Column(Modifier.padding(start = 12.dp), content = content)
    }

// ---------- Type ----------

/** Small uppercase mono label: section headers, metadata. */
@Composable
fun MonoLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Oc.colors.muted,
    style: TextStyle = OcType.label,
    maxLines: Int = 1,
) = Text(text.uppercase(), modifier, color = color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** A settings-page section title: sans medium, tight (a ruled section starts with it). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleLarge, color = Oc.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** A section of a ruled page: full-width hairline on top, generous padding, no card. */
@Composable
fun RuledSection(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth()) {
    Hairline()
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

/** Boxed mono tag, e.g. `ARXIV.ORG` or `WORKING`: hairline outline, or orange-tinted when it matters. */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    val c = Oc.colors
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (accent) c.accentSoft else c.sunken)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text.uppercase(), style = OcType.labelSmall, color = if (accent) c.accentInk else c.muted, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

// ---------- Buttons ----------

/** Secondary button: grey fill, ink text. */
@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = Oc.colors
    Row(
        modifier
            .heightIn(min = 38.dp)
            .clip(MaterialTheme.shapes.small)
            .background(c.sunken)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), tint = c.ink) }
        Text(text, style = OcType.button, color = c.ink, maxLines = 1)
    }
}

/** Primary button: orange, for the one main action. The label is centred by itself; an icon sits at the start. */
@Composable
fun AccentButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    val c = Oc.colors
    val fg = if (enabled) c.onAccent else c.faint
    Box(
        modifier
            .heightIn(min = 38.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (enabled) c.accent else c.sunken)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // Equal room on both sides of the label, so it stays centred whether or not there's an icon.
        val side = if (icon != null) 40.dp else 16.dp
        Text(text, style = OcType.button, color = fg, maxLines = 1, modifier = Modifier.padding(horizontal = side, vertical = 8.dp))
        icon?.let { Icon(it, null, Modifier.align(Alignment.CenterStart).padding(start = 14.dp).size(16.dp), tint = fg) }
    }
}

/** Small square icon button with a hairline, for toolbars. */
@Composable
fun IconTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 36.dp, tint: Color = Oc.colors.ink) {
    Box(
        modifier.size(size).clip(MaterialTheme.shapes.small).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(20.dp), tint = tint) }
}

// ---------- Marks ----------

/** The assistant's mark: an orange dot. */
@Composable
fun AccentDot(size: Dp = 10.dp, modifier: Modifier = Modifier, color: Color = Oc.colors.accent) =
    Box(modifier.size(size).clip(CircleShape).background(color))

/** Thin-line frame with a crosshair, from the poster: used for empty states. */
@Composable
fun CrosshairFrame(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit = {}) {
    val mark = Oc.colors.accent
    Box(modifier.clip(MaterialTheme.shapes.small).background(Oc.colors.surface)) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.42f
            val arm = 9.dp.toPx()
            drawLine(mark, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1.dp.toPx())
            drawLine(mark, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1.dp.toPx())
        }
        content()
    }
}

@Composable
fun rememberNow(): Long = remember { dev.ocapp.core.model.nowMillis() }

/** ocapp orange: the mark keeps its brand colour in every theme. */
val BrandOrange = Color(0xFFEE6018)

/** The ocapp mark: a solid half disc with nested half-rings on the right (each ring 48% orange). */
@Composable
fun LogoMark(size: Dp, modifier: Modifier = Modifier, color: Color = BrandOrange) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        val center = Offset(this.size.width / 2, this.size.height / 2)
        val box = { radius: Float ->
            androidx.compose.ui.geometry.Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius)
        }
        // Left half, solid.
        box(r).let { drawArc(color, 90f, 180f, true, it.topLeft, it.size) }
        // Right half: rings shrinking toward the centre, stacked translucent so the middle is darkest.
        for (ratio in floatArrayOf(1f, 0.8036f, 0.6064f, 0.4179f, 0.2218f)) {
            box(r * ratio).let { drawArc(color, -90f, 180f, true, it.topLeft, it.size, alpha = 0.48f) }
        }
    }
}

/** Text input: grey fill, 3 dp corners, no outline; an orange border while typing (no glow). */
@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val c = Oc.colors
    androidx.compose.material3.OutlinedTextField(
        value, onValueChange, modifier,
        label = label, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon, singleLine = singleLine, visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions, minLines = minLines, maxLines = maxLines,
        shape = InputCorner,
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedContainerColor = c.sunken, unfocusedContainerColor = c.sunken, disabledContainerColor = c.sunken,
            errorContainerColor = c.sunken,
            focusedBorderColor = c.accent, unfocusedBorderColor = Color.Transparent,
            disabledBorderColor = c.hairline, errorBorderColor = c.danger,
            focusedLabelColor = c.accentInk, unfocusedLabelColor = c.muted,
            focusedTextColor = c.ink, unfocusedTextColor = c.ink, cursorColor = c.accent,
        ),
    )
}
