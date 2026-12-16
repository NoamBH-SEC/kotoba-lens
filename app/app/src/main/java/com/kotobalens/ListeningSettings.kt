package com.kotobalens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kotobalens.ui.*
import com.kotobalens.video.ClipVideos

/**
 * Settings → Listening: everything about asking. "Hi ESP" (the wake word on the clip, and its speech model),
 * what you can say, and the switches that change answers (Google Search, memories). Talk on Home and 3 presses
 * give the same answers without the wake word.
 */
@Composable
fun ListeningSettings(s: Settings) {
    s.changes.collectAsState().value          // redraw when any setting changes
    val conn by AppState.conn.collectAsState()
    val voice by AppState.clipVoice.collectAsState()
    val wifiState by AppState.clipWifi.collectAsState()     // ClipVideos.ready() depends on it
    val modelMsg by AppState.speechModelMsg.collectAsState()
    val modelBusy by AppState.speechModelBusy.collectAsState()
    val proto by AppState.clipProto.collectAsState()
    val fwNow by AppState.clipFirmware.collectAsState()
    val ready = conn == AppState.Conn.READY
    wifiState.hashCode()

    SwitchRow("Listen for \"Hi ESP\"", when {
        !s.voiceCommands -> "The clip listens for the wake word itself; the phone (with internet) understands what " +
            "you say after it. Uses more battery."
        voice == 1 -> "Listening. Say \"Hi ESP\", wait for the short rising beep, then ask or say a command."
        voice == 2 -> "The clip needs the \"Hi ESP\" model: install it below (it replaces the old voice command model)."
        voice == 5 -> "The speech model on the clip is incomplete: install it again below."
        voice == 3 -> "Not enough memory on the clip right now; trying again shortly."
        voice == 4 -> "Held back: the clip restarted while listening. Turn this off and on to try again (the activity log says why)."
        !ready -> "Starts when the clip connects."
        else -> "Starting…"
    }, s.voiceCommands) { s.voiceCommands = it; service()?.pushClipConfig() }

    // The "Hi ESP" model goes onto the clip over Wi-Fi (about 0.3 MB), only when it's missing or incomplete
    // Firmware 2.0.77 and later take the model over Wi-Fi (they report protocol 2 from 2.0.85 on)
    val canModel = proto >= 2 || (fwNow.isNotEmpty() && !com.kotobalens.ota.Updater.newer("2.0.77", fwNow))
    if (s.voiceCommands && (voice == 2 || voice == 5 || modelBusy)) {
        Button(onClick = { service()?.installSpeechModel() }, enabled = !modelBusy && ClipVideos.ready() && canModel,
            loading = modelBusy, modifier = Modifier.padding(top = K.s8)) {
            Text("Install the speech model")
        }
        Hint(when {
            modelMsg.isNotEmpty() -> modelMsg
            !canModel -> "Update the clip first (Clip tab → Updates): its firmware can't take the model over Wi-Fi."
            !ClipVideos.ready() -> "Needs the clip on Wi-Fi (Clip tab → Clip Wi-Fi)."
            else -> "About 0.3 MB over Wi-Fi; the clip restarts when it's done."
        }, Modifier.padding(top = K.s4))
    } else if (modelMsg.isNotEmpty()) Hint(modelMsg, Modifier.padding(top = K.s4))

    Text("What you can say", style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
        modifier = Modifier.padding(top = K.s24, bottom = K.s4))
    for ((say, what) in listOf(
        "\"start recording\" / \"stop recording\"" to "Video on the clip's card",
        "\"pause\" / \"resume\"" to "Capturing",
        "\"look now\"" to "A new photo and sentence",
        "\"say that again\"" to "Repeat (the last sentence, slowly, in Japanese mode)",
        "Anything else" to "A question, answered like the assistant",
    )) {
        Row(Modifier.padding(vertical = 3.dp)) {
            Text(say, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(150.dp))
            Text(what, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
        }
    }
    Hint("Talk on Home and 3 presses of the clip do the same without the wake word. In Japanese mode answers are " +
        "in English, with any Japanese said after it in a Japanese voice. Spoken questions don't make flashcards. " +
        "Practice (conversation, pronunciation) starts only from Learn → Practice.", Modifier.padding(top = K.s8))

    Text("Answers", style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
        modifier = Modifier.padding(top = K.s24, bottom = K.s4))
    SwitchRow("Search and ask", "Answers questions using Google Search (facts, news, prices, opening hours).", s.search) { s.search = it }
    SwitchRow("Summaries and memories", "Remembers what you tell it (\"remember that…\"); daily summaries in History.",
        s.summaries) { s.summaries = it }
    Hint("Where answers play, and in which voice: Settings → Speaking.", Modifier.padding(top = K.s8))
}
