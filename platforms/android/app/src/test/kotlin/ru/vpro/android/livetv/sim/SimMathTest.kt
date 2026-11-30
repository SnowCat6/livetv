// Автор: SnowCat.
package ru.vpro.android.livetv.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * Математика мира: углы в диапазоне (−π; π], шаг обновления по дистанции и
 * положительный остаток. Функции чистые, Android им не нужен, поэтому это
 * первый настоящий гейт `./build.sh test` вместо формального «NO-SOURCE».
 *
 * Автор: SnowCat.
 */
class SimMathTest {

    private val tau = 2f * PI.toFloat()

    @Test
    fun angleInsideRangeStaysAsIs() {
        assertEquals(0f, SimMath.normalizeAngle(0f), 1e-6f)
        assertEquals(1f, SimMath.normalizeAngle(1f), 1e-6f)
        assertEquals(-1f, SimMath.normalizeAngle(-1f), 1e-6f)
    }

    @Test
    fun angleAbovePiWrapsBack() {
        val value = PI.toFloat() + 0.5f
        val normalized = SimMath.normalizeAngle(value)
        assertEquals(value - tau, normalized, 1e-5f)
        assertTrue(normalized <= PI.toFloat())
    }

    @Test
    fun angleBelowMinusPiWrapsForward() {
        val value = -PI.toFloat() - 0.5f
        val normalized = SimMath.normalizeAngle(value)
        assertEquals(value + tau, normalized, 1e-5f)
        assertTrue(normalized >= -PI.toFloat())
    }

    @Test
    fun manyTurnsCollapseIntoRange() {
        val value = 7f * tau + 0.25f
        val normalized = SimMath.normalizeAngle(value)
        assertEquals(0.25f, normalized, 1e-4f)
    }

    @Test
    fun farAngleShorterThanOneTurn() {
        // Регресс: цикл в normalizeAngle обязан обойти больше одного оборота,
        // иначе 5π остаётся вне диапазона и поворот корабля дёргается.
        val value = 5f * PI.toFloat()
        val normalized = SimMath.normalizeAngle(value)
        assertTrue("5π вне диапазона: $normalized",
            normalized > -PI.toFloat() - 1e-5f && normalized <= PI.toFloat() + 1e-5f)
    }

    @Test
    fun nearZoneUpdatesEveryFrame() {
        assertEquals(0f, SimMath.intervalFor(10f, 30f, 100f, 0.2f), 1e-6f)
        assertEquals(0f, SimMath.intervalFor(30f, 30f, 100f, 0.2f), 1e-6f)
    }

    @Test
    fun farZoneGrowsTowardsFarStep() {
        val close = SimMath.intervalFor(31f, 30f, 100f, 0.2f)
        val middle = SimMath.intervalFor(65f, 30f, 100f, 0.2f)
        val far = SimMath.intervalFor(100f, 30f, 100f, 0.2f)
        assertTrue("шаг должен расти: $close / $middle / $far", close < middle && middle < far)
        assertEquals(0.2f, far, 1e-5f)
    }

    @Test
    fun distanceBeyondLimitIsClamped() {
        assertEquals(0.2f, SimMath.intervalFor(500f, 30f, 100f, 0.2f), 1e-5f)
    }

    @Test
    fun degenerateSpanDoesNotDivideByZero() {
        // near == limit: опорный интервал не должен стать NaN/Infinity.
        val value = SimMath.intervalFor(50f, 50f, 50f, 0.2f)
        assertTrue("ожидалось конечное число: $value", value.isFinite())
    }

    @Test
    fun wrapKeepsPositiveRemainder() {
        assertEquals(1f, SimMath.wrap(11f, 10f), 1e-6f)
        assertEquals(9f, SimMath.wrap(-1f, 10f), 1e-6f)
        assertEquals(0f, SimMath.wrap(-10f, 10f), 1e-6f)
        assertEquals(2.5f, SimMath.wrap(12.5f, 10f), 1e-6f)
    }

    @Test
    fun zeroSizeWrapIsZero() {
        assertEquals(0f, SimMath.wrap(5f, 0f), 1e-6f)
        assertEquals(0f, SimMath.wrap(5f, -3f), 1e-6f)
    }
}
