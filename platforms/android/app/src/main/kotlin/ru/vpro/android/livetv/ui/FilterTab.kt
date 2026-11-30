// Автор: SnowCat.
package ru.vpro.android.livetv

import android.graphics.Typeface
import android.view.View
import android.widget.TextView

/**
 * Вкладка фильтра программы передач: подпись и акцентная черта.
 *
 * Один и тот же вид вкладок используют программа передач, список каналов и
 * диалог групп, поэтому переключение описано здесь, а не на каждом экране.
 */
internal class FilterTab(
    @JvmField val label: TextView,
    @JvmField val bar: View
) {

    /**
     * Активная вкладка отличается только цветом и чертой под ней: размер и
     * начертание не меняются, чтобы соседние строки не двигались.
     */
    fun applySelection(selected: Boolean) {
        label.setTextColor(if (selected) UiTokens.ACCENT else UiTokens.MUTED)
        label.setTypeface(null, Typeface.NORMAL)
        label.isSelected = selected
        bar.visibility = if (selected) View.VISIBLE else View.INVISIBLE
    }
}
