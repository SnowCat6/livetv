package ru.vpro.android.livetv.sim

/**
 * События мира для Android-носителя: звук, итоги, спасение. Симуляция не
 * знает ни про AudioTrack, ни про SharedPreferences.
 *
 * Автор: SnowCat.
 */
internal sealed class GameEvent {
    data class Active(val active: Boolean) : GameEvent()

    /**
     * База сцены (небо, промежуточный кадр, блит) собрана: можно показывать
     * GL-поверхность — первый кадр не заставит себя ждать. Остальные слои
     * доходят по одному за кадр и входят плавно.
     */
    object BaseReady : GameEvent()

    /**
     * Первый кадр уже в поверхности: только теперь её видно. До этого в
     * прорезанное SurfaceView отверстие просвечивает эфир, поэтому окно сцены
     * прикрыто собственной занавеской панели.
     */
    object FirstFrame : GameEvent()

    /**
     * Вся краска полёта собрана: корабль можно ставить без ожидания
     * компиляции шейдеров. Панель «О программе» держит на этот случай
     * крупный корабль витрины и отпускает его только после этого события.
     */
    object Prepared : GameEvent()

    object Finished : GameEvent()
    data class Sfx(val sound: GameSound) : GameEvent()
    data class Rescued(val kind: Resident, val cats: Int, val dogs: Int) : GameEvent()
    data class Record(val seconds: Float) : GameEvent()
}

internal enum class GameSound {
    CRASH,
    BOUNCE,
    TELEPORT,
    RESCUE,
    RECORD
}
