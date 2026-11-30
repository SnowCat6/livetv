// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.util.TypedValue
import android.view.Choreographer
import android.view.View

/**
 * Отладочная галерея состояний иконки эфира: все варианты [StageVisual] рядом.
 *
 * Зачем. Раньше проверить, как выглядит и анимируется каждое состояние, можно
 * было только на живом телевизоре и только когда оно само случится: потеря
 * сигнала, отсутствие тюнера, закрытый список каналов. Расхождение вида
 * замечали уже на устройстве.
 *
 * Здесь все состояния рисуются одним и тем же [StageIconPainter], что и на
 * главном экране, поэтому галерея показывает ровно то, что увидит зритель.
 * Открывается отладочным ключом `livetv_open states` только в debug-сборке.
 *
 * Поток: главный (Choreographer).
 */
internal class StageStatesView(context: Context) : View(context) {

    companion object {
        private const val COLUMNS = 5
        private const val ROW_HEIGHT_DP = 196f
        private const val TITLE_DP = 24f
    }

    private val painter = StageIconPainter(context)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clock = StageClock()
    private val choreographer = Choreographer.getInstance()

    private var phase = 0.0
    private var animationRequested = true
    private var frameScheduled = false

    /** Порядок показа: сначала то, что видно каждый день, затем редкое. */
    private val order = StageVisual.values()

    // Тип указан явно: лямбда ссылается на себя через `frameCallback`, и без
    // аннотации вывод типа зацикливается.
    private val frameCallback: Choreographer.FrameCallback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                frameScheduled = false
                if (!animationRequested || windowVisibility != VISIBLE
                    || !isAttachedToWindow
                ) {
                    return
                }
                phase = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
                invalidate()
                frameScheduled = true
                choreographer.postFrameCallback(this)
            }
        }

    init {
        @Suppress("DEPRECATION")
        background = context.getDrawable(R.drawable.app_background)
        contentDescription = context.getString(R.string.stage_states_title)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleFrame()
    }

    override fun onDetachedFromWindow() {
        cancelFrame()
        super.onDetachedFromWindow()
    }

    private fun scheduleFrame() {
        if (frameScheduled || !isAttachedToWindow) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun cancelFrame() {
        if (!frameScheduled) return
        frameScheduled = false
        choreographer.removeFrameCallback(frameCallback)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width
        val height = height
        if (width <= 0 || height <= 0) return
        val titleSize = sp(TITLE_DP)
        val rowHeight = dp(ROW_HEIGHT_DP)
        val cellWidth = width.toFloat() / COLUMNS

        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = titleSize
        text.color = UiTokens.INK
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(context.getString(R.string.stage_states_title),
            dp(28f), dp(44f), text)

        text.typeface = Typeface.DEFAULT
        text.textSize = sp(12f)
        text.color = UiTokens.MUTED
        canvas.drawText(context.getString(R.string.stage_states_hint),
            dp(28f), dp(44f) + sp(22f), text)

        val top = dp(88f)
        // Радиус ограничен и высотой строки, и шириной ячейки: при пяти
        // колонках он упирается в ширину, иначе иконки наезжают друг на друга.
        val radius = Math.min(rowHeight * 0.19f, cellWidth * 0.22f)
        for (index in order.indices) {
            val visual = order[index]
            val column = index % COLUMNS
            val row = index / COLUMNS
            val cx = cellWidth * column + cellWidth / 2f
            val cy = top + rowHeight * row + rowHeight / 2f
            if (cy - rowHeight > height) break
            painter.draw(canvas, cx, cy, radius, phase, visual, "", badgeOf(visual))
            drawLabel(canvas, visual, cx, cy, radius)
        }
    }

    private fun drawLabel(
        canvas: Canvas, visual: StageVisual, cx: Float, cy: Float, radius: Float
    ) {
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = sp(10f)
        text.color = UiTokens.INK
        text.textAlign = Paint.Align.CENTER
        // Подпись ниже круга с запасом: индикатор рисует волны и частицы за
        // пределами кольца, и подпись вплотную к графике «врезалась» в неё.
        canvas.drawText(visual.name, cx, cy + radius * 1.72f, text)
    }

    /** Подпись под кругом — та же, что на главном экране. */
    private fun badgeOf(visual: StageVisual): String = when (visual) {
        StageVisual.ON_AIR_TV, StageVisual.TUNING_TV ->
            context.getString(R.string.stage_badge_tv)
        StageVisual.ON_AIR_RADIO -> context.getString(R.string.stage_badge_radio)
        StageVisual.SIGNAL_LOST_TV -> context.getString(R.string.problem_tune_failed_badge)
        StageVisual.SIGNAL_LOST_RADIO -> context.getString(R.string.stage_badge_radio)
        StageVisual.NO_TUNER -> context.getString(R.string.problem_no_tuner_badge)
        StageVisual.NO_CHANNELS -> context.getString(R.string.problem_no_channels_badge)
        StageVisual.NO_ACCESS -> context.getString(R.string.problem_no_access_badge)
        StageVisual.TUNE_FAILED -> context.getString(R.string.problem_tune_failed_badge)
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
            resources.displayMetrics)

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
