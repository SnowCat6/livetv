package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import ru.vpro.android.livetv.game.GameThread
import ru.vpro.android.livetv.sim.GameEvent

/**
 * Носитель мини-игры на Kotlin: Surface, пульт/палец, звук и рекорды — здесь,
 * симуляция и GLES — на потоке [GameThread]. Нативной библиотеки нет.
 *
 * Поверхность лежит под окном; во время полёта панель убирает подписи и делает
 * окно прозрачным, поэтому композитор не смешивает два слоя и держит 50 Гц.
 *
 * Автор: SnowCat.
 */
class KGameView(
    context: Context,
    private val listener: GameSurface.Listener,
    private val touchMode: Boolean
) : SurfaceView(context), SurfaceHolder.Callback, GameSurface {

    companion object {
        private const val TOUCH_SLOP_MIN_DP = 6f

        /** Шаг пальца, ниже которого точка касания считается той же. */
        private const val TOUCH_STEP_DP = 1f

        /** Короче этого касание — телепорт, дольше — удержание курса. */
        private const val TAP_MAX_MS = 220L
    }

    private val app = context.applicationContext
    private val density = resources.displayMetrics.density
    private val sfx = AboutSfx()
    private val touchSlopPx = ViewConfiguration.get(context).getScaledTouchSlop()

    private var thread: GameThread? = null
    private var active = false
    private var ambient = false

    /** Небо и служебный кадр собраны: поверхность можно показывать. */
    @Volatile
    private var baseReady = false

    private var pendingDirection = Float.NaN
    private var pendingWidth = 0
    private var pendingHeight = 0

    private var touchX = 0f
    private var touchY = 0f
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchDownAt = 0L
    private var touchPointerId = -1
    private var touchDragging = false

    /** Последняя отправленная миру точка касания: повторно не шлём. */
    private var touchSentX = Float.NaN
    private var touchSentY = Float.NaN

    init {
        holder.setFormat(PixelFormat.OPAQUE)
        isFocusable = false
        holder.addCallback(this)
    }

    // MARK: - GameSurface

    override fun view(): View = this

    override fun isActive(): Boolean = active

    override fun isBaseReady(): Boolean = baseReady

    override fun startFlight(widthPx: Int, heightPx: Int) {
        if (!active) {
            launch(0f, widthPx, heightPx)
        }
    }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                steer(0f)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                steer((Math.PI / 2).toFloat())
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                steer(Math.PI.toFloat())
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                steer((-Math.PI / 2).toFloat())
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (active) {
                    thread?.send(GameThread.Command.Teleport)
                } else {
                    launch(0f)
                }
                return true
            }
            else -> return false
        }
    }

    override fun stop() {
        pendingDirection = Float.NaN
        releaseTouch()
        thread?.send(GameThread.Command.TouchRelease)
        thread?.send(GameThread.Command.Stop)
        active = false
    }

    override fun setAmbient(on: Boolean) {
        ambient = on
        thread?.send(GameThread.Command.Ambient(on))
    }

    /**
     * Прогрев без поверхности: поднимаем поток, EGL-контекст и все программы.
     * Вызывается из idle-прогрева старта и при каждом открытии панели. Если
     * поверхность уже жива (панель раскладывалась раньше, а поток система
     * попросила освободить), окно навешивается сразу: `surfaceChanged` больше
     * не придёт, и без этого экран остался бы чёрным под подписями.
     */
    override fun prewarm() {
        val current = ensureThread()
        if (!current.isAttached() && holder.surface != null && holder.surface.isValid
            && width > 0 && height > 0
        ) {
            // Поверхность пережила освобождение потока, а surfaceChanged уже
            // не придёт: навешиваем окно на новый контекст сами.
            current.attach(holder.surface, width, height)
            current.send(GameThread.Command.Totals(savedCats(), savedDogs()))
            current.send(GameThread.Command.Ambient(ambient))
        }
    }

    /**
     * Подготовка к полёту: поток дособирает все группы краски, пока диалог
     * открыт. Старт после неё не ждёт компиляции шейдеров — даже в первый раз.
     */
    override fun prepareFlight() {
        ensureThread().send(GameThread.Command.WarmAll)
    }

    /**
     * Система просит освободить память: если витрина не видна и полёта нет,
     * поток с EGL-контекстом и программами выгружается. При следующем
     * открытии он поднимется заново (и будет прогрет общим прогревом).
     * Без `join`: главный поток в момент давления не должен ждать GL-поток —
     * остановленный поток освободит контекст сам, он спит не дольше полусекунды.
     */
    override fun releaseForMemory() {
        if (active || ambient) {
            return
        }
        val current = thread ?: return
        thread = null
        baseReady = false
        current.requestStop()
    }

    // MARK: - Пуск и курс

    private fun launch(direction: Float, widthPx: Int = 0, heightPx: Int = 0) {
        val current = thread
        if (current == null) {
            pendingDirection = direction
            pendingWidth = widthPx
            pendingHeight = heightPx
            active = true
            return
        }
        val pad = FloatArray(2)
        listener.measureLaunchPad(pad)
        active = true
        current.send(
            GameThread.Command.Start(
                direction, pad[0], pad[1], bestSeconds(), widthPx, heightPx
            )
        )
    }

    private fun steer(direction: Float) {
        if (!active) {
            launch(direction)
            return
        }
        thread?.send(GameThread.Command.Steer(direction))
    }

    // MARK: - Палец

    /**
     * Палец на телефоне. Касание сразу задаёт курс — корабль идёт туда, где
     * палец, и продолжает идти, пока его держат: точка касания живёт в мире и
     * пересчитывается каждый такт. Короткое касание без движения — телепорт в
     * сторону пальца.
     *
     * Отпускание сообщает миру о конце удержания, поэтому тяга после пальца
     * гаснет своим THRUST_HOLD, как и от клавиши пульта.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!touchMode) {
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!active) {
                    return false
                }
                touchPointerId = event.getPointerId(0)
                touchDownAt = event.eventTime
                rememberTouch(event.x, event.y)
                touchDragging = false
                sendTouchSteer()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                return touchPointerId >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchPointerId < 0) {
                    return false
                }
                val index = event.findPointerIndex(touchPointerId)
                if (index < 0) {
                    return true
                }
                if (!active) {
                    endTouch()
                    return false
                }
                rememberTouch(event.getX(index), event.getY(index))
                val slop = maxOf(touchSlopPx.toFloat(), TOUCH_SLOP_MIN_DP * density)
                if (!touchDragging && Math.hypot(
                        (touchX - touchStartX).toDouble(),
                        (touchY - touchStartY).toDouble()
                    ) >= slop
                ) {
                    touchDragging = true
                }
                sendTouchSteer()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (touchPointerId < 0) {
                    return false
                }
                val gone = event.actionIndex
                if (event.getPointerId(gone) != touchPointerId) {
                    return true
                }
                val next = if (gone > 0) 0 else 1
                if (next < event.pointerCount) {
                    touchPointerId = event.getPointerId(next)
                    val x = event.getX(next)
                    val y = event.getY(next)
                    rememberTouch(x, y)
                    sendTouchSteer(force = true)
                } else {
                    endTouch()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                endTouch()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (touchPointerId < 0) {
                    return false
                }
                val index = event.findPointerIndex(touchPointerId)
                val wasDrag = touchDragging
                val held = event.eventTime - touchDownAt
                val upX = if (index >= 0) event.getX(index) else touchX
                val upY = if (index >= 0) event.getY(index) else touchY
                endTouch()
                if (active && !wasDrag && held < TAP_MAX_MS) {
                    thread?.send(GameThread.Command.Tap(upX, upY))
                }
                return true
            }
        }
        return touchPointerId >= 0
    }

    private fun rememberTouch(x: Float, y: Float) {
        touchStartX = x
        touchStartY = y
        touchX = x
        touchY = y
    }

    /**
     * Курс по пальцу. События движения приходят десятки раз в секунду, а миру
     * нужна только точка: одна и та же точка повторно не отправляется, пока
     * палец не сдвинулся на палец-шаг.
     */
    private fun sendTouchSteer(force: Boolean = false) {
        if (!force && Math.hypot(
                (touchX - touchSentX).toDouble(), (touchY - touchSentY).toDouble()
            ) < TOUCH_STEP_DP * density
        ) {
            return
        }
        touchSentX = touchX
        touchSentY = touchY
        thread?.send(GameThread.Command.TouchSteer(touchX, touchY))
    }

    /** Палец ушёл: мир больше не держит курс за точкой касания. */
    private fun endTouch() {
        val held = touchPointerId >= 0
        releaseTouch()
        if (held) {
            thread?.send(GameThread.Command.TouchRelease)
        }
    }

    private fun releaseTouch() {
        touchPointerId = -1
        touchDragging = false
        touchSentX = Float.NaN
        touchSentY = Float.NaN
    }

    // MARK: - SurfaceHolder.Callback

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val current = ensureThread()
        current.attach(holder.surface, width, height)
        current.send(GameThread.Command.Totals(savedCats(), savedDogs()))
        current.send(GameThread.Command.Ambient(ambient))
        if (!pendingDirection.isNaN()) {
            val direction = pendingDirection
            val targetWidth = if (pendingWidth > 0) pendingWidth else width
            val targetHeight = if (pendingHeight > 0) pendingHeight else height
            pendingDirection = Float.NaN
            pendingWidth = 0
            pendingHeight = 0
            launch(direction, targetWidth, targetHeight)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Панель закрыта: снимаем окно, но поток с контекстом и шейдерами
        // оставляем — следующее открытие рисует кадр без компиляции программ.
        // Surface умрёт по возврату из колбэка, поэтому ждём подтверждения,
        // что обмен буферами остановлен.
        thread?.detachBlocking()
        active = false
    }

    override fun onDetachedFromWindow() {
        releaseThread()
        sfx.release()
        super.onDetachedFromWindow()
    }

    /**
     * Поток кадра живёт между открытиями панели: создаём один раз, прогрев
     * стартует сразу, даже когда поверхности ещё нет.
     */
    private fun ensureThread(): GameThread {
        val current = thread
        if (current != null && current.isAlive()) {
            return current
        }
        val next = GameThread(
            resources, density, touchMode, displayFrameHz()
        ) { event -> post { dispatch(event) } }
        thread = next
        next.start()
        return next
    }

    /** Полный останов потока: только когда вью уходит из окна (закрытие activity). */
    private fun releaseThread() {
        val current = thread ?: return
        thread = null
        current.requestStop()
        try {
            current.join(800)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // MARK: - События мира

    private fun dispatch(event: GameEvent) {
        when (event) {
            is GameEvent.Active -> {
                active = event.active
                listener.onGameActiveChanged(active)
            }
            GameEvent.Finished -> listener.onGameFinished()
            GameEvent.BaseReady -> {
                baseReady = true
                listener.onSceneBaseReady()
            }
            GameEvent.FirstFrame -> listener.onSceneFirstFrame()
            GameEvent.Prepared -> listener.onFlightPrepared()
            is GameEvent.Sfx -> {
                try {
                    sfx.play(AboutSfx.Sound.valueOf(event.sound.name))
                } catch (ignored: IllegalArgumentException) {
                    // новый звук без пары — молча пропускаем
                }
            }
            is GameEvent.Rescued -> saveRescued(event.cats, event.dogs)
            is GameEvent.Record -> saveBest(event.seconds)
        }
    }

    // MARK: - Хранилище

    private fun prefs(): SharedPreferences =
        app.getSharedPreferences(GameSurface.PREFS, Context.MODE_PRIVATE)

    private fun bestSeconds(): Float = try {
        prefs().getFloat(GameSurface.KEY_BEST, 0f)
    } catch (ignored: RuntimeException) {
        0f
    }

    private fun savedCats(): Int = try {
        prefs().getInt(GameSurface.KEY_CATS, 0)
    } catch (ignored: RuntimeException) {
        0
    }

    private fun savedDogs(): Int = try {
        prefs().getInt(GameSurface.KEY_DOGS, 0)
    } catch (ignored: RuntimeException) {
        0
    }

    private fun saveBest(seconds: Float) {
        try {
            prefs().edit().putFloat(GameSurface.KEY_BEST, seconds).apply()
        } catch (ignored: RuntimeException) {
            // рекорд — украшение
        }
    }

    private fun saveRescued(cats: Int, dogs: Int) {
        try {
            prefs().edit().putInt(GameSurface.KEY_CATS, cats)
                .putInt(GameSurface.KEY_DOGS, dogs).apply()
        } catch (ignored: RuntimeException) {
            // счёт не виден — игра не должна падать
        }
    }

    private fun displayFrameHz(): Float {
        try {
            val manager = context.getSystemService(Context.DISPLAY_SERVICE)
                    as? android.hardware.display.DisplayManager
            val display = manager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val hz = display?.refreshRate ?: 0f
            if (hz in 30f..120f) {
                return hz
            }
        } catch (ignored: RuntimeException) {
            // частота недоступна — 50 Гц
        }
        return 50f
    }
}
