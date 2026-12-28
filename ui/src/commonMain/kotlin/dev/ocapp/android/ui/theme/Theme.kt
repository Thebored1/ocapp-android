package dev.ocapp.android.ui.theme

import dev.ocapp.ui.res.Res
import dev.ocapp.ui.res.inter_400
import dev.ocapp.ui.res.inter_500
import dev.ocapp.ui.res.inter_600
import dev.ocapp.ui.res.jetbrains_mono_400
import dev.ocapp.ui.res.jetbrains_mono_500
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * ocapp's look, after the Cloudflare design language (shadcn.io/design/cloudflare): white canvas,
 * one "voltage" orange, cream on orange, 1 px hairlines instead of shadows or tinted cards,
 * medium-weight headings with tight tracking, monospace for labels and metadata. Corners stay boxy.
 */
@Immutable
data class OcColors(
    val paper: Color,        // screen background (canvas)
    val surface: Color,      // cards, panels, the message box
    val sunken: Color,       // near-white fill: hover, pressed, code, chips
    val hairline: Color,     // 1 px borders and dividers
    val hairlineStrong: Color,
    val ink: Color,          // main text
    val muted: Color,        // secondary text
    val faint: Color,        // metadata
    val accent: Color,       // the orange
    val accentSoft: Color,   // orange-tinted background
    val accentInk: Color,    // orange text on paper
    val onAccent: Color,     // text on orange (cream)
    val danger: Color,
    val isDark: Boolean,
)

/** The original palette (paper): warm paper or pitch black, warm greys, the orange accent. */
val LightColors = OcColors(
    paper = Color(0xFFF6F5F4),          // bg-page
    surface = Color(0xFFFFFFFF),        // bg-panel
    sunken = Color(0xFFF0EDE9),         // bg-code
    hairline = Color(0xFFE7E7E7),       // border-subtle
    hairlineStrong = Color(0xFFD9D9D9), // border-default
    ink = Color(0xFF1F1D1C),            // text-primary
    muted = Color(0xFF6E6A67),          // text-secondary
    faint = Color(0xFF8A8380),          // neutral-600
    accent = Color(0xFFEF6F2E),         // accent-100 (orange)
    accentSoft = Color(0xFFF5E3DA),     // accent-tint (#EE6018 at 12%) over the page
    accentInk = Color(0xFFD15010),      // accent-300, readable on light
    onAccent = Color(0xFFFFFFFF),       // on-accent
    danger = Color(0xFFB42318),         // danger-text
    isDark = false,
)

/** The pitch black theme: true black page, near-black panels, warm grey text, orange accent. */
val DarkColors = OcColors(
    paper = Color(0xFF000000),          // bg-page
    surface = Color(0xFF141312),        // bg-panel, lifted so panels show without borders
    sunken = Color(0xFF1F1D1C),         // bg-code
    hairline = Color(0xFF2E2C2B),       // neutral-900
    hairlineStrong = Color(0xFF3D3A39), // border-default
    ink = Color(0xFFEEEEEE),            // text-primary
    muted = Color(0xFFA49D9A),          // text-secondary
    faint = Color(0xFF8A8380),          // neutral-500
    accent = Color(0xFFEF6F2E),         // accent-100 (orange)
    accentSoft = Color(0xFF1D0D06),     // accent-tint (#EF6F2E at 12%) over black
    accentInk = Color(0xFFFD9E73),      // orange text readable on black
    onAccent = Color(0xFF000000),       // on-accent
    danger = Color(0xFFE05555),         // danger
    isDark = true,
)

val LocalOcColors = staticCompositionLocalOf { LightColors }

/** Shortcut: `Oc.colors.accent`, `Oc.type.label`. */
object Oc {
    val colors: OcColors @Composable get() = LocalOcColors.current
    val type = OcType
}

/**
 * The two families: Inter (text) and JetBrains Mono (labels, code, metadata), loaded from the app's
 * resources by [OcappTheme]. System fonts until then, and for any glyph they lack.
 */
private object Fonts {
    var sans by androidx.compose.runtime.mutableStateOf<FontFamily>(FontFamily.SansSerif)
    var mono by androidx.compose.runtime.mutableStateOf<FontFamily>(FontFamily.Monospace)
}

val Mono: FontFamily get() = Fonts.mono
val Sans: FontFamily get() = Fonts.sans

