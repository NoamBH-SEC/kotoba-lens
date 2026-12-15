package com.kotobalens.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.kotobalens.AppState
import com.kotobalens.AppState.Conn
import com.kotobalens.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * The Bluetooth Low Energy link to the clip.
 * Finds the clip, pairs with it (encrypted and bonded, so only this phone can use it),
 * then passes photos, recordings, button presses and battery level to the Listener.
 */
@SuppressLint("MissingPermission")
class BleClient(private val ctx: Context, private val scope: CoroutineScope, private val listener: Listener) {

    interface Listener {
        fun onReady()
        /** takenAt: when the clip took it (Unix seconds), or 0 if the clip doesn't know. */
        fun onPhoto(jpeg: ByteArray, reason: Int, diff: Int, takenAt: Long)
        /** Wi-Fi photo mode: a photo is waiting on the clip, to fetch over Wi-Fi. */
        fun onPhotoReady(id: Int, len: Int, reason: Int, diff: Int, takenAt: Long)
        fun onMic(data: ByteArray, rate: Int, codec: Int, purpose: Int)
        fun onEvent(ev: Int, arg: Int)
        fun onStatus(json: String)
        fun onOtaAck(offset: Long, state: Int)
    }

    private val settings = Settings.get(ctx)
    private val adapter: BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var wanted = false
    private var reconnectJob: Job? = null
    private var scanning = false
    @Volatile var mtu = 23
        private set
    val ready: Boolean get() = AppState.conn.value == Conn.READY

    // One Bluetooth operation at a time (Android requires this).
    private val opLock = Mutex()
    @Volatile private var pending: CompletableDeferred<Int>? = null
    @Volatile private var readValue: ByteArray? = null

    // ------------------------------------------------------------ start / stop
    fun start() {
        wanted = true
        val adapter = this.adapter
        if (adapter == null || !adapter.isEnabled) {
            AppState.conn.value = Conn.OFF
            AppState.connDetail.value = "Bluetooth is off"
            scheduleReconnect(5000)
            return
        }
        val addr = settings.deviceAddress
        val known = if (addr.isNotBlank()) runCatching { adapter.getRemoteDevice(addr) }.getOrNull() else null
        if (known != null && known.bondState == BluetoothDevice.BOND_BONDED) connect(known) else scan()
    }

    fun stop() {
        wanted = false
        reconnectJob?.cancel()
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        AppState.conn.value = Conn.OFF
    }

    /** Forgets the paired clip so a new one can be found (hold the clip's button 6 s to let it pair again). */
    fun forget() {
        val addr = settings.deviceAddress
        stop()
        if (addr.isNotBlank()) runCatching {
            val d = adapter?.getRemoteDevice(addr)
            d?.javaClass?.getMethod("removeBond")?.invoke(d)
        }
        settings.deviceAddress = ""
    }

    private fun scheduleReconnect(ms: Long) {
        if (!wanted) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch { delay(ms); if (wanted && gatt == null) start() }
    }

