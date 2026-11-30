package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.JavaRandom

/**
 * Звёзды фона: 54 далёких и 18 ближних точек. Параллакс у слоёв разный, поэтому
 * при движении камеры поле читается объёмным; мерцание и дрейф квантуются по
 * ступени детализации, как у донора.
 *
 * Звезда — одна GL-точка: это дешевле квада и не даёт перекрытий.
 *
 * Автор: SnowCat.
 */
internal class StarField {

    companion object {
        private const val FAR_COUNT = 54
        private const val NEAR_COUNT = 18
        private const val FAR_PARALLAX_MIN = 0.05f
        private const val FAR_PARALLAX_MAX = 0.16f
        private const val NEAR_PARALLAX_MIN = 0.22f
        private const val NEAR_PARALLAX_MAX = 0.34f
        private const val STAR_HZ = 6f
    }

    private val program = GlProgram(GlslParticles.STAR_VS, GlslParticles.STAR_FS, "stars")
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    private val viewport = program.loc("uViewport")

    /** x, y, phase, speed, depth — по пять чисел на звезду. */
    private val far = FloatArray(FAR_COUNT * 5)
    private val near = FloatArray(NEAR_COUNT * 5)
    private val vertices = FloatArray((FAR_COUNT + NEAR_COUNT) * 7)
    private val buffer: FloatBuffer

    init {
        val random = JavaRandom(19)
        initLayer(far, FAR_COUNT, random, FAR_PARALLAX_MIN, FAR_PARALLAX_MAX, 0.12f, 0.35f)
        initLayer(near, NEAR_COUNT, random, NEAR_PARALLAX_MIN, NEAR_PARALLAX_MAX, 0.05f, 0.12f)
        buffer = ByteBuffer
            .allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, vertices.size * 4, null, GLES30.GL_DYNAMIC_DRAW
        )
        val stride = 7 * 4
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glBindVertexArray(0)
    }

    /**
     * Звёздное поле. `reveal` — вход слоя: при 0 звёзд нет, при 1 — штатная
     * яркость. Нужен, когда программа звёзд доделывается уже при открытой
     * панели: небо остаётся, поле проступает плавно.
     */
    fun draw(
        state: BackdropState,
        width: Float,
        height: Float,
        density: Float,
        quality: Int,
        reveal: Float = 1f
    ) {
        val band = height * 0.82f
        if (band <= 0f || reveal <= 0.002f) {
            return
        }
        val detail = quality.coerceIn(0, 2)
        val phaseStep = 1f / STAR_HZ
        val phase = floor(state.time / phaseStep) * phaseStep
        val farCount = if (detail >= 2) 16 else FAR_COUNT
        val nearCount = if (detail >= 2) 6 else NEAR_COUNT
        var at = 0
        at = fillLayer(
            far, farCount, false, phase, width, height, band, density, state, at, reveal
        )
        fillLayer(
            near, nearCount, true, phase, width, height, band, density, state, at, reveal
        )

        buffer.put(vertices).position(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER, 0, (farCount + nearCount) * 7 * 4, buffer
        )
        GLES30.glUniform2f(viewport, width, height)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, farCount + nearCount)
        GLES30.glBindVertexArray(0)
    }

    private fun fillLayer(
        stars: FloatArray,
        count: Int,
        nearLayer: Boolean,
        phase: Float,
        width: Float,
        height: Float,
        band: Float,
        density: Float,
        state: BackdropState,
        start: Int,
        reveal: Float
    ): Int {
        var at = start
        val size = (if (nearLayer) 2.4f else 1.3f) * density
        val base = if (nearLayer) 235f / 255f else 190f / 255f
        for (index in 0 until count) {
            val offset = index * 5
            val starPhase = stars[offset + 2]
            val speed = stars[offset + 3]
            val depth = stars[offset + 4]
            val twinkle = 0.35f + 0.45f * (
                0.5f + 0.5f * sin(phase * 1.1f + starPhase)
                )
            val coverage = base * (0.42f + 0.58f * ((twinkle - 0.35f) / 0.45f).coerceIn(0f, 1f))
            val drift = stars[offset] + phase * speed * 0.004f
            var x = (drift * width - state.cameraX * depth) % width
            if (x < 0f) {
                x += width
            }
            var y = (stars[offset + 1] * band - state.cameraY * depth) % band
            if (y < 0f) {
                y += band
            }
            val scrim = scrimAlpha(y / height)
            vertices[at++] = x
            vertices[at++] = y
            vertices[at++] = size
            vertices[at++] = Palette.STAR_R * (1f - scrim) + Palette.ABOUT_BG_R * scrim
            vertices[at++] = Palette.STAR_G * (1f - scrim) + Palette.ABOUT_BG_G * scrim
            vertices[at++] = Palette.STAR_B * (1f - scrim) + Palette.ABOUT_BG_B * scrim
            // Альфа звезды домножается затемнением: она лежит ПОВЕРХ него.
            vertices[at++] = coverage * (1f - scrim) * reveal
        }
        return at
    }

    private fun scrimAlpha(yNorm: Float): Float {
        if (yNorm <= 0.52f) {
            return 0f
        }
        val t = ((yNorm - 0.52f) / 0.48f).coerceIn(0f, 1f)
        return if (t <= 0.55f) {
            Palette.SCRIM_MID_A * (t / 0.55f)
        } else {
            Palette.SCRIM_MID_A + (Palette.SCRIM_BOTTOM_A - Palette.SCRIM_MID_A) *
                    ((t - 0.55f) / 0.45f)
        }
    }

    private fun initLayer(
        stars: FloatArray,
        count: Int,
        random: JavaRandom,
        depthMin: Float,
        depthMax: Float,
        speedMin: Float,
        speedSpan: Float
    ) {
        for (index in 0 until count) {
            val offset = index * 5
            stars[offset] = random.nextFloat()
            stars[offset + 1] = random.nextFloat()
            stars[offset + 2] = random.nextFloat() * (2f * PI.toFloat())
            stars[offset + 3] = speedMin + random.nextFloat() * speedSpan
            stars[offset + 4] = depthMin + random.nextFloat() * (depthMax - depthMin)
        }
    }

    fun release() {
        program.release()
        GLES30.glDeleteBuffers(1, vbo, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
