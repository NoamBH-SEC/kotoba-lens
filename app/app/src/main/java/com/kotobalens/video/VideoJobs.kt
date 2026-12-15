package com.kotobalens.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import com.kotobalens.AppState
import com.kotobalens.MainActivity
import com.kotobalens.R
import com.kotobalens.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Video work that takes minutes: downloading recordings from the clip and turning them into 720p MP4s
 * (with optional AI smoothing). Runs one job at a time in a foreground service, so it keeps going with
 * the screen off; progress shows in the notification and on the Video screen.
 */
object VideoJobs {
    sealed class Job(val label: String) {
        /** Download from the clip, then make the MP4. */
        class FromClip(val item: ClipVideos.Item, val smoothFps: Int) : Job("Video from ${item.name}")
        /** Only download from the clip (kept on the phone to convert later). */
        class Download(val item: ClipVideos.Item) : Job("Downloading ${item.name}")
        /** Make the MP4 from a video already on the phone. */
        class Convert(val file: File, val smoothFps: Int, val takenAt: Long) : Job("Video from ${file.name}")
    }

    data class Made(val name: String, val uri: String, val made: Long, val seconds: Double, val fps: Double, val smoothed: Boolean)

    val queue = ConcurrentLinkedQueue<Job>()
    val current = MutableStateFlow<Job?>(null)
    val progress = MutableStateFlow("")
    val fraction = MutableStateFlow(0f)
    val lastMessage = MutableStateFlow("")
    val changed = MutableStateFlow(0)     // the lists below changed
    @Volatile var cancel = false
    @Volatile var converter: VideoConverter? = null

    fun add(ctx: Context, job: Job) {
        queue.add(job)
        changed.value++
        val i = Intent(ctx, VideoService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
    }

    fun cancelCurrent() {
        cancel = true
        converter?.cancelled = true
    }

    fun cancelAll() { queue.clear(); cancelCurrent(); changed.value++ }

    /** Videos kept on the phone (downloaded from the clip, or recorded from the live view). */
    fun folder(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "videos").apply { mkdirs() }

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

    fun forget(ctx: Context, m: Made) {
        val left = made(ctx).filter { it.uri != m.uri }
        val a = JSONArray()
        for (x in left) a.put(JSONObject().put("name", x.name).put("uri", x.uri).put("made", x.made).put("sec", x.seconds)
            .put("fps", x.fps).put("smooth", x.smoothed))
        madeFile(ctx).writeText(a.toString())
        changed.value++
    }

    internal fun remember(ctx: Context, m: Made) {
        val a = runCatching { JSONArray(madeFile(ctx).readText()) }.getOrDefault(JSONArray())
        val list = JSONArray().put(JSONObject().put("name", m.name).put("uri", m.uri).put("made", m.made).put("sec", m.seconds)
            .put("fps", m.fps).put("smooth", m.smoothed))
        for (i in 0 until minOf(a.length(), 199)) list.put(a.get(i))
        madeFile(ctx).writeText(list.toString())
        changed.value++
    }
}

class VideoService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running = false
    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground("Getting ready…", 0f)
        if (!running) {
            running = true
            scope.launch { work() }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground(text: String, frac: Float) {
        val n = notification(text, frac)
        if (Build.VERSION.SDK_INT >= 35) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTE, n)
    }

