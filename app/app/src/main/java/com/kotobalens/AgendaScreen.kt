package com.kotobalens

import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kotobalens.assist.AlertService
import com.kotobalens.assist.Alerts
import com.kotobalens.assist.CalendarBook
import com.kotobalens.assist.Reminder
import com.kotobalens.assist.ReminderList
import com.kotobalens.assist.Reminders
import com.kotobalens.assist.Spoken
import com.kotobalens.assist.TimeWords
import com.kotobalens.assist.Voice
import com.kotobalens.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
/** Outlives the screen, so a confirmation is still said if you leave right after tapping Set. */
private val agendaScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + AppLog.errors("the agenda"))

private fun dayName(d: LocalDate, today: LocalDate = LocalDate.now()): String = when (d) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    else -> d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.getDefault()))
}

private fun countdown(ms: Long): String { val s = (ms + 999) / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** Seconds ticking while a timer runs. */
@Composable
private fun rememberNow(fast: Boolean): Long {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(fast) { while (true) { delay(if (fast) 250 else 15_000); now = System.currentTimeMillis() } }
    return now
}

/** Timers, reminders and your calendar in one place. Everything here can also be done by voice. */
@Composable
fun AgendaScreen() {
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    s.changes.collectAsState().value
    val list by Reminders.list.collectAsState()
    val ringing by Alerts.ringing.collectAsState()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Reminders.load(ctx) } }
    var timerOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Reminder?>(null) }
    var newOpen by remember { mutableStateOf(false) }
    var removed by remember { mutableStateOf<Reminder?>(null) }
    LaunchedEffect(removed) { if (removed != null) { delay(8000); removed = null } }

    /** Saves it and says so out loud, from what was saved. */
    fun set(r: TimeWords.Request, replaces: Reminder? = null) = agendaScope.launch {
        val svc = service()
        if (svc != null) svc.pipeline.assistant.addFromScreen(r, replaces?.id)
        else Voice.say(ctx, try {
            Spoken.addedAll(Reminders.add(ctx, listOf(r)).saved, LocalDateTime.now(), ZoneId.systemDefault()).also { replaces?.let { Reminders.remove(ctx, setOf(it.id)) } }
        } catch (e: Exception) { "It couldn't be saved: ${e.message}. Nothing was added." })
    }
    fun remove(r: Reminder) = agendaScope.launch {
        try { Reminders.remove(ctx, setOf(r.id)); removed = r } catch (e: Exception) { Voice.say(ctx, "It couldn't be deleted: ${e.message}. It's still set.") }
    }

    Column(Modifier.verticalScroll(Nav.agendaScroll)) {
        ScreenHeader("Agenda")
        if (ringing.isNotEmpty()) Panel(Modifier.padding(bottom = K.s12)) {
            for (r in ringing) Text(if (r.timer) Spoken.timerName(r).replaceFirstChar { it.uppercase() } + " done" else r.text, style = MaterialTheme.typography.titleLarge)
            Row(Modifier.padding(top = K.s12), horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                Button(onClick = { AlertService.finish(ctx, snooze = false) }) { Text("Done") }
                OutlinedButton(onClick = { val m = AlertService.finish(ctx, snooze = true); agendaScope.launch { Voice.say(ctx, m) } }) { Text("In 10 minutes") }
            }
        }
        val icons = androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.2f        // (with large text the words need the room)
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            OutlinedButton(onClick = { timerOpen = true }, icon = KIcons.Timer.takeIf { icons }, modifier = Modifier.weight(1f)) { Text("Timer") }
            OutlinedButton(onClick = { newOpen = true }, icon = KIcons.Bell.takeIf { icons }, modifier = Modifier.weight(1f)) { Text("Reminder") }
        }
        removed?.let { r -> Row(Modifier.fillMaxWidth().padding(top = K.s8), verticalAlignment = Alignment.CenterVertically) {
            Text(if (r.timer) "Timer cancelled" else "Reminder deleted", style = MaterialTheme.typography.bodyMedium, color = K.TextMuted, modifier = Modifier.weight(1f).padding(start = K.s4))
            TextButton(onClick = { removed = null; agendaScope.launch {
                Voice.say(ctx, try { Spoken.addedAll(Reminders.restore(ctx, listOf(r)).saved, LocalDateTime.now(), ZoneId.systemDefault()) }
                    catch (e: Exception) { "It couldn't be put back: ${e.message}." }) } }) { Text("Undo") }
        } }

        val active = list.filter { it.active }.sortedBy { it.due }
        val timers = active.filter { it.timer }
        val rest = active.filterNot { it.timer }
        if (timers.isNotEmpty()) {
            val now = rememberNow(true)
            Group("Timers") { for (r in timers) Row(Modifier.fillMaxWidth().padding(start = K.s16, end = K.s8, top = K.s12, bottom = K.s12), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(countdown((r.due - now).coerceAtLeast(0)), style = MaterialTheme.typography.displaySmall)
                    Text(r.text.ifEmpty { TimeWords.duration(r.seconds) }.replaceFirstChar { it.uppercase() } + ", ends " +
                        ReminderList.local(r.due, ZoneId.systemDefault()).format(HM), style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
                IconAction(KIcons.Close, "Cancel this timer", { remove(r) })
            } }
        }
        if (rest.isNotEmpty()) Group("Reminders") {
            for (r in rest) ReminderLine(r, onDelete = { remove(r) }) { editing = r }
        } else if (timers.isEmpty()) Group("Reminders") { GroupItem {
            Text("Nothing set", style = MaterialTheme.typography.bodyMedium)
            Hint("Say \"remind me at 6 to call Dana\" or \"set a timer for 10 minutes\".", Modifier.padding(top = 2.dp))
        } }

        CalendarSection(s)

        val done = list.filter { !it.active }.sortedByDescending { it.done }.take(5)
        if (done.isNotEmpty()) Group("Done in the last day") {
            for (r in done) ListRow(if (r.timer) Spoken.timerName(r).replaceFirstChar { it.uppercase() } else r.text.replaceFirstChar { it.uppercase() },
                value = ReminderList.local(r.done, ZoneId.systemDefault()).format(HM))
        }
        Spacer(Modifier.height(K.s32))
    }

    if (timerOpen) TimerDialog({ timerOpen = false }) { timerOpen = false; set(it) }
    if (newOpen) ReminderDialog(null, { newOpen = false }) { newOpen = false; set(it) }
    editing?.let { r -> ReminderDialog(r, { editing = null }) { editing = null; set(it, replaces = r) } }
}

