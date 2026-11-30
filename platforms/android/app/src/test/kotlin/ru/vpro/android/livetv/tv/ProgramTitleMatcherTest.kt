// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.FavouriteTitle
import ru.vpro.android.livetv.ProgramTitleMatcher

/**
 * Сверка названий передач для избранного: нормализация, значимые слова,
 * устойчивый ключ и правила совпадения. Это тот код, по которому телевизор
 * решает, что «началась избранная передача»: ошибка здесь показывает плашку не
 * той передачи или молчит на верном названии, поэтому правила закреплены
 * тестами, а не только живым прогоном.
 *
 * Автор: SnowCat.
 */
class ProgramTitleMatcherTest {

    // MARK: - Нормализация

    @Test
    fun emptyTitlesNormalizeToEmpty() {
        assertEquals("", ProgramTitleMatcher.normalizeProgramTitle(null))
        assertEquals("", ProgramTitleMatcher.normalizeProgramTitle(""))
        assertEquals("", ProgramTitleMatcher.normalizeProgramTitle("   "))
    }

    @Test
    fun casePunctuationAndBracketsAreDropped() {
        assertEquals(
            "пусть говорят",
            ProgramTitleMatcher.normalizeProgramTitle("  Пусть говорят!  (прямой эфир) ")
        )
        assertEquals(
            "вести в субботу",
            ProgramTitleMatcher.normalizeProgramTitle("Вести в субботу [HD]")
        )
    }

    @Test
    fun yoBecomesYe() {
        assertEquals("ежик в тумане", ProgramTitleMatcher.normalizeProgramTitle("Ёжик в тумане"))
    }

    @Test
    fun digitsSurvivePunctuation() {
        assertEquals("новости 24", ProgramTitleMatcher.normalizeProgramTitle("Новости-24"))
    }

    // MARK: - Значимые слова

    @Test
    fun shortStopAndNoiseWordsAreDropped() {
        val tokens = ProgramTitleMatcher.programTokens("Сегодня вечером: новая серия Поле чудес")
        assertFalse("служебные слова не должны попасть: $tokens", "серия" in tokens)
        assertFalse("служебные слова не должны попасть: $tokens", "новая" in tokens)
        assertFalse("короткое слово не должно попасть: $tokens", "и" in tokens)
        assertTrue("значимое слово потеряно: $tokens", "вечером" in tokens)
        assertTrue("значимое слово потеряно: $tokens", "чудес" in tokens)
    }

    @Test
    fun tokensHaveNoDuplicatesAndIndicesDrop() {
        val tokens = ProgramTitleMatcher.programTokensNormalized("новости новости 2026 выпуск")
        assertEquals(listOf("новости"), tokens)
    }

    @Test
    fun emptyNormalizedGivesNoTokens() {
        assertEquals(emptyList<String>(), ProgramTitleMatcher.programTokensNormalized(""))
        assertEquals(emptyList<String>(), ProgramTitleMatcher.programTokensNormalized(null))
    }

    // MARK: - Устойчивый ключ

    @Test
    fun signatureTakesThreeTokensAtMost() {
        // «сегодня» — служебная пометка выпуска, «в» короче трёх знаков:
        // в основу идут первые три значимых слова.
        assertEquals(
            "пусть говорят студии",
            ProgramTitleMatcher.programSignature("Пусть говорят: сегодня в студии")
        )
    }

    @Test
    fun signatureFallsBackToWholeNormalizedTitle() {
        assertEquals("и в на", ProgramTitleMatcher.programSignature("И в на"))
    }

    // MARK: - Правила совпадения

    /** Избранная передача так, как её готовит интерфейс: нормализация внутри. */
    private fun favourite(title: String): FavouriteTitle = FavouriteTitle(title)

    @Test
    fun sameTitleMatches() {
        assertTrue(
            ProgramTitleMatcher.matchesFavourite(
                "Пусть говорят", listOf(favourite("Пусть говорят"))
            )
        )
    }

    @Test
    fun emptyFavouritesOrTitleNeverMatch() {
        assertFalse(ProgramTitleMatcher.matchesFavourite("Пусть говорят", emptyList()))
        assertFalse(ProgramTitleMatcher.matchesFavourite(null, listOf(favourite("Пусть говорят"))))
    }

    @Test
    fun prefixOfFavouriteMatches() {
        // «Вести» против «Вести недели»: избранное — более длинное название.
        assertTrue(
            ProgramTitleMatcher.matchesFavourite("Вести", listOf(favourite("Вести недели")))
        )
    }

    @Test
    fun singleTokenFavouriteMatchesByInclusion() {
        assertTrue(
            ProgramTitleMatcher.matchesFavourite("Вести недели", listOf(favourite("Вести")))
        )
    }

    @Test
    fun unrelatedTitlesDoNotMatch() {
        assertFalse(
            ProgramTitleMatcher.matchesFavourite(
                "Поле чудес", listOf(favourite("Вести недели"))
            )
        )
    }

    @Test
    fun differentProgrammeWithOneCommonTokenDoesNotMatch() {
        // Один общий значимый токен — не повод показать плашку не той передачи.
        assertFalse(
            ProgramTitleMatcher.matchesFavourite(
                "Новости недели", listOf(favourite("Вести недели"))
            )
        )
    }

    @Test
    fun normalizedSuffixRuleMatchesWholeTitleEquality() {
        // Пустые списки слов: правило вырождается в сравнение нормализованных
        // названий — так сверяются названия, от которых не осталось слов.
        assertTrue(
            ProgramTitleMatcher.programTitleMatchesNormalized("и в на", emptyList(), "и в на", emptyList())
        )
        assertFalse(
            ProgramTitleMatcher.programTitleMatchesNormalized("и в на", emptyList(), "и в от", emptyList())
        )
    }
}
