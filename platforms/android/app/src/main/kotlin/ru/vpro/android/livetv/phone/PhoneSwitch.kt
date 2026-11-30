// Автор: SnowCat.
package ru.vpro.android.livetv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.min

/**
 * Переключатель мобильной шторки настроек: дорожка и бегунок.
 *
 * Системный `Switch` требует AndroidX и тянет свою тему, а в телефоне вся
 * палитра живёт в [UiTheme] — поэтому вид рисует сам два объекта: дорожку и
 * бегунок. Размер выбран под правило цели не меньше 48 dp: сама дорожка 46×26 dp,
 * а вокруг неё отступ, доводящий область касания до 48 dp по высоте.
 *
 * Автор: SnowCat.
 */
internal class PhoneSwitch(context: Context) : View(context) {

    // MARK: - Свойства

    /** Слушатель переключения: вызывается только по касанию, не при перерисовке. */
    var onChange: ((Boolean) -> Unit)? = null

    /** Текущее положение. Меняется только через [setChecked]. */
    val isChecked: Boolean get() = state

    // MARK: - Приватные свойства

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private var state = false
    private var position = 0f
    private var animator: ValueAnimator? = null
    private var density = 1f

    // MARK: - Инициализация

    init {
        density = PhoneUi.density(context)
        isClickable = true
        isFocusable = true
        val side = PhoneUi.dp(context, 8f)
        val vertical = PhoneUi.dp(context, 11f)
        setPadding(side, vertical, side, vertical)
    }

    // MARK: - Публичные методы

    /**
     * Ставит положение; `animate` — короткий сдвиг бегунка, как в системных
     * переключателях. Значение без анимации используется при первой сборке
     * экрана, чтобы галка не «проезжала» из выключенного состояния.
     */
    fun setChecked(value: Boolean, animate: Boolean) {
        state = value
        if (animate) {
            animateTo(if (value) 1f else 0f)
        } else {
            animator?.cancel()
            position = if (value) 1f else 0f
            invalidate()
        }
    }

    // MARK: - Приватные методы

    private fun animateTo(target: Float) {
        animator?.cancel()
        val from = position
        if (from == target) {
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = 160L
            addUpdateListener { value ->
                position = value.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = desired(
            widthMeasureSpec, PhoneUi.dp(context, 46f) + paddingStart + paddingEnd
        )
        val height = desired(
            heightMeasureSpec, PhoneUi.dp(context, 26f) + paddingTop + paddingBottom
        )
        setMeasuredDimension(width, height)
    }

    private fun desired(spec: Int, wanted: Int): Int {
        val mode = MeasureSpec.getMode(spec)
        val size = MeasureSpec.getSize(spec)
        return when (mode) {
            MeasureSpec.EXACTLY -> size
            MeasureSpec.AT_MOST -> min(wanted, size)
            else -> wanted
        }
    }

    override fun onDraw(canvas: Canvas) {
        val left = paddingStart.toFloat()
        val right = width - paddingEnd.toFloat()
        val top = paddingTop.toFloat()
        val bottom = height - paddingBottom.toFloat()
        val trackHeight = bottom - top
        val radius = trackHeight / 2f
        bounds.set(left, top, right, bottom)
        trackPaint.color = blend(UiTheme.Surface.ghost, UiTheme.State.accentSoft, position)
        canvas.drawRoundRect(bounds, radius, radius, trackPaint)
        val knobDiameter = trackHeight - 2f * dp(3f)
        val travel = (right - left) - knobDiameter - 2f * dp(3f)
        val centerX = left + dp(3f) + knobDiameter / 2f + travel * position
        val centerY = top + trackHeight / 2f
        knobPaint.color = blend(PhoneUi.MUTED, PhoneUi.ACCENT, position)
        canvas.drawCircle(centerX, centerY, knobDiameter / 2f, knobPaint)
    }

    private fun dp(value: Float): Float = value * density

    /** Смешивает цвет выключенного и включённого положения по позиции бегунка. */
    private fun blend(from: Int, to: Int, fraction: Float): Int {
        if (fraction <= 0f) return from
        if (fraction >= 1f) return to
        val a = (android.graphics.Color.alpha(from) +
            (android.graphics.Color.alpha(to) - android.graphics.Color.alpha(from)) *
                fraction).toInt()
        val r = (android.graphics.Color.red(from) +
            (android.graphics.Color.red(to) - android.graphics.Color.red(from)) *
                fraction).toInt()
        val g = (android.graphics.Color.green(from) +
            (android.graphics.Color.green(to) - android.graphics.Color.green(from)) *
                fraction).toInt()
        val b = (android.graphics.Color.blue(from) +
            (android.graphics.Color.blue(to) - android.graphics.Color.blue(from)) *
                fraction).toInt()
        return android.graphics.Color.argb(a, r, g, b)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isClickable) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                if (hit(event)) {
                    performClick()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        val next = !state
        setChecked(next, true)
        onChange?.invoke(next)
        return true
    }

    private fun hit(event: MotionEvent): Boolean {
        return event.x >= 0f && event.x <= width.toFloat() &&
            event.y >= 0f && event.y <= height.toFloat()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = state
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
