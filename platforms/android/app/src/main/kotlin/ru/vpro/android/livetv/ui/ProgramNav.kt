// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Шаг выбора по передачам в таймлайне программы (←→).
 *
 * Один ответ на вопрос «куда встанет выбор после стрелки», поэтому правило
 * края живёт здесь, а вид (EpgGridView) только спрашивает готовый индекс.
 *
 * Край списка — **упор**, а не заворот: дальше последней (или раньше первой)
 * передачи выбора нет, и клавиша в её сторону не переводит кольцом в начало
 * списка. Раньше вид в этой ситуации шагал по получасовым ячейкам, а метка
 * времени упиралась в предел окна (now ± 12 ч) и снова оказывалась посреди
 * списка — зритель видел кольцевой перенос фокуса через весь список.
 *
 * Нехватка передач в эту сторону возвращает -1: экран на это не двигает
 * выбор, как будто на пути преграда.
 *
 * Автор: SnowCat.
 */
internal object ProgramNav {

    /**
     * Индекс передачи после шага в направлении [delta] (+1 — вперёд, -1 —
     * назад) или -1, если шага нет: список пуст, выбран край, а за ним
     * передач нет.
     *
     * [selected] — индекс передачи под курсором, -1 означает пробел между
     * передачами: тогда сосед ищется по метке времени [focusMs] — ближайшая
     * передача, которая начинается позже метки (вперёд) или кончается не
     * позже неё (назад).
     */
    fun nextIndex(
        programs: List<TvApi.Program>,
        selected: Int,
        focusMs: Long,
        delta: Int
    ): Int {
        if (programs.isEmpty() || delta == 0) {
            return -1
        }
        if (selected in programs.indices) {
            val next = selected + delta
            return if (next in programs.indices) next else -1
        }
        if (delta > 0) {
            for (i in programs.indices) {
                if (programs[i].startMs > focusMs) {
                    return i
                }
            }
            return -1
        }
        var result = -1
        for (i in programs.indices) {
            if (programs[i].endMs <= focusMs) {
                result = i
            }
        }
        return result
    }
}
