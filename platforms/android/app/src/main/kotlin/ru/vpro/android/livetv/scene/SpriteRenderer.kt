package ru.vpro.android.livetv.scene

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import ru.vpro.android.livetv.R
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld
import ru.vpro.android.livetv.sim.Resident

/**
 * Силуэты игры (корабль, кот, пёс) — готовые VectorDrawable, собранные на
 * сборке. Android рисует вектор один раз в текстуру, дальше поворот и масштаб
 * делает GPU; SVG в рантайме не разбирается.
 *
 * Автор: SnowCat.
 */
internal class SpriteRenderer(private val resources: Resources) {

    companion object {
        private const val TEXTURE_SIDE = 256
        private const val SHIP = 0
        private const val CAT = 1
        private const val DOG = 2
    }

    private val program = GlProgram(GlslParticles.SPRITE_VS, GlslParticles.SPRITE_FS, "sprite")
    private val vao = IntArray(1)
    private val textures = IntArray(3)
    private val viewport = program.loc("uViewport")
    private val center = program.loc("uCenter")
    private val half = program.loc("uHalf")
    private val angle = program.loc("uAngle")
    private val alpha = program.loc("uAlpha")
    private val sampler = program.loc("uTex")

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

        textures[SHIP] = load(R.drawable.game_ship)
        textures[CAT] = load(R.drawable.game_cat)
        textures[DOG] = load(R.drawable.game_dog)
    }

    /** Корпус в точке корабля; `scale` — ступень сборки. */
    fun drawShip(world: GameWorld, scale: Float) {
        val side = world.density * 30f * scale * world.zoom
        drawTexture(
            textures[SHIP],
            world.screenX(world.shipX),
            world.screenY(world.shipY),
            side,
            world.shipAngle,
            1f,
            world.widthPx,
            world.heightPx
        )
    }

    /** Обитатель камня: кот или пёс чуть выше центра породы. */
    fun drawPet(world: GameWorld, kind: Resident, x: Float, y: Float, radius: Float) {
        if (kind == Resident.None) {
            return
        }
        val side = radius * 1.24f
        drawTexture(
            if (kind == Resident.Dog) textures[DOG] else textures[CAT],
            x,
            y - radius * 0.42f,
            side,
            0f,
            1f,
            world.widthPx,
            world.heightPx
        )
    }

    private fun drawTexture(
        texture: Int,
        cx: Float,
        cy: Float,
        side: Float,
        rotation: Float,
        opacity: Float,
        width: Float,
        height: Float
    ) {
        if (side <= 0.5f || opacity <= 0f) {
            return
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        program.use()
        GLES30.glBindVertexArray(vao[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(sampler, 0)
        GLES30.glUniform2f(viewport, width, height)
        GLES30.glUniform2f(center, cx, cy)
        GLES30.glUniform2f(half, side * 0.5f, side * 0.5f)
        GLES30.glUniform1f(angle, rotation)
        GLES30.glUniform1f(alpha, opacity)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun load(resId: Int): Int {
        val bitmap = Bitmap.createBitmap(
            TEXTURE_SIDE, TEXTURE_SIDE, Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        val drawable = resources.getDrawable(resId, null)
        drawable.setBounds(0, 0, TEXTURE_SIDE, TEXTURE_SIDE)
        drawable.draw(canvas)
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR_MIPMAP_LINEAR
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
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        bitmap.recycle()
        return id[0]
    }

    fun release() {
        program.release()
        GLES30.glDeleteTextures(3, textures, 0)
        GLES30.glDeleteVertexArrays(1, vao, 0)
    }
}
