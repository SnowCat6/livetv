// Автор: SnowCat.
package ru.vpro.android.livetv

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Вкладка фильтра мобильного списка: подпись и акцентная черта.
 */
internal class PhoneFilterTab {
    @JvmField var root: LinearLayout? = null
    @JvmField var text: TextView? = null
    @JvmField var underline: View? = null
}
