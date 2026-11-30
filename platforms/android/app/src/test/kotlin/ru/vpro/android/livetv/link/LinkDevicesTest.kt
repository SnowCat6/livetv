// Автор: SnowCat.
package ru.vpro.android.livetv.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.LinkDevice
import ru.vpro.android.livetv.LinkDevices

/**
 * Правила реестра сопряжённых телефонов телевизора.
 *
 * Реестр нужен затем, чтобы сопряжение переживало перезапуск приложения и
 * телевизора: секрет устройства лежит на диске записью, а не живёт в памяти
 * сервера. Здесь закреплено всё, что с этой записью может случиться: вход по
 * своему токену, повторное сопряжение без дубля, вытеснение того, кто заходил
 * всех раньше, и отзыв.
 *
 * Автор: SnowCat.
 */
class LinkDevicesTest {

    private fun token(seed: Char): String = seed.toString().repeat(32)

    private fun device(
        id: String,
        name: String,
        seed: Char,
        addedAt: Long = 1000L,
        lastSeenAt: Long = 0L
    ): LinkDevice = LinkDevice(id, name, token(seed), addedAt, lastSeenAt)

    // MARK: - Снимок на диске

    @Test
    fun snapshotSurvivesRoundTrip() {
        val devices = listOf(device("a", "Pixel 7", 'a', addedAt = 5L, lastSeenAt = 9L))
        val restored = LinkDevices.parse(LinkDevices.encode(devices))
        assertEquals(1, restored.size)
        assertEquals("a", restored[0].id)
        assertEquals("Pixel 7", restored[0].name)
        assertEquals(token('a'), restored[0].token)
        assertEquals(5L, restored[0].addedAt)
        assertEquals(9L, restored[0].lastSeenAt)
    }

    @Test
    fun emptyRegistryEncodesAsEmptyString() {
        assertEquals("", LinkDevices.encode(emptyList()))
        assertEquals(0, LinkDevices.parse("").size)
        assertEquals(0, LinkDevices.parse(null).size)
    }

    @Test
    fun garbageNeverErasesTheReadableEntries() {
        // Битая запись рядом с целой: обрезанный текст не должен превращать
        // «телефон сопряжён» в «телефонов нет».
        val good = LinkDevices.encode(listOf(device("a", "Pixel", 'a')))
        val broken = "[{\"i\":\"b\",\"n\":\"X\",\"t\":\"abc\"}," + good.substring(1)
        val parsed = LinkDevices.parse(broken)
        assertEquals(1, parsed.size)
        assertEquals("a", parsed[0].id)
    }

    @Test
    fun notJsonIsTreatedAsNoDevices() {
        assertEquals(0, LinkDevices.parse("не json").size)
    }

    // MARK: - Вход по токену

    @Test
    fun emptyAndShortTokensAreNeverAdmitted() {
        val devices = listOf(device("a", "Pixel", 'a'))
        assertNull(LinkDevices.findByToken(devices, null))
        assertNull(LinkDevices.findByToken(devices, ""))
        assertNull(LinkDevices.findByToken(devices, token('a').substring(0, 8)))
        assertNotNull(LinkDevices.findByToken(devices, token('a')))
    }

    @Test
    fun tokenOfUnrelatedDeviceIsRejected() {
        val devices = listOf(device("a", "Pixel", 'a'))
        assertNull(LinkDevices.findByToken(devices, token('b')))
    }

    // MARK: - Пополнение реестра

    @Test
    fun repairingWithTheSameTokenDoesNotDuplicateTheEntry() {
        val first = device("a", "Pixel 7", 'a', addedAt = 1L)
        val again = device("z", "Pixel 7", 'a', addedAt = 50L, lastSeenAt = 60L)
        val result = LinkDevices.add(listOf(first), again)
        assertEquals(1, result.size)
        // Идентификатор и дата сопряжения остаются прежними: это тот же вход.
        assertEquals("a", result[0].id)
        assertEquals(1L, result[0].addedAt)
        assertEquals(60L, result[0].lastSeenAt)
    }

    @Test
    fun newDeviceAppendsToRegistry() {
        val result = LinkDevices.add(listOf(device("a", "Pixel", 'a')), device("b", "Xiaomi", 'b'))
        assertEquals(2, result.size)
    }

    @Test
    fun overflowEvictsTheLeastRecentlySeen() {
        val many = ArrayList<LinkDevice>()
        for (index in 0 until LinkDevices.MAX_DEVICES) {
            val seed = ('a' + index)
            // Первый телефон заходил давно, остальные — свежие.
            many.add(device("d$index", "Phone $index", seed,
                addedAt = index.toLong(), lastSeenAt = if (index == 0) 1L else 100L + index))
        }
        val extra = device("new", "Новый", 'z', addedAt = 999L, lastSeenAt = 999L)
        val result = LinkDevices.add(many, extra)
        assertEquals(LinkDevices.MAX_DEVICES, result.size)
        assertTrue(result.none { it.id == "d0" })
        assertTrue(result.any { it.id == "new" })
    }

    // MARK: - Отметка входа и отзыв

    @Test
    fun seenStampIsNotMovedOnEveryRequest() {
        val devices = listOf(device("a", "Pixel", 'a', lastSeenAt = 10_000L))
        // Повторный вход в пределах порога — без записи на диск.
        assertNull(LinkDevices.touch(devices, token('a'), 10_000L + LinkDevices.SEEN_THROTTLE_MS - 1))
        val updated = LinkDevices.touch(devices, token('a'), 10_000L + LinkDevices.SEEN_THROTTLE_MS)
        assertNotNull(updated)
        assertEquals(10_000L + LinkDevices.SEEN_THROTTLE_MS, updated!![0].lastSeenAt)
    }

    @Test
    fun touchOfUnknownTokenDoesNothing() {
        val devices = listOf(device("a", "Pixel", 'a'))
        assertNull(LinkDevices.touch(devices, token('q'), 5_000_000L))
    }

    @Test
    fun revokeRemovesExactlyOneDevice() {
        val devices = listOf(device("a", "Pixel", 'a'), device("b", "Xiaomi", 'b'))
        val result = LinkDevices.remove(devices, "a")
        assertEquals(1, result.size)
        assertEquals("b", result[0].id)
    }

    // MARK: - Имена для экрана

    @Test
    fun namesAreOrderedByFreshnessAndLimited() {
        val devices = listOf(
            device("a", "Старый", 'a', lastSeenAt = 100L),
            device("b", "Свежий", 'b', lastSeenAt = 900L),
            device("c", "Сопряжён и молчит", 'c', addedAt = 50L)
        )
        // Порядок — по свежести: вход считался по отметке входа, а запись,
        // которая ещё не заходила, — по дате сопряжения.
        assertEquals(listOf("Свежий", "Старый"), LinkDevices.names(devices, 2))
    }
}
