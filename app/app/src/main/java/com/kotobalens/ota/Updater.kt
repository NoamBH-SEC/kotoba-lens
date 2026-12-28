package com.kotobalens.ota

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.ble.BleClient
import com.kotobalens.ble.Protocol
import com.kotobalens.ble.put32
import com.kotobalens.trying
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates without a computer.
 * Your GitHub repository builds the app and the clip firmware in the cloud and publishes them as a "release".
 * This downloads them: the app installs like any downloaded app; the firmware goes to the clip over Bluetooth.
 *
 * How the clip update is kept safe:
 *  - Only your paired phone can send it (the Bluetooth link is encrypted and bonded).
 *  - The phone sends a SHA-256 fingerprint of the file first. The clip checks the whole file against it before
 *    installing, so a damaged or incomplete file is thrown away.
 *  - The clip keeps its old firmware. If the new one doesn't start and reconnect to your phone within
 *    10 minutes, it goes back to the old one by itself.
 */
class Updater(private val ctx: Context) {
    private val settings = Settings.get(ctx)

    class Asset(val name: String, val apiUrl: String, val size: Long)
    class Release(
        val tag: String,
        val version: String,
        val assets: List<Asset>,
        val notes: String = "",      // "What changed", from the release page
        val date: String = "",       // yyyy-mm-dd
    ) {
        fun asset(name: String) = assets.firstOrNull { it.name == name }
    }

    companion object {
        const val FIRMWARE_ASSET = "firmware-ota.bin"
        const val FIRMWARE_SHA_ASSET = "firmware-ota.bin.sha256"
        const val APK_ASSET = "KotobaLens.apk"
        /** The size of each of the clip's two firmware slots (app0 and app1 in firmware/KotobaLens/partitions.csv). */
        const val MAX_FIRMWARE = 0x260000

        /** "v2.0.14-probe" as its numbers and the label of a test build ("probe", or ""). */
        private fun parse(v: String): Pair<List<Int>, String> {
            val t = v.trim().removePrefix("v")
            return t.substringBefore('-').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 } to t.substringAfter('-', "")
        }

        private fun compareNumbers(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }

        /** Compares versions like 2.0.14 and 2.0.9 by number. With the same numbers, a real release is newer than a test build of it. */
        fun newer(a: String, b: String): Boolean {
            val x = parse(a); val y = parse(b)
            val d = compareNumbers(x.first, y.first)
            return if (d != 0) d > 0 else x.second.isEmpty() && y.second.isNotEmpty()
        }

