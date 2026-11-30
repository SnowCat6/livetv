// Автор: SnowCat.
@file:Suppress("unused", "MemberVisibilityCanBePrivate")

package ru.vpro.android.livetv

import java.util.Locale

/**
 * Сверка тюнерных каналов с открытым каталогом IPTV и слияние программы
 * передач. Чистые функции без состояния и без обращений к Android: поэтому
 * правила покрыты обычными unit-тестами (`IptvMergeTest`), а не только живым
 * прогоном.
 *
 * Главное правило, ради которого модуль существует: **тюнер главнее**.
 * Список каталога не заменяет сведения канала и не вытесняет передачи,
 * полученные через [android.media.tv.TvContract]:
 *
 * - `match` только сопоставляет каналы (пары «тюнерный id → каталог»);
 * - `mergePrograms` оставляет все передачи тюнера как есть и добавляет из
 *   каталога только то, что попадает в промежутки между ними; при заполненном
 *   списке тюнера дополнений нет вовсе.
 *
 * Автор: SnowCat.
 */
internal object IptvMerge {

    // MARK: - Static Properties

    /**
     * Нижняя граница идентификаторов передач каталога. Идентификаторы
     * тюнера неотрицательные, поэтому отрицательный id однозначно говорит:
     * «эта передача пришла не из эфира». Он же не даёт перепутать такую
     * передачу с тюнерной при поиске по id.
     */
    @JvmField
    val IPTV_ID_FLOOR: Long = -1_000_000_000L

    /** Дальше этого горизонта передача каталога бесполезна. */
    @JvmField
    val PROGRAM_WINDOW_MS: Long = 48L * 60L * 60L * 1000L

    /** Минимальная длина названия для сверки «по вхождению», а не по равенству. */
    private const val CONTAINMENT_MIN_CHARS = 6

    /** Однословное название короче этого не сверяется по вхождению вовсе. */
    private const val CONTAINMENT_SINGLE_MIN_CHARS = 4

    /**
     * Родовые слова канала: сокращённое название с таким добавлением — тот же
     * канал («матч» ↔ «матч тв»), а не соседний («первый» ↔ «первый городской»).
     */
    private val GENERIC_CHANNEL_WORDS = arrayOf(
        "тв", "tv", "канал", "channel", "hd", "uhd", "твч", "радио", "radio"
    )

    /**
     * Число, которое считается тем же каналом: «Россия 1» ↔ «Россия».
     * Только единица: основные каналы страны нумеруются ею, а «ТНТ 4» и
     * «Россия 24» — это отдельные каналы, и подставлять им сетку основы нельзя.
     */
    private const val FIRST_CHANNEL_NUMBER = "1"

    /** Служебные пометки качества: к названию канала отношения не имеют. */
    private val QUALITY_TOKENS = arrayOf(
        "hd", "uhd", "fhd", "4k", "8k", "sd", "fullhd", "hd1080", "1080", "720",
        "576", "480", "1080p", "720p", "576p", "480p", "1080i", "720i"
    )

    // MARK: - Public Interface

    /** Радиоканал ли это по типу службы тюнера. */
    @JvmStatic
    fun isRadio(serviceType: String?): Boolean {
        if (serviceType.isNullOrEmpty()) return false
        // AUDIO_VIDEO — телевидение; AUDIO — радио. Проверка идёт от конца
        // строки: префикс SERVICE_TYPE_ у провайдеров одинаков.
        return serviceType.endsWith("AUDIO") && !serviceType.endsWith("AUDIO_VIDEO")
    }

    /**
     * Название без регистра, ё, скобок, пунктуации и пометок качества.
     * «Первый канал (1080p)» и «ПЕРВЫЙ КАНАЛ HD» дают «первый канал».
     */
    @JvmStatic
    fun normalizeName(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var text = raw.lowercase(Locale.ROOT).replace('ё', 'е')
        // Скобки и квадратные скобки каталог использует для пометок выпуска
        // и качества: содержимое к названию канала отношения не имеет.
        text = text.replace(Regex("\\([^)]*\\)"), " ")
        text = text.replace(Regex("\\[[^\\]]*\\]"), " ")
        text = text.replace(Regex("[^a-zа-я0-9]+"), " ")
        return text.trim()
    }

