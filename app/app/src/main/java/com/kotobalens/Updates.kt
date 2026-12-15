package com.kotobalens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import com.kotobalens.ota.Updater
import com.kotobalens.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The newest release, shared so a check on the Clip tab also shows in Settings and back. */
private val latestRelease = mutableStateOf<Updater.Release?>(null)
/** When the last check finished (HH:mm), so a check that finds nothing new still shows it ran. */
private val checkedAt = mutableStateOf("")

/**
 * Update checks and app downloads run here, not in the screen's scope: leaving the screen mid-check used to
 * cancel the check and leave the button spinning ("Checking…") until the app restarted. They also don't need
 * the background service, which isn't running after Disconnect (the button used to do nothing then).
 */
private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
private var checkJob: Job? = null

private fun checkForUpdates(ctx: android.content.Context) {
    if (checkJob?.isActive == true) return
    AppState.update.value = "Checking…"
    checkJob = updateScope.launch {
        try {
            Updater(ctx.applicationContext).latest()
                .onSuccess {
                    latestRelease.value = it
                    checkedAt.value = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                    AppState.update.value = ""
                }
                .onFailure { AppState.update.value = it.message ?: "Couldn't check" }
        } finally {
            if (AppState.update.value == "Checking…") AppState.update.value = ""
        }
    }
}

/**
 * App and clip updates together: one check, then a row for the app and a row for the clip, each with its own
 * Install button. Shown on the Clip tab and in Settings → About and updates.
 */
@Composable
fun UpdatesSection() {
    val ctx = LocalContext.current
    val progress by AppState.update.collectAsState()
    val fw by AppState.clipFirmware.collectAsState()
    val conn by AppState.conn.collectAsState()
    val ready = conn == AppState.Conn.READY
    val release = latestRelease.value
    val appVersion = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    val appOld = release != null && Updater.newer(release.version, appVersion)
    val clipOld = release != null && (fw.isEmpty() || Updater.newer(release.version, fw))

    @Composable
    fun Line(label: String, have: String, status: String, install: (@Composable () -> Unit)?) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text(have, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
            }
            install?.invoke()
        }
    }

    val upToDate = "Up to date" + if (checkedAt.value.isNotEmpty()) " (checked ${checkedAt.value})" else ""
    Line("App", appVersion, when { release == null -> ""; appOld -> "${release.version} is out"; else -> upToDate },
        if (appOld) ({
            Button(onClick = {
                val r = latestRelease.value ?: return@Button
                val app = ctx.applicationContext
                updateScope.launch { AppState.update.value = Updater(app).updateApp(r) { AppState.update.value = it } }
            }) { Text("Install ${release!!.version}") }
        }) else null)
    Line("Clip firmware", fw.ifEmpty { "Unknown until connected" },
        when { release == null -> ""; clipOld && fw.isNotEmpty() -> "${release.version} is out"; clipOld -> ""; else -> upToDate },
        if (clipOld) ({
            Button(onClick = {
                val svc = service() ?: return@Button
                val b = svc.ble ?: return@Button
                val r = latestRelease.value ?: return@Button
                svc.scope.launch { AppState.update.value = svc.updater.updateClip(b, r) { AppState.update.value = it } }
            }, enabled = ready) { Text("Install ${release!!.version}") }
        }) else null)
    // Progress (downloading 45%…) straight under the Install buttons, where you just tapped, not after the changes
    if (progress.isNotEmpty() && progress != "Checking…") Text(progress, style = MaterialTheme.typography.bodySmall,
        color = K.AccentText, modifier = Modifier.padding(top = K.s4))

    Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
        OutlinedButton(onClick = { checkForUpdates(ctx) }, loading = progress == "Checking…") { Text("Check for updates") }
    }
    if (release != null && (appOld || clipOld)) {
        if (release.notes.isNotBlank()) Hint("What's new:\n" + release.notes.take(600), Modifier.padding(top = K.s8))
        if (clipOld) Hint(if (ready) "The clip update goes over Bluetooth in about a minute; keep the clip charged and near the phone."
            else "Connect the clip to install its update.", Modifier.padding(top = K.s4))
        if (appOld && clipOld) Hint("Update both: the app first, then the clip.", Modifier.padding(top = K.s4))
    }
}
