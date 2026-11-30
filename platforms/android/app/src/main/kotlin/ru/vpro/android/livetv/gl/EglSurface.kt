package ru.vpro.android.livetv.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.util.Log
import android.view.Surface

/**
 * Одна EGL-поверхность для GLES 3.0: контекст, окно и метка показа.
 *
 * Глубины в конфиге нет: игра рисует выпуклые камни отсечением задних граней,
 * поэтому DEPTH_SIZE здесь не нужен. Показ кадра отдаётся композитору через
 * `EGL_ANDROID_presentation_time` — такт держит вертикаль, а не `sleep`.
 *
 * Контекст отделён от окна: без Surface уместен pbuffer-суррогат, на нём
 * поднимаются шейдеры и текстуры ещё до появления витрины. Окно навешивается
 * и снимается (`attachWindow`/`detachWindow`) без пересборки контекста —
 * повторное открытие экрана не платит за компиляцию программ.
 *
 * Автор: SnowCat.
 */
class EglSurface(private val window: Surface? = null) {

    companion object {
        private const val TAG = "LiveTVSpike"
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
        private const val PBUFFER_SIZE = 16
    }

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglWindow: EGLSurface = EGL14.EGL_NO_SURFACE
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var presentation = false
    private var hasWindow = false
    private var released = false

    /**
     * Создать EGL-объекты и сделать контекст текущим. Без окна контекст
     * привязывается к pbuffer-суррогату: на нём можно компилировать программы
     * до первой видимой поверхности. false — драйвер отказал.
     */
    fun init(): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) {
            Log.e(TAG, "EGL: нет дисплея")
            return false
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.e(TAG, "EGL: initialize не удался")
            return false
        }
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE,
            EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0)
                || count[0] == 0 || configs[0] == null) {
            Log.e(TAG, "EGL: нет конфигурации GLES 3.0")
            return false
        }
        config = configs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.e(TAG, "EGL: контекст не создан")
            return false
        }
        presentation = extensions().contains("EGL_ANDROID_presentation_time")
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config,
            intArrayOf(
                EGL14.EGL_WIDTH, PBUFFER_SIZE,
                EGL14.EGL_HEIGHT, PBUFFER_SIZE,
                EGL14.EGL_NONE
            ), 0
        )
        if (pbuffer == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "EGL: pbuffer-суррогат не создан")
            return false
        }
        if (!makeCurrent()) {
            return false
        }
        Log.i(TAG, "EGL: 3.0, presentation=$presentation")
        // Старый путь: окно известно сразу — навешиваем его тем же вызовом.
        return window == null || attachWindow(window)
    }

    /**
     * Повесить настоящее окно SurfaceView на уже живой контекст.
     * Вызывать только с потока, владеющего контекстом.
     */
    fun attachWindow(surface: Surface): Boolean {
        if (released || config == null) {
            return false
        }
        if (hasWindow) {
            detachWindow()
        }
        val created = EGL14.eglCreateWindowSurface(
            display, config, surface, intArrayOf(EGL14.EGL_NONE), 0
        )
        if (created == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "EGL: окно не создано")
            return false
        }
        eglWindow = created
        hasWindow = true
        if (!EGL14.eglMakeCurrent(display, eglWindow, eglWindow, context)) {
            Log.e(TAG, "EGL: окно не стало текущим")
            EGL14.eglDestroySurface(display, eglWindow)
            eglWindow = EGL14.EGL_NO_SURFACE
            hasWindow = false
            return false
        }
        // Такт по вертикали: без этого обмен не привязан к кадру экрана.
        EGL14.eglSwapInterval(display, 1)
        return true
    }

    /**
     * Снять окно, сохранив контекст: поток делает текущим pbuffer-суррогат и
     * спит до следующего attach. Программы и текстуры остаются в контексте.
     */
    fun detachWindow() {
        if (!hasWindow) {
            return
        }
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        EGL14.eglDestroySurface(display, eglWindow)
        eglWindow = EGL14.EGL_NO_SURFACE
        hasWindow = false
    }

    /** Есть ли настоящее окно: без него показать кадр некуда. */
    fun hasWindow(): Boolean = hasWindow

    fun makeCurrent(): Boolean {
        if (display == EGL14.EGL_NO_DISPLAY) {
            return false
        }
        val draw = if (hasWindow) eglWindow else pbuffer
        if (draw == EGL14.EGL_NO_SURFACE) {
            return false
        }
        return EGL14.eglMakeCurrent(display, draw, draw, context)
    }

    /**
     * Показать готовый буфер на метке композитора. `timeNs` — момент показа
     * по `System.nanoTime()`: опоздавший кадр уходит на ближайшую вертикаль,
     * следующий снова встаёт в сетку 1/50 с.
     */
    fun swap(timeNs: Long): Boolean {
        if (!hasWindow) {
            return false
        }
        if (presentation) {
            // Метка в окне «сейчас … +100 мс», как у нативного пути: значение
            // вне окна композер отвергает, и обмен зависает на лишний кадр.
            val now = System.nanoTime()
            val delta = (timeNs - now).coerceIn(0L, 100_000_000L)
            EGLExt.eglPresentationTimeANDROID(display, eglWindow, now + delta)
        }
        return EGL14.eglSwapBuffers(display, eglWindow)
    }

    /** Отпустить всё на потоке, который владеет контекстом. */
    fun release() {
        if (released) {
            return
        }
        released = true
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
            )
            if (eglWindow != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, eglWindow)
            }
            if (pbuffer != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, pbuffer)
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context)
            }
            EGL14.eglTerminate(display)
        }
        eglWindow = EGL14.EGL_NO_SURFACE
        pbuffer = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
        hasWindow = false
    }

    private fun extensions(): String {
        val value = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS)
        return value ?: ""
    }
}
