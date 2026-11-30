// Автор: SnowCat.
package ru.vpro.android.livetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.LinkStatus

/**
 * Правила состояния связи с телевизором.
 *
 * Это тот самый ответ, который раньше каждый экран телефона считал сам, и из-за
 * которого шапка эфира показывала «на связи», а вкладка «Связка» — «нет связи».
 * Теперь ответ один, и его правила закреплены здесь: три положения связи и семь
 * положений источника данных.
 *
 * Автор: SnowCat.
 */
class LinkStatusTest {

    private fun status(
        paired: Boolean = false,
        connected: Boolean = false,
        hasTvData: Boolean = false,
        refreshing: Boolean = false,
        realData: Boolean = false,
        failed: Boolean = false,
        address: String = "",
        lastUpdateAt: Long = 0L,
        note: String = "",
        noteError: Boolean = false,
        pairingStale: Boolean = false
    ): LinkStatus = LinkStatus.create(
        paired, connected, hasTvData, refreshing, realData, failed,
        address, lastUpdateAt, note, noteError, pairingStale
    )

    // MARK: - Три положения связи

    @Test
    fun notPairedWhenThereIsNoAddress() {
        val s = status()
        assertEquals(LinkStatus.Mode.NOT_PAIRED, s.mode)
        assertFalse(s.online)
        assertFalse(s.paired)
    }

    @Test
    fun onlineOnlyWhenPairedAndConnected() {
        val s = status(paired = true, connected = true)
        assertEquals(LinkStatus.Mode.ONLINE, s.mode)
        assertTrue(s.online)
    }

    @Test
    fun pairedWithoutConnectionIsOffline() {
        // Главный регресс: сопряжение есть, живой связи нет — это «нет связи»,
        // а не «на связи» и не «не сопряжено».
        val s = status(paired = true, connected = false)
        assertEquals(LinkStatus.Mode.OFFLINE, s.mode)
        assertFalse(s.online)
        assertTrue(s.paired)
    }

    @Test
    fun connectionWithoutPairingIsNotReportedAsOnline() {
        // Сокет не может быть живым без сохранённого адреса: такое сочетание
        // обязано читаться как «не сопряжено», иначе экран соврёт.
        val s = status(paired = false, connected = true)
        assertEquals(LinkStatus.Mode.NOT_PAIRED, s.mode)
        assertFalse(s.online)
    }

    // MARK: - Откуда данные

    @Test
    fun liveTvDataWinsOverEverythingElse() {
        val s = status(paired = true, connected = true, hasTvData = true, refreshing = true, realData = true)
        assertEquals(LinkStatus.Source.TV_LIVE, s.source)
        assertTrue(s.fromTv)
    }

    @Test
    fun tvDataWithoutLinkIsCache() {
        val s = status(paired = true, connected = false, hasTvData = true)
        assertEquals(LinkStatus.Source.TV_CACHE, s.source)
        assertTrue(s.fromTv)
    }

    @Test
    fun ownSourceProgressAndResults() {
        assertEquals(
            LinkStatus.Source.LOADING,
            status(refreshing = true).source
        )
        assertEquals(
            LinkStatus.Source.NETWORK,
            status(realData = true).source
        )
        assertEquals(
            LinkStatus.Source.NETWORK_CACHE,
            status(realData = true, failed = true).source
        )
        assertEquals(
            LinkStatus.Source.DEMO,
            status().source
        )
        assertEquals(
            LinkStatus.Source.DEMO_OFFLINE,
            status(failed = true).source
        )
    }

    @Test
    fun demoIsNotFromTv() {
        assertFalse(status().fromTv)
        assertFalse(status(realData = true).fromTv)
    }

    // MARK: - Ошибка в строке состояния

    @Test
    fun faultComesFromTvNoteWhenOnline() {
        assertTrue(status(paired = true, connected = true, noteError = true).fault)
        assertFalse(status(paired = true, connected = true, noteError = false).fault)
    }

    @Test
    fun lostLinkIsNotShownAsFault() {
        // Связь потеряна, но данные с телевизора остались: это не ошибка экрана,
        // про потерю уже сказано подписью источника.
        assertFalse(status(paired = true, connected = false, hasTvData = true, failed = true).fault)
    }

    @Test
    fun ownSourceFailureIsFaultOnlyWithoutPairing() {
        assertTrue(status(failed = true).fault)
        // Сопряжён, связи нет, своих данных нет — ошибка не наша.
        assertFalse(status(paired = true, failed = true).fault)
    }

    // MARK: - Замок действий и демо-режим

