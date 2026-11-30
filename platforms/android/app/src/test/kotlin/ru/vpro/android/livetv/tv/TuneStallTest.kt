// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.TuneStall

/**
 * Правила восстановления, когда команда настройки принята, а видеосигнала нет.
 *
 * Регресс: на опорном ТВ вендорская сессия эфира застревает в состоянии «ТВ уже
 * играет», повторный `tune` она игнорирует, и приложение показывало «Настройка
 * сигнала» бесконечно (в журнале 262 с) при 85 % процессора на анимации экрана.
 * Отсюда два требования: пересоздавать сессию, а не повторять команду, и не
 * крутить индикатор на полной частоте, пока сигнала нет.
 *
 * Автор: SnowCat.
 */
class TuneStallTest {

    // MARK: - Расписание проверок

    @Test
    fun firstCheckWaitsForNormalTune() {
        // Обычная настройка на опорном ТВ отдаёт кадр за 0,3–2,5 с: проверка
        // раньше неё дёргала бы тюнер вхолостую.
        assertTrue(TuneStall.FIRST_WATCH_MS >= 2500L)
        assertTrue(TuneStall.watchDelayMs(0) >= 2500L)
    }

    @Test
    fun checksGrowAndThenStayCalm() {
        assertTrue(TuneStall.watchDelayMs(1) >= TuneStall.watchDelayMs(0))
        assertTrue(TuneStall.watchDelayMs(2) >= TuneStall.watchDelayMs(1))
        // После быстрых попыток шаг спокойный, но повторы не прекращаются.
        assertEquals(TuneStall.CALM_RETRY_MS, TuneStall.watchDelayMs(3))
        assertEquals(TuneStall.CALM_RETRY_MS, TuneStall.watchDelayMs(30))
        // Отрицательный номер не обнуляет паузу и не зацикливает попытки.
        assertEquals(TuneStall.watchDelayMs(0), TuneStall.watchDelayMs(-5))
    }

    @Test
    fun retryIsNeverAbandonedWhileTheScreenIsLive() {
        // Долгая пауза не должна превращаться в «сдались»: на этом ТВ сессия
        // восстанавливалась и через десятки секунд.
        assertTrue(TuneStall.CALM_RETRY_MS <= 60000L)
    }

    @Test
    fun visibleAttemptStaysWithinTheLabelRange() {
        // Строка состояния считает «повтор 1/3»: больше трёх номер не нужен.
        assertEquals(1, TuneStall.visibleAttempt(0))
        assertEquals(1, TuneStall.visibleAttempt(1))
        assertEquals(3, TuneStall.visibleAttempt(3))
        assertEquals(TuneStall.VISIBLE_ATTEMPTS, TuneStall.visibleAttempt(17))
    }

    // MARK: - Когда пересоздавать сессию

    @Test
    fun stuckVideoChannelIsRecovered() {
        // Главный случай отказа: канал, вход и URI есть, ни картинки, ни звука.
        assertTrue(
            TuneStall.shouldRecover(
                attempts = 0, suspended = false, shootStand = false, audioChannel = false,
                hasChannel = true, hasInput = true, hasChannelUri = true, mediaReady = false
            )
        )
        // Бюджет не ограничен: зритель не должен остаться у чёрного экрана.
        assertTrue(
            TuneStall.shouldRecover(
                attempts = 40, suspended = false, shootStand = false, audioChannel = false,
                hasChannel = true, hasInput = true, hasChannelUri = true, mediaReady = false
            )
        )
    }

    @Test
    fun readyMediaIsNotDisturbed() {
        // Картинка или звук уже есть — отказ был разовым, пересоздание отнимет кадр.
        assertFalse(
            TuneStall.shouldRecover(
                0, false, false, false, true, true, true, mediaReady = true
            )
        )
    }

