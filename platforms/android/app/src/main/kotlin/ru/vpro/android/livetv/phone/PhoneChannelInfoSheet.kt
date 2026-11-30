// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.os.Build
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Шторка «О канале» мобильной версии.
 *
 * Каркас (затемнение, ручка, прокручиваемая карточка) строит экран через
 * `openSheet`; здесь только содержимое и правила его вёрстки.
 *
 * Почему панель переписана. Прежняя сетка 2×3 держала подписи в колонках
 * шириной 42 dp, взятых у строк списка: «ОБНОВЛЕНО» и «ДОРОЖКИ» при крупном
 * системном шрифте ломались посередине слова, а значение «тюнер ТВ ·
 * недоступен на телефоне» не влезало в ячейку — строки становились разной
 * высоты, и подпись прилипала к чужому значению. Теперь параметры — строки
 * списка во всю ширину карточки: колонка подписи считается по замеру
 * ([PhoneInfoFacts.labelColumnWidth]), значение переносится по словам с
 * межстрочным просветом, а строки разделены волоском.
 *
 * Что ещё изменилось по требованию владельца («переоформить, сделать более
 * современным, допускать переносы строк»):
 *  - шапка без колонок списка: номер канала — плитка 44 dp, название 20 sp в
 *    две строки, звезда и крестик — цели 44 dp; у названия вес, у кнопок
 *    фиксированная ширина, поэтому имя больше не упирается в крестик;
 *  - чипы собираются в строки по замеру, повтор «ТВ» рядом с «ТВ» снимается
 *    ([PhoneInfoFacts.chips]);
 *  - передача идёт карточкой с мелкой строкой «СЕЙЧАС · 23:17–23:17 · до
 *    конца 35 мин» и названием под ней: метка больше не стоит отдельной
 *    колонкой 42 dp, где слово «СЕЙЧАС» ломалось на две строки;
 *  - подвал без «О программе и игре» и без кнопки «Закрыть»: шторка — про
 *    канал, а не про приложение, и закрывается крестиком в шапке, тапом по
 *    затемнению или кнопкой «Назад».
 *
 * Автор: SnowCat.
 */
internal class PhoneChannelInfoSheet(private val host: Host) {

    // MARK: - Контур

    /** Что шторка просит у экрана. Решения принимает [PhoneActivity]. */
    interface Host {
        /** Контекст для ресурсов и размеров. */
        fun panelContext(): Context

        /** Ландшафтная ли сейчас раскладка. */
        fun panelLandscape(): Boolean

        /** Боковые отступы содержимого — те же, что у ленты программы. */
        fun panelSidePadding(): Int

        /** Ширина карточки шторки, px: по ней раскладываются чипы. */
        fun panelSheetWidth(): Int

        /** Переключает избранное канала; результат возвращается в [refreshFavourite]. */
        fun onInfoFavourite(name: String)

        /** Закрывает шторку (крестик, затемнение, «Назад»). */
        fun onInfoClose()
    }

    /** Параметр канала: подпись и значение. Обе строки готовы к показу. */
    class Fact(
        @JvmField val label: String,
        @JvmField val value: String
    )

    /** Всё, что шторка показывает за один кадр. */
    class Content(
        @JvmField val number: String,
        @JvmField val name: String,
        /** Вид службы: «ТЕЛЕВИДЕНИЕ» или «ЦИФРОВОЕ РАДИО». */
        @JvmField val service: String,
        /** Источник данных: «ТВ», «IPTV-ORG», «ДЕМО» или многоточие. */
        @JvmField val source: String,
        @JvmField val sourceColor: Int,
        @JvmField val favourite: Boolean,
        /** Метка идущей передачи и её поля; пустое название — блока нет. */
        @JvmField val nowLabel: String,
        @JvmField val nowTitle: String,
        @JvmField val nowMeta: String,
        @JvmField val nextLabel: String,
        @JvmField val nextTitle: String,
        @JvmField val nextMeta: String,
        @JvmField val facts: List<Fact>,
        /** Описание канала; пустая строка — блока нет. */
        @JvmField val description: String,
        @JvmField val descriptionLabel: String,
        @JvmField val footer: String,
        @JvmField val favouriteAdd: String,
        @JvmField val favouriteRemove: String
    )

