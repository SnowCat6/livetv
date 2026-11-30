// Автор: SnowCat.
package ru.vpro.android.livetv

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient

/**
 * Анимированный индикатор в правой части экрана эфира.
 *
 * Рисуется шейдерами и [Canvas.drawLines]: цвета и яркость считает GPU, а не
 * главный поток. Геометрия и коэффициенты волны посчитаны один раз при
 * загрузке класса; шейдеры — один раз на размер и режим. В обычном [draw] нет
 * тригонометрии по каждой риске; при ошибке сигнала добавляется дешёвая
 * детерминированная дрожь, но аллокаций в кадре по-прежнему нет.
 *
 * Фаза приходит снаружи — непрерывная, в секундах эпохи (см. [StageClock]),
 * поэтому кадр одинаков на разных устройствах.
 *
 * Поток: главный (вызывается из [ChannelStageView.onDraw]).
 */
internal class StageIndicator(
    private val density: Float,
    private val videoColor: Int,
    private val radioColor: Int,
    private val errorColor: Int
) {

    companion object {
        private const val BARS = 48
        private const val INNER = 1.06f
        private const val VIDEO_SPIN = 1.5
        private const val WAVE_SPEED = 0.45
        private const val RADIO_BUCKETS = 8
        private const val RADIO_ALPHA_MAX = 220
        private const val WAVE_POINTS = 96
        private const val PARTICLES = 28
        private const val PARTICLE_BUCKETS = 4
        private val TWO_PI = Math.PI * 2.0

        private val VIDEO_STOPS = floatArrayOf(
            0.00f, 0.08f, 0.16f, 0.24f, 0.32f, 0.40f, 0.44f,
            0.56f, 0.60f, 0.68f, 0.76f, 0.84f, 0.92f, 1.00f
        )
        private val VIDEO_ALPHAS = intArrayOf(
            230, 215, 175, 120, 65, 18, 0,
            0, 18, 65, 120, 175, 215, 230
        )

        // Косинусы и синусы углов рисок: 48 точек, старт сверху.
        private val COS = FloatArray(BARS)
        private val SIN = FloatArray(BARS)
        private val COS_1 = FloatArray(BARS)
        private val SIN_1 = FloatArray(BARS)
        private val COS_2 = FloatArray(BARS)
        private val SIN_2 = FloatArray(BARS)
        private val COS_3 = FloatArray(BARS)
        private val SIN_3 = FloatArray(BARS)

        // Контур рваной волны: точки по кругу и детерминированный «шум».
        private val WAVE_COS = FloatArray(WAVE_POINTS)
        private val WAVE_SIN = FloatArray(WAVE_POINTS)
        private val NOISE_A = FloatArray(BARS)
        private val NOISE_B = FloatArray(BARS)
        private val NOISE_C = FloatArray(BARS)

        // Частицы эфира: угол, скорость, разлёт и фаза на частицу.
        private val PARTICLE_ANGLE = FloatArray(PARTICLES)
        private val PARTICLE_SPEED = FloatArray(PARTICLES)
        private val PARTICLE_DRIFT = FloatArray(PARTICLES)
        private val PARTICLE_PHASE = FloatArray(PARTICLES)
        private val PARTICLE_WOBBLE = FloatArray(PARTICLES)

        init {
            for (i in 0 until BARS) {
                val angle = TWO_PI * i / BARS - Math.PI / 2.0
                COS[i] = Math.cos(angle).toFloat()
                SIN[i] = Math.sin(angle).toFloat()

                val offset1 = i * 0.37
                COS_1[i] = Math.cos(offset1).toFloat()
                SIN_1[i] = Math.sin(offset1).toFloat()
                val offset2 = i * 0.11
                COS_2[i] = Math.cos(offset2).toFloat()
                SIN_2[i] = Math.sin(offset2).toFloat()
                val offset3 = i * 0.73
                COS_3[i] = Math.cos(offset3).toFloat()
                SIN_3[i] = Math.sin(offset3).toFloat()

                NOISE_A[i] = hash(i, 0.13f)
                NOISE_B[i] = hash(i, 0.57f)
                NOISE_C[i] = hash(i, 0.91f)
            }

            for (i in 0 until WAVE_POINTS) {
                val angle = TWO_PI * i / WAVE_POINTS
                WAVE_COS[i] = Math.cos(angle).toFloat()
                WAVE_SIN[i] = Math.sin(angle).toFloat()
            }

            for (i in 0 until PARTICLES) {
                PARTICLE_ANGLE[i] = (TWO_PI * hash(i, 0.31f)).toFloat()
                PARTICLE_SPEED[i] = 0.09f + 0.17f * hash(i, 0.47f)
                PARTICLE_DRIFT[i] = 0.22f + 0.48f * hash(i, 0.71f)
                PARTICLE_PHASE[i] = hash(i, 0.83f)
                PARTICLE_WOBBLE[i] = 0.55f + 0.45f * hash(i, 0.97f)
            }
        }

        /** Детерминированное «случайное» число 0..1 без Random в кадре. */
        private fun hash(index: Int, seed: Float): Float {
            val value = Math.sin(index * 12.9898 + seed * 78.233) * 43758.5453
            return (value - Math.floor(value)).toFloat()
        }
    }

    // MARK: - Свойства

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val wavePath = Path()
    private val videoLines = FloatArray(BARS * 4)
    private val radioLines = Array(RADIO_BUCKETS) { FloatArray(BARS * 4) }
    private val radioCounts = IntArray(RADIO_BUCKETS)
    private val radioAlphas = IntArray(RADIO_BUCKETS)
    private val particlePoints = Array(PARTICLE_BUCKETS) { FloatArray(PARTICLES * 2) }
    private val particleCounts = IntArray(PARTICLE_BUCKETS)
    private val videoStopsNormal: IntArray
    private val videoStopsError: IntArray

    private var videoShader: Shader? = null
    private val radioShaders = arrayOfNulls<Shader>(RADIO_BUCKETS)

    private var shadersReady = false
    private var shaderVideo = false
    private var shaderError = false
    private var shaderCx = 0f
    private var shaderCy = 0f
    private var shaderRadius = 0f

    // MARK: - Инициализация

    init {
        videoStopsNormal = buildVideoStops(videoColor)
        videoStopsError = buildVideoStops(errorColor)
        val step = 2 * RADIO_BUCKETS
        for (i in 0 until RADIO_BUCKETS) {
            radioAlphas[i] = (2 * i + 1) * RADIO_ALPHA_MAX / step
        }
    }

    private fun buildVideoStops(color: Int): IntArray {
        val rgb = color and 0x00FFFFFF
        val stops = IntArray(VIDEO_ALPHAS.size)
        for (i in VIDEO_ALPHAS.indices) {
            stops[i] = rgb or (VIDEO_ALPHAS[i] shl 24)
        }
        return stops
    }

    // MARK: - Публичный интерфейс

    /**
     * Рисует активный индикатор.
     *
     * @param cx     центр кольца по X, px
     * @param cy     центр кольца по Y, px
     * @param radius радиус кольца, px
     * @param phase  непрерывная фаза из [StageClock], секунды эпохи
     * @param video  true — телевидение, false — цифровое радио
     * @param error  true — сигнал потерян: красные рваные волны и частицы
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, radius: Float,
             phase: Double, video: Boolean, error: Boolean = false) {
        ensureShaders(cx, cy, radius, video, error)
        paint.alpha = 255
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        if (video) {
            drawSignal(canvas, cx, cy, radius, phase, error)
        } else {
            drawEqualizer(canvas, cx, cy, radius, phase, error)
        }
        if (error) {
            drawInterference(canvas, cx, cy, radius, phase)
        }
        paint.shader = null
        paint.strokeCap = Paint.Cap.BUTT
    }

    // MARK: - Приватные методы

    private fun drawSignal(canvas: Canvas, cx: Float, cy: Float, radius: Float,
                           phase: Double, error: Boolean) {
        val inner = radius * INNER
        val base = radius * 0.05f
        val span = radius * 0.13f

        val spin = (phase * VIDEO_SPIN) % TWO_PI
        val spinCos = Math.cos(spin).toFloat()
        val spinSin = Math.sin(spin).toFloat()

        var p = 0
        for (i in 0 until BARS) {
            val highlight = 0.5f + 0.5f * (COS[i] * spinCos + SIN[i] * spinSin)
            // Помеха: длина рисок рвётся независимо от фазы подсветки,
            // часть рисок на миг исчезает.
            var scale = 1f
            if (error) {
                val flutter = 0.5f + 0.5f * Math.sin(
                    phase * 6.1 + NOISE_A[i] * TWO_PI).toFloat()
                val tear = 0.55f + 0.45f * Math.sin(
                    phase * 2.3 + NOISE_B[i] * TWO_PI).toFloat()
                scale = 0.10f + 0.90f * flutter * tear
                if (Math.sin(phase * 9.7 + NOISE_C[i] * TWO_PI).toFloat() < -0.60f) {
                    continue
                }
            }
            val end = inner + (base + span * highlight) * scale
            videoLines[p++] = cx + COS[i] * inner
            videoLines[p++] = cy + SIN[i] * inner
            videoLines[p++] = cx + COS[i] * end
            videoLines[p++] = cy + SIN[i] * end
        }

        matrix.setRotate(Math.toDegrees(spin).toFloat(), cx, cy)
        videoShader?.setLocalMatrix(matrix)
        paint.strokeWidth = radius * 0.018f
        paint.shader = videoShader
        canvas.drawLines(videoLines, 0, p, paint)
        paint.shader = null

        // Три расходящиеся волны — визуальный признак поиска видеосигнала.
        // При ошибке контур рвётся и дрожит, как помеха в эфире.
        val rgb = (if (error) errorColor else videoColor) and 0x00FFFFFF
        for (k in 0..2) {
            val progress = (phase * WAVE_SPEED + k / 3.0) % 1.0
            val born = smooth(0f, 0.16f, progress.toFloat())
            val alpha = ((if (error) 175f else 110f) * (1.0 - progress) * born).toInt()
            if (alpha <= 0) continue
            paint.color = rgb or (alpha shl 24)
            val waveRadius = radius * (0.96f + 0.62f * progress.toFloat())
            if (error) {
                drawTornWave(canvas, cx, cy, radius, progress, phase, rgb, alpha)
            } else {
                paint.strokeWidth = 1.5f * density
                canvas.drawCircle(cx, cy, waveRadius, paint)
            }
        }
    }

    private fun drawEqualizer(canvas: Canvas, cx: Float, cy: Float, radius: Float,
                              phase: Double, error: Boolean) {
        val inner = radius * INNER
        val base = radius * 0.08f
        val span = radius * 0.30f

        val a1 = (phase * 1.7) % TWO_PI
        val a2 = (phase * 2.9) % TWO_PI
        val a3 = (phase * 0.9) % TWO_PI
        val s1 = Math.sin(a1).toFloat()
        val c1 = Math.cos(a1).toFloat()
        val s2 = Math.sin(a2).toFloat()
        val c2 = Math.cos(a2).toFloat()
        val s3 = Math.sin(a3).toFloat()
        val c3 = Math.cos(a3).toFloat()

        for (i in 0 until RADIO_BUCKETS) {
            radioCounts[i] = 0
        }

        for (i in 0 until BARS) {
            // Слагаемые вынесены в переменные: перенос строки перед `+`
            // Kotlin считает концом выражения, и волна оставалась 0.55.
            val term1 = 0.30 * (s1 * COS_1[i] + c1 * SIN_1[i])
            val term2 = 0.15 * (s2 * COS_2[i] + c2 * SIN_2[i])
            val term3 = 0.10 * (s3 * COS_3[i] + c3 * SIN_3[i])
            var wave = 0.55 + term1 + term2 + term3
            if (error) {
                // Звук тоже «сыпется»: уровни скачут, часть столбиков пропадает.
                val glitch = 0.25f + 0.75f * (0.5f + 0.5f * Math.sin(
                    phase * 7.3 + i * 2.17).toFloat())
                wave *= glitch
                if (Math.sin(phase * 11.3 + i * 1.31).toFloat() < -0.55f) {
                    continue
                }
            }
            val level = Math.max(0.08, Math.min(1.0, wave)).toFloat()
            val life = smooth(0.10f, 0.45f, level)
            val alpha = ((70f + 150f * level) * life).toInt()
            if (alpha < 6) continue
            val bucket = Math.min(RADIO_BUCKETS - 1,
                    alpha * RADIO_BUCKETS / (RADIO_ALPHA_MAX + 1))
            val end = inner + (base + span * level) * (0.35f + 0.65f * life)

            var p = radioCounts[bucket]
            val line = radioLines[bucket]
            line[p++] = cx + COS[i] * inner
            line[p++] = cy + SIN[i] * inner
            line[p++] = cx + COS[i] * end
            line[p++] = cy + SIN[i] * end
            radioCounts[bucket] = p
        }

        paint.strokeWidth = radius * 0.022f
        for (bucket in 0 until RADIO_BUCKETS) {
            val count = radioCounts[bucket]
            if (count == 0) continue
            paint.shader = radioShaders[bucket]
            canvas.drawLines(radioLines[bucket], 0, count, paint)
        }
    }

    /**
     * Рваное кольцо помехи: контур волнистый, с разрывами. Точки идут по
     * заранее посчитанному кругу, поэтому в кадре нет таблиц и аллокаций.
     */
    private fun drawTornWave(canvas: Canvas, cx: Float, cy: Float, radius: Float,
                             progress: Double, phase: Double, rgb: Int, alpha: Int) {
        val baseRadius = radius * (0.96f + 0.62f * progress.toFloat())
        val amplitude = radius * (0.035f + 0.045f * progress.toFloat())
        val p1 = phase * 2.7
        val p2 = phase * 1.9
        val p3 = phase * 4.3
        wavePath.reset()
        var pen = false
        for (j in 0 until WAVE_POINTS) {
            val angle = TWO_PI * j / WAVE_POINTS
            val wobble = 0.65 * Math.sin(angle * 3.0 + p1) +
                    0.30 * Math.sin(angle * 7.0 - p2) +
                    0.15 * Math.sin(angle * 11.0 + p3)
            val gap = Math.sin(angle * 5.0 + phase * 3.1).toFloat() < -0.25f
            if (gap) {
                pen = false
                continue
            }
            val r = baseRadius + amplitude * wobble.toFloat()
            val x = cx + WAVE_COS[j] * r
            val y = cy + WAVE_SIN[j] * r
            if (pen) {
                wavePath.lineTo(x, y)
            } else {
                wavePath.moveTo(x, y)
                pen = true
            }
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = (1.4f + 0.8f * progress.toFloat()) * density
        paint.color = rgb or (alpha shl 24)
        canvas.drawPath(wavePath, paint)
    }

    /**
     * Частицы эфира: искры улетают от кольца и гаснут. Четыре корзины по
     * дальности — четыре вызова `drawPoints` вместо отдельных кругов.
     */
    private fun drawInterference(canvas: Canvas, cx: Float, cy: Float, radius: Float,
                                 phase: Double) {
        val rgb = errorColor and 0x00FFFFFF
        for (i in 0 until PARTICLE_BUCKETS) {
            particleCounts[i] = 0
        }
        for (i in 0 until PARTICLES) {
            val life = ((phase * PARTICLE_SPEED[i] + PARTICLE_PHASE[i]) % 1.0).toFloat()
            val wobble = Math.sin(phase * 2.4 + i * 0.9).toFloat() *
                    0.10f * (0.35f + life) * PARTICLE_WOBBLE[i]
            val angle = PARTICLE_ANGLE[i].toDouble() + wobble.toDouble()
            // Девять из десяти частиц улетают, редкие — падают к кольцу.
            val distance = if (i % 10 == 0) {
                radius * (1.52f - PARTICLE_DRIFT[i] * life)
            } else {
                radius * (1.02f + PARTICLE_DRIFT[i] * life)
            }
            val x = cx + Math.cos(angle).toFloat() * distance
            val y = cy + Math.sin(angle).toFloat() * distance
            val bucket = Math.min(PARTICLE_BUCKETS - 1,
                    (life * PARTICLE_BUCKETS).toInt())
            var p = particleCounts[bucket]
            particlePoints[bucket][p++] = x
            particlePoints[bucket][p++] = y
            particleCounts[bucket] = p
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = null
        for (bucket in 0 until PARTICLE_BUCKETS) {
            val count = particleCounts[bucket]
            if (count == 0) continue
            paint.strokeWidth = (3.2f - bucket * 0.55f) * density
            paint.color = rgb or ((220 - bucket * 48) shl 24)
            canvas.drawPoints(particlePoints[bucket], 0, count, paint)
        }
    }

    private fun ensureShaders(cx: Float, cy: Float, radius: Float, video: Boolean,
                              error: Boolean) {
        if (shadersReady && shaderVideo == video && shaderError == error
                && shaderCx == cx && shaderCy == cy && shaderRadius == radius) {
            return
        }
        shaderCx = cx
        shaderCy = cy
        shaderRadius = radius
        shaderVideo = video
        shaderError = error
        shadersReady = true
        if (video) {
            videoShader = SweepGradient(cx, cy,
                if (error) videoStopsError else videoStopsNormal, VIDEO_STOPS)
        } else {
            buildRadioShaders(cx, cy, radius,
                if (error) errorColor else radioColor)
        }
    }

    private fun buildRadioShaders(cx: Float, cy: Float, radius: Float, color: Int) {
        val rgb = color and 0x00FFFFFF
        val outer = radius * 1.46f
        for (i in 0 until RADIO_BUCKETS) {
            val alpha = radioAlphas[i]
            val colors = intArrayOf(
                rgb or (alpha shl 24),
                rgb or (alpha shl 24),
                rgb
            )
            radioShaders[i] = RadialGradient(cx, cy, outer, colors,
                    floatArrayOf(0f, 0.985f, 1f), Shader.TileMode.CLAMP)
        }
    }
}

/** Плавный переход 0..1 на отрезке [edge0, edge1] без рывка на краях. */
private fun smooth(edge0: Float, edge1: Float, value: Float): Float {
    val t = Math.max(0f, Math.min(1f, (value - edge0) / (edge1 - edge0)))
    return t * t * (3f - 2f * t)
}
