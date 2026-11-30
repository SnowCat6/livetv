// QrGlView.kt — QR-код на GL-слое: матрица приходит из фонового потока,
// текстура загружается в GL-потоке. Кадры рисуются только по запросу.
// Автор: SnowCat.

package ru.vpro.android.livetv

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * QR-код на GL-слое: матрица приходит из фонового потока, текстура
 * загружается в GL-потоке. Кадры рисуются только по запросу.
 */
class QrGlView(context: Context) : GLSurfaceView(context) {

    // MARK: - Вложенные типы

    private class Renderer : GLSurfaceView.Renderer {

        // MARK: - Константы

        private val quad: FloatBuffer

        // MARK: - Свойства

        @Volatile
        var lastMatrix: QrEncoder.Matrix? = null
        private var program = 0
        private var positionHandle = 0
        private var textureHandle = 0
        private var texture = 0
        private var textureSize = 0

        // MARK: - Инициализация

        init {
            quad = ByteBuffer.allocateDirect(QUAD.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            quad.put(QUAD).position(0)
        }

        // MARK: - Публичный интерфейс

        fun setMatrix(matrix: QrEncoder.Matrix?) {
            lastMatrix = matrix
        }

        fun upload() {
            uploadPending()
        }

        // MARK: - GLSurfaceView.Renderer

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            texture = 0
            program = buildProgram()
            positionHandle = GLES20.glGetAttribLocation(program, "aPos")
            textureHandle = GLES20.glGetUniformLocation(program, "uTex")
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glClearColor(1f, 1f, 1f, 1f)
            uploadPending()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (texture == 0 || program == 0) return
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glUniform1i(textureHandle, 0)
            quad.position(0)
            GLES20.glEnableVertexAttribArray(positionHandle)
            GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT,
                false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(positionHandle)
        }

        // MARK: - Приватные методы

        private fun uploadPending() {
            val matrix = lastMatrix ?: return
            if (program == 0) return
            textureSize = matrix.size + 8
            val pixels = ByteBuffer.allocateDirect(textureSize * textureSize * 4)
                .order(ByteOrder.nativeOrder())
            for (y in 0 until textureSize) {
                for (x in 0 until textureSize) {
                    val dark = matrix.dark(x - 4, y - 4)
                    pixels.put(if (dark) 0x0A.toByte() else 0xFF.toByte())
                    pixels.put(if (dark) 0x0C.toByte() else 0xFF.toByte())
                    pixels.put(if (dark) 0x13.toByte() else 0xFF.toByte())
                    pixels.put(0xFF.toByte())
                }
            }
            pixels.position(0)
            if (texture == 0) {
                val names = IntArray(1)
                GLES20.glGenTextures(1, names, 0)
                texture = names[0]
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                textureSize, textureSize, 0, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, pixels)
        }

        companion object {
            private val QUAD = floatArrayOf(
                -1f, -1f,
                1f, -1f,
                -1f, 1f,
                1f, 1f
            )

            private fun buildProgram(): Int {
                val vertex = compile(GLES20.GL_VERTEX_SHADER,
                    "attribute vec2 aPos;\n" +
                        "varying vec2 vUv;\n" +
                        "void main() {\n" +
                        "  vUv = vec2((aPos.x + 1.0) * 0.5,\n" +
                        "             (1.0 - aPos.y) * 0.5);\n" +
                        "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
                        "}\n")
                val fragment = compile(GLES20.GL_FRAGMENT_SHADER,
                    "precision mediump float;\n" +
                        "varying vec2 vUv;\n" +
                        "uniform sampler2D uTex;\n" +
                        "void main() {\n" +
                        "  gl_FragColor = texture2D(uTex, vUv);\n" +
                        "}\n")
                val prog = GLES20.glCreateProgram()
                GLES20.glAttachShader(prog, vertex)
                GLES20.glAttachShader(prog, fragment)
                GLES20.glLinkProgram(prog)
                GLES20.glDeleteShader(vertex)
                GLES20.glDeleteShader(fragment)
                return prog
            }

            private fun compile(type: Int, source: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                return shader
            }
        }
    }

    // MARK: - Свойства

    private val renderer = Renderer()

    // MARK: - Инициализация

    init {
        setEGLContextClientVersion(2)
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.OPAQUE)
        setRenderer(renderer)
        setRenderMode(RENDERMODE_WHEN_DIRTY)
        visibility = View.GONE
    }

    // MARK: - Публичный интерфейс

    /** Показать матрицу; загрузка текстуры уйдёт в GL-поток. */
    fun show(matrix: QrEncoder.Matrix?) {
        if (matrix == null) return
        renderer.setMatrix(matrix)
        queueEvent {
            renderer.upload()
            requestRender()
        }
        requestRender()
    }

    fun start() {
        visibility = View.VISIBLE
        onResume()
        requestRender()
    }

    fun stop() {
        visibility = View.GONE
        onPause()
    }
}
