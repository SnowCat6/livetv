package ru.vpro.android.livetv.spike

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * Поверхность спайка: жизненный цикл SurfaceHolder управляет потоком кадра.
 * EGL-объекты живут только на потоке, поверхность уничтожается после остановки
 * потока — иначе драйвер получает кадр в мёртвое окно.
 *
 * Автор: SnowCat.
 */
internal class SpikeSurfaceView(
    context: Context,
    private val density: Float,
    private val layers: Int,
    private val hudVisible: Boolean
) : SurfaceView(context), SurfaceHolder.Callback {

    private var thread: GlThread? = null
    private var resumed = true

    init {
        // Поверхность непрозрачна: композитор кладёт её аппаратным слоем без
        // смешивания всего кадра, подписи HUD остаются отдельным слоем.
        holder.setFormat(android.graphics.PixelFormat.OPAQUE)
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        startThread()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val current = thread
        if (current == null) {
            startThread()
        } else {
            current.resize(width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopThread()
    }

    fun pause() {
        resumed = false
        stopThread()
    }

    fun resume() {
        resumed = true
        if (holder.surface.isValid) {
            startThread()
        }
    }

    private fun startThread() {
        if (!resumed || thread != null) {
            return
        }
        val width = width.coerceAtLeast(1)
        val height = height.coerceAtLeast(1)
        thread = GlThread(
            holder.surface, resources, width, height, density, layers, hudVisible
        ).also {
            it.start()
        }
    }

    private fun stopThread() {
        val current = thread ?: return
        thread = null
        current.requestStop()
        try {
            current.join(800)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
