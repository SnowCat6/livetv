// Автор: SnowCat.
package ru.vpro.android.livetv

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Строка списка каналов: компактная, со скруглённой подсветкой и метками.
 *
 * Вынесена из MainActivity: логика строки не зависит от жизненного цикла
 * активности, ей нужен только её контекст и текущее состояние списка.
 */
internal class ChannelAdapter(private val host: MainActivity) : BaseAdapter() {

    override fun getCount(): Int = host.listIndexes.size

    override fun getItem(position: Int): Any = host.listChannel(position)

    override fun getItemId(position: Int): Long = host.listChannel(position).id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val wrapper: FrameLayout
        val inner: LinearLayout
        if (convertView is FrameLayout) {
            wrapper = convertView
            inner = wrapper.findViewWithTag("inner")
        } else {
            wrapper = FrameLayout(host)
            wrapper.setPadding(host.dp(3), host.dp(1), host.dp(3), host.dp(1))

            // Подложка выделения: создаётся один раз вместе со строкой, а при
            // смене выделения только показывает себя. Присвоение нового фона
            // каждый раз вызывало бы пересчёт раскладки, и список при листании
            // пересобирался бы с начала — тот самый прыжок.
            val highlight = View(host)
            highlight.tag = "highlight"
            highlight.background = host.plate(MainActivity.COLOR_SELECTED, host.dp(12))
            highlight.visibility = View.INVISIBLE
            wrapper.addView(highlight, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))

