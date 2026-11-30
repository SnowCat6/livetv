// Автор: SnowCat.
package ru.vpro.android.livetv

import android.view.KeyEvent

/**
 * Клавиша пульта в том виде, в каком её видят потребители.
 *
 * [event] — исходное событие; коды в нём уже приведены к клавише пульта, поэтому
 * потребитель работает с ним как с обычным нажатием пульта и не знает, чем
 * нажали на самом деле.
 */
internal class RemoteKey(
    val keyCode: Int,
    val repeatCount: Int,
    val scanCode: Int,
    val source: Source,
    val event: KeyEvent
) {
    /** Откуда пришло нажатие: с пульта, с клавиатуры или неважно. */
    enum class Source { REMOTE, KEYBOARD, UNKNOWN }
}

/**
 * Локальная шина клавиш: единственный вход нажатий и список потребителей.
 *
 * Клавиши приходят из двух разных мест — пульт и клавиатура компьютера
 * (эмулятор, USB-клавиатура на телевизоре), — и у них разные коды: Backspace
 * это `DEL`, NumPad Enter — `NUMPAD_ENTER`. Если каждый экран станет разбирать
 * это сам, клавиатура и пульт разъедутся: где-то Enter сработает, где-то нет.
 *
 * Поэтому нажатие сначала приводится к одному виду в [normalize], затем
 * публикуется в шину, а потребители получают уже «клавишу пульта».
 *
 * Потребители опрашиваются в порядке подписки; первый, кто вернул `true`,
 * забирает нажатие.
 *
 * Автор: SnowCat.
 */
internal object RemoteKeyBus {

    /** Потребитель нажатий: возвращает true, если нажатие обработано. */
    internal interface Consumer {
        fun onRemoteKey(key: RemoteKey): Boolean
    }

    private val consumers = ArrayList<Consumer>()

    /** Подписка идёт с главного потока: клавиши приходят только туда. */
    fun subscribe(consumer: Consumer) {
        if (!consumers.contains(consumer)) {
            consumers.add(consumer)
        }
    }

    fun unsubscribe(consumer: Consumer) {
        consumers.remove(consumer)
    }

    /**
     * Публикует нажатие. Возвращает true, если его забрал потребитель;
     * false — нажатие остаётся системе.
     */
    fun publish(key: RemoteKey): Boolean {
        // Копия: потребитель вправе снять подписку внутри обработки.
        val snapshot = ArrayList(consumers)
        for (consumer in snapshot) {
            if (consumer.onRemoteKey(key)) {
                return true
            }
        }
        return false
    }

    /**
     * Приводит нажатие к клавише пульта.
     *
     *  * `ESCAPE` — Back;
     *  * `DEL` (Backspace) и `FORWARD_DEL` (`Delete`) — тоже Back: на macOS
     *    сам Esc забирает окно эмулятора и до Android не доходит вовсе, так что
     *    Backspace остаётся единственной клавишей выхода с клавиатуры;
     *  * `NUMPAD_ENTER` — `ENTER`: по смыслу то же подтверждение.
     *
     * Стрелки и обычный Enter пульт и клавиатура присылают одинаково, им
     * перевод не нужен.
     */
    fun normalize(event: KeyEvent): RemoteKey {
        val code = event.getKeyCode()
        val mapped: Int
        val source: RemoteKey.Source
        var result = event
        when (code) {
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                mapped = KeyEvent.KEYCODE_BACK
                source = RemoteKey.Source.KEYBOARD
            }
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                mapped = KeyEvent.KEYCODE_ENTER
                source = RemoteKey.Source.KEYBOARD
            }
            else -> {
                mapped = code
                source = if (event.getScanCode() != 0)
                    RemoteKey.Source.REMOTE else RemoteKey.Source.UNKNOWN
            }
        }
        if (mapped != code) {
            result = KeyEvent(
                event.getDownTime(), event.getEventTime(), event.getAction(), mapped, 0
            )
        }
        return RemoteKey(mapped, result.getRepeatCount(), result.getScanCode(), source, result)
    }
}
