// MainActivityLinkKeys.kt — нажатия с телефона входят в ту же шину клавиш,
// что и нажатия настоящего пульта.
// Автор: SnowCat.

package ru.vpro.android.livetv

import android.os.SystemClock
import android.view.KeyEvent

/**
 * Клавиши связки телефон → телевизор.
 *
 * Раньше команда с телефона шла своим путём: buildLinkCommand разбирал строку
 * действия и звал нужную функцию напрямую. Поведение от этого расходилось с
 * пультом: телефон открывал окно даже когда на экране была открыта панель, не
 * учитывал удержание OK, не попадал в ветки маршрутизатора, которые зависят от
 * состояния экрана.
 *
 * Теперь команда превращается в обычное нажатие и уходит в
 * MainActivity.dispatchKeyEvent — тот же вход, через который проходит пульт и
 * клавиатура. Приложение не различает, чем нажали: экранные ветки получают
 * одинаковый KeyEvent и ведут себя одинаково.
 */
internal object LinkKeys {

    /**
     * Какая клавиша пульта соответствует действию связки.
     *
     * Соответствие намеренно повторяет пульт телевизора: GUIDE в этом
     * приложении открывает список каналов, поэтому программа передач висит на
     * OK, как и на настоящем пульте.
     */
    fun keyCodeFor(action: String?): Int = when (action) {
        // Стрелки креста — ровно те же коды, что присылает пульт телевизора:
        // на главном экране они переключают канал, в списке и панелях листают
        // строки. Если слать CH±, список с телефона не листался бы, а пультом
        // листался — это и было расхождением.
        "up", "channel_up" -> KeyEvent.KEYCODE_DPAD_UP
        "down", "channel_down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
        "back", "close" -> KeyEvent.KEYCODE_BACK
        "info" -> KeyEvent.KEYCODE_INFO
        // GUIDE в этом приложении открывает список каналов — так же, как на
        // настоящем пульте. Программа передач висит на OK.
        "guide", "open_guide" -> KeyEvent.KEYCODE_GUIDE
        "last" -> KeyEvent.KEYCODE_LAST_CHANNEL
        "open_list", "red" -> KeyEvent.KEYCODE_PROG_RED
        "favourite", "green" -> KeyEvent.KEYCODE_PROG_GREEN
        // «audio» — та же жёлтая клавиша. Пульт телефона в мобильной версии
        // больше не шлёт её: там эта кнопка открывает громкость телевизора
        // (PhoneActivity + PhoneVolumePanel). Отдельный экран пульта
        // (TvLinkActivity) по-прежнему переключает дорожку, поэтому действие
        // остаётся рабочим и означает ровно то, что означало.
        "audio", "audio_track", "yellow" -> KeyEvent.KEYCODE_PROG_YELLOW
        "subtitles", "blue" -> KeyEvent.KEYCODE_CAPTIONS
        else -> KeyEvent.KEYCODE_UNKNOWN
    }
}

/**
 * Нажимает клавишу так, как это сделал бы пульт: сначала нажатие, потом
 * отдача. OK проходит обычный путь удержания — короткое касание на телефоне
 * остаётся коротким OK и не превращается в ★.
 *
 * Возвращает true, если нажатие обработано приложением.
 */
internal fun MainActivity.injectRemoteKey(keyCode: Int): Boolean {
    if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
        return false
    }
    val now = SystemClock.uptimeMillis()
    val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
    val handledDown = dispatchKeyEvent(down)
    val up = KeyEvent(now, now + 40L, KeyEvent.ACTION_UP, keyCode, 0)
    val handledUp = dispatchKeyEvent(up)
    return handledDown || handledUp
}

/**
 * Набор номера канала с телефона — те же цифры, что и на пульте: телевизор
 * показывает ввод на экране и применяет его по OK. Отдельного «перейти на
 * номер» пути больше нет, поэтому набор ведёт себя как пультовой.
 */
internal fun MainActivity.injectChannelNumber(value: String): Boolean {
    var handled = false
    for (symbol in value.trim()) {
        if (!symbol.isDigit()) continue
        val keyCode = KeyEvent.KEYCODE_0 + (symbol - '0')
        handled = injectRemoteKey(keyCode) || handled
    }
    // OK применяет набранное: в маршрутизаторе это та же ветка, что и у пульта.
    injectRemoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
    return handled
}
