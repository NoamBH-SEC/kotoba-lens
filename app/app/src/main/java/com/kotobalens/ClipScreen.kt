package com.kotobalens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kotobalens.AppState.Conn
import com.kotobalens.ota.Updater
import com.kotobalens.ui.*
import kotlinx.coroutines.launch

/**
 * The Clip tab: everything about the device itself, laid out like a device page in Android settings.
 * Status first, everyday actions next, then the button guide, firmware, and pairing (with the one
 * destructive action, Forget, last and behind a confirmation).
 */
@Composable
fun ClipScreen() {
    if (Nav.clipView.value == "video") { com.kotobalens.video.VideoScreen(onBack = { Nav.clipView.value = "main" }); return }
    val ctx = LocalContext.current
    val s = Settings.get(ctx)
    s.changes.collectAsState().value          // redraw when a setting changes
    val conn by AppState.conn.collectAsState()
    val fw by AppState.clipFirmware.collectAsState()
    val battery by AppState.battery.collectAsState()
    val mv by AppState.batteryMv.collectAsState()
    val speaker by AppState.clipHasSpeaker.collectAsState()
    val mic by AppState.clipHasMic.collectAsState()
    val sd by AppState.clipSdCard.collectAsState()
    val queued by AppState.clipQueued.collectAsState()
    val wifiState by AppState.clipWifi.collectAsState()
    val ip by AppState.clipIp.collectAsState()
    val progress by AppState.update.collectAsState()
    var release by remember { mutableStateOf<Updater.Release?>(null) }
    var older by remember { mutableStateOf<List<Updater.Release>>(emptyList()) }
    var sdMsg by remember { mutableStateOf("") }
    var confirmForget by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = conn == Conn.READY

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Clip")

        // ---- Status
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
                modifier = Modifier.padding(bottom = K.s8)) {
                StatusDot(if (ready) K.Green else if (conn == Conn.OFF) K.Solid else K.Amber)
                Text(when (conn) { Conn.READY -> "Connected"; Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting"
                    Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> "Off" }, style = MaterialTheme.typography.titleSmall)
            }
            Fact("Battery", if (battery >= 0) "$battery%  ($mv mV)" else "Not wired (two resistors, see the guide)")
            Fact("microSD card", if (sd) "In use" + (if (queued > 0) ", $queued photos waiting" else "") else "None (optional)")
            if (s.wifiPhotos) Fact("Wi-Fi photos", when (wifiState) {
                "ready" -> "On ($ip)"
                "connecting" -> "Joining your Wi-Fi…"
                "failed" -> "Couldn't join; check the name and password. Tries again in 30 minutes"
                "unreachable" -> "The phone can't reach the clip; see the guide. Tries again in 30 minutes"
                "no network saved" -> "No network saved yet"
                else -> "Off (only on your home Wi-Fi)"
            })
            Fact("Speaker", if (speaker) "Fitted" else "Not fitted")
            Fact("Microphone", if (mic) "Working" else "Off")
            Fact("Firmware", fw.ifEmpty { "Unknown until connected" }, mono = fw.isNotEmpty())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                sdMsg = "Checking…"
                svc.checkSdCard()
                scope.launch {
                    kotlinx.coroutines.delay(2500)
                    sdMsg = if (AppState.clipSdCard.value) "Card found" +
                        (AppState.clipQueued.value.takeIf { it > 0 }?.let { ", $it photos waiting (sending now)" } ?: "")
                    else "No card found. The clip also checks by itself every 3 hours and when the phone connects."
                }
            }, enabled = ready, loading = sdMsg == "Checking…") { Text("Check microSD card now") }
            if (!ready) OutlinedButton(onClick = { service()?.reconnect() }) { Text("Reconnect") }
        }
        if (sdMsg.isNotEmpty() && sdMsg != "Checking…") Hint(sdMsg, Modifier.padding(top = K.s4))

        SwitchRow("Clip Wi-Fi", if (s.clipWifi) "The clip joins Wi-Fi when it's useful: Wi-Fi photos at home, and the " +
            "Video screen (home Wi-Fi or your hotspot)." else "Off: the clip never joins Wi-Fi. Everything goes over Bluetooth.",
            s.clipWifi) { s.clipWifi = it; if (it) service()?.wifi?.retryNow() else service()?.wifi?.settingsChanged() }

        // ---- Video
        Title("Video")
        val vmode by AppState.clipVideo.collectAsState()
        Hint(if (vmode.startsWith("rec")) "Recording on the clip's card now." else
            "Record 960×540 video with sound on the clip's card, watch live, and make 720p MP4s (optionally smoothed to 60 fps).")
        Button(onClick = { Nav.clipView.value = "video" }, modifier = Modifier.padding(top = K.s8)) { Text("Open Video") }

        // ---- Button guide
        Title("The clip's button")
        for ((press, what) in listOf("1 press" to "Describe now", "2 presses" to "Repeat, or hear the quiz answer",
            "3 presses" to "Talk to it", "4 presses" to "Start or stop video (needs a card)", "Hold 2 s" to "Pause or resume",
            "Hold 6 s" to "Let a new phone pair")) {
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(press, style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.width(88.dp))
                Text(what, style = MaterialTheme.typography.bodySmall)
            }
        }
        Hint("Clip settings (camera, away mode, Wi-Fi, parts) are in Settings → The clip.", Modifier.padding(top = K.s8))

        // ---- Firmware
        Title("Firmware")
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
            OutlinedButton(onClick = {
                val svc = service() ?: return@OutlinedButton
                AppState.update.value = "Checking…"
                scope.launch {
                    svc.updater.latest().onSuccess { release = it; AppState.update.value = "" }
                        .onFailure { AppState.update.value = it.message ?: "Couldn't check" }
                }
            }, loading = progress == "Checking…") { Text("Check for updates") }
            release?.let { r ->
                val clipOld = fw.isEmpty() || Updater.newer(r.version, fw)
                if (clipOld) Button(onClick = {
                    val svc = service() ?: return@Button
                    val b = svc.ble ?: return@Button
                    svc.scope.launch { AppState.update.value = svc.updater.updateClip(b, r) { AppState.update.value = it } }
                }, enabled = ready) { Text("Install ${r.version}") }
            }
        }
        release?.let { r ->
            if (fw.isNotEmpty() && !Updater.newer(r.version, fw)) Hint("The clip has the newest firmware.", Modifier.padding(top = K.s8))
            else {
                if (r.notes.isNotBlank()) Hint("What's new:\n" + r.notes.take(600), Modifier.padding(top = K.s8))
                Hint("Keep the clip charged and near the phone; it takes about a minute.", Modifier.padding(top = K.s4))
            }
        }
        if (progress.isNotEmpty() && progress != "Checking…") Text(progress, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = K.s8))
        Hint("App updates are in Settings → About and updates.", Modifier.padding(top = K.s8))

        Title("Earlier firmware")
        Hint("Every build is kept on GitHub. If a new firmware doesn't behave as expected, put an earlier one back.")
        if (older.isEmpty()) TextButton(onClick = {
            val svc = service() ?: return@TextButton
            scope.launch { svc.updater.recent().onSuccess { older = it }.onFailure { AppState.update.value = it.message ?: "Couldn't load" } }
        }, modifier = Modifier.padding(top = K.s4)) { Text("Show earlier versions") }
        for (r in older) {
            Panel(Modifier.padding(vertical = K.s4)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.version, style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
                    Text("  ·  " + r.date + (if (r.version == fw) "  ·  on the clip now" else ""),
                        style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
                if (r.notes.isNotBlank()) Hint(r.notes.take(400), Modifier.padding(vertical = K.s4))
                if (r.version != fw) OutlinedButton(onClick = {
                    val svc = service() ?: return@OutlinedButton
                    val b = svc.ble ?: return@OutlinedButton
                    svc.scope.launch { AppState.update.value = svc.updater.updateClip(b, r) { AppState.update.value = it } }
                }, enabled = ready) { Text("Put this version on the clip") }
            }
        }

        // ---- Pairing (destructive action last)
        Title("Pairing")
        Hint("The first time, the clip pairs by itself while this app is open. To pair a new phone, hold the clip's " +
            "button for 6 seconds until the light blinks.")
        OutlinedButton(onClick = { confirmForget = true }, danger = true, modifier = Modifier.padding(top = K.s8)) {
            Text("Forget this clip")
        }
        Spacer(Modifier.height(K.s32))
    }

    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false },
        title = { Text("Forget this clip?") },
        text = { Text("The phone disconnects and forgets the clip. To use it again, hold its button for 6 seconds " +
            "and keep this app open. Your history and settings stay.") },
        confirmButton = { OutlinedButton(onClick = { confirmForget = false; service()?.forgetClip() }, danger = true) { Text("Forget") } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Fact(label: String, value: String, mono: Boolean = false) {
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.width(112.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontFamily = if (mono) FontFamily.Monospace else null)
    }
}