    /**
     * Ключ сверки канала: нормализованное название без одиночных пометок
     * качества на конце («первый канал hd» → «первый канал»).
     */
    @JvmStatic
    fun matchKey(raw: String?): String =
        stripQuality(normalizeName(raw))

    /**
     * Ключ сверки для канала эфира: из названия снимается номер канала.
     *
     * Тюнеры называют канал вместе с его номером — «01 ПЕРВЫЙ КАНАЛ»,
     * «07 РОССИЯ-24», — а каталог и перечень программы номер не пишут.
     * Без снятия префикса совпадал бы разве что случайный канал, и живая
     * сверка на телевизоре дала 8 пар из 38 вместо большей части списка.
     *
     * Снимается только ведущий числовой токен и только когда за ним есть
     * название: «360°» остаётся «360», а не пустой строкой.
     */
    @JvmStatic
    fun tunerKey(name: String?, number: String?): String {
        val normalized = normalizeName(name)
        if (normalized.isEmpty()) return ""
        val parts = normalized.split(Regex("\\s+")).toMutableList()
        if (parts.size >= 2 && parts[0].all { it.isDigit() } && parts[0].length <= 3) {
            val prefix = parts[0]
            val declared = number?.trim()?.trimStart('0') ?: ""
            val matched = declared.isNotEmpty() && prefix.trimStart('0') == declared
            // Номер из настроек провайдера — самый надёжный признак; без него
            // верим короткому числу впереди названия.
            if (matched || declared.isEmpty()) parts.removeAt(0)
        }
        var key = parts.joinToString(" ")
        key = stripQuality(key)
        return key
    }

    /** Ключ без пометок качества на конце. */
    private fun stripQuality(key: String): String {
        val parts = key.split(Regex("\\s+")).toMutableList()
        while (parts.size > 1 && isListed(parts[parts.size - 1], QUALITY_TOKENS)) {
            parts.removeAt(parts.size - 1)
        }
        return parts.joinToString(" ")
    }

    /**
     * Сопоставляет тюнерные каналы каталогу. В ответе — только пары
     * «id тюнерного канала → канал каталога»; неподошедшие каналы не
     * появляются, и каталог не добавляет в список эфира ничего своего.
     */
    @JvmStatic
    fun match(
        tuner: List<TvApi.Channel>?,
        catalog: List<IptvChannel>?,
        radioParity: Boolean = true
    ): Map<Long, IptvChannel> {
        val result = LinkedHashMap<Long, IptvChannel>()
        if (tuner.isNullOrEmpty() || catalog.isNullOrEmpty()) return result
        // Два указателя на одни и те же записи: по словам и по «слипшемуся»
        // названию. Второй нужен затем, что эфир и источники по-разному
        // пишут дефис и пробел: «ТВ-3» и «ТВ3», «Муз-ТВ» и «Муз ТВ».
        val exact = LinkedHashMap<String, IptvChannel>()
        val compact = LinkedHashMap<String, IptvChannel>()
        for (channel in catalog) {
            for (key in keys(channel)) {
                if (key.length < 3) continue
                if (!exact.containsKey(key)) exact[key] = channel
                val squeezed = key.replace(" ", "")
                if (squeezed.length >= 3 && !compact.containsKey(squeezed)) {
                    compact[squeezed] = channel
                }
            }
        }
        if (exact.isEmpty()) return result
        // Первый проход — только точные совпадения. Так сокращённое название
        // («Россия») не отберёт канал у полного («Россия 1»), если полное
        // тоже есть в источнике.
        for (channel in tuner) {
            val key = tunerKey(channel.name, channel.number)
            if (key.length < 2) continue
            val radio = isRadio(channel.serviceType)
            var hit = exact[key] ?: compact[key.replace(" ", "")]
            if (hit != null && radioParity && hit.radio != radio) hit = null
            if (hit != null) result[channel.id] = hit
        }
        // Второй проход — по вхождению целых слов, с оценкой близости.
        for (channel in tuner) {
            if (result.containsKey(channel.id)) continue
            val key = tunerKey(channel.name, channel.number)
            if (key.isEmpty()) continue
            val radio = isRadio(channel.serviceType)
            val hit = contained(key, catalog, radio, radioParity) ?: continue
            result[channel.id] = hit
        }
        return result
    }

