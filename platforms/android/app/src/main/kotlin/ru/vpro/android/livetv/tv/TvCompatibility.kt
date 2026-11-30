// Автор: SnowCat.
@file:Suppress("unused")

package ru.vpro.android.livetv

import android.content.Context

/**
 * Единственный источник правды о возможностях устройства.
 *
 * Профиль семейства и состояния возможностей вычисляются один раз в фоновом
 * потоке после первого кадра. Интерфейс не читает android.os.Build и
 * PackageManager напрямую: скрытые пункты получают причину в диагностике.
 *
 * Автор: SnowCat.
 */
internal class TvCompatibility private constructor() {

    // MARK: - Вложенные типы

    enum class Support {
        YES, NO, UNKNOWN, PRIVILEGED
    }

    enum class Capability {
        TIF, EPG, SIGNAL_LEVEL, SIGNAL_REASON, PIP,
        RECORDING, MULTIVIEW, HDR, CEC, VENDOR_API, PICTURE_MENU, ROOT_BRIDGE
    }

    enum class UiVariant {
        LITE, STANDARD, FULL, COMPANION
    }

    enum class Family {
        SKYWORTH_GLOBE_MT5891, MTK_TWOWORLDS, GENERIC_TIF, UNKNOWN
    }

    class Snapshot(
        @JvmField val facts: DeviceFacts,
        @JvmField val family: Family,
        @JvmField val variant: UiVariant,
        @JvmField val tif: Support,
        @JvmField val epg: Support,
        @JvmField val signalLevel: Support,
        @JvmField val signalReason: Support,
        @JvmField val pip: Support,
        @JvmField val recording: Support,
        @JvmField val multiview: Support,
        @JvmField val hdr: Support,
        @JvmField val cec: Support,
        @JvmField val vendorApi: Support,
        @JvmField val pictureMenu: Support,
        @JvmField val rootBridge: Support
    ) {
        fun of(capability: Capability): Support = when (capability) {
            Capability.TIF -> tif
            Capability.EPG -> epg
            Capability.SIGNAL_LEVEL -> signalLevel
            Capability.SIGNAL_REASON -> signalReason
            Capability.PIP -> pip
            Capability.RECORDING -> recording
            Capability.MULTIVIEW -> multiview
            Capability.HDR -> hdr
            Capability.CEC -> cec
            Capability.VENDOR_API -> vendorApi
            Capability.PICTURE_MENU -> pictureMenu
            Capability.ROOT_BRIDGE -> rootBridge
        }
    }

    // MARK: - Static Properties

    companion object {
        @Volatile
        private var snapshot: Snapshot? = null
        @Volatile
        private var warming = false

        /** Собрать профиль один раз; вызывать в фоновом потоке после первого кадра. */
        @JvmStatic
        fun warm(context: Context) {
            if (snapshot != null || warming) return
            synchronized(TvCompatibility::class.java) {
                if (snapshot != null || warming) return
                warming = true
                try {
                    snapshot = build(DeviceFacts.collect(context))
                } finally {
                    warming = false
                }
            }
        }

        /** Готовый снимок или null, пока проба не завершилась. */
        @JvmStatic
        fun snapshot(): Snapshot? = snapshot

        /** Уровень сигнала доступен только на API 33+ и при живом TIF. */
        @JvmStatic
        fun signalLevelSupported(): Boolean {
            val current = snapshot ?: return false
            return current.signalLevel == Support.YES
        }

        // MARK: - Private Methods

        private fun build(facts: DeviceFacts): Snapshot {
            val family = family(facts)
            val tif = if (facts.tif) Support.YES else Support.NO
            val epg = if (facts.tif) Support.YES else Support.NO
            val signalReason = if (facts.tif) Support.YES else Support.NO
            val signalLevel = facts.tif && facts.sdk >= 33
            val vendorApi = if (facts.vendorLibrary && facts.vendorClass)
                Support.PRIVILEGED else Support.NO
            val pictureMenu = if (family == Family.SKYWORTH_GLOBE_MT5891)
                Support.NO else Support.UNKNOWN
            val recording = if (facts.tif && facts.sdk >= 24 && facts.canRecord)
                Support.UNKNOWN else Support.NO
            val multiview = when {
                !facts.tif -> Support.NO
                facts.tunerCount >= 0 && facts.tunerCount < 2 -> Support.NO
                else -> Support.UNKNOWN
            }
            val variant = when {
                !facts.tif -> UiVariant.LITE
                facts.pictureInPicture && recording == Support.YES
                        && multiview == Support.YES -> UiVariant.FULL
                else -> UiVariant.STANDARD
            }
            return Snapshot(
                facts, family, variant, tif, epg,
                if (signalLevel) Support.YES else Support.NO,
                signalReason,
                if (facts.pictureInPicture) Support.YES else Support.NO,
                recording, multiview,
                if (facts.hdr) Support.YES else Support.NO,
                if (facts.hdmiCec) Support.YES else Support.NO,
                vendorApi, pictureMenu, Support.NO
            )
        }

        private fun family(facts: DeviceFacts): Family {
            val manufacturer = DeviceFacts.normalized(facts.manufacturer)
            val device = DeviceFacts.normalized(facts.device)
            val platform = DeviceFacts.normalized(facts.platform)
            val skyworth = manufacturer.contains("skyworth")
                    && ("globe" == device || "globe_eu" == device)
                    && platform.contains("mt5891")
                    && "1" == facts.twoWorlds
            if (skyworth && facts.vendorLibrary && facts.vendorClass) {
                return Family.SKYWORTH_GLOBE_MT5891
            }
            val mtk = "1" == facts.twoWorlds
                    || platform.contains("mt")
                    || facts.vendorLibrary
            if (mtk) return Family.MTK_TWOWORLDS
            return if (facts.tif) Family.GENERIC_TIF else Family.UNKNOWN
        }
    }
}
