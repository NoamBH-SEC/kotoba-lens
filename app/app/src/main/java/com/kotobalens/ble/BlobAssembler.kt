package com.kotobalens.ble

import java.util.zip.CRC32

/**
 * Puts photos and voice recordings back together from the clip's notifications (BEGIN, CHUNKs, END; see
 * firmware Messages.ino sendBlob). No Android code, so malformed input is unit tested. Every length and offset
 * is checked with Long arithmetic before anything is copied, so a damaged or hostile packet can't crash the app
 * or make it allocate more than the protocol allows; anything wrong drops that transfer and is reported once.
 *
 * The clip sends the chunks of one transfer in order, each starting where the last ended, so a missing or
 * repeated chunk is caught at once (not only by the CRC at the end).
 */
class BlobAssembler(private val onProblem: (String) -> Unit = {}) {
    sealed class Done {
        class Photo(val id: Int, val jpeg: ByteArray, val reason: Int, val diff: Int, val takenAt: Long) : Done()
        class Mic(val data: ByteArray, val rate: Int, val codec: Int, val purpose: Int) : Done()
    }

    private class Blob(val id: Int, val len: Int, val meta: ByteArray) {
        val buf = ByteArray(len)
        var got = 0
    }
    private var photo: Blob? = null
    private var mic: Blob? = null

    fun reset() { photo = null; mic = null }

    /** Handles one notification of a transfer type; returns a finished transfer, or null. */
    @Synchronized
    fun onMessage(v: ByteArray): Done? {
        if (v.isEmpty()) return null
        val type = v[0].toInt() and 0xFF
        val isPhoto = type == Protocol.MSG_PHOTO_BEGIN || type == Protocol.MSG_PHOTO_CHUNK || type == Protocol.MSG_PHOTO_END
        val what = if (isPhoto) "photo" else "recording"
        when (type) {
            Protocol.MSG_PHOTO_BEGIN, Protocol.MSG_MIC_BEGIN -> {
                if (v.size < 6) { onProblem("A $what started with a damaged header"); return null }
                val len = get32(v, 2)
                val max = if (isPhoto) MAX_PHOTO else MAX_MIC
                if (len <= 0 || len > max) {
                    if (isPhoto) photo = null else mic = null
                    onProblem("A $what of $len bytes was refused (at most $max)")
                    return null
                }
                val metaEnd = minOf(v.size, 6 + MAX_META)
                val b = Blob(v[1].toInt() and 0xFF, len.toInt(), v.copyOfRange(6, metaEnd))
                if (isPhoto) photo = b else mic = b
            }
            Protocol.MSG_PHOTO_CHUNK, Protocol.MSG_MIC_CHUNK -> {
                val b = (if (isPhoto) photo else mic) ?: return null
                if (v.size < 6 || (v[1].toInt() and 0xFF) != b.id) return null    // another transfer's leftovers
                val off = get32(v, 2)                                                  // 0..4294967295
                val n = (v.size - 6).toLong()
                if (off != b.got.toLong() || off + n > b.len.toLong()) {
                    drop(isPhoto, "A $what arrived out of order or too long (offset $off, ${n} bytes, " +
                        "expected offset ${b.got} of ${b.len}); skipping it")
                    return null
                }
                System.arraycopy(v, 6, b.buf, off.toInt(), n.toInt())
                b.got += n.toInt()
            }
            Protocol.MSG_PHOTO_END, Protocol.MSG_MIC_END -> {
                val b = (if (isPhoto) photo else mic) ?: return null
                if (v.size < 6 || (v[1].toInt() and 0xFF) != b.id) return null
                if (isPhoto) photo = null else mic = null
                if (b.got != b.len) { onProblem("A $what arrived incomplete (${b.got} of ${b.len} bytes), skipping it"); return null }
                val crc = CRC32().apply { update(b.buf) }.value
                if (crc != get32(v, 2)) { onProblem("A $what arrived damaged, skipping it"); return null }
                return if (isPhoto) {
                    val reason = b.meta.getOrNull(0)?.toInt()?.and(0xFF) ?: 0
                    val diff = b.meta.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                    val takenAt = if (b.meta.size >= 6) get32(b.meta, 2) else 0L
                    Done.Photo(b.id, b.buf, reason, diff, takenAt)
                } else {
                    val rate = if (b.meta.size >= 2) get16(b.meta, 0) else 16000
                    val codec = b.meta.getOrNull(2)?.toInt()?.and(0xFF) ?: Protocol.CODEC_MULAW
                    val purpose = b.meta.getOrNull(3)?.toInt()?.and(0xFF) ?: 0
                    if (rate !in 4000..48000) { onProblem("A recording with sample rate $rate was refused"); return null }
                    Done.Mic(b.buf, rate, codec, purpose)
                }
            }
        }
        return null
    }

    private fun drop(isPhoto: Boolean, why: String) {
        if (isPhoto) photo = null else mic = null
        onProblem(why)
    }

    companion object {
        /** The clip's photos over Bluetooth are VGA JPEGs (well under 200 KB); full-size ones go over Wi-Fi. */
        const val MAX_PHOTO = 2_000_000L
        /** The clip records at most 12 s of 16 kHz mu-law (firmware MIC_MAX = 192000). */
        const val MAX_MIC = 16_000L * 2 * 12
        /** A full-size photo over Wi-Fi (MSG_PHOTO_READY): the camera's largest JPEGs are about 1 MB. */
        const val MAX_WIFI_PHOTO = 8_000_000L
        /** BEGIN carries at most 10 bytes of extra data (firmware sendBlob). */
        const val MAX_META = 10
    }
}
