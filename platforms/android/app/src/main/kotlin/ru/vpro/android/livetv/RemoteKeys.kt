// RemoteKeys.kt — единый словарь клавиш переключения телепрограммы
// Автор: SnowCat

package ru.vpro.android.livetv

import android.view.KeyEvent

/**
 * Клавиши пульта, относящиеся к выбору телепрограммы, в одном месте.
 *
 * Правила поведения едины для главного экрана, всех окон и команд с телефона:
 *
 *  • пока идёт вывод теле- или радиопередачи, клавиши каналов переключают эфир
 *    из любого окна — список каналов, программа передач, настройка, «О
 *    программе» и диагностика их не глушат; по самим окнам листают стрелки;
 *  • во время полёта игры эфир заглушён, поэтому клавиши каналов телепрограмму
 *    не меняют: сцене отдаём навигацию игры, остальное гасим.
 */
object ChannelKeys {

    /** Шаг CH+/CH−: −1 к каналу с меньшим номером, +1 с большим, 0 — клавиша не каналная.  */
    fun channelStep(keyCode: Int): Int {
        return when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> -1
            KeyEvent.KEYCODE_CHANNEL_DOWN -> 1
            else -> 0
        }
    }

    /** Тот же шаг стрелками: на главном экране ↑/↓ исторически переключают канал.  */
    fun arrowStep(keyCode: Int): Int {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> 0
        }
    }

    /** Шаг по каналам; стрелки считаются каналами только там, где нет окна со списком.  */
    fun step(keyCode: Int, arrowsAsChannels: Boolean): Int {
        val byChannel = channelStep(keyCode)
        return if (byChannel != 0 || !arrowsAsChannels) byChannel else arrowStep(keyCode)
    }

    /** Кнопка «последний канал» — тоже переключение телепрограммы, а не навигация.  */
    fun isPreviousChannel(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_LAST_CHANNEL
    }
}

/**
 * Контракт боковой панели, которой пульт отдаёт клавиши до маршрутизатора
 * каналов. Навигацию панели знают сами, а клавиши канала — нет: их разбирает
 * единый маршрутизатор, поэтому панель обязана вернуть false на чужой клавише.
 */
interface RemotePanel {

    /** Открыта ли панель прямо сейчас.  */
    fun isOpen(): Boolean

    /** True — панель взяла клавишу себе; false — клавиша свободна.  */
    fun handleKey(keyCode: Int, repeatCount: Int): Boolean
}
