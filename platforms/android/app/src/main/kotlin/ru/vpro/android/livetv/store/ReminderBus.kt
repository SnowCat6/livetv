// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context

/**
 * Доставка сработавшего напоминания живому экрану.
 *
 * Если приложение не активно, событие сохраняется и показывается при
 * следующем возврате. На телевизоре это единственная доставка: фоновой службы
 * и системных уведомлений у ТВ-сборки нет. Мобильная версия к ней добавляет
 * уведомление — его ставит [ReminderReceiver] по флагу записи, а не шина,
 * поэтому телевизионное поведение остаётся как было.
 *
 * Автор: SnowCat.
 */
internal object ReminderBus {

    /** Приёмник сработавшего напоминания. */
    interface Listener {
        fun onReminder(reminder: ReminderStore.Reminder)
    }

    // MARK: - Состояние

    private var listener: Listener? = null

    // MARK: - Публичный интерфейс

    @JvmStatic
    fun setListener(value: Listener?) {
        listener = value
    }

    @JvmStatic
    fun clearListener() {
        listener = null
    }

    @JvmStatic
    fun deliver(context: Context, reminder: ReminderStore.Reminder?) {
        if (reminder == null) return
        val target = listener
        if (target != null) {
            target.onReminder(reminder)
        } else {
            ReminderStore.get(context).setPending(reminder.id)
        }
    }

    @JvmStatic
    fun deliverPending(context: Context, target: Listener?) {
        if (target == null) return
        val store = ReminderStore.get(context)
        val id = store.takePending()
        if (id <= 0L) return
        val reminder = store.byId(id) ?: return
        // Возврат из фона не должен поднимать объявление о передаче, которая уже
        // кончилась, пока приложение не смотрел на экран.
        if (reminder.endMs <= System.currentTimeMillis()) return
        target.onReminder(reminder)
    }
}
