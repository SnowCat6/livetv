// Автор: SnowCat.
@file:Suppress("unused", "MemberVisibilityCanBePrivate")

package ru.vpro.android.livetv

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import org.json.JSONObject

/**
 * Чтение открытых источников IPTV: каталог каналов и программа передач.
 *
 * Модуль нарочно ничего не знает о состоянии приложения: он скачивает и
 * разбирает, а решает и хранит [IptvSync]. Разбор отделён от сети, поэтому
 * правила проверяются обычными unit-тестами (`IptvSourceTest`) на настоящих
 * ответах источников, а не только живым прогоном.
 *
 * Источники:
 * - сведения о каналах — каталог iptv-org, собранный в APK
 *   (`assets/iptv/catalog-ru.json`): сети не требуют вовсе;
 * - программа — публичный EPG epg.pw: по одному JSON на канал и сутки,
 *   несколько килобайт. Идентификаторы каналов epg.pw не совпадают с
 *   названиями, поэтому перечень «название → id» берётся со страницы страны.
 *
 * Ничего не воспроизводит: только сведения.
 *
 * Автор: SnowCat.
 */
internal object IptvSource {

    // MARK: - Адреса источников

    /** Перечень каналов страны в EPG: название и внутренний идентификатор. */
    const val GUIDE_INDEX_URL: String = "https://epg.pw/areas/ru.html?lang=ru"

    /** Шаблон программы канала на сутки: %1 — id канала, %2 — дата ГГГГММДД. */
    const val GUIDE_DAY_URL: String = "https://epg.pw/api/epg.json?channel_id=%1\$s&date=%2\$s"

    /** Вложенный в сборку каталог сведений о каналах. */
    const val BUNDLED_CATALOG: String = "iptv/catalog-ru.json"

    /** Подпись источника для интерфейса. */
    const val SOURCE: String = "iptv-org"

    const val TAG: String = "IptvSource"

    /**
     * Потолки ответов. Перечень каналов страны — самая тяжёлая страница:
     * больше четырёх мегабайт. Потолок с запасом, но конечный: зависший или
     * подменённый ответ не должен съесть память телевизора.
     */
    const val MAX_INDEX_BYTES: Int = 6 * 1024 * 1024
    const val MAX_DAY_BYTES: Int = 512 * 1024

    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 15000
    private const val USER_AGENT = "LiveTV-Android-TV/1.9"

    // MARK: - Сеть

