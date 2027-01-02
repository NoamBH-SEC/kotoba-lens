package com.kotobalens.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Plays the clip's live video on the phone: reads the MJPEG stream, decodes each frame, and draws it
 * scaled up to the screen on the GPU (GlUpscaler). Can also save the stream on the phone as it comes in
 * ("Record on phone"); that file is made into a 720p MP4 afterwards like the clip's own recordings.
 */
class LivePlayer(private val ctx: Context) : TextureView.SurfaceTextureListener {
    val status = MutableStateFlow("Connecting…")
    val fps = MutableStateFlow(0f)
    val size = MutableStateFlow("")
    val recording = MutableStateFlow(false)
    val recSeconds = MutableStateFlow(0)
    val saved = MutableStateFlow<File?>(null)
    /** Why the recording on the phone stopped by itself or couldn't start, or "". */
    val recProblem = MutableStateFlow("")
    /** Scale the picture up to the screen (sharp GPU upscaling), or show it at its own size. */
    @Volatile var upscale = true
        set(v) { field = v; gl.post { redraw() } }

    private val glThread = HandlerThread("live-gl").apply { start() }
    private val gl = Handler(glThread.looper)
    private var egl: EglCore? = null
    private var up: GlUpscaler? = null
    private var screen: EGLSurface? = null
    private var surface: Surface? = null
    private var viewW = 0
    private var viewH = 0

    private val latest = AtomicReference<Bitmap?>(null)
    private val free = ConcurrentLinkedQueue<Bitmap>()
    @Volatile private var stream: LiveStream? = null
    private var streamThread: Thread? = null
    @Volatile private var closed = false
    @Volatile private var writer: AviWriter? = null
    @Volatile private var recFile: File? = null
    @Volatile private var recStartTs = 0L
    @Volatile private var away = false

    /** The app is out of sight, so nobody is watching: the clip stops sending, unless it's being recorded here. */
    fun setAway(v: Boolean) { away = v; restIfAway() }

    private fun restIfAway() { if (away && writer == null) stream?.stop() }

    fun start() {
        gl.post {
            runCatching { egl = EglCore(); up = GlUpscaler() }
                .onFailure { status.value = "This phone can't draw the video: ${it.message}" }
        }
        streamThread = Thread({ streamLoop() }, "live-stream").apply { start() }
    }

    private fun streamLoop() {
        var lastTs = 0L
        var tries = 0
        while (!closed) {
            if (away && writer == null) { fps.value = 0f; lastTs = 0; Thread.sleep(200); continue }
            val s = LiveStream(ctx)
            stream = s
            if (closed) break                 // (closed just before this one could be told to stop)
            if (away && writer == null) continue
            try {
                status.value = "Connecting…"
                s.run { buf, len, ts ->
                    tries = 0
                    status.value = ""
                    if (lastTs > 0 && ts > lastTs) fps.value = fps.value * 0.9f + 1e6f / (ts - lastTs) * 0.1f
                    lastTs = ts
                    writer?.let { w ->
                        if (recStartTs == 0L) recStartTs = ts
                        try { w.addFrame(buf, len, ts); if (w.full) finish(w, "The recording reached 2 GB, the most a file can hold, and stopped.") }
                        catch (e: java.io.IOException) {
                            com.kotobalens.AppState.log("Live recording: ${e.message}")
                            finish(w, "The recording stopped: it couldn't be saved (${if (roomLeft() < 10_000_000) "the phone's storage is full" else e.message}).")
                        }
                        recSeconds.value = ((ts - recStartTs) / 1_000_000).toInt()
                    }
                    val reuse = free.poll()
                    val o = BitmapFactory.Options().apply { inMutable = true; inBitmap = reuse }
                    val bmp = runCatching { BitmapFactory.decodeByteArray(buf, 0, len, o) }.getOrNull()
                        ?: BitmapFactory.decodeByteArray(buf, 0, len) ?: return@run
                    size.value = "${bmp.width}×${bmp.height}"
                    latest.getAndSet(bmp)?.let { free.add(it) }
                    gl.post { drawLatest() }
                }
            } catch (e: Exception) {
                if (closed) break
                if (away && writer == null) continue       // (stopped on purpose)
                status.value = if (++tries > 2) "Can't reach the clip's live video (${e.message}). Retrying…" else "Reconnecting…"
                Thread.sleep(1500)
            }
        }
    }

    private fun drawLatest() {
        val e = egl ?: return
        val u = up ?: return
        val s = screen ?: return
        val bmp = latest.getAndSet(null) ?: return
        e.makeCurrent(s)
        u.upload(bmp)
        u.draw(viewW, viewH, upscale = upscale)
        e.swap(s)
        free.add(bmp)
    }

    /** Draws the last picture again (after the upscale switch changes). */
    private fun redraw() {
        val e = egl ?: return
        val u = up ?: return
        val s = screen ?: return
        e.makeCurrent(s)
        u.draw(viewW, viewH, upscale = upscale)
        e.swap(s)
    }

    // ---- Recording on the phone
    private fun roomLeft() = VideoJobs.folder(ctx).usableSpace

    fun startRecording() {
        if (writer != null) return
        val name = "Live_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val f = generateSequence(1) { it + 1 }.map { File(VideoJobs.folder(ctx), if (it == 1) "$name.avi" else "$name-$it.avi") }.first { !it.exists() }
        val dims = size.value.split('×').mapNotNull { it.toIntOrNull() }
        recStartTs = 0
        recSeconds.value = 0
        recProblem.value = ""
        val w = try { AviWriter(f, dims.getOrElse(0) { 960 }, dims.getOrElse(1) { 540 }) } catch (e: java.io.IOException) {
            f.delete()
            recProblem.value = "The recording couldn't start: ${e.message}"
            return
        }
        recFile = f
        writer = w
        recording.value = true
    }

    fun stopRecording() { writer?.let { finish(it, "") } }

    /** Ends it, from the screen or from the stream. Its index can be long, so it's written on a thread of its own; then the file is there. */
    private fun finish(w: AviWriter, why: String) {
        val f: File?
        synchronized(this) {
            if (writer !== w) return
            writer = null
            f = recFile
            recFile = null
        }
        recording.value = false
        restIfAway()
        if (why.isNotEmpty()) recProblem.value = why
        Thread({
            val ok = runCatching { w.close() }.onFailure { com.kotobalens.AppState.log("Live recording: couldn't finish the file: ${it.message}") }.isSuccess
            if (f == null) return@Thread
            if (ok && w.frames > 1) { saved.value = f; VideoJobs.changed.value++ } else f.delete()
        }, "live-save").start()
    }

    // ---- The screen
    private fun letGoOfScreen() {
        screen?.let { egl?.releaseSurface(it) }
        screen = null
        surface?.release()
        surface = null
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        gl.post {
            val e = egl ?: return@post
            viewW = width; viewH = height
            letGoOfScreen()
            val s = Surface(st)
            surface = s
            screen = e.windowSurface(s)
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        gl.post { viewW = width; viewH = height }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post { letGoOfScreen(); done.countDown() }
        done.await(1, java.util.concurrent.TimeUnit.SECONDS)
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    fun close() {
        closed = true
        stopRecording()
        stream?.stop()
        gl.post {
            letGoOfScreen()
            runCatching { up?.release() }
            runCatching { egl?.release() }
            up = null; egl = null
            glThread.quitSafely()
        }
    }
}
