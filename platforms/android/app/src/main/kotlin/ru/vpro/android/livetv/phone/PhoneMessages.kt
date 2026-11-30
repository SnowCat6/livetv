// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context

/**
 * Словарь сообщений приложения — единственное место, где формулируется текст
 * для человека.
 *
 * Зачем отдельный объект: одни и те же фразы раньше жили по нескольким файлам
 * ресурсов и по нескольким классам. «Нет связи» писалось в подписи источника,
 * в строке диагностики и на вкладке «Связка» разными словами, «демо» — в чипе
 * источника, в подписи программы и в описании канала. Отсюда расхождение: один
 * экран говорил «нет сети», другой «нет связи», третий молчал.
 *
 * Теперь фразы лежат в ресурсах рядом (link_* и phone_source_*), а здесь
 * собраны их связки: какой текст соответствует состоянию [LinkStatus]. Экраны
 * не склеивают строки сами — они спрашивают готовую подпись, поэтому текст на
 * двух экранах не может разойтись.
 *
 * Автор: SnowCat.
 */
internal object PhoneMessages {

    // MARK: - Состояние связи

    /** Подпись состояния: «на связи» / «нет связи» / «не сопряжено». */
    fun stateText(context: Context, status: LinkStatus): String = context.getString(
        when (status.mode) {
            LinkStatus.Mode.ONLINE -> R.string.link_state_online
            // Сопряжение сохранено, но телевизор его не пускает: это не ожидание
            // связи, а действие человека, и говорить «нет связи» здесь значит
            // обещать восстановление само собой.
            LinkStatus.Mode.OFFLINE ->
                if (status.pairingStale) R.string.link_state_stale else R.string.link_state_offline
            LinkStatus.Mode.NOT_PAIRED -> R.string.link_state_not_paired
        }
    )

    /** Короткая подпись для чипа состояния на вкладке «Связка». */
    fun stateShortRes(status: LinkStatus): Int = when (status.mode) {
        LinkStatus.Mode.ONLINE -> R.string.phone_pairing_online
        LinkStatus.Mode.OFFLINE ->
            if (status.pairingStale) R.string.phone_pairing_stale else R.string.phone_pairing_offline
        LinkStatus.Mode.NOT_PAIRED -> R.string.phone_pairing_none
    }

    /**
     * Текст для места, где экран объясняет, почему действия стоят: сохранённые
     * списки на месте, а причина — в отсутствии связи или в отвергнутом
     * сопряжении.
     *
     * Разница между двумя фразами существенная: при потере связи достаточно,
     * чтобы телевизор ожил, а отвергнутый вход не восстановится сам — нужен
     * новый код.
     */
    fun offlineBody(context: Context, status: LinkStatus): String = context.getString(
        if (status.pairingStale) R.string.link_stale_body else R.string.link_offline_body
    )

    /**
     * Отказ на заблокированное действие. Одна фраза на все кнопки: человек
     * должен получать один и тот же ответ, куда бы он ни нажал без связи.
     */
    fun actionsLocked(context: Context): String = context.getString(R.string.link_actions_locked)

    /** Пояснение к демонстрационному режиму: он живёт, пока нет телевизора. */
    fun demoHint(context: Context): String = context.getString(R.string.link_demo_hint)

    // MARK: - Источник данных

    /**
     * Полная подпись источника для строки над списком (живая связь и свой
     * источник). Копия и живые данные называются одинаково: шапки списков
     * больше не печатают слово «кэш», человеку важно, откуда данные (телевизор
     * или сеть), а не то, свежая это копия или нет.
     */
    fun sourceRes(status: LinkStatus): Int = when (status.source) {
        LinkStatus.Source.TV_LIVE, LinkStatus.Source.TV_CACHE -> R.string.phone_source_tv
        LinkStatus.Source.LOADING -> R.string.phone_source_loading
        LinkStatus.Source.NETWORK, LinkStatus.Source.NETWORK_CACHE -> R.string.phone_source_net
        LinkStatus.Source.DEMO -> R.string.phone_source_demo
        LinkStatus.Source.DEMO_OFFLINE -> R.string.phone_source_offline
    }

    /** Короткий чип источника: «ТВ», «iptv-org», «демо». 0 — ещё грузится. */
    fun shortSourceRes(status: LinkStatus): Int = when (status.source) {
        LinkStatus.Source.TV_LIVE, LinkStatus.Source.TV_CACHE -> R.string.phone_source_short_tv
        LinkStatus.Source.LOADING -> 0
        LinkStatus.Source.NETWORK, LinkStatus.Source.NETWORK_CACHE -> R.string.phone_source_short_net
        LinkStatus.Source.DEMO, LinkStatus.Source.DEMO_OFFLINE -> R.string.phone_source_short_demo
    }

    /** Короткая подпись источника или многоточие, пока он грузится. */
    fun shortSourceText(context: Context, status: LinkStatus): String {
        val res = shortSourceRes(status)
        return if (res == 0) "\u2026" else context.getString(res)
    }

    /**
     * Строка связи в шапке списков — одна на «Каналы», «Программу» и
     * «Избранное».
     *
     * Раньше каждый список формулировал её сам: «Каналы» печатали подпись
     * источника золотым, «Программа» — своей сборкой и серым, а в «Избранном»
     * строки не было вовсе. При потере связи человек читал на трёх соседних
     * вкладках три разных ответа об одном состоянии. Теперь текст собирается
     * здесь, а цвет — в [PhoneLinkUi.listLineColor]: связь потеряна — одна и та
     * же строка «Нет связи с телевизором» одного цвета.
     *
     * Ни кэш, ни время его снимка в шапках списков не печатаются: сохранённые
     * данные и так лежат на экране, а дата копии в заголовке списка — лишний
     * шум. В интерфейсе телефона слова «кэш» больше нет вовсе: сохранённый
     * список подписан именем источника, а его давность видна по строке
     * `ОБНОВЛЕНО` в сведениях о канале.
     */
    fun listLineText(context: Context, status: LinkStatus): String {
        if (status.actionsLocked) {
            return context.getString(
                if (status.pairingStale) R.string.link_state_stale else R.string.link_state_offline
            )
        }
        return context.getString(sourceRes(status))
    }

    // MARK: - Строка диагностики эфира

    /**
     * Нижняя строка экрана эфира. Пока связка жива, печатается дословно то,
     * что показывает телевизор: строку собирает он, поэтому формулировки про
     * сигнал и звук на двух экранах не расходятся. Без связи — одна общая
     * подпись из словаря, а не своя на каждом экране.
     */
    fun stageNoteText(context: Context, status: LinkStatus): String {
        if (status.online && status.note.isNotEmpty()) {
            return status.note
        }
        if (status.fromTv || status.paired) {
            // Живая связь по-прежнему печатает строку телевизора отдельной
            // подписью, а потеря связи — общая формулировка из словаря без
            // даты копии: «нет связи» не должно звучать на каждом экране
            // по-своему и не должно тащить в подпись слово «кэш».
            if (status.online) {
                val stamp = if (status.lastUpdateAt > 0) TvApi.time(status.lastUpdateAt) else "\u2014"
                return context.getString(R.string.phone_tv_note_online, stamp)
            }
            return context.getString(
                if (status.pairingStale) R.string.link_state_stale else R.string.link_state_offline
            )
        }
        return stateText(context, status) + " \u00B7 " +
            context.getString(R.string.phone_stage_note)
    }
}
