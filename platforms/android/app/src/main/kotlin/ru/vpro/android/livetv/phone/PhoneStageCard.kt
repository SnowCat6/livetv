// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Карточка эфира телефона: тот же состав, что рисует экран канала телевизора
 * (`ChannelStageView.drawTexts`), но собранный из обычных видов под сенсор и
 * под вертикальный или широкий кадр.
 *
 * Порядок повторяет телевизор: чип режима, номер и название канала, подпись
 * «сейчас в эфире», идущая передача, следующая. Анимированная иконка справа не
 * воспроизведена намеренно: на телефоне нет аппаратного видеослоя, а риски,
 * волна и частицы читались бы как украшение вместо состояния. Состояние
 * передают цвет подписей и чип — ровно как на телевизоре при плохом сигнале.
 *
 * Звёзды избранного здесь не текст, а отдельные цели нажатия по 48 dp: на
 * телевизоре звезда ставится долгим OK и подмешивается в подпись канала, а
 * касание пальца не различает долгое и короткое, поэтому у канала и у передачи
 * своя кнопка.
 *
 * Класс знает только про карточку: данные и связку он не читает, значения
 * приходят одним вызовом [bind]. Экран канала и список каналов на одном экране
 * остаются двумя независимыми кирпичами.
 */
internal class PhoneStageCard(
    private val context: Context,
    private val landscape: Boolean,
    private val host: Host
) {

    // MARK: - Вложенные типы

    /** Что делает экран-хозяин: два действия звезды. */
    interface Host {
        fun onStageChannelFavourite(name: String)
        fun onStageProgramFavourite(title: String)
    }

    /** Всё, что карточка показывает за один кадр. */
    class Content(
        /** Канал выбран: без канала поля пустые, звезда недоступна. */
        @JvmField val hasChannel: Boolean,
        @JvmField val number: String,
        @JvmField val name: String,
        @JvmField val radio: Boolean,
        /** Признак беды: телевизор сообщает потерю сигнала или экран проблемы. */
        @JvmField val signalError: Boolean,
        @JvmField val programNow: String,
        @JvmField val timeRange: String,
        @JvmField val remain: String,
        @JvmField val nextLine: String,
        @JvmField val channelFavourite: Boolean,
        @JvmField val programFavourite: Boolean,
        /**
         * Передача известна: звезда телепередачи показывается только тогда,
         * когда есть что отмечать. Без передачи звёзд не видно вовсе, а не
         * приглушённые: отмечать нечего, и цель только шумит.
         */
        @JvmField val programKnown: Boolean
    )

    // MARK: - Свойства

    /** Цель нажатия звезды, px: 48 dp — нижняя граница доступности для пальца. */
    private val starTouch: Int = PhoneUi.dp(context, 48f)

    /** Готовое содержимое карточки: кладётся поверх рисунка заставки и затемнения. */
    @JvmField val view: LinearLayout

    /** Правый край верхней полосы: сюда экран кладёт чип связки. */
    @JvmField val trailing: LinearLayout
    private val modeChip: TextView
    private val numberText: TextView
    private val nameText: TextView
    private val channelStar: TextView
    private val nowTime: TextView
    private val remainText: TextView
    private val programText: TextView
    private val programStar: TextView
    private val nextText: TextView

    /** Название канала и идущей передачи, снятые на последнем кадре. */
    private var channelName = ""
    private var programTitle = ""

    /** Пустая ли сейчас передача: по ней звезда передачи уходит в неактивное состояние. */
    private var programStarOn = false

    // MARK: - Инициализация

    init {
        view = LinearLayout(context)
        view.orientation = LinearLayout.VERTICAL
        view.gravity = if (landscape) Gravity.START else Gravity.CENTER_HORIZONTAL
        val pad = PhoneUi.dp(context, if (landscape) 20f else 18f)
        view.setPadding(pad, pad, pad, PhoneUi.dp(context, if (landscape) 12f else 14f))
        // Фиксированной высоты нет: карточка ровно столько, сколько занимает
        // текст. Название передачи вмещается в две строки, и карточка вырастает
        // на них сама — в портрете вместе со списком, в ландшафте хозяин
        // подставляет ей всю левую половину.

        // Верхняя полоса: режим эфира и чип связки.
        //
        // Красной точки перед чипом нет: она стояла второй такой же точкой
        // рядом с точкой эфира в wordmark `LiveTV` в шапке, и два одинаковых
        // маркера на одном экране читались как случайное дублирование.
        // Состояние эфира несут сам чип режима и цвет подписей, поэтому
        // маркер здесь не нужен; чип начинается с левого края карточки —
        // на одной вертикали с названием канала под ним.
        val topRow = LinearLayout(context)
        topRow.orientation = LinearLayout.HORIZONTAL
        topRow.gravity = Gravity.CENTER_VERTICAL
        val modeParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        modeChip = PhoneUi.text(context, "", 9f, PhoneUi.SIGNAL, true)
        modeChip.setPadding(PhoneUi.dp(context, 9f), PhoneUi.dp(context, 4f),
            PhoneUi.dp(context, 10f), PhoneUi.dp(context, 4f))
        modeChip.background = PhoneUi.rounded(context, UiTheme.State.signalSoft, 20f)
        topRow.addView(modeChip, modeParams)
        // Разделитель с весом: высота 0, как во всех рядах мобильного
        // интерфейса. Под WRAP_CONTENT обычный View раздувается на всю
        // доступную высоту и съедает место остальным строкам карточки.
        topRow.addView(View(context), PhoneUi.linear(0, 0, 1f))
        trailing = LinearLayout(context)
        trailing.orientation = LinearLayout.HORIZONTAL
        trailing.gravity = Gravity.CENTER_VERTICAL
        topRow.addView(trailing, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(topRow, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        // Номер канала — отдельной строкой, как подпись над названием на
        // телевизоре; разрежение букв держит его служебным, а не заголовком.
        numberText = PhoneUi.text(context, "", 12.5f, PhoneUi.ACCENT, true)
        numberText.letterSpacing = 0.14f
        val numberParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        numberParams.topMargin = PhoneUi.dp(context, if (landscape) 8f else 12f)
        view.addView(numberText, numberParams)

        // Название канала и его звезда: на телевизоре звезда идёт сразу за
        // именем, здесь — в той же строке, но как самостоятельная цель.
        val nameRow = LinearLayout(context)
        nameRow.orientation = LinearLayout.HORIZONTAL
        nameRow.gravity = Gravity.CENTER_VERTICAL
        // Базовые линии в ряду не выравниваем: звезда — глиф по центру цели
        // 48 dp, и её базовая линия лежит ниже базовой линии названия. Без
        // этого знака название канала уезжало вниз на разницу базовых линий.
        nameRow.isBaselineAligned = false
        // Название канала — главный заголовок карточки, как 36 sp на
        // телевизоре, но в половину экрана ландшафта оно влезает только 25 sp.
        nameText = PhoneUi.text(context, "", 25f, PhoneUi.INK, true)
        nameText.maxLines = 2
        nameText.ellipsize = TextUtils.TruncateAt.END
        nameRow.addView(nameText, PhoneUi.linear(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        channelStar = starButton(R.string.info_fav_add)
        channelStar.setOnClickListener {
            if (!TextUtils.isEmpty(channelName)) host.onStageChannelFavourite(channelName)
        }
        nameRow.addView(channelStar, PhoneUi.linear(starTouch, starTouch))
        val nameParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        nameParams.topMargin = PhoneUi.dp(context, 2f)
        view.addView(nameRow, nameParams)

        // Подпись «сейчас в эфире» и время с остатком — одна строка: на
        // телевизоре под ним только название передачи, место здесь дороже.
        val nowRow = LinearLayout(context)
        nowRow.orientation = LinearLayout.HORIZONTAL
        nowRow.gravity = Gravity.CENTER_VERTICAL
        nowRow.addView(PhoneUi.label(context,
            context.getString(R.string.stage_now_playing), PhoneUi.MUTED),
            PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        // Разделителя с весом здесь нет: остаток сам тянется на всё
        // свободное место и прижимается к правому краю карточки.
        nowTime = PhoneUi.text(context, "", 10.5f, PhoneUi.DIM, false)
        nowTime.setSingleLine(true)
        nowTime.ellipsize = TextUtils.TruncateAt.END
        // Между подписью и временем всегда остаётся зазор: в ландшафте строка
        // почти заполняет карточку, и без отступа время прилипает к подписи.
        val nowTimeParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        nowTimeParams.leftMargin = PhoneUi.dp(context, 8f)
        nowRow.addView(nowTime, nowTimeParams)
        remainText = PhoneUi.text(context, "", 10.5f, PhoneUi.ACCENT, true)
        remainText.gravity = Gravity.END
        remainText.setSingleLine(true)
        remainText.ellipsize = TextUtils.TruncateAt.END
        // Остаток занимает всё, что осталось после подписи и времени: в
        // ландшафте карточка широкая, но не резиновая, и без веса последняя
        // подпись обрезалась по краю без многоточия («До конца 59 ми»).
        val remainParams = PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        remainParams.leftMargin = PhoneUi.dp(context, 7f)
        nowRow.addView(remainText, remainParams)
        val nowRowParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        nowRowParams.topMargin = PhoneUi.dp(context, if (landscape) 8f else 12f)
        view.addView(nowRow, nowRowParams)

        // Идущая передача — самый крупный блок после названия, как на
        // телевизоре (21 sp), и своя звезда избранного справа.
        val programRow = LinearLayout(context)
        programRow.orientation = LinearLayout.HORIZONTAL
        programRow.gravity = Gravity.TOP
        // То же, что в ряду названия: базовая линия тонкой звёздочки в цели
        // 48 dp гораздо ниже первой строки текста, и ряд сдвигал название передачи
        // вниз — вторая строка наползала на строку «Далее».
        programRow.isBaselineAligned = false
        programText = PhoneUi.text(context, "",
            if (landscape) 17f else 19f, PhoneUi.INK, false)
        programText.maxLines = 2
        programText.ellipsize = TextUtils.TruncateAt.END
        programText.setLineSpacing(0f, 1.06f)
        programRow.addView(programText, PhoneUi.linear(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        programStar = starButton(R.string.phone_prog_fav_add_cd)
        programStar.setOnClickListener {
            if (programStarOn) host.onStageProgramFavourite(programTitle)
        }
        programRow.addView(programStar, PhoneUi.linear(starTouch, starTouch))
        val programParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        programParams.topMargin = PhoneUi.dp(context, 4f)
        view.addView(programRow, programParams)

        // Полосы хода передачи здесь нет: на телевизоре её тоже нет, а на
        // телефоне остаток уже подписан словами («До конца … мин»), и полоса
        // только повторяла бы то же самое.
        nextText = PhoneUi.text(context, "", 11.5f, PhoneUi.DIM, false)
        nextText.setSingleLine(true)
        nextText.ellipsize = TextUtils.TruncateAt.END
        val nextParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        nextParams.topMargin = PhoneUi.dp(context, if (landscape) 6f else 8f)
        view.addView(nextText, nextParams)
    }

    // MARK: - Публичные методы

    /** Один кадр экрана канала: тексты, цвета состояния и обе звезды. */
    fun bind(content: Content) {
        channelName = content.name
        programTitle = content.programNow

        // Чип режима: экран проблемы на телевизоре относится к телевидению,
        // поэтому «РАДИО» появляется только на настоящем радиоканале.
        if (content.radio) {
            modeChip.setText(R.string.stage_mode_radio)
            modeChip.setTextColor(PhoneUi.ACCENT)
            modeChip.background = PhoneUi.rounded(context, UiTheme.State.accentSoft, 20f)
        } else {
            modeChip.setText(R.string.stage_mode_tv)
            modeChip.setTextColor(PhoneUi.SIGNAL)
            modeChip.background = PhoneUi.rounded(context, UiTheme.State.signalSoft, 20f)
        }

        numberText.text = content.number
        nameText.text = if (TextUtils.isEmpty(content.name))
            context.getString(R.string.channel_not_selected)
        else
            content.name
        programText.text = if (TextUtils.isEmpty(content.programNow))
            context.getString(R.string.stage_no_program)
        else
            content.programNow
        nowTime.text = content.timeRange
        remainText.text = content.remain
        nextText.text = content.nextLine

        // Цвет подписей повторяет телевизор: при потере сигнала номер и
        // название уходят в красный, всё остальное остаётся обычным.
        numberText.setTextColor(if (content.signalError) PhoneUi.LIVE else PhoneUi.ACCENT)
        nameText.setTextColor(if (content.signalError) PhoneUi.LIVE else PhoneUi.INK)

        paintStar(channelStar, content.channelFavourite, R.string.info_fav_add,
            R.string.info_fav_remove)
        channelStar.alpha = if (content.hasChannel) 1f else 0.4f

        // Звезда телепередачи живёт только вместе с передачей: без данных о
        // программе отмечать нечего, и цели не видно вовсе, а не приглушённой.
        programStarOn = content.hasChannel && content.programKnown
        programStar.visibility = if (programStarOn) View.VISIBLE else View.GONE
        if (programStarOn) {
            paintStar(programStar, content.programFavourite,
                R.string.phone_prog_fav_add_cd, R.string.phone_prog_fav_remove_cd)
        }
    }

    /**
     * Ландшафт: карточка стоит в половине экрана и не может расти вниз. Если
     * двух строк названия передачи в доступную высоту не входит, оставляем одну
     * — строка «Далее» и кнопки должны оставаться на экране, а не уходить за
     * его край. Портрет метод не трогает: там карточка растёт вместе со
     * списком и обе строки помещаются всегда.
     */
    fun fitToAvailableHeight(availablePx: Int) {
        if (availablePx <= 0 || programText.maxLines != 2) return
        val width = if (view.measuredWidth > 0) view.measuredWidth else return
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (view.measuredHeight <= availablePx) return
        // Двух строк не хватает — режем до одной и пересобираем ряд.
        programText.maxLines = 1
        view.requestLayout()
    }

    // MARK: - Приватные методы

    /** Кнопка звезды: глиф по центру цели 48 dp, без видимого корпуса. */
    private fun starButton(descriptionRes: Int): TextView {
        val star = PhoneUi.text(context, "\u2606", 19f,
            PhoneUi.alphaColor(PhoneUi.DIM, 0.45f), false)
        star.gravity = Gravity.CENTER
        star.background = PhoneUi.ripple(context,
            PhoneUi.rounded(context, UiTheme.transparent, 22f))
        star.contentDescription = context.getString(descriptionRes)
        return star
    }

    /**
     * Вид звезды: золотая ★ у избранного, тонкий ☆ у обычного. Тот же приём,
     * что в списках каналов, поэтому звезда на карточке и в списке читается
     * одним знаком.
     */
    private fun paintStar(star: TextView, favourite: Boolean,
                          addRes: Int, removeRes: Int) {
        star.text = if (favourite) "\u2605" else "\u2606"
        star.setTextColor(if (favourite) PhoneUi.FAVOURITE
        else PhoneUi.alphaColor(PhoneUi.DIM, 0.45f))
        star.contentDescription = context.getString(
            if (favourite) removeRes else addRes
        )
    }
}
