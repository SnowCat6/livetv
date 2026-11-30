// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

import java.util.Collections

/**
 * Таймлайн программы передач: каналы по вертикали, время по горизонтали.
 *
 * Основной вид диалога программы передач на ТВ и экрана программы в
 * ландшафте на телефоне. Рисует только видимое окно: до шести каналов и
 * четыре часа (восемь слотов по 30 минут). Данные приходят через [Host],
 * поэтому вид не зависит от источника: ТВ берёт их из [LiveCache],
 * телефон — из [PhoneData].
 *
 * Управление пультом: ↑↓ — канал (положение курсора по времени не
 * меняется), ←→ — передача (окно времени следует за выбором); на краях
 * списка передач — упор, заворот кольцом не делается ([ProgramNav]); OK — смотреть
 * канал, если выбранная передача идёт сейчас, а прошедшую или будущую —
 * добавить в избранное и обратно (★ работает так же), жёлтая — напоминание,
 * синяя — вернуться к текущему времени. На телефоне: сдвиг — время и каналы,
 * нажатие — смотреть, удержание — избранная передача.
 *
 * Автор: SnowCat.
 */
internal class EpgGridView(context: Context, private val host: Host) : View(context) {

    interface Host {
        fun gridChannels(): List<TvApi.Channel>
        fun gridPrograms(channelId: Long): List<TvApi.Program>?
        fun gridCurrentChannelId(): Long
        fun onGridTune(channel: TvApi.Channel?)
        fun gridIsFavourite(title: String?): Boolean
        fun onGridFavourite(program: TvApi.Program?)
        fun onGridRemind(channel: TvApi.Channel?, program: TvApi.Program?)
    }

    // MARK: - Свойства

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val channels = ArrayList<TvApi.Channel>()
    private var programs: List<TvApi.Program> = Collections.emptyList()

    private var selected = 0
    private var selectedProgram = -1
    /**
     * Выбор в сетке изменился: экран обновляет подпись выбранной передачи.
     * Телефон её не показывает и слушатель не ставит; на телевизоре подпись
     * держит полное название, которое в блок сетки целиком не помещается.
     */
    @JvmField var onSelectionChanged: (() -> Unit)? = null
    /** Момент времени под курсором: вертикальное движение его не сдвигает. */
    private var focusTimeMs = 0L
    private var firstVisible = 0
    private var windowStartMs = 0L

    /**
     * Окно ждёт центрирования по «сейчас», но ширина ещё неизвестна: вид
     * открывают до раскладки, а центр считается по фактической ширине.
     */
    private var pendingCenterOnNow = false
    private var channelColumn = 0f
    private var headerHeight = 0f
    private var rowHeight = 0f
    private var slotWidth = 0f
    private var visibleRows = MAX_ROWS

    /** Подписи слотов шапки: время формата один раз на окно, а не на кадр. */
    private val slotLabels = arrayOfNulls<String>(SLOTS)
    private var slotLabelsAt = -1L

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressRun = Runnable { fireLongPress() }
    private var downX = 0f
    private var downY = 0f
    private var downFirstVisible = 0
    private var downWindowStart = 0L
    private var downChannel = -1
    private var downProgram = -1
    private var dragging = false
    private var longPressFired = false

    // MARK: - Инициализация

    init {
        isFocusable = false
        isClickable = true
        text.typeface = Typeface.DEFAULT
        contentDescription = context.getString(R.string.schedule_title)
    }

    // MARK: - Публичный интерфейс

    fun open() {
        syncChannels(host.gridCurrentChannelId())
        val now = System.currentTimeMillis()
        // «Сейчас» — по центру окна: зритель сразу видит и прошедшее, и
        // будущее вокруг текущего момента, а не почти только будущее.
        pendingCenterOnNow = true
        centerWindowOnNow()
        // Фокус встаёт на текущий канал и текущую метку времени. Передача под
        // меткой подсвечивается, но сама метка на её начало не переносится:
        // указатель говорит «где время выбора», а не «где край блока».
        focusTimeMs = now
        reloadPrograms(focusTimeMs)
        updateGeometry()
        // ensureProgramVisible() здесь не нужен: передача, идущая сейчас,
        // стоит у центра окна. Вызов сдвинул бы окно от центра, а условие —
        // держать красную линию посередине.
        updateAccessibility()
        invalidate()
    }

    /**
     * Обновляет данные, сохраняя выбранный канал и момент времени под
     * курсором. Окно времени не возвращается к «сейчас»: на телефоне
     * пользователь мог увести его сам.
     */
    fun refresh() {
        if (focusTimeMs <= 0L) {
            focusTimeMs = System.currentTimeMillis()
        }
        syncChannels(-1L)
        reloadPrograms(focusTimeMs)
        updateAccessibility()
        invalidate()
    }

