// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.util.Log

/**
 * План мобильных напоминаний: ближайшие показы избранных передач.
 *
 * Телевизор следит за эфиром живым экраном, потому что он всегда включён
 * вместе с человеком. Телефон такой возможности не имеет: приложение спит, а
 * передача идёт. Поэтому здесь тот же смысл, что и в слежении телевизора, но
 * доставленный будильником — запись ложится в [ReminderStore] с флагом
 * уведомления, [ReminderScheduler] ставит на неё точный пробуждающий будильник,
 * а [ReminderReceiver] поднимает системное уведомление. Работает и при
 * закрытом приложении; после перезагрузки набор восстанавливает `BootReceiver`.
 *
 * План строится по тому же правилу, что и на телевизоре: один показ одной
 * передачи. Ключ — канал, устойчивая основа названия и начало, поэтому
 * повторный выпуск или серия не превращают напоминание во второе.
 *
 * Автор: SnowCat.
 */
internal object PhoneReminders {

    // MARK: - Константы

    private const val TAG = "LiveTvReminder"

    /**
     * Запас до начала. Ноль: телефон уведомляет о самом начале, как и плашка
     * телевизора, а не за пять минут до него.
     */
    private const val LEAD_MINUTES = 0

    // MARK: - Свойства

    /** Подпись последнего построенного плана: без изменения плана диск не трогается. */
    @Volatile
    private var lastPlan = ""

    // MARK: - Публичный интерфейс

    /**
     * Перестраивает набор будильников по избранному и возвращает число
     * намеченных показов. Вызывается с главного потока при старте экрана,
     * после обновления данных, при смене звезды и при переключении настройки.
     *
     * В план попадают только показы, которые ещё не начались и о которых человек
     * не узнавал раньше ([ReminderOnce]). Прежний код брал ближайший показ через
     * `nearestOccurrence`, а при уже идущей передаче переспрашивал «что дальше» —
     * и получал ту же идущую передачу: `programNow` в режиме телевизора смотрит на
     * живые часы и переданный момент игнорирует. Идущий фильм оставался в плане
     * после уведомления, а `triggerAt` ставил будильник «через секунду» — показ
     * объявлялся заново при каждой пересборке плана и при каждом перезапуске
     * приложения. Теперь начало, которое уже наступило, в план не входит вовсе.
     */
    @JvmStatic
    fun sync(context: Context, data: PhoneData, settings: SettingsStore?): Int {
        if (settings != null && !settings.remindersEnabled()) {
            clear(context)
            return 0
        }
        val store = ReminderStore.get(context)
        val registry = store.shownShowings()
        val existing = LinkedHashMap<String, ReminderStore.Reminder>()
        for (reminder in store.notified()) {
            existing[key(reminder.channelId, reminder.title, reminder.startMs)] = reminder
        }
        val now = System.currentTimeMillis()
        val wanted = LinkedHashMap<String, ReminderStore.Reminder>()
        for (title in data.favouriteProgramTitles()) {
            val occurrence = data.nextUpcomingOccurrence(title, now) ?: continue
            val program = occurrence.program
            val signature = ProgramTitleMatcher.programSignature(program.title)
            val channelId = occurrence.channel.id
            val key = key(channelId, program.title, program.startMs)
            if (wanted.containsKey(key)) continue
            if (!ReminderOnce.shouldArm(
                    registry, channelId, signature, program.startMs, LEAD_MINUTES, now
                )
            ) {
                continue
            }
            // Прежняя запись получает те же значения: идентификатор и штамп
            // «сработало» сохраняются, и система не ставит будильник заново там,
            // где он уже стоит.
            val reminder = existing[key] ?: ReminderStore.Reminder()
            reminder.channelId = channelId
            reminder.channelName = PhoneText.channelLabel(occurrence.channel)
            reminder.title = program.title
            reminder.startMs = program.startMs
            reminder.endMs = program.endMs
            reminder.leadMinutes = LEAD_MINUTES
            reminder.asNotification = true
            wanted[key] = reminder
        }
        val plan = StringBuilder()
        for (entry in wanted) {
            plan.append(entry.key).append('=')
                .append(entry.value.channelName).append(';')
        }
        // План не менялся И на диске лежит ровно он — ничего переписывать и
        // переставлять не нужно. Второе условие важно после перезапуска процесса:
        // `lastPlan` живёт в памяти и на свежем процессе пуст, а сработавшая запись
        // остаётся в `reminders_v1` до первой записи — без этого сравнения пустой
        // план на пустом `lastPlan` молча оставлял её висеть в хранилище.
        if (plan.toString() == lastPlan && existing.keys == wanted.keys) return wanted.size
        for (entry in existing) {
            if (!wanted.containsKey(entry.key)) {
                ReminderScheduler.cancel(context, entry.value.id)
            }
        }
        store.putNotified(ArrayList(wanted.values))
        for (reminder in wanted.values) {
            ReminderScheduler.schedule(context, reminder)
        }
        lastPlan = plan.toString()
        Log.i(TAG, "мобильный план напоминаний: ${wanted.size} показов")
        return wanted.size
    }

