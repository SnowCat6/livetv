// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Форматирование времени и подписей мобильных экранов.
 *
 * Одни и те же правила нужны списку каналов, программе передач, избранному
 * и экрану эфира. Форматтеры времени живут в [TvApi], а здесь только
 * склейка: диапазон, остаток, ход передачи и подпись канала.
 */
internal object PhoneText {

    @JvmStatic
    fun timeRange(program: TvApi.Program?): String {
        if (program == null) return ""
        return TvApi.time(program.startMs) + "\u2013" + TvApi.time(program.endMs)
    }

    /**
     * Подпись канала в строке списка — только имя: одиночная цифра номера из
     * списков убрана, номер остаётся частью названия, если провайдер прислал
     * его вместе с ним. Служебное слово `null` из разбора JSON в подписи не
     * показывается: канал без имени — это пустая подпись, а не «null».
     */
    @JvmStatic
    fun channelLabel(channel: TvApi.Channel?): String {
        if (channel == null) return ""
        return sanitize(channel.name)
    }

    /**
     * Значение поля, которое можно показать: пустое и служебное слово `null`
     * из разбора JSON дают пустую строку. Экран печатает пустоту, а не слово:
     * отсутствие данных не должно читаться как название.
     *
     * Правило «что считать отсутствием» живёт одно — в [JsonText]; здесь только
     * второй рубеж для того, что уже лежит в кэше или в снимке прошлой сборки.
     */
    @JvmStatic
    fun sanitize(raw: String?): String = JsonText.value(raw)

    /** Есть ли у подписи содержательное значение — то, что показывается зрителю. */
    @JvmStatic
    fun hasText(raw: String?): Boolean = JsonText.present(raw)

    /**
     * Название для TalkBack: значение плюс диапазон времени. Пустая подпись не
     * оставляет в описании одиночную точку: экран доступа не должен читать
     * «точка» там, где данных нет.
     */
    @JvmStatic
    fun speakTitle(title: String?, timeRange: String): String {
        val name = sanitize(title)
        if (name.isEmpty()) return timeRange
        if (timeRange.isEmpty()) return name
        return "$name. $timeRange"
    }

    /** Короткая длительность: «8 мин», «1 ч 20 мин». */
    @JvmStatic
    fun duration(context: Context, millis: Long): String {
        val minutes = max(1L, (abs(millis.toDouble()) / 60000.0).roundToLong())
        val hours = minutes / 60L
        val rest = minutes % 60L
        if (hours > 0L) {
            val hourPart = "$hours ${context.getString(R.string.schedule_unit_hours)}"
            if (rest == 0L) return hourPart
            return "$hourPart $rest ${context.getString(R.string.schedule_unit_minutes)}"
        }
        return "$minutes ${context.getString(R.string.schedule_unit_minutes)}"
    }

    /** Подпись под остатком: «До конца», «До начала» или «Закончилась». */
    @JvmStatic
    fun countdownLabel(context: Context, program: TvApi.Program?, nowMs: Long): String {
        if (program == null) return ""
        if (nowMs < program.startMs) return context.getString(R.string.phone_countdown_start)
        if (nowMs >= program.endMs) return context.getString(R.string.schedule_ended)
        return context.getString(R.string.phone_countdown_left)
    }

    /** Крупное значение остатка; для закончившейся передачи — пусто. */
    @JvmStatic
    fun countdownValue(context: Context, program: TvApi.Program?, nowMs: Long): String {
        if (program == null) return ""
        if (nowMs < program.startMs) return duration(context, program.startMs - nowMs)
        if (nowMs >= program.endMs) return ""
        return duration(context, program.endMs - nowMs)
    }

    @JvmStatic
    fun progress(program: TvApi.Program?, nowMs: Long): Float {
        if (program == null || program.endMs <= program.startMs) return 0f
        val value = (nowMs - program.startMs).toFloat() / (program.endMs - program.startMs).toFloat()
        return max(0f, min(1f, value))
    }

    /** Вторая строка списка каналов: передача и остаток. */
    @JvmStatic
    fun nowLine(
        context: Context, data: PhoneData?, channel: TvApi.Channel?,
        nowMs: Long
    ): String {
        if (channel == null || data == null) return ""
        val now = data.programNow(channel.id, nowMs) ?: return context.getString(R.string.stage_no_program)
        val title = sanitize(now.title)
        // У передачи без названия подписи нет: пустая строка честнее служебного
        // слова из разбора данных.
        if (title.isEmpty()) return ""
        val line = StringBuilder(title)
        line.append(" \u00B7 ").append(countdownLabel(context, now, nowMs))
        val value = countdownValue(context, now, nowMs)
        if (value.isNotEmpty()) {
            line.append(' ').append(value)
        }
        return line.toString()
    }
}
