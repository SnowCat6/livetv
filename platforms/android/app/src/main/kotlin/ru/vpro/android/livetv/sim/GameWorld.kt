package ru.vpro.android.livetv.sim

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import ru.vpro.android.livetv.scene.BackdropState

/**
 * Мир игры для Kotlin-носителя: полёт, камера, поле камней, пыль, росчерки и
 * эффекты. Числа взяты из донора без изменения — от них зависит и ощущение
 * управления, и плотность поля.
 *
 * Живёт в dp; экранные координаты считаются через масштаб и плотность.
 *
 * Автор: SnowCat.
 */
internal class GameWorld {

    enum class State { Idle, Launch, Flying, Crashed }

    companion object {
        const val ASTEROIDS = 16
        const val RINGS = 8
        const val SPARKS = 34
        const val DUST = 64
        const val STREAKS = 22
        const val TRAIL = 12
        const val SHAPE_POINTS = 8

        const val MAX_SPEED_DP = 330f
        private const val LAUNCH_SPEED_DP = 130f
        private const val LAUNCH_THRUST = 0.45f
        private const val THRUST_ACCEL = 620f
        private const val DRAG = 1.55f
        private const val THRUST_HOLD = 0.26f
        private const val THRUST_RISE = 6.5f
        private const val THRUST_FALL = 3.4f
        private const val TURN_STIFFNESS = 45f
        private const val TURN_DAMPING = 11f
        private const val SHIP_RADIUS_DP = 12f
        private const val CAMERA_LAG = 2.8f
        private const val CAMERA_MAX_OFFSET_DP = 120f
        private const val ASTEROID_MIN_RADIUS_DP = 16f
        private const val ASTEROID_MAX_RADIUS_DP = 54f
        private const val ASTEROID_MIN_SPEED_DP = 12f
        private const val ASTEROID_MAX_SPEED_DP = 58f
        private const val TELEPORT_COOLDOWN = 10f
        private const val TELEPORT_DISTANCE_DP = 520f
        private const val TELEPORT_CLEAR_DP = 190f
        private const val TELEPORT_LEAD_DP = 85f
        const val TELEPORT_SHIELD = 0.9f
        const val LAUNCH_ASSEMBLY = 0.42f
        private const val CRASH_HOLD = 1.5f
        const val RING_LIFE = 0.75f
        const val ZOOM_REST = 1.25f
        const val ZOOM_FAST = 1f
        private const val ZOOM_FULL_SPEED_DP = 170f
        private const val ZOOM_LAG = 3.2f
        const val DUST_PARALLAX = 0.45f
        const val STREAK_PARALLAX = 1.15f
        private const val NEAR_ZONE = 0.40f
        private const val GOVERNOR_DWELL = 0.7f
        private const val CRASH_SPEED_DP = 210f
        private const val BOUNCE_DAMP = 0.45f
        private const val BOUNCE_PUSH_DP = 60f
        private const val BOUNCE_COOLDOWN = 0.18f
        private const val MAX_GUARDIANS = 2
        private const val GUARDIAN_SHIELD = 1.4f
        private const val DOG_SHIELD = 5f
        private const val REPEL_SPEED_DP = 170f
        private const val PET_MESSAGE_HOLD = 2f
        private const val PET_BOUNCE_HOLD = 0.9f
        private const val TOUCH_DEADZONE_DP = 18f
        const val HUD_BOTTOM_DP = 72f

        val FAR_STEP = floatArrayOf(1f / 24f, 1f / 16f, 1f / 12f)
        val DUST_BY_QUALITY = intArrayOf(48, 24, 12)
        val STREAK_BY_QUALITY = intArrayOf(12, 6, 0)
    }

    var widthPx = 1920f
        private set
    var heightPx = 1080f
        private set
    var density = 1f
        private set

