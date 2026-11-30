// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Модели правой панели избранных передач: строка панели, найденная передача,
 * подготовленное к сравнению название, снимок программы канала и совпадение
 * для фоновой проверки.
 */

/**
 * Строка правой панели: избранная передача или временная «сейчас идёт».
 *
 * Канал и передача могут отсутствовать: у избранного названия ближайшего
 * показа в телепрограмме нет (передача уже вышла и не повторяется). Такая
 * строка остаётся видимой — в ней снимают отметку, поэтому обрывать список
 * нельзя, а поля остаются пустыми до отрисовки.
 */
internal class FavouriteProgramItem(
    @JvmField val title: String,
    @JvmField val channel: TvApi.Channel?,
    @JvmField val program: TvApi.Program?,
    @JvmField val now: Boolean,
    @JvmField val temporary: Boolean,
    @JvmField val current: Boolean
)

/** Где и когда идёт избранная передача. */
internal class ProgramOccurrence(
    @JvmField val channel: TvApi.Channel,
    @JvmField val program: TvApi.Program,
    @JvmField val now: Boolean
)

/** Избранное название, подготовленное к сравнению (нормализация один раз). */
internal class FavouriteTitle(title: String?) {
    @JvmField val title: String = title ?: ""
    @JvmField val normalized: String = ProgramTitleMatcher.normalizeProgramTitle(this.title)
    @JvmField val tokens: List<String> = ProgramTitleMatcher.programTokensNormalized(normalized)
}

/** Канал и его программа, снятые на главном потоке для фоновой проверки. */
internal class ChannelPrograms(
    @JvmField val channelIndex: Int,
    @JvmField val channel: TvApi.Channel,
    @JvmField val programs: List<TvApi.Program>
)

/** Найденное совпаение избранной передачи, готовое к применению на UI. */
internal class FavouriteMatch(
    @JvmField val channelIndex: Int,
    @JvmField val channel: TvApi.Channel,
    @JvmField val program: TvApi.Program,
    @JvmField val key: String
)
