package com.kotobalens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.kotobalens.ui.*
import kotlinx.coroutines.delay

/** Settings → The clip → Wi-Fi: the same networks as on the Video screen, plus photos over Wi-Fi. */
@Composable
fun WifiSettings(s: Settings) {
    s.changes.collectAsState().value
    Hint("The clip joins the same Wi-Fi as your phone, by itself, on any network you've saved below. When the phone " +
        "is on mobile data, it joins the phone's hotspot (if saved). The clip has no 5 GHz: the network must offer 2.4 GHz.")
    SwitchRow("Send photos over Wi-Fi", "Full size (up to 2048×1536) and much faster than Bluetooth, whenever the clip " +
        "is on Wi-Fi. Uses more of the clip's battery.", s.wifiPhotos) { s.wifiPhotos = it; service()?.wifi?.settingsChanged() }
    ClipNetworks(s)
}

/**
 * The networks the clip knows (one list, used everywhere). The network the phone is on right now can be
 * added with just its password; the phone's hotspot is added once with its name and password (Android doesn't
 * tell apps the hotspot's details).
 */
@Composable
fun ClipNetworks(s: Settings) {
    s.changes.collectAsState().value
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3000); tick++ } }   // the phone may move to another network
    val now = remember(tick) { NarratorService.instance?.wifi?.currentSsid() }
    val nets = s.clipNetworks
    val hasLocation = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        NarratorService.instance?.wifi?.locationAllowed(); tick++
    }

    Title("Wi-Fi networks for the clip")
    SecretProblem(s, "clipNetworks")
    // The phone's current network, ready to add with one password
    when {
        !hasLocation || now == null -> {
            Hint("Android only tells apps which Wi-Fi the phone is on with Location allowed (and switched on).")
            OutlinedButton(onClick = {
                askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }, modifier = Modifier.padding(top = K.s8)) { Text("Allow Location") }
        }
        now.isEmpty() -> Hint("The phone isn't on Wi-Fi now" + (if (nets.any { it.hotspot }) ": the clip uses your hotspot." else "."))
        nets.none { it.ssid == now } -> {
            var pass by remember(now) { mutableStateOf("") }
            Panel(Modifier.padding(top = K.s8)) {
                Text("The phone is on \"$now\"", style = MaterialTheme.typography.titleSmall)
                Hint("Type its password once; the clip then joins it whenever the phone does.")
                TextSetting("Password for \"$now\"", pass, secret = true) { pass = it }
                Button(onClick = {
                    s.saveClipNet(Settings.ClipNet(now, pass))
                    service()?.wifi?.settingsChanged()
                }, enabled = pass.length >= 8 || pass.isEmpty(), modifier = Modifier.padding(top = K.s8)) {
                    Text(if (pass.isEmpty()) "Use it (no password)" else "Use this network")
                }
            }
        }
        else -> Hint("The phone is on \"$now\": the clip joins it too.")
    }

    // Saved networks
    for (n in nets) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
            Column(Modifier.weight(1f)) {
                Text(n.ssid + if (n.ssid == now) "  (the phone is on it)" else "", style = MaterialTheme.typography.bodyMedium)
                Hint(if (n.hotspot) "The phone's hotspot: used when the phone isn't on Wi-Fi" else "Used when the phone is on it")
            }
            TextButton(onClick = { s.forgetClipNet(n.ssid); service()?.wifi?.settingsChanged() }) { Text("Forget") }
        }
    }

    // The phone's hotspot (one, entered by hand)
    if (nets.none { it.hotspot }) {
        var open by remember { mutableStateOf(false) }
        if (!open) TextButton(onClick = { open = true }, modifier = Modifier.padding(top = K.s8)) { Text("Add the phone's hotspot") }
        else {
            var name by remember { mutableStateOf("") }
            var pass by remember { mutableStateOf("") }
            Hint("For video and photos away from home. On the phone: Settings → Connections → Mobile Hotspot, band 2.4 GHz.",
                Modifier.padding(top = K.s8))
            TextSetting("Hotspot name", name) { name = it }
            TextSetting("Hotspot password", pass, secret = true) { pass = it }
            Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                Button(onClick = {
                    s.saveClipNet(Settings.ClipNet(name.trim(), pass, hotspot = true)); open = false
                    service()?.wifi?.settingsChanged()
                }, enabled = name.isNotBlank() && (pass.isEmpty() || pass.length >= 8)) { Text("Save") }
                TextButton(onClick = { open = false }) { Text("Cancel") }
            }
        }
    }
}
