package com.kotobalens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
    if (Nav.clipView.value == "files") { com.kotobalens.video.ClipCardScreen("Video", onBack = { Nav.clipView.value = "video" }); return }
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
    var older by remember { mutableStateOf<List<Updater.Release>>(emptyList()) }
    var sdMsg by remember { mutableStateOf("") }
    var confirmForget by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = conn == Conn.READY

    val capturing by AppState.capturing.collectAsState()
    val running by AppState.running.collectAsState()
    var showOlder by remember { mutableStateOf(false) }
    var buttonGuide by remember { mutableStateOf(false) }
    val vmode by AppState.clipVideo.collectAsState()

    Column(Modifier.verticalScroll(Nav.clipScroll)) {
        ScreenHeader("Clip")

        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (!running) "Not connected" else when (conn) { Conn.READY -> "Connected"; Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting"
                        Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> "Bluetooth is off" }, style = MaterialTheme.typography.titleLarge)
                    Text(if (ready) "Firmware $fw" else "Press the clip's button to wake it", style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
                if (battery >= 0 && ready) Column(horizontalAlignment = Alignment.End) {
                    Text("$battery%", style = MaterialTheme.typography.titleLarge, color = if (battery <= 15) K.Red else K.Text)
                    Text("Battery", style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s16)) {
                if (!running) Button(onClick = { NarratorService.start(ctx, capture = false) }) { Text("Connect") }
                else {
                    if (!ready) OutlinedButton(onClick = { service()?.reconnect() }) { Text("Try again") }
                    OutlinedButton(onClick = { NarratorService.stop(ctx) }) { Text("Disconnect") }
                }
            }
        }

        Group {
            SwitchRow("Capture automatically", if (capturing) "Speaks about what you see by itself" else "Only when you press the button", capturing, enabled = running) {
                service()?.setCapturing(it)
            }
            ListRow("Video", value = if (vmode.startsWith("rec")) "Recording" else "", icon = null) { Nav.clipView.value = "video" }
        }

        Group("Wi-Fi") {
            SwitchRow("Clip Wi-Fi", "Used for video and full-size photos", s.clipWifi) {
                s.clipWifi = it; if (it) service()?.wifi?.retryNow() else service()?.wifi?.settingsChanged()
            }
            if (s.clipWifi) GroupItem { ClipWifiControls(ready, wifiState, ip) }
            ListRow("Networks", value = s.clipNetworks.size.let { if (it == 0) "None" else "$it saved" }) { Nav.openSettings("wifi") }
        }

        Group("Parts") {
            ListRow("Memory card", value = if (!ready) "" else if (sd) (if (queued > 0) "$queued photos waiting" else "In use") else "None",
                sub = if (sdMsg == "Checking…") "Checking…" else sdMsg, enabled = ready, chevron = false) {
                val svc = service() ?: return@ListRow
                sdMsg = "Checking…"
                svc.checkSdCard()
                scope.launch {
                    kotlinx.coroutines.delay(2500)
                    sdMsg = if (AppState.clipSdCard.value) "Card found" else "No card found"
                }
            }
            ListRow("Microphone", value = if (!ready) "" else if (mic) "Working" else "Not working")
            ListRow("Speaker", value = if (!ready) "" else if (speaker) "Fitted" else "Not fitted")
            if (ready && mv > 0) ListRow("Battery voltage", value = "${"%.2f".format(mv / 1000.0)} V")
        }

        Group("Button") {
            ListRow("What the button does", trailing = { Icon(KIcons.ChevronDown, null, Modifier.size(18.dp), tint = K.BorderStrong) }) { buttonGuide = !buttonGuide }
            if (buttonGuide) for ((press, what) in listOf("1 press" to "Look now", "2 presses" to "Repeat, or stop a reminder", "3 presses" to "Talk",
                "4 presses" to "Start or stop video", "Hold 2 seconds" to "Pause or resume", "Hold 6 seconds" to "Pair a new phone")) ListRow(press, value = what)
        }

        UpdatesSection("Updates")

        Group("Earlier firmware", footer = if (showOlder) "If a new version misbehaves, put an earlier one back." else "") {
            ListRow(if (showOlder && older.isEmpty()) "Loading…" else "Show earlier versions", trailing = { Icon(KIcons.ChevronDown, null, Modifier.size(18.dp), tint = K.BorderStrong) }) {
                showOlder = !showOlder
                if (showOlder && older.isEmpty()) scope.launch {
                    Updater(ctx).recent().onSuccess { older = it }.onFailure { showOlder = false; AppState.update.value = it.message ?: "Couldn't load" }
                }
            }
            if (showOlder) for (r in older) GroupItem {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.version, style = MaterialTheme.typography.titleSmall)
                        Text(r.date + (if (r.version == fw) ", on the clip now" else ""), style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                    }
                    if (r.version != fw) TextButton(onClick = {
                        val svc = service() ?: return@TextButton
                        val b = svc.ble ?: return@TextButton
                        svc.scope.launch { AppState.update.value = svc.updater.updateClip(b, r) { AppState.update.value = it } }
                    }, enabled = ready) { Text("Install") }
                }
                if (r.notes.isNotBlank()) Text(r.notes.replace("**", "").take(160), style = MaterialTheme.typography.bodySmall, color = K.TextMuted,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = K.s4))
            }
        }
        if (showOlder && progress.isNotEmpty() && progress != "Checking…") Hint(progress, Modifier.padding(start = K.s16, top = K.s8))

        Group("Pairing", footer = "To pair a new phone, hold the clip's button for 6 seconds until its light blinks.") {
            ListRow("Forget this clip", danger = true, chevron = false) { confirmForget = true }
        }
        Spacer(Modifier.height(K.s32))
    }

    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false }, shape = K.floating, containerColor = K.Panel,
        title = { Text("Forget this clip?") },
        text = { Text("To use it again, hold its button for 6 seconds with this app open. Your history and settings stay.") },
        confirmButton = { OutlinedButton(onClick = { confirmForget = false; service()?.forgetClip() }, danger = true) { Text("Forget") } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
    )
}

