package com.kotobalens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.kotobalens.ota.Updater
import com.kotobalens.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The newest release, shared so a check on the Clip tab also shows in Settings and back. */
internal val latestRelease = mutableStateOf<Updater.Release?>(null)
/** When the last check finished (HH:mm), so a check that finds nothing new still shows it ran. */
private val checkedAt = mutableStateOf("")

/**
 * Update checks and app downloads run here, not in the screen's scope: leaving the screen mid-check used to
 * cancel the check and leave the button spinning ("Checking…") until the app restarted. They also don't need
 * the background service, which isn't running after Disconnect (the button used to do nothing then).
 */
private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + AppLog.errors("an update"))
private var checkJob: Job? = null

private var quietAt = 0L

/** Looks for a new release when the app is opened, without saying so. Home shows what it finds ([UpdateCard]). */
internal fun checkQuietly(ctx: android.content.Context) {
    val now = android.os.SystemClock.elapsedRealtime()
    if (Settings.get(ctx).githubRepo.isBlank() || quietAt != 0L && now - quietAt < 2 * 60_000) return
    quietAt = now
    checkForUpdates(ctx, quiet = true)
}

private fun checkForUpdates(ctx: android.content.Context, quiet: Boolean = false) {
    if (!quiet) AppState.update.value = CHECKING
    if (checkJob?.isActive == true) return                 // (a quiet one that is running answers this one too)
    checkJob = updateScope.launch {
        try {
            Updater(ctx.applicationContext).latest()
                .onSuccess {
                    latestRelease.value = it
                    checkedAt.value = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                }
                .onFailure {
                    if (AppState.update.value == CHECKING) AppState.update.value = it.message ?: "Couldn't check"
                    else AppState.log("Update check: ${it.message ?: it}")
                }
        } finally {
            if (AppState.update.value == CHECKING) AppState.update.value = ""
        }
    }
}
private const val CHECKING = "Checking…"

private fun appVersion(ctx: android.content.Context) = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

/** Downloads the new app and opens Android's installer. */
private fun installApp(ctx: android.content.Context) {
    val r = latestRelease.value ?: return
    if (!AppState.updating.compareAndSet("", "app")) return
    updateScope.launch {
        AppState.update.value = try { Updater(ctx.applicationContext).updateApp(r) { AppState.update.value = it } }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; "The update didn't start: ${e.message}" }
            finally { AppState.updating.value = "" }
    }
}

/**
 * Why the clip can't be updated just now, or "". An update restarts the clip and takes its Wi-Fi, so what it is
 * doing goes first.
 */
internal fun clipUpdateWaits(video: String, downloading: Boolean): String =
    if (video.startsWith("rec")) "After the recording" else if (downloading) "After the download" else ""

/**
 * Sends [r]'s firmware to the clip: the only way to start that, so there is never more than one at a time. Runs in
 * the service, so leaving the screen doesn't stop it.
 */
internal fun installClip(r: Updater.Release) {
    val svc = service() ?: return
    val b = svc.ble ?: return
    val wait = clipUpdateWaits(AppState.clipVideo.value, com.kotobalens.video.VideoJobs.needsClip())
    if (wait.isNotEmpty()) { AppState.update.value = "$wait, the clip can be updated."; return }
    if (!AppState.updating.compareAndSet("", "clip")) return
    svc.scope.launch {
        AppState.update.value = try { svc.updater.updateClip(b, r) { AppState.update.value = it } }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; "The update didn't work: ${e.message}" }
            finally { AppState.updating.value = "" }
    }
}

/** What Home's update card is about: "working", "settling" (the clip is trying its new firmware), "app", "clip", or "" (no card). */
internal fun updateStep(newest: String?, app: String, clip: String, ready: Boolean, trial: String, updating: String): String = when {
    updating.isNotEmpty() -> "working"
    trial.isNotEmpty() -> "settling"
    newest == null -> ""
    Updater.newer(newest, app) -> "app"                    // the app first; it finds the clip's update when it opens again
    ready && clip.isNotEmpty() && Updater.newer(newest, clip) -> "clip"
    else -> ""
}

/** The version put off with the cross, until the app is started again. */
private val later = mutableStateOf("")

