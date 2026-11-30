// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue

/**
 * Состояние иконки эфира — единственное место, где решено, как каждый случай
 * выглядит и анимируется ли он.
 *
 * Зачем отдельный тип. Раньше вид правой иконки собирался из двух флагов
 * (`videoMode`, `signalError`), разбросанных по [ChannelStageView], и добавление
 * каждого нового состояния требовало правок в трёх местах: цвет кольца, знак в
 * круге и подпись. Из-за этого экран проблемы рисовался эквалайзером радио
 * (он выставлял `videoMode = false`), хотя речь шла о телевидении.
 *
 * Теперь состояние — это значение [StageVisual]: по нему одной таблицей задано,
 * какие риски рисовать (телевизионные или эквалайзер), рвать ли волны, какой
 * знак стоит в круге и каким цветом. Добавить состояние — одна строка здесь.
 *
 * Поток: главный. Аллокаций в кадре нет: все кисти живут в [StageIconPainter].
 */
internal enum class StageVisual(
    /** true — телевизионные риски вокруг кольца, false — эквалайзер радио. */
    val tvBars: Boolean,
    /** true — волны рвутся, идёт помеха, всё в красном. */
    val error: Boolean,
    /** Знак в круге: воспроизведение, ничего или предупреждение. */
    val glyph: Glyph,
    /** Цвет акцента: спокойный сигнал, акцент радио или тревога. */
    val tone: Tone
) {
    /** Эфир телеканала: зелёные риски, бегущие по кругу. */
    ON_AIR_TV(true, false, Glyph.PLAY, Tone.SIGNAL),

    /** Эфир цифрового радио: эквалайзер, который «дышит». */
    ON_AIR_RADIO(false, false, Glyph.NONE, Tone.ACCENT),

    /** Настройка: как эфир, но подпись говорит «настраиваю». */
    TUNING_TV(true, false, Glyph.PLAY, Tone.SIGNAL),

    /** Сигнал потерян на телеканале: красные рваные риски и помеха. */
    SIGNAL_LOST_TV(true, true, Glyph.PLAY, Tone.LIVE),

    /** Сигнал потерян на радиоканале: красный эквалайзер и помеха. */
    SIGNAL_LOST_RADIO(false, true, Glyph.NONE, Tone.LIVE),

    /** В устройстве нет тюнера: телевизионные риски рвутся, знак «!». */
    NO_TUNER(true, true, Glyph.WARNING, Tone.LIVE),

    /** Тюнер есть, но каналов нет. */
    NO_CHANNELS(true, true, Glyph.WARNING, Tone.LIVE),

    /** Список каналов закрыт системой. */
    NO_ACCESS(true, true, Glyph.WARNING, Tone.LIVE),

    /** Тюнер отклонил настройку на всех каналах. */
    TUNE_FAILED(true, true, Glyph.WARNING, Tone.LIVE);

    /** Знак в круге. */
    internal enum class Glyph { PLAY, NONE, WARNING }

    /** Роль цвета: конкретный оттенок берётся из темы в [StageIconPainter]. */
    internal enum class Tone { SIGNAL, ACCENT, LIVE }

    /** Экран проблемы: причины берутся из `MainActivity.PROBLEM_*`. */
    companion object {
        fun ofProblem(kind: Int): StageVisual = when (kind) {
            MainActivity.PROBLEM_NO_TUNER -> NO_TUNER
            MainActivity.PROBLEM_NO_CHANNELS -> NO_CHANNELS
            MainActivity.PROBLEM_NO_ACCESS -> NO_ACCESS
            MainActivity.PROBLEM_TUNE_FAILED -> TUNE_FAILED
            else -> NO_CHANNELS
        }

        /** Эфир: телеканал или радио, с потерей сигнала или без. */
        fun ofOnAir(tv: Boolean, lost: Boolean): StageVisual = when {
            tv && lost -> SIGNAL_LOST_TV
            tv -> ON_AIR_TV
            lost -> SIGNAL_LOST_RADIO
            else -> ON_AIR_RADIO
        }
    }
}

