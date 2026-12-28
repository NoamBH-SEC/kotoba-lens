package com.kotobalens.video

import android.content.Context
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.ble.Protocol
import com.kotobalens.ota.Updater
import com.kotobalens.service
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Big downloads with nothing but Wi-Fi on (firmware 2.0.162 and later). The clip's Bluetooth and Wi-Fi share one radio
 * and little memory, so a download beside Bluetooth loses many packets. For a download the clip restarts without
 * Bluetooth, on the same network with the same address and key, and restarts back to normal afterwards (also by itself,
 * a minute after the phone last asked for something). Meanwhile it takes no photos, and Bluetooth here leaves it alone.
 * If anything about it fails, the download goes on the ordinary way.
 */
object WifiOnly {
    /** The clip is running with only Wi-Fi on, or restarting into it. [ClipVideos.ip] and the key stay as they are. */
    val on = MutableStateFlow(false)
    /** Smaller than this in all: two restarts take longer than they save. */
    const val WORTH = 1_500_000L
    internal var startMs = 30_000L                       // (this too is changed only by tests)

    // What it needs from the rest of the app. (Changed only by tests, which stand in for the clip.)
    internal var ask: () -> Boolean = {
        service()?.ble?.takeIf { it.ready }?.let { b -> runBlocking { b.command(Protocol.CMD_VIDEO, Protocol.VIDEO_WIFI_ONLY.toByte()) } } == true
    }
    internal var bluetooth: (Boolean) -> Unit = { on -> service()?.let { if (on) { it.wifi.onDisconnected(); it.ble?.resume() } else it.ble?.hold() } }

    private val answer = ArrayBlockingQueue<Int>(1)
    @Volatile private var asking = false
    private fun now() = System.nanoTime() / 1_000_000
    @Volatile private var skipUntil = Long.MIN_VALUE
    @Volatile private var endedAt = Long.MIN_VALUE

    /** The clip's answer (EV_WIFI_ONLY): 1 it restarts now, 0 not now. */
    fun answered(arg: Int) {
        if (!asking) return
        if (arg == 1) on.value = true                    // (at once: its Bluetooth goes away in a moment)
        answer.offer(arg)
    }

    /** The clip was away because of a download just now, not because it was off: whatever it was doing goes on. */
    fun justEnded() = endedAt != Long.MIN_VALUE && now() - endedAt < 3 * 60_000

    private fun possible(ctx: Context) = Settings.get(ctx).videoWifiOnly && Updater.newer(AppState.clipFirmware.value, "2.0.161") &&
        (skipUntil == Long.MIN_VALUE || now() > skipUntil) && ClipVideos.ready() && !AppState.clipUpdating.value && !AppState.speechModelBusy.value &&
        AppState.clipVideo.value == "off" && !AppState.talking()

    /** Restarts the clip for a download of [bytes]. True when it's there with only Wi-Fi on; false: download the ordinary way. */
    fun enter(ctx: Context, bytes: Long, starting: () -> Unit, cancelled: () -> Boolean): Boolean {
        if (on.value) return true
        if (bytes < WORTH || !possible(ctx)) return false
        starting()
        answer.clear()
        asking = true
        try {
            if (!ask() || answer.poll(6, TimeUnit.SECONDS) != 1) { on.value = false; skip(2); return false }
        } finally { asking = false }
        val t0 = now()
        AppState.log("Download: the clip restarts with only Wi-Fi on")
        bluetooth(false)
        while (now() - t0 < startMs && !cancelled()) {
            val mode = runCatching {
                ClipHttp.get(ctx, ClipVideos.ip(), ClipVideos.port, "/api/mode?k=${ClipVideos.key()}", readMs = 3000, max = 64, connectMs = 1500)
            }.getOrNull()
            if (mode?.first == 200 && String(mode.second) == "wifi") {
                AppState.log("Download: the clip is back with only Wi-Fi on, after ${(now() - t0) / 1000} s")
                return true
            }
            Thread.sleep(400)
        }
        if (!cancelled()) { AppState.log("Download: the clip didn't come back with only Wi-Fi on; downloading the ordinary way"); skip(15) }
        leave(ctx)
        return false
    }

    /** It didn't work out: the ordinary way for this many minutes. */
    fun skip(minutes: Int) { skipUntil = now() + minutes * 60_000L }

    /** The clip goes back to normal, and Bluetooth looks for it again. */
    fun leave(ctx: Context) {
        if (!on.value) return
        for (i in 0 until 3) {
            val ok = runCatching { ClipHttp.request(ctx, ClipVideos.ip(), ClipVideos.port, "POST", "/api/done?k=${ClipVideos.key()}",
                connectMs = 2000, readMs = 3000).use { it.code == 200 } }.getOrDefault(false)
            if (ok) break
            if (i == 2) AppState.log("Download: couldn't tell the clip it's done; it goes back to normal by itself within a minute or so")
            else try { Thread.sleep(500) } catch (_: InterruptedException) { break }
        }
        endedAt = now()
        on.value = false
        AppState.clipWifi.value = "off"; AppState.clipIp.value = ""      // (until it says over Bluetooth that it's back on)
        runCatching { bluetooth(true) }.onFailure { AppState.log("Download: Bluetooth couldn't start again: $it") }
    }

    /** Worth another try the ordinary way: the clip or the Wi-Fi was the problem, not the file or the phone. */
    internal fun retry(e: IOException) = e !is FastFiles.Final && e !is HttpLimits.TooBig

    internal fun resetForTests() { on.value = false; skipUntil = Long.MIN_VALUE; endedAt = Long.MIN_VALUE }
}