/** On Home: a new version, with one button to install it. Gone when the app and the clip both have it. */
@Composable
internal fun UpdateCard() {
    val ctx = LocalContext.current
    val progress by AppState.update.collectAsState()
    val updating by AppState.updating.collectAsState()
    val trial by AppState.clipTrial.collectAsState()
    val fw by AppState.clipFirmware.collectAsState()
    val conn by AppState.conn.collectAsState()
    val back by AppState.clipWentBack.collectAsState()
    val video by AppState.clipVideo.collectAsState()
    val queue by com.kotobalens.video.VideoJobs.rows.collectAsState()
    val app = remember { appVersion(ctx) }
    val newest = latestRelease.value?.version
    var tapped by remember { mutableStateOf(false) }
    // (the clip says when it keeps the new firmware; if that message is lost, don't wait for ever)
    if (trial.isNotEmpty()) LaunchedEffect(trial) { kotlinx.coroutines.delay(10 * 60_000L); AppState.clipTrial.value = "" }
    val step = updateStep(newest, app, fw, conn == AppState.Conn.READY, trial, updating)
    if (step.isEmpty() || (step == "app" || step == "clip") && later.value == newest) return
    val wait = if (step != "clip") "" else clipUpdateWaits(video, queue.isNotEmpty() && com.kotobalens.video.VideoJobs.needsClip())
    Column(Modifier.fillMaxWidth().padding(top = K.s8).clip(K.panel).background(K.Panel).padding(start = K.s16, end = K.s8, top = K.s8, bottom = K.s8)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = K.s4, bottom = K.s4, end = K.s12)) {
                Text(when (step) {
                    "working" -> if (updating == "app") "Updating the app" else "Updating the clip"
                    "settling" -> "Almost done: leave the clip on"
                    "app" -> "App update $newest"
                    else -> "Clip update $newest"
                }, style = MaterialTheme.typography.titleSmall)
                val sub = when (step) {
                    "working" -> progress
                    "settling" -> "Keep it near the phone for about 3 minutes. Switched off sooner, it goes back to the old version."
                    "app" -> if (tapped && progress.isNotEmpty() && progress != CHECKING) progress else "You have $app"
                    else -> if (wait.isNotEmpty()) wait else if (tapped && progress.isNotEmpty() && progress != CHECKING) progress
                        else if (back) "It went back to $fw: it was switched off too soon after the update" else "It has $fw. Takes about a minute."
                }
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.padding(top = 2.dp))
            }
            if (step == "app" || step == "clip") {
                Button(onClick = { tapped = true; if (step == "app") installApp(ctx) else latestRelease.value?.let { installClip(it) } }, enabled = wait.isEmpty()) { Text("Update") }
                IconAction(KIcons.Close, "Not now", { later.value = newest ?: "" })
            }
        }
        if (step == "working") Regex("(\\d+)%").find(progress)?.let { m ->
            LinearProgressIndicator(progress = { m.groupValues[1].toInt().coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth().padding(end = K.s8, bottom = K.s4), color = K.Accent, trackColor = K.ElementBg)
        }
    }
}

/**
 * App and clip updates together: one check, then a row for the app and a row for the clip, each with its own
 * Install button. Shown on the Clip tab and in Settings → About and updates.
 */
@Composable
fun UpdatesSection(title: String = "") {
    val ctx = LocalContext.current
    val progress by AppState.update.collectAsState()
    val fw by AppState.clipFirmware.collectAsState()
    val conn by AppState.conn.collectAsState()
    val ready = conn == AppState.Conn.READY
    val release = latestRelease.value
    val appVersion = remember { appVersion(ctx) }
    val updating by AppState.updating.collectAsState()
    val appOld = release != null && Updater.newer(release.version, appVersion)
    val clipOld = release != null && (fw.isEmpty() || Updater.newer(release.version, fw))

    @Composable
    fun Line(label: String, have: String, status: String, install: (@Composable () -> Unit)?) {
        ListRow(label, sub = have + (if (status.isNotEmpty()) ", $status" else ""), chevron = false,
            trailing = if (install == null) null else ({ install() }))
    }

    val upToDate = "up to date" + if (checkedAt.value.isNotEmpty()) " at ${checkedAt.value}" else ""
    Group(title) {
    Line("App", appVersion, when { release == null -> ""; appOld -> "${release.version} is out"; else -> upToDate },
        if (appOld) ({
            Button(onClick = { installApp(ctx) }, enabled = updating.isEmpty()) { Text("Install ${release!!.version}") }
        }) else null)
    Line("Clip firmware", fw.ifEmpty { "Connect the clip to see it" },
        when { release == null -> ""; clipOld && fw.isNotEmpty() -> "${release.version} is out"; clipOld -> ""; else -> upToDate },
        if (clipOld) ({
            Button(onClick = { installClip(release!!) }, enabled = ready && updating.isEmpty()) { Text("Install ${release!!.version}") }
        }) else null)
    ListRow("Check for updates", trailing = { if (progress == "Checking…") androidx.compose.material3.CircularProgressIndicator(
        Modifier.size(18.dp), strokeWidth = 2.dp, color = K.AccentText) }) { checkForUpdates(ctx) }
    }
    // Progress (downloading 45%…) straight under the Install buttons, where you just tapped, not after the changes
    if (progress.isNotEmpty() && progress != "Checking…") Text(progress, style = MaterialTheme.typography.bodySmall,
        color = K.AccentText, modifier = Modifier.padding(start = K.s16, top = K.s8))

    if (release != null && (appOld || clipOld)) {
        if (release.notes.isNotBlank()) Panel(Modifier.padding(top = K.s12)) { Text("What's new", style = MaterialTheme.typography.titleSmall); com.kotobalens.ui.MarkdownText(release.notes.take(1500)) }
        if (clipOld) Hint(if (ready) "The clip update goes over Bluetooth in about a minute; keep the clip charged and near the phone."
            else "Connect the clip to install its update.", Modifier.padding(start = K.s16, top = K.s8))
        if (appOld && clipOld) Hint("Update both: the app first, then the clip.", Modifier.padding(start = K.s16, top = K.s8))
    }
}
