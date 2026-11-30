// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.math.max

/**
 * Диалог групп: зашитые группы, в которых живут и передачи, и каналы.
 *
 * Диалог двухколоночный — та же грамматика, что у прочих левых и правых
 * панелей: слева одна колонка выбора группы, справа контент выбранной группы.
 * Фон у обеих колонок — стандартная тарелка диалога ([UiTokens.dialogSurface]),
 * одинаковая со всеми остальными диалогами: диалог закрывает экран целиком и не
 * должен просвечивать.
 *
 * Правая колонка несёт две вкладки: первой идут «Телепередачи», второй —
 * «Каналы». Горизонтальный ход един с другими диалогами: из колонки групп
 * «вправо» открывает вкладку телепередач, ещё раз — переключает на телеканалы,
 * третье нажатие закрывает диалог. Обратно «влево» с телеканалов переходит на
 * телепередачи, затем в колонку групп, и крайнее нажатие закрывает диалог.
 * ↑/↓ листают список той колонки, в которой стоит курсор; выделение показывается
 * только в активной колонке, поэтому двух курсоров на экране не бывает.
 *
 * Порядок в списке контента: сначала участники группы — в том порядке, в каком
 * их добавляли, — затем все остальные передачи телепрограммы (или все каналы) по
 * алфавиту. Порядок замораживается на время открытия диалога: добавление и снятие
 * участника меняет только значок строки, а не её место, — иначе список уезжал бы
 * из-под курсора. Пересчитывается он при следующем открытии.
 *
 * Участник помечен той же золотой ★, что и избранное в остальных экранах, —
 * она стоит перед названием, как номер канала в списке. Группа получает тот же
 * знак, когда она активна: активная группа делает своих участников избранными,
 * выключенная — перестаёт, состав при этом сохраняется.
 *
 * При первой сборке списка вкладки курсор встаёт на идущий канал или идущую
 * передачу текущего канала — отдельного знака эфира в списке нет. Если данных
 * нет (программа не загружена, эфира нет), показывается весь список без
 * привязки курсора.
 *
 * Единое правило пульта, как на остальных экранах: короткое OK выполняет
 * обычное действие колонки, долгое OK проводится как нажатие клавиши Favorite
 * (жёлтая / BOOKMARK / ★), и обе клавиши делают одно и то же:
 * в колонке групп — включают и выключают группу (активная группа несёт ★ и
 * делает своих участников избранными во всём интерфейсе, выключенная — нет),
 * в контенте — добавляют строку в группу и убирают её. Курсор при этом
 * остаётся на месте: в контент ведёт →.
 *
 * Автор: SnowCat.
 */
class FavouriteGroupsPanel(private val host: Host, private val context: Context) : RemotePanel {

    // MARK: - Вложенные типы

    interface Host {
        fun groups(): List<FavouriteGroups.Group>
        /** Участники группы в порядке добавления — он и есть порядок в списке. */
        fun groupChannelMembers(groupId: String): List<TvApi.Channel>
        fun groupProgramMembers(groupId: String): List<ProgramRef>
        fun allChannelsForGroups(): List<TvApi.Channel>
        fun availableProgramsForGroups(): List<ProgramRef>
        /** Канал, который сейчас в эфире: на него ставится курсор. */
        fun currentChannelForGroups(): TvApi.Channel?
        /** Идущая сейчас передача эфирного канала, если телепрограмма есть. */
        fun currentProgramForGroups(): ProgramRef?
        fun isChannelInGroup(channelId: String, groupId: String): Boolean
        fun isProgramInGroup(signature: String, groupId: String): Boolean
        fun toggleChannelMembership(channelId: String, groupId: String)
        fun toggleProgramMembership(signature: String, title: String, groupId: String)
        /** Включает или выключает группу: её участники перестают быть избранными. */
        fun toggleGroupActive(groupId: String)
        fun isGroupActive(groupId: String): Boolean
        fun closeGroups()
        /** Отдать отладочный снимок только что перерисованного экрана. */
        fun requestUiSnapshot()
    }

