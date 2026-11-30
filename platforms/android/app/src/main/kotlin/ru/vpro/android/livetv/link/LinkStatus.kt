// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Состояние связи с телевизором — единственный ответ на вопросы «есть ли связь»
 * и «откуда данные на экране».
 *
 * Зачем отдельный тип: раньше каждый экран телефона считал свой ответ сам —
 * шапка эфира складывала `isPaired() || isTvBacked()`, вкладка «Связка» смотрела
 * только `isPaired()`, строка источника на «Каналах» — только `isTvBacked()`,
 * а «Программа» показывала демо-подпись даже при живых данных с телевизора.
 * Отсюда расхождение: на одном экране «на связи», на другом «нет сети», а на
 * третьем подпись не обновлялась вовсе, потому что обновлял её только экран,
 * который был открыт.
 *
 * Теперь состояние собирается здесь одним вызовом [of] и дальше только
 * читается: и индикация (точка, чип, подпись «на связи»), и подпись источника
 * данных, и строка диагностики берут один и тот же снимок.
 *
 * Единицы состояния:
 * - [Mode] — есть ли связь (не сопряжено / на связи / сопряжено, но связи нет);
 * - [Source] — откуда данные на экранах (живой телевизор, его кэш, сеть, демо).
 *
 * Состояние неизменяемое: его нельзя «подправить» на месте, поэтому экраны не
 * могут разойтись — они видят либо старый снимок целиком, либо новый.
 *
 * Автор: SnowCat.
 */