    /**
     * Обновляет список каналов, оставляя окно времени и курсор там, где их
     * держит зритель.
     *
     * Нужен там, где канал мог смениться сам (провайдер пересканировал список),
     * а диалог остаётся открытым. Полный [open] в такой момент уводил бы окно на
     * «сейчас» и отбирал у зрителя то место программы, которое он смотрел:
     * список каналов обновился — а окно времени прыгнуло.
     */
    fun syncChannelListOnly() {
        syncChannels(-1L)
        reloadPrograms(if (focusTimeMs <= 0L) System.currentTimeMillis() else focusTimeMs)
        updateAccessibility()
        invalidate()
    }

    fun selectedChannel(): TvApi.Channel? =
        if (selected in channels.indices) channels[selected] else null

    fun selectedProgram(): TvApi.Program? =
        if (selectedProgram in programs.indices) programs[selectedProgram] else null

    fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (channels.isEmpty()) return false
        // Курсор по каналам двигают стрелки: CH± оставлены маршрутизатору
        // эфира, чтобы клавиши каналов работали и с открытой сеткой.
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            moveChannel(-1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            moveChannel(+1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (!moveProgram(-1) && repeatCount == 0) {
                logProgramEdge(-1)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (!moveProgram(+1) && repeatCount == 0) {
                logProgramEdge(+1)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
            || keyCode == KeyEvent.KEYCODE_ENTER) {
            // Короткое OK — «смотреть» тот же канал, что и касание в сетке:
            // избранное по OK больше не ставится. Звезду отдаёт долгое OK,
            // которое маршрутизируется как нажатие клавиши Favorite (ветка ★).
            if (repeatCount == 0) {
                host.onGridTune(selectedChannel())
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN
            || keyCode == KeyEvent.KEYCODE_BOOKMARK
            || keyCode == KeyEvent.KEYCODE_STAR) {
            if (repeatCount == 0) {
                host.onGridFavourite(selectedProgram())
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_YELLOW) {
            if (repeatCount == 0) {
                host.onGridRemind(selectedChannel(), selectedProgram())
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_BLUE) {
            if (repeatCount == 0) {
                jumpToNow()
            }
            return true
        }
        return false
    }

    // MARK: - Касания

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (channels.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downFirstVisible = firstVisible
                downWindowStart = windowStartMs
                downChannel = channelIndexAt(downY)
                downProgram = if (downChannel < 0) -1 else programIndexAt(downChannel, downX)
                dragging = false
                longPressFired = false
                removeCallbacks(longPressRun)
                postDelayed(longPressRun, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragging && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                    dragging = true
                    removeCallbacks(longPressRun)
                }
                if (!dragging) return true
                if (Math.abs(dx) >= Math.abs(dy)) {
                    windowStartMs = clampWindow(
                        downWindowStart - (dx / slotWidth * SLOT_MS).toLong())
                } else if (rowHeight > 0f) {
                    val rows = Math.round(dy / rowHeight)
                    firstVisible = clampFirstVisible(downFirstVisible - rows)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRun)
                if (dragging) {
                    // После свободного сдвига выравниваем шкалу по получасу.
                    windowStartMs = alignDown(windowStartMs)
                    invalidate()
                } else if (!longPressFired) {
                    handleTap(event.x, event.y)
                }
                dragging = false
                longPressFired = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRun)
                dragging = false
                longPressFired = false
                return true
            }
            else -> return super.onTouchEvent(event)
        }
    }

    override fun performClick(): Boolean = super.performClick()

    /** Удержание на передаче: избранное, без ухода с экрана. */
    private fun fireLongPress() {
        if (dragging || longPressFired || downChannel !in channels.indices) return
        val channel = channels[downChannel]
        val list = host.gridPrograms(channel.id)
        if (list == null || downProgram !in list.indices) return
        val program = list[downProgram]
        selected = downChannel
        focusTimeMs = programMiddle(program)
        ensureVisible()
        reloadPrograms(focusTimeMs)
        updateAccessibility()
        invalidate()
        longPressFired = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        host.onGridFavourite(program)
    }

    /** Нажатие: выбрать канал и уйти в эфир; пустая область — ничего. */
    private fun handleTap(x: Float, y: Float) {
        val channelIndex = channelIndexAt(y)
        if (channelIndex < 0) return
        val channel = channels[channelIndex]
        val programIndex = programIndexAt(channelIndex, x)
        val channelColumnTap = x < channelColumn
        if (!channelColumnTap && programIndex < 0) return
        val list = host.gridPrograms(channel.id)
        val anchor = if (programIndex >= 0 && list != null && programIndex < list.size)
            programMiddle(list[programIndex]) else System.currentTimeMillis()
        selected = channelIndex
        focusTimeMs = anchor
        ensureVisible()
        reloadPrograms(anchor)
        updateAccessibility()
        invalidate()
        performClick()
        host.onGridTune(channel)
    }

    private fun channelIndexAt(y: Float): Int {
        if (rowHeight <= 0f || y < headerHeight) return -1
        val row = ((y - headerHeight) / rowHeight).toInt()
        if (row !in 0 until visibleRows) return -1
        val index = firstVisible + row
        return if (index in channels.indices) index else -1
    }

    private fun programIndexAt(channelIndex: Int, x: Float): Int {
        if (x < channelColumn || slotWidth <= 0f) return -1
        val list = host.gridPrograms(channels[channelIndex].id) ?: return -1
        if (list.isEmpty()) return -1
        val time = windowStartMs + ((x - channelColumn) / slotWidth * SLOT_MS).toLong()
        for (i in list.indices) {
            val program = list[i]
            if (program.startMs <= time && time < program.endMs) return i
        }
        return -1
    }

    private fun clampFirstVisible(value: Int): Int {
        val max = (channels.size - visibleRows.coerceAtLeast(1)).coerceAtLeast(0)
        return value.coerceIn(0, max)
    }

    // MARK: - Геометрия

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
        invalidate()
    }

    private fun updateGeometry() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        channelColumn = UiTokens.dp(context, 120f).toFloat()
            .coerceAtLeast(w * 0.36f)
            .coerceAtMost(UiTokens.dp(context, 220f).toFloat())
        headerHeight = UiTokens.dp(context, 34f).toFloat()
        slotWidth = ((w - channelColumn) / SLOTS.toFloat()).coerceAtLeast(1f)
        if (channels.isEmpty()) {
            visibleRows = 0
            rowHeight = 0f
            return
        }
        val minRow = UiTokens.dp(context, 52f).toFloat()
        val maxByHeight = ((h - headerHeight) / minRow).toInt().coerceAtLeast(1)
        visibleRows = MAX_ROWS.coerceAtMost(channels.size).coerceAtMost(maxByHeight)
        rowHeight = minRow.coerceAtLeast((h - headerHeight) / visibleRows.toFloat())
        if (pendingCenterOnNow) {
            // Ширина дошла после open(): теперь «сейчас» можно поставить
            // ровно по центру фактического окна.
            centerWindowOnNow()
        }
        ensureVisible()
    }

