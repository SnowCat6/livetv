package ru.vpro.android.livetv.scene

/**
 * Дополнительный слой поверх готовой сцены: замерный HUD спайка или другой
 * диагностический растр. Рисуется в той же GL-поверхности, без второго окна.
 *
 * Автор: SnowCat.
 */
internal interface ExtraOverlay {
    fun draw(viewWidth: Int, viewHeight: Int)
    fun release()

    /** Диагностические цифры раз в секунду; игровому HUD не нужны. */
    fun updateStats(fps: Float, frameMs: Float, quality: Int, state: String) = Unit
}
