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
    val vad by AppState.clipVad.collectAsState()
    val proto by AppState.clipProto.collectAsState()
    val fwNow by AppState.clipFirmware.collectAsState()
    val ready = conn == AppState.Conn.READY
    wifiState.hashCode()

    val canModel = proto >= 2 || (fwNow.isNotEmpty() && !com.kotobalens.ota.Updater.newer("2.0.77", fwNow))
    val word by AppState.clipWord.collectAsState()
    // The clip listens for another word than the chosen one: its speech model is from before there was a choice
    val oldModel = s.voiceCommands && voice == 1 && word != s.wakeWord
    val oldClip = fwNow.isNotEmpty() && !com.kotobalens.ota.Updater.newer(fwNow, "2.0.148")
    Group("Wake word", footer = "Works with the screen off. Uses more of the clip's battery. While the phone is away, the clip stops listening until it's back.") {
        SwitchRow("Listen for \"${s.wakeName}\"", when {
            !s.voiceCommands -> "Ask hands-free"
            oldModel && oldClip -> "Update the clip to use this word. It still listens for \"Hi ESP\""
            oldModel -> "The clip listens for \"${WakeWords.name(word)}\". Install the speech model below for this word"
            voice == 1 -> "Listening"
            voice == 2 -> "The clip needs its speech model. Install it below"
            voice == 5 -> "The speech model is incomplete. Install it again below"
            voice == 3 -> "The clip is short of memory. Trying again shortly"
            voice == 4 -> "The clip restarted while listening. Turn this off and on to try again"
            !ready -> "Starts when the clip connects"
            else -> "Starting…"
        }, s.voiceCommands) { s.voiceCommands = it; service()?.pushClipConfig() }
        if (s.voiceCommands) {
            Choice("Wake word", WakeWords.names.mapIndexed { i, n -> i.toString() to n }, s.wakeWord.toString()) {
                s.wakeWord = it.toInt(); service()?.pushClipConfig()
            }
            if (s.wakeWord > 1) GroupItem { Hint("This word was trained on computer-made voices, so it may be heard less often than \"Hi ESP\" or \"Alexa\".") }
            if (s.wakeWord == 1) GroupItem { Hint("Amazon devices nearby will answer to it too.") }
            SwitchRow("Buzz when it hears you", "The phone vibrates after \"${s.wakeName}\"", s.wakeBuzz) { s.wakeBuzz = it }
            SwitchRow("Smarter end of speech (test)", when {
                !s.neuralEndpoint -> "A neural detector decides when you've stopped talking"
                vad == 1 -> "On"
                vad == 2 -> "Needs the newer speech model. Install it below"
                vad == 3 -> "The clip is short of memory, so loudness decides"
                vad == 4 -> "The clip restarted while using it. Turn this off and on to try again"
                !ready -> "Starts when the clip connects"
                else -> "Not in use yet. Update the clip if this stays"
            }, s.neuralEndpoint) { s.neuralEndpoint = it; service()?.pushClipConfig() }
        }
        val needsVad = s.neuralEndpoint && vad == 2
        // The speech model goes onto the clip over Wi-Fi (about 2.3 MB), only when it's missing, incomplete or older.
        // Firmware 2.0.77 and later take it over Wi-Fi (they report protocol 2 from 2.0.85 on)
        if (s.voiceCommands && (voice == 2 || voice == 5 || needsVad || (oldModel && !oldClip) || modelBusy)) GroupItem {
            Button(onClick = { service()?.installSpeechModel() }, enabled = !modelBusy && ClipVideos.ready() && canModel, loading = modelBusy) { Text("Install the speech model") }
            Hint(when {
                modelMsg.isNotEmpty() -> modelMsg
                !canModel -> "Update the clip first, on the Clip tab."
                !ClipVideos.ready() -> "Connect the clip to Wi-Fi first, on the Clip tab."
                else -> "About 2.3 MB. The clip restarts when it's done."
            }, Modifier.padding(top = K.s8))
        } else if (modelMsg.isNotEmpty()) GroupItem { Hint(modelMsg) }
    }

    Group("Things to say", footer = "After \"${s.wakeName}\", with Talk on Home, or after pressing the clip 3 times.") {
        for ((say, what) in listOf(
            "Set a timer for 10 minutes" to "Says when it ends, and when it's done",
            "Remind me tomorrow at 9 to buy milk" to "Also \"every weekday at 8\"",
            "Remember where I put this" to "Takes a photo and saves where it is",
            "Where are my keys?" to "Or anything the clip has seen",
            "What's on tomorrow?" to "Reads out your calendar",
            "Add dentist on Thursday at 3" to "Asks you first, then adds it",
            "Cancel that" to "Undoes the last thing it added",
            "Start recording, pause, look now" to "Controls the clip",
        )) ListRow("\"$say\"", sub = what)
    }

    Group("Answers") {
        SwitchRow("Google Search", "For news, prices and opening hours. Not free with every Gemini model; it answers without it when refused", s.search) { s.search = it }
        SwitchRow("Daily summaries", "A summary of each day in History", s.summaries) { s.summaries = it }
    }
}
