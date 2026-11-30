// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Тема приложения — единственный источник цвета.
 *
 * Базовые оттенки лежат в палитре, а группы ниже описывают роль: текст,
 * поверхность, линия, состояние, сцена. Все экраны — телевизор, телефон,
 * диалоги и GL-сцена «О программе» — берут цвет только отсюда, поэтому правка
 * оттенка в одном месте меняет его везде, без расхождений между панелями.
 *
 * `UiTokens` (телевизионная вёрстка) и `PhoneUi` (мобильная) остаются
 * именами-ссылками на эти значения — их читает существующий код, а значения
 * живут здесь.
 *
 * Автор: SnowCat.
 */
internal object UiTheme {

    // MARK: - Палитра

    /** Основной текст: почти белый с холодным оттенком. */
    @JvmField val ink = 0xFFE8F1F8.toInt()

    /** Второй уровень текста: подписи и пояснения. */
    @JvmField val muted = 0xFF8FB3C9.toInt()

    /** Третий уровень: служебные подписи, счётчики, подсказки. */
    @JvmField val dim = 0xFF5F7A8C.toInt()

    /** Акцент интерфейса. */
    @JvmField val accent = 0xFF75CFFF.toInt()

    /** Сигнал: видео идёт, тюнер в порядке. */
    @JvmField val signal = 0xFF5FE3C0.toInt()

    /** Эфир: точка, метки «сейчас в эфире». */
    @JvmField val live = 0xFFFF5A5F.toInt()

    /** Избранное: звезда и метки. */
    @JvmField val favourite = 0xFFFFC65C.toInt()

    /** Подтверждение: зелёные подписи и ярлыки. */
    @JvmField val green = 0xFF6EE7A8.toInt()

    /** Белый на 80%: текст поверх видео. */
    @JvmField val white80 = 0xCCFFFFFF.toInt()

    /** Белый на 20%: мягкая заливка и линии поверх видео. */
    @JvmField val whiteSoft = 0x33FFFFFF

    @JvmField val transparent = 0x00000000
    @JvmField val black = 0xFF000000.toInt()

    // MARK: - Текст

    /** Роли текста: сюда смотрят все подписи, заголовки и метки. */
    object Text {
        @JvmField val primary = UiTheme.ink
        @JvmField val secondary = UiTheme.muted
        @JvmField val tertiary = UiTheme.dim
        @JvmField val accent = UiTheme.accent
        @JvmField val signal = UiTheme.signal
        @JvmField val live = UiTheme.live
        @JvmField val favourite = UiTheme.favourite
        @JvmField val confirm = UiTheme.green
        /** Текст поверх видео и сцены. */
        @JvmField val onMedia = UiTheme.white80
    }

    // MARK: - Поверхности

    /** Фоны экранов, панелей, диалогов и плашек. */
    object Surface {
        /** Фон экрана канала. */
        @JvmField val screen = 0xFF070C13.toInt()

        /** Второй фон экрана: подложка этапа. */
        @JvmField val screenDark = 0xFF0A111A.toInt()

        /** Верх и низ градиента фона (аврора телефона). */
        @JvmField val screenTop = 0xFF0C1624.toInt()
        @JvmField val screenBottom = 0xFF05080C.toInt()

        /**
         * Боковые панели: градиент, показывающий эфир.
         *
         * Плотность поднята дважды по одному и тому же замечанию владельца
         * (05.11.2026): сначала тихий край с 61 % до 78 %, затем — по просьбе
         * «в общей настройке цветов сделать диалоги менее прозрачными» —
         * 88 % → 78 % стали 95 % → 90 %. На светлом кадре картинка больше не
         * проступает под строками списка; десятая доля эфира осталась у
         * внутреннего края как намёк, что канал продолжает играть.
         */
        @JvmField val panelFrom = 0xF20B1220.toInt()
        @JvmField val panelTo = 0xE60B1220.toInt()

