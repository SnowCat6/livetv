package ru.vpro.android.livetv.scene

import kotlin.math.exp

/**
 * Часы и камера фона. Камера догоняет точку взгляда своим сглаживанием, поэтому
 * телепорт и выход из полёта не рвут картинку; время сцены непрерывное и не
 * квантуется — такт задаёт поверхность.
 *
 * Автор: SnowCat.
 */
internal class BackdropState {

    companion object {
        private const val CAMERA_EASE = 6.5f
    }

    var time = 0f
        private set

    var cameraX = 0f
        private set

    var cameraY = 0f
        private set

    private var targetX = 0f
    private var targetY = 0f

    fun setTarget(x: Float, y: Float) {
        targetX = x
        targetY = y
    }

    fun tick(dt: Float) {
        val step = dt.coerceIn(0f, 0.12f)
        time += dt
        if (step <= 0f) {
            return
        }
        val ease = 1f - exp(-CAMERA_EASE * step)
        cameraX += (targetX - cameraX) * ease
        cameraY += (targetY - cameraY) * ease
    }

    fun restartPhases() {
        time = 0f
    }
}
