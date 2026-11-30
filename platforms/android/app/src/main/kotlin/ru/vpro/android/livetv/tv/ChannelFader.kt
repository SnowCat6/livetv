// Автор: SnowCat.
@file:Suppress("unused")

package ru.vpro.android.livetv

import android.os.Handler
import android.os.SystemClock

/**
 * Плавное нарастание громкости канала после переключения.
 *
 * Меняется ОТНОСИТЕЛЬНАЯ громкость ТВ-сессии
 * (android.media.tv.TvView.setStreamVolume), а не системная:
 * регулятор телевизора и громкость других приложений остаются нетронутыми.
 *
 * Если прошивка не поддерживает относительную громкость, шаг возвращает
 * false: переключение остаётся мгновенным.
 *
 * Автор: SnowCat.
 */
internal class ChannelFader(
    private val handler: Handler,
    private val sink: VolumeSink
) {

    /** Куда отдавать уровень 0…1: false — способ недоступен на этом ТВ. */
    interface VolumeSink {
        fun setVolume(volume: Float): Boolean
    }

    // MARK: - Private Properties

    private var enabled = true
    /** Прошивка отказала в относительной громкости: больше не пробуем. */
    private var unsupported = false

    private var inMs = 500L
    private var state = STATE_IDLE
    /** Текущий уровень: к нему возвращает [restore]. */
    private var level = 1f
    private var startedAt = 0L
    private var durationMs = 0L

    /**
     * Полёт игры держит канал в тишине: рампа, возврат уровня и «сделать
     * слышимым» не поднимают звук, пока удержание не снято [release].
     */
    private var held = false

    private val inStep = Runnable { stepIn() }

    // MARK: - Public Interface

    /** Длительность нарастания после переключения. Ноль выключает плавность. */
    fun configure(fadeInMs: Long) {
        inMs = clampDuration(fadeInMs)
        enabled = inMs > 0
        if (!enabled) restore()
    }

    fun isEnabled(): Boolean = enabled && !unsupported

    /** Переключение начато, звук в нуле и ждёт сигнала нового канала. */
    fun isAwaitingIn(): Boolean = state == STATE_AWAITING_IN

    /** Полёт игры держит звук в нуле. */
    fun isHeld(): Boolean = held

    /**
     * Удержать тишину на время полёта игры. Рампа отменяется, любые попытки
     * вернуть уровень до [release] игнорируются.
     */
    fun hold() {
        if (held) {
            return
        }
        held = true
        handler.removeCallbacks(inStep)
        state = STATE_IDLE
        level = 0f
        if (!sink.setVolume(0f)) {
            unsupported = true
        }
    }

    /** Снять удержание и вернуть полный уровень. */
    fun release() {
        held = false
        handler.removeCallbacks(inStep)
        state = STATE_IDLE
        level = 1f
        if (!sink.setVolume(1f)) {
            unsupported = true
        }
    }

    /**
     * Немедленно убрать звук: вызывается перед настройкой канала.
     */
    fun silenceNow() {
        if (!isEnabled() || held) return
        handler.removeCallbacks(inStep)
        state = STATE_AWAITING_IN
        level = 0f
        if (!sink.setVolume(0f)) {
            unsupported = true
            level = 1f
            state = STATE_IDLE
        }
    }

    /**
     * Вернуть полный уровень вне перехода. Нужно после обычной настройки и при
     * старте.
     */
    fun ensureAudible() {
        if (held || state != STATE_IDLE) return
        level = 1f
        if (!sink.setVolume(1f)) {
            unsupported = true
        }
    }

    /** Начать нарастание после появления сигнала. */
    fun fadeIn(): Boolean {
        if (held || state != STATE_AWAITING_IN || !isEnabled()) return false
        handler.removeCallbacks(inStep)
        startedAt = SystemClock.uptimeMillis()
        durationMs = inMs
        state = STATE_FADING_IN
        handler.postDelayed(inStep, STEP_MS)
        return true
    }

    /** Отменить переход и вернуть слышимость. */
    fun restore() {
        if (held) {
            // Полёт ещё идёт: рампу снимаем, но звук не поднимаем.
            handler.removeCallbacks(inStep)
            state = STATE_IDLE
            return
        }
        handler.removeCallbacks(inStep)
        state = STATE_IDLE
        if (level < 1f && !unsupported) {
            sink.setVolume(1f)
        }
        level = 1f
    }

    // MARK: - Private Methods

    private fun stepIn() {
        if (state != STATE_FADING_IN) return
        val t = progress()
        val value = smooth(t)
        if (!sink.setVolume(value)) {
            failOpen()
            return
        }
        level = value
        if (t >= 1f) {
            level = 1f
            state = STATE_IDLE
            return
        }
        handler.postDelayed(inStep, STEP_MS)
    }

    /** Сбой посреди рампы: не оставляем пользователя в тишине. */
    private fun failOpen() {
        unsupported = true
        handler.removeCallbacks(inStep)
        sink.setVolume(1f)
        level = 1f
        state = STATE_IDLE
    }

    private fun progress(): Float {
        if (durationMs <= 0) return 1f
        val t = (SystemClock.uptimeMillis() - startedAt) / durationMs.toFloat()
        return if (t < 0f) 0f else t.coerceAtMost(1f)
    }

    companion object {
        private const val STATE_IDLE = 0
        private const val STATE_AWAITING_IN = 1
        private const val STATE_FADING_IN = 2
        /** Шаг рампы: 20 мс даёт 25 шагов на полсекунды. */
        private const val STEP_MS = 20L
        private const val MAX_FADE_MS = 2000L

        /** Сглаженные края рампы: без щелчка. */
        private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

        private fun clampDuration(value: Long): Long =
            if (value <= 0) 0 else value.coerceAtMost(MAX_FADE_MS)
    }
}