            inner = LinearLayout(host)
            inner.tag = "inner"
            inner.orientation = LinearLayout.VERTICAL
            inner.setPadding(host.dp(10), host.dp(7), host.dp(10), host.dp(7))
            wrapper.addView(inner, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))

            val line = LinearLayout(host)
            line.orientation = LinearLayout.HORIZONTAL
            line.gravity = Gravity.CENTER_VERTICAL
            inner.addView(line, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))

            val bar = View(host)
            bar.tag = "bar"
            bar.background = host.plate(MainActivity.COLOR_ACCENT, host.dp(2))
            val barParams = LinearLayout.LayoutParams(host.dp(3), host.dp(18))
            barParams.rightMargin = host.dp(8)
            bar.visibility = View.INVISIBLE
            line.addView(bar, barParams)

            // Колонки номера в строке нет: цифра канала остаётся только в
            // самом названии (провайдер часто присылает её вместе с именем), а
            // отдельная цифра перед названием занимала место и разводила
            // строки по разным вертикалям. Название и передача под ним
            // начинаются сразу за акцентной чертой — на всю ширину строки.
            val name = TextView(host)
            name.tag = "name"
            name.setTextColor(MainActivity.COLOR_INK)
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            // Одна строка и многоточие: иначе высота строки скачет, и список
            // при листании пересчитывает позиции — виден рывок.
            name.isSingleLine = true
            name.maxLines = 1
            name.ellipsize = TextUtils.TruncateAt.MIDDLE
            line.addView(name, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))

            val star = TextView(host)
            star.tag = "star"
            star.text = "★"
            star.setTextColor(MainActivity.COLOR_FAV)
            star.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            val starParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            starParams.leftMargin = host.dp(8)
            line.addView(star, starParams)

            val dot = TextView(host)
            dot.tag = "dot"
            dot.text = "●"
            dot.setTextColor(MainActivity.COLOR_LIVE)
            dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            val dotParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dotParams.leftMargin = host.dp(8)
            line.addView(dot, dotParams)

            val program = TextView(host)
            program.tag = "program"
            program.setTextColor(MainActivity.COLOR_DIM)
            program.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            program.isSingleLine = true
            program.maxLines = 1
            program.ellipsize = TextUtils.TruncateAt.END
            val programParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            programParams.leftMargin = host.dp(11)
            programParams.topMargin = host.dp(1)
            inner.addView(program, programParams)
        }

        val channel = host.listChannel(position)
        val signalError = host.isSignalError(channel.id)
        val isCurrent = host.currentIndex >= 0
                && host.listIndexes.get(position) == host.currentIndex
        val isSelected = position == host.listSelected

        wrapper.findViewWithTag<View>("highlight")?.visibility =
            if (isSelected) View.VISIBLE else View.INVISIBLE
        val bar: View = inner.findViewWithTag("bar")
        bar.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE

        val name: TextView = inner.findViewWithTag("name")
        name.text = channel.name ?: ""
        name.setTextColor(
            when {
                signalError -> MainActivity.COLOR_LIVE
                isSelected -> Color.WHITE
                else -> MainActivity.COLOR_INK
            }
        )
        name.setTypeface(null, Typeface.NORMAL)

        val program: TextView = inner.findViewWithTag("program")
        val programLine = host.channelProgramLine(channel, System.currentTimeMillis())
        program.text = programLine
        program.setTextColor(if (isSelected) UiTokens.WHITE_80 else MainActivity.COLOR_DIM)
        program.visibility = if (TextUtils.isEmpty(programLine))
            View.INVISIBLE else View.VISIBLE

        val star: TextView = inner.findViewWithTag("star")
        // Звезда видима всегда: золотая ★ у избранного канала, тонкая серая ☆
        // у остальных — выключенный знак намекает на место избранного,
        // но не отвлекает внимание.
        val favourite = host.isFavourite(channel)
        star.text = favouriteMark(favourite)
        star.setTextColor(favouriteMarkColor(favourite))
        // Выключенная ☆ — сама по себе тонкий контурный глиф, здесь она
        // ещё меньше и нейтрально-серая: намёк, а не акцент.
        star.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (favourite) 11f else 9f)

        val dot: TextView = inner.findViewWithTag("dot")
        dot.visibility = if (isCurrent) View.VISIBLE else View.GONE

        val description = StringBuilder(host.getString(
            R.string.a11y_channel,
            if (TextUtils.isEmpty(channel.number)) "—" else channel.number,
            channel.name ?: ""
        ))
        if (!TextUtils.isEmpty(programLine)) {
            description.append(", ").append(programLine)
        }
        if (host.isFavourite(channel)) {
            description.append(", ").append(host.getString(R.string.a11y_favourite))
        }
        if (isCurrent) {
            description.append(", ").append(host.getString(R.string.a11y_current))
        }
        wrapper.contentDescription = description.toString()
        wrapper.isSelected = isSelected
        return wrapper
    }

    /**
     * Перекрашивает уже висящую строку под текущее выделение, не трогая текст.
     *
     * Нужно для листания: `getView` при смене выделения заново пишет текст,
     * дочерний вид просит раскладку, и список пересобирается с начала — глаз
     * видит это как «экран дёргается и переустанавливается». Здесь меняются
     * только фон, видимость акцентной черты и цвета: это перерисовка без
     * пересчёта раскладки, прокрутка остаётся там же.
     */
    fun applySelectionAt(position: Int, row: View) {
        if (position < 0 || position >= count || row !is FrameLayout) {
            return
        }
        val inner = row.findViewWithTag<LinearLayout>("inner") ?: return
        val channel = host.listChannel(position)
        val signalError = host.isSignalError(channel.id)
        val isSelected = position == host.listSelected
        val isCurrent = host.currentIndex >= 0
                && host.listIndexes.get(position) == host.currentIndex

        // Подложка и черта только показываются/скрываются, текст не меняется:
        // видимость INVISIBLE ↔ VISIBLE раскладку не запрашивает, прокрутка
        // остаётся на месте.
        row.findViewWithTag<View>("highlight")?.visibility =
            if (isSelected) View.VISIBLE else View.INVISIBLE
        inner.findViewWithTag<View>("bar")?.visibility =
            if (isSelected) View.VISIBLE else View.INVISIBLE
        val name = inner.findViewWithTag<TextView>("name")
        name?.setTextColor(
            when {
                signalError -> MainActivity.COLOR_LIVE
                isSelected -> Color.WHITE
                else -> MainActivity.COLOR_INK
            }
        )
        val program = inner.findViewWithTag<TextView>("program")
        program?.setTextColor(if (isSelected) UiTokens.WHITE_80 else MainActivity.COLOR_DIM)
        val dot = inner.findViewWithTag<TextView>("dot")
        dot?.visibility = if (isCurrent) View.VISIBLE else View.GONE
    }
}
