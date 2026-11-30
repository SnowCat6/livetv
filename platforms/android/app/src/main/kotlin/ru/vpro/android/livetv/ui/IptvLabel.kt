// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import java.util.Locale

/**
 * Подписи дополнения из открытого каталога IPTV.
 *
 * Каталог дополняет сведения о каналах и программу передач, но никогда их не
 * заменяет: приоритет у эфира тюнера. Эта мысль повторяется во всех подписях —
 * в строке настроек, в панели информации и в диагностике, — поэтому тексты
 * собраны в одном месте и не разъезжаются.
 *
 * Тихая метка «iptv» отмечает передачу, пришедшую из каталога, а не из эфира:
 * цвет и размер метки берутся у приглушённых токенов, чтобы она не спорила с
 * названием передачи и не превращалась в цветовой шум.
 *
 * Автор: SnowCat.
 */
internal object IptvLabel {

    // MARK: - Строка настроек

    /**
     * Значение строки — только положение переключателя: «Вкл» или «Выкл».
     *
     * Раньше здесь стояло «Вкл · 19 каналов», и в узкой правой панели значение
     * отбирало место у названия: «Дополнение из IPTV» обрезалось, а состояние
     * всё равно читалось плохо. Всё, что сверх положения, ушло во вторую
     * строку — она занимает всю ширину панели.
     */
    @JvmStatic
    fun value(context: Context, status: IptvStatus): String = context.getString(
        if (status.enabled) R.string.settings_on else R.string.settings_off
    )

    /**
     * Вторая строка: пока выключено — что даёт включение и у кого приоритет;
     * пока включено — что происходит сейчас: синхронизация, сколько каналов
     * сопоставлено и когда обновлялось. Отказ источника называется причиной,
     * а не молчанием, и всегда с напоминанием, что эфир не изменился.
     */
    @JvmStatic
    fun sub(context: Context, status: IptvStatus): String {
        if (!status.enabled) {
            return context.getString(R.string.settings_iptv_sub_off)
        }
        if (status.syncing) {
            return context.getString(R.string.settings_iptv_sub_syncing)
        }
        if (!TextUtils.isEmpty(status.error)) {
            return context.getString(R.string.settings_iptv_sub_error, status.error)
        }
        if (status.matched <= 0 || status.lastSyncAt <= 0L) {
            return context.getString(R.string.settings_iptv_sub_empty)
        }
        val matched = context.resources.getQuantityString(
            R.plurals.iptv_matched_count, status.matched, status.matched
        )
        return context.getString(
            R.string.settings_iptv_sub_state, matched, TvApi.dateTime(status.lastSyncAt)
        )
    }

    /**
     * Плашка после переключения: человек видит, что теперь будет. При
     * включении текст тот же, что показывает главный экран во время сверки
     * (ключ общий), — панель и экран не рассказывают разное об одном событии.
     */
    @JvmStatic
    fun chip(context: Context, enabled: Boolean): String = context.getString(
        if (enabled) R.string.iptv_chip_syncing else R.string.settings_iptv_chip_off
    )

    // MARK: - Категория каталога

    /**
     * Категория каталога словами интерфейса. Каталог пишет латинские метки
     * («general», «kids», «documentary»): рядом с русскими подписями панели
     * информации они читались бы как чужая строка. Незнакомая метка
     * возвращается как есть — выдуманный перевод хуже исходной.
     */
    @JvmStatic
    fun categoryLabel(context: Context, raw: String?): String {
        val key = raw?.trim()?.lowercase(Locale.ROOT) ?: return ""
        if (key.isEmpty()) return ""
        val res = when (key) {
            "general" -> R.string.iptv_category_general
            "news" -> R.string.iptv_category_news
            "sport", "sports" -> R.string.iptv_category_sport
            "movies", "movie" -> R.string.iptv_category_movies
            "series" -> R.string.iptv_category_series
            "kids", "children" -> R.string.iptv_category_kids
            "music" -> R.string.iptv_category_music
            "documentary", "docs" -> R.string.iptv_category_documentary
            "education", "science" -> R.string.iptv_category_education
            "entertainment" -> R.string.iptv_category_entertainment
            "culture" -> R.string.iptv_category_culture
            "religion" -> R.string.iptv_category_religion
            "shop", "shopping" -> R.string.iptv_category_shopping
            "travel" -> R.string.iptv_category_travel
            "auto" -> R.string.iptv_category_auto
            "cooking" -> R.string.iptv_category_cooking
            "family" -> R.string.iptv_category_family
            "lifestyle" -> R.string.iptv_category_lifestyle
            "comedy" -> R.string.iptv_category_comedy
            else -> 0
        }
        return if (res == 0) raw.trim() else context.getString(res)
    }