/**
 * Рисует правую иконку эфира для любого [StageVisual]: кольцо, круг со знаком,
 * подпись и анимированный индикатор.
 *
 * Один класс на все состояния — поэтому исправление вида (толщина кольца,
 * оттенок тревоги, размер знака) действует сразу везде, а не только на том
 * экране, где заметили расхождение. Сюда же смотрит отладочная галерея
 * [StageStatesView]: она показывает все состояния подряд.
 *
 * Поток: главный (вызывается из `View.onDraw`).
 */
internal class StageIconPainter(context: Context) {

    companion object {
        private const val DISC_SCALE = 0.80f
        private const val RING_OUTER_SCALE = 1.06f
        private const val PLAY_SCALE = 0.10f
    }

    private val density: Float = context.resources.displayMetrics.density
    private val indicator = StageIndicator(
        density, UiTokens.SIGNAL, UiTokens.ACCENT, UiTokens.LIVE
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    /** Цвет акцента состояния. */
    fun accentOf(visual: StageVisual): Int = when (visual.tone) {
        StageVisual.Tone.SIGNAL -> UiTokens.SIGNAL
        StageVisual.Tone.ACCENT -> UiTokens.ACCENT
        StageVisual.Tone.LIVE -> UiTokens.LIVE
    }

    /**
     * Полная иконка состояния.
     *
     * @param center подпись в круге: номер канала; для предупреждения не нужна
     * @param badge подпись под кругом: «ТВ», «РАДИО» или причина проблемы
     * @param phase непрерывная фаза анимации, секунды эпохи
     */
    fun draw(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        phase: Double,
        visual: StageVisual,
        center: String,
        badge: String
    ) {
        val accent = accentOf(visual)
        drawRing(canvas, cx, cy, radius, accent, visual.error)
        drawDisc(canvas, cx, cy, radius, accent, visual, center, badge)
        // Индикатор рисуется последним: он живёт поверх кольца и круга, иначе
        // анимация пряталась бы под заливкой диска.
        indicator.draw(canvas, cx, cy, radius, phase, visual.tvBars, visual.error)
    }

    private fun drawRing(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        accent: Int, error: Boolean
    ) {
        val tint = UiTokens.withAlpha(accent, if (error) 0x3A else 0x2E)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.5f)
        paint.color = tint
        canvas.drawCircle(cx, cy, radius, paint)
        paint.color = UiTokens.withAlpha(tint, if (error) 0x1C else 0x14)
        canvas.drawCircle(cx, cy, radius * RING_OUTER_SCALE, paint)
    }

    private fun drawDisc(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, accent: Int,
        visual: StageVisual, center: String, badge: String
    ) {
        paint.style = Paint.Style.FILL
        paint.color = UiTokens.STAGE_DARK
        canvas.drawCircle(cx, cy, radius * DISC_SCALE, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2f)
        paint.color = UiTokens.withAlpha(accent, if (visual.error) 0x66 else 0x40)
        canvas.drawCircle(cx, cy, radius * DISC_SCALE, paint)

        if (visual.glyph == StageVisual.Glyph.PLAY) {
            drawPlay(canvas, cx, cy, radius, accent, visual.error)
        }

        // Знак в круге: у предупреждения это «!», у эфира — номер канала.
        val sign = when (visual.glyph) {
            StageVisual.Glyph.WARNING -> "!"
            else -> if (center.isEmpty()) "—" else center
        }
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
        text.color = accent
        text.textSize = radius * 0.52f
        canvas.drawText(sign, cx, cy + radius * 0.19f, text)

        text.typeface = Typeface.DEFAULT
        text.color = if (visual.error) UiTokens.LIVE else UiTokens.MUTED
        text.textSize = radius * 0.13f
        canvas.drawText(badge, cx, cy + radius * 0.50f, text)
    }

    private fun drawPlay(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        accent: Int, error: Boolean
    ) {
        val size = radius * PLAY_SCALE
        val top = cy - radius * 0.44f
        path.reset()
        path.moveTo(cx - size * 0.45f, top)
        path.lineTo(cx - size * 0.45f, top + size * 1.2f)
        path.lineTo(cx + size * 0.75f, top + size * 0.6f)
        path.close()
        paint.style = Paint.Style.FILL
        paint.color = UiTokens.withAlpha(accent, if (error) 0xDD else 0xAA)
        canvas.drawPath(path, paint)
    }

    private fun dp(value: Float): Float = value * density
}
