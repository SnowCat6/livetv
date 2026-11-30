// Автор: SnowCat.
package ru.vpro.android.livetv.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.JsonText

/**
 * Нормализация текстов, пришедших из JSON.
 *
 * Причина, по которой правилу нужен отдельный тест: `JSONObject.optString` в
 * Android для поля, равного `null`, возвращает слово `null`, а не объявленное
 * значение по умолчанию. В настоящем `org.json`, на котором живут эти тесты,
 * того же поведения нет, поэтому здесь закрепляется само правило — что считается
 * отсутствующим значением и чем оно становится. Списки телефона печатают
 * подписи через это правило, и «null» в второй строке телепередачи — это ровно
 * та утечка, которую тест не должен пропустить.
 *
 * Автор: SnowCat.
 */
class JsonTextTest {

    // MARK: - Отсутствие значения

    @Test
    fun nullWordReadsAsAbsentInAnyCase() {
        assertEquals("", JsonText.value("null"))
        assertEquals("", JsonText.value("NULL"))
        assertEquals("", JsonText.value("  Null  "))
        assertEquals("", JsonText.value(""))
        assertEquals("", JsonText.value("   "))
        assertEquals("", JsonText.value(null))
    }

    @Test
    fun absentValueFallsBackToDeclaredDefault() {
        // «нет значения» и «значение не прислали» — разные вещи: поле окна
        // телевизора читается как «live», а не как пустая строка.
        assertEquals("live", JsonText.value("null", "live"))
        assertEquals("live", JsonText.value("", "live"))
        assertEquals("live", JsonText.value(null, "live"))
        assertEquals("guide", JsonText.value("guide", "live"))
    }

    @Test
    fun blankValueIsAbsentToo() {
        // Пустая строка и один лишь пробел — то же отсутствие: иначе
        // нормализатор выдавал бы пустое поле как настоящие данные.
        assertTrue(JsonText.isNull(""))
        assertTrue(JsonText.isNull("   "))
        assertTrue(JsonText.isNull(null))
        assertEquals("live", JsonText.value("   ", "live"))
    }

    @Test
    fun realValuesSurviveAndOnlyEdgesAreTrimmed() {
        // Настоящее название канала или передачи может состоять из одного слова;
        // нормализатор не имеет права его съесть.
        assertEquals("Нульт", JsonText.value(" Нульт "))
        assertEquals("null island", JsonText.value("null island"))
        assertEquals("0", JsonText.value("0"))
    }

    // MARK: - Признание подписи показуемой

    @Test
    fun presentDistinguishesEmptyFromContent() {
        assertFalse(JsonText.present(null))
        assertFalse(JsonText.present(" "))
        assertFalse(JsonText.present("null"))
        assertTrue(JsonText.present("нет ответа источника"))
        assertTrue(JsonText.present("0"))
    }
}
