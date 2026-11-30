// QrReedSolomon.kt — поле Галуа, Рид-Соломон, Берлекамп-Месси, разбор данных
// Автор: SnowCat.

package ru.vpro.android.livetv

// MARK: - Поле Галуа GF(256)

/** Арифметика поля Галуа GF(256) с порождающим полиномом 0x11D. */
internal class Gf {
    val exp = IntArray(512)
    val log = IntArray(256)

    init {
        var value = 1
        for (index in 0..254) {
            exp[index] = value
            log[value] = index
            value = value shl 1
            if (value and 0x100 != 0) value = value xor 0x11D
        }
        for (index in 255..511) {
            exp[index] = exp[index - 255]
        }
    }

    fun mul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return exp[log[a] + log[b]]
    }

    fun div(a: Int, b: Int): Int {
        if (a == 0) return 0
        return exp[(log[a] - log[b] + 255) % 255]
    }

    fun inv(a: Int): Int = exp[255 - log[a]]

    fun pow(a: Int, power: Int): Int {
        if (power == 0) return 1
        if (a == 0) return 0
        val exponent = (log[a] * power) % 255
        return exp[exponent]
    }
}

// MARK: - Рид-Соломон

/**
 * Исправляет ошибки в блоке кода Рида-Соломона.
 * @param block массив данных + ECC (изменяется на месте)
 * @param nsym число символов ECC
 * @return true если блок исправлен (или ошибок не было)
 */
internal fun rsCorrect(block: IntArray, nsym: Int): Boolean {
    val gf = Gf()
    val synd = syndromes(block, nsym, gf)
    if (synd.all { it == 0 }) return true
    val locator = berlekampMassey(synd, gf)
    val length = block.size
    val errors = ArrayList<Pair<Int, Int>>() // (позиция, значение)
    for (i in 0 until length) {
        val inverse = gf.exp[(255 - (i % 255)) % 255]
        if (polyEval(locator, inverse, gf) == 0) {
            errors.add(Pair(length - 1 - i, gf.exp[i]))
        }
    }
    if (errors.isEmpty() || errors.size > nsym / 2) return false
    val count = errors.size
    val matrix = Array(count) { IntArray(count + 1) }
    for (row in 0 until count) {
        for (column in 0 until count) {
            matrix[row][column] = gf.pow(errors[column].second, row)
        }
        matrix[row][count] = synd[row]
    }
    if (!solve(matrix, count, gf)) return false
    for ((index, error) in errors.withIndex()) {
        block[error.first] = block[error.first] xor matrix[index][count]
    }
    val check = syndromes(block, nsym, gf)
    return check.all { it == 0 }
}

/** Вычисляет синдромы для блока. */
private fun syndromes(block: IntArray, nsym: Int, gf: Gf): IntArray {
    val result = IntArray(nsym)
    for (power in 0 until nsym) {
        val x = gf.exp[power]
        var value = 0
        for (byte in block) {
            value = gf.mul(value, x) xor byte
        }
        result[power] = value
    }
    return result
}

/**
 * Алгоритм Берлекампа-Месси: возвращает коэффициенты локатора ошибок,
 * младшая степень первой.
 */
private fun berlekampMassey(syndromes: IntArray, gf: Gf): IntArray {
    var current = mutableListOf(1)
    var previous = mutableListOf(1)
    var length = 0
    var shift = 1
    var previousDiscrepancy = 1
    for (n in syndromes.indices) {
        var discrepancy = syndromes[n]
        for (i in 1..length) {
            if (i < current.size) {
                discrepancy = discrepancy xor gf.mul(current[i], syndromes[n - i])
            }
        }
        if (discrepancy == 0) {
            shift++
            continue
        }
        val factor = gf.div(discrepancy, previousDiscrepancy)
        val candidate = current.toMutableList()
        val shifted = ArrayList<Int>(shift + previous.size)
        for (s in 0 until shift) shifted.add(0)
        shifted.addAll(previous)
        addScaled(candidate, shifted, factor, gf)
        if (2 * length <= n) {
            length = n + 1 - length
            previous = current.toMutableList()
            previousDiscrepancy = discrepancy
            shift = 1
        } else {
            shift++
        }
        current = candidate
    }
    while (current.size > length + 1) current.removeAt(current.size - 1)
    return current.toIntArray()
}

/** Добавляет source * factor к target (поэлементно в GF). */
private fun addScaled(target: MutableList<Int>, source: List<Int>, factor: Int, gf: Gf) {
    while (target.size < source.size) target.add(0)
    for ((index, value) in source.withIndex()) {
        target[index] = target[index] xor gf.mul(value, factor)
    }
}

/** Вычисляет значение полинома в точке x (схема Горнера). */
private fun polyEval(polynomial: IntArray, x: Int, gf: Gf): Int {
    var value = 0
    for (i in polynomial.indices.reversed()) {
        value = gf.mul(value, x) xor polynomial[i]
    }
    return value
}

/** Решает систему линейных уравнений методом Гаусса в GF(256). */
private fun solve(matrix: Array<IntArray>, size: Int, gf: Gf): Boolean {
    for (column in 0 until size) {
        var pivot = column
        while (pivot < size && matrix[pivot][column] == 0) pivot++
        if (pivot == size) return false
        val tmp = matrix[column]; matrix[column] = matrix[pivot]; matrix[pivot] = tmp
        val inverse = gf.inv(matrix[column][column])
        for (col in matrix[column].indices) {
            matrix[column][col] = gf.mul(matrix[column][col], inverse)
        }
        for (row in 0 until size) {
            if (row == column) continue
            val factor = matrix[row][column]
            if (factor == 0) continue
            for (col in column..size) {
                matrix[row][col] = matrix[row][col] xor gf.mul(factor, matrix[column][col])
            }
        }
    }
    return true
}

// MARK: - Разбор данных (payload)

/** Читает биты из массива байт. */
internal class BitReader(private val data: ByteArray) {
    var position = 0
        private set

    fun remaining(): Int = data.size * 8 - position

    fun read(count: Int): Int? {
        if (count > 32 || remaining() < count) return null
        var value = 0
        for (i in 0 until count) {
            val byte = data[position / 8].toInt() and 0xFF
            val bit = (byte shr (7 - position % 8)) and 1
            value = (value shl 1) or bit
            position++
        }
        return value
    }
}

/** Разбирает полезные данные из исправленных кодовых слов. */
internal fun parsePayload(data: ByteArray): String? {
    val reader = BitReader(data)
    val output = ArrayList<Byte>()
    while (reader.remaining() >= 4) {
        val mode = reader.read(4) ?: break
        when (mode) {
            0x0 -> break // Терминатор
            0x1 -> { // Числовой режим
                val length = reader.read(10) ?: return null
                if (length == 0 || length > reader.remaining() / 4 + 1) return null
                var left = length
                while (left >= 3) {
                    val value = reader.read(10) ?: return null
                    if (value > 999) return null
                    val s = String.format("%03d", value)
                    for (c in s) output.add(c.code.toByte())
                    left -= 3
                }
                if (left == 2) {
                    val value = reader.read(7) ?: return null
                    if (value > 99) return null
                    val s = String.format("%02d", value)
                    for (c in s) output.add(c.code.toByte())
                } else if (left == 1) {
                    val value = reader.read(4) ?: return null
                    if (value > 9) return null
                    output.add(('0'.code + value).toByte())
                }
            }
            0x2 -> { // Буквенно-цифровой режим
                val alphanumeric = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ \$%*+-./:"
                val length = reader.read(9) ?: return null
                if (length == 0 || length > reader.remaining() / 5 + 1) return null
                var left = length
                while (left >= 2) {
                    val value = reader.read(11) ?: return null
                    if (value >= alphanumeric.length * alphanumeric.length) return null
                    output.add(alphanumeric[value / 45].code.toByte())
                    output.add(alphanumeric[value % 45].code.toByte())
                    left -= 2
                }
                if (left == 1) {
                    val value = reader.read(6) ?: return null
                    if (value >= alphanumeric.length) return null
                    output.add(alphanumeric[value].code.toByte())
                }
            }
            0x4 -> { // Байтовый режим
                val length = reader.read(8) ?: return null
                if (length == 0 || length * 8 > reader.remaining()) return null
                for (i in 0 until length) {
                    val byte = reader.read(8) ?: return null
                    output.add(byte.toByte())
                }
            }
            else -> return null
        }
    }
    if (output.isEmpty()) return null
    return try {
        String(output.toByteArray(), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }
}
