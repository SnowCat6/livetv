// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * После перезагрузки восстанавливает локальные напоминания.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || Intent.ACTION_BOOT_COMPLETED != intent.action) return
        ReminderScheduler.scheduleAll(context)
    }
}
