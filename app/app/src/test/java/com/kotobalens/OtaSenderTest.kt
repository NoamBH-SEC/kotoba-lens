package com.kotobalens

import com.kotobalens.ble.Protocol
import com.kotobalens.ota.OtaSender
import com.kotobalens.ota.OtaSender.End
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sending an update, against a stand-in for the clip that behaves like firmware/KotobaLens/Ota.ino. */
class OtaSenderTest {
    private val file = ByteArray(5_000) { (it * 7).toByte() }

    private inner class Clip : OtaSender.Link {
        override var ready = true
        override val chunkSize = 100
        val got = java.io.ByteArrayOutputStream()
        var writes = 0
        var lose: (Int) -> Boolean = { false }                 // this write never arrives
        var onChunk: (Int) -> Unit = {}
        var atEnd: () -> Pair<Long, Int>? = { file.size.toLong() to Protocol.OTA_VERIFIED }
        private var lastNack = -1
        lateinit var sender: OtaSender
        override suspend fun write(data: ByteArray, fast: Boolean): Boolean {
            if ((data[0].toInt() and 0xFF) == Protocol.CMD_OTA_END) {
                if (got.size() != file.size) sender.onAck(got.size().toLong(), Protocol.OTA_RESEND) else atEnd()?.let { sender.onAck(it.first, it.second) }
                return true
            }
            writes++
            if (lose(writes)) return true
            val off = (0..3).fold(0) { a, i -> a or ((data[1 + i].toInt() and 0xFF) shl (8 * i)) }
            if (off != got.size()) {
                if (off > got.size() && lastNack != got.size()) { lastNack = got.size(); sender.onAck(got.size().toLong(), Protocol.OTA_RESEND) }
                return true
            }
            got.write(data, 5, data.size - 5)
            onChunk(writes)
            return true
        }
    }

    private fun run(set: Clip.() -> Unit = {}): Pair<End, Clip> {
        val c = Clip(); val s = OtaSender(c, file, {}, {}); c.sender = s; c.set()
        return runBlocking { s.send() } to c
    }

    @Test fun sendsItAll() { val (e, c) = run(); assertEquals(End.VERIFIED, e); assertArrayEquals(file, c.got.toByteArray()); assertEquals(50, c.writes) }

    @Test fun lostPiecesAreSentAgain() {
        // (one in the middle, one right after going back, and the very last)
        val (e, c) = run { lose = { it == 10 || it == 12 || it == 60 } }
        assertEquals(End.VERIFIED, e); assertArrayEquals(file, c.got.toByteArray())
    }

    @Test fun theLastPieceLostIsAskedForAtTheEnd() {
        val (e, c) = run { lose = { it == 50 } }
        assertEquals(End.VERIFIED, e); assertArrayEquals(file, c.got.toByteArray())
    }

    @Test fun stopsAsSoonAsTheClipReportsAnError() {
        val (e, c) = run { onChunk = { if (it == 5) sender.onAck(500, Protocol.OTA_FLASH_ERROR) } }
        assertEquals(End.FLASH_ERROR, e)
        assertEquals("nothing more is sent after the error", 5, c.writes)
    }

    @Test fun saysWhenTheLinkDrops() { assertEquals(End.DISCONNECTED, run { onChunk = { if (it == 5) ready = false } }.first) }

    @Test fun givesUpWhenItGetsNoFurther() {
        val (e, c) = run { lose = { sender.onAck(0, Protocol.OTA_RESEND); true } }
        assertEquals(End.STUCK, e); assertTrue(c.writes < 100)
    }
}
