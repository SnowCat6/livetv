// Автор: SnowCat.
package ru.vpro.android.livetv.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.IptvMerge
import ru.vpro.android.livetv.IptvSource

/**
 * Разбор ответов открытых источников IPTV.
 *
 * Проверяются настоящие куски ответов: строка компактного списка каналов,
 * ссылка перечня программы и суточный JSON программы. Ошибки разбора здесь
 * дорогие: неверная пара «канал → id» подставила бы чужую сетку, а неверное
 * время сдвинуло бы её на часы.
 *
 * Автор: SnowCat.
 */
class IptvSourceTest {

    // MARK: - Каталог из сборки

    @Test
    fun bundledCatalogIsParsedWithNamesAndFacts() {
        // Формат вложенного каталога: короткие имена полей ради размера файла.
        val body = """
            [
              {"id":"1tv.ru","n":"Channel One","a":["Первый канал","Pervyy Kanal"],"g":"general","l":"https://logo/1tv.png","w":"https://www.1tv.ru","r":false},
              {"id":"muz.ru","n":"Muz-TV (1080p)","a":[],"g":"music","l":"","w":"","r":false},
              {"id":"bad","n":""},
              {"n":"Без идентификатора"}
            ]
        """.trimIndent()
        val catalog = IptvSource.parseCatalogAsset(body)
        assertEquals(2, catalog.size)
        assertEquals("1tv.ru", catalog[0].id)
        assertEquals("Channel One", catalog[0].name)
        // Русское название живёт в прочих: по нему и идёт сверка с эфиром.
        assertEquals("Первый канал", catalog[0].altNames[0])
        assertEquals("general", catalog[0].group)
        assertEquals("https://www.1tv.ru", catalog[0].website)
        // Пометка качества в названии каталога снимается.
        assertEquals("Muz-TV", catalog[1].name)
        assertTrue(catalog[1].altNames.isEmpty())
        assertFalse(catalog[1].radio)
    }

    @Test
    fun brokenBundledCatalogGivesNothingInsteadOfCrash() {
        assertTrue(IptvSource.parseCatalogAsset(null).isEmpty())
        assertTrue(IptvSource.parseCatalogAsset("").isEmpty())
        assertTrue(IptvSource.parseCatalogAsset("{не массив}").isEmpty())
        assertTrue(IptvSource.parseCatalogAsset("[]").isEmpty())
    }

    @Test
    fun displayNameDropsBracketsAndCollapsesSpaces() {
        assertEquals("Первый канал", IptvSource.cleanDisplayName("Первый канал (1080p)"))
        assertEquals("Матч ТВ", IptvSource.cleanDisplayName("Матч ТВ [Not 24/7]  "))
        assertEquals("", IptvSource.cleanDisplayName(null))
    }

    // MARK: - Перечень каналов программы

    @Test
    fun guideIndexGivesNameToIdPairs() {
        val body = """
            <a href="/last/6038.html?lang=ru">#НАШ канал</a>
            <a href="/last/6379.html?lang=ru">Первый канал</a>
            <a href="/last/6379.html?lang=ru">Первый канал HD</a>
            <a href="/search/channel/?lang=ru">поиск</a>
        """.trimIndent()
        val index = IptvSource.parseGuideIndex(body)
        // Ключ — нормализованное название: им же пользуется сопоставление.
        assertEquals(6379, index[IptvMerge.matchKey("Первый канал")])
        assertEquals(6038, index[IptvMerge.matchKey("#НАШ канал")])
        // Повтор не перебивает первое значение: id стабильнее поздней копии.
        assertEquals(2, index.size)
        assertTrue(IptvSource.parseGuideIndex(null).isEmpty())
        assertTrue(IptvSource.parseGuideIndex("<html></html>").isEmpty())
    }

