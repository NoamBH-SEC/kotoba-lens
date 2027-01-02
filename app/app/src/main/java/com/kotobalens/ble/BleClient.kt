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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
        fun onPhoto(id: Int, jpeg: ByteArray, reason: Int, diff: Int, takenAt: Long)
        /** Wi-Fi photo mode: a photo is waiting on the clip, to fetch over Wi-Fi. */
        fun onPhotoReady(id: Int, len: Int, reason: Int, diff: Int, takenAt: Long)
        fun onMic(data: ByteArray, rate: Int, codec: Int, purpose: Int)
        fun onEvent(ev: Int, arg: Int)
        fun onStatus(json: String)
        fun onOtaAck(offset: Long, state: Int)
    }

    private val settings = Settings.get(ctx)
    private val adapter: BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    // The current connection. Set under gattLock, and callbacks check it under the same lock, so a callback can't
    // run before connect() has recorded the connection it belongs to, and an older connection's callbacks are
    // recognised and ignored.
    private val gattLock = Any()
    @Volatile private var gatt: BluetoothGatt? = null
    private fun isCurrent(g: BluetoothGatt) = synchronized(gattLock) { g === gatt }
    private var rx: BluetoothGattCharacteristic? = null
    @Volatile private var wanted = false
    private var reconnectJob: Job? = null
    private var scanTimeout: Job? = null
    @Volatile private var scanning = false
    @Volatile var mtu = 23
        private set
    val ready: Boolean get() = AppState.conn.value == Conn.READY

    // One Bluetooth operation at a time (Android requires this), each matched to its own callback (GattOps.kt)
    private val ops = GattOps<BluetoothGatt>()
    private val blobs = BlobAssembler { AppState.log(it) }

    // ------------------------------------------------------------ start / stop
    fun start() {
        wanted = true
        watchRadio(true)
        if (com.kotobalens.video.WifiOnly.on.value) { AppState.conn.value = Conn.SCANNING; return }   // (resume() starts it again)
        val adapter = this.adapter
        if (adapter == null || !adapter.isEnabled) {
            AppState.conn.value = Conn.OFF
            AppState.connDetail.value = BLUETOOTH_OFF
            scheduleReconnect(5000)
            return
        }
        val addr = settings.deviceAddress
        val known = if (addr.isNotBlank()) runCatching { adapter.getRemoteDevice(addr) }.getOrNull() else null
        if (known != null && known.bondState == BluetoothDevice.BOND_BONDED) connect(known) else scan()
    }

    /** Bluetooth switched off or on while the app runs. */
    private val radio = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                // Android doesn't always say that the connection ended, or that a scan did: end them here
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> if (wanted && AppState.connDetail.value != BLUETOOTH_OFF) {
                    AppState.log("Bluetooth was switched off on the phone")
                    letGo()
                    AppState.connDetail.value = BLUETOOTH_OFF
                }
                BluetoothAdapter.STATE_ON -> if (wanted && gatt == null && !scanning) { reconnectJob?.cancel(); start() }
            }
        }
    }
    private var watching = false
    private fun watchRadio(on: Boolean) {
        if (on == watching) return
        watching = on
        if (on) androidx.core.content.ContextCompat.registerReceiver(ctx, radio, android.content.IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        else runCatching { ctx.unregisterReceiver(radio) }
    }

    fun stop() {
        wanted = false
        watchRadio(false)
        letGo()
    }

    /** The clip is sending files with its Bluetooth off (WifiOnly): don't look for it, which would only disturb the Wi-Fi. */
    fun hold() {
        if (!wanted) return
        letGo()
        wasReady = false
        AppState.conn.value = Conn.SCANNING
        AppState.connDetail.value = "Sending a video"
    }

    /** It's on its way back: look for it again. */
    fun resume() { if (wanted && gatt == null && !scanning) { reconnectJob?.cancel(); start() } }

    /** Ends whatever is going on: a planned try, a scan, a connection. */
    private fun letGo() {
        reconnectJob?.cancel()
        scanTimeout?.cancel()
        stopScan()
        val g = synchronized(gattLock) { gatt.also { gatt = null } }
        if (g != null) {
            ops.failAll(g, GattOps.DISCONNECTED)
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        rx = null
        mtu = 23
        blobs.reset()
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
            AppState.log("Found clip ${com.kotobalens.AppLog.hide(result.device.address)}")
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
        // (Android throws if Bluetooth is switched off at this very moment)
        try { sc.startScan(listOf(filter), ss, scanCb) } catch (e: RuntimeException) {
            scanning = false
            AppState.log("Bluetooth scan couldn't start (${e.javaClass.simpleName}); trying again")
            return scheduleReconnect(5000)
        }
        // One timer per scan: an earlier scan's timer must not cut this one short
        scanTimeout?.cancel()
        scanTimeout = scope.launch {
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
        synchronized(gattLock) {
            gatt?.let { old -> ops.failAll(old, GattOps.DISCONNECTED); runCatching { old.close() } }
            mtu = 23                           // a new link starts at the default until it's negotiated again
            rx = null
            // (null, or an exception, if Bluetooth went off just now or isn't allowed any more: then no callback ever comes)
            gatt = try { device.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE) } catch (e: RuntimeException) {
                AppState.log("Bluetooth connection couldn't start (${e.javaClass.simpleName})"); null }
        }
        if (gatt == null) {
            AppState.conn.value = Conn.SCANNING
            AppState.connDetail.value = "Couldn't connect. Trying again…"
            scheduleReconnect(5000)
        }
    }

    private companion object { const val BLUETOOTH_OFF = "Bluetooth is off" }

    private var failedTries = 0            // connection attempts the clip didn't answer, since the last success
    private var wasReady = false           // the link was up when it dropped (a real disconnect, always logged)

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!isCurrent(g)) {               // an older connection: never let it change the current one's state
                ops.failAll(g, GattOps.DISCONNECTED)
                if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                return
            }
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
                ops.failAll(g, GattOps.DISCONNECTED)
                g.close()
                synchronized(gattLock) { if (gatt === g) gatt = null }
                rx = null
                mtu = 23
                blobs.reset()
                AppState.conn.value = if (wanted) Conn.SCANNING else Conn.OFF
                AppState.connDetail.value = if (wanted) "Reconnecting…" else ""
                scheduleReconnect(3000)
            }
        }

        // Each callback completes only the operation waiting for exactly it (GattOps checks the connection too)
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && isCurrent(g)) mtu = newMtu.coerceIn(23, 517)
            ops.complete(g, GattOps.Kind.MTU, null, status)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            ops.complete(g, GattOps.Kind.DISCOVER, null, status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            ops.complete(g, GattOps.Kind.WRITE_CHAR, c.uuid, status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            ops.complete(g, GattOps.Kind.WRITE_DESC, d.characteristic?.uuid, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            ops.complete(g, GattOps.Kind.READ_CHAR, c.uuid, status, value)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            ops.complete(g, GattOps.Kind.READ_CHAR, c.uuid, status, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (isCurrent(g)) onNotify(c, value)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            if (isCurrent(g)) onNotify(c, v.copyOf())   // (the old API reuses the characteristic's array)
        }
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
        if (!isCurrent(g)) return
        mtu = 23
        ops.run(g, GattOps.Kind.MTU, null) { g.requestMtu(517) }   // (stays 23 if the clip says no)
        if (ops.run(g, GattOps.Kind.DISCOVER, null, 10000) { g.discoverServices() } != BluetoothGatt.GATT_SUCCESS) {
            AppState.log("Could not read the clip's services")
            g.disconnect(); return
        }
        val svc = g.getService(Protocol.SERVICE)
        val tx = svc?.getCharacteristic(Protocol.TX)
        rx = svc?.getCharacteristic(Protocol.RX)
        if (tx == null || rx == null) { AppState.log("This is not a Kotoba Lens clip"); g.disconnect(); return }
        // Without notifications from the clip nothing would ever arrive: don't report the link as ready
        if (!enableNotify(g, tx)) {
            AppState.log("Couldn't switch on messages from the clip; reconnecting")
            g.disconnect(); return
        }
        g.getService(Protocol.BATTERY_SERVICE)?.getCharacteristic(Protocol.BATTERY_LEVEL)?.let {
            if (!enableNotify(g, it)) AppState.log("Battery level updates from the clip couldn't be switched on")
        }
        g.getService(Protocol.DEVICE_INFO)?.getCharacteristic(Protocol.FIRMWARE_REV)?.let { c ->
            ops.read(g, c.uuid) { g.readCharacteristic(c) }?.let { AppState.clipFirmware.value = String(it).take(32) }
        }
        if (!isCurrent(g)) return
        settings.deviceAddress = dev.address
        AppState.conn.value = Conn.READY
        AppState.connDetail.value = "Connected"
        if (failedTries > 1) AppState.log("Clip answered after $failedTries tries")
        failedTries = 0
        wasReady = true
        AppState.log("Clip ready (firmware ${AppState.clipFirmware.value}, MTU $mtu)")
        listener.onReady()
    }

    /** True only if Android accepted it and the clip confirmed the descriptor write. */
    private suspend fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val d = c.getDescriptor(Protocol.CCCD) ?: return false
        val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return ops.run(g, GattOps.Kind.WRITE_DESC, c.uuid) {
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS
            else {
                @Suppress("DEPRECATION")
                d.value = v
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        } == BluetoothGatt.GATT_SUCCESS
    }

    // ------------------------------------------------------------ sending
    /** Sends one message. fast = no reply from the clip (used for big transfers). */
    suspend fun write(data: ByteArray, fast: Boolean = false): Boolean {
        val g = gatt ?: return false
        val c = rx ?: return false
        val type = if (fast) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        for (attempt in 0 until 3) {
            val r = ops.run(g, GattOps.Kind.WRITE_CHAR, c.uuid) {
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
    private fun onNotify(c: BluetoothGattCharacteristic, v: ByteArray) {
        if (c.uuid == Protocol.BATTERY_LEVEL) {
            if (v.isNotEmpty()) AppState.battery.value = (v[0].toInt() and 0xFF).coerceAtMost(100)
            return
        }
        if (c.uuid != Protocol.TX || v.isEmpty()) return
        when (v[0].toInt() and 0xFF) {
            Protocol.MSG_PHOTO_BEGIN, Protocol.MSG_PHOTO_CHUNK, Protocol.MSG_PHOTO_END,
            Protocol.MSG_MIC_BEGIN, Protocol.MSG_MIC_CHUNK, Protocol.MSG_MIC_END -> when (val d = blobs.onMessage(v)) {
                is BlobAssembler.Done.Photo -> listener.onPhoto(d.id, d.jpeg, d.reason, d.diff, d.takenAt)
                is BlobAssembler.Done.Mic -> listener.onMic(d.data, d.rate, d.codec, d.purpose)
                null -> {}
            }
            Protocol.MSG_PHOTO_READY -> if (v.size >= 12) {
                val len = get32(v, 2)
                if (len in 1..BlobAssembler.MAX_WIFI_PHOTO) listener.onPhotoReady(v[1].toInt() and 0xFF,
                    len.toInt(), v[6].toInt() and 0xFF, v[7].toInt() and 0xFF, get32(v, 8))
                else AppState.log("The clip offered a Wi-Fi photo of $len bytes; refused")
            }
            Protocol.MSG_EVENT -> if (v.size >= 3) listener.onEvent(v[1].toInt() and 0xFF, v[2].toInt() and 0xFF)
            Protocol.MSG_STATUS -> listener.onStatus(String(v, 1, v.size - 1))
            Protocol.MSG_OTA_ACK -> if (v.size >= 6) listener.onOtaAck(get32(v, 1), v[5].toInt() and 0xFF)
            Protocol.MSG_LOG -> String(v, 1, v.size - 1).let { AppState.log("Clip: " + com.kotobalens.AppLog.fromClip(it)); AppState.trialLog(it) }
        }
    }

}