        /** Плотная панель: высокий контраст и «плотные панели». */
        @JvmField val panelSolid = 0xFF0B1220.toInt()

        /** Тарелка плашки и подписи на видео. */
        @JvmField val plate = 0xCC0A1118.toInt()

        /** Мягкая заливка внутри тарелки. */
        @JvmField val plateSoft = 0x1FFFFFFF

        /**
         * Плашка мультивью: та же тарелка тише (было 60 %). Подписи панелей
         * читаются поверх двух картинок сразу.
         */
        @JvmField val plateDim = 0xC80A1118.toInt()

        /**
         * Тарелка диалога: без прозрачности.
         *
         * Диалог закрывает часть экрана целиком, и владелец дважды просил
         * сделать его менее прозрачным (05.11.2026: «диалоги стали очень
         * прозрачными», затем «сделать диалоги менее прозрачными»). Поэтому
         * плотность полная — эфир под диалогом не просвечивает вовсе, и
         * настройка «Прозрачность панелей» к модалкам больше не относится:
         * она осталась у боковых панелей, где показ эфира и задуман.
         */
        @JvmField val dialog = 0xFF0B1220.toInt()

        /** Тарелка без прозрачности: карточки и плашки, за которыми нет эфира. */
        @JvmField val card = 0xFF0A1118.toInt()

        /** Глубокая карточка телефона: кнопки и подложки на тёмном. */
        @JvmField val cardDeep = 0xFF07111A.toInt()

        /**
         * Затемнение под диалогом телефона. Плотнее прежнего (65 % → 80 % →
         * 90 %): шторка обязана отделяться от подложки, иначе диалог читается
         * прозрачным на светлом фоне списка. Тот же заход 05.11.2026, что и у
         * плотности диалогов.
         */
        @JvmField val scrim = 0xE6000000.toInt()

        /** Подсказка-сообщение телефона. */
        @JvmField val snack = 0xEE0A1118.toInt()

        /** Плашка сообщения о состоянии канала. */
        @JvmField val chip = 0xE60A1118.toInt()

        /** Сообщение поверх экрана: максимально плотное (95 %). */
        @JvmField val message = 0xF2000000.toInt()

        /** Панель информации: 98 %, подпись не тонет в кадре и эфир почти скрыт. */
        @JvmField val info = 0xFA0A1118.toInt()

        /** Карточка программы передач: диалог, поэтому без прозрачности. */
        @JvmField val scheduleCard = 0xFF0A1118.toInt()

        /** Нижняя навигация телефона. */
        @JvmField val bar = 0xF20A1118.toInt()

        /** Призрачная заливка строки телефона: 8% белого. */
        @JvmField val ghost = 0x14FFFFFF

        /** Совсем лёгкая заливка строки телефона: 5% белого. */
        @JvmField val ghostSoft = 0x0DFFFFFF

        /** Панель HUD полёта в кадре игры. */
        @JvmField val hudPanel = 0x55071018
    }

    // MARK: - Линии

    object Line {
        @JvmField val hairline = 0x1FFFFFFF
        @JvmField val hairlineStrong = 0x4DFFFFFF
        /** Обводка акцентом: рамки кнопок телефона. */
        @JvmField val accentStroke = 0x5575CFFF
    }

    // MARK: - Состояния

    /** Подсветка выбора, нажатия и фокуса. */
    object State {
        @JvmField val selected = 0x2E75CFFF
        @JvmField val selectedSoft = 0x3375CFFF
        @JvmField val focus = 0x1F75CFFF
        @JvmField val pressed = 0x1475CFFF
        @JvmField val currentSoft = 0x1A75CFFF
        @JvmField val currentBar = 0x4D75CFFF
        @JvmField val accentSoft = 0x2675CFFF
        @JvmField val accentBlock = 0x1475CFFF
        @JvmField val favPressed = 0x66FFC65C.toInt()
        @JvmField val favFocus = 0x33FFC65C
        @JvmField val favIdle = 0x26FFC65C
        @JvmField val liveSoft = 0x26FF5A5F
        /** Метка эфира на 8%: кнопки и чипы телефона. */
        @JvmField val liveGhost = 0x14FF5A5F
        @JvmField val signalSoft = 0x265FE3C0
    }

