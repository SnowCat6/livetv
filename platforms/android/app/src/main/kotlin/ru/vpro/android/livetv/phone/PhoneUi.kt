// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Небольшой набор общих элементов мобильного интерфейса: цвета дизайн-системы,
 * dp/sp, тексты, плашки и скруглённые поверхности.
 *
 * Класс не строит экраны целиком — только повторяющиеся кирпичи, чтобы
 * адаптеры и активность не расходились в оттенках, радиусах и кеглях.
 */
internal object PhoneUi {

    // MARK: - Палитра дизайн-системы

    // Значения живут в [UiTheme]: у телефона и телевизора одна палитра,
    // поэтому оттенки не расходятся между экранами.
    @JvmField val INK: Int = UiTheme.Text.primary
    @JvmField val MUTED: Int = UiTheme.Text.secondary
    @JvmField val DIM: Int = UiTheme.Text.tertiary
    @JvmField val ACCENT: Int = UiTheme.Text.accent
    @JvmField val SIGNAL: Int = UiTheme.Text.signal
    @JvmField val LIVE: Int = UiTheme.Text.live
    @JvmField val FAVOURITE: Int = UiTheme.Text.favourite

    @JvmField val PANEL: Int = UiTheme.Surface.chip
    @JvmField val PANEL_SOFT: Int = UiTheme.Surface.plate
    @JvmField val SELECTED: Int = UiTheme.State.focus
    @JvmField val PRESSED: Int = UiTheme.State.pressed
    @JvmField val HAIRLINE: Int = UiTheme.Line.hairline
    @JvmField val TRACK: Int = UiTheme.State.selectedSoft

    @JvmField val BOLD: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    /** Ширина колонки звезды в строках списка, dp. */
    const val StarColumnWidthDp: Float = 42f

    /** Ширина колонки знака (время или номер канала) в строке списка, dp. */
    const val SignColumnWidthDp: Float = 42f

    // MARK: - Размеры

