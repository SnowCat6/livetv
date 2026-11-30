// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.View

/**
 * Экран состояния канала: вместо чёрного кадра при переключении и на
 * аудиоканалах — векторная картинка с данными канала и программой из EPG.
 *
 * Анимация — по вертикальной синхронизации. Фаза — непрерывный накопитель от
 * настенных часов ([StageClock]). Индикатор рисуется шейдерами
 * ([StageIndicator]); при ошибке сигнала он краснеет, волны рвутся, а от
 * кольца разлетаются частицы эфира.
 */
internal class ChannelStageView(context: Context) : View(context) {

    companion object {
        private const val RING_CY = 0.50f
        private const val RING_RADIUS_WIDTH = 0.1075f
        private const val RING_RADIUS_HEIGHT = 0.15f
        private const val RING_OUTER = 1.58f
        private const val RING_MARGIN_DP = 56f

        private val COLOR_INK = UiTokens.INK
        private val COLOR_MUTED = UiTokens.MUTED
        private val COLOR_DIM = UiTokens.DIM
        private val COLOR_ACCENT = UiTokens.ACCENT
        private val COLOR_SIGNAL = UiTokens.SIGNAL
        private val COLOR_LIVE = UiTokens.LIVE

        private val BOLD = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    // MARK: - Свойства

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val ringDirty = Rect()
    private val path = Path()

    private val clock = StageClock()

    // Вся правая иконка — в одном классе: он знает, как выглядит каждое
    // состояние. Здесь только текущее состояние, без россыпи флагов.
    private val painter = StageIconPainter(context)
    private var visual: StageVisual = StageVisual.ON_AIR_TV
    private val choreographer: Choreographer

    private val backdrop: Drawable?

    /**
     * Кадр стенда съёмки: подготовленная картинка вместо аппаратного видео.
     * Выставляет её только стенд, и только в отладочной сборке; в обычной работе
     * здесь null, и экран канала рисуется на штатном фоне.
     */
    internal var demoBackdrop: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    private var ringCx = 0f
    private var ringCy = 0f
    private var ringRadius = 0f

    private var titleLine = ""
    private var titleLine2 = ""
    private var nowLine = ""
    private var nowLine2 = ""
    private var nextShown = ""
    private var nextShown2 = ""
    private var statusShown = ""
    private var textLeft = 0f
    private var textTop = 0f
    private var textWidth = 0f

    private var videoMode = false
    private var signalError = false
    private var number = ""
    private var name = ""
    private var programNow = ""
    private var programNext = ""
    private var nextLine = ""
    private var note = ""

    // Экран проблемы: нет тюнера, нет каналов, нет доступа к списку. Вёрстка
    // остаётся канальной, меняются подписи и знак в кольце, поэтому пустого
    // фона зритель не видит.
    private var problemMode = false
    private var problemTitle = ""
    private var problemDetail = ""
    private var problemAction = ""
    private var problemBadge = ""

    private var animationRequested = false
    private var frameScheduled = false
    private var reduceMotion = false
    private var phaseSeconds = 0.0
    /**
     * Сколько кадров индикатор пропускает. Долгое ожидание сигнала не имеет
     * права занимать весь кадр: по журналу опорного ТВ простаивающий экран на
     * полной частоте давал 85 % процессора. Значение приходит от
     * [ru.vpro.android.livetv.TuneStall] через [setWaitElapsedMs].
     */
    private var frameStride = 1
    private var frameCounter = 0L

    private val badgeTv: String
    private val badgeRadio: String
    private val modeTv: String
    private val modeRadio: String
    private val nowPlaying: String
    private val problemLabel: String
    private val noProgram: String
    private val channelGeneric: String
    private val tuning: String
    private val audioNote: String

    private lateinit var frameCallback: Choreographer.FrameCallback

    // MARK: - Инициализация

    init {
        badgeTv = context.getString(R.string.stage_badge_tv)
        badgeRadio = context.getString(R.string.stage_badge_radio)
        modeTv = context.getString(R.string.stage_mode_tv)
        modeRadio = context.getString(R.string.stage_mode_radio)
        nowPlaying = context.getString(R.string.stage_now_playing)
        problemLabel = context.getString(R.string.stage_problem_label)
        noProgram = context.getString(R.string.stage_no_program)
        channelGeneric = context.getString(R.string.channel_generic)
        tuning = context.getString(R.string.stage_tuning)
        audioNote = context.getString(R.string.stage_audio_note)
        choreographer = Choreographer.getInstance()
        @Suppress("DEPRECATION")
        backdrop = context.getDrawable(R.drawable.app_background)
        phaseSeconds = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
        frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
            frameScheduled = false
            if (!animationRequested || windowVisibility != VISIBLE
                || !isAttachedToWindow
            ) return@FrameCallback
            // Долгое ожидание сигнала: кадры индикатора пропускаются, чтобы
            // экран «настройка» не отбирал процессор у самого тюнера. Фаза
            // считается от настенных часов, поэтому кольцо не прыгает.
            frameCounter++
            if (frameStride > 1 && frameCounter % frameStride != 0L) {
                frameScheduled = true
                choreographer.postFrameCallback(frameCallback)
                return@FrameCallback
            }
            phaseSeconds = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
            invalidateRing()
            frameScheduled = true
            choreographer.postFrameCallback(frameCallback)
        }
    }