    /** Пара «сигнатура передачи → название» для списков передач. */
    class ProgramRef(
        @JvmField val signature: String,
        @JvmField val title: String
    )

    /**
     * Строка вкладки: канал или передача с двумя отметками — «в группе»
     * (можно менять) и «в эфире» (на ней курсор при входе).
     */
    private class Row(
        @JvmField val key: String,
        @JvmField val label: String,
        @JvmField val channel: Boolean,
        @JvmField var inside: Boolean,
        @JvmField val current: Boolean
    )

    // MARK: - Свойства

    private val root = FrameLayout(context)
    private val groupsPanel: LinearLayout
    private val contentPanel: LinearLayout
    private val groupsList: ListView
    private val contentList: ListView
    private val groupsEmpty: TextView
    private val empty: TextView
    private val groupName: TextView
    private val tabsRow: LinearLayout
    private val tabChannels: FilterTab
    private val tabPrograms: FilterTab
    private val groupsAdapter = GroupsAdapter()
    private val contentAdapter = ContentAdapter()

    private var groupsCursor: ListCursor? = null
    private var contentCursor: ListCursor? = null

    private var groups: List<FavouriteGroups.Group> = ArrayList()
    private var rows: List<Row> = ArrayList()

    /**
     * Наборы строк, собранные за это открытие диалога: ключ «группа|вкладка».
     * Пока диалог не закрыт, порядок не пересчитывается — добавление и снятие
     * участника меняет значок, но не место строки.
     */
    private val frozenRows = HashMap<String, List<Row>>()

    private var focusGroups = true
    private var tab = TAB_FIRST
    private var groupSelected = 0
    private var rowSelected = 0
    private var panelOpen = false
    private var contentEnteredAtMs = 0L

    // MARK: - Инициализация

