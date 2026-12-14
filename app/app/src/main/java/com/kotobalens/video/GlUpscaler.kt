package com.kotobalens.video

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * An OpenGL ES context that can draw into a screen (live view) and into the video encoder.
 * Everything runs on the thread that created it.
 */
class EglCore {
    val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    val context: EGLContext
    private val pbuffer: EGLSurface     // a 1x1 surface to stay current on (EGL_NO_SURFACE if not supported)

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "No OpenGL" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        var withPbuffer = true
        for (surfaces in listOf(EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_WINDOW_BIT)) {
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_SURFACE_TYPE, surfaces,
                EGL14.EGL_NONE)
            if (EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) && n[0] > 0) {
                withPbuffer = surfaces and EGL14.EGL_PBUFFER_BIT != 0
                break
            }
        }
        check(n[0] > 0) { "No suitable OpenGL setup" }
        config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "Couldn't start OpenGL" }
        pbuffer = if (withPbuffer) EGL14.eglCreatePbufferSurface(display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0) else EGL14.EGL_NO_SURFACE
        makeCurrent(pbuffer)
    }

    fun windowSurface(surface: Surface): EGLSurface =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)

    fun makeCurrent(s: EGLSurface) { EGL14.eglMakeCurrent(display, s, s, context) }

    fun swap(s: EGLSurface, ptsNs: Long? = null): Boolean {
        if (ptsNs != null) EGLExt.eglPresentationTimeANDROID(display, s, ptsNs)
        return EGL14.eglSwapBuffers(display, s)
    }

    fun releaseSurface(s: EGLSurface) {
        makeCurrent(pbuffer)
        EGL14.eglDestroySurface(display, s)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    companion object { private const val EGL_RECORDABLE_ANDROID = 0x3142 }
}

/**
 * Draws a picture bigger than it was taken: sharp bicubic (Catmull-Rom) scaling plus gentle
 * contrast-adaptive sharpening, kept within the nearby pixels' range so edges don't get halos.
 * One pass on the GPU; 960x540 to 1280x720 takes well under a millisecond.
 */
class GlUpscaler {
    private val program: Int
    private val tex: Int
    private var texW = 0
    private var texH = 0
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val uSrc: Int
    private val uSharp: Int
    private val uTex: Int

    init {
        program = link(VERTEX, FRAGMENT)
        uSrc = GLES30.glGetUniformLocation(program, "srcSize")
        uSharp = GLES30.glGetUniformLocation(program, "sharp")
        uTex = GLES30.glGetUniformLocation(program, "tex")
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        tex = t[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    /** Uploads the picture to draw next. */
    fun upload(bmp: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        if (bmp.width != texW || bmp.height != texH) {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            texW = bmp.width; texH = bmp.height
        } else {
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
        }
    }

    /**
     * Draws the uploaded picture into the current surface (outW x outH), fitted inside with black bars
     * if the shapes differ. sharp: 0 = none, about 0.35 = the default.
     */
    fun draw(outW: Int, outH: Int, sharp: Float = 0.35f, upscale: Boolean = true) {
        if (texW == 0) return
        GLES30.glViewport(0, 0, outW, outH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // upscale off: never bigger than the picture's own pixels (1 picture pixel = 1 screen pixel)
        val fit = minOf(outW.toFloat() / texW, outH.toFloat() / texH)
        val scale = if (upscale) fit else minOf(fit, 1f)
        val w = (texW * scale).toInt(); val h = (texH * scale).toInt()
        GLES30.glViewport((outW - w) / 2, (outH - h) / 2, w, h)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(uTex, 0)
        GLES30.glUniform2f(uSrc, texW.toFloat(), texH.toFloat())
        GLES30.glUniform1f(uSharp, if (w > texW * 1.05f) sharp else sharp * 0.4f)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
        GLES30.glDeleteProgram(program)
    }

    private fun link(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glBindAttribLocation(p, 0, "pos")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader link: " + GLES30.glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        private const val VERTEX = """#version 300 es
in vec2 pos;
out vec2 uv;
void main() {
    uv = vec2(pos.x * 0.5 + 0.5, 0.5 - pos.y * 0.5);   // picture rows run top to bottom
    gl_Position = vec4(pos, 0.0, 1.0);
}"""

        private const val FRAGMENT = """#version 300 es
precision highp float;
uniform sampler2D tex;
uniform vec2 srcSize;
uniform float sharp;
in vec2 uv;
out vec4 color;

// Catmull-Rom bicubic in 9 bilinear reads
vec3 bicubic(vec2 p) {
    vec2 sp = p * srcSize;
    vec2 tc = floor(sp - 0.5) + 0.5;
    vec2 f = sp - tc;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 t0 = (tc - 1.0) / srcSize;
    vec2 t3 = (tc + 2.0) / srcSize;
    vec2 t12 = (tc + w2 / w12) / srcSize;
    vec3 c = texture(tex, vec2(t0.x, t0.y)).rgb * w0.x * w0.y
           + texture(tex, vec2(t12.x, t0.y)).rgb * w12.x * w0.y
           + texture(tex, vec2(t3.x, t0.y)).rgb * w3.x * w0.y
           + texture(tex, vec2(t0.x, t12.y)).rgb * w0.x * w12.y
           + texture(tex, vec2(t12.x, t12.y)).rgb * w12.x * w12.y
           + texture(tex, vec2(t3.x, t12.y)).rgb * w3.x * w12.y
           + texture(tex, vec2(t0.x, t3.y)).rgb * w0.x * w3.y
           + texture(tex, vec2(t12.x, t3.y)).rgb * w12.x * w3.y
           + texture(tex, vec2(t3.x, t3.y)).rgb * w3.x * w3.y;
    return c;
}

void main() {
    vec3 c = bicubic(uv);
    vec2 px = 1.0 / srcSize;
    vec3 n = texture(tex, uv + vec2(0.0, -px.y)).rgb;
    vec3 s = texture(tex, uv + vec2(0.0, px.y)).rgb;
    vec3 e = texture(tex, uv + vec2(px.x, 0.0)).rgb;
    vec3 w = texture(tex, uv + vec2(-px.x, 0.0)).rgb;
    vec3 lo = min(min(min(n, s), min(e, w)), c);
    vec3 hi = max(max(max(n, s), max(e, w)), c);
    // Sharpen less where the area already has strong contrast
    float contrast = dot(hi - lo, vec3(0.299, 0.587, 0.114));
    float amount = sharp * (1.0 - smoothstep(0.15, 0.6, contrast));
    vec3 blur = (n + s + e + w) * 0.25;
    color = vec4(clamp(c + amount * (c - blur), lo, hi), 1.0);
}"""
    }
}
