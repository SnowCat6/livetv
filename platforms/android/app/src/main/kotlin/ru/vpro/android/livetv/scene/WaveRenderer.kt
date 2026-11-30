package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import ru.vpro.android.livetv.gl.GlProgram

/**
 * Три ленты фона. Тело рисуется в промежуточном кадре, поверх растянутого неба
 * перерисовывается только кромка в полном разрешении — так ступеньки низкого
 * растра не видны.
 *
 * Автор: SnowCat.
 */
internal class WaveRenderer {

    companion object {
        private const val STEPS = 192
        private const val PAD = 1.12f
        private const val RIBBONS = 3
        private const val PARALLAX = 0.06f
    }

    private val program = GlProgram(GlslBackdrop.WAVE_VS, GlslBackdrop.WAVE_FS, "wave")
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    private val vertices: Int

    private val size = program.loc("uSize")
    private val time = program.loc("uTime")
    private val offset = program.loc("uOffset")
    private val wave0 = program.loc("uWave0")
    private val wave1 = program.loc("uWave1")
    private val left = program.loc("uLeft")
    private val right = program.loc("uRight")
    private val alpha = program.loc("uAlpha")
    private val core = program.loc("uCore")
    private val coreOn = program.loc("uCoreOn")
    private val coreScale = program.loc("uCoreScale")
    private val aa = program.loc("uAA")
    private val edgeUniform = program.loc("uEdge")
    private val halfPx = program.loc("uHalfPx")
    private val pad = program.loc("uPad")
    private val mode = program.loc("uMode")
    private val bgTop = program.loc("uBgTop")
    private val scrimMid = program.loc("uScrimMid")
    private val scrimBottom = program.loc("uScrimBottom")

    init {
        val data = FloatArray((STEPS + 1) * 4)
        var at = 0
        for (step in 0..STEPS) {
            val x = -0.15f + 1.3f * step / STEPS
            data[at++] = x
            data[at++] = -PAD
            data[at++] = x
            data[at++] = PAD
        }
        vertices = (STEPS + 1) * 2
        val buffer: FloatBuffer = ByteBuffer
            .allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(data).position(0)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4, buffer, GLES30.GL_STATIC_DRAW
        )
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glBindVertexArray(0)
    }

    /**
     * Ленты в текущий framebuffer. `viewScale` — доля разрешения прохода:
     * у тела 0,33, у кромки 1,0. От неё зависит сглаживание.
     *
     * `reveal` — вход слоя: 0 лент не видно вовсе, 1 — полная яркость. Нужен,
     * когда программы лент доделываются уже при открытой панели: зритель видит
     * небо, а ленты проступают, а не вспыхивают одним кадром.
     */
    fun draw(
        width: Float,
        height: Float,
        state: BackdropState,
        edge: Boolean,
        viewScale: Float,
        reveal: Float = 1f
    ) {
        if (reveal <= 0.002f) {
            // Вход ещё не начался: не тратить проход на полностью прозрачные ленты.
            return
        }
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glUniform2f(size, width, height)
        GLES30.glUniform1f(time, state.time)
        GLES30.glUniform1i(mode, 3)
        GLES30.glUniform4f(
            bgTop, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B, 1f
        )
        GLES30.glUniform4f(
            scrimMid, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B,
            Palette.SCRIM_MID_A
        )
        GLES30.glUniform4f(
            scrimBottom, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B,
            Palette.SCRIM_BOTTOM_A
        )
        GLES30.glUniform2f(offset, -state.cameraX * PARALLAX, -state.cameraY * PARALLAX * 0.6f)
        GLES30.glUniform1f(edgeUniform, if (edge) 1f else 0f)
        GLES30.glUniform1f(pad, PAD)
        for (index in 0 until RIBBONS) {
            val baseY = height * (0.31f + index * 0.115f)
            val amp = height * (0.055f + index * 0.018f)
            val speed = 0.42f + index * 0.17f
            val shift = index * 1.9f
            val half = height * (0.0425f + index * 0.011f)
            val coreWidth = half * 0.26f
            GLES30.glUniform4f(wave0, baseY, amp, speed, shift)
            GLES30.glUniform2f(wave1, half, coreWidth)
            when (index) {
                1 -> {
                    GLES30.glUniform4f(
                        left, Palette.GLOW_R, Palette.GLOW_G, Palette.GLOW_B, 1f
                    )
                    GLES30.glUniform4f(
                        right, Palette.SIGNAL_R, Palette.SIGNAL_G, Palette.SIGNAL_B, 1f
                    )
                    GLES30.glUniform1f(alpha, Palette.SIGNAL_GLOW_A * reveal)
                }
                2 -> {
                    GLES30.glUniform4f(
                        left, Palette.BLUE_R, Palette.BLUE_G, Palette.BLUE_B, 1f
                    )
                    GLES30.glUniform4f(
                        right, Palette.BLUE_R, Palette.BLUE_G, Palette.BLUE_B, 1f
                    )
                    GLES30.glUniform1f(alpha, Palette.BLUE_GLOW_A * reveal)
                }
                else -> {
                    GLES30.glUniform4f(
                        left, Palette.GLOW_R, Palette.GLOW_G, Palette.GLOW_B, 1f
                    )
                    GLES30.glUniform4f(
                        right, Palette.GLOW_R, Palette.GLOW_G, Palette.GLOW_B, 1f
                    )
                    GLES30.glUniform1f(alpha, Palette.GLOW_A * reveal)
                }
            }
            GLES30.glUniform1f(core, (coreWidth / half).coerceIn(0f, 1f))
            GLES30.glUniform1f(coreOn, 1f)
            GLES30.glUniform1f(coreScale, Palette.RIBBON_CORE_A * reveal)
            GLES30.glUniform1f(halfPx, half.coerceAtLeast(0.001f))
            val aaScale = viewScale.coerceIn(0.1f, 1f)
            GLES30.glUniform1f(
                aa, (1.5f / (half.coerceAtLeast(0.001f) * aaScale)).coerceIn(0.002f, 0.5f)
            )
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, vertices)
        }
        GLES30.glBindVertexArray(0)
    }

    fun release() {
        program.release()
        GLES30.glDeleteBuffers(1, vbo, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
