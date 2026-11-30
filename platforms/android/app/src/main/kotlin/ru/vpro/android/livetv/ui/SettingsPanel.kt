// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Экран настроек телевизионной сборки.
 */
internal class SettingsPanel(
    private val host: Host,
    private val context: Context
) : RemotePanel {

    internal interface Host {
        fun settings(): SettingsStore
        fun channelsForSettings(): List<TvApi.Channel>
        fun onSettingsChanged(recreate: Boolean)
        fun onChannelLayoutChanged()
        fun openAccessibility()
        fun openLinkQr()
        fun linkEnabled(): Boolean
        fun closeSettings()
        fun settingsAboutText(): String
        fun linkAddressValue(): String
        fun linkTokenValue(): String
        fun favouriteCount(): Int
        fun groupCount(): Int
        fun openFavouriteGroups()
        fun exportFavourites()
        fun importFavourites()
        fun showSettingsChip(text: String)
    }

    companion object {
        private const val ROW_LANGUAGE = 0
        private const val ROW_ACCESSIBILITY = 1
        private const val ROW_CHANNELS = 2
        private const val ROW_REMINDERS = 3
        private const val ROW_GROUPS = 4
        private const val ROW_EXPORT = 6
        private const val ROW_IMPORT = 7
        private const val ROW_PRIVACY = 9
        private const val ROW_ABOUT = 10
        private const val ROW_LINK = 11
        private const val MODE_HUB = 0
        private const val MODE_CHANNELS = 1
    }

    /**
     * Строка панели: `container` — корень с плашкой выделения, `sub` — вторая
     * строка с пояснением (есть не у всех строк).
     */
    private class Row(
        val id: Int,
        val title: TextView,
        val value: TextView,
        val container: View,
        val sub: TextView?
    )

    /** Горизонтальная строка «заголовок + значение» до добавления в список. */
    private class Line(val row: LinearLayout, val title: TextView, val value: TextView)

    // MARK: - Свойства

    private val root: FrameLayout
    private val card: LinearLayout
    private val rows = mutableListOf<Row>()
    private var rowsContainer: LinearLayout? = null
    private var hubScroll: ScrollView? = null

    private var mode = MODE_HUB
    private var selected = 0
    private var panelOpen = false
    private var channelsOnly = false

    private var channelList: ListView? = null
    private var channelAdapter: ChannelOrderAdapter? = null
    private var channelItems = mutableListOf<TvApi.Channel>()
    private var channelSelected = 0

    // MARK: - Инициализация

    init {
        root = FrameLayout(context)
        root.visibility = View.GONE
        root.setBackgroundColor(UiTokens.TRANSPARENT)
        root.isClickable = true

        card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(40f), dp(32f), dp(40f), dp(24f))
        card.background = UiTokens.dialogSurface(context)
        root.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            leftMargin = dp(48f); rightMargin = dp(48f)
            topMargin = dp(32f); bottomMargin = dp(32f)
        })
        renderHub()
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root
    override fun isOpen(): Boolean = panelOpen
    fun selectedRow(): Int = selected

    fun open() {
        panelOpen = true; channelsOnly = false
        root.visibility = View.VISIBLE; root.bringToFront()
        mode = MODE_HUB; selected = 0; renderHub()
    }

    fun openAt(row: Int) {
        open()
        if (row in rows.indices) {
            selected = row; styleRows(); scrollSelectedIntoView()
        }
    }

    fun openChannelsOnly() {
        panelOpen = true; channelsOnly = true
        root.visibility = View.VISIBLE; root.bringToFront()
        mode = MODE_CHANNELS; channelSelected = 0; renderChannels()
    }

    fun close() {
        panelOpen = false; root.visibility = View.GONE
        channelList = null; channelAdapter = null
    }

    fun refresh() { if (panelOpen && mode == MODE_HUB) renderHub() }

    /** Индекс строки в текущем порядке панели: порядок меняется, а пункт тот же. */
    private fun indexOfRow(id: Int): Int {
        val index = rows.indexOfFirst { it.id == id }
        return if (index >= 0) index else 0
    }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!panelOpen) return false
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (mode == MODE_CHANNELS && !channelsOnly) {
                mode = MODE_HUB; selected = indexOfRow(ROW_CHANNELS); renderHub()
            } else host.closeSettings()
            return true
        }
        return if (mode == MODE_CHANNELS) handleChannelsKey(keyCode, repeatCount)
        else handleHubKey(keyCode, repeatCount)
    }

    // MARK: - Хаб

    private fun renderHub() {
        card.removeAllViews(); rows.clear(); rowsContainer = null
        addHeader(context.getString(R.string.settings_title),
            context.getString(R.string.settings_hint))

        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        hubScroll = scroll
        card.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        rowsContainer = LinearLayout(context)
        rowsContainer!!.orientation = LinearLayout.VERTICAL
        scroll.addView(rowsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Порядок пунктов — по частоте обращения: сверху группы и каналы
        // (то, чем пользуются каждый день), ниже режимы, затем редкое
        // (экспорт, импорт, приватность), и самым последним — «О программе».
        // Озвучка, дополнение из IPTV и диагностика переехали в диалог
        // «Доступность» (решение владельца от 06.11.2026); строка «Мультивью»
        // скрыта из меню тем же решением — режим остаётся в коде хоста.
        addRow(ROW_GROUPS, context.getString(R.string.settings_groups), groupsValue(host.groupCount()))
        addRow(ROW_CHANNELS, context.getString(R.string.settings_channels),
            context.getString(R.string.settings_channels_value,
                host.channelsForSettings().size, settings().hiddenChannels().size))
        val remindersOn = settings().remindersEnabled()
        addSwitchRow(ROW_REMINDERS, context.getString(R.string.settings_reminders),
            ReminderModeLabel.value(context, remindersOn),
            ReminderModeLabel.sub(context, remindersOn))
        addRow(ROW_ACCESSIBILITY, context.getString(R.string.settings_accessibility), accessibilityValue())
        addRow(ROW_LANGUAGE, context.getString(R.string.settings_language), languageValue())
        addRow(ROW_LINK, context.getString(R.string.settings_link),
            context.getString(if (host.linkEnabled()) R.string.settings_on else R.string.settings_off))
        addRow(ROW_EXPORT, context.getString(R.string.settings_export_favourites),
            context.getString(R.string.settings_export_value))
        addRow(ROW_IMPORT, context.getString(R.string.settings_import_favourites),
            context.getString(R.string.settings_import_value))
        addRow(ROW_PRIVACY, context.getString(R.string.settings_privacy),
            context.getString(R.string.settings_privacy_value))
        // «О программе» — самый нижний пункт панели.
        addRow(ROW_ABOUT, context.getString(R.string.settings_about),
            context.getString(R.string.settings_about_value, versionName(), versionCode()))

        val hint = TextView(context)
        hint.setText(R.string.settings_back)
        hint.setTextColor(UiTokens.DIM)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        hint.setPadding(0, dp(12f), 0, 0)
        card.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        selected = selected.coerceIn(0, rows.size - 1)
        styleRows()
    }

    private fun handleHubKey(keyCode: Int, repeatCount: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selected = if (selected <= 0) rows.size - 1 else selected - 1
            styleRows(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            selected = if (selected >= rows.size - 1) 0 else selected + 1
            styleRows(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { changeValue(selected, -1); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { changeValue(selected, 1); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (repeatCount == 0) activateRow()
            return true
        }
        return false
    }

    private fun changeValue(row: Int, delta: Int) {
        if (row !in rows.indices) return
        when (rows[row].id) {
            ROW_LANGUAGE -> cycleLanguage(delta)
            // У напоминаний два положения: любое направление их переключает.
            ROW_REMINDERS -> toggleRemindersMode()
        }
    }

    private fun activateRow() {
        if (selected !in rows.indices) return
        when (rows[selected].id) {
            ROW_LANGUAGE -> cycleLanguage(1)
            ROW_ACCESSIBILITY -> host.openAccessibility()
            ROW_CHANNELS -> { mode = MODE_CHANNELS; channelSelected = 0; renderChannels() }
            ROW_REMINDERS -> toggleRemindersMode()
            ROW_GROUPS -> host.openFavouriteGroups()
            ROW_EXPORT -> host.exportFavourites()
            ROW_IMPORT -> host.importFavourites()
            ROW_PRIVACY -> host.showSettingsChip(context.getString(R.string.settings_privacy_value))
            ROW_LINK -> host.openLinkQr()
            ROW_ABOUT -> host.showSettingsChip(host.settingsAboutText())
        }
    }

    /**
     * Переключает режим напоминаний: «только надпись» ↔ «канал включится сам».
     * Панель перерисовывается целиком — вместе со значением и второй строкой,
     * чтобы человек сразу видел, что теперь произойдёт.
     */
    private fun toggleRemindersMode() {
        val next = !settings().remindersEnabled()
        settings().setRemindersEnabled(next)
        host.onSettingsChanged(false)
        host.showSettingsChip(ReminderModeLabel.chip(context, next))
        renderHub()
    }

    private fun cycleLanguage(delta: Int) {
        val values = SettingsStore.LOCALE_CYCLE
        // Системный язык — это `null`, поэтому ищем индекс по паре значений,
        // а не по списку строк: иначе «системный» не совпал бы сам с собой.
        val current = settings().locale()
        var index = values.indexOfFirst { TextUtils.equals(current, it) }
        if (index < 0) index = 0
        index = (index + delta + values.size) % values.size
        settings().setLocale(values[index])
        host.onSettingsChanged(true)
        host.showSettingsChip(context.getString(R.string.settings_language_changed))
    }

    // MARK: - Каналы

    private fun renderChannels() {
        card.removeAllViews(); rows.clear()
        addHeader(context.getString(R.string.settings_channels),
            context.getString(R.string.settings_channels_hint))

        channelList = ListView(context).apply {
            divider = null; dividerHeight = 0
            selector = ColorDrawable(Color.TRANSPARENT)
            isFocusable = false; setItemsCanFocus(false)
            setCacheColorHint(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
        }
        channelAdapter = ChannelOrderAdapter()
        channelList!!.adapter = channelAdapter
        card.addView(channelList, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val hint = TextView(context)
        hint.setText(R.string.settings_reset_hint)
        hint.setTextColor(UiTokens.DIM)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        hint.setPadding(0, dp(10f), 0, 0)
        card.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        reloadChannels()
    }

    private fun handleChannelsKey(keyCode: Int, repeatCount: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            channelSelected = if (channelSelected <= 0) Math.max(0, channelItems.size - 1) else channelSelected - 1
            scrollChannels(); channelAdapter?.notifyDataSetChanged(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            channelSelected = if (channelSelected >= channelItems.size - 1) 0 else channelSelected + 1
            scrollChannels(); channelAdapter?.notifyDataSetChanged(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { moveChannel(-1); return true }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { moveChannel(1); return true }
        if (keyCode == KeyEvent.KEYCODE_PROG_BLUE) {
            settings().resetChannelLayout(); host.onChannelLayoutChanged()
            host.showSettingsChip(context.getString(R.string.settings_channels_reset_done))
            reloadChannels(); return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (repeatCount == 0) toggleChannelHidden()
            return true
        }
        return false
    }

    private fun moveChannel(delta: Int) {
        if (channelSelected !in channelItems.indices) return
        val channel = channelItems[channelSelected]
        val ids = channelItems.map { it.id }.toMutableList()
        settings().moveChannel(ids, channel.id, delta)
        host.onChannelLayoutChanged(); reloadChannels()
        val index = indexOfChannel(channel.id)
        if (index >= 0) channelSelected = index
        scrollChannels(); channelAdapter?.notifyDataSetChanged()
    }

    private fun toggleChannelHidden() {
        if (channelSelected !in channelItems.indices) return
        val channel = channelItems[channelSelected]
        settings().setHidden(channel.id, !settings().isHidden(channel.id))
        host.onChannelLayoutChanged(); reloadChannels()
        val index = indexOfChannel(channel.id)
        if (index >= 0) channelSelected = index
        scrollChannels(); channelAdapter?.notifyDataSetChanged()
    }

    private fun reloadChannels() {
        channelItems = host.channelsForSettings().toMutableList()
        if (channelSelected >= channelItems.size) channelSelected = Math.max(0, channelItems.size - 1)
        scrollChannels(); channelAdapter?.notifyDataSetChanged()
    }

    private fun scrollChannels() { channelList?.setSelection(Math.max(0, channelSelected)) }

    private fun indexOfChannel(id: Long): Int {
        for (i in channelItems.indices) if (channelItems[i].id == id) return i
        return -1
    }

    // MARK: - Общие элементы

    private fun addHeader(titleText: String, hintText: String) {
        val title = TextView(context)
        title.text = titleText; title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        title.setTypeface(title.typeface, Typeface.BOLD)
        card.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val hint = TextView(context)
        hint.text = hintText; hint.setTextColor(UiTokens.MUTED)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        hint.setPadding(0, dp(6f), 0, dp(14f))
        card.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun addRow(id: Int, titleText: String, valueText: String) {
        val line = newLine(titleText, valueText)
        describe(line.row, titleText, valueText)
        (rowsContainer ?: card).addView(line.row, rowParams())
        rows.add(Row(id, line.title, line.value, line.row, null))
    }

    /**
     * Строка-переключатель: заголовок, значение и вторая строка с пояснением —
     * человек видит, что произойдёт, не открывая ничего.
     */
    private fun addSwitchRow(
        id: Int,
        titleText: String,
        valueText: String,
        subText: String
    ) {
        val container = LinearLayout(context)
        container.orientation = LinearLayout.VERTICAL
        val line = newLine(titleText, valueText)
        line.row.setPadding(dp(16f), dp(8f), dp(16f), 0)
        container.addView(line.row, matchWrapParams())
        val sub = TextView(context)
        sub.text = subText
        sub.setTextColor(UiTokens.DIM)
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        sub.maxLines = 1
        sub.isSingleLine = true
        sub.ellipsize = TextUtils.TruncateAt.END
        sub.setPadding(dp(16f), 0, dp(16f), dp(8f))
        container.addView(sub, matchWrapParams())
        // Подпись читается целиком и с второй строкой: иначе TalkBack на этой
        // панели описывает строку беднее, чем на правой.
        describe(container, titleText, valueText, subText)
        (rowsContainer ?: card).addView(container, rowParams())
        rows.add(Row(id, line.title, line.value, container, sub))
    }

    /** Горизонтальная строка «заголовок + значение» без оформления в списке. */
    private fun newLine(titleText: String, valueText: String): Line {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        row.minimumHeight = dp(58f)

        val title = TextView(context)
        title.text = titleText; title.setTextColor(UiTokens.INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        title.isSingleLine = true; title.ellipsize = TextUtils.TruncateAt.END
        row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val value = TextView(context)
        value.text = valueText; value.setTextColor(UiTokens.ACCENT)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        value.gravity = Gravity.END; value.isSingleLine = true
        value.ellipsize = TextUtils.TruncateAt.END
        value.setPadding(dp(12f), 0, 0, 0)
        row.addView(value, LinearLayout.LayoutParams(dp(300f), ViewGroup.LayoutParams.WRAP_CONTENT))
        return Line(row, title, value)
    }

    private fun describe(row: View, titleText: String, valueText: String, subText: String? = null) {
        var description = "$titleText, $valueText"
        if (subText != null) {
            description += " · $subText"
        }
        if (settings().talkbackLabels()) {
            description += " · ${context.getString(R.string.settings_hint)}"
        }
        row.contentDescription = description
    }

    private fun rowParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4f) }

    private fun matchWrapParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun styleRows() {
        for (i in rows.indices) {
            val row = rows[i]
            val active = i == selected
            row.container.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW) else null
            row.title.setTextColor(if (active) Color.WHITE else UiTokens.INK)
            row.value.setTextColor(if (active) Color.WHITE else UiTokens.ACCENT)
            if (row.sub != null) {
                row.sub.setTextColor(if (active) UiTokens.MUTED else UiTokens.DIM)
            }
            row.container.isSelected = active
        }
        scrollSelectedIntoView()
    }

    private fun scrollSelectedIntoView() {
        val sv = hubScroll ?: return
        if (selected !in rows.indices) return
        val row = rows[selected].container
        sv.post {
            val top = row.top; val bottom = row.bottom
            val viewTop = sv.scrollY; val viewBottom = viewTop + sv.height
            if (top < viewTop) sv.smoothScrollTo(0, top)
            else if (bottom > viewBottom) sv.smoothScrollTo(0, bottom - sv.height)
        }
    }

    private fun settings(): SettingsStore = host.settings()

    private fun languageValue(): String {
        val locale = settings().locale()
        if (TextUtils.isEmpty(locale)) return context.getString(R.string.settings_language_system)
        if ("ru".equals(locale, ignoreCase = true)) return context.getString(R.string.settings_language_ru)
        return context.getString(R.string.settings_language_en)
    }

    private fun groupsValue(count: Int): String =
        context.resources.getQuantityString(R.plurals.settings_groups_count, count, count)

    private fun accessibilityValue(): String =
        context.getString(R.string.settings_accessibility_value,
            Math.round(settings().fontScale() * 100f),
            context.getString(if (settings().highContrast())
                R.string.settings_contrast_high else R.string.settings_contrast_night))

    private fun versionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Throwable) { "?" }

    private fun versionCode(): Int = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (_: Throwable) { 0 }

    private fun dp(value: Float): Int = UiTokens.dp(context, value)

    // MARK: - Адаптер каналов

    private inner class ChannelOrderAdapter : BaseAdapter() {
        override fun getCount(): Int = channelItems.size
        override fun getItem(position: Int): Any = channelItems[position]
        override fun getItemId(position: Int): Long = channelItems[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val channel = channelItems[position]
            val active = position == channelSelected
            val hidden = settings().isHidden(channel.id)
            val row = LinearLayout(context)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            row.minimumHeight = dp(52f)
            row.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW) else null

            // Колонки номера в строке нет: цифра канала остаётся только в
            // названии, а отдельная колонка оставляла пустое место перед ним и
            // сужала имя. Список начинается сразу с названия.
            val name = TextView(context)
            name.text = channel.name
            name.setTextColor(if (active) Color.WHITE else if (hidden) UiTokens.DIM else UiTokens.INK)
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            name.isSingleLine = true; name.ellipsize = TextUtils.TruncateAt.END
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val state = TextView(context)
            state.text = if (hidden) context.getString(R.string.settings_channel_hidden) else ""
            state.setTextColor(if (active) Color.WHITE else UiTokens.DIM)
            state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            state.gravity = Gravity.END
            row.addView(state, LinearLayout.LayoutParams(dp(90f), ViewGroup.LayoutParams.WRAP_CONTENT))
            return row
        }
    }
}