    // MARK: - Сцена «О программе»

    /** Космос закрытого экрана и полёта: те же цвета в вёрстке и в шейдерах. */
    object Space {
        @JvmField val background = 0xFF050A12.toInt()
        @JvmField val mid = 0xFF0A1624.toInt()
        @JvmField val bottom = 0xFF06101B.toInt()
        @JvmField val glow = 0x5575CFFF
        @JvmField val glowSoft = 0x2575CFFF
        @JvmField val signalGlow = 0x665FE3C0.toInt()
        @JvmField val blueGlow = 0x446A8DFF
        @JvmField val star = 0x00D9F2FF
        @JvmField val shadow = 0xAA000000.toInt()
        @JvmField val scrimTop = 0x00050A12
        @JvmField val scrimMid = 0x99050A12.toInt()
        @JvmField val scrimBottom = 0xF2050A12.toInt()
        @JvmField val hull = 0xF50B1622.toInt()
        @JvmField val rock = 0xFF1C2A3A.toInt()
        @JvmField val rockEdge = 0x99A6C6DC.toInt()
        /** Песочно-рыжий обитатель астероида: отличается от янтарного кота. */
        @JvmField val dog = 0xFFE3A96B.toInt()
    }

    // MARK: - Пульт на телефоне

    /** Объёмная отрисовка пульта: корпус, крестовина и кнопки. */
    object Remote {
        @JvmField val outline = 0x4D8FB3C9.toInt()
        @JvmField val glossTop = 0x33FFFFFF
        @JvmField val glossFade = 0x00FFFFFF
        @JvmField val dpadFaceTop = 0xFF34455A.toInt()
        @JvmField val dpadFaceMid = 0xFF1A2635.toInt()
        @JvmField val dpadFaceBottom = 0xFF0C131C.toInt()
        @JvmField val dpadWell = 0xFF0B1119.toInt()
        @JvmField val dpadKeyTop = 0xFF2B3B4E.toInt()
        @JvmField val dpadKeyBottom = 0xFF111923.toInt()
        @JvmField val dpadArrow = 0xFF9FB6C8.toInt()
        @JvmField val dpadButtonTop = 0xFF3D526A.toInt()
        @JvmField val dpadButtonBottom = 0xFF1A2634.toInt()
        @JvmField val keyTop = 0xFF243346.toInt()
        @JvmField val keyBottom = 0xFF101923.toInt()
        @JvmField val bodyTop = 0xFF1B2636.toInt()
        @JvmField val bodyBottom = 0xFF070C14.toInt()
        @JvmField val bodyShadow = 0xFF04080E.toInt()
        @JvmField val shadow = 0x66000000
        @JvmField val accentGlow = 0x6675CFFF
        @JvmField val glossStrong = 0x55FFFFFF
        @JvmField val hintLine = 0x338FB3C9.toInt()
        @JvmField val labelMuted = 0xFF3E5568.toInt()
        @JvmField val keyFaceTop = 0xFF253243.toInt()
        @JvmField val keyFaceBottom = 0xFF111A26.toInt()
    }

    // MARK: - Каналы цвета для GL

    /** Красная, зелёная и синяя доли 0..1 — для шейдеров сцены. */
    @JvmStatic
    fun red(color: Int): Float = ((color shr 16) and 0xFF) / 255f

    @JvmStatic
    fun green(color: Int): Float = ((color shr 8) and 0xFF) / 255f

    @JvmStatic
    fun blue(color: Int): Float = (color and 0xFF) / 255f

    /** Альфа 0..1 — для шейдеров сцены. */
    @JvmStatic
    fun alpha(color: Int): Float = ((color ushr 24) and 0xFF) / 255f
}