    /**
     * Переставляет уже намеченные будильники на месте. Нужен там, где план не
     * изменился, а условия доставки — да: право точных будильников человек мог
     * выдать или отозвать, и система держит прежние записи в том окне, в каком
     * их поставили (точное или пятиминутное). [sync] в этом случае молчит: план
     * тот же, диск и так совпадает, а записи остались бы неточными до перезапуска.
     *
     * Запись, чей момент уже упущен ([ReminderScheduler.schedule] её не ставит),
     * из плана убирается: счётчик «Намечено показов» обязан показывать живые
     * будильники, а не записи, которые не всплывут.
     */
    @JvmStatic
    fun rearm(context: Context) {
        val store = ReminderStore.get(context)
        val reminders = store.notified()
        if (reminders.isEmpty()) {
            return
        }
        val kept = ArrayList<ReminderStore.Reminder>()
        for (reminder in reminders) {
            ReminderScheduler.cancel(context, reminder.id)
            if (ReminderScheduler.schedule(context, reminder)) {
                kept.add(reminder)
            }
        }
        if (kept.size != reminders.size) {
            store.putNotified(kept)
            lastPlan = ""
        }
        Log.i(TAG, "будильники переставлены после смены права: " + kept.size)
    }

    /**
     * Снимает все мобильные будильники: их ставит только эта настройка, и
     * выключенная настройка не будит телефон. Ручные напоминания телевизора
     * (записи без флага) не затрагиваются.
     */
    @JvmStatic
    fun clear(context: Context) {
        val store = ReminderStore.get(context)
        val reminders = store.notified()
        if (reminders.isEmpty() && lastPlan.isEmpty()) return
        for (reminder in reminders) {
            ReminderScheduler.cancel(context, reminder.id)
        }
        store.putNotified(emptyList())
        lastPlan = ""
        Log.i(TAG, "мобильные напоминания сняты (${reminders.size})")
    }

    /** Сколько показов намечено: читается с диска, поэтому вызывать редко. */
    @JvmStatic
    fun armedCount(context: Context): Int {
        var count = 0
        for (reminder in ReminderStore.get(context).notified()) {
            if (reminder.isPending()) count++
        }
        return count
    }

    /** Настройки телефона хранят одно решение: включены ли напоминания. */
    @JvmStatic
    fun enabled(settings: SettingsStore?): Boolean =
        settings == null || settings.remindersEnabled()

    // MARK: - Приватные методы

    /** Ключ показа: канал, основа названия и начало — одно и то же событие один раз. */
    private fun key(channelId: Long, title: String?, startMs: Long): String =
        ReminderOnce.key(channelId, ProgramTitleMatcher.programSignature(title), startMs)
}
