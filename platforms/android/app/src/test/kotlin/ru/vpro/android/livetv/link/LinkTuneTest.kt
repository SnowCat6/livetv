// Автор: SnowCat.
package ru.vpro.android.livetv.link

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.LinkTune

/**
 * Правила ссылки «какой канал включить» в связке телефон → телевизор.
 *
 * Главный регресс — тот, из-за которого зритель нажимал на телефоне «04 НТВ»,
 * а телевизор настраивал чужой канал. Прежний разбор одного слова сразу и как
 * id строки TvProvider, и как номера давал победу id: у канала «02» мог быть
 * id 4, и на номер «04» телевизор выбирал его, потому что проверка id шла
 * первой в том же условии. Номера набора строк TvProvider — автоинкремент,
 * то есть те же небольшие целые числа, поэтому совпадение не экзотика.
 *
 * Автор: SnowCat.
 */
class LinkTuneTest {

    // MARK: - Вспомогательный список каналов

    /** Канал так, как его видит телевизор: строка TvProvider и признак настройки. */
    private class Row(val id: Long, val number: String, val playable: Boolean = true)

    private fun indexOf(
        value: String?,
        rows: List<Row>,
        plainMeansId: Boolean = false
    ): Int = LinkTune.indexOf(
        value, rows.size,
        { rows[it].id }, { rows[it].number }, { rows[it].playable }, plainMeansId
    )

    /**
     * Список как на опорном телевизоре: номера «01»..«04» по порядку списка, а
     * id строк — автоинкремент TvProvider, то есть небольшие числа, которые с
     * номерами не совпадают по порядку. Канал «02» назван id 4 — ровно та
     * ловушка, из-за которой номер «04» уводил на него.
     */
    private fun liveLike(): List<Row> = listOf(
        Row(id = 7, number = "01"),
        Row(id = 4, number = "02"),
        Row(id = 12, number = "03"),
        Row(id = 9, number = "04")
    )

    // MARK: - Главный регресс: номер не превращается в чужой id

    @Test
    fun numberReferenceTakesTheNumberChannelNotTheChannelWithThatId() {
        val rows = liveLike()
        // Номер «04» целиком, без оглядки на id: канал с номером 04 — последний
        // в списке, хотя id 4 есть у канала «02».
        assertEquals(3, indexOf("number:04", rows))
        // И наоборот: номер «02» остаётся каналом «02», хотя id 2 не занят.
        assertEquals(1, indexOf("number:02", rows))
    }

    @Test
    fun legacyNumberFromOldPhoneStillFindsTheSameChannel() {
        // Сборка телефона прежней версии присылает голый номер — он обязан
        // работать: сначала номер, потом id.
        assertEquals(3, indexOf("04", liveLike()))
        assertEquals(1, indexOf("02", liveLike()))
    }

    @Test
    fun plainValueBecomesIdWhenThereIsNoSuchNumber() {
        // У канала нет номера, телефон прежней сборки прислал id — номер «12»
        // в этом списке не существует, поэтому значение читается как id.
        assertEquals(2, indexOf("12", liveLike()))
    }

    // MARK: - Точная ссылка не догадывается

    @Test
    fun taggedIdNeverFallsBackToNumber() {
        val rows = liveLike()
        // Канала с id 3 нет, а номер «03» есть: лучше не переключить, чем
        // переключить чужой канал.
        assertEquals(-1, indexOf("id:3", rows))
        // Существующий id находится по id.
        assertEquals(2, indexOf("id:12", rows))
    }

    @Test
    fun taggedNumberNeverFallsBackToId() {
        // Номера «07» нет ни у одного канала, хотя id 7 занят каналом «01».
        assertEquals(-1, indexOf("number:07", liveLike()))
    }

    @Test
    fun emptyAndBrokenReferenceTuneNothing() {
        val rows = liveLike()
        assertEquals(-1, indexOf("", rows))
        assertEquals(-1, indexOf(null, rows))
        assertEquals(-1, indexOf("id:", rows))
        assertEquals(-1, indexOf("id:abc", rows))
        assertEquals(-1, indexOf("id:-5", rows))
    }

    // MARK: - Чужой канал не перекрывает тюнерный

    @Test
    fun tunerChannelWinsWhenAnotherChannelHasTheSameNumber() {
        // «14 каналов от Google/Netflix и прочих» живут в том же списке: их
        // номера могут совпасть с номером канала приёма.
        val rows = listOf(
            Row(id = 40, number = "05", playable = false),
            Row(id = 5, number = "05", playable = true)
        )
        assertEquals(1, indexOf("number:05", rows))
    }

    @Test
    fun nonPlayableMatchIsStillReportedWhenItIsTheOnlyOne() {
        // Единственное совпадение — чужой канал. Индекс возвращается, решение
        // о настройке принимает телевизор своей проверкой входа.
        val rows = listOf(Row(id = 40, number = "05", playable = false))
        assertEquals(0, indexOf("number:05", rows))
    }

    // MARK: - Ведущий ноль в номере

    @Test
    fun numberReferenceIgnoresLeadingZeros() {
        // Провайдер записал каналы без ведущего нуля («1»..«4»), а телефон
        // показывает и шлёт «04»: посимвольное сравнение не находило канал.
        val rows = listOf(
            Row(id = 7, number = "1"),
            Row(id = 4, number = "2"),
            Row(id = 12, number = "3"),
            Row(id = 9, number = "4")
        )
        assertEquals(3, indexOf("number:04", rows))
        // Голый номер от прежней сборки телефона — тот же канал.
        assertEquals(3, indexOf("04", rows))
        // И в обратную сторону: набранное без нуля находит канал с нулём.
        assertEquals(3, indexOf("number:4", liveLike()))
    }

    // MARK: - Отметка избранного: на проводе всегда id

    @Test
    fun favouriteReferenceIsReadAsIdFirst() {
        val rows = listOf(
            Row(id = 12, number = "90"),
            Row(id = 55, number = "12")
        )
        // Слово «12» здесь — идентификатор строки 12, а не номер «12» второго
        // канала: прежний разбор переключал звезду чужого канала.
        assertEquals(0, indexOf("12", rows, plainMeansId = true))
        // Если канала с таким id нет, номер остаётся последней попыткой.
        assertEquals(1, indexOf("55", listOf(Row(1, "01"), Row(id = 2, number = "55")), plainMeansId = true))
    }

    // MARK: - Сборка и разбор ссылки

    @Test
    fun encodedReferenceCarriesTheIdWhenItIsKnown() {
        assertEquals("id:1234", LinkTune.encode(1234L, "04"))
        // Номера нет — ссылка всё равно однозначна.
        assertEquals("id:7", LinkTune.encode(7L, ""))
        // id неизвестен — запасная ссылка по номеру.
        assertEquals("number:04", LinkTune.encode(-1L, "04"))
        assertEquals("", LinkTune.encode(-1L, ""))
    }

    @Test
    fun parseRecognisesEveryKindOfReference() {
        assertEquals(LinkTune.Kind.ID, LinkTune.parse("id:1234").kind)
        assertEquals("1234", LinkTune.parse("id:1234").text)
        assertEquals(LinkTune.Kind.NUMBER, LinkTune.parse("number:04").kind)
        assertEquals("04", LinkTune.parse("number:04").text)
        assertEquals(LinkTune.Kind.PLAIN, LinkTune.parse("04").kind)
        assertEquals(LinkTune.Kind.PLAIN, LinkTune.parse("").kind)
        assertEquals(LinkTune.Kind.PLAIN, LinkTune.parse(null).kind)
    }
}
