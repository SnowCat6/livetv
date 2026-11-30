package ru.vpro.android.livetv.gl

import android.opengl.GLES30
import android.util.Log

/**
 * Собранная GLES-программа и кэш адресов uniform-ов.
 *
 * Адреса ищутся один раз при сборке: в кадре остаются только `glUniform*` и
 * `glDraw*`, без поиска строк и аллокаций.
 *
 * Автор: SnowCat.
 */
class GlProgram(vertex: String, fragment: String, tag: String) {

    companion object {
        private const val LOG_TAG = "LiveTVSpike"
    }

    val id: Int

    private val uniforms = HashMap<String, Int>(24)

    init {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex, "$tag.vert")
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment, "$tag.frag")
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("$tag: программа не собралась: $log")
        }
        id = program
    }

    /** Адрес uniform-а; -1 — переменная вырезана оптимизатором. */
    fun loc(name: String): Int {
        uniforms[name]?.let { return it }
        val value = GLES30.glGetUniformLocation(id, name)
        uniforms[name] = value
        return value
    }

    fun use() {
        GLES30.glUseProgram(id)
    }

    fun release() {
        if (id != 0) {
            GLES30.glDeleteProgram(id)
        }
    }

    private fun compile(type: Int, source: String, label: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            Log.e(LOG_TAG, "$label: $log")
            throw IllegalStateException("$label: шейдер не собрался: $log")
        }
        return shader
    }
}