    private fun ensureVisible() {
        if (visibleRows <= 0) {
            firstVisible = 0
            return
        }
        if (selected < firstVisible) {
            firstVisible = selected
        } else if (selected >= firstVisible + visibleRows) {
            firstVisible = selected - visibleRows + 1
        }
        val maxFirst = (channels.size - visibleRows).coerceAtLeast(0)
        firstVisible = firstVisible.coerceIn(0, maxFirst)
    }

    // MARK: - Данные и выбор

    /**
     * Переключение канала. Момент времени под курсором и окно времени
     * остаются на месте: на новом канале выбирается передача, идущая в тот же
     * момент, либо пустой слот, если передачи там нет.
     */
    private fun moveChannel(delta: Int) {
        val next = selected + delta
        if (next < 0 || next >= channels.size) return
        selected = next
        ensureVisible()
        reloadPrograms(focusTimeMs)
        updateAccessibility()
        invalidate()
    }

    /**
     * Переключение передачи по ←→: метка времени уходит в середину новой
     * передачи. Середина — точка, из которой видно и начало, и конец блока:
     * ставя фокус на край, пользователь не понимает, где он внутри передачи.
     *
     * Край списка — упор, а не заворот ([ProgramNav]): раньше здесь шагали по
     * получасовым ячейкам, метка упиралась в предел окна (now ± 12 ч) и
     * оказывалась посреди списка — фокус кольцом перескакивал через край.
     * Теперь за последней (первой) передачей выбора нет: клавиша молчит, как
     * будто на пути преграда. Так же ведут себя ↑↓ по каналам.
     */
    private fun moveProgram(delta: Int): Boolean {
        val next = ProgramNav.nextIndex(programs, selectedProgram, focusTimeMs, delta)
        if (next < 0 || next >= programs.size) {
            // Край списка или пустой набор: выбор стоит на месте, кольца нет.
            return false
        }
        selectedProgram = next
        focusTimeMs = focusPointFor(programs[next])
        ensureProgramVisible()
        updateAccessibility()
        notifySelection()
        invalidate()
        return true
    }

    /**
     * След в журнале: клавиша упёрлась в край списка передач. Пишется только
     * на первое нажатие (`repeatCount == 0`), а не на каждый повтор удержания,
     * иначе у края журнал забивался бы десятками одинаковых строк.
     */
    private fun logProgramEdge(delta: Int) {
        if (programs.isEmpty()) {
            return
        }
        Log.i(
            MainActivity.TAG, ("передача: край списка — шаг " + delta
                    + " некуда (выбор " + (selectedProgram + 1)
                    + " из " + programs.size + ")")
        )
    }

    /** Метка времени передачи — её середина, а не край. */
    private fun programMiddle(program: TvApi.Program): Long =
        program.startMs + (program.endMs - program.startMs) / 2L

