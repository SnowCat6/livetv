// Автор: SnowCat.
package ru.vpro.android.livetv

import android.widget.LinearLayout
import android.widget.TextView

/**
 * Пункт нижней/боковой навигации телефона.
 */
internal class PhoneNavItem {
    @JvmField var root: LinearLayout? = null
    @JvmField var icon: TextView? = null
    @JvmField var label: TextView? = null
    @JvmField var tab: Int = 0
}