        /** The same build: a test release is called 2.0.14-probe, but its firmware says 2.0.14. */
        fun sameBuild(a: String, b: String) = compareNumbers(parse(a).first, parse(b).first) == 0

        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }

    private fun open(url: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (settings.githubToken.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + settings.githubToken)
        return c
    }

    private fun parseRelease(o: JSONObject): Release {
        val arr = o.getJSONArray("assets")
        val assets = (0 until arr.length()).map {
            val a = arr.getJSONObject(it)
            Asset(a.getString("name"), a.getString("url"), a.optLong("size"))
        }
        val tag = o.getString("tag_name")
        // Keep only the "What changed" part of the release notes
        val body = o.optString("body").substringBefore("## Install").removePrefix("## What changed").trim()
        return Release(tag, tag.removePrefix("v"), assets, body, o.optString("published_at").take(10))
    }

    private fun repoOrError(): String {
        val repo = settings.githubRepo
        require(repo.contains('/')) { "Enter your GitHub repository in Settings (like yourname/kotoba-lens)" }
        return repo
    }

    /** Reads the newest release of your repository. */
    suspend fun latest(): Result<Release> = withContext(Dispatchers.IO) {
        runCatching {
            val c = open("https://api.github.com/repos/${repoOrError()}/releases/latest", "application/vnd.github+json")
            val code = c.responseCode
            if (code == 404) error("No release found. Has the GitHub build finished? (Private repo? Add a token.)")
            if (code != 200) error("GitHub answered $code")
            parseRelease(JSONObject(c.inputStream.bufferedReader().use { it.readText() }))
        }
    }

    /** The most recent releases, newest first, so you can go back to an earlier version of the clip's firmware. */
    suspend fun recent(count: Int = 15): Result<List<Release>> = withContext(Dispatchers.IO) {
        runCatching {
            val c = open("https://api.github.com/repos/${repoOrError()}/releases?per_page=$count", "application/vnd.github+json")
            if (c.responseCode != 200) error("GitHub answered ${c.responseCode}")
            val arr = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            (0 until arr.length()).map { parseRelease(arr.getJSONObject(it)) }
        }
    }

    /** Downloads a release file into memory: the clip's firmware, which is checked and sent from there. */
    suspend fun download(a: Asset, progress: (String) -> Unit): ByteArray =
        java.io.ByteArrayOutputStream(a.size.coerceIn(0, 8_000_000).toInt()).also { download(a, it, progress) }.toByteArray()

    /** Downloads a release file into [out] as it arrives (works for private repositories too, with a token). Returns its size. */
    private suspend fun download(a: Asset, out: java.io.OutputStream, progress: (String) -> Unit): Long = withContext(Dispatchers.IO) {
        var c = open(a.apiUrl, "application/octet-stream")
        c.instanceFollowRedirects = false
        if (c.responseCode in 301..308) {
            // GitHub sends us to its file server; that link already carries permission, so no token is sent there.
            val loc = c.getHeaderField("Location") ?: error("Download failed (no address)")
            c.disconnect()
            c = URL(loc).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 60000
        }
        if (c.responseCode != 200) error("Download failed (${c.responseCode})")
        var total = 0L
        c.inputStream.use { ins ->
            val buf = ByteArray(65536)
            while (true) {
                ensureActive()
                val n = ins.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
                if (a.size > 0) progress("Downloading ${a.name}: ${total * 100 / a.size}%")
            }
        }
        total
    }

    /**
     * Downloads a release file and checks it, failing closed: the size must match what GitHub lists, and
     * if `shaAsset` is given, the published SHA-256 must be there and match. Returns the bytes or an error.
     */
    suspend fun downloadChecked(r: Release, name: String, shaAsset: String?, progress: (String) -> Unit): Result<ByteArray> {
        val a = r.asset(name) ?: return Result.failure(IllegalStateException("The release ${r.version} has no $name."))
        val bin = trying { download(a, progress) }.getOrElse { return Result.failure(it) }
        if (a.size > 0 && bin.size.toLong() != a.size)
            return Result.failure(IllegalStateException("Download incomplete (${bin.size} of ${a.size} bytes). Try again."))
        if (shaAsset != null) {
            val sa = r.asset(shaAsset) ?: return Result.failure(IllegalStateException("The release has no checksum for $name."))
            val published = trying { String(download(sa) {}).trim().take(64).lowercase() }.getOrNull()
                ?: return Result.failure(IllegalStateException("Couldn't download the checksum. Try again."))
            if (published.length != 64 || published != hex(sha256(bin)))
                return Result.failure(IllegalStateException("The download was damaged (fingerprint didn't match). Try again."))
        }
        return Result.success(bin)
    }

    /** Straight onto the storage (the app is tens of MB), and under its real name only once it's all there. */
    private suspend fun downloadFile(a: Asset, dir: File, progress: (String) -> Unit): File {
        val part = File(dir, a.name + ".part")
        try {
            val got = part.outputStream().use { download(a, it, progress) }
            if (a.size > 0 && got != a.size) error("Download incomplete ($got of ${a.size} bytes). Try again.")
            val f = File(dir, a.name)
            if (!part.renameTo(f)) error("Couldn't save the download")
            return f
        } finally { part.delete() }
    }

    // ------------------------------------------------------------ the app itself
    /** Downloads the new app and opens Android's installer (you tap Update). */
    suspend fun updateApp(r: Release, progress: (String) -> Unit): String {
        // (Android itself checks the APK's signature; the size check catches a cut-off download early)
        val a = r.asset(APK_ASSET) ?: return "The release ${r.version} has no $APK_ASSET."
        val f = trying { withContext(Dispatchers.IO) { downloadFile(a, File(ctx.cacheDir, "updates").apply { mkdirs() }, progress) } }
            .getOrElse { return it.message ?: "Download failed" }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(i)
        return "Opening the installer…"
    }

    // ------------------------------------------------------------ the clip
    private var ack: CompletableDeferred<Pair<Long, Int>>? = null
    @Volatile private var resendFrom = -1L
    @Volatile private var finalState = -1

    /** The service passes the clip's replies here. */
    fun onOtaAck(offset: Long, state: Int) {
        when (state) {
            Protocol.OTA_RESEND -> resendFrom = offset
            Protocol.OTA_RECEIVING -> {}
            else -> finalState = state
        }
        ack?.complete(offset to state)
    }

    private suspend fun waitAck(ms: Long): Pair<Long, Int>? {
        val d = CompletableDeferred<Pair<Long, Int>>()
        ack = d
        return withTimeoutOrNull(ms) { d.await() }
    }

    /**
     * Installs the voice commands speech model on the clip over Wi-Fi (no USB): downloads srmodels.bin from
     * the newest release, checks it, and sends it to the clip, which writes it, checks it again and restarts.
     */
    suspend fun installSpeechModel(progress: (String) -> Unit): String {
        if (!com.kotobalens.video.ClipVideos.ready()) return "The clip needs to be on Wi-Fi for this (see Clip Wi-Fi above)."
        val r = latest().getOrElse { return it.message ?: "Couldn't check GitHub" }
        val bin = downloadChecked(r, "srmodels.bin", "srmodels.bin.sha256") { progress("Downloading the speech model… $it") }
            .getOrElse { return it.message ?: "Download failed" }
        val sha = hex(sha256(bin))
        AppState.log("Speech model: sending ${bin.size / 1024} KB from ${r.version} to the clip over Wi-Fi")
        val ip = com.kotobalens.video.ClipVideos.ip(); val key = com.kotobalens.video.ClipVideos.key()
        return withContext(Dispatchers.IO) {
            runCatching {
                com.kotobalens.video.ClipHttp.request(ctx, ip, 81, "POST", "/model?k=$key", mapOf("X-Sha256" to sha),
                    connectMs = 6000, readMs = 120_000, payload = bin) { sent, total ->
                    progress("Sending to the clip: ${sent * 100 / total}%")
                }.use { resp ->
                    progress("The clip is checking it…")
                    // On success the clip restarts straight after answering, so its answer isn't read to the end
                    // (waiting for it made a good install look like "Read timed out")
                    if (resp.code == 200) "Installed. The clip restarts to use it; it listens again when it reconnects."
                    else "The clip said: " + resp.body.readBytes().toString(Charsets.UTF_8).trim()
                }
            }.getOrElse { "Sending failed: ${it.message}" }
        }.also { AppState.log("Speech model: $it") }
    }

    /** Sends new firmware to the clip. Returns a message for the screen. */
    suspend fun updateClip(ble: BleClient, r: Release, progress: (String) -> Unit): String {
        if (!ble.ready) return "Connect the clip first."
        AppState.clipUpdating.value = true
        AppState.log("Update: sending firmware ${r.version} to the clip (it has ${AppState.clipFirmware.value.ifEmpty { "?" }})")
        val t0 = System.currentTimeMillis()
        try {
            finalState = -1
            val result = updateClipInner(ble, r, progress)
            if (finalState == Protocol.OTA_VERIFIED) AppState.trialStarts(r.version)
            AppState.log("Update: $result (${(System.currentTimeMillis() - t0) / 1000} s)")
            return result
        }
        finally {
            AppState.clipUpdating.value = false
            com.kotobalens.NarratorService.instance?.wifi?.retryNow()   // the clip's Wi-Fi back on
        }
    }

    private suspend fun updateClipInner(ble: BleClient, r: Release, progress: (String) -> Unit): String {
        if ((r.asset(FIRMWARE_ASSET)?.size ?: 0) > MAX_FIRMWARE) return "Firmware file is too big for the clip."
        // Checked against the size and fingerprint published with it; nothing unchecked goes to the clip
        val bin = downloadChecked(r, FIRMWARE_ASSET, FIRMWARE_SHA_ASSET, progress).getOrElse { return it.message ?: "Download failed" }
        val sha = sha256(bin)
        if (bin.size > MAX_FIRMWARE) return "Firmware file is too big for the clip."

        finalState = -1
        resendFrom = -1
        val begin = ByteArray(1 + 4 + 32)
        begin[0] = Protocol.CMD_OTA_BEGIN.toByte()
        put32(begin, 1, bin.size.toLong())
        System.arraycopy(sha, 0, begin, 5, 32)
        val wait = CompletableDeferred<Pair<Long, Int>>()
        ack = wait
        // The clip may have dropped Bluetooth during the download (or be restarting): wait for it.
        // Its Wi-Fi goes off for the update: Wi-Fi and Bluetooth share one radio, and Wi-Fi trying to join
        // a network leaves Bluetooth little time. Then a few tries to start.
        var first: Pair<Long, Int>? = null
        for (attempt in 1..4) {
            var waited = 0
            while (!ble.ready && waited < 30_000) {
                progress("Waiting for the clip to reconnect…"); delay(500); waited += 500
            }
            if (!ble.ready) return "The clip isn't connected (it may be restarting or out of range). Try again when Home says connected."
            if (attempt == 1) { progress("Getting the clip ready…"); ble.command(Protocol.CMD_WIFI, 0); delay(1500) }
            progress("Starting the update" + (if (attempt > 1) " (try $attempt)…" else "…"))
            if (ble.write(begin)) {
                first = withTimeoutOrNull(6000) { wait.await() }
                if (first != null) break
            }
            delay(2000)
        }
        if (first == null) return "Couldn't start the update: the clip didn't answer over Bluetooth. Keep the phone " +
            "next to the clip and try again; if it keeps failing, turn Voice commands off first."
        if (first.second == Protocol.OTA_TOO_BIG) return "The clip says the firmware is too big or it's out of memory."

        val size = ble.chunkSize
        var off = 0L
        val t0 = System.currentTimeMillis()
        var lastShown = 0L
        while (off < bin.size) {
            if (!ble.ready) return "Bluetooth disconnected during the update. Nothing was changed; try again."
            if (resendFrom >= 0) { off = resendFrom; resendFrom = -1; delay(50) }
            val n = minOf(size.toLong(), bin.size - off).toInt()
            val m = ByteArray(5 + n)
            m[0] = Protocol.CMD_OTA_CHUNK.toByte()
            put32(m, 1, off)
            System.arraycopy(bin, off.toInt(), m, 5, n)
            if (!ble.write(m, fast = true)) { delay(100); continue }
            off += n
            if (off - lastShown > 8192 || off == bin.size.toLong()) {
                lastShown = off
                val pct = off * 100 / bin.size
                val secs = (System.currentTimeMillis() - t0) / 1000
                progress("Sending to clip: $pct% (${secs}s)")
            }
        }
        // Let the clip catch up, then finish
        delay(300)
        if (resendFrom >= 0) return updateClipResume(ble, bin, progress)
        progress("Clip is checking the file…")
        ble.write(byteArrayOf(Protocol.CMD_OTA_END.toByte()))
        var waited = 0
        while (finalState < 0 && waited < 30000) {
            if (resendFrom >= 0) return updateClipResume(ble, bin, progress)
            delay(100); waited += 100
        }
        return when (finalState) {
            Protocol.OTA_VERIFIED -> "Checked and installed. The clip is restarting into firmware ${r.version}. " +
                "Leave it on and near the phone for 3 minutes, or it goes back to the old version."
            Protocol.OTA_BAD_CHECKSUM -> "The clip rejected the file (fingerprint didn't match). Nothing was changed."
            Protocol.OTA_FLASH_ERROR -> "The clip couldn't write the new firmware. Nothing was changed."
            else -> "No answer from the clip. If it restarted, check the firmware version after it reconnects."
        }
    }

    /** Sends the rest after the clip asked for a missing piece. */
    private suspend fun updateClipResume(ble: BleClient, bin: ByteArray, progress: (String) -> Unit): String {
        var tries = 0
        while (resendFrom >= 0 && tries < 20) {
            tries++
            var off = resendFrom
            resendFrom = -1
            AppState.log("Clip asked to resend from $off")
            while (off < bin.size) {
                val n = minOf(ble.chunkSize.toLong(), bin.size - off).toInt()
                val m = ByteArray(5 + n)
                m[0] = Protocol.CMD_OTA_CHUNK.toByte(); put32(m, 1, off)
                System.arraycopy(bin, off.toInt(), m, 5, n)
                if (!ble.write(m, fast = true)) return "Bluetooth problem during the update. Try again."
                off += n
                if (resendFrom >= 0) break
            }
            delay(300)
            if (resendFrom < 0) {
                progress("Clip is checking the file…")
                ble.write(byteArrayOf(Protocol.CMD_OTA_END.toByte()))
                var waited = 0
                while (finalState < 0 && resendFrom < 0 && waited < 30000) { delay(100); waited += 100 }
            }
        }
        return if (finalState == Protocol.OTA_VERIFIED) "Checked and installed. The clip is restarting."
        else "The update didn't finish. Nothing was changed; try again."
    }
}