    var state = State.Idle
        private set
    var launchTimer = 0f
        private set
    var shipX = 0f
        private set
    var shipY = 0f
        private set
    var shipVx = 0f
        private set
    var shipVy = 0f
        private set
    var shipAngle = 0f
        private set
    var desiredAngle = 0f
        private set
    var thrustLevel = 0f
        private set
    var camX = 0f
        private set
    var camY = 0f
        private set
    var zoom = ZOOM_REST
        private set
    var teleportCooldown = 0f
        private set
    var shieldSeconds = 0f
        private set
    var crashTimer = 0f
        private set
    var flashAlpha = 0f
        private set
    var flicker = 0f
        private set
    var sceneTime = 0f
        private set
    var flightSeconds = 0f
        private set
    var quality = 0
        private set
    var totalCats = 0
        private set
    var totalDogs = 0
        private set
    var guardians = 0
        private set
    var bestSeconds = 0f
        private set
    var newRecord = false
        private set
    var petMessageKind = Resident.None
        private set
    var petMessageTimer = 0f
        private set
    var petMessageTone = Tone.Favourite
        private set
    var bounceCooldown = 0f
        private set
    var catBounce = 0f
        private set
    var dogBounce = 0f
        private set

    private val events = ArrayList<GameEvent>(8)
    /** Автопилот нужен только замерному экрану. */
    var autopilot = false
    private var shipSpin = 0f
    private var thrustTimer = 0f

    /** Палец на экране: курс и тяга держатся за точку касания весь такт. */
    private var touchHeld = false
    private var touchX = 0f
    private var touchY = 0f
    private var launchDirection = 0.35f
    private var smoothedFrameMs = 16.7f
    private var governorTimer = 0f
    private var frameHz = 50f
    private var wander = 0f

    private val rng = JavaRandom(77)

    val rocks = Array(ASTEROIDS) { Rock() }
    val rings = Array(RINGS) { Ring() }
    val sparks = Array(SPARKS) { Spark() }

    /** Экранные точки пыли 0..1 и глубина параллакса. */
    val dust = FloatArray(DUST * 2)
    val dustDepth = FloatArray(DUST)

    /** Экранные точки росчерков 0..1 и их фактор толщины. */
    val streaks = FloatArray(STREAKS * 3)
    val trail = Array(STREAKS) { FloatArray(TRAIL * 2) }
    val trailLen = IntArray(STREAKS)

    val backdrop = BackdropState()

    init {
        for (index in 0 until ASTEROIDS) {
            randomizeShape(index)
        }
        for (index in 0 until DUST) {
            dust[index * 2] = rng.nextFloat()
            dust[index * 2 + 1] = rng.nextFloat()
            dustDepth[index] = DUST_PARALLAX * (0.45f + rng.nextFloat() * 1.25f)
        }
        for (index in 0 until STREAKS) {
            streaks[index * 3] = rng.nextFloat()
            streaks[index * 3 + 1] = rng.nextFloat()
            streaks[index * 3 + 2] = 0.55f + rng.nextFloat() * 0.9f
        }
    }

    fun resize(width: Int, height: Int, density: Float) {
        widthPx = width.coerceAtLeast(1).toFloat()
        heightPx = height.coerceAtLeast(1).toFloat()
        this.density = density.coerceAtLeast(0.1f)
    }

    fun setFrameHz(hz: Float) {
        if (hz.isFinite() && hz > 0f) {
            frameHz = hz.coerceIn(30f, 60f)
        }
    }

    /**
     * Старт с космодрома. `padX/padY` — смещение площадки от центра кадра в
     * dp: мир живёт в dp, поэтому точка рождения совпадает со знаком на экране.
     */
    fun start(
        direction: Float = 0f,
        padX: Float = 0f,
        padY: Float = 0f,
        best: Float = bestSeconds
    ) {
        bestSeconds = best
        launchDirection = direction
        resetWorld(direction, padX, padY)
        launchTimer = 0f
        shieldSeconds = 0f
        newRecord = false
        state = State.Launch
        events.add(GameEvent.Active(true))
    }

    /** Выход из полёта: поле гаснет, итоги уходят один раз. */
    fun stop() {
        if (state == State.Idle) {
            return
        }
        val hadRun = state == State.Flying || state == State.Crashed
        state = State.Idle
        clearStreakTrails()
        quality = 0
        smoothedFrameMs = 16.7f
        governorTimer = 0f
        backdrop.setTarget(0f, 0f)
        if (hadRun) {
            saveRunStats()
            events.add(GameEvent.Finished)
        }
        touchHeld = false
        events.add(GameEvent.Active(false))
    }

    /** Витрина «О программе»: фон живёт, полёта нет. */
    fun ambientStep(dt: Float) {
        sceneTime += dt.coerceIn(0f, 0.05f)
        if (state == State.Idle) {
            backdrop.setTarget(0f, 0f)
        }
        backdrop.tick(dt)
    }

