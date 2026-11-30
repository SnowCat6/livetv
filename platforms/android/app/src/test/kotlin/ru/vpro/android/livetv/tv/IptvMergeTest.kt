// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.IptvChannel
import ru.vpro.android.livetv.IptvMerge
import ru.vpro.android.livetv.TvApi

/**
 * Правила дополнения из открытого каталога IPTV.
 *
 * Главное, что проверяется: сведения и программа из каталога не замещают
 * полученное из тюнера. Передачи эфира остаются нетронутыми, а передачи
 * каталога занимают только промежутки между ними; при заполненном списке
 * тюнера дополнений нет.
 *
 * Автор: SnowCat.
 */
class IptvMergeTest {

    // MARK: - Помощники

    private fun channel(
        id: Long,
        name: String,
        radio: Boolean = false,
        number: String = id.toString()
    ): TvApi.Channel = TvApi.Channel(
        id, number, name, "com.example.tv/.TunerInput",
        if (radio) "SERVICE_TYPE_AUDIO" else "SERVICE_TYPE_AUDIO_VIDEO",
        2, "1080i", "1920×1080", true, false, false, 0, ""
    )

    private fun iptv(
        name: String,
        alt: List<String> = emptyList(),
        radio: Boolean = false,
        id: String = name.lowercase()
    ): IptvChannel = IptvChannel(id, name, alt, "General", "", "", "ru", radio)

    private fun program(
        id: Long,
        channelId: Long,
        title: String,
        startMs: Long,
        endMs: Long
    ): TvApi.Program = TvApi.Program(id, channelId, title, "", startMs, endMs, "", "")

    private val hour = 60L * 60L * 1000L

    // MARK: - Названия и ключи

    @Test
    fun namesAreNormalizedWithoutQualityAndPunctuation() {
        assertEquals("первый канал", IptvMerge.normalizeName("Первый канал (1080p)"))
        assertEquals("первый канал", IptvMerge.normalizeName("ПЕРВЫЙ  КАНАЛ"))
        assertEquals("россия 1", IptvMerge.normalizeName("Россия-1"))
        // Ё и служебные пометки в скобках к названию отношения не имеют.
        assertEquals("матч тв", IptvMerge.normalizeName("Матч ТВ [HD]"))
        assertEquals("пятница", IptvMerge.normalizeName("Пятница!"))
        assertEquals("", IptvMerge.normalizeName(null))
    }

    @Test
    fun matchKeyDropsTrailingQualityTokensOnly() {
        assertEquals("первый канал", IptvMerge.matchKey("Первый канал HD"))
        assertEquals("1hd music television", IptvMerge.matchKey("1HD Music Television"))
        // Пометка качества внутри названия — часть названия.
        assertEquals("тнт 4", IptvMerge.matchKey("ТНТ 4"))
    }

    @Test
    fun channelNumberPrefixOfTunerNameIsDropped() {
        // Живой случай: тюнер называет канал вместе с номером, каталог — без.
        // Без снятия префикса сверка на телевизоре нашла 8 каналов из 38.
        assertEquals("первый канал", IptvMerge.tunerKey("01 ПЕРВЫЙ КАНАЛ", "01"))
        assertEquals("россия 24", IptvMerge.tunerKey("07 РОССИЯ-24", "07"))
        assertEquals("нтв", IptvMerge.tunerKey("04 НТВ", "4"))
        // Совпадающая по номеру часть обязательна: иначе номер канала
        // «10» съел бы название «10 канал», а не префикс.
        assertEquals("первый канал", IptvMerge.tunerKey("01 Первый канал", ""))
        // Одиночное число — это название, а не номер: «360» остаётся.
        assertEquals("360", IptvMerge.tunerKey("360", "05"))
        assertEquals("", IptvMerge.tunerKey(null, "01"))
    }

    @Test
    fun tunerChannelWithNumberMatchesCatalogue() {
        val tuner = listOf(
            TvApi.Channel(
                1L, "01", "01 ПЕРВЫЙ КАНАЛ", "com.example/.In",
                "SERVICE_TYPE_AUDIO_VIDEO", 2, "1080i", "", true, false, false, 0, ""
            )
        )
        val catalog = listOf(iptv("Channel One", alt = listOf("Первый канал"), id = "1tv.ru"))
        assertEquals("1tv.ru", IptvMerge.match(tuner, catalog)[1L]?.id)
    }

    // MARK: - Сопоставление каналов

