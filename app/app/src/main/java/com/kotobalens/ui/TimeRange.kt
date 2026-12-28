package com.kotobalens.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

/**
 * A time range picked as a preset (last 10 minutes … last month, everything) or as a custom
 * date-and-time range. Used wherever the app asks "which time?".
 */
class RangeState(preset: String = "1d") {
    var preset by mutableStateOf(preset)
    /** When a preset was picked: "last hour" means the hour before this moment. */
    var now by mutableLongStateOf(System.currentTimeMillis())
    var customFrom by mutableLongStateOf(startOfToday())
    var customTo by mutableLongStateOf(System.currentTimeMillis())

    fun choose(p: String) { preset = p; now = System.currentTimeMillis() }

    val from: Long get() = when (preset) {
        "all" -> 0L
        "custom" -> minOf(customFrom, customTo)
        else -> now - (PRESETS.firstOrNull { it.id == preset }?.ms ?: 86_400_000L)
    }
    val to: Long get() = when (preset) {
        "all" -> Long.MAX_VALUE
        "custom" -> maxOf(customFrom, customTo)
        else -> now + 1
    }
    val isAll get() = preset == "all"

    val label: String get() = when (preset) {
        "all" -> "everything"
        "custom" -> customLabel(from, to)
        else -> "the " + (PRESETS.firstOrNull { it.id == preset }?.name ?: "last day").lowercase()
    }
    val fileLabel: String get() = when (preset) {
        "all" -> "everything"
        "custom" -> file.format(Date(from)) + "_to_" + file.format(Date(to))
        else -> "last_" + preset + "_to_" + file.format(Date(now))
    }

    class Preset(val id: String, val name: String, val ms: Long)
    companion object {
        val PRESETS = listOf(
            Preset("10m", "Last 10 minutes", 10 * 60_000L), Preset("30m", "Last 30 minutes", 30 * 60_000L),
            Preset("1h", "Last hour", 3_600_000L), Preset("12h", "Last 12 hours", 12 * 3_600_000L),
            Preset("1d", "Last day", 86_400_000L), Preset("1w", "Last week", 7 * 86_400_000L),
            Preset("1mo", "Last month", 30 * 86_400_000L),
        )
        /** Whole days by their dates ("5 Dec 2026", "5 Dec 2026 to 7 Dec 2026"), anything else with the times. */
        fun customLabel(from: Long, to: Long): String {
            val a = Instant.ofEpochMilli(from).atZone(ZoneId.systemDefault()); val b = Instant.ofEpochMilli(to).atZone(ZoneId.systemDefault())
            if (from < to && a.toLocalTime() == LocalTime.MIDNIGHT && b.toLocalTime() == LocalTime.MIDNIGHT) {
                val day = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
                val last = b.toLocalDate().minusDays(1)
                return a.format(day) + if (last == a.toLocalDate()) "" else " to " + last.format(day)
            }
            return "${fmt.format(Date(from))} to ${fmt.format(Date(to))}"
        }
        /** The whole day that [at] is in: from its midnight up to the next one, which isn't part of it. */
        fun wholeDay(at: Long): Pair<Long, Long> {
            val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
            fun midnight(d: LocalDate) = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            return midnight(d) to midnight(d.plusDays(1))
        }
        private val fmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
        private val file = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US)
        fun startOfToday() = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}

@Composable
fun rememberRangeState(preset: String = "1d") = remember { RangeState(preset) }