    /**
     * Слияние программы передач: тюнерные передачи остаются нетронутыми,
     * передачи каталога добавляются только в промежутки. Возвращённый список
     * упорядочен по началу.
     *
     * `max` — потолок списка (у тюнера [TvApi.MAX_PROGRAMS]): если тюнер
     * отдал свой потолок, дополнений нет — приоритет у эфира.
     */
    @JvmStatic
    fun mergePrograms(
        tuner: List<TvApi.Program>?,
        iptv: List<TvApi.Program>?,
        nowMs: Long,
        max: Int = TvApi.MAX_PROGRAMS
    ): List<TvApi.Program> {
        val base = ArrayList<TvApi.Program>()
        if (tuner != null) {
            for (program in tuner) {
                if (program.endMs > program.startMs) base.add(program)
            }
        }
        base.sortWith { a, b -> a.startMs.compareTo(b.startMs) }
        if (iptv.isNullOrEmpty()) return base
        val limit = if (max <= 0) 0 else max
        if (base.size >= limit) return base
        val extra = ArrayList<TvApi.Program>()
        val candidates = ArrayList<TvApi.Program>()
        for (program in iptv) {
            if (program.title.isNullOrEmpty()) continue
            if (program.endMs <= program.startMs) continue
            if (program.endMs <= nowMs) continue
            if (program.startMs > nowMs + PROGRAM_WINDOW_MS) continue
            candidates.add(program)
        }
        candidates.sortWith { a, b -> a.startMs.compareTo(b.startMs) }
        for (program in candidates) {
            if (base.size + extra.size >= limit) break
            if (overlaps(base, program) || overlaps(extra, program)) continue
            extra.add(
                TvApi.Program(
                    iptvProgramId(program.startMs),
                    program.channelId,
                    program.title,
                    program.episode,
                    program.startMs,
                    program.endMs,
                    program.description,
                    program.rating
                )
            )
        }
        if (extra.isEmpty()) return base
        val merged = ArrayList<TvApi.Program>(base.size + extra.size)
        merged.addAll(base)
        merged.addAll(extra)
        merged.sortWith { a, b ->
            val byStart = a.startMs.compareTo(b.startMs)
            if (byStart != 0) byStart else a.id.compareTo(b.id)
        }
        return merged
    }

    /** Передача пришла из каталога, а не из эфира. */
    @JvmStatic
    fun isIptvProgram(program: TvApi.Program?): Boolean =
        program != null && program.id <= IPTV_ID_FLOOR

    /** Передача пришла из каталога по идентификатору. */
    @JvmStatic
    fun isIptvProgramId(id: Long): Boolean = id <= IPTV_ID_FLOOR

    /**
     * Идентификатор передачи каталога: минуты от эпохи со смещением за
     * отрицательную границу. Детерминирован — снимок на диске и две
     * синхронизации подряд дают один и тот же id.
     */
    @JvmStatic
    fun iptvProgramId(startMs: Long): Long {
        val minutes = if (startMs <= 0L) 0L else startMs / 60_000L
        // Отступ вниз от границы, а не вверх: иначе идентификатор оказался бы
        // выше границы и передача каталога сошла бы за эфирную.
        return IPTV_ID_FLOOR - (minutes % (Long.MAX_VALUE / 4L))
    }

