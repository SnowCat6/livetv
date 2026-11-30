// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.view.View
import android.widget.ScrollView
import kotlin.math.max
import kotlin.math.min

/**
 * ScrollView с верхней границей высоты: карточка не закрывает весь экран.
 */
internal class MaxHeightScrollView(
    context: Context
) : ScrollView(context) {

    private var maxHeight: Int = Int.MAX_VALUE

    fun setMaxHeight(height: Int) {
        maxHeight = max(0, height)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = View.MeasureSpec.getMode(heightMeasureSpec)
        val size = View.MeasureSpec.getSize(heightMeasureSpec)
        val capped = min(size, maxHeight)
        val cappedSpec = View.MeasureSpec.makeMeasureSpec(
            capped,
            if (mode == View.MeasureSpec.UNSPECIFIED) View.MeasureSpec.AT_MOST else mode
        )
        super.onMeasure(widthMeasureSpec, cappedSpec)
    }
}
