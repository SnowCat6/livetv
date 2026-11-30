// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import android.media.tv.TvInputInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.PhoneText
import ru.vpro.android.livetv.TvApi

/**
 * Подписи списков телефона: отсутствие данных показывается пустой строкой.
 *
 * Требование владельца: если у телепередачи информации нет, вторая строка
 * списка и дополнительные поля не должны печатать слово `null`. Слово возникает
 * на границе разбора — `JSONObject.optString` в Android отдаёт им поле, равное
 * JSON-`null`, — и, попав в кэш или снимок на диске, доходит до экрана. Поэтому
 * правило держит и модель (что подписывается), и интерфейс (что показывается):
 * значение, не годящееся в подписи, даёт пустую строку.
 *
 * Автор: SnowCat.
 */
class PhoneTextTest {

    // MARK: - Значение, которое можно показать

    @Test
    fun absentValuesSanitizeToEmpty() {
        assertEquals("", PhoneText.sanitize(null))
        assertEquals("", PhoneText.sanitize(""))
        assertEquals("", PhoneText.sanitize("   "))
        assertEquals("", PhoneText.sanitize("null"))
        assertEquals("", PhoneText.sanitize("NULL"))
        assertEquals("", PhoneText.sanitize(" Null "))
    }

    @Test
    fun realValuesAreOnlyTrimmed() {
        assertEquals("Главное за день", PhoneText.sanitize("  Главное за день "))
        // Настоящее слово похоже на служебное, но им не является: подпись
        // обязана остаться.
        assertEquals("null-еFFECT", PhoneText.sanitize("null-еFFECT"))
        assertEquals("0+", PhoneText.sanitize("0+"))
    }

    @Test
    fun hasTextAgreesWithSanitize() {
        assertEquals(false, PhoneText.hasText("null"))
        assertEquals(false, PhoneText.hasText(" "))
        assertEquals(true, PhoneText.hasText("iptv"))
    }

    // MARK: - Подпись канала

    @Test
    fun channelLabelNeverPrintsTheWordNull() {
        // Канал без имени — пустая подпись, а не «null» в списке.
        assertEquals("", PhoneText.channelLabel(channel("null")))
        assertEquals("", PhoneText.channelLabel(channel("   ")))
        assertEquals("РОССИЯ-24", PhoneText.channelLabel(channel("РОССИЯ-24")))
        assertEquals("", PhoneText.channelLabel(null))
    }

    // MARK: - Название для TalkBack

    @Test
    fun speakTitleLeavesNoStrayDotWhenDataIsAbsent() {
        assertEquals("12:00–13:00", PhoneText.speakTitle("null", "12:00–13:00"))
        assertEquals("12:00–13:00", PhoneText.speakTitle(null, "12:00–13:00"))
        assertEquals("Фильм. 12:00–13:00", PhoneText.speakTitle("Фильм", "12:00–13:00"))
        // Без времени — только название, без висячей точки.
        assertEquals("Фильм", PhoneText.speakTitle("Фильм", ""))
        assertEquals("", PhoneText.speakTitle("null", ""))
    }

    // MARK: - Помощники

    /** Канал только с названием: остальные поля подписи списка не касаются. */
    private fun channel(name: String): TvApi.Channel = TvApi.Channel(
        1L, "", name, "tv.link", "SERVICE_TYPE_AUDIO_VIDEO",
        TvInputInfo.TYPE_TUNER, "", "", true, false, false, 0, ""
    )
}
