// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.LinkStatus
import ru.vpro.android.livetv.PhoneMessages
import ru.vpro.android.livetv.R

/**
 * Словарь подписи источника: в шапках списков телефона нет слова «кэш».
 *
 * Требование владельца: на вкладках «Каналы», «Программа» и «Избранное»
 * убрать информацию о кэше. Подпись источника собирается в [PhoneMessages],
 * а экраны её только печатают, поэтому правило проверяется здесь: копия и
 * живые данные одного источника называются одинаково.
 *
 * Утверждения держат и то, что подпись копии не подменилась другой строкой:
 * у каждой пары состояний один и тот же ресурс, а у разных источников — разные.
 *
 * Автор: SnowCat.
 */
class PhoneMessagesTest {

    private fun status(
        paired: Boolean = false,
        connected: Boolean = false,
        hasTvData: Boolean = false,
        refreshing: Boolean = false,
        realData: Boolean = false,
        failed: Boolean = false
    ): LinkStatus = LinkStatus.create(
        paired, connected, hasTvData, refreshing, realData, failed,
        "", 0L, "", false
    )

    // MARK: - Телевизор: живые данные и его копия

    @Test
    fun tvDataAndTvCacheShareTheSameCaption() {
        val live = status(paired = true, connected = true, hasTvData = true)
        val cache = status(paired = true, hasTvData = true)
        // Состояния действительно разные: связь и копия — не одно и то же.
        assertEquals(LinkStatus.Source.TV_LIVE, live.source)
        assertEquals(LinkStatus.Source.TV_CACHE, cache.source)
        // А подпись одна: «Данные с телевизора», без слова «кэш».
        assertEquals(R.string.phone_source_tv, PhoneMessages.sourceRes(live))
        assertEquals(R.string.phone_source_tv, PhoneMessages.sourceRes(cache))
    }

    // MARK: - Свой источник: каталог и его сохранённая копия

    @Test
    fun networkCatalogAndItsCopyShareTheSameCaption() {
        val net = status(realData = true)
        val cache = status(realData = true, failed = true)
        assertEquals(LinkStatus.Source.NETWORK, net.source)
        assertEquals(LinkStatus.Source.NETWORK_CACHE, cache.source)
        // «Каналы: iptv-org» — одно и то же имя источника без пометки о копии.
        assertEquals(R.string.phone_source_net, PhoneMessages.sourceRes(net))
        assertEquals(R.string.phone_source_net, PhoneMessages.sourceRes(cache))
    }

    // MARK: - Источники не слиплись в одну подпись

    @Test
    fun differentSourcesKeepDifferentCaptions() {
        val tv = status(paired = true, connected = true, hasTvData = true)
        val net = status(realData = true)
        val demo = status()
        val offlineDemo = status(failed = true)
        assertEquals(LinkStatus.Source.DEMO, demo.source)
        assertEquals(LinkStatus.Source.DEMO_OFFLINE, offlineDemo.source)
        // Ровно четыре различимые подписи: телевизор, каталог, демо и демо без сети.
        val shown = listOf(tv, net, demo, offlineDemo).map { PhoneMessages.sourceRes(it) }
        assertEquals(shown.size, shown.toSet().size)
    }

    // MARK: - Отвергнутое сопряжение

    @Test
    fun stalePairingIsNotCaptionedAsLostLink() {
        // «Нет связи» человек пережидает: телевизор может просто быть выключен.
        // Отвергнутый секрет ждать бесполезен — нужна новая пара нажатий, и
        // подпись обязана говорить именно это.
        val lost = status(paired = true)
        val stale = LinkStatus.create(
            paired = true, connected = false, hasTvData = false, refreshing = false,
            realData = false, failed = false, address = "192.0.2.10:8765",
            lastUpdateAt = 0L, note = "", noteError = false, pairingStale = true
        )
        assertEquals(R.string.phone_pairing_offline, PhoneMessages.stateShortRes(lost))
        assertEquals(R.string.phone_pairing_stale, PhoneMessages.stateShortRes(stale))
    }
}
