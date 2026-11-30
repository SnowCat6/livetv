// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context

/**
 * Цвет состояния связи для всех экранов телефона.
 *
 * Здесь остались только цвета: сами формулировки живут в словаре
 * [PhoneMessages], а решения «есть ли связь» и «откуда данные» — в
 * [LinkStatus]. Текст отсюда делегируется в словарь, чтобы одна и та же фраза
 * не заводилась вторым экземпляром: раньше подпись состояния, подпись источника
 * и строка диагностики формулировались каждая по-своему.
 *
 * Автор: SnowCat.
 */
internal object PhoneLinkUi {

    // MARK: - Сборка из живых систем

    /**
     * Единственное место, где смешиваются признаки телевизора ([TvLink]) и
     * своего источника ([PhoneData]). Экраны такой арифметики не делают: они
     * спрашивают готовый [LinkStatus], поэтому ответ не может отличаться от
     * экрана к экрану.
     */
    fun status(link: TvLink, data: PhoneData): LinkStatus {
        val state = link.state()
        return LinkStatus.create(
            paired = link.isPaired(),
            connected = link.isConnected(),
            pairingStale = link.isPairingStale(),
            hasTvData = data.isTvBacked(),
            refreshing = data.isRefreshing(),
            realData = data.isRealData(),
            failed = data.isRefreshFailed(),
            address = link.address(),
            lastUpdateAt = link.lastUpdateAt(),
            note = state.note,
            noteError = state.noteError
        )
    }

    // MARK: - Цвет состояния

    /** Цвет подписи и кружка состояния: зелёный — живая связь, золото — кэш. */
    fun statusColor(status: LinkStatus): Int = when (status.mode) {
        LinkStatus.Mode.ONLINE -> PhoneUi.SIGNAL
        // Отвергнутый секрет — красный: ждать нечего, это не потеря связи, а
        // состояние, которое человек обязан увидеть и исправить сам.
        LinkStatus.Mode.OFFLINE ->
            if (status.pairingStale) PhoneUi.LIVE else PhoneUi.FAVOURITE
        LinkStatus.Mode.NOT_PAIRED -> PhoneUi.DIM
    }

    /** Цвет точки и подписи источника. */
    fun sourceColor(status: LinkStatus): Int = when (status.source) {
        LinkStatus.Source.TV_LIVE -> PhoneUi.SIGNAL
        LinkStatus.Source.TV_CACHE -> PhoneUi.FAVOURITE
        LinkStatus.Source.LOADING -> PhoneUi.ACCENT
        LinkStatus.Source.NETWORK, LinkStatus.Source.NETWORK_CACHE -> PhoneUi.SIGNAL
        LinkStatus.Source.DEMO -> PhoneUi.MUTED
        LinkStatus.Source.DEMO_OFFLINE -> PhoneUi.LIVE
    }

    // MARK: - Текст состояния (делегируется в словарь)

    /** Подпись на вкладке «Связка»: «на связи» / «нет связи» / «не сопряжено». */
    fun statusRes(status: LinkStatus): Int = PhoneMessages.stateShortRes(status)

    /** Чип источника: короткая подпись или многоточие, пока он грузится. */
    fun sourceText(context: Context, status: LinkStatus): String =
        PhoneMessages.shortSourceText(context, status)

    /**
     * Строка связи в шапке списков — одна на «Каналы», «Программу» и
     * «Избранное»: текст берётся из словаря, цвет — оттуда же, где цвет
     * остальных индикаторов.
     */
    fun listLineText(context: Context, status: LinkStatus): String =
        PhoneMessages.listLineText(context, status)

    /**
     * Цвет строки связи: потеря связи — золото (кэш), живой источник — цвет
     * своего состояния. Один цвет на три экрана, иначе «Каналы» и «Программа»
     * красили одно и то же состояние по-разному.
     */
    fun listLineColor(status: LinkStatus): Int =
        if (status.actionsLocked) statusColor(status) else sourceColor(status)

    /** Нижняя строка экрана эфира. */
    fun stageNoteText(context: Context, status: LinkStatus): String =
        PhoneMessages.stageNoteText(context, status)
}