    @Test
    fun channelsMatchByNormalizedNameAndAlternativeName() {
        val tuner = listOf(channel(1, "ПЕРВЫЙ КАНАЛ"), channel(2, "Россия 1"))
        val catalog = listOf(
            iptv("Первый канал", id = "1tv.ru"),
            iptv("Россия-1", alt = listOf("Россия 1 HD"), id = "russia1.ru")
        )
        val pairs = IptvMerge.match(tuner, catalog)
        assertEquals(2, pairs.size)
        assertEquals("1tv.ru", pairs[1L]?.id)
        assertEquals("russia1.ru", pairs[2L]?.id)
    }

    @Test
    fun radioNeverMatchesVideoAndShortNamesDoNotContain() {
        // Радиоканал тюнера не сопоставляется видеоканалу каталога.
        val radioTuner = listOf(channel(5, "Радио Маяк", radio = true))
        val videoCatalog = listOf(iptv("Радио Маяк"))
        assertTrue(IptvMerge.match(radioTuner, videoCatalog).isEmpty())
        // Короткое название «Мир» не цепляется к «Мир 24» по вхождению.
        val shortTuner = listOf(channel(6, "Мир"))
        val longerCatalog = listOf(iptv("Мир 24", id = "mir24.ru"))
        assertTrue(IptvMerge.match(shortTuner, longerCatalog).isEmpty())
    }

    @Test
    fun emptyInputsMatchNothing() {
        assertTrue(IptvMerge.match(emptyList(), listOf(iptv("Первый канал"))).isEmpty())
        assertTrue(IptvMerge.match(listOf(channel(1, "Первый канал")), null).isEmpty())
        assertTrue(IptvMerge.match(null, null).isEmpty())
        assertNull(IptvMerge.match(listOf(channel(1, "x")), emptyList())[1L])
    }

    @Test
    fun regionalNamesNeverStealAShortChannel() {
        // Живой случай из настоящего источника: у тюнера «Первый», а в
        // перечне программы есть только «Первый Городской» и «Первый отдел».
        // Подставить их сетку значит показать чужую программу — лучше пусто.
        val tuner = listOf(channel(1, "Первый"))
        val catalog = listOf(
            iptv("Первый Городской", id = "gorodskoy.ru"),
            iptv("Первый вегетарианский", id = "vegan.ru"),
            iptv("Первый канал", id = "1tv.ru")
        )
        val pairs = IptvMerge.match(tuner, catalog)
        assertEquals("1tv.ru", pairs[1L]?.id)
    }

    @Test
    fun abbreviationWithGenericWordIsTheSameChannel() {
        // «Матч ТВ» и «Матч!» — один канал: добавлено родовое слово.
        val tuner = listOf(channel(2, "Матч ТВ"))
        assertEquals(
            "match.ru",
            IptvMerge.match(tuner, listOf(iptv("Матч!", id = "match.ru")))[2L]?.id
        )
        // «Россия 1» — основная кнопка страны; в источнике она записана как
        // «Россия». Единица в названии не делает канал другим.
        val russia = listOf(channel(3, "Россия-1"))
        assertEquals(
            "rossiya.ru",
            IptvMerge.match(russia, listOf(iptv("Россия", id = "rossiya.ru")))[3L]?.id
        )
        // А «Россия 24» к «России» не подставляется: это другой канал.
        val news = listOf(channel(4, "Россия-24"))
        assertNull(IptvMerge.match(news, listOf(iptv("Россия", id = "rossiya.ru")))[4L])
    }

    @Test
    fun hyphenAndSpaceSpellingsMatch() {
        // «ТВ-3» в эфире и «ТВ3» в перечне — один канал, хотя ключи разные.
        val tuner = listOf(channel(5, "ТВ-3"), channel(6, "Муз-ТВ"))
        val catalog = listOf(
            iptv("ТВ3", id = "tv3.ru"),
            iptv("Муз ТВ", id = "muz.ru")
        )
        val pairs = IptvMerge.match(tuner, catalog)
        assertEquals("tv3.ru", pairs[5L]?.id)
        assertEquals("muz.ru", pairs[6L]?.id)
    }

    @Test
    fun exactMatchWinsBeforeContainment() {
        // Оба канала есть в источнике: сокращённое название не должно
        // перехватывать полное.
        val tuner = listOf(channel(7, "Россия"), channel(8, "Россия 1"))
        val catalog = listOf(
            iptv("Россия", id = "base.ru"),
            iptv("Россия 1", id = "one.ru")
        )
        val pairs = IptvMerge.match(tuner, catalog)
        assertEquals("base.ru", pairs[7L]?.id)
        assertEquals("one.ru", pairs[8L]?.id)
    }

    // MARK: - Слияние программы

