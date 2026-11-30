package ru.vpro.android.livetv.game

import android.content.res.Resources
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.math.max
import ru.vpro.android.livetv.gl.EglSurface
import ru.vpro.android.livetv.scene.GameRenderer
import ru.vpro.android.livetv.sim.GameEvent
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Поток кадра Kotlin-игры: EGL/GLES, такт дисплея и команды Android-стороны.
 * Симуляция и краска живут на одном потоке, поэтому вход с пульта не ждёт
 * главный поток, а события уходят в него коротким сообщением.
 *
 * Поток поднимается без поверхности: EGL-контекст, шейдеры и текстуры
 * прогреваются на pbuffer-суррогате, а настоящее окно SurfaceView
 * навешивается и снимается командами `Attach`/`Detach`. Закрытие панели
 * поэтому не выбрасывает контекст: повторное открытие сразу рисует космос,
 * а не ждёт компиляции программ.
 *
 * Автор: SnowCat.
 */
internal class GameThread(
    private val resources: Resources,
    private val density: Float,
    private val touchMode: Boolean,
    frameHz: Float,
    private val onEvent: (GameEvent) -> Unit
) : Thread("LiveTV-Game-GL") {

    sealed class Command {
        data class Start(
            val direction: Float,
            val padX: Float,
            val padY: Float,
            val best: Float,
            /** Целевой кадр полёта (полный экран диалога), пиксели. */
            val widthPx: Int,
            val heightPx: Int
        ) : Command()

        object Stop : Command()
        data class Steer(val direction: Float) : Command()
        /** Палец на экране: точка касания, px кадра. Держится до TouchRelease. */
        data class TouchSteer(val x: Float, val y: Float) : Command()
        data class Tap(val x: Float, val y: Float) : Command()

        /** Палец отпущен: курс больше не привязан к точке касания. */
        object TouchRelease : Command()
        object Teleport : Command()
        data class Ambient(val on: Boolean) : Command()
        data class Totals(val cats: Int, val dogs: Int) : Command()

        /** Дособрать всю краску сразу: диалог открыт, полёт может начаться в любой миг. */
        object WarmAll : Command()

        /** Навесить окно SurfaceView; размеры — в пикселях поверхности. */
        data class Attach(val surface: Surface, val width: Int, val height: Int) : Command()

        /** Снять окно, сохранив контекст и программы; `ack` считает поток. */
        data class Detach(val ack: CountDownLatch?) : Command()
    }

    companion object {
        private const val TAG = "LiveTVGame"

        /** Сколько ждать подтверждения снятия окна на главном потоке. */
        private const val DETACH_WAIT_MS: Long = 250L
    }

    @Volatile
    private var running = true

    @Volatile
    private var surfaceWidth = 0

    @Volatile
    private var surfaceHeight = 0

    /** Контекст поднят и краска собрана: открытие даст кадр почти сразу. */
    @Volatile
    private var ready = false

    /** Время показа окна и последней собранной группы: видно вход слоёв. */
    private var windowShownAt = 0L
    private var builtAt = 0L

    /** Настоящее окно навешено: повторный `attach` той же поверхности не нужен. */
    @Volatile
    private var attached = false

    /**
     * Первый кадр уже показан в текущем окне. До него в прорезанное
     * SurfaceView отверстие просвечивает эфир — панель держит окно сцены
     * закрытым, пока этот флаг не поднимется.
     */
    @Volatile
    private var firstFrameSent = false

    private val periodNs = (1_000_000_000.0 / frameHz.coerceIn(30f, 60f)).toLong()
    private val commands = ArrayList<Command>(8)
    private val events = ArrayList<GameEvent>(8)

    fun attach(surface: Surface, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        send(Command.Attach(surface, width, height))
    }

    /**
     * Снять окно и дождаться, пока поток перестанет в него рисовать.
     * Вызывается из `surfaceDestroyed`: Surface умрёт по возврату из колбэка,
     * поэтому обмен буферами должен к этому моменту уже остановиться.
     */
    fun detachBlocking() {
        val latch = CountDownLatch(1)
        send(Command.Detach(latch))
        try {
            if (!latch.await(DETACH_WAIT_MS, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "detach: поток не подтвердил снятие окна вовремя")
            }
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** Окно уже навешано: `prewarm` не должен пересобирать EGLSurface зря. */
    fun isAttached(): Boolean = attached

    fun send(command: Command) {
        synchronized(commands) {
            if (commands.size < 32) {
                commands.add(command)
            }
        }
        LockSupport.unpark(this)
    }

    fun requestStop() {
        running = false
        LockSupport.unpark(this)
    }

    override fun run() {
        // Прогрев (контекст, шейдеры, текстуры) идёт на обычном приоритете:
        // он не должен отнимать кадры у эфира. Приоритет кадра поток принимает
        // только навешивая настоящее окно.
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
        val warmStartedAt = System.nanoTime()
        val egl = EglSurface()
        if (!egl.init()) {
            Log.e(TAG, "EGL не поднялся")
            return
        }
        val world = GameWorld()
        world.setFrameHz(1_000_000_000f / periodNs)
        var ambient = false
        var renderer: GameRenderer? = null
        try {
            // Прогрев поднимает только базу: небо, промежуточный кадр и блит.
            // Остальные группы доходят по одной на кадр — на слабом ТВ полная
            // компиляция всех программ стоила ~0,6 с, и до первого кадра
            // зритель видел чёрный экран вместо фона.
            renderer = GameRenderer(
                resources,
                null,
                null,
                { GameHudTexture(resources, density, touchMode) }
            )
            ready = true
            // Отсчёт входа слоёв ведётся от готовности базы: до навески окна
            // событий «показ окна» ещё нет.
            windowShownAt = System.nanoTime()
            builtAt = windowShownAt
            onEvent(GameEvent.BaseReady)
            Log.i(
                TAG, "прогрев: небо за " +
                        (System.nanoTime() - warmStartedAt) / 1_000_000L + " мс"
            )
            var nextPresent = System.nanoTime()
            var lastStep = nextPresent
            var windowAt = nextPresent
            var frames = 0
            var drawNanos = 0L
            while (running) {
                var attachFailed = false
                val pending: List<Command>
                synchronized(commands) {
                    if (commands.isEmpty()) {
                        pending = emptyList()
                    } else {
                        pending = ArrayList(commands)
                        commands.clear()
                    }
                }
                for (command in pending) {
                    when (command) {
                        is Command.Attach -> {
                            if (!egl.attachWindow(command.surface)) {
                                attachFailed = true
                            } else {
                                attached = true
                                // Новое окно — новый кадр: до него панель
                                // держит сцену закрытой.
                                firstFrameSent = false
                                // Слои, не собранные к этому моменту, войдут
                                // плавно: небо уже рисуется, ленты и звёзды
                                // доделываются на глазах.
                                renderer.onWindowShown()
                                windowShownAt = System.nanoTime()
                                builtAt = windowShownAt
                                android.os.Process.setThreadPriority(
                                    android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY
                                )
                            }
                        }
                        is Command.Detach -> {
                            egl.detachWindow()
                            renderer.onWindowHidden()
                            attached = false
                            surfaceWidth = 0
                            surfaceHeight = 0
                            command.ack?.countDown()
                        }
                        is Command.Ambient -> {
                            ambient = command.on
                            if (command.on) {
                                // Витрина попросила сцену: слои, которые ещё не
                                // собраны, войдут плавно, а не вспыхнут, когда
                                // дойдут до них руки.
                                renderer.onWindowShown()
                            }
                        }
                        Command.Stop -> world.stop()
                        is Command.Start -> {
                            // Полёт не деградирует: всё, что не успело собраться
                            // за время витрины, достраивается до первого его кадра.
                            renderer.buildAll()
                            // Мир строится сразу в целевом кадре: иначе камни
                            // раскладывались по радиусу маленького окна витрины
                            // и на полном экране оказывались вокруг корабля.
                            if (command.widthPx > 0 && command.heightPx > 0) {
                                world.resize(command.widthPx, command.heightPx, density)
                            }
                            world.start(
                                command.direction, command.padX, command.padY, command.best
                            )
                            onEvent(GameEvent.Prepared)
                            lastStep = System.nanoTime()
                            nextPresent = lastStep
                        }
                        is Command.Steer -> world.steer(command.direction)
                        is Command.TouchSteer -> world.steerByTouch(command.x, command.y)
                        Command.TouchRelease -> world.releaseTouch()
                        is Command.Tap -> world.tap(command.x, command.y)
                        Command.Teleport -> world.teleport()
                        is Command.Totals -> world.setTotals(command.cats, command.dogs)
                        Command.WarmAll -> {
                            // Диалог уже на экране: полная сборка идёт отдельным
                            // шагом и только здесь, а не в покое старта.
                            renderer.buildAll()
                            onEvent(GameEvent.Prepared)
                        }
                    }
                }
                if (attachFailed) {
                    surfaceWidth = 0
                    surfaceHeight = 0
                }
                val width = surfaceWidth
                val height = surfaceHeight
                if (width <= 0 || height <= 0 || !egl.hasWindow()) {
                    // Окна нет: краску всё равно доводим — по одной группе за
                    // проход, чтобы компиляция шейдеров не висела одним
                    // длинным шагом и не отняла кадр у эфира. Прогрев в простое
                    // поэтому заканчивается до того, как зритель откроет панель,
                    // и витрина открывается сразу со всеми лентами.
                    if (buildStep(renderer)) {
                        drainEvents(world)
                        LockSupport.parkNanos(20_000_000L)
                    } else {
                        drainEvents(world)
                        LockSupport.parkNanos(500_000_000L)
                    }
                    lastStep = System.nanoTime()
                    nextPresent = lastStep
                    continue
                }
                if (world.widthPx.toInt() != width || world.heightPx.toInt() != height) {
                    world.resize(width, height, density)
                }
                // Покой без витрины: кадры не нужны вовсе, но краска доходит
                // и здесь. Прогрев поднимает окно заранее (поверхность живёт
                // скрытой), поэтому без этого группы добирались бы
                // только к открытию — и лента вливалась бы на глазах со спадом
                // кадров.
                if (world.state == GameWorld.State.Idle && !ambient) {
                    if (buildStep(renderer)) {
                        drainEvents(world)
                        LockSupport.parkNanos(20_000_000L)
                    } else {
                        drainEvents(world)
                        LockSupport.parkNanos(50_000_000L)
                    }
                    lastStep = System.nanoTime()
                    nextPresent = lastStep
                    continue
                }
                val now = System.nanoTime()
                val dt = (now - lastStep) / 1_000_000_000f
                lastStep = now
                if (world.state == GameWorld.State.Idle) {
                    if (ambient) {
                        world.ambientStep(dt)
                    }
                } else {
                    world.step(dt)
                }
                // Одна группа слоёв за кадр: компиляция шейдера не съедает
                // вертикаль, а витрина тем временем уже показывает небо.
                buildStep(renderer)
                renderer.stepReveal(dt)
                val started = System.nanoTime()
                if (world.state != GameWorld.State.Idle || ambient) {
                    renderer.draw(world, GameRenderer.LAYER_ALL)
                }
                drawNanos += System.nanoTime() - started
                val presentAt = max(nextPresent, System.nanoTime())
                val swapped = egl.swap(presentAt)
                nextPresent = presentAt + periodNs
                frames += 1
                if (swapped && !firstFrameSent) {
                    // Кадр уже в поверхности: панель может снять занавеску.
                    firstFrameSent = true
                    onEvent(GameEvent.FirstFrame)
                }

                drainEvents(world)
                if (System.nanoTime() - windowAt >= 5_000_000_000L) {
                    Log.i(
                        TAG,
                        "игра Kotlin: %.1f к/с · краска %.2f мс · %s · детализация %d"
                            .format(
                                frames / 5f,
                                drawNanos / 1_000_000f / frames.coerceAtLeast(1),
                                world.state.name,
                                world.quality
                            )
                    )
                    frames = 0
                    drawNanos = 0L
                    windowAt = System.nanoTime()
                }
                val wait = nextPresent - periodNs - System.nanoTime()
                if (wait > 4 * periodNs) {
                    // Длиннее четырёх тактов: значит кадр упёрся в компиляцию
                    // или внешнюю нагрузку — видно, чем именно проседает витрина.
                    Log.i(TAG, "такт: пауза " + wait / 1_000_000L + " мс")
                }
                if (wait > 0L) {
                    LockSupport.parkNanos(wait)
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "поток игры остановлен", error)
        } finally {
            renderer?.release()
            egl.release()
        }
    }

    /**
     * Собрать следующую группу слоёв, если они ещё не готовы. Один вызов —
     * одна группа, поэтому компиляция шейдера никогда не задерживает кадр больше,
     * чем на один шейдер. Возвращает `true`, если что-то собрано: тогда поток выбирает короткий
     * сон вместо длинного.
     */
    private fun buildStep(renderer: GameRenderer): Boolean {
        if (renderer.isComplete() || !renderer.buildNextGroup()) {
            return false
        }
        builtAt = System.nanoTime()
        Log.i(
            TAG, "краска: группа собрана, " +
                    (builtAt - windowShownAt) / 1_000_000L + " мс от показа окна · " +
                    "осталось " + (if (renderer.isComplete()) "0" else "есть")
        )
        return true
    }

    private fun drainEvents(world: GameWorld) {
        events.clear()
        world.drainEvents(events)
        if (events.isNotEmpty()) {
            for (event in events) {
                onEvent(event)
            }
        }
    }
}