/** One timer or reminder as a row: what, and when. */
@Composable
fun ReminderLine(r: Reminder, onDelete: (() -> Unit)? = null, onClick: () -> Unit) {
    val now = rememberNow(r.timer)
    val zone = ZoneId.systemDefault()
    val due = ReminderList.local(r.due, zone)
    ListRow(if (r.timer) Spoken.timerName(r).replaceFirstChar { it.uppercase() } else r.text.replaceFirstChar { it.uppercase() },
        sub = when { r.timer -> ""; r.repeat.isNotEmpty() -> TimeWords.repeats(r.repeat, LocalDateTime.parse(r.at)).replaceFirstChar { it.uppercase() }
            due.toLocalDate() == LocalDate.now() -> "" ; else -> dayName(due.toLocalDate()) },
        value = if (r.timer) countdown((r.due - now).coerceAtLeast(0)) else due.format(HM), icon = if (r.timer) KIcons.Timer else KIcons.Bell,
        trailing = if (onDelete == null) null else ({ IconAction(KIcons.Close, "Delete this reminder", onDelete) }), chevron = false, onClick = onClick)
}

@Composable
fun EventLine(e: Spoken.Event, onClick: () -> Unit) = ListRow(e.title.ifBlank { "(No title)" }, sub = e.place.lines().first(),
    value = if (e.allDay) "All day" else e.start.format(HM), icon = KIcons.Agenda, chevron = false, onClick = onClick)

@Composable
private fun CalendarSection(s: Settings) {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(CalendarBook.allowed(ctx)) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = CalendarBook.allowed(ctx); refused = !allowed }
    val said by AppState.last.collectAsState()                  // an event was just added by voice
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); tick++ } }
    LaunchedEffect(allowed) { while (!allowed) { delay(1000); allowed = CalendarBook.allowed(ctx) } }       // allowed in the phone's settings meanwhile
    if (!allowed) {
        Group("Calendar") { GroupItem {
            Text("See what's next, and add events by voice", style = MaterialTheme.typography.bodyMedium)
            Hint("Your calendar is read on this phone and never sent to the AI.", Modifier.padding(top = 2.dp))
            Button(onClick = {
                if (refused) runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName))) }
                else ask.launch(CalendarBook.PERMISSIONS)
            }, modifier = Modifier.padding(top = K.s12)) { Text(if (refused) "Open the app's permissions" else "Allow calendar") }
        } }
        return
    }
    val events by produceState<List<Spoken.Event>?>(null, tick, said, s.calendarId) {
        value = withContext(Dispatchers.IO) {
            runCatching { CalendarBook(ctx).events(LocalDateTime.now(), LocalDate.now().plusDays(8).atStartOfDay()) }.getOrDefault(emptyList())
        }
    }
    val list = events ?: return
    val open: (Spoken.Event) -> Unit = { e -> runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id)))
    } }
    if (list.isEmpty()) Group("Calendar") { GroupItem { Text("Nothing in the next 7 days", style = MaterialTheme.typography.bodyMedium) } }
    else list.groupBy { maxOf(it.start.toLocalDate(), LocalDate.now()) }.toSortedMap().forEach { (d, l) ->
        Group(dayName(d)) { for (e in l) EventLine(e) { open(e) } }
    }
    TextButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)) } }, icon = KIcons.Plus,
        modifier = Modifier.padding(top = K.s4)) { Text("New event") }
}

