// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Непрерывная фаза анимации, привязанная к настенным часам.
 *
 * Фаза — накопитель, а не пересчёт от опоры. На каждом кадре она
 * увеличивается на монотонный интервал, умноженный на текущую скорость.
 * Скорость практически всегда 1.0; если настенные часы ушли вперёд или назад
 * (NTP, ручной перевод, дрейф), она плавно меняется в пределах [MAX_RATE_DELTA],
 * чтобы фаза догнала часы без скачка. Фаза никогда не переустанавливается и не
 * идёт назад: даже перевод часов не прерывает анимацию.
 *
 * Начальное значение — Unix-время, поэтому на разных устройствах с
 * синхронизированными часами фазы совпадают. Между опросами часов (1–10 мс)
 * время интерполируется наносекундной дельтой кадров: при 50/60/120 Гц фаза
 * остаётся гладкой.
 *
 * Поток: только главный (кадровый колбэк и рисование).
 */
internal class StageClock {

    /** Источник настенного времени; в тестах можно подменить. */
    fun interface WallClock {
        fun millis(): Long
    }

    companion object {
        /** Как часто сверять накопитель с настенными часами. */
        private const val CHECK_NS = 1_000_000_000L

        /** В этом коридоре ошибку не исправляем: это квант самих часов. */
        private const val DEADBAND_SECONDS = 0.004

        /** За сколько секунд пропорциональный регулятор сводит ошибку к нулю. */
        private const val CORRECTION_SECONDS = 20.0

        /** Предел изменения скорости: ±10 %, чтобы поправка была незаметной. */
        private const val MAX_RATE_DELTA = 0.10

        /** Сглаживание самой скорости: она не должна меняться рывком. */
        private const val RATE_SMOOTHING = 0.12

        private val SYSTEM_WALL: WallClock = WallClock { System.currentTimeMillis() }
    }

    /** Непрерывная фаза, секунды эпохи. */
    private var phase: Double = 0.0

    /** Монотонные наносекунды последнего учтённого кадра. */
    private var lastNanos: Long = 0

    /** Когда последний раз сверялись с настенными часами. */
    private var lastCheckNanos: Long = 0

    /** Текущая скорость роста фазы: 1.0 — ровно настенное время. */
    private var rate: Double = 1.0

    private var started: Boolean = false

    private val wall: WallClock

    constructor() : this(SYSTEM_WALL)

    constructor(wall: WallClock) {
        this.wall = wall
    }

    /**
     * Возвращает фазу для момента кадра, продвигая накопитель.
     *
     * @param nowNanos монотонные наносекунды; лучше
     *                 [android.os.SystemClock.elapsedRealtimeNanos()] —
     *                 они включают сон устройства, поэтому фаза не отстаёт
     *                 после выключенного экрана.
     * @return секунды эпохи; приращение всегда неотрицательно
     */
    fun phaseSeconds(nowNanos: Long): Double {
        if (!started) {
            started = true
            phase = wall.millis() / 1000.0
            lastNanos = nowNanos
            lastCheckNanos = nowNanos
            return phase
        }

        val deltaNanos = nowNanos - lastNanos
        if (deltaNanos > 0) {
            // Интерполяция: фаза растёт по наносекундам, а не по кванту часов.
            phase += deltaNanos / 1_000_000_000.0 * rate
            lastNanos = nowNanos
        }

        if (nowNanos - lastCheckNanos >= CHECK_NS) {
            lastCheckNanos = nowNanos
            adjustRate()
        }
        return phase
    }

    // MARK: - Приватные методы

    /**
     * Пропорциональный регулятор скорости. Ошибка «часы минус фаза» задаёт
     * желаемое отклонение скорости, а сглаживание не даёт скорости прыгнуть.
     */
    private fun adjustRate() {
        val target = wall.millis() / 1000.0
        val error = target - phase

        val desired = if (Math.abs(error) < DEADBAND_SECONDS) {
            1.0
        } else {
            var correction = error / CORRECTION_SECONDS
            if (correction > MAX_RATE_DELTA) correction = MAX_RATE_DELTA
            else if (correction < -MAX_RATE_DELTA) correction = -MAX_RATE_DELTA
            1.0 + correction
        }
        rate += (desired - rate) * RATE_SMOOTHING
    }
}
