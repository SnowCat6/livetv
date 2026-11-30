// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Диагностика: сетка карточек-показателей.
 *
 * Вёрстка — по концепту диагностики 2.0: сверху шапка с заголовком и
 * пояснением, ниже сетка карточек «подпись · иконка · крупное значение»,
 * затем компактный список второстепенных строк и подвал с действиями.
 *
 * Почему карточки, а не плоский список: диагностику читают с дивана, издалека,
 * и глазами ищут не «все поля», а ответ на один вопрос — работает ли сигнал.
 * Крупное значение с цветом отвечает на него сразу; список требовал читать
 * строку за строкой. Второстепенные поля (совместимость, хранилище) остались
 * списком: их смотрят редко и только при разборе.
 *
 * Показывает только технические поля, без имён каналов, истории просмотров и
 * идентификаторов устройства. OK копирует отчёт в буфер; сеть не используется.
 */
class DiagnosticsPanel(
    private val host: Host,
    private val context: Context
) : RemotePanel {

    // MARK: - Вложенные типы

    interface Host {
        fun diagnosticsItems(): List<Item>
        fun diagnosticsReport(): String
        fun closeDiagnostics()
        fun copyDiagnostics(text: String)
    }

    /**
     * Строка отчёта. [hero] — показать карточкой наверху; [tone] и [icon]
     * задают цвет значения и знак. Карточки заполняют первые [HERO_COUNT]
     * строк с [hero] = true, остальные идут компактным списком.
     */
    class Item @JvmOverloads constructor(
        @JvmField val label: String,
        @JvmField val value: String,
        @JvmField val section: Int,
        @JvmField val tone: Int = DiagnosticsCard.TONE_NEUTRAL,
        @JvmField val icon: Int = DiagnosticsCard.ICON_NONE,
        @JvmField val hero: Boolean = false
    )

    companion object {
        const val SECTION_SIGNAL = 0
        const val SECTION_DEVICE = 1
        const val SECTION_APP = 2

        private val SECTION_TITLES = intArrayOf(
            R.string.diagnostics_section_signal,
            R.string.diagnostics_section_device,
            R.string.diagnostics_section_app
        )

        /** Значение длиннее этого порога выводится под подписью, без обрезки. */
        private const val VALUE_WRAP_CHARS = 42

        /** Сколько карточек ставим в ряд: как в концепте — четыре. */
        private const val CARD_COLUMNS = 4
        private const val CARD_GAP_DP = 12f
    }

    // MARK: - Свойства

    private val root: FrameLayout
    private val card: LinearLayout
    private val content: LinearLayout
    private var scroll: ScrollView
    private lateinit var indicator: ScrollIndicator
    private var panelOpen: Boolean = false

    // MARK: - Инициализация

    init {
        root = FrameLayout(context)
        root.visibility = View.GONE
        root.setBackgroundColor(UiTokens.TRANSPARENT)
        root.isClickable = true

        card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(40f), dp(28f), dp(40f), dp(20f))
        card.background = UiTokens.dialogSurface(context)
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        params.leftMargin = dp(48f)
        params.rightMargin = dp(48f)
        params.topMargin = dp(32f)
        params.bottomMargin = dp(32f)
        root.addView(card, params)

        card.addView(buildHeader(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val headerRule = View(context)
        headerRule.setBackgroundColor(UiTokens.HAIRLINE)
        val ruleParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1f))
        )
        ruleParams.topMargin = dp(14f)
        card.addView(headerRule, ruleParams)

        val scrollHost = FrameLayout(context)
        card.addView(scrollHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val sv = ScrollView(context)
        sv.isVerticalScrollBarEnabled = false
        sv.overScrollMode = View.OVER_SCROLL_NEVER
        scroll = sv
        scrollHost.addView(sv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        indicator = ScrollIndicator(context)
        val indicatorParams = FrameLayout.LayoutParams(
            dp(4f), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END
        )
        indicatorParams.rightMargin = dp(2f)
        scrollHost.addView(indicator, indicatorParams)

        content = LinearLayout(context)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(0, dp(12f), dp(20f), dp(4f))
        sv.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // minSdk 21: OnScrollChangeListener есть только с API 23, поэтому
        // следим через ViewTreeObserver — работает на всех поддерживаемых.
        sv.viewTreeObserver.addOnScrollChangedListener { syncIndicator() }
        sv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncIndicator() }

        card.addView(buildFooter(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root

    override fun isOpen(): Boolean = panelOpen

    fun open() {
        panelOpen = true
        root.visibility = View.VISIBLE
        root.bringToFront()
        render()
    }

    fun close() {
        panelOpen = false
        root.visibility = View.GONE
    }

    /**
     * Перерисовать открытую панель на месте: строки не пересоздаются заново
     * окном, значения перечитываются у активити, прокрутка остаётся на месте.
     * Закрытая панель кадры не тратит.
     */
    fun refresh() {
        if (panelOpen) {
            render()
        }
    }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!panelOpen) return false
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            host.closeDiagnostics()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            scroll.smoothScrollBy(0, -dp(96f))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            scroll.smoothScrollBy(0, dp(96f))
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER) && repeatCount == 0) {
            host.copyDiagnostics(host.diagnosticsReport())
            return true
        }
        return false
    }

    // MARK: - Шапка и подвал

    /** Шапка: заголовок, пояснение и значок «назад» слева, как в концепте. */
    private fun buildHeader(): View {
        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL

        val back = TextView(context)
        back.text = "‹"
        back.setTextColor(UiTokens.MUTED)
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
        back.gravity = Gravity.CENTER
        val backParams = LinearLayout.LayoutParams(dp(30f), ViewGroup.LayoutParams.WRAP_CONTENT)
        backParams.rightMargin = dp(10f)
        header.addView(back, backParams)

        val titles = LinearLayout(context)
        titles.orientation = LinearLayout.VERTICAL

        val title = TextView(context)
        title.setText(R.string.diagnostics_title)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        title.setTypeface(title.typeface, Typeface.BOLD)
        titles.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val intro = TextView(context)
        intro.setText(R.string.diagnostics_intro)
        intro.setTextColor(UiTokens.MUTED)
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        val introParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        introParams.topMargin = dp(3f)
        titles.addView(intro, introParams)

        header.addView(titles, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        return header
    }

    /** Подвал: линия, действие копирования и подсказка выхода. */
    private fun buildFooter(): View {
        val footer = LinearLayout(context)
        footer.orientation = LinearLayout.HORIZONTAL
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.setPadding(0, dp(12f), 0, 0)

        val wrapper = LinearLayout(context)
        wrapper.orientation = LinearLayout.VERTICAL

        val divider = View(context)
        divider.setBackgroundColor(UiTokens.HAIRLINE)
        wrapper.addView(divider, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))
        ))
        wrapper.addView(footer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val copy = TextView(context)
        copy.setText(R.string.diagnostics_copy_action)
        copy.setTextColor(UiTokens.ACCENT)
        copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        copy.setTypeface(copy.typeface, Typeface.BOLD)
        copy.setBackground(UiTokens.plate(context, UiTokens.ACCENT_SOFT, 14))
        copy.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        footer.addView(copy, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val spacer = View(context)
        footer.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        val back = TextView(context)
        back.setText(R.string.settings_back)
        back.setTextColor(UiTokens.DIM)
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        footer.addView(back, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return wrapper
    }

    // MARK: - Отрисовка содержимого

    private fun render() {
        content.removeAllViews()
        val items = host.diagnosticsItems() ?: emptyList()
        val heroes = ArrayList<Item>()
        val rest = ArrayList<Item>()
        for (item in items) {
            if (item.hero && heroes.size < CARD_COLUMNS * 2) heroes.add(item) else rest.add(item)
        }
        if (heroes.isNotEmpty()) {
            addCardGrid(heroes)
        }
        var section = Int.MIN_VALUE
        var firstRow = true
        for (item in rest) {
            if (item.section != section) {
                section = item.section
                addSectionTitle(section, firstRow && heroes.isEmpty())
                firstRow = false
            } else {
                addDivider()
            }
            addRow(item)
        }
        addReportNote()
    }

    /** Сетка карточек: [CARD_COLUMNS] в ряд, остаток выравнивается по левому краю. */
    private fun addCardGrid(items: List<Item>) {
        var index = 0
        while (index < items.size) {
            val row = LinearLayout(context)
            row.orientation = LinearLayout.HORIZONTAL
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (index > 0) rowParams.topMargin = dp(CARD_GAP_DP)
            for (column in 0 until CARD_COLUMNS) {
                val cardParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
                )
                if (column > 0) cardParams.leftMargin = dp(CARD_GAP_DP)
                if (index + column < items.size) {
                    val item = items[index + column]
                    val view = DiagnosticsCard(context)
                    view.background = metricPlate(context)
                    view.setPadding(dp(16f), dp(14f), dp(16f), dp(16f))
                    view.bind(item.label, item.value, item.tone, item.icon)
                    row.addView(view, cardParams)
                } else {
                    // Пустая ячейка держит ширину ряда: неполный ряд не растягивает
                    // карточки на всю ширину, иначе сетка «прыгает».
                    val filler = View(context)
                    row.addView(filler, cardParams)
                }
            }
            content.addView(row, rowParams)
            index += CARD_COLUMNS
        }
    }

    /**
     * Фон карточки: полупрозрачная плашка с тонкой обводкой.
     *
     * Обводка нужна, чтобы карточки читались на фоне диалога: одна заливка
     * сливается с ним и сетка рассыпается на отдельные подписи.
     */
    private fun metricPlate(context: Context): android.graphics.drawable.GradientDrawable {
        val settings = SettingsStore.get(context)
        val opaque = settings != null && (settings.highContrast()
                || settings.reduceTransparency())
        val drawable = android.graphics.drawable.GradientDrawable()
        drawable.cornerRadius = dp(14f).toFloat()
        drawable.setColor(if (opaque) UiTokens.PLATE else UiTokens.ACCENT_BLOCK)
        drawable.setStroke(Math.max(1, dp(1f)),
            UiTokens.withAlpha(UiTokens.ACCENT, if (opaque) 0x66 else 0x33))
        return drawable
    }

    private fun addSectionTitle(section: Int, first: Boolean) {
        val title = TextView(context)
        title.text = sectionTitle(section)
        title.setTextColor(UiTokens.ACCENT)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.isAllCaps = true
        title.letterSpacing = 0.08f
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dp(if (first) 10f else 18f)
        params.bottomMargin = dp(2f)
        content.addView(title, params)
    }

    private fun addDivider() {
        val divider = View(context)
        divider.setBackgroundColor(UiTokens.HAIRLINE)
        content.addView(divider, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.5f))
        ))
    }

    private fun addRow(item: Item) {
        val unavailable = isUnavailable(item.value)
        val wrap = item.value.length > VALUE_WRAP_CHARS

        val row = LinearLayout(context)
        row.orientation = if (wrap) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        row.gravity = if (wrap) Gravity.START else Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(7f), 0, dp(7f))
        row.isBaselineAligned = false

        val label = TextView(context)
        label.text = item.label
        label.setTextColor(UiTokens.MUTED)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (wrap) 12.5f else 13.5f)
        label.isSingleLine = true
        label.ellipsize = TextUtils.TruncateAt.END

        val value = TextView(context)
        value.text = item.value
        value.setTextColor(if (unavailable) UiTokens.DIM else UiTokens.INK)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        value.setLineSpacing(0f, 1.15f)

        if (wrap) {
            row.addView(label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            val valueParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            valueParams.topMargin = dp(2f)
            row.addView(value, valueParams)
        } else {
            label.gravity = Gravity.CENTER_VERTICAL
            row.addView(label, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            value.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            value.isSingleLine = true
            value.ellipsize = TextUtils.TruncateAt.END
            row.addView(value, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f
            ))
        }

        row.contentDescription = "${item.label}: ${item.value}"
        content.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    /**
     * Пояснение внизу отчёта: что в него попадает и чего в нём нет.
     *
     * Строка отвечает на вопрос поддержки «присылайте отчёт, там что-то личное?»
     * до того, как его зададут.
     */
    private fun addReportNote() {
        val note = TextView(context)
        note.setText(R.string.diagnostics_report_note)
        note.setTextColor(UiTokens.DIM)
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        note.setLineSpacing(0f, 1.2f)
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dp(14f)
        content.addView(note, params)
    }

    // MARK: - Индикатор прокрутки

    /** Передаёт индикатору положение прокрутки: он рисует полосу и ползунок. */
    private fun syncIndicator() {
        if (!::indicator.isInitialized) return
        val child = scroll.getChildAt(0)
        val viewport = scroll.height
        val contentHeight = if (child == null) 0 else child.height
        indicator.setMetrics(scroll.scrollY, viewport, contentHeight)
    }

    /**
     * Постоянная полоса прокрутки отчёта.
     *
     * Системная полоса на телевизоре гаснет за секунду, и зритель считает, что
     * список кончился на середине. Своя стоит постоянно, пока содержимое не
     * помещается, и показывает, где мы и сколько осталось.
     */
    private class ScrollIndicator(context: Context) : View(context) {
        private val rail = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var scrollY = 0
        private var viewport = 0
        private var contentHeight = 0

        init {
            rail.color = UiTokens.withAlpha(UiTokens.INK, 0x2E)
            thumbPaint.color = UiTokens.ACCENT
        }

        fun setMetrics(scrollY: Int, viewport: Int, contentHeight: Int) {
            if (this.scrollY == scrollY && this.viewport == viewport
                && this.contentHeight == contentHeight
            ) return
            this.scrollY = scrollY
            this.viewport = viewport
            this.contentHeight = contentHeight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val usable = viewport
            if (usable <= 0 || contentHeight <= usable) return
            val radius = width / 2f
            rect.set(0f, 0f, width.toFloat(), usable.toFloat())
            canvas.drawRoundRect(rect, radius, radius, rail)
            val fraction = usable.toFloat() / contentHeight.toFloat()
            val thumbHeight = Math.max(usable * fraction, dpLocal(36f))
            val maxScroll = (contentHeight - usable).toFloat()
            val progress = if (maxScroll <= 0f) 0f
            else (scrollY.toFloat() / maxScroll).coerceIn(0f, 1f)
            val top = (usable - thumbHeight) * progress
            rect.set(0f, top, width.toFloat(), top + thumbHeight)
            canvas.drawRoundRect(rect, radius, radius, thumbPaint)
        }

        private fun dpLocal(value: Float): Float =
            value * resources.displayMetrics.density
    }

    // MARK: - Мелочи

    private fun sectionTitle(section: Int): String =
        if (section in 0 until SECTION_TITLES.size) context.getString(SECTION_TITLES[section]) else ""

    private fun isUnavailable(value: String): Boolean =
        TextUtils.equals(value, context.getString(R.string.diagnostics_unavailable))
                || TextUtils.equals(value, "—")

    private fun dp(value: Float): Int = UiTokens.dp(context, value)
}
