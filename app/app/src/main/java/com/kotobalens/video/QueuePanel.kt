package com.kotobalens.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kotobalens.ui.*

private const val SHORT = 4

/** The queue: everything that is being downloaded or made, what's next, and what went wrong. Empty: the last result, if any. */
@Composable
internal fun QueuePanel() {
    val ctx = LocalContext.current
    val rows by VideoJobs.rows.collectAsState()
    val last by VideoJobs.lastMessage.collectAsState()
    var all by remember { mutableStateOf(false) }
    if (rows.isEmpty()) {
        if (last.isNotEmpty()) Hint(last, Modifier.padding(start = K.s16, bottom = K.s8))
        return
    }
    val live = rows.filter { it.state != VideoJobs.State.FAILED }
    Panel(Modifier.padding(vertical = K.s8)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(VideoService.headline(rows), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (live.size > 1) TextButton(onClick = { VideoJobs.cancelAll() }) { Text("Stop all") }
        }
        // What's happening first, then what's next, then what failed
        val order = rows.sortedBy { when (it.state) { VideoJobs.State.DOWNLOADING -> 0; VideoJobs.State.MAKING -> 1; VideoJobs.State.FAILED -> 2; VideoJobs.State.READY -> 3; VideoJobs.State.WAITING -> 4 } }
        val shown = if (all || order.size <= SHORT + 1) order else order.take(SHORT)
        for (r in shown) QueueRow(r, onRetry = { VideoJobs.retry(ctx, r.id) })
        if (shown.size < order.size) TextButton(onClick = { all = true }) { Text("${order.size - shown.size} more") }
        else if (all && order.size > SHORT + 1) TextButton(onClick = { all = false }) { Text("Show fewer") }
    }
}

@Composable
private fun QueueRow(r: VideoJobs.Row, onRetry: () -> Unit) {
    val busy = r.state == VideoJobs.State.DOWNLOADING || r.state == VideoJobs.State.MAKING
    Row(Modifier.fillMaxWidth().padding(top = K.s8), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.s8)) {
        Column(Modifier.weight(1f)) {
            Text(r.job.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stateLine(r), style = MaterialTheme.typography.bodySmall, color = if (r.state == VideoJobs.State.FAILED) K.Red else K.TextMuted)
            if (busy) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { r.part }, modifier = Modifier.fillMaxWidth(), color = K.Accent, trackColor = K.ElementBg)
            }
        }
        if (r.state == VideoJobs.State.FAILED) TextButton(onClick = onRetry) { Text("Try again") }
        IconAction(KIcons.Close, (if (busy) "Stop " else "Remove ") + r.job.label, { VideoJobs.cancel(r.id) })
    }
}

internal fun stateLine(r: VideoJobs.Row): String = when (r.state) {
    VideoJobs.State.WAITING -> "In the queue"
    VideoJobs.State.READY -> "Downloaded, waiting to be made into a video"
    VideoJobs.State.DOWNLOADING -> r.text.ifEmpty { "Starting…" }
    VideoJobs.State.MAKING -> r.text.ifEmpty { "Starting…" }
    VideoJobs.State.FAILED -> r.text
}

/** For a file's own row: "Downloading 45%", "In the queue". */
internal fun badge(r: VideoJobs.Row): String = when (r.state) {
    VideoJobs.State.WAITING -> "In the queue"
    VideoJobs.State.READY -> "Waiting to be made"
    VideoJobs.State.DOWNLOADING -> "Downloading ${(r.part * (if (r.job.makes) 200 else 100)).toInt().coerceIn(0, 100)}%"
    VideoJobs.State.MAKING -> "Making the video"
    VideoJobs.State.FAILED -> if (r.making) "Couldn't make the video" else "Didn't download"
}
