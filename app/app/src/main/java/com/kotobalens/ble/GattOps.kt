package com.kotobalens.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * One Bluetooth operation at a time (Android requires this), each completed only by the callback it is waiting
 * for: same connection, same kind of operation, same characteristic or descriptor. A late callback (after its
 * operation timed out), one from an older connection, or one of another kind is ignored instead of completing
 * whatever operation happens to be waiting. No Android types, so it is unit tested; [G] is the connection.
 *
 * (After a timeout Android itself refuses to start another operation until the late one has finished, so a late
 * callback can't be mistaken for a new operation of the same kind on the same characteristic either.)
 */
class GattOps<G : Any> {
    enum class Kind { MTU, DISCOVER, WRITE_CHAR, WRITE_DESC, READ_CHAR }

    class Op<G : Any>(val conn: G, val kind: Kind, val uuid: UUID?) {
        val result = CompletableDeferred<Int>()
        /** What a read returned (set before [result] completes). */
        @Volatile var value: ByteArray? = null
        fun matches(conn: G, kind: Kind, uuid: UUID?) = this.conn === conn && this.kind == kind && this.uuid == uuid
    }

    private val lock = Mutex()
    private val current = AtomicReference<Op<G>?>(null)

    /** Called from a GATT callback. True if it completed the operation that was waiting for it. */
    fun complete(conn: G, kind: Kind, uuid: UUID?, status: Int, value: ByteArray? = null): Boolean {
        val op = current.get() ?: return false
        if (!op.matches(conn, kind, uuid)) return false
        if (!current.compareAndSet(op, null)) return false
        op.value = value
        return op.result.complete(status)
    }

    /** The connection dropped: the waiting operation on it (if any) fails at once with [status]. */
    fun failAll(conn: G, status: Int) {
        val op = current.get() ?: return
        if (op.conn === conn && current.compareAndSet(op, null)) op.result.complete(status)
    }

    /**
     * Runs one operation: [start] begins it (false = Android refused it). Returns the callback's status,
     * [REFUSED] if it couldn't start or [TIMEOUT] if no matching callback came in time.
     */
    suspend fun run(conn: G, kind: Kind, uuid: UUID?, timeoutMs: Long = 5000, start: () -> Boolean): Int =
        exec(conn, kind, uuid, timeoutMs, start).first

    /** Like [run], also returning the value a read delivered (null unless it succeeded). */
    suspend fun read(conn: G, uuid: UUID, timeoutMs: Long = 5000, start: () -> Boolean): ByteArray? {
        val (status, value) = exec(conn, Kind.READ_CHAR, uuid, timeoutMs, start)
        return if (status == 0) value else null
    }

    private suspend fun exec(conn: G, kind: Kind, uuid: UUID?, timeoutMs: Long, start: () -> Boolean): Pair<Int, ByteArray?> =
        lock.withLock {
            val op = Op(conn, kind, uuid)
            current.set(op)
            val started = try { start() } catch (e: SecurityException) { false }
            if (!started) { current.compareAndSet(op, null); return@withLock REFUSED to null }
            val r = withTimeoutOrNull(timeoutMs) { op.result.await() } ?: TIMEOUT
            current.compareAndSet(op, null)   // a late callback now finds nothing to complete
            r to op.value
        }

    companion object {
        const val REFUSED = -1
        const val TIMEOUT = -2
        const val DISCONNECTED = -3
    }
}
