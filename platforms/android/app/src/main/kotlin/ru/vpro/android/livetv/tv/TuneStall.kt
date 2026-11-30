// TuneStall.kt — правила восстановления, когда настройка принята, а видео не пришло.
// Автор: SnowCat

package ru.vpro.android.livetv

/**
 * Когда пересоздавать сессию тюнера, если `TvView.tune()` вернул OK, а
 * видеосигнала нет.
 *
 * Отказ этого вида отличается от `onConnectionFailed`: сервис тюнера жив,
 * команда принята, но картинки не будет. На опорном ТВ (MTK MT5891,
 * Android 8.0, "globe") вендорская сессия застревает в состоянии «телевизор уже
 * играет»: в журнале
 * `onTune, url not contain (com.mediatek.tvinput) (true == bPlaying) return false!`
 * и сразу за ним `mtkTvChannelInfo is null,return`. Повторный `tune` в той же
 * сессии остаётся проигнорированным — вендор считает, что канал уже настроен,
 * поэтому спасает только пересоздание сессии (`reset()` + `tune()`).
 *
 * Правила отделены от Android и закрыты юнит-проверками
 * ([ru.vpro.android.livetv.tv.TuneStallTest]).
 */
internal object TuneStall {

    /**
     * Пауза перед проверкой номер [attempt] (с нуля).
     *
     * Сначала быстрые проверки: обычная настройка на этом ТВ отдаёт первый
     * кадр за 0,3–2,5 с, поэтому проверка раньше этого срока дёргала бы тюнер
     * вхолостую. После трёх честных попыток шаг становится спокойным, но
     * повторы не прекращаются: сервис эфира может подняться через десятки
     * секунд, а зритель всё это время остаётся у чёрного экрана.
     */
    fun watchDelayMs(attempt: Int): Long {
        if (attempt <= 0) return FIRST_WATCH_MS
        if (attempt == 1) return SECOND_WATCH_MS
        if (attempt == 2) return THIRD_WATCH_MS
        return CALM_RETRY_MS
    }

    /** Учесть сделанный повтор. */
    fun nextAttempt(attempts: Int): Int = attempts + 1

    /** Номер попытки, который видит зритель в строке состояния (1…3). */
    fun visibleAttempt(attempts: Int): Int = attempts.coerceIn(1, VISIBLE_ATTEMPTS)

    /**
     * Нужно ли пересоздавать сессию прямо сейчас.
     *
     * Не трогаем: экран в фоне, снимок съёмки (там нет настоящего тюнера),
     * аудиоканал, неизвестный канал и сессию, у которой уже есть картинка или
     * звук, — отказ был разовым, и пересоздание только отнимет кадр.
     */
    fun shouldRecover(
        attempts: Int,
        suspended: Boolean,
        shootStand: Boolean,
        audioChannel: Boolean,
        hasChannel: Boolean,
        hasInput: Boolean,
        hasChannelUri: Boolean,
        mediaReady: Boolean,
        unknownReason: Boolean = true
    ): Boolean {
        if (suspended || shootStand || audioChannel) return false
        if (!hasChannel || !hasInput || !hasChannelUri) return false
        if (mediaReady) return false
        // Слабый сигнал, «только звук» и буферизация — честные состояния
        // канала: пересоздание сессии их не исправит, а только отнимет картинку
        // у соседнего канала и займёт тюнер бесконечными перестройками.
        if (!unknownReason) return false
        return attempts >= 0
    }

    /**
     * Считается ли поток готовым — по признакам того же канала, а не вообще.
     *
     * Прежнее утверждение «есть любой звук — значит настройка удалась» губило
     * именно ту ситуацию, ради которой сторож и поставлен: картинка пропала, а
     * дорожки прежнего канала ещё лежат в сессии, и сторож, вместо того чтобы
     * пересоздать её, разжимал руки. Поэтому для видеоканала один только звук
     * не доказательство — доказательство видеодорожка или объявленное видео.
     *
     * Аудиоканал (радио) судится по аудиодорожке: картинки у него нет по самой
     * природе канала, и требовать её — значит заставить сторож вечно
     * пересобирать живое радио.
     */
    fun mediaReady(
        audioChannel: Boolean,
        hasAudioTrack: Boolean,
        hasVideoTrack: Boolean,
        videoAnnounced: Boolean
    ): Boolean = if (audioChannel) hasAudioTrack else hasVideoTrack || videoAnnounced

    /**
     * Сколько кадров анимации пропустить: пока зритель смотрит на экран
     * «настройка», индикатор живёт на полной частоте, но долгое ожидание без
     * сигнала не имеет права занимать весь кадр.
     *
     * По журналу опорного ТВ простаивающий экран на полной частоте давал
     * 85 % процессора и 99,98 % пропущенных кадров — при живом эфире на этом
     * же слое 50 к/с. Поэтому через [CALM_AFTER_MS] индикатор переходит на
     * каждый второй кадр, а через [STILL_AFTER_MS] — на каждый четвёртый:
     * кольцо всё ещё дышит, а тюнер получает процессор.
     */
    fun frameStride(shownMs: Long): Int {
        if (shownMs < CALM_AFTER_MS) return 1
        if (shownMs < STILL_AFTER_MS) return 2
        return 4
    }

    /** Первая проверка: тюнер на этом ТВ отдаёт кадр заметно позже неё. */
    const val FIRST_WATCH_MS: Long = 3000L

    /** Вторая проверка. */
    const val SECOND_WATCH_MS: Long = 5000L

    /** Третья проверка. */
    const val THIRD_WATCH_MS: Long = 9000L

    /** Спокойный шаг после исчерпания быстрых попыток, мс. */
    const val CALM_RETRY_MS: Long = 30000L

    /** Сколько быстрых попыток показывает строка состояния. */
    const val VISIBLE_ATTEMPTS: Int = 3

    /** Через сколько ожидания индикатор начинает пропускать кадры. */
    const val CALM_AFTER_MS: Long = 15000L

    /** Через сколько ожидания индикатор остаётся почти статичным. */
    const val STILL_AFTER_MS: Long = 60000L
}
