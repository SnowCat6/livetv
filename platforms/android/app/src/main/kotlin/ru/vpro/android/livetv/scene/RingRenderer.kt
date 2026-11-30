package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.sin
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Кольца эффектов: след телепорта, взрыв и щит корабля. Один инстансный батч,
 * кольцевой SDF во фрагменте — без геометрии окружности и без текстуры.
 *
 * Автор: SnowCat.
 */
internal class RingRenderer {

    companion object {
        private const val MAX_RINGS = 16
        private const val FLOATS_PER_INSTANCE = 8
    }

    private val program = GlProgram(GlslParticles.RING_VS, GlslParticles.RING_FS, "rings")
    private val vao = IntArray(1)
    private val cornerBuffer = IntArray(1)
    private val instanceBuffer = IntArray(1)
    private val instanceData: FloatBuffer
    private val viewport = program.loc("uViewport")

    init {
        val corners = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val cornerBytes = ByteBuffer
            .allocateDirect(corners.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        cornerBytes.put(corners).position(0)
        instanceData = ByteBuffer
            .allocateDirect(MAX_RINGS * FLOATS_PER_INSTANCE * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, cornerBuffer, 0)
        GLES30.glGenBuffers(1, instanceBuffer, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cornerBuffer[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, corners.size * 4, cornerBytes, GLES30.GL_STATIC_DRAW
        )
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glEnableVertexAttribArray(0)
        val stride = FLOATS_PER_INSTANCE * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceBuffer[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, MAX_RINGS * FLOATS_PER_INSTANCE * 4,
            null, GLES30.GL_DYNAMIC_DRAW
        )
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 4 * 4)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glBindVertexArray(0)
    }

    fun draw(world: GameWorld) {
        val density = world.density
        val zoom = world.zoom
        var count = 0
        for (ring in world.rings) {
            if (!ring.used || count >= MAX_RINGS) {
                continue
            }
            val progress = (ring.age / GameWorld.RING_LIFE).coerceAtMost(1f)
            val reach = ring.radius * density * zoom * (0.25f + 0.75f * progress)
            val width = density * 2.4f * (1f - progress * 0.6f) * zoom
            val alpha = 210f / 255f * (1f - progress) * (1f - progress)
            put(
                count++, world.screenX(ring.x), world.screenY(ring.y), reach, width,
                Palette.SIGNAL_R, Palette.SIGNAL_G, Palette.SIGNAL_B, alpha
            )
        }
        // Ореол обитателя: пульсирующая метка кота или пса на камне.
        val pulse = 0.72f + 0.28f * sin(world.sceneTime * 3.4f)
        for (rock in world.rocks) {
            if (!rock.resident.isPet || count >= MAX_RINGS) {
                continue
            }
            val reach = rock.radius * density * zoom * 1.34f
            put(
                count++,
                world.screenX(rock.x),
                world.screenY(rock.y),
                reach,
                density * 1.8f * zoom,
                if (rock.resident == ru.vpro.android.livetv.sim.Resident.Dog) {
                    Palette.DOG_R
                } else {
                    Palette.FAVOURITE_R
                },
                if (rock.resident == ru.vpro.android.livetv.sim.Resident.Dog) {
                    Palette.DOG_G
                } else {
                    Palette.FAVOURITE_G
                },
                if (rock.resident == ru.vpro.android.livetv.sim.Resident.Dog) {
                    Palette.DOG_B
                } else {
                    Palette.FAVOURITE_B
                },
                150f / 255f * pulse
            )
        }
        if (world.shieldSeconds > 0f && count < MAX_RINGS) {
            val pulse = 0.55f + 0.45f * sin(world.shieldSeconds * 26f)
            val fade = (world.shieldSeconds / GameWorld.TELEPORT_SHIELD).coerceAtMost(1f)
            put(
                count++,
                world.screenX(world.shipX),
                world.screenY(world.shipY),
                density * 23f * zoom,
                density * 1.4f * zoom,
                Palette.SIGNAL_R, Palette.SIGNAL_G, Palette.SIGNAL_B,
                170f / 255f * fade * pulse
            )
        }
        if (count == 0) {
            return
        }
        instanceData.position(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceBuffer[0])
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER, 0, count * FLOATS_PER_INSTANCE * 4, instanceData
        )
        GLES30.glUniform2f(viewport, world.widthPx, world.heightPx)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
    }

    private fun put(
        index: Int,
        x: Float,
        y: Float,
        radius: Float,
        width: Float,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        val at = index * FLOATS_PER_INSTANCE
        instanceData.put(at, x)
        instanceData.put(at + 1, y)
        instanceData.put(at + 2, radius)
        instanceData.put(at + 3, width)
        instanceData.put(at + 4, red)
        instanceData.put(at + 5, green)
        instanceData.put(at + 6, blue)
        instanceData.put(at + 7, alpha)
    }

    fun release() {
        program.release()
        GLES30.glDeleteBuffers(1, cornerBuffer, 0)
        GLES30.glDeleteBuffers(1, instanceBuffer, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
