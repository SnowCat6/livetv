package ru.vpro.android.livetv.scene

import android.content.res.Resources
import android.opengl.GLES30
import ru.vpro.android.livetv.game.GameHudTexture
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Порядок кадра Kotlin-сцены: небо и ленты фона, звёзды, камни, пыль, кольца,
 * искры, корабль и росчерки. Текста в GL нет — подписи живут Android-слоем
 * поверх поверхности.
 *
 * Камни лежат выше звёзд, но ниже пыли и корабля: так их кладёт донор, и
 * кольца/искры не проваливаются под поле.
 *
 * Краска собирается по группам, а не целиком: на слабом процессоре полная
 * компиляция шейдеров стоила ~0,6 с, и всё это время зритель видел чёрный экран
 * с подписями вместо фона. Первым поднимается небо — оно даёт кадр почти
 * сразу, ленты и звёзды вливаются в него, когда их программы собрались. Слои,
 * собранные до навески окна (штатный прогрев в простое), показываются сразу:
 * плавный вход нужен только тому, что доделывается на глазах у зрителя.
 *
 * Автор: SnowCat.
 */
internal class GameRenderer(
    private val resources: Resources,
    gameHud: GameHudTexture? = null,
    private val extraOverlay: ExtraOverlay? = null,
    private val hudFactory: (() -> GameHudTexture?)? = null
) {

    companion object {
        const val LAYER_SKY = 1
        const val LAYER_WAVES = 2
        const val LAYER_STARS = 4
        const val LAYER_ASTEROIDS = 8
        const val LAYER_DUST = 16
        const val LAYER_RINGS = 32
        const val LAYER_SPARKS = 64
        const val LAYER_SHIP = 128
        const val LAYER_STREAKS = 256
        const val LAYER_BLIT = 512
        const val LAYER_FINISH = 1024
        const val LAYER_ALL = 0x3FF

        /** Сколько длится вход слоя, собранного уже при открытой панели. */
        private const val REVEAL_S = 0.6f

        /** Порядок достройки: витрина (ленты, звёзды), затем поле и корабль. */
        private const val GROUP_WAVES = 0
        private const val GROUP_STARS = 1
        private const val GROUP_FIELD = 2
        private const val GROUP_SHIP = 3
        private const val GROUP_HUD = 4
    }

    // MARK: - Слои

    /** База: небо, промежуточный кадр и блит — поднимаются сразу. */
    private val sky = SkyRenderer()
    private val target = BackdropTarget()
    private val blit = BlitRenderer()

    private var waves: WaveRenderer? = null
    private var stars: StarField? = null
    private var asteroids: AsteroidRenderer? = null
    private var particles: ParticleRenderer? = null
    private var rings: RingRenderer? = null
    private var streaks: StreakRenderer? = null
    private var flame: FlameRenderer? = null
    private var ship: SpriteRenderer? = null
    private var gameHud: GameHudTexture? = gameHud

    /**
     * Очередь достройки: индексы групп слоёв, которые ещё не собраны.
     * Порядок = порядок появления на экране.
     */
    private val pending = ArrayList<Int>(5)

    /** Окно навешено: собранные после этого слои входят плавно. */
    private var windowShown = false

    private var wavesReveal = 1f
    private var starsReveal = 1f

    init {
        pending.add(GROUP_WAVES)
        pending.add(GROUP_STARS)
        pending.add(GROUP_FIELD)
        pending.add(GROUP_SHIP)
        pending.add(GROUP_HUD)
    }

    // MARK: - Состояние сборки

    /** Всё собрано: дополнительных шагов компиляции в кадре не нужно. */
    fun isComplete(): Boolean = pending.isEmpty()

    /**
     * Собрать следующую группу слоёв. Вызывается не чаще одного раза на кадр,
     * чтобы компиляция шейдера не съедала вертикаль: база уже рисуется, а
     * остальное доходит по очереди.
     */
    fun buildNextGroup(): Boolean {
        if (pending.isEmpty()) {
            return false
        }
        buildGroup(pending.removeAt(0))
        return true
    }

    /** Собрать всё сразу: такт полёта не должен зависеть от недоделанной краски. */
    fun buildAll() {
        while (!pending.isEmpty()) {
            buildGroup(pending.removeAt(0))
        }
        wavesReveal = 1f
        starsReveal = 1f
    }

    /**
     * Окно навешено: слои, которые ещё не собраны, войдут плавно, а те, что
     * были готовы до открытия, остаются на месте.
     */
    fun onWindowShown() {
        windowShown = true
        if (waves == null) {
            wavesReveal = 0f
        }
        if (stars == null) {
            starsReveal = 0f
        }
    }

    /** Окно снято: собранные слои снова показываются сразу, без повтора входа. */
    fun onWindowHidden() {
        windowShown = false
        wavesReveal = 1f
        starsReveal = 1f
    }

    /** Разгон входа слоёв: вызывается каждый кадр с dt в секундах. */
    fun stepReveal(dt: Float) {
        if (wavesReveal < 1f) {
            wavesReveal = (wavesReveal + dt / REVEAL_S).coerceAtMost(1f)
        }
        if (starsReveal < 1f) {
            starsReveal = (starsReveal + dt / REVEAL_S).coerceAtMost(1f)
        }
    }

    // MARK: - Кадр

    /**
     * Кадр. `layers` — запрошенные слои; недостающие (ещё не собранные) гасятся
     * здесь, поэтому вызывающий не следит за ходом сборки.
     */
    fun draw(world: GameWorld, layers: Int) {
        val width = world.widthPx.toInt()
        val height = world.heightPx.toInt()
        if (width <= 0 || height <= 0) {
            return
        }
        val want = layers and builtMask()
        val state = world.backdrop
        val targetReady = target.ensure(width, height)
        if (targetReady) {
            target.bind()
            if (want and LAYER_SKY != 0) {
                sky.draw(world.widthPx, world.heightPx, state)
            }
            if (want and LAYER_WAVES != 0) {
                waves!!.draw(
                    world.widthPx, world.heightPx, state, false,
                    BackdropTarget.SCALE, wavesReveal
                )
            }
            if (want and LAYER_FINISH != 0) {
                GLES30.glFinish()
            }
            if (want and LAYER_BLIT != 0) {
                blit.draw(target.texId, width, height)
            } else {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, width, height)
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            }
            if (want and LAYER_WAVES != 0) {
                waves!!.draw(world.widthPx, world.heightPx, state, true, 1f, wavesReveal)
            }
        } else {
            // FBO недоступен: прямой путь дороже, но кадр не теряется.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
            sky.draw(world.widthPx, world.heightPx, state)
            if (want and LAYER_WAVES != 0) {
                waves!!.draw(world.widthPx, world.heightPx, state, false, 1f, wavesReveal)
            }
        }
        if (want and LAYER_STARS != 0) {
            stars!!.draw(
                state, world.widthPx, world.heightPx, world.density, world.quality,
                starsReveal
            )
        }
        // В покое на витрине живёт только небо и звёзды: поле, звери и корабль
        // принадлежат полёту, иначе после выхода они висели бы над панелью.
        if (world.state != GameWorld.State.Idle) {
            if (want and LAYER_ASTEROIDS != 0) {
                asteroids!!.draw(world)
                drawPets(world)
            }
            if (want and LAYER_DUST != 0) {
                particles!!.drawDust(world)
            }
            if (want and LAYER_RINGS != 0) {
                rings!!.draw(world)
            }
            if (want and LAYER_SPARKS != 0) {
                particles!!.drawSparks(world)
            }
            if (want and LAYER_SHIP != 0) {
                drawShip(world)
            }
            if (want and LAYER_STREAKS != 0) {
                streaks!!.draw(world)
            }
        }
        gameHud?.draw(world, width, height)
        extraOverlay?.draw(width, height)
    }

    /** Строка состояния обновляется раз в секунду, растром Android-текста. */
    fun updateHud(fps: Float, frameMs: Float, quality: Int, state: String) {
        extraOverlay?.updateStats(fps, frameMs, quality, state)
    }

    // MARK: - Приватное

    private fun buildGroup(group: Int) {
        when (group) {
            GROUP_WAVES -> {
                waves = WaveRenderer()
                if (!windowShown) {
                    wavesReveal = 1f
                }
            }
            GROUP_STARS -> {
                stars = StarField()
                if (!windowShown) {
                    starsReveal = 1f
                }
            }
            GROUP_FIELD -> {
                asteroids = AsteroidRenderer()
                particles = ParticleRenderer()
                rings = RingRenderer()
            }
            GROUP_SHIP -> {
                streaks = StreakRenderer()
                flame = FlameRenderer()
                ship = SpriteRenderer(resources)
            }
            GROUP_HUD -> {
                if (gameHud == null) {
                    gameHud = hudFactory?.invoke()
                }
            }
        }
    }

    /** Какие слои уже имеют краску: недоделанные просто не рисуются. */
    private fun builtMask(): Int {
        var mask = LAYER_SKY or LAYER_BLIT or LAYER_FINISH
        if (waves != null) {
            mask = mask or LAYER_WAVES
        }
        if (stars != null) {
            mask = mask or LAYER_STARS
        }
        if (asteroids != null) {
            mask = mask or LAYER_ASTEROIDS or LAYER_DUST or LAYER_RINGS or LAYER_SPARKS
        }
        if (ship != null) {
            mask = mask or LAYER_SHIP or LAYER_STREAKS
        }
        return mask
    }

    private fun drawPets(world: GameWorld) {
        val zoom = world.zoom * world.density
        val sprite = ship ?: return
        for (rock in world.rocks) {
            if (!rock.resident.isPet) {
                continue
            }
            val cx = world.screenX(rock.x)
            val cy = world.screenY(rock.y)
            val radius = rock.radius * zoom
            if (cx < -radius * 2f || cy < -radius * 2f
                || cx > world.widthPx + radius * 2f
                || cy > world.heightPx + radius * 2f
            ) {
                continue
            }
            sprite.drawPet(world, rock.resident, cx, cy, radius)
        }
    }

    private fun drawShip(world: GameWorld) {
        val body = ship ?: return
        val fire = flame ?: return
        when (world.state) {
            GameWorld.State.Flying -> {
                fire.draw(world, 1f)
                body.drawShip(world, 1f)
            }
            GameWorld.State.Launch -> {
                val progress = (world.launchTimer / GameWorld.LAUNCH_ASSEMBLY)
                    .coerceIn(0f, 1f)
                val born = ((progress - 0.55f) / 0.45f).coerceAtLeast(0f)
                if (born <= 0f) {
                    return
                }
                val scale = 0.25f + 0.75f * born
                fire.draw(world, scale)
                body.drawShip(world, scale)
            }
            else -> Unit
        }
    }

    fun release() {
        sky.release()
        target.release()
        blit.release()
        waves?.release()
        stars?.release()
        asteroids?.release()
        particles?.release()
        rings?.release()
        streaks?.release()
        flame?.release()
        ship?.release()
        gameHud?.release()
        extraOverlay?.release()
    }
}
