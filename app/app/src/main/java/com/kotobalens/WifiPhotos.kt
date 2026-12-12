package com.kotobalens

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.kotobalens.ble.BleClient
import com.kotobalens.ble.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Wi-Fi photo mode. When the phone is on your home Wi-Fi, the app asks the clip to join it too.
 * The clip then announces each photo over Bluetooth and the app fetches it over Wi-Fi in full size,
 * which is much faster than Bluetooth. The clip only answers requests carrying a random password it
 * sends over the encrypted Bluetooth link, and only while the phone is connected.
 *
 * Plain HTTP on your own network, through a direct socket (so the rest of the app stays HTTPS-only).
 */
class WifiPhotos(private val ctx: Context, private val scope: CoroutineScope, private val ble: () -> BleClient?) {
    private val s = Settings.get(ctx)
    @Volatile private var ip = ""
    @Volatile private var token = ""
    private var sentWanted: Boolean? = null
    private var sentCreds = ""
    private var retryAfter = 0L          // after a failure, wait before trying again
    private var verifiedToken = ""

    fun start() {
        scope.launch {
            while (true) { evaluate(); delay(60_000) }
        }
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { scope.launch { delay(2000); evaluate() } }
                override fun onLost(network: Network) { scope.launch { evaluate() } }
            })
        }
    }

    /** The clip (re)connected over Bluetooth. */
    fun onBleReady() {
        sentWanted = null
        sentCreds = ""
        verifiedToken = ""
        scope.launch { delay(1500); sendCredentials(); evaluate() }
    }

    fun onDisconnected() {
        sentWanted = null
        ip = ""; token = ""; verifiedToken = ""
        AppState.clipWifi.value = "off"
        AppState.clipIp.value = ""
    }

    fun settingsChanged() {
        if (!s.wifiPhotos) retryAfter = 0
        scope.launch { sendCredentials(); evaluate() }
    }

    /** The clip's status message. */
    fun onStatus(o: JSONObject) {
        if (!o.has("wifi")) return
        val state = o.optString("wifi")
        ip = o.optString("ip")
        token = o.optString("tok")
        AppState.clipIp.value = ip
        if (AppState.clipWifi.value != "unreachable" || state != "off") AppState.clipWifi.value = state
        when (state) {
            "failed" -> { retryAfter = System.currentTimeMillis() + 30 * 60_000L; sentWanted = null }
            "ready" -> if (token.isNotEmpty() && token != verifiedToken) scope.launch { verify() }
        }
    }

    /** Makes sure the phone can actually reach the clip (some routers keep devices apart). */
    private suspend fun verify() {
        val t = token
        val ok = withContext(Dispatchers.IO) { get("/ping?t=$t", 4000)?.let { String(it) == "ok" } ?: false }
        if (ok) {
            verifiedToken = t
            AppState.log("Wi-Fi photos on (clip at $ip)")
        } else {
            AppState.log("The phone can't reach the clip over Wi-Fi (some routers keep devices apart, or a " +
                "guest network). Photos keep going over Bluetooth; trying again in 30 minutes.")
            retryAfter = System.currentTimeMillis() + 30 * 60_000L
            ble()?.command(Protocol.CMD_WIFI, 0)
            sentWanted = false
            AppState.clipWifi.value = "unreachable"
        }
    }

    private suspend fun sendCredentials() {
        val b = ble() ?: return
        if (!b.ready || s.homeSsid.isBlank()) return
        val key = s.homeSsid + "\u0000" + s.homeWifiPass
        if (key == sentCreds) return
        val ssid = s.homeSsid.toByteArray()
        val pass = s.homeWifiPass.toByteArray()
        if (ssid.size > 32 || pass.size > 64) { AppState.log("Wi-Fi name or password too long for the clip"); return }
        val m = byteArrayOf(Protocol.CMD_WIFI_SET.toByte(), ssid.size.toByte()) + ssid + byteArrayOf(pass.size.toByte()) + pass
        if (b.write(m)) sentCreds = key
    }

    private suspend fun evaluate() {
        val b = ble() ?: return
        if (!b.ready) return
        val wanted = s.wifiPhotos && s.homeSsid.isNotBlank() && System.currentTimeMillis() >= retryAfter && onHomeWifi()
        if (wanted == sentWanted) return
        if (wanted) sendCredentials()
        if (b.command(Protocol.CMD_WIFI, if (wanted) 1 else 0)) sentWanted = wanted
    }

    // ------------------------------------------------------------ the phone's Wi-Fi
    private fun wifiNetwork(): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /** The name of the Wi-Fi the phone is on, "" if it isn't on Wi-Fi, or null if Android won't say. */
    fun currentSsid(): String? {
        if (wifiNetwork() == null) return ""
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val ssid = wm.connectionInfo?.ssid?.trim('"') ?: return null
        return if (ssid.isBlank() || ssid == "<unknown ssid>") null else ssid
    }

    /** True on your home Wi-Fi. If Android won't tell the network's name (location off), it tries anyway. */
    private fun onHomeWifi(): Boolean {
        val ssid = currentSsid() ?: return wifiNetwork() != null
        return ssid.isNotEmpty() && ssid == s.homeSsid
    }

    // ------------------------------------------------------------ fetching
    /** Fetches a photo the clip announced. Returns null if it fails (the clip then keeps or drops it). */
    suspend fun fetch(id: Int, len: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (ip.isEmpty() || token.isEmpty()) return@withContext null
        val data = get("/photo?id=$id&t=$token", 15_000)
        if (data == null || data.size != len) null else data
    }

    private fun get(path: String, timeoutMs: Int): ByteArray? = runCatching {
        val host = ip
        Socket().use { so ->
            wifiNetwork()?.bindSocket(so)
            so.connect(InetSocketAddress(host, 80), 3000)
            so.soTimeout = timeoutMs
            so.getOutputStream().apply {
                write("GET $path HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
                flush()
            }
            val inp = BufferedInputStream(so.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val c = inp.read()
                if (c < 0 || head.length > 4096) return@runCatching null
                head.append(c.toChar())
            }
            val lines = head.split("\r\n")
            if (lines[0].split(' ').getOrNull(1) != "200") return@runCatching null
            val length = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull()
            if (length != null) {
                val buf = ByteArray(length)
                var got = 0
                while (got < length) {
                    val n = inp.read(buf, got, length - got)
                    if (n < 0) break
                    got += n
                }
                if (got == length) buf else null
            } else {
                val out = ByteArrayOutputStream()
                inp.copyTo(out)
                out.toByteArray()
            }
        }
    }.getOrNull()
}
