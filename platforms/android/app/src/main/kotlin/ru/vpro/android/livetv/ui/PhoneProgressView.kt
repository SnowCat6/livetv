// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

/**
 * Тонкая полоса хода передачи для мобильных списков и экрана эфира.
 *
 * Обычный [android.widget.ProgressBar] тянет за собой состояния и лишние
 * measure; здесь достаточно двух скруглённых прямоугольников и одного вызова
 * [invalidate] при изменении значения.
 */
internal class PhoneProgressView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val thickness: Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, 3f,
        resources.displayMetrics
    )

    private var progress: Float = 0f
    private var progressColor: Int = UiTheme.Text.accent
    private var trackColor: Int = UiTheme.State.selectedSoft

    init {
        isFocusable = false
    }

    // MARK: - Данные

    fun setProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (Math.abs(clamped - progress) < 0.001f) return
        progress = clamped
        invalidate()
    }

    fun setColors(progressColor: Int, trackColor: Int) {
        this.progressColor = progressColor
        this.trackColor = trackColor
        invalidate()
    }

    // MARK: - Рисование

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val top = (h - thickness) / 2f
        val radius = thickness / 2f
        rect.set(0f, top, w.toFloat(), top + thickness)
        paint.color = trackColor
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (progress > 0f) {
            rect.set(0f, top, Math.max(thickness, w * progress), top + thickness)
            paint.color = progressColor
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }
}