    /**
     * Куда встаёт фокус при выборе передачи.
     *
     * Идущая сейчас передача отмечается текущим временем, а не своей
     * серединой: иначе на одном блоке оказывались две метки — акцентная черта
     * выбора и красная линия «сейчас». У такого блока метка одна — красная
     * полоса, а черта выбора не рисуется вовсе (см. [focusMarkerTime]).
     */
    private fun focusPointFor(program: TvApi.Program): Long {
        val now = System.currentTimeMillis()
        return if (now >= program.startMs && now < program.endMs) now
        else programMiddle(program)
    }

    /**
     * Где рисовать черту и подпись фокуса. Возвращает -1, когда блок под
     * курсором идёт прямо сейчас: его единственная метка — красная линия
     * текущего времени, второй знак на том же месте читался бы как отдельный
     * маркер. Условие проверяется при каждой отрисовке, поэтому если передача
     * доиграет, черта фокуса вернётся сама.
     */
    private fun focusMarkerTime(): Long {
        val program = selectedProgram()
        if (program != null) {
            val now = System.currentTimeMillis()
            if (now >= program.startMs && now < program.endMs) return -1L
        }
        return focusTimeMs
    }

    private fun clampWindow(value: Long): Long {
        val now = System.currentTimeMillis()
        return value.coerceIn(now - WINDOW_LIMIT_MS, now + WINDOW_LIMIT_MS)
    }

    private fun jumpToNow() {
        val now = System.currentTimeMillis()
        // Синяя клавиша возвращает к «сейчас»: та же точка, что и при
        // открытии, — красная линия снова по центру окна.
        pendingCenterOnNow = true
        centerWindowOnNow()
        // Та же точка, что и при открытии: текущее время, а не край передачи.
        focusTimeMs = now
        reloadPrograms(focusTimeMs)
        updateAccessibility()
        invalidate()
    }

    /**
     * Ставит окно времени так, чтобы красная линия «сейчас» была по центру.
     *
     * Центр считается по всей ширине окна: колонка каналов слева — не время,
     * и при центрировании только по шкале линия уезжала бы вправо от
     * середины экрана. Начало окна округляется вниз до минуты: подписи шапки
     * остаются честными (реальное время столбцов), а линия от центра отходит
     * не больше чем на минуту — это доли пикселя на глаз.
     *
     * Ширины может ещё не быть (вид открывают до раскладки): тогда окно
     * запоминает просьбу [pendingCenterOnNow] и центрируется в [updateGeometry].
     */
    private fun centerWindowOnNow() {
        val w = width
        if (w <= 0 || slotWidth <= 0f || channelColumn <= 0f) {
            return
        }
        val now = System.currentTimeMillis()
        val centerX = w / 2f
        // Колонка каналов шире середины (узкое окно): времени справа от неё
        // меньше половины, и «сейчас» у левого края шкалы — единственная
        // честная позиция.
        if (centerX <= channelColumn) {
            windowStartMs = alignDown(now - SLOT_MS)
            pendingCenterOnNow = false
            return
        }
        val offsetMs = ((centerX - channelColumn) / slotWidth * SLOT_MS).toLong()
        windowStartMs = clampWindow(now - offsetMs - (now - offsetMs) % MINUTE_MS)
        pendingCenterOnNow = false
    }

    /**
     * Перезагружает передачи выбранного канала и ставит выбор на передачу,
     * идущую в момент [anchorMs]. Если в этот момент пробел,
     * [selectedProgram] остаётся `-1` — фокус показывается на пустом слоте.
     */
    private fun reloadPrograms(anchorMs: Long) {
        val channel = selectedChannel()
        val next = channel?.let { host.gridPrograms(it.id) }
        programs = next ?: Collections.emptyList()
        selectedProgram = indexOfProgramAt(anchorMs)
        notifySelection()
    }

    /** Сообщает экрану о новом выборе: подпись передачи и доступность идут за ним. */
    private fun notifySelection() {
        onSelectionChanged?.invoke()
    }

    /** Индекс передачи, идущей в момент времени, или `-1` (пробел). */
    private fun indexOfProgramAt(millis: Long): Int {
        for (i in programs.indices) {
            val program = programs[i]
            if (program.startMs <= millis && millis < program.endMs) return i
        }
        return -1
    }

    /**
     * Заменяет список каналов, сохраняя выбранный канал по id. Источник может
     * прислать новый снимок (связка с ТВ, обновление iptv-org) в любой момент.
     */
    private fun syncChannels(preferredId: Long) {
        val keepId = if (preferredId > 0) preferredId
            else selectedChannel()?.id ?: -1L
        channels.clear()
        channels.addAll(host.gridChannels())
        selected = 0
        if (keepId > 0) {
            for (i in channels.indices) {
                if (channels[i].id == keepId) {
                    selected = i
                    break
                }
            }
        }
        if (selected >= channels.size) {
            selected = channels.size - 1
        }
        // Каналы доехали позже раскладки: сетка уже имеет ширину, и просьбу
        // «поставить сейчас по центру» пора выполнить. При refresh() просьбы
        // нет, и окно пользователя остаётся там, где он его оставил.
        if (pendingCenterOnNow) {
            centerWindowOnNow()
        }
        ensureVisible()
    }

