// Автор: SnowCat.
package ru.vpro.android.livetv.scene

import ru.vpro.android.livetv.UiTheme

/**
 * Цвета сцены из темы приложения: каналы 0..1, как в шейдерах; альфы хранятся
 * отдельно, чтобы не собирать массивы в кадре.
 *
 * Значения берутся из [UiTheme.Space] и [UiTheme.Text], поэтому сцена и вёрстка
 * «О программе» не могут разойтись в оттенках: цвет меняется в одном месте.
 *
 * Автор: SnowCat.
 */
internal object Palette {

    // MARK: - Фон и градиент закрытого экрана

    val ABOUT_BG_R = UiTheme.red(UiTheme.Space.background)
    val ABOUT_BG_G = UiTheme.green(UiTheme.Space.background)
    val ABOUT_BG_B = UiTheme.blue(UiTheme.Space.background)

    val ABOUT_MID_R = UiTheme.red(UiTheme.Space.mid)
    val ABOUT_MID_G = UiTheme.green(UiTheme.Space.mid)
    val ABOUT_MID_B = UiTheme.blue(UiTheme.Space.mid)

    val ABOUT_BOTTOM_R = UiTheme.red(UiTheme.Space.bottom)
    val ABOUT_BOTTOM_G = UiTheme.green(UiTheme.Space.bottom)
    val ABOUT_BOTTOM_B = UiTheme.blue(UiTheme.Space.bottom)

    // MARK: - Акценты

    val GLOW_R = UiTheme.red(UiTheme.Space.glow)
    val GLOW_G = UiTheme.green(UiTheme.Space.glow)
    val GLOW_B = UiTheme.blue(UiTheme.Space.glow)

    val SIGNAL_R = UiTheme.red(UiTheme.Text.signal)
    val SIGNAL_G = UiTheme.green(UiTheme.Text.signal)
    val SIGNAL_B = UiTheme.blue(UiTheme.Text.signal)

    val BLUE_R = UiTheme.red(UiTheme.Space.blueGlow)
    val BLUE_G = UiTheme.green(UiTheme.Space.blueGlow)
    val BLUE_B = UiTheme.blue(UiTheme.Space.blueGlow)

    val STAR_R = UiTheme.red(UiTheme.Space.star)
    val STAR_G = UiTheme.green(UiTheme.Space.star)
    val STAR_B = UiTheme.blue(UiTheme.Space.star)

    val ACCENT_R = UiTheme.red(UiTheme.Text.accent)
    val ACCENT_G = UiTheme.green(UiTheme.Text.accent)
    val ACCENT_B = UiTheme.blue(UiTheme.Text.accent)

    val FAVOURITE_R = UiTheme.red(UiTheme.Text.favourite)
    val FAVOURITE_G = UiTheme.green(UiTheme.Text.favourite)
    val FAVOURITE_B = UiTheme.blue(UiTheme.Text.favourite)

    val LIVE_R = UiTheme.red(UiTheme.Text.live)
    val LIVE_G = UiTheme.green(UiTheme.Text.live)
    val LIVE_B = UiTheme.blue(UiTheme.Text.live)

    val DOG_R = UiTheme.red(UiTheme.Space.dog)
    val DOG_G = UiTheme.green(UiTheme.Space.dog)
    val DOG_B = UiTheme.blue(UiTheme.Space.dog)

    // MARK: - Прозрачности

    val GLOW_A = UiTheme.alpha(UiTheme.Space.glow)
    val SIGNAL_GLOW_A = UiTheme.alpha(UiTheme.Space.signalGlow)
    val BLUE_GLOW_A = UiTheme.alpha(UiTheme.Space.blueGlow)
    val SCRIM_MID_A = UiTheme.alpha(UiTheme.Space.scrimMid)
    val SCRIM_BOTTOM_A = UiTheme.alpha(UiTheme.Space.scrimBottom)

    /** Свечение ядра ленты: 90/255 — так задумано в сцене. */
    const val RIBBON_CORE_A = 90f / 255f
}
