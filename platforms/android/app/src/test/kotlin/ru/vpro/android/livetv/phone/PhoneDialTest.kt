// PhoneDialTest.kt — проверка правил набора номера на пульте телефона.
// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.PhoneDial

/**
 * Набор номера канала на телефоне: цифры копятся, а пауза в наборе значит
 * «готово» — ровно как на настоящем пульте телевизора, где набранное
 * применяется само (`MainActivity.DIGIT_MS`).
 *
 * Проверяется чистое правило; отсчёт ставит экран, и здесь проверяется только
 * то, что он обязан получить: отправляемый номер и снятый буфер.
 *
 * Автор: SnowCat.
 */
class PhoneDialTest {

    // MARK: - Буфер

    @Test
    fun digitsAccumulateInOrder() {
        val dial = PhoneDial()
        dial.onAction("digit:0")
        val last = dial.onAction("digit:5")
        assertEquals("05", dial.digits)
        assertFalse(dial.isEmpty)
        // Цифра сама по себе ничего не отправляет: ждём паузы или TUNE.
        assertFalse(last.send)
    }

    @Test
    fun leadingZeroIsKeptAndSentAsTyped() {
        val dial = PhoneDial()
        dial.onAction("digit:0")
        dial.onAction("digit:5")
        val outcome = dial.commit()
        assertTrue(outcome.send)
        // Телевизор получает ровно набранное «05»: ведущий ноль снимает правило
        // сверки номера (ChannelNumber), а не набор.
        assertEquals("05", outcome.number)
        assertEquals("keys:05", PhoneDial.numberCommand(outcome.number))
    }

    @Test
    fun overflowStartsTheDialAgain() {
        val dial = PhoneDial()
        for (key in listOf("digit:1", "digit:2", "digit:3", "digit:4")) dial.onAction(key)
        assertEquals("1234", dial.digits)
        // Пятая цифра начинает новый набор, а не растягивает прежний.
        dial.onAction("digit:5")
        assertEquals("5", dial.digits)
    }

    @Test
    fun junkKeyLeavesTheDialUntouched() {
        val dial = PhoneDial()
        dial.onAction("digit:7")
        assertFalse(dial.onAction("digit:").send)
        assertFalse(dial.onAction("digit:x").send)
        assertEquals("7", dial.digits)
    }

    // MARK: - Отправка

    @Test
    fun commitSendsOnceAndEmptiesTheBuffer() {
        val dial = PhoneDial()
        dial.onAction("digit:0")
        dial.onAction("digit:5")
        assertTrue(dial.commit().send)
        // Буфер снят до команды: «пауза, а следом TUNE» не переключает канал
        // второй раз.
        assertTrue(dial.isEmpty)
        val again = dial.commit()
        assertFalse(again.send)
        assertEquals("", again.number)
    }

    @Test
    fun tuneAppliesTheDialImmediately() {
        val dial = PhoneDial()
        dial.onAction("digit:1")
        dial.onAction("digit:2")
        val outcome = dial.onAction("tune")
        assertTrue(outcome.send)
        assertEquals("12", outcome.number)
        assertTrue(dial.isEmpty)
    }

    @Test
    fun okAppliesTheDialButIsPlainOkWhenNothingWasTyped() {
        val dial = PhoneDial()
        // Пустой набор: клавиша остаётся обычным OK телевизора, номера нет.
        assertFalse(dial.onAction("ok").send)
        dial.onAction("digit:9")
        val typed = dial.onAction("ok")
        assertTrue(typed.send)
        assertEquals("9", typed.number)
    }

    @Test
    fun tuneWithEmptyBufferMeansNothingToType() {
        val dial = PhoneDial()
        val outcome = dial.onAction("tune")
        assertFalse(outcome.send)
        assertEquals("", outcome.number)
    }

    @Test
    fun clearDropsTheDialAndSendsNothing() {
        val dial = PhoneDial()
        dial.onAction("digit:0")
        dial.onAction("digit:5")
        val outcome = dial.onAction("clr")
        assertFalse(outcome.send)
        assertTrue(dial.isEmpty)
    }

    @Test
    fun otherKeysAreNotAboutDialling() {
        val dial = PhoneDial()
        dial.onAction("digit:5")
        // Остальные клавиши пульта уходят экраном как обычные нажатия: набор
        // их не трогает и в отправку не превращается.
        for (key in listOf("up", "down", "left", "right", "back", "info", "green")) {
            assertFalse(dial.onAction(key).send)
        }
        assertEquals("5", dial.digits)
    }

    // MARK: - Порог паузы

    @Test
    fun pauseMatchesTheTelevisionThreshold() {
        // Тот же порог, что применяет номер на телевизоре, — иначе пульт
        // телефона и пульт ТВ вели бы себя по-разному.
        assertEquals(2800L, PhoneDial.COMMIT_PAUSE_MS)
        assertEquals(4, PhoneDial.MAX_DIGITS)
    }
}