    // MARK: - Свойства

    private val context: Context = host.panelContext()

    private var starView: TextView? = null
    private var favouriteAdd = ""
    private var favouriteRemove = ""

    // MARK: - Сборка

    /** Собирает содержимое шторки. */
    fun build(content: Content): LinearLayout {
        favouriteAdd = content.favouriteAdd
        favouriteRemove = content.favouriteRemove

        val root = LinearLayout(context)
        root.orientation = LinearLayout.VERTICAL
        val side = host.panelSidePadding()
        root.setPadding(side, PhoneUi.dp(context, if (host.panelLandscape()) 20f else 10f),
            side, PhoneUi.dp(context, 16f))

        root.addView(buildHeader(content), matchWrap())
        buildChips(content)?.let { root.addView(it, spaced(10f)) }
        buildProgram(content)?.let { root.addView(it, spaced(14f)) }
        if (content.facts.isNotEmpty()) root.addView(buildFacts(content), spaced(14f))
        if (!TextUtils.isEmpty(content.description)) {
            root.addView(buildDescriptionLabel(content), spaced(16f))
            root.addView(buildDescriptionText(content), spaced(6f))
        }
        root.addView(buildFooter(content), spaced(16f))
        return root
    }

    /** Обновляет звезду: избранное могли переключить на телевизоре. */
    fun refreshFavourite(favourite: Boolean) {
        val star = starView ?: return
        paintStar(star, favourite)
    }

    // MARK: - Шапка

    private fun buildHeader(content: Content): LinearLayout {
        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL

        // Номер канала — плитка: акцентная заливка и тонкая обводка читаются
        // как знак, а не как отдельная кнопка.
        val badge = PhoneUi.text(context, content.number, 13f, PhoneUi.ACCENT, true)
        badge.gravity = Gravity.CENTER
        badge.background = PhoneUi.stroke(context, UiTheme.State.accentSoft,
            UiTheme.Line.accentStroke, 1f, 12f)
        header.addView(badge, PhoneUi.linear(PhoneUi.dp(context, 44f), PhoneUi.dp(context, 44f)))

        // Название в две строки и с весом: кнопки справа фиксированы, поэтому
        // длинное имя переносится, а не упирается в крестик.
        val name = PhoneUi.text(context, content.name, 20f, PhoneUi.INK, true)
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        name.setLineSpacing(PhoneUi.dp(context, 2f).toFloat(), 1f)
        val nameParams = PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        nameParams.leftMargin = PhoneUi.dp(context, 12f)
        header.addView(name, nameParams)

        val star = PhoneUi.text(context, "\u2606", 18f, PhoneUi.DIM, false)
        star.gravity = Gravity.CENTER
        star.background = PhoneUi.rippleOnDark(context,
            PhoneUi.rounded(context, UiTheme.transparent, 22f), UiTheme.State.favPressed)
        star.isClickable = true
        star.isFocusable = true
        paintStar(star, content.favourite)
        star.setOnClickListener { host.onInfoFavourite(content.name) }
        starView = star
        val starParams = PhoneUi.linear(PhoneUi.dp(context, 44f), PhoneUi.dp(context, 44f))
        starParams.leftMargin = PhoneUi.dp(context, 4f)
        header.addView(star, starParams)

        val close = PhoneUi.text(context, "\u00D7", 22f, PhoneUi.MUTED, false)
        close.gravity = Gravity.CENTER
        // Подпись для TalkBack — из словаря, а не из подписи удалённой кнопки:
        // крестик остался единственным способом закрыть шторку, и он обязан
        // называться.
        close.contentDescription = context.getString(R.string.phone_info_close)
        close.background = PhoneUi.ripple(context, PhoneUi.rounded(context, UiTheme.transparent, 22f))
        close.isClickable = true
        close.isFocusable = true
        close.setOnClickListener { host.onInfoClose() }
        header.addView(close, PhoneUi.linear(PhoneUi.dp(context, 44f), PhoneUi.dp(context, 44f)))
        return header
    }

    /** Знак звезды: цвет и подпись TalkBack живут в одном месте. */
    private fun paintStar(star: TextView, favourite: Boolean) {
        star.text = if (favourite) "\u2605" else "\u2606"
        star.setTextColor(if (favourite) PhoneUi.FAVOURITE else PhoneUi.alphaColor(PhoneUi.DIM, 0.55f))
        star.contentDescription = if (favourite) favouriteRemove else favouriteAdd
    }

