// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.text.TextUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * Локальные напоминания о передачах.
 *
 * Хранятся в [SharedPreferences] общего файла настроек. Запись
 * переживает перезапуск; сеть и аккаунт не используются. Отдельного экрана со
 * списком нет: напоминание, поставленное жёлтой клавишей, живёт до конца передачи
 * и убирается само при следующем добавлении.
 *
 * Мобильная версия держит в том же ключе производный набор — ближайшие показы
 * избранных передач, помеченные флагом [Reminder.asNotification]. Он
 * перестраивается целиком по [putNotified], а ручные записи без флага при этом
 * не трогаются: у телефона и телевизора разные файлы настроек, смешать их
 * невозможно, но правило одно — чужую запись не перезаписывать.
 *
 * Второй носитель здесь — реестр объявленных показов ([shownShowings]): он хранит
 * ответ на вопрос «объявляли ли уже начало этой передачи» и переживает перезапуск
 * процесса. Правило живёт в [ReminderOnce], здесь только чтение и запись: на
 * телевизоре реестр сменил множество в памяти активности, которое терялось при
 * каждом снятии приложения фоном, а на телефоне — штамп `firedAt`, который план
 * стирал при каждой пересборке.
 *
 * Автор: SnowCat.
 */
class ReminderStore private constructor(context: Context) {

    // MARK: - Вложенные типы

    /**
     * Модель напоминания о передаче.
     * Поля доступны из Kotlin-расширений напрямую через `@JvmField`.
     *
     * Действие при срабатывании выбирает не напоминание, а общая настройка
     * «Напоминания»: надпись с предложением перехода или автопереключение
     * канала.
     */
    class Reminder {
        @JvmField var id: Long = 0L
        @JvmField var channelId: Long = 0L
        @JvmField var channelName: String = ""
        @JvmField var title: String = ""
        @JvmField var startMs: Long = 0L
        @JvmField var endMs: Long = 0L
        @JvmField var leadMinutes: Int = 5
        @JvmField var firedAt: Long = 0L

        /**
         * Нужен ли этой передаче системный уведомитель, когда приложение не на
         * экране. Флаг ставит мобильная версия: на телевизоре событие показывает
         * только плашку, поэтому запись без флага там такой и остаётся.
         */
        @JvmField var asNotification: Boolean = false

        /**
         * Напоминание ещё не сработало и его передача ещё идёт.
         *
         * Прежнее условие смотрело на начало с часовым запасом, поэтому после
         * перезагрузки будильник вставал и для передачи, кончившейся сорок минут
         * назад: `triggerAt` не умеет смотреть в прошлое и ставит пробуждение на
         * секунду позже. Честный признак живого напоминания — конец передачи, а
         * «объявляли ли уже этот показ» решает реестр [ReminderOnce].
         */
        fun isPending(): Boolean =
            firedAt == 0L && endMs > System.currentTimeMillis()

        /** Момент срабатывания: не раньше текущей секунды. */
        fun triggerAt(): Long =
            maxOf(System.currentTimeMillis() + 1000L, startMs - leadMinutes * 60_000L)
    }

    // MARK: - Свойства

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // MARK: - Чтение

    fun list(): List<Reminder> {
        val raw = try {
            prefs.getString(KEY, "")
        } catch (ignored: Throwable) {
            ""
        } ?: ""
        return parse(raw)
    }

    fun byId(id: Long): Reminder? = list().firstOrNull { it.id == id }

    /** Записи, которые мобильная версия ведёт сама: только они дают уведомление. */
    fun notified(): List<Reminder> = list().filter { it.asNotification }

    // MARK: - Реестр объявленных показов

    /**
     * Показы избранных передач, о начале которых человек уже узнал. Правило
     * «один показ — одно объявление» держит [ReminderOnce], здесь только хранение:
     * реестр переживает перезапуск процесса, снятие звезды и закрытие приложения.
     *
     * Просроченные записи снимаются на чтении, чтобы реестр не рос всю жизнь
     * приложения.
     */
    fun shownShowings(): MutableSet<String> {
        val raw = try {
            prefs.getStringSet(KEY_SHOWN, null)
        } catch (ignored: Throwable) {
            null
        }
        val registry: MutableSet<String> = LinkedHashSet(raw ?: emptySet())
        ReminderOnce.prune(registry, System.currentTimeMillis())
        return registry
    }

    fun putShownShowings(registry: Set<String>) {
        try {
            prefs.edit().putStringSet(KEY_SHOWN, LinkedHashSet(registry)).apply()
        } catch (ignored: Throwable) {
        }
    }

    /** Отмечает показ объявленным: тот же канал, та же передача, то же начало. */
    fun markShown(channelId: Long, signature: String, startMs: Long, endMs: Long) {
        val registry = shownShowings()
        if (ReminderOnce.shown(registry, channelId, signature, startMs)) return
        ReminderOnce.mark(registry, channelId, signature, startMs, endMs)
        putShownShowings(registry)
    }

