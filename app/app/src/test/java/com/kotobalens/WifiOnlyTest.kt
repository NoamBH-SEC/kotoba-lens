package com.kotobalens

import com.kotobalens.video.ClipVideos
import com.kotobalens.video.WifiOnly
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** Restarting the clip for a download and back, against a stand-in for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WifiOnlyTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var srv: java.net.ServerSocket
    private val asked = CopyOnWriteArrayList<String>()
    private val radio = CopyOnWriteArrayList<Boolean>()
    @Volatile private var mode = "normal"
    private val realAsk = WifiOnly.ask
    private val realBluetooth = WifiOnly.bluetooth

    @Before fun start() {
        srv = java.net.ServerSocket(0)
        Thread { runCatching { while (true) srv.accept().use { so ->
            val line = so.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }.first()
            asked += line.substringBeforeLast(' ')
            val body = if ("/api/mode" in line) mode else "ok"
            so.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
        } } }.apply { isDaemon = true }.start()
        ClipVideos.port = srv.localPort
        WifiOnly.resetForTests(); WifiOnly.startMs = 3000
        WifiOnly.bluetooth = { radio += it }
        AppState.clipFirmware.value = "2.0.162"; AppState.clipVideo.value = "off"
        AppState.clipWifi.value = "ready"; AppState.clipIp.value = "127.0.0.1"; AppState.clipPageKey.value = "k"
    }
    @After fun stop() {
        srv.close(); ClipVideos.port = 81; WifiOnly.startMs = 30_000; WifiOnly.ask = realAsk; WifiOnly.bluetooth = realBluetooth; WifiOnly.resetForTests()
        AppState.clipWifi.value = "off"; AppState.clipIp.value = ""; AppState.clipPageKey.value = ""; AppState.clipFirmware.value = ""
    }
    private fun says(arg: Int) { WifiOnly.ask = { WifiOnly.answered(arg); true } }
    private fun enter(bytes: Long = 30_000_000, cancelled: () -> Boolean = { false }) = WifiOnly.enter(ctx, bytes, {}, cancelled)

    @Test fun theClipRestartsAndGoesBack() {
        says(1)
        Thread { Thread.sleep(900); mode = "wifi" }.start()
        assertTrue(enter()); assertTrue(WifiOnly.on.value); assertTrue(ClipVideos.ready())
        assertEquals(listOf(false), radio.toList())                    // Bluetooth keeps quiet meanwhile
        val before = asked.size
        assertTrue(enter()); assertEquals(before, asked.size)          // the next in the queue: it's there already
        WifiOnly.leave(ctx)
        assertEquals("POST /api/done?k=k", asked.last()); assertEquals(listOf(false, true), radio.toList())
        assertFalse(WifiOnly.on.value); assertFalse(ClipVideos.ready()); assertTrue(WifiOnly.justEnded())
        WifiOnly.leave(ctx); assertEquals(2, radio.size)               // (once)
    }

    @Test fun aNoMeansTheOrdinaryWay() {
        says(0)
        assertFalse(enter()); assertFalse(WifiOnly.on.value); assertTrue(ClipVideos.ready()); assertTrue(radio.isEmpty())
        says(1); mode = "wifi"
        assertFalse(enter()); assertTrue(asked.isEmpty())              // not asked again straight away
    }

    @Test fun aClipThatStaysAwayIsLookedForOverBluetooth() {
        says(1)
        assertFalse(enter()); assertFalse(WifiOnly.on.value); assertEquals(listOf(false, true), radio.toList())
        assertFalse(WifiOnly.justEnded() && ClipVideos.ready())
    }

    @Test fun stoppingTheDownloadBringsItBack() {
        says(1); var n = 0
        assertFalse(enter { n++ > 1 }); assertEquals(listOf(false, true), radio.toList())
        assertEquals("POST /api/done?k=k", asked.last())
    }

    @Test fun onlyWhenItIsWorthItAndPossible() {
        WifiOnly.ask = { error("asked") }
        assertFalse(enter(500_000))
        AppState.clipFirmware.value = "2.0.161"; assertFalse(enter()); AppState.clipFirmware.value = "2.0.162"
        AppState.clipVideo.value = "rec"; assertFalse(enter()); AppState.clipVideo.value = "off"
        AppState.clipUpdating.value = true; assertFalse(enter()); AppState.clipUpdating.value = false
        Settings.get(ctx).videoWifiOnly = false; assertFalse(enter()); Settings.get(ctx).videoWifiOnly = true
        assertFalse(WifiOnly.on.value)
    }
}
