// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Color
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
 * Компактные настройки во второй вкладке правой панели.
 */
internal class RightSettingsView(
    private val host: Host,
    private val context: Context
) {

    internal interface Host {
        fun settings(): SettingsStore
        fun channelCount(): Int
        fun groupCount(): Int
        fun linkAddress(): String
        fun linkToken(): String
        fun linkEnabled(): Boolean
        fun onSettingsChanged(recreate: Boolean)
        fun openAccessibility()
        fun openChannelSettings()
        fun openFavouriteGroups()
        fun openLinkQr()
        fun openAbout()
        fun showSettingsChip(text: String)
    }

    companion object {
        private const val ROW_LANGUAGE = 0
        private const val ROW_ACCESSIBILITY = 1
        private const val ROW_CHANNELS = 2
        private const val ROW_REMINDERS = 3
        private const val ROW_GROUPS = 4
        private const val ROW_LINK = 9
        private const val ROW_ABOUT = 10
    }

    /**
     * Строка панели: `view` — корень с плашкой выделения (у строки с пояснением
     * это вертикальный контейнер из двух строк), `sub` — вторая строка.
     */
    private class Row(
        val id: Int, val view: View, val title: TextView, val value: TextView?,
        val segments: LinearLayout?, val scroller: HorizontalScrollView?,
        val colorOnly: Boolean, val sub: TextView?
    ) {
        val options = mutableListOf<TextView>()
        var selectedOption: Int = 0
    }

    // MARK: - Свойства

    private val root: LinearLayout
    private val rowsBox: LinearLayout
    private val scroll: ScrollView
    private val rows = mutableListOf<Row>()
    private var selected = 0

    // MARK: - Инициализация

    init {
        root = LinearLayout(context)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18f), dp(14f), dp(18f), dp(10f))

        scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        rowsBox = LinearLayout(context)
        rowsBox.orientation = LinearLayout.VERTICAL
        scroll.addView(rowsBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        render()
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root
    fun refresh() { render() }
    fun selectedRow(): Int = selected

    fun selectRow(row: Int) {
        if (rows.isEmpty()) return
        selected = row.coerceIn(0, rows.size - 1)
        style()
    }

    fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selected = if (selected <= 0) rows.size - 1 else selected - 1
            style(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            selected = if (selected >= rows.size - 1) 0 else selected + 1
            style(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (repeatCount == 0) activate()
            return true
        }
        return false
    }

    // MARK: - Приватные методы

    private fun render() {
        rowsBox.removeAllViews()
        rows.clear()
        // Порядок — как в полной панели настроек: сначала то, чем пользуются
        // каждый день (группы, каналы, режимы), ниже редкое, и последним —
        // «О программе». Озвучка, дополнение из IPTV и диагностика переехали
        // в диалог «Доступность» (решение владельца от 06.11.2026); строка
        // «Мультивью» скрыта из меню тем же решением.
        addActionRow(ROW_GROUPS, R.string.settings_groups, groupsValue(host.groupCount()))
        addActionRow(ROW_CHANNELS, R.string.settings_channels_short,
            context.getString(R.string.settings_channels_short_value, host.channelCount()))
        val remindersOn = host.settings().remindersEnabled()
        addSwitchRow(ROW_REMINDERS, R.string.settings_reminders,
            ReminderModeLabel.value(context, remindersOn),
            ReminderModeLabel.sub(context, remindersOn))
        addActionRow(ROW_ACCESSIBILITY, R.string.settings_accessibility, accessibilityValue())
        addSegmentRow(ROW_LANGUAGE, R.string.settings_language,
            intArrayOf(R.string.settings_language_system_short,
                R.string.settings_language_ru_short,
                R.string.settings_language_en_short),
            languageIndex())
        addActionRow(ROW_LINK, R.string.settings_link,
            context.getString(if (host.linkEnabled()) R.string.settings_on else R.string.settings_off))
        // Экспорт и импорт избранного из правого меню убраны по требованию
        // владельца: механизм остаётся в коде и в полной панели настроек,
        // отдельной строки на виду больше нет.
        addActionRow(ROW_ABOUT, R.string.settings_about,
            context.getString(R.string.settings_about_short, versionName()))
        selected = selected.coerceIn(0, rows.size - 1)
        style()
    }

    private fun addSegmentRow(id: Int, titleRes: Int, optionRes: IntArray, selectedOption: Int) {
        val row = baseRow(titleRes)
        val segments = LinearLayout(context)
        segments.orientation = LinearLayout.HORIZONTAL
        segments.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        val scroller = HorizontalScrollView(context)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        scroller.isFillViewport = true
        scroller.addView(segments, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val model = Row(id, row, titleOf(row), null, segments, scroller, true, null)
        model.selectedOption = selectedOption
        for (i in optionRes.indices) {
            val option = TextView(context)
            option.setText(optionRes[i])
            option.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            option.gravity = Gravity.CENTER
            val right = if (i == optionRes.size - 1) 0 else dp(8f)
            option.setPadding(dp(8f), dp(4f), right, dp(4f))
            option.isSelected = i == selectedOption
            option.background = null
            option.setTextColor(if (i == selectedOption) UiTokens.ACCENT else UiTokens.DIM)
            segments.addView(option, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            model.options.add(option)
        }
        row.addView(scroller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowsBox.addView(row, rowParams())
        rows.add(model)
    }

    private fun addActionRow(id: Int, titleRes: Int, valueText: String) {
        val row = baseRow(titleRes)
        val value = TextView(context)
        value.text = valueText
        value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        value.gravity = Gravity.END
        value.isSingleLine = true
        row.addView(value, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        rowsBox.addView(row, rowParams())
        rows.add(Row(id, row, titleOf(row), value, null, null, false, null))
    }

    /**
     * Строка-переключатель: заголовок со значением и вторая строка с пояснением —
     * человек видит, что сделает этот режим, не выходя из панели.
     */
    private fun addSwitchRow(
        id: Int,
        titleRes: Int,
        valueText: String,
        subText: String
    ) {
        val container = LinearLayout(context)
        container.orientation = LinearLayout.VERTICAL
        val line = baseRow(titleRes)
        line.setPadding(dp(10f), dp(6f), dp(10f), 0)
        val title = titleOf(line)
        container.addView(line, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val sub = TextView(context)
        sub.text = subText
        sub.setTextColor(UiTokens.DIM)
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        sub.maxLines = 1
        sub.isSingleLine = true
        sub.ellipsize = TextUtils.TruncateAt.END
        sub.setPadding(dp(10f), 0, dp(10f), dp(6f))
        container.addView(sub, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val value = TextView(context)
        value.text = valueText
        value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        value.gravity = Gravity.END
        value.isSingleLine = true
        line.addView(value, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        rowsBox.addView(container, rowParams())
        rows.add(Row(id, container, title, value, null, null, false, sub))
    }

    /** Заголовок строки: первый элемент горизонтальной линии `baseRow`. */
    private fun titleOf(line: LinearLayout): TextView = line.getChildAt(0) as TextView

    private fun baseRow(titleRes: Int): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        row.minimumHeight = dp(44f)
        val title = TextView(context)
        title.setText(titleRes)
        title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        title.isSingleLine = true
        val titleParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleParams.rightMargin = dp(10f)
        row.addView(title, titleParams)
        return row
    }

    private fun rowParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(3f) }

    private fun style() {
        for (i in rows.indices) {
            val row = rows[i]
            val active = i == selected
            row.view.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW) else null
            row.view.isSelected = active
            for (j in row.options.indices) {
                val option = row.options[j]
                val on = j == row.selectedOption
                option.isSelected = on; option.background = null
                option.setTextColor(if (on) UiTokens.ACCENT else UiTokens.DIM)
            }
            if (row.colorOnly && row.scroller != null && row.options.isNotEmpty()) {
                val scroller = row.scroller
                val option = row.options[currentOption(row)]
                scroller.post {
                    val left = Math.max(0, option.left - dp(8f))
                    scroller.smoothScrollTo(left, 0)
                }
            }
            row.value?.setTextColor(if (active) Color.WHITE else UiTokens.ACCENT)
            if (row.sub != null) {
                row.sub.setTextColor(if (active) UiTokens.MUTED else UiTokens.DIM)
            }
            val valueText = row.value?.text?.toString()
                ?: (if (row.options.isEmpty()) "" else row.options[currentOption(row)].text.toString())
            var description = "${row.title.text}: $valueText"
            if (row.sub != null) {
                description += " · ${row.sub.text}"
            }
            if (host.settings().talkbackLabels()) {
                description += " · ${context.getString(R.string.settings_hint)}"
            }
            row.view.contentDescription = description
        }
        scroll.post {
            if (selected !in rows.indices) return@post
            val rowView = rows[selected].view
            val top = rowView.top; val bottom = rowView.bottom
            val viewTop = scroll.scrollY; val viewBottom = viewTop + scroll.height
            if (top < viewTop) scroll.smoothScrollTo(0, top)
            else if (bottom > viewBottom) scroll.smoothScrollTo(0, bottom - scroll.height)
        }
    }

    private fun changeValue(delta: Int) {
        if (selected !in rows.indices) return
        val row = rows[selected]
        if (row.id == ROW_LANGUAGE) {
            // Тот же список языков, что у полной панели настроек: порядок
            // «системный → русский → английский» задан в SettingsStore.
            val values = SettingsStore.LOCALE_CYCLE
            var index = languageIndex()
            index = (index + delta + values.size) % values.size
            setOption(row, index)
            host.settings().setLocale(values[index])
            host.onSettingsChanged(true)
        }
        style()
    }

    private fun activate() {
        if (selected !in rows.indices) return
        when (rows[selected].id) {
            ROW_LANGUAGE -> changeValue(1)
            ROW_ACCESSIBILITY -> host.openAccessibility()
            ROW_CHANNELS -> host.openChannelSettings()
            ROW_REMINDERS -> toggleRemindersMode()
            ROW_GROUPS -> host.openFavouriteGroups()
            ROW_LINK -> host.openLinkQr()
            ROW_ABOUT -> host.openAbout()
        }
    }

    /**
     * Переключает режим напоминаний: «только надпись» ↔ «канал включится сам».
     * Панель перерисовывается — значение и вторая строка меняются сразу.
     */
    private fun toggleRemindersMode() {
        val next = !host.settings().remindersEnabled()
        host.settings().setRemindersEnabled(next)
        host.onSettingsChanged(false)
        host.showSettingsChip(ReminderModeLabel.chip(context, next))
        render()
    }

    private fun groupsValue(count: Int): String =
        context.resources.getQuantityString(R.plurals.settings_groups_count, count, count)

    private fun accessibilityValue(): String =
        context.getString(R.string.settings_accessibility_value,
            Math.round(host.settings().fontScale() * 100f),
            context.getString(if (host.settings().highContrast())
                R.string.settings_contrast_high else R.string.settings_contrast_night))

    private fun languageIndex(): Int {
        val locale = host.settings().locale()
        if ("ru".equals(locale, ignoreCase = true)) return 1
        if ("en".equals(locale, ignoreCase = true)) return 2
        return 0
    }

    private fun currentOption(row: Row): Int = row.selectedOption

    private fun setOption(row: Row, index: Int) {
        row.selectedOption = index
        for (i in row.options.indices) row.options[i].isSelected = i == index
    }

    private fun versionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Throwable) { "?" }

    private fun dp(value: Float): Int = UiTokens.dp(context, value)
}
