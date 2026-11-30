// ShootStand.kt — контракт стенда съёмки скриншотов и точка его включения
// Автор: SnowCat

package ru.vpro.android.livetv

import android.util.Log

/**
 * Стенд съёмки скриншотов: подкладывает в интерфейс данные и картинку там, где
 * настоящее железо дать их не может.
 *
 * На Android TV в эмуляторе нет ни тюнера, ни TvProvider, поэтому главный экран
 * показывает оформленную причину, а список каналов и программа пусты: магазинные
 * кадры этих режимов из эмулятора снять нельзя. Стенд подменяет чтение
 * провайдера демонстрационным набором и рисует подготовленный кадр вместо
 * аппаратного видеослоя.
 *
 * Реализация лежит в source-set `demo`, который подключён только к сборкам
 * `debug` и `universal`: в магазинную сборку не попадает ни класс, ни картинка.
 * В основном коде остаются только развилки, закрытые флагом `isDebuggable` и
 * отдельным аргументом запуска `--es livetv_open shoot`.
 */
internal interface ShootStand {

    // MARK: - Публичные методы

    /**
     * Включает стенд: готовит картинку, подменяет список каналов и настраивает
     * первый канал. false — данные не подготовлены, экран остаётся обычным.
     */
    fun start(activity: MainActivity): Boolean

    /**
     * Подменяет чтение списка каналов. true — список демонстрационный, до
     * провайдера никто не доходился; вызывается из обычной загрузки каналов.
     */
    fun injectChannels(activity: MainActivity): Boolean

    /** Есть ли у канала картинка (телевидение) или только звук (радио). */
    fun hasVideo(activity: MainActivity, index: Int): Boolean

    /**
     * Настраивает канал без тюнера: показывает подготовленный кадр и собирает
     * экран канала. true — канал показан, реального tune не было.
     */
    fun tune(activity: MainActivity, index: Int): Boolean
}

// MARK: - Включение стенда

/** Имя класса вне магазинной сборки: ищется рефлексией, как замерный спайк.  */
private const val STAND_CLASS = "ru.vpro.android.livetv.demo.ShootStandImpl"

/**
 * Поднимает стенд съёмки. В сборке без класса `demo` запуск остаётся обычным
 * экраном: здесь ловится отсутствие класса, и ничего не происходит.
 */
internal fun MainActivity.startShootStand(): Boolean {
    if (shootStand != null) {
        return true
    }
    val stand = try {
        Class.forName(STAND_CLASS).getDeclaredConstructor().newInstance()
    } catch (ignored: ClassNotFoundException) {
        Log.w(MainActivity.TAG, "стенд съёмки: недоступен в этой сборке")
        return false
    } catch (ignored: Throwable) {
        Log.w(MainActivity.TAG, "стенд съёмки: класс не поднялся")
        return false
    }
    if (stand !is ShootStand) {
        Log.w(MainActivity.TAG, "стенд съёмки: класс не подходит по контракту")
        return false
    }
    // Ссылка ставится до запуска: сам стенд настраивает первый канал, и этот
    // путь должен уже уйти в стенд, а не к тюнеру.
    shootStand = stand
    if (!stand.start(this)) {
        shootStand = null
        Log.w(MainActivity.TAG, "стенд съёмки: данные не подготовлены")
        return false
    }
    Log.i(MainActivity.TAG, "стенд съёмки: включён — каналы, программа и картинка демонстрационные")
    return true
}
