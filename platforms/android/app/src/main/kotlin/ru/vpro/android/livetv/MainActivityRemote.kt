// MainActivityRemote.kt — единый маршрутизатор клавиш переключения телепрограммы
// Автор: SnowCat

package ru.vpro.android.livetv

/**
 * Идёт ли сейчас вывод телепередачи или радиопередачи.
 *
 * Единственная причина, по которой вывод в этот момент не переключают, — полёт
 * игры: стрелки и ОК принадлежат кораблю (см. [MainActivity.setGameMode]).
 * Эфир при этом не глушится: диалог «О программе» занимает часть экрана.
 */
internal fun MainActivity.broadcastOnAir(): Boolean {
    return booted && !multiViewOpen && !gameModeActive
}

/** Открытые боковые панели в порядке, в котором их закрывает BACK.  */
internal fun MainActivity.openRemotePanels(): List<RemotePanel> {
    return listOfNotNull(
        favouriteGroupsPanel, linkQrPanel, aboutPanel,
        accessibilityPanel, settingsPanel, diagnosticsPanel
    ).filter { it.isOpen() }
}

/**
 * Переключение телепрограммы на один шаг: единая точка входа для пульта
 * (CH+/CH−, ↑/↓, «последний канал») и для команды с телефона.
 *
 * Возвращает false, когда шаг не выполнен, — клавиша или команда остаются за
 * тем, кто её послал.
 */
internal fun MainActivity.switchChannelStep(delta: Int): Boolean {
    if (!broadcastOnAir()) {
        return false
    }
    if (!hasChannelListings()) {
        // Слепая настройка: своего списка нет, шаг делает сессия тюнера либо
        // вендорский вход.
        switchWithoutListings(delta)
        return true
    }
    switchBy(delta)
    return true
}

/**
 * Единая обработка клавиши как переключения телепрограммы.
 *
 * Порядок решений одинаков для всех экранов:
 *  1. до сборки интерфейса и в мультивью клавишу не берём — там свои ветки;
 *  2. пока эфир идёт, CH+/CH− (и «последний канал») настраивают канал из любого
 *     окна: список каналов, программа передач, настройки, «О программе»,
 *     диагностика и связка клавиши не глушат — по окнам в них листают стрелки;
 *  3. во время полёта игры клавиши принадлежат кораблю — канал не меняем, но и
 *     клавишу не отдаём системе, чтобы вендорский вход не перестроил тюнер за
 *     спиной сцены.
 *
 * @param arrowsAsChannels разрешает стрелкам ↑/↓ работать как каналам; включать
 *        его можно только там, где стрелки не заняты навигацией окна.
 */
internal fun MainActivity.routeChannelKey(keyCode: Int, arrowsAsChannels: Boolean): Boolean {
    if (!booted || multiViewOpen) {
        return false
    }
    val delta = ChannelKeys.step(keyCode, arrowsAsChannels)
    val previousChannel = ChannelKeys.isPreviousChannel(keyCode)
    if (delta == 0 && !previousChannel) {
        return false
    }
    if (!broadcastOnAir()) {
        return true
    }
    if (previousChannel) {
        if (!hasChannelListings()) {
            // В слепом режиме (Android 5.x) своего списка нет и «последний
            // канал» возвращает вендорский вход — пусть клавишу берёт его
            // обработчик.
            return false
        }
        tunePrevious()
        return true
    }
    switchChannelStep(delta)
    return true
}
