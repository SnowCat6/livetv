// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.pm.PackageManager
import android.media.tv.TvInputInfo
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import java.lang.reflect.Method
import java.util.Locale

/**
 * Неизменяемый снимок фактов об устройстве для профиля совместимости.
 *
 * Собирается один раз в фоновом потоке: только публичные и читающие пробы —
 * поля [Build], системные свойства, список разделяемых библиотек,
 * установленные вендорские пакеты, возможности [PackageManager] и
 * параметры экрана. Никаких setter'ов, root и новых разрешений.
 */
internal class DeviceFacts private constructor(
    @JvmField val manufacturer: String,
    @JvmField val model: String,
    @JvmField val device: String,
    @JvmField val board: String,
    @JvmField val platform: String,
    @JvmField val twoWorlds: String,
    @JvmField val sdk: Int,
    @JvmField val tif: Boolean,
    @JvmField val pictureInPicture: Boolean,
    @JvmField val hdmiCec: Boolean,
    @JvmField val vendorLibrary: Boolean,
    @JvmField val vendorClass: Boolean,
    @JvmField val vendorPackages: Boolean,
    @JvmField val hdr: Boolean,
    @JvmField val canRecord: Boolean,
    @JvmField val tunerCount: Int,
    @JvmField val displayWidth: Int,
    @JvmField val displayHeight: Int,
    @JvmField val displayDpi: Int
) {

    companion object {
        private const val TAG = "LiveTvFacts"

        /** Собрать факты; вызывать только в фоновом потоке. */
        @JvmStatic
        fun collect(context: Context): DeviceFacts {
            val pm = context.packageManager
            val metrics: DisplayMetrics = context.resources.displayMetrics
            var canRecord = false
            var tunerCount = -1
            try {
                val tuner = TvApi.firstTuner(context)
                if (tuner != null) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        canRecord = tuner.canRecord()
                    }
                    if (Build.VERSION.SDK_INT >= 28) {
                        tunerCount = tuner.tunerCount
                    }
                    Log.i(TAG, "тюнер: canRecord=$canRecord" +
                            ", tunerCount=$tunerCount" +
                            ", id=${tuner.id}")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "тюнер не опрошен: $e")
            }
            return DeviceFacts(
                text(Build.MANUFACTURER), text(Build.MODEL), text(Build.DEVICE),
                text(Build.BOARD), property("ro.board.platform"),
                property("ro.mtk.twoworlds"), Build.VERSION.SDK_INT,
                hasFeature(pm, PackageManager.FEATURE_LIVE_TV),
                hasFeature(pm, PackageManager.FEATURE_PICTURE_IN_PICTURE),
                hasFeature(pm, "android.hardware.hdmi.cec"),
                hasSharedLibrary(pm, "com.mediatek.twoworlds.tv"),
                hasClass("com.mediatek.twoworlds.tv.MtkTvBroadcast"),
                hasPackage(pm, "com.mediatek.tvinput")
                        || hasPackage(pm, "com.mediatek.wwtv.tvcenter")
                        || hasPackage(pm, "com.mediatek.wwtv.setting"),
                hasHdr(context),
                canRecord, tunerCount,
                metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }

        /** Нижний регистр без лишних пробелов — для сравнения профиля. */
        @JvmStatic
        fun normalized(value: String?): String {
            return value?.trim()?.lowercase(Locale.ROOT) ?: ""
        }

        // MARK: - Пробы

        private fun text(value: String?): String {
            return value?.trim() ?: ""
        }

        private fun hasFeature(pm: PackageManager?, feature: String): Boolean {
            return try {
                pm != null && pm.hasSystemFeature(feature)
            } catch (ignored: Throwable) {
                false
            }
        }

        private fun hasPackage(pm: PackageManager, name: String): Boolean {
            return try {
                pm.getPackageInfo(name, 0)
                true
            } catch (ignored: Throwable) {
                false
            }
        }

        private fun hasHdr(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 24) return false
            return try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    ?: return false
                val display: Display = wm.defaultDisplay ?: return false
                val caps = display.hdrCapabilities ?: return false
                caps.supportedHdrTypes.isNotEmpty()
            } catch (ignored: Throwable) {
                false
            }
        }

        private fun hasSharedLibrary(pm: PackageManager, name: String): Boolean {
            return try {
                val libraries = pm.systemSharedLibraryNames ?: return false
                libraries.any { name == it }
            } catch (ignored: Throwable) {
                false
            }
        }

        private fun hasClass(name: String): Boolean {
            return try {
                Class.forName(name, false, DeviceFacts::class.java.classLoader)
                true
            } catch (ignored: Throwable) {
                false
            }
        }

        /**
         * Системное свойство через скрытый `android.os.SystemProperties`.
         * Чтение, без инициализации вендорных классов; при запрете — пустая строка.
         */
        private fun property(key: String): String {
            return try {
                val clazz = Class.forName("android.os.SystemProperties")
                val get: Method = clazz.getMethod("get", String::class.java)
                val value = get.invoke(null, key)
                value?.toString()?.trim() ?: ""
            } catch (ignored: Throwable) {
                ""
            }
        }
    }

    // MARK: - Публичный интерфейс

    /** Короткая подпись «Skyworth globe · mt5891 · API 26». */
    fun buildLabel(): String {
        val label = StringBuilder()
        label.append(manufacturer).append(' ').append(device)
        if (platform.isNotEmpty()) {
            label.append(" \u00B7 ").append(platform)
        }
        label.append(" \u00B7 API ").append(sdk)
        return label.toString()
    }

    /** Причина отсутствия уровня сигнала для диагностики. */
    fun signalLevelReason(): String {
        if (!tif) return "no-tif"
        if (sdk < 33) return "api"
        return ""
    }
}
