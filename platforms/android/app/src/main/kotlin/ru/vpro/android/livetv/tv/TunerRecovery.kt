// TunerRecovery.kt — правила восстановления сессии тюнера после отказа.
// Автор: SnowCat

package ru.vpro.android.livetv

/**
 * Когда и как повторять настройку канала, если входной сервис тюнера отказал.
 *
 * Отказ приходит двумя путями: [android.media.tv.TvView] сообщает
 * `onConnectionFailed`/`onDisconnected` (сессия не поднялась или оборвалась) и
 * тогда `tune` надо повторить самому. На опорном ТВ (MTK MT5891, Android 8.0)
 * сервис эфира после аварии перезапускается не сразу: первые попытки попадают
 * в ещё не поднятый процесс и падают, а через несколько секунд тот же `tune`
 * проходит. Поэтому три попытки подряд с шагом 1,2 с (как было раньше) тратили
 * весь бюджет раньше, чем сервис успевал встать, и экран оставался с причиной
 * отказа до перезапуска приложения.
 *
 * Здесь только чистая арифметика повторов — без Android и без побочных
 * эффектов, поэтому правила закрыты юнит-проверками
 * ([ru.vpro.android.livetv.TunerRecoveryTest]).
 */
internal object TunerRecovery {

    /**
     * Задержки перед повторами, мс. Сумма — 18,7 с: этого хватает, чтобы
     * система успела перезапустить отказавший входной сервис, и мало, чтобы
     * зритель не сидел перед плашкой дольше.
     *
     * Первый повтор быстрый: чаще всего отказ разовый (гонка при возврате в
     * окно), и картинка возвращается почти сразу.
     */
    private val DELAYS_MS = longArrayOf(1200L, 2500L, 5000L, 10000L)

    /** Сколько всего повторов разрешено на один отказ. */
    val maxAttempts: Int
        get() = DELAYS_MS.size

    /**
     * Пауза перед повтором номер [attempt] (нумерация с единицы). Для значений
     * вне диапазона возвращается крайняя задержка: вызывающий код не должен
     * получать «ноль» из-за собственной опечатки и зацикливаться.
     */
    fun delayMs(attempt: Int): Long {
        if (DELAYS_MS.isEmpty()) return 0L
        val index = (attempt - 1).coerceIn(0, DELAYS_MS.size - 1)
        return DELAYS_MS[index]
    }

    /** Бюджет повторов исчерпан: дальше ждём действия зрителя. */
    fun exhausted(attempts: Int): Boolean = attempts >= DELAYS_MS.size

    /** Учесть сделанный повтор. */
    fun nextAttempts(attempts: Int): Int = attempts + 1

    /**
     * Нужно ли вообще повторять настройку прямо сейчас.
     *
     * Не повторяем: когда экран в фоне (там своя ветка возврата), когда сессия
     * уже жива (значит, отказ был разовым и всё поднялось) и когда неизвестно,
     * что именно настраивать.
     */
    fun shouldRetry(
        attempts: Int,
        suspended: Boolean,
        sessionActive: Boolean,
        hasInput: Boolean,
        hasChannel: Boolean
    ): Boolean {
        if (suspended || sessionActive || !hasInput || !hasChannel) return false
        return !exhausted(attempts)
    }

    // MARK: - Здоровье входа тюнера

    /**
     * Сколько подряд чтений `TvInputManager.getInputState` показали, что вход
     * не в строю. Состояния (Android): 0 — подключён, 1 — подключён в
     * ждущем режиме, 2 — отключён. Чисел здесь достаточно, чтобы не тянуть
     * Android в чистую логику; соответствие держит [isInputBroken].
     */
    fun nextStrikes(state: Int, strikes: Int): Int =
        if (isInputBroken(state)) strikes + 1 else 0

    /** Вход отключён: сессия может числиться живой, а картинки не будет. */
    fun isInputBroken(state: Int): Boolean = state == INPUT_STATE_DISCONNECTED

    /**
     * Пора пересоздавать сессию: два чтения подряд увидели мёртвый вход.
     * Одно чтение — мало, состояние меняется и во время обычной настройки.
     */
    fun needsRepair(strikes: Int): Boolean = strikes >= REPAIR_STRIKES

    /** `TvInputManager.INPUT_STATE_DISCONNECTED` без зависимости от Android. */
    const val INPUT_STATE_DISCONNECTED: Int = 2

    /** Сколько проверок подряд должны увидеть мёртвый вход. */
    const val REPAIR_STRIKES: Int = 2

    /**
     * Период сторожа, мс. Раз в 20 с при живом эфире — незаметная для тюнера
     * нагрузка (один binder-вызов), а зависший вход возвращается к жизни
     * примерно за полминуты без перезапуска приложения.
     */
    const val HEALTH_CHECK_MS: Long = 20000L
}