    private fun notification(text: String, frac: Float): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Video", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_notification).setContentTitle("Kotoba Lens video").setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setProgress(1000, (frac * 1000).toInt(), frac <= 0f).build()
    }

    private fun update(text: String, frac: Float) {
        VideoJobs.progress.value = text
        VideoJobs.fraction.value = frac
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000) {
            lastNotify = now
            getSystemService(NotificationManager::class.java).notify(NOTE, notification(text, frac))
        }
    }

    private suspend fun work() {
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KotobaLens:video")
            .apply { acquire(6 * 60 * 60_000L) }
        try {
            while (true) {
                val job = VideoJobs.queue.poll() ?: break
                VideoJobs.cancel = false
                VideoJobs.current.value = job
                VideoJobs.changed.value++
                val t0 = System.currentTimeMillis()
                val msg = runCatching { run(job) }.getOrElse {
                    if (VideoJobs.cancel || it is InterruptedException) "Stopped." else {
                        // Where it went wrong, for the log
                        AppState.log("Video: ${job::class.simpleName} failed: $it at " +
                            it.stackTrace.take(3).joinToString(" < ") { f -> "${f.fileName}:${f.lineNumber}" })
                        it.message ?: "Something went wrong"
                    }
                } + " (${(System.currentTimeMillis() - t0) / 1000} s)"
                VideoJobs.lastMessage.value = msg
                AppState.log(msg)
                VideoJobs.current.value = null
                VideoJobs.changed.value++
            }
        } finally {
            VideoJobs.progress.value = ""
            VideoJobs.fraction.value = 0f
            runCatching { wake?.release() }
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun run(job: VideoJobs.Job): String = when (job) {
        is VideoJobs.Job.Download -> {
            val f = download(job.item)
            "Downloaded ${job.item.name} (${f.length() / 1_048_576} MB). It's under Video → On this phone."
        }
        is VideoJobs.Job.FromClip -> {
            val f = download(job.item)
            val r = convert(f, job.smoothFps, job.item.takenAt)
            // The AVI goes only if the clip still has its own copy, or you chose not to keep it
            if (!Settings.get(this).videoKeepAvi && !Settings.get(this).videoDeleteAfter) f.delete()
            r
        }
        is VideoJobs.Job.Convert -> convert(job.file, job.smoothFps, job.takenAt)
    }

    private fun download(item: ClipVideos.Item): File {
        val dest = File(VideoJobs.folder(this), item.name)
        if (dest.exists() && dest.length() == item.bytes) return dest
        val start = System.currentTimeMillis()
        ClipVideos.download(this, item.name, dest, { VideoJobs.cancel }) { got, total ->
            val secs = (System.currentTimeMillis() - start) / 1000.0
            val speed = if (secs > 0) got / secs / 1_048_576 else 0.0
            val frac = if (total > 0) got.toFloat() / total else 0f
            update("Downloading ${item.name}: ${got / 1_048_576} of ${if (total > 0) total / 1_048_576 else "?"} MB " +
                "(${"%.1f".format(speed)} MB/s)", frac * 0.5f)
        }
        val secs = (System.currentTimeMillis() - start) / 1000.0
        AppState.log("Video: downloaded ${item.name}, ${dest.length() / 1_048_576} MB in ${"%.0f".format(secs)} s " +
            "(${"%.1f".format(if (secs > 0) dest.length() / secs / 1_048_576 else 0.0)} MB/s)")
        if (dest.exists() && dest.lastModified() > 0 && item.takenAt > 0) dest.setLastModified(item.takenAt)
        val s = Settings.get(this)
        s.videoDownloaded = (s.videoDownloaded + item.name).toList().takeLast(500).toSet()
        // Only once the whole file is here and its length matches the clip's
        if (s.videoDeleteAfter && dest.length() == item.bytes) {
            val gone = ClipVideos.delete(this, item.name)
            AppState.log(if (gone) "Deleted ${item.name} from the clip's card (it's on the phone now)"
                else "Couldn't delete ${item.name} from the clip; delete it in Video later")
        }
        VideoJobs.changed.value++
        return dest
    }

    private fun convert(input: File, smoothFps: Int, takenAt: Long): String {
        val fg = if (smoothFps > 0) {
            update("Loading frame generation…", 0.5f)
            FrameGen.open(this) ?: throw IllegalStateException("Frame generation isn't available on this phone")
        } else null
        val conv = VideoConverter(fg)
        VideoJobs.converter = conv
        val tmp = File(cacheDir, "convert.mp4")
        try {
            val base = if (VideoJobs.current.value is VideoJobs.Job.FromClip) 0.5f else 0f
            val r = conv.convert(input, tmp, smoothFps) { f, text -> update(text, base + f * (1 - base)) }
            update("Saving to Movies/Kotoba Lens…", 1f)
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(if (takenAt > 0) takenAt else input.lastModified()))
            val name = "KotobaLens_${stamp}_${r.height}p" + (if (fg != null) "_60fps" else "") + ".mp4"
            val uri = toMovies(tmp, name, if (takenAt > 0) takenAt else input.lastModified())
                ?: throw IllegalStateException("Couldn't save to Movies")
            VideoJobs.remember(this, VideoJobs.Made(name, uri.toString(), System.currentTimeMillis(), r.seconds, r.outFps, fg != null))
            val gpu = if (fg != null) (if (fg.usesGpu) " on the GPU" else " on the CPU (slower)") else ""
            return "Saved $name: ${"%.0f".format(r.seconds)} s at ${"%.0f".format(r.outFps)} fps" +
                (if (fg != null) ", ${r.madeUp} AI frames$gpu" else "") + "."
        } finally {
            VideoJobs.converter = null
            fg?.close()
            tmp.delete()
        }
    }

    private fun toMovies(file: File, name: String, taken: Long): Uri? {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Kotoba Lens")
                put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: return null
            return uri
        }
        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return null
        val f = File(dir, name)
        file.copyTo(f, overwrite = true)
        return androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
    }

    /**
     * Android 15 and later allow these kinds of background work about 6 hours a day; when that runs out the
     * service must stop within seconds or the app is closed. The job stops cleanly (it can be started again).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppState.log("Video: Android's daily limit for background video work was reached; stopping the job")
        VideoJobs.cancelCurrent()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) VideoJobs.cancelCurrent()      // only if Android stops the service mid-job
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "video"
        private const val NOTE = 7
    }
}
