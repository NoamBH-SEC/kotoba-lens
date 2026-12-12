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
 * Light: colours picked in OKLCH (even perceptual steps), blue-tinted neutrals (hue 255, very low
 * chroma), one calm blue accent only for main actions, focus and selection; red/amber/green only for status.
 */
val LightPalette = Palette(false,
    Panel = Color(0xFFFCFDFF),          // 0.995 0.002  raised content
    AppBg = Color(0xFFF7F9FC),          // 0.982 0.004
    SubtleBg = Color(0xFFF1F4F8),       // 0.966
    ElementBg = Color(0xFFE9EDF2),      // 0.945  controls at rest
    Hover = Color(0xFFE2E7EC),
    Active = Color(0xFFDADEE5),         // pressed
    BorderSubtle = Color(0xFFD5DAE0),   // separators, panel edges
    Border = Color(0xFFBDC3CA),         // interactive edges
    BorderStrong = Color(0xFF999FA7),
    Solid = Color(0xFF7A8189),          // icons at rest
    TextMuted = Color(0xFF5F656E),      // 5.6:1 on AppBg
    Text = Color(0xFF151A21),
    Accent = Color(0xFF2B73C8),         // oklch(0.555 0.15 255), white text 4.7:1
    AccentPressed = Color(0xFF1E64B5),
    AccentSubtle = Color(0xFFE5F1FF),   // selection background
    AccentBorder = Color(0xFFACCDF8),
    AccentText = Color(0xFF1762B6),     // 5.3:1 on AccentSubtle
    OnAccent = Color(0xFFFCFDFF),
    Green = Color(0xFF399D57), Amber = Color(0xFFDE9C31), Red = Color(0xFFCE3537), RedSubtle = Color(0xFFFFECE9),
)

/**
 * Dark: designed for dark, not inverted. A blue-tinted near-black background (never #000); surfaces get
 * LIGHTER as they come forward (panels above the background, dialogs above panels) because shadows don't
 * read on dark; off-white text (no pure white glare); borders low and quiet; the blue fill keeps white
 * text readable (4.7:1) while blue text and icons are lifted to stay readable on dark (8.4:1); status
 * colours lightened a little so they don't look muddy.
 */
val DarkPalette = Palette(true,
    Panel = Color(0xFF14171C),          // oklch(0.205 0.011 255)  one step above the background
    AppBg = Color(0xFF0D1014),          // 0.170 0.010
    SubtleBg = Color(0xFF111418),       // 0.190
    ElementBg = Color(0xFF1D2126),      // 0.245  controls at rest
    Hover = Color(0xFF23272C),
    Active = Color(0xFF292E34),
    BorderSubtle = Color(0xFF25292F),   // 0.280
    Border = Color(0xFF383E45),         // 0.360
    BorderStrong = Color(0xFF535961),
    Solid = Color(0xFF7A8189),
    TextMuted = Color(0xFF9FA5AD),      // 0.720, 7.7:1 on AppBg
    Text = Color(0xFFE7EAED),           // 0.935, 15.8:1, softer than white
    Accent = Color(0xFF3072C1),         // 0.55 0.14 255, white text 4.7:1, 3.9:1 against the background
    AccentPressed = Color(0xFF2766B1),
    AccentSubtle = Color(0xFF152C48),   // 0.29 0.06  selection background
    AccentBorder = Color(0xFF234E82),
    AccentText = Color(0xFF81B4F6),     // 0.76 0.11  blue text and icons, 8.4:1 on Panel
    OnAccent = Color(0xFFF8FAFD),
    Green = Color(0xFF54B66E), Amber = Color(0xFFE8AA4E), Red = Color(0xFFE8605B), RedSubtle = Color(0xFF3F1917),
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

    // Radii: 6 for controls and panels, 12 for dialogs and sheets
    val control = RoundedCornerShape(6.dp)
    val floating = RoundedCornerShape(12.dp)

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

// Scale: 12 / 13 / 14 / 16 / 20 / 24 / 32. 14 is body and labels, 13 secondary, 12 meta. Inputs use 16.
private val type = Typography(
    displaySmall = style(32, 38, FontWeight.SemiBold, -0.6),
    headlineLarge = style(32, 38, FontWeight.SemiBold, -0.6),
    headlineMedium = style(24, 30, FontWeight.SemiBold, -0.4),
    headlineSmall = style(24, 30, FontWeight.SemiBold, -0.4),
    titleLarge = style(20, 26, FontWeight.SemiBold, -0.25),
    titleMedium = style(16, 22, FontWeight.SemiBold, -0.1),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(13, 18, FontWeight.Normal),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(13, 18, FontWeight.Medium),
    labelSmall = style(12, 16, FontWeight.Medium),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(12.dp),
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
    K.palette = p
    MaterialTheme(colorScheme = schemeOf(p), typography = type, shapes = shapes) {
        Surface(Modifier.fillMaxSize(), color = p.AppBg, contentColor = p.Text) { content() }
    }
}
