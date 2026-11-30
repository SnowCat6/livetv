// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.TuneSurface

/**
 * Готовность аппаратного слоя перед тем, как тюнеру уйдёт `TvView.tune()`.
 *
 * Регресс: на опорном ТВ (MTK MT5891, Android 8.0, «globe») `TvView` — это
 * `SurfaceView`, и настройка, опередившая слой, доходит у вендора только до
 * `reSelectSurface (currentSurface == null)`, а следом идёт
 * `notifyVideoUnavailable … invalid uri!`. Картина при этом не появляется,
 * сторож зависшей настройки зовёт `LiveTv.reopen()`, а свежий `TvView` слой
 * ещё не создал — кольцо «зависание → пересоздание → настройка без поверхности
 * → зависание» воспроизводится само собой. Лечится оно тем, что команда ждёт
 * слой, а не наоборот.
 *
 * Ждать вечно тоже нельзя: слой не приходит, когда видеослой спрятан, а на
 * медленных прошивках собирается дольше обычного, — поэтому ожидание ограничено
 * сверху и по истечении потолка команда уходит всё равно.
 *
 * Автор: SnowCat.
 */
class TuneSurfaceTest {

    // MARK: - Потолок ожидания

    @Test
    fun graceCoversTheVendorSurfaceDelayWithRoomToSpare() {
        // Замер на этом же ТВ: между отказом вендора и `onSurfaceChanged`
        // проходит 3–5 мс, то есть честное ожидание — один кадр, а не секунды.
        // Потолок обязан быть заметно больше кадра и всё же таким, чтобы
        // зритель не начал ждать картинку дольше, чем ждал её до правки.
        assertEquals(500L, TuneSurface.GRACE_MS)
        assertTrue(TuneSurface.GRACE_MS > 17L)
        assertTrue(TuneSurface.GRACE_MS <= 1000L)
    }

    @Test
    fun waitingIsCountedFromTheStartOfThisCommand() {
        // Свежая команда ждёт ровно потолок.
        assertEquals(500L, TuneSurface.remainMs(0L))
        // Спустя 400 мс ждать осталось 100.
        assertEquals(100L, TuneSurface.remainMs(400L))
        // На границе потолка ожидание кончается: команда уходит.
        assertEquals(0L, TuneSurface.remainMs(500L))
        // И после него — тоже ноль, а не отрицательное «уже давно пора».
        assertEquals(0L, TuneSurface.remainMs(1200L))
    }

    @Test
    fun expiredGraceNeverLosesTheTune() {
        // Слой так и не пришёл (прошивка пересобирает его вечно) — настройка
        // обязана уйти всё равно: потерянный канал хуже нарушенного ожидания.
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 500L))
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 30_000L))
    }

    @Test
    fun brokenClockDoesNotWaitForever() {
        // Часы перескочили назад: отрицательный отсчёт — это «ещё не ждала»,
        // а не «ждала целую вечность», и команде остаётся полный потолок.
        assertEquals(500L, TuneSurface.remainMs(-1L))
        assertEquals(500L, TuneSurface.remainMs(-999_999L))
        assertTrue(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = -1L))
    }

    @Test
    fun aCeilingOfNothingIsNotACeiling() {
        // Инструмент настройки не вправе загонять команду в вечное ожидание:
        // потолок <= 0 означает «не ждём вовсе».
        assertEquals(0L, TuneSurface.remainMs(0L, graceMs = 0L))
        assertEquals(0L, TuneSurface.remainMs(0L, graceMs = -5L))
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 0L, graceMs = 0L))
        // Положительный потолок работает как обычно.
        assertEquals(120L, TuneSurface.remainMs(30L, graceMs = 150L))
    }

    // MARK: - Когда ждать нечего

    @Test
    fun aliveSurfaceSendsTheCommandAtOnce() {
        // Слой жив — ждать нечего ни на каком отсчёте, даже свежей команде.
        assertFalse(TuneSurface.shouldWait(hasSurface = true, videoHidden = false, waitedMs = 0L))
        assertFalse(TuneSurface.shouldWait(hasSurface = true, videoHidden = false, waitedMs = 400L))
        // Живой слой важнее решения прятать видеослой: команда уходит сразу.
        assertFalse(TuneSurface.shouldWait(hasSurface = true, videoHidden = true, waitedMs = 0L))
    }

    @Test
    fun hiddenVideoLayerNeverWaitsForASurfaceThatWillNotCome() {
        // Полёт игры и панель «О программе» прячут видеослой сознательно, а
        // `SurfaceView` в `GONE` поверхность не создаёт вовсе. Ждать её
        // означало бы гарантированные полсекунды на каждую настройку.
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = true, waitedMs = 0L))
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = true, waitedMs = 100L))
    }

    @Test
    fun aMissingSurfaceHoldsTheCommandOnlyInsideTheGrace() {
        // Ровно тот случай, из-за которого вендор отказывал каналу: слой ещё
        // не создан, команда свежая — её надо отложить.
        assertTrue(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 0L))
        assertTrue(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 499L))
        assertFalse(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 500L))
    }

    // MARK: - Кольцо «пересоздание → настройка без слоя»

    @Test
    fun retuneAfterReopenWaitsTheFrameTheVendorNeeds() {
        // Срез журнала ТВ: `onTune` → `reSelectSurface (currentSurface == null)`
        // → `onSurfaceChanged` через 3–5 мс → отказ по каналу. Тот же прогон по
        // правилам: в миг команды слоя нет — команда откладывается; как только
        // слой ожил, она уходит и ждать ей больше нечего.
        assertTrue(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 0L))
        assertFalse(TuneSurface.shouldWait(hasSurface = true, videoHidden = false, waitedMs = 5L))
        // Запас по времени остаётся неизрасходованным: решение о команде
        // принимается по живому слою, а не по истечению ожидания.
        assertEquals(495L, TuneSurface.remainMs(5L))
    }

    @Test
    fun aLaterPressDoesNotPayForTheEarlierWait() {
        // Первая настройка ждала слой 400 мс и не дождалась; следом зритель
        // нажал другую клавишу — её отсчёт обязан начаться с нуля, иначе
        // второй канал ушёл бы вендору через 100 мс чужого ожидания.
        assertEquals(100L, TuneSurface.remainMs(400L))
        assertEquals(500L, TuneSurface.remainMs(0L))
        assertTrue(TuneSurface.shouldWait(hasSurface = false, videoHidden = false, waitedMs = 0L))
    }

    @Test
    fun aSlowSurfaceStillEndsInTheCommandReachingTheTuner() {
        // Прошивка, где слой собирается дольше потолка: настройка не исчезает,
        // а уходит по истечении ожидания — один раз, без наложения запросов.
        var waited = 0L
        var issued = false
        var attempts = 0
        while (!issued) {
            val hold = TuneSurface.remainMs(waited)
            if (hold == 0L) {
                issued = true
            } else {
                waited += hold
                attempts += 1
            }
        }
        assertTrue(issued)
        assertEquals(TuneSurface.GRACE_MS, waited)
        // Потолок — одна отсрочка, а не бесконечная череда коротких: команда
        // ждёт слой одним слотом, и наложенных запросов у вендора не появляется.
        assertEquals(1, attempts)
    }
}
