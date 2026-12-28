package com.kotobalens.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kotobalens.R

/** One set of colour roles. Light and dark fill the same roles, so every screen works in both. */
class Palette(
    val dark: Boolean,
    val Panel: Color, val AppBg: Color, val SubtleBg: Color, val ElementBg: Color, val Hover: Color, val Active: Color,
    val BorderSubtle: Color, val Border: Color, val BorderStrong: Color, val Solid: Color, val TextMuted: Color, val Text: Color,
    val Accent: Color, val AccentPressed: Color, val AccentSubtle: Color, val AccentBorder: Color, val AccentText: Color,
    val OnAccent: Color, val Green: Color, val Amber: Color, val Red: Color, val RedSubtle: Color,
)

/**
 * Neutral greys and one blue, the logo's. Blue is only for the main action, what's selected and links; green, amber and
 * red only for status. Groups stand out from the background by their fill, not by outlines or shadows.
 */
val LightPalette = Palette(false,
    Panel = Color(0xFFFFFFFF), AppBg = Color(0xFFF3F4F6), SubtleBg = Color(0xFFF8F9FA), ElementBg = Color(0xFFE8EAED),
    Hover = Color(0xFFE1E4E8), Active = Color(0xFFD8DCE1),
    BorderSubtle = Color(0xFFE6E8EB), Border = Color(0xFFC9CDD3), BorderStrong = Color(0xFF9BA1A9), Solid = Color(0xFF71777F),
    TextMuted = Color(0xFF5E646C), Text = Color(0xFF14171A),
    Accent = Color(0xFF1F6BDB), AccentPressed = Color(0xFF1959BA), AccentSubtle = Color(0xFFE3EDFC), AccentBorder = Color(0xFFA9C8F5),
    AccentText = Color(0xFF175DC4), OnAccent = Color(0xFFFFFFFF),
    Green = Color(0xFF248A4B), Amber = Color(0xFFB26A00), Red = Color(0xFFC9302C), RedSubtle = Color(0xFFFCE9E8),
)

/** Dark: near-black, with groups one clear step lighter. */
val DarkPalette = Palette(true,
    Panel = Color(0xFF191B1E), AppBg = Color(0xFF0C0D0F), SubtleBg = Color(0xFF131517), ElementBg = Color(0xFF26292D),
    Hover = Color(0xFF2D3035), Active = Color(0xFF353940),
    BorderSubtle = Color(0xFF292C30), Border = Color(0xFF40454C), BorderStrong = Color(0xFF626870), Solid = Color(0xFF8B919A),
    TextMuted = Color(0xFFA0A6AE), Text = Color(0xFFF1F2F4),
    Accent = Color(0xFF2A70D8), AccentPressed = Color(0xFF225DB6), AccentSubtle = Color(0xFF172B47), AccentBorder = Color(0xFF2C5790),
    AccentText = Color(0xFF7FB4FA), OnAccent = Color(0xFFFFFFFF),
    Green = Color(0xFF4FC07A), Amber = Color(0xFFE9AE57), Red = Color(0xFFF07B75), RedSubtle = Color(0xFF3A1C1B),
)

/** Design tokens. The colours follow the chosen theme; screens just use K.Text, K.Accent and so on. */
object K {
    var palette by mutableStateOf(DarkPalette)
    val dark get() = palette.dark
    val Panel get() = palette.Panel
    val AppBg get() = palette.AppBg
    val SubtleBg get() = palette.SubtleBg
    val ElementBg get() = palette.ElementBg
    val Hover get() = palette.Hover
    val Active get() = palette.Active
    val BorderSubtle get() = palette.BorderSubtle
    val Border get() = palette.Border
    val BorderStrong get() = palette.BorderStrong
    val Solid get() = palette.Solid
    val TextMuted get() = palette.TextMuted
    val Text get() = palette.Text
    val Accent get() = palette.Accent
    val AccentPressed get() = palette.AccentPressed
    val AccentSubtle get() = palette.AccentSubtle
    val AccentBorder get() = palette.AccentBorder
    val AccentText get() = palette.AccentText
    val OnAccent get() = palette.OnAccent
    val Green get() = palette.Green
    val Amber get() = palette.Amber
    val Red get() = palette.Red
    val RedSubtle get() = palette.RedSubtle

