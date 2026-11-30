// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Полоса хода передачи. Обычный [android.widget.ProgressBar] при каждом
 * создании разбирает стиль и тинты — на слабом ТВ это заметно при построении
 * десятков строк. Здесь рисуются две скруглённые полосы.
 */
internal class ProgressLine(context: Context, private val color: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress: Int = 0

    fun setProgressValue(value: Int) {
        val next = value.coerceIn(0, 1000)
        if (progress != next) {
            progress = next
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val radius = h / 2f
        paint.color = UiTokens.SELECTED_SOFT
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, radius, radius, paint)
        if (progress > 0) {
            paint.color = color
            canvas.drawRoundRect(
                0f, 0f,
                width * progress / 1000f, h, radius, radius, paint
            )
        }
    }
}
