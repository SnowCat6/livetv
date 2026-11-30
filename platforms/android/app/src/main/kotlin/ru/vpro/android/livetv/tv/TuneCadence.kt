// TuneCadence.kt — ритм, с которым тюнеру можно отдавать команду настройки.
// Автор: SnowCat

package ru.vpro.android.livetv

/**
 * Как часто можно звать `TvView.tune()`.
 *
 * Сервис эфира опорного ТВ (MTK MT5891, Android 8.0, «globe») обрабатывает
 * настройки одним рабочим и следит за временем ответа: в журнале вендора
 * `Too much time to handle a request. (type=5, 5374ms > 5000ms)` заканчивается
 * FATAL, а три наложенные друг на друга сессии роняют `com.mediatek.tvinput`
 * вовсе — после него вход не отдаёт картинку уже никогда, и помогает только
 * `force-stop` сервиса или выдёргивание питания.
 *
 * Замеры проекта AndroidTV (исследование 06.11.2026): шаг 700 мс между
 * настройками давал ANR, 1200–1600 мс — стабильно. Значит команда, пришедшая
 * раньше шага, не «ещё одна попытка», а риск для всего тюнера.
 *
 * Правило живёт отдельно от Android и закрыто юнит-проверками
 * ([ru.vpro.android.livetv.tv.TuneCadenceTest]).
 */
internal object TuneCadence {

    /**
     * Сколько миллисекунд нужно переждать после последней команды.
     *
     * Нижняя граница честного диапазона вендора: 1200 мс. Больше — дольше
     * ждать переключения, меньше — упирается в замеренный ANR.
     */
    const val MIN_GAP_MS: Long = 1200L

    /**
     * Задержка перед командой, мс; 0 — можно настраивать сразу.
     *
     * Первая команда (`lastTuneMs == 0`) не ждёт никогда: зритель не должен
     * терять лишнюю секунду на старте. Отрицательная разница времен — часы
     * перескочили — тоже не ждёт: ждать «вечно» по испорченному счётчику
     * хуже, чем нарушить шаг один раз.
     */
    fun waitMs(lastTuneMs: Long, nowMs: Long, gapMs: Long = MIN_GAP_MS): Long {
        if (lastTuneMs <= 0L) return 0L
        val elapsed = nowMs - lastTuneMs
        if (elapsed < 0L) return 0L
        val gap = if (gapMs < 0L) 0L else gapMs
        val remain = gap - elapsed
        return if (remain <= 0L) 0L else remain
    }

    /** Можно ли отдавать команду прямо сейчас. */
    fun isAllowed(lastTuneMs: Long, nowMs: Long, gapMs: Long = MIN_GAP_MS): Boolean =
        waitMs(lastTuneMs, nowMs, gapMs) == 0L

    /**
     * Что делать с командами, пришедшими раньше шага.
     *
     * Только последняя: прежняя настройка устарела в тот же миг, как зритель
     * нажал следующую клавишу. Отдавать обе — ровно то наложение сессий,
     * из-за которого вендор и умирает.
     */
    fun keepsLatest(pending: Boolean, newer: Boolean): Boolean = pending && newer
}
