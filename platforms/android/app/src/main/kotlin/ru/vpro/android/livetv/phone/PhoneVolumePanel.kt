// PhoneVolumePanel.kt — громкость телевизора с телефона: накладка и ползунок.
// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Регулятор громкости телевизора — прямоугольный ползунок-фейдер.
 *
 * Требование владельца: «сделать регулятор громкости в виде красивого
 * прямоугольного регулятора». Поэтому это не системный SeekBar и не тонкая
 * линия с кружком, а плитка: скруглённый прямоугольник с тёмным градиентом,
 * бликом сверху и тонким контуром — тот же язык, что у индикатора пульта
 * ([RemoteControlView]) и цветных клавиш. Внутри плитки лежит утопленное поле,
 * разделённое на 24 сегмента: заполненные читаются как шкала уровня и идут
 * градиентом от акцента к цвету сигнала, пустые — едва заметные клетки. По
 * шкале ездит яркая ручка-ползунок с подсветкой.
 *
 * Палец работает как на настоящем фейдере: касание в любом месте полосы сразу
 * переносит ручку туда, а не требует «взять» её точно. Поэтому вертикальная
 * точность нажатия не важна, и полосой удобно пользоваться, держа телефон одной
 * рукой.
 *
 * Значение живёт в процентах ([VolumeScale]): 0 — тишина, 100 — максимум.
 * Отправку на телевизор решает накладка [PhoneVolumePanel] — она же гасит
 * частоту команд, чтобы палец не превращался в поток запросов.
 */
internal class VolumeSliderView(context: Context) : View(context) {

    // MARK: - Вложенные типы

    /** Слушатель хода ползунка. */
    interface Listener {
        /** Ручка сдвинулась: уровень изменился, палец ещё на экране. */
        fun onVolumeMoved(percent: Int)

        /** Палец отпущен: значение окончательное, его нужно отправить. */
        fun onVolumeCommitted(percent: Int)
    }

    // MARK: - Кисти и геометрия

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    private val well = RectF()
    private val segment = RectF()
    private val knob = RectF()
    private val glow = RectF()
    private var trackRadius = 0f
    private var wellRadius = 0f
    private var segmentGap = 0f
    private var segmentWidth = 0f
    private var knobWidth = 0f

    // MARK: - Свойства

    private var listener: Listener? = null
    private var percent = DEFAULT_PERCENT
    private var dragging = false
    /** Номер последней пройденной ступени: по нему щёлкает виброотклик. */
    private var lastTick = -1

    // MARK: - Публичный интерфейс

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    /** Текущий уровень, 0..100. */
    fun volume(): Int = percent

    /**
     * Показать уровень, не уведомляя слушателя: так шкала догоняет телевизор,
     * когда тот сам изменил громкость, и это не считается правкой пальцем.
     */
    fun setVolume(value: Int) {
        val next = VolumeScale.clamp(value)
        if (next == percent) return
        percent = next
        lastTick = percent / TICK_STEP
        updateDescription()
        invalidate()
    }

    fun isDragging(): Boolean = dragging

    // MARK: - Инициализация

    init {
        isClickable = true
        updateDescription()
    }

