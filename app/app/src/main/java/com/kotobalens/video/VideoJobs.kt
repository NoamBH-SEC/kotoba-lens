package com.kotobalens.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.kotobalens.AppState
import com.kotobalens.MainActivity
import com.kotobalens.R
import com.kotobalens.Settings
import com.kotobalens.ui.counted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The queue of video work: getting files from the clip, and turning recordings into 720p MP4s (with optional AI
 * smoothing). Files come over one after another, each as fast as it can; at the same time one video is being made, so
 * a download never waits for that. Runs in a foreground service, so it keeps going with the screen off. The Video
 * screen, the clip's files and the notification show it ([rows]).
 */
object VideoJobs {
    sealed class Job(val label: String) {
        /** Download from the clip, then make the MP4. */
        class FromClip(val item: ClipVideos.Item, val smoothFps: Int) : Job(whenMade(item)) {
            /** The phone's copy was fetched only for this, so it goes afterwards. Not if you had downloaded it yourself. */
            @Volatile var ownCopy = false
        }
        /** Download from the clip, keep that file in the app, and put an MP4 as filmed in the Gallery (which can't show the clip's own files). */
        class Download(val item: ClipVideos.Item) : Job(whenMade(item))
        /** A recording that was cut short, watched while it comes over from its start: the clip keeps its copy, whatever "Delete after downloading" says. */
        class Watch(val item: ClipVideos.Item) : Job(whenMade(item))
        /** Any other file on the clip's card, into Downloads (photos: the Gallery). */
        class SaveFile(val entry: ClipFiles.Entry) : Job(entry.name)
        /** Make the MP4 from a video already on the phone. */
        class Convert(val file: File, val smoothFps: Int, val takenAt: Long) : Job(file.name)

        /** After the download it still has to be made into an MP4. */
        val makes get() = this is FromClip || this is Download

        /** The clip's file it is about, if any. */
        val clipName: String? get() = when (this) {
            is FromClip -> item.name; is Download -> item.name; is Watch -> item.name; is SaveFile -> entry.name; is Convert -> null
        }
    }

    enum class State { WAITING, DOWNLOADING, READY, MAKING, FAILED }      // READY: downloaded, waiting for its turn to be made

    /** One line of the queue, as the screens show it. [part] is 0 to 1. */
    data class Row(val id: Int, val job: Job, val state: State = State.WAITING, val text: String = "", val part: Float = 0f,
                   /** Failed after the download: while making the video. */
                   val making: Boolean = false)

    internal class Task(val id: Int, val job: Job) {
        @Volatile var cancelled = false
        @Volatile var converter: VideoConverter? = null
        @Volatile var file: File? = null
        @Volatile var note = ""                          // what became of the clip's copy, for the message at the end
    }

    data class Made(val name: String, val uri: String, val made: Long, val seconds: Double, val fps: Double, val smoothed: Boolean)

    private val tasks = LinkedHashMap<Int, Task>()       // guarded by the object, like everything about the queue
    private var ids = 0
    /** Finished since the queue was last empty (for "2 of 5"). */
    var finished = 0; private set
    val rows = MutableStateFlow<List<Row>>(emptyList())
    val lastMessage = MutableStateFlow("")
    val changed = MutableStateFlow(0)     // the lists below changed
    /** The clip is sending a file the slow way (older firmware): it answers nothing else on that page until it's done. */
    val downloading = MutableStateFlow(false)

    private val dateFmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
    private fun whenMade(i: ClipVideos.Item) = if (i.takenAt > 0) synchronized(dateFmt) { dateFmt.format(Date(i.takenAt)) } else i.name

    private fun same(a: Job, b: Job) = a::class == b::class && a.clipName == b.clipName &&
        (a !is Job.Convert || a.file == (b as Job.Convert).file) && (a !is Job.SaveFile || a.entry.path == (b as Job.SaveFile).entry.path)

    /** Adds to the queue, unless the same thing is in it already. */
    fun add(ctx: Context, vararg jobs: Job) {
        synchronized(this) {
            for (job in jobs) {
                val twin = rows.value.firstOrNull { same(it.job, job) }
                if (twin != null && twin.state != State.FAILED && tasks[twin.id]?.cancelled == false) continue
                if (twin?.state == State.FAILED) drop(twin.id)
                if (rows.value.none { it.state != State.FAILED }) finished = 0
                val t = Task(++ids, job)
                tasks[t.id] = t
                rows.value = rows.value + Row(t.id, job)
            }
        }
        changed.value++
        start(ctx)
    }