    // MARK: - Чипы

    /**
     * Чипы службы и источника, собранные в строки по замеру: узкий экран и
     * крупный шрифт переносят набор целиком, а не режут слово чипа.
     */
    private fun buildChips(content: Content): LinearLayout? {
        val labels = PhoneInfoFacts.chips(content.service, content.source)
        if (labels.isEmpty()) return null
        val available = host.panelSheetWidth() - 2 * host.panelSidePadding()
        val block = LinearLayout(context)
        block.orientation = LinearLayout.VERTICAL
        var line: LinearLayout? = null
        var used = 0
        for (index in labels.indices) {
            val chip = PhoneUi.chip(context, labels[index],
                if (index == 0) PhoneUi.ACCENT else content.sourceColor,
                if (index == 0) UiTheme.State.accentSoft else UiTheme.Surface.ghost, 9f)
            chip.maxLines = 1
            val gap = if (used > 0) PhoneUi.dp(context, 6f) else 0
            val width = measuredWidth(chip) + gap
            if (line == null || used + width > available) {
                val next = LinearLayout(context)
                next.orientation = LinearLayout.HORIZONTAL
                next.gravity = Gravity.CENTER_VERTICAL
                val params = matchWrap()
                if (line != null) params.topMargin = PhoneUi.dp(context, 6f)
                block.addView(next, params)
                line = next
                used = 0
            }
            val params = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (used > 0) params.leftMargin = PhoneUi.dp(context, 6f)
            line.addView(chip, params)
            used += width
        }
        return block
    }

    // MARK: - Передача

    /**
     * Карточка передачи: «СЕЙЧАС · 23:17–23:17 · до конца 35 мин» одной мелкой
     * строкой и название под ней. Метка в отдельной колонке не стоит — именно
     * её слово ломалось на две строки.
     */
    private fun buildProgram(content: Content): LinearLayout? {
        val hasNow = !TextUtils.isEmpty(content.nowTitle)
        val hasNext = !TextUtils.isEmpty(content.nextTitle)
        if (!hasNow && !hasNext) return null
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = PhoneUi.rounded(context, UiTheme.Surface.ghostSoft, 16f)
        card.setPadding(PhoneUi.dp(context, 14f), PhoneUi.dp(context, 12f),
            PhoneUi.dp(context, 14f), PhoneUi.dp(context, 12f))
        if (hasNow) addProgramBlock(card, content.nowLabel, content.nowTitle, content.nowMeta, PhoneUi.ACCENT)
        if (hasNow && hasNext) card.addView(PhoneUi.hairline(context), spaced(10f))
        if (hasNext) addProgramBlock(card, content.nextLabel, content.nextTitle, content.nextMeta, PhoneUi.MUTED)
        return card
    }