    /**
     * Скачивает ответ целиком. Возвращает null при любом отказе: сеть, код
     * ответа, превышение потолка. Исключение не бросается — синхронизация
     * обязана переживать недоступный источник молча и повторить позже.
     */
    fun fetch(url: String, maxBytes: Int): String? {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "text/plain, application/json")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "источник ответил " + code + ": " + url)
                return null
            }
            val encoding = connection.contentEncoding
            val raw = if (encoding != null && encoding.contains("gzip", ignoreCase = true)) {
                GZIPInputStream(connection.inputStream)
            } else {
                connection.inputStream
            }
            return readCapped(raw, maxBytes)
        } catch (t: Throwable) {
            Log.w(TAG, "источник недоступен: " + t.javaClass.simpleName + ": " + t.message)
            return null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Читает поток не длиннее потолка. Потолок считается по распакованным
     * байтам: сжатый ответ вчетверо короче, и считать по нему значило бы
     * пропустить распухание.
     */
    private fun readCapped(input: InputStream, maxBytes: Int): String {
        try {
            val out = ByteArrayOutputStream(64 * 1024)
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) throw IllegalStateException("ответ больше потолка")
                out.write(buffer, 0, count)
            }
            return out.toString("UTF-8")
        } finally {
            try {
                input.close()
            } catch (_: Throwable) {
            }
        }
    }

    // MARK: - Имена

    /** Название без пометок качества и варианта в скобках. */
    fun cleanDisplayName(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var text = raw.replace(Regex("\\([^)]*\\)"), " ")
        text = text.replace(Regex("\\[[^\\]]*\\]"), " ")
        text = text.replace(Regex("\\s+"), " ").trim()
        return text
    }

    /**
     * Вариант вещания, а не отдельный канал: сдвиг по времени, копия для
     * другой страны, международная версия. У таких записей своя программа, и
     * подставлять её каналу тюнера нельзя.
     */
    fun isVariantName(raw: String?): Boolean {
        if (raw.isNullOrEmpty()) return false
        val text = raw.lowercase(Locale.ROOT)
        // «(+2)», «(-1)», « +3», « -7» — сдвиг по времени.
        if (Regex("\\(\\s*[+-]\\d+\\s*\\)").containsMatchIn(text)) return true
        if (Regex("\\s[+-]\\d+$").containsMatchIn(text)) return true
        if (text.contains("international")) return true
        if (text.contains("international".uppercase(Locale.ROOT))) return true
        return false
    }



    // MARK: - Каталог из сборки

    /**
     * Читает каталог, вложенный в сборку: assets/iptv/catalog-ru.json.
     *
     * Каталог собран из открытого списка iptv-org (лицензия CC0) скриптом
     * tools/update-iptv-catalog.py и лежит в APK, поэтому сведения о каналах
     * сети не требуют вовсе: сетевым остаётся только расписание передач.
     * Нет файла — нет сведений; расписание при этом продолжает работать.
     */
    fun readBundledCatalog(context: android.content.Context): List<IptvChannel> {
        val body = try {
            context.assets.open(BUNDLED_CATALOG).bufferedReader().use { it.readText() }
        } catch (t: Throwable) {
            Log.w(TAG, "вложенный каталог не прочитан: " + t.javaClass.simpleName)
            return emptyList()
        }
        return parseCatalogAsset(body)
    }

    /**
     * Разбирает компактный каталог: массив объектов с короткими именами полей
     * (id, n — название, a — прочие названия, g — категория, l — логотип,
     * w — сайт, r — радиоканал). Короткие имена выбраны ради размера файла:
     * каталог едет внутри APK.
     */
    fun parseCatalogAsset(body: String?): List<IptvChannel> {
        if (body.isNullOrEmpty()) return emptyList()
        val array = try {
            org.json.JSONArray(body)
        } catch (t: Throwable) {
            return emptyList()
        }
        val out = ArrayList<IptvChannel>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            // Значения нормализуются здесь, а не в интерфейсе: ответ источника
            // пишет пустое поле как null, и оптимистичное чтение вернуло бы
            // слово «null» в качестве названия, категории или сайта канала.
            val id = JsonText.value(item.optString("id", ""))
            val name = cleanDisplayName(JsonText.value(item.optString("n", "")))
            if (id.isEmpty() || name.length < 2) continue
            val alt = ArrayList<String>()
            val altArray = item.optJSONArray("a")
            if (altArray != null) {
                for (j in 0 until altArray.length()) {
                    val value = cleanDisplayName(JsonText.value(altArray.optString(j, "")))
                    if (value.length >= 2) alt.add(value)
                }
            }
            out.add(
                IptvChannel(
                    id,
                    name,
                    alt,
                    JsonText.value(item.optString("g", "")),
                    JsonText.value(item.optString("l", "")),
                    JsonText.value(item.optString("w", "")),
                    "",
                    item.optBoolean("r", false)
                )
            )
        }
        return out
    }

    // MARK: - Перечень каналов EPG

    /**
     * Разбирает страницу страны в EPG: пары «ключ названия → внутренний id».
     *
     * Ссылка на канал выглядит как `/last/6038.html?lang=ru`, а её текст —
     * название канала. Перечень на несколько тысяч каналов разбирается
     * линейным поиском без регулярных выражений: на слабом телевизоре это
     * заметная разница по времени и памяти.
     */
    fun parseGuideIndex(body: String?): Map<String, Int> {
        val out = HashMap<String, Int>(4096)
        val outLengths = HashMap<String, Int>(4096)
        if (body.isNullOrEmpty()) return out
        var index = 0
        val marker = "/last/"
        while (index < body.length) {
            val at = body.indexOf(marker, index)
            if (at < 0) break
            val idStart = at + marker.length
            val idEnd = body.indexOf('.', idStart)
            if (idEnd <= idStart) {
                index = idStart
                continue
            }
            val id = body.substring(idStart, idEnd).toIntOrNull()
            if (id == null || id <= 0) {
                index = idEnd
                continue
            }
            val nameStart = body.indexOf('>', idEnd)
            if (nameStart < 0) break
            val nameEnd = body.indexOf('<', nameStart + 1)
            if (nameEnd <= nameStart) {
                index = nameStart
                continue
            }
            val raw = htmlText(body.substring(nameStart + 1, nameEnd))
            index = nameEnd
            // Варианты вещания («Россия 1 (+2)», «Россия 1 +4», копии для
            // других стран) — не тот канал, который ловит тюнер: их пропускаем.
            if (isVariantName(raw)) continue
            val name = cleanDisplayName(raw)
            if (name.length < 2) continue
            // Ключ — тот же, по которому сверяются каналы: пометки качества
            // («HD») к названию канала отношения не имеют, и без этого
            // «Первый канал» и «Первый канал HD» дали бы две записи.
            val key = IptvMerge.matchKey(name)
            if (key.length < 2) continue
            // Один ключ — одна запись: из повторов (региональные копии, варианты)
            // оставляем самое короткое название. Это и есть основной канал.
            val knownLength = outLengths[key]
            if (knownLength == null || name.length < knownLength) {
                out[key] = id
                outLengths[key] = name.length
            }
        }
        return out
    }

    // MARK: - Программа канала

    /**
     * Разбирает суточную программу канала EPG.
     *
     * В ответе у передачи есть только начало (`start_date`), название и
     * описание; конца нет. Поэтому концом служит начало следующей передачи,
     * а у последней — медиана длительности остальных (не больше двух часов):
     * оценка честная, и передачи каталога занимают только промежутки между
     * эфирными. Пропуски и мусор отбрасываются: лучше меньше строк, чем
     * выдуманная сетка.
     */
    fun parsePrograms(body: String?, channelId: Long): List<TvApi.Program> {
        if (body.isNullOrEmpty()) return emptyList()
        val root = try {
            JSONObject(body)
        } catch (t: Throwable) {
            return emptyList()
        }
        val list = root.optJSONArray("epg_list") ?: return emptyList()
        val starts = ArrayList<Long>(list.length())
        val titles = ArrayList<String>(list.length())
        val descriptions = ArrayList<String>(list.length())
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            // epg.pw пишет отсутствующие поля как null, а Android читает такое
            // поле словом «null»: без нормализации описание передачи доезжало
            // до второй строки списка телефона именно этим словом.
            val start = parseTime(JsonText.value(item.optString("start_date", "")))
            if (start <= 0L) continue
            val title = cleanDisplayName(JsonText.value(item.optString("title", "")))
            if (title.isEmpty()) continue
            starts.add(start)
            titles.add(title)
            // Описание приходит с разметкой: в списках она выглядела бы тегами.
            val description = htmlText(JsonText.value(item.optString("desc", "")))
                .replace(Regex("\\s+"), " ")
                .trim()
            descriptions.add(if (description.length > MAX_DESCRIPTION_CHARS) {
                description.substring(0, MAX_DESCRIPTION_CHARS)
            } else {
                description
            })
        }
        if (starts.isEmpty()) return emptyList()
        // Порядок источника не гарантирован: сортируем пары по началу.
        val order = ArrayList<Int>(starts.size)
        for (i in starts.indices) order.add(i)
        order.sortWith { a, b -> starts[a].compareTo(starts[b]) }
        val tail = medianDuration(starts, order)
        val out = ArrayList<TvApi.Program>(order.size)
        for (position in order.indices) {
            val i = order[position]
            val start = starts[i]
            val end = if (position + 1 < order.size) {
                starts[order[position + 1]]
            } else {
                start + tail
            }
            if (end <= start) continue
            out.add(
                TvApi.Program(
                    IptvMerge.iptvProgramId(start),
                    channelId,
                    titles[i],
                    "",
                    start,
                    end,
                    descriptions[i],
                    ""
                )
            )
        }
        return out
    }

    /** Медиана длительности передач суток; по ней оценивается последняя. */
    private fun medianDuration(starts: List<Long>, order: List<Int>): Long {
        if (order.size < 2) return FALLBACK_MS
        val gaps = ArrayList<Long>(order.size - 1)
        for (position in 0 until order.size - 1) {
            val gap = starts[order[position + 1]] - starts[order[position]]
            if (gap in 60_000L..(4L * 60L * 60L * 1000L)) gaps.add(gap)
        }
        if (gaps.isEmpty()) return FALLBACK_MS
        gaps.sort()
        // Нижняя медиана: оценка последней передачи не должна быть длиннее
        // обычной — иначе она займёт промежуток, которого нет.
        return gaps[(gaps.size - 1) / 2]
    }

    /** Час — оценка длительности последней передачи без пары. */
    private const val FALLBACK_MS: Long = 60L * 60L * 1000L

    /** Потолок описания: описания источника бывают на несколько абзацев. */
    private const val MAX_DESCRIPTION_CHARS = 400

    /**
     * Разбирает время вида `2026-11-05T00:00:00+00:00`.
     *
     * `SimpleDateFormat` со смещением `XXX` требует API 24, а приложение
     * живёт с API 21, поэтому разбор свой: поля по шаблону, смещение —
     * отдельным часовым поясом. Непонятное время даёт ноль, и передача
     * отбрасывается: выдумывать время нельзя.
     */
    fun parseTime(raw: String?): Long {
        if (raw == null || raw.length < 19) return 0L
        val year = raw.substring(0, 4).toIntOrNull() ?: return 0L
        val month = raw.substring(5, 7).toIntOrNull() ?: return 0L
        val day = raw.substring(8, 10).toIntOrNull() ?: return 0L
        val hour = raw.substring(11, 13).toIntOrNull() ?: return 0L
        val minute = raw.substring(14, 16).toIntOrNull() ?: return 0L
        val second = raw.substring(17, 19).toIntOrNull() ?: 0
        var zone: TimeZone = TimeZone.getTimeZone("UTC")
        if (raw.length > 19) {
            val rest = raw.substring(19)
            if (rest.startsWith("+") || rest.startsWith("-")) {
                val sign = if (rest.startsWith("-")) -1 else 1
                val digits = rest.substring(1).replace(":", "")
                if (digits.length >= 4) {
                    val hours = digits.substring(0, 2).toIntOrNull() ?: 0
                    val minutes = digits.substring(2, 4).toIntOrNull() ?: 0
                    zone = TimeZone.getTimeZone(
                        String.format(Locale.US, "GMT%+03d:%02d", sign * hours, minutes)
                    )
                }
            }
        }
        val calendar = GregorianCalendar(zone, Locale.US)
        calendar.clear()
        calendar.set(Calendar.YEAR, year)
        calendar.set(Calendar.MONTH, month - 1)
        calendar.set(Calendar.DAY_OF_MONTH, day)
        calendar.set(Calendar.HOUR_OF_DAY, hour)
        calendar.set(Calendar.MINUTE, minute)
        calendar.set(Calendar.SECOND, second)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    // MARK: - Сутки

    /** Дата суток в виде ГГГГММДД — как её ждёт источник. */
    fun dayKey(millis: Long): String {
        val calendar = GregorianCalendar(TimeZone.getDefault(), Locale.US)
        calendar.timeInMillis = millis
        return String.format(
            Locale.US, "%04d%02d%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** Начало суток по местному времени. */
    fun startOfDay(millis: Long): Long {
        val calendar = GregorianCalendar(TimeZone.getDefault(), Locale.US)
        calendar.timeInMillis = millis
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    // MARK: - Утилиты

    /** Убирает теги и раскрывает основные сущности HTML в тексте ссылки. */
    fun htmlText(raw: String?): String {
        if (raw == null || raw.isEmpty()) return ""
        var text = raw
        if (text.indexOf('<') >= 0) text = text.replace(Regex("<[^>]*>"), " ")
        text = text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
        return text.replace(Regex("\\s+"), " ").trim()
    }

    /** Короткая подпись сайта для интерфейса: только хост, без пути. */
    fun shortHost(url: String?): String {
        if (url == null || url.isEmpty()) return ""
        var text = url.trim()
        val scheme = text.indexOf("://")
        if (scheme >= 0) text = text.substring(scheme + 3)
        val slash = text.indexOf('/')
        if (slash >= 0) text = text.substring(0, slash)
        if (text.startsWith("www.", ignoreCase = true)) text = text.substring(4)
        return text
    }

    /** Отбрасывает лишние записи каталога: остаются только первые max. */
    fun trimCatalog(list: List<IptvChannel>, max: Int): List<IptvChannel> {
        if (max <= 0 || list.size <= max) return list
        return ArrayList(list.subList(0, max))
    }
}