    private fun start(ctx: Context) {
        val i = Intent(ctx, VideoService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    @Synchronized private fun drop(id: Int) { tasks.remove(id); rows.value = rows.value.filter { it.id != id } }

    @Synchronized private fun set(id: Int, change: (Row) -> Row) { rows.value = rows.value.map { if (it.id == id) change(it) else it } }

    /** Takes it out of the queue, or stops it if it's being worked on. What was downloaded is kept, to go on from later. */
    fun cancel(id: Int) {
        synchronized(this) {
            val r = rows.value.firstOrNull { it.id == id } ?: return
            val t = tasks[id]
            if (t != null && (r.state == State.DOWNLOADING || r.state == State.MAKING)) {
                t.cancelled = true
                t.converter?.cancelled = true
                set(id) { it.copy(text = "Stopping\u2026") }
            } else drop(id)
        }
        changed.value++
    }

    fun cancelAll() { rows.value.forEach { cancel(it.id) } }

    fun retry(ctx: Context, id: Int) { rows.value.firstOrNull { it.id == id && it.state == State.FAILED }?.let { add(ctx, it.job) } }

    /** What the queue is doing with a file on the clip, or null. */
    fun rowFor(rows: List<Row>, name: String) = rows.firstOrNull { it.job.clipName == name && it.job !is Job.Watch }

    /** Something still has to come over from the clip, so it must stay on Wi-Fi. */
    fun needsClip() = rows.value.any { it.state == State.DOWNLOADING || it.state == State.WAITING && it.job !is Job.Convert }

    /** Another one still has to come over from the clip. */
    internal fun moreFromClip() = rows.value.any { it.state == State.WAITING && it.job !is Job.Convert }
    /** The size of everything waiting to come over. */
    internal fun waitingBytes() = rows.value.filter { it.state == State.WAITING }.sumOf {
        when (val j = it.job) { is Job.FromClip -> j.item.bytes; is Job.Download -> j.item.bytes; is Job.SaveFile -> j.entry.bytes; else -> 0L }
    }

    // ---- For the service
    internal val live get() = rows.value.filter { it.state != State.FAILED }
    /** The next one that needs the clip ([net]) or that is ready to be made. */
    @Synchronized internal fun take(net: Boolean): Task? {
        val r = rows.value.firstOrNull {
            if (net) it.state == State.WAITING && it.job !is Job.Convert
            else it.state == State.READY || it.state == State.WAITING && it.job is Job.Convert
        } ?: return null
        set(r.id) { it.copy(state = if (net) State.DOWNLOADING else State.MAKING, text = "") }
        return tasks[r.id]
    }
    internal fun show(t: Task, text: String, part: Float) { if (!t.cancelled) set(t.id) { it.copy(text = text, part = part) } }
    /** Downloaded: now it waits for its turn to be made. */
    internal fun ready(t: Task) { set(t.id) { it.copy(state = State.READY, text = "") }; changed.value++ }
    @Synchronized internal fun done(t: Task, message: String) { finished++; drop(t.id); lastMessage.value = message; changed.value++ }
    @Synchronized internal fun failed(t: Task, why: String) {
        if (t.cancelled) drop(t.id) else { set(t.id) { it.copy(state = State.FAILED, text = why, part = 0f, making = it.state == State.MAKING || it.state == State.READY) }; tasks.remove(t.id) }
        lastMessage.value = if (t.cancelled) "Stopped: ${t.job.label}" else "${t.job.label}: $why"
        changed.value++
    }

    /** Videos kept on the phone (downloaded from the clip, or recorded from the live view). */
    fun folder(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "videos").apply { mkdirs() }

    /** The phone's copy of a video on the clip: the file and whether it's all there, or null. */
    fun localCopy(ctx: Context, item: ClipVideos.Item): Pair<File, Boolean>? {
        val f = File(folder(ctx), item.name)
        if (f.length() == item.bytes && item.bytes > 0) return f to true
        val part = File(f.path + ".part")
        return if (part.length() > 0) part to false else null
    }

    /** You asked for this file itself: making a video of it must not remove it. */
    @Synchronized internal fun keepCopy(name: String) {
        rows.value.forEach { r -> (r.job as? Job.FromClip)?.let { if (it.item.name == name) it.ownCopy = false } }
    }

    /** What an unfinished download left on the phone goes too. */
    fun forgetPart(ctx: Context, name: String) { for (end in listOf(".part", ".parts", ".have")) File(folder(ctx), name + end).delete() }

    /** Stops getting a video that was only being watched (what's here is kept; it carries on from there next time). */
    fun stopWatching(item: ClipVideos.Item) { rows.value.filter { it.job is Job.Watch && it.job.clipName == item.name }.forEach { cancel(it.id) } }

    fun phoneVideos(ctx: Context): List<File> =
        folder(ctx).listFiles { f -> f.name.endsWith(".avi") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    // ---- The list of finished MP4s (kept as JSON in the app's files)
    private fun madeFile(ctx: Context) = File(ctx.filesDir, "videos_made.json")

    fun made(ctx: Context): List<Made> = runCatching {
        val a = JSONArray(madeFile(ctx).readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Made(it.getString("name"), it.getString("uri"), it.getLong("made"), it.optDouble("sec"), it.optDouble("fps"), it.optBoolean("smooth"))
        }
    }.getOrDefault(emptyList())

    /** Read, changed and written in one go: the queue may be adding one while you remove another. */
    private fun changeMade(ctx: Context, change: (List<Made>) -> List<Made>) {
        synchronized(madeLock) {
            val a = JSONArray()
            for (x in change(made(ctx)).take(200)) a.put(JSONObject().put("name", x.name).put("uri", x.uri).put("made", x.made).put("sec", x.seconds)
                .put("fps", x.fps).put("smooth", x.smoothed))
            com.kotobalens.data.TextFiles.writeAtomically(madeFile(ctx), a.toString())
        }
        changed.value++
    }
    private val madeLock = Any()

    fun forget(ctx: Context, m: Made) = changeMade(ctx) { l -> l.filter { it.uri != m.uri } }

    internal fun remember(ctx: Context, m: Made) = changeMade(ctx) { l -> listOf(m) + l }
}

class VideoService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.kotobalens.AppLog.errors("the video queue"))
    private var running = false                 // guarded by VideoJobs
    private var latest = 0
    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        synchronized(VideoJobs) {
            latest = startId
            if (!running) { running = true; scope.launch { work() } }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 35) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTE, n)
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Video", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        val rows = VideoJobs.live
        val now = rows.firstOrNull { it.state == VideoJobs.State.DOWNLOADING } ?: rows.firstOrNull { it.state == VideoJobs.State.MAKING }
        return b.setSmallIcon(R.drawable.ic_notification).setContentTitle(headline(rows)).setContentText(now?.let { "${it.job.label}: ${it.text}" } ?: "Getting ready\u2026")
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setProgress(1000, ((now?.part ?: 0f) * 1000).toInt(), (now?.part ?: 0f) <= 0f).build()
    }

    private fun update(t: VideoJobs.Task, text: String, part: Float) {
        VideoJobs.show(t, text, part)
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000) {
            lastNotify = now
            getSystemService(NotificationManager::class.java).notify(NOTE, notification())
        }
    }

    private suspend fun work() {
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KotobaLens:video")
            .apply { acquire(6 * 60 * 60_000L) }
        try {
            coroutineScope { launch { lane(net = true) }; launch { lane(net = false) } }
        } finally {
            WifiOnly.leave(this)
            runCatching { wake?.release() }
            // (checked together with adding: something added just now gets its own start, and that one isn't stopped)
            synchronized(VideoJobs) {
                running = false
                if (VideoJobs.live.isEmpty()) {
                    if (stopSelfResult(latest)) stopForeground(STOP_FOREGROUND_REMOVE)
                } else if (scope.isActive) { running = true; scope.launch { work() } }
            }
        }
    }

    /** One of the two things done side by side: getting files from the clip, and making videos. */
    private suspend fun lane(net: Boolean) {
        while (true) {
            val t = VideoJobs.take(net)
            if (t == null) { if (VideoJobs.live.isEmpty()) return; delay(200); continue }
            VideoJobs.changed.value++
            val t0 = System.currentTimeMillis()
            try {
                val job = t.job
                val msg = if (net) get(t) else {
                    val f = if (job is VideoJobs.Job.Convert) job.file else t.file!!
                    when (job) {
                        is VideoJobs.Job.Convert -> convert(t, f, job.smoothFps, job.takenAt)
                        is VideoJobs.Job.FromClip -> convert(t, f, job.smoothFps, job.item.takenAt).also {
                            // The AVI goes only if it came over just for this, and the clip still has its own copy
                            if (job.ownCopy && !Settings.get(this).videoKeepAvi && !Settings.get(this).videoDeleteAfter) f.delete()
                        }
                        is VideoJobs.Job.Download -> convert(t, f, 0, job.item.takenAt)
                        else -> null
                    }
                }
                if (msg == null) VideoJobs.ready(t)
                else { AppState.log("$msg (${(System.currentTimeMillis() - t0) / 1000} s)"); VideoJobs.done(t, msg) }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) { VideoJobs.failed(t, "It was stopped"); throw e }
                // Where it went wrong, for the log
                if (!t.cancelled) AppState.log("Video: ${t.job::class.simpleName} failed: $e at " +
                    e.stackTrace.take(3).joinToString(" < ") { f -> "${f.fileName}:${f.lineNumber}" })
                // Downloaded, but not made into a video: say where it is, since the Gallery can't show it
                val kept = if (!net && t.file?.exists() == true) ". The download itself is safe, in Clip, Video, On this phone" else ""
                VideoJobs.failed(t, (e.message ?: "Something went wrong") + kept)
            }
            if (net && !VideoJobs.moreFromClip()) WifiOnly.leave(this)
        }
    }

    /** Gets a file from the clip. Null: it still has to be made into a video. */
    private fun get(t: VideoJobs.Task): String? = when (val job = t.job) {
        is VideoJobs.Job.Download -> { VideoJobs.keepCopy(job.item.name); t.file = download(t, job.item); null }
        is VideoJobs.Job.Watch -> {
            VideoJobs.keepCopy(job.item.name)
            download(t, job.item, watch = true)
            "Got ${job.label}. It's also under Video, On this phone."
        }
        is VideoJobs.Job.SaveFile -> saveFile(t, job.entry)
        is VideoJobs.Job.FromClip -> {
            if (VideoJobs.localCopy(this, job.item)?.second != true) job.ownCopy = true
            t.file = download(t, job.item); null
        }
        is VideoJobs.Job.Convert -> null
    }

    /** From the clip into [dest]: the fast way if the clip can, else the way every firmware knows. */
    private fun fetch(t: VideoJobs.Task, path: String, name: String, bytes: Long, dest: File, avi: Boolean, inOrder: Boolean, address: () -> String, scale: Float) {
        waitForWifi(t, 90)
        val meter = Meter()
        val show = { got: Long, total: Long -> meter.line(got, total)?.let { update(t, it, if (total > 0) got.toFloat() / total * scale else 0f) }; Unit }
        fun once() {
            if (FastFiles.available() && !inOrder) try {
                FastFiles.download(this, path, bytes, dest, { t.cancelled }, avi, show)
                return
            } catch (_: FastFiles.NotThere) { }
            VideoJobs.downloading.value = true
            try { ClipVideos.download(this, name, dest, { t.cancelled }, address, avi, show) } finally { VideoJobs.downloading.value = false }
        }
        FastWifi.hold(this)
        try {
            // (watched while it comes over: that has to start at once)
            val starting = { update(t, "Getting the clip ready to send fast\u2026", 0f) }
            val only = !inOrder && WifiOnly.enter(this, bytes + VideoJobs.waitingBytes(), starting) { t.cancelled }
            if (!only) waitForWifi(t, 150)                 // (it may have been restarting for nothing)
            try { once() } catch (e: java.io.IOException) {
                if (!only || t.cancelled || !WifiOnly.retry(e)) throw e
                AppState.log("Download: with only Wi-Fi on it stopped (${e.message}); going on the ordinary way")
                WifiOnly.skip(15)
                WifiOnly.leave(this)
                waitForWifi(t, 150)
                once()
            }
        } finally { FastWifi.release() }
    }

    private fun waitForWifi(t: VideoJobs.Task, seconds: Int) {
        val until = System.currentTimeMillis() + seconds * 1000L
        while (!ClipVideos.ready()) {
            if (t.cancelled) throw InterruptedException()
            if (System.currentTimeMillis() > until) throw IllegalStateException("The clip isn't on Wi-Fi")
            update(t, "Waiting for the clip's Wi-Fi\u2026", 0f)
            Thread.sleep(500)
        }
    }

    private fun saveFile(t: VideoJobs.Task, e: ClipFiles.Entry): String {
        val tmp = File(File(cacheDir, "clipfiles").apply { mkdirs() }, "file")
        fun clear() { for (end in listOf("", ".part", ".parts", ".have")) File(tmp.path + end).delete() }
        clear()                                        // (always from the start: the last one may have been another file)
        try {
            fetch(t, e.path, e.name, e.bytes, tmp, avi = false, inOrder = false, address = { ClipFiles.address(e) }, scale = 1f)
            val size = tmp.length()
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            com.kotobalens.data.Exporter.saveFile(this, if (e.isPhoto) "pictures" else "downloads", tmp, e.name, if (e.isPhoto) "image/jpeg" else mime, e.takenAt)
                ?: throw IllegalStateException("Couldn't save ${e.name}")
            return "Saved ${e.name} to " + (if (e.isPhoto) "the Gallery" else "Downloads") + deleteFromClip(e, size)
        } finally { clear() }
    }

    /**
     * "Delete from the clip after downloading", if it's on: only once the whole file is saved on the phone ([saved]: its
     * size there). Returns what to add to the message.
     */
    private fun deleteFromClip(e: ClipFiles.Entry, saved: Long): String {
        if (!Settings.get(this).videoDeleteAfter || !e.canDelete || saved != e.bytes) return ""
        var why: String? = null
        for (i in 0 until 5) {
            why = ClipFiles.delete(this, e) ?: run {
                AppState.log("Deleted ${e.name} from the clip's card (it's on the phone now)")
                return ", and deleted it from the clip"
            }
            Thread.sleep(600)                              // (the clip needs a moment to close the file it just sent)
        }
        AppState.log("Couldn't delete ${e.name} from the clip: $why")
        return ". It's still on the clip: it couldn't be deleted"
    }

    private fun download(t: VideoJobs.Task, item: ClipVideos.Item, watch: Boolean = false): File {
        val dest = File(VideoJobs.folder(this), item.name)
        if (dest.exists() && dest.length() == item.bytes) {            // downloaded before
            if (!watch) t.note = deleteFromClip(ClipFiles.Entry.of(item), dest.length())
            return dest
        }
        val start = System.currentTimeMillis()
        fetch(t, ClipFiles.join(ClipFiles.VIDEOS, item.name), item.name, item.bytes, dest, avi = true, inOrder = watch,
            address = { "/v/${item.name}?k=${ClipVideos.key()}" }, scale = if (t.job.makes) 0.5f else 1f)
        val secs = (System.currentTimeMillis() - start) / 1000.0
        AppState.log("Video: downloaded ${item.name}, ${dest.length() / 1_000_000} MB in ${"%.0f".format(secs)} s " +
            "(${"%.1f".format(if (secs > 0) dest.length() / secs / 1_000_000 else 0.0)} MB/s)")
        if (dest.exists() && dest.lastModified() > 0 && item.takenAt > 0) dest.setLastModified(item.takenAt)
        val s = Settings.get(this)
        s.addVideoDownloaded(item.name)
        VideoJobs.changed.value++                          // (a screen playing it goes over to this copy, and lets go of the clip's)
        if (!watch) t.note = deleteFromClip(ClipFiles.Entry.of(item), dest.length())
        VideoJobs.changed.value++
        return dest
    }

    private fun convert(t: VideoJobs.Task, input: File, smoothFps: Int, takenAt: Long): String {
        val base = if (t.job.makes) 0.5f else 0f
        val fg = if (smoothFps > 0) {
            update(t, "Loading frame generation\u2026", base)
            FrameGen.open(this) ?: throw IllegalStateException("Frame generation isn't available on this phone")
        } else null
        val s = Settings.get(this)
        val wish = com.kotobalens.video.enhance.Wish(s.videoSteady, s.videoDenoise, s.videoColours, s.videoSpeech)
        fun converter(w: com.kotobalens.video.enhance.Wish) = VideoConverter(fg, w).also { t.converter = it; if (t.cancelled) it.cancelled = true }
        val tmp = File(cacheDir, "convert.mp4")
        try {
            val show = { f: Float, text: String -> update(t, text, base + f * (1 - base)) }
            val r = try { converter(wish).convert(input, tmp, smoothFps, show) } catch (e: Exception) {
                if (t.cancelled || e is InterruptedException || !wish.picture) throw e
                AppState.log("Video: making it with the improvements failed ($e); again without them")
                converter(wish.copy(steady = 0, denoise = false, colours = false)).convert(input, tmp, smoothFps, show)
            }
            update(t, "Saving to Movies/Kotoba Lens\u2026", 1f)
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(if (takenAt > 0) takenAt else input.lastModified()))
            val name = "KotobaLens_${stamp}_${r.height}p" + (if (fg != null) "_60fps" else "") + ".mp4"
            val uri = toMovies(tmp, name, if (takenAt > 0) takenAt else input.lastModified())
                ?: throw IllegalStateException("Couldn't save to Movies")
            VideoJobs.remember(this, VideoJobs.Made(name, uri.toString(), System.currentTimeMillis(), r.seconds, r.outFps, fg != null))
            val gpu = if (fg != null) (if (fg.usesGpu) " on the GPU" else " on the CPU (slower)") else ""
            return "Saved to your Gallery, in Movies/Kotoba Lens: $name, ${"%.0f".format(r.seconds)} s at ${"%.0f".format(r.outFps)} fps" +
                (if (fg != null) ", ${r.madeUp} AI frames$gpu" else "") + t.note + "."
        } finally {
            t.converter = null
            fg?.close()
            tmp.delete()
        }
    }

    /** Into Movies/Kotoba Lens, hidden until complete; a failed copy leaves nothing behind. */
    private fun toMovies(file: File, name: String, taken: Long): Uri? =
        com.kotobalens.data.Exporter.saveFile(this, "movies", file, name, "video/mp4", taken)

    /**
     * Android 15 and later allow these kinds of background work about 6 hours a day; when that runs out the
     * service must stop within seconds or the app is closed. The jobs stop cleanly (they can be started again).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppState.log("Video: Android's daily limit for background video work was reached; stopping")
        VideoJobs.cancelAll()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (synchronized(VideoJobs) { running }) VideoJobs.cancelAll()      // only if Android stops the service mid-job
        scope.cancel()
        super.onDestroy()
    }

    /** Progress in words: "12 of 45 MB, 2.1 MB/s, 16 s left". The speed is that of the last few seconds. */
    internal class Meter(private val clock: () -> Long = System::currentTimeMillis) {
        private val seen = ArrayDeque<Pair<Long, Long>>()
        private var told = 0L
        private var most = -1L; private var mostAt = 0L

        /** Null: said so a moment ago. */
        fun line(got: Long, total: Long): String? {
            val now = clock()
            if (told != 0L && now - told < 300 && got < total) return null
            told = now
            if (got != most) { most = got; mostAt = now }
            seen.addLast(now to got)
            while (seen.size > 2 && now - seen.first().first > 5000) seen.removeFirst()
            val (t0, b0) = seen.first()
            val speed = if (now - t0 >= 800) (got - b0).coerceAtLeast(0) * 1000.0 / (now - t0) else 0.0
            return "${got / 1_000_000} of ${if (total > 0) "${(total + 999_999) / 1_000_000}" else "?"} MB" +
                (if (got < total && now - mostAt >= 4000) ", waiting for the clip" else if (speed >= 1e6) ", ${"%.1f".format(speed / 1e6)} MB/s"
                    else if (speed >= 1000) ", ${Math.round(speed / 1000)} KB/s" else "") +
                if (now - mostAt < 4000 && speed > 1000 && total > got) ", ${left((total - got) / speed)} left" else ""
        }

        private fun left(sec: Double) = if (sec < 60) "${sec.toInt() + 1} s" else "${Math.round(sec / 60)} min"
    }

    companion object {
        private const val CHANNEL = "video"
        private const val NOTE = 7

        /** "Downloading 1 of 3", "Making a video", ... */
        fun headline(rows: List<VideoJobs.Row>): String {
            val live = rows.filter { it.state != VideoJobs.State.FAILED }
            if (live.isEmpty()) return if (rows.isEmpty()) "Kotoba Lens video" else counted(rows.size, "file") + " didn't come through"
            val what = if (live.any { it.state == VideoJobs.State.DOWNLOADING }) "Downloading" else if (live.any { it.state == VideoJobs.State.MAKING }) "Making a video" else "Getting ready"
            val all = VideoJobs.finished + live.size
            return if (all > 1) "$what: ${VideoJobs.finished + 1} of $all" else what
        }
    }
}
