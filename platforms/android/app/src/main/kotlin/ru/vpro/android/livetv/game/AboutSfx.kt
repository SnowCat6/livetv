// Автор: SnowCat.
package ru.vpro.android.livetv

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Звуки мини-игры «О программе»: короткие эффекты синтезируются кодом.
 *
 * В проекте нет аудиофайлов и сети, поэтому каждый эффект — короткая
 * PCM-волна, посчитанная один раз и записанная в статический
 * [AudioTrack]; повторный запуск просто проигрывает её заново.
 *
 * Звук идёт в отдельном игровом аудиоканале (USAGE_GAME): системная
 * громкость не меняется, а фокус звука на время игры отдаёт телевизор.
 * После эффекта трек останавливается.
 *
 * Треки создаются лениво при первом звуке, по два на эффект (чтобы
 * быстрые повторы не обрывали друг друга). Если аудио недоступно, эффекты
 * молча пропускаются — игра не должна зависеть от звука.
 */
internal class AboutSfx {

    // MARK: - Вложенные типы

    /** Эффекты игры. */
    enum class Sound {
        /** Мягкое касание астероида. */
        BOUNCE,
        /** Взрыв корабля. */
        CRASH,
        /** Телепортация. */
        TELEPORT,
        /** Спасённый котик. */
        RESCUE,
        /** Побит рекорд полёта. */
        RECORD
    }

    // MARK: - Константы

    companion object {
        private const val RATE = 44100
        /** Сколько треков на эффект: быстрые повторы не обрывают предыдущий. */
        private const val POOL = 2
        /** Общая громкость эффектов: звучно, но не громче эфира. */
        private const val MASTER = 0.5f

        /** Запас после длительности эффекта: трек успевает доиграть. */
        private const val STOP_MARGIN_MS = 40L

        /** После остановки трека: полёт снова закрепляет тишину эфира. */
        @Volatile
        var guard: (() -> Unit)? = null

    }

    // MARK: - Свойства

    private val tracks = arrayOfNulls<AudioTrack>(Sound.entries.size * POOL)
    private val stops = arrayOfNulls<Runnable>(tracks.size)
    private val handler = Handler(Looper.getMainLooper())
    private var broken = false

    // MARK: - Публичный интерфейс

    /** Играет эффект; при недоступном аудио молча пропускает. */
    fun play(sound: Sound) {
        if (broken) return
        val base = sound.ordinal * POOL
        var slot = -1
        for (i in 0 until POOL) {
            val index = base + i
            val candidate = tracks[index]
            if (candidate == null) {
                val created = makeTrack(sound)
                if (created == null) {
                    // Аудио не поднялось: больше не пытаемся.
                    broken = true
                    return
                }
                tracks[index] = created
                slot = index
                break
            }
            if (candidate.playState != AudioTrack.PLAYSTATE_PLAYING) {
                slot = index
                break
            }
        }
        if (slot < 0) {
            // Оба трека звучат: перезапускаем первый — эффект короткий.
            slot = base
        }
        val track = tracks[slot] ?: return
        stops[slot]?.let { handler.removeCallbacks(it) }
        try {
            track.stop()
            track.reloadStaticData()
            track.play()
        } catch (_: Throwable) {
            // Трек мог закрыться параллельно: эффект просто не прозвучал.
        }
        guard?.invoke()
        val stop = Runnable {
            stops[slot] = null
            try {
                track.stop()
            } catch (_: Throwable) {
                // уже остановлен
            }
            guard?.invoke()
        }
        stops[slot] = stop
        handler.postDelayed(stop, durationMs(sound) + STOP_MARGIN_MS)
    }

    /** Останавливает и освобождает все треки. */
    fun release() {
        for (i in stops.indices) {
            stops[i]?.let { handler.removeCallbacks(it) }
            stops[i] = null
        }
        for (i in tracks.indices) {
            val track = tracks[i]
            if (track != null) {
                try {
                    track.stop()
                } catch (_: Throwable) {
                    // уже остановлен
                }
                track.release()
                tracks[i] = null
            }
        }
        broken = false
    }

    // MARK: - Приватные методы

    private fun durationMs(sound: Sound): Long = when (sound) {
        Sound.BOUNCE -> 140L
        Sound.CRASH -> 650L
        Sound.TELEPORT -> 420L
        Sound.RESCUE -> 500L
        Sound.RECORD -> 450L
    }

