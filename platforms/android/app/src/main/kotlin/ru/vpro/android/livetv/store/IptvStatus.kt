// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Снимок состояния дополнения из открытого каталога IPTV.
 *
 * Модель нарочно простая и неизменяемая: её читают настройки, диагностика и
 * панель информации, а собирает [IptvSync] на главном потоке. Ни одно поле не
 * тянет за собой сетевых чтений — экран никогда не ждёт синхронизацию.
 *
 * `enabled` — настройка включена; `syncing` — синхронизация идёт прямо сейчас;
 * `lastSyncAt` — когда последний раз синхронизация завершилась успехом
 * (0 — ни разу); `matched` — сколько тюнерных каналов сопоставлено каталогу;
 * `programs` — сколько передач каталога дошло до показа; `error` — короткая
 * причина последнего отказа (пустая строка — отказа не было).
 *
 * Автор: SnowCat.
 */
internal class IptvStatus(
    @JvmField val enabled: Boolean,
    @JvmField val syncing: Boolean,
    @JvmField val lastSyncAt: Long,
    @JvmField val matched: Int,
    @JvmField val programs: Int,
    @JvmField val source: String,
    @JvmField val error: String
) {

    /** Дополнение есть и настройка включена: интерфейсу есть что показать. */
    fun hasData(): Boolean = enabled && matched > 0 && error.isEmpty()

    companion object {
        @JvmField
        val OFF: IptvStatus = IptvStatus(false, false, 0L, 0, 0, "", "")
    }
}
