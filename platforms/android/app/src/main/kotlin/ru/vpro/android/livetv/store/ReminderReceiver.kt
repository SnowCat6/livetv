// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Приём сработавшего напоминания.
 *
 * Доставка зависит от того, как запись поставлена. Напоминание, заведённое
 * вручную на телевизоре, уходит живому экрану через [ReminderBus]; мобильная
 * версия помечает свои записи флагом уведомления, и тогда оно поднимается ещё
 * и системным уведомлением — с работающим приложением и без него.
 *
 * Приёмник отвечает и за то, что показ объявляется ровно один раз: штамп
 * «сработало» на записи и отметка показа в реестре [ReminderOnce] ставятся до
 * доставки, а повторный будильник по тому же показу — leftover после
 * перезагрузки, перестановка плана или чужой путь — гасится молча.
 *
 * Автор: SnowCat.
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_ID, 0L)
        val store = ReminderStore.get(context)
        val reminder = store.byId(id) ?: return
        // Одно срабатывание — одно объявление. Запись уже имеет штамп
        // «сработало» — значит, её разбудили второй раз: leftover-будильник после
        // перезагрузки, повторная перестановка плана или чужой путь доставки.
        // Молчание здесь и есть обещание «уведомление на передачу одно».
        if (reminder.firedAt != 0L) {
            Log.i("LiveTvReminder", "повторный будильник по объявленному показу: ${reminder.title}")
            return
        }
        val signature = ProgramTitleMatcher.programSignature(reminder.title)
        if (ReminderOnce.shown(store.shownShowings(), reminder.channelId, signature, reminder.startMs)) {
            // О начале этого показа человек уже узнал — например, телевизор сам
            // предложил перейти на канал по плашке. Запись гасится, чтобы
            // будильник не всплывал в следующем процессе.
            store.markFired(id)
            Log.i("LiveTvReminder", "показ уже объявлен, уведомление не ставится: ${reminder.title}")
            return
        }
        store.markFired(id)
        Log.i("LiveTvReminder", "сработало: ${reminder.title}")
        if (reminder.asNotification) {
            // В реестр показ попадает только объявление самого начала: мобильная
            // запись будит ровно к старту передачи. Ручное напоминание телевизора
            // (жёлтая клавиша) срабатывает за пять минут до неё и своим ранним
            // знаком не должно лишать передачу реакции, которая следит за эфиром.
            store.markShown(reminder.channelId, signature, reminder.startMs, reminder.endMs)
            // Флаг бывает только у мобильных записей: телевизор сюда не
            // доходит, и его поведение — одна плашка на экране — не меняется.
            // Демонстрационной программа остаётся, пока телефон не получает
            // сетку с телевизора: список каналов из iptv-org сам по себе
            // передач не касается.
            val demo = !PhoneData.get(context).isTvBacked()
            ReminderNotifier.post(context, reminder, demo)
        }
        ReminderBus.deliver(context, reminder)
    }
}