@Composable
private fun loadFonts() {
    val r = org.jetbrains.compose.resources.Font(Res.font.inter_400, FontWeight.Normal)
    val m = org.jetbrains.compose.resources.Font(Res.font.inter_500, FontWeight.Medium)
    val sb = org.jetbrains.compose.resources.Font(Res.font.inter_600, FontWeight.SemiBold)
    // No bold file: bold text (Markdown **strong**) uses the semibold one.
    val bold = org.jetbrains.compose.resources.Font(Res.font.inter_600, FontWeight.Bold)
    val mr = org.jetbrains.compose.resources.Font(Res.font.jetbrains_mono_400, FontWeight.Normal)
    val mm = org.jetbrains.compose.resources.Font(Res.font.jetbrains_mono_500, FontWeight.Medium)
    androidx.compose.runtime.SideEffect {
        Fonts.sans = FontFamily(r, m, sb, bold)
        Fonts.mono = FontFamily(mr, mm)
    }
}

/** Mono styles for chrome: section labels (uppercase), tags, metadata, code. */
object OcType {
    val label: TextStyle get() = TextStyle(fontFamily = Mono, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.04.em, fontWeight = FontWeight.Medium)
    val labelSmall: TextStyle get() = TextStyle(fontFamily = Mono, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.04.em)
    val mono: TextStyle get() = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 18.sp)
    val monoSmall: TextStyle get() = TextStyle(fontFamily = Mono, fontSize = 11.sp, lineHeight = 16.sp)
    /** Button text: sans medium, slightly tight (the reference's button-md). */
    val button: TextStyle get() = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.01).em)
}

/** Medium weight, tight tracking for headings (never bold); plain body text. */
private fun appTypography() = Typography().let { t ->
    fun TextStyle.sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, track: Double = 0.0) =
        copy(fontFamily = Sans, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = track.em)
    t.copy(
        displayLarge = t.displayLarge.sans(48, 50, FontWeight.Medium, -0.025),
        displayMedium = t.displayMedium.sans(40, 42, FontWeight.Medium, -0.025),
        displaySmall = t.displaySmall.sans(32, 36, FontWeight.Medium, -0.025),
        headlineMedium = t.headlineMedium.sans(26, 30, FontWeight.Medium, -0.022),
        headlineSmall = t.headlineSmall.sans(22, 27, FontWeight.Medium, -0.02),
        titleLarge = t.titleLarge.sans(19, 24, FontWeight.Medium, -0.02),
        titleMedium = t.titleMedium.sans(16, 22, FontWeight.Medium, -0.01),
        titleSmall = t.titleSmall.sans(14, 20, FontWeight.Medium, -0.01),
        bodyLarge = t.bodyLarge.sans(16, 25, track = -0.003),
        bodyMedium = t.bodyMedium.sans(14, 21, track = -0.01),
        bodySmall = t.bodySmall.sans(13, 18, track = -0.005),
        labelLarge = OcType.button,
        labelMedium = OcType.label,
        labelSmall = OcType.labelSmall,
    )
}

/** Boxy corners: 6 dp for controls and cards, 3 dp for inputs; round things stay round. */
val Corner = RoundedCornerShape(6.dp)
val InputCorner = RoundedCornerShape(3.dp)

private val AppShapes = Shapes(
    extraSmall = Corner,
    small = Corner,
    medium = Corner,
    large = Corner,
    extraLarge = Corner,
)

private fun scheme(c: OcColors) = (if (c.isDark) darkColorScheme() else lightColorScheme()).copy(
    primary = c.accent, onPrimary = c.onAccent,
    primaryContainer = c.accentSoft, onPrimaryContainer = c.accentInk,
    inversePrimary = c.accentInk,
    secondary = c.muted, onSecondary = c.paper,
    secondaryContainer = c.sunken, onSecondaryContainer = c.ink,
    tertiary = c.accent, onTertiary = c.onAccent,
    tertiaryContainer = c.accentSoft, onTertiaryContainer = c.accentInk,
    background = c.paper, onBackground = c.ink,
    surface = c.paper, onSurface = c.ink,
    surfaceVariant = c.sunken, onSurfaceVariant = c.muted,
    surfaceTint = Color.Transparent,
    surfaceBright = c.surface, surfaceDim = c.paper,
    surfaceContainerLowest = c.surface, surfaceContainerLow = c.surface,
    surfaceContainer = c.surface, surfaceContainerHigh = c.sunken, surfaceContainerHighest = c.sunken,
    inverseSurface = c.ink, inverseOnSurface = c.paper,
    outline = c.hairlineStrong, outlineVariant = c.hairline,
    error = c.danger, onError = c.paper,
    errorContainer = c.accentSoft, onErrorContainer = c.danger,
    scrim = Color.Black,
)

@Composable
fun OcappTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) DarkColors else LightColors
    loadFonts()
    CompositionLocalProvider(LocalOcColors provides colors) {
        val typography = androidx.compose.runtime.remember(Fonts.sans, Fonts.mono) { appTypography() }
        MaterialTheme(colorScheme = scheme(colors), typography = typography, shapes = AppShapes, content = content)
    }
}
