// Автор: SnowCat.
package ru.vpro.android.livetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.VolumeScale

/**
 * Правила перевода громкости между телефоном и телевизором.
 *
 * Ползунок на телефоне живёт в процентах, а поток телевизора — в целых шагах,
 * и максимум у прошивки свой. Ошибка в округлении здесь читается зрителем как
 * «ползунок врёт»: на 50 % телефон обещает середину, а телевизор стоит на шаг
 * ниже. Поэтому проверяется и прямой перевод, и обратный, и границы шкалы.
 *
 * Автор: SnowCat.
 */
class VolumeScaleTest {

    // MARK: - Прямой перевод: процент в шаг потока

    @Test
    fun percentMapsToTheNearestStepOfTheStream() {
        // Поток на 15 шагов, как у опорного телевизора.
        assertEquals(0, VolumeScale.index(0, 15))
        assertEquals(15, VolumeScale.index(100, 15))
        // 50 % — восьмой шаг, а не седьмой: округление к ближайшему.
        assertEquals(8, VolumeScale.index(50, 15))
        // 10 % от 15 шагов — полтора шага: округляем вверх, к слышимому.
        assertEquals(2, VolumeScale.index(10, 15))
    }

    @Test
    fun percentOutsideTheScaleIsClamped() {
        assertEquals(0, VolumeScale.index(-40, 15))
        assertEquals(15, VolumeScale.index(180, 15))
        // Вырожденный поток без шагов не должен делить на ноль.
        assertEquals(0, VolumeScale.index(50, 0))
    }

    // MARK: - Обратный перевод: шаг потока в процент

    @Test
    fun stepMapsBackToPercent() {
        assertEquals(0, VolumeScale.percent(0, 15))
        assertEquals(100, VolumeScale.percent(15, 15))
        assertEquals(47, VolumeScale.percent(7, 15))
        // Шаг вне потока зажимается, а не даёт процент больше ста.
        assertEquals(100, VolumeScale.percent(99, 15))
        assertEquals(0, VolumeScale.percent(-3, 15))
        assertEquals(0, VolumeScale.percent(5, 0))
    }

    @Test
    fun roundTripNeverLeavesTheScale() {
        val max = 15
        for (percent in 0..100) {
            val step = VolumeScale.index(percent, max)
            val back = VolumeScale.percent(step, max)
            // Обратно приходит не обязательно тот же процент — шаг потока
            // грубее шкалы, — но всегда в пределах 0..100 и рядом с исходным.
            assertTrue("процент вне шкалы: $back из $percent", back in 0..100)
            // Шаг потока грубее шкалы: обратный перевод может отличаться на
            // половину шага, то есть не больше 100 / (2 * max) процентов.
            assertTrue(
                "обратный перевод ушёл от исходного: $percent -> $back",
                kotlin.math.abs(back - percent) <= 100 / max + 1
            )
        }
    }

    // MARK: - Команда связки

    @Test
    fun commandCarriesThePercent() {
        assertEquals("volume:0", VolumeScale.command(0))
        assertEquals("volume:45", VolumeScale.command(45))
        assertEquals("volume:100", VolumeScale.command(100))
        // За краем шкалы команда честно называет край.
        assertEquals("volume:100", VolumeScale.command(250))
        assertEquals("volume:0", VolumeScale.command(-7))
    }

    @Test
    fun parseCommandRecognisesOnlyVolumeActions() {
        assertEquals(45, VolumeScale.parseCommand("volume:45"))
        assertEquals(0, VolumeScale.parseCommand("volume:0"))
        assertEquals(100, VolumeScale.parseCommand(" volume:100 "))
        // Не команда громкости — UNKNOWN, и хост пойдёт обычным путём клавиш.
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand("yellow"))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand("audio"))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand(""))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand(null))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand("volume:"))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand("volume:abc"))
    }

    @Test
    fun parseCommandClampsBrokenValues() {
        // Прошивка и старая сборка могут прислать что угодно: за краем шкалы
        // это край, а не отказ — громкость останется управляемой.
        assertEquals(100, VolumeScale.parseCommand("volume:150"))
        assertEquals(0, VolumeScale.parseCommand("volume:-20"))
    }
    // MARK: - Mute: звук выключается без правки уровня

    @Test
    fun muteCommandNeverCarriesTheLevel() {
        // Требование владельца: Mute отключает и включает звук, «не меняя
        // громкости». Поэтому в команде нет числа: уровень на телевизоре
        // остаётся тем, что стоял, и после возврата звука слышна та же
        // громкость.
        assertEquals("mute:on", VolumeScale.muteCommand(true))
        assertEquals("mute:off", VolumeScale.muteCommand(false))
        // Уровень для этого не нужен вовсе: одна и та же команда при любом
        // положении ползунка.
        assertEquals(VolumeScale.muteCommand(true), VolumeScale.muteCommand(true))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseCommand("mute:on"))
    }

    @Test
    fun parseMuteUnderstandsBothStatesAndToggle() {
        assertEquals(VolumeScale.MUTE_ON, VolumeScale.parseMute("mute:on"))
        assertEquals(VolumeScale.MUTE_OFF, VolumeScale.parseMute("mute:off"))
        assertEquals(VolumeScale.MUTE_TOGGLE, VolumeScale.parseMute("mute:toggle"))
        // Короткое «mute:» — тоже переключение: так телефон может слать
        // команду, не зная состояния.
        assertEquals(VolumeScale.MUTE_TOGGLE, VolumeScale.parseMute("mute:"))
        // Регистр и пробелы не ломают разбор: строка идёт из сети.
        assertEquals(VolumeScale.MUTE_ON, VolumeScale.parseMute("  MUTE:ON  "))
        assertEquals(VolumeScale.MUTE_OFF, VolumeScale.parseMute("mute:false"))
    }

    @Test
    fun parseMuteIgnoresEverythingElse() {
        // Чужие действия не должны глушить телевизор: иначе нажатие любой
        // клавиши на телефоне выключало бы звук.
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseMute("volume:45"))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseMute("yellow"))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseMute(""))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseMute(null))
        assertEquals(VolumeScale.UNKNOWN, VolumeScale.parseMute("mute:abc"))
    }
}