    private fun makeTrack(sound: Sound): AudioTrack? {
        val pcm = synth(sound)
        if (pcm.isEmpty()) return null
        return try {
            // Устаревший конструктор с потоком: он работает на всём диапазоне
            // minSdk, тогда как билдер появился только в API 23.
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val track = AudioTrack(
                attributes,
                format,
                pcm.size * 2,
                AudioTrack.MODE_STATIC,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            track.write(pcm, 0, pcm.size)
            track
        } catch (_: Throwable) {
            null
        }
    }

    private fun synth(sound: Sound): ShortArray = when (sound) {
        Sound.BOUNCE -> bounce()
        Sound.CRASH -> crash()
        Sound.TELEPORT -> teleport()
        Sound.RESCUE -> rescue()
        Sound.RECORD -> record()
    }

    /** Короткий падающий тон с быстрым затуханием: «тук» по камню. */
    private fun bounce(): ShortArray {
        val dur = 0.14
        val n = (RATE * dur).toInt()
        val pcm = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val k = i.toDouble() / n
            val freq = 230.0 - 130.0 * k
            phase += 2.0 * PI * freq / RATE
            val v = sin(phase) * exp(-k * 9.0) * 0.85
            pcm[i] = toSample(v)
        }
        return pcm
    }

    /** Взрыв: тяжёлый шум с быстрым спадом и низкий удар в начале. */
    private fun crash(): ShortArray {
        val dur = 0.65
        val n = (RATE * dur).toInt()
        val pcm = ShortArray(n)
        val noise = Random(4242L)
        var filtered = 0.0
        var boom = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            val k = i.toDouble() / n
            filtered += (noise.nextDouble() * 2.0 - 1.0 - filtered) * 0.18
            boom += 2.0 * PI * 72.0 / RATE
            val env = exp(-t * 6.5)
            val v = filtered * 0.75 * env + sin(boom) * exp(-t * 9.0) * 0.6
            pcm[i] = toSample(v)
        }
        return pcm
    }

    /** Телепорт: быстрый восходящий свип с призвуком октавой выше. */
    private fun teleport(): ShortArray {
        val dur = 0.42
        val n = (RATE * dur).toInt()
        val pcm = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val k = i.toDouble() / n
            val freq = 350.0 * 4.3.pow(k)
            phase += 2.0 * PI * freq / RATE
            val env = sin(PI * k)
            val v = sin(phase) * 0.55 * env + sin(phase * 2.0) * 0.15 * env
            pcm[i] = toSample(v)
        }
        return pcm
    }

    /** Спасение котика: два нежных тона с подъёмом и спадом. */
    private fun rescue(): ShortArray {
        val dur = 0.5
        val n = (RATE * dur).toInt()
        val pcm = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val k = i.toDouble() / n
            val freq: Double = if (k < 0.42) {
                700.0 + 260.0 * (k / 0.42)
            } else {
                1250.0 - 320.0 * ((k - 0.42) / 0.58)
            }
            phase += 2.0 * PI * freq / RATE
            val attack = min(1.0, k / 0.06)
            val release = min(1.0, (1.0 - k) / 0.14)
            val env = attack * release
            val v = (sin(phase) * 0.5 + sin(phase * 2.0) * 0.1) * env
            pcm[i] = toSample(v)
        }
        return pcm
    }

    /** Рекорд: короткая фанфара из трёх восходящих нот. */
    private fun record(): ShortArray {
        val dur = 0.45
        val n = (RATE * dur).toInt()
        val pcm = ShortArray(n)
        val notes = doubleArrayOf(880.0, 1108.7, 1318.5)
        var phase = 0.0
        for (i in 0 until n) {
            val k = i.toDouble() / n
            val note = min(2, (k * 3.0).toInt())
            val local = k * 3.0 - note
            phase += 2.0 * PI * notes[note] / RATE
            val env = min(1.0, local / 0.12) * min(1.0, (1.0 - local) / 0.18)
            val v = (sin(phase) * 0.42 + sin(phase * 2.0) * 0.08) * env
            pcm[i] = toSample(v)
        }
        return pcm
    }

    /** PCM-сэмпл с ограничением: синтез не должен щёлкать на пиках. */
    private fun toSample(value: Double): Short {
        val v = value * MASTER * 32767.0
        return when {
            v > 32767.0 -> Short.MAX_VALUE
            v < -32768.0 -> Short.MIN_VALUE
            else -> v.toInt().toShort()
        }
    }
}