/** Pick a length, or type one. */
@Composable
private fun TimerDialog(onClose: () -> Unit, onSet: (TimeWords.Request.Timer) -> Unit) {
    var minutes by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onClose, shape = K.floating, containerColor = K.Panel,
        title = { Text("New timer", style = MaterialTheme.typography.titleLarge) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            for (row in listOf(listOf(1, 3, 5, 10), listOf(15, 20, 30, 60))) Row(Modifier.fillMaxWidth().padding(bottom = K.s8), horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                for (m in row) { val on = minutes == "$m"
                    Box(Modifier.weight(1f).height(52.dp).clip(K.control).background(if (on) K.Accent else K.ElementBg).clickable { minutes = "$m" }, contentAlignment = Alignment.Center) {
                        Text("$m", style = MaterialTheme.typography.titleMedium, color = if (on) K.OnAccent else K.Text) } }
            }
            OutlinedTextField(minutes, { t -> minutes = t.filter { it.isDigit() }.take(4) }, label = { Text("Minutes") }, singleLine = true, shape = K.control, colors = fieldColors(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(name, { name = it }, label = { Text("Name (optional)") }, singleLine = true, shape = K.control, colors = fieldColors(), modifier = Modifier.fillMaxWidth().padding(top = K.s8))
        } },
        confirmButton = { Button(onClick = { onSet(TimeWords.Request.Timer(minutes.toLong() * 60, name.trim())) }, enabled = minutes.toIntOrNull()?.let { it in 1..1440 } == true) { Text("Start") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

/** A new reminder, or [old] to change. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderDialog(old: Reminder?, onClose: () -> Unit, onSet: (TimeWords.Request.Reminder) -> Unit) {
    val zone = ZoneId.systemDefault()
    val start = remember { old?.let { ReminderList.local(it.due, zone) } ?: LocalDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0) }
    var text by remember { mutableStateOf(old?.text ?: "") }
    var date by remember { mutableStateOf(start.toLocalDate()) }
    var time by remember { mutableStateOf(start.toLocalTime().withSecond(0).withNano(0)) }
    var repeat by remember { mutableStateOf(old?.repeat ?: "") }
    var pick by remember { mutableStateOf("") }
    val at = date.atTime(time)
    val future = at.isAfter(LocalDateTime.now())
    AlertDialog(onDismissRequest = onClose, shape = K.floating, containerColor = K.Panel,
        title = { Text(if (old == null) "New reminder" else "Change reminder", style = MaterialTheme.typography.titleLarge) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(text, { text = it }, label = { Text("Remind me to") }, shape = K.control, colors = fieldColors(), maxLines = 3, modifier = Modifier.fillMaxWidth().padding(bottom = K.s4))
            ListRow("Date", value = dayName(date)) { pick = "date" }
            ListRow("Time", value = time.format(HM)) { pick = "time" }
            Choice("Repeat", listOf("" to "Never", "daily" to "Every day", "weekdays" to "Every weekday", "weekly" to "Every week", "monthly" to "Every month"), repeat) { repeat = it }
            if (!future && repeat.isEmpty()) Text("That time has passed.", style = MaterialTheme.typography.bodySmall, color = K.Red)
        } },
        confirmButton = { Button(onClick = {
            onSet(TimeWords.Request.Reminder(if (future) at else TimeWords.nextAfter(at, repeat, LocalDateTime.now()), text.trim(), repeat))
        }, enabled = text.isNotBlank() && (future || repeat.isNotEmpty())) { Text("Set") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
    if (pick == "date") {
        val today = LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val st = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today })
        DatePickerDialog(onDismissRequest = { pick = "" }, colors = DatePickerDefaults.colors(containerColor = K.Panel),
            confirmButton = { TextButton(onClick = { st.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }; pick = "" }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { pick = "" }) { Text("Cancel") } }) {
            DatePicker(st, colors = DatePickerDefaults.colors(containerColor = K.Panel, selectedDayContainerColor = K.Accent, selectedDayContentColor = K.OnAccent,
                todayDateBorderColor = K.AccentText, todayContentColor = K.AccentText))
        }
    }
    if (pick == "time") {
        val st = rememberTimePickerState(time.hour, time.minute, is24Hour = true)
        AlertDialog(onDismissRequest = { pick = "" }, shape = K.floating, containerColor = K.Panel, text = { TimePicker(st, colors = TimePickerDefaults.colors(
            clockDialColor = K.ElementBg, selectorColor = K.Accent, timeSelectorSelectedContainerColor = K.AccentSubtle, timeSelectorSelectedContentColor = K.AccentText,
            timeSelectorUnselectedContainerColor = K.ElementBg, containerColor = K.Panel)) },
            confirmButton = { TextButton(onClick = { time = LocalTime.of(st.hour, st.minute); pick = "" }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { pick = "" }) { Text("Cancel") } })
    }
}
