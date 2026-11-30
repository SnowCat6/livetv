// Автор: SnowCat.
package ru.vpro.android.livetv

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Постановка и отмена локальных будильников напоминаний.
 *
 * Точный будильник используется там, где система его разрешает; иначе —
 * неточное окно. Приложение не обещает разбудить выключенный телевизор.
 *
 * Автор: SnowCat.
 */
internal object ReminderScheduler {

    // MARK: - Константы

    const val ACTION: String = "ru.vpro.android.livetv.REMINDER"
    const val EXTRA_ID: String = "reminder_id"

    // MARK: - Публичный интерфейс

    /**
     * Разрешено ли приложению ставить точные будильники. До Android 12 право
     * выдаётся установкой, поэтому отказ возможен только на 12 и новее. Здесь же
     * берёт ответ и [schedule]: настройка и планировщик смотрят на один разбор,
     * а не считывают право двумя местами по-разному.
     */
    @JvmStatic
    fun exactAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) {
            return true
        }
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        return try {
            manager.canScheduleExactAlarms()
        } catch (e: Throwable) {
            false
        }
    }

    @JvmStatic
    fun scheduleAll(context: Context) {
        val store = ReminderStore.get(context)
        for (reminder in store.list()) {
            if (reminder.isPending()) {
                schedule(context, reminder)
            }
        }
    }

    /**
     * Ставит будильник по записи и отвечает, поставлен ли он: `false` означает, что
     * объявление по этой записи уже случилось либо его момент упущен, и планировщик
     * телефона убирает такую запись из плана, чтобы счётчик показов не врал.
     */
    @JvmStatic
    fun schedule(context: Context, reminder: ReminderStore.Reminder?): Boolean {
        if (reminder == null || reminder.firedAt != 0L) return false
        val now = System.currentTimeMillis()
        val trigger = when {
            // Мобильная запись будит ровно к началу. Момент упущен дальше, чем на
            // [ReminderOnce.LATE_GRACE_MS], — будить незачем: передача уже идёт, и
            // человек видит её на экране. Прежний код в этом случае ставил
            // пробуждение «через секунду» (triggerAt не умеет смотреть в прошлое),
            // и одна передача объявлялась столько раз, сколько раз за вечер
            // пересобирался план или перезапускалось приложение.
            reminder.asNotification -> {
                val delay = ReminderOnce.armDelayMs(
                    reminder.startMs, reminder.leadMinutes, now
                )
                if (delay < 0L) {
                    Log.i(
                        "LiveTvReminder",
                        "будильник не ставится: показ «" + reminder.title + "» начат " +
                            (now - reminder.startMs) / 1000L + " с назад"
                    )
                    return false
                }
                ReminderOnce.triggerMs(delay, now)
            }
            // Ручное напоминание телевизора (жёлтая клавиша) живёт до конца
            // передачи и ставится с опережением: здесь запоздавший вызов — норма.
            else -> reminder.triggerAt()
        }
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        val pending = pendingIntent(context, reminder.id)
        try {
            when {
                !exactAllowed(context) ->
                    manager.setWindow(
                        AlarmManager.RTC_WAKEUP, trigger,
                        5L * 60L * 1000L, pending
                    )
                Build.VERSION.SDK_INT >= 23 ->
                    manager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, trigger, pending
                    )
                else ->
                    manager.setExact(AlarmManager.RTC_WAKEUP, trigger, pending)
            }
            Log.i(
                "LiveTvReminder",
                "напоминание ${reminder.id} на ${reminder.startMs}, trigger=$trigger"
            )
            return true
        } catch (e: Throwable) {
            Log.w("LiveTvReminder", "будильник не поставлен: ${e.message}")
            return false
        }
    }

    @JvmStatic
    fun cancel(context: Context, id: Long) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return
        manager.cancel(pendingIntent(context, id))
    }

    // MARK: - Приватные методы

    private fun pendingIntent(context: Context, id: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION
            putExtra(EXTRA_ID, id)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(
            context, (id and 0x7FFFFFFFL).toInt(), intent, flags
        )
    }
}
