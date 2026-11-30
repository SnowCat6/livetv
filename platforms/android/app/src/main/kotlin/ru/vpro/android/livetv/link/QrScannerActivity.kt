// QrScannerActivity.kt — сканер QR-кода связки на телефоне.
// Автор: SnowCat.
//
// Камера читает компактный payload LTV1|<адрес>|<код> и возвращает адрес с
// кодом в TvLinkActivity. Предпросмотр запускается только после создания
// поверхности: иначе камера работает, а экран остаётся чёрным.

package ru.vpro.android.livetv

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Сканер QR-кода связки на телефоне.
 */
class QrScannerActivity : Activity(), SurfaceHolder.Callback {

    // MARK: - Свойства

    private var preview: SurfaceView? = null
    private var hint: TextView? = null
    private var camera: Camera? = null
    @Volatile
    private var decoding = false
    @Volatile
    private var stopped = false
    /** Декодер занимает десятки миллисекунд: камера не должна ждать его в колбэке. */
    private val decodeWorker: ExecutorService = Executors.newSingleThreadExecutor(
        ThreadFactory { task ->
            Thread(task, "qr-decode").apply { isDaemon = true }
        }
    )
    private var lastAttemptAt: Long = 0
    private var previewWidth = 0
    private var previewHeight = 0
    private var surfaceReady = false

    // MARK: - Жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        preview = SurfaceView(this).also {
            it.holder.addCallback(this@QrScannerActivity)
            root.addView(it, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        hint = TextView(this).also {
            it.setText(R.string.link_scan_hint)
            it.setTextColor(UiTokens.INK)
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            it.gravity = Gravity.CENTER
            it.setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
            it.background = UiTokens.plate(this, UiTokens.PLATE, 14)
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(42f) }
            root.addView(it, params)
            it.setOnClickListener {
                if (!hasCameraPermission()) {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
                    return@setOnClickListener
                }
                if (camera == null) {
                    this.hint?.setText(R.string.link_scan_hint)
                    startCamera()
                }
            }
        }

        setContentView(root)
        if (!hasUsableCamera(this)) {
            hint?.setText(R.string.link_camera_unavailable)
            return
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        stopped = false
        if (hasCameraPermission() && surfaceReady && hasUsableCamera(this)) {
            startCamera()
        }
    }

    override fun onPause() {
        stopped = true
        stopCamera()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            hint?.setText(R.string.link_scan_hint)
            startCamera()
        } else {
            hint?.setText(R.string.link_camera_denied)
        }
    }

    override fun onDestroy() {
        decodeWorker.shutdownNow()
        super.onDestroy()
    }

    // MARK: - Камера

    private fun startCamera() {
        val pv = preview ?: return
        if (camera != null || !surfaceReady || !pv.holder.surface.isValid) return
        try {
            val cam = Camera.open()
            val parameters = cam.parameters
            parameters.previewFormat = android.graphics.ImageFormat.NV21
            val size = choosePreviewSize(parameters)
            if (size != null) {
                parameters.setPreviewSize(size.width, size.height)
                previewWidth = size.width
                previewHeight = size.height
            }
            if (parameters.supportedFocusModes.contains(
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
                )
            ) {
                parameters.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            }
            cam.parameters = parameters
            cam.setDisplayOrientation(90)
            cam.setPreviewDisplay(pv.holder)
            cam.setPreviewCallback { data, _ -> decodeFrame(data) }
            cam.startPreview()
            camera = cam
        } catch (e: Throwable) {
            stopCamera()
            hint?.setText(R.string.link_scan_failed)
        }
    }

    private fun choosePreviewSize(parameters: Camera.Parameters): Camera.Size? {
        var best: Camera.Size? = null
        for (size in parameters.supportedPreviewSizes) {
            if (size.width <= 1280 && size.height <= 720) {
                if (best == null || size.width * size.height > best.width * best.height) {
                    best = size
                }
            }
        }
        return best
    }

    private fun stopCamera() {
        val cam = camera
        camera = null
        if (cam != null) {
            try {
                cam.setPreviewCallback(null)
                cam.stopPreview()
            } catch (_: Throwable) {}
            try {
                cam.release()
            } catch (_: Throwable) {}
        }
    }

    private fun decodeFrame(data: ByteArray?) {
        if (stopped || decoding || data == null) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAttemptAt < 250) return
        lastAttemptAt = now
        val width = previewWidth
        val height = previewHeight
        if (width <= 0 || height <= 0 || data.size < width * height) return
        // Плоскость Y из YUV — это яркость. Кадр копируется: буфер камеры
        // переиспользуется следующим вызовом, а декодер работает в фоне.
        val luma = data.copyOf(width * height)
        decoding = true
        decodeWorker.execute {
            try {
                if (stopped) return@execute
                val text = QrDecoder.decode(luma, width, height)
                if (!text.isNullOrEmpty()) {
                    runOnUiThread { if (!stopped) onQr(text) }
                }
            } catch (_: Throwable) {
 }
            finally {
                decoding = false
            }
        }
    }

    private fun onQr(text: String) {
        if (!text.startsWith("LTV1|")) return
        val parts = text.split("|")
        if (parts.size < 3) return
        val address = parts[1]
        val token = parts[2]
        runOnUiThread {
            val result = Intent().apply {
                putExtra("address", address)
                // Третье поле — одноразовый код; старый длинный токен тоже
                // принимается для совместимости.
                putExtra("code", token)
                putExtra("token", token)
            }
            setResult(RESULT_OK, result)
            finish()
        }
    }

    private fun hasCameraPermission(): Boolean =
        Build.VERSION.SDK_INT < 23
            || (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED)

    // MARK: - SurfaceHolder.Callback

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        if (hasCameraPermission()) startCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val cam = camera
        if (cam != null) {
            try {
                cam.setPreviewDisplay(holder)
                cam.startPreview()
            } catch (e: Throwable) {
                stopCamera()
                startCamera()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stopCamera()
    }

    // MARK: - Служебное

    private fun dp(value: Float): Int = UiTokens.dp(this, value)

    companion object {
        private const val REQ_CAMERA = 21

        /**
         * Камера нужна только на устройстве, где она реально есть и где это не
         * телевизор. На ТВ разрешение CAMERA не запрашивается вообще.
         */
        @JvmStatic
        fun hasUsableCamera(context: Context?): Boolean {
            if (context == null) return false
            val modes = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (modes != null
                && modes.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            ) return false
            val pm = context.packageManager
            if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                || pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
                || !pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
            ) return false
            return try {
                @Suppress("DEPRECATION")
                Camera.getNumberOfCameras() > 0
            } catch (_: Throwable) {
                false
            }
        }
    }
}
