// VolumeScale.kt — уровень громкости телевизора в процентах для связки.
// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Перевод громкости между телефоном и телевизором.
 *
 * Ползунок на телефоне живёт в процентах: 0 — тишина, 100 — максимум. Телевизор
 * же управляет громкостью целым индексом своего звукового потока, и максимум у
 * него свой (у прошивок он разный). Поэтому на проводе всегда процент, а
 * телевизор сам переводит его в индекс [index] и обратно [percent]: одно и то
 * же число 45 на телефоне и «45%» в состоянии телевизора означают одно и то же
 * на обеих сторонах, каким бы ни был максимум потока.
 *
 * Почему проценты, а не индекс. Индекс телевизора телефону неизвестен, пока
 * телевизор его не пришлёт; процент же — то, что человек видит на шкале и
 * трогает пальцем. Команда «volume:45» остаётся понятной и старой сборке
 * телефона, и новому телевизору.
 *
 * Поток — [android.media.AudioManager.STREAM_MUSIC]: именно его меняют
 * аппаратные кнопки громкости на телевизоре, поэтому «громкость телевизора» и
 * «громкость музыки» здесь — одна и та же величина ([android.app.Activity.setVolumeControlStream]
 * в телевизионной сборке указывает на этот поток).
 *
 * Правила чистые: их проверяет [ru.vpro.android.livetv.link.VolumeScaleTest],
 * а телефон и телевизор только пересылают число.
 *
 * Автор: SnowCat.
 */
internal object VolumeScale {

    // MARK: - Константы

    /** Тишина. */
    const val MIN_PERCENT = 0

    /** Максимум шкалы на телефоне. */
    const val MAX_PERCENT = 100

    /** Уровень неизвестен: телевизор ещё не прислал его в состоянии. */
    const val UNKNOWN = -1

    /** Префикс действия связки: «volume:45». */
    const val COMMAND_PREFIX = "volume:"

    /** Префикс действия «выключить или вернуть звук»: «mute:on». */
    const val MUTE_PREFIX = "mute:"

    /** Состояние «звук выключен клавишей Mute»: слышимость состояния телевизора. */
    const val MUTE_OFF = 0

    /** Звук выключен, но уровень громкости остался прежним. */
    const val MUTE_ON = 1

    /** Клавиша Mute просит переключить звук на противоположный. */
    const val MUTE_TOGGLE = 2

    // MARK: - Шкала

    /** Процент в пределах шкалы: палец и состояние не могут увести его за края. */
    fun clamp(percent: Int): Int = if (percent < MIN_PERCENT) MIN_PERCENT
    else if (percent > MAX_PERCENT) MAX_PERCENT else percent

    /**
     * Индекс звукового потока для процента. Округление к ближайшему шагу:
     * у потока на 15 ступеней 50 % — это 8-я, а не 7-я, иначе середина шкалы
     * на телефоне стояла бы ниже середины громкости телевизора.
     */
    fun index(percent: Int, maxIndex: Int): Int {
        if (maxIndex <= 0) return 0
        return (clamp(percent) * maxIndex + MAX_PERCENT / 2) / MAX_PERCENT
    }

    /** Процент для индекса звукового потока: то, что телефон покажет на шкале. */
    fun percent(index: Int, maxIndex: Int): Int {
        if (maxIndex <= 0) return MIN_PERCENT
        val safe = if (index < 0) 0 else if (index > maxIndex) maxIndex else index
        return (safe * MAX_PERCENT + maxIndex / 2) / maxIndex
    }

    // MARK: - Команда связки

    /** Действие для телевизора: «volume:45». */
    fun command(percent: Int): String = COMMAND_PREFIX + clamp(percent)

    /**
     * Разбирает действие «volume:45»; [UNKNOWN], если это не команда громкости.
     * Значение вне шкалы зажимается: «volume:150» — это максимум, а не отказ.
     */
    fun parseCommand(action: String?): Int {
        val text = action?.trim() ?: return UNKNOWN
        if (!text.startsWith(COMMAND_PREFIX)) return UNKNOWN
        val number = text.substring(COMMAND_PREFIX.length).trim().toIntOrNull()
            ?: return UNKNOWN
        return clamp(number)
    }

    // MARK: - Mute

    /**
     * Действие для телевизора: «mute:on» или «mute:off».
     *
     * Отдельная команда, а не «volume:0»: клавиша Mute на телефоне заглушает
     * звук, **не меняя уровня**, поэтому вернуть звук нужно на ту же громкость,
     * которая стояла до нажатия. Уровень для этого телефон не трогает вовсе.
     */
    fun muteCommand(muted: Boolean): String =
        MUTE_PREFIX + if (muted) "on" else "off"

    /**
     * Разбирает действия «mute:on», «mute:off», «mute:toggle»;
     * [UNKNOWN], если это не команда звука. Пустое значение после префикса —
     * тоже переключение: так телефон может слать короткое «mute:».
     */
    fun parseMute(action: String?): Int {
        // Регистр не важен: строка приходит по сети и может быть набрана
        // заглавными — команда от этого не должна неметь.
        val text = action?.trim()?.lowercase() ?: return UNKNOWN
        if (!text.startsWith(MUTE_PREFIX)) return UNKNOWN
        return when (text.substring(MUTE_PREFIX.length).trim()) {
            "on", "1", "true" -> MUTE_ON
            "off", "0", "false" -> MUTE_OFF
            "toggle", "" -> MUTE_TOGGLE
            else -> UNKNOWN
        }
    }
}