    // MARK: - Данные

    fun setContent(video: Boolean, channelNumber: String?, channelName: String?,
                   now: String?, next: String?, statusNote: String?,
                   error: Boolean = false) {
        val safeNumber = channelNumber ?: ""
        val safeName = channelName ?: ""
        val safeNow = now ?: ""
        val safeNext = next ?: ""
        val safeNote = statusNote ?: ""
        if (!problemMode && videoMode == video && signalError == error && number == safeNumber
            && name == safeName && programNow == safeNow && programNext == safeNext
            && note == safeNote
        ) return
        // Канал снова показывается: экран проблемы уступает обычному экрану.
        problemMode = false
        videoMode = video
        signalError = error
        visual = StageVisual.ofOnAir(video, error)
        number = safeNumber
        name = safeName
        programNow = safeNow
        programNext = safeNext
        note = safeNote
        nextLine = if (programNext.isEmpty()) ""
        else context.getString(R.string.stage_next, programNext)
        val description = StringBuilder(context.getString(
            if (video) R.string.stage_desc_tv else R.string.stage_desc_radio, number, name
        ))
        if (programNow.isNotEmpty()) {
            description.append(context.getString(R.string.stage_desc_now, programNow))
        }
        if (note.isNotEmpty()) {
            description.append(context.getString(R.string.stage_desc_note, note))
        }
        contentDescription = description.toString()
        refreshTextLayout()
        invalidate()
    }

    /**
     * Экран проблемы вместо пустого фона: нет тюнера, нет каналов, нет доступа
     * к списку каналов.
     *
     * Вёрстка намеренно та же, что у канала: чип режима, крупный заголовок,
     * подпись, пояснение и строка состояния на своих местах. Меняются только
     * подписи и знак в кольце, а цвет уходит в сигнальный: зритель видит
     * знакомый экран канала, а не пустоту, и сразу понимает, что случилось.
     */
    fun setProblem(
        title: String?,
        detail: String?,
        action: String?,
        statusNote: String?,
        badge: String?,
        problemVisual: StageVisual = StageVisual.NO_CHANNELS
    ) {
        val safeTitle = (title ?: "").trim()
        val safeDetail = (detail ?: "").trim()
        val safeAction = (action ?: "").trim()
        val safeNote = (statusNote ?: "").trim()
        val safeBadge = (badge ?: "").trim()
        if (problemMode && problemTitle == safeTitle && problemDetail == safeDetail
            && problemAction == safeAction && note == safeNote && problemBadge == safeBadge
        ) return
        problemMode = true
        // Состояние берётся из общего списка: риски телевизионные, волны рвутся,
        // знак — предупреждение. Раньше здесь стоял `videoMode = false`, и
        // иконка проблемы рисовалась эквалайзером радио.
        visual = problemVisual
        signalError = visual.error
        videoMode = visual.tvBars
        problemTitle = safeTitle
        problemDetail = safeDetail
        problemAction = safeAction
        problemBadge = safeBadge
        number = ""
        name = safeTitle
        programNow = safeDetail
        programNext = ""
        nextLine = safeAction
        note = safeNote
        contentDescription = context.getString(
            R.string.stage_desc_problem, safeTitle, safeDetail, safeAction
        )
        refreshTextLayout()
        invalidate()
    }