    @Test
    fun actionsAreLockedOnlyWhenPairedWithoutLink() {
        // Телефон сопряжён, связи нет: списки видны, действия ждут.
        assertTrue(status(paired = true, connected = false).actionsLocked)
        // Демо-режим несопряжённого телефона — это его собственные данные,
        // и действия в нём работают как прежде.
        assertFalse(status(paired = false).actionsLocked)
        assertFalse(status(paired = true, connected = true).actionsLocked)
    }

    @Test
    fun demoChannelsAreAllowedOnlyWithoutPairing() {
        // Главное правило: сопряжённый телефон демо-каналов не показывает —
        // ни без связи, ни до первого ответа телевизора.
        assertFalse(status(paired = true, connected = false).demoAllowed)
        assertFalse(status(paired = true, connected = true).demoAllowed)
        assertTrue(status(paired = false).demoAllowed)
    }

    // MARK: - Сигнатура снимка

    @Test
    fun signatureChangesWhenStateChanges() {
        val base = status(paired = true, connected = true, note = "видеосигнал получен")
        val other = status(paired = true, connected = false, note = "видеосигнал получен")
        assertFalse(base.signature() == other.signature())
        assertEquals(base.signature(), status(paired = true, connected = true, note = "видеосигнал получен").signature())
    }

    // MARK: - Отвергнутое сопряжение

    @Test
    fun rejectedPairingIsAFaultWhileLostLinkIsNot() {
        // «Нет связи» человек пережидает, а отвергнутый секрет сам не
        // восстановится: он обязан попасть в признак неисправности.
        assertFalse(status(paired = true, connected = false).fault)
        assertTrue(status(paired = true, connected = false, pairingStale = true).fault)
    }

    @Test
    fun rejectedPairingStillLocksActionsAndKeepsTvData() {
        val stale = status(paired = true, connected = false, hasTvData = true, pairingStale = true)
        assertEquals(LinkStatus.Mode.OFFLINE, stale.mode)
        assertEquals(LinkStatus.Source.TV_CACHE, stale.source)
        assertTrue(stale.actionsLocked)
    }

    @Test
    fun liveLinkNeverReportsStalePairing() {
        // Пока телевизор отвечает своим секретом, речи об устаревании нет:
        // признак снимается при первой же живой связи.
        val online = status(paired = true, connected = true, hasTvData = true)
        assertFalse(online.pairingStale)
    }

    @Test
    fun unpairedPhoneCannotHaveStalePairing() {
        val neverPaired = status(paired = false, connected = false, pairingStale = true)
        assertEquals(LinkStatus.Mode.NOT_PAIRED, neverPaired.mode)
        assertFalse(neverPaired.pairingStale)
    }

    @Test
    fun signatureSeparatesStalePairingFromLostLink() {
        // Экран сверяет сигнатуру: без этого слова «сопряжение устарело» не
        // перерисовало бы подписи после потери связи.
        val lost = status(paired = true, address = "192.0.2.10:8765")
        val stale = status(paired = true, address = "192.0.2.10:8765", pairingStale = true)
        assertFalse(lost.signature() == stale.signature())
    }

    @Test
    fun anyStoppedPairAsksForPairingHelp() {
        // Карточка сопряжения на вкладке «Связка» обязана появляться при ЛЮБОЙ
        // остановленной паре: телевизор мог потерять сервер, и тогда новый код —
        // единственный путь обратно к эфиру.
        assertTrue(status(paired = true, connected = false).needsPairingHelp)
        assertTrue(status(paired = true, connected = false, pairingStale = true).needsPairingHelp)
        // Живая связь помощи не просит: пульт работает, и вставка поверх него
        // только мешала бы.
        assertFalse(status(paired = true, connected = true, hasTvData = true).needsPairingHelp)
        // Несопряжённый телефон её не просит — у него сканер и так весь экран.
        assertFalse(status(paired = false, connected = false).needsPairingHelp)
    }

    @Test
    fun rejectionIsToldApartFromSilence() {
        // Правило «что такое отказ входа»: 401 и unauthorized — да, таймаут и
        // пустой ответ — нет: там адрес мог просто не жить.
        assertTrue(LinkStatus.isPairingRejected("http 401"))
        assertTrue(LinkStatus.isPairingRejected("unauthorized"))
        assertTrue(LinkStatus.isPairingRejected("INVALID CODE"))
        assertFalse(LinkStatus.isPairingRejected("failed to connect to /192.0.2.10 (port 8765)"))
        assertFalse(LinkStatus.isPairingRejected("нет ответа"))
        assertFalse(LinkStatus.isPairingRejected(""))
        assertFalse(LinkStatus.isPairingRejected(null))
    }
}