    // MARK: - Приватные методы

    private fun keys(channel: IptvChannel): List<String> {
        val out = ArrayList<String>(channel.altNames.size + 1)
        val name = matchKey(channel.name)
        if (name.isNotEmpty()) out.add(name)
        for (alt in channel.altNames) {
            val key = matchKey(alt)
            if (key.isNotEmpty() && !out.contains(key)) out.add(key)
        }
        return out
    }

    /**
     * Сверка по вхождению целых слов с оценкой близости.
     *
     * Правила подобраны по живой сверке с настоящим источником, где ошибка
     * дороже пропуска: неверная пара подставит чужую программу, а пропуск
     * всего лишь оставит канал без дополнения.
     *
     * - короткая сторона — не меньше четырёх знаков, иначе «мир» цеплялся бы
     *   к «мир 24», а «тнт» к «тнт 4»;
     * - многословное короткое название допускает одно лишнее слово
     *   («россия 1» ↔ «россия 1 +2» уже отсекаются источником, но «первый
     *   канал» ↔ «первый канал» остаётся рабочим случаем);
     * - однословное короткое название допускает лишним только родовое слово
     *   ([GENERIC_CHANNEL_WORDS]): так «матч» становится «матч тв», а
     *   «первый» не превращается в «первый городской».
     *
     * Из подходящих записей берётся самая близкая: меньше лишних слов, затем
     * более короткое название.
     */
    private fun contained(
        key: String,
        catalog: List<IptvChannel>,
        radio: Boolean,
        radioParity: Boolean = true
    ): IptvChannel? {
        val keyWords = key.split(" ")
        val keyIsSingle = keyWords.size == 1
        if (keyIsSingle && key.length < CONTAINMENT_SINGLE_MIN_CHARS) return null
        if (key.length < CONTAINMENT_MIN_CHARS) return null
        var bestScore = Int.MAX_VALUE
        var bestLength = Int.MAX_VALUE
        var best: IptvChannel? = null
        for (channel in catalog) {
            if (radioParity && channel.radio != radio) continue
            for (candidate in keys(channel)) {
                if (candidate == key) continue
                val candidateWords = candidate.split(" ")
                val shorter = if (keyWords.size <= candidateWords.size) keyWords else candidateWords
                val longer = if (keyWords.size <= candidateWords.size) candidateWords else keyWords
                if (!wordsContained(shorter, longer)) continue
                val extra = longer.size - shorter.size
                if (shorter.size == 1) {
                    if (shorter[0].length < CONTAINMENT_SINGLE_MIN_CHARS) continue
                    if (longer.size != 2) continue
                    val tail = if (longer[0] == shorter[0]) longer[1] else longer[0]
                    if (!isListed(tail, GENERIC_CHANNEL_WORDS)
                        && tail != FIRST_CHANNEL_NUMBER
                    ) continue
                } else if (extra > 1) {
                    continue
                }
                if (extra < bestScore || (extra == bestScore && candidate.length < bestLength)) {
                    bestScore = extra
                    bestLength = candidate.length
                    best = channel
                }
            }
        }
        return best
    }

    /** Все слова короткого названия входят в длинное в том же порядке. */
    private fun wordsContained(shorter: List<String>, longer: List<String>): Boolean {
        if (shorter.isEmpty() || shorter.size > longer.size) return false
        var at = 0
        for (word in shorter) {
            var found = -1
            while (at < longer.size) {
                if (longer[at] == word) {
                    found = at
                    at++
                    break
                }
                at++
            }
            if (found < 0) return false
        }
        return true
    }

    private fun overlaps(list: List<TvApi.Program>, program: TvApi.Program): Boolean {
        for (item in list) {
            if (program.startMs < item.endMs && item.startMs < program.endMs) return true
        }
        return false
    }

    private fun isListed(word: String, list: Array<String>): Boolean {
        for (item in list) {
            if (item == word) return true
        }
        return false
    }
}