    init {
        root.visibility = View.GONE
        root.setBackgroundColor(UiTokens.TRANSPARENT)
        root.isClickable = true

        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        root.addView(card, cardParams())

        // Тело диалога — две колонки; фон у колонок общий, стандартный для
        // диалогов, между ними зазор.
        val body = LinearLayout(context)
        body.orientation = LinearLayout.HORIZONTAL
        card.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        groupsPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTokens.dialogSurface(context)
            setPadding(dp(26f), dp(24f), dp(20f), dp(16f))
        }
        body.addView(groupsPanel, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, GROUPS_COLUMN_WEIGHT))
        val groupsHeader = TextView(context).apply {
            setText(R.string.groups_title)
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10f))
        }
        groupsPanel.addView(groupsHeader, matchWrap())
        val groupsArea = FrameLayout(context)
        groupsPanel.addView(groupsArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        groupsList = buildList(groupsAdapter)
        groupsArea.addView(groupsList, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        groupsEmpty = buildEmpty()
        groupsArea.addView(groupsEmpty, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        contentPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTokens.dialogSurface(context)
            setPadding(dp(20f), dp(24f), dp(26f), dp(16f))
        }
        val contentParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, CONTENT_COLUMN_WEIGHT)
        contentParams.leftMargin = dp(COLUMN_GAP_DP)
        body.addView(contentPanel, contentParams)
        groupName = TextView(context).apply {
            setTextColor(UiTokens.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(8f))
        }
        contentPanel.addView(groupName, matchWrap())
        tabsRow = LinearLayout(context)
        tabsRow.orientation = LinearLayout.HORIZONTAL
        tabsRow.setPadding(0, 0, 0, dp(10f))
        contentPanel.addView(tabsRow, matchWrap())
        tabPrograms = buildTab(R.string.groups_tab_programmes)
        tabChannels = buildTab(R.string.groups_tab_channels)

        val area = FrameLayout(context)
        contentPanel.addView(area, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        contentList = buildList(contentAdapter)
        area.addView(contentList, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        empty = buildEmpty()
        area.addView(empty, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val hint = TextView(context).apply {
            setText(R.string.groups_hint)
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(4f), dp(10f), dp(4f), 0)
        }
        card.addView(hint, matchWrap())

        groupsCursor = ListCursor(groupsList, dp(ROW_HEIGHT_DP), SCROLL_MS) { position ->
            repaintGroupRow(position)
        }
        contentCursor = ListCursor(contentList, dp(ROW_HEIGHT_DP), SCROLL_MS) { position ->
            repaintContentRow(position)
        }
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root

    override fun isOpen(): Boolean = panelOpen

    fun open() {
        panelOpen = true
        root.visibility = View.VISIBLE
        root.bringToFront()
        groupSelected = 0
        rowSelected = 0
        focusGroups = true
        frozenRows.clear()
        reload()
    }

    /**
     * Закрыть диалог. Порядок списков при этом забывается: следующее открытие
     * пересчитывает его по актуальному составу групп.
     */
    fun close() {
        panelOpen = false
        root.visibility = View.GONE
        frozenRows.clear()
    }

    /** Перерисовать обе колонки, сохранив курсоры на тех же строках. */
    fun refresh() {
        if (!panelOpen) return
        val groupKey = groups.getOrNull(groupSelected)?.id
        frozenRows.clear()
        groups = host.groups()
        if (groupKey != null) {
            val index = groups.indexOfFirst { it.id == groupKey }
            if (index >= 0) groupSelected = index
        }
        if (groupSelected >= groups.size) groupSelected = 0
        groupsAdapter.notifyDataSetChanged()
        groupsCursor?.jumpTo(groupSelected, groups.size)
        val rowKey = rows.getOrNull(rowSelected)?.key
        rebuildContent()
        val index = rows.indexOfFirst { it.key == rowKey }
        if (index >= 0) {
            rowSelected = index
            contentAdapter.notifyDataSetChanged()
            contentCursor?.keepVisible(rowSelected, rows.size)
        }
    }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!panelOpen) return false
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // Как в остальных диалогах: BACK закрывает панель целиком, ход по
            // зонам делают ←/→.
            host.closeGroups()
            return true
        }
        return if (focusGroups) {
            handleGroupsKey(keyCode, repeatCount)
        } else {
            handleContentKey(keyCode, repeatCount)
        }
    }

    // MARK: - Колонка групп

    private fun handleGroupsKey(keyCode: Int, repeatCount: Int): Boolean {
        val cursor = groupsCursor ?: return false
        val total = groups.size
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (total <= 0) {
                return true
            }
            val previous = groupSelected
            groupSelected = cursor.step(
                groupSelected, if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1, total
            )
            cursor.move(previous, groupSelected, total)
            onGroupHighlighted()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && repeatCount == 0) {
            // Крайняя левая зона: дальше закрываться, как в левых диалогах.
            host.closeGroups()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && repeatCount == 0) {
            enterContent()
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER) && repeatCount == 0
        ) {
            // OK на группе включает и выключает её — тот же глагол, что и у
            // долгого OK и жёлтой клавиши. Курсор остаётся в колонке групп:
            // в контент ведёт →.
            if (groupSelected in groups.indices) {
                toggleActiveGroup(groups[groupSelected].id)
            }
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_PROG_YELLOW
                || keyCode == KeyEvent.KEYCODE_BOOKMARK
                || keyCode == KeyEvent.KEYCODE_STAR)
            && groupSelected in groups.indices
        ) {
            // Клавиша избранного (жёлтая / ★ / BOOKMARK, они же от долгого OK)
            // на группе включает и выключает её.
            toggleActiveGroup(groups[groupSelected].id)
            return true
        }
        return false
    }

    /** Подсветка группы в левой колонке: контент справа перестраивается сразу. */
    private fun onGroupHighlighted() {
        tab = TAB_FIRST
        rebuildContent()
    }

    /** Войти в контент группы: курсор уходит вправо, вкладка — телепередачи. */
    private fun enterContent() {
        if (groupSelected !in groups.indices) return
        focusGroups = false
        tab = TAB_FIRST
        rebuildContent()
        contentEnteredAtMs = SystemClock.elapsedRealtime()
        // Выделение колонки поменялось: в колонке групп плашка гаснет, в
        // контенте загораётся на своей строке.
        groupsAdapter.notifyDataSetChanged()
        contentCursor?.jumpTo(rowSelected, rows.size)
        host.requestUiSnapshot()
    }

    /** Вернуть курсор в колонку групп: контент показывает телепередачи. */
    private fun leaveContent() {
        focusGroups = true
        tab = TAB_FIRST
        rebuildContent()
        contentAdapter.notifyDataSetChanged()
        groupsCursor?.keepVisible(groupSelected, groups.size)
        host.requestUiSnapshot()
    }

    // MARK: - Колонка контента

    private fun handleContentKey(keyCode: Int, repeatCount: Int): Boolean {
        val cursor = contentCursor ?: return false
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (repeatCount == 0) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    // вправо: телепередачи → телеканалы → закрыть диалог.
                    if (tab == TAB_FIRST) {
                        showTab(TAB_LAST)
                    } else {
                        host.closeGroups()
                    }
                } else {
                    // влево: телеканалы → телепередачи → колонка групп → закрыть.
                    if (tab == TAB_LAST) {
                        showTab(TAB_FIRST)
                    } else {
                        leaveContent()
                    }
                }
            }
            return true
        }
        val total = rows.size
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (total > 0) {
                val previous = rowSelected
                rowSelected = cursor.step(
                    rowSelected, if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1, total
                )
                cursor.move(previous, rowSelected, total)
            }
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_PROG_YELLOW
                || keyCode == KeyEvent.KEYCODE_BOOKMARK
                || keyCode == KeyEvent.KEYCODE_STAR)
            && repeatCount == 0
        ) {
            // Клавиша избранного (жёлтая / ★ / BOOKMARK, они же от долгого OK)
            // в контенте правит состав — тот же глагол, что и короткое OK:
            // строка добавляется в группу и убирается из неё.
            toggleMembership()
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER) && repeatCount == 0
        ) {
            if (SystemClock.elapsedRealtime() - contentEnteredAtMs < OK_AFTER_ENTER_MS) {
                return true
            }
            toggleMembership()
            return true
        }
        return false
    }

    /** Идентификатор группы, чей контент показан в правой колонке. */
    private fun activeGroupId(): String? = groups.getOrNull(groupSelected)?.id

    /**
     * Добавить или убрать строку из группы. Список не пересобирается и не
     * пересортировывается: меняется только значок строки, курсор остаётся на
     * ней, пока диалог открыт.
     */
    private fun toggleMembership() {
        val groupId = activeGroupId() ?: return
        val row = rows.getOrNull(rowSelected) ?: return
        if (row.channel) {
            host.toggleChannelMembership(row.key, groupId)
            row.inside = host.isChannelInGroup(row.key, groupId)
        } else {
            host.toggleProgramMembership(row.key, row.label, groupId)
            row.inside = host.isProgramInGroup(row.key, groupId)
        }
        // Значок строки меняется на месте: пересборки списка нет.
        rebindContentRow(rowSelected)
        // Счётчики в подписи группы стали другими — левую колонку обновляем,
        // порядок её строк не меняется.
        groupsAdapter.notifyDataSetChanged()
    }

    /** Включить или выключить группу: её участники перестают быть избранными. */
    private fun toggleActiveGroup(groupId: String) {
        host.toggleGroupActive(groupId)
        groupsAdapter.notifyDataSetChanged()
        host.requestUiSnapshot()
    }

    // MARK: - Сборка содержимого

    /** Полная перезагрузка диалога: группы и контент первой из них. */
    private fun reload() {
        groups = host.groups()
        if (groupSelected >= groups.size) groupSelected = 0
        groupsAdapter.notifyDataSetChanged()
        if (groups.isEmpty()) {
            groupsEmpty.setText(R.string.groups_empty)
            groupsEmpty.visibility = View.VISIBLE
            groupsList.visibility = View.GONE
        } else {
            groupsEmpty.visibility = View.GONE
            groupsList.visibility = View.VISIBLE
            groupsCursor?.jumpTo(groupSelected, groups.size)
        }
        tab = TAB_FIRST
        rebuildContent()
        host.requestUiSnapshot()
    }

    /** Открыть вкладку контента, не трогая колонку курсора. */
    private fun showTab(newTab: Int) {
        tab = newTab
        rebuildContent()
        contentCursor?.jumpTo(rowSelected, rows.size)
        host.requestUiSnapshot()
    }

    /**
     * Перестроить контент выбранной группы для текущей вкладки.
     *
     * Набор строк строится один раз за открытие диалога и больше не меняется:
     * при первой сборке курсор встаёт на идущий канал (или идущую передачу),
     * при повторном показе того же набора — остаётся там, где его оставили.
     */
    private fun rebuildContent() {
        val group = groups.getOrNull(groupSelected)
        if (group == null) {
            groupName.text = ""
            rows = ArrayList()
            contentAdapter.notifyDataSetChanged()
            styleTabs()
            empty.visibility = View.GONE
            contentList.visibility = View.GONE
            return
        }
        groupName.text = group.name
        val key = group.id + '|' + tab
        val cached = frozenRows.get(key)
        val fresh = cached == null
        rows = cached ?: buildRows(group.id, tab).also { frozenRows.put(key, it) }
        styleTabs()
        rowSelected = if (fresh) {
            val current = rows.indexOfFirst { it.current }
            if (current >= 0) current else 0
        } else {
            rowSelected.coerceIn(0, max(0, rows.size - 1))
        }
        contentAdapter.notifyDataSetChanged()
        if (rows.isEmpty()) {
            empty.setText(if (tab == TAB_CHANNELS)
                R.string.groups_channels_empty else R.string.groups_programmes_empty)
            empty.visibility = View.VISIBLE
            contentList.visibility = View.GONE
        } else {
            empty.visibility = View.GONE
            contentList.visibility = View.VISIBLE
            contentCursor?.jumpTo(rowSelected, rows.size)
        }
    }

    /**
     * Набор строк вкладки: участники группы первыми — в порядке добавления,
     * затем остальные каналы (передачи) по алфавиту.
     */
    private fun buildRows(groupId: String, forTab: Int): List<Row> {
        return if (forTab == TAB_CHANNELS) channelRows(groupId) else programmeRows(groupId)
    }

    /**
     * Вкладка «Каналы»: участники группы в порядке добавления, затем все
     * доступные каналы по алфавиту. Скрытые каналы не теряются: участник, которого
     * нет в видимом списке, остаётся первой очередью.
     */
    private fun channelRows(groupId: String): List<Row> {
        val currentId = host.currentChannelForGroups()?.id?.toString() ?: ""
        val result = ArrayList<Row>()
        val taken = HashSet<String>()
        for (channel in host.groupChannelMembers(groupId)) {
            val key = channel.id.toString()
            if (!taken.add(key)) {
                continue
            }
            result.add(Row(
                key, channelLabel(channel), true,
                true, currentId.isNotEmpty() && key == currentId
            ))
        }
        val rest = ArrayList<TvApi.Channel>()
        for (channel in host.allChannelsForGroups()) {
            if (taken.add(channel.id.toString())) rest.add(channel)
        }
        rest.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        for (channel in rest) {
            val key = channel.id.toString()
            result.add(Row(
                key, channelLabel(channel), true,
                host.isChannelInGroup(key, groupId),
                currentId.isNotEmpty() && key == currentId
            ))
        }
        return result
    }

    /**
     * Вкладка «Телепередачи»: участники группы в порядке добавления (вышедшая
     * передача остаётся со своим названием), затем передачи телепрограммы по
     * алфавиту названий.
     */
    private fun programmeRows(groupId: String): List<Row> {
        val currentSignature = host.currentProgramForGroups()?.signature ?: ""
        val result = ArrayList<Row>()
        val taken = HashSet<String>()
        for (member in host.groupProgramMembers(groupId)) {
            if (member.signature.isEmpty() || !taken.add(member.signature)) {
                continue
            }
            result.add(Row(
                member.signature, member.title, false, true,
                currentSignature.isNotEmpty() && member.signature == currentSignature
            ))
        }
        val rest = ArrayList<ProgramRef>()
        for (program in host.availableProgramsForGroups()) {
            if (program.signature.isEmpty() || !taken.add(program.signature)) {
                continue
            }
            rest.add(program)
        }
        rest.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        for (program in rest) {
            result.add(Row(
                program.signature, program.title, false,
                host.isProgramInGroup(program.signature, groupId),
                currentSignature.isNotEmpty() && program.signature == currentSignature
            ))
        }
        return result
    }

    private fun styleTabs() {
        tabChannels.applySelection(tab == TAB_CHANNELS)
        tabPrograms.applySelection(tab == TAB_PROGRAMMES)
    }

    // MARK: - Перекраска строк

    /**
     * Перекрасить строку под текущее выделение — без записи текста, чтобы
     * список не пересобирал себя и не сбрасывал прокрутку: это шаг курсора.
     */
    private fun repaintGroupRow(position: Int) {
        applyGroupSelection(position, visibleGroupRow(position))
    }

    private fun repaintContentRow(position: Int) {
        applyContentSelection(position, visibleContentRow(position))
    }

    /**
     * Перевыпустить строку контента: добавление и снятие участника меняют значок
     * ★ на этой строке. Место её не трогается — набор строк на время открытия
     * диалога заморожен.
     */
    private fun rebindContentRow(position: Int) {
        val view = visibleContentRow(position) ?: return
        contentAdapter.getView(position, view, contentList)
    }

    private fun visibleGroupRow(position: Int): View? {
        return visibleRow(groupsList, position, groups.size)
    }

    private fun visibleContentRow(position: Int): View? {
        return visibleRow(contentList, position, rows.size)
    }

    private fun visibleRow(list: ListView, position: Int, count: Int): View? {
        if (count <= 0 || position < list.firstVisiblePosition
            || position > list.lastVisiblePosition
        ) {
            return null
        }
        return list.getChildAt(position - list.firstVisiblePosition)
    }

    // MARK: - Элементы

    private fun buildList(adapter: BaseAdapter): ListView {
        return ListView(context).apply {
            divider = null
            dividerHeight = 0
            isFocusable = false
            setItemsCanFocus(false)
            setCacheColorHint(0)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            this.adapter = adapter
        }
    }

    private fun buildEmpty(): TextView {
        return TextView(context).apply {
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
    }

    private fun buildTab(textRes: Int): FilterTab {
        // Имя `strip`, а не `tab`: `tab` — свойство панели (номер вкладки).
        val strip = LinearLayout(context)
        strip.orientation = LinearLayout.VERTICAL
        val label = TextView(context).apply {
            setText(textRes)
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4f), 0, dp(4f))
        }
        strip.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val bar = View(context)
        bar.setBackgroundColor(UiTokens.ACCENT)
        strip.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(2f)))
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.rightMargin = dp(24f)
        tabsRow.addView(strip, params)
        return FilterTab(label, bar)
    }

    /**
     * Каркас строки списка: рамка фиксированной высоты и постоянная подсветка,
     * которая только показывается. Присвоение фона на каждое выделение заставило
     * бы строку просить раскладку, и список пересобирался бы при листании.
     */
    private fun buildRow(): FrameLayout {
        val wrapper = FrameLayout(context)
        wrapper.setPadding(dp(3f), dp(1f), dp(3f), dp(1f))
        wrapper.layoutParams = AbsListView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(ROW_HEIGHT_DP)
        )
        val highlight = View(context)
        highlight.tag = TAG_HIGHLIGHT
        highlight.background = UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW)
        highlight.visibility = View.INVISIBLE
        wrapper.addView(highlight, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val inner = LinearLayout(context)
        inner.tag = TAG_INNER
        inner.orientation = LinearLayout.HORIZONTAL
        inner.gravity = Gravity.CENTER_VERTICAL
        inner.setPadding(dp(16f), 0, dp(16f), 0)
        wrapper.addView(inner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return wrapper
    }

    private fun innerOf(wrapper: FrameLayout): LinearLayout? = wrapper.findViewWithTag(TAG_INNER)

    private fun highlightOf(wrapper: FrameLayout): View? = wrapper.findViewWithTag(TAG_HIGHLIGHT)

    private fun cardParams(): FrameLayout.LayoutParams {
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        params.leftMargin = dp(48f)
        params.rightMargin = dp(48f)
        params.topMargin = dp(32f)
        params.bottomMargin = dp(32f)
        return params
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Float): Int = UiTokens.dp(context, value)

    /**
     * Подпись канала для строки состава — только имя: отдельная цифра номера
     * из списков убрана, номер остаётся частью названия, если пришёл вместе с
     * ним.
     */
    private fun channelLabel(channel: TvApi.Channel): String {
        val name = channel.name
        return if (name.isNullOrEmpty()) "—" else name
    }

    // MARK: - Адаптеры

    /** Левая колонка: строки групп. Курсор виден только в активной колонке. */
    private inner class GroupsAdapter : BaseAdapter() {

        override fun getCount(): Int = groups.size

        override fun getItem(position: Int): Any? = null

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val wrapper = convertView as? FrameLayout ?: buildRow()
            val group = groups[position]
            val active = host.isGroupActive(group.id)
            val inner = innerOf(wrapper) ?: return wrapper
            if (inner.childCount == 0) {
                // В строке группы — только знак избранного и название: счётчики
                // состава и признак активности в тексте не повторяются, активная
                // группа показана золотой ★, выключенная — тонкой серой ☆.
                // TalkBack читает состояние из описания строки.
                val mark = TextView(context).apply {
                    tag = TAG_MARK
                    setTextColor(MainActivity.COLOR_FAV_DIM)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                }
                inner.addView(mark, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val label = TextView(context).apply {
                    tag = TAG_LABEL
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                }
                val labelParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                labelParams.leftMargin = dp(6f)
                inner.addView(label, labelParams)
            }
            val groupMark = inner.findViewWithTag<TextView>(TAG_MARK)
            groupMark.text = if (active) Favourites.STAR else Favourites.HOLLOW_STAR
            groupMark.setTextColor(if (active) UiTokens.FAVOURITE else MainActivity.COLOR_FAV_DIM)
            groupMark.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (active) 16f else 13f)
            val label = inner.findViewWithTag<TextView>(TAG_LABEL)
            label.text = group.name
            label.setTextColor(if (active) UiTokens.ACCENT else UiTokens.INK)
            wrapper.contentDescription = if (active) {
                group.name + ", " + context.getString(R.string.groups_active_state)
            } else {
                group.name
            }
            applyGroupSelection(position, wrapper)
            return wrapper
        }
    }

    /** Правая колонка: состав группы. Курсор виден только в активной колонке. */
    private inner class ContentAdapter : BaseAdapter() {

        override fun getCount(): Int = rows.size

        override fun getItem(position: Int): Any? = null

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val wrapper = convertView as? FrameLayout ?: buildRow()
            val row = rows[position]
            val inner = innerOf(wrapper) ?: return wrapper
            if (inner.childCount == 0) {
                // Звезда участника — перед названием, как номер канала в списке:
                // колонка фиксированной ширины, чтобы названия не разъезжались.
                val star = TextView(context).apply {
                    tag = TAG_MARK
                    // Пустая ☆ нейтральным серым и меньше активной ★: строка
                    // участника намекает на место избранного, но не отвлекает.
                    setTextColor(MainActivity.COLOR_FAV_DIM)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                }
                inner.addView(star, LinearLayout.LayoutParams(
                    dp(STAR_COLUMN_DP), ViewGroup.LayoutParams.WRAP_CONTENT))
                val label = TextView(context).apply {
                    tag = TAG_LABEL
                    // Без явного цвета подпись берёт системный серый: название
                    // передачи и канала должно читаться как основной текст,
                    // как в левой колонке групп.
                    setTextColor(UiTokens.INK)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                }
                inner.addView(label, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            // Отдельного знака эфира в списке больше нет: на идущий канал
            // (передачу) указывает курсор при первой сборке списка.
            val mark = inner.findViewWithTag<TextView>(TAG_MARK)
            mark.text = if (row.inside) Favourites.STAR else Favourites.HOLLOW_STAR
            mark.setTextColor(if (row.inside) UiTokens.FAVOURITE else MainActivity.COLOR_FAV_DIM)
            // Выключенная ☆ — тонкий контурный глиф, меньше активной ★ и
            // нейтрально серая: намёк, а не акцент.
            mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (row.inside) 16f else 13f)
            inner.findViewWithTag<TextView>(TAG_LABEL).text = row.label
            inner.findViewWithTag<TextView>(TAG_LABEL).setTextColor(UiTokens.INK)
            wrapper.contentDescription = row.label +
                    (if (row.inside) ", " + context.getString(R.string.groups_member_yes) else "") +
                    (if (row.current) ", " + context.getString(R.string.groups_now_playing) else "")
            applyContentSelection(position, wrapper)
            return wrapper
        }
    }

    // MARK: - Выделение строк

    /**
     * Показать или спрятать подсветку строки группы. Меняются только видимость
     * подсветки и состояние строки — раскладка не пересчитывается.
     */
    private fun applyGroupSelection(position: Int, wrapper: View?) {
        if (wrapper !is FrameLayout) {
            return
        }
        val selected = focusGroups && position == groupSelected
        highlightOf(wrapper)?.visibility =
            if (selected && position in groups.indices) View.VISIBLE else View.INVISIBLE
        wrapper.isSelected = selected
    }

    private fun applyContentSelection(position: Int, wrapper: View?) {
        if (wrapper !is FrameLayout) {
            return
        }
        val selected = !focusGroups && position == rowSelected
        highlightOf(wrapper)?.visibility =
            if (selected && position in rows.indices) View.VISIBLE else View.INVISIBLE
        wrapper.isSelected = selected
    }

    // MARK: - Константы

    companion object {
        /**
         * Порядок вкладок: первой — телепередачи, второй — каналы. `TAB_FIRST`
         * и `TAB_LAST` держатся отдельно, чтобы ←/→ не зависели от чисел:
         * перестановка вкладок не должна ломать границу переключения.
         */
        private const val TAB_PROGRAMMES = 0
        private const val TAB_CHANNELS = 1
        private const val TAB_FIRST = TAB_PROGRAMMES
        private const val TAB_LAST = TAB_CHANNELS

        /** Ширины колонок диалога: группы уже, контент шире. */
        private const val GROUPS_COLUMN_WEIGHT = 0.34f
        private const val CONTENT_COLUMN_WEIGHT = 0.66f

        /** Зазор между колонками, как у двухколоночного экрана доступности. */
        private const val COLUMN_GAP_DP = 14f

        /** Строки одной высоты: список не «прыгает» и прокрутка остаётся ровной. */
        private const val ROW_HEIGHT_DP = 58f

        /** Колонка звезды перед названием: широкая, чтобы знак не резался. */
        private const val STAR_COLUMN_DP = 22f

        /** Такт прокрутки курсора — тот же, что у списка каналов. */
        private const val SCROLL_MS = 140

        /** Окно, в котором OK сразу после входа в контент ничего не меняет. */
        private const val OK_AFTER_ENTER_MS = 450L

        private const val TAG_HIGHLIGHT = "highlight"
        private const val TAG_INNER = "inner"
        private const val TAG_LABEL = "label"
        private const val TAG_MARK = "mark"
    }
}
