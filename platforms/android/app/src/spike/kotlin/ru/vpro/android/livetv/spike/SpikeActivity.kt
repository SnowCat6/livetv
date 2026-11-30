package ru.vpro.android.livetv.spike

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Замерный экран Kotlin-рендера: одна GL-поверхность, подписи — растровый слой
 * Android-текста внутри неё, без нативной библиотеки и без второго окна.
 * Открывается скрытым extra `livetv_spike` из MainActivity.
 *
 * Автор: SnowCat.
 */
class SpikeActivity : Activity() {

    private lateinit var surfaceView: SpikeSurfaceView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        val layers = intent.getIntExtra(
            "livetv_layers", ru.vpro.android.livetv.scene.GameRenderer.LAYER_ALL
        )
        val hudVisible = !intent.getBooleanExtra("livetv_nohud", false)
        surfaceView = SpikeSurfaceView(
            this,
            resources.displayMetrics.density,
            layers,
            hudVisible
        )
        root.addView(surfaceView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        surfaceView.resume()
    }

    override fun onPause() {
        surfaceView.pause()
        super.onPause()
    }

    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }
}
