// Автор: SnowCat.
@file:Suppress("unused", "MemberVisibilityCanBePrivate")

package ru.vpro.android.livetv

/**
 * Модели дополнения из открытого каталога IPTV.
 *
 * Каталог даёт только сведения: логотип, категорию, язык, сайт и программу
 * передач. Воспроизведения IPTV нет и не появляется — телевизор по-прежнему
 * показывает эфир тюнера ([TvApi.Channel]), а сведения каталога лишь
 * дополняют то, что уже пришло из [android.media.tv.TvContract].
 *
 * Автор: SnowCat.
 */
internal class IptvChannel(
    /** Идентификатор канала в каталоге (tvg-id), например `360.ru@SD`. */
    @JvmField val id: String,
    /** Название канала в каталоге. */
    @JvmField val name: String,
    /** Прочие названия того же канала (alt_names каталога). */
    @JvmField val altNames: List<String>,
    /** Категория каталога: General, News, Music… Пустая строка — не сообщена. */
    @JvmField val group: String,
    /** Ссылка на логотип. Пустая строка — логотипа нет. */
    @JvmField val logo: String,
    /** Официальный сайт канала. Пустая строка — не сообщён. */
    @JvmField val website: String,
    /** Язык вещания (код каталога). Пустая строка — не сообщён. */
    @JvmField val language: String,
    /** Каталог помечает канал как радиоканал. */
    @JvmField val radio: Boolean
)

/**
 * Сведения каталога, сопоставленные тюнерному каналу.
 *
 * `source` — подпись источника для интерфейса («iptv-org»), чтобы зритель
 * видел, откуда взялась дополненная строка. Она не заменяет сведения тюнера:
 * приоритет у тюнера.
 */
internal class IptvFacts(
    @JvmField val channel: IptvChannel,
    @JvmField val source: String
)
