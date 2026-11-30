// Автор: SnowCat.
package ru.vpro.android.livetv

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.util.Log

/**
 * Системное уведомление о начале избранной телепередачи.
 *
 * Нужно только мобильной версии: на телевизоре то же событие остаётся плашкой
 * на экране, и этот класс там не вызывается — право `POST_NOTIFICATIONS` в
 * телевизионном манифесте не заявлено. Уведомление ставит `ReminderReceiver`,
 * когда будильник сработал, а приложения нет на экране: другого канала связи с
 * человеком в фоне у телефона нет.
 *
 * Озвучивание имени передачи здесь невозможно: синтез речи поднимается
 * сервисом, а время жизни приёмника вещателя на это не рассчитано. Голосом
 * передачу называет живой экран — `PhoneActivity`.
 *
 * Автор: SnowCat.
 */
internal object ReminderNotifier {

    // MARK: - Константы

    private const val CHANNEL = "favourites"
    private const val GROUP = "favourites"
    private const val REQUEST = 0x4611

    // MARK: - Публичный интерфейс

    /**
     * Показывает уведомление о начале передачи. Молча выходит, если система
     * запретила уведомления или сервис недоступен: будильник уже помечен
     * сработавшим, поэтому повторного вызова не будет.
     */
    @JvmStatic
    fun post(context: Context, reminder: ReminderStore.Reminder?, demoData: Boolean) {
        if (reminder == null) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return
        createChannel(manager, context)
        val title = context.getString(R.string.notification_started_title)
        val text = context.getString(
            R.string.notification_started_text,
            if (TextUtils.isEmpty(reminder.title))
                context.getString(R.string.channel_generic) else reminder.title,
            if (TextUtils.isEmpty(reminder.channelName))
                context.getString(R.string.channel_not_selected) else reminder.channelName
        )
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(context, CHANNEL)
        else
            @Suppress("DEPRECATION") Notification.Builder(context)
        builder.setContentTitle(title)
            .setContentText(text)
            // В раскрытой карточке заголовок система печатает сама, поэтому в
            // bigText только строка передачи: иначе «Передача началась»
            // читалось бы дважды.
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_stat_livetv)
            .setColor(PhoneUi.ACCENT)
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setWhen(reminder.startMs)
            .setShowWhen(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(launchIntent(context))
        if (demoData) {
            // Программа на телефоне демонстрационная, пока телевизор не
            // подключён: источник подписан прямо в уведомлении. Та же метка
            // уже стоит в сетке передач, нового текста не заводим.
            builder.setSubText(context.getString(R.string.phone_guide_demo))
        }
        try {
            manager.notify(reminder.title.hashCode(), builder.build())
            Log.i("LiveTvReminder", "уведомление: ${reminder.title}")
        } catch (e: Throwable) {
            Log.w("LiveTvReminder", "уведомление не показано: ${e.message}")
        }
    }

    /** Разрешено ли приложению показывать уведомления. */
    @JvmStatic
    fun allowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 24) return true
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return false
        return try {
            manager.areNotificationsEnabled()
        } catch (e: Throwable) {
            true
        }
    }

    /**
     * Нужно ли спросить системное право. До Android 13 уведомлений просят
     * не спрашивать: право выдаётся при установке.
     */
    @JvmStatic
    fun needsPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && permissionMissing(context)

    @JvmStatic
    fun permissionName(): String = Manifest.permission.POST_NOTIFICATIONS

    // MARK: - Приватные методы

    private fun permissionMissing(context: Context): Boolean = try {
        context.checkSelfPermission(permissionName()) != PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    /**
     * Метит уведомление и уводит в приложение. Цель берётся из лончера, а не
     * из имени активности: в телевизионной и мобильной сборках экраны разные,
     * а код один.
     */
    private fun launchIntent(context: Context): PendingIntent? {
        val launch = try {
            context.packageManager.getLaunchIntentForPackage(context.packageName)
        } catch (e: Throwable) {
            null
        } ?: return null
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return try {
            PendingIntent.getActivity(context, REQUEST, launch, flags)
        } catch (e: Throwable) {
            null
        }
    }

    /**
     * Канал уведомлений: создаётся один раз и переживает перезапуск, потому
     * что система хранит его сама. Важность по умолчанию — карточка видна на
     * экране и звучит, пока человек не изменил настройку в системе.
     */
    private fun createChannel(manager: NotificationManager, context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            if (manager.getNotificationChannel(CHANNEL) != null) return
            val channel = NotificationChannel(
                CHANNEL,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            channel.description = context.getString(R.string.notification_channel_desc)
            channel.setShowBadge(true)
            manager.createNotificationChannel(channel)
        } catch (e: Throwable) {
            Log.w("LiveTvReminder", "канал уведомлений не создан: ${e.message}")
        }
    }
}