    private fun addProgramBlock(parent: LinearLayout, label: String, title: String, meta: String, labelColor: Int) {
        // Строка метки: метка, время и остаток стоят подряд и переносятся
        // вместе — при крупном шрифте это одна короткая строка, а не обрезка.
        val line = LinearLayout(context)
        line.orientation = LinearLayout.HORIZONTAL
        line.gravity = Gravity.CENTER_VERTICAL
        val tag = PhoneUi.text(context, label, 9.5f, labelColor, true)
        tag.letterSpacing = 0.10f
        line.addView(tag, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (!TextUtils.isEmpty(meta)) {
            val metaView = PhoneUi.text(context, meta, 10.5f, PhoneUi.DIM, false)
            metaView.setLineSpacing(PhoneUi.dp(context, 1f).toFloat(), 1f)
            val metaParams = PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            metaParams.leftMargin = PhoneUi.dp(context, 8f)
            line.addView(metaView, metaParams)
        }
        parent.addView(line, matchWrap())
        val titleView = PhoneUi.text(context, title, 14.5f, PhoneUi.INK, true)
        titleView.maxLines = 2
        titleView.setLineSpacing(PhoneUi.dp(context, 2f).toFloat(), 1f)
        // Просвет между меткой и названием: без него строка метки читалась
        // частью названия передачи.
        parent.addView(titleView, spaced(6f))
    }

    // MARK: - Параметры

    /**
     * Параметры канала: строки во всю ширину карточки, подпись слева, значение
     * справа с переносом по словам. Колонка подписи — по замеру.
     */
    private fun buildFacts(content: Content): LinearLayout {
        val labelWidths = IntArray(content.facts.size) { index ->
            measuredLabelWidth(content.facts[index].label)
        }
        val column = PhoneInfoFacts.labelColumnWidth(
            labelWidths,
            PhoneUi.dp(context, PhoneInfoFacts.MIN_LABEL_COLUMN_DP.toFloat()),
            PhoneUi.dp(context, PhoneInfoFacts.MAX_LABEL_COLUMN_DP.toFloat()),
            PhoneUi.dp(context, PhoneInfoFacts.LABEL_GAP_DP.toFloat())
        )
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = PhoneUi.rounded(context, UiTheme.Surface.ghostSoft, 16f)
        card.setPadding(PhoneUi.dp(context, 14f), PhoneUi.dp(context, 2f),
            PhoneUi.dp(context, 14f), PhoneUi.dp(context, 2f))
        content.facts.forEachIndexed { index, fact ->
            if (index > 0) card.addView(PhoneUi.hairline(context), matchWrap())
            val row = LinearLayout(context)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.TOP
            row.setPadding(0, PhoneUi.dp(context, 11f), 0, PhoneUi.dp(context, 11f))
            val label = PhoneUi.text(context, fact.label, 9.5f, PhoneUi.MUTED, true)
            label.letterSpacing = 0.08f
            label.maxLines = 2
            highQualityBreaks(label)
            label.setLineSpacing(PhoneUi.dp(context, 1f).toFloat(), 1f)
            row.addView(label, PhoneUi.linear(column, ViewGroup.LayoutParams.WRAP_CONTENT))
            val value = PhoneUi.text(context, fact.value, 12.5f, PhoneUi.INK, false)
            value.setLineSpacing(PhoneUi.dp(context, 2f).toFloat(), 1f)
            highQualityBreaks(value)
            row.addView(value, PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(row, matchWrap())
        }
        return card
    }

    // MARK: - Описание

    private fun buildDescriptionLabel(content: Content): TextView =
        PhoneUi.label(context, content.descriptionLabel, PhoneUi.ACCENT)

    private fun buildDescriptionText(content: Content): TextView {
        val text = PhoneUi.text(context, content.description, 12.5f, PhoneUi.MUTED, false)
        text.setLineSpacing(PhoneUi.dp(context, 3f).toFloat(), 1f)
        highQualityBreaks(text)
        return text
    }

    // MARK: - Подвал

    private fun buildFooter(content: Content): TextView {
        val footer = PhoneUi.text(context, content.footer, 10.5f, PhoneUi.DIM, false)
        footer.setLineSpacing(PhoneUi.dp(context, 2f).toFloat(), 1f)
        return footer
    }

    /**
     * Перенос по словам без «рваных» строк. Стратегия появилась в Android 6
     * (API 23), а minSdk приложения — 21: обращение к полю на старом телефоне
     * уронило бы экран, поэтому качественный перенос включается только там,
     * где он есть, а на старых системах остаётся обычный.
     */
    private fun highQualityBreaks(view: TextView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            view.breakStrategy = Layout.BREAK_STRATEGY_HIGH_QUALITY
        }
    }

    // MARK: - Мелочи вёрстки

    private fun matchWrap(): LinearLayout.LayoutParams =
        PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun spaced(topDp: Float): LinearLayout.LayoutParams {
        val params = matchWrap()
        params.topMargin = PhoneUi.dp(context, topDp)
        return params
    }

    /** Ширина вида по содержимому: нужна, чтобы разложить чипы по строкам. */
    private fun measuredWidth(view: View): Int {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return view.measuredWidth
    }

    /** Ширина подписи параметра тем же кеглем и разрядкой, что у строки. */
    private fun measuredLabelWidth(label: String): Int {
        val view = PhoneUi.text(context, label, 9.5f, PhoneUi.MUTED, true)
        view.letterSpacing = 0.08f
        view.maxLines = 2
        return measuredWidth(view)
    }
}
