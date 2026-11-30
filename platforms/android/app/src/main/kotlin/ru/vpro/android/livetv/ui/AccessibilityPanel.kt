// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Экран доступности. Слева — вертикальный список настроек: шрифт, контраст,
 * прозрачность панелей, подписи TalkBack, движение и длительность подсказок,
 * а под ними — «Объявлять голосом», «Дополнение из IPTV» и «Диагностика»
 * (перенесены из панелей настроек решением владельца от 06.11.2026).
 * Справа — вторая половина экрана с живым предпросмотром: образец плашки эфира,
 * строки списка и того, как интерфейс выглядит при выбранных значениях.
 *
 * Предпросмотр не уменьшает кегли искусственно: шрифт и контраст пересобирают
 * интерфейс целиком, поэтому образец набирается теми же размерами, что и
 * настоящий HUD, и меняется вместе с ним.
 */
internal class AccessibilityPanel(
    private val host: Host,
    private val context: Context
) : RemotePanel {

    internal interface Host {
        fun settings(): SettingsStore
        fun onSettingsChanged(recreate: Boolean)
        fun showSettingsChip(text: String)
        fun closeAccessibility()
        fun voiceEnginePresent(): Boolean
        fun setVoiceAnnounceEnabled(enabled: Boolean)
        fun openDiagnostics()
    }

    companion object {
        private const val ROW_FONT = 0
        private const val ROW_CONTRAST = 1
        private const val ROW_TRANSPARENCY = 2
        private const val ROW_TALKBACK = 3
        private const val ROW_MOTION = 4
        private const val ROW_HINTS = 5
        private const val ROW_VOICE = 6
        private const val ROW_IPTV = 7
        private const val ROW_DIAGNOSTICS = 8

        /** Колонки делят экран пополам: список слева, предпросмотр справа. */
        private const val COLUMN_WEIGHT = 1f
        private const val COLUMN_GAP_DP = 14f

        /** Базовое время жизни плашки: из него считается выбранная длительность. */
        private const val MESSAGE_BASE_MS = 6000L
    }

    private class Row(val id: Int, val view: LinearLayout) {
        val options = mutableListOf<TextView>()
        var selectedOption: Int = 0
        /** Значение строки-переключателя или перехода (у сегментных строк null). */
        var value: TextView? = null
        /** Вторая строка с пояснением (есть только у переключателей). */
        var sub: TextView? = null
    }

    // MARK: - Свойства

    private val root: FrameLayout
    private val listPanel: LinearLayout
    private val previewPanel: LinearLayout
    private val previewBody: LinearLayout
    private val previewScroll: ScrollView
    private val rows = mutableListOf<Row>()
    private var scroll: ScrollView? = null
    private var previewLabel: TextView? = null
    private var previewPlate: LinearLayout? = null
    private var previewNumber: TextView? = null
    private var previewChannel: TextView? = null
    private var previewNow: TextView? = null
    private var previewNext: TextView? = null
    private var previewNote: TextView? = null
    private var previewHairline: View? = null
    private var previewRowBox: LinearLayout? = null
    private var previewRowTitle: TextView? = null
    private var previewRowValue: TextView? = null
    private var previewPanelMode: TextView? = null
    private var previewMotionValue: TextView? = null
    private var previewHintsValue: TextView? = null
    private var previewTalkbackValue: TextView? = null
    private var selected = 0
    private var panelOpen = false

    // MARK: - Инициализация

    init {
        root = FrameLayout(context)
        root.visibility = View.GONE
        root.setBackgroundColor(UiTokens.TRANSPARENT)
        root.isClickable = true

        val body = LinearLayout(context)
        body.orientation = LinearLayout.HORIZONTAL

        listPanel = column()
        listPanel.setPadding(dp(26f), dp(24f), dp(20f), dp(12f))
        body.addView(listPanel, columnParams(0))

        previewPanel = column()
        previewPanel.setPadding(dp(20f), dp(24f), dp(26f), dp(12f))
        // Прокрутка предпросмотра создаётся один раз и живёт в колонке всегда:
        // при каждой пересборке чистится только её дочерний блок. Пересоздавать
        // ScrollView нельзя — второй addView для того же ребёнка упал бы с
        // «The specified child already has a parent».
        previewBody = column()
        previewScroll = ScrollView(context)
        previewScroll.isVerticalScrollBarEnabled = false
        previewScroll.overScrollMode = View.OVER_SCROLL_NEVER
        previewPanel.addView(previewScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        previewScroll.addView(previewBody, matchWrap())
        body.addView(previewPanel, columnParams(dp(COLUMN_GAP_DP)))

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        params.leftMargin = dp(40f)
        params.rightMargin = dp(40f)
        params.topMargin = dp(28f)
        params.bottomMargin = dp(28f)
        root.addView(body, params)
        render()
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root
    override fun isOpen(): Boolean = panelOpen
    fun selectedRow(): Int = selected

    fun open() {
        panelOpen = true
        root.visibility = View.VISIBLE
        root.bringToFront()
        selected = selected.coerceIn(0, rows.size - 1)
        render()
    }

    fun openAt(row: Int) {
        selected = row.coerceIn(0, rows.size - 1)
        open()
    }

    fun close() {
        panelOpen = false
        root.visibility = View.GONE
    }

    /** Перерисовка на месте: состояние дополнения из IPTV меняется без открытия. */
    fun refresh() { if (panelOpen) render() }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!panelOpen) return false
        if (keyCode == KeyEvent.KEYCODE_BACK) { host.closeAccessibility(); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selected = if (selected <= 0) rows.size - 1 else selected - 1
            style(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            selected = if (selected >= rows.size - 1) 0 else selected + 1
            style(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { changeValue(-1); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { changeValue(1); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (repeatCount == 0) {
                // «Диагностика» — переход, а не значение: OK открывает отчёт,
                // ←→ на этой строке не меняют ничего.
                if (selected in rows.indices && rows[selected].id == ROW_DIAGNOSTICS) {
                    host.openDiagnostics()
                } else {
                    changeValue(1)
                }
            }
            return true
        }
        return false
    }

    // MARK: - Левая колонка: список настроек

    private fun render() {
        listPanel.removeAllViews()
        previewBody.removeAllViews()
        rows.clear()
        applyPanelBackgrounds()

        val title = TextView(context)
        title.setText(R.string.accessibility_title)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        title.setTypeface(title.typeface, Typeface.BOLD)
        listPanel.addView(title, matchWrap())

        val hint = TextView(context)
        hint.setText(R.string.accessibility_hint)
        hint.setTextColor(UiTokens.MUTED)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        hint.setPadding(0, dp(6f), 0, dp(10f))
        listPanel.addView(hint, matchWrap())

        val sv = ScrollView(context)
        sv.isVerticalScrollBarEnabled = false
        sv.overScrollMode = View.OVER_SCROLL_NEVER
        scroll = sv
        listPanel.addView(sv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val rowsBox = LinearLayout(context)
        rowsBox.orientation = LinearLayout.VERTICAL
        sv.addView(rowsBox, matchWrap())

        addSegmentRow(rowsBox, ROW_FONT, R.string.accessibility_font,
            intArrayOf(R.string.settings_font_100, R.string.settings_font_125), fontIndex())
        addSegmentRow(rowsBox, ROW_CONTRAST, R.string.accessibility_contrast,
            intArrayOf(R.string.settings_contrast_night, R.string.settings_contrast_high),
            if (highContrast()) 1 else 0)
        addSegmentRow(rowsBox, ROW_TRANSPARENCY, R.string.accessibility_transparency,
            intArrayOf(R.string.accessibility_transparency_normal,
                R.string.accessibility_transparency_reduced),
            if (settings().reduceTransparency()) 1 else 0)
        addSegmentRow(rowsBox, ROW_TALKBACK, R.string.accessibility_talkback,
            intArrayOf(R.string.settings_off, R.string.settings_on),
            if (settings().talkbackLabels()) 1 else 0)
        addSegmentRow(rowsBox, ROW_MOTION, R.string.accessibility_motion,
            intArrayOf(R.string.settings_motion_std, R.string.settings_motion_min),
            if (settings().reduceMotion()) 1 else 0)
        addSegmentRow(rowsBox, ROW_HINTS, R.string.accessibility_hints,
            intArrayOf(R.string.accessibility_hints_short,
                R.string.accessibility_hints_normal,
                R.string.accessibility_hints_long),
            hintsIndex())
        // Перенесённые пункты настроек: озвучка и дополнение из IPTV — те же
        // переключатели с пояснением, что стояли в панелях настроек;
        // «Диагностика» — переход к отчёту (OK открывает, BACK возвращает сюда).
        val voiceOn = settings().voiceAnnounceEnabled()
        val voiceEngine = host.voiceEnginePresent()
        addSwitchRow(rowsBox, ROW_VOICE, R.string.settings_voice,
            ReminderModeLabel.voiceValue(context, voiceOn, voiceEngine),
            ReminderModeLabel.voiceSub(context, voiceOn, voiceEngine))
        val iptv = IptvSync.get(context).status()
        addSwitchRow(rowsBox, ROW_IPTV, R.string.settings_iptv,
            IptvLabel.value(context, iptv), IptvLabel.sub(context, iptv), subLines = 2)
        addActionRow(rowsBox, ROW_DIAGNOSTICS, R.string.settings_diagnostics,
            context.getString(R.string.settings_diagnostics_value))

        val back = TextView(context)
        back.setText(R.string.settings_back)
        back.setTextColor(UiTokens.DIM)
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        back.setPadding(0, dp(12f), 0, 0)
        listPanel.addView(back, matchWrap())

        // Предпросмотр прокручивается своей колонкой: при 125% кегли образец
        // плашки выше, чем помещается в половине экрана, — строки не должны
        // обрезаться.
        buildPreview()
        selected = selected.coerceIn(0, rows.size - 1)
        scrollPreviewToTop()
        style()
        updatePreview()
    }

    private fun addSegmentRow(parent: LinearLayout, id: Int, titleRes: Int,
                              optionRes: IntArray, selectedOption: Int) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
        row.minimumHeight = dp(56f)
        row.isFocusable = false

        val title = TextView(context)
        title.setText(titleRes)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        val titleParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleParams.rightMargin = dp(10f)
        row.addView(title, titleParams)

        val segments = LinearLayout(context)
        segments.orientation = LinearLayout.HORIZONTAL
        segments.gravity = Gravity.CENTER_VERTICAL or Gravity.END

        val scroller = HorizontalScrollView(context)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        scroller.addView(segments, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val model = Row(id, row)
        model.selectedOption = selectedOption
        for (i in optionRes.indices) {
            val option = TextView(context)
            option.setText(optionRes[i])
            option.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            option.gravity = Gravity.CENTER
            option.isSingleLine = true
            val right = if (i == optionRes.size - 1) 0 else dp(8f)
            option.setPadding(dp(8f), dp(4f), right, dp(4f))
            option.background = null
            segments.addView(option, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            model.options.add(option)
        }
        row.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.topMargin = dp(3f)
        parent.addView(row, rowParams)
        rows.add(model)
    }

    /**
     * Строка-переключатель: заголовок со значением и пояснение под ним —
     * тот же состав, что у перенесённых строк панелей настроек. `subLines` —
     * сколько строк отдано пояснению: у дополнения из IPTV две, потому что там
     * лежит состояние сверки, а не короткая подсказка, и обрезать его нельзя.
     */
    private fun addSwitchRow(parent: LinearLayout, id: Int, titleRes: Int,
                             valueText: String, subText: String, subLines: Int = 1) {
        val container = LinearLayout(context)
        container.orientation = LinearLayout.VERTICAL
        container.isFocusable = false

        val line = LinearLayout(context)
        line.orientation = LinearLayout.HORIZONTAL
        line.gravity = Gravity.CENTER_VERTICAL
        line.setPadding(dp(10f), dp(9f), dp(10f), 0)
        line.minimumHeight = dp(44f)

        val title = TextView(context)
        title.setText(titleRes)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        val titleParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleParams.rightMargin = dp(10f)
        line.addView(title, titleParams)

        val value = TextView(context)
        value.text = valueText
        value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        value.gravity = Gravity.END
        value.isSingleLine = true
        value.ellipsize = TextUtils.TruncateAt.END
        line.addView(value, wrapWrap())
        container.addView(line, matchWrap())

        val sub = TextView(context)
        sub.text = subText
        sub.setTextColor(UiTokens.DIM)
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        sub.maxLines = subLines
        sub.isSingleLine = subLines == 1
        sub.ellipsize = TextUtils.TruncateAt.END
        sub.setPadding(dp(10f), 0, dp(10f), dp(9f))
        container.addView(sub, matchWrap())

        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.topMargin = dp(3f)
        parent.addView(container, rowParams)
        val model = Row(id, container)
        model.value = value
        model.sub = sub
        rows.add(model)
    }

    /** Строка-переход: заголовок и знак «›»; OK открывает экран, ←→ молчат. */
    private fun addActionRow(parent: LinearLayout, id: Int, titleRes: Int, valueText: String) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
        row.minimumHeight = dp(56f)
        row.isFocusable = false

        val title = TextView(context)
        title.setText(titleRes)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        val titleParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleParams.rightMargin = dp(10f)
        row.addView(title, titleParams)

        val value = TextView(context)
        value.text = valueText
        value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        value.gravity = Gravity.END
        row.addView(value, wrapWrap())

        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.topMargin = dp(3f)
        parent.addView(row, rowParams)
        val model = Row(id, row)
        model.value = value
        rows.add(model)
    }

    private fun style() {
        val verbose = settings().talkbackLabels()
        for (i in rows.indices) {
            val row = rows[i]
            val active = i == selected
            row.view.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW) else null
            row.view.isSelected = active
            for (j in row.options.indices) {
                val option = row.options[j]
                val on = j == row.selectedOption
                option.isSelected = on
                option.background = null
                option.setTextColor(if (on) UiTokens.ACCENT else UiTokens.DIM)
            }
            row.value?.setTextColor(if (active) Color.WHITE else UiTokens.ACCENT)
            row.sub?.setTextColor(if (active) UiTokens.MUTED else UiTokens.DIM)
            val label = when {
                row.options.isNotEmpty() -> row.options[row.selectedOption].text.toString()
                row.value != null -> row.value!!.text.toString()
                else -> ""
            }
            var description = rowDescription(optionTitle(row.id), label, verbose)
            if (row.sub != null) {
                description += " · ${row.sub!!.text}"
            }
            row.view.contentDescription = description
        }
        val sv = scroll
        if (sv != null && selected in rows.indices) {
            val target = rows[selected].view
            sv.post {
                val top = target.top
                val bottom = target.bottom
                val viewTop = sv.scrollY
                val viewBottom = viewTop + sv.height
                if (top < viewTop) sv.smoothScrollTo(0, top)
                else if (bottom > viewBottom) sv.smoothScrollTo(0, bottom - sv.height)
            }
        }
    }

    private fun changeValue(delta: Int) {
        if (selected !in rows.indices) return
        val row = rows[selected]
        when (row.id) {
            ROW_FONT -> {
                row.selectedOption = (row.selectedOption + delta + 2) % 2
                settings().setFontScale(if (row.selectedOption == 1) 1.25f else 1.0f)
                host.onSettingsChanged(true)
            }
            ROW_CONTRAST -> {
                row.selectedOption = (row.selectedOption + delta + 2) % 2
                settings().setHighContrast(row.selectedOption == 1)
                host.onSettingsChanged(true)
            }
            ROW_TRANSPARENCY -> {
                row.selectedOption = (row.selectedOption + delta + 2) % 2
                settings().setReduceTransparency(row.selectedOption == 1)
                host.onSettingsChanged(true)
                host.showSettingsChip(context.getString(R.string.accessibility_transparency_changed))
            }
            ROW_TALKBACK -> {
                row.selectedOption = (row.selectedOption + delta + 2) % 2
                settings().setTalkbackLabels(row.selectedOption == 1)
                host.onSettingsChanged(false)
                host.showSettingsChip(context.getString(R.string.accessibility_talkback_changed))
            }
            ROW_MOTION -> {
                row.selectedOption = (row.selectedOption + delta + 2) % 2
                settings().setReduceMotion(row.selectedOption == 1)
                host.onSettingsChanged(false)
                host.showSettingsChip(context.getString(R.string.settings_motion_changed))
            }
            ROW_HINTS -> {
                row.selectedOption = (row.selectedOption + delta + 3) % 3
                settings().setHintDuration(hintValue(row.selectedOption))
                host.onSettingsChanged(false)
                host.showSettingsChip(context.getString(R.string.accessibility_hints_changed))
            }
            // Переключатели сами перерисовывают панель; «Диагностика» — переход,
            // у неё нет значения, которое можно изменить стрелками.
            ROW_VOICE -> { toggleVoiceMode(); return }
            ROW_IPTV -> { toggleIptvSupplement(); return }
            ROW_DIAGNOSTICS -> return
        }
        // Перекрас предпросмотра делает render(): отдельный вызов здесь только
        // перерисовывал бы те же самые значения дважды.
        render()
    }

    /**
     * Переключает озвучивание: «молча» ↔ «назову передачу вслух». Без
     * системного голосового движка включение честно не происходит — строка
     * остаётся выключенной и говорит, почему.
     */
    private fun toggleVoiceMode() {
        val next = !settings().voiceAnnounceEnabled()
        if (next && !host.voiceEnginePresent()) {
            host.showSettingsChip(context.getString(R.string.settings_voice_chip_no_engine))
            render()
            return
        }
        host.setVoiceAnnounceEnabled(next)
        host.showSettingsChip(
            ReminderModeLabel.voiceChip(context, next, host.voiceEnginePresent())
        )
        render()
    }

    /**
     * Переключает дополнение из IPTV. Настройку хранит и применяет [IptvSync]:
     * включение сразу запускает первую сверку каталога, выключение её
     * прекращает и убирает дополнение из интерфейса, а эфир тюнера не меняется
     * ни в одном из положений — приоритет у тюнера всегда.
     */
    private fun toggleIptvSupplement() {
        val next = !IptvSync.get(context).status().enabled
        IptvSync.get(context).setEnabled(next)
        host.onSettingsChanged(false)
        host.showSettingsChip(IptvLabel.chip(context, next))
        render()
    }

    // MARK: - Правая колонка: предпросмотр

    /**
     * Колонка набрана теми же кеглями, что настоящий HUD: плашка эфира, строка
     * списка с полосой фокуса и пояснение к поведению. Всё это перекрашивается и
     * пересобирается вместе с настройками, поэтому образец честнее, чем картинка
     * в масштабе.
     */
    private fun buildPreview() {
        val label = TextView(context)
        label.setTextColor(UiTokens.ACCENT)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        label.isAllCaps = true
        label.letterSpacing = 0.08f
        previewLabel = label
        previewBody.addView(label, matchWrap())

        val plate = LinearLayout(context)
        plate.orientation = LinearLayout.VERTICAL
        plate.setPadding(dp(24f), dp(18f), dp(24f), dp(14f))
        previewPlate = plate

        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL

        val number = TextView(context)
        number.setText(R.string.accessibility_preview_number)
        number.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        number.setTypeface(number.typeface, Typeface.BOLD)
        number.gravity = Gravity.CENTER
        number.setMinWidth(dp(38f))
        number.setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        number.background = UiTokens.plate(context, UiTokens.PLATE_SOFT, 8)
        previewNumber = number
        header.addView(number, wrapWrap())

        val channel = TextView(context)
        channel.setText(R.string.accessibility_preview_channel)
        channel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        channel.setTypeface(channel.typeface, Typeface.BOLD)
        channel.isSingleLine = true
        channel.ellipsize = TextUtils.TruncateAt.END
        previewChannel = channel
        val channelParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        channelParams.leftMargin = dp(14f)
        header.addView(channel, channelParams)

        val live = TextView(context)
        live.setText(R.string.info_live_chip)
        live.setTextColor(UiTokens.LIVE)
        live.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        live.setPadding(dp(10f), dp(4f), 0, dp(4f))
        header.addView(live, wrapWrap())
        plate.addView(header, matchWrap())

        val now = TextView(context)
        now.setText(R.string.accessibility_preview_now)
        now.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        now.letterSpacing = 0.04f
        now.isSingleLine = true
        now.ellipsize = TextUtils.TruncateAt.END
        now.setPadding(0, dp(4f), 0, 0)
        previewNow = now
        plate.addView(now, matchWrap())

        val next = TextView(context)
        next.setText(R.string.accessibility_preview_next)
        next.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        next.isSingleLine = true
        next.ellipsize = TextUtils.TruncateAt.END
        next.setPadding(0, dp(2f), 0, 0)
        previewNext = next
        plate.addView(next, matchWrap())

        val hairline = View(context)
        hairline.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)
        ).apply { topMargin = dp(12f) }
        previewHairline = hairline
        plate.addView(hairline)

        val note = TextView(context)
        note.setText(R.string.accessibility_preview_note)
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        note.isSingleLine = true
        note.ellipsize = TextUtils.TruncateAt.END
        note.setPadding(0, dp(10f), 0, 0)
        previewNote = note
        plate.addView(note, matchWrap())

        val plateParams = matchWrap()
        plateParams.topMargin = dp(12f)
        previewBody.addView(plate, plateParams)

        buildRowSample()
        buildBehaviour()
    }

    /** Образец выбранной строки: тот же фон фокуса и акцентное значение. */
    private fun buildRowSample() {
        val caption = TextView(context)
        caption.setText(R.string.accessibility_preview_row_caption)
        caption.setTextColor(UiTokens.MUTED)
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        caption.setPadding(0, dp(16f), 0, dp(6f))
        previewBody.addView(caption, matchWrap())

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        row.minimumHeight = dp(52f)
        previewRowBox = row

        val title = TextView(context)
        title.setText(R.string.accessibility_font)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        previewRowTitle = title
        val titleParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleParams.rightMargin = dp(10f)
        row.addView(title, titleParams)

        val value = TextView(context)
        value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        value.isSingleLine = true
        previewRowValue = value
        row.addView(value, wrapWrap())

        val params = matchWrap()
        params.topMargin = dp(2f)
        previewBody.addView(row, params)
    }

    /** Пояснения к поведению: плотность панелей, движение, подсказки, TalkBack. */
    private fun buildBehaviour() {
        val caption = TextView(context)
        caption.setText(R.string.accessibility_preview_behaviour)
        caption.setTextColor(UiTokens.MUTED)
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        caption.setPadding(0, dp(16f), 0, dp(6f))
        previewBody.addView(caption, matchWrap())

        previewPanelMode = addBehaviourLine(R.string.accessibility_preview_panel_label)
        previewMotionValue = addBehaviourLine(R.string.accessibility_preview_motion_label)
        previewHintsValue = addBehaviourLine(R.string.accessibility_preview_hints_label)
        // Подпись TalkBack длинная: человек должен видеть, что именно прочитается
        // вслух, а не обрывок — значение переносится на две строки.
        previewTalkbackValue = addBehaviourLine(
            R.string.accessibility_preview_talkback_label, true
        )
    }

    /** Строка «подпись — значение» в колонке предпросмотра. */
    private fun addBehaviourLine(labelRes: Int, wrap: Boolean = false): TextView {
        val line = LinearLayout(context)
        line.orientation = LinearLayout.HORIZONTAL
        line.gravity = if (wrap) Gravity.TOP else Gravity.CENTER_VERTICAL
        line.setPadding(dp(2f), dp(5f), dp(2f), dp(5f))

        val label = TextView(context)
        label.setText(labelRes)
        label.setTextColor(UiTokens.MUTED)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        label.isSingleLine = true
        line.addView(label, LinearLayout.LayoutParams(dp(150f),
            ViewGroup.LayoutParams.WRAP_CONTENT))

        val value = TextView(context)
        value.setTextColor(UiTokens.INK)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        if (wrap) {
            value.maxLines = 2
        } else {
            value.isSingleLine = true
        }
        value.ellipsize = TextUtils.TruncateAt.END
        line.addView(value, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val params = matchWrap()
        params.topMargin = dp(2f)
        previewBody.addView(line, params)
        return value
    }

    /**
     * Перекрашивает предпросмотр под текущие значения. Кегли задаются один раз
     * при сборке: системный масштаб уже применён к ресурсам, поэтому образец
     * растёт вместе с остальным интерфейсом, а не двойным множителем.
     */
    private fun updatePreview() {
        val contrast = highContrast()
        val opaque = contrast || settings().reduceTransparency()
        val percent = Math.round(settings().fontScale() * 100f)

        previewLabel?.text = context.getString(R.string.accessibility_preview_scale,
            context.getString(R.string.accessibility_preview), percent)

        previewPlate?.background = UiTokens.plate(context,
            if (opaque) UiTokens.INFO_PLATE else UiTokens.withAlpha(UiTokens.INFO_PLATE, 0x99),
            UiTokens.RADIUS_PANEL)
        previewHairline?.setBackgroundColor(
            if (contrast) UiTokens.HAIRLINE_STRONG else UiTokens.HAIRLINE)
        previewNumber?.setTextColor(UiTokens.contrastText(contrast, UiTokens.MUTED))
        previewChannel?.setTextColor(UiTokens.contrastText(contrast, UiTokens.INK))
        previewNow?.setTextColor(UiTokens.contrastText(contrast, UiTokens.MUTED))
        previewNext?.setTextColor(UiTokens.contrastText(contrast, UiTokens.MUTED))
        previewNote?.setTextColor(UiTokens.contrastText(contrast, UiTokens.DIM))

        previewRowBox?.background = UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW)
        previewRowTitle?.setTextColor(UiTokens.contrastText(contrast, UiTokens.INK))
        previewRowValue?.setText(fontLabelRes())
        previewRowValue?.setTextColor(UiTokens.ACCENT)

        previewPanelMode?.text = context.getString(if (opaque)
            R.string.accessibility_preview_panel_opaque
        else
            R.string.accessibility_preview_panel_normal)
        previewMotionValue?.text = context.getString(if (settings().reduceMotion())
            R.string.accessibility_preview_motion_min
        else
            R.string.accessibility_preview_motion_std)
        previewHintsValue?.text = context.getString(
            R.string.accessibility_preview_hints_value,
            Math.round(settings().hintDurationMs(MESSAGE_BASE_MS) / 1000f)
        )
        previewTalkbackValue?.text = talkbackSample()
    }

    /**
     * Ровно та строка, которую TalkBack прочитает вслух на первом пункте:
     * предпросмотр показывает её, а не пересобирает по-своему.
     */
    private fun talkbackSample(): String = rowDescription(
        optionTitle(ROW_FONT), context.getString(fontLabelRes()),
        settings().talkbackLabels()
    )

    // MARK: - Приватные методы

    /** Панели перекрашиваются при каждой сборке: плотный фон диалога один на всех. */
    private fun applyPanelBackgrounds() {
        listPanel.background = UiTokens.dialogSurface(context)
        previewPanel.background = UiTokens.dialogSurface(context)
    }

    private fun column(): LinearLayout {
        val panel = LinearLayout(context)
        panel.orientation = LinearLayout.VERTICAL
        return panel
    }

    private fun columnParams(startGap: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, COLUMN_WEIGHT).apply {
            leftMargin = startGap
        }

    /**
     * Предпросмотр после пересборки показывается с начала: образец плашки и
     * строки важнее пояснений внизу, а при 125% нижние строки в половину не
     * влезают и уходят за прокрутку.
     */
    private fun scrollPreviewToTop() {
        previewScroll.post { previewScroll.fullScroll(View.FOCUS_UP) }
    }

    /**
     * Подпись строки списка: короткая — назначение и значение; подробная — ещё
     * и клавиши. Одна сборка и для `contentDescription`, и для предпросмотра:
     * образец не должен расходиться с тем, что действительно читается вслух.
     */
    private fun rowDescription(title: String, label: String, verbose: Boolean): String =
        if (verbose)
            context.getString(R.string.accessibility_row_verbose, title, label,
                context.getString(R.string.settings_hint))
        else
            context.getString(R.string.accessibility_row, title, label)

    /** Подпись текущего масштаба шрифта: та же, что в сегментах строки. */
    private fun fontLabelRes(): Int =
        if (fontIndex() == 1) R.string.settings_font_125 else R.string.settings_font_100

    private fun optionTitle(id: Int): String = when (id) {
        ROW_FONT -> context.getString(R.string.accessibility_font)
        ROW_CONTRAST -> context.getString(R.string.accessibility_contrast)
        ROW_TRANSPARENCY -> context.getString(R.string.accessibility_transparency)
        ROW_TALKBACK -> context.getString(R.string.accessibility_talkback)
        ROW_MOTION -> context.getString(R.string.accessibility_motion)
        ROW_HINTS -> context.getString(R.string.accessibility_hints)
        ROW_VOICE -> context.getString(R.string.settings_voice)
        ROW_IPTV -> context.getString(R.string.settings_iptv)
        ROW_DIAGNOSTICS -> context.getString(R.string.settings_diagnostics)
        else -> ""
    }

    private fun hintValue(index: Int): String = when (index) {
        0 -> "short"
        2 -> "long"
        else -> "normal"
    }

    private fun hintsIndex(): Int = when (settings().hintDuration()) {
        "short" -> 0
        "long" -> 2
        else -> 1
    }

    private fun fontIndex(): Int = if (settings().fontScale() >= 1.25f) 1 else 0
    private fun highContrast(): Boolean = settings().highContrast()
    private fun settings(): SettingsStore = host.settings()
    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    private fun wrapWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )
    private fun dp(value: Float): Int = UiTokens.dp(context, value)
}
