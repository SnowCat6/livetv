// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.provider.Settings
import android.util.Log

/**
 * Системные адреса вокруг озвучки и напоминаний.
 *
 * Шторка настроек не может снять системные ограничения сама: право на
 * уведомления, точные будильники и выбор голосового движка живут в системных
 * настройках. Здесь собрано то, чего нет в SDK как публичной константы, —
 * действие экрана выбора движка, ключ настройки, по которому этот выбор
 * меняется, и адрес приложения на экране точных будильников; сами состояния
 * читаются там, где они живут ([ReminderNotifier],
 * [ReminderScheduler], [VoiceAnnouncer]) — так у каждого предела один читатель,
 * а не второй снимок, который может разойтись с первым.
 *
 * Автор: SnowCat.
 */
internal object PhoneSystemState {

    // MARK: - Константы

    /**
     * Экран выбора голосового движка. Публичной константы action в SDK нет —
     * с Android 14 ACTION_IMPORT_TTS_SETTINGS из списка убрали, а сам экран
     * живёт по старому действию настроек. Проверяется по packageManager, и если
     * прошивка его не даёт, шторка ведёт в сведения о приложении.
     */
    private const val SPEECH_SETTINGS_ACTION = "com.android.settings.TTS_SETTINGS"

    /** Системная настройка выбранного голосового движка; меняется в экране TTS. */
    private const val TTS_SYNTH_SETTING = Settings.Secure.TTS_DEFAULT_SYNTH

    // MARK: - Публичные методы

    /** Системный экран выбранного голосового движка; action для перехода шторки. */
    @JvmStatic
    fun speechSettingsAction(): String = SPEECH_SETTINGS_ACTION

    /** Настройка системы, по которой стоит следить: выбор голосового движка. */
    @JvmStatic
    fun speechSettingName(): String = TTS_SYNTH_SETTING

    /**
     * Адрес приложения на системном экране точных будильников.
     *
     * Действия REQUEST_SCHEDULE_EXACT_ALARM самого по себе мало: без data
     * система открывает список приложений, а имя пакета в extra не читает —
     * пакет берётся только из data URI `package:<имя>`. Имя не константа: у
     * семейства четыре сборки (`…livetv.tv`, `…livetv.mobile`, базовый
     * `…livetv` у универсальной и `…livetv.debug`), и адрес своей сборки
     * знает только живой процесс — он и передаёт сюда packageName.
     */
    @JvmStatic
    fun exactAlarmLink(packageName: String): String = "package:$packageName"
}

/**
 * Слушатель системного выбора голосового движка.
 *
 * Право уведомлений и точные будильники система не даёт наблюдать напрямую —
 * они меняются, пока человек в системном экране, а возвращаются к шторке через
 * `onResume`, где состояние снимается заново. Выбор TTS-движка меняется и при
 * живом экране, поэтому на него ставится ContentObserver: он будит перечитывание
 * ограничений без опроса по таймеру.
 *
 * Автор: SnowCat.
 */
internal class PhoneSystemWatcher(
    context: Context,
    handler: Handler,
    private val onChange: () -> Unit
) {

    // MARK: - Свойства

    private val app: Context = context.applicationContext

    private val uri = Settings.Secure.getUriFor(PhoneSystemState.speechSettingName())

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            Log.i("LiveTvPhone", "СИСТЕМА: изменился голосовой движок")
            onChange()
        }
    }

    private var listening = false

    // MARK: - Публичные методы

    /** Подписывается на изменения; повторный вызов ничего не добавляет. */
    fun start() {
        if (listening) {
            return
        }
        listening = true
        try {
            app.contentResolver.registerContentObserver(uri, false, observer)
        } catch (t: Throwable) {
            listening = false
            Log.w("LiveTvPhone", "на движок не подписаться: " + t.message)
        }
    }

    /** Отписывается: слушатель нужен, пока экран жив. */
    fun stop() {
        if (!listening) {
            return
        }
        listening = false
        try {
            app.contentResolver.unregisterContentObserver(observer)
        } catch (t: Throwable) {
            Log.w("LiveTvPhone", "от движка не отписаться: " + t.message)
        }
    }
}
