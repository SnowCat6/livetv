// Автор: SnowCat.
package ru.vpro.android.livetv.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.ProgramNav
import ru.vpro.android.livetv.TvApi

/**
 * Шаг выбора по передачам в таймлайне программы (←→).
 *
 * Главное, что проверяется: край списка — упор, а не заворот. Раньше на
 * краю вид шагал по получасовым ячейкам, метка времени упиралась в предел
 * окна и оказывалась посреди списка — фокус кольцом перескакивал через весь
 * список передач.
 *
 * Автор: SnowCat.
 */
class ProgramNavTest {

    // MARK: - Помощники

    private fun program(index: Int, startMs: Long, endMs: Long): TvApi.Program =
        TvApi.Program(index.toLong(), 1L, "Передача $index", "", startMs, endMs, "", "")

    private val minute = 60L * 1000L

    /** Три передачи подряд: 00:00–01:00, 01:00–02:00, 02:00–03:00. */
    private fun threePrograms(): List<TvApi.Program> = listOf(
        program(0, 0L, 60 * minute),
        program(1, 60 * minute, 120 * minute),
        program(2, 120 * minute, 180 * minute)
    )

    // MARK: - Шаг внутри списка

    @Test
    fun stepMovesToNeighbourInsideList() {
        val programs = threePrograms()
        // Середина второй передачи — фокус на ней, шаг в обе стороны честный.
        assertEquals(2, ProgramNav.nextIndex(programs, 1, 90 * minute, +1))
        assertEquals(0, ProgramNav.nextIndex(programs, 1, 90 * minute, -1))
    }

    // MARK: - Упор на краях

    @Test
    fun lastProgramIsAWallForRightKey() {
        val programs = threePrograms()
        // За последней передачей выбора нет: -1, а не первая передача списка.
        assertEquals(-1, ProgramNav.nextIndex(programs, 2, 150 * minute, +1))
        // Даже когда метка стоит вплотную к концу последней передачи.
        assertEquals(-1, ProgramNav.nextIndex(programs, 2, 180 * minute - 1, +1))
    }

    @Test
    fun firstProgramIsAWallForLeftKey() {
        val programs = threePrograms()
        // Перед первой передачей выбора нет: -1, а не последняя передачи.
        assertEquals(-1, ProgramNav.nextIndex(programs, 0, 30 * minute, -1))
        assertEquals(-1, ProgramNav.nextIndex(programs, 0, 0L, -1))
    }

    @Test
    fun emptyListHasNoStep() {
        val none = emptyList<TvApi.Program>()
        assertEquals(-1, ProgramNav.nextIndex(none, 0, 0L, +1))
        assertEquals(-1, ProgramNav.nextIndex(none, 0, 0L, -1))
        assertEquals(-1, ProgramNav.nextIndex(none, -1, 0L, +1))
    }

    // MARK: - Сосед из пробела

    @Test
    fun neighbourFromGapIsTheNextProgrammeInThatDirection() {
        // Пробел между 01:00 и 01:30 (передач нет): вперёд — вторая передача,
        // назад — первая.
        val programs = listOf(
            program(0, 0L, 60 * minute),
            program(1, 90 * minute, 150 * minute)
        )
        assertEquals(1, ProgramNav.nextIndex(programs, -1, 70 * minute, +1))
        assertEquals(0, ProgramNav.nextIndex(programs, -1, 70 * minute, -1))
        // Пробел перед первой передачей: назад шагать некуда.
        assertEquals(-1, ProgramNav.nextIndex(programs, -1, 0L, -1))
        // Пробел после последней: вперёд шагать некуда.
        assertEquals(-1, ProgramNav.nextIndex(programs, -1, 160 * minute, +1))
    }
}
