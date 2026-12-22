package com.kotobalens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.kotobalens.ui.*
import kotlinx.coroutines.delay

/** Settings → The clip → Wi-Fi: the same networks as on the Video screen, plus photos over Wi-Fi. */
@Composable
fun WifiSettings(s: Settings) {
    s.changes.collectAsState().value
    Group(footer = "Full size and faster than Bluetooth, whenever the clip is on Wi-Fi. Uses more battery.") {
        SwitchRow("Send photos over Wi-Fi", "", s.wifiPhotos) { s.wifiPhotos = it; service()?.wifi?.settingsChanged() }
    }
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

    Group("Networks", footer = "The clip joins the Wi-Fi your phone is on, once it's saved here. It needs 2.4 GHz.") {
        for (n in nets) ListRow(n.ssid, sub = if (n.hotspot) "Your phone's hotspot, for when it isn't on Wi-Fi" else if (n.ssid == now) "Your phone is on it now" else "",
            trailing = { TextButton(onClick = { s.forgetClipNet(n.ssid); service()?.wifi?.settingsChanged() }) { Text("Forget") } })

        // The phone's current network, ready to add with one password
        when {
            !hasLocation || now == null -> GroupItem {
                Text("Android needs Location to say which Wi-Fi the phone is on.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }, modifier = Modifier.padding(top = K.s12)) { Text("Allow Location") }
            }
            now.isEmpty() -> GroupItem { Hint("The phone isn't on Wi-Fi now" + (if (nets.any { it.hotspot }) ", so the clip uses your hotspot." else ".")) }
            nets.none { it.ssid == now } -> GroupItem {
                var pass by remember(now) { mutableStateOf("") }
                Text("The phone is on \"$now\"", style = MaterialTheme.typography.bodyMedium)
                TextSetting("Its password", pass, secret = true) { pass = it }
                Button(onClick = {
                    s.saveClipNet(Settings.ClipNet(now, pass))
                    service()?.wifi?.settingsChanged()
                }, enabled = pass.length >= 8 || pass.isEmpty(), modifier = Modifier.padding(top = K.s8)) {
                    Text(if (pass.isEmpty()) "Use it (no password)" else "Use this network")
                }
            }
        }

        // The phone's hotspot (one, entered by hand)
        if (nets.none { it.hotspot }) {
            var open by remember { mutableStateOf(false) }
            if (!open) ListRow("Add the phone's hotspot") { open = true }
            else GroupItem {
                var name by remember { mutableStateOf("") }
                var pass by remember { mutableStateOf("") }
                Text("The phone's hotspot", style = MaterialTheme.typography.bodyMedium)
                Hint("In the phone's settings: Connections, Mobile Hotspot, band 2.4 GHz.", Modifier.padding(top = 2.dp, bottom = K.s8))
                TextSetting("Hotspot name", name) { name = it }
                TextSetting("Hotspot password", pass, secret = true) { pass = it }
                Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                    Button(onClick = {
                        s.saveClipNet(Settings.ClipNet(name.trim(), pass, hotspot = true)); open = false
                        service()?.wifi?.settingsChanged()
                    }, enabled = name.isNotBlank() && (pass.isEmpty() || pass.length >= 8)) { Text("Save") }
                    TextButton(onClick = { open = false }) { Text("Cancel") }
                }
            }
        }
    }
    SecretProblem(s, "clipNetworks")
}
