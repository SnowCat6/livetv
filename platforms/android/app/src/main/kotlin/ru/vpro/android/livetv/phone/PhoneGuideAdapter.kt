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
 * Программа передач мобильной версии: лента «все каналы» или таймлайн
 * текущего канала.
 *
 * Строка спокойная и всегда одной высоты: слева — звезда избранного и время
 * начала с окончанием, в центре название передачи и подписанный канал, справа
 * остаток до конца. Никаких полосок прогресса: при длинной
 * ленте они дают только визуальный шум. Выделение — цветом и тонкой полосой,
 * геометрия строки не меняется. Прошедшие передачи приглушены.
 */
internal class PhoneGuideAdapter(
    private val context: Context,
    private val host: Host
) : BaseAdapter() {

    // MARK: - Вложенные типы

    interface Host {
        fun onGuideRowClicked(row: Row)
        fun onProgramFavouriteToggled(program: TvApi.Program)
        fun isProgramFavourite(program: TvApi.Program): Boolean
        fun selectedChannelId(): Long
    }

    class Row(
        @JvmField val channel: TvApi.Channel,
        @JvmField val program: TvApi.Program,
        @JvmField val next: TvApi.Program?,
        @JvmField val allChannels: Boolean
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

    private val normalBackground: Drawable = PhoneUi.ripple(context,
        PhoneUi.rounded(context, UiTheme.transparent, 12f))
    private val currentBackground: Drawable = PhoneUi.ripple(context,
        PhoneUi.rounded(context, PhoneUi.SELECTED, 12f))

    /** Цвет неактивной звезды: тусклее подписей, чтобы колонка не шумела. */
    private val starIdle: Int = PhoneUi.alphaColor(PhoneUi.DIM, 0.45f)

    private var rowsList: List<Row> = emptyList()

    // MARK: - Данные

    fun setRows(value: List<Row>?) {
        rowsList = value?.toList() ?: emptyList()
        notifyDataSetChanged()
    }

    fun rows(): List<Row> = rowsList

    override fun getCount(): Int = rowsList.size

    override fun getItem(position: Int): Row = rowsList[position]

    override fun getItemId(position: Int): Long = rowsList[position].program.id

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
        val row = getItem(position)
        // Название берётся подписанным: пустое значение показывается пустой
        // строкой, а не словом из разбора данных.
        val title = PhoneText.sanitize(row.program.title)
        val now = System.currentTimeMillis()
        val current = row.program.startMs <= now && row.program.endMs > now
        val past = row.program.endMs <= now
        val highlight = current && !row.allChannels
        val selectedChannel = row.allChannels &&
                row.channel.id == host.selectedChannelId()
        val favourite = host.isProgramFavourite(row.program)

        view.background = if (highlight) currentBackground else normalBackground
        view.alpha = if (past) 0.45f else 1f
        holder.bar.visibility = if (highlight || selectedChannel)
            View.VISIBLE else View.INVISIBLE

        holder.timeStart.text = TvApi.time(row.program.startMs)
        holder.timeStart.setTextColor(if (past) PhoneUi.DIM else PhoneUi.INK)
        holder.timeEnd.text = TvApi.time(row.program.endMs)
        holder.timeEnd.setTextColor(PhoneUi.DIM)

        holder.title.text = title
        // Идущая передача помечена фоном и полосой: утолщать ещё и шрифт
        // нельзя — жирное не влезает в колонку и обрезается многоточием.
        holder.title.setTextColor(if (past) PhoneUi.MUTED else PhoneUi.INK)

        // Вторая строка: в ленте всех каналов — название канала и ближайшая
        // передача, в таймлайне канала — описание, а без него название канала.
        // Пустые значения не печатаются вовсе: отсутствие данных показывается
        // пустой строкой, а не служебным словом из разбора JSON.
        val meta: String = when {
            row.allChannels -> {
                val base = PhoneText.channelLabel(row.channel)
                val nextTitle = PhoneText.sanitize(row.next?.title)
                if (nextTitle.isEmpty()) {
                    base
                } else {
                    "$base \u00B7 ${context.getString(R.string.phone_guide_next, nextTitle)}"
                }
            }
            PhoneText.hasText(row.program.description) ->
                PhoneText.sanitize(row.program.description)
            else -> PhoneText.channelLabel(row.channel)
        }
        holder.meta.text = meta
        holder.meta.setTextColor(PhoneUi.DIM)

        holder.countdownValue.text = PhoneText.countdownValue(context,
            row.program, now)
        // Акцент оставляем только там, где остаток действительно про «сейчас»:
        // в таймлайне канала и на строке выбранного канала. Иначе вся лента
        // загорается голубыми цифрами.
        holder.countdownValue.setTextColor(
            if (current && (highlight || selectedChannel))
                PhoneUi.ACCENT else PhoneUi.MUTED)
        // Подпись остатка нужна только в таймлайне канала: в ленте всех
        // каналов она повторяет одно и то же на каждой строке.
        holder.countdownLabel.visibility = if (row.allChannels)
            View.GONE else View.VISIBLE
        holder.countdownLabel.text = PhoneText.countdownLabel(context,
            row.program, now)

        holder.star.text = if (favourite) "\u2605" else "\u2606"
        holder.star.setTextColor(if (favourite) PhoneUi.FAVOURITE else starIdle)
        // Выключенная ☆ — тонкий контурный глиф, чуть меньше активной ★:
        // намёк на место избранного, а не акцент.
        holder.star.textSize = if (favourite) 18f else 15f
        holder.star.contentDescription = context.getString(
            if (favourite) R.string.phone_prog_fav_remove_cd
            else R.string.phone_prog_fav_add_cd)

        view.contentDescription = PhoneText.speakTitle(row.program.title,
            PhoneText.timeRange(row.program)) + ". $meta"
        view.setOnClickListener { host.onGuideRowClicked(row) }
        holder.star.setOnClickListener { host.onProgramFavouriteToggled(row.program) }
        return view
    }

    // MARK: - Создание строки

    private fun createHolder(): Holder {
        val holder = Holder()
        val root = LinearLayout(context)
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        // Высота фиксирована: строки не «прыгают» в зависимости от того,
        // уместилось ли название в одну строку.
        root.layoutParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT,
            PhoneUi.dp(context, RowHeightDp))
        root.setPadding(PhoneUi.dp(context, 2f), 0,
            PhoneUi.dp(context, 4f), 0)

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

        // Кегли те же, что в списке каналов: название 16 sp, подпись 11 sp —
        // экраны читаются как один интерфейс.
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
        // Колонка шире самой длинной подписи («1 ч 15 мин»), чтобы остаток
        // не переносился на вторую строку и не ломал ритм ленты.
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