    // Spacing: 4 dp grid
    val s4 = 4.dp; val s8 = 8.dp; val s12 = 12.dp; val s16 = 16.dp; val s24 = 24.dp; val s32 = 32.dp; val s48 = 48.dp

    // Radii: 12 for controls, 20 for groups, 24 for dialogs
    val control = RoundedCornerShape(12.dp)
    val panel = RoundedCornerShape(20.dp)
    val floating = RoundedCornerShape(24.dp)

    /** Enter easing: fast start, gentle stop. Never ease-in. */
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
}

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

/** Tabular numbers everywhere, so counts and times don't jiggle as they change. */
private fun style(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) = TextStyle(
    fontFamily = Inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight,
    letterSpacing = tracking.sp, fontFeatureSettings = "tnum",
)

// Scale: 12 / 13 / 15 / 17 / 20 / 28. 15 is body and labels, 13 secondary, 12 meta.
private val type = Typography(
    displaySmall = style(34, 42, FontWeight.SemiBold, -0.7),
    headlineLarge = style(28, 34, FontWeight.SemiBold, -0.6),
    headlineMedium = style(28, 34, FontWeight.SemiBold, -0.6),
    headlineSmall = style(28, 34, FontWeight.SemiBold, -0.6),
    titleLarge = style(20, 26, FontWeight.SemiBold, -0.3),
    titleMedium = style(17, 23, FontWeight.SemiBold, -0.2),
    titleSmall = style(15, 21, FontWeight.SemiBold, -0.1),
    bodyLarge = style(17, 25, FontWeight.Normal, -0.1),
    bodyMedium = style(15, 21, FontWeight.Normal),
    bodySmall = style(13, 18, FontWeight.Normal),
    labelLarge = style(15, 20, FontWeight.Medium),
    labelMedium = style(13, 18, FontWeight.Medium),
    labelSmall = style(12, 16, FontWeight.Medium),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp),
)

private fun schemeOf(p: Palette) = (if (p.dark) darkColorScheme() else lightColorScheme()).copy(
    primary = p.Accent, onPrimary = p.OnAccent,
    primaryContainer = p.AccentSubtle, onPrimaryContainer = p.AccentText,
    secondary = p.Solid, onSecondary = p.OnAccent,
    secondaryContainer = p.ElementBg, onSecondaryContainer = p.Text,
    tertiary = p.Accent, onTertiary = p.OnAccent,
    background = p.AppBg, onBackground = p.Text,
    surface = p.AppBg, onSurface = p.Text, surfaceVariant = p.ElementBg, onSurfaceVariant = p.TextMuted,
    surfaceTint = Color.Transparent,
    // Dialogs and menus sit one step lighter than panels in dark (elevation by lightness, not shadow)
    surfaceContainerLowest = p.Panel, surfaceContainerLow = p.Panel, surfaceContainer = p.SubtleBg,
    surfaceContainerHigh = if (p.dark) p.ElementBg else p.Panel, surfaceContainerHighest = p.ElementBg,
    inverseSurface = p.Text, inverseOnSurface = p.AppBg, inversePrimary = p.AccentBorder,
    outline = p.Border, outlineVariant = p.BorderSubtle,
    error = p.Red, onError = p.OnAccent, errorContainer = p.RedSubtle, onErrorContainer = p.Red,
    scrim = Color(if (p.dark) 0x99000000 else 0x66151A21),
)

/** "dark" (default), "light" or "system" (follow the phone). */
fun paletteFor(choice: String, systemDark: Boolean) = when (choice) {
    "light" -> LightPalette
    "system" -> if (systemDark) DarkPalette else LightPalette
    else -> DarkPalette
}

@Composable
fun KotobaTheme(choice: String, content: @Composable () -> Unit) {
    val p = paletteFor(choice, isSystemInDarkTheme())
    // (after this frame, not in the middle of it; the first palette is set before anything is drawn: see MainActivity)
    if (K.palette !== p) SideEffect { K.palette = p }
    MaterialTheme(colorScheme = schemeOf(p), typography = type, shapes = shapes) {
        Surface(Modifier.fillMaxSize(), color = p.AppBg, contentColor = p.Text) { content() }
    }
}
