package com.kotobalens.ui

import android.provider.Settings as AndroidSettings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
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
 * other actions (filled grey). Ghost: low-key actions (text only). Danger: deletes (grey, red text).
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
    val rest = when (kind) { Kind.Primary -> K.Accent; Kind.Secondary, Kind.Danger -> K.ElementBg; Kind.Ghost -> Color.Transparent }
    val down = when (kind) { Kind.Primary -> K.AccentPressed; Kind.Danger -> K.RedSubtle; else -> K.Active }
    val bg by animateColorAsState(if (pressed && enabled) down else rest, tween(150), label = "bg")
    val fg = when (kind) { Kind.Primary -> K.OnAccent; Kind.Danger -> K.Red; Kind.Ghost -> K.AccentText; Kind.Secondary -> K.Text }
    val edge = if (focused) K.AccentText else Color.Transparent
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 44.dp)
            .clip(K.control)
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, edge, K.control)
            .clickable(interaction, indication = null, enabled = enabled && !loading, role = Role.Button) { onClick() }
            .padding(horizontal = if (kind == Kind.Ghost) 12.dp else 18.dp, vertical = 6.dp),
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
    Text(text, style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
        modifier = Modifier.padding(start = K.s16, top = 24.dp, bottom = K.s8)
            .then(if (anchors != null) Modifier.onGloballyPositioned { anchors[text] = it.positionInParent().y.toInt() } else Modifier))
}

/** The big title at the top of each tab, with Settings on the right. */
@Composable
fun ScreenHeader(text: String, settings: Boolean = true, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = K.s4, top = K.s16, bottom = K.s12), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        trailing()
        if (settings) IconAction(KIcons.Gear, "Settings", { com.kotobalens.Nav.openSettings() })
    }
}

/** The top of a screen opened from another one: a back arrow, then its title. */
@Composable
fun SubHeader(title: String, back: String, trailing: @Composable RowScope.() -> Unit = {}, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = K.s12, bottom = K.s12), verticalAlignment = Alignment.CenterVertically) {
        IconAction(KIcons.Back, "Back to $back", onBack)
        Spacer(Modifier.width(K.s4))
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

/** "1 photo", "3 photos". */
fun counted(n: Int, one: String, many: String = one + "s") = if (n == 1) "1 $one" else "$n $many"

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
/** One block of free-form content on its own surface. For lists of rows use [Group]. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(K.panel).background(K.Panel).padding(K.s16), content = content)
}

/** True inside a [Group]: rows then bring their own side margins. */
private val LocalInGroup = staticCompositionLocalOf { false }

/**
 * Rows that belong together, on one surface, with a thin line between them (none above the first or below the last).
 * [title] sits above it and [footer], for the one thing worth explaining, below.
 */
@Composable
fun Group(title: String = "", footer: String = "", modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val lines = remember { mutableStateOf(emptyList<Int>()) }
    Column(modifier.fillMaxWidth().padding(top = if (title.isEmpty()) K.s12 else 24.dp)) {
        if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
            modifier = Modifier.padding(start = K.s16, bottom = K.s8))
        val line = K.BorderSubtle
        CompositionLocalProvider(LocalInGroup provides true) {
            Layout(content, Modifier.fillMaxWidth().clip(K.panel).background(K.Panel).drawWithContent {
                drawContent()
                val inset = 16.dp.toPx()
                for (y in lines.value) drawLine(line, Offset(inset, y.toFloat()), Offset(size.width - inset, y.toFloat()), 1.dp.toPx())
            }) { rows, c ->
                val placed = rows.map { it.measure(Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)) }
                var y = 0
                val ys = ArrayList<Int>()
                for (p in placed) { if (p.height > 0 && y > 0) ys.add(y); y += p.height }
                if (lines.value != ys) lines.value = ys
                layout(c.maxWidth, y) { var top = 0; for (p in placed) { p.place(0, top); top += p.height } }
            }
        }
        if (footer.isNotEmpty()) Hint(footer, Modifier.padding(start = K.s16, end = K.s16, top = K.s8))
    }
}

/** Side margin for a row: inside a group it's the row's own, elsewhere the screen already has one. */
@Composable
private fun rowPadding(vertical: androidx.compose.ui.unit.Dp = 12.dp) =
    Modifier.padding(horizontal = if (LocalInGroup.current) K.s16 else 0.dp, vertical = vertical)