    /** Двигает окно времени так, чтобы выбранная передача была видна целиком. */
    private fun ensureProgramVisible() {
        val program = selectedProgram() ?: return
        val margin = 10L * 60L * 1000L
        val windowEnd = windowStartMs + WINDOW_MS
        if (program.startMs < windowStartMs + margin) {
            windowStartMs = alignDown(program.startMs - SLOT_MS)
        } else if (program.endMs > windowEnd - margin) {
            windowStartMs = alignDown(program.endMs - WINDOW_MS + SLOT_MS)
        }
    }

    private fun updateAccessibility() {
        val channel = selectedChannel()
        if (channel == null) {
            contentDescription = context.getString(R.string.schedule_title)
            return
        }
        val description = StringBuilder()
        // Озвучка называет канал его именем: номер отдельной цифрой в сетке
        // больше не показывается, и подставлять цифру вперёд имени незачем.
        val channelName = if (channel.name.isNullOrEmpty())
            context.getString(R.string.channel_generic) else channel.name
        description.append(channelName)
        // Метка времени фокуса — такая же часть указателя, как и канал. У блока,
        // который идёт сейчас, меткой служит текущее время: второй отметки нет.
        val marker = focusMarkerTime()
        description.append(". ")
            .append(context.getString(R.string.a11y_focus_time,
                TvApi.time(if (marker < 0L) System.currentTimeMillis() else marker)))
        val program = selectedProgram()
        if (program != null) {
            description.append(". ")
                .append(program.title ?: "")
                .append(", ").append(TvApi.time(program.startMs))
                .append("–").append(TvApi.time(program.endMs))
        }
        contentDescription = description.toString()
    }

