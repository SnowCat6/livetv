package ru.vpro.android.livetv.spike

import android.content.res.Resources
import android.util.Log
import android.view.Surface
import java.util.concurrent.locks.LockSupport
import kotlin.math.max
import ru.vpro.android.livetv.gl.EglSurface
import ru.vpro.android.livetv.scene.GameRenderer
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Поток кадра Kotlin-сцены. Такт задаёт композитор через
 * `eglPresentationTimeANDROID`: лёгкий кадр дожидается вертикали, тяжёлый уходит
 * на ближайшую — фиксированного `sleep` нет.
 *
 * @param onStats — раз в секунду: кадры/с, среднее время кадра, детализация.
 *
 * Автор: SnowCat.
 */
internal class GlThread(
    private val surface: Surface,
    private val resources: Resources,
    width: Int,
    height: Int,
    private val density: Float,
    private val layers: Int,
    private val hudVisible: Boolean
) : Thread("LiveTV-Spike-GL") {

    companion object {
        private const val TAG = "LiveTVSpike"
        private const val FRAME_HZ = 50f
        private const val PERIOD_NS = 20_000_000L
    }

    @Volatile
    private var running = true

    @Volatile
    var surfaceWidth = width
        private set

    @Volatile
    var surfaceHeight = height
        private set

    fun resize(width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    fun requestStop() {
        running = false
        LockSupport.unpark(this)
    }

    override fun run() {
        // Приоритет кадра: под системной нагрузкой обычный nice отдаёт кадр
        // позже вертикали, и 50 Гц превращается в 45–48.
        android.os.Process.setThreadPriority(
            android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY
        )
        val egl = EglSurface(surface)
        if (!egl.init()) {
            Log.e(TAG, "SPIKE: EGL не поднялся")
            return
        }
        val world = GameWorld()
        var renderer: GameRenderer? = null
        try {
            renderer = GameRenderer(
                resources,
                null,
                if (hudVisible) HudTexture(resources.displayMetrics.density) else null
            )
            // Спайк меряет полный кадр: слои собираются до первого замера,
            // поэтапный вход витрины его не касается.
            renderer.buildAll()
            var lastStep = System.nanoTime()
            var nextPresent = lastStep
            var started = false
            var idleSeconds = 0f
            var drawNanos = 0L
            var swapNanos = 0L
            var frameNanos = 0L
            var parkNanos = 0L
            var aheadNanos = 0L
            var frames = 0
            var windowAt = System.nanoTime()
            while (running) {
                val width = surfaceWidth
                val height = surfaceHeight
                if (width <= 0 || height <= 0) {
                    LockSupport.parkNanos(10_000_000L)
                    lastStep = System.nanoTime()
                    nextPresent = lastStep
                    continue
                }
                if (world.widthPx.toInt() != width || world.heightPx.toInt() != height) {
                    world.resize(width, height, density)
                }
                if (!started) {
                    Log.i(TAG, "SPIKE: поверхность ${width}x${height}, плотность $density")
                    world.setFrameHz(FRAME_HZ)
                    world.autopilot = true
                    world.start(0.35f)
                    started = true
                    lastStep = System.nanoTime()
                    nextPresent = lastStep
                }
                val now = System.nanoTime()
                val dt = (now - lastStep) / 1_000_000_000f
                lastStep = now
                world.step(dt)
                if (world.state == GameWorld.State.Idle) {
                    idleSeconds += dt
                    if (idleSeconds > 0.6f) {
                        idleSeconds = 0f
                        world.start(0.35f)
                    }
                } else {
                    idleSeconds = 0f
                }
                val frameStart = System.nanoTime()
                val paintAt = System.nanoTime()
                renderer.draw(world, layers)
                val submitAt = System.nanoTime()
                val presentAt = max(nextPresent, submitAt)
                aheadNanos += presentAt - submitAt
                egl.swap(presentAt)
                val swapAt = System.nanoTime()
                nextPresent = presentAt + PERIOD_NS
                drawNanos += submitAt - paintAt
                swapNanos += swapAt - submitAt
                frameNanos += swapAt - frameStart
                frames += 1

                val since = System.nanoTime() - windowAt
                if (since >= 1_000_000_000L) {
                    val seconds = since / 1_000_000_000f
                    val fps = frames / seconds
                    val perFrame = frames.coerceAtLeast(1)
                    val frameMs = frameNanos / 1_000_000f / perFrame
                    val submitMs = drawNanos / 1_000_000f / perFrame
                    val swapMs = swapNanos / 1_000_000f / perFrame
                    val parkMs = parkNanos / 1_000_000f / perFrame
                    val aheadMs = aheadNanos / 1_000_000f / perFrame
                    Log.i(
                        TAG,
                        ("SPIKE: %.1f к/с · кадр %.2f · краска %.2f · обмен %.2f" +
                                " · сон %.2f · метка +%.2f мс · кадров %d" +
                                " · детализация %d · %s")
                            .format(
                                fps, frameMs, submitMs, swapMs, parkMs, aheadMs, frames,
                                world.quality, world.state.name
                            )
                    )
                    renderer.updateHud(fps, frameMs, world.quality, world.state.name)
                    drawNanos = 0L
                    swapNanos = 0L
                    frameNanos = 0L
                    parkNanos = 0L
                    aheadNanos = 0L
                    frames = 0
                    windowAt = System.nanoTime()
                }
                val wait = nextPresent - PERIOD_NS - System.nanoTime()
                if (wait > 0L) {
                    val parkAt = System.nanoTime()
                    LockSupport.parkNanos(wait)
                    parkNanos += System.nanoTime() - parkAt
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "SPIKE: кадр остановлен", error)
        } finally {
            renderer?.release()
            egl.release()
        }
    }
}
