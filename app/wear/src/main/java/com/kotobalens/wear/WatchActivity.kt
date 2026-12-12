package com.kotobalens.wear

import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable

/** What the phone app last said, as the phone sends it. */
data class WatchState(
    val ja: String = "",
    val reading: String = "",
    val en: String = "",
    val note: String = "",
    val quiz: String = "",
    val paused: Boolean = false,
    val connected: Boolean = false,
    val battery: Int = -1,
    val time: Long = 0,
)

/**
 * The watch screen: the current Japanese sentence (big), its reading and meaning, and buttons that work
 * like the clip's button. Everything is sent by the phone app; the watch does no AI itself.
 */
class WatchActivity : ComponentActivity(), DataClient.OnDataChangedListener {
    private val state = mutableStateOf(WatchState())
    private var lastTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { MaterialTheme { Screen(state.value) { send(it) } } }
    }

    override fun onResume() {
        super.onResume()
        Wearable.getDataClient(this).addListener(this)
        Wearable.getDataClient(this).dataItems.addOnSuccessListener { items ->
            for (item in items) if (item.uri.path == PATH_STATE) read(DataMapItem.fromDataItem(item).dataMap, buzz = false)
            items.release()
        }
    }

    override fun onPause() {
        super.onPause()
        Wearable.getDataClient(this).removeListener(this)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (e in events) {
            if (e.type == DataEvent.TYPE_CHANGED && e.dataItem.uri.path == PATH_STATE)
                read(DataMapItem.fromDataItem(e.dataItem).dataMap, buzz = true)
        }
    }

    private fun read(m: com.google.android.gms.wearable.DataMap, buzz: Boolean) {
        val s = WatchState(m.getString("ja", ""), m.getString("reading", ""), m.getString("en", ""),
            m.getString("note", ""), m.getString("quiz", ""), m.getBoolean("paused", false),
            m.getBoolean("connected", false), m.getInt("battery", -1), m.getLong("time", 0))
        if (buzz && s.time != lastTime && m.getBoolean("vibrate", false)) {
            runCatching {
                @Suppress("DEPRECATION")
                (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(VibrationEffect.createOneShot(60, 120))
            }
        }
        lastTime = s.time
        state.value = s
    }

    /** Sends a button press to the phone app. */
    private fun send(action: String) {
        val msg = Wearable.getMessageClient(this)
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            for (n in nodes) msg.sendMessage(n.id, PATH_DO, action.toByteArray())
        }
    }

    companion object {
        const val PATH_STATE = "/kotoba/state"
        const val PATH_DO = "/kotoba/do"
    }
}

@Composable
fun Screen(s: WatchState, send: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (s.time == 0L) {
            Text("Open Kotoba Lens on your phone", textAlign = TextAlign.Center)
        } else {
            if (s.quiz.isNotBlank()) Text("❓ " + s.quiz, textAlign = TextAlign.Center, fontSize = 14.sp)
            Text(s.ja.ifBlank { s.note }, textAlign = TextAlign.Center, fontSize = 22.sp)
            if (s.reading.isNotBlank() && s.reading != s.ja)
                Text(s.reading, textAlign = TextAlign.Center, fontSize = 13.sp, color = MaterialTheme.colors.secondary)
            if (s.en.isNotBlank()) Text(s.en, textAlign = TextAlign.Center, fontSize = 13.sp)
            Text((if (s.connected) "Clip connected" else "Clip not connected") +
                (if (s.battery >= 0) " · ${s.battery}%" else "") + (if (s.paused) " · paused" else ""),
                fontSize = 11.sp, color = MaterialTheme.colors.secondary, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Small("👀") { send("describe") }
            Small("🔁") { send("repeat") }
            Small("🎤") { send("talk") }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Small("🐢") { send("repeat_slow") }
            Small(if (s.paused) "▶" else "⏸") { send("pause") }
            Small("💬") { send("conversation") }
        }
        Spacer(Modifier.height(6.dp))
        Text("👀 look · 🔁 repeat · 🎤 talk · 🐢 slowly · 💬 chat", fontSize = 10.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun Small(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.padding(0.dp), colors = ButtonDefaults.secondaryButtonColors()) {
        Text(label, fontSize = 16.sp)
    }
}
