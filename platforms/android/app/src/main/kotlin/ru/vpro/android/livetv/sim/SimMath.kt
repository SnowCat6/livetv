package ru.vpro.android.livetv.sim

import kotlin.math.PI

/**
 * Математика мира: углы, шаг дальних камней и оборачивание плоскости частиц.
 * Функции повторяют формулы донора, поэтому вынесены отдельно от состояния.
 *
 * Автор: SnowCat.
 */
internal object SimMath {

    private const val TAU = 2f * PI.toFloat()

    fun normalizeAngle(value: Float): Float {
        var angle = value
        while (angle > PI.toFloat()) {
            angle -= TAU
        }
        while (angle < -PI.toFloat()) {
            angle += TAU
        }
        return angle
    }

    /** Шаг обновления по дистанции: в ближней зоне — каждый кадр. */
    fun intervalFor(distance: Float, near: Float, limit: Float, farStep: Float): Float {
        if (distance <= near) {
            return 0f
        }
        val span = (limit - near).coerceAtLeast(1f)
        val t = ((distance - near) / span).coerceIn(0f, 1f)
        return (1f / 60f) + (farStep - 1f / 60f) * t
    }

    /** Остаток с положительным знаком, как `rem_euclid` у донора. */
    fun wrap(value: Float, size: Float): Float {
        if (size <= 0f) {
            return 0f
        }
        val result = value % size
        return if (result < 0f) result + size else result
    }
}
