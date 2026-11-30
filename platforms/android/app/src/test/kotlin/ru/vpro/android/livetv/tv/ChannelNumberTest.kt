// ChannelNumberTest.kt — проверка правил сравнения номера телеканала.
// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.ChannelNumber

/**
 * Номер канала набирают «05», а провайдер мог записать его как «5».
 *
 * Прежний поиск набранного номера был посимвольным (`typed == channel.number`),
 * поэтому набор «05» на канале с номером «5» выдавал «Канал не найден» — то же
 * строгое сравнение стояло и в ссылке `number:` у связки. Правило вынесено в
 * [ChannelNumber] и проверяется здесь до прогона на железе.
 *
 * Автор: SnowCat.
 */
class ChannelNumberTest {

    // MARK: - Ведущие нули

    @Test
    fun leadingZerosNameTheSameChannel() {
        // Главный регресс: зритель набирает «05», провайдер зовёт канал «5».
        assertTrue(ChannelNumber.matches("05", "5"))
        assertTrue(ChannelNumber.matches("5", "05"))
        assertTrue(ChannelNumber.matches("005", "5"))
        assertTrue(ChannelNumber.matches("01", "01"))
    }

    @Test
    fun differentNumbersNeverMatch() {
        assertFalse(ChannelNumber.matches("05", "50"))
        assertFalse(ChannelNumber.matches("5", "6"))
        assertFalse(ChannelNumber.matches("15", "5"))
    }

    @Test
    fun emptyValueMatchesNothing() {
        // Пустой номер — не канал: значение «0» не должно находиться пустой строкой.
        assertFalse(ChannelNumber.matches("", ""))
        assertFalse(ChannelNumber.matches("0", ""))
        assertFalse(ChannelNumber.matches("", "5"))
        assertFalse(ChannelNumber.matches(null, "5"))
        assertFalse(ChannelNumber.matches("5", null))
    }

    // MARK: - Нечисловые номера

    @Test
    fun nonNumericNumberIsStillComparedAsString() {
        // Вещательные списки встречаются и с буквами: число из них выдумывать
        // нельзя, они остаются строкой.
        assertTrue(ChannelNumber.matches("1A", "1A"))
        assertFalse(ChannelNumber.matches("1A", "1 B"))
        // Регистр не меняет номер: то же правило, что у сортировки списка,
        // иначе строка стоит рядом с собой, но по набору не находится.
        assertTrue(ChannelNumber.matches("1a", "1A"))
        // Нечисловое значение не совпадает с числом, похожим на него по digits.
        assertFalse(ChannelNumber.matches("05x", "5"))
    }

    @Test
    fun surroundingSpacesAreIgnored() {
        assertTrue(ChannelNumber.matches(" 05 ", "5"))
    }

    // MARK: - Порядок списка

    @Test
    fun numericNumbersSortByValue() {
        // «5» и «05» — один и тот же порядок: иначе список телеканалов
        // переставлял бы дубли.
        assertEquals(0, ChannelNumber.compare("05", "5"))
        assertEquals(-1, ChannelNumber.compare("9", "10"))
        assertEquals(1, ChannelNumber.compare("10", "9"))
    }

    @Test
    fun nonNumericNumbersFallBackToAlphabet() {
        assertEquals(0, ChannelNumber.compare("rtl", "RTL"))
        assertTrue(ChannelNumber.compare("1A", "1B") < 0)
        // Смешанный случай (число против буквы) остаётся сравнением строк.
        assertTrue(ChannelNumber.compare("5", "A") < 0)
    }
}
