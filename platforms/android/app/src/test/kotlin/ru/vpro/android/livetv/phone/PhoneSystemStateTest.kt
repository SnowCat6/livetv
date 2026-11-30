// Автор: SnowCat.
package ru.vpro.android.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.PhoneSystemState

/**
 * Адрес приложения на системном экране точных будильников.
 *
 * Регресс, из-за которого экран открывался не для себя: действию
 * REQUEST_SCHEDULE_EXACT_ALARM без data URI система показывает общий список
 * приложений, а имя пакета в extra не читает — пакет берётся только из
 * `package:<имя>`. Второе утверждение держит вторую половину того же дефекта:
 * идентификатор нельзя зашивать константой, у семейства четыре сборки, и
 * адрес обязан следовать за той сборкой, которая спрашивает.
 *
 * Автор: SnowCat.
 */
class PhoneSystemStateTest {

    // MARK: - Адрес текущей сборки

    @Test
    fun linkAddressesWholePackageName() {
        // Пакет целиком, а не суффикс и не имя класса: системный Settings
        // ищет приложение по точному имени пакета.
        assertEquals(
            "package:ru.vpro.android.livetv.mobile",
            PhoneSystemState.exactAlarmLink("ru.vpro.android.livetv.mobile")
        )
    }

    // MARK: - Идентификатор не константа

    @Test
    fun everyBuildOfTheFamilyGetsItsOwnAddress() {
        val builds = listOf(
            "ru.vpro.android.livetv.tv",
            "ru.vpro.android.livetv.mobile",
            "ru.vpro.android.livetv",
            "ru.vpro.android.livetv.debug"
        )
        val links = builds.map { PhoneSystemState.exactAlarmLink(it) }
        // Один адрес на все сборки означал бы зашитую константу.
        assertEquals(builds.size, links.toSet().size)
        assertEquals("package:ru.vpro.android.livetv.debug", links.last())
    }
}