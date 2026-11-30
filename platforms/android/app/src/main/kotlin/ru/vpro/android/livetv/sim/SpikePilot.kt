package ru.vpro.android.livetv.sim

import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Автопилот спайка: держит корабль в движении и уводит от ближних камней.
 * Нужен только для замера — в игре курс задаёт пульт или палец.
 *
 * Автор: SnowCat.
 */
internal object SpikePilot {

    private var wander = 0f

    fun steer(world: GameWorld, dt: Float) {
        if (world.state != GameWorld.State.Flying) {
            return
        }
        world.holdThrust()
        var nearest: Rock? = null
        var nearestDistance = Float.MAX_VALUE
        for (rock in world.rocks) {
            val dx = rock.x - world.shipX
            val dy = rock.y - world.shipY
            val distance = sqrt(dx * dx + dy * dy)
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearest = rock
            }
        }
        if (nearest != null && nearestDistance < 190f + world.speed() * 0.35f) {
            // Уходим по радиусу от камня и добавляем боковое смещение: чистый
            // разворот от центра давал бы рывок курса на каждом камне.
            val away = atan2(
                world.shipX - nearest.x,
                -(world.shipY - nearest.y)
            )
            val toRock = atan2(nearest.x - world.shipX, -(nearest.y - world.shipY))
            val delta = SimMath.normalizeAngle(toRock - world.shipAngle)
            world.steer(away + if (delta >= 0f) 0.32f else -0.32f)
            if (nearestDistance < nearest.radius + 34f && world.teleportCooldown <= 0f) {
                world.teleport()
            }
        } else {
            wander += dt * 0.42f
            world.steer(0.35f + sin(wander) * 1.15f)
        }
    }
}
