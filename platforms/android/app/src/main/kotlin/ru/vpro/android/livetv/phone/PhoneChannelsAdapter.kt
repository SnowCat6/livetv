// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Список каналов мобильной версии: название и текущая передача — всё в одну
 * строку фиксированной высоты. Одиночной цифры номера в строке нет: номер
 * остаётся частью названия, если пришёл вместе с ним, а строка начинается
 * сразу с имени и занимает всю ширину. Полосок прогресса нет: в длинном
 * списке они только шумят. Выделение — цветом и тонкой полосой, геометрия
 * строки не меняется.
 *
 * `favouriteStars` — рисовать ли звезду избранного в начале строки. На экране
 * эфира списка касаются только для выбора канала, а отметка живёт в карточке,
 * поэтому там колонок звезды нет вовсе: пустая колонка читалась бы как
 * пропавший знак, а не как осознанный состав строки.
 */
internal class PhoneChannelsAdapter(
    private val context: Context,
    private val data: PhoneData,
    private val host: Host,
    private val favouriteStars: Boolean = true
) : BaseAdapter() {

    // MARK: - Вложенные типы

    interface Host {
        fun onChannelSelected(channel: TvApi.Channel)
        fun onChannelFavouriteToggled(channel: TvApi.Channel)
        fun isChannelFavourite(channel: TvApi.Channel): Boolean
        fun isChannelSignalError(channel: TvApi.Channel): Boolean
        fun selectedChannelId(): Long
    }

    private class Holder {
        lateinit var root: View
        lateinit var bar: View
        lateinit var name: TextView
        lateinit var radio: TextView
        lateinit var line: TextView
        lateinit var star: TextView
    }

    // MARK: - Свойства

    private val normalBackground: Drawable = PhoneUi.ripple(context,
        PhoneUi.rounded(context, UiTheme.transparent, 12f))
    private val selectedBackground: Drawable = PhoneUi.ripple(context,
        PhoneUi.rounded(context, PhoneUi.SELECTED, 12f))
    private val radioLabel: String = context.getString(R.string.phone_radio_label)

    /** Цвет неактивной звезды: тусклее подписей, чтобы колонка не шумела. */
    private val starIdle: Int = PhoneUi.alphaColor(PhoneUi.DIM, 0.45f)

    private var items: List<TvApi.Channel> = emptyList()

    // MARK: - Данные

    fun setItems(channels: List<TvApi.Channel>?) {
        items = channels?.toList() ?: emptyList()
        notifyDataSetChanged()
    }

    fun items(): List<TvApi.Channel> = items

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): TvApi.Channel = items[position]

    override fun getItemId(position: Int): Long = items[position].id

    // MARK: - Строки

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val holder: Holder
        val view: View
        if (convertView == null) {
            holder = createHolder()
            view = holder.root
        } else {
            holder = convertView.tag as Holder
            view = convertView
        }
        val channel = getItem(position)
        val now = System.currentTimeMillis()
        val selected = channel.id == host.selectedChannelId()
        val favourite = host.isChannelFavourite(channel)
        val signalError = host.isChannelSignalError(channel)
        view.background = if (selected) selectedBackground else normalBackground
        holder.bar.visibility = if (selected) View.VISIBLE else View.INVISIBLE
        // Номера канала отдельной колонкой нет: цифра остаётся только в
        // названии, а строка начинается сразу с него — на всю ширину.
        holder.name.text = channel.name
        // Выбранная строка помечена фоном и полосой — шрифт не утолщаем,
        // чтобы список не «плясал» и не резал длинные названия.
        holder.name.setTextColor(if (signalError) PhoneUi.LIVE else PhoneUi.INK)
        val radio = channel.serviceType.endsWith("AUDIO")
        holder.radio.visibility = if (radio) View.VISIBLE else View.GONE
        holder.radio.text = radioLabel

        val program = data.programNow(channel.id, now)
        holder.line.text = if (program == null) {
            context.getString(R.string.stage_no_program)
        } else {
            PhoneText.nowLine(context, data, channel, now)
        }
        holder.line.setTextColor(if (selected) PhoneUi.MUTED else PhoneUi.DIM)

        if (favouriteStars) {
            holder.star.text = if (favourite) "\u2605" else "\u2606"
            holder.star.setTextColor(if (favourite) PhoneUi.FAVOURITE else starIdle)
            // Выключенная ☆ — тонкий контурный глиф, чуть меньше активной ★:
            // намёк на место избранного, а не акцент.
            holder.star.textSize = if (favourite) 18f else 15f
            holder.star.contentDescription = context.getString(
                if (favourite) R.string.info_fav_remove else R.string.info_fav_add
            )
        }

        view.contentDescription = PhoneText.channelLabel(channel) +
                ". " + holder.line.text
        view.setOnClickListener { host.onChannelSelected(channel) }
        if (favouriteStars) holder.star.setOnClickListener { host.onChannelFavouriteToggled(channel) }
        return view
    }

    // MARK: - Создание строки

    private fun createHolder(): Holder {
        val holder = Holder()
        val root = LinearLayout(context)
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        // Высота фиксирована: список не «прыгает» при разной длине названий.
        root.layoutParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            PhoneUi.dp(context, 64f))
        root.setPadding(PhoneUi.dp(context, 2f), 0,
            PhoneUi.dp(context, 4f), 0)

        // Колонки знака в строке нет: одиночная цифра канала из списков убрана,
        // она остаётся частью названия, а пустая колонка перед именем читалась
        // бы как пропавший знак. Название и передача под ним занимают всю
        // ширину строки.
        val leading = PhoneUi.rowLeading(context, root, 26f, 18f, starIdle,
            signColumn = false)
        holder.bar = leading.bar
        holder.star = leading.star
        // Без звезды колонка не остаётся пустой нишей: строка съезжает к
        // левому краю, как список, где знака никогда не было.
        if (!favouriteStars) holder.star.visibility = View.GONE

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        val columnParams = PhoneUi.linear(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        // Без звезды название начиналось сразу за акцентной чертой и читалось
        // приклеенным к индикатору: черта отмечает строку, но не должна
        // упираться в текст. Небольшой отступ отделяет подпись от индикатора —
        // ровно там, где раньше стояла колонка звезды.
        if (!favouriteStars) {
            columnParams.leftMargin = PhoneUi.dp(context, LeadingGapDp)
        }
        root.addView(column, columnParams)

        val titleRow = LinearLayout(context)
        titleRow.orientation = LinearLayout.HORIZONTAL
        titleRow.gravity = Gravity.CENTER_VERTICAL
        column.addView(titleRow, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        holder.name = PhoneUi.text(context, "", 16f, PhoneUi.INK, false)
        holder.name.isSingleLine = true
        holder.name.ellipsize = TextUtils.TruncateAt.END
        titleRow.addView(holder.name, PhoneUi.linear(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        holder.radio = PhoneUi.chip(context, radioLabel, PhoneUi.ACCENT,
            UiTheme.State.accentSoft, 9f)
        val radioParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        radioParams.leftMargin = PhoneUi.dp(context, 6f)
        titleRow.addView(holder.radio, radioParams)

        holder.line = PhoneUi.text(context, "", 11f, PhoneUi.DIM, false)
        holder.line.isSingleLine = true
        holder.line.ellipsize = TextUtils.TruncateAt.END
        val lineParams = PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        lineParams.topMargin = PhoneUi.dp(context, 3f)
        column.addView(holder.line, lineParams)

        holder.root = root
        root.tag = holder
        return holder
    }

    companion object {
        /**
         * Отступ от акцентной черты до названия, когда звезды избранного в
         * строке нет (главный экран телефона). Небольшой: черта остаётся
         * отметкой строки, а подпись к ней не прилипает.
         */
        private const val LeadingGapDp = 8f
    }
}
