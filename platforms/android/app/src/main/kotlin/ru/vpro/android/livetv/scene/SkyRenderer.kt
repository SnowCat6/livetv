package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import ru.vpro.android.livetv.gl.GlProgram

/**
 * Полноэкранное небо: база, свечение и затемнение одним треугольником.
 *
 * База непрозрачна и кроет весь холст, поэтому `glClear` не нужен: ожидание
 * прошлого буфера в гашении стоило на globe до 18 мс.
 *
 * Автор: SnowCat.
 */
internal class SkyRenderer {

    private val program = GlProgram(GlslBackdrop.SKY_VS, GlslBackdrop.SKY_FS, "sky")
    private val vao = IntArray(1)

    private val size = program.loc("uSize")
    private val mode = program.loc("uMode")
    private val glowCenter = program.loc("uGlowCenter")
    private val glowInvR = program.loc("uGlowInvR")
    private val glowColor = program.loc("uGlowColor")
    private val bgTop = program.loc("uBgTop")
    private val bgMid = program.loc("uBgMid")
    private val bgBottom = program.loc("uBgBottom")
    private val scrimMid = program.loc("uScrimMid")
    private val scrimBottom = program.loc("uScrimBottom")

    init {
        GLES30.glGenVertexArrays(1, vao, 0)
    }

    /**
     * Нарисовать кадр неба в текущий framebuffer и вьюпорт. Размеры — полные
     * пиксели поверхности; промежуточная цель просто растеризует NDC мельче.
     */
    fun draw(width: Float, height: Float, state: BackdropState) {
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glUniform2f(size, width, height)
        GLES30.glUniform1i(mode, 3)
        val pulse = 0.92f + 0.08f * kotlin.math.sin(state.time * 0.9f)
        val radius = (height * 0.62f * pulse).coerceAtLeast(1f)
        val cx = width * 0.5f - state.cameraX * 0.02f
        val cy = height * 0.40f - state.cameraY * 0.02f
        GLES30.glUniform2f(glowCenter, cx, cy)
        GLES30.glUniform1f(glowInvR, 1f / radius)
        GLES30.glUniform4f(
            glowColor, Palette.GLOW_R, Palette.GLOW_G, Palette.GLOW_B, Palette.GLOW_A
        )
        GLES30.glUniform4f(
            bgTop, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B, 1f
        )
        GLES30.glUniform4f(
            bgMid, Palette.ABOUT_MID_R, Palette.ABOUT_MID_G, Palette.ABOUT_MID_B, 1f
        )
        GLES30.glUniform4f(
            bgBottom, Palette.ABOUT_BOTTOM_R, Palette.ABOUT_BOTTOM_G,
            Palette.ABOUT_BOTTOM_B, 1f
        )
        GLES30.glUniform4f(
            scrimMid, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B,
            Palette.SCRIM_MID_A
        )
        GLES30.glUniform4f(
            scrimBottom, Palette.ABOUT_BG_R, Palette.ABOUT_BG_G, Palette.ABOUT_BG_B,
            Palette.SCRIM_BOTTOM_A
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
    }

    fun release() {
        program.release()
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