    /** Экран проблемы сейчас показан: канал его ещё не вытеснил. */
    fun isProblemShown(): Boolean = problemMode

    // MARK: - Жизненный цикл анимации

    fun startAnimation() {
        animationRequested = !reduceMotion
        phaseSeconds = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
        if (reduceMotion) {
            invalidate()
            return
        }
        scheduleFrame()
    }

    fun setReduceMotion(value: Boolean) {
        if (reduceMotion == value) return
        reduceMotion = value
        if (value) {
            stopAnimation()
            phaseSeconds = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
            invalidate()
        } else if (visibility == VISIBLE) {
            startAnimation()
        }
    }

    fun stopAnimation() {
        animationRequested = false
        cancelFrame()
    }

    /**
     * Сколько миллисекунд зритель уже ждёт сигнал на этом экране: чем дольше,
     * тем реже индикатор перерисовывается ([ru.vpro.android.livetv.TuneStall]).
     *
     * Вызывается владельцем экрана при обновлении строки состояния, поэтому
     * отдельного таймера здесь нет: без обновлений экран и так статичен.
     */
    fun setWaitElapsedMs(elapsedMs: Long) {
        val stride = ru.vpro.android.livetv.TuneStall.frameStride(Math.max(0L, elapsedMs))
        if (stride == frameStride) return
        frameStride = stride
        frameCounter = 0L
        // Переход на разрежённые кадры не должен оставить на экране недорисованное.
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleFrame()
    }

