// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.TunerRecovery

/**
 * Правила восстановления сессии тюнера после отказа входного сервиса.
 *
 * Регресс, ради которого написаны проверки: на опорном ТВ сервис эфира MTK
 * после аварии поднимается несколько секунд, а приложение тратило три быстрых
 * повтора за 1,2 с, объявляло отказ навсегда и держало экран причины до
 * перезапуска. Расписание повторов обязано покрывать окно перезапуска сервиса,
 * а сторож здоровья — не дёргать тюнер на одном случайном чтении.
 *
 * Автор: SnowCat.
 */
class TunerRecoveryTest {

    // MARK: - Расписание повторов

    @Test
    fun retryScheduleCoversServiceRestartWindow() {
        // Бюджет повторов шире трёх: сервис эфира поднимается не мгновенно.
        assertTrue(TunerRecovery.maxAttempts >= 4)
        // Сумма задержек — не меньше 15 с, иначе окно перезапуска не покрыто.
        var total = 0L
        for (attempt in 1..TunerRecovery.maxAttempts) total += TunerRecovery.delayMs(attempt)
        assertTrue("суммарное ожидание $total мс мало", total >= 15000L)
    }

    @Test
    fun delaysGrowAndStayBounded() {
        var previous = 0L
        for (attempt in 1..TunerRecovery.maxAttempts) {
            val delay = TunerRecovery.delayMs(attempt)
            assertTrue("пауза $attempt не растёт: $delay", delay >= previous)
            previous = delay
        }
        // Первый повтор быстрый: чаще всего отказ разовый.
        assertTrue(TunerRecovery.delayMs(1) <= 2000L)
        // Значения вне диапазона не обнуляют паузу и не зацикливают повторы.
        assertEquals(TunerRecovery.delayMs(TunerRecovery.maxAttempts), TunerRecovery.delayMs(TunerRecovery.maxAttempts + 5))
        assertEquals(TunerRecovery.delayMs(1), TunerRecovery.delayMs(0))
        assertEquals(TunerRecovery.delayMs(1), TunerRecovery.delayMs(-3))
    }

    @Test
    fun attemptBudgetIsExhaustedExactlyAtLimit() {
        assertFalse(TunerRecovery.exhausted(TunerRecovery.maxAttempts - 1))
        assertTrue(TunerRecovery.exhausted(TunerRecovery.maxAttempts))
        assertTrue(TunerRecovery.exhausted(TunerRecovery.maxAttempts + 1))
        assertEquals(1, TunerRecovery.nextAttempts(0))
    }

    @Test
    fun retryIsRefusedWhenThereIsNothingToRepair() {
        // Экран в фоне: там своя ветка возврата, повторы отсюда не нужны.
        assertFalse(TunerRecovery.shouldRetry(0, true, false, true, true))
        // Сессия уже жива: отказ был разовым.
        assertFalse(TunerRecovery.shouldRetry(0, false, true, true, true))
        // Неизвестно, что настраивать.
        assertFalse(TunerRecovery.shouldRetry(0, false, false, false, true))
        assertFalse(TunerRecovery.shouldRetry(0, false, false, true, false))
        // Бюджет исчерпан.
        assertFalse(TunerRecovery.shouldRetry(TunerRecovery.maxAttempts, false, false, true, true))
    }

    @Test
    fun retryIsAllowedForABrokenSession() {
        assertTrue(TunerRecovery.shouldRetry(0, false, false, true, true))
        assertTrue(TunerRecovery.shouldRetry(TunerRecovery.maxAttempts - 1, false, false, true, true))
    }

    // MARK: - Здоровье входа

    @Test
    fun singleDisconnectedReadingDoesNotCount() {
        // Одно чтение «отключён» — обычное дело во время настройки.
        assertEquals(1, TunerRecovery.nextStrikes(2, 0))
        assertFalse(TunerRecovery.needsRepair(1))
        // Второе подряд — пора пересоздавать сессию.
        assertEquals(2, TunerRecovery.nextStrikes(2, 1))
        assertTrue(TunerRecovery.needsRepair(2))
    }

    @Test
    fun healthyReadingClearsStrikes() {
        // Подключён (0) и ждущий режим (1) считаются живым входом.
        assertEquals(0, TunerRecovery.nextStrikes(0, 1))
        assertEquals(0, TunerRecovery.nextStrikes(1, 1))
        assertFalse(TunerRecovery.isInputBroken(0))
        assertFalse(TunerRecovery.isInputBroken(1))
        assertTrue(TunerRecovery.isInputBroken(2))
    }

    @Test
    fun healthCheckDoesNotHammerTheTuner() {
        // Сторож не должен опрашивать вход чаще, чем раз в 10 с.
        assertTrue(TunerRecovery.HEALTH_CHECK_MS >= 10000L)
    }
}
