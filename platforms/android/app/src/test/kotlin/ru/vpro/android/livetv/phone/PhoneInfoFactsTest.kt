// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.PhoneInfoFacts

/**
 * Правила панели сведений: ширина колонки подписей и состав чипов.
 *
 * Оба утверждения держат дефекты, которые владелец увидел на экране:
 * подписи параметров ломались на две строки, а рядом стояли два одинаковых
 * чипа «ТВ» — служба и источник.
 *
 * Автор: SnowCat.
 */
class PhoneInfoFactsTest {

    // MARK: - Колонка подписей

    @Test
    fun labelColumnTakesWidestLabelPlusGap() {
        // Самая широкая подпись — «ОБНОВЛЕНО» 168 px; колонка обязана дать
        // ей просвет, иначе соседняя подпись прилипает к значению.
        assertEquals(
            180,
            PhoneInfoFacts.labelColumnWidth(intArrayOf(72, 168, 96), 72, 200, 12)
        )
    }

    @Test
    fun labelColumnStaysWithinLimits() {
        // Короткие подписи не ужимают колонку ниже минимума, а подпись шире
        // потолка не отбирает у значения всю строку.
        assertEquals(
            72,
            PhoneInfoFacts.labelColumnWidth(intArrayOf(10, 20), 72, 132, 12)
        )
        assertEquals(
            132,
            PhoneInfoFacts.labelColumnWidth(intArrayOf(400), 72, 132, 12)
        )
        // Пустой набор не оставляет колонку нулевой: минимум остаётся.
        assertEquals(
            72,
            PhoneInfoFacts.labelColumnWidth(intArrayOf(), 72, 132, 12)
        )
    }

    // MARK: - Чипы

    @Test
    fun duplicateChipIsDropped() {
        // Служба «ТВ» и источник «ТВ» — одно и то же слово: второй чип лишний.
        assertEquals(listOf("ТВ"), PhoneInfoFacts.chips("ТВ", "ТВ"))
        assertEquals(listOf("ТВ", "IPTV-ORG"), PhoneInfoFacts.chips("ТВ", "IPTV-ORG"))
        assertEquals(listOf("ТЕЛЕВИДЕНИЕ"), PhoneInfoFacts.chips("ТЕЛЕВИДЕНИЕ", ""))
    }
}
