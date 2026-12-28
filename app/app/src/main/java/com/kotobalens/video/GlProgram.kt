package com.kotobalens.video

import android.opengl.GLES30

/** Compiles and links a GPU program whose corner positions are called "pos". Its two shaders are let go of with it (glDeleteProgram). */
internal fun linkProgram(vertex: String, fragment: String): Int {
    val p = GLES30.glCreateProgram()
    val ok = IntArray(1)
    try {
        for ((type, text) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, text)
            GLES30.glCompileShader(s)
            GLES30.glAttachShader(p, s)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            val why = if (ok[0] == 0) GLES30.glGetShaderInfoLog(s) else ""
            GLES30.glDeleteShader(s)                 // (it stays for as long as the program has it)
            check(ok[0] != 0) { "Shader: $why" }
        }
        GLES30.glBindAttribLocation(p, 0, "pos")
        GLES30.glLinkProgram(p)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader link: " + GLES30.glGetProgramInfoLog(p) }
        return p
    } catch (e: IllegalStateException) { GLES30.glDeleteProgram(p); throw e }
}
