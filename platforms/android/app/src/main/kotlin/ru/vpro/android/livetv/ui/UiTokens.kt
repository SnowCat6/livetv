// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue

/**
 * Токены оформления телевизионного интерфейса.
 *
 * Новые экраны берут цвета, отступы и радиусы отсюда, а не задают литералы
 * на месте. Существующие экраны переводятся постепенно: значения совпадают с
 * константами [MainActivity] и [ChannelStageView], поэтому визуально ничего
 * не меняется.
 */
internal object UiTokens {

    // MARK: - Палитра

    // Значения живут в [UiTheme]: здесь только имена, которые читает вёрстка.
    @JvmField val INK = UiTheme.Text.primary
    @JvmField val MUTED = UiTheme.Text.secondary
    @JvmField val DIM = UiTheme.Text.tertiary
    @JvmField val ACCENT = UiTheme.Text.accent
    @JvmField val SIGNAL = UiTheme.Text.signal
    @JvmField val LIVE = UiTheme.Text.live
    @JvmField val FAVOURITE = UiTheme.Text.favourite

    @JvmField val PANEL_FROM = UiTheme.Surface.panelFrom
    @JvmField val PANEL_TO = UiTheme.Surface.panelTo
    @JvmField val PANEL_SOLID = UiTheme.Surface.panelSolid
    @JvmField val PLATE = UiTheme.Surface.plate
    @JvmField val PLATE_SOFT = UiTheme.Surface.plateSoft
    @JvmField val SELECTED = UiTheme.State.selected
    @JvmField val SELECTED_SOFT = UiTheme.State.selectedSoft
    @JvmField val CURRENT_SOFT = UiTheme.State.currentSoft
    @JvmField val CURRENT_BAR = UiTheme.State.currentBar
    @JvmField val ACCENT_SOFT = UiTheme.State.accentSoft
    @JvmField val ACCENT_BLOCK = UiTheme.State.accentBlock
    @JvmField val FOCUS = UiTheme.State.focus
    @JvmField val HAIRLINE = UiTheme.Line.hairline
    @JvmField val HAIRLINE_STRONG = UiTheme.Line.hairlineStrong

    @JvmField val CHIP_BG = UiTheme.Surface.chip
    @JvmField val MESSAGE_BG = UiTheme.Surface.message
    @JvmField val INFO_PLATE = UiTheme.Surface.info
    @JvmField val DIALOG_PLATE = UiTheme.Surface.dialog
    @JvmField val SCHEDULE_CARD = UiTheme.Surface.scheduleCard
    @JvmField val LIVE_SOFT = UiTheme.State.liveSoft
    @JvmField val FAV_PRESSED = UiTheme.State.favPressed
    @JvmField val FAV_FOCUS = UiTheme.State.favFocus
    @JvmField val FAV_IDLE = UiTheme.State.favIdle
    @JvmField val GREEN = UiTheme.Text.confirm
    @JvmField val WHITE_80 = UiTheme.white80
    @JvmField val WHITE_SOFT = UiTheme.whiteSoft

    @JvmField val STAGE_BG = UiTheme.Surface.screen
    @JvmField val STAGE_DARK = UiTheme.Surface.screenDark
    @JvmField val TRANSPARENT = UiTheme.transparent
    @JvmField val BLACK = UiTheme.black

    // Закрытый экран «О приложении»: собственный градиент и свечения.
    @JvmField val ABOUT_BG = UiTheme.Space.background
    @JvmField val ABOUT_MID = UiTheme.Space.mid
    @JvmField val ABOUT_BOTTOM = UiTheme.Space.bottom
    @JvmField val ABOUT_GLOW = UiTheme.Space.glow
    @JvmField val ABOUT_GLOW_SOFT = UiTheme.Space.glowSoft
    @JvmField val ABOUT_SIGNAL_GLOW = UiTheme.Space.signalGlow
    @JvmField val ABOUT_BLUE_GLOW = UiTheme.Space.blueGlow
    @JvmField val ABOUT_STAR = UiTheme.Space.star
    @JvmField val ABOUT_SHADOW = UiTheme.Space.shadow
    @JvmField val ABOUT_SCRIM_TOP = UiTheme.Space.scrimTop
    @JvmField val ABOUT_SCRIM_MID = UiTheme.Space.scrimMid
    @JvmField val ABOUT_SCRIM_BOTTOM = UiTheme.Space.scrimBottom

    // Космический полёт на том же экране: корпус, порода, пыль.
    @JvmField val ABOUT_HULL = UiTheme.Space.hull
    @JvmField val ABOUT_ROCK = UiTheme.Space.rock
    @JvmField val ABOUT_ROCK_EDGE = UiTheme.Space.rockEdge
    /** Песочно-рыжий обитатель астероида: отличается от янтарного кота. */
    @JvmField val ABOUT_DOG = UiTheme.Space.dog

    // MARK: - Размеры

    @JvmField val RADIUS_PANEL = 22
    @JvmField val RADIUS_ROW = 12
    @JvmField val RADIUS_CHIP = 14

    // MARK: - Помощники

    @JvmStatic
    fun dp(context: Context, value: Float): Int =
        Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.resources.displayMetrics
            )
        )

    @JvmStatic
    fun density(context: Context): Float =
        context.resources.displayMetrics.density

    @JvmStatic
    fun plate(context: Context, color: Int, radiusDp: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(color)
        if (radiusDp > 0) {
            shape.cornerRadius = dp(context, radiusDp.toFloat()).toFloat()
        }
        return shape
    }

    /** Левая панель: плотнее у левого края; форма — прямоугольник без скруглений. */
    @JvmStatic
    fun leftPanel(context: Context, highContrast: Boolean): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            panelColors(context, highContrast)
        )
    }

    /** Правая панель — зеркало левой, тоже прямоугольник у края экрана. */
    @JvmStatic
    fun rightPanel(context: Context, highContrast: Boolean): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT,
            panelColors(context, highContrast)
        )
    }

    /**
     * Фон модального диалога — одна плотная тарелка на все диалоги.
     *
     * Боковые панели (список каналов, таймлайн) остаются с градиентом: их
     * прозрачность показывает эфир за панелью. Диалог же закрывает экран
     * целиком и обязан читаться одинаково, поэтому здесь сплошной цвет, а не
     * градиент и не зависит от того, левая это колонка или правая.
     *
     * Тарелка непрозрачная и от настроек не зависит: «Прозрачность панелей»
     * осталась у боковых панелей, а модалка не должна показывать эфир сквозь
     * строки (просьба владельца от 05.11.2026).
     */
    @JvmStatic
    fun dialogSurface(context: Context): GradientDrawable =
        plate(context, DIALOG_PLATE, RADIUS_PANEL)

    @JvmStatic
    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    @JvmStatic
    fun contrastText(highContrast: Boolean, normal: Int): Int {
        if (!highContrast) return normal
        return if (normal == DIM) MUTED else Color.WHITE
    }

    // MARK: - Приватные методы

    /**
     * Цвета панели. Высокий контраст и «плотные панели» дают непрозрачный
     * фон; в обычном режиме градиент показывает эфир под панелью.
     */
    private fun panelColors(context: Context, highContrast: Boolean): IntArray {
        val settings = SettingsStore.get(context)
        // Высокий контраст действует на все панели, даже если экран передал
        // false: иначе часть диалогов оставалась бы полупрозрачной.
        val opaque = highContrast
                || (settings != null && (settings.highContrast()
                || settings.reduceTransparency()))
        return if (opaque) intArrayOf(PANEL_SOLID, PANEL_SOLID)
        else intArrayOf(PANEL_FROM, PANEL_TO)
    }
}
