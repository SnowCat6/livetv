// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.TuneCadence

/**
 * Ритм, с которым тюнеру можно отдавать `TvView.tune()`.
 *
 * Регресс: на опорном ТВ (MTK MT5891, Android 8.0, «globe») сервис эфира
 * обрабатывает настройки одним рабочим. Шаг 700 мс давал ANR, а три наложенные
 * сессии роняли `com.mediatek.tvinput` вовсе — после чего вход не отдавал
 * картинку никогда. Значит команда, пришедшая раньше шага, — не «ещё одна
 * попытка», а риск для всего тюнера, и отсрочка обязана быть правилом, а не
 * удачей прогона.
 *
 * Автор: SnowCat.
 */
class TuneCadenceTest {

    // MARK: - Шаг между командами

    @Test
    fun gapMatchesTheVendorMeasuredFloor() {
        // Замеры проекта AndroidTV (06.11.2026): 700 мс — ANR, 1200–1600 мс —
        // стабильно. Нижняя граница честного диапазона и есть наш шаг.
        assertEquals(1200L, TuneCadence.MIN_GAP_MS)
        assertTrue(TuneCadence.MIN_GAP_MS > 700L)
    }

    @Test
    fun firstTuneOfTheProcessNeverWaits() {
        // Зритель не должен терять лишнюю секунду на старте: до первой команды
        // признака «недавно настраивали» нет.
        assertEquals(0L, TuneCadence.waitMs(0L, 0L))
        assertEquals(0L, TuneCadence.waitMs(0L, 999_999L))
        assertTrue(TuneCadence.isAllowed(0L, 0L))
    }

    @Test
    fun commandInsideTheGapIsDelayedForTheRestOfIt() {
        // Через 200 мс после прежней команды остаётся ждать 1000 мс.
        assertEquals(1000L, TuneCadence.waitMs(1000L, 1200L))
        // За шаг с хвостиком — можно сразу.
        assertEquals(0L, TuneCadence.waitMs(1000L, 2201L))
        // Ровно на границе шага ждать нечего: порог включительно.
        assertEquals(0L, TuneCadence.waitMs(1000L, 2200L))
        assertTrue(TuneCadence.isAllowed(1000L, 2200L))
        assertFalse(TuneCadence.isAllowed(1000L, 2199L))
    }

    @Test
    fun brokenClockDoesNotLockTheTunerAway() {
        // Часы перескочили назад — ждать «вечно» по испорченному счётчику
        // хуже, чем один раз нарушить шаг: тюнер должен остаться управляемым.
        assertEquals(0L, TuneCadence.waitMs(5000L, 1000L))
        assertTrue(TuneCadence.isAllowed(5000L, 1000L))
    }

    @Test
    fun negativeGapIsTreatedAsNoWait() {
        // Инструмент настройки шага не вправе загнать команду в вечное ожидание.
        assertEquals(0L, TuneCadence.waitMs(1000L, 1000L, gapMs = -5L))
        assertEquals(500L, TuneCadence.waitMs(1000L, 1000L, gapMs = 500L))
    }

    // MARK: - Что делать с командами, пришедшими раньше шага

    @Test
    fun onlyTheLatestCommandSurvives() {
        // Прежняя настройка устарела в тот же миг, как нажали следующую:
        // отложить обе — то самое наложение сессий, из-за которого вендор и
        // умирает.
        assertTrue(TuneCadence.keepsLatest(pending = true, newer = true))
        // Без новой команды отсроченная остаётся и уходит по своему часу.
        assertFalse(TuneCadence.keepsLatest(pending = true, newer = false))
        // Без отсроченной снимать нечего.
        assertFalse(TuneCadence.keepsLatest(pending = false, newer = true))
        assertFalse(TuneCadence.keepsLatest(pending = false, newer = false))
    }

    @Test
    fun rapidChannelKeysLeaveASingleTuneBehind() {
        // Пять «вниз» подряд внутри одного шага вендора: у сервиса эфира должен
        // оказаться один запрос, а не пять наложенных — наложение и есть
        // причина, по которой `com.mediatek.tvinput` умирает.
        val presses = listOf(10_000L, 10_100L, 10_200L, 10_300L, 10_400L)
        var lastSentAt = 0L
        var sent = 0
        var superseded = 0
        var pending = false
        for (at in presses) {
            if (TuneCadence.isAllowed(lastSentAt, at)) {
                pending = false
                sent += 1
                lastSentAt = at
                continue
            }
            if (pending && TuneCadence.keepsLatest(pending = true, newer = true)) {
                // Отсроченная команда устарела в тот же миг — её снимают.
                superseded += 1
            }
            pending = true
        }
        assertEquals(1, sent)
        assertEquals(3, superseded)
        // Когда шаг кончился, отложенной команде осталось ждать ровно до его конца.
        assertEquals(TuneCadence.MIN_GAP_MS - 400L, TuneCadence.waitMs(lastSentAt, 10_400L))
    }
}