/** Presets on a scroll wheel, plus "Everything" and "Choose dates", which shows From and To with date and time pickers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeRangePicker(state: RangeState, label: String = "Time", allowAll: Boolean = true) {
    val options = RangeState.PRESETS.map { it.id to it.name } +
        (if (allowAll) listOf("all" to "Everything") else emptyList()) + ("custom" to "Choose dates")
    var open by remember { mutableStateOf(false) }
    Group { ListRow(label, value = options.first { it.first == state.preset }.second,
        trailing = { androidx.compose.material3.Icon(KIcons.ChevronDown, null, Modifier.padding(start = K.s4).size(18.dp), tint = K.BorderStrong) }) { open = true } }
    if (open) PickDialog(label, options, state.preset, { open = false }) { open = false; state.choose(it) }
    if (state.preset != "custom") return

    var editing by remember { mutableStateOf("") }          // "fromDate", "fromTime", "toDate", "toTime"
    val dayFmt = remember { SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault()) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    Column(Modifier.padding(bottom = K.s8), verticalArrangement = Arrangement.spacedBy(K.s4)) {
        for ((which, value) in listOf("from" to state.customFrom, "to" to state.customTo)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                Text(if (which == "from") "From" else "To", style = MaterialTheme.typography.labelMedium,
                    color = K.TextMuted, modifier = Modifier.width(44.dp))
                OutlinedButton(onClick = { editing = which + "Date" }) { Text(dayFmt.format(Date(value))) }
                OutlinedButton(onClick = { editing = which + "Time" }) { Text(timeFmt.format(Date(value))) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            TextButton(onClick = {   // the whole of the "From" day
                RangeState.wholeDay(state.customFrom).let { state.customFrom = it.first; state.customTo = it.second }
            }) { Text("Whole day") }
            TextButton(onClick = { state.customTo = System.currentTimeMillis() }) { Text("To now") }
        }
    }

    val zone = ZoneId.systemDefault()
    fun current() = if (editing.startsWith("from")) state.customFrom else state.customTo
    fun set(v: Long) { if (editing.startsWith("from")) state.customFrom = v else state.customTo = v }

    if (editing.endsWith("Date")) {
        val local = Instant.ofEpochMilli(current()).atZone(zone)
        // The date picker works in UTC midnights
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = local.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { editing = "" },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { utc ->
                        val d = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate()
                        set(d.atTime(local.toLocalTime()).atZone(zone).toInstant().toEpochMilli())
                    }
                    editing = ""
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { editing = "" }) { Text("Cancel") } },
            colors = DatePickerDefaults.colors(containerColor = K.Panel),
        ) {
            DatePicker(picker, colors = DatePickerDefaults.colors(
                containerColor = K.Panel, selectedDayContainerColor = K.Accent, selectedDayContentColor = K.OnAccent,
                todayDateBorderColor = K.Accent, todayContentColor = K.AccentText,
            ))
        }
    } else if (editing.endsWith("Time")) {
        val local = Instant.ofEpochMilli(current()).atZone(zone)
        val picker = rememberTimePickerState(local.hour, local.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { editing = "" },
            containerColor = K.Panel,
            title = { Text(if (editing.startsWith("from")) "From" else "To") },
            text = {
                TimePicker(picker, colors = TimePickerDefaults.colors(
                    clockDialColor = K.ElementBg, selectorColor = K.Accent,
                    timeSelectorSelectedContainerColor = K.AccentSubtle, timeSelectorSelectedContentColor = K.AccentText,
                    timeSelectorUnselectedContainerColor = K.ElementBg, containerColor = K.Panel,
                ))
            },
            confirmButton = {
                TextButton(onClick = {
                    set(local.toLocalDate().atTime(LocalTime.of(picker.hour, picker.minute)).atZone(zone).toInstant().toEpochMilli())
                    editing = ""
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { editing = "" }) { Text("Cancel") } },
        )
    }
}

/**
 * Picks one day (for daily things: the journal and the summary). Today, Yesterday, a calendar,
 * and arrows to step a day back or forward. [day] is "yyyy-MM-dd".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayPicker(day: String, onDay: (String) -> Unit) {
    val today = LocalDate.now()
    val date = runCatching { LocalDate.parse(day) }.getOrDefault(today)
    var open by remember { mutableStateOf(false) }
    val nice = remember(day) {
        when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault()).format(date)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
        IconAction(KIcons.Back, "Day before", { onDay(date.minusDays(1).toString()) })
        Text(nice, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f)
            .clip(K.control).clickable(onClickLabel = "Pick a day") { open = true }.padding(vertical = 10.dp))
        IconAction(KIcons.ChevronRight, "Day after", { onDay(date.plusDays(1).toString()) }, enabled = date < today)
    }
    if (open) {
        val todayUtc = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtc
            })
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { onDay(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
                    open = false
                }) { Text("Show") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
            colors = DatePickerDefaults.colors(containerColor = K.Panel),
        ) {
            DatePicker(picker, colors = DatePickerDefaults.colors(
                containerColor = K.Panel, selectedDayContainerColor = K.Accent, selectedDayContentColor = K.OnAccent,
                todayDateBorderColor = K.Accent, todayContentColor = K.AccentText,
            ))
        }
    }
}
