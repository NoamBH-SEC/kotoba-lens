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

    private val glThread = HandlerThread("live-gl").apply { start() }
    private val gl = Handler(glThread.looper)
    private var egl: EglCore? = null
    private var up: GlUpscaler? = null
    private var screen: EGLSurface? = null
    private var viewW = 0
    private var viewH = 0

    private val latest = AtomicReference<Bitmap?>(null)
    private val free = ConcurrentLinkedQueue<Bitmap>()
    private var stream: LiveStream? = null
    private var streamThread: Thread? = null
    @Volatile private var closed = false
    @Volatile private var writer: AviWriter? = null
    private var recFile: File? = null
    private var recStartTs = 0L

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
            val s = LiveStream(ctx)
            stream = s
            try {
                status.value = "Connecting…"
                s.run { buf, len, ts ->
                    tries = 0
                    status.value = ""
                    if (lastTs > 0 && ts > lastTs) fps.value = fps.value * 0.9f + 1e6f / (ts - lastTs) * 0.1f
                    lastTs = ts
                    writer?.let { w ->
                        if (recStartTs == 0L) recStartTs = ts
                        runCatching { w.addFrame(buf, len, ts) }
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
        u.draw(viewW, viewH)
        e.swap(s)
        free.add(bmp)
    }

    // ---- Recording on the phone
    fun startRecording() {
        if (writer != null) return
        val name = "Live_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".avi"
        val f = File(VideoJobs.folder(ctx), name)
        val dims = size.value.split('×').mapNotNull { it.toIntOrNull() }
        recStartTs = 0
        recSeconds.value = 0
        recFile = f
        writer = AviWriter(f, dims.getOrElse(0) { 960 }, dims.getOrElse(1) { 540 })
        recording.value = true
    }

    fun stopRecording() {
        val w = writer ?: return
        writer = null
        recording.value = false
        runCatching { w.close() }
        val f = recFile
        if (f != null && w.frames > 1) saved.value = f else f?.delete()
    }

    // ---- The screen
    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        gl.post {
            val e = egl ?: return@post
            viewW = width; viewH = height
            screen = e.windowSurface(Surface(st))
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        gl.post { viewW = width; viewH = height }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post { screen?.let { egl?.releaseSurface(it) }; screen = null; done.countDown() }
        done.await(1, java.util.concurrent.TimeUnit.SECONDS)
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    fun close() {
        closed = true
        stopRecording()
        stream?.stop()
        gl.post {
            screen?.let { egl?.releaseSurface(it) }
            screen = null
            runCatching { up?.release() }
            runCatching { egl?.release() }
            up = null; egl = null
            glThread.quitSafely()
        }
    }
}