    // MARK: - Рисование

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (visibleRows <= 0 || channels.isEmpty()) {
            drawEmpty(canvas, w, h)
            return
        }
        drawHeader(canvas, w)
        drawRows(canvas, w, h)
        drawNow(canvas, w, h)
        // Указатель фокуса временно скрыт по просьбе владельца: он читался
        // как лишний маркер и внутри блока, и на шкале времени. Красная
        // линия «сейчас» остаётся. Отрисовка не удалена — включается одним
        // значением [FOCUS_MARKER_VISIBLE], и знак вернётся как был.
        if (FOCUS_MARKER_VISIBLE) {
            drawFocusPointer(canvas, w, h)
        }
    }

    /**
     * Указатель фокуса выбора: где именно стоит курсор — канал и метка времени.
     *
     * Подсветка блока отвечает «какой объект выбран», но не отвечает «на каком
     * времени стоит выбор»: у длинной передачи середина далеко от края, а в
     * промежутке между передачами объекта нет вовсе. Поэтому фокус показывает
     * отдельный знак: вертикальная черта на [focusTimeMs] поперёк выбранной
     * строки, наконечник у её верха и подпись времени в шапке.
     *
     * Черта стоит на метке времени, поэтому ↑↓ (смена канала) её не двигает, а
     * ←→ переводит в середину новой передачи.
     */
    private fun drawFocusPointer(canvas: Canvas, width: Int, height: Int) {
        if (selected !in channels.indices) return
        val row = selected - firstVisible
        if (row < 0 || row >= visibleRows) return
        // Блок под курсором идёт сейчас: его метка — красная линия «сейчас».
        // Вторую черту не рисуем, иначе на одном месте оказывались бы две
        // метки и было непонятно, какая из них про выбор.
        val marker = focusMarkerTime()
        if (marker < 0L) return
        val x = timeX(marker)
        if (x < channelColumn || x > width) return
        val top = headerHeight + row * rowHeight
        val bottom = Math.min(top + rowHeight, height.toFloat()).coerceAtLeast(top)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = ACCENT
        val half = UiTokens.dp(context, 1f).toFloat()
        canvas.drawRect(x - half, top, x + half, bottom, paint)
        // Наконечник под шапкой: сразу видно, к какой строке относится метка.
        canvas.drawCircle(x, top, UiTokens.dp(context, 3.5f).toFloat(), paint)
        drawFocusStamp(canvas, x, width, marker)
    }

    /** Подпись метки времени фокуса в шапке: «чч:мм» выбранного момента. */
    private fun drawFocusStamp(canvas: Canvas, x: Float, width: Int, marker: Long) {
        val label = TvApi.time(marker)
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = sp(10f)
        text.textAlign = Paint.Align.CENTER
        val padH = UiTokens.dp(context, 5f).toFloat()
        val stampHeight = UiTokens.dp(context, 13f).toFloat()
        val stampWidth = text.measureText(label) + padH * 2f
        // Прижимаем к краям, чтобы подпись не уезжала за окно у границ шкалы.
        val cx = x.coerceIn(channelColumn + stampWidth / 2f, width - stampWidth / 2f)
        val top = UiTokens.dp(context, 1f).toFloat()
        rect.set(cx - stampWidth / 2f, top, cx + stampWidth / 2f, top + stampHeight)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = ACCENT
        canvas.drawRoundRect(rect, stampHeight / 2f, stampHeight / 2f, paint)
        text.color = UiTokens.STAGE_DARK
        val baseline = rect.centerY() - (text.ascent() + text.descent()) / 2f
        canvas.drawText(label, cx, baseline, text)
        text.typeface = Typeface.DEFAULT
    }

    private fun drawEmpty(canvas: Canvas, w: Int, h: Int) {
        text.color = MUTED
        text.textSize = sp(15f)
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(context.getString(R.string.schedule_unavailable),
            w / 2f, h / 2f, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun drawHeader(canvas: Canvas, w: Int) {
        paint.shader = null
        paint.color = UiTokens.withAlpha(UiTokens.BLACK, 0x12)
        canvas.drawRect(0f, 0f, w.toFloat(), headerHeight, paint)
        paint.color = HAIRLINE
        canvas.drawRect(0f, headerHeight - 1f, w.toFloat(), headerHeight, paint)

        text.color = DIM
        text.textSize = sp(10f)
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(context.getString(R.string.schedule_grid_channel),
            UiTokens.dp(context, 10f).toFloat(),
            headerHeight - UiTokens.dp(context, 10f).toFloat(), text)

        val now = System.currentTimeMillis()
        if (slotLabelsAt != windowStartMs) {
            for (i in 0 until SLOTS) {
                slotLabels[i] = TvApi.time(windowStartMs + i * SLOT_MS)
            }
            slotLabelsAt = windowStartMs
        }
        for (i in 0 until SLOTS) {
            val start = windowStartMs + i * SLOT_MS
            val x = channelColumn + i * slotWidth
            val current = now >= start && now < start + SLOT_MS
            text.color = if (current) ACCENT else DIM
            text.textSize = sp(10f)
            canvas.drawText(slotLabels[i]!!,
                x + UiTokens.dp(context, 6f).toFloat(),
                headerHeight - UiTokens.dp(context, 10f).toFloat(), text)
            if (i > 0) {
                paint.color = HAIRLINE
                canvas.drawRect(x, 0f, x + 1f, headerHeight, paint)
            }
        }
    }

    private fun drawRows(canvas: Canvas, w: Int, h: Int) {
        val now = System.currentTimeMillis()
        for (row in 0 until visibleRows) {
            val index = firstVisible + row
            if (index >= channels.size) break
            val channel = channels[index]
            val top = headerHeight + row * rowHeight
            val bottom = top + rowHeight
            val active = index == selected

            if (active) {
                paint.color = ROW_ACTIVE
                canvas.drawRect(0f, top, w.toFloat(), bottom, paint)
            }
            paint.color = HAIRLINE
            canvas.drawRect(0f, bottom - 1f, w.toFloat(), bottom, paint)

            drawChannel(canvas, channel, active, top)

            val rowPrograms = host.gridPrograms(channel.id)
            val hasPrograms = rowPrograms != null && rowPrograms.isNotEmpty()
            val drawn = hasPrograms
                    && drawPrograms(canvas, rowPrograms!!, top, bottom, w, now, active)
            if (!drawn) {
                drawNoData(canvas, top, rowHeight)
            }
            if (active && selectedProgram < 0) {
                // Под курсором пробел: подсвечиваем пустой слот на том же
                // месте по времени, а не соседнюю передачу.
                drawEmptyFocus(canvas, if (hasPrograms) rowPrograms else null,
                    top, bottom, w)
            }
        }
    }

    private fun drawChannel(canvas: Canvas, channel: TvApi.Channel, active: Boolean, top: Float) {
        // Номер отдельной цифрой не рисуется: он остаётся только внутри
        // названия, а колонка каналов начинается сразу с имени — на всю
        // ширину, которая ей отведена.
        text.textSize = sp(13f)
        text.color = if (active) INK else MUTED
        text.textAlign = Paint.Align.LEFT
        val name = if (channel.name.isNullOrEmpty())
            context.getString(R.string.channel_generic) else channel.name
        val nameLeft = UiTokens.dp(context, 10f).toFloat()
        val clipped = clip(name,
            channelColumn - nameLeft - UiTokens.dp(context, 30f).toFloat(), text)
        canvas.drawText(clipped, nameLeft, top + UiTokens.dp(context, 20f).toFloat(), text)

        // Текущий канал отмечен красной точкой: виден и без выбора строки.
        if (channel.id == host.gridCurrentChannelId()) {
            paint.shader = null
            paint.color = LIVE
            canvas.drawCircle(
                channelColumn - UiTokens.dp(context, 12f).toFloat(),
                top + UiTokens.dp(context, 16f).toFloat(),
                UiTokens.dp(context, 3f).toFloat(), paint)
        }
    }

    private fun drawNoData(canvas: Canvas, top: Float, rowHeight: Float) {
        text.color = DIM
        text.textSize = sp(10f)
        text.textAlign = Paint.Align.LEFT
        canvas.drawText(context.getString(R.string.value_no_data),
            channelColumn + UiTokens.dp(context, 8f).toFloat(),
            top + rowHeight / 2f + UiTokens.dp(context, 3f).toFloat(), text)
    }

    private fun drawPrograms(canvas: Canvas, rowPrograms: List<TvApi.Program>,
                             top: Float, bottom: Float, width: Int, now: Long,
                             activeRow: Boolean): Boolean {
        val windowEnd = windowStartMs + WINDOW_MS
        val innerTop = top + UiTokens.dp(context, 4f).toFloat()
        val innerBottom = bottom - UiTokens.dp(context, 4f).toFloat()
        var drawn = false
        for (i in rowPrograms.indices) {
            val program = rowPrograms[i]
            if (program.endMs <= windowStartMs || program.startMs >= windowEnd) continue
            val x1 = channelColumn.coerceAtLeast(timeX(program.startMs))
            val x2 = width.toFloat().coerceAtMost(timeX(program.endMs))
            if (x2 - x1 < 2f) continue
            drawn = true
            val current = now >= program.startMs && now < program.endMs
            val chosen = activeRow && i == selectedProgram
            val past = program.endMs <= now
            val radius = UiTokens.dp(context, 7f).toFloat()
            rect.set(x1 + 1f, innerTop, x2 - 1f, innerBottom)

            paint.shader = null
            paint.color = when {
                chosen -> BLOCK_SELECTED
                current -> BLOCK_CURRENT
                past -> BLOCK_PAST
                else -> BLOCK
            }
            canvas.drawRoundRect(rect, radius, radius, paint)

            if (chosen) {
                // Идущую сейчас передачу можно включить — яркая рамка;
                // прошедшую или будущую — только блеклый контур фокуса: её не
                // включить, но OK берёт её в избранное.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = UiTokens.dp(context, if (current) 2f else 1f).toFloat()
                paint.color = if (current) ACCENT else FOCUS_FAINT
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.style = Paint.Style.FILL
            } else if (current) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = UiTokens.dp(context, 1f).toFloat()
                paint.color = ACCENT
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.style = Paint.Style.FILL
            }

            canvas.save()
            canvas.clipRect(rect)
            drawBlockText(canvas, program, x1, innerTop, current, chosen, past)
            canvas.restore()
        }
        return drawn
    }

    /**
     * Фокус на пробеле: подсвечивает пустой слот, начинающийся в момент
     * курсора. Ширина не больше получаса и не выходит за свободное место —
     * левый край остаётся там же, где был курсор на прошлом канале.
     */
    private fun drawEmptyFocus(canvas: Canvas, rowPrograms: List<TvApi.Program>?,
                               top: Float, bottom: Float, width: Int) {
        var gapStart = windowStartMs
        var gapEnd = windowStartMs + WINDOW_MS
        if (rowPrograms != null) {
            for (program in rowPrograms) {
                if (program.startMs <= focusTimeMs && focusTimeMs < program.endMs) return
                if (program.endMs <= focusTimeMs && program.endMs > gapStart) {
                    gapStart = program.endMs
                }
                if (program.startMs > focusTimeMs && program.startMs < gapEnd) {
                    gapEnd = program.startMs
                }
            }
        }
        // Виртуальный блок — получасовая ячейка, в которой стоит метка
        // времени; свободное место шире ячейки блок не растягивает.
        val cellStart = gapStart.coerceAtLeast(alignDown(focusTimeMs))
        val cellEnd = gapEnd.coerceAtMost(cellStart + SLOT_MS)
        val x1 = channelColumn.coerceAtLeast(timeX(cellStart))
        val x2 = width.toFloat().coerceAtMost(timeX(cellEnd))
        if (x2 - x1 < UiTokens.dp(context, 2f).toFloat()) return
        val radius = UiTokens.dp(context, 7f).toFloat()
        rect.set(x1 + 1f, top + UiTokens.dp(context, 4f).toFloat(),
            x2 - 1f, bottom - UiTokens.dp(context, 4f).toFloat())

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = BLOCK_SELECTED
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = UiTokens.dp(context, 1f).toFloat()
        paint.color = FOCUS_FAINT
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawBlockText(canvas: Canvas, program: TvApi.Program, x: Float, top: Float,
                              current: Boolean, chosen: Boolean, past: Boolean) {
        val pad = UiTokens.dp(context, 7f).toFloat()
        var titleX = x + pad
        val titleBaseline = top + UiTokens.dp(context, 19f).toFloat()
        val favourite = host.gridIsFavourite(program.title)

        // Звезда в блоке всегда на месте: золотая ★ у избранной передачи,
        // тонкая серая ☆ у остальных — выключенный знак намекает на место
        // избранного (Favorite, долгое OK или удержание), но не отвлекает.
        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.DEFAULT
        // Выключенная ☆ — тонкий контурный глиф, меньше активной ★ и нейтрально
        // серая: намёк, а не акцент.
        text.textSize = sp(if (favourite) 11f else 9.5f)
        text.color = if (favourite) FAVOURITE else STAR_HOLLOW
        canvas.drawText(if (favourite) "★" else "☆", titleX, titleBaseline, text)
        titleX += UiTokens.dp(context, 14f).toFloat()

        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.DEFAULT
        text.textSize = sp(11f)
        text.color = when {
            current -> ACCENT
            chosen -> INK
            past -> DIM
            else -> INK
        }
        canvas.drawText(clip(program.title, rect.right - titleX - pad, text),
            titleX, titleBaseline, text)

        val metaBaseline = top + UiTokens.dp(context, 35f).toFloat()
        text.textSize = sp(9f)
        text.color = if (past && !chosen) DIM else MUTED
        val meta = StringBuilder()
        if (current) meta.append("● ")
        meta.append(TvApi.time(program.startMs)).append("–").append(TvApi.time(program.endMs))
        val minutes = ((program.endMs - program.startMs) / 60000L).coerceAtLeast(1L)
        meta.append(" · ").append(minutes).append(' ')
            .append(context.getString(R.string.schedule_unit_minutes))
        canvas.drawText(clip(meta.toString(), rect.right - x - pad, text),
            x + pad, metaBaseline, text)
    }

    private fun drawNow(canvas: Canvas, width: Int, height: Int) {
        val now = System.currentTimeMillis()
        val x = timeX(now)
        if (x < channelColumn || x > width) return
        paint.shader = null
        paint.color = LIVE
        paint.strokeWidth = UiTokens.dp(context, 2f).toFloat()
        canvas.drawLine(x, headerHeight, x, height.toFloat(), paint)
        paint.color = LIVE
        canvas.drawCircle(x, headerHeight + UiTokens.dp(context, 4f).toFloat(),
            UiTokens.dp(context, 3f).toFloat(), paint)
    }

    private fun timeX(millis: Long): Float =
        channelColumn + (millis - windowStartMs).toFloat() / SLOT_MS.toFloat() * slotWidth

    private fun clip(value: String?, maxWidth: Float, paint: Paint): String {
        if (value == null) return ""
        if (maxWidth <= 0f) return ""
        if (paint.measureText(value) <= maxWidth) return value
        val ellipsis = "…"
        var end = value.length
        while (end > 0 && paint.measureText(value, 0, end) + paint.measureText(ellipsis) > maxWidth) {
            end--
        }
        return value.substring(0, end.coerceAtLeast(0)) + ellipsis
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
            resources.displayMetrics)

    companion object {
        /**
         * Показывать ли указатель фокуса выбора (черта по строке, наконечник и
         * подпись времени в шапке).
         *
         * Сейчас выключен по просьбе владельца: на сетке остаётся только
         * красная линия текущего времени. Код отрисовки сохранён целиком —
         * чтобы вернуть знак, достаточно поставить true.
         */
        private const val FOCUS_MARKER_VISIBLE = false

        private const val SLOT_MINUTES = 30
        private const val MAX_ROWS = 6
        private const val SLOTS = 8
        private const val SLOT_MS = SLOT_MINUTES * 60L * 1000L
        private const val WINDOW_MS = SLOTS * SLOT_MS
        private const val MINUTE_MS = 60L * 1000L
        /** Насколько далеко от «сейчас» можно увести окно времени. */
        private const val WINDOW_LIMIT_MS = 12L * 60L * 60L * 1000L

        private val INK = UiTokens.INK
        private val MUTED = UiTokens.MUTED
        private val DIM = UiTokens.DIM
        private val ACCENT = UiTokens.ACCENT
        private val LIVE = UiTokens.LIVE
        private val FAVOURITE = UiTokens.FAVOURITE
        /** Пустая ☆ нейтральным серым: тонкий выключенный знак, не отвлекает. */
        private val STAR_HOLLOW = UiTokens.withAlpha(UiTokens.DIM, 0x8C)
        private val HAIRLINE = UiTokens.HAIRLINE
        private val ROW_ACTIVE = UiTokens.withAlpha(INK, 0x14)
        private val BLOCK = UiTokens.withAlpha(INK, 0x16)
        private val BLOCK_PAST = UiTokens.withAlpha(INK, 0x0D)
        private val BLOCK_CURRENT = UiTokens.withAlpha(ACCENT, 0x26)
        private val BLOCK_SELECTED = UiTokens.SELECTED
        /** Блеклый контур фокуса там, где передачу нельзя включить. */
        private val FOCUS_FAINT = UiTokens.withAlpha(INK, 0x59)

        private fun alignDown(millis: Long): Long = millis - (millis % SLOT_MS)
    }
}
