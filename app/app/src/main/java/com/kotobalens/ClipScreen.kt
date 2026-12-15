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

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Clip")

        // ---- Status
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
                modifier = Modifier.padding(bottom = K.s8)) {
                StatusDot(if (ready) K.Green else if (conn == Conn.OFF) K.Solid else K.Amber)
                Text(when (conn) { Conn.READY -> "Connected"; Conn.PAIRING -> "Pairing"; Conn.CONNECTING -> "Connecting"
                    Conn.SCANNING -> "Looking for the clip"; Conn.OFF -> "Off" }, style = MaterialTheme.typography.titleSmall)
                if (ready) { Spacer(Modifier.width(K.s4)); WifiIcon(wifiState) }
            }
            Fact("Battery", if (battery >= 0) "$battery%  ($mv mV)" else "Not wired (two resistors, see the guide)")
            Fact("microSD card", if (sd) "In use" + (if (queued > 0) ", $queued photos waiting" else "") else "None (optional)")
            if (s.wifiPhotos) Fact("Wi-Fi photos", when (wifiState) {
                "ready" -> "On ($ip)"
                "connecting" -> "Joining the Wi-Fi…"
                "failed" -> "Couldn't join yet; trying every 10 seconds (check the name and password)"
                "unreachable" -> "The phone can't reach the clip; see the guide. Checking again every 10 seconds"
                "no network saved" -> "No network saved yet"
                else -> "Off (only on a saved network)"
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
        ClipWifiControls(ready, wifiState, ip)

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

        // ---- Updates (the app and the clip together; also in Settings -> About and updates)
        Title("Updates")
        UpdatesSection()

        Title("Earlier firmware")
        Hint("Every build is kept on GitHub. If a new firmware doesn't behave as expected, put an earlier one back.")
        if (older.isEmpty()) TextButton(onClick = {
            scope.launch { Updater(ctx).recent().onSuccess { older = it }.onFailure { AppState.update.value = it.message ?: "Couldn't load" } }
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8),
        modifier = Modifier.padding(top = K.s8)) {
        WifiIcon(if (ready) state else "off")
        Text(when {
            !ready -> "Wi-Fi: connect the clip first"
            !s.clipWifi -> "Wi-Fi: switched off"
            state == "ready" -> "On Wi-Fi" + (if (net.isNotEmpty()) " \"$net\"" else "") + (if (ip.isNotEmpty()) " ($ip)" else "")
            state == "connecting" -> "Joining Wi-Fi" + (if (net.isNotEmpty()) " \"$net\"" else "") + "…"
            state == "failed" -> "Couldn't join" + (if (net.isNotEmpty()) " \"$net\"" else "") + " (check its password in Settings)"
            state == "unreachable" -> "On Wi-Fi, but the phone can't reach it (a VPN, or a router that keeps devices apart)"
            state == "no network saved" -> "No network saved for the clip yet (Settings → The clip → Wi-Fi)"
            else -> "Not on Wi-Fi now"
        }, style = MaterialTheme.typography.bodySmall)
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
        Hint("The app can't see which Wi-Fi the phone is on: Location isn't allowed. Choose \"While using the app\" " +
            "(\"Only this time\" runs out when the app closes, and the clip then stops joining).", Modifier.padding(top = K.s8))
        OutlinedButton(onClick = { askLoc.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION)) }, modifier = Modifier.padding(top = K.s4)) { Text("Allow Location") }
    }
    if (why.isNotEmpty() && why != "Connecting…") Hint(why, Modifier.padding(top = K.s4))
    if (ready && s.clipWifi && wifi?.manual == true && state == "ready")
        Hint("Stays on Wi-Fi for 10 minutes after Connect, then only when something needs it.", Modifier.padding(top = K.s4))
}
