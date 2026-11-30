package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Пламя кормы: капсула вдоль оси корабля. Длина тянется по тяге и мерцанию,
 * ширина растёт вместе с миром — один масштаб на слой.
 *
 * Автор: SnowCat.
 */
internal class FlameRenderer {

    private val program = GlProgram(GlslParticles.FLAME_VS, GlslParticles.FLAME_FS, "flame")
    private val vao = IntArray(1)
    private val viewport = program.loc("uViewport")
    private val center = program.loc("uCenter")
    private val half = program.loc("uHalf")
    private val angle = program.loc("uAngle")
    private val alpha = program.loc("uAlpha")
    private val color = program.loc("uColor")

    init {
        val corners = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buffer = ByteBuffer
            .allocateDirect(corners.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(corners).position(0)
        GLES30.glGenVertexArrays(1, vao, 0)
        val vbo = IntArray(1)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, corners.size * 4, buffer, GLES30.GL_STATIC_DRAW
        )
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glBindVertexArray(0)
    }

    fun draw(world: GameWorld, scale: Float) {
        val view = scale * world.zoom
        val flameDp = 3.5f + 11.5f * world.thrustLevel + world.flicker * 3f
        val wide = world.density * 6.4f * view
        val long = world.density * flameDp * view
        if (long <= 1f) {
            return
        }
        val localY = 4.8f + flameDp * 0.5f
        val sin = sin(world.shipAngle)
        val cos = cos(world.shipAngle)
        val offsetX = -localY * sin * world.density * world.zoom * scale
        val offsetY = localY * cos * world.density * world.zoom * scale
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glUniform2f(viewport, world.widthPx, world.heightPx)
        GLES30.glUniform2f(
            center,
            world.screenX(world.shipX) + offsetX,
            world.screenY(world.shipY) + offsetY
        )
        GLES30.glUniform2f(half, wide * 0.5f, (long + wide) * 0.5f)
        GLES30.glUniform1f(angle, world.shipAngle)
        GLES30.glUniform1f(alpha, (55f + 200f * world.thrustLevel) / 255f)
        GLES30.glUniform3f(
            color, Palette.FAVOURITE_R, Palette.FAVOURITE_G, Palette.FAVOURITE_B
        )
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() {
        program.release()
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
