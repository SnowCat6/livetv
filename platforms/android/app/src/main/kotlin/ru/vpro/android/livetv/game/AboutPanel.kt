// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Диалог «О программе» — та же форма, что у диалога связки с телефоном:
 * карточка на плотной тарелке поверх идущего эфира. Канал продолжает играть:
 * диалог занимает центр экрана, картинка и звук живут вокруг него, поэтому
 * гасить тюнер на время полёта и восстанавливать после него больше не нужно.
 *
 * В карточке — окно в космос: GL-сцена ([KGameView]) готовится с момента
 * появления диалога — поток, EGL-контекст, все шейдеры и текстуры. Поверх
 * окна стоит крупный корабль витрины (тот же SVG, что и в игре): зритель
 * видит не пустой фон, а готовый к старту корабль.
 *
 * «Играть» — не мгновенная команда: карточка растворяется, сцена занимает
 * экран, а крупный корабль уменьшается до игрового размера, пока игровой
 * поток дособирает краску. Старт уходит только когда готовы и краска, и
 * полноэкранный кадр, поэтому мир раскладывает камни по экрану, а не по
 * маленькому окну превью.
 *
 * Автор: SnowCat.
 */
internal class AboutPanel(
    private val host: Host,
    private val context: Context,
    private val phone: Boolean
) : GameSurface.Listener, RemotePanel {

    // MARK: - Вложенные типы

    interface Host {
        fun closeAbout()

        /**
         * Идёт полёт. Хосту это нужно только чтобы не обслуживать клавиши
         * каналов и телефонный пульт: эфир панель не трогает.
         */
        fun setGameMode(active: Boolean)

        /**
         * Предложить лаунчеру ярлык игры на рабочем столе: нажал иконку —
         * и корабль стартует сразу на открывшемся диалоге.
         */
        fun createGameShortcut()
    }

    // MARK: - Свойства

    private val root: FrameLayout
    private val card: LinearLayout
    private val scroll: ScrollView
    /**
     * Окно сцены: единственный носитель игры — GL-поверхность [KGameView],
     * она же рисует космос и полёт одним кадром.
     *
     * Сцена живёт в КОРНЕ диалога, а не в карточке. Внутри `ScrollView` карточка
     * на переходных проходах меряется с нулевой высотой, и поверхность на кадр
     * вставала в левый верхний угол, а потом прыгала на место. Здесь место
     * сцены задаётся координатами и размером места-заглушки в карточке, и
     * прыгать нечему.
     */
    private val scene: FrameLayout
    /** Место окна сцены в карточке: оно и только оно двигает сцену.  */
    private val placeholder: FrameLayout
    /**
     * Непрозрачная подложка окна сцены: закрывает прорезанное отверстие
     * поверхности, пока в неё не пришёл первый кадр игры.
     */
    private val curtain: View
    /**
     * Крупный корабль витрины: тот же SVG, что и в игре, но на весь кадр.
     * Пока игровая сцена собирает краску, он виден зрителю; в момент старта
     * уменьшается до игрового размера и уступает место настоящему кораблю.
     */
    private val hero: FrameLayout
    private val heroSizePx: Int
    /**
     * Маска углов окна: возвращает на уголки носителя цвет рамки. Поверхность
     * скруглиться сама не может — она прорезает в окне прямоугольное отверстие,
     * и его углы выходят за дугу скруглённого бордюра.
     */
    private val cornerMask: View
    private val game: GameSurface
    private val status: TextView
    private val record: TextView
    private val actionRows = ArrayList<TextView>()

    /** Раскладка сцены: в диалоге — по месту-заглушке, в полёте — весь экран. */
    private val sceneParams: FrameLayout.LayoutParams
    private val sceneWidthPx: Int
    private val sceneHeightPx: Int

    /** Запомненные координаты окна сцены в корне диалога.  */
    private var sceneLeft = 0
    private var sceneTop = 0

    /** Идёт полёт: сцена занимает весь корень, карточка спрятана.  */
    private var flyingNow = false

    /** Идёт переход «витрина → полёт»: интерфейс гаснет, корабль уменьшается. */
    private var boarding = false

    /** Корабль витрины уже дошёл до игрового размера. */
    private var heroLanded = false

    /** Игровой поток собрал всю краску полёта. */
    private var flightPrepared = false

    /** Команда старта отправлена: повторно корабль не ставим. */
    private var flightLaunched = false

    /**
     * Номер кадра перехода. `View.postOnAnimation` кладёт шаг в Choreographer,
     * откуда его нельзя снять обычным `removeCallbacks`; устаревший шаг
     * проверяет номер и молча выходит.
     */
    private var transitionToken = 0

    /** Карточка прокручена (телефон): сцена едет вместе с местом-заглушкой.  */
    private val scrollWatcher = android.view.ViewTreeObserver.OnScrollChangedListener {
        syncScenePosition()
    }

    private var selectedAction = 0
    private var isOpen = false

    // MARK: - Инициализация

    init {
        root = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(UiTokens.TRANSPARENT)
            isClickable = true
        }

        scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        root.addView(
            scroll, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                leftMargin = dp(48f)
                rightMargin = dp(48f)
                topMargin = dp(12f)
                bottomMargin = dp(12f)
            }
        )

        val scrollContent = FrameLayout(context)
        scroll.addView(
            scrollContent, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28f), dp(14f), dp(28f), dp(10f))
            background = UiTokens.dialogSurface(context)
            isClickable = true
        }
        scrollContent.addView(
            card, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                topMargin = dp(4f)
                bottomMargin = dp(4f)
            }
        )

        val eyebrow = TextView(context).apply {
            setText(R.string.about_eyebrow)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
        }
        card.addView(eyebrow, wrapParams(0))

        val title = TextView(context).apply {
            setText(R.string.about_title)
            setTextColor(UiTokens.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        card.addView(title, wrapParams(4))

        // Подпись и версия одной строкой: карточка обязана влезть на экран
        // целиком, а сцена — забрать всё оставшееся место.
        val hint = TextView(context).apply {
            text = context.getString(R.string.about_tagline) + " · " +
                    context.getString(R.string.about_version, versionName(), versionCode())
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        card.addView(hint, wrapParams(4))

        // Окно сцены. Размер задаётся явно: от него зависят кадр игры и
        // масштаб HUD, поэтому раскладка подписей здесь ничего не решает.
        val cardWidth = if (phone)
            (screenWidth() * 0.92f).toInt()
        else
            minOf((screenWidth() * 0.40f).toInt(), dp(520f))
        sceneWidthPx = cardWidth - dp((2 * cardPaddingDp + sceneFrameDp).toFloat())
        sceneHeightPx = sceneWidthPx * 9 / 16

        // Место под окно сцены: карточка держит место, а сцена лежит в корне.
        //
        // Фон без рамки намеренно. Раньше у заглушки и у самой сцены была одна
        // и та же плашка с обводкой, и они обязаны были совпасть пиксель в
        // пиксель. Заглушка сдвигается центрированием карточки уже после
        // первого расчёта, поэтому обводки расходились на несколько пикселей —
        // зритель видел двойную рамку вокруг превью. Рамку рисует только сцена,
        // так что удвоение теперь невозможно по построению.
        placeholder = FrameLayout(context).apply {
            background = UiTokens.plate(context, UiTokens.ABOUT_BG, UiTokens.RADIUS_ROW)
        }
        card.addView(
            placeholder, LinearLayout.LayoutParams(
                sceneWidthPx + dp(2f * sceneFrameDp), sceneHeightPx + dp(2f * sceneFrameDp)
            ).apply {
                topMargin = dp(12f)
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )

        scene = FrameLayout(context).apply {
            background = scenePlate()
            setPadding(dp(sceneFrameDp.toFloat()), dp(sceneFrameDp.toFloat()),
                dp(sceneFrameDp.toFloat()), dp(sceneFrameDp.toFloat()))
        }
        sceneParams = FrameLayout.LayoutParams(
            sceneWidthPx + dp(2f * sceneFrameDp), sceneHeightPx + dp(2f * sceneFrameDp)
        )

        game = KGameView(context, this, phone)
        scene.addView(
            game.view(), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Занавеска окна сцены. SurfaceView прорезает в окне отверстие, и до
        // первого кадра в него просвечивает эфир, а слой краски панели
        // полупрозрачный — окно выглядело «стеклом» на канал. Держим окно
        // закрытым своей непрозрачной подложкой и снимаем её по первому кадру.
        // Углы здесь не скругляем: их, как и углы самой поверхности, подрезает
        // маска окна — она лежит последним слоем поверх всего содержимого.
        curtain = View(context).apply {
            // Глубокий космос, а не плоская заливка: в переходе на весь экран
            // этот слой на мгновение остаётся один, и градиент читается как
            // пространство, куда уходит корабль.
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(UiTokens.ABOUT_BG, UiTokens.ABOUT_MID, UiTokens.ABOUT_BOTTOM)
            )
            visibility = View.VISIBLE
        }
        scene.addView(
            curtain, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Крупный корабль витрины. Лежит выше занавески: пока сцена не дала
        // кадр, зритель видит не пустую тарелку, а корабль. При старте он
        // уменьшается до игрового размера, поэтому исчезновение окна витрины
        // читается как «корабль вошёл в игру», а не как смена картинки.
        heroSizePx = (sceneHeightPx * HERO_FRACTION).toInt().coerceAtLeast(dp(44f))
        hero = FrameLayout(context).apply {
            background = heroGlow(heroSizePx)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val heroArt = ImageView(context).apply {
            setImageResource(R.drawable.game_ship)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        hero.addView(
            heroArt, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        scene.addView(
            hero, FrameLayout.LayoutParams(heroSizePx, heroSizePx, Gravity.CENTER)
        )

        // Маска углов окна. Последним слоем и ровно в том же прямоугольнике,
        // что и носитель: `scene` отдаёт детям поле за своей рамкой в 2 dp,
        // поэтому MATCH_PARENT здесь — это и есть окно картинки. Дуга отверстия
        // — дуга бордюра за вычетом волосяной линии: маска доливает и поле
        // рамки, и её линию там, где поверхность всё это прорезала.
        cornerMask = View(context).apply {
            background = CornerMaskDrawable(
                UiTokens.ABOUT_BG,
                dp(UiTokens.RADIUS_ROW.toFloat()).toFloat(),
                dp(sceneFrameDp.toFloat()).toFloat(),
                UiTokens.HAIRLINE_STRONG,
                dp(1f).toFloat()
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        scene.addView(
            cornerMask, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // Сцену кладём в корень последней: она рисуется поверх карточки и
        // закрывает только своё место — то же, что отведено заглушкой.
        root.addView(scene, sceneParams)
        placeholder.addOnLayoutChangeListener(
            object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View?, left: Int, top: Int, right: Int, bottom: Int,
                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                ) {
                    // Следующей итерацией разметки: сразу после layout
                    // заглушка ещё может сдвинуться центрированием карточки.
                    v?.post { syncScenePosition() }
                }
            })

        status = TextView(context).apply {
            setText(R.string.about_scene_preparing)
            setTextColor(UiTokens.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            minHeight = dp(18f)
        }
        card.addView(status, wrapParams(6))

        // Рекорд полёта и счёт зверьков: появляется после первой игры.
        record = TextView(context).apply {
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (phone) 10.5f else 11f)
            gravity = Gravity.CENTER
            // Иконки — те же SVG, что в игре, сконвертированные Android-сборкой.
            setCompoundDrawablesWithIntrinsicBounds(
                R.drawable.game_cat, 0, R.drawable.game_dog, 0
            )
            compoundDrawablePadding = dp(6f)
            visibility = View.GONE
        }
        card.addView(record, wrapParams(2))

        addAction(R.string.about_action_play, 8)
        addAction(R.string.about_action_shortcut, 2)
        styleActions()

        val footer = TextView(context).apply {
            setText(R.string.about_footer)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (phone) 10.5f else 11f)
            gravity = Gravity.CENTER
        }
        card.addView(footer, wrapParams(8))

        val back = TextView(context).apply {
            setText(if (phone) R.string.about_back_touch else R.string.about_back)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
        }
        card.addView(back, wrapParams(2))
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root

    override fun isOpen(): Boolean = isOpen

    /**
     * Показ диалога. Сцена готовится прямо здесь и только здесь: до появления
     * диалога в памяти не держится ни GL-поток, ни скомпилированные программы.
     */
    fun open() {
        isOpen = true
        selectedAction = 0
        styleActions()
        // Диалог всегда открывается собранным, даже если прошлый полёт
        // закрыли на лету.
        setFlightLayout(false)
        scroll.viewTreeObserver.addOnScrollChangedListener(scrollWatcher)
        root.post { syncScenePosition() }
        root.animate().cancel()
        root.alpha = 1f
        root.visibility = View.VISIBLE
        root.bringToFront()
        // Носитель показываем только когда сцена собрана: пустая поверхность —
        // это чёрное окно посреди карточки. Окно до первого кадра закрыто
        // занавеской, иначе сквозь него виден эфир.
        curtain.visibility = View.VISIBLE
        showCarrier(game.isBaseReady())
        if (!game.isBaseReady()) {
            status.setText(R.string.about_scene_preparing)
        }
        prepareScene()
        game.setAmbient(true)
        card.animate().cancel()
        card.alpha = 0f
        card.scaleX = 0.97f
        card.scaleY = 0.97f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(FADE_MS).start()
    }

    fun close() {
        if (!isOpen) {
            root.animate().cancel()
            root.alpha = 1f
            root.visibility = View.GONE
            return
        }
        // Полёт мог идти в этот момент: событие из игрового потока до
        // отсоединённого вида может не дойти, поэтому эфир возвращаем сами.
        val wasFlying = game.isActive()
        isOpen = false
        scroll.viewTreeObserver.removeOnScrollChangedListener(scrollWatcher)
        // Переход мог быть в середине: оба шага отменяем, состояние приводим
        // к собранному диалогу.
        scene.removeCallbacks(muteBroadcast)
        scene.removeCallbacks(restoreDialog)
        scene.removeCallbacks(heroShrinkStart)
        scene.removeCallbacks(retryStart)
        scene.removeCallbacks(fadeHero)
        boarding = false
        transitionToken++
        card.animate().cancel()
        game.setAmbient(false)
        game.stop()
        // Слой носителя убираем из композитора явно: скрытие родителя не
        // гарантирует, что SurfaceView снимет своё окно.
        game.view().visibility = View.GONE
        if (wasFlying) {
            host.setGameMode(false)
        }
        setFlightLayout(false)
        root.animate().cancel()
        root.alpha = 1f
        root.visibility = View.GONE
    }

    /** Система просит память: закрыть GL-контекст, если диалог не виден. */
    fun releaseForMemory() {
        if (!isOpen) {
            game.releaseForMemory()
        }
    }

    /**
     * Старт игры по аргументу запуска или по ярлыку. Сцена к этому моменту уже
     * готовится (или готова), поэтому ждать раскладки не нужно.
     */
    fun startGameFromShortcut() {
        if (!isOpen) {
            return
        }
        startGame()
    }

    /**
     * Клавиши диалога. Пока идёт полёт, клавиши принадлежат сцене; BACK сначала
     * заканчивает игру и только следующий закрывает диалог.
     */
    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!isOpen) return false
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (repeatCount == 0) {
                if (boarding && !game.isActive()) {
                    // Переход ещё не отдал корабль игре: возвращаем витрину.
                    cancelBoarding()
                } else if (game.isActive()) {
                    game.stop()
                } else {
                    host.closeAbout()
                }
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN) {
            if (repeatCount == 0 && !game.isActive()) {
                host.createGameShortcut()
            }
            return true
        }
        if (game.isActive()) {
            return game.handleKey(keyCode, repeatCount)
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selectedAction = if (selectedAction <= 0) actionRows.size - 1 else selectedAction - 1
            styleActions()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            selectedAction = if (selectedAction >= actionRows.size - 1) 0 else selectedAction + 1
            styleActions()
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) && repeatCount == 0
        ) {
            activateAction(selectedAction)
            return true
        }
        // Стрелки и ОК в покое принадлежат диалогу: пусть остальное получит
        // система, а не экран канала под ним.
        return false
    }

    // MARK: - GameSurface.Listener

    override fun onGameActiveChanged(active: Boolean) {
        // Два поверхностных слоя — сцена и видеослой канала — меняют геометрию
        // в разных кадрах: под нагрузкой между ними видны промежуточные кадры
        // (сцена полэкрана, канал в стороне). Поэтому перестраиваем строго по
        // очереди: сначала сцена занимает экран, и только потом убирается канал;
        // на выходе — наоборот. Второй шаг в каждом случае происходит уже под
        // непрозрачной сценой, поэтому виден не может быть в принципе.
        if (active) {
            boarding = false
            scene.removeCallbacks(restoreDialog)
            setFlightLayout(true)
            scene.removeCallbacks(muteBroadcast)
            scene.postDelayed(muteBroadcast, SURFACE_SYNC_MS)
        } else {
            boarding = false
            flightLaunched = false
            scene.removeCallbacks(muteBroadcast)
            host.setGameMode(false)
            updateRecordLine()
            scene.removeCallbacks(restoreDialog)
            scene.postDelayed(restoreDialog, SURFACE_SYNC_MS)
        }
    }

    /**
     * Второй шаг перехода: канал уходит за экран, когда сцена уже на весь
     * экран. Отдельным кадром, чтобы слои не перестраивались одновременно.
     */
    private val muteBroadcast = Runnable {
        if (isOpen && game.isActive()) {
            host.setGameMode(true)
        }
    }

    /** Второй шаг обратного перехода: диалог собирается, когда канал вернулся. */
    private val restoreDialog = Runnable {
        if (isOpen) {
            setFlightLayout(false)
        }
    }

    override fun onGameFinished() {
        updateRecordLine()
    }

    /**
     * Сцена собрана: окно космоса можно показывать. До этого его место держит
     * тарелка карточки — зритель видит диалог, а не чёрный прямоугольник.
     * Занавеска пока остаётся: поверхность ещё не дала ни одного кадра.
     */
    override fun onSceneBaseReady() {
        status.text = ""
        if (!isOpen) {
            return
        }
        showCarrier(true)
    }

    /**
     * Первый кадр сцены в поверхности: снимаем занавеску. Раньше нельзя — в
     * прорезанное SurfaceView отверстие просвечивает эфир. Здесь же — и только
     * здесь — дособирается краска полёта: если начать её до подключения окна,
     * компиляция шейдеров задержит появление сцены на секунды.
     */
    override fun onSceneFirstFrame() {
        if (curtain.visibility == View.VISIBLE) {
            curtain.visibility = View.GONE
        }
        // Новое окно (в том числе развёрнутое на весь экран) — новая проверка
        // готовности: панель узнаёт о ней тем же событием [onFlightPrepared].
        game.prepareFlight()
    }

    override fun onFlightPrepared() {
        flightPrepared = true
        tryStartFlight()
    }

    /**
     * Точка старта корабля — центр окна сцены. Сцена сама считает координаты
     * от своего центра, поэтому смещение нулевое.
     */
    override fun measureLaunchPad(outDp: FloatArray) {
        outDp[0] = 0f
        outDp[1] = 0f
    }

    // MARK: - Приватные методы

    /**
     * Подготовка к полёту: поток кадра, EGL-контекст, шейдеры и текстуры.
     * Небо собирается сразу, остальная краска — по первому кадру сцены
     * ([.onSceneBaseReady]): компиляция идёт на игровом потоке, главный не ждёт.
     */
    private fun prepareScene() {
        game.prewarm()
    }

    /** Носитель виден, только когда сцена способна дать кадр.  */
    private fun showCarrier(visible: Boolean) {
        game.view().visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private fun addAction(textRes: Int, topMarginDp: Int) {
        val row = TextView(context).apply {
            setText(textRes)
            setTextColor(UiTokens.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            minHeight = dp(36f)
            isFocusable = false
            setOnClickListener { activateAction(actionRows.indexOf(this)) }
        }
        card.addView(row, wrapParams(topMarginDp))
        actionRows.add(row)
    }

    private fun styleActions() {
        for (i in actionRows.indices) {
            val row = actionRows[i]
            val active = i == selectedAction
            row.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW)
            else
                null
            row.isSelected = active
            row.setTextColor(if (active) UiTokens.INK else UiTokens.ACCENT)
            row.contentDescription = row.text
            if (active) {
                row.post {
                    val top = row.top + card.top
                    val bottom = row.bottom + card.top
                    val viewTop = scroll.scrollY
                    val viewBottom = viewTop + scroll.height
                    when {
                        top < viewTop -> scroll.smoothScrollTo(0, top)
                        bottom > viewBottom -> scroll.smoothScrollTo(0, bottom - scroll.height)
                    }
                }
            }
        }
    }

    private fun activateAction(index: Int) {
        when (index) {
            0 -> startGame()
            else -> host.createGameShortcut()
        }
    }

    // MARK: - Переход «витрина → полёт»

    /**
     * Старт полёта из витрины. Сначала растворяется карточка, затем сцена
     * занимает весь экран, а крупный корабль уменьшается до игрового размера.
     * Пока идёт переход, игровой поток собирает краску полёта: команда старта
     * уходит только после готовности и полной раскладки сцены. Поэтому мир
     * раскладывает камни по большому кадру, а не по окну превью.
     */
    private fun startGame() {
        if (!isOpen || boarding || game.isActive()) {
            return
        }
        boarding = true
        heroLanded = false
        flightPrepared = false
        flightLaunched = false
        scene.removeCallbacks(heroShrinkStart)
        scene.removeCallbacks(retryStart)
        scene.removeCallbacks(fadeHero)
        animateOver(UI_DISSOLVE_MS, { progress ->
            scroll.alpha = 1f - progress
        }) {
            if (isOpen && boarding) {
                beginFullscreenStage()
            }
        }
    }

    /** Сцена занимает экран, корабль витрины начинает уменьшаться. */
    private fun beginFullscreenStage() {
        if (!isOpen || !boarding) {
            return
        }
        // На время смены размера поверхность ещё держит старый кадр: в
        // развёрнутом окне он на миг встаёт в угол. Закрываем окно занавеской,
        // она снимется по первому кадру нового размера.
        curtain.visibility = View.VISIBLE
        setFlightLayout(true)
        // Страховка, если первый кадр уже был и WarmAll не отправлялся:
        // поток всё равно ответит событием готовности.
        game.prepareFlight()
        scene.post(heroShrinkStart)
    }

    /**
     * Уменьшение корабля витрины до игрового размера. Конец анимации — второй
     * из двух сигналов готовности; без [flightPrepared] старт не начинается.
     */
    private val heroShrinkStart = Runnable {
        if (!isOpen || !boarding) {
            return@Runnable
        }
        hero.visibility = View.VISIBLE
        hero.alpha = 1f
        hero.scaleX = 1f
        hero.scaleY = 1f
        val target = gameShipSidePx().toFloat() / heroSizePx
        animateOver(HERO_SHRINK_MS, { progress ->
            val scale = 1f + (target - 1f) * progress
            hero.scaleX = scale
            hero.scaleY = scale
        }) {
            heroLanded = true
            tryStartFlight()
        }
    }

    /**
     * Ставит корабль в игру, когда готовы оба условия: краска полёта собрана и
     * сцена уже развёрнута на весь экран. Если раскладка ещё не дошла — пробуем
     * снова следующим кадром, а не стартуем в окне витрины.
     */
    private fun tryStartFlight() {
        if (!isOpen || !boarding || flightLaunched) {
            return
        }
        if (!flightPrepared || !heroLanded) {
            return
        }
        if (!isSceneFullscreen()) {
            scene.removeCallbacks(retryStart)
            scene.postDelayed(retryStart, LAYOUT_POLL_MS)
            return
        }
        flightLaunched = true
        boarding = false
        val width = root.width.takeIf { it > 0 } ?: screenWidth()
        val height = root.height.takeIf { it > 0 } ?: screenHeight()
        game.startFlight(width, height)
        scene.removeCallbacks(fadeHero)
        scene.postDelayed(fadeHero, HERO_HANDOFF_DELAY_MS)
    }

    private val retryStart = Runnable { tryStartFlight() }

    /**
     * Передача корабля игре: крупный силуэт гаснет, пока настоящий корабль
     * собирается из искр старта. Оба движения идут в одном месте кадра.
     */
    private val fadeHero = Runnable {
        if (!isOpen || boarding || hero.visibility != View.VISIBLE) {
            return@Runnable
        }
        animateOver(HERO_HANDOFF_MS, { progress ->
            hero.alpha = 1f - progress
        }) {
            if (isOpen && !boarding) {
                hero.visibility = View.GONE
                hero.alpha = 1f
            }
        }
    }

    /**
     * Переход на собственном кадровом цикле: длительность задаём временем, а
     * не системным аниматором, — на телевизорах с выключенными анимациями
     * переход иначе схлопывается в один кадр.
     */
    private fun animateOver(
        durationMs: Long,
        step: (Float) -> Unit,
        end: () -> Unit
    ) {
        val token = ++transitionToken
        val startedAt = SystemClock.uptimeMillis()
        val interpolator = DecelerateInterpolator(1.4f)
        val runnable = object : Runnable {
            override fun run() {
                if (!isOpen || token != transitionToken) {
                    return
                }
                val elapsed = SystemClock.uptimeMillis() - startedAt
                val progress = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
                step(interpolator.getInterpolation(progress))
                if (progress < 1f) {
                    scene.postOnAnimation(this)
                } else if (token == transitionToken) {
                    end()
                }
            }
        }
        scene.postOnAnimation(runnable)
    }

    /** BACK в переходе: корабль ещё не отдан игре, витрина возвращается. */
    private fun cancelBoarding() {
        boarding = false
        flightLaunched = false
        scene.removeCallbacks(heroShrinkStart)
        scene.removeCallbacks(retryStart)
        scene.removeCallbacks(fadeHero)
        transitionToken++
        setFlightLayout(false)
    }

    /** Витрина в исходном виде: большой корабль по центру, карточка читаема. */
    private fun resetPreview() {
        boarding = false
        heroLanded = false
        flightPrepared = false
        flightLaunched = false
        scene.removeCallbacks(heroShrinkStart)
        scene.removeCallbacks(retryStart)
        scene.removeCallbacks(fadeHero)
        transitionToken++
        hero.visibility = View.VISIBLE
        hero.alpha = 1f
        hero.scaleX = 1f
        hero.scaleY = 1f
        scroll.alpha = 1f
    }

    /** Сцена уже занимает весь корень диалога, а не своё окно в карточке. */
    private fun isSceneFullscreen(): Boolean {
        val width = root.width
        val height = root.height
        return width > 0 && height > 0
                && scene.width >= width - dp(2f)
                && scene.height >= height - dp(2f)
    }

    /** Сторона игрового корабля: 30 dp текстуры при посадочном зуме 1.25. */
    private fun gameShipSidePx(): Int = dp(30f * GameWorld.ZOOM_REST)

    /**
     * Свечение под кораблём витрины: без него тёмный корпус теряется на тёмном
     * небе. Овал — тот же приём, что у свечений всего экрана «О программе».
     */
    private fun heroGlow(size: Int): GradientDrawable {
        val glow = GradientDrawable()
        glow.shape = GradientDrawable.OVAL
        glow.gradientType = GradientDrawable.RADIAL_GRADIENT
        glow.colors = intArrayOf(
            UiTokens.withAlpha(UiTokens.ABOUT_GLOW, 0xAA),
            UiTokens.withAlpha(UiTokens.ABOUT_BLUE_GLOW, 0x55),
            UiTokens.TRANSPARENT
        )
        glow.gradientRadius = size / 2f
        return glow
    }

    /**
     * Полёт: сцена занимает весь диалог, карточка прячется целиком.
     *
     * Ни карточка, ни прокрутка своих параметров не меняют: раньше карточка
     * становилась `MATCH_PARENT` внутри `ScrollView`, тот мерил содержимое
     * нулевым, и поверхность на кадр вставала в левый верхний угол, а потом
     * прыгала на место. Здесь меняются только координаты сцены: полный экран
     * и обратно на запомненное место.
     */
    private fun setFlightLayout(flying: Boolean) {
        val fromFlight = flyingNow
        flyingNow = flying
        if (flying) {
            scroll.visibility = View.GONE
            // На весь экран маска не нужна: рамки там нет, а скруглённые углы
            // показали бы слой под поверхностью.
            cornerMask.visibility = View.GONE
            // И сама рамка окна: в полёте сцена — весь экран, и бордюр с полем
            // под волосяную линию превращался в тёмную кайму вокруг игры.
            // Фон снимается целиком (не прозрачный: скругления рамки тоже
            // обрезали бы кадр), а поле возвращает поверхности весь кадр.
            scene.background = null
            scene.setPadding(0, 0, 0, 0)
            sceneParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            sceneParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            sceneParams.leftMargin = 0
            sceneParams.topMargin = 0
            scene.layoutParams = sceneParams
            scene.requestLayout()
        } else {
            scroll.visibility = View.VISIBLE
            cornerMask.visibility = View.VISIBLE
            // Обратно в карточку: рамка и её поле возвращаются на место, иначе
            // окно витрины потеряло бы обводку и наехало на края заглушки.
            scene.background = scenePlate()
            scene.setPadding(
                dp(sceneFrameDp.toFloat()), dp(sceneFrameDp.toFloat()),
                dp(sceneFrameDp.toFloat()), dp(sceneFrameDp.toFloat())
            )
            // После полёта поверхность сцены ещё держит полноэкранный кадр,
            // а новое окно до первого кадра остаётся прорезанным: без
            // занавески в него просвечивает эфир. Закрываем окно градиентом
            // и кораблём; звёзды вернутся по первому кадру сцены.
            curtain.visibility = View.VISIBLE
            resetPreview()
            sceneParams.width = sceneWidthPx + dp(2f * sceneFrameDp)
            sceneParams.height = sceneHeightPx + dp(2f * sceneFrameDp)
            sceneParams.leftMargin = sceneLeft
            sceneParams.topMargin = sceneTop
            scene.layoutParams = sceneParams
            scene.requestLayout()
            status.text = if (game.isBaseReady())
                ""
            else
                context.getString(R.string.about_scene_preparing)
            updateRecordLine()
            scroll.scrollTo(0, 0)
            // Раскладка диалога собрана: уточняем место сцены и просим поток
            // навесить поверхность нового размера и рисовать снова. После
            // полёта поверхность пересоздаём: иначе окно витрины остаётся
            // чёрным, хотя поток уже рисует фон.
            root.post {
                syncScenePosition()
                if (fromFlight) {
                    game.view().visibility = View.INVISIBLE
                    game.view().post {
                        if (!isOpen || flyingNow) {
                            return@post
                        }
                        game.view().visibility = View.VISIBLE
                        game.prewarm()
                        game.setAmbient(true)
                        game.view().requestLayout()
                        game.view().invalidate()
                    }
                } else {
                    game.prewarm()
                    game.setAmbient(true)
                    game.view().requestLayout()
                    game.view().invalidate()
                }
            }
        }
    }

    /**
     * Ставит сцену точно на место-заглушку и запоминает координаты.
     * На телевизоре они не меняются, поэтому возврат из полёта ничего не
     * пересчитывает: сцена встаёт туда же, откуда уходила.
     */
    private fun syncScenePosition() {
        if (flyingNow || !isOpen) {
            return
        }
        val width = placeholder.width
        val height = placeholder.height
        if (width <= 0 || height <= 0) {
            return
        }
        val rootLocation = IntArray(2)
        val spot = IntArray(2)
        root.getLocationInWindow(rootLocation)
        placeholder.getLocationInWindow(spot)
        val left = spot[0] - rootLocation[0]
        val top = spot[1] - rootLocation[1]
        // Раннего выхода по «координаты не изменились» здесь нет намеренно:
        // заглушка успевает сдвинуться после первого расчёта (центрирование
        // карточки в прокрутке), и закэшированные координаты оставляли сцену
        // на старом месте — рамка заглушки и рамка сцены расходились на
        // несколько пикселей, что читалось как двойная рамка превью.
        if (scene.width == width && scene.height == height
            && sceneLeft == left && sceneTop == top
            && scene.left == left && scene.top == top
        ) {
            return
        }
        sceneLeft = left
        sceneTop = top
        sceneParams.width = width
        sceneParams.height = height
        sceneParams.leftMargin = left
        sceneParams.topMargin = top
        scene.layoutParams = sceneParams
    }

    private fun scenePlate(): GradientDrawable {
        // Подложка окна сцены обязательно непрозрачная: сквозь полупрозрачную
        // тарелку и отверстие поверхности просвечивал эфир.
        val shape = UiTokens.plate(context, UiTokens.ABOUT_BG, UiTokens.RADIUS_ROW)
        shape.setStroke(dp(1f), UiTokens.HAIRLINE_STRONG)
        return shape
    }

    /**
     * Строка рекорда: лучшее время полёта и всего спасённых котиков. Пока
     * игры не было — строка скрыта, чтобы диалог не обещал того, чего нет.
     */
    private fun updateRecordLine() {
        try {
            val p = context.getSharedPreferences(
                GameSurface.PREFS, Context.MODE_PRIVATE
            )
            val best = p.getFloat(GameSurface.KEY_BEST, 0f)
            val cats = p.getInt(GameSurface.KEY_CATS, 0)
            val dogs = p.getInt(GameSurface.KEY_DOGS, 0)
            if (best <= 0f) {
                record.visibility = View.GONE
                return
            }
            record.text = context.getString(
                R.string.about_record,
                GameSurface.formatTime(best), cats, dogs
            )
            record.visibility = View.VISIBLE
        } catch (_: Throwable) {
            record.visibility = View.GONE
        }
    }

    private fun wrapParams(topMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            this.topMargin = dp(topMarginDp.toFloat())
        }

    private fun screenWidth(): Int =
        context.resources.displayMetrics.widthPixels

    private fun screenHeight(): Int =
        context.resources.displayMetrics.heightPixels

    private fun versionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Throwable) {
        "?"
    }

    private fun versionCode(): Int = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (_: Throwable) {
        0
    }

    private fun dp(value: Float): Int = UiTokens.dp(context, value)

    companion object {
        /** Появление карточки: чуть быстрее диалога связки, без «прыжка».  */
        private const val FADE_MS = 160L

        /**
         * Пауза между двумя шагами перехода «диалог ↔ полный экран»: сцена
         * занимает экран, и только следующим кадром убирается видеослой канала
         * (и наоборот). Два поверхностных слоя не перестраиваются в одном
         * кадре — под нагрузкой это давало рассыпавшиеся кадры.
         */
        private const val SURFACE_SYNC_MS = 120L

        /** Боковые отступы карточки — из них же считается ширина окна сцены.  */
        private const val cardPaddingDp = 28

        /** Рамка вокруг окна сцены: волосяная линия и поле под неё.  */
        private const val sceneFrameDp = 2

        /** Доля высоты окна под крупный корабль витрины. */
        private const val HERO_FRACTION = 0.62f

        /** Растворение карточки перед тем, как сцена займёт экран. */
        private const val UI_DISSOLVE_MS = 140L

        /** Уменьшение корабля витрины до игрового размера. */
        private const val HERO_SHRINK_MS = 420L

        /** Пауза перед передачей корабля игре: старт уже показывает искры. */
        private const val HERO_HANDOFF_DELAY_MS = 200L

        /** Гашение крупного силуэта, пока собирается настоящий корабль. */
        private const val HERO_HANDOFF_MS = 220L

        /** Повтор проверки раскладки, пока сцена не встала на весь экран. */
        private const val LAYOUT_POLL_MS = 40L
    }
}