    // MARK: - Панель информации

    /** Честная строка источника: «IPTV · iptv-org · 05.11 12:40». */
    @JvmStatic
    fun sourceLine(context: Context, source: String, syncedAt: Long): String {
        val name = if (TextUtils.isEmpty(source)) "" else source
        if (syncedAt <= 0L) {
            return if (name.isEmpty())
                context.getString(R.string.info_iptv_label)
            else
                context.getString(R.string.info_iptv_label_source, name)
        }
        if (name.isEmpty()) {
            return context.getString(R.string.info_iptv_label_time, TvApi.dateTime(syncedAt))
        }
        return context.getString(R.string.info_iptv_source, name, TvApi.dateTime(syncedAt))
    }

    // MARK: - Метка передачи каталога

    /**
     * Подпись с тихой меткой на конце: «18:30–19:00 · до конца 12 мин · iptv».
     * Метка не кричит: цвет [UiTokens.DIM], кегль 0,82 от строки.
     */
    @JvmStatic
    fun marked(context: Context, base: CharSequence?): CharSequence {
        val text = SpannableStringBuilder(if (base == null) "" else base)
        if (text.isNotEmpty()) text.append(" · ")
        val start = text.length
        text.append(context.getString(R.string.iptv_mark))
        text.setSpan(
            ForegroundColorSpan(UiTokens.DIM), start, text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            RelativeSizeSpan(0.82f), start, text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return text
    }

    // MARK: - Диагностика

    /**
     * Значение строки «Дополнение IPTV»: состояние, счётчики и время сверки.
     * Каналы показаны дробью «сопоставлено из всего»: так видно не только то,
     * что дополнение работает, но и насколько полно каталог покрыл эфир.
     */
    @JvmStatic
    fun diagnosticsValue(context: Context, status: IptvStatus, totalChannels: Int): String {
        if (!status.enabled) {
            return context.getString(R.string.diagnostics_iptv_off)
        }
        if (status.syncing) {
            return context.getString(R.string.diagnostics_iptv_syncing)
        }
        if (!TextUtils.isEmpty(status.error)) {
            return context.getString(R.string.diagnostics_iptv_error, status.error)
        }
        if (status.lastSyncAt <= 0L || status.matched <= 0) {
            return context.getString(R.string.diagnostics_iptv_source_pending)
        }
        return context.getString(
            R.string.diagnostics_iptv_on,
            status.matched, Math.max(status.matched, totalChannels),
            status.programs, TvApi.dateTime(status.lastSyncAt)
        )
    }

    /** Значение строки «Источник IPTV»: каталог и время сверки либо причина отказа. */
    @JvmStatic
    fun diagnosticsSource(context: Context, status: IptvStatus): String {
        if (!status.enabled) {
            return context.getString(R.string.diagnostics_iptv_source_off)
        }
        if (!TextUtils.isEmpty(status.error)) {
            return status.error
        }
        if (status.lastSyncAt <= 0L) {
            return context.getString(R.string.diagnostics_iptv_source_pending)
        }
        val name = if (TextUtils.isEmpty(status.source)) {
            context.getString(R.string.info_iptv_label)
        } else {
            status.source
        }
        return context.getString(
            R.string.diagnostics_iptv_source_value, name, TvApi.dateTime(status.lastSyncAt)
        )
    }
}