    @JvmStatic
    fun dp(context: Context, value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).roundToInt()
    }

    @JvmStatic
    fun density(context: Context): Float {
        return context.resources.displayMetrics.density
    }

    @JvmStatic
    fun screenWidth(context: Context): Int {
        return context.resources.displayMetrics.widthPixels
    }

    @JvmStatic
    fun screenHeight(context: Context): Int {
        return context.resources.displayMetrics.heightPixels
    }

    // MARK: - Текст

    @JvmStatic
    fun text(
        context: Context, value: CharSequence, sizeSp: Float,
        color: Int, bold: Boolean
    ): TextView {
        val view = TextView(context)
        view.text = value
        view.setTextColor(color)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) view.typeface = BOLD
        view.includeFontPadding = false
        return view
    }

    @JvmStatic
    fun label(context: Context, value: CharSequence, color: Int): TextView {
        val view = text(context, value, 9.5f, color, true)
        view.setAllCaps(false)
        view.letterSpacing = 0.10f
        return view
    }

    @JvmStatic
    fun chip(
        context: Context, value: CharSequence, textColor: Int,
        backgroundColor: Int, sizeSp: Float
    ): TextView {
        val view = text(context, value, sizeSp, textColor, true)
        view.gravity = Gravity.CENTER
        view.setPadding(dp(context, 10f), dp(context, 5f),
            dp(context, 10f), dp(context, 5f))
        view.background = rounded(context, backgroundColor, 20f)
        return view
    }

    // MARK: - Поверхности

    @JvmStatic
    fun rounded(context: Context, color: Int, radiusDp: Float): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(color)
        shape.cornerRadius = dp(context, radiusDp).toFloat()
        return shape
    }

    @JvmStatic
    fun stroke(
        context: Context, fill: Int, strokeColor: Int,
        strokeDp: Float, radiusDp: Float
    ): GradientDrawable {
        val shape = rounded(context, fill, radiusDp)
        shape.setStroke(max(1, dp(context, strokeDp)), strokeColor)
        return shape
    }

    @JvmStatic
    fun gradient(
        context: Context, from: Int, to: Int,
        radiusDp: Float, horizontal: Boolean
    ): GradientDrawable {
        val orientation = if (horizontal)
            GradientDrawable.Orientation.LEFT_RIGHT
        else
            GradientDrawable.Orientation.TOP_BOTTOM
        val shape = GradientDrawable(orientation, intArrayOf(from, to))
        shape.cornerRadius = dp(context, radiusDp).toFloat()
        return shape
    }

    @JvmStatic
    fun ripple(context: Context, content: GradientDrawable): RippleDrawable {
        return RippleDrawable(ColorStateList.valueOf(PRESSED), content, null)
    }

    @JvmStatic
    fun rippleOnDark(
        context: Context, content: GradientDrawable, rippleColor: Int
    ): RippleDrawable {
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)
    }

    // MARK: - Раскладка

    @JvmStatic
    fun linear(width: Int, height: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(width, height)
    }

    @JvmStatic
    fun linear(width: Int, height: Int, weight: Float): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(width, height, weight)
    }

    @JvmStatic
    fun linearMargin(
        width: Int, height: Int,
        left: Int, top: Int, right: Int, bottom: Int
    ): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(width, height)
        params.setMargins(left, top, right, bottom)
        return params
    }

    @JvmStatic
    fun spacer(context: Context, heightDp: Float): View {
        val view = View(context)
        view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(context, heightDp)
        )
        return view
    }

    @JvmStatic
    fun hairline(context: Context): View {
        val view = View(context)
        view.setBackgroundColor(HAIRLINE)
        view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, max(1, dp(context, 0.5f))
        )
        return view
    }

    @JvmStatic
    fun verticalHairline(context: Context, heightDp: Float): View {
        val view = View(context)
        view.setBackgroundColor(HAIRLINE)
        view.layoutParams = LinearLayout.LayoutParams(
            max(1, dp(context, 0.5f)), dp(context, heightDp)
        )
        return view
    }

    /**
     * Общий левый край строки списка: тонкая полоса выделения, звезда
     * избранного и колонка знака (время в программе, номер канала в списке).
     * Все мобильные списки собираются этим методом, чтобы названия начинались
     * на одной и той же вертикали.
     *
     * Метод добавляет в `root` полосу, звезду и колонку знака и возвращает их
     * одним набором; адаптер сам кладёт в колонку два текста и выставляет им
     * кегль и цвет.
     */
    @JvmStatic
    fun rowLeading(
        context: Context,
        root: LinearLayout,
        barHeightDp: Float,
        starSizeSp: Float,
        starColor: Int,
        signColumn: Boolean = true
    ): RowLeading {
        val bar = View(context)
        bar.background = rounded(context, ACCENT, 2f)
        val barParams = linear(dp(context, 3f), dp(context, barHeightDp))
        barParams.rightMargin = dp(context, 2f)
        root.addView(bar, barParams)

        // Звезда избранного — в начале строки, как в телевизионных гидах.
        val star = text(context, "\u2606", starSizeSp, starColor, false)
        star.gravity = Gravity.CENTER
        root.addView(star, linear(dp(context, StarColumnWidthDp),
            dp(context, 44f)))

        val sign = LinearLayout(context)
        sign.orientation = LinearLayout.VERTICAL
        sign.gravity = Gravity.END
        // Колонку знака строке нужна не всегда: в списках каналов одиночной
        // цифры номера больше нет, и пустая колонка перед названием читалась
        // бы как пропавший знак. Тогда название начинается сразу за звездой.
        if (signColumn) {
            val signParams = linear(dp(context, SignColumnWidthDp),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            signParams.leftMargin = dp(context, 4f)
            signParams.rightMargin = dp(context, 8f)
            root.addView(sign, signParams)
        }
        return RowLeading(bar, star, sign)
    }

    /** Левый край строки списка: полоса выделения, звезда и колонка знака. */
    class RowLeading(
        @JvmField val bar: View,
        @JvmField val star: TextView,
        @JvmField val sign: LinearLayout
    )

    @JvmStatic
    fun circle(context: Context, sizeDp: Float, color: Int): View {
        val view = View(context)
        val shape = GradientDrawable()
        shape.shape = GradientDrawable.OVAL
        shape.setColor(color)
        view.background = shape
        view.layoutParams = LinearLayout.LayoutParams(
            dp(context, sizeDp), dp(context, sizeDp)
        )
        return view
    }

    @JvmStatic
    fun alphaColor(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha).roundToInt()
        return (a shl 24) or (color and 0x00FFFFFF)
    }
}
