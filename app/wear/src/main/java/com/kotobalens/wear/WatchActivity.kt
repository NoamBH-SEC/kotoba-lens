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
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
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
    /** Why the last button press didn't reach the phone, or "". */
    private val problem = mutableStateOf("")
    private var lastTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WatchTheme { Screen(state.value, problem.value) { send(it) } } }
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

    private val screen = android.os.Handler(android.os.Looper.getMainLooper())

    /** The screen stays on only while it listens or talks (and never longer than a minute, if the phone goes quiet). */
    private fun keepOn(on: Boolean) {
        screen.removeCallbacksAndMessages(null)
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            screen.postDelayed({ keepOn(false) }, 60_000)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
        keepOn(m.getBoolean("active", false))
        if (s.connected && problem.value == NO_CLIP) problem.value = ""
        state.value = s
    }

    /** Sends a button press to the phone app. */
    private fun send(action: String) {
        // The phone says when the clip is away: say so here, rather than a button that does nothing
        problem.value = if (!state.value.connected && action in CLIP_ACTIONS) NO_CLIP else ""
        if (problem.value.isNotEmpty()) return
        val msg = Wearable.getMessageClient(this)
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            if (nodes.isEmpty()) problem.value = NO_PHONE
            for (n in nodes) msg.sendMessage(n.id, PATH_DO, action.toByteArray())
                .addOnFailureListener { problem.value = NO_PHONE }
        }.addOnFailureListener { problem.value = NO_PHONE }
    }

    companion object {
        const val PATH_STATE = "/kotoba/state"
        const val PATH_DO = "/kotoba/do"
        private val CLIP_ACTIONS = setOf("describe", "talk", "conversation")
        private const val NO_CLIP = "The clip isn't connected. Check Kotoba Lens on the phone"
        private const val NO_PHONE = "The phone isn't connected to the watch"
    }
}

// Same design tokens as the phone app (OKLCH hue 255), in their dark form: an OLED watch face
// stays near-black to save battery and to look calm on the wrist.
private object W {
    val Bg = Color(0xFF0C1015)          // oklch(0.17 0.012 255)
    val Surface = Color(0xFF1B2026)     // oklch(0.24 0.014 255)
    val Text = Color(0xFFEFF2F5)        // oklch(0.96 0.005 255)
    val Muted = Color(0xFF9EA5AE)       // oklch(0.72 0.015 255)
    val Accent = Color(0xFF6AA7F4)      // oklch(0.72 0.13 255): the phone's blue, lifted for a dark screen
    val OnAccent = Color(0xFF0C1723)
    val Green = Color(0xFF5BBE78)
    val Amber = Color(0xFFE6A94A)
}

private val watchColors = Colors(
    primary = W.Accent, primaryVariant = W.Accent, secondary = W.Accent, secondaryVariant = W.Accent,
    background = W.Bg, surface = W.Surface, onPrimary = W.OnAccent, onSecondary = W.OnAccent,
    onBackground = W.Text, onSurface = W.Text, onSurfaceVariant = W.Muted,
)

@Composable
fun WatchTheme(content: @Composable () -> Unit) =
    MaterialTheme(colors = watchColors) { Box(Modifier.fillMaxSize().background(W.Bg)) { content() } }

@Composable
fun Screen(s: WatchState, problem: String, send: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (s.time == 0L) {
            Text("Open Kotoba Lens on your phone", textAlign = TextAlign.Center, fontSize = 15.sp, color = W.Text)
            Text("Sentences appear here when the clip speaks.", textAlign = TextAlign.Center, fontSize = 12.sp,
                color = W.Muted, modifier = Modifier.padding(top = 4.dp))
        } else {
            if (s.quiz.isNotBlank()) {
                Text("Quiz", fontSize = 11.sp, color = W.Accent, fontWeight = FontWeight.Medium)
                Text(s.quiz, textAlign = TextAlign.Center, fontSize = 13.sp, color = W.Text,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
            Text(s.ja.ifBlank { s.note }, textAlign = TextAlign.Center, fontSize = 22.sp, lineHeight = 28.sp, color = W.Text)
            if (s.reading.isNotBlank() && s.reading != s.ja)
                Text(s.reading, textAlign = TextAlign.Center, fontSize = 13.sp, color = W.Muted)
            if (s.en.isNotBlank()) Text(s.en, textAlign = TextAlign.Center, fontSize = 13.sp, color = W.Text,
                modifier = Modifier.padding(top = 4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(
                    if (!s.connected) W.Muted else if (s.paused) W.Amber else W.Green))
                Text((if (s.connected) (if (s.paused) "  Paused" else "  Connected") else "  Clip not connected") +
                    (if (s.battery >= 0) "  ·  ${s.battery}%" else ""), fontSize = 11.sp, color = W.Muted)
            }
        }
        if (problem.isNotEmpty()) Text(problem, textAlign = TextAlign.Center, fontSize = 12.sp, color = W.Amber,
            modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Small(WIcons.Look, "Look now", primary = true) { send("describe") }
            Small(WIcons.Repeat, "Repeat") { send("repeat") }
            Small(WIcons.Mic, "Talk") { send("talk") }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Small(WIcons.Slow, "Repeat slowly") { send("repeat_slow") }
            Small(if (s.paused) WIcons.Play else WIcons.Pause, if (s.paused) "Resume" else "Pause") { send("pause") }
            Small(WIcons.Chat, "Conversation") { send("conversation") }
        }
    }
}

@Composable
fun Small(icon: ImageVector, label: String, primary: Boolean = false, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
        colors = if (primary) ButtonDefaults.primaryButtonColors() else ButtonDefaults.secondaryButtonColors(
            backgroundColor = W.Surface, contentColor = W.Text)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
    }
}
