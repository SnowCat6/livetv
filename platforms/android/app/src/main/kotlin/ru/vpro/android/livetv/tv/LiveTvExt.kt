// Автор: SnowCat.
@file:Suppress("unused")

package ru.vpro.android.livetv

import android.media.tv.TvTrackInfo

/**
 * Внутренние расширения и вспомогательные функции для работы с дорожками
 * живой ТВ-сессии. Вынесены из основного класса [LiveTv], чтобы разделить
 * ответственность: LiveTv.kt — жизненный цикл сессии и видеослой,
 * LiveTvExt.kt — утилиты разбора дорожек.
 *
 * Автор: SnowCat.
 */

/** Полная информация о дорожке: язык + описание + кодек + параметры. */
internal fun TvTrackInfo.fullDescription(): String = LiveTv.describeTrack(this)

/** Человекочитаемое название типа дорожки. */
internal fun TvTrackInfo.typeLabel(): String = LiveTv.typeName(type)

/**
 * Проверка: дорожка содержит реальные параметры аудио (каналы, частота),
 * а не заглушку вендорского API.
 */
internal fun TvTrackInfo.hasRealAudioParams(): Boolean {
    if (type != TvTrackInfo.TYPE_AUDIO) return false
    return try {
        audioChannelCount > 0 && audioSampleRate > 0
    } catch (_: Throwable) {
        false
    }
}
