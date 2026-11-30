// RemoteControlView.kt — пульт телевизора на телефоне: индикатор, крестовина
// с цветными клавишами по углам, служебный ряд и цифровой блок.
// Автор: SnowCat.

package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Пульт на весь экран без корпуса и декораций.
 *
 * Сверху вниз: индикатор (номер и название канала, название передачи — если она
 * есть), крестовина ←↑↓→ вокруг кнопки OK с **цветными клавишами по углам**
 * (LIST, ★, AUDIO, SUBS), ряд функциональных клавиш (INFO, GUIDE, LAST, BACK) и
 * цифровой блок 3×4 с CLR и TUNE.
 *
 * Цветные клавиши стоят не отдельным рядом, а по углам крестовины: они читаются
 * частью органа управления, а не ещё одной строкой, и вертикаль, которую
 * занимал их ряд, отдана цифровому блоку — по цифрам на телефоне бьют чаще,
 * чем по крестовине.
 *
 * Набор клавиш повторяет то, что телевизор принимает от связки: канал ±, last,
 * info, back, ok, программа, список, избранное, звук и субтитры. Кнопки, которых
 * телевизор не понимает, на пульт не выводятся.
 *
 * Геометрия считается от фактического размера вью, поэтому пульт занимает
 * телефон целиком: крестовина и клавиши растут вместе с экраном.
 */
class RemoteControlView(context: Context) : View(context) {

    // MARK: - Вложенные типы

    /** Слушатель действий пульта. */
    interface Listener {
        fun onRemoteAction(action: String)
    }

    /**
     * Область касания: прямоугольник клавиши, действие и форма клавиши.
     * Форма нужна подсветке нажатия — она повторяет то, что человек видит:
     * круг у OK, скруглённый квадрат у цветной клавиши, плитка у остальных.
     */
    private class Zone(val action: String, val rect: RectF, val shape: Int = SHAPE_KEY)

    // MARK: - Кисти и пути

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Path()
    private val crossPath = Path()
    private val clipPath = Path()

    private val zones = ArrayList<Zone>()
    private val display = RectF()
    private val crossKey = arrayOfNulls<RectF>(5)
    private val colorKeys = arrayOfNulls<RectF>(4)
    private val functionKeys = arrayOfNulls<RectF>(4)
    private val digits = arrayOfNulls<RectF>(12)

    // MARK: - Свойства

    private var listener: Listener? = null
    private var connected = false
    /**
     * Пульт заперт: связь с телевизором потеряна. Тогда он не только не
     * отправляет нажатия, но и виден полупрозрачным, а в индикаторе стоит
     * стандартное сообщение об отсутствии связи.
     */
    private var locked = false
    private var lockedNote = ""
    private var displayNumber = "—"
    private var displayName = "НЕТ СВЯЗИ"
    private var displayProgram = ""
    private var pressed: Zone? = null

    private var widthPx = 0f
    private var heightPx = 0f
    private var crossTop = 0f
    private var crossCell = 0f
    private var functionTop = 0f
    private var functionHeight = 0f
    private var digitsTop = 0f
    private var keyHeight = 0f
    /** Сколько столбцов у цифрового блока: 3 в портрете, 4 в ландшафте. */
    private var digitColumns = 3
    /** Ось крестовины: по ней же рисуется контур плюса. */
    private var crossCenterX = 0f

    // MARK: - Инициализация

    init {
        isFocusable = true
        isClickable = true
        contentDescription = "Пульт LiveTV"
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textAlign = Paint.Align.CENTER
        line.style = Paint.Style.STROKE
    }

    // MARK: - Публичный интерфейс

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setConnected(connected: Boolean) {
        this.connected = connected
        invalidate()
    }

    /**
     * Запирает пульт, пока связи нет. Нажатия не доходят до слушателя, вид
     * приглушается, а в индикаторе печатается переданная строка — обычно это
     * стандартное сообщение словаря [PhoneMessages.offlineBody].
     */
    fun setLocked(locked: Boolean, note: String) {
        if (this.locked == locked && lockedNote == note) return
        this.locked = locked
        lockedNote = note
        alpha = if (locked) LOCKED_ALPHA else 1f
        isClickable = !locked
        invalidate()
    }

    /**
     * Что показывает индикатор: номер канала, его название и передача, которая
     * идёт сейчас. Пустая передача индикатор не удлиняет — остаётся одна строка.
     */
    fun setDisplay(number: String?, name: String?, program: String?) {
        displayNumber = if (number.isNullOrEmpty()) "—" else number
        displayName = if (name.isNullOrEmpty()) "ЭФИР" else name
        displayProgram = program ?: ""
        invalidate()
    }

