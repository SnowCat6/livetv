package ru.vpro.android.livetv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log

/**
 * Диспетчер универсальной сборки: выбирает телевизионный или мобильный экран.
 *
 * <p>На телевизоре с Leanback пользователь обычно попадает сразу в
 * [MainActivity] через отдельную иконку. Диспетчер нужен для обычного лончера,
 * запуска по ADB и устройств без Leanback-категории. Признак телевизора —
 * текущий UI-режим или системные возможности Leanback и телевизора.</p>
 *
 * <p>Активность ничего не рисует и завершается сразу после выбора. Автор: SnowCat.</p>
 */
class UniversalActivity : Activity() {

    companion object {
        private const val TAG = "LiveTvAlt"

        private fun isTelevision(context: Context): Boolean {
            val manager = context.getSystemService(UI_MODE_SERVICE) as? UiModeManager
            if (manager != null
                && manager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            ) {
                return true
            }
            val pm = context.packageManager
            return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                    || pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val television = isTelevision(this)
        val target = if (television) MainActivity::class.java else PhoneActivity::class.java
        Log.i(
            TAG,
            "UNIVERSAL: выбран " + (if (television) "телевизионный" else "мобильный")
                    + " интерфейс"
        )
        startActivity(Intent(this, target))
        finish()
    }
}
