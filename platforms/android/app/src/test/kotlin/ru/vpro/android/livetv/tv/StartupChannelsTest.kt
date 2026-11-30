// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.StartupChannels

/**
 * Правила запуска, из-за которых на исправном телевизоре показывалось
 * «Нет каналов тюнера».
 *
 * Первый случай: кэш на диске остался от неудачного чтения (в нём только чужие
 * строки провайдера), и экран объявлял причину ещё до ответа провайдера.
 * Второй: провайдер ответил раньше, чем вход тюнера перечислился, и такой
 * ответ принимался за окончательный.
 *
 * Автор: SnowCat.
 */
class StartupChannelsTest {

    // MARK: - Повтор чтения

    @Test
    fun retryIsScheduledWhenTunerExistsButProviderReturnedNothing() {
        // Гонка холодного старта: вход есть, каналов нет, повтора ещё не было.
        assertTrue(StartupChannels.needsRetry(0, true, false))
        // Наличие входа ещё не выяснено — тоже повод перечитать, а не объявлять.
        assertTrue(StartupChannels.needsRetry(0, null, false))
    }

    @Test
    fun retryIsSkippedWhenNothingToRetry() {
        // Провайдер дал каналы: повтор не нужен.
        assertFalse(StartupChannels.needsRetry(24, true, false))
        // В устройстве нет входа тюнера: ожидание не поможет.
        assertFalse(StartupChannels.needsRetry(0, false, false))
        // Повтор уже был: второй раз при пустом ответе смысла не имеет.
        assertFalse(StartupChannels.needsRetry(0, true, true))
    }

    // MARK: - Право объявить причину

    @Test
    fun emptySnapshotNeverDeclaresProblem() {
        // Главный регресс: снимок с диска без тюнерных каналов — не приговор.
        assertFalse(StartupChannels.emptyIsFinal(0, false))
    }

    @Test
    fun providerAnswerMayDeclareProblem() {
        assertTrue(StartupChannels.emptyIsFinal(0, true))
        // Каналы есть — объявлять нечего.
        assertFalse(StartupChannels.emptyIsFinal(24, true))
        assertFalse(StartupChannels.emptyIsFinal(24, false))
    }
}