    // MARK: - Измерение и геометрия

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        widthPx = w.toFloat()
        heightPx = h.toFloat()
        computeGeometry()
    }

    /**
     * Раскладка на весь экран: индикатор сверху, ниже крестовина с цветными
     * клавишами по углам, служебный ряд и цифровой блок.
     *
     * Высоты считаются от остатка после индикатора: крестовина забирает не
     * больше половины, служебный ряд — узкую полосу, всё остальное уходит
     * цифрам. Каждый шаг ограничен снизу, поэтому на низком экране (ландшафт
     * телефона) нижний ряд цифр не уезжает за край и остаётся нажимаемым.
     */
    private fun computeGeometry() {
        zones.clear()
        val pad = min(widthPx, heightPx) * 0.030f
        val gap = min(widthPx, heightPx) * 0.017f
        val inner = widthPx - 2f * pad
        // Пульт в ландшафте: места по высоте мало, а по ширине много, поэтому
        // цифры уходят в правую колонку, а крестовина с индикатором — в левую.
        // В портрете блоки идут сверху вниз, как на настоящем пульте.
        val wide = widthPx > heightPx * 1.25f

        val displayHeight = if (wide) clamp(
            heightPx * 0.16f,
            UiTokens.dp(context, 48f).toFloat(),
            UiTokens.dp(context, 84f).toFloat()
        ) else clamp(
            heightPx * 0.125f,
            UiTokens.dp(context, 64f).toFloat(),
            UiTokens.dp(context, 132f).toFloat()
        )
        display.set(pad, pad * 0.4f, widthPx - pad, pad * 0.4f + displayHeight)

        if (wide) computeWide(pad, gap, display.bottom + gap) else
            computeTall(pad, gap, inner, display.bottom + gap)

        // Действия креста — имена настоящих клавиш пульта. Телевизор получает
        // от них те же коды, что и с пульта, и не может отличить, откуда
        // пришло нажатие: на главном экране стрелки переключают канал, в
        // списке и панелях листают строки — как на пульте.
        zones.add(Zone("up", crossKey[CROSS_UP]!!))
        zones.add(Zone("down", crossKey[CROSS_DOWN]!!))
        zones.add(Zone("left", crossKey[CROSS_LEFT]!!))
        zones.add(Zone("right", crossKey[CROSS_RIGHT]!!))
        zones.add(Zone("ok", crossKey[CROSS_OK]!!, SHAPE_CIRCLE))
        val functions = arrayOf("info", "guide", "last", "back")
        for (i in functions.indices) {
            zones.add(Zone(functions[i], functionKeys[i]!!))
        }
        // Цветные кнопки — как на настоящем пульте: красная открывает список
        // каналов, зелёная ставит звезду, жёлтая (AUDIO) — громкость телевизора,
        // синяя — субтитры.
        //
        // Действие жёлтой клавиши названо «audio», а не «yellow»: на телефоне
        // она открывает накладку громкости ([PhoneVolumePanel]), а не
        // переключает дорожку. Само имя совпадает с подписью на клавише, поэтому
        // хост не путает эту кнопку с тремя остальными цветными.
        val colors = arrayOf("red", "green", "audio", "blue")
        for (i in colors.indices) {
            zones.add(Zone(colors[i], colorKeys[i]!!, SHAPE_CAPSULE))
        }
        val keys = arrayOf("digit:1", "digit:2", "digit:3",
            "digit:4", "digit:5", "digit:6",
            "digit:7", "digit:8", "digit:9",
            "clr", "digit:0", "tune")
        for (i in digits.indices) {
            zones.add(Zone(keys[i], digits[i]!!))
        }
        // Размер пульта печатаем в logcat: раскладка считается от высоты вью, и
        // без этой строки разбор «кнопка не нажимается» начинается с догадок.
        android.util.Log.i(
            "LiveTvPult",
            "пульт " + widthPx.toInt() + "x" + heightPx.toInt()
                + " клетка " + crossCell.toInt()
                + " клавиша " + keyHeight.toInt()
                + " сетка " + digitColumns + "x" + (DIGIT_COUNT / digitColumns)
                + " низ цифр " + (digits[DIGIT_COUNT - 1]?.bottom?.toInt() ?: 0)
        )
    }

    /**
     * Портретная раскладка: индикатор, крестовина с цветными клавишами по
     * углам, служебный ряд, цифровой блок 3×4.
     *
     * Размеры берутся «желаемыми» от остатка после индикатора, а если сумма
     * рядов не влезает в остаток — все три высоты ужимаются одним множителем.
     * Так нижний ряд цифр гарантированно остаётся в пределах вью: прежний
     * расчёт раздавал остаток промежуткам и на низком экране уводил блок за
     * край, где кнопки уже не нажимались.
     */
    private fun computeTall(pad: Float, gap: Float, inner: Float, top: Float) {
        val bottom = heightPx - pad * 0.4f
        val rest = (bottom - top).coerceAtLeast(1f)
        digitColumns = 3
        val rows = DIGIT_COUNT / digitColumns
        val keyWidth = (inner - (digitColumns - 1f) * gap) / digitColumns

        var functionH = clamp(rest * 0.085f,
            UiTokens.dp(context, 34f).toFloat(), UiTokens.dp(context, 56f).toFloat())
        var cell = clamp(rest * 0.17f,
            UiTokens.dp(context, 52f).toFloat(), inner / 3f)
        var keyH = (rest - functionH - 3f * cell - (rows - 1f) * gap - 2f * gap) / rows
        keyH = clamp(keyH, UiTokens.dp(context, 26f).toFloat(), keyWidth * 0.95f)

        // Промежутки внутри цифрового блока и между блоками фиксированы: при
        // ужимании они не трогаются, иначе кнопки начинают слипаться.
        val fixed = (rows - 1f) * gap + 2f * gap
        val flexible = functionH + 3f * cell + rows * keyH
        if (flexible + fixed > rest) {
            val scale = ((rest - fixed) / flexible).coerceAtLeast(0.35f)
            functionH *= scale
            cell *= scale
            keyH *= scale
        }
        crossCell = cell
        crossTop = top
        functionHeight = functionH
        keyHeight = keyH

        // Остаток после всех рядов делится на два промежутка между блоками:
        // без пустой полосы внизу и без зазора-дырки посередине.
        val used = functionH + 3f * cell + rows * keyH + fixed
        val spread = ((rest - used) / 2f).coerceAtLeast(0f) + gap
        functionTop = top + 3f * cell + spread
        digitsTop = functionTop + functionH + spread

        placeCross(top)
        // Служебный ряд: INFO, GUIDE, LAST, BACK — четыре равные плитки.
        val functionWidth = (inner - 3f * gap) / 4f
        for (i in functionKeys.indices) {
            val left = pad + i * (functionWidth + gap)
            functionKeys[i] = RectF(left, functionTop,
                left + functionWidth, functionTop + functionH)
        }
        val digitsWidth = digitColumns * keyWidth + (digitColumns - 1f) * gap
        placeDigits((widthPx - digitsWidth) / 2f, gap, keyWidth, keyH)
    }

    /**
     * Ландшафтная раскладка в две колонки: слева крестовина с цветными
     * клавишами по углам, справа служебный ряд и цифровой блок 4×3.
     *
     * В ландшафте телефона высоты на четыре ряда цифр не хватает, и прежняя
     * одностолбцовая раскладка уводила нижний ряд за край экрана. Ширина при
     * этом свободна: цифры встают в четыре столбца, а крестовина получает
     * почти квадратную клетку и остаётся самой крупной группой.
     */
    private fun computeWide(pad: Float, gap: Float, top: Float) {
        val bottom = heightPx - pad * 0.4f
        val rest = (bottom - top).coerceAtLeast(1f)
        digitColumns = 4
        val rows = DIGIT_COUNT / digitColumns

        // Левая колонка — процент от ширины.
        val leftWidth = (widthPx - 2f * pad - gap) * 0.44f
        val rightLeft = pad + leftWidth + gap
        val rightWidth = widthPx - pad - rightLeft

        // Крестовина: клетка ограничена и высотой, и шириной колонки.
        var cell = minOf(leftWidth / 3f, rest / 3f)
        var functionH = clamp(rest * 0.15f,
            UiTokens.dp(context, 30f).toFloat(), UiTokens.dp(context, 52f).toFloat())
        var keyH = (rest - functionH - (rows - 1f) * gap - gap) / rows
        val keyWidth = (rightWidth - (digitColumns - 1f) * gap) / digitColumns
        keyH = keyH.coerceAtMost(keyWidth * 0.85f)
        // Нижние пороги: на маленьком ландшафте лучше мелкие, но нажимаемые
        // клавиши, чем блок, уехавший за экран.
        val floorH = UiTokens.dp(context, 22f).toFloat()
        if (keyH < floorH) keyH = floorH
        if (functionH + rows * keyH + rows * gap > rest) {
            val scale = (rest / (functionH + rows * keyH + rows * gap)).coerceAtLeast(0.5f)
            functionH *= scale
            keyH *= scale
        }
        crossCell = cell
        functionHeight = functionH
        keyHeight = keyH

        // Крестовина центрируется по вертикали отведённой высоты и по
        // горизонтали — в своей левой колонке.
        val crossTopHere = top + ((rest - 3f * cell) / 2f).coerceAtLeast(0f)
        crossTop = crossTopHere
        placeCross(crossTopHere, pad + leftWidth / 2f)

        functionTop = top
        val functionWidth = (rightWidth - 3f * gap) / 4f
        for (i in functionKeys.indices) {
            val left = rightLeft + i * (functionWidth + gap)
            functionKeys[i] = RectF(left, functionTop,
                left + functionWidth, functionTop + functionH)
        }
        digitsTop = functionTop + functionH + gap
        placeDigits(rightLeft, gap, keyWidth, keyH)
        // Служебный ряд и цифры стоят на правом краю: выравниваем их по одной
        // вертикали с крестом через небольшой сдвиг вниз.
        val bottomEdge = (digits[DIGIT_COUNT - 1]?.bottom ?: digitsTop)
        val leftBottom = crossTopHere + 3f * cell
        if (bottomEdge < leftBottom) {
            val shift = (leftBottom - bottomEdge) / 2f
            for (i in functionKeys.indices) functionKeys[i]?.offset(0f, shift)
            for (i in digits.indices) digits[i]?.offset(0f, shift)
        }
    }

    /**
     * Раскладывает крестовину, OK и цветные клавиши по углам от верхнего края.
     * [centerX] — вертикальная ось креста: в портрете середина вью, в ландшафте
     * середина левой колонки.
     */
    private fun placeCross(top: Float, centerX: Float = widthPx / 2f) {
        val cell = crossCell
        crossCenterX = centerX
        // Крестовина: три клетки в ширину, центр — OK, четыре плеча по сторонам.
        val crossLeft = centerX - 1.5f * cell
        crossKey[CROSS_UP] = RectF(crossLeft + cell, top,
            crossLeft + 2f * cell, top + cell)
        crossKey[CROSS_LEFT] = RectF(crossLeft, top + cell,
            crossLeft + cell, top + 2f * cell)
        crossKey[CROSS_OK] = RectF(crossLeft + cell, top + cell,
            crossLeft + 2f * cell, top + 2f * cell)
        crossKey[CROSS_RIGHT] = RectF(crossLeft + 2f * cell, top + cell,
            crossLeft + 3f * cell, top + 2f * cell)
        crossKey[CROSS_DOWN] = RectF(crossLeft + cell, top + 2f * cell,
            crossLeft + 2f * cell, top + 3f * cell)

        // Цветные клавиши — по углам крестовины. Клетка ужата: рядом с плечами
        // креста цветная клавиша читается второстепенной, а между ней и
        // крестом остаётся воздух, поэтому группы не сливаются в одно пятно.
        val inset = cell * 0.13f
        for (i in colorKeys.indices) {
            val col = i % 2
            val row = i / 2
            val left = crossLeft + col * 2f * cell + inset
            val rowTop = top + row * 2f * cell + inset
            colorKeys[i] = RectF(left, rowTop,
                left + cell - 2f * inset, rowTop + cell - 2f * inset)
        }
    }

    /** Раскладывает цифровой блок сеткой [digitColumns] × N от левого края. */
    private fun placeDigits(startX: Float, gap: Float, keyWidth: Float, keyH: Float) {
        for (i in digits.indices) {
            val row = i / digitColumns
            val col = i % digitColumns
            val left = startX + col * (keyWidth + gap)
            val rowTop = digitsTop + row * (keyH + gap)
            digits[i] = RectF(left, rowTop, left + keyWidth, rowTop + keyH)
        }
    }

    // MARK: - Рисование

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (widthPx <= 0f || heightPx <= 0f) return
        drawDisplay(canvas)
        drawCross(canvas)
        drawColors(canvas)
        drawFunctions(canvas)
        drawDigits(canvas)
        drawPressed(canvas)
    }

    /**
     * Индикатор: крупный номер, название канала и передача под ними.
     *
     * Плашка читается экраном самого пульта: тёмное поле с мягким бликом
     * сверху, тонкой обводкой и акцентной полосой у левого края. Полоса — тот
     * же признак живой связи, что и цвет номера.
     */
    private fun drawDisplay(canvas: Canvas) {
        val radius = display.height() * 0.26f
        fill.shader = LinearGradient(
            0f, display.top, 0f, display.bottom,
            UiTheme.Remote.bodyTop, UiTheme.Remote.dpadWell, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(display, radius, radius, fill)
        // Блик сверху: стекло экрана, а не ровная заливка.
        canvas.save()
        canvas.clipRect(display)
        clipRounded(canvas, display, radius)
        fill.shader = LinearGradient(
            0f, display.top, 0f, display.top + display.height() * 0.55f,
            UiTheme.Remote.glossTop, UiTheme.Remote.glossFade, Shader.TileMode.CLAMP
        )
        canvas.drawRect(display.left, display.top,
            display.right, display.top + display.height() * 0.55f, fill)
        canvas.restore()
        line.strokeWidth = max(1f, display.height() * 0.010f)
        line.color = UiTheme.Remote.outline
        canvas.drawRoundRect(display, radius, radius, line)

        // Акцентная полоса у левого края: живая связь — цвет акцента, потеря
        // связи — приглушённая линия, чтобы замок читался и по ней.
        val barWidth = max(2f, display.height() * 0.030f)
        val barTop = display.top + display.height() * 0.24f
        val barBottom = display.bottom - display.height() * 0.24f
        fill.shader = null
        fill.color = if (connected) UiTokens.ACCENT else UiTheme.Remote.labelMuted
        val barLeft = display.left + display.height() * 0.10f
        canvas.drawRoundRect(
            RectF(barLeft, barTop, barLeft + barWidth, barBottom),
            barWidth / 2f, barWidth / 2f, fill
        )

        val padX = display.height() * 0.26f
        val left = display.left + padX
        val right = display.right - padX

        // Номер канала — самое крупное на экране: его ищут глазами первым.
        text.textAlign = Paint.Align.LEFT
        text.color = if (connected) UiTokens.ACCENT else UiTokens.DIM
        text.textSize = display.height() * (if (displayProgram.isEmpty()) 0.5f else 0.42f)
        val numberWidth = text.measureText(displayNumber)
        val numberBaseline = if (displayProgram.isEmpty())
            display.centerY() + text.textSize * 0.36f
        else
            display.centerY() + text.textSize * 0.05f
        canvas.drawText(displayNumber, left, numberBaseline, text)

        // Название канала — рядом с номером, в остатке строки. Номер из
        // названия убираем: крупная цифра слева уже показывает его.
        text.textSize = display.height() * 0.2f
        text.color = if (connected) UiTokens.INK else UiTokens.MUTED
        val nameLeft = left + numberWidth + display.height() * 0.18f
        // Связи нет: вместо имени в индикаторе стоит стандартное сообщение
        // словаря — пульт не притворяется, что знает канал.
        val shownName = if (locked) lockedNote else withoutNumber(displayName, displayNumber)
        val name = ellipsize(shownName, (right - nameLeft).coerceAtLeast(0f))
        if (name.isNotEmpty()) {
            canvas.drawText(name, nameLeft, numberBaseline, text)
        }

        // Передача, которая идёт сейчас: только если телевизор её прислал и
        // связь на месте.
        if (displayProgram.isNotEmpty() && !locked) {
            text.textSize = display.height() * 0.16f
            text.color = UiTokens.MUTED
            canvas.drawText(ellipsize(displayProgram, right - left),
                left, display.bottom - display.height() * 0.13f, text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    /**
     * Крестовина: одна цельная плитка в форме плюса с градиентом, бликом и
     * круглой кнопкой OK в центре.
     *
     * Раньше это были пять отдельных плиток — на экране телефона они читались
     * пятью независимыми кнопками, хотя на настоящем пульте крестовина одна
     * деталь. Общий контур показывает зрителю одну группу, а круг OK отделяет
     * главную кнопку от стрелок.
     */
    private fun drawCross(canvas: Canvas) {
        val cell = crossCell
        val cx = crossCenterX
        val left = cx - 1.5f * cell
        val right = cx + 1.5f * cell
        val top = crossTop
        val bottom = crossTop + 3f * cell
        buildCrossPath(left, right, top, bottom, cell)

        // Мягкая тень под плиткой: она приподнимает крест над фоном.
        canvas.save()
        canvas.translate(0f, cell * 0.045f)
        fill.shader = null
        fill.color = UiTheme.Remote.shadow
        canvas.drawPath(crossPath, fill)
        canvas.restore()

        fill.shader = LinearGradient(
            0f, top, 0f, bottom,
            UiTheme.Remote.dpadFaceTop, UiTheme.Remote.dpadFaceBottom, Shader.TileMode.CLAMP
        )
        canvas.drawPath(crossPath, fill)

        // Блик на верхней половине плитки.
        canvas.save()
        canvas.clipPath(crossPath)
        fill.shader = LinearGradient(
            0f, top, 0f, top + cell * 1.6f,
            UiTheme.Remote.glossTop, UiTheme.Remote.glossFade, Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, top, right, top + cell * 1.6f, fill)
        canvas.restore()

        line.strokeWidth = max(1f, cell * 0.014f)
        line.color = UiTheme.Remote.outline
        canvas.drawPath(crossPath, line)

        // Стрелки: треугольник у внешнего края плеча.
        fill.shader = null
        fill.color = if (connected) UiTheme.Remote.dpadArrow else UiTheme.Remote.labelMuted
        val size = cell * 0.34f
        drawArrow(canvas, crossKey[CROSS_UP]!!, 0f, size)
        drawArrow(canvas, crossKey[CROSS_DOWN]!!, 180f, size)
        drawArrow(canvas, crossKey[CROSS_LEFT]!!, 270f, size)
        drawArrow(canvas, crossKey[CROSS_RIGHT]!!, 90f, size)

        // OK — круглая кнопка в центре: главная клавиша пульта.
        val ok = crossKey[CROSS_OK]!!
        val radius = cell * 0.42f
        fill.shader = LinearGradient(
            0f, ok.centerY() - radius, 0f, ok.centerY() + radius,
            UiTheme.Remote.dpadButtonTop, UiTheme.Remote.dpadButtonBottom,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(ok.centerX(), ok.centerY(), radius, fill)
        line.strokeWidth = max(1f, cell * 0.016f)
        line.color = if (connected) UiTokens.ACCENT else UiTheme.Remote.outline
        canvas.drawCircle(ok.centerX(), ok.centerY(), radius, line)

        text.textAlign = Paint.Align.CENTER
        text.color = if (connected) UiTokens.INK else UiTokens.MUTED
        text.textSize = radius * 0.8f
        canvas.drawText("OK", ok.centerX(), ok.centerY() + text.textSize * 0.36f, text)
        text.textAlign = Paint.Align.LEFT
    }

    /**
     * Контур плюса: двенадцать вершин. Внешние углы скруглены сильнее,
     * внутренние (там, где плечи сходятся) — слабее, иначе форма разваливается
     * на отдельные лепестки.
     */
    private fun buildCrossPath(
        left: Float, right: Float, top: Float, bottom: Float, cell: Float
    ) {
        val cx = crossCenterX
        val arm = cell / 2f
        val outer = cell * 0.26f
        val inner = cell * 0.10f
        val points = arrayOf(
            floatArrayOf(cx - arm, top),
            floatArrayOf(cx + arm, top),
            floatArrayOf(cx + arm, top + cell),
            floatArrayOf(right, top + cell),
            floatArrayOf(right, top + 2f * cell),
            floatArrayOf(cx + arm, top + 2f * cell),
            floatArrayOf(cx + arm, bottom),
            floatArrayOf(cx - arm, bottom),
            floatArrayOf(cx - arm, top + 2f * cell),
            floatArrayOf(left, top + 2f * cell),
            floatArrayOf(left, top + cell),
            floatArrayOf(cx - arm, top + cell)
        )
        val radii = floatArrayOf(
            outer, outer, inner, outer, outer, inner,
            outer, outer, inner, outer, outer, inner
        )
        roundedPolygon(crossPath, points, radii)
    }

    /** Многоугольник со скруглёнными вершинами: срез по сторонам и дуга через вершину. */
    private fun roundedPolygon(target: Path, points: Array<FloatArray>, radii: FloatArray) {
        val count = points.size
        target.rewind()
        for (i in 0 until count) {
            val point = points[i]
            val prev = points[(i + count - 1) % count]
            val next = points[(i + 1) % count]
            val radius = radii[i]
            val startX: Float
            val startY: Float
            val endX: Float
            val endY: Float
            if (radius <= 0f) {
                startX = point[0]
                startY = point[1]
                endX = startX
                endY = startY
            } else {
                val toPrev = distance(point, prev)
                val toNext = distance(point, next)
                val cutPrev = min(radius, toPrev / 2f)
                val cutNext = min(radius, toNext / 2f)
                startX = point[0] + (prev[0] - point[0]) / toPrev * cutPrev
                startY = point[1] + (prev[1] - point[1]) / toPrev * cutPrev
                endX = point[0] + (next[0] - point[0]) / toNext * cutNext
                endY = point[1] + (next[1] - point[1]) / toNext * cutNext
            }
            if (i == 0) target.moveTo(startX, startY) else target.lineTo(startX, startY)
            if (radius > 0f) target.quadTo(point[0], point[1], endX, endY)
        }
        target.close()
    }

    private fun distance(a: FloatArray, b: FloatArray): Float {
        val dx = b[0] - a[0]
        val dy = b[1] - a[1]
        return max(0.0001f, sqrt(dx * dx + dy * dy))
    }

    /** Треугольник, повёрнутый от центра клавиши наружу. */
    private fun drawArrow(canvas: Canvas, key: RectF, angle: Float, size: Float) {
        val cx = key.centerX()
        val cy = key.centerY()
        canvas.save()
        canvas.rotate(angle, cx, cy)
        arrow.rewind()
        arrow.moveTo(cx - size * 0.5f, cy + size * 0.32f)
        arrow.lineTo(cx, cy - size * 0.42f)
        arrow.lineTo(cx + size * 0.5f, cy + size * 0.32f)
        arrow.close()
        canvas.drawPath(arrow, fill)
        canvas.restore()
    }

    /**
     * Цветные клавиши пульта: LIST, ★, AUDIO, SUBS.
     *
     * Цвет — тот же, что у кнопок пульта телевизора, чтобы зритель не
     * переучивался. Форма — скруглённый квадрат по углам крестовины: клавиша
     * читается окружением креста, а не отдельным рядом, поэтому и кегль у неё
     * скромнее прежнего.
     */
    private fun drawColors(canvas: Canvas) {
        val colors = intArrayOf(
            UiTokens.LIVE, UiTokens.SIGNAL, UiTokens.FAVOURITE, UiTokens.ACCENT
        )
        val labels = arrayOf("LIST", "★", "AUDIO", "SUBS")
        text.textAlign = Paint.Align.CENTER
        for (i in colorKeys.indices) {
            val key = colorKeys[i] ?: continue
            val radius = min(key.width(), key.height()) * 0.30f
            fill.shader = null
            fill.color = colors[i]
            canvas.drawRoundRect(key, radius, radius, fill)
            // Блик: верх клавиши светлее — цветная кнопка не выглядит наклейкой.
            canvas.save()
            clipRounded(canvas, key, radius)
            fill.shader = LinearGradient(
                0f, key.top, 0f, key.top + key.height() * 0.6f,
                UiTheme.Remote.glossStrong, UiTheme.Remote.glossFade, Shader.TileMode.CLAMP
            )
            canvas.drawRect(key.left, key.top,
                key.right, key.top + key.height() * 0.6f, fill)
            canvas.restore()
            text.color = UiTokens.BLACK
            // Подпись растёт от размера клавиши: у звезды кегль больше, у
            // «AUDIO» мельче, иначе слово не влезает в квадрат.
            text.textSize = min(key.width(), key.height()) * (if (i == 1) 0.60f else 0.30f)
            canvas.drawText(labels[i], key.centerX(),
                key.centerY() + text.textSize * 0.36f, text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    /** Ряд функциональных клавиш: INFO, GUIDE, LAST, BACK. */
    private fun drawFunctions(canvas: Canvas) {
        val labels = arrayOf("INFO", "GUIDE", "LAST", "BACK")
        text.textAlign = Paint.Align.CENTER
        for (i in functionKeys.indices) {
            val key = functionKeys[i] ?: continue
            val radius = min(key.height(), key.width()) * 0.30f
            drawFace(canvas, key, radius, UiTheme.Remote.keyFaceTop, UiTheme.Remote.keyFaceBottom)
            text.color = if (connected) UiTokens.INK else UiTokens.MUTED
            text.textSize = functionHeight * 0.28f
            canvas.drawText(labels[i], key.centerX(),
                key.centerY() + text.textSize * 0.36f, text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    /** Цифровой блок: 1–9, CLR, 0, TUNE. */
    private fun drawDigits(canvas: Canvas) {
        val labels = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "CLR", "0", "TUNE")
        text.textAlign = Paint.Align.CENTER
        for (i in digits.indices) {
            val key = digits[i] ?: continue
            val special = i >= 9
            val accent = i == 11
            val radius = min(key.width(), key.height()) * 0.22f
            if (special) {
                drawFace(canvas, key, radius,
                    UiTheme.Remote.dpadButtonTop, UiTheme.Remote.dpadWell)
                line.strokeWidth = max(1f, key.height() * 0.012f)
                line.color = if (accent && connected) UiTokens.ACCENT else UiTheme.Remote.outline
                canvas.drawRoundRect(key, radius, radius, line)
            } else {
                drawFace(canvas, key, radius,
                    UiTheme.Remote.keyFaceTop, UiTheme.Remote.keyFaceBottom)
            }
            text.color = when {
                accent -> if (connected) UiTokens.ACCENT else UiTokens.MUTED
                special -> UiTokens.MUTED
                else -> UiTokens.INK
            }
            text.textSize = if (special) keyHeight * 0.26f else keyHeight * 0.44f
            canvas.drawText(labels[i], key.centerX(),
                key.centerY() + text.textSize * 0.36f, text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    /** Поверхность плитки: градиент, блик сверху и тонкий контур. */
    private fun drawFace(
        canvas: Canvas, key: RectF, radius: Float, from: Int, to: Int
    ) {
        fill.shader = LinearGradient(
            0f, key.top, 0f, key.bottom, from, to, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(key, radius, radius, fill)
        canvas.save()
        clipRounded(canvas, key, radius)
        fill.shader = LinearGradient(
            0f, key.top, 0f, key.top + key.height() * 0.55f,
            UiTheme.Remote.glossTop, UiTheme.Remote.glossFade, Shader.TileMode.CLAMP
        )
        canvas.drawRect(key.left, key.top, key.right, key.top + key.height() * 0.55f, fill)
        canvas.restore()
        line.strokeWidth = max(1f, key.height() * 0.014f)
        line.color = UiTheme.Remote.outline
        canvas.drawRoundRect(key, radius, radius, line)
    }

    /** Ограничивает рисование скруглённым прямоугольником. */
    private fun clipRounded(canvas: Canvas, rect: RectF, radius: Float) {
        clipPath.rewind()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
    }

    /** Подсветка нажатия повторяет форму клавиши, на которую нажали. */
    private fun drawPressed(canvas: Canvas) {
        val zone = pressed ?: return
        fill.shader = null
        fill.color = UiTokens.WHITE_SOFT
        val rect = zone.rect
        when (zone.shape) {
            SHAPE_CIRCLE -> canvas.drawCircle(
                rect.centerX(), rect.centerY(),
                min(rect.width(), rect.height()) * 0.42f, fill
            )
            SHAPE_CAPSULE -> {
                val radius = min(rect.width(), rect.height()) * 0.30f
                canvas.drawRoundRect(rect, radius, radius, fill)
            }
            else -> {
                val radius = min(rect.height(), rect.width()) * 0.22f
                canvas.drawRoundRect(rect, radius, radius, fill)
            }
        }
    }

    // MARK: - Касания

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = zoneAt(x, y)
                if (pressed != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    invalidate()
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed != null && zoneAt(x, y) !== pressed) {
                    pressed = null
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val zone = pressed
                pressed = null
                invalidate()
                // Запертый пульт нажатий не шлёт: без связи команда всё равно
                // не дойдёт, а экран обещал бы действие.
                if (zone != null && !locked && zoneAt(x, y) === zone) {
                    listener?.onRemoteAction(zone.action)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                invalidate()
                return true
            }
            else -> return super.onTouchEvent(event)
        }
    }

    private fun zoneAt(x: Float, y: Float): Zone? {
        for (zone in zones) {
            if (zone.rect.contains(x, y)) return zone
        }
        return null
    }

    // MARK: - Служебное

    /**
     * Убирает номер канала из начала названия: «07 РОССИЯ-24» при номере «7»
     * превращается в «РОССИЯ-24». Сравниваем по числу, а не по строке, потому
     * что ведущие нули у номера и в названии могут отличаться.
     */
    private fun withoutNumber(name: String, number: String): String {
        val value = name.trim()
        val digitsEnd = value.indexOfFirst { !it.isDigit() }
        if (digitsEnd <= 0) return value
        val prefixValue = value.substring(0, digitsEnd).toIntOrNull() ?: return value
        val numberValue = number.trim().toIntOrNull() ?: return value
        if (prefixValue != numberValue) return value
        return value.substring(digitsEnd).trim()
    }

    /** Обрезает строку под ширину: индикатор не переносит текст на вторую строку. */
    private fun ellipsize(value: String, maxWidth: Float): String {
        if (maxWidth <= 0f || value.isEmpty()) return ""
        if (text.measureText(value) <= maxWidth) return value
        val dots = "…"
        var end = value.length
        while (end > 0 && text.measureText(value.substring(0, end) + dots) > maxWidth) {
            end--
        }
        return if (end <= 0) "" else value.substring(0, end) + dots
    }

    private fun clamp(value: Float, low: Float, high: Float): Float =
        if (value < low) low else if (value > high) high else value

    companion object {
        /** Прозрачность запертого пульта: связи нет — орган управления ждёт. */
        private const val LOCKED_ALPHA = 0.38f

        private const val CROSS_UP = 0
        private const val CROSS_DOWN = 1
        private const val CROSS_LEFT = 2
        private const val CROSS_RIGHT = 3
        private const val CROSS_OK = 4

        /** Клавиш в цифровом блоке: 1–9, CLR, 0, TUNE. */
        private const val DIGIT_COUNT = 12

        /** Формы клавиш: от них зависит и подсветка нажатия. */
        private const val SHAPE_KEY = 0
        private const val SHAPE_CIRCLE = 1
        private const val SHAPE_CAPSULE = 2
    }
}
