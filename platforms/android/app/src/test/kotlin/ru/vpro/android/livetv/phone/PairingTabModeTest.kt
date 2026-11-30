// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.PairingTabMode

/**
 * Что показывает вкладка «Связка».
 *
 * Правило живёт в одном чистом типе, потому что спрашивают его несколько мест:
 * видимость пульта и сканера, запуск и остановка камеры и запрос права на
 * камеру. Здесь закреплено главное различие: сканирование поверх сохранённого
 * сопряжения — это НЕ разрыв пары. Телефон остаётся сопряжённым, просто на
 * время отдаёт экран камере, чтобы взять новый код, и у него есть видимый выход
 * обратно к пульту.
 *
 * Автор: SnowCat.
 */
class PairingTabModeTest {

    private val remote = PairingTabMode.Mode.REMOTE
    private val scanner = PairingTabMode.Mode.NOT_PAIRED
    private val rescan = PairingTabMode.Mode.RESCAN

    @Test
    fun unpairedPhoneSeesTheScanner() {
        assertEquals(scanner, PairingTabMode.of(paired = false, rescanRequested = false))
        // Просить пересканирование несопряжённому телефону нечего: там сканер и
        // так единственный экран.
        assertEquals(scanner, PairingTabMode.of(paired = false, rescanRequested = true))
    }

    @Test
    fun pairedPhoneSeesTheRemote() {
        assertEquals(remote, PairingTabMode.of(paired = true, rescanRequested = false))
        assertTrue(PairingTabMode.remoteShown(remote))
        assertFalse(PairingTabMode.scannerShown(remote))
        assertFalse(PairingTabMode.cameraAllowed(remote))
    }

    @Test
    fun rescanKeepsThePairAndShowsTheCamera() {
        val mode = PairingTabMode.of(paired = true, rescanRequested = true)
        assertEquals(rescan, mode)
        assertTrue(PairingTabMode.scannerShown(mode))
        assertTrue(PairingTabMode.cameraAllowed(mode))
        // Пульт не прячется «навсегда»: режим только временно отдаёт экран
        // камере, поэтому у него есть видимый выход.
        assertFalse(PairingTabMode.remoteShown(mode))
        assertTrue(PairingTabMode.backToShowRemote(mode))
    }

    @Test
    fun backButtonExistsOnlyInRescan() {
        assertFalse(PairingTabMode.backToShowRemote(scanner))
        assertFalse(PairingTabMode.backToShowRemote(remote))
    }
}