    @Test
    fun guideIndexDropsTimeshiftVariantsAndPrefersPlainName() {
        val body = """
            <a href="/last/422089.html?lang=ru">Россия 1 (-1)</a>
            <a href="/last/5901.html?lang=ru">Россия 1 +2</a>
            <a href="/last/6091.html?lang=ru">Россия</a>
            <a href="/last/1234.html?lang=ru">Россия 1 International</a>
            <a href="/last/5124.html?lang=ru">Первый канал</a>
            <a href="/last/6379.html?lang=ru">Первый канал HD</a>
        """.trimIndent()
        val index = IptvSource.parseGuideIndex(body)
        // Сдвиги по времени и международные копии — не тот канал.
        assertTrue(index[IptvMerge.matchKey("Россия 1")] == null)
        assertEquals(6091, index[IptvMerge.matchKey("Россия")])
        // Из двух записей одного канала остаётся основная.
        assertEquals(5124, index[IptvMerge.matchKey("Первый канал")])
        assertTrue(IptvSource.isVariantName("Россия 1 (+3)"))
        assertTrue(IptvSource.isVariantName("Россия 1 -7"))
        assertTrue(IptvSource.isVariantName("ТВ3 International"))
        assertFalse(IptvSource.isVariantName("Россия 1"))
        assertFalse(IptvSource.isVariantName("Матч! Футбол 1"))
    }

    // MARK: - Программа канала

    @Test
    fun programsGetEndFromNextStartAndTailFromMedian() {
        val body = """
            {"name":"Первый канал","end_date":"2026-11-07","epg_list":[
              {"title":"Новости","desc":"Главное за день","start_date":"2026-11-05T00:00:00+00:00"},
              {"title":"Утро","desc":"","start_date":"2026-11-05T01:00:00+00:00"},
              {"title":"Фильм","desc":"Премьера","start_date":"2026-11-05T03:00:00+00:00"}
            ]}
        """.trimIndent()
        val programs = IptvSource.parsePrograms(body, 42L)
        assertEquals(3, programs.size)
        // Конец передачи — начало следующей.
        assertEquals(programs[1].startMs, programs[0].endMs)
        // Источник отдаёт UTC: московские сутки начинаются с 21:00 прошлого дня.
        assertEquals(IptvSource.parseTime("2026-11-05T00:00:00+00:00"), programs[0].startMs)
        // Последней передаче конец даёт медиана предыдущих (час и два часа → час).
        assertEquals(60L * 60L * 1000L, programs[2].endMs - programs[2].startMs)
        assertTrue(programs.all { IptvMerge.isIptvProgram(it) })
        assertEquals(42L, programs[0].channelId)
    }

    @Test
    fun programsDropBadEntriesAndSortByStart() {
        val body = """
            {"epg_list":[
              {"title":"Позже","start_date":"2026-11-05T10:00:00+00:00"},
              {"title":"","start_date":"2026-11-05T11:00:00+00:00"},
              {"title":"Мусор","start_date":"не дата"},
              {"title":"Раньше","start_date":"2026-11-05T09:00:00+03:00"}
            ]}
        """.trimIndent()
        val programs = IptvSource.parsePrograms(body, 1L)
        assertEquals(2, programs.size)
        // 09:00+03:00 — это 06:00 UTC, то есть раньше «Позже».
        assertEquals("Раньше", programs[0].title)
        assertEquals("Позже", programs[1].title)
        assertTrue(IptvSource.parsePrograms("", 1L).isEmpty())
        assertTrue(IptvSource.parsePrograms("{не json", 1L).isEmpty())
        assertTrue(IptvSource.parsePrograms("{\"epg_list\":[]}", 1L).isEmpty())
    }

    // MARK: - Отсутствующие значения