    // ------------------------------------------------------------ scanning
    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning) return
            stopScan()
            AppState.log("Found clip ${result.device.address}")
            connect(result.device)
        }
        override fun onScanFailed(errorCode: Int) {
            AppState.log("Bluetooth scan failed ($errorCode)")
            scanning = false
            scheduleReconnect(10000)
        }
    }

    private fun scan() {
        val sc = adapter?.bluetoothLeScanner ?: return scheduleReconnect(5000)
        AppState.conn.value = Conn.SCANNING
        AppState.connDetail.value = "Looking for the clip…"
        scanning = true
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Protocol.SERVICE)).build()
        val ss = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        sc.startScan(listOf(filter), ss, scanCb)
        scope.launch {
            delay(20000)                      // scan in bursts to save phone battery
            if (scanning) { stopScan(); AppState.connDetail.value = "Clip not found. Is it on?"; scheduleReconnect(15000) }
        }
    }

    private fun stopScan() {
        if (scanning) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
        scanning = false
    }

    // ------------------------------------------------------------ connection
    private fun connect(device: BluetoothDevice) {
        AppState.conn.value = Conn.CONNECTING
        AppState.connDetail.value = "Connecting…"
        gatt?.close()
        gatt = device.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    private var failedTries = 0            // connection attempts the clip didn't answer, since the last success
    private var wasReady = false           // the link was up when it dropped (a real disconnect, always logged)

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                scope.launch { setUp(g) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                // Status 147 (0x93) = the clip didn't answer: it's off, in deep sleep or out of range. The app
                // keeps trying; that's logged once, then counted, instead of a line every 13 seconds.
                if (status == 147 && wasReady.not()) {
                    failedTries++
                    if (failedTries == 1) AppState.log("Clip not answering (off, asleep or out of range); still trying")
                } else {
                    if (failedTries > 1) AppState.log("…tried $failedTries times before that")
                    failedTries = if (status == 147) 1 else 0
                    AppState.log("Clip disconnected (" + when (status) {
                        8 -> "out of range or switched off"
                        19 -> "the clip ended the connection"
                        22 -> "the phone ended the connection"
                        133 -> "Bluetooth error 133; Android often recovers from it on the next try"
                        147 -> "it stopped answering; still trying"
                        else -> "status $status"
                    } + ")")
                }
                wasReady = false
                pending?.complete(-1)
                g.close()
                if (gatt == g) gatt = null
                rx = null
                resetBlobs()
                AppState.conn.value = if (wanted) Conn.SCANNING else Conn.OFF
                AppState.connDetail.value = if (wanted) "Reconnecting…" else ""
                scheduleReconnect(3000)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            pending?.complete(status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { pending?.complete(status) }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.complete(status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            readValue = value
            pending?.complete(status)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            readValue = c.value
            pending?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onNotify(c, value)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            onNotify(c, c.value ?: return)
        }
    }

    private suspend fun op(timeoutMs: Long = 5000, start: () -> Boolean): Int = opLock.withLock {
        val d = CompletableDeferred<Int>()
        pending = d
        if (!start()) { pending = null; return@withLock -1 }
        val r = withTimeoutOrNull(timeoutMs) { d.await() } ?: -2
        pending = null
        r
    }

    private suspend fun setUp(g: BluetoothGatt) {
        val dev = g.device
        // Pairing: the clip asks for an encrypted, bonded link. Android may show a "Pair" prompt: tap Pair.
        if (dev.bondState != BluetoothDevice.BOND_BONDED) {
            AppState.conn.value = Conn.PAIRING
            AppState.connDetail.value = "Pairing… tap Pair if your phone asks"
            if (dev.bondState == BluetoothDevice.BOND_NONE) dev.createBond()
            var waited = 0
            while (dev.bondState != BluetoothDevice.BOND_BONDED && waited < 40000) {
                delay(250); waited += 250
                if (gatt != g) return
            }
            if (dev.bondState != BluetoothDevice.BOND_BONDED) {
                AppState.connDetail.value = "Pairing failed. Hold the clip button 6 seconds, then try again."
                g.disconnect()
                return
            }
        }
        delay(300)
        op { g.requestMtu(517) }
        if (op(10000) { g.discoverServices() } != BluetoothGatt.GATT_SUCCESS) {
            AppState.log("Could not read the clip's services")
            g.disconnect(); return
        }
        val svc = g.getService(Protocol.SERVICE)
        val tx = svc?.getCharacteristic(Protocol.TX)
        rx = svc?.getCharacteristic(Protocol.RX)
        if (tx == null || rx == null) { AppState.log("This is not a Kotoba Lens clip"); g.disconnect(); return }
        enableNotify(g, tx)
        g.getService(Protocol.BATTERY_SERVICE)?.getCharacteristic(Protocol.BATTERY_LEVEL)?.let { enableNotify(g, it) }
        g.getService(Protocol.DEVICE_INFO)?.getCharacteristic(Protocol.FIRMWARE_REV)?.let { c ->
            if (op { g.readCharacteristic(c) } == 0) readValue?.let { AppState.clipFirmware.value = String(it) }
        }
        settings.deviceAddress = dev.address
        AppState.conn.value = Conn.READY
        AppState.connDetail.value = "Connected"
        if (failedTries > 1) AppState.log("Clip answered after $failedTries tries")
        failedTries = 0
        wasReady = true
        AppState.log("Clip ready (firmware ${AppState.clipFirmware.value}, MTU $mtu)")
        listener.onReady()
    }

    private suspend fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(Protocol.CCCD) ?: return
        val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        op {
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS
            else {
                @Suppress("DEPRECATION")
                d.value = v
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        }
    }

    // ------------------------------------------------------------ sending
    /** Sends one message. fast = no reply from the clip (used for big transfers). */
    suspend fun write(data: ByteArray, fast: Boolean = false): Boolean {
        val g = gatt ?: return false
        val c = rx ?: return false
        val type = if (fast) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        for (attempt in 0 until 3) {
            val r = op {
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, data, type) == BluetoothStatusCodes.SUCCESS
                else {
                    @Suppress("DEPRECATION")
                    c.writeType = type
                    @Suppress("DEPRECATION")
                    c.value = data
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(c)
                }
            }
            if (r == 0) return true
            delay(30)
        }
        return false
    }

    suspend fun command(type: Int, vararg payload: Byte): Boolean = write(byteArrayOf(type.toByte(), *payload))

    suspend fun commandText(type: Int, text: String): Boolean = write(byteArrayOf(type.toByte()) + text.toByteArray())

    /** Largest data part that fits in one message after a 5-byte header. */
    val chunkSize: Int get() = (mtu - 3 - 5).coerceIn(15, 500)

    /** Sends audio for the clip's own speaker (µ-law, 16 kHz). */
    suspend fun sendSpeaker(mulaw: ByteArray, rate: Int): Boolean {
        val begin = ByteArray(8)
        begin[0] = Protocol.CMD_SPK_BEGIN.toByte()
        put32(begin, 1, mulaw.size.toLong()); put16(begin, 5, rate); begin[7] = Protocol.CODEC_MULAW.toByte()
        if (!write(begin)) return false
        var off = 0
        while (off < mulaw.size) {
            val n = minOf(chunkSize, mulaw.size - off)
            val m = ByteArray(5 + n)
            m[0] = Protocol.CMD_SPK_CHUNK.toByte(); put32(m, 1, off.toLong())
            System.arraycopy(mulaw, off, m, 5, n)
            if (!write(m, fast = true)) return false
            off += n
        }
        return write(byteArrayOf(Protocol.CMD_SPK_END.toByte()))
    }

    // ------------------------------------------------------------ receiving
    private class Blob(val id: Int, val len: Int, val meta: ByteArray) {
        val buf = ByteArray(len)
        var got = 0
    }
    private var photo: Blob? = null
    private var mic: Blob? = null

    private fun resetBlobs() { photo = null; mic = null }

    private fun onNotify(c: BluetoothGattCharacteristic, v: ByteArray) {
        if (c.uuid == Protocol.BATTERY_LEVEL) {
            if (v.isNotEmpty()) AppState.battery.value = v[0].toInt() and 0xFF
            return
        }
        if (c.uuid != Protocol.TX || v.isEmpty()) return
        val type = v[0].toInt() and 0xFF
        when (type) {
            Protocol.MSG_PHOTO_BEGIN, Protocol.MSG_MIC_BEGIN -> {
                if (v.size < 6) return
                val len = get32(v, 2).toInt()
                if (len <= 0 || len > 2_000_000) return
                val b = Blob(v[1].toInt() and 0xFF, len, v.copyOfRange(6, v.size))
                if (type == Protocol.MSG_PHOTO_BEGIN) photo = b else mic = b
            }
            Protocol.MSG_PHOTO_CHUNK, Protocol.MSG_MIC_CHUNK -> {
                val b = (if (type == Protocol.MSG_PHOTO_CHUNK) photo else mic) ?: return
                if (v.size < 6 || (v[1].toInt() and 0xFF) != b.id) return
                val off = get32(v, 2).toInt()
                val n = v.size - 6
                if (off < 0 || off + n > b.len) return
                System.arraycopy(v, 6, b.buf, off, n)
                b.got += n
            }
            Protocol.MSG_PHOTO_END, Protocol.MSG_MIC_END -> {
                val isPhoto = type == Protocol.MSG_PHOTO_END
                val b = (if (isPhoto) photo else mic) ?: return
                if (isPhoto) photo = null else mic = null
                if (v.size < 6 || (v[1].toInt() and 0xFF) != b.id) return
                val crc = CRC32().apply { update(b.buf) }.value
                if (crc != get32(v, 2) || b.got < b.len) {
                    AppState.log("A ${if (isPhoto) "photo" else "recording"} arrived damaged, skipping it")
                    return
                }
                if (isPhoto) {
                    val reason = b.meta.getOrNull(0)?.toInt()?.and(0xFF) ?: 0
                    val diff = b.meta.getOrNull(1)?.toInt()?.and(0xFF) ?: 0
                    val takenAt = if (b.meta.size >= 6) get32(b.meta, 2) else 0L
                    listener.onPhoto(b.buf, reason, diff, takenAt)
                } else {
                    val rate = if (b.meta.size >= 2) get16(b.meta, 0) else 16000
                    val codec = b.meta.getOrNull(2)?.toInt()?.and(0xFF) ?: Protocol.CODEC_MULAW
                    val purpose = b.meta.getOrNull(3)?.toInt()?.and(0xFF) ?: 0
                    listener.onMic(b.buf, rate, codec, purpose)
                }
            }
            Protocol.MSG_PHOTO_READY -> if (v.size >= 12) listener.onPhotoReady(v[1].toInt() and 0xFF,
                get32(v, 2).toInt(), v[6].toInt() and 0xFF, v[7].toInt() and 0xFF, get32(v, 8))
            Protocol.MSG_EVENT -> if (v.size >= 3) listener.onEvent(v[1].toInt() and 0xFF, v[2].toInt() and 0xFF)
            Protocol.MSG_STATUS -> listener.onStatus(String(v, 1, v.size - 1))
            Protocol.MSG_OTA_ACK -> if (v.size >= 6) listener.onOtaAck(get32(v, 1), v[5].toInt() and 0xFF)
            Protocol.MSG_LOG -> AppState.log("Clip: " + String(v, 1, v.size - 1))
        }
    }

    @Suppress("unused")
    private fun debugBytes(b: ByteArray) = ByteArrayOutputStream().apply { write(b) }.size()
}
