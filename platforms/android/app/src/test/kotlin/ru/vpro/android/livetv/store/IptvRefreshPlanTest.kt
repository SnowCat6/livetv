// Автор: SnowCat.
package ru.vpro.android.livetv.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.IptvRefreshPlan
import ru.vpro.android.livetv.IptvStatus

/**
 * Сколько раз экран откликается на один проход синхронизации дополнения.
 *
 * Проход поднимает до трёх событий, и раньше каждое из них перечитывало панель
 * информации, избранное, программу передач и список, а плашка об итоге
 * всплывала ещё и на обычном возврате на экран. Проверяется, что данные
 * перечитываются только на свежую публикацию, строки — на изменение состояния,
 * а плашка — только на завершённый проход.
 *
 * Автор: SnowCat.
 */
class IptvRefreshPlanTest {

    // MARK: - Данные

    @Test
    fun firstEventShowsDataAndLabels() {
        // Экран ничего не показывал: показать нужно и данные, и строки, и итог.
        val plan = IptvRefreshPlan.plan(-1L, 3L, null, status())
        assertTrue(plan.data)
        assertTrue(plan.labels)
        assertTrue(plan.chip)
    }

    @Test
    fun startOfPassShowsLabelsOnly() {
        // «Идёт сверка»: номер публикации не менялся, значит данные трогать
        // незачем — экран уже показывает ровно то, что лежит в кэше.
        val previous = status()
        val plan = IptvRefreshPlan.plan(3L, 3L, previous, status(syncing = true))
        assertFalse(plan.data)
        assertTrue(plan.labels)
        // Плашка про итог: о ходе сверки она не объявляет.
        assertFalse(plan.chip)
    }

    @Test
    fun endOfPassShowsEverythingOnce() {
        // Публикация и конец сверки приходят одним событием: в нём есть и свежие
        // данные, и смена состояния, поэтому оно одно делает всю работу.
        val previous = status(syncing = true, lastSyncAt = 1_600_000_000_000L)
        val plan = IptvRefreshPlan.plan(3L, 4L, previous, status())
        assertTrue(plan.data)
        assertTrue(plan.labels)
        assertTrue(plan.chip)
    }

    @Test
    fun freshDataWithoutStateChangeSkipsLabelsAndChip() {
        // Номер публикации сменился, а поля состояния — нет (например, повторная
        // публикация снимка с теми же числами): данные перечитать нужно, объявлять
        // нечего.
        val same = status()
        val plan = IptvRefreshPlan.plan(3L, 4L, same, status())
        assertTrue(plan.data)
        assertFalse(plan.labels)
        assertFalse(plan.chip)
    }

    // MARK: - Повторы и посторонние события

    @Test
    fun repeatOfSameStateDoesNothing() {
        // Возврат на экран при неизменных данных: ни данных, ни строк, ни
        // плашки — раньше здесь всплывало «сопоставлено 19/24».
        val same = status()
        val plan = IptvRefreshPlan.plan(4L, 4L, same, status())
        assertFalse(plan.data)
        assertFalse(plan.labels)
        assertFalse(plan.chip)
    }

    @Test
    fun repeatOfFailureDoesNotRaiseChipTwice() {
        val failed = status(error = "нет ответа источника")
        val plan = IptvRefreshPlan.plan(4L, 4L, failed, status(error = "нет ответа источника"))
        assertFalse(plan.chip)
        assertFalse(plan.labels)
    }

    @Test
    fun disablingTheSettingShowsLabelsWithoutChip() {
        val previous = status()
        val plan = IptvRefreshPlan.plan(4L, 5L, previous, IptvStatus.OFF)
        assertTrue(plan.data)
        assertTrue(plan.labels)
        // Выключенная настройка ничего не «завершила» — плашки нет.
        assertFalse(plan.chip)
    }

    @Test
    fun errorChangeIsALabelChangeEvenWithoutNewData() {
        // Причина отказа изменилась, номер публикации тот же: строки обязаны
        // обновиться, иначе настройка покажет прежнюю причину.
        val previous = status(error = "")
        val plan = IptvRefreshPlan.plan(4L, 4L, previous, status(error = "перечень недоступен"))
        assertFalse(plan.data)
        assertTrue(plan.labels)
    }

    @Test
    fun countsChangeIsALabelChange() {
        val previous = status(matched = 19, programs = 1125)
        val plan = IptvRefreshPlan.plan(4L, 4L, previous, status(matched = 20, programs = 1180))
        assertFalse(plan.data)
        assertTrue(plan.labels)
    }

    // MARK: - Служебное

    private fun status(
        syncing: Boolean = false,
        error: String = "",
        matched: Int = 19,
        programs: Int = 1125,
        lastSyncAt: Long = 1_700_000_000_000L
    ): IptvStatus = IptvStatus(
        true, syncing, lastSyncAt, matched, programs, "iptv-org", error
    )
}
