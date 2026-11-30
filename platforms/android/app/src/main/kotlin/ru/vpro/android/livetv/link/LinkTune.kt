// LinkTune.kt — ссылка «какой канал включить» в связке телефон → телевизор.
// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Ссылка на канал в связке: чем именно телефон назвал канал.
 *
 * **Как было и почему это ломалось.** Телефон присылал на телевизор одно слово —
 * номер канала из списка («04»), — а `buildLinkTune` разбирал его сразу двумя
 * способами в одном проходе: `id > 0 && channel.id == value.toLong()` **или**
 * `value == channel.number`. Для номера «04» `toLong()` даёт 4, а
 * идентификаторы строк TvProvider — те же небольшие целые числа (столбец
 * `_ID` таблицы каналов — автоинкремент), поэтому условие по id срабатывало
 * раньше условия по номеру на первом же канале, чья строка имеет id 4 и стоит
 * в списке выше. Зритель нажимал «04 НТВ», а телевизор настраивал чужой канал —
 * и при этом отвечал `ok:true`, поэтому телефон по состоянию из связки
 * переезжал на этот чужой канал. Расхождение выглядело как «неправильная
 * синхронизация», хотя связь была исправна.
 *
 * Проверка номера строкой (`value == channel.number`) спасала не всегда: она
 * идёт второй в том же условии, поэтому id побеждал, когда совпадал раньше.
 *
 * **Как теперь.** Ссылка типизирована: телефон называет канал идентификатором
 * строки TvProvider (`id:1234`) — он уникален, — а номер остаётся запасным
 * видом ссылки (`number:04`) для случаев, когда id нет. Значение без префикса
 * понимается как в прежней сборке телефона (сначала номер, потом id): старая
 * сборка продолжает переключать каналы, а не молчит.
 *
 * Телевизор по точной ссылке никогда не «догадывается»: нет канала с таким
 * id — значит `ok:false` и никакой настройки. Лучше не переключить, чем
 * переключить чужой канал.
 *
 * Правила чистые: их проверяет [ru.vpro.android.livetv.link.LinkTuneTest], а
 * сервер связки лишь спрашивает готовый индекс.
 *
 * Автор: SnowCat.
 */
internal object LinkTune {

    // MARK: - Виды ссылки

    /** Префикс ссылки по идентификатору строки TvProvider. */
    private const val ID_PREFIX = "id:"

    /** Префикс ссылки по номеру канала в списке телевизора. */
    private const val NUMBER_PREFIX = "number:"

    /** Чем назван канал. */
    enum class Kind {
        /** Идентификатор строки TvProvider: уникален, основной вид ссылки. */
        ID,
        /** Номер канала в списке: то, что видит зритель («04»). */
        NUMBER,
        /** Значение без префикса: так присылала телефонная сборка прежней версии. */
        PLAIN
    }

    /** Разобранная ссылка: вид и значение без префикса. */
    data class Ref(val kind: Kind, val text: String)

    // MARK: - Сборка ссылки

    /**
     * Ссылка на канал для телевизора. Идентификатор важнее номера: он
     * однозначен, а номер «04» на телевизоре ещё и совпадает с чужим id 4.
     * Номер идёт в ссылку только тогда, когда id неизвестен.
     */
    fun encode(channelId: Long, number: String): String =
        if (channelId > 0) ID_PREFIX + channelId else encodeNumber(number)

    /** Ссылка по идентификатору строки; пустая строка, если id непригоден. */
    fun encodeId(channelId: Long): String =
        if (channelId > 0) ID_PREFIX + channelId else ""

    /** Ссылка по номеру канала; пустая строка, если номера нет. */
    fun encodeNumber(number: String?): String =
        if (number.isNullOrEmpty()) "" else NUMBER_PREFIX + number

    /** Разбирает ссылку; пустое значение — [Kind.PLAIN] с пустым текстом. */
    fun parse(value: String?): Ref {
        val text = value?.trim() ?: ""
        if (text.isEmpty()) return Ref(Kind.PLAIN, "")
        if (text.startsWith(ID_PREFIX)) {
            return Ref(Kind.ID, text.substring(ID_PREFIX.length).trim())
        }
        if (text.startsWith(NUMBER_PREFIX)) {
            return Ref(Kind.NUMBER, text.substring(NUMBER_PREFIX.length).trim())
        }
        return Ref(Kind.PLAIN, text)
    }

    // MARK: - Поиск канала

    /**
     * Индекс канала в списке телевизора по ссылке из связки; -1 — канала нет.
     *
     * Точная ссылка разрешается только своим способом: `id:` — по id строки,
     * `number:` — по номеру. Значение без префикса (телефон прежней сборки)
     * сначала проверяется как номер — именно номер он и присылал, — и лишь
     * если такого номера нет, как id: так работает путь «у канала нет номера,
     * телефон прислал id».
     *
     * @param plainMeansId значение без префикса — это id, а не номер. Нужно
     *   путям, где на проводе всегда идентификатор (отметка избранного).
     * @param playable канал можно настроить (тюнерный вход). Совпадение номера
     *   среди настраиваемых каналов важнее: чужой канал (Netflix, Google) с тем
     *   же номером в списке телевизора не для эфира, и его выбор дал бы
     *   «не переключилось» вместо настройки настоящего канала.
     */
    fun indexOf(
        value: String?,
        count: Int,
        idAt: (Int) -> Long,
        numberAt: (Int) -> String,
        playable: (Int) -> Boolean = { true },
        plainMeansId: Boolean = false
    ): Int {
        val ref = parse(value)
        return when (ref.kind) {
            Kind.ID -> indexOfId(ref.text.toLongOrNull() ?: -1L, count, idAt)
            Kind.NUMBER -> indexOfNumber(ref.text, count, numberAt, playable)
            Kind.PLAIN -> {
                val id = ref.text.toLongOrNull() ?: -1L
                if (plainMeansId) {
                    val byId = indexOfId(id, count, idAt)
                    if (byId >= 0) byId else indexOfNumber(ref.text, count, numberAt, playable)
                } else {
                    val byNumber = indexOfNumber(ref.text, count, numberAt, playable)
                    if (byNumber >= 0) byNumber else indexOfId(id, count, idAt)
                }
            }
        }
    }

    /** Индекс канала по идентификатору строки TvProvider; -1 — канала нет. */
    fun indexOfId(id: Long, count: Int, idAt: (Int) -> Long): Int {
        if (id <= 0) return -1
        for (i in 0 until count) {
            if (idAt(i) == id) return i
        }
        return -1
    }

    /**
     * Индекс канала по номеру в списке. Совпадение среди настраиваемых каналов
     * важнее прочих; если номера нет ни у одного — -1.
     *
     * Номер сверяется правилом [ChannelNumber.matches], а не посимвольно:
     * провайдер мог записать канал как «5», а телефон прислать «05».
     */
    fun indexOfNumber(
        number: String,
        count: Int,
        numberAt: (Int) -> String,
        playable: (Int) -> Boolean = { true }
    ): Int {
        if (number.isEmpty()) return -1
        var fallback = -1
        for (i in 0 until count) {
            if (!ChannelNumber.matches(number, numberAt(i))) continue
            if (playable(i)) return i
            // Номер нашёлся у ненастраиваемого канала: запоминаем на случай,
            // когда больше никакого совпадения нет — вызывающий сам решит по
            // своей проверке настройки, что делать.
            if (fallback < 0) fallback = i
        }
        return fallback
    }
}
