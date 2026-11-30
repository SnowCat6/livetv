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
 * Список избранных передач с ближайшим показом.
 *
 * Строка повторяет ленту программы передач один в один: тот же левый край
 * (полоса выделения, звезда 42 dp, колонка знака 42 dp с временем начала и
 * окончания), название 16 sp, подпись 11 sp и колонка остатка 68 dp. Поэтому
 * избранное читается как продолжение программы, а не как отдельный список со
 * своей вёрсткой.
 *
 * Если передача идёт сейчас — она помечена полосой и акцентным остатком, как
 * идущая строка программы; остаток в правой колонке подписан «До конца». Когда
 * передачи нет в сетке, строка честно сообщает об этом (приглушена, «Нет в
 * программе») и остаётся доступной для удаления из избранного.
 *
 * Снятая из избранного передача остаётся в списке до обновления экрана —
 * поведение как на телевизоре: строка показана с пустой ☆, а повторное нажатие
 * на звезду возвращает передачу в избранное, отменяя снятие.
 */
internal class PhoneFavouritesAdapter(
    private val context: Context,
    private val host: Host
) : BaseAdapter() {

    // MARK: - Вложенные типы

    interface Host {
        fun onFavouriteClicked(item: Item)
        /** Нажатие на звезду строки: ставит или снимает избранное (отмена снятия). */
        fun onFavouriteStarToggled(title: String)
    }

    /**
     * Строка списка: передача, её ближайший показ и отметка избранного.
     * `favourite == false` — строка только что снята и держится в списке
     * до обновления экрана; повторное нажатие на ☆ возвращает её.
     */
    class Item(
        @JvmField val title: String,
        @JvmField val occurrence: PhoneData.Occurrence?,
        @JvmField val favourite: Boolean
    )

    private class Holder {
        lateinit var root: View
        lateinit var bar: View
        lateinit var timeStart: TextView
        lateinit var timeEnd: TextView
        lateinit var title: TextView
        lateinit var meta: TextView
        lateinit var countdownValue: TextView
        lateinit var countdownLabel: TextView
        lateinit var star: TextView
    }

    // MARK: - Свойства

    /** Фон строки без заливки: список остаётся плоским, касание даёт рябь. */
    private val rowBackground: Drawable = PhoneUi.ripple(context,
        PhoneUi.rounded(context, UiTheme.transparent, 12f))

    /** Цвет неактивной звезды: тусклее подписей, чтобы колонка не шумела. */
    private val starIdle: Int = PhoneUi.alphaColor(PhoneUi.DIM, 0.45f)

    private var itemsList: List<Item> = emptyList()

    // MARK: - Данные

    fun setItems(value: List<Item>?) {
        itemsList = value?.toList() ?: emptyList()
        notifyDataSetChanged()
    }

    fun items(): List<Item> = itemsList

    override fun getCount(): Int = itemsList.size

    override fun getItem(position: Int): Item = itemsList[position]

    override fun getItemId(position: Int): Long = position.toLong()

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
        val item = getItem(position)
        val title = PhoneText.sanitize(item.title)
        val now = System.currentTimeMillis()
        val occurrence = item.occurrence
        val live = occurrence != null && occurrence.now

        // Фон без заливки по требованию владельца: состояние идущей передачи
        // видно полосой и акцентным остатком, карточек в списке нет.
        view.background = rowBackground
        view.alpha = if (occurrence == null) 0.62f else 1f
        holder.bar.visibility = if (live) View.VISIBLE else View.INVISIBLE

        holder.title.text = title
        // Идущая передача помечена полосой и акцентным остатком: курсив и
        // жирный шрифт в колонку не влезают, поэтому состояние видно цветом.
        holder.title.setTextColor(if (occurrence == null) PhoneUi.MUTED else PhoneUi.INK)

        if (occurrence == null) {
            holder.timeStart.text = "\u2014"
            holder.timeStart.setTextColor(PhoneUi.DIM)
            holder.timeEnd.text = ""
            holder.meta.setText(R.string.favourites_panel_none)
            holder.meta.setTextColor(PhoneUi.DIM)
            holder.countdownValue.text = ""
            holder.countdownLabel.text = ""
        } else {
            val program = occurrence.program
            holder.timeStart.text = TvApi.time(program.startMs)
            holder.timeStart.setTextColor(PhoneUi.INK)
            holder.timeEnd.text = TvApi.time(program.endMs)
            holder.timeEnd.setTextColor(PhoneUi.DIM)
            // Подпись строки — как в ленте программы: состояние показа и канал.
            holder.meta.text = context.getString(
                if (occurrence.now) R.string.favourites_panel_now
                else R.string.favourites_panel_next
            ) + " \u00B7 " + PhoneText.channelLabel(occurrence.channel)
            holder.meta.setTextColor(PhoneUi.DIM)
            holder.countdownValue.text = PhoneText.countdownValue(context, program, now)
            holder.countdownValue.setTextColor(if (occurrence.now) PhoneUi.ACCENT else PhoneUi.MUTED)
            holder.countdownLabel.text = PhoneText.countdownLabel(context, program, now)
        }

        // Звезда показывает состояние избранного: золотая ★ у избранной,
        // тонкая серая ☆ у только что снятой — строка остаётся в списке,
        // и нажатие на ☆ возвращает передачу (отмена снятия, как на ТВ).
        holder.star.text = if (item.favourite) "\u2605" else "\u2606"
        holder.star.setTextColor(if (item.favourite) PhoneUi.FAVOURITE else starIdle)
        holder.star.textSize = if (item.favourite) 18f else 15f
        holder.star.contentDescription = context.getString(
            if (item.favourite) R.string.phone_prog_fav_remove_cd
            else R.string.phone_prog_fav_add_cd)

        view.contentDescription = PhoneText.speakTitle(item.title, "") +
                ". " + holder.meta.text
        view.setOnClickListener { host.onFavouriteClicked(item) }
        holder.star.setOnClickListener { host.onFavouriteStarToggled(item.title) }
        return view
    }

    // MARK: - Создание строки

    private fun createHolder(): Holder {
        val holder = Holder()
        val root = LinearLayout(context)
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        // Высота фиксирована: строки не меняют размер при прокрутке.
        root.layoutParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            PhoneUi.dp(context, RowHeightDp))
        root.setPadding(PhoneUi.dp(context, 2f), 0,
            PhoneUi.dp(context, 4f), 0)

        // Тот же левый край, что у ленты программы передач: полоса выделения,
        // звезда 42 dp и колонка знака 42 dp, где стоит время начала и окончания.
        val leading = PhoneUi.rowLeading(context, root, 30f, 18f, starIdle)
        holder.bar = leading.bar
        holder.star = leading.star
        val timeColumn = leading.sign

        holder.timeStart = PhoneUi.text(context, "00:00", 12.5f, PhoneUi.INK, true)
        holder.timeStart.gravity = Gravity.END
        timeColumn.addView(holder.timeStart, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.timeEnd = PhoneUi.text(context, "00:00", 9.5f, PhoneUi.DIM, false)
        holder.timeEnd.gravity = Gravity.END
        val endParams = PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        endParams.topMargin = PhoneUi.dp(context, 2f)
        timeColumn.addView(holder.timeEnd, endParams)

        val center = LinearLayout(context)
        center.orientation = LinearLayout.VERTICAL
        root.addView(center, PhoneUi.linear(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // Кегли те же, что в программе и списке каналов: 16 sp название,
        // 11 sp подпись — экраны читаются как один интерфейс.
        holder.title = PhoneUi.text(context, "", 16f, PhoneUi.INK, false)
        holder.title.isSingleLine = true
        holder.title.ellipsize = TextUtils.TruncateAt.END
        center.addView(holder.title, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        holder.meta = PhoneUi.text(context, "", 11f, PhoneUi.DIM, false)
        holder.meta.isSingleLine = true
        holder.meta.ellipsize = TextUtils.TruncateAt.END
        val metaParams = PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        metaParams.topMargin = PhoneUi.dp(context, 3f)
        center.addView(holder.meta, metaParams)

        val countdown = LinearLayout(context)
        countdown.orientation = LinearLayout.VERTICAL
        countdown.gravity = Gravity.END
        // Колонка шириной с подпись «1 ч 15 мин»: остаток не переносится и не
        // ломает общий ритм строки.
        val countdownParams = PhoneUi.linear(
            PhoneUi.dp(context, 68f), ViewGroup.LayoutParams.WRAP_CONTENT)
        countdownParams.leftMargin = PhoneUi.dp(context, 6f)
        root.addView(countdown, countdownParams)

        holder.countdownValue = PhoneUi.text(context, "", 12f, PhoneUi.ACCENT, true)
        holder.countdownValue.gravity = Gravity.END
        holder.countdownValue.isSingleLine = true
        holder.countdownValue.ellipsize = TextUtils.TruncateAt.END
        countdown.addView(holder.countdownValue, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.countdownLabel = PhoneUi.text(context, "", 9f, PhoneUi.DIM, false)
        holder.countdownLabel.gravity = Gravity.END
        holder.countdownLabel.isSingleLine = true
        countdown.addView(holder.countdownLabel, PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))

        holder.root = root
        root.tag = holder
        return holder
    }

    // MARK: - Константы

    companion object {
        /** Высота строки ленты в dp — одинакова для всех строк и списков. */
        private const val RowHeightDp = 64f
    }
}
