// Автор: SnowCat.
package ru.vpro.android.livetv

import android.widget.ListView
import kotlin.math.max
import kotlin.math.min

/**
 * Курсор списка с ручным выделением — один механизм на все панели приложения.
 *
 * Панели (список каналов, программа передач, избранные передачи, группы) не
 * отдают фокус системным вью: курсор — это индекс, а выделение рисует строка.
 * Такой список живёт по трём правилам, и они здесь одни на всех:
 *
 *  1. листание перекрашивает две строки — прежнюю и новую. Полный
 *     `notifyDataSetChanged()` на каждое нажатие заново собирает все видимые
 *     строки, они просят раскладку, и экран «дёргается и переустанавливается»;
 *  2. прокрутка доводит выбранную строку до целой видимой, а не переставляет
 *     список на «недостающее число пикселей»: абсолютная постановка не зависит от
 *     того, где список оказался в середине предыдущей анимации, поэтому шаг
 *     ровный даже при быстром удержании клавиши;
 *  3. в середину окна строка ставится только при прыжке — открытии панели, смене
 *     фильтра или пересборке набора. Обычный шаг так не работает, иначе курсор
 *     скачет по экрану.
 *
 * Позицию хранит владелец списка: класс — механизм, а не состояние, и второй
 * копии курсора в списке нет.
 *
 * Автор: SnowCat.
 */
internal class ListCursor(
    private val list: ListView,
    private val fallbackRowHeightPx: Int,
    private val scrollMs: Int,
    private val repaintRow: (position: Int) -> Unit
) {

    // MARK: - Публичный интерфейс

    /** Шаг курсора с заворотом через край списка. */
    fun step(position: Int, delta: Int, count: Int): Int {
        if (count <= 0) {
            return position
        }
        return ((position + delta) % count + count) % count
    }

    /**
     * Перекрасить прежнюю и новую строки и довести новую до целой видимой —
     * обычный ответ на ↑/↓.
     */
    fun move(from: Int, to: Int, count: Int) {
        repaintRow(from)
        repaintRow(to)
        keepVisible(to, count)
    }

    /**
     * Держит выбранную строку целиком на экране. Пока строка видима, список
     * стоит; как только она уходит за край — ставится в абсолютные координаты:
     * внизу окна при ходе вниз, вверху при ходе вверх.
     */
    fun keepVisible(position: Int, count: Int) {
        if (count <= 0 || list.childCount == 0) {
            return
        }
        val rowHeight = measuredRowHeight()
        val viewport = list.height
        val first = list.firstVisiblePosition
        val last = list.lastVisiblePosition
        if (position > last) {
            // Шаг вниз за край: строка становится второй снизу.
            if (position - last > last - first + 1) {
                list.setSelection(position)   // переход через край — без прокрутки
            } else {
                list.smoothScrollToPositionFromTop(
                    position, max(0, viewport - 2 * rowHeight), scrollMs
                )
            }
            return
        }
        if (position < first) {
            if (first - position > last - first + 1) {
                list.setSelection(position)
            } else {
                list.smoothScrollToPositionFromTop(position, rowHeight, scrollMs)
            }
            return
        }
        // Строка прикреплена, но видна частично — доводим до целой.
        val child = list.getChildAt(position - first) ?: return
        if (child.top < 0) {
            list.smoothScrollToPositionFromTop(position, rowHeight, scrollMs)
        } else if (child.bottom > viewport) {
            list.smoothScrollToPositionFromTop(
                position, max(0, viewport - 2 * rowHeight), scrollMs
            )
        }
    }

    /**
     * Прыжок: ставит строку в середину видимой области. Нужен там, где позиция
     * меняется разом — открытие панели, смена набора, пересборка списка.
     */
    fun jumpTo(position: Int, count: Int, attempt: Int = 0) {
        if (count <= 0) {
            return
        }
        if (list.height <= 0) {
            // Панель только что показана: ждём измерения.
            if (attempt < MEASURE_RETRIES) {
                list.postDelayed(object : Runnable {
                    override fun run() {
                        jumpTo(position, count, attempt + 1)
                    }
                }, MEASURE_DELAY_MS)
            }
            return
        }
        val rowHeight = measuredRowHeight()
        val target = max(0, min(position, count - 1))
        var offset = 0
        if (count * rowHeight > list.height) {
            val center = max(0, (list.height - rowHeight) / 2)
            val above = target * rowHeight
            val below = (count - 1 - target) * rowHeight
            // Сверху и снизу может не хватить строк: тогда список прижимается
            // к своему началу или к концу.
            offset = min(center, above)
            offset = max(offset, list.height - rowHeight - below)
            offset = max(0, min(offset, list.height - rowHeight))
        }
        list.setSelectionFromTop(target, offset)
    }

    /**
     * Перерисовать видимые строки после приехавших данных. Текст меняется,
     * поэтому строки просят раскладку — чтобы прокрутка не уехала в начало, до и
     * после перерисовки держим якорь: ту же первую строку на том же смещении.
     */
    fun repaintVisible(count: Int) {
        if (count <= 0 || list.childCount == 0) {
            return
        }
        val first = list.firstVisiblePosition
        val anchorTop = if (list.getChildAt(0).height > 0) list.getChildAt(0).top else 0
        for (i in 0 until list.childCount) {
            repaintRow(first + i)
        }
        list.setSelectionFromTop(first, anchorTop)
    }

    // MARK: - Приватные методы

    /** Высота строки берётся у первой наэкранной; до измерения — запасная. */
    private fun measuredRowHeight(): Int {
        if (list.childCount > 0 && list.getChildAt(0).height > 0) {
            return list.getChildAt(0).height
        }
        return fallbackRowHeightPx
    }

    // MARK: - Константы

    companion object {
        /** Сколько раз дождаться измерения панели, прежде чем сдаться. */
        private const val MEASURE_RETRIES = 4
        private const val MEASURE_DELAY_MS = 50L
    }
}
