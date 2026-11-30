// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context

/**
 * Подписи режима напоминаний: короткое значение строки настроек, пояснение ко
 * второй строке и текст плашки после переключения.
 *
 * Режим один, а показывают его два экрана — полная панель настроек и правая
 * панель. Тексты собраны здесь, чтобы формулировки не разъезжались.
 *
 * Автор: SnowCat.
 */
internal object ReminderModeLabel {

    /** Что выбрано: только надпись или автопереключение канала. */
    @JvmStatic
    fun value(context: Context, remindersEnabled: Boolean): String = context.getString(
        if (remindersEnabled)
            R.string.settings_reminders_mode_notice
        else
            R.string.settings_reminders_mode_switch
    )

    /** Пояснение второй строкой: что произойдёт при начале передачи. */
    @JvmStatic
    fun sub(context: Context, remindersEnabled: Boolean): String = context.getString(
        if (remindersEnabled)
            R.string.settings_reminders_sub_notice
        else
            R.string.settings_reminders_sub_switch
    )

    /** Плашка после переключения: человек видит, что теперь будет. */
    @JvmStatic
    fun chip(context: Context, remindersEnabled: Boolean): String = context.getString(
        if (remindersEnabled)
            R.string.settings_reminders_on
        else
            R.string.settings_reminders_off
    )

    // MARK: - Озвучивание голосом

    /** Значение строки «Объявлять голосом»: вкл/выкл или «движка нет». */
    @JvmStatic
    fun voiceValue(context: Context, enabled: Boolean, enginePresent: Boolean): String =
        context.getString(
            when {
                !enginePresent -> R.string.settings_voice_no_engine
                enabled -> R.string.settings_on
                else -> R.string.settings_off
            }
        )

    /** Пояснение второй строкой: что прозвучит в начале передачи. */
    @JvmStatic
    fun voiceSub(context: Context, enabled: Boolean, enginePresent: Boolean): String =
        context.getString(
            if (!enginePresent) R.string.settings_voice_sub_no_engine
            else if (enabled) R.string.settings_voice_sub_on
            else R.string.settings_voice_sub_off
        )

    /** Плашка после переключения, с учётом наличия системного движка. */
    @JvmStatic
    fun voiceChip(context: Context, enabled: Boolean, enginePresent: Boolean): String =
        context.getString(
            when {
                !enginePresent -> R.string.settings_voice_chip_no_engine
                enabled -> R.string.settings_voice_chip_on
                else -> R.string.settings_voice_chip_off
            }
        )
}
