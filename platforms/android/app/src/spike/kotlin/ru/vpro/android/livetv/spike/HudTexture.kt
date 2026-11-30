package ru.vpro.android.livetv.spike

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.scene.ExtraOverlay
import ru.vpro.android.livetv.scene.GlslParticles

/**
 * Подписи игры, нарисованные Android-текстом и выложенные слоем поверх GL.
 *
 * Полноэкранное окно или даже маленький Popup поверх SurfaceView заставляют
 * композитор ТВ смешивать весь кадр — 50 к/с падают до 33–40. Поэтому строка
 * рисуется системным `Paint`/`Typeface` в крошечный Bitmap (раз в секунду,
 * только когда цифры изменились) и выводится текстурным квадом в той же
 * GL-поверхности. Атласа глифов и шрифта в GL нет — это растровый слой Android.
 *
 * Автор: SnowCat.
 */
internal class HudTexture(private val density: Float) : ExtraOverlay {

    companion object {
        private const val PANEL_LEFT_DP = 28f
        private const val PANEL_TOP_DP = 22f
        private const val PAD_H_DP = 18f
        private const val PAD_V_DP = 12f
    }

    private val width: Int
    private val height: Int
    private val bitmap: Bitmap
    private val canvas: Canvas
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val statsPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()

    private val program = GlProgram(
        GlslParticles.SPRITE_VS, GlslParticles.SPRITE_FS, "hud"
    )
    private val vao = IntArray(1)
    private val texture = IntArray(1)
    private val viewport = program.loc("uViewport")
    private val center = program.loc("uCenter")
    private val half = program.loc("uHalf")
    private val angle = program.loc("uAngle")
    private val alpha = program.loc("uAlpha")
    private val sampler = program.loc("uTex")

    private var dirty = true
    private var linesReady = false

    init {
        width = (470f * density).toInt().coerceAtLeast(320)
        height = (102f * density).toInt().coerceAtLeast(120)
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        canvas = Canvas(bitmap)
        panel.color = 0x66071018
        titlePaint.color = 0xFFE8F1F8.toInt()
        titlePaint.textSize = 16f * density
        titlePaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        statsPaint.color = 0xFF75CFFF.toInt()
        statsPaint.textSize = 15f * density
        statsPaint.typeface = Typeface.create("monospace", Typeface.NORMAL)
        notePaint.color = 0xFF8FB6C8.toInt()
        notePaint.textSize = 12f * density
        notePaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)

        val corners = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val cornerData = ByteBuffer
            .allocateDirect(corners.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        cornerData.put(corners).position(0)
        GLES30.glGenVertexArrays(1, vao, 0)
        val vbo = IntArray(1)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, corners.size * 4, cornerData, GLES30.GL_STATIC_DRAW
        )
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glBindVertexArray(0)

        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE
        )
        redraw(0f, 0f, 0, "—")
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        dirty = false
    }

    override fun updateStats(fps: Float, frameMs: Float, quality: Int, state: String) {
        update(fps, frameMs, quality, state)
    }

    fun update(fps: Float, frameMs: Float, quality: Int, state: String) {
        redraw(fps, frameMs, quality, state)
        dirty = true
    }

    override fun draw(viewWidth: Int, viewHeight: Int) {
        if (dirty) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            dirty = false
        }
        val left = PANEL_LEFT_DP * density
        val top = PANEL_TOP_DP * density
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glUniform1i(sampler, 0)
        GLES30.glUniform2f(viewport, viewWidth.toFloat(), viewHeight.toFloat())
        GLES30.glUniform2f(center, left + width * 0.5f, top + height * 0.5f)
        GLES30.glUniform2f(half, width * 0.5f, height * 0.5f)
        GLES30.glUniform1f(angle, 0f)
        GLES30.glUniform1f(alpha, 1f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun redraw(fps: Float, frameMs: Float, quality: Int, state: String) {
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        val radius = 10f * density
        canvas.drawRoundRect(bounds, radius, radius, panel)
        val pad = PAD_H_DP * density
        val stats = String.format(
            Locale.US,
            "%4.1f к/с · %5.2f мс · детализация %d · %s",
            fps, frameMs, quality, state
        )
        val note = if (linesReady) {
            "Android-текст в GL-слое · без native"
        } else {
            "ожидание первого кадра"
        }
        var baseline = PAD_V_DP * density + titlePaint.textSize
        canvas.drawText("LiveTV · Kotlin GLES 3.0", pad, baseline, titlePaint)
        baseline += statsPaint.textSize * 1.18f
        canvas.drawText(stats, pad, baseline, statsPaint)
        baseline += notePaint.textSize * 1.35f
        canvas.drawText(note, pad, baseline, notePaint)
        linesReady = true
    }

    override fun release() {
        program.release()
        GLES30.glDeleteTextures(1, texture, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
        bitmap.recycle()
    }
}
