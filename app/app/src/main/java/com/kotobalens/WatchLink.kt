package com.kotobalens

import android.content.Context
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable

/**
 * Sends what the app is saying to the Kotoba Lens watch app (Galaxy Watch / Wear OS), and runs the watch's
 * buttons. Only does anything if the watch app is installed; turn it off in Settings > Watch.
 */
class WatchLink(private val ctx: Context, private val run: (String) -> Unit) {
    private val settings = Settings.get(ctx)
    private val listener = MessageClient.OnMessageReceivedListener { ev ->
        if (ev.path == PATH_DO) {
            val action = String(ev.data)
            AppState.log("Watch: $action")
            run(action)
        }
    }

    companion object {
        /** Listening to you, thinking about it, or talking. */
        fun active() = AppState.talking() || AppState.busy.value.startsWith("Speaking")
        const val PATH_STATE = "/kotoba/state"
        const val PATH_DO = "/kotoba/do"
    }

    fun start() { runCatching { Wearable.getMessageClient(ctx).addListener(listener) } }
    fun stop() { runCatching { Wearable.getMessageClient(ctx).removeListener(listener) } }

    /** Sends the current sentence and status to the watch. */
    fun push(vibrate: Boolean = false) {
        if (!settings.watchSync) return
        val e = AppState.last.value
        runCatching {
            val req = PutDataMapRequest.create(PATH_STATE).apply {
                dataMap.putString("ja", e?.ja ?: "")
                dataMap.putString("reading", e?.reading ?: "")
                // Assistant answers have no Japanese: send the answer as the watch's big line
                val plain = e != null && e.ja.isBlank()
                dataMap.putString("en", if (plain) "" else e?.en ?: "")
                dataMap.putString("note", if (plain) e!!.en.ifBlank { e.note } else e?.note ?: "")
                dataMap.putString("quiz", AppState.quizQuestion.value)
                dataMap.putBoolean("paused", AppState.paused.value)
                dataMap.putBoolean("connected", AppState.conn.value == AppState.Conn.READY)
                dataMap.putBoolean("active", active())
                dataMap.putInt("battery", AppState.battery.value)
                dataMap.putBoolean("vibrate", vibrate && settings.watchVibrate)
                dataMap.putLong("time", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(ctx).putDataItem(req)
        }
    }
}
