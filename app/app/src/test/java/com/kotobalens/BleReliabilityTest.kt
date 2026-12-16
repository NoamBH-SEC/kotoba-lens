package com.kotobalens

import com.kotobalens.ble.BlobAssembler
import com.kotobalens.ble.GattOps
import com.kotobalens.ble.Protocol
import com.kotobalens.ble.put16
import com.kotobalens.ble.put32
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.zip.CRC32

/** Bluetooth: callbacks complete only their own operation (ble/GattOps.kt); packets are bounds checked (ble/BlobAssembler.kt). */
class BleReliabilityTest {
    private val rxUuid = UUID.randomUUID()
    private val otherUuid = UUID.randomUUID()

    // ---------------------------------------------------------------- operations and callbacks

    @Test fun matchingCallbackCompletes() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        val r = async { ops.run(conn, GattOps.Kind.WRITE_CHAR, rxUuid) { true } }
        yield()
        assertTrue(ops.complete(conn, GattOps.Kind.WRITE_CHAR, rxUuid, 0))
        assertEquals(0, r.await())
    }

    @Test fun outOfOrderCallbacksOfAnotherKindAreIgnored() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        val r = async { ops.run(conn, GattOps.Kind.MTU, null, timeoutMs = 2000) { true } }
        yield()
        assertFalse(ops.complete(conn, GattOps.Kind.WRITE_CHAR, rxUuid, 0))       // a write's callback
        assertFalse(ops.complete(conn, GattOps.Kind.DISCOVER, null, 0))
        assertTrue(ops.complete(conn, GattOps.Kind.MTU, null, 0))
        assertEquals(0, r.await())
    }

    @Test fun callbackForAnotherCharacteristicIsIgnored() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        val r = async { ops.run(conn, GattOps.Kind.WRITE_DESC, rxUuid, timeoutMs = 2000) { true } }
        yield()
        assertFalse(ops.complete(conn, GattOps.Kind.WRITE_DESC, otherUuid, 0))
        assertTrue(ops.complete(conn, GattOps.Kind.WRITE_DESC, rxUuid, 5))
        assertEquals(5, r.await())
    }

    @Test fun lateCallbackAfterTimeoutDoesNotCompleteTheNextOperation() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        assertEquals(GattOps.TIMEOUT, ops.run(conn, GattOps.Kind.READ_CHAR, rxUuid, timeoutMs = 50) { true })
        val next = async { ops.run(conn, GattOps.Kind.MTU, null, timeoutMs = 2000) { true } }
        yield()
        assertFalse("the late read must not complete the MTU request", ops.complete(conn, GattOps.Kind.READ_CHAR, rxUuid, 0))
        assertTrue(ops.complete(conn, GattOps.Kind.MTU, null, 0))
        assertEquals(0, next.await())
        assertFalse("nothing pending any more", ops.complete(conn, GattOps.Kind.MTU, null, 0))
    }

    @Test fun oldConnectionsCallbacksAreIgnored() = runBlocking {
        val ops = GattOps<Any>(); val old = Any(); val current = Any()
        val r = async { ops.run(current, GattOps.Kind.DISCOVER, null, timeoutMs = 2000) { true } }
        yield()
        assertFalse(ops.complete(old, GattOps.Kind.DISCOVER, null, 0))
        ops.failAll(old, GattOps.DISCONNECTED)                                       // the old link dropping
        assertTrue(ops.complete(current, GattOps.Kind.DISCOVER, null, 0))
        assertEquals(0, r.await())
    }

    @Test fun disconnectDuringAnOperationFailsItAtOnce() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        val r = async { ops.run(conn, GattOps.Kind.WRITE_CHAR, rxUuid, timeoutMs = 10_000) { true } }
        yield()
        val t0 = System.currentTimeMillis()
        ops.failAll(conn, GattOps.DISCONNECTED)
        assertEquals(GattOps.DISCONNECTED, r.await())
        assertTrue(System.currentTimeMillis() - t0 < 5000)
    }

    @Test fun refusedStartAndReadValue() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        assertEquals(GattOps.REFUSED, ops.run(conn, GattOps.Kind.WRITE_CHAR, rxUuid) { false })
        assertEquals(GattOps.REFUSED, ops.run(conn, GattOps.Kind.WRITE_CHAR, rxUuid) { throw SecurityException() })
        val r = async { ops.read(conn, rxUuid) { true } }
        yield()
        ops.complete(conn, GattOps.Kind.READ_CHAR, rxUuid, 0, "2.0.130".toByteArray())
        assertEquals("2.0.130", String(r.await()!!))
        val failed = async { ops.read(conn, rxUuid) { true } }
        yield()
        ops.complete(conn, GattOps.Kind.READ_CHAR, rxUuid, 133, "junk".toByteArray())
        assertNull(failed.await())
    }

    @Test fun operationsRunOneAtATime() = runBlocking {
        val ops = GattOps<Any>(); val conn = Any()
        var running = 0; var maxRunning = 0
        val jobs = (1..5).map {
            async {
                ops.run(conn, GattOps.Kind.WRITE_CHAR, rxUuid, timeoutMs = 2000) {
                    running++; maxRunning = maxOf(maxRunning, running); true
                }.also { running-- }
            }
        }
        repeat(5) { delay(20); ops.complete(conn, GattOps.Kind.WRITE_CHAR, rxUuid, 0) }
        jobs.forEach { assertEquals(0, it.await()) }
        assertEquals(1, maxRunning)
    }

    // ---------------------------------------------------------------- reassembling transfers

    private val problems = mutableListOf<String>()
    private fun asm() = BlobAssembler { problems += it }

    private fun begin(type: Int, id: Int, len: Long, meta: ByteArray = byteArrayOf(1, 2, 0, 0, 0, 0)) =
        ByteArray(6 + meta.size).also { it[0] = type.toByte(); it[1] = id.toByte(); put32(it, 2, len); meta.copyInto(it, 6) }
    private fun chunk(type: Int, id: Int, off: Long, data: ByteArray) =
        ByteArray(6 + data.size).also { it[0] = type.toByte(); it[1] = id.toByte(); put32(it, 2, off); data.copyInto(it, 6) }
    private fun end(type: Int, id: Int, data: ByteArray) =
        ByteArray(6).also { it[0] = type.toByte(); it[1] = id.toByte(); put32(it, 2, CRC32().apply { update(data) }.value) }

    private fun sendPhoto(a: BlobAssembler, data: ByteArray, piece: Int = 100): BlobAssembler.Done? {
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, data.size.toLong()))
        var off = 0
        while (off < data.size) { val n = minOf(piece, data.size - off); a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, off.toLong(), data.copyOfRange(off, off + n))); off += n }
        return a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data))
    }

    @Test fun completePhotoArrives() {
        val data = ByteArray(1000) { it.toByte() }
        val d = sendPhoto(asm(), data) as BlobAssembler.Done.Photo
        assertArrayEquals(data, d.jpeg)
        assertEquals(1, d.reason); assertEquals(2, d.diff)
    }

    @Test fun micArrivesWithItsRate() {
        val a = asm()
        val data = ByteArray(300) { 7 }
        val meta = ByteArray(4).also { put16(it, 0, 16000); it[2] = 1; it[3] = 2 }
        a.onMessage(begin(Protocol.MSG_MIC_BEGIN, 3, 300, meta))
        a.onMessage(chunk(Protocol.MSG_MIC_CHUNK, 3, 0, data))
        val d = a.onMessage(end(Protocol.MSG_MIC_END, 3, data)) as BlobAssembler.Done.Mic
        assertEquals(16000, d.rate); assertEquals(2, d.purpose)
    }

    @Test fun malformedOffsetsDoNotCrash() {
        val a = asm()
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 100))
        // offsets that overflowed Int arithmetic before (off + n wrapped negative), and other bad ones
        for (off in listOf(0x7FFFFFFFL, 0xFFFFFFFFL, 0x80000000L, 99L, 101L, 50L)) {
            a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 100))
            assertNull(a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, off, ByteArray(10))))
        }
        assertTrue(problems.isNotEmpty())
    }

    @Test fun oversizedTransfersAreRefused() {
        val a = asm()
        assertNull(a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 1, BlobAssembler.MAX_PHOTO + 1)))
        assertNull(a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 1, 0xFFFFFFFFL)))
        assertNull(a.onMessage(begin(Protocol.MSG_MIC_BEGIN, 1, BlobAssembler.MAX_MIC + 1)))
        assertNull(a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 1, 0)))
        // a chunk longer than the declared length
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 2, 10))
        assertNull(a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 2, 0, ByteArray(11))))
    }

    @Test fun incompleteTransferIsDetected() {
        val a = asm()
        val data = ByteArray(200) { 1 }
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 200))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, data.copyOfRange(0, 100)))
        assertNull(a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data)))
        assertTrue(problems.any { "incomplete" in it })
    }

    @Test fun missingOrRepeatedChunkIsDetected() {
        val a = asm()
        val data = ByteArray(300) { it.toByte() }
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 300))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, data.copyOfRange(0, 100)))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, data.copyOfRange(0, 100)))      // repeated
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 100, data.copyOfRange(100, 200)))
        assertNull(a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data)))
    }

    @Test fun damagedDataFailsTheCrc() {
        val a = asm()
        val data = ByteArray(100) { 3 }
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 100))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, ByteArray(100) { 4 }))
        assertNull(a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data)))
        assertTrue(problems.any { "damaged" in it })
    }

    @Test fun shortAndForeignPacketsAreIgnored() {
        val a = asm()
        for (p in listOf(byteArrayOf(), byteArrayOf(1), byteArrayOf(2, 7), byteArrayOf(3, 7, 0), ByteArray(5) { 1 })) assertNull(a.onMessage(p))
        val data = ByteArray(50) { 9 }
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 50))
        assertNull(a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 8, 0, data)))               // another transfer's id
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, data))
        assertTrue(a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data)) is BlobAssembler.Done.Photo)
    }

    @Test fun newBeginReplacesAnUnfinishedTransfer() {
        val a = asm()
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 1, 500))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 1, 0, ByteArray(100)))
        val data = ByteArray(80) { 5 }
        assertTrue(sendPhoto(a, data) is BlobAssembler.Done.Photo)
    }

    @Test fun resetDropsTransfersOnDisconnect() {
        val a = asm()
        val data = ByteArray(10)
        a.onMessage(begin(Protocol.MSG_PHOTO_BEGIN, 7, 10))
        a.onMessage(chunk(Protocol.MSG_PHOTO_CHUNK, 7, 0, data))
        a.reset()
        assertNull(a.onMessage(end(Protocol.MSG_PHOTO_END, 7, data)))
    }
}