    @Test
    fun tracksOfThePreviousChannelAreNotProofOfTheNewOne() {
        // Регресс сторожа: картинка пропала, а аудиодорожки прежнего канала ещё
        // лежат в сессии — прежний вывод «есть любой звук, значит настройка
        // удалась» заставлял сторож разжать руки ровно в том отказе, ради
        // которого он и поставлен.
        assertFalse(
            TuneStall.mediaReady(
                audioChannel = false, hasAudioTrack = true, hasVideoTrack = false,
                videoAnnounced = false
            )
        )
        // Видеодорожка нового канала — уже доказательство.
        assertTrue(
            TuneStall.mediaReady(
                audioChannel = false, hasAudioTrack = false, hasVideoTrack = true,
                videoAnnounced = false
            )
        )
        // И объявленное видео считается: вендор может послать onVideoAvailable
        // раньше, чем описание потока успеет лечь в сессию.
        assertTrue(
            TuneStall.mediaReady(
                audioChannel = false, hasAudioTrack = false, hasVideoTrack = false,
                videoAnnounced = true
            )
        )
        // Радио судится по звуку: картинки у него нет по природе канала, и
        // требовать её — значит вечно пересобирать живое радио.
        assertTrue(
            TuneStall.mediaReady(
                audioChannel = true, hasAudioTrack = true, hasVideoTrack = false,
                videoAnnounced = false
            )
        )
        assertFalse(
            TuneStall.mediaReady(
                audioChannel = true, hasAudioTrack = false, hasVideoTrack = true,
                videoAnnounced = true
            )
        )
    }

    @Test
    fun staleAudioTracksDoNotCancelTheRecovery() {
        // То же правило со стороны решения: видеоканал без картинки, но со
        // «звучащими» дорожками прежнего канала обязан быть восстановлен.
        val media = TuneStall.mediaReady(
            audioChannel = false, hasAudioTrack = true, hasVideoTrack = false,
            videoAnnounced = false
        )
        assertTrue(
            TuneStall.shouldRecover(
                attempts = 0, suspended = false, shootStand = false, audioChannel = false,
                hasChannel = true, hasInput = true, hasChannelUri = true, mediaReady = media
            )
        )
    }

    @Test
    fun honestFailureReasonsAreNotRecreated() {
        // Слабый сигнал, «только звук» и буферизация — честные состояния канала:
        // пересоздание их не исправит, а тюнер займётся бесконечными
        // перестройками вместо ожидания.
        assertFalse(
            TuneStall.shouldRecover(
                0, false, false, false, true, true, true,
                mediaReady = false, unknownReason = false
            )
        )
        // «Причина неизвестна» — тот самый зависший вендор; его восстанавливаем.
        assertTrue(
            TuneStall.shouldRecover(
                0, false, false, false, true, true, true,
                mediaReady = false, unknownReason = true
            )
        )
    }

    @Test
    fun recoveryIsRefusedWhenThereIsNothingToTune() {
        // Экран в фоне: там своя ветка возврата.
        assertFalse(TuneStall.shouldRecover(0, true, false, false, true, true, true, false))
        // Стенд съёмки: настоящего тюнера нет.
        assertFalse(TuneStall.shouldRecover(0, false, true, false, true, true, true, false))
        // Аудиоканал: видеосигнала у него не будет вовсе.
        assertFalse(TuneStall.shouldRecover(0, false, false, true, true, true, true, false))
        // Нет канала, входа или URI — настраивать нечего.
        assertFalse(TuneStall.shouldRecover(0, false, false, false, false, true, true, false))
        assertFalse(TuneStall.shouldRecover(0, false, false, false, true, false, true, false))
        assertFalse(TuneStall.shouldRecover(0, false, false, false, true, true, false, false))
    }

    // MARK: - Частота кадров экрана ожидания

    @Test
    fun indicatorRunsAtFullSpeedWhileTuningLooksNormal() {
        assertEquals(1, TuneStall.frameStride(0L))
        assertEquals(1, TuneStall.frameStride(TuneStall.CALM_AFTER_MS - 1))
    }

    @Test
    fun longWaitGivesTheTunerTheProcessor() {
        // После 15 с ожидания индикатор пропускает кадры, после минуты — почти
        // статичен: 85 % процессора на простаивающем экране недопустимы.
        assertTrue(TuneStall.frameStride(TuneStall.CALM_AFTER_MS) > 1)
        assertTrue(TuneStall.frameStride(TuneStall.STILL_AFTER_MS) > TuneStall.frameStride(TuneStall.CALM_AFTER_MS))
        // Но движение не прекращается совсем: экран не выглядит зависшим.
        assertTrue(TuneStall.frameStride(Long.MAX_VALUE / 2) < 1000)
    }
}
