package ru.vpro.android.livetv.game

import android.content.res.Resources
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
import kotlin.math.ceil
import ru.vpro.android.livetv.R
import ru.vpro.android.livetv.UiTheme
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.scene.GlslParticles
import ru.vpro.android.livetv.sim.GameWorld
import ru.vpro.android.livetv.sim.Resident

/**
 * HUD полёта: время, рекорд, счёт зверьков, телепорт и сообщения. Рисуется
 * системным Android-текстом в маленький Bitmap и выводится квадом в той же
 * GL-поверхности — второй слой окна на этом ТВ стоит 10–17 к/с.
 *
 * Перерисовка — только когда изменилась строка (секунда, событие, счёт), не
 * каждый кадр.
 *
 * Автор: SnowCat.
 */
internal class GameHudTexture(
    resources: Resources,
    private val density: Float,
    touchMode: Boolean
) {

    companion object {
        private const val LEFT_DP = 24f
        private const val TOP_DP = 18f
        private const val PAD_DP = 16f
    }

    private val hint = resources.getString(
        if (touchMode) R.string.about_game_hint_touch else R.string.about_game_hint
    )
    private val ready = resources.getString(R.string.about_game_teleport_ready)
    private val wait = resources.getString(R.string.about_game_teleport_wait)
    private val crashed = resources.getString(R.string.about_game_crashed)
    private val catSaved = resources.getString(R.string.about_game_cat_saved)
    private val dogSaved = resources.getString(R.string.about_game_dog_saved)
    private val newRecord = resources.getString(R.string.about_game_new_record)
    private val bestTemplate = resources.getString(R.string.about_game_best)
    private val catsTemplate = resources.getString(R.string.about_game_cats)

    private val width = (460f * density).toInt().coerceAtLeast(360)
    private val height = (196f * density).toInt().coerceAtLeast(260)
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val bounds = RectF()

    private val panel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val messagePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val program = GlProgram(GlslParticles.SPRITE_VS, GlslParticles.SPRITE_FS, "game-hud")
    private val vao = IntArray(1)
    private val texture = IntArray(1)
    private val viewport = program.loc("uViewport")
    private val center = program.loc("uCenter")
    private val half = program.loc("uHalf")
    private val angle = program.loc("uAngle")
    private val alpha = program.loc("uAlpha")
    private val sampler = program.loc("uTex")

    private var signature = ""
    private var dirty = true

    init {
        // Цвета HUD — из темы: сцена не заводит свой оттенок текста.
        panel.color = UiTheme.Surface.hudPanel
        timePaint.color = UiTheme.Text.primary
        timePaint.textSize = 26f * density
        timePaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        linePaint.color = UiTheme.Text.secondary
        linePaint.textSize = 14f * density
        linePaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        smallPaint.color = UiTheme.Text.tertiary
        smallPaint.textSize = 11.5f * density
        smallPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        messagePaint.color = UiTheme.Text.favourite
        messagePaint.textSize = 14f * density
        messagePaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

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
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    fun draw(world: GameWorld, viewWidth: Int, viewHeight: Int) {
        if (world.state == GameWorld.State.Idle) {
            return
        }
        val active = if (world.state == GameWorld.State.Crashed) {
            crashed
        } else if (world.teleportCooldown <= 0f) {
            ready
        } else {
            wait.format(ceil(world.teleportCooldown).toInt())
        }
        val message = if (world.petMessageTimer > 0f) {
            when (world.petMessageKind) {
                Resident.Cat -> catSaved
                Resident.Dog -> dogSaved
                Resident.None -> if (world.newRecord) {
                    newRecord.format(formatTime(world.bestSeconds))
                } else {
                    ""
                }
            }
        } else if (world.newRecord) {
            newRecord.format(formatTime(world.bestSeconds))
        } else {
            ""
        }
        val next = buildString(96) {
            append(world.flightSeconds.toInt()).append('|')
            append(formatTime(world.bestSeconds)).append('|')
            append(world.totalCats).append('|')
            append(active).append('|')
            append(message).append('|')
            append(world.state)
        }
        if (next != signature) {
            signature = next
            redraw(world, active, message)
            dirty = true
        }
        if (dirty) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            dirty = false
        }
        val left = LEFT_DP * density
        val top = TOP_DP * density
        // HUD рассчитан на полный экран; в окне диалога он ужимается целиком,
        // иначе строка подсказки ушла бы за край кадра.
        val fit = minOf(1f, (viewWidth.toFloat() - left * 2f) / width)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glUniform1i(sampler, 0)
        GLES30.glUniform2f(viewport, viewWidth.toFloat(), viewHeight.toFloat())
        GLES30.glUniform2f(center, left + width * fit * 0.5f, top + height * fit * 0.5f)
        GLES30.glUniform2f(half, width * fit * 0.5f, height * fit * 0.5f)
        GLES30.glUniform1f(angle, 0f)
        GLES30.glUniform1f(alpha, 1f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun redraw(world: GameWorld, active: String, message: String) {
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        val radius = 10f * density
        canvas.drawRoundRect(bounds, radius, radius, panel)
        val pad = PAD_DP * density
        var baseline = pad + timePaint.textSize
        canvas.drawText(formatTime(world.flightSeconds), pad, baseline, timePaint)
        baseline += linePaint.textSize * 1.35f
        canvas.drawText(
            bestTemplate.format(formatTime(world.bestSeconds)), pad, baseline, linePaint
        )
        baseline += linePaint.textSize * 1.2f
        canvas.drawText(catsTemplate.format(world.totalCats), pad, baseline, linePaint)
        baseline += linePaint.textSize * 1.2f
        canvas.drawText(active, pad, baseline, linePaint)
        if (message.isNotEmpty() && baseline + messagePaint.textSize < height - pad) {
            baseline += messagePaint.textSize * 1.3f
            canvas.drawText(message, pad, baseline, messagePaint)
        }
        canvas.drawText(hint, pad, height - pad, smallPaint)
    }

    private fun formatTime(seconds: Float): String {
        val total = seconds.toInt()
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }

    fun release() {
        program.release()
        GLES30.glDeleteTextures(1, texture, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
        bitmap.recycle()
    }
}
