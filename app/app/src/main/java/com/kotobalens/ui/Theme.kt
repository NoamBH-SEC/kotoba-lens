package com.kotobalens.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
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

/**
 * Design tokens. Colours were picked in OKLCH (perceptually even steps) and converted to sRGB here:
 * one blue-tinted neutral scale (hue 255, very low chroma) with fixed roles, one calm blue accent used
 * only for primary actions, focus and selection, and red / amber / green only for status.
 * Light theme only. To change the accent, change Accent* below; everything else follows.
 */
object K {
    // Neutral scale, lightest to darkest. oklch(L c 255)
    val Panel = Color(0xFFFCFDFF)          // 0.995 0.002  raised content (panels, dialogs)
    val AppBg = Color(0xFFF7F9FC)          // 0.982 0.004  app background
    val SubtleBg = Color(0xFFF1F4F8)       // 0.966 0.006  quiet areas
    val ElementBg = Color(0xFFE9EDF2)      // 0.945 0.008  controls at rest
    val Hover = Color(0xFFE2E7EC)          // 0.925 0.009
    val Active = Color(0xFFDADEE5)         // 0.900 0.010  pressed
    val BorderSubtle = Color(0xFFD5DAE0)   // 0.885 0.010  separators, panel edges
    val Border = Color(0xFFBDC3CA)         // 0.815 0.012  interactive edges
    val BorderStrong = Color(0xFF999FA7)   // 0.700 0.014
    val Solid = Color(0xFF7A8189)          // 0.600 0.015  icons at rest
    val TextMuted = Color(0xFF5F656E)      // 0.505 0.016  secondary text, 5.6:1 on AppBg
    val Text = Color(0xFF151A21)           // 0.215 0.016  primary text

    // Accent: a calm blue. oklch(0.555 0.15 255) and friends
    val Accent = Color(0xFF2B73C8)
    val AccentPressed = Color(0xFF1E64B5)  // 0.505 0.145
    val AccentSubtle = Color(0xFFE5F1FF)   // 0.955 0.025  selection background
    val AccentBorder = Color(0xFFACCDF8)   // 0.84 0.07
    val AccentText = Color(0xFF1762B6)     // 0.50 0.15   accent text on light, 5.3:1 on AccentSubtle

    // Status only
    val Green = Color(0xFF399D57)
    val Amber = Color(0xFFDE9C31)
    val Red = Color(0xFFCE3537)
    val RedSubtle = Color(0xFFFFECE9)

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

private val colors = lightColorScheme(
    primary = K.Accent, onPrimary = K.Panel,
    primaryContainer = K.AccentSubtle, onPrimaryContainer = K.AccentText,
    secondary = K.Solid, onSecondary = K.Panel,
    secondaryContainer = K.ElementBg, onSecondaryContainer = K.Text,
    tertiary = K.Accent, onTertiary = K.Panel,
    background = K.AppBg, onBackground = K.Text,
    surface = K.AppBg, onSurface = K.Text,
    surfaceVariant = K.ElementBg, onSurfaceVariant = K.TextMuted,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = K.Panel, surfaceContainerLow = K.Panel, surfaceContainer = K.SubtleBg,
    surfaceContainerHigh = K.Panel, surfaceContainerHighest = K.ElementBg,
    inverseSurface = K.Text, inverseOnSurface = K.AppBg, inversePrimary = K.AccentBorder,
    outline = K.Border, outlineVariant = K.BorderSubtle,
    error = K.Red, onError = K.Panel, errorContainer = K.RedSubtle, onErrorContainer = K.Red,
    scrim = Color(0x66151A21),
)

@Composable
fun KotobaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes) {
        Surface(Modifier.fillMaxSize(), color = K.AppBg, contentColor = K.Text) { content() }
    }
}
