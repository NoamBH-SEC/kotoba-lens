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
import com.kotobalens.video.HttpLimits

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
    /**
     * The Video screen is open (or live view is on): keep the clip on Wi-Fi. Leaving the screen keeps it on
     * for a while more, so moving between screens never makes the clip drop off and join again.
     */
    @Volatile var videoWanted = false
        set(v) {
            if (field == v) return
            field = v
            if (!v) videoHoldUntil = System.currentTimeMillis() + VIDEO_HOLD_MS
            scope.launch { evaluate() }          // (not retryNow: that would reset what the screen shows)
        }
    @Volatile private var videoHoldUntil = 0L
    private val VIDEO_HOLD_MS = 10 * 60_000L

    /** "Connect" on the Clip tab: keep the clip on Wi-Fi for the next 10 minutes, even if nothing else needs it. */
    @Volatile var manualUntil = 0L
        private set
    val manual get() = System.currentTimeMillis() < manualUntil
    fun disconnectNow() { manualUntil = 0; videoHoldUntil = 0; scope.launch { evaluate() } }

    fun hasLocation(): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(ctx,
        android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    internal fun locationOn(): Boolean = runCatching {
        ctx.getSystemService(android.location.LocationManager::class.java)?.let {
            androidx.core.location.LocationManagerCompat.isLocationEnabled(it) } ?: true
    }.getOrDefault(true)

    /**
     * Retry / Try again: tries now, then says in plain words what happened or what's in the way, so the button
     * always shows a result. Waits up to about 8 s for the clip.
     */
    suspend fun retryAndExplain(): String {
        if (com.kotobalens.video.WifiOnly.on.value) return "The clip is on Wi-Fi, sending a video."
        val b = ble()
        if (b == null || !b.ready) return "Connect the clip first (Bluetooth)."
        if (!s.clipWifi) return "Clip Wi-Fi is switched off."
        val nets = s.clipNetworks
        if (nets.isEmpty()) return "No network is saved for the clip yet: Settings → The clip → Wi-Fi."
        val onWifi = wifiNetwork() != null
        val name = currentSsid()
        manualUntil = maxOf(manualUntil, System.currentTimeMillis() + VIDEO_HOLD_MS)   // something to join for
        retryNow()
        val hint = when {
            !onWifi && nets.none { it.hotspot } -> return "The phone isn't on Wi-Fi, and no hotspot is saved for the clip " +
                "(Settings → The clip → Wi-Fi → Add the phone's hotspot)."
            onWifi && name == null && !hasLocation() -> "The app isn't allowed to see which Wi-Fi the phone is on (Location " +
                "isn't allowed: a \"Only this time\" permission runs out when the app closes). Allow Location below, " +
                "choosing \"While using the app\". Meanwhile the clip tries \"${s.lastClipSsid.ifEmpty { "your saved network" }}\". "
            onWifi && name == null && !locationOn() -> "Location is switched off on the phone, so Android won't say which Wi-Fi it's on. " +
                "Switch Location on. Meanwhile the clip tries \"${s.lastClipSsid.ifEmpty { "your saved network" }}\". "
            onWifi && name != null && nets.none { it.ssid == name } -> return "The phone is on \"$name\", which isn't saved for the " +
                "clip: type its password in Settings → The clip → Wi-Fi."
            else -> ""
        }
        for (i in 0 until 16) {
            kotlinx.coroutines.delay(500)
            if (AppState.clipWifi.value == "ready") return hint + "Connected: the clip is on \"${AppState.clipWifiNetwork.value}\"."
        }
        return hint + when (AppState.clipWifi.value) {
            "connecting" -> "The clip is still joining \"${AppState.clipWifiNetwork.value}\"…"
            "failed" -> "The clip couldn't join \"${AppState.clipWifiNetwork.value}\": check its password in Settings → The clip → Wi-Fi."
            "unreachable" -> "The clip joined, but the phone can't reach it (a VPN, or a router that keeps devices apart)."
            else -> if (AppState.clipWifiNetwork.value.isEmpty()) "Nothing was sent to the clip: no saved network matches." +
                " Check Settings → The clip → Wi-Fi." else "The clip hasn't answered yet; it retries every 10 seconds."
        }
    }

    /** Forget earlier failures and try Wi-Fi again now (opening the Video screen, the switch, "Try again"). */
    fun retryNow() {
        if (com.kotobalens.video.WifiOnly.on.value) return      // it's on Wi-Fi, busy sending a file
        retryAfter = 0
        sentWanted = null
        sentCreds = ""
        verifiedToken = ""
        AppState.clipWifi.value = "off"
        scope.launch { sendCredentials(); evaluate() }
    }


    fun start() {
        scope.launch {
            while (true) {
                evaluate()
                // Not reached yet (a VPN, a router that keeps devices apart): try reaching the clip again
                if (AppState.clipWifi.value == "unreachable" && token.isNotEmpty() && token != verifiedToken &&
                    System.currentTimeMillis() >= retryAfter) verify()
                delay(10_000)
            }
        }
        registerNetworkCallback()
    }

    // Kept so it can be unregistered when the service stops (it holds this object, and through it the service)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    private fun registerNetworkCallback() {
        if (netCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            // A moment after joining, so Android can tell the name; also forget the old network's name
            override fun onAvailable(network: Network) { ssidNet = null; ssidName = null; scope.launch { delay(2000); evaluate() } }
            override fun onLost(network: Network) { scope.launch { evaluate() } }
        }
        try {
            ctx.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(cb) ?: return
            netCallback = cb
        } catch (e: RuntimeException) {          // SecurityException, or too many callbacks for this app
            AppState.log("Wi-Fi: couldn't watch the phone's network (${e.javaClass.simpleName}); checks every 10 s instead")
        }
    }

    /** The service is stopping: stop watching the phone's network. Safe to call more than once. */
    @Synchronized
    fun stop() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching { ctx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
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
        if (com.kotobalens.video.WifiOnly.on.value) return      // still there, over Wi-Fi: its address and key stay in use
        ip = ""; token = ""; verifiedToken = ""
        AppState.clipWifi.value = "off"
        AppState.clipIp.value = ""
    }

    /**
     * A setting changed. Network names and passwords are only sent once you've stopped typing for a moment
     * (this is called after a short pause), and a new name or password is tried straight away.
     */
    fun settingsChanged() {
        val creds = network()?.let { it.ssid + "\u0000" + it.pass } ?: ""
        if (creds != sentCreds || !s.wifiPhotos) { retryAfter = 0; sentWanted = null }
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
            // "failed": the clip keeps trying by itself every 10 seconds, so nothing to do here
            "ready" -> if (token.isNotEmpty() && token != verifiedToken && System.currentTimeMillis() >= retryAfter) scope.launch { verify() }
        }
    }

    /** Makes sure the phone can actually reach the clip (some routers keep devices apart). */
    private suspend fun verify() {
        val t = token
        val ok = withContext(Dispatchers.IO) { get("/ping?t=$t", 4000)?.let { String(it) == "ok" } ?: false }
        if (ok) {
            verifiedToken = t
            if (AppState.clipWifi.value == "unreachable") AppState.clipWifi.value = "ready"
            AppState.log("Wi-Fi photos on (clip at $ip)")
        } else {
            AppState.log("The phone can't reach the clip at $ip on \"${AppLog.hide(AppState.clipWifiNetwork.value)}\"" +
                (if (com.kotobalens.video.ClipHttp.vpnOn(ctx)) ": a VPN is on on this phone and blocks it."
                else " (some routers keep devices apart, a guest network, or a VPN on the phone).") +
                " Photos keep going over Bluetooth.")
            // The clip stays on Wi-Fi (it sends photos over Bluetooth meanwhile); check again in 10 seconds
            retryAfter = System.currentTimeMillis() + 10_000
            AppState.clipWifi.value = "unreachable"
        }
    }

    /**
     * Which network the clip joins. One rule: the network the phone is on, if it's saved; when the phone isn't
     * on Wi-Fi, the phone's hotspot (if saved). It doesn't depend on the screen you're on, so switching
     * screens never moves the clip to another network.
     */
    fun network(): Settings.ClipNet? {
        val nets = s.clipNetworks
        val now = currentSsid()
        val pick = when {
            // Android sometimes doesn't say the name for a moment: keep the last answer rather than turning the
            // clip's Wi-Fi off and on (with Location off it never says, so nothing is kept for long)
            // Android won't say at all (Location not allowed, e.g. a "Only this time" permission that ran out, or
            // Location switched off): the phone is still on Wi-Fi, so try the network it was on last, or the only
            // saved one. Worst case the clip tries a network that isn't here and the screen says it couldn't join.
            now == null -> lastNet?.takeIf { l -> nets.any { it.ssid == l.ssid } && System.currentTimeMillis() - lastNetAt < 60_000 }
                ?: nets.filter { !it.hotspot }.let { home -> home.firstOrNull { it.ssid == s.lastClipSsid } ?: home.singleOrNull() }
            now.isNotEmpty() -> nets.firstOrNull { it.ssid == now }   // the phone's network (null: not saved yet)
            else -> nets.firstOrNull { it.hotspot }              // the phone is on mobile data: its hotspot
        }
        if (now != null) { lastNet = pick; lastNetAt = System.currentTimeMillis() }
        return pick
    }
    @Volatile private var lastNet: Settings.ClipNet? = null
    @Volatile private var lastNetAt = 0L

    private suspend fun sendCredentials() {
        val b = ble() ?: return
        if (!b.ready) return
        val net = network() ?: return
        val name = net.ssid; val password = net.pass
        val key = name + "\u0000" + password
        AppState.clipWifiNetwork.value = name
        if (key == sentCreds) return
        val ssid = name.toByteArray()
        val pass = password.toByteArray()
        if (ssid.size > 32 || pass.size > 64) { AppState.log("Wi-Fi name or password too long for the clip"); return }
        val m = byteArrayOf(Protocol.CMD_WIFI_SET.toByte(), ssid.size.toByte()) + ssid + byteArrayOf(pass.size.toByte()) + pass
        if (b.write(m)) {
            sentCreds = key
            if (!net.hotspot) s.lastClipSsid = name
            AppState.log("Wi-Fi: asked the clip to use \"${AppLog.hide(name)}\"" + (if (net.hotspot) " (the phone's hotspot)" else " (the phone's Wi-Fi)"))
        }
    }

    private suspend fun evaluate() {
        val b = ble() ?: return
        if (!b.ready) return
        // Nothing needs the clip on Wi-Fi: don't look up the network's name at all (Android counts that as
        // using your location)
        val maybe = s.clipWifi && !AppState.clipUpdating.value &&
            (s.wifiPhotos || videoWanted || com.kotobalens.video.VideoJobs.needsClip() || System.currentTimeMillis() < videoHoldUntil || manual)
        val net = if (maybe) network() else null
        AppState.clipWifiNetwork.value = net?.ssid ?: ""
        val photos = s.wifiPhotos && net != null
        val video = net != null && (videoWanted || com.kotobalens.video.VideoJobs.needsClip() || System.currentTimeMillis() < videoHoldUntil)
        val asked = net != null && manual
        val wanted = s.clipWifi && (photos || video || asked) && !AppState.clipUpdating.value
        if (wanted) sendCredentials()
        if (wanted == sentWanted) return
        if (wanted) sendCredentials()
        if (b.command(Protocol.CMD_WIFI, if (wanted) 1 else 0)) {
            sentWanted = wanted
            AppState.log("Wi-Fi: clip Wi-Fi " + (if (wanted) "on (" + listOfNotNull(if (photos) "photos" else null,
                if (video) "video" else null, if (asked) "Connect" else null).joinToString(", ") + ")" else "off" +
                (if (!s.clipWifi) " (switched off)" else if (AppState.clipUpdating.value) " (updating)" else " (not needed now)")))
        }
    }

    // ------------------------------------------------------------ the phone's Wi-Fi
    private fun wifiNetwork(): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /**
     * The name of the Wi-Fi the phone is on, "" if it isn't on Wi-Fi, or null if Android won't say.
     *
     * Android only gives the name to apps with Location allowed, and counts each look as using your location
     * (Samsung's location dot). So the name is looked up once per network the phone joins and remembered for as
     * long as the phone stays on it; whether the phone is on Wi-Fi at all is known without Location. If Android
     * doesn't say (Location off, or a moment after joining), it asks again after a minute at most.
     */
    fun currentSsid(): String? {
        val n = wifiNetwork() ?: run { ssidNet = null; ssidName = null; return "" }
        if (n == ssidNet) ssidName?.let { return it }
        val now = System.currentTimeMillis()
        if (n == ssidNet && now - ssidAskedAt < 60_000) return null
        ssidNet = n; ssidAskedAt = now
        val wm = ctx.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val ssid = wm.connectionInfo?.ssid?.trim('"')
        ssidName = ssid?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        return ssidName
    }
    @Volatile private var ssidNet: Network? = null
    @Volatile private var ssidName: String? = null
    @Volatile private var ssidAskedAt = 0L

    /** Location was just allowed: look the name up again now rather than after a minute. */
    fun locationAllowed() { ssidNet = null; ssidName = null; scope.launch { evaluate() } }


    // ------------------------------------------------------------ fetching
    /**
     * Fetches a photo the clip announced. Returns null if it fails (the clip then keeps or drops it). The answer
     * must be a 200 with exactly the announced number of bytes (at most HttpLimits.MAX_CLIP_PHOTO, enforced while
     * reading, whatever Content-Length says) and must start like a JPEG.
     */
    suspend fun fetch(id: Int, len: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (ip.isEmpty() || token.isEmpty()) return@withContext null
        if (len <= 0 || len > HttpLimits.MAX_CLIP_PHOTO) return@withContext null
        val data = get("/photo?id=$id&t=$token", 15_000, len.toLong()) ?: return@withContext null
        if (data.size != len || !HttpLimits.looksLikeJpeg(data)) {
            AppState.log("A Wi-Fi photo arrived incomplete or damaged (${data.size} of $len bytes); skipped")
            null
        } else data
    }

    /** A 200 answer's body, at most [max] bytes; null on any other answer or error. */
    private fun get(path: String, timeoutMs: Int, max: Long = 64): ByteArray? = runCatching {
        val (code, body) = com.kotobalens.video.ClipHttp.get(ctx, ip, 80, path, readMs = timeoutMs, max = max, connectMs = 3000)
        if (code == 200) body else null
    }.getOrNull()
}
