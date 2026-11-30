package ru.vpro.android.livetv.sim

/**
 * Генератор Java `Random` с тем же 48-битным состоянием: мир Kotlin обязан
 * повторять расстановку камней и частиц донора один в один.
 *
 * Автор: SnowCat.
 */
internal class JavaRandom(seed: Long) {

    companion object {
        private const val MULTIPLIER = 0x0005_DEEC_E66DL
        private const val ADDEND = 0xBL
        private const val MASK = (1L shl 48) - 1L
    }

    private var state = (seed xor MULTIPLIER) and MASK

    fun next(bits: Int): Int {
        state = (state * MULTIPLIER + ADDEND) and MASK
        return (state ushr (48 - bits)).toInt()
    }

    fun nextFloat(): Float = next(24) / (1 shl 24).toFloat()

    fun nextBoolean(): Boolean = next(1) != 0
}
