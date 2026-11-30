package ru.vpro.android.livetv.scene

import android.opengl.GLES30

/**
 * Промежуточный кадр фона в трети разрешения: небо и тело лент считаются здесь,
 * затем один раз растягиваются на поверхность. Слои низкочастотные, поэтому
 * заполнение падает почти вдевятеро без заметной разницы.
 *
 * Автор: SnowCat.
 */
internal class BackdropTarget {

    companion object {
        const val SCALE = 0.33f
    }

    private var fbo = 0
    private var texture = 0
    private var width = 0
    private var height = 0

    val texId: Int
        get() = texture

    val targetWidth: Int
        get() = width

    val targetHeight: Int
        get() = height

    /** Подготовить цель под размер поверхности; false — FBO недоступен. */
    fun ensure(fullWidth: Int, fullHeight: Int): Boolean {
        val targetW = (fullWidth * SCALE).toInt().coerceAtLeast(1)
        val targetH = (fullHeight * SCALE).toInt().coerceAtLeast(1)
        if (fbo != 0 && width == targetW && height == targetH) {
            return true
        }
        release()
        val ids = IntArray(2)
        GLES30.glGenFramebuffers(1, ids, 0)
        fbo = ids[0]
        GLES30.glGenTextures(1, ids, 1)
        texture = ids[1]
        if (fbo == 0 || texture == 0) {
            release()
            return false
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, targetW, targetH, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texture, 0
        )
        val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) ==
                GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (!complete) {
            release()
            return false
        }
        width = targetW
        height = targetH
        android.util.Log.i(
            "LiveTVSpike",
            "FBO: $targetW x $targetH под поверхность $fullWidth x $fullHeight"
        )
        return true
    }

    fun bind() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
    }

    fun release() {
        if (fbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        }
        if (texture != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        }
        fbo = 0
        texture = 0
        width = 0
        height = 0
    }
}