/** The clip's Wi-Fi as a small icon: green connected, amber joining, red a problem, grey off. */
@Composable
private fun WifiIcon(state: String) {
    val (icon, tint, label) = when (state) {
        "ready" -> Triple(KIcons.Wifi, K.Green, "Clip on Wi-Fi")
        "connecting" -> Triple(KIcons.Wifi, K.Amber, "Clip joining Wi-Fi")
        "failed", "unreachable" -> Triple(KIcons.WifiOff, K.Red, "Clip Wi-Fi problem")
        else -> Triple(KIcons.WifiOff, K.TextMuted, "Clip Wi-Fi off")
    }
    Icon(icon, label, Modifier.size(16.dp), tint = tint)
}

/** Clip tab: the clip's Wi-Fi now, with Connect / Disconnect and Retry. (The network list stays in Settings.) */
@Composable
private fun ClipWifiControls(ready: Boolean, state: String, ip: String) {
    val s = Settings.get(LocalContext.current)
    val net by AppState.clipWifiNetwork.collectAsState()
    var why by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val wifi = service()?.wifi
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s12)) {
        WifiIcon(if (ready) state else "off")
        Text(when {
            !ready -> "Connect the clip first"
            !s.clipWifi -> "Switched off"
            state == "ready" -> "Connected" + (if (net.isNotEmpty()) " to $net" else "")
            state == "connecting" -> "Joining Wi-Fi" + (if (net.isNotEmpty()) " \"$net\"" else "") + "…"
            state == "failed" -> "Couldn't join" + (if (net.isNotEmpty()) " \"$net\"" else "") + ". Check its password"
            state == "unreachable" -> "Joined, but the phone can't reach it. Is a VPN on?"
            state == "no network saved" -> "No network saved yet"
            else -> "Joins when it's needed"
        }, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted)
    }
    if (ready && s.clipWifi) Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
        if (state == "ready" || state == "connecting" || state == "unreachable") {
            if (wifi?.manual == true) OutlinedButton(onClick = { why = ""; wifi.disconnectNow() }) { Text("Disconnect") }
        } else OutlinedButton(onClick = {
            val w = service()?.wifi ?: return@OutlinedButton
            why = "Connecting…"
            scope.launch { why = w.retryAndExplain() }
        }, loading = why == "Connecting…") { Text("Connect to Wi-Fi") }
        if (state == "failed" || state == "unreachable" || state == "connecting")
            OutlinedButton(onClick = {
                val w = service()?.wifi ?: return@OutlinedButton
                why = "Connecting…"
                scope.launch { why = w.retryAndExplain() }
            }, icon = KIcons.Repeat, loading = why == "Connecting…") { Text("Retry") }
    }
    // Without Location, Android won't tell the app which Wi-Fi the phone is on
    val askLoc = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        service()?.wifi?.locationAllowed(); why = ""
    }
    if (ready && s.clipWifi && wifi != null && !wifi.hasLocation()) {
        Hint("To follow your phone's Wi-Fi, the app needs Location. Choose \"While using the app\".", Modifier.padding(top = K.s8))
        OutlinedButton(onClick = { askLoc.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION)) }, modifier = Modifier.padding(top = K.s4)) { Text("Allow Location") }
    }
    if (why.isNotEmpty() && why != "Connecting…") Hint(why, Modifier.padding(top = K.s4))
    if (ready && s.clipWifi && wifi?.manual == true && state == "ready")
        Hint("Stays on for 10 minutes.", Modifier.padding(top = K.s4))
}
