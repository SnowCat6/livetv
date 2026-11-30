// Автор: SnowCat.
package ru.vpro.android.livetv.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.PI

/**
 * Управление полётом пальцем: касание задаёт курс, а удержание его не теряет.
 * Проверки на чистом мире — Android для них не нужен.
 *
 * Автор: SnowCat.
 */
class GameWorldTouchTest {

    private val density = 2.75f

    private fun flying(): GameWorld {
        val world = GameWorld()
        world.resize(1080, 1920, density)
        world.setFrameHz(60f)
        world.start(0f)
        // Сборка на космодроме: полёт начинается по LAUNCH_ASSEMBLY.
        for (step in 0 until 120) {
            if (world.state == GameWorld.State.Flying) {
                return world
            }
            world.step(0.016f)
        }
        throw AssertionError("полёт не начался")
    }

    private fun hold(world: GameWorld, x: Float, y: Float) {
        world.steerByTouch(x, y)
    }

    @Test
    fun courseFollowsFingerWithoutFurtherEvents() {
        val world = flying()
        val touchX = 940f
        val touchY = 400f
        hold(world, touchX, touchY)
        var angle = world.shipAngle
        for (step in 0 until 30) {
            world.step(0.016f)
            angle = world.shipAngle
        }
        // Курс — направление от корабля к пальцу, и он остался таким же без
        // единого нового события движения: тяга держится всё удержание.
        val expected = atan2(touchX - world.screenX(world.shipX), -(touchY - world.screenY(world.shipY)))
        assertEquals(expected, world.desiredAngle, 0.05f)
        assertTrue("корабль должен развернуться к пальцу: $angle", kotlin.math.abs(angle) > 0.3f)
        assertTrue("тяга удержания должна быть живой", world.thrustLevel > 0.8f)
        assertTrue("корабль должен лететь", world.speed() > 20f)
        assertTrue(world.shipX > 0f)
    }

    @Test
    fun releaseStopsHoldingTheCourse() {
        val world = flying()
        hold(world, 940f, 400f)
        for (step in 0 until 30) {
            world.step(0.016f)
        }
        world.releaseTouch()
        for (step in 0 until 38) {
            world.step(0.016f)
        }
        // Палец снят: THRUST_HOLD истекает и тяга гаснет — корабль не летит
        // к точке, которую уже никто не держит.
        assertTrue("тяга должна погаснуть: ${world.thrustLevel}", world.thrustLevel < 0.5f)
    }

    @Test
    fun tapTeleportsTowardsTheFinger() {
        val world = flying()
        val beforeX = world.shipX
        world.tap(880f, world.screenY(world.shipY))
        assertEquals(PI.toFloat() / 2f, world.shipAngle, 0.05f)
        assertEquals(520f, world.shipX - beforeX, 1f)
        assertTrue(world.teleportCooldown > 0f)
    }

    @Test
    fun tapInHudStripDoesNothing() {
        val world = flying()
        val beforeX = world.shipX
        world.tap(880f, 1920f - 10f)
        assertEquals(0f, world.teleportCooldown, 1e-6f)
        assertEquals(beforeX, world.shipX, 1e-3f)
    }
}
