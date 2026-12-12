package com.kotobalens.ui

import android.provider.Settings as AndroidSettings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// ============================================================================ buttons
enum class Kind { Primary, Secondary, Ghost, Danger }

/**
 * One button for the whole app. Primary: the one main action on a screen (filled blue). Secondary:
 * other actions (bordered). Ghost: low-key actions (text only). Danger: deletes (bordered, red text).
 * Press: shrinks to 97% in 120 ms; colour changes in 150 ms. Loading keeps the label and adds a spinner.
 */
@Composable
fun KButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Kind = Kind.Secondary,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, tween(120, easing = K.EaseOut), label = "press")
    val rest = when (kind) { Kind.Primary -> K.Accent; Kind.Secondary, Kind.Danger -> K.Panel; Kind.Ghost -> Color.Transparent }
    val down = when (kind) { Kind.Primary -> K.AccentPressed; Kind.Danger -> K.RedSubtle; else -> K.Active }
    val bg by animateColorAsState(if (pressed && enabled) down else rest, tween(150), label = "bg")
    val fg = when (kind) { Kind.Primary -> K.OnAccent; Kind.Danger -> K.Red; Kind.Ghost -> K.AccentText; Kind.Secondary -> K.Text }
    val edge = when {
        focused -> K.Accent
        kind == Kind.Secondary -> K.Border
        kind == Kind.Danger -> K.BorderSubtle
        else -> Color.Transparent
    }
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 40.dp)
            .clip(K.control)
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, edge, K.control)
            .clickable(interaction, indication = null, enabled = enabled && !loading, role = Role.Button) { onClick() }
            .padding(horizontal = if (kind == Kind.Ghost) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        CompositionLocalProvider(LocalContentColor provides fg, LocalTextStyle provides MaterialTheme.typography.labelLarge) {
            if (loading) CircularProgressIndicator(Modifier.size(14.dp), color = fg, strokeWidth = 1.5.dp)
            else if (icon != null) Icon(icon, null, Modifier.size(18.dp))
            content()
        }
    }
}

// Same names as the Material buttons, so every screen picks up the design system.
@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false,
           icon: ImageVector? = null, content: @Composable RowScope.() -> Unit) =
    KButton(onClick, modifier, Kind.Primary, enabled, loading, icon, content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false,
                   loading: Boolean = false, icon: ImageVector? = null, content: @Composable RowScope.() -> Unit) =
    KButton(onClick, modifier, if (danger) Kind.Danger else Kind.Secondary, enabled, loading, icon, content)

@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null,
               content: @Composable RowScope.() -> Unit) =
    KButton(onClick, modifier, Kind.Ghost, enabled, false, icon, content)

/** A square icon-only button (44 dp touch area). */
@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(if (pressed) K.Active else Color.Transparent, tween(150), label = "bg")
    Box(
        Modifier.size(44.dp).clip(K.control).background(bg).alpha(if (enabled) 1f else 0.45f)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClickLabel = description) { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, Modifier.size(20.dp), tint = K.TextMuted) }
}

// ============================================================================ text
/** Where each section title sits on the Settings screen, for "Find a setting". */
val LocalAnchors = staticCompositionLocalOf<MutableMap<String, Int>?> { null }

/** A section title. More space above it than between the rows inside the section. */
@Composable
fun Title(text: String) {
    val anchors = LocalAnchors.current
    Text(text, style = MaterialTheme.typography.titleSmall, color = K.Text,
        modifier = Modifier.padding(top = K.s32, bottom = K.s8)
            .then(if (anchors != null) Modifier.onGloballyPositioned { anchors[text] = it.positionInParent().y.toInt() } else Modifier))
}

/** The big title at the top of each tab. */
@Composable
fun ScreenHeader(text: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = K.s24, bottom = K.s8), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = modifier)
}

/** One line that never wraps: cut with "…" (long names, addresses). */
@Composable
fun OneLine(text: String, modifier: Modifier = Modifier, muted: Boolean = false) {
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier,
        style = if (muted) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        color = if (muted) K.TextMuted else K.Text)
}

// ============================================================================ surfaces
/** A bordered area for one group of content. No shadow: only floating things get shadows. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(K.control).background(K.Panel).border(1.dp, K.BorderSubtle, K.control)
        .padding(K.s16), content = content)
}

@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
}

/** "Working…" with a small spinner, shown only if it lasts more than 200 ms (no flicker for quick jobs). */
@Composable
fun BusyLine(text: String) {
    var show by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text) { delay(200); show = true }
    if (!show || text.isBlank()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
        modifier = Modifier.padding(vertical = K.s4)) {
        CircularProgressIndicator(Modifier.size(12.dp), color = K.Solid, strokeWidth = 1.5.dp)
        Hint(text)
    }
}

/** What to show when there's nothing yet: what will appear here, and how to get it. */
@Composable
fun EmptyState(title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = K.s24), verticalArrangement = Arrangement.spacedBy(K.s4)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Hint(body)
        if (action != null) Box(Modifier.padding(top = K.s8)) { action() }
    }
}

// ============================================================================ inputs
@Composable
fun SwitchRow(label: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
        .padding(vertical = K.s8), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = K.s12)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (hint.isNotEmpty()) Hint(hint)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled, colors = SwitchDefaults.colors(
            checkedTrackColor = K.Accent, checkedThumbColor = K.OnAccent, checkedBorderColor = K.Accent,
            uncheckedTrackColor = K.ElementBg, uncheckedThumbColor = K.Solid, uncheckedBorderColor = K.Border,
        ))
    }
}

/** Pick one of a few options. Changes instantly, no animation. */
@Composable
fun Choice(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.padding(vertical = K.s8)) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
            modifier = Modifier.padding(bottom = K.s8))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((value, text) in options) {
                val on = value == selected
                Box(
                    Modifier.minimumInteractiveComponentSize().heightIn(min = 34.dp).clip(K.control)
                        .background(if (on) K.AccentSubtle else K.Panel)
                        .border(1.dp, if (on) K.AccentBorder else K.BorderSubtle, K.control)
                        .clickable(role = Role.RadioButton) { onSelect(value) }
                        .padding(horizontal = K.s12),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text, style = MaterialTheme.typography.labelMedium, color = if (on) K.AccentText else K.Text)
                }
            }
        }
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = K.Accent, unfocusedBorderColor = K.Border, focusedLabelColor = K.AccentText,
    unfocusedLabelColor = K.TextMuted, cursorColor = K.Accent, focusedContainerColor = K.Panel,
    unfocusedContainerColor = K.Panel,
)

@Composable
fun TextSetting(label: String, value: String, hint: String = "", secret: Boolean = false, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(
        value = text, onValueChange = { text = it; onChange(it) }, label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        colors = fieldColors(), modifier = Modifier.fillMaxWidth().padding(vertical = K.s4),
    )
    if (hint.isNotEmpty()) Hint(hint, Modifier.padding(bottom = K.s4))
}

@Composable
fun NumberSetting(label: String, value: Int, hint: String = "", onChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text, onValueChange = { t -> text = t.filter { it.isDigit() }; text.toIntOrNull()?.let(onChange) },
        label = { Text(label) }, singleLine = true, colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = K.s4),
    )
    if (hint.isNotEmpty()) Hint(hint, Modifier.padding(bottom = K.s4))
}

// ============================================================================ motion
/** True when "Remove animations" is on in Android's accessibility settings: keep fades, drop movement. */
@Composable
fun reducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember {
        runCatching { AndroidSettings.Global.getFloat(ctx.contentResolver, AndroidSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}
