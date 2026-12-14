package com.kotobalens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import com.kotobalens.ui.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** Settings → Wi-Fi photos at home. */
@Composable
fun WifiSettings(s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    val ctx = LocalContext.current
    var ssid by remember { mutableStateOf(s.homeSsid) }
    var msg by remember { mutableStateOf("") }
    var nameKey by remember { mutableStateOf(0) }
    val hasLocation = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        msg = if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED) "Allowed. Tap \"Use the Wi-Fi I'm on now\"." else "Not allowed."
    }

    Hint("When your phone is on your home Wi-Fi, the clip joins it too and sends photos in full size " +
        "(up to 2048×1536, depending on the camera) over Wi-Fi, much faster than Bluetooth. Bluetooth still " +
        "carries everything else. Away from home nothing changes. Uses more of the clip's battery while on.")
    SwitchRow("Use Wi-Fi at home", "", s.wifiPhotos) { s.wifiPhotos = it }
    if (!s.wifiPhotos) return
    key(nameKey) {
        TextSetting("Home Wi-Fi name", ssid, "Must be a 2.4 GHz network (the clip can't use 5 GHz).") {
            ssid = it; s.homeSsid = it
        }
    }
    TextSetting("Home Wi-Fi password", s.homeWifiPass, "Sent to the clip over the encrypted Bluetooth link " +
        "and kept on the clip.", secret = true) { s.homeWifiPass = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            if (!hasLocation) {
                askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                return@OutlinedButton
            }
            val now = NarratorService.instance?.wifi?.currentSsid()
            msg = when (now) {
                null -> "Android didn't say the network's name. Is Location switched on?"
                "" -> "The phone isn't on Wi-Fi right now."
                else -> { s.homeSsid = now; ssid = now; nameKey++; "Set to \"$now\"." }
            }
        }) { Text("Use the Wi-Fi I'm on now") }
    }
    if (!hasLocation) Hint("Android only tells apps the Wi-Fi's name with Location allowed. Without it the clip " +
        "tries Wi-Fi on any network the phone joins, and gives up after 20 seconds if it isn't home.")
    if (msg.isNotEmpty()) Hint(msg)
}

@Composable
private fun key(k: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }
