// QrGrid.kt — гомография, сэмплинг модулей, карта функций, маски, формат и данные
// Автор: SnowCat.

package ru.vpro.android.livetv

// MARK: - Константы версий

internal val DIMENSIONS = intArrayOf(21, 25, 29, 33, 37, 41)
internal val M_DATA = intArrayOf(0, 16, 28, 44, 32, 43, 27)
internal val M_ECC = intArrayOf(0, 10, 16, 26, 18, 24, 16)
internal val M_BLOCKS = intArrayOf(0, 1, 1, 1, 2, 2, 4)
internal val ALIGNMENT = arrayOf(
    intArrayOf(),
    intArrayOf(),
    intArrayOf(6, 18),
    intArrayOf(6, 22),
    intArrayOf(6, 26),
    intArrayOf(6, 30),
    intArrayOf(6, 34)
)

// MARK: - Гомография и проекция

/**
 * Вычисляет коэффициенты гомографии 3x3 (8 значений) по четырём парам точек.
 * Возвращает null, если матрица вырождена.
 */
internal fun homography(
    source: Array<Pair<Double, Double>>,
    target: Array<Pair<Double, Double>>
): DoubleArray? {
    val a = Array(8) { DoubleArray(9) }
    for (index in 0..3) {
        val (u, v) = source[index]
        val (x, y) = target[index]
        a[index * 2] = doubleArrayOf(u, v, 1.0, 0.0, 0.0, 0.0, -u * x, -v * x, x)
        a[index * 2 + 1] = doubleArrayOf(0.0, 0.0, 0.0, u, v, 1.0, -u * y, -v * y, y)
    }
    for (column in 0..7) {
        var pivot = column
        for (row in column + 1..7) {
            if (kotlin.math.abs(a[row][column]) > kotlin.math.abs(a[pivot][column])) {
                pivot = row
            }
        }
        if (kotlin.math.abs(a[pivot][column]) < 1e-9) return null
        val tmp = a[column]; a[column] = a[pivot]; a[pivot] = tmp
        val scale = a[column][column]
        for (col in 0..8) a[column][col] /= scale
        for (row in 0..7) {
            if (row == column) continue
            val factor = a[row][column]
            if (factor == 0.0) continue
            for (col in column..8) {
                a[row][col] -= factor * a[column][col]
            }
        }
    }
    return DoubleArray(8) { a[it][8] }
}

/** Проецирует модульную координату (u, v) в пиксель кадра через гомографию h. */
internal fun project(h: DoubleArray, u: Double, v: Double): Pair<Double, Double> {
    val denominator = h[6] * u + h[7] * v + 1.0
    return Pair(
        (h[0] * u + h[1] * v + h[2]) / denominator,
        (h[3] * u + h[4] * v + h[5]) / denominator
    )
}

// MARK: - Сэмплинг модулей

/** Сэмплирует все модули сетки QR через гомографию. */
internal fun sampleModules(image: QrBinary, h: DoubleArray, dim: Int): BooleanArray {
    val modules = BooleanArray(dim * dim)
    for (y in 0 until dim) {
        for (x in 0 until dim) {
            val (px, py) = project(h, x + 0.5, y + 0.5)
            modules[y * dim + x] = sampleDark(image, px, py)
        }
    }
    return modules
}

/** Определяет тёмный модуль по majority vote 3x3 вокруг точки. */
private fun sampleDark(image: QrBinary, x: Double, y: Double): Boolean {
    val cx = kotlin.math.round(x).toInt()
    val cy = kotlin.math.round(y).toInt()
    var dark = 0
    var total = 0
    for (dy in -1..1) {
        for (dx in -1..1) {
            val px = cx + dx
            val py = cy + dy
            if (px >= 0 && py >= 0 && px < image.width && py < image.height) {
                total++
                if (image.at(px, py)) dark++
            }
        }
    }
    return total > 0 && dark * 2 >= total
}

// MARK: - Карта функциональных модулей

/** Строит карту функциональных (не данных) модулей для данной версии. */
internal fun functionMap(dim: Int, version: Int): BooleanArray {
    val map = BooleanArray(dim * dim)
    fun set(x: Int, y: Int) {
        if (x >= 0 && y >= 0 && x < dim && y < dim) {
            map[y * dim + x] = true
        }
    }
    // Тайминги
    for (i in 0 until dim) {
        set(6, i)
        set(i, 6)
    }
    // Капстоны + разделители
    val corners = arrayOf(
        0 to 0,
        (dim - 7) to 0,
        0 to (dim - 7)
    )
    for ((left, top) in corners) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                set(left + dx, top + dy)
            }
        }
    }
    // Выравнивание
    val centers = ALIGNMENT[version]
    for (cy in centers) {
        for (cx in centers) {
            if (cx == 6 && cy == 6) continue
            if (cx == 6 && cy == dim - 7) continue
            if (cx == dim - 7 && cy == 6) continue
            for (dy in -2..2) {
                for (dx in -2..2) {
                    set(cx + dx, cy + dy)
                }
            }
        }
    }
    // Форматная информация — первая копия
    for (i in 0..5) set(8, i)
    set(8, 7)
    set(8, 8)
    set(7, 8)
    for (i in 9..14) set(14 - i, 8)
    // Форматная информация — вторая копия
    for (i in 0..7) set(dim - 1 - i, 8)
    for (i in 8..14) set(8, dim - 15 + i)
    // Тёмный модуль
    set(8, dim - 8)
    return map
}

// MARK: - Формат и маска

/** Порядок попыток масок: сначала заявленная в формате, затем остальные. */
internal fun maskOrder(modules: BooleanArray, dim: Int): List<Pair<Int, Int>> {
    val first = readFormat(modules, dim)
    val order = ArrayList<Pair<Int, Int>>(8)
    if (first != null) order.add(Pair(first, 0))
    for (mask in 0..7) {
        if (mask != first) order.add(Pair(mask, 1))
    }
    return order
}

/** Читает форматную информацию из двух копий, возвращает маску уровня M. */
private fun readFormat(modules: BooleanArray, dim: Int): Int? {
    fun at(x: Int, y: Int): Int = if (modules[y * dim + x]) 1 else 0
    var first = 0
    for (i in 0..5) first = first or (at(8, i) shl i)
    first = first or (at(8, 7) shl 6)
    first = first or (at(8, 8) shl 7)
    first = first or (at(7, 8) shl 8)
    for (i in 9..14) first = first or (at(14 - i, 8) shl i)
    var second = 0
    for (i in 0..7) second = second or (at(dim - 1 - i, 8) shl i)
    for (i in 8..14) second = second or (at(8, dim - 15 + i) shl i)

    var best: Pair<Int, Int>? = null // (distance, mask)
    for (mask in 0..7) {
        val code = formatCode(mask)
        val distance = Integer.bitCount(first xor code.toInt()) +
                Integer.bitCount(second xor code.toInt())
        if (best == null || distance < best.first) {
            best = Pair(distance, mask)
        }
    }
    return if (best != null && best.first <= 6) best.second else null
}

/** Генерирует код форматной информации для маски (BCH). */
internal fun formatCode(mask: Int): Int {
    var remainder = mask
    for (i in 0..9) {
        remainder = (remainder shl 1) xor ((remainder ushr 9) * 0x537)
    }
    return ((mask shl 10) or remainder) xor 0x5412
}

/** Применяет маску к модулю с координатами (x, y). */
internal fun masked(mask: Int, x: Int, y: Int): Boolean = when (mask) {
    0 -> (x + y) % 2 == 0
    1 -> y % 2 == 0
    2 -> x % 3 == 0
    3 -> (x + y) % 3 == 0
    4 -> (y / 2 + x / 3) % 2 == 0
    5 -> (x * y) % 2 + (x * y) % 3 == 0
    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
    else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
}

// MARK: - Извлечение битов данных

/** Извлекает биты данных из модулей, снимая маску и пропуская функциональные. */
internal fun dataBits(
    modules: BooleanArray,
    function: BooleanArray,
    dim: Int,
    mask: Int
): BooleanArray {
    val bits = ArrayList<Boolean>(dim * dim)
    var right = dim - 1
    while (true) {
        if (right == 6) right = 5
        for (vertical in 0 until dim) {
            for (column in 0..1) {
                val x = right - column
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) dim - 1 - vertical else vertical
                if (function[y * dim + x]) continue
                var value = modules[y * dim + x]
                if (masked(mask, x, y)) value = !value
                bits.add(value)
            }
        }
        if (right <= 1) break
        right -= 2
    }
    return bits.toBooleanArray()
}