/** Free-form content as one row of a [Group]. */
@Composable
fun GroupItem(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalInGroup provides false) {
        Column(modifier.fillMaxWidth().padding(horizontal = K.s16, vertical = 14.dp), content = content)
    }
}

/** A row that opens something, shows a value, or both. */
@Composable
fun ListRow(title: String, sub: String = "", value: String = "", icon: ImageVector? = null, danger: Boolean = false, chevron: Boolean = true,
            enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClickLabel = title, role = Role.Button) { onClick() } else Modifier)
        .alpha(if (enabled) 1f else 0.45f).then(rowPadding()), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, Modifier.size(22.dp), tint = if (danger) K.Red else K.Solid); Spacer(Modifier.width(K.s16)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = if (danger) K.Red else K.Text)
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
        }
        if (value.isNotEmpty()) Text(value, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, textAlign = TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = K.s12).widthInMax())
        trailing?.invoke()
        if (onClick != null && chevron && trailing == null) { Spacer(Modifier.width(K.s4)); Icon(KIcons.ChevronRight, null, Modifier.size(18.dp), tint = K.BorderStrong) }
    }
}

private fun Modifier.widthInMax() = this.then(Modifier.widthIn(max = 190.dp))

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
    Column(Modifier.fillMaxWidth().padding(horizontal = K.s24, vertical = K.s48), verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, textAlign = TextAlign.Center)
        if (action != null) Box(Modifier.padding(top = K.s8)) { action() }
    }
}

// ============================================================================ inputs
@Composable
fun SwitchRow(label: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .then(rowPadding(if (hint.isEmpty()) 4.dp else 10.dp)), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = K.s16)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (hint.isNotEmpty()) Hint(hint, Modifier.padding(top = 2.dp))
        }
        KSwitch(checked, null, enabled)           // (the whole row is the switch: one thing for TalkBack, not two)
    }
}

@Composable
fun KSwitch(checked: Boolean, onChange: ((Boolean) -> Unit)?, enabled: Boolean = true) =
    Switch(checked = checked, onCheckedChange = onChange, enabled = enabled, colors = SwitchDefaults.colors(
        checkedTrackColor = K.Accent, checkedThumbColor = K.OnAccent, checkedBorderColor = K.Accent,
        uncheckedTrackColor = K.ElementBg, uncheckedThumbColor = K.Solid, uncheckedBorderColor = K.Border))

/** Side by side when the options are few and short; otherwise a row that shows the choice and opens the list. */
@Composable
fun Choice(label: String, options: List<Pair<String, String>>, selected: String, sub: String = "", onSelect: (String) -> Unit) {
    if (options.size <= 4 && options.sumOf { it.second.length } <= 34 && options.maxOf { it.second.length } * options.size <= 44) {
        Column(rowPadding(if (label.isEmpty()) 8.dp else 12.dp)) {
            if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = K.s8))
            Segments(options, selected, onSelect)
            if (sub.isNotEmpty()) Hint(sub, Modifier.padding(top = K.s8))
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    ListRow(label.ifEmpty { "Choose" }, sub = sub, value = options.firstOrNull { it.first == selected }?.second ?: "",
        trailing = { Spacer(Modifier.width(K.s4)); Icon(KIcons.ChevronDown, null, Modifier.size(18.dp), tint = K.BorderStrong) }) { open = true }
    if (open) PickDialog(label, options, selected, { open = false }) { open = false; onSelect(it) }
}