    override fun onDetachedFromWindow() {
        cancelFrame()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) scheduleFrame() else cancelFrame()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) scheduleFrame() else cancelFrame()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateRingGeometry(width, height)
        refreshTextLayout()
        invalidate()
    }

    // MARK: - Публичный интерфейс

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
    }

    // MARK: - Приватные методы

    private fun scheduleFrame() {
        if (reduceMotion || frameScheduled || !animationRequested
            || !isAttachedToWindow
            || windowVisibility != VISIBLE || visibility != VISIBLE
        ) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun cancelFrame() {
        if (!frameScheduled) return
        frameScheduled = false
        choreographer.removeFrameCallback(frameCallback)
    }

    @Suppress("DEPRECATION")
    private fun invalidateRing() {
        if (ringRadius <= 1f) {
            invalidate()
            return
        }
        invalidate(ringDirty)
    }

    private fun updateRingGeometry(width: Int, height: Int) {
        ringRadius = Math.min(width * RING_RADIUS_WIDTH, height * RING_RADIUS_HEIGHT)
        ringCx = ringCenterX(width, ringRadius)
        ringCy = height * RING_CY
        val pad = ringRadius * 1.72f
        ringDirty.set(
            Math.max(0f, ringCx - pad).toInt(),
            Math.max(0f, ringCy - pad).toInt(),
            Math.min(width.toFloat(), ringCx + pad).toInt(),
            Math.min(height.toFloat(), ringCy + pad).toInt()
        )
    }

    private fun ringCenterX(width: Int, radius: Float): Float =
        Math.max(width * 0.55f,
            width - dp(RING_MARGIN_DP) - radius * RING_OUTER)

    private fun refreshTextLayout() {
        val width = width
        val height = height
        if (width <= 0 || height <= 0) return
        textLeft = width * 0.06f
        textTop = height * 0.30f
        textWidth = width * 0.52f

        text.typeface = BOLD
        text.textSize = sp(36f)
        val title = wrapTwoLines(if (name.isEmpty()) channelGeneric else name, textWidth, text)
        titleLine = title.first
        titleLine2 = title.second

        text.typeface = Typeface.DEFAULT
        text.textSize = sp(21f)
        val now = wrapTwoLines(
            if (programNow.isEmpty()) noProgram else programNow, textWidth, text
        )
        nowLine = now.first
        nowLine2 = now.second

        text.textSize = sp(13f)
        // Подсказка что делать тоже переносится: обрезанная на полуслове она
        // теряет смысл ровно там, где экран объясняет причину.
        val next = wrapTwoLines(nextLine, textWidth, text)
        nextShown = next.first
        nextShown2 = next.second
        val status = if (note.isEmpty()) (if (videoMode) tuning else audioNote) else note
        statusShown = ellipsize(status, textWidth, text)
    }

    // MARK: - Рисование

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width
        val height = height
        if (width <= 0 || height <= 0) return
        paint.alpha = 255
        drawBackground(canvas, width, height)
        if (ringRadius <= 1f) {
            updateRingGeometry(width, height)
            if (ringRadius <= 1f) return
        }
        if (!animationRequested) {
            phaseSeconds = clock.phaseSeconds(SystemClock.elapsedRealtimeNanos())
        }
        // Одна точка отрисовки правой иконки на все состояния.
        val badge = when {
            problemMode -> problemBadge
            visual.tvBars -> badgeTv
            else -> badgeRadio
        }
        painter.draw(canvas, ringCx, ringCy, ringRadius, phaseSeconds, visual,
            number, badge)
        drawTexts(canvas, height)
    }

    private fun drawBackground(canvas: Canvas, width: Int, height: Int) {
        demoBackdrop?.let {
            drawDemoPicture(canvas, it, width, height)
            return
        }
        if (backdrop == null) {
            canvas.drawColor(UiTokens.STAGE_BG)
            return
        }
        backdrop.setBounds(0, 0, width, height)
        backdrop.draw(canvas)
    }

    /**
     * Кадр стенда: заполняет экран целиком без искажений (обрезка по краям),
     * поверх — равномерная вуаль, чтобы подписи канала читались так же, как
     * читаются на настоящем эфире.
     */
    private fun drawDemoPicture(canvas: Canvas, picture: Bitmap, width: Int, height: Int) {
        val scale = maxOf(
            width.toFloat() / picture.width.toFloat(),
            height.toFloat() / picture.height.toFloat()
        )
        val drawnWidth = picture.width * scale
        val drawnHeight = picture.height * scale
        val left = (width - drawnWidth) / 2f
        val top = (height - drawnHeight) / 2f
        paint.alpha = 255
        paint.isFilterBitmap = true
        rect.set(left, top, left + drawnWidth, top + drawnHeight)
        canvas.drawBitmap(picture, null, rect, paint)
        paint.isFilterBitmap = false
        paint.style = Paint.Style.FILL
        paint.color = UiTokens.withAlpha(0xFF000000.toInt(), 0x4D)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    /** Цвет подписей: тот же, что у иконки состояния. */
    private fun stageAccent(): Int = painter.accentOf(visual)

    private fun drawTexts(canvas: Canvas, height: Int) {
        val left = textLeft
        val top = textTop
        val accent = stageAccent()
        val tint = UiTokens.withAlpha(accent, if (signalError) 0x2A else 0x1F)

        val chipHeight = sp(30f)
        text.typeface = Typeface.DEFAULT
        text.textAlign = Paint.Align.LEFT
        text.textSize = sp(12f)
        // Чип режима: экран проблемы относится к телевидению, поэтому и на
        // нём «ТЕЛЕВИДЕНИЕ», а не «ЦИФРОВОЕ РАДИО».
        val chip = if (problemMode || videoMode) modeTv else modeRadio
        val chipWidth = text.measureText(chip) + sp(24f)
        val dotRadius = sp(4.5f)

        paint.style = Paint.Style.FILL
        paint.color = COLOR_LIVE
        canvas.drawCircle(left + dotRadius, top + chipHeight / 2f, dotRadius, paint)

        rect.set(
            left + dotRadius * 2f + sp(10f), top,
            left + dotRadius * 2f + sp(10f) + chipWidth, top + chipHeight
        )
        paint.color = tint
        canvas.drawRoundRect(rect, chipHeight / 2f, chipHeight / 2f, paint)

        text.color = accent
        val chipTextX = rect.left + sp(12f)
        val chipBaseline = rect.centerY() - (text.ascent() + text.descent()) / 2f
        canvas.drawText(chip, chipTextX, chipBaseline, text)

        val nameBaseline = top + chipHeight + sp(46f)
        text.typeface = BOLD
        text.color = COLOR_INK
        text.textSize = sp(36f)
        canvas.drawText(titleLine, left, nameBaseline, text)
        if (titleLine2.isNotEmpty()) {
            canvas.drawText(titleLine2, left, nameBaseline + sp(38f), text)
        }

        val labelBaseline = nameBaseline + if (titleLine2.isNotEmpty()) sp(76f) else sp(38f)
        text.typeface = Typeface.DEFAULT
        text.color = COLOR_MUTED
        text.textSize = sp(12f)
        canvas.drawText(if (problemMode) problemLabel else nowPlaying,
            left, labelBaseline, text)

        text.color = COLOR_INK
        text.textSize = sp(21f)
        val nowBaseline = labelBaseline + sp(30f)
        canvas.drawText(nowLine, left, nowBaseline, text)
        if (nowLine2.isNotEmpty()) {
            canvas.drawText(nowLine2, left, nowBaseline + sp(26f), text)
        }

        if (nextShown.isNotEmpty()) {
            text.color = COLOR_DIM
            text.textSize = sp(13f)
            val nextBaseline = nowBaseline + if (nowLine2.isNotEmpty()) sp(52f) else sp(26f)
            canvas.drawText(nextShown, left, nextBaseline, text)
            if (nextShown2.isNotEmpty()) {
                canvas.drawText(nextShown2, left, nextBaseline + sp(20f), text)
            }
        }

        text.color = if (signalError) COLOR_LIVE else COLOR_DIM
        text.textSize = sp(13f)
        canvas.drawText(statusShown, left, height - sp(38f), text)
    }

    /** Две строки по границе слова; вторая при необходимости обрезается. */
    private fun wrapTwoLines(
        value: String,
        maxWidth: Float,
        measure: TextPaint
    ): Pair<String, String> {
        if (value.isEmpty()) return "" to ""
        val fit = measure.breakText(value, true, maxWidth, null)
        if (fit >= value.length) return value to ""
        var cut = fit.coerceAtLeast(1)
        val space = value.lastIndexOf(' ', cut)
        if (space > 1 && space >= cut / 2) cut = space
        val first = value.substring(0, cut).trimEnd()
        val rest = value.substring(cut).trimStart()
        return first to ellipsize(rest, maxWidth, measure)
    }

    private fun ellipsize(value: String, maxWidth: Float, measure: TextPaint): String {
        val cut = TextUtils.ellipsize(value, measure, maxWidth, TextUtils.TruncateAt.END)
        return cut?.toString() ?: ""
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
            resources.displayMetrics)

    private fun dp(value: Float): Float =
        value * resources.displayMetrics.density
}
