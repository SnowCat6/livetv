// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Карточка показателя диагностики: подпись, иконка и крупное значение.
 *
 * Так выглядит концепт диагностики 2.0: сетка карточек вместо плоского
 * списка. Показатель читается с дивана — значение набрано крупно, а цвет
 * говорит сам за себя: зелёный — «работает», белый — «данные», приглушённый —
 * «нет данных». Иконка контурная, тем же акцентом, что и подпись.
 *
 * Автор: SnowCat.
 */
internal class DiagnosticsCard(context: Context) : LinearLayout(context) {

    companion object {
        /** Значение-факт: цвет обычного текста. */
        const val TONE_NEUTRAL = 0

        /** Значение-статус: «работает», «выдано», «активна». */
        const val TONE_GOOD = 1

        /** Значение отсутствует: «нет данных», «—». */
        const val TONE_MUTED = 2

        /** Значение-предупреждение: «нет», «выключено». */
        const val TONE_WARN = 3

        const val ICON_NONE = 0
        const val ICON_SCREEN = 1
        const val ICON_SOUND = 2
        const val ICON_GRID = 3
        const val ICON_INFO = 4
        const val ICON_SHIELD = 5
        const val ICON_CLOCK = 6
        const val ICON_SESSION = 7
        const val ICON_TAG = 8
    }

    private val labelView = TextView(context)
    private val valueView = TextView(context)
    private val iconView = CardIcon(context)

    init {
        orientation = VERTICAL
        // Одинаковая высота карточек в ряду: иначе ряд «пляшет» по высоте
        // содержимого и сетка выглядит неопрятной.
        minimumHeight = dp(92f)
        // Подпись сверху, значение снизу: у карточек с подписью в одну строку
        // и в две значения встают на одной линии ряда.
        gravity = Gravity.START or Gravity.BOTTOM

        val top = LinearLayout(context)
        top.orientation = HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        labelView.setTextColor(UiTokens.ACCENT)
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        labelView.setTypeface(labelView.typeface, android.graphics.Typeface.BOLD)
        labelView.letterSpacing = 0.06f
        labelView.isAllCaps = true
        // Подпись переносится по словам: «Источник сигнала» и «Программа
        // передач» в одну строку не влезают и обрезались многоточием —
        // сокращать названия показателей нельзя, их ищут глазами.
        labelView.maxLines = 2
        labelView.ellipsize = android.text.TextUtils.TruncateAt.END
        top.addView(labelView, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))

        iconView.setColor(UiTokens.ACCENT)
        val iconParams = LinearLayout.LayoutParams(dp(18f), dp(18f))
        iconParams.leftMargin = dp(8f)
        top.addView(iconView, iconParams)

        addView(top, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        valueView.setTextColor(UiTokens.INK)
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        valueView.setTypeface(valueView.typeface, android.graphics.Typeface.BOLD)
        valueView.setLineSpacing(0f, 1.1f)
        // Не больше двух строк: карточки в ряду выравниваются по высоте, и
        // длинная строка одного показателя не должна растягивать весь ряд.
        valueView.maxLines = 2
        valueView.ellipsize = android.text.TextUtils.TruncateAt.END
        val valueParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        valueParams.topMargin = dp(8f)
        addView(valueView, valueParams)
    }

