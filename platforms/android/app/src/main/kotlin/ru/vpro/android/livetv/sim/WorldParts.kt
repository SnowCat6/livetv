package ru.vpro.android.livetv.sim

/**
 * Мелкие состояния мира: камень, кольцо, искра. Отдельный файл, чтобы основной
 * такт не разрастался структурами данных.
 *
 * Автор: SnowCat.
 */
internal enum class Resident {
    None,
    Cat,
    Dog;

    val isPet: Boolean
        get() = this != None
}

/** Оттенок искры: смысл знает мир, цвет — сцена. */
internal enum class Tone {
    Favourite,
    Live,
    Accent,
    Dog
}

internal class Rock {
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f
    var radius = 0f
    var angle = 0f
    var spin = 0f
    var pending = 0f
    var resident = Resident.None

    /** Восемь радиусов-множителей контура: по ним выбирается вариант меша. */
    val shape = FloatArray(8)
}

internal class Ring {
    var used = false
    var x = 0f
    var y = 0f
    var radius = 0f
    var age = 0f
}

internal class Spark {
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f
    var age = 1f
    var life = 1f

    var tone = Tone.Favourite
}
