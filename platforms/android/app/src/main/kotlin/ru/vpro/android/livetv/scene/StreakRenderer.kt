package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.sqrt
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Росчерки скорости: хвост из последних экранных точек частицы. Когда камера
 * поворачивает, соседние точки образуют дугу — линия повторяет пройденный путь,
 * а не текущую скорость.
 *
 * Геометрия собирается в один динамический буфер: на кадр приходится один
 * `BufferSubData` и один вызов отрисовки.
 *
 * Автор: SnowCat.
 */
internal class StreakRenderer {

    companion object {
        private const val MAX_VERTICES = GameWorld.STREAKS * (GameWorld.TRAIL - 1) * 6
        private const val FLOATS_PER_VERTEX = 6
    }

    private val program = GlProgram(GlslParticles.STREAK_VS, GlslParticles.STREAK_FS, "streaks")
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    private val data = FloatArray(MAX_VERTICES * FLOATS_PER_VERTEX)
    private val buffer: FloatBuffer
    private val viewport = program.loc("uViewport")

    init {
        buffer = ByteBuffer
            .allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4, null, GLES30.GL_DYNAMIC_DRAW
        )
        val stride = FLOATS_PER_VERTEX * 4
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glBindVertexArray(0)
    }

    fun draw(world: GameWorld) {
        val count = GameWorld.STREAK_BY_QUALITY[world.quality]
        val strength = world.streakStrength()
        if (count == 0 || strength < 0.12f || world.speed() <= 0f) {
            return
        }
        val width = world.widthPx
        val height = world.heightPx
        val alpha = 85f / 255f * strength
        var at = 0
        var vertices = 0
        for (index in 0 until count) {
            val len = world.trailLen[index]
            if (len < 2) {
                continue
            }
            val factor = world.streaks[index * 3 + 2]
            for (part in 1 until len) {
                val x0 = world.trail[index][(part - 1) * 2]
                val y0 = world.trail[index][(part - 1) * 2 + 1]
                val x1 = world.trail[index][part * 2]
                val y1 = world.trail[index][part * 2 + 1]
                val dx = x1 - x0
                val dy = y1 - y0
                val length = sqrt(dx * dx + dy * dy)
                if (length < 0.6f || length > width * 0.5f || length > height * 0.5f) {
                    continue
                }
                val fade = part.toFloat() / (len - 1).toFloat()
                val wide = (world.density * 1.1f * factor * (0.55f + 0.45f * fade))
                    .coerceAtLeast(0.7f)
                val segmentAlpha = alpha * (0.12f + 0.88f * fade) *
                        (0.55f + 0.45f * factor)
                val nx = -dy / length * wide * 0.5f
                val ny = dx / length * wide * 0.5f
                at = vertex(at, x0 + nx, y0 + ny, segmentAlpha)
                at = vertex(at, x0 - nx, y0 - ny, segmentAlpha)
                at = vertex(at, x1 + nx, y1 + ny, segmentAlpha)
                at = vertex(at, x1 + nx, y1 + ny, segmentAlpha)
                at = vertex(at, x0 - nx, y0 - ny, segmentAlpha)
                at = vertex(at, x1 - nx, y1 - ny, segmentAlpha)
                vertices += 6
            }
        }
        if (vertices == 0) {
            return
        }
        buffer.put(data, 0, at).position(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, at * 4, buffer)
        GLES30.glUniform2f(viewport, width, height)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, vertices)
        GLES30.glBindVertexArray(0)
    }

    private fun vertex(at: Int, x: Float, y: Float, alpha: Float): Int {
        var cursor = at
        data[cursor++] = x
        data[cursor++] = y
        data[cursor++] = Palette.STAR_R
        data[cursor++] = Palette.STAR_G
        data[cursor++] = Palette.STAR_B
        data[cursor++] = alpha
        return cursor
    }

    fun release() {
        program.release()
        GLES30.glDeleteBuffers(1, vbo, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