    /**
     * Заполняет карточку. Подпись приходит уже готовой строкой, чтобы карточка
     * не зависела от ресурсов и годилась любому экрану.
     */
    fun bind(label: String, value: String, tone: Int, icon: Int) {
        labelView.text = label
        valueView.text = value
        // «Нет данных» всегда приглушено, каким бы показателем оно ни было:
        // одинаково пустые значения должны выглядеть одинаково.
        val empty = value == "—" || value == context.getString(R.string.diagnostics_unavailable)
        valueView.setTextColor(
            when {
                empty || tone == TONE_MUTED -> UiTokens.DIM
                tone == TONE_GOOD -> UiTokens.GREEN
                tone == TONE_WARN -> UiTokens.LIVE
                else -> UiTokens.INK
            }
        )
        // Кегль подбирается по длине: значение должно читаться с дивана, но
        // не вылезать за карточку. Два порога — для среднего и длинного текста.
        valueView.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            when {
                value.length > 40 -> 12f
                value.length > 26 -> 14f
                value.length > 16 -> 16f
                else -> 18f
            }
        )
        iconView.setIcon(icon)
        contentDescription = "$label: $value"
    }

    private fun dp(value: Float): Int = UiTokens.dp(context, value)

    /**
     * Контурная иконка показателя: рисуется путями, без ресурсов.
     *
     * Набор намеренно маленький — ровно те знаки, что нужны диагностике.
     * Толщина линии и цвет задаются снаружи, поэтому иконка не спорит с темой
     * и работает при высоком контрасте.
     */
    private class CardIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = UiTokens.dp(context, 1.4f).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()
        private val path = Path()
        private var icon = ICON_NONE

        fun setColor(color: Int) {
            paint.color = color
            fill.color = color
            invalidate()
        }

        fun setIcon(value: Int) {
            if (icon == value) return
            icon = value
            visibility = if (value == ICON_NONE) GONE else VISIBLE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (icon == ICON_NONE) return
            val w = width.toFloat()
            val h = height.toFloat()
            val stroke = paint.strokeWidth
            val left = stroke
            val top = stroke
            val right = w - stroke
            val bottom = h - stroke
            when (icon) {
                ICON_SCREEN -> {
                    rect.set(left, top + h * 0.12f, right, bottom - h * 0.22f)
                    canvas.drawRoundRect(rect, h * 0.12f, h * 0.12f, paint)
                    canvas.drawLine(w * 0.5f, bottom - h * 0.22f,
                        w * 0.5f, bottom, paint)
                    canvas.drawLine(w * 0.3f, bottom, w * 0.7f, bottom, paint)
                }
                ICON_SESSION -> {
                    // Сессия — «пульс в эфире»: круг с точкой, а не второй
                    // монитор: два похожих знака в одной сетке читались как ошибка.
                    canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - stroke, paint)
                    canvas.drawCircle(w / 2f, h / 2f, h * 0.12f, fill)
                }
                ICON_SOUND -> {
                    path.reset()
                    path.moveTo(left, h * 0.36f)
                    path.lineTo(w * 0.3f, h * 0.36f)
                    path.lineTo(w * 0.5f, h * 0.12f)
                    path.lineTo(w * 0.5f, bottom - h * 0.12f)
                    path.lineTo(w * 0.3f, bottom - h * 0.36f)
                    path.lineTo(left, bottom - h * 0.36f)
                    path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawArc(RectF(w * 0.48f, h * 0.28f, w * 0.92f, h * 0.72f),
                        -60f, 120f, false, paint)
                }
                ICON_GRID -> {
                    val cell = w * 0.26f
                    val gap = w * 0.11f
                    for (row in 0 until 3) {
                        for (col in 0 until 3) {
                            rect.set(
                                left + col * (cell + gap), top + row * (cell + gap),
                                left + col * (cell + gap) + cell, top + row * (cell + gap) + cell
                            )
                            canvas.drawRoundRect(rect, cell * 0.22f, cell * 0.22f, paint)
                        }
                    }
                }
                ICON_INFO -> {
                    canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - stroke, paint)
                    canvas.drawCircle(w / 2f, h * 0.32f, h * 0.045f, fill)
                    canvas.drawLine(w / 2f, h * 0.46f, w / 2f, h * 0.72f, paint)
                }
                ICON_SHIELD -> {
                    path.reset()
                    path.moveTo(w / 2f, top)
                    path.lineTo(right, top + h * 0.18f)
                    path.lineTo(right, h * 0.55f)
                    path.quadTo(w / 2f, bottom, left, h * 0.55f)
                    path.lineTo(left, top + h * 0.18f)
                    path.close()
                    canvas.drawPath(path, paint)
                    path.reset()
                    path.moveTo(w * 0.3f, h * 0.45f)
                    path.lineTo(w * 0.45f, h * 0.6f)
                    path.lineTo(w * 0.72f, h * 0.3f)
                    canvas.drawPath(path, paint)
                }
                ICON_CLOCK -> {
                    canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f - stroke, paint)
                    canvas.drawLine(w / 2f, h / 2f, w / 2f, h * 0.28f, paint)
                    canvas.drawLine(w / 2f, h / 2f, w * 0.7f, h / 2f, paint)
                }
                ICON_TAG -> {
                    path.reset()
                    path.moveTo(left, top + h * 0.2f)
                    path.lineTo(w * 0.58f, top)
                    path.lineTo(right, top + h * 0.42f)
                    path.lineTo(w * 0.42f, bottom)
                    path.lineTo(left, bottom - h * 0.22f)
                    path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawCircle(w * 0.34f, h * 0.32f, h * 0.05f, fill)
                }
            }
        }
    }
}