    fun setTotals(cats: Int, dogs: Int) {
        totalCats = cats
        totalDogs = dogs
    }

    /** Забрать события такта; список носителя переиспользуется. */
    fun drainEvents(out: MutableList<GameEvent>) {
        if (events.isEmpty()) {
            return
        }
        out.addAll(events)
        events.clear()
    }

    fun step(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0f, 0.05f)
        flicker = rng.nextFloat()
        sceneTime += dt
        petMessageTimer = (petMessageTimer - dt).coerceAtLeast(0f)
        updateGovernor(dt)
        updateZoom(dt)
        backdrop.setTarget(camX * density * zoom, camY * density * zoom)
        backdrop.tick(dt)

        if (state == State.Idle) {
            return
        }
        if (autopilot) {
            SpikePilot.steer(this, dt)
        }
        when (state) {
            State.Launch -> {
                launchTimer += dt
                updateEffects(dt)
                flashAlpha = (flashAlpha - dt * 3.2f).coerceAtLeast(0f)
                if (launchTimer >= LAUNCH_ASSEMBLY) {
                    state = State.Flying
                    shieldSeconds = TELEPORT_SHIELD
                    launchBurst(launchDirection)
                }
            }
            State.Flying -> {
                flightSeconds += dt
                teleportCooldown = (teleportCooldown - dt).coerceAtLeast(0f)
                shieldSeconds = (shieldSeconds - dt).coerceAtLeast(0f)
                bounceCooldown = (bounceCooldown - dt).coerceAtLeast(0f)
                catBounce = (catBounce - dt).coerceAtLeast(0f)
                dogBounce = (dogBounce - dt).coerceAtLeast(0f)
                thrustTimer = (thrustTimer - dt).coerceAtLeast(0f)
                val target = if (thrustTimer > 0f) 1f else 0f
                val rate = if (target > thrustLevel) THRUST_RISE else THRUST_FALL
                thrustLevel += (target - thrustLevel) * (1f - exp(-rate * dt))
                // Палец на экране: курс пересчитывается каждый такт, поэтому
                // корабль догоняет точку касания, пока её держат, и не теряет
                // тягу между событиями движения.
                if (touchHeld) {
                    applyTouchCourse()
                }
                updateRotation(dt)
                updateMotion(dt)
                updateAsteroids(dt)
                checkRescue()
                findCollision()?.let { collide(it) }
            }
            State.Crashed -> {
                crashTimer += dt
                updateAsteroids(dt)
                if (crashTimer >= CRASH_HOLD) {
                    stop()
                }
            }
            State.Idle -> Unit
        }
        updateCamera(dt)
        updateStreakTrails()
        updateEffects(dt)
        flashAlpha = (flashAlpha - dt * 3.2f).coerceAtLeast(0f)
    }

    // MARK: - Управление

    internal fun steer(direction: Float) {
        // Пульт отменяет палец: клавиша — явный курс, и держать его за
        // прежней точкой касания больше нельзя.
        touchHeld = false
        if (state != State.Flying) {
            return
        }
        desiredAngle = direction
        thrustTimer = THRUST_HOLD
    }

    internal fun holdThrust() {
        if (state != State.Flying) {
            return
        }
        thrustTimer = THRUST_HOLD
    }

    /**
     * Палец на экране: точка касания запоминается, и курс считается по ней
     * каждый такт — не только в миг события. Иначе корабль поворачивал бы
     * только пока палец движется, а стоит его задержать на месте — и тяга
     * гаснет через четверть секунды (THRUST_HOLD). Поэтому «нажать и вести»
     * работает без отпускания: держишь палец — корабль летит к нему.
     *
     * Координаты — px экрана, как приходят из MotionEvent.
     */
    fun steerByTouch(xPx: Float, yPx: Float) {
        touchHeld = true
        touchX = xPx
        touchY = yPx
        if (state != State.Flying) {
            return
        }
        applyTouchCourse()
    }

    /** Палец отпущен: курс снова свободен, тяга живёт своим THRUST_HOLD. */
    fun releaseTouch() {
        touchHeld = false
    }

    /**
     * Курс на запомненную точку: направление от корабля к пальцу. Мёртвая зона
     * вокруг корабля — палец прямо на нём курса не задаёт (иначе корабль
     * крутился бы от дрожания пальца), но и тягу не держит.
     */
    private fun applyTouchCourse() {
        val dx = touchX - screenX(shipX)
        val dy = touchY - screenY(shipY)
        if (sqrt(dx * dx + dy * dy) < density * TOUCH_DEADZONE_DP) {
            return
        }
        desiredAngle = atan2(dx, -dy)
        thrustTimer = THRUST_HOLD
    }

    /**
     * Короткое касание — телепорт в сторону пальца: касание тоже указывает
     * направление, а не бросает корабль по прежнему курсу. Нижняя полоса HUD
     * не в счёт.
     */
    fun tap(xPx: Float, yPx: Float) {
        if (state != State.Flying) {
            return
        }
        if (yPx > heightPx - density * HUD_BOTTOM_DP) {
            return
        }
        val dx = xPx - screenX(shipX)
        val dy = yPx - screenY(shipY)
        if (sqrt(dx * dx + dy * dy) >= density * TOUCH_DEADZONE_DP) {
            shipAngle = atan2(dx, -dy)
            shipSpin = 0f
            desiredAngle = shipAngle
        }
        teleport()
    }

    internal fun teleport() {
        if (state != State.Flying || teleportCooldown > 0f) {
            return
        }
        val hx = sin(shipAngle)
        val hy = -cos(shipAngle)
        val fromX = shipX
        val fromY = shipY
        shipX += hx * TELEPORT_DISTANCE_DP
        shipY += hy * TELEPORT_DISTANCE_DP
        teleportCooldown = TELEPORT_COOLDOWN
        shieldSeconds = TELEPORT_SHIELD
        flashAlpha = 0.5f
        events.add(GameEvent.Sfx(GameSound.TELEPORT))
        spawnRing(fromX, fromY, 210f)
        spawnRing(shipX, shipY, 270f)
        clearAsteroids(shipX, shipY, TELEPORT_CLEAR_DP)
        camX = shipX - hx * TELEPORT_LEAD_DP
        camY = shipY - hy * TELEPORT_LEAD_DP
        clearStreakTrails()
    }

    // MARK: - Такт

    private fun updateRotation(dt: Float) {
        val delta = SimMath.normalizeAngle(desiredAngle - shipAngle)
        shipSpin += (delta * TURN_STIFFNESS - shipSpin * TURN_DAMPING) * dt
        shipAngle = SimMath.normalizeAngle(shipAngle + shipSpin * dt)
    }

    private fun updateMotion(dt: Float) {
        val hx = sin(shipAngle)
        val hy = -cos(shipAngle)
        shipVx += hx * THRUST_ACCEL * thrustLevel * dt
        shipVy += hy * THRUST_ACCEL * thrustLevel * dt
        val damping = exp(-DRAG * dt)
        shipVx *= damping
        shipVy *= damping
        val speed = speed()
        if (speed > MAX_SPEED_DP) {
            val scale = MAX_SPEED_DP / speed
            shipVx *= scale
            shipVy *= scale
        }
        shipX += shipVx * dt
        shipY += shipVy * dt
    }

    private fun updateCamera(dt: Float) {
        val ease = 1f - exp(-CAMERA_LAG * dt)
        camX += (shipX - camX) * ease
        camY += (shipY - camY) * ease
        val offsetX = shipX - camX
        val offsetY = shipY - camY
        val offset = sqrt(offsetX * offsetX + offsetY * offsetY)
        if (offset > CAMERA_MAX_OFFSET_DP) {
            val scale = CAMERA_MAX_OFFSET_DP / offset
            camX = shipX - offsetX * scale
            camY = shipY - offsetY * scale
        }
    }

    private fun updateZoom(dt: Float) {
        if (quality > 0) {
            return
        }
        val t = (speed() / ZOOM_FULL_SPEED_DP).coerceAtMost(1f)
        val target = ZOOM_REST - (ZOOM_REST - ZOOM_FAST) * t
        zoom += (target - zoom) * (1f - exp(-ZOOM_LAG * dt))
    }

    private fun updateGovernor(dt: Float) {
        val frameMs = dt * 1000f
        smoothedFrameMs += (frameMs - smoothedFrameMs) * 0.12f
        governorTimer += dt
        if (governorTimer < GOVERNOR_DWELL) {
            return
        }
        governorTimer = 0f
        val degradeAt: Float
        val recoverAt: Float
        if (frameHz > 55f) {
            degradeAt = 18f
            recoverAt = 17.2f
        } else {
            degradeAt = 20.5f
            recoverAt = 20f
        }
        var next = quality
        if (smoothedFrameMs > degradeAt && quality < 2) {
            next += 1
        } else if (smoothedFrameMs < recoverAt && quality > 0) {
            next -= 1
        }
        quality = next
    }

    private fun updateAsteroids(dt: Float) {
        val limit = spawnRadius()
        val near = nearZone()
        val farStep = FAR_STEP[quality]
        for (rock in rocks) {
            rock.pending += dt
            val distance = sqrt(
                (rock.x - shipX) * (rock.x - shipX) + (rock.y - shipY) * (rock.y - shipY)
            )
            val interval = SimMath.intervalFor(distance, near, limit, farStep)
            if (interval > 0f && rock.pending < interval) {
                continue
            }
            val step = rock.pending
            rock.pending = 0f
            rock.x += rock.vx * step
            rock.y += rock.vy * step
            rock.angle += rock.spin * step
            val dx = rock.x - shipX
            val dy = rock.y - shipY
            if (sqrt(dx * dx + dy * dy) > limit + rock.radius) {
                placeAsteroid(rocks.indexOf(rock), 0.88f, 1f)
            }
        }
    }

    /** Ближайший обычный камень на пути; обитатели считаются отдельно. */
    private fun findCollision(): Int? {
        if (bounceCooldown > 0f) {
            return null
        }
        for (index in rocks.indices) {
            val rock = rocks[index]
            if (!rock.resident.isPet && touches(rock, 0.82f)) {
                return index
            }
        }
        return null
    }

    /** Касание камня со зверем: спасение даже при щите. */
    private fun checkRescue() {
        for (index in rocks.indices) {
            val rock = rocks[index]
            if (rock.resident.isPet && touches(rock, 0.90f)) {
                rescuePet(index)
                return
            }
        }
    }

    private fun touches(rock: Rock, shapeFactor: Float): Boolean {
        val dx = rock.x - shipX
        val dy = rock.y - shipY
        val reach = rock.radius * shapeFactor + SHIP_RADIUS_DP
        return dx * dx + dy * dy < reach * reach
    }

    /** Удар: щит или малая скорость — отскок; иначе гибель или хранитель. */
    private fun collide(index: Int) {
        if (shieldSeconds > 0f || speed() < CRASH_SPEED_DP) {
            bounceOff(index)
            return
        }
        if (guardians <= 0) {
            crash()
            return
        }
        guardians -= 1
        shieldSeconds = GUARDIAN_SHIELD
        flashAlpha = 0.3f
        events.add(GameEvent.Sfx(GameSound.CRASH))
        spawnRing(shipX, shipY, 230f)
        burst(rocks[index].x, rocks[index].y, 14, Tone.Favourite)
        placeAsteroid(index, 1.05f, 1.15f)
        ensureResidents()
    }

    private fun bounceOff(index: Int) {
        bounceCooldown = BOUNCE_COOLDOWN
        events.add(GameEvent.Sfx(GameSound.BOUNCE))
        val rock = rocks[index]
        var dx = shipX - rock.x
        var dy = shipY - rock.y
        var distance = sqrt(dx * dx + dy * dy)
        if (distance < 0.001f) {
            dx = 0f
            dy = -1f
            distance = 1f
        }
        val nx = dx / distance
        val ny = dy / distance
        val gap = rock.radius * 0.82f + SHIP_RADIUS_DP + 2f / density.coerceAtLeast(0.001f)
        shipX = rock.x + nx * gap
        shipY = rock.y + ny * gap
        val along = shipVx * nx + shipVy * ny
        shipVx = (shipVx - 2f * along * nx) * BOUNCE_DAMP + nx * BOUNCE_PUSH_DP
        shipVy = (shipVy - 2f * along * ny) * BOUNCE_DAMP + ny * BOUNCE_PUSH_DP
        val speed = speed()
        if (speed > MAX_SPEED_DP) {
            val scale = MAX_SPEED_DP / speed
            shipVx *= scale
            shipVy *= scale
        }
        rock.vx -= nx * kotlin.math.abs(along) * 0.25f
        rock.vy -= ny * kotlin.math.abs(along) * 0.25f
        spawnRing(shipX, shipY, 90f)
        burst(rock.x, rock.y, 4, Tone.Accent)
    }

    /** Кот — хранитель и заряд телепорта; пёс — щит и волна по полю. */
    private fun rescuePet(index: Int) {
        val resident = rocks[index].resident
        rocks[index].resident = Resident.None
        saveRescued(resident)
        petMessageTimer = PET_MESSAGE_HOLD
        flashAlpha = 0.2f
        val ax = rocks[index].x
        val ay = rocks[index].y
        when (resident) {
            Resident.Dog -> {
                shieldSeconds = maxOf(shieldSeconds, DOG_SHIELD)
                petMessageTone = Tone.Dog
                events.add(GameEvent.Sfx(GameSound.TELEPORT))
                spawnRing(ax, ay, spawnRadius() * 1.6f)
                repelAsteroids(ax, ay)
            }
            Resident.Cat -> {
                guardians = (guardians + 1).coerceAtMost(MAX_GUARDIANS)
                teleportCooldown = 0f
                petMessageTone = Tone.Favourite
                events.add(GameEvent.Sfx(GameSound.RESCUE))
            }
            Resident.None -> Unit
        }
        petMessageKind = resident
        spawnRing(ax, ay, 240f)
        burst(ax, ay, 16, if (resident == Resident.Dog) Tone.Dog else Tone.Favourite)
        placeAsteroid(index, 1.05f, 1.15f)
        ensureResidents()
    }

    private fun repelAsteroids(fromX: Float, fromY: Float) {
        val reach = spawnRadius() * 1.3f
        for (rock in rocks) {
            var dx = rock.x - fromX
            var dy = rock.y - fromY
            var distance = sqrt(dx * dx + dy * dy)
            if (distance < 0.001f) {
                dx = 1f
                dy = 0f
                distance = 1f
            }
            val falloff = 1f - (distance / reach).coerceAtMost(1f)
            val push = REPEL_SPEED_DP * (0.35f + 0.65f * falloff)
            rock.vx += dx / distance * push
            rock.vy += dy / distance * push
        }
    }

    private fun saveRescued(kind: Resident) {
        if (kind == Resident.Dog) {
            totalDogs += 1
            dogBounce = PET_BOUNCE_HOLD
        } else {
            totalCats += 1
            catBounce = PET_BOUNCE_HOLD
        }
        events.add(GameEvent.Rescued(kind, totalCats, totalDogs))
    }

    /** В поле всегда есть хотя бы один кот и один пёс. */
    private fun ensureResidents() {
        var cat = false
        var dog = false
        for (rock in rocks) {
            when (rock.resident) {
                Resident.Cat -> cat = true
                Resident.Dog -> dog = true
                Resident.None -> Unit
            }
        }
        if (!cat) {
            placeResident(Resident.Cat)
        }
        if (!dog) {
            placeResident(Resident.Dog)
        }
    }

    /** Житель появляется на дальнем крае, а не на глазах. */
    private fun placeResident(kind: Resident) {
        for (index in rocks.indices) {
            if (rocks[index].resident.isPet) {
                continue
            }
            placeAsteroid(index, 0.72f, 0.92f)
            rocks[index].resident = kind
            return
        }
    }

    /** Веер искр: старт, взрыв, спасение. */
    private fun burst(x: Float, y: Float, count: Int, tone: Tone) {
        var spawned = 0
        for (spark in sparks) {
            if (spark.age < spark.life) {
                continue
            }
            val bearing = rng.nextFloat() * (2f * PI.toFloat())
            val speed = 60f + rng.nextFloat() * 260f
            spark.x = x
            spark.y = y
            spark.vx = cos(bearing) * speed
            spark.vy = sin(bearing) * speed
            spark.age = 0f
            spark.life = 0.5f + rng.nextFloat() * 0.55f
            spark.tone = tone
            spawned += 1
            if (spawned >= count) {
                return
            }
        }
    }

    private fun crash() {
        state = State.Crashed
        crashTimer = 0f
        events.add(GameEvent.Sfx(GameSound.CRASH))
        saveRunStats()
        if (newRecord) {
            events.add(GameEvent.Sfx(GameSound.RECORD))
        }
        shipVx = 0f
        shipVy = 0f
        thrustLevel = 0f
        flashAlpha = 0.35f
        spawnRing(shipX, shipY, 240f)
        for (spark in sparks) {
            val bearing = rng.nextFloat() * (2f * PI.toFloat())
            val speed = 60f + rng.nextFloat() * 300f
            spark.x = shipX
            spark.y = shipY
            spark.vx = cos(bearing) * speed
            spark.vy = sin(bearing) * speed
            spark.age = 0f
            spark.life = 0.55f + rng.nextFloat() * 0.6f
            spark.tone = if (rng.nextBoolean()) Tone.Favourite else Tone.Live
        }
    }

    private fun saveRunStats() {
        if (flightSeconds > bestSeconds) {
            bestSeconds = flightSeconds
            newRecord = true
            events.add(GameEvent.Record(flightSeconds))
        }
    }

    private fun placeAsteroid(index: Int, minRing: Float, maxRing: Float) {
        val rock = rocks[index]
        val radius = ASTEROID_MIN_RADIUS_DP +
                rng.nextFloat() * (ASTEROID_MAX_RADIUS_DP - ASTEROID_MIN_RADIUS_DP)
        val ring = spawnRadius() * (minRing + rng.nextFloat() * (maxRing - minRing))
        val bearing = rng.nextFloat() * (2f * PI.toFloat())
        val x = shipX + cos(bearing) * ring
        val y = shipY + sin(bearing) * ring
        rock.angle = rng.nextFloat() * (2f * PI.toFloat())
        rock.spin = (rng.nextFloat() - 0.5f) * 1.1f
        val toShip = atan2(shipY - y, shipX - x)
        val heading = toShip + (rng.nextFloat() - 0.5f) * 1.6f
        val speed = (ASTEROID_MIN_SPEED_DP +
                rng.nextFloat() * (ASTEROID_MAX_SPEED_DP - ASTEROID_MIN_SPEED_DP)) *
                difficulty()
        rock.x = x
        rock.y = y
        rock.radius = radius
        rock.vx = cos(heading) * speed
        rock.vy = sin(heading) * speed
        rock.pending = 0f
        rock.resident = Resident.None
        randomizeShape(index)
    }

    private fun randomizeShape(index: Int) {
        val shape = rocks[index].shape
        for (point in shape.indices) {
            shape[point] = 0.72f + rng.nextFloat() * 0.5f
        }
    }

    private fun launchBurst(direction: Float) {
        spawnRing(shipX, shipY, 170f)
        flashAlpha = 0.18f
        val backX = sin(direction + PI.toFloat())
        val backY = -cos(direction + PI.toFloat())
        val bearing = atan2(backY, backX)
        for (slot in 0 until minOf(12, SPARKS)) {
            val spread = (rng.nextFloat() - 0.5f) * 1.4f
            val angle = bearing + spread
            val speed = 70f + rng.nextFloat() * 150f
            val spark = sparks[slot]
            spark.x = shipX
            spark.y = shipY
            spark.vx = cos(angle) * speed
            spark.vy = sin(angle) * speed
            spark.age = 0f
            spark.life = 0.35f + rng.nextFloat() * 0.4f
            spark.tone = Tone.Favourite
        }
    }

    private fun clearAsteroids(centerX: Float, centerY: Float, radius: Float) {
        for (rock in rocks) {
            var dx = rock.x - centerX
            var dy = rock.y - centerY
            var distance = sqrt(dx * dx + dy * dy)
            val needed = radius + rock.radius
            if (distance >= needed) {
                continue
            }
            if (distance < 0.001f) {
                dx = 1f
                dy = 0f
                distance = 1f
            }
            rock.x = centerX + dx / distance * needed
            rock.y = centerY + dy / distance * needed
        }
    }

    private fun spawnRing(x: Float, y: Float, radius: Float) {
        for (ring in rings) {
            if (ring.used) {
                continue
            }
            ring.x = x
            ring.y = y
            ring.age = 0f
            ring.radius = radius
            ring.used = true
            return
        }
    }

    private fun updateEffects(dt: Float) {
        for (ring in rings) {
            if (!ring.used) {
                continue
            }
            ring.age += dt
            if (ring.age >= RING_LIFE) {
                ring.used = false
            }
        }
        for (spark in sparks) {
            if (spark.age >= spark.life) {
                continue
            }
            spark.age += dt
            spark.x += spark.vx * dt
            spark.y += spark.vy * dt
            val damping = exp(-1.8f * dt)
            spark.vx *= damping
            spark.vy *= damping
        }
    }

    private fun resetWorld(direction: Float, padX: Float, padY: Float) {
        zoom = ZOOM_REST
        shipX = padX / zoom
        shipY = padY / zoom
        shipVx = sin(direction) * LAUNCH_SPEED_DP
        shipVy = -cos(direction) * LAUNCH_SPEED_DP
        shipAngle = direction
        shipSpin = 0f
        desiredAngle = direction
        thrustTimer = LAUNCH_THRUST
        touchHeld = false
        thrustLevel = 0f
        camX = 0f
        camY = 0f
        teleportCooldown = 0f
        shieldSeconds = 0f
        crashTimer = 0f
        flightSeconds = 0f
        flashAlpha = 0f
        flicker = 0f
        quality = 0
        smoothedFrameMs = 16.7f
        governorTimer = 0f
        bounceCooldown = 0f
        guardians = 0
        petMessageTimer = 0f
        petMessageKind = Resident.None
        catBounce = 0f
        dogBounce = 0f
        newRecord = false
        for (ring in rings) {
            ring.used = false
        }
        for (spark in sparks) {
            spark.age = spark.life
        }
        for (index in 0 until ASTEROIDS) {
            placeAsteroid(index, 0.45f, 0.95f)
        }
        ensureResidents()
    }

    // MARK: - Производные

    fun speed(): Float = sqrt(shipVx * shipVx + shipVy * shipVy)

    fun headingX(): Float = sin(shipAngle)

    fun headingY(): Float = -cos(shipAngle)

    fun screenX(worldX: Float): Float =
        widthPx * 0.5f + (worldX - camX) * density * zoom

    fun screenY(worldY: Float): Float =
        heightPx * 0.5f + (worldY - camY) * density * zoom

    fun spawnRadius(): Float {
        val width = if (widthPx > 0f) widthPx / density else 640f
        val height = if (heightPx > 0f) heightPx / density else 360f
        return (maxOf(width, height) * 0.55f + 90f) / zoom
    }

    fun nearZone(): Float {
        val width = if (widthPx > 0f) widthPx / density else 640f
        val height = if (heightPx > 0f) heightPx / density else 360f
        return minOf(width, height) * NEAR_ZONE / zoom
    }

    fun difficulty(): Float = 1f + minOf(flightSeconds / 90f, 1.2f)

    fun dustCamX(): Float = camX * density * zoom

    fun dustCamY(): Float = camY * density * zoom

    fun streakStrength(): Float {
        if (STREAK_BY_QUALITY[quality] == 0) {
            return 0f
        }
        val raw = (speed() / MAX_SPEED_DP).coerceAtMost(1f) * 16f
        return kotlin.math.round(raw) / 16f
    }

    fun clearStreakTrails() {
        trailLen.fill(0)
    }

    private fun updateStreakTrails() {
        if (state != State.Flying || streakStrength() <= 0.05f) {
            clearStreakTrails()
            return
        }
        val width = widthPx.coerceAtLeast(1f)
        val height = heightPx.coerceAtLeast(1f)
        val cameraPx = density * zoom
        val camPX = camX * cameraPx * STREAK_PARALLAX
        val camPY = camY * cameraPx * STREAK_PARALLAX
        for (index in 0 until STREAKS) {
            val sx = streaks[index * 3]
            val sy = streaks[index * 3 + 1]
            val x = SimMath.wrap(sx * width - camPX, width)
            val y = SimMath.wrap(sy * height - camPY, height)
            var len = trailLen[index]
            if (len > 0) {
                val px = trail[index][(len - 1) * 2]
                val py = trail[index][(len - 1) * 2 + 1]
                if (kotlin.math.abs(x - px) > width * 0.5f
                        || kotlin.math.abs(y - py) > height * 0.5f) {
                    len = 0
                }
            }
            if (len < TRAIL) {
                trail[index][len * 2] = x
                trail[index][len * 2 + 1] = y
                trailLen[index] = len + 1
            } else {
                for (at in 1 until TRAIL) {
                    trail[index][(at - 1) * 2] = trail[index][at * 2]
                    trail[index][(at - 1) * 2 + 1] = trail[index][at * 2 + 1]
                }
                trail[index][(TRAIL - 1) * 2] = x
                trail[index][(TRAIL - 1) * 2 + 1] = y
            }
        }
    }
}
