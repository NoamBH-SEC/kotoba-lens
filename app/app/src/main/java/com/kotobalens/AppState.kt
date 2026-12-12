package com.kotobalens

import com.kotobalens.data.Entry
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the screens show. The background service fills these in. */
object AppState {
    enum class Conn { OFF, SCANNING, CONNECTING, PAIRING, READY }

    val conn = MutableStateFlow(Conn.OFF)
    val connDetail = MutableStateFlow("")
    val battery = MutableStateFlow(-1)            // -1 = unknown (no battery wires fitted)
    val batteryMv = MutableStateFlow(0)
    val clipFirmware = MutableStateFlow("")
    val clipHasSpeaker = MutableStateFlow(false)
    val clipHasMic = MutableStateFlow(false)
    val clipSdCard = MutableStateFlow(false)      // a microSD card is in the clip
    val clipQueued = MutableStateFlow(0)          // photos waiting on the card
    /** Wi-Fi photo mode: "off", "connecting", "ready", "failed", "unreachable" or "no network saved". */
    val clipWifi = MutableStateFlow("off")
    val clipIp = MutableStateFlow("")
    val paused = MutableStateFlow(false)
    val busy = MutableStateFlow("")               // what the app is doing right now, or ""
    val last = MutableStateFlow<Entry?>(null)
    val quizQuestion = MutableStateFlow("")
    /** The current practice conversation, as (who, text) lines: "You" or "Partner". */
    val conversation = MutableStateFlow(listOf<Pair<String, String>>())
    val update = MutableStateFlow("")             // firmware update progress text
    val running = MutableStateFlow(false)
    val log = MutableStateFlow(listOf<String>())
    val modelUsed = MutableStateFlow("")

    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(s: String) {
        android.util.Log.i("KotobaLens", s)
        val line = fmt.format(Date()) + "  " + s
        log.value = (log.value + line).takeLast(200)
    }
}