    /**
     * Забывает показы одной передачи, не трогая чужие: так снятая и снова
     * поставленная звезда или включённая группа объявляет идущий показ заново.
     */
    fun forgetShown(signature: String?) {
        val registry = shownShowings()
        if (ReminderOnce.forgetSignature(registry, signature) == 0) return
        putShownShowings(registry)
    }

    // MARK: - Запись

    fun add(reminder: Reminder?) {
        if (reminder == null || TextUtils.isEmpty(reminder.title)) return
        // Отдельного списка напоминаний в интерфейсе нет, поэтому чистим здесь:
        // передача уже закончилась — запись больше не нужна и копить её незачем.
        val now = System.currentTimeMillis()
        val current = list().filterTo(mutableListOf()) { it.endMs > now }
        for (item in current) {
            if (item.channelId == reminder.channelId
                && item.startMs == reminder.startMs
                && reminder.title.equals(item.title, ignoreCase = true)
            ) return
        }
        reminder.id = System.currentTimeMillis()
        current.add(reminder)
        persist(current)
    }

    /**
     * Заменяет набор мобильных напоминаний целиком, не трогая поставленные
     * вручную: запись без флага уведомления остаётся в хранилище как есть.
     * Новые записи получают идентификатор — тот же порядок, что у [add].
     *
     * Объявленные показы в план не попадают: их не допускает планировщик телефона
     * по правилу [ReminderOnce], а здесь набор пишется как есть.
     */
    fun putNotified(reminders: List<Reminder>) {
        val kept = list().filterTo(mutableListOf()) { !it.asNotification }
        val now = System.currentTimeMillis()
        for (reminder in reminders) {
            reminder.asNotification = true
            if (reminder.id <= 0L) reminder.id = now + kept.size
            kept.add(reminder)
        }
        persist(kept)
    }

    /** Помечает напоминание сработавшим: повторный будильник не ставится. */
    fun markFired(id: Long) {
        val current = list()
        for (reminder in current) {
            if (reminder.id == id) {
                reminder.firedAt = System.currentTimeMillis()
            }
        }
        persist(current)
    }

    fun setPending(id: Long) {
        prefs.edit().putLong(KEY_PENDING, id).commit()
    }

    fun takePending(): Long {
        val id = prefs.getLong(KEY_PENDING, 0L)
        prefs.edit().remove(KEY_PENDING).commit()
        return id
    }

    // MARK: - Приватные методы

    /**
     * Старый JSON-массив остаётся форматом напоминаний: ключ `reminders_v1`
     * и разбор без обязательных полей уже переживают добавление полей.
     * Запись синхронная — напоминание не теряется при выключении телевизора.
     */
    private fun persist(reminders: List<Reminder>) {
        val array = JSONArray()
        try {
            for (r in reminders) {
                val obj = JSONObject()
                obj.put("id", r.id)
                obj.put("channelId", r.channelId)
                obj.put("channelName", r.channelName)
                obj.put("title", r.title)
                obj.put("startMs", r.startMs)
                obj.put("endMs", r.endMs)
                obj.put("leadMinutes", r.leadMinutes)
                obj.put("firedAt", r.firedAt)
                obj.put("notify", r.asNotification)
                array.put(obj)
            }
        } catch (_: Throwable) {
            return
        }
        prefs.edit().putString(KEY, array.toString()).commit()
    }

    // MARK: - Компаньон

    companion object {
        private const val PREFS: String = SettingsStore.PREFS
        private const val KEY = "reminders_v1"
        private const val KEY_PENDING = "reminder_pending_id"

        /** Реестр объявленных показов ([ReminderOnce]): канал, передача, начало и конец. */
        private const val KEY_SHOWN = "shown_showings_v1"

        @Volatile
        private var instance: ReminderStore? = null

        @JvmStatic
        @Synchronized
        fun get(context: Context): ReminderStore {
            return instance ?: ReminderStore(context).also { instance = it }
        }

        /** Разбор JSON-массива (общий для legacy и Rust-ответа). */
        private fun parse(raw: String): List<Reminder> {
            val result = mutableListOf<Reminder>()
            if (TextUtils.isEmpty(raw)) return result
            try {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue

                    val r = Reminder()
                    r.id = obj.optLong("id")
                    r.channelId = obj.optLong("channelId")
                    r.channelName = JsonText.value(obj.optString("channelName"))
                    r.title = JsonText.value(obj.optString("title"))
                    r.startMs = obj.optLong("startMs")
                    r.endMs = obj.optLong("endMs")
                    r.leadMinutes = obj.optInt("leadMinutes", 5)
                    // Поле "action" из старых файлов игнорируется: режим
                    // «надпись или переключать» задаёт общая настройка.
                    r.firedAt = obj.optLong("firedAt")
                    // Флаг появился в 1.9 вместе с мобильными уведомлениями:
                    // старые файлы читаются как «уведомление не нужно».
                    r.asNotification = obj.optBoolean("notify", false)
                    result.add(r)
                }
            } catch (_: Throwable) {
            }
            result.sortBy { it.startMs }
            return result
        }
    }
}