    @Test
    fun tunerProgramsAreNeverReplaced() {
        val now = 1_000L * hour
        val tuner = listOf(
            program(10, 1, "Новости", now, now + hour),
            program(11, 1, "Фильм", now + hour, now + 2 * hour)
        )
        // Каталог даёт другую передачу на тот же интервал и ещё одну встык.
        val catalog = listOf(
            program(0, 1, "Чужая программа", now, now + hour),
            program(0, 1, "Передача каталога", now + 2 * hour, now + 3 * hour)
        )
        val merged = IptvMerge.mergePrograms(tuner, catalog, now)
        // Обе передачи тюнера на месте и не переписаны даже названием.
        assertEquals("Новости", merged[0].title)
        assertEquals(10L, merged[0].id)
        assertEquals("Фильм", merged[1].title)
        // Дополнение стоит после эфирной программы, а не вместо неё.
        assertEquals("Передача каталога", merged[2].title)
        assertTrue(IptvMerge.isIptvProgram(merged[2]))
        assertEquals(3, merged.size)
    }

    @Test
    fun catalogFillsOnlyGapsBetweenTunerPrograms() {
        val now = 1_000L * hour
        val tuner = listOf(
            program(10, 1, "Утро", now, now + hour),
            program(11, 1, "Вести", now + 2 * hour, now + 3 * hour)
        )
        val catalog = listOf(
            program(0, 1, "В промежутке", now + hour, now + 2 * hour),
            // Пересекается с «Вести» — не добавляется.
            program(0, 1, "Пересечение", now + 150L * 60L * 1000L, now + 4 * hour)
        )
        val merged = IptvMerge.mergePrograms(tuner, catalog, now)
        assertEquals(listOf("Утро", "В промежутке", "Вести"), merged.map { it.title })
        // Тюнерная передача осталась той же ссылкой: её никто не переписывает.
        assertTrue(merged[0] === tuner[0])
        assertTrue(merged[2] === tuner[1])
    }

    @Test
    fun finishedAndDistantCatalogProgramsAreDropped() {
        val now = 1000L * hour
        val tuner = listOf(program(10, 1, "Сейчас", now, now + hour))
        val catalog = listOf(
            program(0, 1, "Прошлая", now - 3 * hour, now - 2 * hour),
            program(0, 1, "Далеко", now + IptvMerge.PROGRAM_WINDOW_MS + hour,
                now + IptvMerge.PROGRAM_WINDOW_MS + 2 * hour),
            program(0, 1, "Ближняя", now + 2 * hour, now + 3 * hour)
        )
        val merged = IptvMerge.mergePrograms(tuner, catalog, now)
        assertEquals(listOf("Сейчас", "Ближняя"), merged.map { it.title })
    }

    @Test
    fun fullTunerListGetsNoCatalogAdditions() {
        val now = 1000L * hour
        val tuner = ArrayList<TvApi.Program>()
        for (i in 0 until TvApi.MAX_PROGRAMS) {
            tuner.add(program(100L + i, 1, "Эфир $i", now + i * hour, now + (i + 1) * hour))
        }
        val catalog = listOf(program(0, 1, "Дополнение", now + 50 * hour, now + 51 * hour))
        val merged = IptvMerge.mergePrograms(tuner, catalog, now)
        assertEquals(tuner.size, merged.size)
        assertFalse(merged.any { IptvMerge.isIptvProgram(it) })
    }

    @Test
    fun catalogProgramsMarkedByNegativeIdAndSorted() {
        val now = 1000L * hour
        val catalog = listOf(
            program(0, 1, "Вторая", now + 2 * hour, now + 3 * hour),
            program(0, 1, "Первая", now, now + hour)
        )
        val merged = IptvMerge.mergePrograms(emptyList(), catalog, now)
        assertEquals(listOf("Первая", "Вторая"), merged.map { it.title })
        assertTrue(merged.all { IptvMerge.isIptvProgram(it) })
        assertTrue(merged.all { it.id < 0 })
        // Без каталога список эфира не меняется вовсе.
        assertEquals(
            listOf("Эфир"), IptvMerge.mergePrograms(
                listOf(program(5, 1, "Эфир", now, now + hour)), null, now
            ).map { it.title }
        )
    }

    @Test
    fun emptyTunerTakesWholeCatalogButKeepsChannel() {
        val now = 1000L * hour
        val catalog = listOf(
            program(0, 7, "Передача", now, now + hour),
            program(0, 7, "Пустая", now + hour, now + hour)
        )
        val merged = IptvMerge.mergePrograms(null, catalog, now)
        assertEquals(1, merged.size)
        assertEquals(7L, merged[0].channelId)
        assertTrue(IptvMerge.isIptvProgramId(merged[0].id))
        assertFalse(IptvMerge.isIptvProgramId(5L))
    }
}
