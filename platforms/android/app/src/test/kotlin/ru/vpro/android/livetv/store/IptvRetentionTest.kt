// Автор: SnowCat.
package ru.vpro.android.livetv.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.IptvChannel
import ru.vpro.android.livetv.IptvRetention
import ru.vpro.android.livetv.TvApi

/**
 * Что остаётся на экране, когда проход синхронизации дополнения не удался.
 *
 * Проверяется обещание «отказ источника не стирает показанное»: пропавшая на
 * минуту сеть не должна выносить из открытого диалога программы передач и
 * сведения о канале на весь час до повтора. Второе обещание — обратное:
 * свежие данные обязаны заменять прежние, иначе дополнение однажды застыло бы
 * на первом удачном проходе.
 *
 * Автор: SnowCat.
 */
class IptvRetentionTest {

    // MARK: - Отказ прохода

    @Test
    fun failureKeepsWhatIsAlreadyShown() {
        val previousPairs = mapOf(1L to channel("one"), 2L to channel("two"))
        val previousPrograms = mapOf(1L to listOf(program(1L, 1000L)), 2L to listOf(program(2L, 1000L)))
        val outcome = IptvRetention.resolve(
            previousPairs, previousPrograms, emptyMap(), emptyMap(), "нет сети"
        )
        // Ни один канал и ни одна передача не пропали из-за отказа.
        assertEquals(2, outcome.pairs.size)
        assertEquals(2, outcome.programs.size)
        assertTrue(outcome.keptPrevious)
        // Свежих передач не было — снимок на диске переписывать незачем.
        assertFalse(outcome.freshPrograms)
    }

    @Test
    fun silentPassWithoutProgramsKeepsPrevious() {
        // Сопоставление прошло, а программа не пришла вовсе: сеть жива, сервер
        // молчит. Это самый частый вид отказа — и он тоже не должен стирать.
        val previousPairs = mapOf(1L to channel("one"))
        val previousPrograms = mapOf(1L to listOf(program(1L, 1000L)))
        val outcome = IptvRetention.resolve(
            previousPairs, previousPrograms, mapOf(1L to channel("one")), emptyMap(), ""
        )
        assertEquals(1, outcome.pairs.size)
        assertEquals(1, outcome.programs.size)
        assertEquals(1000L, outcome.programs[1L]!![0].startMs)
        assertTrue(outcome.keptPrevious)
        assertFalse(outcome.freshPrograms)
    }

    @Test
    fun firstFailurePublishesNothing() {
        // Первый проход и тот не удался: публиковать нечего, но и падать нельзя.
        val outcome = IptvRetention.resolve(
            emptyMap(), emptyMap(), emptyMap(), emptyMap(), "каталог каналов пуст"
        )
        assertTrue(outcome.pairs.isEmpty())
        assertTrue(outcome.programs.isEmpty())
        assertFalse(outcome.keptPrevious)
        assertFalse(outcome.freshPrograms)
    }

    @Test
    fun catalogueErrorKeepsPreviousPairs() {
        // Отказ не доказывает, что каталог перестал сопоставляться: прежние
        // пары остаются, даже если проход успел насчитать новые.
        val previousPairs = mapOf(1L to channel("one"))
        val outcome = IptvRetention.resolve(
            previousPairs, emptyMap(), mapOf(3L to channel("three")), emptyMap(), "перечень недоступен"
        )
        assertEquals(setOf(1L), outcome.pairs.keys)
        assertTrue(outcome.keptPrevious)
    }

    // MARK: - Удачный проход

    @Test
    fun freshProgramsReplacePrevious() {
        val previousPairs = mapOf(1L to channel("one"))
        val previousPrograms = mapOf(1L to listOf(program(1L, 1000L, "старая")))
        val fresh = listOf(program(1L, 5000L, "новая"))
        val outcome = IptvRetention.resolve(
            previousPairs, previousPrograms, mapOf(1L to channel("one")), mapOf(1L to fresh), ""
        )
        assertEquals("новая", outcome.programs[1L]!![0].title)
        assertFalse(outcome.keptPrevious)
        assertTrue(outcome.freshPrograms)
    }

    @Test
    fun firstSuccessWithoutPreviousWorks() {
        val fresh = listOf(program(7L, 1000L))
        val outcome = IptvRetention.resolve(
            emptyMap(), emptyMap(), mapOf(7L to channel("seven")), mapOf(7L to fresh), ""
        )
        assertEquals(1, outcome.pairs.size)
        assertEquals(1, outcome.programs.size)
        assertFalse(outcome.keptPrevious)
        assertTrue(outcome.freshPrograms)
    }

    @Test
    fun partialPassMixesFreshAndPrevious() {
        // Часть каналов ответила, часть нет: у ответивших свежая программа,
        // у остальных прежняя, а не пустота.
        val previousPairs = mapOf(1L to channel("one"), 2L to channel("two"))
        val previousPrograms = mapOf(
            1L to listOf(program(1L, 1000L, "старая")),
            2L to listOf(program(2L, 2000L, "вторая"))
        )
        val fresh = listOf(program(1L, 9000L, "свежая"))
        val outcome = IptvRetention.resolve(
            previousPairs, previousPrograms, previousPairs, mapOf(1L to fresh), ""
        )
        assertEquals("свежая", outcome.programs[1L]!![0].title)
        assertEquals("вторая", outcome.programs[2L]!![0].title)
        assertTrue(outcome.keptPrevious)
        assertTrue(outcome.freshPrograms)
    }

    @Test
    fun channelMissingFromTunerLosesItsPrograms() {
        // Канал убрали из списка тюнера: его прежняя программа не публикуется,
        // иначе в диалоге остались бы передачи несуществующего канала.
        val previousPairs = mapOf(1L to channel("one"), 2L to channel("two"))
        val previousPrograms = mapOf(
            1L to listOf(program(1L, 1000L)),
            2L to listOf(program(2L, 2000L))
        )
        val fresh = listOf(program(1L, 3000L))
        val outcome = IptvRetention.resolve(
            previousPairs, previousPrograms, mapOf(1L to channel("one")), mapOf(1L to fresh), ""
        )
        assertEquals(setOf(1L), outcome.pairs.keys)
        assertEquals(setOf(1L), outcome.programs.keys)
        assertFalse(outcome.keptPrevious)
    }

    // MARK: - Служебное

    private fun channel(id: String): IptvChannel =
        IptvChannel(id, id, emptyList(), "", "", "", "", false)

    private fun program(channelId: Long, startMs: Long, title: String = "передача"): TvApi.Program =
        TvApi.Program(startMs, channelId, title, "", startMs, startMs + 1_800_000L, "", "")
}
