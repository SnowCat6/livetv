package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld
import ru.vpro.android.livetv.sim.SimMath

/**
 * Пыль средней плоскости и искры: один инстансный батч дисков.
 *
 * У пыли несколько глубин, у каждой своя скорость параллакса — по разнице
 * скоростей видно движение корабля. Искры летят от места спасения или взрыва.
 *
 * Автор: SnowCat.
 */
internal class ParticleRenderer {

    companion object {
        private const val MAX_PARTICLES = GameWorld.DUST + GameWorld.SPARKS
        private const val FLOATS_PER_INSTANCE = 8
    }

    private val program = GlProgram(GlslParticles.DISC_VS, GlslParticles.DISC_FS, "discs")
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
            .allocateDirect(MAX_PARTICLES * FLOATS_PER_INSTANCE * 4)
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
            GLES30.GL_ARRAY_BUFFER, MAX_PARTICLES * FLOATS_PER_INSTANCE * 4,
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

    /** Пыль средней плоскости: глубина задаёт скорость параллакса и размер. */
    fun drawDust(world: GameWorld) {
        val width = world.widthPx
        val height = world.heightPx
        val density = world.density
        var count = 0
        val dustCount = GameWorld.DUST_BY_QUALITY[world.quality].coerceAtMost(GameWorld.DUST)
        val camX = world.dustCamX()
        val camY = world.dustCamY()
        for (index in 0 until dustCount) {
            val depth = world.dustDepth[index]
            val x = SimMath.wrap(world.dust[index * 2] * width - camX * depth, width)
            val y = SimMath.wrap(world.dust[index * 2 + 1] * height - camY * depth, height)
            val side = density * 1.1f * (0.65f + depth * 0.75f)
            val byteAlpha = if (index and 1 == 0) 46f else 76f
            val alpha = byteAlpha / 255f * (0.55f + depth * 0.55f)
            put(count++, x, y, side, alpha, Palette.STAR_R, Palette.STAR_G, Palette.STAR_B)
        }
        submit(world, count)
    }

    /** Искры взрыва и спасения: живут поверх камней, гаснут по возрасту. */
    fun drawSparks(world: GameWorld) {
        var count = 0
        val density = world.density
        for (spark in world.sparks) {
            if (spark.age >= spark.life) {
                continue
            }
            val progress = spark.age / spark.life
            val side = density * 3.4f * (1f - progress * 0.5f) * world.zoom
            val alpha = 220f / 255f * (1f - progress)
            when (spark.tone) {
                ru.vpro.android.livetv.sim.Tone.Live -> put(
                    count++, world.screenX(spark.x), world.screenY(spark.y), side, alpha,
                    Palette.LIVE_R, Palette.LIVE_G, Palette.LIVE_B
                )
                ru.vpro.android.livetv.sim.Tone.Accent -> put(
                    count++, world.screenX(spark.x), world.screenY(spark.y), side, alpha,
                    Palette.ACCENT_R, Palette.ACCENT_G, Palette.ACCENT_B
                )
                ru.vpro.android.livetv.sim.Tone.Dog -> put(
                    count++, world.screenX(spark.x), world.screenY(spark.y), side, alpha,
                    Palette.DOG_R, Palette.DOG_G, Palette.DOG_B
                )
                ru.vpro.android.livetv.sim.Tone.Favourite -> put(
                    count++, world.screenX(spark.x), world.screenY(spark.y), side, alpha,
                    Palette.FAVOURITE_R, Palette.FAVOURITE_G, Palette.FAVOURITE_B
                )
            }
        }
        submit(world, count)
    }

    private fun submit(world: GameWorld, count: Int) {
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
            GLES30.GL_ARRAY_BUFFER, 0,
            count * FLOATS_PER_INSTANCE * 4, instanceData
        )
        GLES30.glUniform2f(viewport, world.widthPx, world.heightPx)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
    }

    private fun put(
        index: Int,
        x: Float,
        y: Float,
        side: Float,
        alpha: Float,
        red: Float,
        green: Float,
        blue: Float
    ) {
        val at = index * FLOATS_PER_INSTANCE
        instanceData.put(at, x)
        instanceData.put(at + 1, y)
        instanceData.put(at + 2, side)
        instanceData.put(at + 3, alpha)
        instanceData.put(at + 4, red)
        instanceData.put(at + 5, green)
        instanceData.put(at + 6, blue)
        instanceData.put(at + 7, 1f)
    }

    fun release() {
        program.release()
        GLES30.glDeleteBuffers(1, cornerBuffer, 0)
        GLES30.glDeleteBuffers(1, instanceBuffer, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
