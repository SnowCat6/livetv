// Автор: SnowCat.
package ru.vpro.android.livetv

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Маска углов окна: закрашивает собственную область по краям, оставляя внутри
 * скруглённое отверстие, и заодно восстанавливает линию рамки в этих углах.
 *
 * Нужна там, где содержимое окна само скруглиться не может. `SurfaceView` лежит
 * под окном и прорезает в нём прямоугольное отверстие — вместе с тем, что рамка
 * успела нарисовать внутри него: углы картинки выходят за дугу бордюра, поле
 * рамки в этих углах проваливается в чужие пиксели, а волосяная линия рамки
 * теряется на середине дуги. Маска лежит последним слоем поверх носителя и
 * возвращает на уголки и цвет рамки, и её линию — окно читается скруглённым той
 * же дугой, что и бордюр.
 *
 * Разбирается из двух контуров на режиме EVEN_ODD: прямоугольник bounds и
 * скруглённый прямоугольник отверстия. Заливается только то, что между ними, —
 * четыре уголка. Отверстие меньше внешнего края рамки на толщину линии, поэтому
 * линия ложится точно в прорезанный след и не удваивается там, где рамка цела:
 * всё вне bounds маска обрезается самим вью.
 *
 * Автор: SnowCat.
 */
internal class CornerMaskDrawable(
    private val fillColor: Int,
    private val radiusPx: Float,
    private val framePx: Float,
    private val lineColor: Int,
    private val lineWidthPx: Float
) : Drawable() {

    // MARK: - Свойства

    /**
     * Цвет задаём явно, а не через `this.color = color` внутри `apply`: там
     * несущее имя `color` разрешается в свойство самой кисти, и кисть остаётся
     * чёрной — первая версия маски красила уголки сажей вместо цвета рамки.
     */
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        setColor(fillColor)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        setColor(lineColor)
        strokeWidth = lineWidthPx
    }
    private val outline = Path()
    private val frame = RectF()
    private val hole = RectF()

    // MARK: - Публичные методы

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            return
        }
        frame.set(
            bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat()
        )
        // Отверстие — внутренний край волосяной линии: он отстоит от внешнего
        // края рамки на её толщину и от bounds — на толщину рамки минус линия.
        val outset = (framePx - lineWidthPx).coerceAtLeast(0f)
        val radius = (radiusPx - lineWidthPx).coerceIn(
            0f, Math.min(frame.width() + 2f * outset, frame.height() + 2f * outset) / 2f
        )
        hole.set(
            frame.left - outset, frame.top - outset,
            frame.right + outset, frame.bottom + outset
        )
        outline.reset()
        outline.addRect(frame, Path.Direction.CW)
        if (radius > 0f) {
            outline.addRoundRect(hole, radius, radius, Path.Direction.CW)
        }
        outline.fillType = Path.FillType.EVEN_ODD
        canvas.drawPath(outline, fillPaint)
        if (lineWidthPx > 0f) {
            drawFrameLine(canvas)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.color = UiTokens.withAlpha(fillColor, alpha)
        linePaint.color = UiTokens.withAlpha(lineColor, alpha)
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        linePaint.colorFilter = colorFilter
    }

    /**
     * Полупрозрачна по форме, а не по цвету: середина окна не тронута, уголки
     * залиты сплошь.
     */
    @Deprecated("Форма маски несёт прозрачность, цвет остаётся сплошным")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    // MARK: - Приватные методы

    /**
     * Волосяная линия по месту рамки: тот же контур, что рисует
     * `GradientDrawable.setStroke`, — отступ на половину толщины и та же дуга
     * минус половина толщины.
     */
    private fun drawFrameLine(canvas: Canvas) {
        val outset = (framePx - lineWidthPx / 2f).coerceAtLeast(0f)
        hole.set(
            frame.left - outset, frame.top - outset,
            frame.right + outset, frame.bottom + outset
        )
        val radius = (radiusPx - lineWidthPx / 2f).coerceAtMost(
            Math.min(hole.width(), hole.height()) / 2f
        )
        outline.reset()
        outline.addRoundRect(hole, radius, radius, Path.Direction.CW)
        canvas.drawPath(outline, linePaint)
    }
}
