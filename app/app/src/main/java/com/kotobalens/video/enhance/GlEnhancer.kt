package com.kotobalens.video.enhance

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs [Shaders] on the phone's graphics chip. Used on the thread whose OpenGL context is current. */
class GlEnhancer(private val w: Int, private val h: Int, private val denoise: Boolean) {
    private val made = ArrayList<Int>(); private val programs = ArrayList<Int>()
    private val cur: Int; private val mesh: Int
    private val kept = IntArray(2)                     // the blended picture so far, and the one being made
    private val fbo = IntArray(1)
    private var turn = 0
    private var ready = false                          // kept[1 - turn] holds an earlier picture
    private val blend: Program?; private val finish: Program
    private val quad = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val grid = ByteBuffer.allocateDirect(Motion.MESH_W * Motion.MESH_H * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()

    init {
        try {
            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) { }          // (left over from elsewhere)
            cur = texture(); mesh = texture()
            finish = Program(Shaders.FINISH)
            blend = if (denoise) Program(Shaders.DENOISE) else null
            if (denoise) {
                GLES30.glGenFramebuffers(1, fbo, 0)
                kept[0] = texture(); kept[1] = texture()
                // Finer steps than 8 bits, so many pictures blend without banding; 8 bits where the chip can't
                if (!keptAs(GLES30.GL_RGBA16F, GLES30.GL_HALF_FLOAT) && !keptAs(GLES30.GL_RGBA8, GLES30.GL_UNSIGNED_BYTE))
                    throw IllegalStateException("No picture memory on the graphics chip")
            }
            check("start")
        } catch (e: Throwable) { release(); throw e }
    }

    private fun floats(a: FloatArray) = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    private fun texture(): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0); made += t[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        for (p in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_LINEAR)
        for (p in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun keptAs(format: Int, type: Int): Boolean {
        for (t in kept) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, format, w, h, 0, GLES30.GL_RGBA, type, null)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, kept[0], 0)
        val ok = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE && GLES30.glGetError() == GLES30.GL_NO_ERROR
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return ok
    }

    /** The next picture. [step]: how it lies on the last one given here. */
    fun add(bmp: Bitmap, step: Plan.Step) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cur)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        val b = blend ?: return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, kept[1 - turn])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mesh)
        grid.position(0); grid.put(step.mesh ?: FloatArray(Motion.MESH_W * Motion.MESH_H * 2)); grid.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG16F, Motion.MESH_W, Motion.MESH_H, 0, GLES30.GL_RG, GLES30.GL_FLOAT, grid)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, kept[turn], 0)
        GLES30.glViewport(0, 0, w, h)
        b.use()
        b.set("cur", 0); b.set("hist", 1); b.set("mesh", 2)
        b.set("size", w.toFloat(), h.toFloat()); b.set("flip", 1f)
        b.set("move", step.move); b.set("have", if (ready && step.have) 1f else 0f); b.set("light", step.light)
        b.set("noise", step.noise); b.set("most", 8f)
        fill()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        turn = 1 - turn
        ready = true
    }

    /** Draws the last picture, finished, over the whole current surface. */
    fun draw(outW: Int, outH: Int, f: Plan.Finish, seed: Int) {
        GLES30.glViewport(0, 0, outW, outH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (blend != null) kept[1 - turn] else cur)
        finish.use()
        finish.set("tex", 0)
        finish.set("size", w.toFloat(), h.toFloat()); finish.set("outSize", outW.toFloat(), outH.toFloat()); finish.set("flip", -1f)
        finish.set("steady", f.steady); finish.set("wobble", f.wobble)
        finish.set("sharp", if (outH > h) 0.6f else 0.45f); finish.set("grain", f.grain); finish.set("gain", f.gain)
        finish.set("white", f.white); finish.set("look", f.look); finish.set("seed", (seed % 64).toFloat())
        fill()
        if (seed < 3) check("a picture")
    }

    private fun fill() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun check(at: String) {
        val e = GLES30.glGetError()
        if (e != GLES30.GL_NO_ERROR) throw IllegalStateException("OpenGL error $e at $at")
    }

    fun release() {
        for (p in programs) GLES30.glDeleteProgram(p)
        if (made.isNotEmpty()) GLES30.glDeleteTextures(made.size, made.toIntArray(), 0)
        if (fbo[0] != 0) GLES30.glDeleteFramebuffers(1, fbo, 0)
        programs.clear(); made.clear(); fbo[0] = 0
    }

    private inner class Program(fragment: String) {
        private val id = GLES30.glCreateProgram().also { programs += it }
        private val places = HashMap<String, Int>()

        init {
            for ((type, text) in listOf(GLES30.GL_VERTEX_SHADER to Shaders.VERTEX, GLES30.GL_FRAGMENT_SHADER to fragment)) {
                val s = GLES30.glCreateShader(type)
                GLES30.glShaderSource(s, text); GLES30.glCompileShader(s)
                val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "Shader: " + GLES30.glGetShaderInfoLog(s) }
                GLES30.glAttachShader(id, s); GLES30.glDeleteShader(s)
            }
            GLES30.glBindAttribLocation(id, 0, "pos")
            GLES30.glLinkProgram(id)
            val ok = IntArray(1); GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader link: " + GLES30.glGetProgramInfoLog(id) }
        }

        private fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun use() = GLES30.glUseProgram(id)
        fun set(name: String, v: Int) = GLES30.glUniform1i(at(name), v)
        fun set(name: String, v: Float) = GLES30.glUniform1f(at(name), v)
        fun set(name: String, a: Float, b: Float) = GLES30.glUniform2f(at(name), a, b)
        fun set(name: String, v: FloatArray) = if (v.size == 3) GLES30.glUniform3fv(at(name), 1, v, 0) else GLES30.glUniform4fv(at(name), 1, v, 0)
    }
}