internal class LinkStatus private constructor(
    /** Телевизор сопряжён: адрес сохранён, токен есть. */
    @JvmField val paired: Boolean,
    /** Живая связь прямо сейчас: сокет открыт и отвечает. */
    @JvmField val connected: Boolean,
    /**
     * Сопряжение сохранено, но телевизор отвергает его секрет: ответ 401 или
     * отказ в рукопожатии. Это не «ТВ выключен» — вход не пустят, пока
     * телефон не сопрягут заново, и молчать об этом нельзя.
     */
    @JvmField val pairingStale: Boolean,
    /** Данные на экранах пришли с телевизора (хотя бы раз). */
    @JvmField val hasTvData: Boolean,
    /** Идёт обновление своего источника (только без данных с телевизора). */
    @JvmField val refreshing: Boolean,
    /** Свой источник отдал настоящий список каналов (а не демо-набор). */
    @JvmField val realData: Boolean,
    /** Последнее обновление своего источника не удалось. */
    @JvmField val failed: Boolean,
    /** Адрес сопряжённого телевизора или пустая строка. */
    @JvmField val address: String,
    /** Когда телевизор последний раз отдавал состояние, мс. */
    @JvmField val lastUpdateAt: Long,
    /**
     * Нижняя строка экрана канала телевизора: «настройка · слабый сигнал ·
     * звук есть» или текст экрана проблемы. Телефон печатает её как есть.
     */
    @JvmField val note: String,
    /** Эта строка говорит о неисправности: на телевизоре она красная. */
    @JvmField val noteError: Boolean
) {

    // MARK: - Вложенные типы

    /** Есть ли связь. Три положения — ровно то, что видит человек. */
    internal enum class Mode {
        /** Телевизор не сопряжён: подключаться не к чему. */
        NOT_PAIRED,
        /** Сопряжён и связь есть: данные идут живьём. */
        ONLINE,
        /** Сопряжён, но связи нет: на экранах последние данные с телевизора. */
        OFFLINE
    }

    /** Откуда данные на экранах. */
    internal enum class Source {
        /** Живые данные с телевизора. */
        TV_LIVE,
        /** Кэш телевизора: связи нет, показано последнее, что он отдал. */
        TV_CACHE,
        /** Свой источник ещё грузится. */
        LOADING,
        /** Каналы из открытого каталога. */
        NETWORK,
        /** Каталог уже был: показан кэш, обновление не удалось. */
        NETWORK_CACHE,
        /** Демонстрационный набор. */
        DEMO,
        /** Демонстрационный набор, сети нет. */
        DEMO_OFFLINE
    }

    // MARK: - Состояние

    /** Связь: три положения, по ним рисуются точка, подпись и доступность. */
    @JvmField
    val mode: Mode = when {
        !paired -> Mode.NOT_PAIRED
        connected -> Mode.ONLINE
        else -> Mode.OFFLINE
    }

    /** Откуда данные: по этому подписаны источник и строка диагностики. */
    @JvmField
    val source: Source = when {
        hasTvData -> if (connected) Source.TV_LIVE else Source.TV_CACHE
        refreshing -> Source.LOADING
        realData -> if (failed) Source.NETWORK_CACHE else Source.NETWORK
        failed -> Source.DEMO_OFFLINE
        else -> Source.DEMO
    }

    /** Связь есть прямо сейчас. */
    val online: Boolean get() = mode == Mode.ONLINE

    /** Данные пришли с телевизора — живьём или из его кэша. */
    val fromTv: Boolean get() = source == Source.TV_LIVE || source == Source.TV_CACHE

    /**
     * Действия экранов заперты: телефон сопряжён, но связи нет. Списки при
     * этом остаются видимыми — прячется не содержимое, а возможность действовать.
     */
    val actionsLocked: Boolean get() = mode == Mode.OFFLINE

    /**
     * Демонстрационные каналы разрешены только несопряжённому телефону: для
     * пары «телефон + телевизор» демо-набор не замена эфиру, и показывать его
     * нельзя ни при потере связи, ни до первого ответа телевизора.
     */
    val demoAllowed: Boolean get() = !paired

    /**
     * Нужна ли помощь по сопряжению: пара сохранена, а связи нет — значит, пульт
     * заперт и ждать сам по себе нечего. Карточка «Сканировать QR-код / Ввести
     * адрес и код» обязана появляться при ЛЮБОЙ потере связи, а не только при
     * отвергнутом секрете: телевизор мог потерять сервер (отказ, перезагрузка
     * прошивки, сменившийся адрес), и тогда новый код — единственный путь
     * обратно к эфиру. Причину различает подпись ([pairingStale]).
     */
    val needsPairingHelp: Boolean get() = mode == Mode.OFFLINE

    /** Строка состояния говорит о неисправности (её красят красным). */
    val fault: Boolean get() = when (mode) {
        Mode.ONLINE -> noteError
        Mode.NOT_PAIRED -> failed
        // Связи нет, но данные — последние с телевизора: это не ошибка экрана,
        // про потерю связи уже сказано подписью источника. Другое дело отвергнутый
        // секрет: здесь молчать «нет связи» нельзя, actionsLocked не снимется сам.
        Mode.OFFLINE -> pairingStale
    }

    /** Текстовая сигнатура снимка: по ней видно, нужно ли перерисовывать экран. */
    fun signature(): String = mode.name + "|" + source.name + "|" + note + "|" + noteError +
        "|" + lastUpdateAt + "|" + address + "|" + pairingStale

    // MARK: - Сборка

    companion object {

        /**
         * Отказ ли это именно сопряжения, а не отсутствие связи.
         *
         * Телевизор отвечает `{"error":"unauthorized"}` на 401, а клиент
         * оборачивает код состояния в `http 401` — обоими словами правило
         * узнаёт «секрет больше не пускают». Таймаут, «нет маршрута» и пустой
         * ответ к сопряжению отношения не имеют: там адрес мог просто не жить.
         */
        @JvmStatic
        fun isPairingRejected(error: String?): Boolean {
            if (error.isNullOrEmpty()) return false
            val value = error.lowercase()
            return value.contains("unauthorized") || value.contains("401") ||
                value.contains("invalid code")
        }

        /**
         * Чистая сборка из признаков: телефона и телевизора здесь нет, поэтому
         * правила «когда на связи» и «откуда данные» проверяются юнит-тестами.
         * Признаки живых систем собирает [PhoneLinkUi.status].
         */
        @JvmStatic
        fun create(
            paired: Boolean,
            connected: Boolean,
            hasTvData: Boolean,
            refreshing: Boolean,
            realData: Boolean,
            failed: Boolean,
            address: String = "",
            lastUpdateAt: Long = 0L,
            note: String = "",
            noteError: Boolean = false,
            pairingStale: Boolean = false
        ): LinkStatus = LinkStatus(
            paired = paired,
            connected = connected,
            pairingStale = if (paired) pairingStale else false,
            hasTvData = hasTvData,
            refreshing = refreshing,
            realData = realData,
            failed = failed,
            address = address,
            lastUpdateAt = lastUpdateAt,
            note = note,
            noteError = noteError
        )
    }
}
