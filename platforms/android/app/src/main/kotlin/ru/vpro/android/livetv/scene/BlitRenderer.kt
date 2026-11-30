package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import ru.vpro.android.livetv.gl.GlProgram

/**
 * Растяжение промежуточного кадра фона на поверхность: один текстурный проход
 * без смешивания и без `glClear`.
 *
 * Автор: SnowCat.
 */
internal class BlitRenderer {

    private val program = GlProgram(GlslBackdrop.SKY_VS, GlslBackdrop.BLIT_FS, "blit")
    private val vao = IntArray(1)
    private val tex = program.loc("uTex")

    init {
        GLES30.glGenVertexArrays(1, vao, 0)
    }

    fun draw(texture: Int, width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(tex, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun release() {
        program.release()
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
