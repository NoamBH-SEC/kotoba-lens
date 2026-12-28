package com.kotobalens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.kotobalens.ui.*
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch

/** Settings > Privacy: places where the clip pauses itself, and face blurring. */
@Composable
fun PrivacySettings(s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes (switches update at once)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var places by remember { mutableStateOf(com.kotobalens.privacy.PrivacyGuard.places(s)) }
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        msg = if (com.kotobalens.privacy.PrivacyGuard.hasPermission(ctx)) "Location allowed. Tap Pause here again." else "Location wasn't allowed."
    }
    Group { SwitchRow("Blur faces", "In photos, before they are sent or saved. Not in videos", s.blurFaces) { s.blurFaces = it } }
    val problem by AppState.privacyProblem.collectAsState()
    if (problem.isNotEmpty()) Panel(Modifier.padding(top = K.s12)) { Text(problem, style = MaterialTheme.typography.bodyMedium, color = K.Red) }
    Group("Private places", footer = "The clip pauses there by itself and resumes when you leave, unless you paused it. Places stay on this phone.") {
        if (places.isEmpty()) ListRow("None yet")
        for (p in places) ListRow(p.name, sub = "Within ${p.radius} m", trailing = { TextButton(onClick = {
            places = places - p; com.kotobalens.privacy.PrivacyGuard.savePlaces(s, places)
        }) { Text("Remove") } })
    }
    Group("Add where you are now") { GroupItem {
    OutlinedTextField(name, { name = it }, label = { Text("Name, like Gym") }, singleLine = true, shape = K.control,
        colors = fieldColors(), modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = {
        if (!com.kotobalens.privacy.PrivacyGuard.hasPermission(ctx)) {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return@OutlinedButton
        }
        msg = "Finding where you are…"
        scope.launch {
            val loc = com.kotobalens.privacy.PrivacyGuard.currentLocation(ctx)
            if (loc == null) { msg = "Couldn't get your location. Is Location on?"; return@launch }
            places = places + com.kotobalens.privacy.Place(name.ifBlank { "Place ${places.size + 1}" }, loc.latitude, loc.longitude)
            com.kotobalens.privacy.PrivacyGuard.savePlaces(s, places)
            name = ""
            msg = "Added. The clip will pause within about 150 m of here."
            NarratorService.instance?.let { svc -> svc.goForeground(svc.currentNotification()) }
        }
    }, modifier = Modifier.padding(top = K.s8)) { Text("Pause here") }
    if (msg.isNotEmpty()) Hint(msg, Modifier.padding(top = K.s8))
    } }
}