/** A segmented control: one of a few, all in view. */
@Composable
fun Segments(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(K.control).background(K.ElementBg).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((value, text) in options) {
            val on = value == selected
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                .background(if (!on) Color.Transparent else if (K.dark) K.BorderStrong.copy(alpha = 0.55f) else K.Panel)
                .clickable(role = Role.RadioButton) { onSelect(value) }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(text, style = MaterialTheme.typography.labelMedium, color = if (on) K.Text else K.TextMuted, textAlign = TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Pick one from a list, in a dialog. */
@Composable
fun PickDialog(title: String, options: List<Pair<String, String>>, selected: String, onClose: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(onDismissRequest = onClose, shape = K.floating, containerColor = K.Panel,
        title = if (title.isEmpty()) null else ({ Text(title, style = MaterialTheme.typography.titleLarge) }),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((value, text) in options) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(K.control)
                    .clickable(role = Role.RadioButton) { onSelect(value) }.padding(horizontal = K.s4), verticalAlignment = Alignment.CenterVertically) {
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (value == selected) K.AccentText else K.Text, modifier = Modifier.weight(1f))
                    if (value == selected) Icon(KIcons.Check, "Chosen", Modifier.size(20.dp), tint = K.AccentText)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = K.Accent, unfocusedBorderColor = Color.Transparent, focusedLabelColor = K.AccentText,
    unfocusedLabelColor = K.TextMuted, cursorColor = K.AccentText, focusedContainerColor = K.ElementBg,
    unfocusedContainerColor = K.ElementBg, disabledContainerColor = K.ElementBg, disabledBorderColor = Color.Transparent,
    focusedPlaceholderColor = K.TextMuted, unfocusedPlaceholderColor = K.TextMuted,
)

/** A search field, the same everywhere. */
@Composable
fun SearchField(value: String, placeholder: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, singleLine = true, shape = K.control, textStyle = MaterialTheme.typography.bodyMedium,
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { Icon(KIcons.Search, null, Modifier.size(20.dp), tint = K.Solid) },
        trailingIcon = { if (value.isNotEmpty()) IconAction(KIcons.Close, "Clear", { onChange("") }) },
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = K.Accent, unfocusedBorderColor = Color.Transparent, cursorColor = K.AccentText,
            focusedContainerColor = K.Panel, unfocusedContainerColor = K.Panel, focusedPlaceholderColor = K.TextMuted, unfocusedPlaceholderColor = K.TextMuted),
        modifier = modifier.fillMaxWidth())
}

/** A setting with a typed value: the row shows it, a tap edits it in a dialog, Save keeps it. */
@Composable
fun ValueRow(label: String, value: String, shown: String = value, hint: String = "", number: Boolean = false, secret: Boolean = false,
             check: (String) -> Boolean = { true }, onSave: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ListRow(label, value = when { value.isEmpty() -> "Not set"; secret -> "Saved"; else -> shown }) { open = true }
    if (!open) return
    var text by remember { mutableStateOf(value) }
    val fine = (!number || text.toIntOrNull() != null) && check(text)
    AlertDialog(onDismissRequest = { open = false }, shape = K.floating, containerColor = K.Panel,
        title = { Text(label, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                OutlinedTextField(text, { t -> text = if (number) t.filter { it.isDigit() }.take(6) else t }, singleLine = !(!number && value.length > 40),
                    shape = K.control, colors = fieldColors(), modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else if (secret) KeyboardType.Password else KeyboardType.Text))
                if (hint.isNotEmpty()) Hint(hint, Modifier.padding(top = K.s12))
            }
        },
        confirmButton = { Button(onClick = { open = false; onSave(text.trim()) }, enabled = fine) { Text("Save") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } })
}

@Composable
fun NumberRow(label: String, value: Int, unit: String = "", hint: String = "", range: IntRange = 0..999_999, onSave: (Int) -> Unit) =
    ValueRow(label, value.toString(), if (unit.isEmpty()) "$value" else "$value $unit", hint, number = true,
        check = { it.toIntOrNull()?.let { n -> n in range } == true }) { t -> t.toIntOrNull()?.let(onSave) }

@Composable
fun TextSetting(label: String, value: String, hint: String = "", secret: Boolean = false, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(
        value = text, onValueChange = { text = it; onChange(it) }, label = { Text(label) }, singleLine = true, shape = K.control,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        colors = fieldColors(), modifier = Modifier.fillMaxWidth().padding(vertical = K.s4),
    )
    if (hint.isNotEmpty()) Hint(hint, Modifier.padding(bottom = K.s4))
}

@Composable
fun NumberSetting(label: String, value: Int, hint: String = "", onChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text, onValueChange = { t -> text = t.filter { it.isDigit() }; text.toIntOrNull()?.let(onChange) },
        label = { Text(label) }, singleLine = true, shape = K.control, colors = fieldColors(),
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