    // MARK: - Измерение и геометрия

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val width = w.toFloat()
        val height = h.toFloat()
        // Плитка занимает почти всю высоту вью: остаток сверху и снизу — место
        // под тень и под выступающую за полосу ручку.
        val side = height * 0.03f
        track.set(side, height * 0.16f, width - side, height * 0.84f)
        trackRadius = track.height() * 0.26f
        val inset = track.height() * 0.18f
        well.set(track.left + inset, track.top + inset,
            track.right - inset, track.bottom - inset)
        wellRadius = well.height() * 0.34f
        // Сегментов ровно столько, чтобы клетка читалась шкалой, а не мозаикой:
        // при 24 клетках на ширину карточки телефона каждая около 10 dp.
        segmentGap = max(height * 0.045f, 1f)
        segmentWidth = (well.width() - (SEGMENT_COUNT - 1) * segmentGap) / SEGMENT_COUNT
        knobWidth = track.height() * 0.30f
    }

    // MARK: - Рисование

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (track.isEmpty) return
        drawTrack(canvas)
        drawSegments(canvas)
        drawKnob(canvas)
    }

    /** Плитка: тень, тёмный градиент, блик сверху и тонкий контур. */
    private fun drawTrack(canvas: Canvas) {
        // Тень под плиткой: она отделяет регулятор от карточки, а не сливает их.
        canvas.save()
        canvas.translate(0f, track.height() * 0.06f)
        fill.shader = null
        fill.color = UiTheme.Remote.shadow
        canvas.drawRoundRect(track, trackRadius, trackRadius, fill)
        canvas.restore()

        fill.shader = LinearGradient(
            0f, track.top, 0f, track.bottom,
            UiTheme.Remote.dpadFaceTop, UiTheme.Remote.dpadWell, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(track, trackRadius, trackRadius, fill)

        // Блик на верхней половине: поверхность читается выпуклой.
        canvas.save()
        clipRounded(canvas, track, trackRadius)
        fill.shader = LinearGradient(
            0f, track.top, 0f, track.top + track.height() * 0.5f,
            UiTheme.Remote.glossTop, UiTheme.Remote.glossFade, Shader.TileMode.CLAMP
        )
        canvas.drawRect(track.left, track.top,
            track.right, track.top + track.height() * 0.5f, fill)
        canvas.restore()

        line.strokeWidth = max(1f, track.height() * 0.016f)
        line.color = UiTheme.Remote.outline
        canvas.drawRoundRect(track, trackRadius, trackRadius, line)
    }

    /**
     * Сегменты шкалы. Заполненные идут общим градиентом акцент → сигнал:
     * цвет течёт по полосе, поэтому шкала читается одним уровнем, а не
     * набором разноцветных клеток.
     */
    private fun drawSegments(canvas: Canvas) {
        fill.shader = null
        fill.color = PhoneUi.alphaColor(UiTheme.black, 0.55f)
        canvas.drawRoundRect(well, wellRadius, wellRadius, fill)

        val filled = percent * SEGMENT_COUNT / VolumeScale.MAX_PERCENT
        // Градиент строится один раз на всю заполненную часть: цвет течёт по
        // шкале слева направо, поэтому клетки не выглядят разными кнопками.
        val filledShader = if (filled > 0) {
            LinearGradient(
                well.left, 0f,
                well.left + (filled * (segmentWidth + segmentGap)).coerceAtLeast(1f), 0f,
                UiTheme.accent, UiTheme.signal, Shader.TileMode.CLAMP
            )
        } else {
            null
        }
        for (i in 0 until SEGMENT_COUNT) {
            val left = well.left + i * (segmentWidth + segmentGap)
            segment.set(left, well.top, left + segmentWidth, well.bottom)
            val radius = min(segmentWidth, segment.height()) * 0.30f
            if (i < filled) {
                fill.shader = filledShader
            } else {
                fill.shader = null
                fill.color = UiTheme.State.selectedSoft
            }
            canvas.drawRoundRect(segment, radius, radius, fill)
        }
        fill.shader = null
    }

    /** Ручка-ползунок: подсветка, светлый корпус и тонкий контур. */
    private fun drawKnob(canvas: Canvas) {
        val center = well.left + well.width() * percent / VolumeScale.MAX_PERCENT
        val half = knobWidth / 2f
        knob.set(
            (center - half).coerceAtLeast(track.left + knobWidth * 0.2f),
            track.top + track.height() * 0.04f,
            (center + half).coerceAtMost(track.right - knobWidth * 0.2f),
            track.bottom - track.height() * 0.04f
        )

        // Подсветка вокруг ручки: акцентное свечение, а не вторая тень.
        glow.set(knob)
        val spread = knob.width() * 0.55f
        glow.inset(-spread, -spread * 0.55f)
        fill.shader = null
        fill.color = UiTheme.State.selectedSoft
        canvas.drawRoundRect(glow, glow.height() * 0.5f, glow.height() * 0.5f, fill)

        fill.shader = LinearGradient(
            0f, knob.top, 0f, knob.bottom,
            0xE6FFFFFF.toInt(), 0x66FFFFFF, Shader.TileMode.CLAMP
        )
        val radius = knob.width() * 0.34f
        canvas.drawRoundRect(knob, radius, radius, fill)
        line.strokeWidth = max(1f, knob.width() * 0.10f)
        line.color = 0xCCFFFFFF.toInt()
        canvas.drawRoundRect(knob, radius, radius, line)
        fill.shader = null
    }

    private fun clipRounded(canvas: Canvas, rect: RectF, radius: Float) {
        val path = android.graphics.Path()
        path.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
        canvas.clipPath(path)
    }

    // MARK: - Касания

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                // Накладка живёт в прокручиваемом родителе нет, но жест всё
                // равно объявляем своим: ползунок не должен уступать его никому.
                parent?.requestDisallowInterceptTouchEvent(true)
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                moveTo(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                moveTo(event.x)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                moveTo(event.x)
                performClick()
                listener?.onVolumeCommitted(percent)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** Ставит уровень по горизонтали касания: полоса работает как фейдер. */
    private fun moveTo(x: Float) {
        if (well.width() <= 0f) return
        val fraction = ((x - well.left) / well.width()).coerceIn(0f, 1f)
        val value = (fraction * VolumeScale.MAX_PERCENT).roundToInt()
        val clamped = VolumeScale.clamp(value)
        if (clamped == percent) return
        percent = clamped
        val tick = percent / TICK_STEP
        if (tick != lastTick) {
            lastTick = tick
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        updateDescription()
        invalidate()
        listener?.onVolumeMoved(percent)
    }

    private fun updateDescription() {
        contentDescription = context.getString(R.string.phone_volume_description) +
            " " + percent + "%"
    }

    companion object {
        /** Уровень по умолчанию: телевизор ещё не прислал свой. */
        private const val DEFAULT_PERCENT = 50

        /** Клеток на шкале: читается как уровень, но не как мозаика. */
        private const val SEGMENT_COUNT = 24

        /** Шаг виброотклика: каждые 5 % рука чувствует пройденную ступень. */
        private const val TICK_STEP = 5
    }
}

/**
 * Накладка «Громкость ТВ»: заголовок, процент, ползунок и подсказка.
 *
 * Открывается кнопкой AUDIO на пульте ([RemoteControlView]) — это и было
 * требованием владельца: «при нажатии на пульте кнопки аудио — выводить диалог,
 * где можно, двигая пальцем, изменять уровень громкости». Правки уходят на
 * телевизор сразу: палец и есть подтверждение, отдельной кнопки «применить»
 * нет.
 *
 * Частота команд ограничена: при движении палец присылает десятки событий в
 * секунду, а телевизору и сети столько не нужно — промежуточные значения
 * отбрасываются, последнее всегда уходит при отпускании. Это и есть
 * [SEND_INTERVAL_MS].
 *
 * Накладка следует за телевизором: если громкость изменили его аппаратным
 * пультом, шкала переедет на новое значение (состояние приходит push-циклом
 * связки). Пока палец на ползунке, шкалу не трогаем.
 */
internal class PhoneVolumePanel(
    private val context: Context,
    private val host: Host
) {

    // MARK: - Вложенные типы

    /** Чем накладка связана с телевизором. */
    interface Host {
        /** Уровень с ползунка: отправить на телевизор. */
        fun onVolumeLevel(percent: Int)

        /** Последний уровень, присланный телевизором; -1 — неизвестен. */
        fun tvVolumePercent(): Int

        /** Кнопка Mute: выключить звук (true) или вернуть его (false). */
        fun onMute(muted: Boolean)

        /** Выключен ли звук телевизора прямо сейчас. */
        fun tvMuted(): Boolean
    }

    // MARK: - Свойства

    private val handler = Handler(Looper.getMainLooper())
    private var overlay: FrameLayout? = null
    private var slider: VolumeSliderView? = null
    private var valueText: TextView? = null
    /** Кнопка Mute — на месте прежней «Закрыть». */
    private var muteButton: TextView? = null
    /** Звук телевизора выключен: уровень при этом прежний. */
    private var muted = false
    /** Момент последней отправки: по нему считается [SEND_INTERVAL_MS]. */
    private var lastSentAt = 0L
    /** Уровень, ждущий отправки; -1 — очередь пуста. */
    private var pending = -1
    private val sendTask = Runnable {
        val value = pending
        if (value >= 0) send(value)
    }

    // MARK: - Публичный интерфейс

    fun isShown(): Boolean = overlay != null

    /** Показать накладку поверх экрана; повторный вызов только сверяет шкалу. */
    fun show(parent: ViewGroup) {
        if (overlay != null) {
            syncFromTv()
            return
        }
        val initial = tvVolume()
        val overlay = FrameLayout(context)
        overlay.setBackgroundColor(UiTheme.Surface.scrim)
        overlay.isClickable = true
        overlay.setOnClickListener { hide() }

        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = PhoneUi.stroke(
            context, UiTheme.Surface.dialog, UiTheme.Line.accentStroke, 1f, 20f
        )
        card.setPadding(dp(18f), dp(16f), dp(18f), dp(14f))
        // Карточка забирает касание себе: закрытие — только по затемнению,
        // чтобы случайное движение внутри не гасило регулятор.
        card.isClickable = true

        // Заголовок: слева подпись, справа крупный процент.
        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(
            PhoneUi.label(context, context.getString(R.string.phone_volume_title), PhoneUi.DIM),
            PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        muted = host.tvMuted()
        val value = PhoneUi.text(context, valueLabel(initial), 24f,
            valueColor(), true)
        value.gravity = Gravity.END
        header.addView(value, PhoneUi.linear(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        card.addView(header, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val slider = VolumeSliderView(context)
        val sliderParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, dp(64f))
        sliderParams.topMargin = dp(12f)
        slider.setVolume(initial)
        slider.setListener(object : VolumeSliderView.Listener {
            override fun onVolumeMoved(percent: Int) {
                renderValue(value, percent)
                queue(percent)
            }

            override fun onVolumeCommitted(percent: Int) {
                renderValue(value, percent)
                send(percent)
            }
        })
        card.addView(slider, sliderParams)

        val hint = PhoneUi.text(
            context, context.getString(R.string.phone_volume_hint), 10.5f, PhoneUi.DIM, false
        )
        val hintParams = PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintParams.topMargin = dp(8f)
        card.addView(hint, hintParams)

        // Кнопка Mute — на месте прежней «Закрыть»: заглушить телевизор, не
        // меняя уровня, зрителю нужно чаще, чем закрыть накладку, а закрыть её
        // можно BACK или касанием затемнения. Это и есть требование владельца:
        // «вместо кнопки закрыть сделать кнопку и поддержку на телевизоре
        // кнопки Mute — не меняя громкости отключить звук или включить».
        val mute = PhoneUi.text(context, "", 13f, PhoneUi.DIM, true)
        mute.gravity = Gravity.CENTER
        mute.setOnClickListener { toggleMute() }
        val muteParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f))
        muteParams.topMargin = dp(12f)
        card.addView(mute, muteParams)

        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
        cardParams.leftMargin = dp(20f)
        cardParams.rightMargin = dp(20f)
        overlay.addView(card, cardParams)

        this.overlay = overlay
        this.slider = slider
        this.valueText = value
        this.muteButton = mute
        renderMute()
        lastSentAt = 0L
        pending = -1
        parent.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    /** Убрать накладку; повторный вызов безопасен. */
    fun hide() {
        val overlay = overlay ?: return
        handler.removeCallbacks(sendTask)
        pending = -1
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        this.overlay = null
        slider = null
        valueText = null
        muteButton = null
    }

    /**
     * Подтянуть шкалу к телевизору: громкость могли изменить его собственным
     * пультом. Пока палец на ползунке или ждёт отправки правка, шкала стоит на
     * месте — иначе она отскакивала бы между шагами пальца.
     */
    fun syncFromTv() {
        val slider = slider ?: return
        val value = valueText ?: return
        // Звук мог выключить или вернуть аппаратный пульт телевизора: метку на
        // кнопке обновляем всегда, шкалу — только когда палец её не держит.
        val tvMuted = host.tvMuted()
        if (tvMuted != muted) {
            muted = tvMuted
            renderValue(value, slider.volume())
            renderMute()
        }
        if (slider.isDragging() || pending >= 0) return
        val percent = tvVolume()
        if (slider.volume() == percent) return
        slider.setVolume(percent)
        renderValue(value, percent)
    }

    // MARK: - Mute

    /**
     * Переключает звук телевизора, не трогая уровень.
     *
     * Нажатие применяется сразу и на месте: ждать ответа телевизора, чтобы
     * показать состояние, значит показывать зрителю неправду между нажатием и
     * приходом состояния. Если телевизор откажет, следующий кадр состояния
     * вернёт метку в настоящее положение.
     */
    private fun toggleMute() {
        muted = !muted
        renderMute()
        val value = valueText
        val slider = slider
        if (value != null && slider != null) renderValue(value, slider.volume())
        host.onMute(muted)
    }

    /** Рисует кнопку Mute: текст, цвет и подпись TalkBack по состоянию. */
    private fun renderMute() {
        val button = muteButton ?: return
        button.text = context.getString(
            if (muted) R.string.phone_volume_unmute else R.string.phone_volume_mute
        )
        // Выключенный звук — состояние, а не нажатие: кнопка светится
        // акцентом и обводкой, чтобы зритель видел причину тишины.
        button.setTextColor(if (muted) PhoneUi.ACCENT else PhoneUi.DIM)
        button.background = PhoneUi.ripple(
            context,
            PhoneUi.stroke(
                context,
                if (muted) UiTheme.State.signalSoft else UiTheme.State.focus,
                if (muted) UiTheme.Line.accentStroke else UiTheme.transparent,
                1f,
                14f
            )
        )
    }

    /** Подпись уровня: при выключенном звуке вместо процента стоит метка. */
    private fun renderValue(view: TextView, percent: Int) {
        view.text = valueLabel(percent)
        view.setTextColor(valueColor())
    }

    /** Что печатать в шапке: процент или честную метку «без звука». */
    private fun valueLabel(percent: Int): String =
        if (muted) context.getString(R.string.phone_volume_muted)
        else format(percent)

    /** Цвет подписи: тишина помечена цветом избранного, а не громкости. */
    private fun valueColor(): Int = if (muted) PhoneUi.FAVOURITE else PhoneUi.ACCENT

    // MARK: - Отправка

    /** Поставить уровень в очередь: чаще [SEND_INTERVAL_MS] не отправляем. */
    private fun queue(percent: Int) {
        pending = percent
        val since = SystemClock.uptimeMillis() - lastSentAt
        if (since >= SEND_INTERVAL_MS) {
            send(percent)
            return
        }
        handler.removeCallbacks(sendTask)
        handler.postDelayed(sendTask, SEND_INTERVAL_MS - since)
    }

    private fun send(percent: Int) {
        handler.removeCallbacks(sendTask)
        pending = -1
        lastSentAt = SystemClock.uptimeMillis()
        // Смена уровня сама возвращает звук — так ведёт себя телевизор, и для
        // зрителя это естественно: он потянул громкость. Метку снимаем сразу,
        // чтобы «без звука» не висело поверх уже звучащего телевизора.
        if (muted) {
            muted = false
            renderMute()
            val value = valueText
            if (value != null) renderValue(value, percent)
        }
        host.onVolumeLevel(percent)
    }

    // MARK: - Служебное

    /** Уровень телевизора в процентах; неизвестен — середина шкалы. */
    private fun tvVolume(): Int {
        val percent = host.tvVolumePercent()
        return if (percent < 0) DEFAULT_PERCENT else VolumeScale.clamp(percent)
    }

    private fun format(percent: Int): String =
        context.getString(R.string.phone_volume_percent, percent)

    private fun dp(value: Float): Int = PhoneUi.dp(context, value)

    companion object {
        /**
         * Не чаще одной команды за 90 мс: палец присылает события чаще, а
         * телевизор всё равно округляет уровень до шага своего потока. При
         * отпускании последнее значение уходит всегда, поэтому регулятор не
         * «залипает» между шагами.
         */
        private const val SEND_INTERVAL_MS = 90L

        /** Уровень, с которого начинается шкала, когда телевизор молчит. */
        private const val DEFAULT_PERCENT = 50
    }
}
