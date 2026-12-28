package com.kotobalens.ota

import com.kotobalens.ble.Protocol
import com.kotobalens.ble.put32
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/**
 * Sends one firmware file to the clip in pieces: goes back when the clip says a piece is missing, and stops the moment
 * it reports an error or has finished. [Updater] starts it and passes on the clip's answers ([onAck]).
 */
internal class OtaSender(private val link: Link, private val bin: ByteArray, private val progress: (String) -> Unit, private val log: (String) -> Unit) {
    /** The Bluetooth link to the clip. */
    interface Link {
        val ready: Boolean
        val chunkSize: Int
        suspend fun write(data: ByteArray, fast: Boolean): Boolean
    }

    enum class End { VERIFIED, BAD_CHECKSUM, FLASH_ERROR, TOO_BIG, DISCONNECTED, STUCK, NO_ANSWER }

    /** The clip's first answer: it's ready to receive, or can't. */
    val answered = CompletableDeferred<Int>()
    @Volatile private var resendFrom = -1L
    @Volatile private var ended: End? = null

    fun onAck(offset: Long, state: Int) {
        when (state) {
            Protocol.OTA_RECEIVING -> {}
            Protocol.OTA_RESEND -> resendFrom = offset
            Protocol.OTA_VERIFIED -> ended = End.VERIFIED
            Protocol.OTA_BAD_CHECKSUM -> ended = End.BAD_CHECKSUM
            Protocol.OTA_FLASH_ERROR -> ended = End.FLASH_ERROR
            Protocol.OTA_TOO_BIG -> ended = End.TOO_BIG
        }
        answered.complete(state)
    }

    /** Everything after the clip said it's ready. */
    suspend fun send(): End {
        val t0 = System.currentTimeMillis()
        var off = 0L
        var shown = 0L
        var again = 0                 // times it went back without getting any further
        var furthest = -1L
        while (true) {
            while (off < bin.size || resendFrom >= 0) {
                ended?.let { return it }
                if (!link.ready) return End.DISCONNECTED
                if (resendFrom >= 0) {
                    off = resendFrom.coerceAtMost(bin.size.toLong()); resendFrom = -1
                    log("Clip asked to resend from $off")
                    if (off > furthest) { furthest = off; again = 0 } else if (++again >= MAX_AGAIN) return End.STUCK
                    shown = minOf(shown, off)
                    delay(50)
                    if (off >= bin.size) break
                }
                val n = minOf(link.chunkSize.toLong(), bin.size - off).toInt()
                val m = ByteArray(5 + n)
                m[0] = Protocol.CMD_OTA_CHUNK.toByte()
                put32(m, 1, off)
                System.arraycopy(bin, off.toInt(), m, 5, n)
                if (!link.write(m, fast = true)) { delay(100); continue }
                off += n
                if (off - shown > 8192 || off == bin.size.toLong()) {
                    shown = off
                    progress("Sending to clip: ${off * 100 / bin.size}% (${(System.currentTimeMillis() - t0) / 1000}s)")
                }
            }
            delay(300)                // let the clip catch up, then finish
            if (resendFrom >= 0) continue
            progress("Clip is checking the file\u2026")
            link.write(byteArrayOf(Protocol.CMD_OTA_END.toByte()), fast = false)
            var waited = 0
            while (ended == null && resendFrom < 0 && waited < 30_000) { delay(100); waited += 100 }
            if (ended == null && resendFrom >= 0) continue
            return ended ?: End.NO_ANSWER
        }
    }

    private companion object { const val MAX_AGAIN = 20 }
}