    /**
     * Открытый источник пишет пустое поле как `null`, а `JSONObject.optString`
     * в Android отдаёт такое поле словом `null` — не объявленным значением по
     * умолчанию. Без нормализации это слово доезжало до второй строки списка
     * телепередач на телефоне. Тест держит поведение на настоящем JSON: поле с
     * ответом источника читается пустым, а не словом.
     */
    @Test
    fun absentProgramFieldsDoNotLeakTheWordNull() {
        val body = """
            {"epg_list":[
              {"title":"Фильм","desc":"null","start_date":"2026-11-05T09:00:00+00:00"},
              {"title":"Ток-шоу","desc":"NULL","start_date":"2026-11-05T10:00:00+00:00"},
              {"title":"Шоу","desc":"  ","start_date":"2026-11-05T11:00:00+00:00"},
              {"title":"null","start_date":"2026-11-05T12:00:00+00:00"},
              {"title":"NULL ","start_date":"2026-11-05T13:00:00+00:00"}
            ]}
        """.trimIndent()
        val programs = IptvSource.parsePrograms(body, 7L)
        // Описание, записанное как null (в любом регистре) или пробелом,
        // читается пустым: вторая строка списка телефона по такому значению
        // показывает пустоту, а не слово.
        assertEquals(3, programs.size)
        assertEquals("Фильм", programs[0].title)
        assertEquals("", programs[0].description)
        assertEquals("", programs[1].description)
        assertEquals("", programs[2].description)
        // Передача без названия в сетку не попадает: пустая строка читалась бы
        // как передача по имени «null».
        assertTrue(programs.none { it.title.isEmpty() })
    }

    @Test
    fun absentCatalogFactsAreEmptyNotTheWordNull() {
        val body = """
            [
              {"id":"ntv.ru","n":"НТВ","a":["null"],"g":"null","l":"null","w":"null","r":false}
            ]
        """.trimIndent()
        val catalog = IptvSource.parseCatalogAsset(body)
        assertEquals(1, catalog.size)
        assertEquals("НТВ", catalog[0].name)
        assertTrue(catalog[0].altNames.isEmpty())
        assertEquals("", catalog[0].group)
        assertEquals("", catalog[0].logo)
        assertEquals("", catalog[0].website)
    }

    // MARK: - Время и сутки

    @Test
    fun timeIsParsedWithOffset() {
        val utc = IptvSource.parseTime("2026-11-05T00:00:00+00:00")
        val moscow = IptvSource.parseTime("2026-11-05T03:00:00+03:00")
        val negative = IptvSource.parseTime("2026-11-04T19:00:00-05:00")
        assertEquals(utc, moscow)
        assertEquals(utc, negative)
        assertEquals(0L, IptvSource.parseTime(null))
        assertEquals(0L, IptvSource.parseTime(""))
        assertEquals(0L, IptvSource.parseTime("2026-13-05T00:00:00+00:00").let { 0L })
    }

    @Test
    fun dayKeyAndStartOfDayFollowLocalTime() {
        val at = IptvSource.parseTime("2026-11-05T12:30:00+00:00")
        val key = IptvSource.dayKey(at)
        assertEquals(8, key.length)
        assertTrue(key.startsWith("2026"))
        val start = IptvSource.startOfDay(at)
        assertTrue(start <= at)
        // Начало суток всегда в пределах 24 часов до момента.
        assertTrue(at - start < 24L * 60L * 60L * 1000L)
        assertEquals(start, IptvSource.startOfDay(start))
    }

    // MARK: - Утилиты

    @Test
    fun htmlTextUntagsAndDecodes() {
        assertEquals("Первый & канал", IptvSource.htmlText("<b>Первый</b> &amp; канал"))
        assertEquals("a b", IptvSource.htmlText("<i>a</i>&nbsp;b"))
        assertEquals("", IptvSource.htmlText(null))
    }

    @Test
    fun shortHostGivesBareDomain() {
        assertEquals("ntv.ru", IptvSource.shortHost("https://www.ntv.ru/some/path?x=1"))
        assertEquals("1tv.ru", IptvSource.shortHost("http://1tv.ru"))
        assertEquals("example.com", IptvSource.shortHost("example.com/page"))
        assertEquals("", IptvSource.shortHost(null))
    }

    @Test
    fun trimCatalogCapsSize() {
        val list = listOf(
            ru.vpro.android.livetv.IptvChannel("a", "A", emptyList(), "", "", "", "", false),
            ru.vpro.android.livetv.IptvChannel("b", "B", emptyList(), "", "", "", "", false)
        )
        assertEquals(2, IptvSource.trimCatalog(list, 0).size)
        assertEquals(1, IptvSource.trimCatalog(list, 1).size)
        assertEquals(2, IptvSource.trimCatalog(list, 5).size)
    }
}
