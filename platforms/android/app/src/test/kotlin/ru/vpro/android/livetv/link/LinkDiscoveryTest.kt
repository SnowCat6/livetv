// Автор: SnowCat.
package ru.vpro.android.livetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.LinkDiscovery

/**
 * Правила опроса локальной сети «где телевизор».
 *
 * Телефон хранит адрес телевизора, а адрес даёт роутер: после перезагрузки сети
 * прежний адрес может исчезнуть, и сохранённое сопряжение осталось бы
 * нерабочим, хотя секрет телефона по-прежнему годен. Поэтому телефон умеет
 * найти свой телевизор пробой в локальной сети. Здесь закреплено всё, что
 * делает находку надёжной: пакет узнаётся только свой, чужой текст и обрезанный
 * ответ отбрасываются, а адрес берётся только из того же сегмента, где
 * сопрягались.
 *
 * Автор: SnowCat.
 */
class LinkDiscoveryTest {

    // MARK: - Проба

    @Test
    fun probeIsRecognisedExactly() {
        assertTrue(LinkDiscovery.isProbe(LinkDiscovery.PROBE))
        assertTrue(LinkDiscovery.isProbe("  " + LinkDiscovery.PROBE + "  "))
        assertFalse(LinkDiscovery.isProbe("LIVETV1 PROBE2"))
        assertFalse(LinkDiscovery.isProbe("LIVETV1 TV id=abc"))
        assertFalse(LinkDiscovery.isProbe(null))
    }

    // MARK: - Ответ телевизора

    @Test
    fun answerSurvivesRoundTrip() {
        val text = LinkDiscovery.encodeAnswer("k7x2m9p4q1", "2311DRK48G", 8765)
        val tv = LinkDiscovery.parseAnswer(text, "192.0.2.77")
        assertNotNull(tv)
        assertEquals("k7x2m9p4q1", tv!!.id)
        assertEquals(8765, tv.port)
        assertEquals("192.0.2.77", tv.host)
        assertEquals("2311DRK48G", tv.name)
    }

    @Test
    fun foreignTextIsNotAnAnswer() {
        assertNull(LinkDiscovery.parseAnswer("HTTP/1.1 200 OK", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer("LIVETV2 TV id=abc port=8765", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer(null, "10.0.0.5"))
    }

    @Test
    fun incompleteAnswerIsRejected() {
        // Без идентификатора находку приписать своему телевизору нельзя, без
        // порта — некуда подключаться.
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV port=8765 name=X", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV id=abcdefghijkl", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV id=abc port=0", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV id=abc port=70000", "10.0.0.5"))
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV id=abc port=не_число", "10.0.0.5"))
    }

    @Test
    fun portBeyondSixDigitsIsNotAnAnswer() {
        assertNull(LinkDiscovery.parseAnswer("LIVETV1 TV id=abc port=99999999999", "10.0.0.5"))
    }

    @Test
    fun nameWithoutFieldStillParses() {
        val tv = LinkDiscovery.parseAnswer("LIVETV1 TV id=abc port=8765", "10.0.0.5")
        assertNotNull(tv)
        assertEquals("", tv!!.name)
    }

    // MARK: - Имя устройства в пакете

    @Test
    fun separatorsAndSpacesNeverBreakThePacket() {
        // Имя присылает телефон, и в нём могут быть пробелы и знак «=»: они
        // иначе сломали бы разбор полей.
        assertEquals("Pixel_7_Pro", LinkDiscovery.sanitize("Pixel 7 Pro"))
        assertEquals("a_b", LinkDiscovery.sanitize("a=b"))
        assertEquals("a_b", LinkDiscovery.sanitize("a|b"))
        assertEquals("a_b", LinkDiscovery.sanitize("a\nb"))
        assertEquals("", LinkDiscovery.sanitize(null))
    }

    @Test
    fun longNameIsCutToTheLimit() {
        val long = "M".repeat(200)
        assertEquals(32, LinkDiscovery.sanitize(long).length)
    }

    // MARK: - Куда уходит проба

    @Test
    fun probeGoesToBothBroadcastAddresses() {
        // Одного «всем узлам» хватает не везде: домашние роутеры чаще
        // пропускают направленный широковещательный адрес подсети.
        assertEquals(
            listOf("255.255.255.255", "192.0.2.255"),
            LinkDiscovery.broadcastTargets("192.0.2.240")
        )
    }

    @Test
    fun hostNamedTvGivesOnlyGlobalBroadcast() {
        // Адрес мог быть и именем: направленный широковещательный из него не
        // собрать, и проба уходит только на «всем узлам».
        assertEquals(listOf("255.255.255.255"), LinkDiscovery.broadcastTargets("salon-tv"))
        assertEquals(listOf("255.255.255.255"), LinkDiscovery.broadcastTargets(""))
    }

    // MARK: - Тот ли это сегмент сети

    @Test
    fun sameSubnetIsPlausible() {
        assertTrue(LinkDiscovery.sameLan("192.0.2.240", "192.0.2.77"))
    }

    @Test
    fun otherSubnetOrHostNameIsRejected() {
        // Ответ из чужого сегмента или по имени: телефон ищет свой телевизор
        // там, где сопрягался, а не где угодно.
        assertFalse(LinkDiscovery.sameLan("192.0.2.240", "192.168.17.240"))
        assertFalse(LinkDiscovery.sameLan("tv.home.lan", "192.0.2.240"))
        assertFalse(LinkDiscovery.sameLan("192.0.2.240", ""))
        assertFalse(LinkDiscovery.sameLan("192.0.2", "192.0.2.5"))
    }

    @Test
    fun impossibleOctetIsNotPlausible() {
        assertFalse(LinkDiscovery.sameLan("192.0.2.240", "192.0.2.999"))
    }
}
